package com.findany.app.provider

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider

class FindAnyFileProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("FindAny files can only be opened read-only")
        return super.openFile(uri, mode)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        throw SecurityException("FindAny files cannot be deleted through the provider")
    }
}
