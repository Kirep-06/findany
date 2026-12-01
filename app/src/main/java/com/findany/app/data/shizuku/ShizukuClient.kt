package com.findany.app.data.shizuku

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import androidx.core.content.ContextCompat
import com.findany.app.data.indexer.IndexPreferences
import com.findany.app.data.indexer.ShizukuDirectories
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Path
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal enum class ShizukuStatus { NotInstalled, NotRunning, Unauthorized, Ready }

internal data class ChatFile(val path: String, val size: Long, val lastModified: Long, val isDir: Boolean)

internal class ShizukuClient(
    private val context: Context,
    private val storageRoot: File,
    private val preferences: IndexPreferences,
) {
    val enabled: StateFlow<Boolean> = preferences.shizukuEnabled
    private val mutableStatus = MutableStateFlow(ShizukuStatus.NotInstalled)
    val status = mutableStatus.asStateFlow()
    val canAccess get() = enabled.value && status.value == ShizukuStatus.Ready

    @Volatile
    private var cachedScope: Pair<ShizukuDirectories, ShizukuWhitelist>? = null
    val currentScope: ShizukuWhitelist?
        get() {
            if (!enabled.value || storageRoot.path != ShizukuWhitelist.ownerStorage) return null
            val settings = preferences.shizukuDirectories.value
            val ignored = preferences.ignoredDirectories.value
            cachedScope?.let { (previousSettings, scope) ->
                if (settings == previousSettings && ignored == scope.ignoredDirectories) return scope
            }
            return ShizukuWhitelist(storageRoot, settings.scanAll, settings.relativeRoots, ignored).also {
                cachedScope = settings to it
            }
        }
    val configurationChanges = combine(enabled, status, preferences.shizukuDirectories, preferences.ignoredDirectories) {
            _, _, _, _ -> currentScope to canAccess
    }.distinctUntilChanged()

    // Hide old rows during a scope change until the index has been pruned.
    private val mutableIndexedScope = MutableStateFlow<ShizukuWhitelist?>(null)
    val indexedScope = mutableIndexedScope.asStateFlow()
    val searchScope get() = if (canAccess) currentScope?.takeIf { it == indexedScope.value } else null
    val searchScopeChanges = combine(configurationChanges, indexedScope) { _, _ -> searchScope }.distinctUntilChanged()

    fun markIndexed(scope: ShizukuWhitelist?) {
        mutableIndexedScope.value = scope
    }

    private val args = Shizuku.UserServiceArgs(ComponentName(context, ChatDirectoryService::class.java))
        .processNameSuffix("chat_index").daemon(false).version(2)
    // Only the main dispatcher accesses the connection and its callbacks.
    private var connection: Connection? = null

    init {
        Shizuku.addBinderReceivedListenerSticky { refreshStatus() }
        Shizuku.addBinderDeadListener {
            connection?.service?.complete(null)
            connection = null
            refreshStatus()
        }
        Shizuku.addRequestPermissionResultListener { code, _ ->
            if (code == permissionRequest) refreshStatus()
        }
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.data?.schemeSpecificPart == managerPackage) refreshStatus()
                }
            },
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        refreshStatus()
    }

    @Suppress("DEPRECATION")
    fun refreshStatus() {
        mutableStatus.value = try {
            context.packageManager.getApplicationInfo(managerPackage, 0)
            when {
                !Shizuku.pingBinder() || Shizuku.getVersion() < 13 -> ShizukuStatus.NotRunning
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuStatus.Unauthorized
                else -> ShizukuStatus.Ready
            }
        } catch (_: PackageManager.NameNotFoundException) {
            ShizukuStatus.NotInstalled
        } catch (_: RuntimeException) {
            ShizukuStatus.NotRunning
        }
    }

    fun requestPermission() {
        refreshStatus()
        if (enabled.value && status.value == ShizukuStatus.Unauthorized) {
            try {
                if (!Shizuku.shouldShowRequestPermissionRationale()) Shizuku.requestPermission(permissionRequest)
            } catch (_: RuntimeException) {
                refreshStatus()
            }
        }
    }

    suspend fun scan(root: Path, whitelist: ShizukuWhitelist): List<ChatFile> {
        val roots = if (whitelist.scanAllAppData) emptyList()
        else listOf(storageRoot.toPath().relativize(root).joinToString("/"))
        val stream = call { it.scan(whitelist.scanAllAppData, roots, whitelist.ignoredDirectories.toList()) }
            ?: throw IOException("App directory service unavailable")
        val jobContext = coroutineContext
        return DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(stream).buffered()).use { input ->
            buildList {
                while (input.readBoolean()) {
                    jobContext.ensureActive()
                    if (!canAccess || currentScope != whitelist) throw IOException("App directory scan scope changed")
                    val path = input.readUTF()
                    val size = input.readLong()
                    val modified = input.readLong()
                    val directory = input.readBoolean()
                    val entry = whitelist.indexedPath(path, directory)
                    if (entry == null || !entry.startsWith(root) || size < 0) {
                        throw IOException("Invalid app file metadata")
                    }
                    add(ChatFile(path, size, modified, directory))
                }
            }
        }
    }

    suspend fun openRead(path: String, scope: ShizukuWhitelist): ParcelFileDescriptor? {
        if (currentScope != scope || scope.filePath(path) == null) return null
        return call {
            if (currentScope == scope) {
                it.openRead(path, scope.scanAllAppData, scope.relativeRoots, scope.ignoredDirectories.toList())
            } else null
        }
    }

    suspend fun close() = withContext(Dispatchers.Main.immediate) {
        connection?.let(::disconnect)
    }

    private suspend fun <T> call(block: (IChatDirectoryService) -> T): T? = try {
        service()?.takeIf { canAccess }?.let(block)
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: RemoteException) {
        refreshStatus()
        null
    } catch (_: RuntimeException) {
        refreshStatus()
        null
    }

    private suspend fun service(): IChatDirectoryService? = withContext(Dispatchers.Main.immediate) {
        if (!canAccess) return@withContext null
        val pending = connection ?: Connection().also {
            connection = it
            try {
                Shizuku.bindUserService(args, it)
            } catch (exception: RuntimeException) {
                disconnect(it)
                throw exception
            }
        }
        val binder = withTimeoutOrNull(5_000) { pending.service.await() }
        if (binder?.asBinder()?.isBinderAlive != true) {
            if (connection === pending) disconnect(pending)
            return@withContext null
        }
        binder
    }

    private fun disconnect(pending: Connection) {
        connection = null
        pending.service.complete(null)
        try {
            Shizuku.unbindUserService(args, pending, true)
        } catch (_: RuntimeException) {
            // The server may have stopped while the connection was being released.
        }
        try {
            Shizuku.unbindUserService(args, pending, false)
        } catch (_: RuntimeException) {
            // A later reconnect will replace a dead connection.
        }
    }

    private inner class Connection : ServiceConnection {
        val service = CompletableDeferred<IChatDirectoryService?>()

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service.complete(IChatDirectoryService.Stub.asInterface(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service.complete(null)
            if (connection === this) connection = null
        }
    }

    private companion object {
        const val managerPackage = "moe.shizuku.privileged.api"
        const val permissionRequest = 5
    }
}
