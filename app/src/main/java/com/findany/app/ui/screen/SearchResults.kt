package com.findany.app.ui.screen

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.indexer.PinyinConverter
import com.findany.app.ui.theme.SoftCard

@Composable
internal fun DirectoryHeader(path: String, saved: Boolean, onParent: (() -> Unit)?, onBookmark: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    SoftCard(Modifier.fillMaxWidth()) {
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

@Composable
internal fun SearchResultRow(
    entry: FileEntryEntity,
    parentPath: String,
    includeTokens: List<String>,
    focused: Boolean,
    checked: Boolean?,
    enabled: Boolean,
    onOpen: () -> Unit,
    onMore: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val highlightStyle = SpanStyle(
        color = colors.primary,
        fontWeight = FontWeight.Bold,
    )
    val name = remember(entry.name, includeTokens, highlightStyle) { highlightName(entry.name, includeTokens, highlightStyle) }
    val context = LocalContext.current
    val metadata = if (entry.isDir) null else {
        val size = remember(context, entry.size) { Formatter.formatShortFileSize(context, entry.size) }
        val now = System.currentTimeMillis()
        val modified = if (now - entry.lastModified in 0 until DateUtils.MINUTE_IN_MILLIS) {
            stringResource(R.string.search_just_now)
        } else {
            DateUtils.getRelativeTimeSpanString(entry.lastModified, now, DateUtils.MINUTE_IN_MILLIS).toString()
        }
        "$size · $modified"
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

    SoftCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        val focusHighlight = if (focused) {
            Modifier.padding(4.dp).clip(MaterialTheme.shapes.medium).background(colors.primaryContainer)
        } else Modifier
        val supportingColor = if (focused) colors.onPrimaryContainer else colors.onSurfaceVariant
        Row(
            Modifier.fillMaxWidth().then(focusHighlight).then(rowAction)
                .padding(start = 12.dp, end = if (onMore == null && checked == null) 12.dp else 4.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileIconBadge(entry)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    name,
                    color = if (focused) colors.onPrimaryContainer else colors.onSurface,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    parentPath, color = supportingColor, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                )
                if (metadata != null) {
                    Text(
                        metadata, color = supportingColor,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (checked != null) {
                Checkbox(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.size(44.dp))
            } else if (onMore != null) {
                IconButton(onClick = onMore, enabled = enabled) {
                    Box(
                        Modifier.size(34.dp).background(colors.surfaceVariant, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.MoreVert, moreLabel, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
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
