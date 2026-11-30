package com.findany.app.data.indexer

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.findany.app.data.db.AppDatabase
import java.io.IOException
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal sealed interface IndexState {
    data object Preparing : IndexState
    data class Scanning(val fileCount: Long) : IndexState
    data class Ready(val fileCount: Long, val skipped: Long = 0L) : IndexState
    data object Failed : IndexState
}

internal class IndexManager(
    private val database: AppDatabase,
    private val scanner: StorageScanner,
    private val root: Path,
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<IndexState>(IndexState.Preparing)
    val state = mutableState.asStateFlow()

    suspend fun ensureIndexed() = updateIndex(rebuild = false)

    suspend fun refresh() = updateIndex(rebuild = true)

    suspend fun refreshCommonDirectories() = mutex.withLock {
        val dao = database.fileDao()
        for (directory in commonStorageDirectories) {
            try {
                database.withTransaction {
                    scanner.scanCommonDirectory(root, directory).collect { batch ->
                        dao.upsertEntries(batch.entries)
                    }
                }
            } catch (_: IOException) {
                continue
            } catch (_: SecurityException) {
                continue
            } catch (_: SQLiteException) {
                break
            }
        }
    }

    private suspend fun updateIndex(rebuild: Boolean) = mutex.withLock {
        if (!rebuild && mutableState.value is IndexState.Ready) return@withLock

        mutableState.value = IndexState.Preparing
        val dao = database.fileDao()
        try {
            if (!rebuild && dao.hasIndexedRoot(root.toString())) {
                mutableState.value = IndexState.Ready(dao.countFiles())
                return@withLock
            }

            var fileCount = 0L
            var skipped = 0L
            mutableState.value = IndexState.Scanning(fileCount)
            // The root stamp and every batch commit together so a retry never sees a partial index.
            database.withTransaction {
                if (rebuild) {
                    dao.clearEntries()
                    dao.clearDirectoryStamps()
                }
                scanner.scan(root).collect { batch ->
                    dao.upsertEntries(batch.entries)
                    dao.upsertDirectoryStamps(batch.stamps)
                    fileCount += batch.entries.count { !it.isDir }
                    skipped += batch.skipped
                    mutableState.value = IndexState.Scanning(fileCount)
                }
            }
            mutableState.value = IndexState.Ready(fileCount, skipped)
        } catch (exception: CancellationException) {
            mutableState.value = IndexState.Preparing
            throw exception
        } catch (_: IOException) {
            mutableState.value = IndexState.Failed
        } catch (_: SecurityException) {
            mutableState.value = IndexState.Failed
        } catch (_: SQLiteException) {
            mutableState.value = IndexState.Failed
        }
    }
}
