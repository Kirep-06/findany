package com.findany.app.ui.screen

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.findany.app.R
import com.findany.app.provider.PickerPolicy
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.indexer.IndexState
import com.findany.app.data.search.SearchSort
import com.findany.app.data.search.SearchSource
import com.findany.app.ui.SearchFilter
import com.findany.app.ui.SearchFilters
import com.findany.app.ui.SearchTime
import com.findany.app.ui.SearchViewModel
import com.findany.app.ui.theme.LocalIndexReadyColors
import com.findany.app.ui.theme.SoftCard
import com.findany.app.ui.theme.SoftIconButton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal data class PickerSelection(
    val allowMultiple: Boolean,
    val returning: Boolean,
    val onFileClick: (FileEntryEntity) -> Unit,
    val onConfirm: () -> Unit,
    val onCancel: () -> Unit,
)

@Composable
internal fun SearchScreen(
    model: SearchViewModel,
    picker: PickerSelection? = null,
    onSettings: (() -> Unit)? = null,
) {
    val query by model.query.collectAsStateWithLifecycle()
    val filter by model.filter.collectAsStateWithLifecycle()
    val time by model.timeFilter.collectAsStateWithLifecycle()
    val source by model.sourceFilter.collectAsStateWithLifecycle()
    val sort by model.sortOrder.collectAsStateWithLifecycle()
    val showSource by model.sourceFilterAvailable.collectAsStateWithLifecycle()
    val filters = SearchFilters(filter, time, source, sort)
    val latest by model.results.collectAsStateWithLifecycle()
    val result = latest?.takeIf { it.query == query && it.filters == filters }
    val indexState by model.indexState.collectAsStateWithLifecycle()
    val indexedCount by model.fileCount.collectAsStateWithLifecycle()
    val selection by model.selection.collectAsStateWithLifecycle()
    val selectedPaths = remember(selection) { selection.mapTo(HashSet()) { it.path } }
    var actionsEntry by remember { mutableStateOf<FileEntryEntity?>(null) }
    val list = rememberLazyListState()
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val directory = result?.directory
    val parent = directory?.parentFile?.takeIf { model.relativePath(directory.path) != "/" }
    val navigate: (String) -> Unit = { path ->
        keyboard?.hide()
        model.navigateTo(path)
    }
    val openFile: (FileEntryEntity) -> Unit = { entry ->
        when {
            picker == null -> scope.launch { launchFileIntent(context, model, entry, share = false) }
            !picker.allowMultiple -> picker.onFileClick(entry)
            else -> {
                val updated = model.toggleFile(entry)
                if (!updated || model.selection.value.size == PickerPolicy.maxSelection) {
                    Toast.makeText(
                        context, context.getString(R.string.picker_selection_limit, PickerPolicy.maxSelection), Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    BackHandler(enabled = query.firstOrNull { !it.isWhitespace() } == '/') { navigate(parent?.path.orEmpty()) }
    BackHandler(enabled = picker?.returning == true) { picker?.onCancel?.invoke() }
    LaunchedEffect(query, filters) { list.scrollToItem(0) }

    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchTopBar(indexState, picker, onSettings?.let { open ->
                {
                    keyboard?.hide()
                    open()
                }
            })
            SearchField(
                value = query,
                onValueChange = model::setQuery,
                onPaste = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    val path = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.text?.toString()
                    if (path != null && path.firstOrNull { !it.isWhitespace() } == '/') {
                        keyboard?.hide()
                        model.setQuery(path)
                    } else {
                        Toast.makeText(context, R.string.search_paste_invalid, Toast.LENGTH_SHORT).show()
                    }
                },
            )
            Column(Modifier.padding(horizontal = 16.dp)) {
                FilterBar(filter, model.pickerCategory, model.pickerMime?.label, model.pickerMime != null, model::setFilter)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SearchOptionMenu(
                        time, SearchTime.entries, SearchTime::label, time != SearchTime.AnyTime, model::setTimeFilter,
                    )
                    SearchOptionMenu(
                        sort, SearchSort.entries, ::sortLabel, sort != SearchSort.Modified, model::setSortOrder,
                    )
                    if (showSource) {
                        SearchOptionMenu(
                            source, SearchSource.entries, ::sourceLabel, source != SearchSource.All, model::setSourceFilter,
                        )
                    }
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (query.isBlank() && sort == SearchSort.Modified && result?.entries?.isNotEmpty() == true) {
                    item(key = "recent") {
                        SoftCard(Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.documents_recent),
                                Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (directory != null) {
                    item(key = "location") {
                        DirectoryHeader(
                            model.relativePath(directory.path),
                            onParent = parent?.let { { navigate(it.path) } },
                        )
                    }
                }
                if (result != null && result.entries.isEmpty()) {
                    val message = when {
                        result.error != null -> result.error
                        directory != null -> R.string.search_empty_directory
                        indexState is IndexState.Ready || query.isNotBlank() -> R.string.search_no_results
                        else -> null
                    }
                    if (message != null) {
                        item(key = "message") {
                            SoftCard(Modifier.fillMaxWidth()) {
                                Text(
                                    stringResource(message),
                                    Modifier.padding(20.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (result != null) {
                    items(result.entries, key = { entry -> entry.path }) { entry ->
                        SearchResultRow(
                            entry = entry,
                            parentPath = model.relativePath(entry.parentPath),
                            includeTokens = result.includeTokens,
                            focused = entry.path == result.focusedPath,
                            checked = if (picker?.allowMultiple == true && !entry.isDir) {
                                entry.path in selectedPaths
                            } else null,
                            enabled = picker?.returning != true,
                            onOpen = { if (entry.isDir) navigate(entry.path) else openFile(entry) },
                            onMore = if (picker == null && !entry.isDir) ({
                                keyboard?.hide()
                                actionsEntry = entry
                            }) else null,
                        )
                    }
                }
            }
            if (picker?.allowMultiple == true) {
                Button(
                    onClick = { picker.onConfirm() },
                    enabled = selection.isNotEmpty() && !picker.returning,
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    shape = CircleShape,
                ) {
                    Text(pluralStringResource(R.plurals.picker_confirm, selection.size, selection.size))
                }
            } else {
                SearchStatusBar(indexState, indexedCount, result?.elapsedMs, model::refreshIndex)
            }
        }
    }

    actionsEntry?.let { entry ->
        FileActionsSheet(
            entry = entry,
            onDismiss = { actionsEntry = null },
            onShare = { scope.launch { launchFileIntent(context, model, entry, share = true) } },
            onCopyPath = { copyPath(context, entry.path) },
            onShowFolder = { navigate(entry.parentPath) },
        )
    }
}

@Composable
private fun SearchTopBar(
    state: IndexState,
    picker: PickerSelection?,
    onSettings: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(if (picker == null) R.string.app_name else R.string.picker_title),
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (picker == null) {
            IndexBadge(state)
        } else {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Text(
                    stringResource(if (picker.allowMultiple) R.string.picker_multiple else R.string.picker_single),
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        if (picker != null) {
            SoftIconButton(onClick = picker.onCancel) {
                Icon(Icons.Default.Clear, stringResource(R.string.picker_cancel), Modifier.size(20.dp))
            }
        }
        if (onSettings != null) {
            SoftIconButton(onClick = onSettings) {
                Icon(Icons.Default.Settings, stringResource(R.string.settings_title), Modifier.size(20.dp))
            }
        }
    }
}

@Composable
internal fun IndexBadge(state: IndexState) {
    val colors = MaterialTheme.colorScheme
    val ready = LocalIndexReadyColors.current
    val badge = when (state) {
        is IndexState.Ready -> ready
        IndexState.Failed -> ready.copy(
            container = colors.errorContainer, content = colors.onErrorContainer, dot = colors.onErrorContainer,
        )
        else -> ready.copy(
            container = colors.primaryContainer, content = colors.onPrimaryContainer, dot = colors.primary,
        )
    }
    Surface(shape = CircleShape, color = badge.container, contentColor = badge.content) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).background(badge.dot, CircleShape))
            Text(stringResource(indexStateLabel(state)), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@StringRes
private fun indexStateLabel(state: IndexState): Int = when (state) {
    IndexState.Preparing -> R.string.search_index_preparing
    is IndexState.Scanning -> R.string.search_index_scanning
    is IndexState.Ready -> R.string.index_ready
    IndexState.Failed -> R.string.search_index_failed
}

@Composable
private fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    onPaste: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val window = LocalWindowInfo.current
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = MaterialTheme.colorScheme
    val textStyle = MaterialTheme.typography.bodyLarge
    LaunchedEffect(Unit) {
        if (value.startsWith('/')) return@LaunchedEffect
        snapshotFlow { window.isWindowFocused }.first { it }
        focus.requestFocus()
        withFrameNanos { }
        keyboard?.show()
    }

    SoftCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = CircleShape,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.focusRequester(focus),
            singleLine = true,
            textStyle = textStyle.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            decorationBox = { field ->
                Row(
                    Modifier.heightIn(min = 52.dp).padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Search, null, Modifier.size(22.dp), tint = colors.onSurfaceVariant)
                    Box(Modifier.weight(1f).padding(start = 10.dp)) {
                        if (value.isEmpty()) {
                            Text(
                                stringResource(R.string.search_placeholder), color = colors.onSurfaceVariant,
                                style = textStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        field()
                    }
                    IconButton(onClick = onPaste) {
                        Icon(painterResource(R.drawable.ic_clipboard), stringResource(R.string.search_paste))
                    }
                    if (value.isNotEmpty()) {
                        IconButton(onClick = { onValueChange("") }) {
                            Icon(Icons.Default.Clear, stringResource(R.string.search_clear))
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun FilterBar(
    selected: SearchFilter,
    requestedCategory: SearchFilter?,
    requestedMimeLabel: String?,
    hasRequestedMime: Boolean,
    onSelect: (SearchFilter) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val colors = MaterialTheme.colorScheme
        val filters = SearchFilter.entries.filter {
            it != SearchFilter.RequestedType && it != SearchFilter.Recent && it != requestedCategory
        }
        val visibleFilters = if (hasRequestedMime) {
            listOf(SearchFilter.All, SearchFilter.RequestedType) + filters.drop(1)
        } else filters
        visibleFilters.forEach { filter ->
            val active = filter == selected
            val label = if (filter == SearchFilter.RequestedType) {
                requestedCategory?.let { stringResource(it.label) }
                    ?: requestedMimeLabel
                    ?: stringResource(filter.label)
            } else stringResource(filter.label)
            Surface(
                onClick = { onSelect(filter) },
                modifier = Modifier.semantics { this.selected = active },
                shape = CircleShape,
                color = if (active) colors.primary else colors.surface,
                contentColor = if (active) Color.White else colors.onSurfaceVariant,
            ) {
                Text(
                    label,
                    Modifier.widthIn(max = 240.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> SearchOptionMenu(
    selected: T,
    options: List<T>,
    label: (T) -> Int,
    active: Boolean,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        Surface(
            onClick = { expanded = true },
            shape = CircleShape,
            color = if (active) colors.primaryContainer else colors.surfaceContainerLow,
            contentColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
        ) {
            Row(
                Modifier.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(label(selected)), style = MaterialTheme.typography.labelMedium)
                Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp))
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = MaterialTheme.shapes.medium,
            containerColor = colors.surface,
            tonalElevation = 0.dp,
            shadowElevation = 2.dp,
        ) {
            for (option in options) {
                DropdownMenuItem(
                    text = { Text(stringResource(label(option))) },
                    modifier = Modifier.semantics { this.selected = option == selected },
                    trailingIcon = { if (option == selected) Icon(Icons.Default.Check, null, tint = colors.onPrimaryContainer) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@StringRes
private fun sortLabel(sort: SearchSort): Int = when (sort) {
    SearchSort.Modified -> R.string.sort_modified
    SearchSort.Size -> R.string.sort_size
    SearchSort.Name -> R.string.sort_name
}

@StringRes
private fun sourceLabel(source: SearchSource): Int = when (source) {
    SearchSource.All -> R.string.filter_all_sources
    SearchSource.PublicStorage -> R.string.filter_public_storage
    SearchSource.AppDirectories -> R.string.filter_app_directories
}

@Composable
private fun SearchStatusBar(state: IndexState, count: Long, elapsedMs: Long?, onRefresh: () -> Unit) {
    val currentCount = if (state is IndexState.Scanning) state.fileCount else count
    SoftCard(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                val indexed = pluralStringResource(
                    R.plurals.index_file_count, currentCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), currentCount,
                )
                val time = elapsedMs?.let { stringResource(R.string.search_elapsed, it) }
                Text(
                    if (time == null) indexed else "$indexed · $time",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state is IndexState.Ready && state.skipped > 0) {
                    Text(
                        pluralStringResource(R.plurals.index_skipped, state.skipped.toInt(), state.skipped),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = onRefresh,
                enabled = state !is IndexState.Scanning && state != IndexState.Preparing,
            ) {
                Icon(Icons.Default.Refresh, stringResource(R.string.search_refresh), Modifier.size(20.dp))
            }
        }
    }
}
