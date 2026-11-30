package com.findany.app.ui

import android.database.sqlite.SQLiteException
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.findany.app.R
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.searchTokens
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.IndexManager
import com.findany.app.data.indexer.IndexState
import com.findany.app.data.repository.FileSearchRepository
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal enum class SearchFilter(@StringRes val label: Int, val category: FileCategory? = null) {
    All(R.string.filter_all),
    Recent(R.string.filter_recent),
    Documents(R.string.filter_documents, FileCategory.DOCUMENT),
    Images(R.string.filter_images, FileCategory.IMAGE),
    Videos(R.string.filter_videos, FileCategory.VIDEO),
    Apk(R.string.filter_apk, FileCategory.APK),
    Archives(R.string.filter_archives, FileCategory.ARCHIVE),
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
) : ViewModel() {
    val query = savedState.getStateFlow("query", "")
    val filter = savedState.getStateFlow("filter", SearchFilter.All)
    val indexState = indexManager.state
    val fileCount = repository.fileCount.stateIn(viewModelScope, Sharing, 0L)
    val bookmarks = repository.bookmarks.stateIn(viewModelScope, Sharing, emptyList())

    val shortcuts = indexState.map { it is IndexState.Ready }.distinctUntilChanged().map {
        storageOperation { repository.existingShortcuts() }.orEmpty()
    }.stateIn(viewModelScope, Sharing, emptyList())

    val results = combine(query, filter, repository.indexChanges) { input, selected, _ ->
        input to selected
    }.flatMapLatest { (input, selected) ->
        flow {
            if (input.isNotBlank()) delay(60)
            emit(search(input, selected))
        }
    }.stateIn(viewModelScope, Sharing, null)

    private var refreshJob: Job? = null

    fun setQuery(input: String) {
        savedState["query"] = input
    }

    fun setFilter(selected: SearchFilter) {
        savedState["filter"] = selected
    }

    fun relativePath(path: String): String = repository.relativePath(path)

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

    suspend fun fileForAction(entry: FileEntryEntity): File? = storageOperation { repository.fileForAction(entry) }

    private suspend fun search(input: String, selected: SearchFilter): SearchResults {
        val started = TimeSource.Monotonic.markNow()
        val category = selected.category?.code
        val since = if (selected == SearchFilter.Recent) {
            System.currentTimeMillis() - 24.hours.inWholeMilliseconds
        } else null
        val isPath = input.startsWith('/')
        val result = storageOperation {
            if (isPath) {
                val path = repository.searchPath(input, category, since)
                if (path == null) SearchResults(input, selected, error = R.string.path_unavailable)
                else SearchResults(
                    input, selected, path.entries, directory = path.directory,
                    focusedPath = path.entries.singleOrNull()?.path.takeIf { path.directory == null },
                )
            } else {
                val tokens = searchTokens(input)
                SearchResults(input, selected, repository.searchNames(tokens, category, since), tokens)
            }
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
