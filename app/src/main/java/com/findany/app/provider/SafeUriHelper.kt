package com.findany.app.provider

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.repository.StoragePaths
import com.findany.app.data.shizuku.ShizukuWhitelist
import java.io.File
import java.io.IOException

internal class SafeUriHelper(root: File) {
    private val paths = StoragePaths(root)
    private val chatPaths = ShizukuWhitelist(root)

    fun resolveFile(file: File): File? = resolveStorageItem(file)?.takeIf { it.isFile }

    fun resolveStorageItem(file: File): File? = try {
        if (chatPaths.isAppData(file.toPath()) || !file.exists()) null
        else paths.resolveFile(file.path)?.takeIf {
            !chatPaths.isAppData(it.toPath()) && it.canRead() && (it.isFile || it.isDirectory)
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    suspend fun resolveActionFile(entry: FileEntryEntity, relay: suspend (FileEntryEntity) -> File?): File? =
        when (entry.sourceType) {
            LOCAL_SOURCE -> resolveFile(File(entry.path))
            SHIZUKU_SOURCE -> if (!entry.isDir && chatPaths.appDataFilePath(entry.path) != null) relay(entry) else null
            else -> null
        }

    suspend fun uriForEntry(
        context: Context,
        entry: FileEntryEntity,
        allowLocal: (File) -> Boolean = { true },
        relay: suspend (FileEntryEntity) -> File?,
    ): Uri? {
        val safeFile = resolveActionFile(entry, relay) ?: return null
        if (entry.sourceType == LOCAL_SOURCE && !allowLocal(safeFile)) return null
        return try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", safeFile)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
