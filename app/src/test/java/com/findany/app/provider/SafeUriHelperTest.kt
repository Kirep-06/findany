package com.findany.app.provider

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafeUriHelperTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun returnsCanonicalFileInsideSharedStorage() {
        val root = temporaryFolder.newFolder("storage")
        val download = File(root, "Download").apply { mkdir() }
        val file = File(download, "中文简历.pdf").apply { writeText("test") }
        val helper = SafeUriHelper(root)

        assertEquals(file.canonicalFile, helper.resolveFile(file))
        assertEquals(file.canonicalFile, helper.resolveFile(File(download, "../Download/中文简历.pdf")))
    }

    @Test
    fun rejectsParentTraversalAndOutsidePathsWithTheSamePrefix() {
        val root = temporaryFolder.newFolder("storage")
        val outside = temporaryFolder.newFolder("storage-private")
        val target = File(outside, "private.pdf").apply { writeText("private") }
        val helper = SafeUriHelper(root)

        assertNull(helper.resolveFile(File(root, "../storage-private/private.pdf")))
        assertNull(helper.resolveFile(target))
    }

    @Test
    fun rejectsMissingFilesAndDirectoriesIncludingTheStorageRoot() {
        val root = temporaryFolder.newFolder("storage")
        val directory = File(root, "Download").apply { mkdir() }
        val helper = SafeUriHelper(root)

        assertNull(helper.resolveFile(root))
        assertNull(helper.resolveFile(directory))
        assertNull(helper.resolveFile(File(directory, "missing.pdf")))
    }

    @Test
    fun rejectsLinksToFilesAndDirectoriesOutsideSharedStorage() {
        val root = temporaryFolder.newFolder("storage")
        val outside = temporaryFolder.newFolder("private")
        val target = File(outside, "private.pdf").apply { writeText("private") }
        val fileLink = root.toPath().resolve("file-link.pdf")
        val directoryLink = root.toPath().resolve("directory-link")
        createSymbolicLink(fileLink, target.toPath())
        createSymbolicLink(directoryLink, outside.toPath())
        val helper = SafeUriHelper(root)

        assertNull(helper.resolveFile(fileLink.toFile()))
        assertNull(helper.resolveFile(directoryLink.resolve(target.name).toFile()))
    }

    private fun createSymbolicLink(link: Path, target: Path) {
        try {
            Files.createSymbolicLink(link, target)
        } catch (exception: IOException) {
            if (!System.getProperty("os.name").startsWith("Windows")) throw exception
            assumeNoException(exception)
        }
    }
}
