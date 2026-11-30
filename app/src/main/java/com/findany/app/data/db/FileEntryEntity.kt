package com.findany.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

internal const val LOCAL_SOURCE = 0
internal const val SHIZUKU_SOURCE = 1

@Entity(
    tableName = "file_entries",
    indices = [
        Index(value = ["lastModified"], orders = [Index.Order.DESC]),
        Index(value = ["category", "lastModified"], orders = [Index.Order.ASC, Index.Order.DESC]),
        Index(value = ["parentPath"]),
    ],
)
data class FileEntryEntity(
    @PrimaryKey val path: String,
    val name: String,
    val nameLower: String,
    val parentPath: String,
    val extension: String,
    val category: Int,
    val size: Long,
    val lastModified: Long,
    val isDir: Boolean,
    @ColumnInfo(defaultValue = "''") val pinyinFull: String = "",
    @ColumnInfo(defaultValue = "''") val pinyinInitials: String = "",
    @ColumnInfo(defaultValue = "0") val sourceType: Int = LOCAL_SOURCE,
)
