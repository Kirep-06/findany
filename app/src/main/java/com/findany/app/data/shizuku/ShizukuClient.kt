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
import java.io.DataInputStream
import java.io.IOException
import java.nio.file.Paths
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

internal class ShizukuClient(private val context: Context, val enabled: StateFlow<Boolean>) {
    private val mutableStatus = MutableStateFlow(ShizukuStatus.NotInstalled)
    val status = mutableStatus.asStateFlow()
    val availability = combine(enabled, status) { on, state -> on && state == ShizukuStatus.Ready }.distinctUntilChanged()
    val canAccess get() = enabled.value && status.value == ShizukuStatus.Ready

    private val args = Shizuku.UserServiceArgs(ComponentName(context, ChatDirectoryService::class.java))
        .processNameSuffix("chat_index").daemon(false).version(1)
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

    suspend fun scan(rootIndex: Int, whitelist: ShizukuWhitelist): List<ChatFile> {
        val root = whitelist.roots[rootIndex]
        val stream = call { it.scan(rootIndex) } ?: throw IOException("Chat directory service unavailable")
        val jobContext = coroutineContext
        return DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(stream).buffered()).use { input ->
            buildList {
                while (input.readBoolean()) {
                    jobContext.ensureActive()
                    if (!canAccess) throw IOException("Chat directory indexing is unavailable")
                    val path = input.readUTF()
                    val size = input.readLong()
                    val modified = input.readLong()
                    val directory = input.readBoolean()
                    if (whitelist.rootFor(Paths.get(path), allowRoot = directory) != root || size < 0) {
                        throw IOException("Invalid chat file metadata")
                    }
                    add(ChatFile(path, size, modified, directory))
                }
            }
        }
    }

    suspend fun openRead(path: String): ParcelFileDescriptor? = call { it.openRead(path) }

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
