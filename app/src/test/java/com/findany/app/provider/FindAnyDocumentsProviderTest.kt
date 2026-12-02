package com.findany.app.provider

import com.findany.app.data.indexer.indexedEntry
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
    fun onlyNewDirectoryIdsResolveAndFileIdsRequireAnAuthenticatedGrant() {
        val root = temporaryFolder.newFolder("storage")
        val download = File(root, "Download").apply { mkdir() }
        val file = File(download, "中文 简历 100%.pdf").apply { writeText("pdf") }
        val ids = DocumentIds(root)
        val relative = "Download/中文 简历 100%.pdf"
        assertEquals(relative, ids.relativeFor(file))
        assertEquals(file.canonicalFile, ids.resolveLocal(relative, emptySet()))
        assertEquals(download.canonicalFile, ids.resolveDirectory("dir:Download", emptySet()))
        assertNull(ids.resolveDirectory("dir:$relative", emptySet()))
        withGrantDatabase { grants, _ ->
            for (id in listOf("path:$relative", "chat:Android/data/com.example/files/a.txt", "dir:Download", "recent", "file-v1:legacy")) {
                assertThrows(id, FileNotFoundException::class.java) { grants.requireGrant(id) }
            }
        }
        // A path ID once issued for a file cannot become a directory grant after replacement.
        assertNull(ids.resolveDirectory("path:Download", emptySet()))
    }

    @Test
    fun rejectsMalformedTraversalAndIgnoredIds() {
        val root = temporaryFolder.newFolder("storage")
        val file = File(root, "private/secret.txt").apply {
            requireNotNull(parentFile).mkdirs()
            writeText("secret")
        }
        val ids = DocumentIds(root)
        for (relative in listOf("findany", "", "/private/secret.txt", "private//secret.txt",
            "../other/secret.txt", "private/./secret.txt", "private/../private/secret.txt",
            "private/secret.txt\u0000",
        )) {
            assertNull(relative, ids.resolveLocal(relative, emptySet()))
        }
        assertNull(ids.relativeFor(root))
        assertNull(ids.relativeFor(File(root.parentFile, "storage-other/secret.txt")))
        assertNull(ids.resolveLocal("private/secret.txt", setOf(Path.of("private"))))
        assertEquals(file.canonicalFile, ids.resolveLocal("private/secret.txt", setOf(Path.of("private-copy"))))
    }

    @Test
    fun appDataFilesUseSeparateIdsForPresetsAndOtherApps() {
        val root = temporaryFolder.newFolder("storage")
        val ids = DocumentIds(root)
        for (relative in listOf(
            "Android/data/com.tencent.mm/MicroMsg/Download/中文 简历.pdf",
            "Android/data/com.example.unknown/files/报告.pdf",
        )) {
            val file = root.toPath().resolve(relative)
            Files.createDirectories(file.parent)
            file.toFile().writeText("pdf")
            assertEquals(file, ids.chatPath(relative))
            assertNull(ids.resolveLocal(relative, emptySet()))
            assertNull(ids.chatPath("chat:$relative"))
        }
        assertNull(ids.chatPath("Android/data"))
        assertNull(ids.chatPath("Android/data/com.example.unknown"))
        assertNull(ids.chatPath("Android/data-copy/com.example.unknown/files/report.pdf"))
        assertNull(ids.chatPath("Android/data/com.example.unknown/files/../files/report.pdf"))
        assertNull(ids.chatPath("Download/public.pdf"))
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
        assertNull(ids.resolveLocal("outside/secret.txt", emptySet()))
        assertNull(ids.resolveLocal("alias/secret.txt", emptySet()))
        assertNull(ids.resolveLocal(".Trash/secret.txt", emptySet()))
    }

    @Test
    fun localAndShizukuGrantsRejectSameNameReplacementWithIdenticalSizeAndMtime() = withGrantDatabase { grants, _ ->
        val original = DocumentFileIdentity(1, 11, 800, 12_000_000, 13_000_000)
        val replacement = original.copy(inode = 12)
        for (shizuku in listOf(false, true)) {
            val relative = if (shizuku) "Android/data/com.example/files/report.pdf" else "Download/report.pdf"
            val id = grants.issue(relative, shizuku, original)
            assertEquals(id, grants.issue(relative, shizuku, original))
            val grant = grants.requireGrant(id)
            assertEquals(shizuku, grant.shizuku)
            assertEquals(relative, grant.relativePath)
            grant.verify(original)
            assertThrows(FileNotFoundException::class.java) { grant.verify(replacement) }
            assertThrows(FileNotFoundException::class.java) { grant.verify(original.copy(device = 2)) }
            assertThrows(FileNotFoundException::class.java) { grant.verify(original.copy(changedNanos = 14_000_000)) }
            val newId = grants.issue(relative, shizuku, replacement)
            assertNotEquals(id, newId)
            grants.requireGrant(newId).verify(replacement)
            assertThrows(FileNotFoundException::class.java) { grants.requireGrant(id).verify(replacement) }
        }
    }

    @Test
    fun stableIdsSurviveReopeningTheDatabaseAndRejectUnknownIds() {
        val identity = DocumentFileIdentity(1, 2, 3, 4, 5)
        val path = "Download/中文.pdf"
        lateinit var id: String
        withGrantDatabase { grants, _ -> id = grants.issue(path, false, identity) }
        withGrantDatabase(create = false) { grants, _ ->
            assertEquals(id, grants.issue(path, false, identity))
            assertEquals(DocumentGrant(path, false, identity), grants.requireGrant(id))
            assertNotEquals(id, grants.issue(path, true, identity))
            val part = DocumentGrants.prefix.length
            val changedId = id.replaceRange(part, part + 1, if (id[part] == 'a') "b" else "a")
            assertThrows(FileNotFoundException::class.java) { grants.requireGrant(changedId) }
        }
    }

    @Test
    fun failedInsertDoesNotPublishAnIdEvenInTheSameProcess() = withGrantDatabase { grants, store ->
        val path = "Download/a.txt"
        val identity = DocumentFileIdentity(1, 2, 3, 4, 5)
        lateinit var attempted: String
        val failing = DocumentGrants(object : DocumentGrants.Store by store {
            override fun insert(sql: String, args: Array<String>) {
                attempted = args.last()
                throw IOException("Storage full")
            }
        })
        assertThrows(IOException::class.java) { failing.issue(path, false, identity) }
        assertThrows(FileNotFoundException::class.java) { failing.requireGrant(attempted) }
        assertNotEquals(attempted, grants.issue(path, false, identity))
    }

    @Test
    fun identityWithoutInodeStillChecksDeviceInodeSizeAndTimestamps() {
        val identity = DocumentFileIdentity(0, 0, 3, 4, 5)
        val grant = DocumentGrant("Download/a.txt", false, identity)
        grant.verify(identity)
        assertThrows(FileNotFoundException::class.java) { grant.verify(identity.copy(device = 1)) }
        assertThrows(FileNotFoundException::class.java) { grant.verify(identity.copy(inode = 1)) }
        assertThrows(FileNotFoundException::class.java) { grant.verify(identity.copy(size = 4)) }
        assertThrows(FileNotFoundException::class.java) { grant.verify(identity.copy(modifiedNanos = 5)) }
    }

    private fun withGrantDatabase(
        create: Boolean = true,
        test: (DocumentGrants, DocumentGrants.Store) -> Unit,
    ) {
        val file = temporaryFolder.root.resolve("grants.db")
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { db ->
            if (create) db.createStatement().use { it.execute(DocumentGrants.schema) }
            val store = object : DocumentGrants.Store {
                override fun query(sql: String, args: Array<String>): List<String>? =
                    db.prepareStatement(sql).use { statement ->
                        args.forEachIndexed { index, value -> statement.setString(index + 1, value) }
                        statement.executeQuery().use { rows ->
                            if (rows.next()) List(rows.metaData.columnCount) { rows.getString(it + 1) } else null
                        }
                    }

                override fun insert(sql: String, args: Array<String>) {
                    db.prepareStatement(sql).use { statement ->
                        args.forEachIndexed { index, value -> statement.setString(index + 1, value) }
                        statement.executeUpdate()
                    }
                }
            }
            test(DocumentGrants(store), store)
        }
    }

    @Test
    fun fillsRecentsAcrossStaleAndEmptyRowsSharingTheSameModifiedTime() = runBlocking {
        val directory = temporaryFolder.newFolder("indexed").toPath()
        val entries = (0 until 360).map { number ->
            val file = directory.resolve("file-${number.toString().padStart(3, '0')}.txt")
            when {
                number >= 250 -> file.toFile().writeText("data")
                number >= 200 -> Files.createFile(file)
            }
            indexedEntry(file, if (number >= 250) 0 else 4, modified = 1L, directory = false)
        }
        val visible = mutableListOf<String>()
        var loadedPages = 0
        fillDocumentResults(64, load = { after, count ->
            loadedPages++
            entries.asSequence().filter { after == null || it.lastModified < after.lastModified ||
                (it.lastModified == after.lastModified && it.path > after.path)
            }.take(count).toList()
        }) { entry ->
            val file = File(entry.path)
            (file.isFile && file.length() > 0L).also { if (it) visible.add(entry.path) }
        }
        assertEquals(3, loadedPages)
        assertEquals(entries.subList(250, 314).map { it.path }, visible)
    }

    @Test
    fun capsTheNumberOfCandidatePagesWhenEveryCandidateFailsValidation() = runBlocking {
        var loadedPages = 0
        var examined = 0
        val base = temporaryFolder.root.toPath()
        fillDocumentResults(200, load = { _, size ->
            loadedPages++
            List(size) { index -> indexedEntry(base.resolve("file-$loadedPages-$index"), 4, 1, directory = false) }
        }) {
            examined++
            false
        }
        assertEquals(16, loadedPages)
        assertEquals(2_048, examined)
    }
}
