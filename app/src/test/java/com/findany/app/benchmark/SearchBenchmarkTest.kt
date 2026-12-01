package com.findany.app.benchmark

import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.REMOVE_SOURCE_PATHS
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.db.queryFileEntries
import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.PinyinConverter
import com.findany.app.data.indexer.fileExtension
import com.findany.app.data.search.SearchSort
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.Locale
import kotlin.math.ceil
import kotlin.random.Random
import kotlin.system.measureNanoTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SearchBenchmarkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun benchmarkFileSearch() {
        val full = (System.getProperty("findany.benchmark") ?: System.getenv("FINDANY_BENCHMARK"))
            .equals("true", ignoreCase = true)
        val scales = if (full) listOf(25_000, 100_000, 300_000) else listOf(2_000)
        val samples = if (full) 100 else 4
        val warmups = if (full) 10 else 2

        println("SQLite JDBC benchmark | $samples samples per cache state | $warmups warmups")
        for (rows in scales) benchmarkScale(rows, samples, warmups)
    }

    private fun benchmarkScale(rows: Int, samples: Int, warmups: Int) {
        val file = tempFolder.newFile("findany-$rows.db")
        val fixtures = generateEntries(rows)
        val elapsed = openDatabase(file).use { database ->
            database.createStatement().use { statement ->
                statement.execute("PRAGMA journal_mode = WAL")
                val ddl = checkNotNull(System.getProperty("findany.fileEntriesDdl"))
                ddl.lineSequence().forEach { statement.execute(it) }
            }
            database.autoCommit = false
            val nanos = measureNanoTime {
                database.prepareStatement(INSERT_ENTRY).use { statement ->
                    fixtures.chunked(BATCH_SIZE).forEach { batch ->
                        batch.forEach(statement::addEntry)
                        statement.executeBatch()
                        database.commit()
                    }
                }
            }
            assertEquals(rows, database.fileCount())
            nanos
        }

        println("\n" + format("%,d rows | batch insert %.2f ms | %,.0f entries/sec", rows, ms(elapsed), rows * 1e9 / elapsed))
        println("| Query                        | Rows | Warm P50 | Warm P95 | Warm P99 | Cold P50 | Cold P95 | Cold P99 |")
        println("|------------------------------|------|----------|----------|----------|----------|----------|----------|")

        openDatabase(file).use { warmDatabase ->
            for (query in queries) {
                val expected = warmDatabase.search(query)
                assertTrue("${query.input} returned no results", expected.isNotEmpty())
                assertTrue(expected.size <= 200)
                assertTrue("Unexpected results for ${query.input}", expected.all(query.matches))
                if (query.sort == SearchSort.Size) {
                    assertTrue(expected.zipWithNext().all { (first, second) -> first.size >= second.size })
                }
                repeat(warmups) { warmDatabase.search(query) }

                val warmTimes = LongArray(samples)
                val coldTimes = LongArray(samples)
                repeat(samples) { index ->
                    coldTimes[index] = openDatabase(file).use { it.measureSearch(query, expected) }
                    warmTimes[index] = warmDatabase.measureSearch(query, expected)
                }
                println(format("| %-28s | %4d | %s | %s |", query.input, expected.size, percentiles(warmTimes), percentiles(coldTimes)))
            }
        }

        if (rows == 100_000) benchmarkIncrementalWrites(file, fixtures)
    }

    private fun benchmarkIncrementalWrites(file: File, fixtures: List<FileEntryEntity>) {
        val changedDirectories = fixtures.take(fixtures.size / 100).groupBy { it.parentPath }
        val updatedTime = FIXTURE_TIME + 365L * 24 * 60 * 60 * 1000
        openDatabase(file).use { database ->
            database.autoCommit = false
            val nanos = measureNanoTime {
                database.prepareStatement("SELECT * FROM file_entries WHERE parentPath = ? AND sourceType = 0").use { children ->
                    database.prepareStatement(UPSERT_ENTRY).use { write ->
                        database.prepareStatement(REMOVE_SOURCE_PATHS).use { delete ->
                            for ((directory, files) in changedDirectories) {
                                children.setString(1, directory)
                                assertEquals(files.size, children.executeQuery().use { it.readEntries() }.size)

                                for ((index, entry) in files.withIndex()) {
                                    if (index % 5 == 0) {
                                        delete.setInt(1, entry.sourceType)
                                        delete.setString(2, entry.path)
                                        delete.addBatch()
                                        val newName = "new_${entry.name}"
                                        val pinyin = PinyinConverter.convert(newName)
                                        write.addEntry(entry.copy(
                                            path = "$directory/$newName", name = newName, nameLower = newName.lowercase(),
                                            lastModified = updatedTime, pinyinFull = pinyin.full, pinyinInitials = pinyin.initials,
                                        ))
                                    } else {
                                        write.addEntry(entry.copy(size = entry.size + 1024, lastModified = updatedTime))
                                    }
                                }
                                delete.executeBatch()
                                write.executeBatch()
                            }
                        }
                    }
                }
                database.commit()
            }
            assertEquals(fixtures.size, database.fileCount())
            database.prepareStatement("SELECT count(*) FROM file_entries WHERE lastModified = ?").use {
                it.setLong(1, updatedTime)
                it.executeQuery().use { results ->
                    assertTrue(results.next())
                    assertEquals(1_000, results.getInt(1))
                }
            }
            println(format("Incremental SQLite sync | %d directories | 200 added / 800 modified / 200 removed | %.2f ms", changedDirectories.size, ms(nanos)))
        }
    }

    private fun openDatabase(file: File): Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").apply {
        createStatement().use { it.execute("PRAGMA synchronous = NORMAL") }
    }

    private fun Connection.fileCount(): Int = createStatement().use { statement ->
        statement.executeQuery("SELECT count(*) FROM file_entries").use {
            check(it.next())
            it.getInt(1)
        }
    }

    private fun Connection.search(query: Query): List<FileEntryEntity> =
        queryFileEntries(query.input, sort = query.sort, includeShizuku = true) { it.readEntries() }

    private fun Connection.measureSearch(query: Query, expected: List<FileEntryEntity>): Long {
        val actual: List<FileEntryEntity>
        val nanos = measureNanoTime { actual = search(query) }
        assertEquals(expected, actual)
        return nanos
    }

    private fun ResultSet.readEntries(): List<FileEntryEntity> = buildList {
        val rows = this@readEntries
        while (rows.next()) add(FileEntryEntity(
            path = rows.getString(1), name = rows.getString(2), nameLower = rows.getString(3),
            parentPath = rows.getString(4), extension = rows.getString(5), category = rows.getInt(6),
            size = rows.getLong(7), lastModified = rows.getLong(8), isDir = rows.getBoolean(9),
            pinyinFull = rows.getString(10), pinyinInitials = rows.getString(11), sourceType = rows.getInt(12),
        ))
    }

    private fun generateEntries(rows: Int): List<FileEntryEntity> {
        val random = Random(2026)
        return List(rows) { index ->
            val stem = when (random.nextInt(1_000)) {
                in 0..6 -> "2026 采购合同.pdf"
                in 7..14 -> "计算机网络 Lab Notes.pdf"
                in 15..28 -> "服务合同 Draft.docx"
                in 29..55 -> "Quarterly Report.pdf"
                else -> filenames.random(random)
            }
            val extension = fileExtension(stem)
            val name = "${stem.substringBeforeLast('.')}-$index.$extension"
            val pinyin = PinyinConverter.convert(name)
            val directoryId = index / 100
            val appDirectory = directoryId % 11 == 10
            val root = if (appDirectory) "Android/data/com.example.reader/files/Download" else roots[directoryId % roots.size]
            val parent = "/storage/emulated/0/$root/202${directoryId % 7}/${directoryId / 7}"
            FileEntryEntity(
                path = "$parent/$name", name = name, nameLower = name.lowercase(), parentPath = parent,
                extension = extension, category = FileCategory.fromExtension(extension).code,
                size = random.nextLong(512, 6L * 1024 * 1024),
                lastModified = FIXTURE_TIME + random.nextInt(180 * 24 * 60).toLong() * 60_000,
                isDir = false, pinyinFull = pinyin.full, pinyinInitials = pinyin.initials,
                sourceType = if (appDirectory) SHIZUKU_SOURCE else 0,
            )
        }
    }

    private fun percentiles(times: LongArray): String {
        times.sort()
        return listOf(0.50, 0.95, 0.99).joinToString(" | ") { percentile ->
            format("%8.2f", ms(times[ceil(times.size * percentile).toInt() - 1]))
        }
    }

    private fun ms(nanos: Long): Double = nanos / 1e6
    private fun format(template: String, vararg values: Any): String = String.format(Locale.ROOT, template, *values)

    private data class Query(
        val input: String,
        val sort: SearchSort = SearchSort.Modified,
        val matches: (FileEntryEntity) -> Boolean,
    )

    companion object {
        private const val BATCH_SIZE = 500
        private const val FIXTURE_TIME = 1_767_225_600_000L
        private const val INSERT_ENTRY = """
            INSERT INTO file_entries (path, name, nameLower, parentPath, extension, category,
                size, lastModified, isDir, pinyinFull, pinyinInitials, sourceType)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """
        private const val UPSERT_ENTRY = INSERT_ENTRY +
            " ON CONFLICT(path) DO UPDATE SET size = excluded.size, lastModified = excluded.lastModified"

        private val roots = listOf("Download", "Documents", "DCIM/Camera", "Pictures/Screenshots", "Movies", "Music", "Download/WeiXin")
        private val filenames = listOf(
            "IMG_20260117.jpg", "Screenshot_2026-02-15.png", "封面设计 Final.webp", "旅行照片.jpg",
            "会议记录 Memo.docx", "简历 Final.pdf", "财务预算.xlsx", "发票 Invoice.pdf", "缓存 Export.pdf",
            "Research Notes.md", "Readme.txt", "讲义 Lecture.pdf", "Slide Deck.pptx", "项目计划.pdf",
            "VID_20260308.mp4", "课程录屏.mp4", "录音.m4a", "Live Session.flac", "App-release.apk",
            "Backup.zip", "项目附件 Archive.7z", "Export_2025.csv", "周报 Week 18.docx", "Resume.pdf",
        )

        private val queries = listOf(
            Query("report") { "report" in it.nameLower },
            Query("2026 合同 pdf") { listOf("2026", "合同", "pdf").all(it.nameLower::contains) },
            Query("jsjwl") { "计算机网络" in it.name },
            Query("hetong") { "合同" in it.name },
            Query("ext:pdf >1m -缓存", SearchSort.Size) { it.extension == "pdf" && it.size > 1_048_576 && "缓存" !in it.name },
        )
    }
}

private fun PreparedStatement.addEntry(entry: FileEntryEntity) {
    setString(1, entry.path)
    setString(2, entry.name)
    setString(3, entry.nameLower)
    setString(4, entry.parentPath)
    setString(5, entry.extension)
    setInt(6, entry.category)
    setLong(7, entry.size)
    setLong(8, entry.lastModified)
    setBoolean(9, entry.isDir)
    setString(10, entry.pinyinFull)
    setString(11, entry.pinyinInitials)
    setInt(12, entry.sourceType)
    addBatch()
}
