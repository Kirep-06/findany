package com.findany.app.data.shizuku

import android.content.Context
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserHandle
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.annotation.Keep
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.Executors
import kotlin.system.exitProcess

@Keep
class ChatDirectoryService(context: Context) : IChatDirectoryService.Stub() {
    private val appUid = context.applicationInfo.uid
    private val scanner = Executors.newSingleThreadExecutor()

    override fun scan(
        scanAllAppData: Boolean,
        relativeRoots: List<String>,
        ignoredDirectories: List<String>,
    ): ParcelFileDescriptor {
        requireAppCaller()
        val whitelist = whitelist(scanAllAppData, relativeRoots, ignoredDirectories)
        val root = whitelist.roots.singleOrNull()?.takeIf(whitelist::shouldWalkRoot)
            ?: throw IllegalArgumentException("Expected one app directory scan root")
        val (reader, writer) = ParcelFileDescriptor.createPipe()
        scanner.execute {
            try {
                DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(writer).buffered()).use { output ->
                    // A pipe writer polls as an error when the last reader closes, even if
                    // traversal has not emitted anything and no write has been attempted.
                    val peer = arrayOf(StructPollfd().apply { fd = writer.fileDescriptor })
                    fun checkReader() {
                        try {
                            if (Os.poll(peer, 0) != 0) throw IOException("Chat scan reader closed")
                        } catch (exception: ErrnoException) {
                            throw IOException("Cannot inspect chat scan pipe", exception)
                        }
                    }

                    checkReader()
                    if (!Files.isDirectory(Paths.get(ShizukuWhitelist.ownerStorage))) {
                        throw IOException("Owner storage is unavailable")
                    }
                    val result = walkChatDirectory(root, whitelist, ::checkReader, { directory, visit ->
                        withVerifiedDirectory(directory, whitelist, visit)
                    }, output::writeChatFile)
                    checkReader()
                    output.writeChatScanResult(result)
                }
            } catch (_: IOException) {
                // EOF without the completion marker leaves the previous index intact.
            } catch (_: SecurityException) {
                // This storage view may be unavailable to the Shizuku process.
            }
        }
        return reader
    }

    override fun openRead(
        path: String,
        scanAllAppData: Boolean,
        relativeRoots: List<String>,
        ignoredDirectories: List<String>,
    ): ParcelFileDescriptor? {
        requireAppCaller()
        val whitelist = whitelist(scanAllAppData, relativeRoots, ignoredDirectories)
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

    private fun whitelist(scanAllAppData: Boolean, relativeRoots: List<String>, ignoredDirectories: List<String>) =
        ShizukuWhitelist(File(ShizukuWhitelist.ownerStorage), scanAllAppData, relativeRoots, ignoredDirectories.toSet())

    override fun destroy() {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Invalid service caller")
        exitProcess(0)
    }

    private fun requireAppCaller() {
        if (Binder.getCallingUid() != appUid ||
            UserHandle.getUserHandleForUid(appUid) != UserHandle.getUserHandleForUid(0)
        ) throw SecurityException("Invalid chat directory caller")
    }

    private fun withVerifiedDirectory(directory: Path, whitelist: ShizukuWhitelist, visit: (Path) -> Unit) {
        if (!whitelist.isCanonical(directory)) throw AccessDeniedException(directory.toString())
        val descriptor = openVerified(directory, directory.toString(), directory = true, reportMissing = true)
            ?: throw AccessDeniedException(directory.toString())
        descriptor.use {
            // A pinned parent keeps enumeration confined if its original name is replaced.
            try {
                visit(Paths.get("${descriptorPath(it)}/."))
            } catch (_: NoSuchFileException) {
                // A vanished descriptor anchor does not establish that the original path is absent.
                throw AccessDeniedException(directory.toString())
            }
            if (!pointsTo(it, directory)) throw IOException("Chat directory moved during scan")
        }
    }

    private fun openVerified(
        expected: Path,
        path: String,
        directory: Boolean,
        reportMissing: Boolean = false,
    ): ParcelFileDescriptor? {
        val flags = OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK
        val fd = try {
            Os.open(path, flags, 0)
        } catch (exception: ErrnoException) {
            when (exception.errno) {
                OsConstants.ENOENT -> if (reportMissing) throw NoSuchFileException(path) else return null
                OsConstants.ENOTDIR, OsConstants.ELOOP -> return null
                OsConstants.EACCES, OsConstants.EPERM -> throw AccessDeniedException(path)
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
