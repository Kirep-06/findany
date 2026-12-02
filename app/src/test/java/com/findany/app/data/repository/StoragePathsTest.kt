package com.findany.app.data.repository

import com.findany.app.data.indexer.toIgnoredPaths
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoragePathsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun acceptsShortPathsAndSharedStorageAliases() {
        val root = temp.newFolder("storage")
        val file = File(root, "Download/含有 空格.pdf")
        val paths = StoragePaths(root)

        assertEquals(file.canonicalFile, paths.resolveInput("/Download/含有 空格.pdf"))
        assertEquals(file.canonicalFile, paths.resolveInput("/sdcard/Download/含有 空格.pdf"))
        if (file.path.startsWith('/')) assertEquals(file.canonicalFile, paths.resolveInput(file.path))
        assertEquals(root.canonicalFile, paths.resolveInput("/sdcard/"))
        assertEquals(file.canonicalFile, paths.resolveFile(file.path))
        assertEquals("/", paths.relativePath(root.canonicalPath))
        assertNull(paths.resolveFile(root.path))
    }

    @Test
    fun rejectsTraversalAndRootPrefixLookalikes() {
        val root = temp.newFolder("storage")
        val outside = File(temp.newFolder("storage-other"), "outside.pdf")
        val paths = StoragePaths(root)

        assertNull(paths.resolveInput("/sdcard/../storage-other/outside.pdf"))
        assertNull(paths.resolveInput("/storage/emulated/10/outside.pdf"))
        assertNull(paths.resolveFile(outside.path))
    }

    @Test
    fun rejectsSymlinksPointingOutsideSharedStorage() {
        val root = temp.newFolder("storage")
        val outside = temp.newFile("outside.pdf")
        val symlink = File(root, "shortcut.pdf")
        try {
            Files.createSymbolicLink(symlink.toPath(), outside.toPath())
        } catch (exception: IOException) {
            assumeNoException(exception)
        } catch (exception: UnsupportedOperationException) {
            assumeNoException(exception)
        }

        val paths = StoragePaths(root)
        assertNull(paths.resolveInput("/shortcut.pdf"))
        assertNull(paths.resolveFile(symlink.path))
    }

    @Test
    fun checksDirectTargetsAndEnumeratedChildrenAtNormalizedDirectoryBoundaries() {
        val root = temp.newFolder("storage")
        val ignored = setOf("Download/other/../Private").toIgnoredPaths()
        val privateDir = temp.newFolder("storage", "Download", "Private")
        val secret = File(privateDir, "secret.pdf").apply { writeText("private") }
        val download = requireNotNull(privateDir.parentFile)
        val similarDir = File(download, "Private-copy").apply { mkdir() }
        val publicFile = File(similarDir, "public.pdf").apply { writeText("public") }
        val paths = StoragePaths(root)
        for (input in listOf("/Download/Private", "/sdcard/Download/Private/secret.pdf")) {
            assertNull(paths.readSearchItem(requireNotNull(paths.resolveInput(input)), ignored))
        }
        assertEquals(publicFile.canonicalFile, paths.readSearchItem(publicFile, ignored)?.first)
        assertEquals(listOf(similarDir.canonicalFile), download.listFiles().orEmpty()
            .mapNotNull { paths.readSearchItem(it, ignored)?.first })
        assertEquals(secret.canonicalFile, paths.readSearchItem(secret, emptySet())?.first)
        assertNull(paths.readSearchItem(secret, ignored))
    }

    @Test
    fun textRetryPreservesAnExistingWhitespaceNameAndExactInputNeverRetries() {
        val exact = "/Download/Keep "
        val attempts = mutableListOf<String>()
        fun resolve(input: String): String? {
            attempts.add(input)
            return input.takeIf { it == exact }
        }
        assertEquals(exact, resolvePathText(exact, allowTrim = true, ::resolve))
        assertEquals(listOf(exact), attempts)
        attempts.clear()
        assertNull(resolvePathText(" /Download/Keep  ", allowTrim = false, ::resolve))
        assertEquals(listOf(" /Download/Keep  "), attempts)
        assertEquals("/Download/Keep", resolvePathText(" /Download/Keep  ", allowTrim = true) {
            it.takeIf { candidate -> candidate == "/Download/Keep" }
        })
    }

    @Test
    fun visualSelectionKeepsATrailingSpaceInTheActualDirectoryName() {
        val root = temp.newFolder("storage")
        val selected = File(root, "Private ")
        assumeTrue(selected.mkdir() && root.list().orEmpty().contains(selected.name))
        val similar = File(root, "Private").apply { mkdir() }
        val paths = StoragePaths(root)
        assertEquals(selected.canonicalFile, paths.resolveSelectedDirectory(selected))
        val ignored = setOf("Private ").toIgnoredPaths()
        assertNull(paths.readSearchItem(selected, ignored))
        assertEquals(similar.canonicalFile, paths.readSearchItem(similar, ignored)?.first)
        assertNull(paths.resolveSelectedDirectory(File(temp.root, "storage-other")))
    }
}
