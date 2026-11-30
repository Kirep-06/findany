package com.findany.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

internal const val FILE_NAME_SEARCH = """
    SELECT * FROM file_entries
    WHERE isDir = 0
      AND (sourceType = $LOCAL_SOURCE OR (:includeShizuku AND sourceType = $SHIZUKU_SOURCE))
      AND (:first IS NULL OR instr(nameLower, :first) > 0
          OR instr(pinyinFull, :first) > 0 OR instr(pinyinInitials, :first) > 0)
      AND (:second IS NULL OR instr(nameLower, :second) > 0
          OR instr(pinyinFull, :second) > 0 OR instr(pinyinInitials, :second) > 0)
      AND (:third IS NULL OR instr(nameLower, :third) > 0
          OR instr(pinyinFull, :third) > 0 OR instr(pinyinInitials, :third) > 0)
      AND (:fourth IS NULL OR instr(nameLower, :fourth) > 0
          OR instr(pinyinFull, :fourth) > 0 OR instr(pinyinInitials, :fourth) > 0)
      AND (:fifth IS NULL OR instr(nameLower, :fifth) > 0
          OR instr(pinyinFull, :fifth) > 0 OR instr(pinyinInitials, :fifth) > 0)
      AND (:category IS NULL OR category = :category)
      AND (:modifiedSince IS NULL OR lastModified >= :modifiedSince)
      AND (:extensions IS NULL OR instr(:extensions, '/' || extension || '/') > 0)
    ORDER BY lastModified DESC, path ASC
    LIMIT 200
"""

internal fun searchTokens(input: String): List<String> {
    return input.lowercase().splitToSequence(searchWhitespace)
        .filter(String::isNotEmpty)
        .take(5)
        .toList()
}

private val searchWhitespace = Regex("[\\s\\p{Z}]+")

internal const val REMOVE_DIRECTORY_ENTRIES =
    "DELETE FROM file_entries WHERE sourceType = $LOCAL_SOURCE AND " +
        "((path = :path AND isDir = 1) OR (path >= :prefix AND path < :end))"

internal const val REMOVE_SOURCE_ENTRIES = "DELETE FROM file_entries WHERE sourceType = :source"
internal const val REMOVE_SOURCE_PATHS = "DELETE FROM file_entries WHERE sourceType = :source AND path IN (:paths)"

@Dao
abstract class FileDao {
    @Upsert
    abstract suspend fun upsertEntries(entries: List<FileEntryEntity>)

    @Upsert
    abstract suspend fun upsertDirectoryStamps(stamps: List<DirectoryStampEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertMissingDirectoryStamps(stamps: List<DirectoryStampEntity>)

    @Query("SELECT * FROM directory_stamps")
    abstract suspend fun directoryStamps(): List<DirectoryStampEntity>

    @Query("SELECT lastModified FROM directory_stamps WHERE path = :path")
    abstract suspend fun directoryStamp(path: String): Long?

    @Query("SELECT * FROM file_entries WHERE parentPath = :directory AND sourceType = :source")
    abstract suspend fun indexedChildren(directory: String, source: Int): List<FileEntryEntity>

    @Query("SELECT * FROM file_entries WHERE path = :path AND sourceType = :source")
    abstract suspend fun entryByPath(path: String, source: Int): FileEntryEntity?

    @Query("SELECT * FROM file_entries WHERE sourceType = :source")
    abstract suspend fun entriesBySource(source: Int): List<FileEntryEntity>

    @Query("""
        SELECT * FROM file_entries
        WHERE sourceType = $LOCAL_SOURCE AND path > :after AND pinyinFull = '' AND name GLOB '*[一-鿿]*'
        ORDER BY path LIMIT 500
    """)
    abstract suspend fun entriesNeedingPinyin(after: String): List<FileEntryEntity>

    @Query(REMOVE_SOURCE_PATHS)
    abstract suspend fun removeEntries(paths: List<String>, source: Int)

    @Query(REMOVE_DIRECTORY_ENTRIES)
    abstract suspend fun removeSubtreeEntries(path: String, prefix: String, end: String)

    @Query("DELETE FROM directory_stamps WHERE path = :path OR (path >= :prefix AND path < :end)")
    abstract suspend fun removeSubtreeStamps(path: String, prefix: String, end: String)

    @Query("SELECT COUNT(*) FROM file_entries WHERE isDir = 0")
    abstract suspend fun countFiles(): Long

    @Query("SELECT COUNT(*) FROM file_entries WHERE isDir = 0")
    abstract fun observeFileCount(): Flow<Long>

    @Query("""
        SELECT DISTINCT extension FROM file_entries WHERE isDir = 0
          AND (sourceType = $LOCAL_SOURCE OR (:includeShizuku AND sourceType = $SHIZUKU_SOURCE))
    """)
    abstract suspend fun indexedExtensions(includeShizuku: Boolean): List<String>

    @Query(REMOVE_SOURCE_ENTRIES)
    abstract suspend fun clearEntries(source: Int)

    @Query("DELETE FROM directory_stamps")
    abstract suspend fun clearDirectoryStamps()

    @Query("""
        DELETE FROM file_entries WHERE path = :path AND sourceType = :source
          AND isDir = 0 AND lastModified = :modified AND size = :size
    """)
    abstract suspend fun removeFile(path: String, source: Int, modified: Long, size: Long)

    @Query("SELECT * FROM bookmarks ORDER BY name COLLATE NOCASE, path")
    abstract fun observeBookmarks(): Flow<List<BookmarkEntity>>

    @Upsert
    abstract suspend fun saveBookmark(bookmark: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE path = :path")
    abstract suspend fun removeBookmark(path: String)

    internal suspend fun searchFileNames(
        tokens: List<String>,
        category: Int?,
        modifiedSince: Long?,
        extensions: String?,
        includeShizuku: Boolean,
    ): List<FileEntryEntity> {
        return searchByTokens(
            tokens.getOrNull(0),
            tokens.getOrNull(1),
            tokens.getOrNull(2),
            tokens.getOrNull(3),
            tokens.getOrNull(4),
            category,
            modifiedSince,
            extensions,
            includeShizuku,
        )
    }

    @Query(FILE_NAME_SEARCH)
    protected abstract suspend fun searchByTokens(
        first: String?,
        second: String?,
        third: String?,
        fourth: String?,
        fifth: String?,
        category: Int?,
        modifiedSince: Long?,
        extensions: String?,
        includeShizuku: Boolean,
    ): List<FileEntryEntity>
}
