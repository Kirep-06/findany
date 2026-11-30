package com.findany.app.data.indexer

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.findany.app.data.db.AppDatabase
import com.findany.app.data.db.DirectoryStampEntity
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    private val preferences: IndexPreferences,
) {
    private val dao = database.fileDao()
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<IndexState>(IndexState.Preparing)
    val state = mutableState.asStateFlow()
    val ignoredDirectories = preferences.ignoredDirectories
    val lastScanTime = preferences.lastScanTime

    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock { syncIndex(rebuild = true) }
    }

    suspend fun refreshIncremental() = withContext(Dispatchers.IO) {
        mutex.withLock { syncIndex(rebuild = false) }
    }

    suspend fun setDirectoryIgnored(relative: String, ignored: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val paths = ignoredDirectories.value
            val updated = if (ignored) paths + relative else paths - relative
            if (paths != updated) {
                preferences.setIgnored(updated)
                syncIndex(rebuild = false)
            }
        }
    }

    suspend fun refreshCommonDirectories() = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                preparePinyinIndex()
                val ignored = ignoredDirectories.value.mapTo(HashSet()) { Paths.get(it) }
                for (relative in commonStorageDirectories) {
                    val directory = root.resolve(relative)
                    try {
                        if (isIgnoredDirectory(Paths.get(relative), ignored)) continue
                        val current = if (isReachableDirectory(root, directory)) readDirectoryStamp(directory) else null
                        val saved = dao.directoryStamp(directory.toString())
                        if (current == null && saved != null) {
                            database.withTransaction { removeDirectory(directory) }
                        } else if (current != null && needsDirectoryScan(saved, current, forced = false)) {
                            scanChangedDirectory(directory, ignored)
                        }
                    } catch (_: IOException) {
                        continue
                    } catch (_: SecurityException) {
                        continue
                    }
                }
            } catch (_: SQLiteException) {
                mutableState.value = IndexState.Failed
            }
        }
    }

    private suspend fun syncIndex(rebuild: Boolean) {
        val previousState = mutableState.value
        mutableState.value = IndexState.Preparing
        try {
            val ignored = ignoredDirectories.value
            val paths = ignored.mapTo(HashSet()) { Paths.get(it) }
            val stamps = if (rebuild) emptyList() else dao.directoryStamps()
            val skipped = if (stamps.none { it.path == root.toString() }) {
                val filesSkipped = scanFullIndex(paths)
                preferences.recordPinyinIndex()
                filesSkipped
            } else {
                preparePinyinIndex()
                scanIncremental(stamps, paths, preferences.appliedIgnoredDirectories, ignored)
            }
            val count = dao.countFiles()
            preferences.recordScan(ignored)
            mutableState.value = IndexState.Ready(count, skipped)
        } catch (exception: CancellationException) {
            mutableState.value = previousState
            throw exception
        } catch (_: IOException) {
            mutableState.value = IndexState.Failed
        } catch (_: SecurityException) {
            mutableState.value = IndexState.Failed
        } catch (_: SQLiteException) {
            mutableState.value = IndexState.Failed
        }
    }

    private suspend fun scanFullIndex(ignored: Set<Path>): Long {
        var fileCount = 0L
        var skipped = 0L
        mutableState.value = IndexState.Scanning(fileCount)
        // The root stamp and every batch commit together.
        database.withTransaction {
            dao.clearEntries()
            dao.clearDirectoryStamps()
            scanner.scan(root, ignored).collect { batch ->
                dao.upsertEntries(batch.entries)
                dao.upsertDirectoryStamps(batch.stamps)
                fileCount += batch.entries.count { !it.isDir }
                skipped += batch.skipped
                mutableState.value = IndexState.Scanning(fileCount)
            }
        }
        return skipped
    }

    private suspend fun preparePinyinIndex() {
        if (preferences.hasPinyinIndex) return
        // M1 already reserved the columns. Backfill existing entries without touching the filesystem.
        database.withTransaction {
            var after = ""
            while (true) {
                val entries = dao.entriesNeedingPinyin(after)
                if (entries.isEmpty()) break
                dao.upsertEntries(entries.mapNotNull { entry ->
                    val pinyin = PinyinConverter.convert(entry.name)
                    if (pinyin.full.isEmpty()) null
                    else entry.copy(pinyinFull = pinyin.full, pinyinInitials = pinyin.initials)
                })
                after = entries.last().path
            }
        }
        preferences.recordPinyinIndex()
    }

    private suspend fun scanIncremental(
        stamps: List<DirectoryStampEntity>,
        ignored: Set<Path>,
        previousRules: Set<String>,
        currentRules: Set<String>,
    ): Long {
        val stampByPath = stamps.associate { Paths.get(it.path) to it.lastModified }
        val childrenByParent = stampByPath.keys.groupBy { it.parent }
        val forceRescan = commonStorageDirectories.mapTo(HashSet(), root::resolve)
        (previousRules - currentRules).mapTo(forceRescan) { root.resolve(it).parent }
        database.withTransaction {
            for (path in currentRules - previousRules) removeDirectory(root.resolve(path))
        }

        val pending = ArrayDeque<Path>()
        pending.add(root)
        var skipped = 0L
        while (pending.isNotEmpty()) {
            val directory = pending.removeLast()
            if (directory != root && isIgnoredDirectory(root.relativize(directory), ignored)) continue
            try {
                val current = readDirectoryStamp(directory)
                when {
                    current == null && directory == root -> throw IOException("Storage root is unavailable")
                    current == null -> database.withTransaction { removeDirectory(directory) }
                    needsDirectoryScan(stampByPath[directory], current, directory in forceRescan) ->
                        pending.addAll(scanChangedDirectory(directory, ignored))
                    else -> pending.addAll(childrenByParent[directory].orEmpty())
                }
            } catch (exception: IOException) {
                if (directory == root) throw exception
                // Preserve the previous index when a directory is temporarily unreadable.
                dao.upsertDirectoryStamps(listOf(DirectoryStampEntity(directory.toString(), UNSCANNED_DIRECTORY)))
                skipped++
            } catch (exception: SecurityException) {
                if (directory == root) throw exception
                dao.upsertDirectoryStamps(listOf(DirectoryStampEntity(directory.toString(), UNSCANNED_DIRECTORY)))
                skipped++
            }
        }
        return skipped
    }

    private suspend fun scanChangedDirectory(directory: Path, ignored: Set<Path>): List<Path> =
        database.withTransaction {
            val path = directory.toString()
            val stale = dao.indexedChildren(path).associateBy { it.path }.toMutableMap()
            val directories = mutableListOf<Path>()
            var hasStamp = false
            scanner.scanDirectory(root, directory, ignored).collect { batch ->
                for (entry in batch.entries) {
                    if (entry.path == path) continue
                    val old = stale.remove(entry.path)
                    if (old?.isDir == true && !entry.isDir) removeDirectory(Paths.get(entry.path))
                    if (entry.isDir) directories.add(Paths.get(entry.path))
                }
                dao.upsertEntries(batch.entries)
                dao.upsertDirectoryStamps(batch.stamps)
                hasStamp = hasStamp || batch.stamps.isNotEmpty()
            }
            if (!hasStamp) throw IOException("Directory changed during the scan")
            val removedFiles = mutableListOf<String>()
            for (entry in stale.values) {
                if (entry.isDir) removeDirectory(Paths.get(entry.path))
                else removedFiles.add(entry.path)
            }
            removedFiles.chunked(500).forEach { dao.removeEntries(it) }
            dao.insertMissingDirectoryStamps(
                directories.map { DirectoryStampEntity(it.toString(), UNSCANNED_DIRECTORY) },
            )
            directories
        }

    private suspend fun removeDirectory(directory: Path) {
        val path = directory.toString()
        val prefix = path + File.separatorChar
        // This upper bound matches the separator-delimited subtree in SQLite's binary order.
        val end = path + (File.separatorChar + 1)
        dao.removeSubtreeEntries(path, prefix, end)
        dao.removeSubtreeStamps(path, prefix, end)
    }
}
