package com.findany.app.data.indexer

import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.db.ShizukuScanDao
import com.findany.app.data.db.ShizukuScanEntry
import com.findany.app.data.shizuku.ChatFile
import com.findany.app.data.shizuku.ChatScanResult
import com.findany.app.data.shizuku.ShizukuWhitelist
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ShizukuScopeChanged : CancellationException("App directory scan scope changed")

internal suspend fun whileShizukuScopeCurrent(
    changes: Flow<Pair<ShizukuWhitelist?, Boolean>>,
    scope: ShizukuWhitelist,
    scan: suspend () -> Unit,
) {
    try {
        coroutineScope {
            val scanScope = this
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                changes.first { (current, accessible) -> current != scope || !accessible }
                scanScope.cancel(ShizukuScopeChanged())
            }
            try {
                ensureActive()
                scan()
            } finally {
                watcher.cancel()
            }
        }
    } catch (_: ShizukuScopeChanged) {
        currentCoroutineContext().ensureActive()
    }
}

internal suspend fun stageShizukuSnapshot(
    dao: ShizukuScanDao,
    roots: List<Path>,
    scan: suspend (Path, suspend (List<ChatFile>) -> Unit) -> ChatScanResult,
    commit: suspend (String, Map<Path, Set<Path>>) -> Unit,
) {
    // The index mutex serializes refreshes, so any existing staged rows are from an interrupted process.
    dao.clear()
    val scanId = UUID.randomUUID().toString()
    var needsCleanup = false
    try {
        val coverage = roots.associateWith { root ->
            scan(root) { batch ->
                needsCleanup = true
                dao.stage(batch.map { file ->
                    val entry = indexedEntry(Paths.get(file.path), file.size, file.lastModified, file.isDir, SHIZUKU_SOURCE)
                    ShizukuScanEntry(scanId, entry)
                })
            }.unverified
        }
        currentCoroutineContext().ensureActive()
        commit(scanId, coverage)
        needsCleanup = false
    } finally {
        if (needsCleanup) withContext(NonCancellable) { dao.discard(scanId) }
    }
}

// Called in the same transaction for all roots of a refresh.
internal suspend fun mergeShizukuSnapshot(dao: ShizukuScanDao, scanId: String, coverage: Map<Path, Set<Path>>) {
    // Mark changes first so SQLite can insert directly from staging without copying the full result.
    dao.markChanged(scanId)
    dao.mergeEntries(scanId)
    for ((root, unverified) in coverage) {
        if (root in unverified) continue
        val separator = File.separatorChar
        val afterSeparator = separator + 1
        val protectedRanges = unverified.asSequence()
            .filter { path -> generateSequence(path.parent, Path::getParent).none { it in unverified } }
            .flatMap { path ->
                // Protect the path itself and its descendants. A sibling such as
                // "private-copy" can sort between "private" and "private/".
                sequenceOf(path.toString() to "$path\u0000", "$path$separator" to "$path$afterSeparator")
            }
            // SQLite BINARY orders UTF-8 bytes, including non-BMP file names.
            .sortedBy { (start, _) -> start.toByteArray(Charsets.UTF_8).toString(Charsets.ISO_8859_1) }
        var start = "$root$separator"
        var exactRoot: String? = root.toString()
        for ((protectedStart, protectedEnd) in protectedRanges) {
            dao.removeMissing(exactRoot, start, protectedStart, scanId)
            exactRoot = null
            start = protectedEnd
        }
        dao.removeMissing(exactRoot, start, "$root$afterSeparator", scanId)
    }
    dao.discard(scanId)
}
