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
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.IndexManager
import com.findany.app.data.indexer.toIgnoredPaths
import com.findany.app.data.repository.FileSearchRepository
import com.findany.app.data.search.SearchOptions
import com.findany.app.data.search.SearchQueryParser
import com.findany.app.data.search.SearchSort
import com.findany.app.data.search.SearchSource
import com.findany.app.data.shizuku.RelayQuotaException
import com.findany.app.data.shizuku.ShizukuRelayCache
import com.findany.app.data.shizuku.ShizukuStatus
import com.findany.app.provider.PickerMimeFilter
import com.findany.app.provider.PickerPolicy
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class SearchFilter(@StringRes val label: Int, val category: FileCategory? = null) {
    All(R.string.filter_all),
    Documents(R.string.filter_documents, FileCategory.DOCUMENT),
    Images(R.string.filter_images, FileCategory.IMAGE),
    Videos(R.string.filter_videos, FileCategory.VIDEO),
    Apk(R.string.filter_apk, FileCategory.APK),
    Audio(R.string.filter_audio, FileCategory.AUDIO),
    Archives(R.string.filter_archives, FileCategory.ARCHIVE),
    RequestedType(R.string.filter_requested_type),
    Recent(R.string.filter_recent), // Retained for saved state from before time had its own filter.
}

internal enum class SearchTime(@StringRes val label: Int, val hours: Int? = null) {
    AnyTime(R.string.filter_any_time),
    LastDay(R.string.filter_recent, 24),
    LastWeek(R.string.filter_last_week, 7 * 24),
}

internal data class SearchFilters(
    val type: SearchFilter,
    val time: SearchTime,
    val source: SearchSource,
    val sort: SearchSort,
)

