package com.findany.app.provider

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal fun openLocalDocument(file: File): ParcelFileDescriptor {
    // O_NONBLOCK prevents a raced replacement by a FIFO from blocking a provider thread.
    val flags = OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK
    val fd = try {
        Os.open(file.path, flags, 0)
    } catch (_: ErrnoException) {
        throw FileNotFoundException("Document unavailable")
    }
    return try {
        ParcelFileDescriptor.dup(fd)
    } finally {
        try {
            Os.close(fd)
        } catch (_: ErrnoException) {
            // An interrupted close must not be retried on Linux.
        }
    }
}

internal fun documentIdentity(
    descriptor: ParcelFileDescriptor,
    canonicalPath: String,
    shizuku: Boolean = false,
): DocumentFileIdentity = try {
    val descriptorPath = "/proc/self/fd/${descriptor.fd}"
    val stat = try {
        Os.fstat(descriptor.fileDescriptor)
    } catch (error: ErrnoException) {
        if (!shizuku) throw error
        // This path refers to the open descriptor, even if the original name has been replaced.
        Os.stat(descriptorPath)
    }
    // Deleted or renamed descriptors resolve to a different path, even when the inode is still open.
    if (!OsConstants.S_ISREG(stat.st_mode) || Os.readlink(descriptorPath) != canonicalPath) {
        throw FileNotFoundException("Document moved or replaced")
    }
    stat.documentIdentity()
} catch (_: ErrnoException) {
    throw FileNotFoundException("Document unavailable")
}

internal fun localDocumentIdentity(descriptor: ParcelFileDescriptor, file: File): DocumentFileIdentity {
    val identity = documentIdentity(descriptor, file.path)
    val current = try {
        if (file.canonicalFile != file) throw FileNotFoundException("Document path changed")
        Os.lstat(file.path)
    } catch (_: ErrnoException) {
        throw FileNotFoundException("Document unavailable")
    } catch (_: IOException) {
        throw FileNotFoundException("Document unavailable")
    }
    if (!OsConstants.S_ISREG(current.st_mode) || identity != current.documentIdentity()) {
        throw FileNotFoundException("Document moved or replaced")
    }
    return identity
}

private fun StructStat.documentIdentity() = DocumentFileIdentity(
    st_dev, st_ino, st_size,
    st_mtim.tv_sec * 1_000_000_000 + st_mtim.tv_nsec,
    st_ctim.tv_sec * 1_000_000_000 + st_ctim.tv_nsec,
)
