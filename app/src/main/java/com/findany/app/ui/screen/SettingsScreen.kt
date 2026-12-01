package com.findany.app.ui.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.findany.app.R
import com.findany.app.data.indexer.IndexState
import com.findany.app.data.shizuku.ShizukuStatus
import com.findany.app.data.shizuku.ShizukuWhitelist
import com.findany.app.ui.SearchViewModel
import java.io.File
import java.text.DateFormat
import java.util.Date

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val SHIZUKU_MARKET_URI = "market://details?id=$SHIZUKU_PACKAGE"
private const val SHIZUKU_DOWNLOAD_URL = "https://shizuku.rikka.app/download/"

@Composable
internal fun SettingsScreen(model: SearchViewModel, onBack: () -> Unit, onOpenDirectory: (String) -> Unit) {
    val state by model.indexState.collectAsStateWithLifecycle()
    val count by model.fileCount.collectAsStateWithLifecycle()
    val lastScan by model.lastScanTime.collectAsStateWithLifecycle()
    val ignored by model.ignoredDirectories.collectAsStateWithLifecycle()
    val bookmarks by model.bookmarks.collectAsStateWithLifecycle()
    var pickingIgnored by rememberSaveable { mutableStateOf(false) }
    var pickingBookmark by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val rootName = stringResource(R.string.search_storage_root)
    val formattedScan = remember(lastScan) {
        if (lastScan > 0L) DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(lastScan))
        else null
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) model.refreshShizukuStatus()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
                item {
                    SettingsGroup(
                        title = stringResource(R.string.settings_bookmarks),
                        subtitle = stringResource(R.string.settings_bookmarks_desc),
                    ) {
                        SettingsRow(
                            stringResource(R.string.search_add_bookmark), icon = Icons.Default.Add,
                            onClick = { pickingBookmark = true },
                        )
                        for (bookmark in bookmarks) {
                            SettingsDivider()
                            SettingsRow(
                                bookmark.name,
                                detail = model.relativePath(bookmark.path),
                                onClick = { onOpenDirectory(bookmark.path) },
                            ) {
                                SettingsRemoveButton(stringResource(R.string.settings_remove_bookmark, bookmark.name)) {
                                    model.setBookmark(File(bookmark.path), saved = false, fallbackName = rootName) {
                                        Toast.makeText(context, R.string.search_bookmark_failed, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    }
                }
                item { ShizukuSettings(model) }
                item {
                    SettingsGroup(
                        title = stringResource(R.string.settings_ignored),
                        subtitle = stringResource(R.string.settings_ignored_desc),
                    ) {
                        SettingsRow(
                            stringResource(R.string.settings_add_ignored), icon = Icons.Default.Add,
                            onClick = { pickingIgnored = true },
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
            }
        }
    }
    if (pickingBookmark) {
        DirectoryPickerSheet(
            title = stringResource(R.string.search_add_bookmark),
            model = model,
            allowRoot = true,
            onDismiss = { pickingBookmark = false },
            onConfirm = { dir ->
                model.addDirectory(dir.path, bookmark = true, fallbackName = rootName)
            },
        )
    }
    if (pickingIgnored) {
        DirectoryPickerSheet(
            title = stringResource(R.string.settings_add_ignored),
            model = model,
            allowRoot = false,
            onDismiss = { pickingIgnored = false },
            onConfirm = { dir ->
                model.addDirectory(dir.path, bookmark = false, fallbackName = rootName)
            },
        )
    }
}

@Composable
private fun ShizukuSettings(model: SearchViewModel) {
    val enabled by model.shizukuEnabled.collectAsStateWithLifecycle()
    val status by model.shizukuStatus.collectAsStateWithLifecycle()
    val directories by model.shizukuDirectories.collectAsStateWithLifecycle()
    var addingCustomRoot by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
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
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val colors = MaterialTheme.colorScheme
            Surface(
                color = if (status == ShizukuStatus.Ready) colors.primaryContainer else colors.surfaceVariant,
                contentColor = if (status == ShizukuStatus.Ready) colors.onPrimaryContainer else colors.onSurfaceVariant,
                shape = CircleShape,
            ) {
                Text(
                    stringResource(label),
                    Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            Text(stringResource(guide), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            when (status) {
                ShizukuStatus.NotInstalled -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { openShizukuStore(context) },
                            shape = CircleShape,
                        ) {
                            Text(stringResource(R.string.shizuku_open_store))
                        }
                        OutlinedButton(
                            onClick = { openExternalUrl(context, SHIZUKU_DOWNLOAD_URL) },
                            shape = CircleShape,
                        ) {
                            Text(stringResource(R.string.shizuku_open_website))
                        }
                    }
                }
                ShizukuStatus.NotRunning -> {
                    FilledTonalButton(
                        onClick = { launchShizukuApp(context) },
                        shape = CircleShape,
                    ) {
                        Text(stringResource(R.string.shizuku_open_app))
                    }
                }
                ShizukuStatus.Unauthorized -> {
                    FilledTonalButton(
                        onClick = model::requestShizukuPermission,
                        shape = CircleShape,
                    ) {
                        Text(stringResource(R.string.shizuku_grant))
                    }
                }
                ShizukuStatus.Ready -> Unit
            }
        }
        if (enabled) {
            Surface(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                val scanAllTitle = stringResource(R.string.shizuku_scan_all)
                SettingsRow(scanAllTitle, detail = stringResource(R.string.shizuku_scan_all_desc)) {
                    Switch(
                        checked = directories.scanAll,
                        onCheckedChange = model::setShizukuScanAll,
                        modifier = Modifier.semantics { contentDescription = scanAllTitle },
                    )
                }
            }
            if (!directories.scanAll) {
                for (preset in ShizukuWhitelist.presets) {
                    val name = stringResource(preset.labelRes)
                    SettingsDivider()
                    SettingsRow(name) {
                        Switch(
                            checked = preset.id in directories.enabledPresets,
                            onCheckedChange = { model.setShizukuPreset(preset.id, it) },
                            modifier = Modifier.semantics { contentDescription = name },
                        )
                    }
                }
                SettingsDivider()
                SettingsRow(
                    stringResource(R.string.shizuku_add_custom_root),
                    icon = Icons.Default.Add,
                    onClick = { addingCustomRoot = true },
                )
                for (path in directories.customRoots.sorted()) {
                    SettingsDivider()
                    SettingsRow(path) {
                        SettingsRemoveButton(stringResource(R.string.shizuku_remove_custom_root, path)) {
                            model.setShizukuCustomRoot(path, false)
                        }
                    }
                }
            }
        }
    }
    if (addingCustomRoot && enabled && !directories.scanAll) {
        ShizukuCustomRootDialog(
            onDismiss = { addingCustomRoot = false },
            onAdd = {
                model.setShizukuCustomRoot(it, true)
                addingCustomRoot = false
            },
        )
    }
}

@Composable
private fun ShizukuCustomRootDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val path = input.trim()
    val valid = ShizukuWhitelist.isValidCustomRoot(path)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.shizuku_add_custom_root)) },
        text = {
            TextField(
                value = input,
                onValueChange = { input = it },
                label = { Text(stringResource(R.string.shizuku_custom_root_label)) },
                supportingText = {
                    val message = if (path.isNotEmpty() && !valid) R.string.shizuku_custom_root_invalid
                    else R.string.shizuku_custom_root_example
                    Text(stringResource(message))
                },
                isError = path.isNotEmpty() && !valid,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onAdd(path) }, enabled = valid) {
                Text(stringResource(R.string.shizuku_custom_root_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

private fun openShizukuStore(context: Context) {
    val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_MARKET_URI))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(marketIntent)
    } catch (_: ActivityNotFoundException) {
        openExternalUrl(context, SHIZUKU_DOWNLOAD_URL)
    } catch (_: SecurityException) {
        openExternalUrl(context, SHIZUKU_DOWNLOAD_URL)
    }
}

private fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.shizuku_action_unavailable, Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.shizuku_action_unavailable, Toast.LENGTH_SHORT).show()
    }
}

private fun launchShizukuApp(context: Context) {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
    if (launchIntent == null) {
        openShizukuStore(context)
        return
    }
    try {
        context.startActivity(launchIntent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.shizuku_action_unavailable, Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.shizuku_action_unavailable, Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun SettingsGroup(title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title, Modifier.padding(start = 12.dp),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (subtitle != null) {
            Text(
                subtitle,
                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 2.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
    trailing: (@Composable () -> Unit)? = null,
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
        if (trailing != null) {
            trailing()
        } else if (onClick != null) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.onSurfaceVariant.copy(alpha = 0.55f))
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
