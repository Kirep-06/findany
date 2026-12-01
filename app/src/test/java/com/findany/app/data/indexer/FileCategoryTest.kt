package com.findany.app.data.indexer

import org.junit.Assert.assertEquals
import org.junit.Test

class FileCategoryTest {
    @Test
    fun classifiesKnownExtensionsAndFallsBackToOther() {
        val cases = mapOf(
            "简历.PDF" to FileCategory.DOCUMENT,
            "photo.HEIC" to FileCategory.IMAGE,
            "movie.MP4" to FileCategory.VIDEO,
            "app.ts" to FileCategory.OTHER,
            "types.d.ts" to FileCategory.OTHER,
            "music.FLAC" to FileCategory.AUDIO,
            "app.APK" to FileCategory.APK,
            "backup.tar.GZ" to FileCategory.ARCHIVE,
            "README" to FileCategory.OTHER,
            ".profile" to FileCategory.OTHER,
            "unknown.bin" to FileCategory.OTHER,
        )
        cases.forEach { (name, category) ->
            assertEquals(name, category, FileCategory.fromExtension(fileExtension(name)))
        }
        assertEquals(FileCategory.DOCUMENT, FileCategory.fromExtension("PDF"))
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension("ts"))
        assertEquals(FileCategory.OTHER, FileCategory.fromExtension("d.ts"))
    }
}
