package com.findany.app.ui.screen

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateUtils
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.findany.app.R
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.ui.SearchViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileActionsSheet(
    entry: FileEntryEntity,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onCopyPath: () -> Unit,
    onShowFolder: () -> Unit,
) {
    var details by remember(entry.path) { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (details) {
                Text(stringResource(R.string.file_details), style = MaterialTheme.typography.titleLarge)
                FileDetails(entry)
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.file_close_details)) }
            } else {
                Text(
                    entry.name, style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Column {
                        ActionRow(R.string.file_share, icon = { Icon(Icons.Default.Share, null) }) {
                            onDismiss()
                            onShare()
                        }
                        ActionRow(R.string.file_copy_path, icon = { Icon(painterResource(R.drawable.ic_clipboard), null) }) {
                            onDismiss()
                            onCopyPath()
                        }
                        ActionRow(R.string.file_show_folder, icon = { Icon(painterResource(R.drawable.ic_folder), null) }) {
                            onDismiss()
                            onShowFolder()
                        }
                        ActionRow(R.string.file_details, icon = { Icon(Icons.Default.Info, null) }, last = true) {
                            details = true
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionRow(label: Int, icon: @Composable () -> Unit, last: Boolean = false, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(label)) },
        leadingContent = icon,
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    )
    if (!last) {
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.surface)
    }
}

@Composable
private fun FileDetails(entry: FileEntryEntity) {
    val context = LocalContext.current
    val date = DateUtils.formatDateTime(
        context, entry.lastModified,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
    )
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DetailValue(R.string.file_detail_path, entry.path)
            DetailValue(R.string.file_detail_type, mimeType(entry.extension))
            DetailValue(R.string.file_detail_size, Formatter.formatShortFileSize(context, entry.size))
            DetailValue(R.string.file_detail_modified, date)
        }
    }
}

@Composable
private fun DetailValue(label: Int, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(label), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

internal fun copyPath(context: Context, path: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.file_detail_path), path))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, R.string.file_path_copied, Toast.LENGTH_SHORT).show()
    }
}

internal suspend fun launchFileIntent(
    context: Context,
    model: SearchViewModel,
    entry: FileEntryEntity,
    share: Boolean,
) {
    val file = model.fileForAction(entry)
    val uri = file?.let {
        withContext(Dispatchers.IO) {
            try {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it)
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }
    if (uri == null) {
        Toast.makeText(context, R.string.file_unavailable, Toast.LENGTH_SHORT).show()
        return
    }

    val type = mimeType(entry.extension)
    val intent = if (share) {
        Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
    } else {
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
    }.apply {
        clipData = ClipData.newRawUri(entry.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(if (share) Intent.createChooser(intent, null) else intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.file_handler_unavailable, Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.file_handler_unavailable, Toast.LENGTH_SHORT).show()
    }
}

private fun mimeType(extension: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
