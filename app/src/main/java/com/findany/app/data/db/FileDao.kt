package com.findany.app.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

internal const val FILE_NAME_SEARCH = """
    SELECT * FROM file_entries
    WHERE isDir = 0
      AND (:first IS NULL OR instr(nameLower, :first) > 0)
      AND (:second IS NULL OR instr(nameLower, :second) > 0)
      AND (:third IS NULL OR instr(nameLower, :third) > 0)
      AND (:fourth IS NULL OR instr(nameLower, :fourth) > 0)
      AND (:fifth IS NULL OR instr(nameLower, :fifth) > 0)
    ORDER BY lastModified DESC, path ASC
    LIMIT 200
"""

internal fun searchTokens(input: String): List<String> {
    return input.lowercase().splitToSequence(Regex("\\s+"))
        .filter(String::isNotEmpty)
        .take(5)
        .toList()
}

@Dao
abstract class FileDao {
    @Upsert
    abstract suspend fun upsertEntries(entries: List<FileEntryEntity>)

    @Upsert
    abstract suspend fun upsertDirectoryStamps(stamps: List<DirectoryStampEntity>)

    @Query("SELECT EXISTS(SELECT 1 FROM directory_stamps WHERE path = :root)")
    abstract suspend fun hasIndexedRoot(root: String): Boolean

    @Query("SELECT COUNT(*) FROM file_entries WHERE isDir = 0")
    abstract suspend fun countFiles(): Long

    suspend fun searchFileNames(input: String): List<FileEntryEntity> {
        val tokens = searchTokens(input)
        return searchByTokens(
            tokens.getOrNull(0),
            tokens.getOrNull(1),
            tokens.getOrNull(2),
            tokens.getOrNull(3),
            tokens.getOrNull(4),
        )
    }

    @Query(FILE_NAME_SEARCH)
    protected abstract suspend fun searchByTokens(
        first: String?,
        second: String?,
        third: String?,
        fourth: String?,
        fifth: String?,
    ): List<FileEntryEntity>
}
