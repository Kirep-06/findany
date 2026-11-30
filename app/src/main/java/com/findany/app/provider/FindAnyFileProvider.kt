package com.findany.app.provider

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.findany.app.FindAnyApp
import com.findany.app.data.shizuku.ShizukuRelayCache
import java.io.FileNotFoundException

class FindAnyFileProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("FindAny files can only be opened read-only")
        val segments = uri.pathSegments
        if (segments.firstOrNull() == ShizukuRelayCache.directoryName) {
            val app = requireNotNull(context).applicationContext as FindAnyApp
            val container = app.container
            if (segments.size != 3 || !container.shizuku.enabled.value) {
                throw FileNotFoundException("Chat file unavailable")
            }
            val file = container.relayCache.resolve(segments[1], segments[2])
                ?: throw FileNotFoundException("Chat file unavailable")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        return super.openFile(uri, mode)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw SecurityException("FindAny files cannot be deleted through the provider")
    }
}
