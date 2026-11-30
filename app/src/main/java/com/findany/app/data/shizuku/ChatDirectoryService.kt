package com.findany.app.data.shizuku

import android.content.Context
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserHandle
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.Keep
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.Executors
import kotlin.system.exitProcess

@Keep
class ChatDirectoryService(context: Context) : IChatDirectoryService.Stub() {
    private val appUid = context.applicationInfo.uid
    private val whitelist = ShizukuWhitelist(File(ShizukuWhitelist.ownerStorage))
    private val scanner = Executors.newSingleThreadExecutor()

    override fun scan(rootIndex: Int): ParcelFileDescriptor {
        requireAppCaller()
        val root = whitelist.roots.getOrNull(rootIndex) ?: throw IllegalArgumentException("Unknown chat directory")
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        scanner.execute {
            try {
                DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(writer).buffered()).use { output ->
                    walk(root, output)
                    output.writeBoolean(false)
                }
            } catch (_: IOException) {
                // EOF without the completion marker leaves the previous index intact.
            } catch (_: SecurityException) {
                // This storage view may be unavailable to the Shizuku process.
            }
        }
        return reader
    }

    override fun openRead(path: String): ParcelFileDescriptor? {
        requireAppCaller()
        val file = whitelist.resolve(path) ?: return null
        return try {
            val parent = file.toPath().parent
            val directory = openVerified(parent, parent.toString(), directory = true) ?: return null
            directory.use {
                openVerified(file.toPath(), "${descriptorPath(it)}/${file.name}", directory = false)
            }
        } catch (_: IOException) {
            null
        }
    }

    override fun destroy() {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Invalid service caller")
        exitProcess(0)
    }

    private fun requireAppCaller() {
        if (Binder.getCallingUid() != appUid ||
            UserHandle.getUserHandleForUid(appUid) != UserHandle.getUserHandleForUid(0)
        ) throw SecurityException("Invalid chat directory caller")
    }

    private fun walk(root: Path, output: DataOutputStream) {
        val pending = ArrayDeque<Path>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val directory = pending.removeLast()
            if (!isCanonical(directory)) continue
            val descriptor = openVerified(directory, directory.toString(), directory = true) ?: continue
            descriptor.use {
                val anchor = Paths.get("${descriptorPath(it)}/.")
                // A pinned parent keeps directory enumeration confined even if its original name is replaced.
                Files.walkFileTree(anchor, emptySet(), 1, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        writeEntry(output, directory, attrs)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        val child = directory.resolve(file.fileName)
                        if (attrs.isDirectory) pending.add(child)
                        else if (attrs.isRegularFile && isCanonical(child)) writeEntry(output, child, attrs)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                        if (exc is NoSuchFileException && file != anchor) return FileVisitResult.CONTINUE
                        throw exc
                    }
                })
                if (!pointsTo(it, directory)) throw IOException("Chat directory moved during scan")
            }
        }
    }

    private fun writeEntry(output: DataOutputStream, path: Path, attrs: BasicFileAttributes) {
        output.writeBoolean(true)
        output.writeUTF(path.toString())
        output.writeLong(if (attrs.isDirectory) 0L else attrs.size())
        output.writeLong(attrs.lastModifiedTime().toMillis())
        output.writeBoolean(attrs.isDirectory)
    }

    private fun isCanonical(path: Path): Boolean = try {
        whitelist.isCanonical(path)
    } catch (_: NoSuchFileException) {
        false
    }

    private fun openVerified(expected: Path, path: String, directory: Boolean): ParcelFileDescriptor? {
        val flags = OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK
        val fd = try {
            Os.open(path, flags, 0)
        } catch (exception: ErrnoException) {
            when (exception.errno) {
                OsConstants.ENOENT, OsConstants.ENOTDIR, OsConstants.ELOOP -> return null
            }
            throw IOException("Cannot open chat content", exception)
        }
        try {
            val mode = Os.fstat(fd).st_mode
            if (!(if (directory) OsConstants.S_ISDIR(mode) else OsConstants.S_ISREG(mode))) return null
            val result = ParcelFileDescriptor.dup(fd)
            if (pointsTo(result, expected)) return result
            result.close()
            return null
        } catch (exception: ErrnoException) {
            throw IOException("Cannot inspect chat content", exception)
        } finally {
            try {
                Os.close(fd)
            } catch (_: ErrnoException) {
                // The descriptor must not be closed again after an interrupted close.
            }
        }
    }

    private fun descriptorPath(fd: ParcelFileDescriptor) = "/proc/self/fd/${fd.fd}"

    private fun pointsTo(fd: ParcelFileDescriptor, path: Path): Boolean = try {
        Os.readlink(descriptorPath(fd)) == path.toString()
    } catch (_: ErrnoException) {
        false
    }
}
