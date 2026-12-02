package com.findany.app.provider

import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.findany.app.FindAnyApp
import com.findany.app.data.indexer.fileExtension
import com.findany.app.data.shizuku.ShizukuRelayCache.Companion.directoryName
import java.io.File
import java.io.FileNotFoundException

class FindAnyFileProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("FindAny files can only be opened read-only")
        if (isRelay(uri)) {
            return readRelay(uri) { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        }
        return super.openFile(uri, mode)
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? =
        openFile(uri, mode)?.let { AssetFileDescriptor(it, 0, AssetFileDescriptor.UNKNOWN_LENGTH) }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        if (isRelay(uri)) {
            return relayMetadata(uri) { super.query(uri, projection, selection, selectionArgs, sortOrder) }
        }
        return super.query(uri, projection, selection, selectionArgs, sortOrder)
    }

    override fun getType(uri: Uri): String {
        if (isRelay(uri)) return relayMetadata(uri) { fileMimeType(fileExtension(it.name)) }
        // Resolve and validate the path through FileProvider without invoking its MIME map.
        super.query(uri, emptyArray(), null, null, null).close()
        return fileMimeType(fileExtension(uri.lastPathSegment.orEmpty()))
    }

    private fun isRelay(uri: Uri): Boolean = uri.pathSegments.firstOrNull() == directoryName

    private fun <T> relayMetadata(uri: Uri, query: (File) -> T): T = try {
        readRelay(uri, query)
    } catch (_: FileNotFoundException) {
        throw SecurityException("Chat file unavailable")
    }

    private fun <T> readRelay(uri: Uri, use: (File) -> T): T {
        val container = (requireNotNull(context).applicationContext as FindAnyApp).container
        return container.relayCache.read(uri.pathSegments, { container.shizuku.currentScope?.filePath(it) != null }, use)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw SecurityException("FindAny files cannot be deleted through the provider")
    }
}
