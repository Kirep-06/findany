package com.findany.app.ui.screen

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.findany.app.FindAnyApp
import com.findany.app.R
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.indexer.fileExtension
import com.findany.app.data.shizuku.RelayQuotaException
import com.findany.app.provider.fileMimeType
import com.findany.app.ui.SearchViewModel
import com.findany.app.ui.messageRes
import com.findany.app.ui.theme.InsetIcon
import com.findany.app.ui.theme.SoftSheetShape
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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
        shape = SoftSheetShape,
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (details) {
                Text(
                    stringResource(R.string.file_details), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                )
                FileDetails(entry)
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.file_close_details)) }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FileIconBadge(entry)
                    Text(
                        entry.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Column {
                        ActionRow(R.string.file_share, icon = { Icon(Icons.Default.Share, null, Modifier.size(18.dp)) }) {
                            onDismiss()
                            onShare()
                        }
                        ActionRow(R.string.file_copy_path, icon = {
                            Icon(painterResource(R.drawable.ic_clipboard), null, Modifier.size(18.dp))
                        }) {
                            onDismiss()
                            onCopyPath()
                        }
                        ActionRow(R.string.file_show_folder, icon = {
                            Icon(painterResource(R.drawable.ic_folder), null, Modifier.size(18.dp))
                        }) {
                            onDismiss()
                            onShowFolder()
                        }
                        ActionRow(R.string.file_details, icon = { Icon(Icons.Default.Info, null, Modifier.size(18.dp)) }, last = true) {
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
        leadingContent = { InsetIcon(accented = true, icon = icon) },
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    )
    if (!last) {
        HorizontalDivider(Modifier.padding(start = 68.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun FileDetails(entry: FileEntryEntity) {
    val context = LocalContext.current
    val date = DateUtils.formatDateTime(
        context, entry.lastModified,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
    )
    Surface(
        Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        SelectionContainer {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DetailValue(R.string.file_detail_path, entry.path)
                DetailValue(R.string.file_detail_type, fileMimeType(entry.extension))
                DetailValue(R.string.file_detail_size, Formatter.formatShortFileSize(context, entry.size))
                DetailValue(R.string.file_detail_modified, date)
            }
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
    try {
        if (entry.sourceType == SHIZUKU_SOURCE) {
            val cache = (context.applicationContext as FindAnyApp).container.relayCache
            withContext(Dispatchers.IO) {
                // The relay adjusts this reservation to the size of the open file.
                cache.beginBatch(listOf(0L)).use { batch ->
                    val uri = model.uriForAction(context, entry, batch)
                    withContext(Dispatchers.Main.immediate) {
                        ensureActive()
                        if (deliverFileIntent(context, entry, share, uri)) batch.commit()
                    }
                }
            }
        } else {
            deliverFileIntent(context, entry, share, model.uriForAction(context, entry))
        }
    } catch (error: RelayQuotaException) {
        Toast.makeText(context, error.messageRes(), Toast.LENGTH_SHORT).show()
    } catch (_: IOException) {
        Toast.makeText(context, R.string.shizuku_file_unavailable, Toast.LENGTH_SHORT).show()
    }
}

private fun deliverFileIntent(context: Context, entry: FileEntryEntity, share: Boolean, uri: Uri?): Boolean {
    if (uri == null) {
        val message = if (entry.sourceType == SHIZUKU_SOURCE) R.string.shizuku_file_unavailable
        else R.string.file_unavailable
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        return false
    }

    val type = fileMimeType(fileExtension(uri.lastPathSegment.orEmpty()))
    val intent = if (share) {
        Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
    } else {
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
    }.apply {
        clipData = ClipData.newRawUri(entry.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return try {
        context.startActivity(if (share) Intent.createChooser(intent, null) else intent)
        true
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.file_handler_unavailable, Toast.LENGTH_SHORT).show()
        false
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.file_handler_unavailable, Toast.LENGTH_SHORT).show()
        false
    }
}
