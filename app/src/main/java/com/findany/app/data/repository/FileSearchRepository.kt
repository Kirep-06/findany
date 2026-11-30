package com.findany.app.data.repository

import android.content.Context
import android.net.Uri
import com.findany.app.data.db.AppDatabase
import com.findany.app.data.db.BookmarkEntity
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.searchTokens
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.commonStorageDirectories
import com.findany.app.data.indexer.fileExtension
import com.findany.app.provider.SafeUriHelper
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
    private val safeUris = SafeUriHelper(root)
    private val dao = database.fileDao()

    val indexChanges = database.invalidationTracker.createFlow("file_entries")
    val fileCount = dao.observeFileCount()
    val bookmarks = dao.observeBookmarks()

    suspend fun searchNames(tokens: List<String>, category: Int?, modifiedSince: Long?, extensions: String?) =
        dao.searchFileNames(tokens, category, modifiedSince, extensions)

    suspend fun searchDocuments(query: String, extensions: String? = null) =
        searchNames(searchTokens(query), category = null, modifiedSince = null, extensions = extensions)

    suspend fun indexedExtensions() = dao.indexedExtensions()

    suspend fun resolveDirectory(input: String): File? = withContext(Dispatchers.IO) {
        paths.resolveInput(input)?.takeIf { it.isDirectory }
    }

    suspend fun removeMissingFile(entry: FileEntryEntity) {
        dao.removeFile(entry.path, entry.lastModified, entry.size)
    }

    suspend fun searchPath(
        input: String,
        category: Int?,
        modifiedSince: Long?,
        matchesExtension: ((String) -> Boolean)?,
    ): PathResult? =
        withContext(Dispatchers.IO) {
            val file = paths.resolveInput(input) ?: return@withContext null
            val entry = readEntry(file.toPath()) ?: return@withContext null
            if (!entry.isDir) {
                return@withContext PathResult(listOf(entry).filter { matchesExtension?.invoke(it.extension) != false })
            }

            val context = coroutineContext
            val entries = buildList {
                Files.newDirectoryStream(file.toPath()).use { children ->
                    for (child in children) {
                        context.ensureActive()
                        val item = readEntry(child) ?: continue
                        if (item.isDir || ((category == null || item.category == category) &&
                                (modifiedSince == null || item.lastModified >= modifiedSince) &&
                                matchesExtension?.invoke(item.extension) != false)) {
                            add(item)
                        }
                    }
                }
            }
            PathResult(entries.sortedWith(directoryOrder), directory = file)
        }

    suspend fun existingShortcuts(): List<BookmarkEntity> = withContext(Dispatchers.IO) {
        commonStorageDirectories.mapNotNull { relative ->
            val file = paths.resolveInput("/$relative") ?: return@mapNotNull null
            if (file.isDirectory) BookmarkEntity(file.path, relative) else null
        }
    }

    suspend fun setBookmark(directory: File, name: String, saved: Boolean) {
        if (saved) dao.saveBookmark(BookmarkEntity(directory.path, name))
        else dao.removeBookmark(directory.path)
    }

    suspend fun uriForAction(context: Context, entry: FileEntryEntity): Uri? = withContext(Dispatchers.IO) {
        val uri = safeUris.uriForFile(context, File(entry.path))
        if (uri == null) {
            val file = paths.resolveFile(entry.path) ?: return@withContext null
            if (Files.notExists(file.toPath())) dao.removeFile(entry.path, entry.lastModified, entry.size)
        }
        uri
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
        val directoryOrder = compareByDescending<FileEntryEntity> { it.isDir }
            .thenByDescending { it.lastModified }.thenBy { it.path }
    }
}
