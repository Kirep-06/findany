package com.findany.app.ui.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.findany.app.R
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.indexer.FileCategory

internal enum class FileBadgePalette(
    val lightBackground: Color,
    val darkBackground: Color,
    val lightForeground: Color,
    val darkForeground: Color,
) {
    PDF(Color(0xFFFEECEC), Color(0xFF3D1F21), Color(0xFFD93025), Color(0xFFFF8A80)),
    WORD(Color(0xFFE8F1FF), Color(0xFF1C2E4A), Color(0xFF1A73E8), Color(0xFF8AB4F8)),
    SHEET(Color(0xFFE6F6EC), Color(0xFF1A3828), Color(0xFF188038), Color(0xFF81C995)),
    SLIDES(Color(0xFFFFF0E5), Color(0xFF422818), Color(0xFFE37400), Color(0xFFFFB74D)),
    NEUTRAL(Color(0xFFEEF1F6), Color(0xFF282D36), Color(0xFF4A5568), Color(0xFFCBD5E1)),
    ARCHIVE(Color(0xFFFFF5DB), Color(0xFF3D3117), Color(0xFFB06000), Color(0xFFFFD54F)),
    APK(Color(0xFFE4F7EC), Color(0xFF173826), Color(0xFF137333), Color(0xFF69F0AE)),
    AUDIO(Color(0xFFF2EBFF), Color(0xFF2F2247), Color(0xFF7E57C2), Color(0xFFCE93D8)),
}

internal data class FileBadgeLabel(val text: String, val palette: FileBadgePalette)

internal fun fileBadgeLabel(extension: String): FileBadgeLabel? {
    val ext = extension.lowercase()
    return when (ext) {
        "pdf" -> FileBadgeLabel("PDF", FileBadgePalette.PDF)
        "doc", "docx", "wps", "odt", "rtf" -> FileBadgeLabel("DOC", FileBadgePalette.WORD)
        "csv", "tsv" -> FileBadgeLabel("CSV", FileBadgePalette.SHEET)
        "xls", "xlsx", "et", "ods" -> FileBadgeLabel("XLS", FileBadgePalette.SHEET)
        "ppt", "pptx", "dps", "odp" -> FileBadgeLabel("PPT", FileBadgePalette.SLIDES)
        in FileCategory.ARCHIVE.extensions -> FileBadgeLabel(ext.uppercase(), FileBadgePalette.ARCHIVE)
        in FileCategory.APK.extensions -> FileBadgeLabel("APK", FileBadgePalette.APK)
        in FileCategory.AUDIO.extensions -> FileBadgeLabel(
            if (ext.length <= 4) ext.uppercase() else "AUDIO",
            FileBadgePalette.AUDIO,
        )
        in FileCategory.IMAGE.extensions, in FileCategory.VIDEO.extensions -> null
        else -> ext.takeIf { it.length in 1..4 && it.all { char -> char in 'a'..'z' || char in '0'..'9' } }
            ?.let { FileBadgeLabel(it.uppercase(), FileBadgePalette.NEUTRAL) }
    }
}

private val badgeShape = RoundedCornerShape(14.dp)

@Composable
internal fun FileIconBadge(entry: FileEntryEntity) {
    val thumbnail = if (LocalThumbnailLoader.canLoad(entry)) {
        val context = LocalContext.current
        key(context, entry.path, entry.lastModified, entry.size, entry.extension, entry.category) {
            produceState<ImageBitmap?>(initialValue = null) {
                value = LocalThumbnailLoader.load(context, entry)?.asImageBitmap()
            }.value
        }
    } else null

    val icon = when {
        entry.isDir -> R.drawable.ic_folder
        entry.category == FileCategory.IMAGE.code -> R.drawable.ic_image
        entry.category == FileCategory.VIDEO.code -> R.drawable.ic_video
        else -> R.drawable.ic_file
    }
    val label = if (icon == R.drawable.ic_file && thumbnail == null) {
        remember(entry.extension) { fileBadgeLabel(entry.extension) }
    } else null
    val palette = label?.palette ?: FileBadgePalette.NEUTRAL
    val dark = isSystemInDarkTheme()
    val background = if (dark) palette.darkBackground else palette.lightBackground
    val foreground = if (dark) palette.darkForeground else palette.lightForeground

    Box(
        modifier = Modifier.size(46.dp).clip(badgeShape).background(background).clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        when {
            thumbnail != null -> Image(thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            label != null -> Text(
                text = label.text,
                color = foreground,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                fontSize = when (label.text.length) {
                    in 1..3 -> 11.sp
                    4 -> 10.sp
                    else -> 9.sp
                },
                letterSpacing = 0.sp,
                maxLines = 1,
                softWrap = false,
            )
            else -> Icon(
                painterResource(icon), null, Modifier.size(22.dp),
                tint = if (icon == R.drawable.ic_file) foreground else MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}
