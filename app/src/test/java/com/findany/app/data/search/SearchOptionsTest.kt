package com.findany.app.data.search

import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.indexer.FileCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchOptionsTest {
    @Test
    fun pathFiltersApplyTogetherToFilesAndKeepNavigableSubdirectories() {
        val options = SearchOptions(FileCategory.DOCUMENT.code, 30, SearchSource.PublicStorage)
        val pdf = entry("Report.PDF", modified = 30, size = 10)
        val folder = entry("Subfolder", modified = 1, size = 0, isDir = true)
        val matchesPdf: (String) -> Boolean = { it == "pdf" }

        assertTrue(options.matchesPathEntry(pdf, matchesPdf))
        assertFalse(options.matchesPathEntry(pdf.copy(lastModified = 29), matchesPdf))
        assertFalse(options.matchesPathEntry(pdf.copy(category = FileCategory.IMAGE.code), matchesPdf))
        assertFalse(options.matchesPathEntry(pdf.copy(sourceType = SHIZUKU_SOURCE), matchesPdf))
        assertFalse(options.matchesPathEntry(pdf.copy(extension = "txt"), matchesPdf))
        assertTrue(options.matchesPathEntry(folder, matchesPdf))
        assertFalse(options.matchesPathEntry(folder.copy(sourceType = SHIZUKU_SOURCE), matchesPdf))
    }

    @Test
    fun pathSortingUsesTheSelectedOrderWithFoldersFirst() {
        val folder = entry("Subfolder", modified = 1, size = 0, isDir = true)
        val newest = entry("C.pdf", modified = 3, size = 10)
        val largest = entry("B.pdf", modified = 2, size = 12)
        val first = entry("a.pdf", modified = 1, size = 11)
        val entries = listOf(first, largest, newest, folder)

        assertEquals(listOf(folder, newest, largest, first), entries.sortedWith(SearchOptions().pathOrder()))
        assertEquals(listOf(folder, largest, first, newest), entries.sortedWith(SearchOptions(sort = SearchSort.Size).pathOrder()))
        assertEquals(listOf(folder, first, largest, newest), entries.sortedWith(SearchOptions(sort = SearchSort.Name).pathOrder()))
    }

    private fun entry(name: String, modified: Long, size: Long, isDir: Boolean = false) = FileEntryEntity(
        path = "/Download/$name",
        name = name,
        nameLower = name.lowercase(),
        parentPath = "/Download",
        extension = if (isDir) "" else "pdf",
        category = if (isDir) FileCategory.OTHER.code else FileCategory.DOCUMENT.code,
        size = size,
        lastModified = modified,
        isDir = isDir,
        sourceType = LOCAL_SOURCE,
    )
}
