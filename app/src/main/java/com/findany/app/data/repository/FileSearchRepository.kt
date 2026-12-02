package com.findany.app.data.repository

import android.content.Context
import android.net.Uri
import com.findany.app.data.db.AppDatabase
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.fileExtension
import com.findany.app.data.indexer.toIgnoredPaths
import com.findany.app.data.search.ParsedSearchQuery
import com.findany.app.data.search.SearchOptions
import com.findany.app.data.shizuku.ShizukuClient
import com.findany.app.data.shizuku.ShizukuFileRelay
import com.findany.app.data.shizuku.ShizukuRelayCache
import com.findany.app.data.shizuku.ShizukuWhitelist
import com.findany.app.provider.SafeUriHelper
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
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
    private val ignoredDirectories: StateFlow<Set<String>>,
) {
    private val paths = StoragePaths(root)
    private val safeUris = SafeUriHelper(root)
    private val dao = database.fileDao()

    val indexChanges = database.invalidationTracker.createFlow("file_entries").combine(chat.searchScopeChanges) { _, _ -> Unit }
    val fileCount = dao.observeFileCount()
    val appDirectoryIndexed = dao.observeAppDirectoryIndex()

    suspend fun searchNames(parsed: ParsedSearchQuery, options: SearchOptions, extensions: String?): List<FileEntryEntity> {
        val scope = chat.searchScope
        val entries = dao.searchFileNames(parsed, options, extensions, scope != null)
        return if (scope != null && scope != chat.searchScope) {
            dao.searchFileNames(parsed, options, extensions, includeShizuku = false)
        } else entries
    }

    suspend fun indexedExtensions(): List<String> {
        val scope = chat.searchScope
        val extensions = dao.indexedExtensions(scope != null)
        return if (scope != null && scope != chat.searchScope) dao.indexedExtensions(false) else extensions
    }

    suspend fun resolveSelectedDirectory(file: File): File? =
        withContext(Dispatchers.IO) { paths.resolveSelectedDirectory(file) }

    fun isIgnored(entry: FileEntryEntity, ignored: Set<Path>): Boolean =
        if (entry.sourceType == LOCAL_SOURCE) isIgnored(File(entry.path), entry.isDir, ignored)
        else isUserIgnored(File(entry.path), ignored)

    fun isIgnored(file: File, directory: Boolean, ignored: Set<Path>): Boolean =
        paths.isIgnored(file, directory, ignored)

    fun isIgnoredDirectory(file: File, ignored: Set<Path>): Boolean =
        if (whitelist.isAppData(file.toPath())) isUserIgnored(file, ignored)
        else isIgnored(file, directory = true, ignored)

    private fun isUserIgnored(file: File, ignored: Set<Path>): Boolean =
        ignored.isNotEmpty() && paths.relativeSegments(file)?.let { relative -> ignored.any(relative::startsWith) } == true

    fun isCurrentlyIgnored(entry: FileEntryEntity): Boolean =
        isIgnored(entry, ignoredDirectories.value.toIgnoredPaths())

    private suspend fun removeMissingFile(entry: FileEntryEntity) {
        dao.removeFile(entry.path, entry.sourceType, entry.lastModified, entry.size)
    }

    suspend fun searchPath(
        input: String,
        options: SearchOptions,
        matchesExtension: ((String) -> Boolean)?,
        allowTrim: Boolean,
    ): PathResult? =
        withContext(Dispatchers.IO) {
            fun matches(entry: FileEntryEntity) = options.matchesPathEntry(entry, matchesExtension)
            val order = options.pathOrder()

            val scope = chat.searchScope
            val (file, chatEntry) = resolvePathText(input, allowTrim) { candidate ->
                val chatPath = whitelist.pathForInput(candidate)
                if (chatPath == null) {
                    paths.resolveInput(candidate)?.takeIf(File::exists)?.let { it to null }
                } else if (scope != null) {
                    dao.entryByPath(chatPath.toString(), SHIZUKU_SOURCE)?.let { chatPath.toFile() to it }
                } else null
            } ?: return@withContext null

            val ignored = ignoredDirectories.value.toIgnoredPaths()
            if (chatEntry != null) {
                val entry = chatEntry
                if (scope?.rootFor(file.toPath(), entry.isDir) == null ||
                    scope != chat.searchScope || isIgnored(entry, ignored)
                ) return@withContext null
                if (!entry.isDir) return@withContext PathResult(listOf(entry).filter(::matches))
                val entries = if (matches(entry)) {
                    dao.indexedChildren(entry.path, SHIZUKU_SOURCE)
                        .filter { !isIgnored(it, ignored) && matches(it) }.sortedWith(order)
                } else emptyList()
                if (scope != chat.searchScope) return@withContext null
                return@withContext PathResult(entries, directory = file)
            }
            val entry = readEntry(file, ignored) ?: return@withContext null
            if (!entry.isDir) {
                return@withContext PathResult(listOf(entry).filter(::matches))
            }
            if (!matches(entry)) return@withContext PathResult(emptyList(), directory = file)

            val context = coroutineContext
            val entries = buildList {
                Files.newDirectoryStream(file.toPath()).use { children ->
                    for (child in children) {
                        context.ensureActive()
                        if (Files.isSymbolicLink(child)) continue
                        val item = readEntry(child.toFile(), ignored) ?: continue
                        if (matches(item)) add(item)
                    }
                }
            }
            PathResult(entries.sortedWith(order), directory = file)
        }

    suspend fun listSubdirectories(selection: File?): Pair<File, List<File>>? = withContext(Dispatchers.IO) {
        val directory = (selection?.let { paths.resolveSelectedDirectory(it) }
            ?: if (selection == null) paths.resolveInput("/") else null)
            ?: return@withContext null
        val context = coroutineContext
        val children = buildList {
            Files.newDirectoryStream(directory.toPath()).use { stream ->
                for (child in stream) {
                    context.ensureActive()
                    if (paths.isIgnored(child.toFile(), directory = true, emptySet())) continue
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

    suspend fun uriForAction(
        context: Context,
        entry: FileEntryEntity,
        batch: ShizukuRelayCache.Batch? = null,
    ): Uri? = withContext(Dispatchers.IO) {
        if (isCurrentlyIgnored(entry)) return@withContext null
        val uri = safeUris.uriForEntry(context, entry, allowLocal = {
            !paths.isIgnored(it, directory = false, ignoredDirectories.value.toIgnoredPaths())
        }) { file -> batch?.let { relay.copy(file, it) } }
        if (isCurrentlyIgnored(entry)) return@withContext null
        if (uri == null && entry.sourceType == LOCAL_SOURCE) {
            val file = paths.resolveFile(entry.path) ?: return@withContext null
            if (Files.notExists(file.toPath())) removeMissingFile(entry)
        }
        uri
    }

    fun relativePath(path: String): String = paths.relativePath(path)

    private fun readEntry(file: File, ignored: Set<Path>): FileEntryEntity? {
        val (resolved, attributes) = paths.readSearchItem(file, ignored) ?: return null
        val path = resolved.toPath()
        val name = path.fileName.toString()
        val extension = if (attributes.isDirectory) "" else fileExtension(name)
        return FileEntryEntity(
            path.toString(), name, name.lowercase(), path.parent.toString(), extension,
            FileCategory.fromExtension(extension).code, attributes.size(),
            attributes.lastModifiedTime().toMillis(), attributes.isDirectory,
        )
    }
}