internal data class SearchResults(
    val query: String,
    val filters: SearchFilters,
    val entries: List<FileEntryEntity> = emptyList(),
    val includeTokens: List<String> = emptyList(),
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
    init {
        if (savedState.get<SearchFilter>("filter") == SearchFilter.Recent) {
            savedState["filter"] = SearchFilter.All
            savedState["timeFilter"] = SearchTime.LastDay
        }
    }

    val query = savedState.getStateFlow("query", "")
    private val navigationPath = savedState.getStateFlow<String?>("navigationPath", null)
    val filter = savedState.getStateFlow(
        "filter",
        if (pickerMime == null) SearchFilter.All else SearchFilter.RequestedType,
    )
    val timeFilter = savedState.getStateFlow("timeFilter", SearchTime.AnyTime)
    val sortOrder = savedState.getStateFlow("sortOrder", SearchSort.Modified)
    val pickerCategory = pickerMime?.category()?.let { category ->
        SearchFilter.entries.firstOrNull { it.category == category }
    }
    val indexState = indexManager.state
    val lastScanTime = indexManager.lastScanTime
    val ignoredDirectories = indexManager.ignoredDirectories
    val shizukuEnabled = indexManager.shizukuEnabled
    val shizukuDirectories = indexManager.shizukuDirectories
    val shizukuStatus = indexManager.shizukuStatus
    val sourceFilterAvailable = combine(shizukuEnabled, shizukuStatus) { enabled, status ->
        enabled && status == ShizukuStatus.Ready
    }.flatMapLatest { ready ->
        if (ready) flowOf(true) else repository.appDirectoryIndexed
    }.stateIn(viewModelScope, Sharing, false)
    private val selectedSource = savedState.getStateFlow("sourceFilter", SearchSource.All)
    val sourceFilter = combine(selectedSource, sourceFilterAvailable) { source, available ->
        if (available) source else SearchSource.All
    }.stateIn(viewModelScope, Sharing, SearchSource.All)
    val fileCount = repository.fileCount.stateIn(viewModelScope, Sharing, 0L)

    private val extensions = repository.indexChanges.map {
        if (pickerMime == null) null else storageOperation {
            val indexed = repository.indexedExtensions()
            withContext(Dispatchers.Default) { pickerMime.indexedExtensionQuery(indexed) }
        }
    }

    val results = combine(query, filter, timeFilter, sourceFilter, sortOrder) { input, type, time, source, sort ->
        input to SearchFilters(type, time, source, sort)
    }.combine(extensions) { (input, filters), allowed ->
        Triple(input, filters, allowed)
    }.combine(navigationPath) { request, exact -> request to exact }
        .combine(ignoredDirectories) { search, _ -> search }
        .flatMapLatest { (request, exact) ->
            val (input, filters, allowed) = request
            flow {
                if (input.isNotBlank()) delay(60)
                emit(search(input, filters, pickerMime, allowed, allowTrim = input != exact))
            }
        }
        .combine(ignoredDirectories) { result, rules ->
            val ignored = rules.toIgnoredPaths()
            val directory = result.directory
            if (directory != null && repository.isIgnoredDirectory(directory, ignored)) {
                result.copy(directory = null, entries = emptyList(), focusedPath = null, error = R.string.path_unavailable)
            } else {
                val visible = result.entries.filterNot { repository.isIgnored(it, ignored) }
                val focusedPath = result.focusedPath?.takeIf { path -> visible.any { it.path == path } }
                result.copy(entries = visible, focusedPath = focusedPath)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), null)

    private val selectedFiles = MutableStateFlow<List<FileEntryEntity>>(emptyList())
    val selection = selectedFiles.asStateFlow()
    private var refreshJob: Job? = null

    init {
        viewModelScope.launch {
            ignoredDirectories.collect { rules ->
                val ignored = rules.toIgnoredPaths()
                selectedFiles.update { entries -> entries.filterNot { repository.isIgnored(it, ignored) } }
            }
        }
    }

    fun setQuery(input: String) {
        savedState["navigationPath"] = null
        savedState["query"] = input
    }

    fun navigateTo(path: String) {
        savedState["navigationPath"] = path
        savedState["query"] = path
    }

    fun setFilter(selected: SearchFilter) {
        savedState["filter"] = selected
    }

    fun setTimeFilter(selected: SearchTime) {
        savedState["timeFilter"] = selected
    }

    fun setSourceFilter(selected: SearchSource) {
        savedState["sourceFilter"] = selected
    }

    fun setSortOrder(selected: SearchSort) {
        savedState["sortOrder"] = selected
    }

    fun relativePath(path: String): String = repository.relativePath(path)

    fun toggleFile(entry: FileEntryEntity): Boolean {
        if (repository.isCurrentlyIgnored(entry)) return true
        selectedFiles.value = PickerPolicy.toggleSelection(selectedFiles.value, entry) ?: return false
        return true
    }

    fun removeSelections(paths: Set<String>) {
        selectedFiles.value = selectedFiles.value.filterNot { it.path in paths }
    }

    fun refreshIndex() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch { indexManager.refresh() }
    }

    suspend fun addIgnoredDirectory(selection: File): Boolean =
        storageOperation {
            val directory = repository.resolveSelectedDirectory(selection) ?: return@storageOperation false
            val relative = relativePath(directory.path).trimStart('/')
            if (relative.isEmpty()) return@storageOperation false
            indexManager.setDirectoryIgnored(relative, true)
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

    suspend fun listSubdirectories(selection: File?): Pair<File, List<File>>? =
        storageOperation { repository.listSubdirectories(selection) }

    suspend fun uriForAction(context: Context, entry: FileEntryEntity, batch: ShizukuRelayCache.Batch? = null): Uri? =
        storageOperation { repository.uriForAction(context, entry, batch) }
            ?.takeUnless { repository.isCurrentlyIgnored(entry) }

    private suspend fun search(
        input: String,
        filters: SearchFilters,
        mime: PickerMimeFilter?,
        allowed: String?,
        allowTrim: Boolean,
    ): SearchResults {
        val started = TimeSource.Monotonic.markNow()
        val options = SearchOptions(
            category = filters.type.category?.code,
            modifiedSince = filters.time.hours?.let { System.currentTimeMillis() - it.hours.inWholeMilliseconds },
            source = filters.source,
            sort = filters.sort,
        )
        val result = storageOperation {
            indexManager.correctTsCategories()
            if (input.startsWith('/') || (allowTrim && input.firstOrNull { !it.isWhitespace() } == '/')) {
                val path = repository.searchPath(input, options, mime?.let { filter -> { filter.matches(it) } }, allowTrim)
                if (path == null) SearchResults(input, filters, error = R.string.path_unavailable)
                else SearchResults(
                    input, filters, path.entries, directory = path.directory,
                    focusedPath = path.entries.singleOrNull()?.path.takeIf { path.directory == null },
                )
            } else if (mime == null || allowed != null) {
                val parsed = withContext(Dispatchers.Default) { SearchQueryParser.parse(input) }
                SearchResults(input, filters, repository.searchNames(parsed, options, allowed), parsed.includeTokens)
            } else null
        } ?: SearchResults(input, filters, error = R.string.search_unavailable)
        return result.copy(elapsedMs = started.elapsedNow().inWholeMilliseconds)
    }

    private suspend fun <T> storageOperation(block: suspend () -> T): T? = try {
        block()
    } catch (error: RelayQuotaException) {
        throw error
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
