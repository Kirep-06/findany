package com.findany.app.data.db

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
                    category INTEGER, extension TEXT
                )
                """.trimIndent(),
            )
            statement.executeUpdate(
                """
                INSERT INTO file_entries VALUES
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
                statement.addBatch("INSERT INTO file_entries VALUES ('/file-$it', 'file-$it', 0, 0, 0, '')")
            }
            statement.executeBatch()
        }
        val results = search("  ")
        assertEquals(200, results.size)
        assertEquals("/Documents/简历.txt", results.first())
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
                statement.addBatch("INSERT INTO file_entries VALUES ('/new-$it', 'new-$it', 99, 0, 0, '')")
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

    private fun search(
        input: String,
        category: Int? = null,
        modifiedSince: Long? = null,
        extensions: String? = null,
    ): List<String> {
        val tokens = searchTokens(input)
        return database.prepareStatement(FILE_NAME_SEARCH).use { statement ->
            repeat(5) { index -> statement.setString(index + 1, tokens.getOrNull(index)) }
            statement.setObject(6, category)
            statement.setObject(7, modifiedSince)
            statement.setString(8, extensions)
            statement.executeQuery().use { results ->
                buildList {
                    while (results.next()) add(results.getString("path"))
                }
            }
        }
    }
}
