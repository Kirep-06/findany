package com.findany.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Entity(tableName = "shizuku_scan_entries", primaryKeys = ["scanId", "path"])
data class ShizukuScanEntry(
    val scanId: String,
    @Embedded val entry: FileEntryEntity,
    @ColumnInfo(defaultValue = "0") val changed: Boolean = false,
)

internal const val MARK_CHANGED_SHIZUKU_ENTRIES = """
    UPDATE shizuku_scan_entries SET changed = 1
    WHERE scanId = :scanId AND NOT EXISTS (
        SELECT 1 FROM file_entries AS old
        WHERE old.path = shizuku_scan_entries.path AND old.sourceType = $SHIZUKU_SOURCE
          AND old.size = shizuku_scan_entries.size AND old.lastModified = shizuku_scan_entries.lastModified
          AND old.isDir = shizuku_scan_entries.isDir
    )
"""

internal const val MERGE_SHIZUKU_SCAN = """
    INSERT OR REPLACE INTO file_entries (
        path, name, nameLower, parentPath, extension, category, size, lastModified,
        isDir, pinyinFull, pinyinInitials, sourceType
    )
    SELECT staged.path, staged.name, staged.nameLower, staged.parentPath, staged.extension,
        staged.category, staged.size, staged.lastModified, staged.isDir,
        staged.pinyinFull, staged.pinyinInitials, $SHIZUKU_SOURCE
    FROM shizuku_scan_entries AS staged
    WHERE staged.scanId = :scanId AND staged.changed = 1
"""

internal const val REMOVE_MISSING_SHIZUKU_ENTRIES = """
    DELETE FROM file_entries
    WHERE sourceType = $SHIZUKU_SOURCE AND (path = :root OR (path >= :prefix AND path < :end))
      AND NOT EXISTS (
          SELECT 1 FROM shizuku_scan_entries WHERE scanId = :scanId AND path = file_entries.path
      )
"""

internal const val DISCARD_SHIZUKU_SCAN = "DELETE FROM shizuku_scan_entries WHERE scanId = :scanId"
internal const val CLEAR_SHIZUKU_SCANS = "DELETE FROM shizuku_scan_entries"

@Dao
interface ShizukuScanDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun stage(entries: List<ShizukuScanEntry>)

    @Query(MARK_CHANGED_SHIZUKU_ENTRIES)
    suspend fun markChanged(scanId: String)

    @Query(MERGE_SHIZUKU_SCAN)
    suspend fun mergeEntries(scanId: String)

    @Query(REMOVE_MISSING_SHIZUKU_ENTRIES)
    suspend fun removeMissing(root: String?, prefix: String, end: String, scanId: String)

    @Query(DISCARD_SHIZUKU_SCAN)
    suspend fun discard(scanId: String)

    @Query(CLEAR_SHIZUKU_SCANS)
    suspend fun clear()
}
