package com.findany.app.data.indexer

import com.findany.app.data.db.CLEAR_SHIZUKU_SCANS
import com.findany.app.data.db.CREATE_SHIZUKU_SCAN_ENTRIES
import com.findany.app.data.db.DISCARD_SHIZUKU_SCAN
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.db.MARK_CHANGED_SHIZUKU_ENTRIES
import com.findany.app.data.db.MERGE_SHIZUKU_SCAN
import com.findany.app.data.db.REMOVE_MISSING_SHIZUKU_ENTRIES
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.db.ShizukuScanDao
import com.findany.app.data.db.ShizukuScanEntry
import com.findany.app.data.shizuku.CHAT_SCAN_BATCH_SIZE
import com.findany.app.data.shizuku.ChatFile
import com.findany.app.data.shizuku.ChatScanResult
import com.findany.app.data.shizuku.ShizukuWhitelist
import com.findany.app.data.shizuku.readChatScan
import com.findany.app.data.shizuku.writeChatFile
import com.findany.app.data.shizuku.writeChatScanResult
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShizukuSnapshotTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private lateinit var database: Connection
    private lateinit var whitelist: ShizukuWhitelist
    private lateinit var dao: JdbcScanDao
    private val root get() = whitelist.appData

    @Before
    fun createVersionOneIndexAndMigrate() {
        database = DriverManager.getConnection("jdbc:sqlite::memory:")
        val ddl = requireNotNull(System.getProperty("findany.fileEntriesDdl"))
        ddl.lineSequence().filter(String::isNotBlank).forEach { execute(it) }
        whitelist = ShizukuWhitelist(temporary.root.canonicalFile, scanAllAppData = true)
        saveIndexed(root.resolve("pkg/stale.pdf"), 7)
        execute(CREATE_SHIZUKU_SCAN_ENTRIES)
        assertEquals(7L, size(root.resolve("pkg/stale.pdf")))
        dao = JdbcScanDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun stagesMultipleBatchesBeforeOneMergeAndPrunesOnlyTheCompleteRoot() = runBlocking {
        val before = root.resolve("pkg/stale.pdf")
        val local = root.resolve("pkg/local.pdf")
        val sibling = root.resolveSibling("data-copy").resolve("pkg/file.pdf")
        saveIndexed(local, 8, LOCAL_SOURCE)
        saveIndexed(sibling, 9)
        val entries = List(CHAT_SCAN_BATCH_SIZE * 2 + 1) { entry(root.resolve("pkg/file-$it.pdf")) }
        refresh { _, onBatch ->
            read(entries, ChatScanResult.Complete) { batch ->
                onBatch(batch)
                assertEquals(7L, size(before))
                assertNull(size(root.resolve("pkg/file-0.pdf")))
            }
        }
        assertEquals(listOf(500, 500, 1), dao.batchSizes)
        assertEquals(entries.size, count("file_entries") - 2)
        assertNull(size(before))
        assertEquals(8L, size(local))
        assertEquals(9L, size(sibling))
        assertEquals(0, count("shizuku_scan_entries"))
    }

    @Test
    fun truncatedStreamDiscardsStagedBatchesAndKeepsPreviousIndex() = runBlocking {
        val entries = List(CHAT_SCAN_BATCH_SIZE) { entry(root.resolve("pkg/file-$it.pdf")) }
        val failure = runCatching { refresh { _, onBatch -> read(entries, null, onBatch) } }.exceptionOrNull()
        assertTrue(failure is EOFException)
        assertEquals(listOf(500), dao.batchSizes)
        assertPreviousIndexOnly()
    }

    @Test
    fun retainsUnchangedRowsAndClearsStagingFromInterruptedProcess() = runBlocking {
        val unchanged = root.resolve("pkg/unchanged.pdf")
        val abandoned = root.resolve("pkg/abandoned.pdf")
        saveIndexed(unchanged, 1)
        dao.stage(listOf(ShizukuScanEntry("old-scan", indexedEntry(abandoned, 1, 0, false, SHIZUKU_SOURCE))))
        refresh { _, onBatch ->
            read(listOf(entry(unchanged).copy(lastModified = 0)), ChatScanResult.Complete, onBatch)
        }
        val name = database.prepareStatement("SELECT name FROM file_entries WHERE path = ?").use {
            it.setString(1, unchanged.toString())
            it.executeQuery().use { rows ->
                check(rows.next())
                rows.getString(1)
            }
        }
        assertEquals("", name)
        assertNull(size(abandoned))
        assertEquals(0, count("shizuku_scan_entries"))
    }

    @Test
    fun cancelledScanDiscardsStagedBatchesAndKeepsPreviousIndex() = runBlocking {
        val staged = CompletableDeferred<Unit>()
        val scan = launch {
            refresh { _, onBatch ->
                onBatch(listOf(entry(root.resolve("pkg/new.pdf"))))
                staged.complete(Unit)
                awaitCancellation()
            }
        }
        staged.await()
        assertEquals(1, count("shizuku_scan_entries"))
        scan.cancelAndJoin()
        assertPreviousIndexOnly()
    }

    @Test
    fun transactionFailureRollsBackMergedRowsAndDiscardsStaging() = runBlocking {
        val failure = runCatching {
            stageShizukuSnapshot(dao, listOf(root), scan = { _, onBatch ->
                read(listOf(entry(root.resolve("pkg/new.pdf"))), ChatScanResult.Complete, onBatch)
            }) { scanId, completeRoots ->
                transaction {
                    mergeShizukuSnapshot(dao, scanId, completeRoots)
                    throw IOException("Merge interrupted")
                }
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertPreviousIndexOnly()
    }

    @Test
    fun unverifiedSubtreeKeepsItsOldRowsWhileReadableSiblingsAreCleaned() = runBlocking {
        val denied = root.resolve("pkg/private")
        val hidden = denied.resolve("old.pdf")
        val sibling = root.resolve("pkg/private-copy/old.pdf")
        val readable = root.resolve("pkg/public/new.pdf")
        saveIndexed(denied, 0)
        saveIndexed(hidden, 6)
        saveIndexed(sibling, 9)
        saveIndexed(readable, 8)
        val entries = listOf(entry(readable).copy(size = 3))
        refresh { _, onBatch ->
            read(entries, ChatScanResult(unverified = setOf(denied, hidden)), onBatch)
        }
        assertEquals(3L, size(readable))
        assertEquals(6L, size(hidden))
        assertEquals(0L, size(denied))
        assertNull(size(sibling))
        assertNull(size(root.resolve("pkg/stale.pdf")))

        refresh { _, onBatch ->
            read(entries, ChatScanResult.Complete, onBatch)
        }
        assertEquals(3L, size(readable))
        assertNull(size(hidden))
        assertNull(size(denied))
        assertNull(size(root.resolve("pkg/stale.pdf")))
    }

    @Test
    fun missingRootPrunesItsRowsButIncompleteRootPreservesThem() = runBlocking {
        refresh { _, onBatch -> read(emptyList(), ChatScanResult(unverified = setOf(root)), onBatch) }
        assertPreviousIndexOnly()
        refresh { _, onBatch -> read(emptyList(), ChatScanResult.Missing, onBatch) }
        assertEquals(0, count("file_entries"))
    }

    @Test
    fun onlyCompleteRootsPruneWhenOneRefreshContainsMixedResults() = runBlocking {
        val complete = root.resolve("pkg/complete")
        val partial = root.resolve("pkg/partial")
        val completeOld = complete.resolve("old.pdf")
        val partialOld = partial.resolve("old.pdf")
        saveIndexed(completeOld, 10)
        saveIndexed(partialOld, 11)
        stageShizukuSnapshot(dao, listOf(complete, partial), scan = { path, onBatch ->
            val result = if (path == complete) ChatScanResult.Complete else ChatScanResult(unverified = setOf(path))
            read(listOf(entry(path.resolve("new.pdf"))), result, onBatch)
        }) { scanId, completeRoots ->
            transaction { mergeShizukuSnapshot(dao, scanId, completeRoots) }
        }
        assertNull(size(completeOld))
        assertEquals(11L, size(partialOld))
        assertEquals(1L, size(complete.resolve("new.pdf")))
        assertEquals(1L, size(partial.resolve("new.pdf")))
    }

    private suspend fun refresh(scan: suspend (Path, suspend (List<ChatFile>) -> Unit) -> ChatScanResult) {
        stageShizukuSnapshot(dao, listOf(root), scan) { scanId, completeRoots ->
            transaction { mergeShizukuSnapshot(dao, scanId, completeRoots) }
        }
    }

    private suspend fun transaction(block: suspend () -> Unit) {
        database.autoCommit = false
        try {
            block()
            database.commit()
        } catch (failure: Throwable) {
            database.rollback()
            throw failure
        } finally {
            database.autoCommit = true
        }
    }

    private fun assertPreviousIndexOnly() {
        assertEquals(7L, size(root.resolve("pkg/stale.pdf")))
        assertEquals(1, count("file_entries"))
        assertEquals(0, count("shizuku_scan_entries"))
    }

    private fun saveIndexed(path: Path, size: Long, source: Int = SHIZUKU_SOURCE) {
        execute(
            """INSERT INTO file_entries (path, size, sourceType, name, nameLower, parentPath, extension, category,
                lastModified, isDir) VALUES (?, ?, ?, '', '', '', '', 0, 0, 0)""",
            path.toString(), size, source,
        )
    }

    private fun size(path: Path): Long? = database.prepareStatement("SELECT size FROM file_entries WHERE path = ?").use {
        it.setString(1, path.toString())
        it.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else null }
    }

    private fun count(table: String): Int = database.createStatement().use {
        it.executeQuery("SELECT COUNT(*) FROM $table").use { rows ->
            check(rows.next())
            rows.getInt(1)
        }
    }

    private fun execute(sql: String, vararg parameters: Any?) = database.prepareStatement(sql).use { statement ->
        parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        statement.executeUpdate()
    }

    private inner class JdbcScanDao : ShizukuScanDao {
        val batchSizes = mutableListOf<Int>()

        override suspend fun stage(entries: List<ShizukuScanEntry>) {
            batchSizes.add(entries.size)
            database.prepareStatement(
                """INSERT OR REPLACE INTO shizuku_scan_entries (scanId, path, name, nameLower, parentPath, extension,
                    category, size, lastModified, isDir, pinyinFull, pinyinInitials, sourceType)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            ).use { statement ->
                for ((scanId, entry) in entries) {
                    val values = listOf(
                        scanId, entry.path, entry.name, entry.nameLower, entry.parentPath, entry.extension,
                        entry.category, entry.size, entry.lastModified, entry.isDir, entry.pinyinFull,
                        entry.pinyinInitials, entry.sourceType,
                    )
                    values.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
                    statement.addBatch()
                }
                statement.executeBatch()
            }
        }

        override suspend fun mergeEntries(scanId: String) {
            execute(MERGE_SHIZUKU_SCAN, scanId)
        }

        override suspend fun markChanged(scanId: String) {
            execute(MARK_CHANGED_SHIZUKU_ENTRIES, scanId)
        }

        override suspend fun removeMissing(root: String?, prefix: String, end: String, scanId: String) {
            execute(REMOVE_MISSING_SHIZUKU_ENTRIES, root, prefix, end, scanId)
        }

        override suspend fun discard(scanId: String) {
            execute(DISCARD_SHIZUKU_SCAN, scanId)
        }

        override suspend fun clear() {
            execute(CLEAR_SHIZUKU_SCANS)
        }
    }

    private fun entry(path: Path) = ChatFile(path.toString(), 1, 10, false)

    private suspend fun read(
        entries: List<ChatFile>,
        status: ChatScanResult?,
        onBatch: suspend (List<ChatFile>) -> Unit,
    ): ChatScanResult {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            entries.forEach(output::writeChatFile)
            if (status != null) output.writeChatScanResult(status)
        }
        val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        return readChatScan(input, input::close, {}, Path::of, onBatch)
    }
}
