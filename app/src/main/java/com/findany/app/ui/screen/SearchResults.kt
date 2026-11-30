package com.findany.app.ui.screen

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.findany.app.R
import com.findany.app.data.db.BookmarkEntity
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.PinyinConverter

@Composable
internal fun DirectoryShortcuts(
    shortcuts: List<BookmarkEntity>,
    bookmarks: List<BookmarkEntity>,
    relativePath: (String) -> String,
    onClick: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        shape = MaterialTheme.shapes.extraLarge,
        shadowElevation = 1.dp,
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (shortcuts.isNotEmpty()) {
                DirectorySectionTitle(R.string.search_shortcuts)
                shortcuts.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { shortcut ->
                            DirectoryShortcut(
                                shortcut.name, onClick = { onClick(shortcut.path) }, modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            if (bookmarks.isNotEmpty()) {
                DirectorySectionTitle(R.string.search_bookmarks)
                bookmarks.forEach { bookmark ->
                    DirectoryShortcut(
                        bookmark.name,
                        path = relativePath(bookmark.path),
                        onClick = { onClick(bookmark.path) },
                        onRemove = { onRemove(bookmark.path) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DirectorySectionTitle(label: Int) {
    Text(
        stringResource(label),
        Modifier.padding(start = 3.dp, top = 2.dp, bottom = 2.dp),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun DirectoryShortcut(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    path: String? = null,
    onRemove: (() -> Unit)? = null,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = if (onRemove == null) 12.dp else 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_folder), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (path != null) {
                    Text(
                        path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            onRemove?.let {
                IconButton(onClick = it) {
                    Icon(
                        Icons.Default.Star, stringResource(R.string.search_remove_bookmark),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
internal fun DirectoryHeader(path: String, saved: Boolean, onParent: (() -> Unit)?, onBookmark: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        shape = MaterialTheme.shapes.large,
        shadowElevation = 1.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onParent != null) {
                IconButton(onClick = onParent) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.search_parent))
                }
            }
            Text(
                if (path == "/") stringResource(R.string.search_storage_root) else path,
                Modifier.weight(1f).padding(start = if (onParent == null) 12.dp else 0.dp),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = onBookmark) {
                val label = if (saved) R.string.search_remove_bookmark else R.string.search_add_bookmark
                Icon(
                    painterResource(if (saved) R.drawable.ic_star_filled else R.drawable.ic_star_outline),
                    stringResource(label),
                    tint = if (saved) colors.onPrimaryContainer else colors.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchResultRow(
    entry: FileEntryEntity,
    parentPath: String,
    tokens: List<String>,
    first: Boolean,
    last: Boolean,
    focused: Boolean,
    checked: Boolean?,
    enabled: Boolean,
    onOpen: () -> Unit,
    onMore: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val top = if (first) 28.dp else 0.dp
    val bottom = if (last) 28.dp else 0.dp
    val shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    val highlightStyle = SpanStyle(
        color = colors.onPrimaryContainer,
        background = colors.primaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val name = remember(entry.name, tokens, highlightStyle) { highlightName(entry.name, tokens, highlightStyle) }
    val context = LocalContext.current
    val metadata = if (entry.isDir) parentPath else {
        val size = remember(context, entry.size) { Formatter.formatShortFileSize(context, entry.size) }
        val now = System.currentTimeMillis()
        val modified = if (now - entry.lastModified in 0 until DateUtils.MINUTE_IN_MILLIS) {
            stringResource(R.string.search_just_now)
        } else {
            DateUtils.getRelativeTimeSpanString(entry.lastModified, now, DateUtils.MINUTE_IN_MILLIS).toString()
        }
        "$parentPath · $size · $modified"
    }
    val moreLabel = if (onMore != null) stringResource(R.string.file_more, entry.name) else null
    val rowAction = if (checked != null) {
        Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = { onOpen() })
    } else {
        Modifier.combinedClickable(
            enabled = enabled,
            role = Role.Button,
            onClick = onOpen,
            onLongClick = onMore,
            onLongClickLabel = moreLabel,
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = if (focused) colors.primaryContainer else colors.surface,
        contentColor = if (focused) colors.onPrimaryContainer else colors.onSurface,
        shadowElevation = if (first && last) 1.dp else 0.dp,
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().then(rowAction).padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (focused) colors.surface else colors.surfaceVariant,
                    contentColor = colors.onPrimaryContainer,
                ) {
                    Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                        Icon(painterResource(fileIcon(entry)), null, Modifier.size(22.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        metadata, color = if (focused) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (checked != null) {
                    Checkbox(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.size(44.dp))
                } else if (onMore != null) {
                    IconButton(onClick = onMore) {
                        Icon(Icons.Default.MoreVert, moreLabel, tint = colors.onSurfaceVariant)
                    }
                }
            }
            if (!last) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
            }
        }
    }
}

private fun fileIcon(entry: FileEntryEntity): Int {
    if (entry.isDir) return R.drawable.ic_folder
    return when (entry.category) {
        FileCategory.IMAGE.code -> R.drawable.ic_image
        FileCategory.VIDEO.code -> R.drawable.ic_video
        FileCategory.AUDIO.code -> R.drawable.ic_audio
        FileCategory.APK.code -> R.drawable.ic_package
        FileCategory.ARCHIVE.code -> R.drawable.ic_archive
        else -> R.drawable.ic_file
    }
}

internal fun highlightName(name: String, tokens: List<String>, style: SpanStyle) = buildAnnotatedString {
    append(name)
    if (tokens.isEmpty()) return@buildAnnotatedString

    val matched = BooleanArray(name.length)
    fun markSpans(text: String, terms: List<String>, width: (start: Int, end: Int) -> Int) {
        val normalizedMatches = BooleanArray(text.length)
        for (token in terms) {
            if (token.isEmpty()) continue
            var start = text.indexOf(token)
            while (start >= 0) {
                normalizedMatches.fill(true, start, start + token.length)
                start = text.indexOf(token, start + 1)
            }
        }
        var original = 0
        var normalized = 0
        while (original < name.length) {
            val end = original + Character.charCount(name.codePointAt(original))
            val next = normalized + width(original, end)
            if ((normalized until next).any { normalizedMatches.getOrElse(it) { false } }) {
                matched.fill(true, original, end)
            }
            original = end
            normalized = next
        }
    }

    val lowercase = name.lowercase()
    markSpans(lowercase, tokens) { start, end ->
        if (lowercase.length == name.length) end - start else name.substring(start, end).lowercase().length
    }
    val pinyinTokens = tokens.filter { it.isNotEmpty() && it !in lowercase }
    val pinyin = if (pinyinTokens.isEmpty()) null else PinyinConverter.convert(name)
    if (pinyin != null && pinyin.full.isNotEmpty()) {
        markSpans(pinyin.full, pinyinTokens) { start, end ->
            PinyinConverter.syllable(name[start])?.length ?: (start until end).sumOf { name[it].lowercase().length }
        }
        markSpans(pinyin.initials, pinyinTokens) { start, end ->
            if (PinyinConverter.syllable(name[start]) != null) 1
            else (start until end).sumOf { name[it].lowercase().length }
        }
    }

    var spanStart = -1
    for ((original, isMatch) in matched.withIndex()) {
        if (isMatch && spanStart < 0) spanStart = original
        if (!isMatch && spanStart >= 0) {
            addStyle(style, spanStart, original)
            spanStart = -1
        }
    }
    if (spanStart >= 0) addStyle(style, spanStart, name.length)
}
