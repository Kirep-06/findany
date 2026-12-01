package com.findany.app.data.repository

import android.content.Context
import android.net.Uri
import com.findany.app.data.db.AppDatabase
import com.findany.app.data.db.BookmarkEntity
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.db.searchTokens
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.fileExtension
import com.findany.app.data.shizuku.ShizukuClient
import com.findany.app.data.shizuku.ShizukuFileRelay
import com.findany.app.data.shizuku.ShizukuWhitelist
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext

internal data class PathResult(
    val entries: List<FileEntryEntity>,
    val directory: File? = null,
)

internal class FileSearchRepository(
    database: AppDatabase,
    root: File,
    private val chat: ShizukuClient,
    private val whitelist: ShizukuWhitelist,
    private val relay: ShizukuFileRelay,
) {
    private val paths = StoragePaths(root)
    private val safeUris = SafeUriHelper(root)
    private val dao = database.fileDao()

    val indexChanges = database.invalidationTracker.createFlow("file_entries").combine(chat.searchScopeChanges) { _, _ -> Unit }
    val fileCount = dao.observeFileCount()
    val bookmarks = dao.observeBookmarks()

    suspend fun searchNames(tokens: List<String>, category: Int?, modifiedSince: Long?, extensions: String?): List<FileEntryEntity> {
        val scope = chat.searchScope
        val entries = dao.searchFileNames(tokens, category, modifiedSince, extensions, scope != null)
        return if (scope != null && scope != chat.searchScope) {
            dao.searchFileNames(tokens, category, modifiedSince, extensions, includeShizuku = false)
        } else entries
    }

    suspend fun searchDocuments(query: String, extensions: String? = null) =
        searchNames(searchTokens(query), category = null, modifiedSince = null, extensions = extensions)

    suspend fun indexedExtensions(): List<String> {
        val scope = chat.searchScope
        val extensions = dao.indexedExtensions(scope != null)
        return if (scope != null && scope != chat.searchScope) dao.indexedExtensions(false) else extensions
    }

    suspend fun indexedChatFile(path: Path): FileEntryEntity? {
        val scope = chat.searchScope ?: return null
        if (scope.rootFor(path) == null) return null
        return dao.entryByPath(path.toString(), SHIZUKU_SOURCE)?.takeIf { !it.isDir && scope == chat.searchScope }
    }

    suspend fun resolveDirectory(input: String): File? = withContext(Dispatchers.IO) {
        val chatPath = whitelist.pathForInput(input)
        if (chatPath != null) {
            val scope = chat.searchScope ?: return@withContext null
            if (scope.rootFor(chatPath, isDirectory = true) == null) return@withContext null
            val entry = dao.entryByPath(chatPath.toString(), SHIZUKU_SOURCE)
            return@withContext chatPath.toFile().takeIf { entry?.isDir == true && scope == chat.searchScope }
        }
        paths.resolveInput(input)?.takeIf { !whitelist.isAppData(it.toPath()) && it.isDirectory }
    }

    suspend fun removeMissingFile(entry: FileEntryEntity) {
        dao.removeFile(entry.path, entry.sourceType, entry.lastModified, entry.size)
    }

    suspend fun searchPath(
        input: String,
        category: Int?,
        modifiedSince: Long?,
        matchesExtension: ((String) -> Boolean)?,
    ): PathResult? =
        withContext(Dispatchers.IO) {
            fun matches(entry: FileEntryEntity): Boolean =
                entry.isDir || ((category == null || entry.category == category) &&
                    (modifiedSince == null || entry.lastModified >= modifiedSince) &&
                    matchesExtension?.invoke(entry.extension) != false)

            val chatPath = whitelist.pathForInput(input)
            if (chatPath != null) {
                val scope = chat.searchScope ?: return@withContext null
                val entry = dao.entryByPath(chatPath.toString(), SHIZUKU_SOURCE) ?: return@withContext null
                if (scope.rootFor(chatPath, entry.isDir) == null || scope != chat.searchScope) return@withContext null
                if (!entry.isDir) return@withContext PathResult(listOf(entry).filter {
                    matchesExtension?.invoke(it.extension) != false
                })
                val entries = dao.indexedChildren(entry.path, SHIZUKU_SOURCE).filter(::matches)
                if (scope != chat.searchScope) return@withContext null
                return@withContext PathResult(entries.sortedWith(directoryOrder), directory = chatPath.toFile())
            }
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
                        if (matches(item)) add(item)
                    }
                }
            }
            PathResult(entries.sortedWith(directoryOrder), directory = file)
        }

    suspend fun listSubdirectories(input: String): Pair<File, List<File>>? = withContext(Dispatchers.IO) {
        val target = if (input.isBlank()) paths.resolveInput("/") else paths.resolveInput(input)
        val directory = target?.takeIf { !whitelist.isAppData(it.toPath()) && it.isDirectory }
            ?: return@withContext null
        val context = coroutineContext
        val children = buildList {
            Files.newDirectoryStream(directory.toPath()).use { stream ->
                for (child in stream) {
                    context.ensureActive()
                    val name = child.fileName?.toString() ?: continue
                    if (name.startsWith('.')) continue
                    if (whitelist.isAppData(child)) continue
                    val attrs = try {
                        Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    } catch (_: IOException) {
                        continue
                    } catch (_: SecurityException) {
                        continue
                    }
                    if (attrs.isDirectory) add(child.toFile())
                }
            }
        }.sortedBy { it.name.lowercase() }
        directory to children
    }

    suspend fun setBookmark(directory: File, name: String, saved: Boolean) {
        if (saved) dao.saveBookmark(BookmarkEntity(directory.path, name))
        else dao.removeBookmark(directory.path)
    }

    suspend fun uriForAction(context: Context, entry: FileEntryEntity): Uri? = withContext(Dispatchers.IO) {
        val uri = safeUris.uriForEntry(context, entry) { relay.copy(it) }
        if (uri == null && entry.sourceType == LOCAL_SOURCE) {
            val file = paths.resolveFile(entry.path) ?: return@withContext null
            if (Files.notExists(file.toPath())) removeMissingFile(entry)
        }
        uri
    }

    fun relativePath(path: String): String = paths.relativePath(path)

    private fun readEntry(path: Path): FileEntryEntity? {
        if (whitelist.isAppData(path)) return null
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
