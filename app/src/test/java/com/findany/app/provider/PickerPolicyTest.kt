package com.findany.app.provider

import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.fileExtension
import com.findany.app.data.search.SearchOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerPolicyTest {
    @Test
    fun selectionIsCappedAcrossSearchesAndAllowsDeselectingAtTheLimit() {
        var selected = emptyList<FileEntryEntity>()
        repeat(PickerPolicy.maxSelection) { index ->
            selected = checkNotNull(PickerPolicy.toggleSelection(selected, entry("folder$index/report.pdf")))
        }
        val extra = entry("other/report.pdf")
        assertNull(PickerPolicy.toggleSelection(selected, extra))
        val reduced = checkNotNull(PickerPolicy.toggleSelection(selected, selected.first()))
        assertEquals(PickerPolicy.maxSelection - 1, reduced.size)
        assertEquals(PickerPolicy.maxSelection, PickerPolicy.toggleSelection(reduced, extra)?.size)
    }

    @Test
    fun binderBudgetSeparatelyBoundsCountAndEncodedUriLength() {
        val normal = List(PickerPolicy.maxSelection) { "content://com.findany.app.fileprovider/shared_storage/$it.pdf" }
        val long = List(PickerPolicy.maxSelection) { "content://com.findany.app.fileprovider/" + "%E6%96%87".repeat(80) + "$it.pdf" }
        val types = listOf("application/pdf")
        assertTrue(PickerPolicy.fitsBinderBudget(normal, types, "Files", multiple = true))
        assertFalse(PickerPolicy.fitsBinderBudget(normal + "content://extra", types, "Files", multiple = true))
        assertFalse(PickerPolicy.fitsBinderBudget(long, types, "Files", multiple = true))
        assertFalse(PickerPolicy.fitsBinderBudget(normal.take(2), types, "Files", multiple = false))

        val largeUri = listOf("content://provider/" + "a".repeat(40_000))
        assertTrue(PickerPolicy.fitsBinderBudget(largeUri, types, "Files", multiple = false))
        assertFalse(PickerPolicy.fitsBinderBudget(largeUri, types, "Files", multiple = true))
    }

    @Test
    fun callerMimeLimitsAllAndCategorySearchesAndIsRecheckedFromTheFilePath() {
        val filter = checkNotNull(PickerMimeFilter.fromIntentType("application/pdf"))
        val pdf = entry("report.pdf")
        val txt = entry("memo.txt")
        val image = entry("image.png")
        val files = listOf(pdf, txt, image)
        val mimeQuery = filter.indexedExtensionQuery(files.map { it.extension }, ::mimeForExtension)
        assertEquals("/pdf/", mimeQuery)
        val matchMime: (String) -> Boolean = { filter.matches(it, ::mimeForExtension) }
        for (category in listOf(null, FileCategory.DOCUMENT.code, FileCategory.IMAGE.code)) {
            val options = SearchOptions(category)
            val expected = if (category == FileCategory.IMAGE.code) emptyList() else listOf(pdf)
            assertEquals(expected, files.filter { options.matchesPathEntry(it, matchMime) })
        }
        val stale = txt.copy(extension = "pdf", name = "memo.pdf")
        val folder = pdf.copy(path = "/Download/folder.pdf", isDir = true)
        assertEquals(setOf(txt.path, image.path, folder.path),
            PickerPolicy.rejectedPaths(listOf(pdf, stale, image, folder), filter, ::mimeForExtension))
    }

    private fun mimeForExtension(extension: String): String = when (extension) {
        "pdf" -> "application/pdf"
        "txt" -> "text/plain"
        "png" -> "image/png"
        else -> "application/octet-stream"
    }

    private fun entry(relativePath: String): FileEntryEntity {
        val path = "/Download/$relativePath"
        val name = path.substringAfterLast('/')
        val extension = fileExtension(name)
        return FileEntryEntity(path, name, name.lowercase(), path.substringBeforeLast('/'), extension,
            FileCategory.fromExtension(extension).code, 1, 0, false)
    }
}
