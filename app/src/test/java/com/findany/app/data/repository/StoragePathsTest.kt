package com.findany.app.data.repository

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
