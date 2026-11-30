package com.findany.app

import android.app.Application
import android.content.Context
import android.os.Environment
import androidx.room.Room
import com.findany.app.data.db.AppDatabase
import com.findany.app.data.indexer.IndexManager
import com.findany.app.data.indexer.IndexPreferences
import com.findany.app.data.indexer.MediaStoreWatcher
import com.findany.app.data.indexer.StorageScanner
import com.findany.app.data.repository.FileSearchRepository
import com.findany.app.data.shizuku.ShizukuClient
import com.findany.app.data.shizuku.ShizukuFileRelay
import com.findany.app.data.shizuku.ShizukuRelayCache
import com.findany.app.data.shizuku.ShizukuWhitelist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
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
    private val database = Room.databaseBuilder(
        context,
        AppDatabase::class.java,
        "findany.db",
    ).build()

    val storageRoot = Environment.getExternalStorageDirectory()
    private val mediaStore = MediaStoreWatcher(context.contentResolver)
    private val preferences = IndexPreferences(context)
    val shizuku = ShizukuClient(context, preferences.shizukuEnabled)
    val whitelist = ShizukuWhitelist(storageRoot)
    val relayCache = ShizukuRelayCache(context.cacheDir)
    val shizukuRelay = ShizukuFileRelay(shizuku, whitelist, relayCache)

    val searchRepository = FileSearchRepository(database, storageRoot, shizuku, whitelist, shizukuRelay)

    val indexManager = IndexManager(
        database,
        StorageScanner(),
        storageRoot.toPath(),
        preferences,
        shizuku,
        whitelist,
        relayCache,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch { indexManager.maintainShizukuCache() }
        scope.launch {
            shizuku.availability.collectLatest { if (it) indexManager.refreshShizuku(force = true) }
        }
    }

    fun refreshChatDirectories() {
        if (shizuku.canAccess) scope.launch { indexManager.refreshShizuku() }
    }

    suspend fun keepIndexCurrent(quickScanFirst: Boolean = false) = coroutineScope {
        shizuku.refreshStatus()
        launch {
            indexManager.maintainShizukuCache()
            indexManager.refreshShizuku()
        }
        launch {
            mediaStore.changes().collect {
                refreshChatDirectories()
                indexManager.refreshIncremental()
            }
        }
        if (quickScanFirst) indexManager.refreshCommonDirectories()
        indexManager.refreshIncremental()
    }
}
