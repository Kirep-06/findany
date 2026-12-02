package com.findany.app.data.shizuku

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlin.time.Duration.Companion.hours

internal class RelayQuotaException(val limit: Limit) : FileNotFoundException(limit.description) {
    enum class Limit(val description: String) {
        FileSize("File exceeds the relay size limit"),
        BatchSize("Selection exceeds the relay batch size limit"),
        CacheSpace("Not enough relay cache space"),
    }
}

internal class ShizukuRelayCache(
    cacheDir: File,
    private val revoke: (List<String>) -> Unit = {},
    private val limits: Limits = Limits(),
    private val usableSpace: (File) -> Long = File::getUsableSpace,
    private val now: () -> Long = System::currentTimeMillis,
) {
    data class Limits(
        val file: Long = 128L * 1024 * 1024,
        val batch: Long = 256L * 1024 * 1024,
        val cache: Long = 512L * 1024 * 1024,
        val freeSpaceFloor: Long = 32L * 1024 * 1024,
    )

    private val root by lazy { cacheDir.canonicalFile.toPath().resolve(directoryName) }
    private val lock = Any()
    private val active = mutableMapOf<Path, String?>()
    private val reservations = mutableSetOf<Batch>()

    fun canRelay(length: Long): Boolean = length in 0..limits.file

    fun beginBatch(lengths: List<Long>): Batch = synchronized(lock) {
        val total = lengths.fold(0L) { total, length ->
            checkFileSize(length)
            (total + length).also(::checkBatchSize)
        }
        Batch(total, lengths).also { batch ->
            if (lengths.isNotEmpty()) {
                checkCapacity(batch.remaining)
            }
            reservations.add(batch)
        }
    }

    inner class Batch internal constructor(internal var total: Long, lengths: List<Long>) : Closeable {
        internal var remaining = total + lengths.size * entryOverhead
        internal var written = 0L
        internal val estimates = ArrayDeque(lengths)
        private val copies = mutableListOf<Path>()

        internal fun record(target: Path) {
            copies.add(target)
        }

        fun commit(): Unit = synchronized(lock) {
            check(remaining == 0L)
            copies.clear()
            reservations.remove(this)
        }

        fun <T : Closeable> openForDelivery(checkAccess: () -> Unit, open: () -> T): T {
            checkAccess()
            val descriptor = open()
            try {
                checkAccess()
                commit()
                return descriptor
            } catch (failure: Throwable) {
                try {
                    descriptor.close()
                } catch (closeError: IOException) {
                    failure.addSuppressed(closeError)
                }
                throw failure
            }
        }

        override fun close(): Unit = synchronized(lock) {
            reservations.remove(this)
            var failure: Exception? = null
            for (target in copies) {
                try {
                    try {
                        revoke(segments(target))
                    } finally {
                        if (isUsableRoot()) deleteTree(target.parent.parent)
                    }
                } catch (error: IOException) {
                    failure = failure?.apply { addSuppressed(error) } ?: error
                } catch (error: SecurityException) {
                    failure = failure?.apply { addSuppressed(error) } ?: error
                }
            }
            copies.clear()
            failure?.let { throw it }
        }
    }

    fun copy(
        source: Path,
        input: InputStream,
        length: Long,
        validateSource: () -> Unit = {},
        batch: Batch? = null,
        checkAccess: () -> Unit,
    ): File {
        val name = source.fileName.toString()
        require(source.isAbsolute && source == source.normalize())
        require(isFileName(name) && length >= 0)
        var standalone: Batch? = null
        try {
            val (reservation, session) = synchronized(lock) {
                checkAccess()
                val reserved = batch ?: beginBatch(listOf(length)).also { standalone = it }
                check(reserved in reservations)
                checkFileSize(length)
                val change = length - reserved.estimates.first()
                checkBatchSize(reserved.total + change)
                if (change > 0) checkCapacity(change)
                val directory = Files.createDirectory(root.resolve(UUID.randomUUID().toString()))
                reserved.estimates.removeFirst()
                reserved.total += change
                reserved.remaining += change
                active[directory] = source.toString()
                reserved to directory
            }
            return copyPayload(source, input, length, validateSource, checkAccess, session.resolve(payloadDirectory).resolve(name), reservation)
                .also { standalone?.commit() }
        } finally {
            standalone?.close()
        }
    }

    private fun copyPayload(
        source: Path,
        input: InputStream,
        length: Long,
        validateSource: () -> Unit,
        checkAccess: () -> Unit,
        target: Path,
        batch: Batch,
    ): File {
        val session = target.parent.parent
        var published = false
        var written = 0L
        try {
            Files.createDirectory(target.parent)
            Files.newOutputStream(target).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 8)
                while (written < length) {
                    checkAccess()
                    val read = input.read(buffer, 0, minOf(length - written, buffer.size.toLong()).toInt())
                    if (read < 0) throw IOException("Chat file changed during copy")
                    synchronized(lock) {
                        output.write(buffer, 0, read)
                        written += read
                        batch.written += read
                    }
                }
                if (input.read() != -1) throw IOException("Chat file changed during copy")
            }
            synchronized(lock) {
                checkAccess()
                if (active[session] == null || target.toRealPath() != target) throw IOException("Invalid relay path")
                validateSource()
                DataOutputStream(Files.newOutputStream(session.resolve(metadataName))).use {
                    it.writeUTF(source.toString())
                    it.writeLong(now())
                    it.writeLong(length)
                }
                batch.record(target)
                active.remove(session)
                batch.remaining -= length + entryOverhead
                batch.written -= written
                published = true
            }
            return target.toFile()
        } finally {
            if (!published) synchronized(lock) {
                try {
                    deleteTree(session)
                } finally {
                    active.remove(session)
                    batch.remaining -= length + entryOverhead
                    batch.written -= written
                }
            }
        }
    }

    fun resolve(segments: List<String>, isAllowed: (String) -> Boolean): File? = synchronized(lock) {
        if (segments.size != 4 || segments[0] != directoryName || segments[2] != payloadDirectory ||
            !sessionId.matches(segments[1]) || !isFileName(segments[3]) || !isUsableRoot()
        ) return@synchronized null
        val session = root.resolve(segments[1])
        if (session in active) return@synchronized null
        val entry = readEntry(session) ?: return@synchronized null
        entry.file.toFile().takeIf {
            it.name == segments[3] && isCurrent(entry) && isAllowed(entry.source) && hasPayload(entry)
        }
    }

    fun <T> read(segments: List<String>, isAllowed: (String) -> Boolean, use: (File) -> T): T = synchronized(lock) {
        val file = resolve(segments, isAllowed) ?: throw FileNotFoundException("Chat file unavailable")
        use(file)
    }

    fun prune(isAllowed: (String) -> Boolean) = synchronized(lock) {
        if (Files.isSymbolicLink(root)) Files.deleteIfExists(root) else pruneLocked(isAllowed)
        Unit
    }

    private fun checkFileSize(length: Long) {
        require(length >= 0)
        if (!canRelay(length)) throw RelayQuotaException(RelayQuotaException.Limit.FileSize)
    }

    private fun checkBatchSize(length: Long) {
        if (length > limits.batch) throw RelayQuotaException(RelayQuotaException.Limit.BatchSize)
    }

    private fun checkCapacity(additional: Long) {
        val occupied = pruneLocked { true }
        Files.createDirectories(root)
        val required = reservations.sumOf { it.remaining } + additional
        val unwritten = required - reservations.sumOf { it.written }
        if (required > limits.cache - occupied || unwritten > usableSpace(root.toFile()) - limits.freeSpaceFloor) {
            throw RelayQuotaException(RelayQuotaException.Limit.CacheSpace)
        }
    }

    private fun pruneLocked(isAllowed: (String) -> Boolean): Long {
        if (Files.notExists(root, NOFOLLOW_LINKS)) return 0
        if (!isUsableRoot()) throw IOException("Invalid Shizuku relay cache root")
        var occupied = 0L
        Files.newDirectoryStream(root).use { sessions ->
            for (session in sessions) {
                if (!sessionId.matches(session.fileName.toString())) continue
                if (session in active) {
                    // Unpublish immediately. The copy owns the in-progress files and removes them on exit.
                    val running = active[session]
                    if (running != null && !isAllowed(running)) active[session] = null
                    continue
                }
                val entry = readEntry(session)
                if (entry == null || !isCurrent(entry) || !isAllowed(entry.source) || !hasPayload(entry)) {
                    if (entry == null) {
                        revokeUnverified(session)
                    } else {
                        revoke(segments(entry.file))
                    }
                    deleteTree(session)
                } else {
                    occupied += entry.length + entryOverhead
                }
            }
        }
        return occupied
    }

    private fun segments(target: Path): List<String> =
        segments(target.parent.parent.fileName.toString(), target.fileName.toString())

    private fun revokeUnverified(session: Path) {
        if (!Files.isDirectory(session, NOFOLLOW_LINKS) || session.toRealPath() != session) return
        val prefix = listOf(directoryName, session.fileName.toString())
        val payload = session.resolve(payloadDirectory)
        // Previous releases published files directly under the session directory.
        val hasPayloadDirectory = Files.isDirectory(payload, NOFOLLOW_LINKS)
        val uriDirectory = if (hasPayloadDirectory) prefix + payloadDirectory else prefix
        Files.newDirectoryStream(if (hasPayloadDirectory) payload else session).use { files ->
            for (file in files) {
                if (Files.isRegularFile(file, NOFOLLOW_LINKS)) revoke(uriDirectory + file.fileName.toString())
            }
        }
    }

    private fun isUsableRoot(): Boolean = try {
        Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root
    } catch (_: IOException) {
        false
    }

    private data class Entry(val source: String, val issuedAt: Long, val file: Path, val length: Long)

    private fun readEntry(session: Path): Entry? {
        return try {
            val metadata = session.resolve(metadataName)
            if (!Files.isRegularFile(metadata, NOFOLLOW_LINKS) || metadata.toRealPath() != metadata) return null
            DataInputStream(Files.newInputStream(metadata)).use {
                val source = it.readUTF()
                val issuedAt = it.readLong()
                val length = it.readLong()
                val name = File(source).name
                if (!isFileName(name) || length < 0 || it.read() != -1) return null
                Entry(source, issuedAt, session.resolve(payloadDirectory).resolve(name), length)
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun hasPayload(entry: Entry): Boolean = try {
        val file = entry.file
        Files.isRegularFile(file, NOFOLLOW_LINKS) && file.toRealPath() == file && Files.size(file) == entry.length
    } catch (_: IOException) {
        false
    }

    private fun isCurrent(entry: Entry): Boolean {
        val current = now()
        return entry.issuedAt > current - lifetimeMillis && entry.issuedAt <= current
    }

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
        private const val payloadDirectory = "payload"
        private const val metadataName = "source"
        private const val entryOverhead = 16L * 1024
        val lifetimeMillis = 24.hours.inWholeMilliseconds
        private val sessionId = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        fun estimatedSegments(name: String): List<String> =
            segments("00000000-0000-0000-0000-000000000000", name)

        private fun segments(session: String, name: String): List<String> =
            listOf(directoryName, session, payloadDirectory, name)
    }
}
