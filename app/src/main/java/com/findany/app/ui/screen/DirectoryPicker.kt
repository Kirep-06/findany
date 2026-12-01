package com.findany.app.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.findany.app.R
import com.findany.app.ui.SearchViewModel
import com.findany.app.ui.theme.InsetIcon
import com.findany.app.ui.theme.SoftSheetShape
import java.io.File
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DirectoryPickerSheet(
    title: String,
    model: SearchViewModel,
    allowRoot: Boolean,
    onDismiss: () -> Unit,
    onConfirm: suspend (File) -> Boolean,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var currentPath by remember { mutableStateOf("/") }
    var currentDir by remember { mutableStateOf<File?>(null) }
    var children by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(currentPath) {
        loading = true
        errorMessage = null
        val loaded = model.listSubdirectories(currentPath)
        currentDir = loaded?.first
        children = loaded?.second.orEmpty()
        loading = false
    }

    val relative = currentDir?.let { model.relativePath(it.path) } ?: "/"
    val isRoot = relative == "/"
    val parent = currentDir?.parentFile?.takeIf { !isRoot }
    val canConfirm = currentDir != null && (allowRoot || !isRoot) && !saving && !loading

    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = sheetState,
        shape = SoftSheetShape,
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                title, Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            )
            Surface(
                Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (parent != null) {
                        IconButton(onClick = { currentPath = parent.path }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.search_parent))
                        }
                    } else {
                        InsetIcon(accented = true) {
                            Icon(painterResource(R.drawable.ic_folder), null, Modifier.size(20.dp))
                        }
                    }
                    Text(
                        if (isRoot) stringResource(R.string.search_storage_root) else relative,
                        Modifier.weight(1f).padding(vertical = 8.dp, horizontal = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                }
            }
            Surface(
                Modifier.fillMaxWidth().weight(1f, fill = false),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                if (loading) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                } else if (children.isEmpty()) {
                    Text(
                        stringResource(R.string.directory_picker_empty),
                        Modifier.padding(18.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        Modifier.heightIn(min = 120.dp, max = 300.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        itemsIndexed(children, key = { _, dir -> dir.path }) { index, dir ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { currentPath = dir.path }
                                    .heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                InsetIcon(accented = true) {
                                    Icon(painterResource(R.drawable.ic_folder), null, Modifier.size(18.dp))
                                }
                                Text(
                                    dir.name,
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                )
                            }
                            if (index < children.lastIndex) {
                                HorizontalDivider(
                                    Modifier.padding(start = 60.dp, end = 12.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                            }
                        }
                    }
                }
            }
            if (!allowRoot && isRoot) {
                Text(
                    stringResource(R.string.directory_picker_select_subfolder),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            errorMessage?.let { msg ->
                Text(
                    stringResource(msg),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss, enabled = !saving) {
                    Text(stringResource(android.R.string.cancel))
                }
                Button(
                    enabled = canConfirm,
                    shape = CircleShape,
                    onClick = {
                        val selected = currentDir ?: return@Button
                        saving = true
                        errorMessage = null
                        scope.launch {
                            val ok = onConfirm(selected)
                            saving = false
                            if (ok) onDismiss()
                            else errorMessage = R.string.settings_invalid_directory
                        }
                    },
                ) {
                    Text(stringResource(R.string.directory_picker_confirm))
                }
            }
        }
    }
}
