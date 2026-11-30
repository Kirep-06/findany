package com.findany.app.ui.screen

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.findany.app.R
import com.findany.app.data.indexer.IndexState
import com.findany.app.data.shizuku.ShizukuStatus
import com.findany.app.ui.SearchViewModel
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

private enum class DirectoryList(@StringRes val addTitle: Int) {
    Ignored(R.string.settings_add_ignored),
    Bookmarks(R.string.search_add_bookmark),
}

@Composable
internal fun SettingsScreen(model: SearchViewModel, onBack: () -> Unit) {
    val state by model.indexState.collectAsStateWithLifecycle()
    val count by model.fileCount.collectAsStateWithLifecycle()
    val lastScan by model.lastScanTime.collectAsStateWithLifecycle()
    val ignored by model.ignoredDirectories.collectAsStateWithLifecycle()
    val bookmarks by model.bookmarks.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<DirectoryList?>(null) }
    val context = LocalContext.current
    val rootName = stringResource(R.string.search_storage_root)
    val formattedScan = remember(lastScan) {
        if (lastScan > 0L) DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(lastScan))
        else null
    }

    BackHandler(onBack = onBack)
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(shape = CircleShape, shadowElevation = 1.dp) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back))
                    }
                }
                Text(
                    stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item {
                    SettingsGroup(stringResource(R.string.settings_index)) {
                        SettingsRow(
                            pluralStringResource(R.plurals.index_file_count, count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), count),
                            icon = Icons.Default.Info,
                        ) { IndexBadge(state) }
                        SettingsDivider()
                        SettingsRow(
                            stringResource(R.string.settings_last_scan),
                            detail = formattedScan ?: stringResource(R.string.settings_never_scanned),
                            icon = Icons.Default.DateRange,
                        )
                        SettingsDivider()
                        SettingsRow(
                            stringResource(R.string.settings_rebuild), icon = Icons.Default.Refresh,
                            enabled = state is IndexState.Ready || state == IndexState.Failed,
                            onClick = model::refreshIndex,
                        )
                    }
                }
                item { ShizukuSettings(model) }
                item {
                    SettingsGroup(stringResource(R.string.settings_ignored)) {
                        SettingsRow(
                            stringResource(R.string.settings_add_ignored), icon = Icons.Default.Add,
                            onClick = { editing = DirectoryList.Ignored },
                        )
                        for (relative in ignored.sorted()) {
                            SettingsDivider()
                            SettingsRow("/$relative") {
                                SettingsRemoveButton(stringResource(R.string.settings_remove_ignored, relative)) {
                                    model.removeIgnoredDirectory(relative)
                                }
                            }
                        }
                    }
                }
                item {
                    SettingsGroup(stringResource(R.string.search_bookmarks)) {
                        SettingsRow(
                            stringResource(R.string.search_add_bookmark), icon = Icons.Default.Add,
                            onClick = { editing = DirectoryList.Bookmarks },
                        )
                        for (bookmark in bookmarks) {
                            SettingsDivider()
                            SettingsRow(bookmark.name, detail = model.relativePath(bookmark.path), icon = Icons.Default.Star) {
                                SettingsRemoveButton(stringResource(R.string.settings_remove_bookmark, bookmark.name)) {
                                    model.setBookmark(File(bookmark.path), saved = false, fallbackName = rootName) {
                                        Toast.makeText(context, R.string.search_bookmark_failed, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    editing?.let { target ->
        DirectoryDialog(
            title = stringResource(target.addTitle),
            onDismiss = { editing = null },
            onAdd = { model.addDirectory(it, bookmark = target == DirectoryList.Bookmarks, fallbackName = rootName) },
        )
    }
}

@Composable
private fun ShizukuSettings(model: SearchViewModel) {
    val enabled by model.shizukuEnabled.collectAsStateWithLifecycle()
    val status by model.shizukuStatus.collectAsStateWithLifecycle()
    val title = stringResource(R.string.settings_shizuku_toggle)
    val (label, guide) = when (status) {
        ShizukuStatus.NotInstalled -> R.string.shizuku_not_installed to R.string.shizuku_install_guide
        ShizukuStatus.NotRunning -> R.string.shizuku_not_running to R.string.shizuku_start_guide
        ShizukuStatus.Unauthorized -> R.string.shizuku_unauthorized to R.string.shizuku_permission_guide
        ShizukuStatus.Ready -> R.string.shizuku_ready to R.string.shizuku_offline_guide
    }
    SettingsGroup(stringResource(R.string.settings_shizuku)) {
        SettingsRow(title) {
            Switch(
                checked = enabled,
                onCheckedChange = model::setShizukuEnabled,
                modifier = Modifier.semantics { contentDescription = title },
            )
        }
        SettingsDivider()
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val colors = MaterialTheme.colorScheme
                Surface(
                    color = if (status == ShizukuStatus.Ready) colors.primaryContainer else colors.surfaceVariant,
                    contentColor = if (status == ShizukuStatus.Ready) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    shape = CircleShape,
                ) {
                    Text(stringResource(label), Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
                Text(stringResource(guide), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (enabled && status == ShizukuStatus.Unauthorized) {
                TextButton(onClick = model::requestShizukuPermission) {
                    Text(stringResource(R.string.shizuku_grant))
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title, Modifier.padding(start = 12.dp),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.extraLarge,
            shadowElevation = 1.dp,
        ) {
            Column { content() }
        }
    }
}

@Composable
private fun SettingsRow(
    title: String,
    detail: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val modifier = if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon == null) Icon(painterResource(R.drawable.ic_folder), null, tint = colors.onSurfaceVariant)
        else Icon(icon, null, tint = colors.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(
                title, style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
            )
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        trailing()
        if (onClick != null) {
            Icon(Icons.Default.KeyboardArrowRight, null, tint = colors.onSurfaceVariant.copy(alpha = 0.55f))
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun SettingsRemoveButton(description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(Icons.Default.Delete, description, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DirectoryDialog(title: String, onDismiss: () -> Unit, onAdd: suspend (String) -> Boolean) {
    var path by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(title) },
        text = {
            TextField(
                value = path,
                onValueChange = {
                    path = it
                    error = false
                },
                label = { Text(stringResource(R.string.settings_directory_path)) },
                placeholder = { Text("/Download") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !saving,
                isError = error,
                supportingText = if (error) {
                    { Text(stringResource(R.string.settings_invalid_directory)) }
                } else null,
            )
        },
        confirmButton = {
            TextButton(
                enabled = path.isNotBlank() && !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        error = !onAdd(path)
                        saving = false
                        if (!error) onDismiss()
                    }
                },
            ) { Text(stringResource(R.string.settings_add)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}
