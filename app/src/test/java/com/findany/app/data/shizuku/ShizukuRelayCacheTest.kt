package com.findany.app.data.shizuku

import java.io.File
import java.io.Closeable
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShizukuRelayCacheTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun rejectsOversizedFilesAndBatchesBeforeCreatingCopies() {
        val directory = temporaryFolder.newFolder("cache")
        val cache = ShizukuRelayCache(directory, limits = ShizukuRelayCache.Limits(file = 6, batch = 8))
        val file = assertThrows(RelayQuotaException::class.java) { cache.beginBatch(listOf(7)) }
        val batch = assertThrows(RelayQuotaException::class.java) { cache.beginBatch(listOf(5, 4)) }
        assertEquals(RelayQuotaException.Limit.FileSize, file.limit)
        assertEquals(RelayQuotaException.Limit.BatchSize, batch.limit)
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test
    fun safRelayAdmissionAndCopyUseTheSame128MiBBoundary() {
        val cache = ShizukuRelayCache(temporaryFolder.newFolder("cache"), usableSpace = { Long.MAX_VALUE })
        val limit = 128L * 1024 * 1024
        assertTrue(cache.canRelay(limit))
        assertFalse(cache.canRelay(limit + 1))
        assertFalse(cache.canRelay(-1))
        cache.beginBatch(listOf(limit)).close()
        val error = assertThrows(RelayQuotaException::class.java) { cache.beginBatch(listOf(limit + 1)) }
        assertEquals(RelayQuotaException.Limit.FileSize, error.limit)
    }

    @Test
    fun countsInFlightReservationsAndCommittedCopiesAndPrunesExpiredCopiesBeforeReserving() {
        val directory = temporaryFolder.newFolder("cache")
        var time = 1_800_000_000_000L
        val cache = ShizukuRelayCache(
            directory, limits = ShizukuRelayCache.Limits(cache = 16 * 1024L + 4),
            now = { time },
        )
        lateinit var copy: File
        cache.beginBatch(listOf(4)).use { batch ->
            assertCacheFull(cache)
            copy = cache.copy(source("first.pdf"), ByteArray(4).inputStream(), 4, batch = batch) {}
            batch.commit()
        }
        assertCacheFull(cache)
        assertTrue(copy.exists())
        time += ShizukuRelayCache.lifetimeMillis
        cache.beginBatch(listOf(4)).close()
        assertFalse(copy.exists())
    }

    @Test
    fun preservesADiskFreeSpaceFloorEvenWhenTheCacheQuotaHasRoom() {
        val cache = ShizukuRelayCache(
            temporaryFolder.newFolder("cache"), limits = ShizukuRelayCache.Limits(freeSpaceFloor = 1024),
            usableSpace = { 1024L + 16 * 1024 },
        )
        assertCacheFull(cache)
        cache.beginBatch(listOf(0)).close()
    }

    @Test
    fun concurrentReservationCountsOnlyUnwrittenBytesAgainstUsableSpace() {
        val directory = temporaryFolder.newFolder("cache")
        val firstLength = 96L * 1024
        val secondLength = 32L * 1024
        val total = firstLength + secondLength + 32 * 1024
        val cache = ShizukuRelayCache(directory, limits = ShizukuRelayCache.Limits(cache = total, freeSpaceFloor = 0),
            usableSpace = { root -> total - root.walkTopDown().filter { it.name == "first.pdf" }.sumOf(File::length) },
        )
        val firstChunkWritten = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val payload = ByteArray(firstLength.toInt()).inputStream()
        val input = object : InputStream() {
            var reads = 0

            override fun read(): Int = payload.read()

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (++reads == 2) {
                    firstChunkWritten.countDown()
                    check(resume.await(5, TimeUnit.SECONDS))
                }
                return payload.read(bytes, offset, length)
            }
        }
        val worker = Executors.newSingleThreadExecutor()
        try {
            val copy = worker.submit<File> { cache.copy(source("first.pdf"), input, firstLength) {} }
            assertTrue(firstChunkWritten.await(5, TimeUnit.SECONDS))
            cache.beginBatch(listOf(secondLength)).use {
                // The full first file still counts toward the cache total.
                assertCacheFull(cache)
            }
            resume.countDown()
            assertEquals(firstLength, copy.get(5, TimeUnit.SECONDS).length())
        } finally {
            resume.countDown()
            worker.shutdownNow()
        }
    }

    @Test
    fun growingFilesMustFitGlobalQuotaBeforeReadingAndFailedBatchesReleaseReservations() {
        val cache = ShizukuRelayCache(
            temporaryFolder.newFolder("cache"), limits = ShizukuRelayCache.Limits(cache = 16 * 1024L + 4),
        )
        val unread = object : InputStream() {
            override fun read(): Int = error("Quota must be checked before reading")
        }
        val error = assertThrows(RelayQuotaException::class.java) {
            cache.beginBatch(listOf(3)).use { batch ->
                cache.copy(source("grew.pdf"), unread, 5, batch = batch) {}
            }
        }
        assertEquals(RelayQuotaException.Limit.CacheSpace, error.limit)
        cache.beginBatch(listOf(4)).close()
    }

    @Test
    fun largerActualSizeRechecksTheBatchLimitAndRollsBackEarlierCopies() {
        val revoked = mutableListOf<List<String>>()
        val cache = ShizukuRelayCache(
            temporaryFolder.newFolder("cache"), revoke = { revoked.add(it) },
            limits = ShizukuRelayCache.Limits(file = 6, batch = 8),
        )
        lateinit var first: File
        val error = assertThrows(RelayQuotaException::class.java) {
            cache.beginBatch(listOf(4, 4)).use { batch ->
                first = cache.copy(source("first.pdf"), ByteArray(4).inputStream(), 4, batch = batch) {}
                cache.copy(source("grew.pdf"), ByteArray(5).inputStream(), 5, batch = batch) {}
                batch.commit()
            }
        }
        assertEquals(RelayQuotaException.Limit.BatchSize, error.limit)
        assertEquals(listOf(segments(first)), revoked)
        assertFalse(first.exists())
    }

    @Test
    fun cancellationDuringCopyAndFailureAtDeliveryRollBackOnlyTheirOwnBatch() {
        val directory = temporaryFolder.newFolder("cache")
        val revoked = mutableListOf<List<String>>()
        val cache = ShizukuRelayCache(directory, revoke = { revoked.add(it) })
        val delivered = cache.copy(source("delivered.pdf"), ByteArray(1).inputStream(), 1) {}
        for (cancelDuringCopy in listOf(true, false)) {
            val copies = mutableListOf<File>()
            val error = if (cancelDuringCopy) CancellationException("Canceled") else IOException("Delivery failed")
            assertThrows(error.javaClass) {
                cache.beginBatch(listOf(1, 1)).use { batch ->
                    copies += cache.copy(source("first.pdf"), ByteArray(1).inputStream(), 1, batch = batch) {}
                    var checks = 0
                    copies += cache.copy(source("second.pdf"), ByteArray(1).inputStream(), 1, batch = batch) {
                        if (++checks == 2 && cancelDuringCopy) throw error
                    }
                    throw error
                }
            }
            assertEquals(copies.map(::segments), revoked.toList())
            assertTrue(copies.none(File::exists))
            assertEquals(listOf(delivered.parentFile!!.parentFile), File(directory, ShizukuRelayCache.directoryName).listFiles()!!.toList())
            revoked.clear()
        }
        assertEquals(delivered, cache.resolve(segments(delivered)) { true })
    }

    @Test
    fun singleFileDeliveryRollsBackWhenOpeningFailsOrCancellationFollowsOpening() {
        val cache = ShizukuRelayCache(
            temporaryFolder.newFolder("cache"), limits = ShizukuRelayCache.Limits(cache = 16 * 1024L + 1),
        )
        lateinit var copy: File
        assertThrows(FileNotFoundException::class.java) {
            cache.beginBatch(listOf(1)).use { batch ->
                copy = cache.copy(source("open.pdf"), ByteArray(1).inputStream(), 1, batch = batch) {}
                batch.openForDelivery({}) { throw FileNotFoundException() }
            }
        }
        assertFalse(copy.exists())
        var descriptorClosed = false
        assertThrows(CancellationException::class.java) {
            cache.beginBatch(listOf(1)).use { batch ->
                copy = cache.copy(source("cancel.pdf"), ByteArray(1).inputStream(), 1, batch = batch) {}
                var opened = false
                batch.openForDelivery({ if (opened) throw CancellationException() }) {
                    opened = true
                    Closeable { descriptorClosed = true }
                }
            }
        }
        assertTrue(descriptorClosed)
        assertFalse(copy.exists())
        cache.beginBatch(listOf(1)).use { batch ->
            copy = cache.copy(source("delivered.pdf"), ByteArray(1).inputStream(), 1, batch = batch) {}
            batch.openForDelivery({}) { copy.inputStream() }.use { assertEquals(0, it.read()) }
        }
        assertTrue(copy.exists())
    }

    private fun assertCacheFull(cache: ShizukuRelayCache) {
        val error = assertThrows(RelayQuotaException::class.java) { cache.beginBatch(listOf(1)) }
        assertEquals(RelayQuotaException.Limit.CacheSpace, error.limit)
    }

    @Test
    fun copiesInChunksAndKeepsTheOriginalNameForSeparateGrants() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val cache = ShizukuRelayCache(cacheDir)
        val bytes = ByteArray(150_000) { (it % 191).toByte() }
        var checks = 0
        val first = cache.copy(source("中文简历.pdf"), bytes.inputStream(), bytes.size.toLong()) { checks++ }
        val second = cache.copy(source(first.name), byteArrayOf().inputStream(), 0) {}
        assertEquals("中文简历.pdf", first.name)
        assertNotEquals(first.parent, second.parent)
        assertArrayEquals(bytes, first.readBytes())
        assertTrue(checks > 3)
        val restarted = ShizukuRelayCache(cacheDir)
        assertEquals(first, restarted.resolve(segments(first)) { it == source(first.name).toString() })
        assertEquals(0L, second.length())
    }

    @Test
    fun expiresAtTwentyFourHoursAndClearOnlyRemovesRelayFiles() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val other = File(cacheDir, "unrelated.txt").apply { writeText("keep") }
        var time = 1_800_000_000_000L
        val cache = ShizukuRelayCache(cacheDir) { time }
        val old = cache.copy(source("old.pdf"), byteArrayOf(1).inputStream(), 1) {}
        time += ShizukuRelayCache.lifetimeMillis - 1
        val recent = cache.copy(source("recent.pdf"), byteArrayOf(2).inputStream(), 1) {}
        assertTrue(old.exists())
        time++
        assertNull(cache.resolve(segments(old)) { true })
        cache.prune { true }
        assertFalse(old.parentFile!!.exists())
        assertTrue(recent.exists())
        cache.prune { false }
        assertFalse(recent.exists())
        assertTrue(other.exists())
    }

    @Test
    fun refusesTraversalIncompleteCopiesAndCopiesInterruptedByDisable() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val cache = ShizukuRelayCache(cacheDir)
        assertThrows(IllegalArgumentException::class.java) {
            cache.copy(source("../private.pdf"), byteArrayOf(1).inputStream(), 1) {}
        }
        assertThrows(IOException::class.java) {
            cache.copy(source("short.pdf"), byteArrayOf(1).inputStream(), 2) {}
        }
        assertThrows(IOException::class.java) {
            cache.copy(source("growing.pdf"), byteArrayOf(1, 2).inputStream(), 1) {}
        }
        var checks = 0
        assertThrows(IOException::class.java) {
            cache.copy(source("cancelled.pdf"), byteArrayOf(1).inputStream(), 1) {
                if (++checks == 3) throw IOException("Disabled")
            }
        }
        val root = File(cacheDir, ShizukuRelayCache.directoryName)
        assertTrue(root.listFiles()!!.isEmpty())
    }

    @Test
    fun clearingASymlinkDoesNotDeleteItsTarget() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val outside = temporaryFolder.newFolder("outside")
        val file = File(outside, "private.pdf").apply { writeText("private") }
        val root = File(cacheDir, ShizukuRelayCache.directoryName)
        try {
            Files.createSymbolicLink(root.toPath(), outside.toPath())
        } catch (exception: IOException) {
            if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) throw exception
            assumeNoException(exception)
        }
        val cache = ShizukuRelayCache(cacheDir)
        assertThrows(IOException::class.java) { cache.copy(source("test.pdf"), byteArrayOf().inputStream(), 0) {} }
        cache.prune { false }
        assertTrue(file.exists())
        assertFalse(Files.isSymbolicLink(root.toPath()))
    }

    @Test
    fun narrowedScopeDeniesBothContentAndMetadataAndRevokesRemovedUris() {
        val storage = temporaryFolder.newFolder("storage")
        val cacheDir = temporaryFolder.newFolder("cache")
        val revoked = mutableListOf<List<String>>()
        val cache = ShizukuRelayCache(cacheDir, revoke = { revoked.add(it) })
        val preset = ShizukuWhitelist.presets.first().relativePath
        val custom = "Android/data/com.example.custom/files/export"
        val retained = "Android/data/com.example.retained/files/export"
        val restricted = ShizukuWhitelist(storage, relativeRoots = listOf(preset, custom, retained))
        var scope: ShizukuWhitelist? = ShizukuWhitelist(storage, scanAllAppData = true)
        val isAllowed: (String) -> Boolean = { scope?.filePath(it) != null }
        val copies = listOf("Android/data/com.example.extra/files", preset, custom, retained).map { directory ->
            val path = storage.toPath().resolve("$directory/same.pdf")
            cache.copy(path, byteArrayOf(1).inputStream(), 1) {}
        }
        val restart = ShizukuRelayCache(cacheDir, revoke = { revoked.add(it) })
        for ((index, narrowed) in listOf(
            restricted,
            restricted.copy(relativeRoots = listOf(custom, retained)),
            restricted.copy(relativeRoots = listOf(retained)),
            null,
        ).withIndex()) {
            val removed = copies[index]
            val uri = segments(removed)
            assertArrayEquals(byteArrayOf(1), restart.read(uri, isAllowed, File::readBytes))
            assertEquals("same.pdf" to 1L, restart.read(uri, isAllowed) { it.name to it.length() })
            scope = narrowed
            assertThrows(FileNotFoundException::class.java) { restart.read(uri, isAllowed, File::readBytes) }
            assertThrows(FileNotFoundException::class.java) {
                restart.read(uri, isAllowed) { it.name to it.length() }
            }
            restart.prune(isAllowed)
            assertFalse(removed.exists())
            assertEquals(copies.take(index + 1).map(::segments), revoked)
            assertTrue(copies.drop(index + 1).all(File::exists))
        }
        scope = ShizukuWhitelist(storage, scanAllAppData = true)
        assertTrue(copies.all { restart.resolve(segments(it), isAllowed) == null })
    }

    @Test
    fun legacyAndSidecarUrisAreRejectedAndLegacyGrantsAreRevoked() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val revoked = mutableListOf<List<String>>()
        val cache = ShizukuRelayCache(cacheDir, revoke = { revoked.add(it) })
        val session = "00000000-0000-0000-0000-000000000001"
        val legacy = listOf(ShizukuRelayCache.directoryName, session, "old.pdf")
        val oldCopy = File(cacheDir, legacy.joinToString("/")).apply {
            parentFile!!.mkdirs()
            writeText("old")
        }
        assertNull(cache.resolve(legacy) { true })
        cache.prune { true }
        assertEquals(listOf(legacy), revoked)
        assertFalse(oldCopy.exists())

        val newCopy = cache.copy(source("source"), byteArrayOf(1).inputStream(), 1) {}
        val uri = segments(newCopy)
        assertNull(cache.resolve(uri.take(2) + "source") { true })
        assertNull(cache.resolve(uri.dropLast(1) + "different-name") { true })
        assertEquals(newCopy, cache.resolve(uri) { true })
        File(newCopy.parentFile!!.parentFile, "source").writeText("truncated sidecar")
        assertNull(cache.resolve(uri) { true })
        cache.prune { true }
        assertTrue(uri in revoked)
        assertFalse(newCopy.exists())
    }

    @Test
    fun anInFlightCopyCannotPublishAfterItsScopeIsRemovedThenRestored() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val cache = ShizukuRelayCache(cacheDir)
        var checks = 0
        assertThrows(IOException::class.java) {
            cache.copy(source("copy.pdf"), byteArrayOf(1).inputStream(), 1) {
                if (++checks == 2) {
                    cache.prune { false }
                    cache.prune { true }
                }
            }
        }
        assertTrue(File(cacheDir, ShizukuRelayCache.directoryName).listFiles()!!.isEmpty())
    }

    @Test
    fun aSourceIdentityChangeBeforePublicationLeavesNoCopy() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val cache = ShizukuRelayCache(cacheDir)
        assertThrows(FileNotFoundException::class.java) {
            cache.copy(
                source("copy.pdf"), byteArrayOf(1).inputStream(), 1,
                validateSource = { throw FileNotFoundException("Source replaced") },
            ) {}
        }
        assertTrue(File(cacheDir, ShizukuRelayCache.directoryName).listFiles()!!.isEmpty())
    }

    @Test
    fun cacheEvictionOfThePayloadStillAllowsRevokingItsUri() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val revoked = mutableListOf<List<String>>()
        val cache = ShizukuRelayCache(cacheDir, revoke = { revoked.add(it) })
        val copy = cache.copy(source("copy.pdf"), byteArrayOf(1).inputStream(), 1) {}
        val uri = segments(copy)
        Files.delete(copy.toPath())
        assertNull(cache.resolve(uri) { true })
        cache.prune { false }
        assertEquals(listOf(uri), revoked)
        assertFalse(copy.parentFile!!.parentFile!!.exists())
    }

    private fun source(name: String): Path = temporaryFolder.root.toPath().resolve("Android/data/com.example/files/$name")

    private fun segments(file: File): List<String> {
        val payload = requireNotNull(file.parentFile)
        val session = requireNotNull(payload.parentFile)
        return listOf(ShizukuRelayCache.directoryName, session.name, payload.name, file.name)
    }
}
