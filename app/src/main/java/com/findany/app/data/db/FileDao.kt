package com.findany.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.findany.app.data.search.ParsedSearchQuery
import com.findany.app.data.search.SearchOptions
import com.findany.app.data.search.SearchSort
import kotlinx.coroutines.flow.Flow

private const val MATCH_FILE_NAME = """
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
"""

private const val SEARCHABLE_FILES = """
    SELECT * FROM file_entries
    WHERE isDir = 0
      AND (sourceType = $LOCAL_SOURCE OR (:includeShizuku AND sourceType = $SHIZUKU_SOURCE))
"""

private const val FILE_NAME_SEARCH_CONDITIONS = SEARCHABLE_FILES + """
      AND (:sourceFilter IS NULL OR sourceType = :sourceFilter)
""" + MATCH_FILE_NAME + """
      AND (:excludeFirst IS NULL OR NOT (instr(nameLower, :excludeFirst) > 0
          OR instr(pinyinFull, :excludeFirst) > 0 OR instr(pinyinInitials, :excludeFirst) > 0))
      AND (:excludeSecond IS NULL OR NOT (instr(nameLower, :excludeSecond) > 0
          OR instr(pinyinFull, :excludeSecond) > 0 OR instr(pinyinInitials, :excludeSecond) > 0))
      AND (:excludeThird IS NULL OR NOT (instr(nameLower, :excludeThird) > 0
          OR instr(pinyinFull, :excludeThird) > 0 OR instr(pinyinInitials, :excludeThird) > 0))
      AND (:category IS NULL OR category = :category)
      AND (:modifiedSince IS NULL OR lastModified >= :modifiedSince)
      AND (:extensions IS NULL OR instr(:extensions, '/' || extension || '/') > 0)
      AND (:queryExtensions IS NULL OR instr(:queryExtensions, '/' || extension || '/') > 0)
      AND (:minSize IS NULL OR size >= :minSize)
      AND (:maxSize IS NULL OR size <= :maxSize)
"""

internal const val FILE_NAME_SEARCH = FILE_NAME_SEARCH_CONDITIONS + " ORDER BY lastModified DESC, path ASC LIMIT 200"
internal const val FILE_SIZE_SEARCH = FILE_NAME_SEARCH_CONDITIONS + " ORDER BY size DESC, path ASC LIMIT 200"
internal const val FILE_AZ_SEARCH = FILE_NAME_SEARCH_CONDITIONS + " ORDER BY nameLower ASC, path ASC LIMIT 200"

internal const val DOCUMENT_SEARCH_PAGE = SEARCHABLE_FILES + MATCH_FILE_NAME + """
      AND (:extensions IS NULL OR instr(:extensions, '/' || extension || '/') > 0)
      AND lastModified <= coalesce(:afterModified, 9223372036854775807)
      AND (:afterPath IS NULL OR lastModified < :afterModified OR path > :afterPath)
    ORDER BY lastModified DESC, path ASC
    LIMIT :pageSize
"""

internal const val UPDATE_LOCAL_FILE_METADATA = """
    UPDATE file_entries SET size = :size, lastModified = :modified
    WHERE path = :path AND sourceType = $LOCAL_SOURCE AND isDir = 0
"""

internal const val REMOVE_DIRECTORY_ENTRIES =
    "DELETE FROM file_entries WHERE sourceType = $LOCAL_SOURCE AND " +
        "((path = :path AND isDir = 1) OR (path >= :prefix AND path < :end))"

internal const val REMOVE_SOURCE_ENTRIES = "DELETE FROM file_entries WHERE sourceType = :source"
internal const val REMOVE_SOURCE_PATHS = "DELETE FROM file_entries WHERE sourceType = :source AND path IN (:paths)"
internal const val CORRECT_TS_CATEGORIES = "UPDATE file_entries SET category = 0 WHERE extension = 'ts' AND category = 3"

data class IndexedPath(val path: String, val isDir: Boolean)
data class IndexedFileMetadata(val path: String, val size: Long, val lastModified: Long)
internal data class DocumentPageKey(val lastModified: Long, val path: String)

