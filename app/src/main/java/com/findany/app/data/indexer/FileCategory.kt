package com.findany.app.data.indexer

internal enum class FileCategory(val code: Int, val extensions: Set<String>) {
    OTHER(0, emptySet()),
    DOCUMENT(1, setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "rtf",
        "csv", "tsv", "odt", "ods", "odp", "epub", "wps", "et", "dps",
    )),
    IMAGE(2, setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "heic", "heif", "avif", "ico", "tif", "tiff", "dng")),
    VIDEO(3, setOf("mp4", "mkv", "avi", "mov", "webm", "m4v", "3gp", "ts", "flv", "wmv", "mpeg", "mpg")),
    AUDIO(4, setOf("mp3", "aac", "m4a", "wav", "flac", "ogg", "opus", "amr", "wma", "mid")),
    APK(5, setOf("apk", "apks", "xapk")),
    ARCHIVE(6, setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "zst")),
    ;

    companion object {
        private val byExtension = entries.flatMap { category ->
            category.extensions.map { extension -> extension to category }
        }.toMap()

        fun fromExtension(extension: String): FileCategory = byExtension[extension.lowercase()] ?: OTHER
    }
}

internal fun fileExtension(name: String): String {
    val dot = name.lastIndexOf('.')
    return if (dot > 0) name.substring(dot + 1).lowercase() else ""
}
