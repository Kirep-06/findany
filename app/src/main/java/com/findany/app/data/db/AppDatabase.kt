package com.findany.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal const val CREATE_SHIZUKU_SCAN_ENTRIES = """
    CREATE TABLE IF NOT EXISTS shizuku_scan_entries (
        scanId TEXT NOT NULL, changed INTEGER NOT NULL DEFAULT 0,
        path TEXT NOT NULL, name TEXT NOT NULL, nameLower TEXT NOT NULL,
        parentPath TEXT NOT NULL, extension TEXT NOT NULL, category INTEGER NOT NULL, size INTEGER NOT NULL,
        lastModified INTEGER NOT NULL, isDir INTEGER NOT NULL, pinyinFull TEXT NOT NULL DEFAULT '',
        pinyinInitials TEXT NOT NULL DEFAULT '', sourceType INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(scanId, path)
    )
"""

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(CREATE_SHIZUKU_SCAN_ENTRIES)
    }
}

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS bookmarks")
    }
}

@Database(
    entities = [FileEntryEntity::class, DirectoryStampEntity::class, ShizukuScanEntry::class],
    version = 3,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun fileDao(): FileDao
    abstract fun shizukuScanDao(): ShizukuScanDao
}
