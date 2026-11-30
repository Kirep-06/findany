package com.findany.app.provider

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.findany.app.data.repository.StoragePaths
import java.io.File
import java.io.IOException

internal class SafeUriHelper(root: File) {
    private val paths = StoragePaths(root)

    fun resolveFile(file: File): File? = try {
        val canonical = paths.resolveFile(file.path)
        if (canonical != null && file.exists()) {
            // Resolve links on the original path before checking the final target as well.
            paths.resolveFile(file.toPath().toRealPath().toString())?.takeIf { it.isFile && it.canRead() }
        } else null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    fun uriForFile(context: Context, file: File): Uri? {
        val safeFile = resolveFile(file) ?: return null
        return try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", safeFile)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
