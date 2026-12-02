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
import com.findany.app.data.db.DocumentPageKey
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.indexer.fileExtension
import com.findany.app.data.indexer.toIgnoredPaths
import com.findany.app.data.search.searchWords
import com.findany.app.data.shizuku.ShizukuWhitelist
import com.findany.app.ui.hasStorageAccess
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

internal const val findAnyRootId = "findany"

internal suspend fun fillDocumentResults(
    limit: Int,
    load: suspend (DocumentPageKey?, Int) -> List<FileEntryEntity>,
    issue: suspend (FileEntryEntity) -> Boolean,
) {
    val pageSize = 128
    val issuedPaths = HashSet<String>()
    var after: DocumentPageKey? = null
    repeat(16) {
        val page = load(after, pageSize)
        for (entry in page) {
            if (entry.path !in issuedPaths && issue(entry)) {
                issuedPaths.add(entry.path)
                if (issuedPaths.size >= limit) return
            }
        }
        if (page.size < pageSize) return
        val last = page.last()
        after = DocumentPageKey(last.lastModified, last.path)
    }
}

class FindAnyDocumentsProvider : DocumentsProvider() {
    private val app get() = requireNotNull(context).applicationContext as FindAnyApp
    private val container get() = app.container
    private val ids by lazy { DocumentIds(container.storageRoot) }
    private val grants by lazy { DocumentGrants(app) }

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
        } else if (documentId.startsWith(DocumentGrants.prefix)) {
            val grant = resolveGrant(documentId)
            runBlocking(Dispatchers.IO) {
                withValidatedFile(grant) { file, _, _ -> cursor.addFile(documentId, file, grant.identity) }
            }
        } else {
            val shortcut = Shortcut.entries.firstOrNull { it.id == documentId }
            if (shortcut != null) {
                cursor.addDirectory(shortcut.id, app.getString(shortcut.label))
            } else {
                requireStorageAccess()
                val file = ids.resolveDirectory(documentId, ignoredPaths())
                    ?: throw FileNotFoundException("Document unavailable, select the file again")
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
            return indexedFiles(cursor, limit = recentLimit)
        }
        val shortcut = Shortcut.entries.firstOrNull { it.id == parentDocumentId }
        if (shortcut == Shortcut.Recent) return indexedFiles(cursor, limit = recentLimit)
        if (!hasStorageAccess(app)) return cursor
        val ignored = ignoredPaths()
        val directoryId = shortcut?.let { "${DocumentIds.directoryPrefix}${it.relative}" } ?: parentDocumentId
        val directory = ids.resolveDirectory(directoryId, ignored)
            ?: if (shortcut != null) return cursor else throw FileNotFoundException("Directory unavailable")
        try {
            val relative = container.storageRoot.canonicalFile.toPath().relativize(directory.toPath())
            // Build relative paths from the configured root even when the root has an alias.
            val indexedDirectory = container.storageRoot.toPath().resolve(relative)
            Files.newDirectoryStream(directory.toPath()).use { children ->
                for (child in children) {
                    val childPath = ids.relativeFor(indexedDirectory.resolve(child.fileName).toFile()) ?: continue
                    val file = ids.resolveLocal(childPath, ignored) ?: continue
                    if (file.isDirectory) cursor.addFile("${DocumentIds.directoryPrefix}$childPath", file)
                    else cursor.issueLocalFile(childPath, file)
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
        return indexedFiles(documentCursor(projection), query = query)
    }

    override fun querySearchDocuments(rootId: String, projection: Array<out String>?, queryArgs: Bundle): Cursor {
        checkRoot(rootId)
        val cursor = documentCursor(projection)
        cursor.extras = Bundle().apply {
            putStringArray(ContentResolver.EXTRA_HONORED_ARGS, supportedSearchArgs.filter(queryArgs::containsKey).toTypedArray())
        }
        val query = queryArgs.getString(DocumentsContract.QUERY_ARG_DISPLAY_NAME).orEmpty()
        val mime = PickerMimeFilter.fromIntentType(null, queryArgs.getStringArray(DocumentsContract.QUERY_ARG_MIME_TYPES))
        return indexedFiles(cursor, query = query, mime = mime)
    }

    override fun queryRecentDocuments(rootId: String, projection: Array<out String>?): Cursor {
        checkRoot(rootId)
        return indexedFiles(documentCursor(projection), limit = recentLimit)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        requireReadOnlyDocumentMode(mode)
        signal?.throwIfCanceled()
        val grant = resolveGrant(documentId)
        return runBlocking(Dispatchers.IO) {
            if (!grant.shizuku) {
                withValidatedFile(grant) { _, descriptor, _ ->
                    signal?.throwIfCanceled()
                    ParcelFileDescriptor.dup(descriptor.fileDescriptor)
                }
            } else {
                container.relayCache.beginBatch(listOf(grant.identity.size)).use { batch ->
                    val (copy, scope) = withValidatedFile(grant) { file, descriptor, scope ->
                        val chatScope = requireNotNull(scope)
                        val copy = container.shizukuRelay.copyFrom(
                            file.toPath(), descriptor, grant.identity.size,
                            validateSource = { grant.verify(documentIdentity(descriptor, file.path, shizuku = true)) },
                            batch = batch,
                        ) {
                            signal?.throwIfCanceled()
                            requireChatScope(chatScope)
                        }
                        copy to chatScope
                    }
                    batch.openForDelivery(checkAccess = {
                        signal?.throwIfCanceled()
                        requireStorageAccess()
                        requireChatScope(scope)
                    }) {
                        openLocalDocument(copy)
                    }
                }
            }
        }
    }

    private fun indexedFiles(
        cursor: MatrixCursor,
        query: String = "",
        mime: PickerMimeFilter? = null,
        limit: Int = 200,
    ): Cursor {
        if (!hasStorageAccess(app)) return cursor
        cursor.setNotificationUri(app.contentResolver, container.safIndexUri)
        container.requestIndexRefresh()
        try {
            runBlocking(Dispatchers.IO) {
                val includeShizuku = container.shizuku.searchScope != null
                val extensions = mime?.indexedExtensionQuery(container.fileDao.indexedExtensions(includeShizuku))
                val tokens = searchWords(query).take(5).toList()
                val nonEmpty = query.isBlank()
                fillDocumentResults(limit, load = { after, pageSize ->
                    container.fileDao.documentPage(
                        tokens.getOrNull(0), tokens.getOrNull(1), tokens.getOrNull(2), tokens.getOrNull(3),
                        tokens.getOrNull(4), extensions, includeShizuku, after?.lastModified, after?.path, pageSize,
                    )
                }) { entry ->
                    if (entry.sourceType == SHIZUKU_SOURCE) {
                        cursor.issueChatFile(entry.path, nonEmpty)
                    } else {
                        val relative = ids.relativeFor(File(entry.path)) ?: return@fillDocumentResults false
                        val file = ids.resolveLocal(relative, ignoredPaths())?.takeIf(File::isFile)
                            ?: return@fillDocumentResults false
                        cursor.issueLocalFile(relative, file, nonEmpty)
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

    private fun ignoredPaths(): Set<Path> = container.indexManager.ignoredDirectories.value.toIgnoredPaths()

    private fun resolveGrant(id: String): DocumentGrant {
        requireStorageAccess()
        return grants.requireGrant(id).also {
            if (it.shizuku && !container.relayCache.canRelay(it.identity.size)) throw unavailable()
        }
    }

    private suspend fun <T> withValidatedFile(
        grant: DocumentGrant,
        use: (File, ParcelFileDescriptor, ShizukuWhitelist?) -> T,
    ): T = try {
        val scope = if (grant.shizuku) container.shizuku.currentScope ?: throw unavailable() else null
        val file = if (scope == null) {
            ids.resolveLocal(grant.relativePath, ignoredPaths())?.takeIf(File::isFile)
        } else {
            ids.chatPath(grant.relativePath)?.takeIf { scope.filePath(it.toString()) != null }?.toFile()
        } ?: throw unavailable()
        val descriptor = if (scope == null) openLocalDocument(file) else openChatFile(file, scope)
        descriptor.use {
            val current = if (scope == null) localDocumentIdentity(it, file)
            else documentIdentity(it, file.path, shizuku = true)
            grant.verify(current)
            requireStorageAccess()
            if (scope != null) requireChatScope(scope)
            else if (container.searchRepository.isIgnored(file, directory = false, ignoredPaths())) throw unavailable()
            use(file, it, scope)
        }
    } catch (e: FileNotFoundException) {
        throw e
    } catch (e: IOException) {
        throw unavailable().apply { initCause(e) }
    } catch (e: DirectoryIteratorException) {
        throw unavailable().apply { initCause(e) }
    }

    private suspend fun openChatFile(file: File, scope: ShizukuWhitelist): ParcelFileDescriptor {
        requireChatScope(scope)
        return container.shizuku.openRead(file.path, scope) ?: throw unavailable()
    }

    private fun requireChatScope(scope: ShizukuWhitelist) {
        if (!container.shizuku.canAccess || container.shizuku.currentScope != scope) throw unavailable()
    }

    private fun unavailable() = FileNotFoundException("Document unavailable, select the file again")

    private fun MatrixCursor.issueLocalFile(relative: String, file: File, nonEmpty: Boolean = false): Boolean = try {
        val identity = openLocalDocument(file).use { localDocumentIdentity(it, file) }
        issueFile(relative, file, false, identity, nonEmpty)
    } catch (_: IOException) {
        false
    }

    private suspend fun MatrixCursor.issueChatFile(path: String, nonEmpty: Boolean): Boolean {
        val scope = container.shizuku.searchScope ?: return false
        val file = scope.filePath(path)?.toFile() ?: return false
        val relative = ids.relativeFor(file) ?: return false
        return try {
            val identity = openChatFile(file, scope).use { documentIdentity(it, file.path, shizuku = true) }
            requireChatScope(scope)
            issueFile(relative, file, true, identity, nonEmpty)
        } catch (_: IOException) {
            false
        }
    }

    private fun MatrixCursor.issueFile(
        relative: String,
        file: File,
        shizuku: Boolean,
        identity: DocumentFileIdentity,
        nonEmpty: Boolean,
    ): Boolean {
        if (nonEmpty && identity.size <= 0L) return false
        if (shizuku && !container.relayCache.canRelay(identity.size)) return false
        if (!shizuku && container.searchRepository.isIgnored(file, directory = false, ignoredPaths())) return false
        addFile(grants.issue(relative, shizuku, identity), file, identity)
        return true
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

    private fun MatrixCursor.addFile(id: String, file: File, identity: DocumentFileIdentity? = null) {
        newRow().add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, file.name)
            .add(Document.COLUMN_MIME_TYPE, if (identity == null) Document.MIME_TYPE_DIR else fileMimeType(fileExtension(file.name)))
            .add(Document.COLUMN_FLAGS, 0)
            .add(Document.COLUMN_SIZE, identity?.size)
            .add(Document.COLUMN_LAST_MODIFIED, identity?.modifiedMillis ?: file.lastModified())
    }

    private enum class Shortcut(val id: String, @StringRes val label: Int, val relative: String? = null) {
        Recent("recent", R.string.documents_recent),
        WeChat("wechat", R.string.documents_wechat, "Download/WeiXin"),
        Downloads("downloads", R.string.documents_downloads, "Download"),
        Documents("documents", R.string.filter_documents, "Documents"),
    }

    private companion object {
        const val rootId = findAnyRootId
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
