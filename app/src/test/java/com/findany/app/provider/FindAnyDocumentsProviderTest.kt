package com.findany.app.provider

import com.findany.app.data.shizuku.ShizukuWhitelist
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FindAnyDocumentsProviderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun onlyTheExactReadOnlyModeIsAccepted() {
        requireReadOnlyDocumentMode("r")
        for (mode in listOf("w", "wt", "wa", "rw", "rwt", "a", "rt", "R", "")) {
            assertThrows(mode, SecurityException::class.java) { requireReadOnlyDocumentMode(mode) }
        }
    }

    @Test
    fun validIdsRoundTripAndOnlyFilesCanBeOpened() {
        val root = temporaryFolder.newFolder("storage")
        val download = File(root, "Download").apply { mkdir() }
        val file = File(download, "中文 简历 100%.pdf").apply { writeText("pdf") }
        val ids = DocumentIds(root)
        val id = "path:Download/中文 简历 100%.pdf"
        assertEquals(id, ids.idFor(file))
        assertEquals(file.canonicalFile, ids.openableFile(id, emptySet()))
        assertEquals(download.canonicalFile, ids.resolve("path:Download"))
        assertThrows(FileNotFoundException::class.java) { ids.openableFile("path:Download", emptySet()) }
        assertThrows(FileNotFoundException::class.java) { ids.openableFile("recent", emptySet()) }
        assertThrows(FileNotFoundException::class.java) { ids.openableFile("path:Download/missing.pdf", emptySet()) }
    }

    @Test
    fun rejectsMalformedTraversalAndIgnoredIds() {
        val root = temporaryFolder.newFolder("storage")
        val file = File(root, "private/secret.txt").apply {
            requireNotNull(parentFile).mkdirs()
            writeText("secret")
        }
        val ids = DocumentIds(root)
        for (id in listOf("findany", "path:", "path:/private/secret.txt", "path:private//secret.txt",
            "path:../other/secret.txt", "path:private/./secret.txt", "path:private/../private/secret.txt",
            "path:private/secret.txt\u0000",
        )) {
            assertNull(id, ids.resolve(id))
        }
        assertNull(ids.idFor(root))
        assertNull(ids.idFor(File(root.parentFile, "storage-other/secret.txt")))
        assertNull(ids.resolve("path:private/secret.txt", setOf(Path.of("private"))))
        assertEquals(file.canonicalFile, ids.resolve("path:private/secret.txt", setOf(Path.of("private-copy"))))
    }

    @Test
    fun chatDocumentsUseSeparateIdsAndOnlyWhitelistDescendants() {
        val root = temporaryFolder.newFolder("storage")
        val chatPath = ShizukuWhitelist(root).roots.last()
        val file = chatPath.resolve("中文 简历.pdf")
        val ids = DocumentIds(root)
        val id = "chat:Android/data/com.tencent.mm/MicroMsg/Download/中文 简历.pdf"
        assertEquals(id, ids.chatIdFor(file))
        assertEquals(file, ids.chatPath(id))
        assertNull(ids.resolve(id))
        assertNull(ids.chatIdFor(chatPath))
        assertNull(ids.chatPath(id.replace("chat:", "path:")))
        assertNull(ids.chatPath(id.replace("Download/", "Download-copy/")))
        assertNull(ids.chatPath(id.replace("Download/", "Download/../Download/")))
        assertNull(ids.chatPath("chat:Download/public.pdf"))
    }

    @Test
    fun rejectsAnInRootAliasAndLinksEscapingTheRoot() {
        val root = temporaryFolder.newFolder("storage")
        val private = temporaryFolder.newFolder("storage-private")
        val inRoot = File(root, ".Trash").apply { mkdir() }
        File(inRoot, "secret.txt").writeText("hidden")
        File(private, "secret.txt").writeText("outside")
        try {
            Files.createSymbolicLink(root.toPath().resolve("outside"), private.toPath())
            Files.createSymbolicLink(root.toPath().resolve("alias"), inRoot.toPath())
        } catch (exception: IOException) {
            if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) throw exception
            assumeNoException(exception)
        }
        val ids = DocumentIds(root)
        assertNull(ids.resolve("path:outside/secret.txt"))
        assertNull(ids.resolve("path:alias/secret.txt"))
        assertNull(ids.resolve("path:.Trash/secret.txt"))
    }
}
