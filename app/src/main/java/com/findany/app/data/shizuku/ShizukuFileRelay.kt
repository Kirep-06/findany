package com.findany.app.data.shizuku

import android.os.ParcelFileDescriptor
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.SHIZUKU_SOURCE
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Path
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

internal class ShizukuFileRelay(
    private val client: ShizukuClient,
    private val cache: ShizukuRelayCache,
) {
    suspend fun copy(
        entry: FileEntryEntity,
        batch: ShizukuRelayCache.Batch,
        checkCancellation: () -> Unit = {},
    ): File? {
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
            descriptor.use {
                copyFrom(path, it, it.statSize, batch = batch, checkAccess = checkAccess)
            }
        } catch (error: RelayQuotaException) {
            throw error
        } catch (_: IOException) {
            null
        } catch (_: DirectoryIteratorException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    fun copyFrom(
        path: Path,
        descriptor: ParcelFileDescriptor,
        length: Long,
        validateSource: () -> Unit = {},
        batch: ShizukuRelayCache.Batch,
        checkAccess: () -> Unit,
    ): File {
        if (length < 0) throw FileNotFoundException("App file size unavailable")
        return ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor.fileDescriptor)).use { input ->
            cache.copy(path, input, length, validateSource, batch, checkAccess)
        }
    }
}
