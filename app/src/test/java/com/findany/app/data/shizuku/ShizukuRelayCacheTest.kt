package com.findany.app.data.shizuku

import java.io.File
import java.io.IOException
import java.nio.file.Files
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
    fun copiesInChunksAndKeepsTheOriginalNameForSeparateGrants() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val cache = ShizukuRelayCache(cacheDir)
        val bytes = ByteArray(150_000) { (it % 191).toByte() }
        var checks = 0
        val first = cache.copy("中文简历.pdf", bytes.inputStream(), bytes.size.toLong()) { checks++ }
        val second = cache.copy(first.name, byteArrayOf().inputStream(), 0) {}
        assertEquals("中文简历.pdf", first.name)
        assertNotEquals(first.parent, second.parent)
        assertArrayEquals(bytes, first.readBytes())
        assertTrue(checks > 3)
        assertEquals(first, cache.resolve(first.parentFile!!.name, first.name))
        assertEquals(0L, second.length())
    }

    @Test
    fun expiresAtTwentyFourHoursAndClearOnlyRemovesRelayFiles() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val other = File(cacheDir, "unrelated.txt").apply { writeText("keep") }
        var time = 1_800_000_000_000L
        val cache = ShizukuRelayCache(cacheDir) { time }
        val old = cache.copy("old.pdf", byteArrayOf(1).inputStream(), 1) {}
        time += ShizukuRelayCache.lifetimeMillis - 1
        val recent = cache.copy("recent.pdf", byteArrayOf(2).inputStream(), 1) {}
        assertTrue(old.exists())
        time++
        assertNull(cache.resolve(old.parentFile!!.name, old.name))
        cache.pruneExpired()
        assertFalse(old.parentFile!!.exists())
        assertTrue(recent.exists())
        cache.clear()
        assertFalse(recent.exists())
        assertTrue(other.exists())
    }

    @Test
    fun refusesTraversalIncompleteCopiesAndCopiesInterruptedByDisable() {
        val cacheDir = temporaryFolder.newFolder("cache")
        val cache = ShizukuRelayCache(cacheDir)
        assertThrows(IllegalArgumentException::class.java) {
            cache.copy("../private.pdf", byteArrayOf(1).inputStream(), 1) {}
        }
        assertThrows(IOException::class.java) {
            cache.copy("short.pdf", byteArrayOf(1).inputStream(), 2) {}
        }
        assertThrows(IOException::class.java) {
            cache.copy("growing.pdf", byteArrayOf(1, 2).inputStream(), 1) {}
        }
        var checks = 0
        assertThrows(IOException::class.java) {
            cache.copy("cancelled.pdf", byteArrayOf(1).inputStream(), 1) {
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
            if (!System.getProperty("os.name").startsWith("Windows")) throw exception
            assumeNoException(exception)
        }
        val cache = ShizukuRelayCache(cacheDir)
        assertThrows(IOException::class.java) { cache.copy("test.pdf", byteArrayOf().inputStream(), 0) {} }
        cache.clear()
        assertTrue(file.exists())
        assertFalse(Files.isSymbolicLink(root.toPath()))
    }
}
