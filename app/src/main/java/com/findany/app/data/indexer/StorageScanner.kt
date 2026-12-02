package com.findany.app.data.indexer

import com.findany.app.data.db.DirectoryStampEntity
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.IndexedFileMetadata
import com.findany.app.data.db.LOCAL_SOURCE
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn

private const val BATCH_SIZE = 500
internal const val UNSCANNED_DIRECTORY = Long.MIN_VALUE
private val ignoredAndroidDirectories = setOf("data", "obb", "media")
internal val commonStorageDirectories = listOf("Download", "Download/WeiXin", "Documents", "DCIM/Screenshots")

internal fun isIgnoredDirectory(relativePath: Path, userIgnored: Set<Path> = emptySet()): Boolean {
    return relativePath.any { it.toString().startsWith('.') } ||
        (relativePath.nameCount >= 2 &&
            relativePath.getName(0).toString().equals("Android", ignoreCase = true) &&
            relativePath.getName(1).toString().lowercase() in ignoredAndroidDirectories) ||
        userIgnored.any { relativePath.startsWith(it) }
}

internal fun Set<String>.toIgnoredPaths(): Set<Path> {
    if (isEmpty()) return emptySet()
    return mapNotNullTo(HashSet()) { value ->
        try {
            Paths.get(value).normalize().takeIf {
                it.root == null && it.toString().isNotEmpty() && it.getName(0).toString() != ".."
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

internal fun isIgnoredStorageItem(relative: Path, directory: Boolean, ignored: Set<Path>): Boolean =
    ignored.any { relative.startsWith(it) } ||
        (if (directory) relative else relative.parent)?.let { isIgnoredDirectory(it) } == true

internal fun needsDirectoryScan(saved: Long?, current: Long, forced: Boolean): Boolean =
    forced || saved == null || saved == UNSCANNED_DIRECTORY || saved != current

internal fun readDirectoryStamp(directory: Path): Long? = try {
    Files.readAttributes(directory, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        .takeIf { it.isDirectory }?.lastModifiedTime()?.toMillis()
} catch (_: NoSuchFileException) {
    null
}

internal fun indexedEntry(path: Path, size: Long, modified: Long, directory: Boolean, source: Int = LOCAL_SOURCE): FileEntryEntity {
    val name = path.fileName.toString()
    val extension = if (directory) "" else fileExtension(name)
    val pinyin = PinyinConverter.convert(name)
    return FileEntryEntity(
        path = path.toString(),
        name = name,
        nameLower = name.lowercase(),
        parentPath = path.parent.toString(),
        extension = extension,
        category = FileCategory.fromExtension(extension).code,
        size = if (directory) 0 else size,
        lastModified = modified,
        isDir = directory,
        pinyinFull = pinyin.full,
        pinyinInitials = pinyin.initials,
        sourceType = source,
    )
}

internal data class ScanBatch(
    val entries: List<FileEntryEntity>,
    val stamps: List<DirectoryStampEntity>,
    val skipped: Long,
)

internal sealed interface LocalFileCheck {
    data object Gone : LocalFileCheck
    data class Present(val metadata: IndexedFileMetadata) : LocalFileCheck
}

internal class StorageScanner {
    fun checkLocalFile(root: Path, canonicalRoot: Path, file: Path, ignored: Set<Path>): LocalFileCheck? {
        if (file == root || !file.startsWith(root) || file.normalize() != file) return null
        val relative = root.relativize(file)
        if (isIgnoredStorageItem(relative, directory = false, ignored)) return null
        return try {
            val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attributes.isRegularFile || file.toRealPath() != canonicalRoot.resolve(relative)) LocalFileCheck.Gone
            else LocalFileCheck.Present(IndexedFileMetadata(
                file.toString(), attributes.size(), attributes.lastModifiedTime().toMillis(),
            ))
        } catch (_: NoSuchFileException) {
            LocalFileCheck.Gone
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    fun scan(root: Path, ignored: Set<Path> = emptySet()) = scan(root, root, Int.MAX_VALUE, ignored)

    fun scanCommonDirectory(root: Path, relativePath: String, ignored: Set<Path> = emptySet()) =
        scanDirectory(root, root.resolve(relativePath), ignored)

    fun scanDirectory(root: Path, directory: Path, ignored: Set<Path>) = scan(root, directory, 1, ignored)

    private fun scan(root: Path, start: Path, maxDepth: Int, ignored: Set<Path>) = channelFlow {
        val context = coroutineContext
        val failedDirectories = mutableSetOf<Path>()
        var entries = ArrayList<FileEntryEntity>(BATCH_SIZE)
        var stamps = ArrayList<DirectoryStampEntity>()
        var skipped = 0L

        fun sendBatch() {
            if (entries.isEmpty() && stamps.isEmpty() && skipped == 0L) return
            trySendBlocking(ScanBatch(entries, stamps, skipped)).getOrThrow()
            entries = ArrayList(BATCH_SIZE)
            stamps = ArrayList()
            skipped = 0
        }

        fun addEntry(path: Path, attributes: BasicFileAttributes) {
            entries.add(indexedEntry(path, attributes.size(), attributes.lastModifiedTime().toMillis(), attributes.isDirectory))
            if (entries.size == BATCH_SIZE) sendBatch()
        }

        if (start != root) {
            if (isIgnoredDirectory(root.relativize(start), ignored)) return@channelFlow
            // Check every component so a linked parent cannot redirect a quick scan.
            if (!isReachableDirectory(root, start)) return@channelFlow
        }
        if (readDirectoryStamp(start) == null) throw IOException("Storage root is unavailable")
        val visitStamps = ArrayDeque<Long>()
        Files.walkFileTree(start, emptySet(), maxDepth, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                context.ensureActive()
                if (dir != root && isIgnoredDirectory(root.relativize(dir), ignored)) {
                    return FileVisitResult.SKIP_SUBTREE
                }
                visitStamps.addLast(attrs.lastModifiedTime().toMillis())
                if (dir != root) addEntry(dir, attrs)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                context.ensureActive()
                if (file == start) throw IOException("Storage path is not a traversable directory")
                if ((attrs.isRegularFile || attrs.isDirectory) &&
                    !isIgnoredStorageItem(root.relativize(file), attrs.isDirectory, ignored)
                ) {
                    addEntry(file, attrs)
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                context.ensureActive()
                if (file == start) throw exc
                if (!isIgnoredDirectory(root.relativize(file), ignored)) {
                    if (maxDepth == 1) throw exc
                    failedDirectories.add(file.parent)
                    skipped++
                }
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                context.ensureActive()
                val stamp = visitStamps.removeLast()
                if (exc != null) {
                    if (dir == start) throw exc
                    skipped++
                }
                val completed = exc == null && !failedDirectories.remove(dir)
                stamps.add(DirectoryStampEntity(dir.toString(), if (completed) stamp else UNSCANNED_DIRECTORY))
                if (stamps.size == BATCH_SIZE) sendBatch()
                return FileVisitResult.CONTINUE
            }
        })
        sendBatch()
    }.buffer(1).flowOn(Dispatchers.IO)
}

internal fun isReachableDirectory(root: Path, target: Path): Boolean {
    if (!target.startsWith(root) || target.normalize() != target) return false
    var directory = root
    for (part in root.relativize(target)) {
        directory = directory.resolve(part)
        if (readDirectoryStamp(directory) == null) return false
    }
    return true
}
