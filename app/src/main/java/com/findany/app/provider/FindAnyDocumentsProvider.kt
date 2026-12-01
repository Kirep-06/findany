package com.findany.app.provider

import android.content.ContentResolver
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import androidx.annotation.StringRes
import com.findany.app.FindAnyApp
import com.findany.app.R
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.indexer.fileExtension
import com.findany.app.ui.hasStorageAccess
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class FindAnyDocumentsProvider : DocumentsProvider() {
    private val app get() = requireNotNull(context).applicationContext as FindAnyApp
    private val container get() = app.container
    private val ids by lazy { DocumentIds(container.storageRoot) }

    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: rootColumns).apply {
            newRow()
                .add(Root.COLUMN_ROOT_ID, rootId)
                .add(Root.COLUMN_DOCUMENT_ID, rootId)
                .add(Root.COLUMN_TITLE, app.getString(R.string.app_name))
                .add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_SEARCH or Root.FLAG_SUPPORTS_RECENTS)
                .add(Root.COLUMN_ICON, R.drawable.ic_findany_mark)
                .add(Root.COLUMN_MIME_TYPES, "*/*")
                .add(Root.COLUMN_QUERY_ARGS, supportedSearchArgs.joinToString("\n"))
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cursor = documentCursor(projection)
        if (documentId == rootId) {
            cursor.addDirectory(rootId, app.getString(R.string.app_name))
        } else if (documentId.startsWith(DocumentIds.chatPrefix)) {
            requireStorageAccess()
            cursor.addChatFile(documentId, runBlocking(Dispatchers.IO) { indexedChatFile(documentId) })
        } else {
            val shortcut = Shortcut.entries.firstOrNull { it.id == documentId }
            if (shortcut != null) {
                cursor.addDirectory(shortcut.id, app.getString(shortcut.label))
            } else {
                requireStorageAccess()
                val file = ids.resolve(documentId, ignoredPaths()) ?: throw FileNotFoundException("Document unavailable")
                cursor.addFile(documentId, file)
            }
        }
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cursor = documentCursor(projection)
        if (parentDocumentId == rootId) {
            for (shortcut in Shortcut.entries) cursor.addDirectory(shortcut.id, app.getString(shortcut.label))
            return indexedFiles(cursor, refresh = true, limit = recentLimit)
        }
        val shortcut = Shortcut.entries.firstOrNull { it.id == parentDocumentId }
        if (shortcut == Shortcut.Recent) return indexedFiles(cursor, limit = recentLimit)
        if (!hasStorageAccess(app)) return cursor
        val ignored = ignoredPaths()
        val directory = if (shortcut == null) {
            ids.resolve(parentDocumentId, ignored)?.takeIf(File::isDirectory)
                ?: throw FileNotFoundException("Directory unavailable")
        } else {
            ids.resolve("${DocumentIds.pathPrefix}${shortcut.relative}", ignored)?.takeIf(File::isDirectory)
                ?: return cursor
        }
        try {
            val relative = container.storageRoot.canonicalFile.toPath().relativize(directory.toPath())
            // Build child IDs from the configured root so they are stable even if the root has an alias.
            val indexedDirectory = container.storageRoot.toPath().resolve(relative)
            Files.newDirectoryStream(directory.toPath()).use { children ->
                for (child in children) {
                    val id = ids.idFor(indexedDirectory.resolve(child.fileName).toFile()) ?: continue
                    val file = ids.resolve(id, ignored) ?: continue
                    cursor.addFile(id, file)
                }
            }
        } catch (_: IOException) {
            throw FileNotFoundException("Directory unavailable")
        } catch (_: DirectoryIteratorException) {
            throw FileNotFoundException("Directory unavailable")
        }
        return cursor
    }

    override fun querySearchDocuments(rootId: String, query: String, projection: Array<out String>?): Cursor {
        checkRoot(rootId)
        return indexedFiles(documentCursor(projection), query = query, refresh = true)
    }

    override fun querySearchDocuments(rootId: String, projection: Array<out String>?, queryArgs: Bundle): Cursor {
        checkRoot(rootId)
        val cursor = documentCursor(projection)
        cursor.extras = Bundle().apply {
            putStringArray(ContentResolver.EXTRA_HONORED_ARGS, supportedSearchArgs.filter(queryArgs::containsKey).toTypedArray())
        }
        val query = queryArgs.getString(DocumentsContract.QUERY_ARG_DISPLAY_NAME).orEmpty()
        val mime = PickerMimeFilter.fromIntentType(null, queryArgs.getStringArray(DocumentsContract.QUERY_ARG_MIME_TYPES))
        return indexedFiles(cursor, query = query, mime = mime, refresh = true)
    }

    override fun queryRecentDocuments(rootId: String, projection: Array<out String>?): Cursor {
        checkRoot(rootId)
        return indexedFiles(documentCursor(projection), limit = recentLimit)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        requireReadOnlyDocumentMode(mode)
        signal?.throwIfCanceled()
        requireStorageAccess()
        val file = if (documentId.startsWith(DocumentIds.chatPrefix)) {
            runBlocking(Dispatchers.IO) {
                val entry = indexedChatFile(documentId)
                container.shizukuRelay.copy(entry) { signal?.throwIfCanceled() }
                    ?: throw FileNotFoundException("Chat file unavailable")
            }
        } else ids.openableFile(documentId, ignoredPaths())
        signal?.throwIfCanceled()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun indexedFiles(
        cursor: MatrixCursor,
        query: String = "",
        mime: PickerMimeFilter? = null,
        refresh: Boolean = false,
        limit: Int = 200,
    ): Cursor {
        if (!hasStorageAccess(app)) return cursor
        if (refresh) container.refreshChatDirectories()
        try {
            runBlocking(Dispatchers.IO) {
                if (refresh) container.indexManager.refreshCommonDirectories()
                val repository = container.searchRepository
                val extensions = mime?.let {
                    val matches = repository.indexedExtensions().filter { mime.matches(it) }
                    if (matches.isEmpty()) "" else matches.joinToString("/", prefix = "/", postfix = "/")
                }
                val ignored = ignoredPaths()
                var count = 0
                for (entry in repository.searchDocuments(query, extensions)) {
                    if (entry.sourceType == SHIZUKU_SOURCE) {
                        if (container.shizuku.searchScope?.filePath(entry.path) == null) continue
                        if (query.isBlank() && entry.size <= 0L) continue
                        val id = ids.chatIdFor(Paths.get(entry.path)) ?: continue
                        cursor.addChatFile(id, entry)
                        if (++count == limit) break
                        continue
                    }
                    val indexedFile = File(entry.path)
                    val id = ids.idFor(indexedFile) ?: continue
                    val file = ids.resolve(id, ignored)?.takeIf(File::isFile)
                    if (file != null) {
                        if (query.isBlank() && file.length() <= 0L) continue
                        cursor.addFile(id, file)
                        if (++count == limit) break
                    } else if (Files.notExists(indexedFile.toPath(), NOFOLLOW_LINKS)) {
                        repository.removeMissingFile(entry)
                    }
                }
            }
        } catch (_: SQLiteException) {
            // The picker can still display the virtual shortcuts if the index is unavailable.
        } catch (_: SecurityException) {
            // Access may change while a previously indexed file is being checked.
        }
        return cursor
    }

    private fun ignoredPaths(): Set<Path> = container.indexManager.ignoredDirectories.value.mapTo(HashSet()) { Paths.get(it) }

    private suspend fun indexedChatFile(id: String): FileEntryEntity {
        val path = ids.chatPath(id) ?: throw FileNotFoundException("Invalid chat document ID")
        return try {
            container.searchRepository.indexedChatFile(path) ?: throw FileNotFoundException("Chat document unavailable")
        } catch (_: SQLiteException) {
            throw FileNotFoundException("Chat document unavailable")
        }
    }

    private fun requireStorageAccess() {
        if (!hasStorageAccess(app)) throw FileNotFoundException("Storage access unavailable")
    }

    private fun checkRoot(id: String) {
        if (id != rootId) throw FileNotFoundException("Unknown root")
    }

    private fun documentCursor(projection: Array<out String>?) = MatrixCursor(projection ?: documentColumns)

    private fun MatrixCursor.addDirectory(id: String, name: String) {
        newRow().add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, name)
            .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
            .add(Document.COLUMN_FLAGS, 0)
    }

    private fun MatrixCursor.addFile(id: String, file: File) {
        val directory = file.isDirectory
        newRow().add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, file.name)
            .add(Document.COLUMN_MIME_TYPE, if (directory) Document.MIME_TYPE_DIR else fileMimeType(fileExtension(file.name)))
            .add(Document.COLUMN_FLAGS, 0)
            .add(Document.COLUMN_SIZE, if (directory) null else file.length())
            .add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
    }

    private fun MatrixCursor.addChatFile(id: String, entry: FileEntryEntity) {
        newRow().add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, entry.name)
            .add(Document.COLUMN_MIME_TYPE, fileMimeType(entry.extension))
            .add(Document.COLUMN_FLAGS, 0)
            .add(Document.COLUMN_SIZE, entry.size)
            .add(Document.COLUMN_LAST_MODIFIED, entry.lastModified)
    }

    private enum class Shortcut(val id: String, @StringRes val label: Int, val relative: String? = null) {
        Recent("recent", R.string.documents_recent),
        WeChat("wechat", R.string.documents_wechat, "Download/WeiXin"),
        Downloads("downloads", R.string.documents_downloads, "Download"),
        Documents("documents", R.string.filter_documents, "Documents"),
    }

    private companion object {
        const val rootId = "findany"
        const val recentLimit = 64
        val supportedSearchArgs = listOf(DocumentsContract.QUERY_ARG_DISPLAY_NAME, DocumentsContract.QUERY_ARG_MIME_TYPES)
        val rootColumns = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS,
            Root.COLUMN_ICON, Root.COLUMN_MIME_TYPES, Root.COLUMN_QUERY_ARGS,
        )
        val documentColumns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
    }
}
