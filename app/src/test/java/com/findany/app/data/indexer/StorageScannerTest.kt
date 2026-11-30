package com.findany.app.data.indexer

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageScannerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun ignoresHiddenDirectoriesAndRestrictedAndroidSubtrees() {
        listOf(".thumbnails", "Download/.Trash/cache", "Android/data/pkg", "Android/obb", "Android/media")
            .forEach { assertTrue(it, isIgnoredDirectory(Path.of(it))) }
        listOf("Android", "Android/data-export", "Download/Android/data", "Download/WeiXin", "DCIM")
            .forEach { assertFalse(it, isIgnoredDirectory(Path.of(it))) }
    }

    @Test
    fun traversesAllowedSubtreesAndBatchesEntriesAndStamps() = runBlocking {
        val root = temporaryFolder.root.toPath()
        val download = Files.createDirectory(root.resolve("Download"))
        repeat(500) { Files.createFile(download.resolve("file-$it.TXT")) }
        for (ignored in listOf(".Trash", "Android/data", "Android/obb", "Android/media")) {
            val directory = Files.createDirectories(root.resolve(ignored))
            Files.createFile(directory.resolve("ignored.pdf"))
        }

        val batches = StorageScanner().scan(root).toList()
        assertEquals(listOf(500, 2), batches.map { it.entries.size })
        val entries = batches.flatMap { it.entries }
        val files = entries.filterNot { it.isDir }
        assertEquals(500, files.size)
        assertTrue(files.all { it.parentPath == download.toString() && it.extension == "txt" })
        assertEquals(setOf(root, download, root.resolve("Android")).map { it.toString() }.toSet(),
            batches.flatMap { it.stamps }.map { it.path }.toSet())
        assertEquals(0L, batches.sumOf { it.skipped })
    }

    @Test(expected = IOException::class)
    fun missingRootFailsTheScan() = runBlocking<Unit> {
        StorageScanner().scan(temporaryFolder.root.toPath().resolve("missing")).toList()
    }

    @Test
    fun quickScanFindsTheDirectFilesFromEachCommonDirectory() = runBlocking {
        val root = temporaryFolder.root.toPath()
        val expected = listOf("Download", "Download/WeiXin", "Documents", "DCIM/Screenshots").map {
            Files.createFile(Files.createDirectories(root.resolve(it)).resolve("new.pdf")).toString()
        }.toSet()
        Files.createFile(Files.createDirectories(root.resolve("Download/unrelated")).resolve("ignored.pdf"))
        Files.createFile(Files.createDirectories(root.resolve("DCIM/Camera")).resolve("ignored.jpg"))

        val scanner = StorageScanner()
        val files = commonStorageDirectories.flatMap { directory ->
            scanner.scanCommonDirectory(root, directory).toList().flatMap { it.entries }
        }.filterNot { it.isDir }
        assertEquals(expected, files.map { it.path }.toSet())
        assertEquals(expected.size, files.size)
        assertTrue(scanner.scanCommonDirectory(root, "missing").toList().isEmpty())
    }
}
