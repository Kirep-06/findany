package com.findany.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.room.Room
import androidx.room.RoomDatabase
import com.findany.app.data.db.AppDatabase
import com.findany.app.data.db.MIGRATION_1_2
import com.findany.app.data.db.MIGRATION_2_3
import com.findany.app.data.indexer.IndexManager
import com.findany.app.data.indexer.IndexPreferences
import com.findany.app.data.indexer.MediaStoreWatcher
import com.findany.app.data.indexer.StorageScanner
import com.findany.app.data.repository.FileSearchRepository
import com.findany.app.data.shizuku.ShizukuClient
import com.findany.app.data.shizuku.ShizukuFileRelay
import com.findany.app.data.shizuku.ShizukuRelayCache
import com.findany.app.data.shizuku.ShizukuWhitelist
import com.findany.app.provider.findAnyRootId
import com.findany.app.ui.hasStorageAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import rikka.shizuku.ShizukuProvider

class FindAnyApp : Application() {
    internal val container by lazy { AppContainer(this) }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        ShizukuProvider.disableAutomaticSuiInitialization()
    }
}

internal class AppContainer(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val database = Room.databaseBuilder(
        context,
        AppDatabase::class.java,
        "findany.db",
    ).addMigrations(MIGRATION_1_2, MIGRATION_2_3)
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .build()

    val storageRoot = Environment.getExternalStorageDirectory()
    private val mediaStore = MediaStoreWatcher(context.contentResolver)
    private var mediaObserver: Job? = null
    // SAF cursors share a notification URI across search and recent query variants.
    val safIndexUri: Uri = DocumentsContract.buildRecentDocumentsUri("${context.packageName}.documents", findAnyRootId)
    private val preferences = IndexPreferences(context)
    val shizuku = ShizukuClient(context, storageRoot, preferences)
    private val whitelist = ShizukuWhitelist(storageRoot)
    val relayCache = ShizukuRelayCache(context.cacheDir, revoke = { segments ->
        val uri = Uri.Builder().scheme("content").authority("${context.packageName}.fileprovider").apply {
            segments.forEach { appendPath(it) }
        }.build()
        context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    })
    val shizukuRelay = ShizukuFileRelay(shizuku, relayCache)

    val searchRepository = FileSearchRepository(
        database, storageRoot, shizuku, whitelist, shizukuRelay, preferences.ignoredDirectories,
    )
    val fileDao = database.fileDao()

    val indexManager = IndexManager(
        database,
        StorageScanner(),
        storageRoot.toPath(),
        preferences,
        shizuku,
        relayCache,
        scope,
        hasStorageAccess = { hasStorageAccess(context) },
    ) {
        context.contentResolver.notifyChange(safIndexUri, null, 0)
    }

    init {
        scope.launch { indexManager.maintainShizukuCache() }
        scope.launch {
            shizuku.configurationChanges.collectLatest { indexManager.refreshShizuku(force = true) }
        }
    }

    @Synchronized
    fun requestIndexRefresh() {
        if (mediaObserver?.isActive != true) mediaObserver = scope.launch {
            mediaStore.changes().collect { indexManager.requestBackgroundRefresh(mediaPaths = it) }
        }
        indexManager.requestBackgroundRefresh()
    }

    suspend fun keepIndexCurrent(quickScanFirst: Boolean = false) {
        shizuku.refreshStatus()
        scope.launch { indexManager.maintainShizukuCache() }
        if (quickScanFirst) indexManager.refreshCommonDirectories()
        requestIndexRefresh()
    }
}
