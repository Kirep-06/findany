package com.findany.app.data.db

import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.PinyinConverter
import com.findany.app.data.search.SearchSort
import com.findany.app.data.search.SearchSource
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
                    sourceType INTEGER NOT NULL DEFAULT 0, size INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            statement.executeUpdate(
                """
                INSERT INTO file_entries (path, nameLower, lastModified, isDir, category, extension, size) VALUES
                    ('/Download/2026前端简历.PDF', '2026前端简历.pdf', 30, 0, 1, 'pdf', 1024),
                    ('/Documents/简历.txt', '简历.txt', 40, 0, 1, 'txt', 4096),
                    ('/Download/旧简历.pdf', '旧简历.pdf', 10, 0, 1, 'pdf', 2048),
                    ('/Download/简历目录.pdf', '简历目录.pdf', 50, 1, 0, '', 0),
                    ('/Download/100%_ok.txt', '100%_ok.txt', 20, 0, 1, 'txt', 1023),
                    ('/Download/简历.jpg', '简历.jpg', 25, 0, 2, 'jpg', 1025),
                    ('/Download/100x_ok.txt', '100x_ok.txt', 20, 0, 1, 'txt', 2049)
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
    fun appliesCategoryAndInclusiveDateCutoffBeforeReturningResults() {
        assertEquals(listOf("/Download/简历.jpg"), search("简历", category = 2))
        assertEquals(
            listOf("/Documents/简历.txt", "/Download/2026前端简历.PDF"),
            search("简历", modifiedSince = 30L),
        )
        assertEquals(listOf("/Download/2026前端简历.PDF"), search("简历 pdf", category = 1, modifiedSince = 30L))
    }

    @Test
    fun correctsLegacyTypeScriptCategoriesWithoutChangingOtherFiles() {
        database.createStatement().use { statement ->
            statement.executeUpdate(
                """
                INSERT INTO file_entries (path, nameLower, lastModified, isDir, category, extension, sourceType) VALUES
                    ('/app.ts', 'app.ts', 20, 0, 3, 'ts', $LOCAL_SOURCE),
                    ('/types.d.ts', 'types.d.ts', 10, 0, 3, 'ts', $SHIZUKU_SOURCE),
                    ('/current.ts', 'current.ts', 5, 0, 0, 'ts', $LOCAL_SOURCE),
                    ('/movie.mp4', 'movie.mp4', 30, 0, 3, 'mp4', $LOCAL_SOURCE)
                """.trimIndent(),
            )
            assertEquals(2, statement.executeUpdate(CORRECT_TS_CATEGORIES))
            assertEquals(0, statement.executeUpdate(CORRECT_TS_CATEGORIES))
        }
        assertEquals(listOf("/movie.mp4"), search("", FileCategory.VIDEO.code, includeShizuku = true))
        assertEquals(listOf("/app.ts", "/types.d.ts", "/current.ts"), search("", FileCategory.OTHER.code, includeShizuku = true))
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
    fun combinesTypeTimeAndSourceWithoutGrantingAppDirectoryAccess() {
        val publicFile = "/Download/2026前端简历.PDF"
        val appFile = "/Android/data/example/recent.pdf"
        database.createStatement().use {
            it.executeUpdate(
                """
                INSERT INTO file_entries (path, nameLower, lastModified, isDir, category, extension, sourceType) VALUES
                    ('$appFile', 'recent.pdf', 35, 0, 1, 'pdf', $SHIZUKU_SOURCE),
                    ('/Android/data/example/old.pdf', 'old.pdf', 20, 0, 1, 'pdf', $SHIZUKU_SOURCE),
                    ('/Android/data/example/new-pdf.jpg', 'new-pdf.jpg', 50, 0, 2, 'jpg', $SHIZUKU_SOURCE)
                """.trimIndent(),
            )
        }
        assertEquals(
            listOf(appFile, publicFile),
            search("pdf", category = 1, modifiedSince = 30, includeShizuku = true),
        )
        assertEquals(
            listOf(publicFile),
            search("pdf", 1, 30, includeShizuku = true, source = SearchSource.PublicStorage),
        )
        assertEquals(
            listOf(appFile),
            search("pdf", 1, 30, includeShizuku = true, source = SearchSource.AppDirectories),
        )
        assertEquals(emptyList<String>(), search("pdf", 1, 30, source = SearchSource.AppDirectories))
    }

    @Test
    fun excludesSubstringsFromNamesFullPinyinAndInitials() {
        assertEquals(listOf("/Download/简历.jpg"), search("JL -TXT -qianduan -jjl"))
        assertEquals(emptyList<String>(), search("简历 -jianli"))
        assertEquals(listOf("/Download/100x_ok.txt"), search("100 -%_"))
    }

    @Test
    fun intersectsSyntaxExtensionsWithPickerExtensionsAndSizeBounds() {
        val first = "/Download/2026前端简历.PDF"
        val old = "/Download/旧简历.pdf"
        assertEquals(listOf(first, old), search("ext:.PDF,jpg >=1k <=2KB", extensions = "/pdf/txt/"))
        assertEquals(listOf("/Download/简历.jpg"), search("ext:pdf,jpg >1k <2k"))
        assertEquals(listOf(old), search("ext:pdf >1k <=2kb"))
        assertEquals(emptyList<String>(), search("ext:pdf >=2kb <2k"))
        assertEquals(emptyList<String>(), search("ext:pdf", extensions = "/jpg/"))
    }

    @Test
    fun appliesEachSortToTheFilteredResults() {
        val first = "/Download/2026前端简历.PDF"
        val old = "/Download/旧简历.pdf"
        val text = "/Documents/简历.txt"
        val query = "jl ext:pdf,txt"
        assertEquals(listOf(text, first, old), search(query, sort = SearchSort.Modified))
        assertEquals(listOf(text, old, first), search(query, sort = SearchSort.Size))
        assertEquals(listOf(first, old, text), search(query, sort = SearchSort.Name))
        assertEquals(
            listOf("/Download/100%_ok.txt", "/Download/100x_ok.txt"),
            search("100", sort = SearchSort.Modified),
        )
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

    @Test
    fun documentPageUsesBothCursorFieldsAndFiltersBeforeApplyingTheLimit() {
        database.createStatement().use {
            it.executeUpdate(
                """
                INSERT INTO file_entries (path, nameLower, lastModified, isDir, extension, sourceType, size) VALUES
                    ('/a.pdf', 'a.pdf', 70, 0, 'pdf', $LOCAL_SOURCE, 12),
                    ('/b.pdf', 'b.pdf', 70, 0, 'pdf', $SHIZUKU_SOURCE, 12),
                    ('/c.pdf', 'c.pdf', 70, 0, 'pdf', $LOCAL_SOURCE, 0),
                    ('/d.txt', 'd.txt', 80, 0, 'txt', $LOCAL_SOURCE, 12),
                    ('/e.pdf', 'e.pdf', 80, 1, 'pdf', $LOCAL_SOURCE, 12),
                    ('/f.pdf', 'f.pdf', 71, 0, 'pdf', $LOCAL_SOURCE, 12),
                    ('/g.pdf', 'g.pdf', 69, 0, 'pdf', $LOCAL_SOURCE, 12)
                """.trimIndent(),
            )
        }
        fun page(after: DocumentPageKey?): List<String> {
            val names = Regex(":(\\w+)")
            val args = mapOf(
                "first" to ".", "extensions" to "/pdf/", "includeShizuku" to 0, "pageSize" to 2,
                "afterModified" to after?.lastModified, "afterPath" to after?.path,
            )
            return database.prepareStatement(names.replace(DOCUMENT_SEARCH_PAGE, "?")).use { statement ->
                names.findAll(DOCUMENT_SEARCH_PAGE).forEachIndexed { index, match ->
                    statement.setObject(index + 1, args[match.groupValues[1]])
                }
                statement.executeQuery().use { rows ->
                    buildList { while (rows.next()) add(rows.getString("path")) }
                }
            }
        }
        assertEquals(listOf("/f.pdf", "/a.pdf"), page(null))
        assertEquals(listOf("/c.pdf", "/g.pdf"), page(DocumentPageKey(70, "/a.pdf")))
    }

    @Test
    fun updatesOnlyLocalFileMetadataWithoutReplacingTheIndexedName() {
        val local = "/Download/100%_ok.txt"
        val directory = "/Download/简历目录.pdf"
        val shizuku = "/Android/data/example/files/chat.pdf"
        database.createStatement().use {
            it.executeUpdate(
                "INSERT INTO file_entries (path, nameLower, isDir, sourceType) VALUES ('$shizuku', 'chat.pdf', 0, $SHIZUKU_SOURCE)",
            )
        }
        val query = UPDATE_LOCAL_FILE_METADATA.replace(Regex(":\\w+"), "?")
        database.prepareStatement(query).use {
            it.setLong(1, 42)
            it.setLong(2, 567)
            it.setString(3, local)
            assertEquals(1, it.executeUpdate())
            it.setString(3, directory)
            assertEquals(0, it.executeUpdate())
            it.setString(3, shizuku)
            assertEquals(0, it.executeUpdate())
        }
        database.prepareStatement("SELECT nameLower, size, lastModified FROM file_entries WHERE path = ?").use {
            it.setString(1, local)
            it.executeQuery().use { row ->
                row.next()
                assertEquals("100%_ok.txt", row.getString("nameLower"))
                assertEquals(42L, row.getLong("size"))
                assertEquals(567L, row.getLong("lastModified"))
            }
        }
    }

    private fun search(
        input: String,
        category: Int? = null,
        modifiedSince: Long? = null,
        extensions: String? = null,
        includeShizuku: Boolean = false,
        source: SearchSource = SearchSource.All,
        sort: SearchSort = SearchSort.Modified,
    ): List<String> = database.queryFileEntries(input, sort, category, modifiedSince, extensions, includeShizuku, source) {
        buildList {
            while (it.next()) add(it.getString("path"))
        }
    }
}