@Dao
abstract class FileDao {
    @Upsert
    abstract suspend fun upsertEntries(entries: List<FileEntryEntity>)

    @Query(CORRECT_TS_CATEGORIES)
    abstract suspend fun correctTsCategories()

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

    @Query("SELECT path, isDir FROM file_entries WHERE sourceType = :source AND path > :after ORDER BY path LIMIT 500")
    abstract suspend fun indexedSourcePaths(source: Int, after: String): List<IndexedPath>

    @Query("""
        SELECT path, size, lastModified FROM file_entries
        WHERE sourceType = $LOCAL_SOURCE AND isDir = 0 AND path > :after
        ORDER BY path LIMIT 256
    """)
    abstract suspend fun localMetadataPage(after: String): List<IndexedFileMetadata>

    @Query(UPDATE_LOCAL_FILE_METADATA)
    abstract suspend fun updateLocalMetadata(path: String, size: Long, modified: Long)

    @Query(DOCUMENT_SEARCH_PAGE)
    abstract suspend fun documentPage(
        first: String?, second: String?, third: String?, fourth: String?, fifth: String?,
        extensions: String?, includeShizuku: Boolean, afterModified: Long?, afterPath: String?, pageSize: Int,
    ): List<FileEntryEntity>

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

    @Query("SELECT EXISTS(SELECT 1 FROM file_entries WHERE sourceType = $SHIZUKU_SOURCE)")
    abstract fun observeAppDirectoryIndex(): Flow<Boolean>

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

    internal suspend fun searchFileNames(
        parsed: ParsedSearchQuery,
        options: SearchOptions,
        extensions: String?,
        includeShizuku: Boolean,
    ): List<FileEntryEntity> {
        val search = when (options.sort) {
            SearchSort.Modified -> ::searchByModified
            SearchSort.Size -> ::searchBySize
            SearchSort.Name -> ::searchByName
        }
        val tokens = parsed.includeTokens
        val excluded = parsed.excludeTokens
        return search(
            tokens.getOrNull(0),
            tokens.getOrNull(1),
            tokens.getOrNull(2),
            tokens.getOrNull(3),
            tokens.getOrNull(4),
            excluded.getOrNull(0),
            excluded.getOrNull(1),
            excluded.getOrNull(2),
            options.category,
            options.modifiedSince,
            extensions,
            parsed.encodedExtensions,
            parsed.minSizeBytes,
            parsed.maxSizeBytes,
            includeShizuku,
            options.source.sourceType,
        )
    }

    @Query(FILE_NAME_SEARCH)
    protected abstract suspend fun searchByModified(
        first: String?, second: String?, third: String?, fourth: String?, fifth: String?,
        excludeFirst: String?, excludeSecond: String?, excludeThird: String?,
        category: Int?, modifiedSince: Long?, extensions: String?, queryExtensions: String?,
        minSize: Long?, maxSize: Long?, includeShizuku: Boolean, sourceFilter: Int?,
    ): List<FileEntryEntity>

    @Query(FILE_SIZE_SEARCH)
    protected abstract suspend fun searchBySize(
        first: String?, second: String?, third: String?, fourth: String?, fifth: String?,
        excludeFirst: String?, excludeSecond: String?, excludeThird: String?,
        category: Int?, modifiedSince: Long?, extensions: String?, queryExtensions: String?,
        minSize: Long?, maxSize: Long?, includeShizuku: Boolean, sourceFilter: Int?,
    ): List<FileEntryEntity>

    @Query(FILE_AZ_SEARCH)
    protected abstract suspend fun searchByName(
        first: String?, second: String?, third: String?, fourth: String?, fifth: String?,
        excludeFirst: String?, excludeSecond: String?, excludeThird: String?,
        category: Int?, modifiedSince: Long?, extensions: String?, queryExtensions: String?,
        minSize: Long?, maxSize: Long?, includeShizuku: Boolean, sourceFilter: Int?,
    ): List<FileEntryEntity>
}
