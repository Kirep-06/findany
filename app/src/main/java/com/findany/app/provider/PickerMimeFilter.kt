package com.findany.app.provider

import android.webkit.MimeTypeMap
import com.findany.app.data.indexer.FileCategory

internal class PickerMimeFilter private constructor(
    private val types: List<String>,
) {
    val label = types.singleOrNull()

    fun category(extensionForMime: (String) -> String? = {
        MimeTypeMap.getSingleton().getExtensionFromMimeType(it)
    }): FileCategory? {
        return types.map { type ->
            when (type) {
                "image/*" -> FileCategory.IMAGE
                "video/*" -> FileCategory.VIDEO
                "audio/*" -> FileCategory.AUDIO
                "text/*", "application/pdf" -> FileCategory.DOCUMENT
                "application/vnd.android.package-archive" -> FileCategory.APK
                else -> extensionForMime(type)?.let(FileCategory::fromExtension)
                    ?.takeUnless { it == FileCategory.OTHER }
            }
        }.distinct().singleOrNull()
    }

    fun matches(extension: String, mimeForExtension: (String) -> String = { fileMimeType(it) }): Boolean =
        matchesType(mimeForExtension(extension))

    fun matchesType(mime: String): Boolean = types.any { accepts(it, mime) }

    fun indexedExtensionQuery(
        indexed: List<String>,
        mimeForExtension: (String) -> String = { fileMimeType(it) },
    ): String {
        // A slash cannot appear in a filename extension.
        val matches = indexed.filter { matches(it, mimeForExtension) }
        return if (matches.isEmpty()) "" else matches.joinToString("/", prefix = "/", postfix = "/")
    }

    companion object {
        private val mimePattern = Regex("""[a-z0-9!#&^_.+%-]+/(?:[a-z0-9!#&^_.+%-]+|\*)""")

        fun fromIntentType(type: String?, extraTypes: Array<String>? = null): PickerMimeFilter? {
            val base = normalize(type) ?: "*/*"
            val extras = extraTypes.orEmpty().mapNotNull(::normalize).distinct()
            if (extras.isNotEmpty() && "*/*" !in extras) {
                val compatible = extras.mapNotNull {
                    when {
                        accepts(base, it) -> it
                        accepts(it, base) -> base
                        else -> null
                    }
                }.distinct()
                return PickerMimeFilter(compatible)
            }
            return if (base == "*/*") null else PickerMimeFilter(listOf(base))
        }

        private fun accepts(pattern: String, mime: String): Boolean =
            pattern == "*/*" || pattern == mime ||
                (pattern.endsWith("/*") && mime.startsWith(pattern.dropLast(1)))

        private fun normalize(type: String?): String? =
            type?.substringBefore(';')?.trim()?.lowercase()
                ?.takeIf { it == "*/*" || mimePattern.matches(it) }
    }
}

internal fun fileMimeType(
    extension: String,
    platformMime: (String) -> String? = { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) },
): String {
    val normalized = extension.lowercase()
    if (normalized == "ts") return "text/typescript"
    return platformMime(normalized)
        ?: when (normalized) {
            "pdf" -> "application/pdf"
            "apk" -> "application/vnd.android.package-archive"
            else -> "application/octet-stream"
        }
}
