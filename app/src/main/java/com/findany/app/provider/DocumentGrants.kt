package com.findany.app.provider

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

internal data class DocumentFileIdentity(
    val device: Long,
    val inode: Long,
    val size: Long,
    val modifiedNanos: Long,
    val changedNanos: Long,
) {
    val modifiedMillis get() = modifiedNanos / 1_000_000

    fun storageKey(): String = "$device,$inode,$size,$modifiedNanos,$changedNanos"

    companion object {
        fun fromStorageKey(key: String): DocumentFileIdentity {
            val (device, inode, size, modified, changed) = key.split(',').map(String::toLong)
            return DocumentFileIdentity(device, inode, size, modified, changed)
        }
    }
}

internal data class DocumentGrant(
    val relativePath: String,
    val shizuku: Boolean,
    val identity: DocumentFileIdentity,
) {
    fun verify(current: DocumentFileIdentity) {
        if (identity != current) throw FileNotFoundException("Document moved or replaced, select it again")
    }
}

internal class DocumentGrants(private val store: Store) {
    interface Store {
        fun query(sql: String, args: Array<String>): List<String>?
        fun insert(sql: String, args: Array<String>)
    }

    constructor(context: Context) : this(GrantDatabase(context))

    fun issue(relativePath: String, shizuku: Boolean, identity: DocumentFileIdentity): String = try {
        val args = arrayOf(relativePath, if (shizuku) "1" else "0", identity.storageKey())
        val existing = store.query(findId, args)?.single()
        if (existing != null) {
            existing
        } else {
            // Autocommit finishes before this ID can be returned. The unique key also
            // makes concurrent listings of the same file agree on the winning ID.
            store.insert(insertGrant, args + (prefix + UUID.randomUUID()))
            store.query(findId, args)?.single() ?: throw IOException("Could not save document ID")
        }
    } catch (error: SQLiteException) {
        throw IOException("Could not save document ID", error)
    }

    fun requireGrant(id: String): DocumentGrant {
        if (!id.startsWith(prefix) || id.length != prefix.length + 36) throw unavailable()
        return try {
            val (path, shizuku, identity) = store.query(findGrant, arrayOf(id)) ?: throw unavailable()
            DocumentGrant(path, shizuku == "1", DocumentFileIdentity.fromStorageKey(identity))
        } catch (error: SQLiteException) {
            throw unavailable().apply { initCause(error) }
        }
    }

    private fun unavailable() = FileNotFoundException("Document unavailable, select the file again")

    private class GrantDatabase(context: Context) :
        SQLiteOpenHelper(context, "saf-grants.db", null, 1), Store {
        override fun onCreate(db: SQLiteDatabase) = db.execSQL(schema)

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
            error("Unsupported document grant database upgrade")

        override fun query(sql: String, args: Array<String>): List<String>? =
            readableDatabase.rawQuery(sql, args).use { cursor ->
                if (cursor.moveToFirst()) List(cursor.columnCount, cursor::getString) else null
            }

        override fun insert(sql: String, args: Array<String>) = writableDatabase.execSQL(sql, args)
    }

    companion object {
        const val prefix = "file-v2:"
        const val schema = """
            CREATE TABLE document_grants (
                id TEXT PRIMARY KEY NOT NULL,
                path TEXT NOT NULL,
                shizuku INTEGER NOT NULL,
                identity TEXT NOT NULL,
                UNIQUE(path, shizuku, identity)
            )
        """
        private const val findId = "SELECT id FROM document_grants WHERE path = ? AND shizuku = ? AND identity = ?"
        private const val findGrant = "SELECT path, shizuku, identity FROM document_grants WHERE id = ?"
        private const val insertGrant = "INSERT OR IGNORE INTO document_grants (path, shizuku, identity, id) VALUES (?, ?, ?, ?)"
    }
}
