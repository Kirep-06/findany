package com.findany.app.data.indexer

import android.database.sqlite.SQLiteException
import android.os.SystemClock
import androidx.room.withTransaction
import com.findany.app.data.db.AppDatabase
import com.findany.app.data.db.DirectoryStampEntity
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.IndexedFileMetadata
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.repository.StoragePaths
import com.findany.app.data.shizuku.ShizukuClient
import com.findany.app.data.shizuku.ShizukuRelayCache
import com.findany.app.data.shizuku.ShizukuWhitelist
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Path
import java.nio.file.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
    private val shizuku: ShizukuClient,
    private val relayCache: ShizukuRelayCache,
    private val appScope: CoroutineScope,
    private val hasStorageAccess: () -> Boolean,
    onBackgroundRefreshComplete: () -> Unit,
) {
    private val dao = database.fileDao()
    private val shizukuScanDao = database.shizukuScanDao()
    private val mutex = Mutex()
    private val tsCategoryMutex = Mutex()
    private val shizukuIndexMutex = Mutex()
    private val shizukuSettingsMutex = Mutex()
    private val ignoredSettingsMutex = Mutex()
    private var lastShizukuScan: Long? = null
    private val mutableState = MutableStateFlow<IndexState>(IndexState.Preparing)
    val state = mutableState.asStateFlow()
    val ignoredDirectories = preferences.ignoredDirectories
    val lastScanTime = preferences.lastScanTime
    val shizukuEnabled = preferences.shizukuEnabled
    val shizukuDirectories = preferences.shizukuDirectories
    val shizukuStatus = shizuku.status
    private val backgroundRefresh = IndexRefreshScheduler(
        appScope, SystemClock::elapsedRealtime, ::refreshInBackground, onBackgroundRefreshComplete,
    )

    suspend fun refresh() = coroutineScope {
        launch { refreshShizuku(force = true) }
        withContext(Dispatchers.IO) { mutex.withLock { syncIndex(rebuild = true) } }
    }

    fun requestBackgroundRefresh(mediaPaths: Set<String>? = null, force: Boolean = false) =
        backgroundRefresh.request(mediaPaths, force)

    private suspend fun refreshInBackground(mediaPaths: Set<String>): Boolean = coroutineScope {
        if (!hasStorageAccess()) return@coroutineScope false
        shizuku.refreshStatus()
        val chatRefresh = launch { refreshShizuku() }
        val ready = mutex.withLock {
            syncIndex(rebuild = false, mediaPaths)
            mutableState.value is IndexState.Ready
        }
        chatRefresh.join()
        ready
    }

    suspend fun correctTsCategories() {
        if (preferences.hasCorrectedTsCategories) return
        tsCategoryMutex.withLock {
            if (preferences.hasCorrectedTsCategories) return
            dao.correctTsCategories()
            preferences.recordTsCategoryCorrection()
        }
    }

    fun requestShizukuPermission() = shizuku.requestPermission()

    fun refreshShizukuStatus() = shizuku.refreshStatus()

    suspend fun setShizukuEnabled(enabled: Boolean) = shizukuSettingsMutex.withLock {
        preferences.setShizukuEnabled(enabled)
        if (enabled) {
            shizuku.refreshStatus()
        } else {
            withContext(NonCancellable) {
                cleanShizukuData()
                shizuku.close()
            }
        }
    }

    suspend fun setShizukuScanAll(enabled: Boolean) = updateShizukuDirectories { it.copy(scanAll = enabled) }

    suspend fun setShizukuPreset(id: String, enabled: Boolean) = updateShizukuDirectories {
        it.copy(enabledPresets = if (enabled) it.enabledPresets + id else it.enabledPresets - id)
    }

    suspend fun setShizukuCustomRoot(path: String, enabled: Boolean) = updateShizukuDirectories {
        if (!ShizukuWhitelist.isValidCustomRoot(path)) it
        else it.copy(customRoots = if (enabled) it.customRoots + path else it.customRoots - path)
    }

    private suspend fun updateShizukuDirectories(update: (ShizukuDirectories) -> ShizukuDirectories) =
        shizukuSettingsMutex.withLock {
            val current = shizukuDirectories.value
            val updated = update(current)
            if (updated != current) {
                preferences.setShizukuDirectories(updated)
                withContext(Dispatchers.IO + NonCancellable) { pruneShizukuRelays() }
            }
        }

    suspend fun maintainShizukuCache() = shizukuSettingsMutex.withLock { cleanShizukuData() }

    private suspend fun cleanShizukuData() = withContext(Dispatchers.IO) {
        pruneShizukuRelays()
        if (!shizukuEnabled.value) shizukuIndexMutex.withLock {
            lastShizukuScan = null
            shizuku.markIndexed(null)
            try {
                database.withTransaction {
                    dao.clearEntries(SHIZUKU_SOURCE)
                    shizukuScanDao.clear()
                }
            } catch (_: SQLiteException) {
                // Disabled rows stay hidden and cleanup is retried when the app resumes.
            }
        }
    }

    private fun pruneShizukuRelays() {
        try {
            val scope = shizuku.currentScope
            relayCache.prune { scope?.filePath(it) != null }
        } catch (_: IOException) {
            // Retry cache maintenance on the next app resume.
        } catch (_: DirectoryIteratorException) {
        } catch (_: SecurityException) {
        }
    }

    suspend fun refreshShizuku(force: Boolean = false) = withContext(Dispatchers.IO) {
        shizukuIndexMutex.withLock {
            val whitelist = shizuku.currentScope ?: return@withLock
            if (shizuku.indexedScope.value != whitelist) {
                try {
                    database.withTransaction {
                        var after = ""
                        while (true) {
                            val page = dao.indexedSourcePaths(SHIZUKU_SOURCE, after)
                            if (page.isEmpty()) break
                            val excluded = page.filter { whitelist.indexedPath(it.path, it.isDir) == null }.map { it.path }
                            if (excluded.isNotEmpty()) dao.removeEntries(excluded, SHIZUKU_SOURCE)
                            after = page.last().path
                        }
                    }
                    shizuku.markIndexed(whitelist)
                    lastShizukuScan = null
                } catch (_: SQLiteException) {
                    // Keep rows hidden and retry cleanup on the next refresh.
                    return@withLock
                }
            }
            if (!shizuku.canAccess) return@withLock
            val started = SystemClock.elapsedRealtime()
            if (!force && lastShizukuScan?.let { started - it < 5_000L } == true) return@withLock
            lastShizukuScan = started
            val roots = whitelist.roots.filter(whitelist::shouldWalkRoot)
            if (roots.isEmpty()) return@withLock
            suspend fun checkScope() {
                currentCoroutineContext().ensureActive()
                if (!shizuku.canAccess || shizuku.currentScope != whitelist) throw ShizukuScopeChanged()
            }
            try {
                whileShizukuScopeCurrent(shizuku.configurationChanges, whitelist) {
                    stageShizukuSnapshot(shizukuScanDao, roots, scan = { root, onBatch ->
                        checkScope()
                        shizuku.scan(root, whitelist, onBatch)
                    }) { scanId, coverage ->
                        database.withTransaction {
                            checkScope()
                            mergeShizukuSnapshot(shizukuScanDao, scanId, coverage)
                            checkScope()
                        }
                    }
                }
            } catch (_: IOException) {
                // A truncated scan leaves the last committed index available.
            } catch (_: SQLiteException) {
                // A failed app directory scan leaves public search available.
            }
        }
    }

    suspend fun setDirectoryIgnored(relative: String, ignored: Boolean) {
        ignoredSettingsMutex.withLock {
            val paths = ignoredDirectories.value
            val updated = if (ignored) paths + relative else paths - relative
            if (paths != updated) {
                preferences.setIgnored(updated)
                requestBackgroundRefresh(force = true)
                if (ignored) appScope.launch {
                    shizukuSettingsMutex.withLock { pruneShizukuRelays() }
                }
            }
        }
    }

    suspend fun refreshCommonDirectories() = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                correctTsCategories()
                preparePinyinIndex()
                val ignored = ignoredDirectories.value.toIgnoredPaths()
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

    private suspend fun syncIndex(rebuild: Boolean, mediaPaths: Set<String> = emptySet()) {
        val previousState = mutableState.value
        mutableState.value = IndexState.Preparing
        try {
            correctTsCategories()
            val ignored = ignoredDirectories.value
            val paths = ignored.toIgnoredPaths()
            val stamps = if (rebuild) emptyList() else dao.directoryStamps()
            val skipped = if (stamps.none { it.path == root.toString() }) {
                val filesSkipped = scanFullIndex(paths)
                preferences.recordPinyinIndex()
                preferences.metadataCursor = ""
                filesSkipped
            } else {
                preparePinyinIndex()
                val skippedDirectories = scanIncremental(stamps, paths, preferences.appliedIgnoredDirectories.toIgnoredPaths())
                refreshFileMetadata(paths, mediaPaths)
                skippedDirectories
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
            dao.clearEntries(LOCAL_SOURCE)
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
        previousRules: Set<Path>,
    ): Long {
        val stampByPath = stamps.associate { Paths.get(it.path) to it.lastModified }
        val childrenByParent = stampByPath.keys.groupBy { it.parent }
        val forceRescan = commonStorageDirectories.mapTo(HashSet(), root::resolve)
        (previousRules - ignored).mapTo(forceRescan) { root.resolve(it).parent }
        database.withTransaction {
            val newRules = (ignored - previousRules).map(root::resolve)
            for (path in newRules) removeDirectory(path)
            newRules.map(Path::toString).chunked(500).forEach { dao.removeEntries(it, LOCAL_SOURCE) }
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

    private suspend fun refreshFileMetadata(ignored: Set<Path>, mediaPaths: Set<String>) {
        var page = dao.localMetadataPage(preferences.metadataCursor)
        if (page.isEmpty() && preferences.metadataCursor.isNotEmpty()) page = dao.localMetadataPage("")

        val canonicalRoot = root.toRealPath()
        val storage = StoragePaths(root.toFile())
        val sdcard = Paths.get("/sdcard")
        val candidates = page.associateByTo(LinkedHashMap(), IndexedFileMetadata::path)
        val discovered = mutableListOf<FileEntryEntity>()
        for (path in mediaPaths) {
            currentCoroutineContext().ensureActive()
            val file = File(path)
            val absolute = file.toPath()
            if (!absolute.isAbsolute || absolute.normalize() != absolute) continue
            val relative = if (absolute.startsWith(sdcard)) sdcard.relativize(absolute) else storage.relativeSegments(file)
            val indexed = relative?.let(root::resolve) ?: continue
            if (indexed.toString() in candidates) continue
            val entry = dao.entryByPath(indexed.toString(), LOCAL_SOURCE)
            if (entry == null) {
                val checked = scanner.checkLocalFile(root, canonicalRoot, indexed, ignored) as? LocalFileCheck.Present
                checked?.metadata?.let { discovered.add(indexedEntry(indexed, it.size, it.lastModified, directory = false)) }
            } else if (!entry.isDir) {
                candidates[entry.path] = IndexedFileMetadata(entry.path, entry.size, entry.lastModified)
            }
        }

        val changes = candidates.values.mapNotNull { old ->
            currentCoroutineContext().ensureActive()
            val current = scanner.checkLocalFile(root, canonicalRoot, Paths.get(old.path), ignored)
            current?.takeUnless { it is LocalFileCheck.Present && it.metadata == old }?.let { old to it }
        }
        if (changes.isNotEmpty() || discovered.isNotEmpty()) database.withTransaction {
            if (discovered.isNotEmpty()) dao.upsertEntries(discovered)
            for ((old, current) in changes) {
                when (current) {
                    LocalFileCheck.Gone -> dao.removeFile(old.path, LOCAL_SOURCE, old.lastModified, old.size)
                    is LocalFileCheck.Present -> dao.updateLocalMetadata(old.path, current.metadata.size, current.metadata.lastModified)
                }
            }
        }
        preferences.metadataCursor = page.lastOrNull()?.path.orEmpty()
    }

    private suspend fun scanChangedDirectory(directory: Path, ignored: Set<Path>): List<Path> =
        database.withTransaction {
            val path = directory.toString()
            val stale = dao.indexedChildren(path, LOCAL_SOURCE).associateBy { it.path }.toMutableMap()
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
            removedFiles.chunked(500).forEach { dao.removeEntries(it, LOCAL_SOURCE) }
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
