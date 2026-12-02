package com.findany.app.data.indexer

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncrementalSyncTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun detectsNestedChangesEvenIfTheParentAndSiblingStampsMatch() {
        val root = temporaryFolder.root.toPath()
        val parent = Files.createDirectory(root.resolve("Projects"))
        val changed = Files.createDirectory(parent.resolve("changed"))
        val stable = Files.createDirectory(parent.resolve("stable"))
        val original = FileTime.fromMillis(10_000L)
        listOf(parent, changed, stable).forEach { Files.setLastModifiedTime(it, original) }
        Files.createFile(changed.resolve("new.txt"))
        Files.setLastModifiedTime(changed, FileTime.fromMillis(12_000L))

        assertFalse(needsDirectoryScan(original.toMillis(), readDirectoryStamp(parent)!!, false))
        assertFalse(needsDirectoryScan(original.toMillis(), readDirectoryStamp(stable)!!, false))
        assertTrue(needsDirectoryScan(original.toMillis(), readDirectoryStamp(changed)!!, false))
        assertTrue(needsDirectoryScan(null, original.toMillis(), false))
        assertTrue(needsDirectoryScan(UNSCANNED_DIRECTORY, original.toMillis(), false))
        assertTrue(needsDirectoryScan(original.toMillis(), original.toMillis(), true))
        assertNull(readDirectoryStamp(root.resolve("missing")))
        assertNull(readDirectoryStamp(changed.resolve("new.txt")))
    }

    @Test
    fun shallowRescanProvidesFreshChildrenForRemovingStaleEntries() = runBlocking {
        val root = temporaryFolder.root.toPath()
        val directory = Files.createDirectory(root.resolve("Download"))
        val oldFile = Files.createFile(directory.resolve("old.pdf"))
        val nested = Files.createDirectory(directory.resolve("nested"))
        Files.createFile(nested.resolve("deep.txt"))
        val scanner = StorageScanner()
        val old = scanner.scanDirectory(root, directory, emptySet()).toList().flatMap { it.entries }
        assertTrue(old.any { it.path == oldFile.toString() })
        Files.delete(oldFile)
        val newFile = Files.createFile(directory.resolve("简历.pdf"))

        val batches = scanner.scanDirectory(root, directory, emptySet()).toList()
        val entries = batches.flatMap { it.entries }
        assertEquals(setOf(directory, nested, newFile).map(Path::toString).toSet(), entries.map { it.path }.toSet())
        assertEquals(listOf(directory.toString()), batches.flatMap { it.stamps }.map { it.path })
        assertEquals("jianli.pdf", entries.single { !it.isDir }.pinyinFull)
        assertEquals("jl.pdf", entries.single { !it.isDir }.pinyinInitials)
    }

    @Test
    fun customIgnoreFiltersBothFullAndQuickScansAtDirectoryBoundaries() = runBlocking {
        val root = temporaryFolder.root.toPath()
        val ignored = setOf(Path.of("Download/Private"))
        val hidden = Files.createDirectories(root.resolve("Download/Private/Subfolder"))
        Files.createFile(hidden.resolve("secret.txt"))
        val allowed = Files.createDirectory(root.resolve("Download/Private-copy"))
        val publicFile = Files.createFile(allowed.resolve("public.txt"))
        val scanner = StorageScanner()

        val full = scanner.scan(root, ignored).toList()
        assertEquals(listOf(publicFile.toString()), full.flatMap { it.entries }.filterNot { it.isDir }.map { it.path })
        val ignoredRoot = hidden.parent.toString()
        assertTrue(full.flatMap { it.stamps }.none {
            it.path == ignoredRoot || it.path.startsWith(ignoredRoot + root.fileSystem.separator)
        })
        val quick = scanner.scanCommonDirectory(root, "Download", ignored).toList().flatMap { it.entries }
        assertTrue(quick.any { it.path == allowed.toString() })
        assertFalse(quick.any { it.path == hidden.parent.toString() })
        assertTrue(scanner.scanCommonDirectory(root, "Download/Private", ignored).toList().isEmpty())
    }

    @Test
    fun rechecksAnInPlaceEditWithAnUnchangedDirectoryStamp() {
        val root = temporaryFolder.root.toPath()
        val directory = Files.createDirectory(root.resolve("Projects"))
        val file = directory.resolve("notes.txt")
        file.toFile().writeText("first")
        val canonicalRoot = root.toRealPath()
        val scanner = StorageScanner()
        val stamp = readDirectoryStamp(directory)!!
        val before = scanner.checkLocalFile(root, canonicalRoot, file, emptySet()) as LocalFileCheck.Present

        file.toFile().writeText("changed content")
        Files.setLastModifiedTime(file, FileTime.fromMillis(12_000L))
        Files.setLastModifiedTime(directory, FileTime.fromMillis(stamp))
        assertFalse(needsDirectoryScan(stamp, readDirectoryStamp(directory)!!, false))
        val after = scanner.checkLocalFile(root, canonicalRoot, file, emptySet()) as LocalFileCheck.Present
        assertEquals(15L, after.metadata.size)
        assertEquals(12_000L, after.metadata.lastModified)
        assertNotEquals(before.metadata, after.metadata)
        assertNull(scanner.checkLocalFile(root, canonicalRoot, file, setOf(Path.of("Projects"))))
        Files.delete(file)
        assertEquals(LocalFileCheck.Gone, scanner.checkLocalFile(root, canonicalRoot, file, emptySet()))
    }
}
