package com.findany.app.data.db

import com.findany.app.data.indexer.PinyinConverter
import java.sql.Connection
import java.sql.DriverManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class FileSearchSqlTest {
    private lateinit var database: Connection

    @Before
    fun createTable() {
        database = DriverManager.getConnection("jdbc:sqlite::memory:")
        database.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE file_entries (
                    path TEXT PRIMARY KEY, nameLower TEXT, lastModified INTEGER, isDir INTEGER,
                    category INTEGER, extension TEXT, pinyinFull TEXT DEFAULT '', pinyinInitials TEXT DEFAULT '',
                    sourceType INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            statement.executeUpdate(
                """
                INSERT INTO file_entries (path, nameLower, lastModified, isDir, category, extension) VALUES
                    ('/Download/2026前端简历.PDF', '2026前端简历.pdf', 30, 0, 1, 'pdf'),
                    ('/Documents/简历.txt', '简历.txt', 40, 0, 1, 'txt'),
                    ('/Download/旧简历.pdf', '旧简历.pdf', 10, 0, 1, 'pdf'),
                    ('/Download/简历目录.pdf', '简历目录.pdf', 50, 1, 0, ''),
                    ('/Download/100%_ok.txt', '100%_ok.txt', 20, 0, 1, 'txt'),
                    ('/Download/简历.jpg', '简历.jpg', 25, 0, 2, 'jpg'),
                    ('/Download/100x_ok.txt', '100x_ok.txt', 20, 0, 1, 'txt')
                """.trimIndent(),
            )
        }
        val entries = database.createStatement().use { statement ->
            statement.executeQuery("SELECT path, nameLower FROM file_entries").use { results ->
                buildList { while (results.next()) add(results.getString(1) to results.getString(2)) }
            }
        }
        database.prepareStatement("UPDATE file_entries SET pinyinFull = ?, pinyinInitials = ? WHERE path = ?").use { statement ->
            for ((path, name) in entries) {
                val pinyin = PinyinConverter.convert(name)
                statement.setString(1, pinyin.full)
                statement.setString(2, pinyin.initials)
                statement.setString(3, path)
                statement.addBatch()
            }
            statement.executeBatch()
        }
    }

    @After
    fun closeTable() {
        database.close()
    }

    @Test
    fun combinesLiteralChineseAndCaseInsensitiveTokensInModifiedTimeOrder() {
        assertEquals(
            listOf("/Download/2026前端简历.PDF", "/Download/旧简历.pdf"),
            search("  简历\u3000PDF  "),
        )
        assertEquals(listOf("/Download/100%_ok.txt"), search("%_"))
        assertEquals(emptyList<String>(), search("简历不存在"))
    }

    @Test
    fun blankInputReturnsAtMost200FilesInModifiedTimeOrder() {
        database.createStatement().use { statement ->
            repeat(200) {
                statement.addBatch("INSERT INTO file_entries (path, nameLower, lastModified, isDir, category, extension) VALUES ('/file-$it', 'file-$it', 0, 0, 0, '')")
            }
            statement.executeBatch()
        }
        val results = search("  ")
        assertEquals(200, results.size)
        assertEquals("/Documents/简历.txt", results.first())
    }

    @Test
    fun combinesPinyinInitialsFullSyllablesAndLiteralTokensWithAnd() {
        val pdfs = listOf("/Download/2026前端简历.PDF", "/Download/旧简历.pdf")
        assertEquals(pdfs, search("JL PDF"))
        assertEquals(pdfs, search("jianli pdf"))
        assertEquals(listOf(pdfs.first()), search("前端 jl jianli .pdf"))
        assertEquals(emptyList<String>(), search("jl webp"))
    }

    @Test
    fun limitsInputToFiveTokens() {
        assertEquals(listOf("a", "b", "c", "d", "e"), searchTokens("A b c d e f"))
    }

    @Test
    fun appliesCategoryAndInclusiveDateCutoffBeforeReturningResults() {
        assertEquals(listOf("/Download/简历.jpg"), search("简历", category = 2))
        assertEquals(
            listOf("/Documents/简历.txt", "/Download/2026前端简历.PDF"),
            search("简历", modifiedSince = 30L),
        )
        assertEquals(listOf("/Download/2026前端简历.PDF"), search("简历 pdf", category = 1, modifiedSince = 30L))
    }

    @Test
    fun matchesWholeExtensionsBeforeApplyingTheResultLimit() {
        database.createStatement().use { statement ->
            repeat(200) {
                statement.addBatch("INSERT INTO file_entries (path, nameLower, lastModified, isDir, category, extension) VALUES ('/new-$it', 'new-$it', 99, 0, 0, '')")
            }
            statement.executeBatch()
        }
        assertEquals(
            listOf("/Download/2026前端简历.PDF", "/Download/旧简历.pdf"),
            search("", extensions = "/pdf/"),
        )
        assertEquals(listOf("/Download/简历.jpg"), search("简历", category = 2, extensions = "/pdf/jpg/"))
        assertEquals(emptyList<String>(), search("", extensions = "/pdfx/"))
        assertEquals(emptyList<String>(), search("", extensions = ""))
        assertEquals(200, search("", extensions = "//").size)
    }

    @Test
    fun removingADirectoryPreservesFilesInSimilarlyNamedFolders() {
        database.createStatement().use { statement ->
            statement.executeUpdate(
                """
                INSERT INTO file_entries (path, nameLower, lastModified, isDir, category, extension) VALUES
                    ('/Download/cache%_', 'cache%_', 10, 1, 0, ''),
                    ('/Download/cache%_/example.txt', 'example.txt', 10, 0, 1, 'txt'),
                    ('/Download/cache%_/sub/nested.txt', 'nested.txt', 10, 0, 1, 'txt'),
                    ('/Download/cache%_-copy/example.txt', 'example.txt', 10, 0, 1, 'txt'),
                    ('/Download/cachexx/example.txt', 'example.txt', 10, 0, 1, 'txt')
                """.trimIndent(),
            )
        }
        database.prepareStatement(REMOVE_DIRECTORY_ENTRIES).use { statement ->
            statement.setString(1, "/Download/cache%_")
            statement.setString(2, "/Download/cache%_/")
            statement.setString(3, "/Download/cache%_0")
            assertEquals(3, statement.executeUpdate())
        }
        assertEquals(
            listOf("/Download/cache%_-copy/example.txt", "/Download/cachexx/example.txt"),
            search("example"),
        )
        assertEquals(emptyList<String>(), search("nested"))
    }

    @Test
    fun sourceFiltersAndCleanupKeepPublicAndChatEntriesIsolated() {
        val local = "/Android/data/example/normal-file.pdf"
        val chat = "/Android/data/example/chat-file.pdf"
        database.createStatement().use {
            it.executeUpdate(
                """
                INSERT INTO file_entries (path, nameLower, lastModified, isDir, extension, sourceType) VALUES
                    ('$local', 'normal-file.pdf', 90, 0, 'pdf', $LOCAL_SOURCE),
                    ('$chat', 'chat-file.pdf', 100, 0, 'pdf', $SHIZUKU_SOURCE)
                """.trimIndent(),
            )
        }
        assertEquals(listOf(local), search("file.pdf"))
        assertEquals(listOf(chat, local), search("file.pdf", includeShizuku = true))

        database.prepareStatement(REMOVE_SOURCE_PATHS).use {
            it.setInt(1, LOCAL_SOURCE)
            it.setString(2, chat)
            assertEquals(0, it.executeUpdate())
        }
        database.prepareStatement(REMOVE_DIRECTORY_ENTRIES).use {
            it.setString(1, "/Android/data")
            it.setString(2, "/Android/data/")
            it.setString(3, "/Android/data0")
            assertEquals(1, it.executeUpdate())
        }
        assertEquals(listOf(chat), search("file.pdf", includeShizuku = true))
        database.prepareStatement(REMOVE_SOURCE_ENTRIES).use {
            it.setInt(1, LOCAL_SOURCE)
            it.executeUpdate()
        }
        assertEquals(listOf(chat), search("file.pdf", includeShizuku = true))

        database.createStatement().use {
            it.executeUpdate("INSERT INTO file_entries (path, nameLower, isDir) VALUES ('$local', 'normal-file.pdf', 0)")
        }
        database.prepareStatement(REMOVE_SOURCE_ENTRIES).use {
            it.setInt(1, SHIZUKU_SOURCE)
            assertEquals(1, it.executeUpdate())
        }
        assertEquals(listOf(local), search("file.pdf", includeShizuku = true))
    }

    private fun search(
        input: String,
        category: Int? = null,
        modifiedSince: Long? = null,
        extensions: String? = null,
        includeShizuku: Boolean = false,
    ): List<String> {
        val tokens = searchTokens(input)
        return database.prepareStatement(FILE_NAME_SEARCH).use { statement ->
            statement.setBoolean(1, includeShizuku)
            repeat(5) { index -> statement.setString(index + 2, tokens.getOrNull(index)) }
            statement.setObject(7, category)
            statement.setObject(8, modifiedSince)
            statement.setString(9, extensions)
            statement.executeQuery().use { results ->
                buildList {
                    while (results.next()) add(results.getString("path"))
                }
            }
        }
    }
}
