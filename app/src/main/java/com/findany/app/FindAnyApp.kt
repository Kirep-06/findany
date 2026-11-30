package com.findany.app

import android.app.Application
import android.content.Context
import android.os.Environment
import androidx.room.Room
import com.findany.app.data.db.AppDatabase
import com.findany.app.data.indexer.IndexManager
import com.findany.app.data.indexer.StorageScanner
import com.findany.app.data.repository.FileSearchRepository

class FindAnyApp : Application() {
    internal val container by lazy { AppContainer(this) }
}

internal class AppContainer(context: Context) {
    private val database = Room.databaseBuilder(
        context,
        AppDatabase::class.java,
        "findany.db",
    ).build()

    private val storageRoot = Environment.getExternalStorageDirectory()

    val searchRepository = FileSearchRepository(database, storageRoot)

    val indexManager = IndexManager(
        database,
        StorageScanner(),
        storageRoot.toPath(),
    )
}
