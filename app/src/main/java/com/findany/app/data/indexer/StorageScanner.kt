package com.findany.app.data.indexer

import com.findany.app.data.db.DirectoryStampEntity
import com.findany.app.data.db.FileEntryEntity
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn

private const val BATCH_SIZE = 500
private val ignoredAndroidDirectories = setOf("data", "obb", "media")
internal val commonStorageDirectories = listOf("Download", "Download/WeiXin", "Documents", "DCIM/Screenshots")

internal fun isIgnoredDirectory(relativePath: Path): Boolean {
    return relativePath.any { it.toString().startsWith('.') } ||
        (relativePath.nameCount >= 2 &&
            relativePath.getName(0).toString().equals("Android", ignoreCase = true) &&
            relativePath.getName(1).toString().lowercase() in ignoredAndroidDirectories)
}

internal data class ScanBatch(
    val entries: List<FileEntryEntity>,
    val stamps: List<DirectoryStampEntity>,
    val skipped: Long,
)

internal class StorageScanner {
    fun scan(root: Path) = scan(root, root, Int.MAX_VALUE)

    fun scanCommonDirectory(root: Path, relativePath: String) = scan(root, root.resolve(relativePath), 1)

    private fun scan(root: Path, start: Path, maxDepth: Int) = channelFlow {
        val context = coroutineContext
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
            val isDir = attributes.isDirectory
            val name = path.fileName.toString()
            val extension = if (isDir) "" else fileExtension(name)
            entries.add(
                FileEntryEntity(
                    path = path.toString(),
                    name = name,
                    nameLower = name.lowercase(),
                    parentPath = path.parent.toString(),
                    extension = extension,
                    category = FileCategory.fromExtension(extension).code,
                    size = if (isDir) 0 else attributes.size(),
                    lastModified = attributes.lastModifiedTime().toMillis(),
                    isDir = isDir,
                ),
            )
            if (entries.size == BATCH_SIZE) sendBatch()
        }

        if (start != root) {
            // Check every component so a linked parent cannot redirect a quick scan.
            var directory = root
            for (part in root.relativize(start)) {
                directory = directory.resolve(part)
                if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return@channelFlow
            }
        }
        if (!Files.isDirectory(start)) throw IOException("Storage root is unavailable")
        Files.walkFileTree(start, emptySet(), maxDepth, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                context.ensureActive()
                if (dir != root && isIgnoredDirectory(root.relativize(dir))) {
                    return FileVisitResult.SKIP_SUBTREE
                }
                stamps.add(DirectoryStampEntity(dir.toString(), attrs.lastModifiedTime().toMillis()))
                if (dir != root) addEntry(dir, attrs)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                context.ensureActive()
                if (file == start) throw IOException("Storage path is not a traversable directory")
                if (attrs.isRegularFile) addEntry(file, attrs)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                context.ensureActive()
                if (file == start) throw exc
                if (!isIgnoredDirectory(root.relativize(file))) skipped++
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                context.ensureActive()
                if (exc != null) {
                    if (dir == start) throw exc
                    skipped++
                }
                return FileVisitResult.CONTINUE
            }
        })
        sendBatch()
    }.buffer(1).flowOn(Dispatchers.IO)
}
