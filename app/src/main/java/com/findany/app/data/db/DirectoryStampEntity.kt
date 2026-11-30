package com.findany.app.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "directory_stamps")
data class DirectoryStampEntity(
    @PrimaryKey val path: String,
    val lastModified: Long,
)
