package com.findany.app.ui

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.findany.app.R
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.searchTokens
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.IndexManager
import com.findany.app.data.indexer.isIgnoredDirectory
import com.findany.app.data.repository.FileSearchRepository
import com.findany.app.provider.PickerMimeFilter
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Paths
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class SearchFilter(@StringRes val label: Int, val category: FileCategory? = null) {
    All(R.string.filter_all),
    Recent(R.string.filter_recent),
    Documents(R.string.filter_documents, FileCategory.DOCUMENT),
    Images(R.string.filter_images, FileCategory.IMAGE),
    Videos(R.string.filter_videos, FileCategory.VIDEO),
    Apk(R.string.filter_apk, FileCategory.APK),
    Archives(R.string.filter_archives, FileCategory.ARCHIVE),
    RequestedType(R.string.filter_requested_type),
}

internal data class SearchResults(
    val query: String,
    val filter: SearchFilter,
    val entries: List<FileEntryEntity> = emptyList(),
    val tokens: List<String> = emptyList(),
    val directory: File? = null,
    val focusedPath: String? = null,
    val elapsedMs: Long? = null,
    @StringRes val error: Int? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal class SearchViewModel(
    private val repository: FileSearchRepository,
    private val indexManager: IndexManager,
    private val savedState: SavedStateHandle,
    val pickerMime: PickerMimeFilter? = null,
) : ViewModel() {
    val query = savedState.getStateFlow("query", "")
    val filter = savedState.getStateFlow(
        "filter",
        if (pickerMime == null) SearchFilter.All else SearchFilter.RequestedType,
    )
    val pickerCategory = pickerMime?.category()?.let { category ->
        SearchFilter.entries.firstOrNull { it.category == category }
    }
    val indexState = indexManager.state
    val lastScanTime = indexManager.lastScanTime
    val ignoredDirectories = indexManager.ignoredDirectories
    val shizukuEnabled = indexManager.shizukuEnabled
    val shizukuDirectories = indexManager.shizukuDirectories
    val shizukuStatus = indexManager.shizukuStatus
    val fileCount = repository.fileCount.stateIn(viewModelScope, Sharing, 0L)
    val bookmarks = repository.bookmarks.stateIn(viewModelScope, Sharing, emptyList())

    val results = filter.flatMapLatest { selected ->
        val mime = pickerMime.takeIf { selected == SearchFilter.RequestedType }
        val extensions = repository.indexChanges.map {
            if (mime == null) null else {
                storageOperation {
                    val indexed = repository.indexedExtensions()
                    withContext(Dispatchers.Default) {
                        // A slash cannot appear in a filename extension.
                        val matches = indexed.filter { mime.matches(it) }
                        if (matches.isEmpty()) "" else matches.joinToString("/", prefix = "/", postfix = "/")
                    }
                }
            }
        }
        combine(query, extensions) { input, allowed -> input to allowed }
            .flatMapLatest { (input, allowed) ->
                flow {
                    if (input.isNotBlank()) delay(60)
                    emit(search(input, selected, mime, allowed))
                }
            }
    }.stateIn(viewModelScope, Sharing, null)

    private val selectedFiles = MutableStateFlow<List<FileEntryEntity>>(emptyList())
    val selection = selectedFiles.asStateFlow()
    private var refreshJob: Job? = null

    fun setQuery(input: String) {
        savedState["query"] = input
    }

    fun setFilter(selected: SearchFilter) {
        savedState["filter"] = selected
    }

    fun relativePath(path: String): String = repository.relativePath(path)

    fun toggleFile(entry: FileEntryEntity) {
        val selected = selectedFiles.value
        selectedFiles.value = if (selected.any { it.path == entry.path }) {
            selected.filterNot { it.path == entry.path }
        } else selected + entry
    }

    fun removeSelections(paths: Set<String>) {
        selectedFiles.value = selectedFiles.value.filterNot { it.path in paths }
    }

    fun refreshIndex() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch { indexManager.refresh() }
    }

    fun setBookmark(directory: File, saved: Boolean, fallbackName: String, onError: () -> Unit) {
        viewModelScope.launch {
            val updated = storageOperation {
                repository.setBookmark(directory, directory.name.ifEmpty { fallbackName }, saved)
            }
            if (updated == null) onError()
        }
    }

    suspend fun addDirectory(input: String, bookmark: Boolean, fallbackName: String): Boolean =
        storageOperation {
            val directory = repository.resolveDirectory(input.trim()) ?: return@storageOperation false
            val relative = relativePath(directory.path).trimStart('/')
            if (bookmark) {
                repository.setBookmark(directory, directory.name.takeIf { relative.isNotEmpty() } ?: fallbackName, true)
            } else {
                if (relative.isEmpty() || isIgnoredDirectory(Paths.get(relative))) return@storageOperation false
                viewModelScope.launch { indexManager.setDirectoryIgnored(relative, true) }
            }
            true
        } ?: false

    fun removeIgnoredDirectory(relative: String) {
        viewModelScope.launch { indexManager.setDirectoryIgnored(relative, false) }
    }

    fun setShizukuEnabled(enabled: Boolean) {
        viewModelScope.launch { indexManager.setShizukuEnabled(enabled) }
    }

    fun requestShizukuPermission() {
        viewModelScope.launch {
            if (!shizukuEnabled.value) indexManager.setShizukuEnabled(true)
            indexManager.requestShizukuPermission()
        }
    }

    fun setShizukuScanAll(enabled: Boolean) {
        viewModelScope.launch { indexManager.setShizukuScanAll(enabled) }
    }

    fun setShizukuPreset(id: String, enabled: Boolean) {
        viewModelScope.launch { indexManager.setShizukuPreset(id, enabled) }
    }

    fun setShizukuCustomRoot(path: String, enabled: Boolean) {
        viewModelScope.launch { indexManager.setShizukuCustomRoot(path, enabled) }
    }

    fun refreshShizukuStatus() = indexManager.refreshShizukuStatus()

    suspend fun listSubdirectories(path: String): Pair<File, List<File>>? =
        storageOperation { repository.listSubdirectories(path) }

    suspend fun uriForAction(context: Context, entry: FileEntryEntity): Uri? =
        storageOperation { repository.uriForAction(context, entry) }

    private suspend fun search(
        input: String,
        selected: SearchFilter,
        mime: PickerMimeFilter?,
        allowed: String?,
    ): SearchResults {
        val started = TimeSource.Monotonic.markNow()
        val category = selected.category?.code
        val since = if (selected == SearchFilter.Recent) {
            System.currentTimeMillis() - 24.hours.inWholeMilliseconds
        } else null
        val isPath = input.startsWith('/')
        val result = storageOperation {
            if (isPath) {
                val path = repository.searchPath(input, category, since, mime?.let { filter -> { filter.matches(it) } })
                if (path == null) SearchResults(input, selected, error = R.string.path_unavailable)
                else SearchResults(
                    input, selected, path.entries, directory = path.directory,
                    focusedPath = path.entries.singleOrNull()?.path.takeIf { path.directory == null },
                )
            } else if (mime == null || allowed != null) {
                val tokens = searchTokens(input)
                SearchResults(input, selected, repository.searchNames(tokens, category, since, allowed), tokens)
            } else null
        } ?: SearchResults(input, selected, error = R.string.search_unavailable)
        return result.copy(elapsedMs = started.elapsedNow().inWholeMilliseconds)
    }

    private suspend fun <T> storageOperation(block: suspend () -> T): T? = try {
        block()
    } catch (_: IOException) {
        null
    } catch (_: DirectoryIteratorException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: SQLiteException) {
        null
    }

    private companion object {
        val Sharing = SharingStarted.WhileSubscribed(5_000)
    }
}
