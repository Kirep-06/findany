package com.findany.app.data.shizuku

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatDirectoryWalkerTest {
    @get:Rule
    val storage = TemporaryFolder()

    @Test
    fun accessDeniedSubtreeReportsOnlyItsPrefixAndEmitsReadableSibling() {
        val scope = ShizukuWhitelist(storage.root.canonicalFile, scanAllAppData = true)
        val root = scope.appData
        val denied = Files.createDirectories(root.resolve("pkg/private"))
        val hidden = Files.createFile(denied.resolve("old.pdf"))
        val visible = Files.createFile(Files.createDirectories(root.resolve("pkg/public")).resolve("new.pdf"))
        val entries = mutableListOf<ChatFile>()

        val result = walkChatDirectory(root, scope, {}, { path, visit ->
            if (path == denied) throw AccessDeniedException(path.toString())
            visit(path)
        }, entries::add)

        assertEquals(setOf(denied), result.unverified)
        assertTrue(entries.any { it.path == visible.toString() })
        assertFalse(entries.any { it.path == hidden.toString() })

        entries.clear()
        assertEquals(ChatScanResult.Complete, walkChatDirectory(root, scope, {}, { path, visit -> visit(path) }, entries::add))
        assertTrue(entries.any { it.path == hidden.toString() })
    }

    @Test
    fun missingRootDiffersFromDeniedRoot() {
        val scope = ShizukuWhitelist(storage.root.canonicalFile, scanAllAppData = true)
        val root = scope.appData
        val missing = walkChatDirectory(root, scope, {}, { path, visit -> visit(path) }, { error("Unexpected entry") })
        val denied = walkChatDirectory(root, scope, {}, { path, _ ->
            throw AccessDeniedException(path.toString())
        }, { error("Unexpected entry") })

        assertEquals(ChatScanResult.Missing, missing)
        assertEquals(setOf(root), denied.unverified)
    }

    @Test
    fun closedReaderStopsTraversalBeforeOpeningFirstDirectory() {
        val scope = ShizukuWhitelist(storage.root.canonicalFile, scanAllAppData = true)
        val closed = IOException("Reader closed")
        val failure = runCatching {
            walkChatDirectory(scope.appData, scope, { throw closed }, { _, _ -> error("Unexpected directory open") }) {
                error("Unexpected entry")
            }
        }.exceptionOrNull()
        assertEquals(closed, failure)
    }
}
