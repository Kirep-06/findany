package com.findany.app.data.shizuku

import android.os.ParcelFileDescriptor
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.SHIZUKU_SOURCE
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

internal class ShizukuFileRelay(
    private val client: ShizukuClient,
    private val cache: ShizukuRelayCache,
) {
    suspend fun copy(entry: FileEntryEntity, checkCancellation: () -> Unit = {}): File? {
        if (entry.sourceType != SHIZUKU_SOURCE || entry.isDir) return null
        val scope = client.currentScope ?: return null
        val path = scope.filePath(entry.path) ?: return null
        val jobContext = coroutineContext
        val checkAccess = {
            jobContext.ensureActive()
            checkCancellation()
            if (!client.canAccess || client.currentScope != scope) {
                throw FileNotFoundException("App file access unavailable")
            }
        }
        return try {
            checkAccess()
            val descriptor = client.openRead(entry.path, scope) ?: return null
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                val length = descriptor.statSize
                if (length < 0) return null
                cache.copy(path.fileName.toString(), input, length, checkAccess)
            }
        } catch (_: IOException) {
            null
        } catch (_: DirectoryIteratorException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
