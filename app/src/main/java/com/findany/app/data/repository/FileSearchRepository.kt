package com.findany.app.data.repository

import com.findany.app.data.db.AppDatabase
import com.findany.app.data.db.BookmarkEntity
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.fileExtension
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class PathResult(
    val entries: List<FileEntryEntity>,
    val directory: File? = null,
)

internal class FileSearchRepository(database: AppDatabase, root: File) {
    private val paths = StoragePaths(root)
    private val dao = database.fileDao()

    val indexChanges = database.invalidationTracker.createFlow("file_entries")
    val fileCount = dao.observeFileCount()
    val bookmarks = dao.observeBookmarks()

    suspend fun searchNames(tokens: List<String>, category: Int?, modifiedSince: Long?) =
        dao.searchFileNames(tokens, category, modifiedSince)

    suspend fun searchPath(input: String, category: Int?, modifiedSince: Long?): PathResult? =
        withContext(Dispatchers.IO) {
            val file = paths.resolveInput(input) ?: return@withContext null
            val entry = readEntry(file.toPath()) ?: return@withContext null
            if (!entry.isDir) return@withContext PathResult(listOf(entry))

            val context = coroutineContext
            val entries = buildList {
                Files.newDirectoryStream(file.toPath()).use { children ->
                    for (child in children) {
                        context.ensureActive()
                        val item = readEntry(child) ?: continue
                        if (item.isDir || ((category == null || item.category == category) &&
                                (modifiedSince == null || item.lastModified >= modifiedSince))) {
                            add(item)
                        }
                    }
                }
            }
            PathResult(entries.sortedWith(directoryOrder), directory = file)
        }

    suspend fun existingShortcuts(): List<BookmarkEntity> = withContext(Dispatchers.IO) {
        defaultDirectories.mapNotNull { relative ->
            val file = paths.resolveInput("/$relative") ?: return@mapNotNull null
            if (file.isDirectory) BookmarkEntity(file.path, relative) else null
        }
    }

    suspend fun setBookmark(directory: File, name: String, saved: Boolean) {
        if (saved) dao.saveBookmark(BookmarkEntity(directory.path, name))
        else dao.removeBookmark(directory.path)
    }

    suspend fun fileForAction(entry: FileEntryEntity): File? = withContext(Dispatchers.IO) {
        val file = paths.resolveFile(entry.path) ?: return@withContext null
        if (Files.isRegularFile(file.toPath()) && Files.isReadable(file.toPath())) return@withContext file
        if (Files.notExists(file.toPath())) dao.removeFile(entry.path, entry.lastModified, entry.size)
        null
    }

    fun relativePath(path: String): String = paths.relativePath(path)

    private fun readEntry(path: Path): FileEntryEntity? {
        val attributes = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if (!attributes.isDirectory && !attributes.isRegularFile) return null
        val name = path.fileName.toString()
        val extension = if (attributes.isDirectory) "" else fileExtension(name)
        return FileEntryEntity(
            path.toString(), name, name.lowercase(), path.parent.toString(), extension,
            FileCategory.fromExtension(extension).code, attributes.size(),
            attributes.lastModifiedTime().toMillis(), attributes.isDirectory,
        )
    }

    private companion object {
        val defaultDirectories = listOf("Download", "Download/WeiXin", "Documents", "DCIM/Screenshots")
        val directoryOrder = compareByDescending<FileEntryEntity> { it.isDir }
            .thenByDescending { it.lastModified }.thenBy { it.path }
    }
}
