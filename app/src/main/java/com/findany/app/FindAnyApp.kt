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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

class FindAnyApp : Application() {
    internal val container by lazy { AppContainer(this) }
}

internal class AppContainer(context: Context) {
    private val database = Room.databaseBuilder(
        context,
        AppDatabase::class.java,
        "findany.db",
    ).build()

    val storageRoot = Environment.getExternalStorageDirectory()
    private val mediaStore = MediaStoreWatcher(context.contentResolver)

    val searchRepository = FileSearchRepository(database, storageRoot)

    val indexManager = IndexManager(
        database,
        StorageScanner(),
        storageRoot.toPath(),
        IndexPreferences(context),
    )

    suspend fun keepIndexCurrent(quickScanFirst: Boolean = false) = coroutineScope {
        launch { mediaStore.changes().collect { indexManager.refreshIncremental() } }
        if (quickScanFirst) indexManager.refreshCommonDirectories()
        indexManager.refreshIncremental()
    }
}
