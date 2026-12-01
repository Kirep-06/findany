package com.findany.app.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileIconBadgeTest {
    @Test
    fun mapsDocumentExtensionsToTheirLabelsAndPalettes() {
        assertBadge("PDF", FileBadgePalette.PDF, "pdf", "PDF")
        assertBadge("DOC", FileBadgePalette.WORD, "doc", "docx", "wps", "odt", "rtf")
        assertBadge("XLS", FileBadgePalette.SHEET, "xls", "xlsx", "et", "ods")
        assertBadge("CSV", FileBadgePalette.SHEET, "csv", "tsv")
        assertBadge("PPT", FileBadgePalette.SLIDES, "ppt", "pptx", "dps", "odp")
        assertBadge("TXT", FileBadgePalette.NEUTRAL, "txt")
        assertBadge("MD", FileBadgePalette.NEUTRAL, "md")
        assertBadge("EPUB", FileBadgePalette.NEUTRAL, "epub")
    }

    @Test
    fun mapsArchivesPackagesAndAudio() {
        for (extension in listOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "zst")) {
            assertBadge(extension.uppercase(), FileBadgePalette.ARCHIVE, extension)
        }
        assertBadge("APK", FileBadgePalette.APK, "apk", "apks", "xapk")
        for (extension in listOf("mp3", "aac", "m4a", "wav", "flac", "ogg", "opus", "amr", "wma", "mid")) {
            assertBadge(extension.uppercase(), FileBadgePalette.AUDIO, extension)
        }
    }

    @Test
    fun onlyLabelsShortAlphanumericOtherExtensionsAndReservesMediaIcons() {
        assertBadge("JSON", FileBadgePalette.NEUTRAL, "json")
        assertBadge("TS", FileBadgePalette.NEUTRAL, "ts")
        assertBadge("LOG", FileBadgePalette.NEUTRAL, "log")
        assertBadge("1", FileBadgePalette.NEUTRAL, "1")
        for (extension in listOf("", "backup", "a-b", "文档", "jpg", "mp4")) {
            assertNull(extension, fileBadgeLabel(extension))
        }
    }

    private fun assertBadge(text: String, palette: FileBadgePalette, vararg extensions: String) {
        val expected = FileBadgeLabel(text, palette)
        for (extension in extensions) {
            assertEquals(extension, expected, fileBadgeLabel(extension))
        }
    }
}
