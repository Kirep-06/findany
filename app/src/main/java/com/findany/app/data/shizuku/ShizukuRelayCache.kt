package com.findany.app.data.shizuku

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlin.time.Duration.Companion.hours

internal class ShizukuRelayCache(
    cacheDir: File,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val root by lazy { cacheDir.canonicalFile.toPath().resolve(directoryName) }
    private val lock = Any()
    private val active = mutableSetOf<Path>()

    fun copy(
        name: String,
        input: InputStream,
        length: Long,
        checkAccess: () -> Unit,
    ): File {
        require(isFileName(name) && length >= 0)
        val session = synchronized(lock) {
            checkAccess()
            pruneExpiredLocked()
            Files.createDirectories(root)
            val directory = Files.createDirectory(root.resolve(UUID.randomUUID().toString()))
            active.add(directory)
            directory
        }
        val target = session.resolve(name)
        var published = false
        try {
            Files.newOutputStream(target).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
                var remaining = length
                while (remaining > 0) {
                    checkAccess()
                    val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                    if (read < 0) throw IOException("Chat file changed during copy")
                    output.write(buffer, 0, read)
                    remaining -= read
                }
                if (input.read() != -1) throw IOException("Chat file changed during copy")
            }
            synchronized(lock) {
                checkAccess()
                if (session !in active || target.toRealPath() != target) throw IOException("Invalid relay path")
                Files.setLastModifiedTime(session, FileTime.fromMillis(now()))
                published = true
            }
            return target.toFile()
        } finally {
            synchronized(lock) {
                active.remove(session)
                if (!published) deleteTree(session)
            }
        }
    }

    fun resolve(session: String, name: String): File? = synchronized(lock) {
        if (!sessionId.matches(session) || !isFileName(name)) return@synchronized null
        val directory = root.resolve(session)
        val file = directory.resolve(name)
        try {
            if (isUsableRoot() && directory !in active && !expired(directory) &&
                Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file
            ) file.toFile() else null
        } catch (_: IOException) {
            null
        }
    }

    fun pruneExpired() = synchronized(lock) { pruneExpiredLocked() }

    fun clear() = synchronized(lock) {
        active.clear()
        deleteTree(root)
    }

    private fun pruneExpiredLocked() {
        if (Files.notExists(root, NOFOLLOW_LINKS)) return
        if (!isUsableRoot()) throw IOException("Invalid Shizuku relay cache root")
        Files.newDirectoryStream(root).use { sessions ->
            for (session in sessions) {
                if (session !in active && expired(session)) deleteTree(session)
            }
        }
    }

    private fun isUsableRoot(): Boolean =
        Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root

    private fun expired(path: Path): Boolean =
        Files.getLastModifiedTime(path, NOFOLLOW_LINKS).toMillis() <= now() - lifetimeMillis

    private fun deleteTree(path: Path) {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun isFileName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\u0000' !in name &&
            (File.separatorChar == '/' || File.separatorChar !in name)

    companion object {
        const val directoryName = "shizuku_relay"
        val lifetimeMillis = 24.hours.inWholeMilliseconds
        private val sessionId = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    }
}
