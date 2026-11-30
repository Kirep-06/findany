package com.findany.app.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [FileEntryEntity::class, DirectoryStampEntity::class, BookmarkEntity::class],
    version = 1,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun fileDao(): FileDao
}
