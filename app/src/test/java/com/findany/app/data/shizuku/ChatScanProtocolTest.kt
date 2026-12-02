package com.findany.app.data.shizuku

import com.findany.app.data.indexer.whileShizukuScopeCurrent
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.Pipe
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatScanProtocolTest {
    @Test
    fun cancellingWhileWaitingForFirstFrameClosesReaderAndReleasesLock() = runBlocking {
        val pipe = Pipe.open()
        pipe.sink().use {
            pipe.source().use { reader ->
                val reading = CompletableDeferred<Unit>()
                val mutex = Mutex()
                val scan = launch(Dispatchers.IO) {
                    mutex.withLock {
                        readChatScan(observeRead(reader, reading), reader::close, {}) {
                            error("Unexpected scan batch")
                        }
                    }
                }
                withTimeout(5_000) {
                    reading.await()
                    scan.cancelAndJoin()
                    assertFalse(reader.isOpen)
                    assertFalse(mutex.isLocked)
                }
            }
        }
    }

    @Test
    fun narrowingScopeAfterOneBatchCancelsBlockedScanAndLetsNextScopeTakeLock() = runBlocking {
        val current = ShizukuWhitelist(File("storage"), scanAllAppData = true)
        val narrowed = current.copy(scanAllAppData = false)
        val settings = MutableStateFlow<Pair<ShizukuWhitelist?, Boolean>>(current to true)
        val pipe = Pipe.open()
        pipe.sink().use { writer ->
            pipe.source().use { reader ->
                val staged = CompletableDeferred<Int>()
                val mutex = Mutex()
                val scan = launch(Dispatchers.IO) {
                    mutex.withLock {
                        whileShizukuScopeCurrent(settings, current) {
                            readChatScan(DataInputStream(Channels.newInputStream(reader)), reader::close, {}) {
                                staged.complete(it.size)
                            }
                            error("Unexpected scan completion")
                        }
                    }
                }
                withTimeout(5_000) {
                    withContext(Dispatchers.IO) {
                        val output = DataOutputStream(Channels.newOutputStream(writer).buffered())
                        repeat(CHAT_SCAN_BATCH_SIZE) { output.writeChatFile(ChatFile("/file-$it", 1, 1, false)) }
                        output.flush()
                    }
                    assertEquals(CHAT_SCAN_BATCH_SIZE, staged.await())
                    settings.value = narrowed to true
                    mutex.withLock { assertFalse(reader.isOpen) }
                    scan.join()
                    assertTrue(scan.isCompleted && !scan.isCancelled)
                }
            }
        }
    }

    @Test
    fun legacyEndByteCannotCommitAnEmptySnapshot() = runBlocking {
        val input = DataInputStream(ByteArrayInputStream(byteArrayOf(0)))
        val failure = runCatching {
            readChatScan(input, input::close, {}) { error("Unexpected scan batch") }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test
    fun missingRootFrameCannotFollowAnEntry() = runBlocking {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeChatFile(ChatFile("/some-file", 0, 0, false))
            it.writeChatScanResult(ChatScanResult.Missing)
        }
        val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        val failure = runCatching {
            readChatScan(input, input::close, {}) { error("Unexpected scan batch") }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test
    fun unverifiedSubtreeRequiresValidationAndTheTerminalFrame() = runBlocking {
        val path = Path.of("Android/data/pkg/private")
        val result = ChatScanResult(unverified = setOf(path))
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeChatScanResult(result) }
        val frames = bytes.toByteArray()
        suspend fun read(data: ByteArray, validate: (String) -> Path): ChatScanResult {
            val input = DataInputStream(ByteArrayInputStream(data))
            return readChatScan(input, input::close, {}, validate) { error("Unexpected scan batch") }
        }
        assertEquals(result, read(frames, Path::of))
        assertTrue(runCatching { read(frames) { throw IOException("Out of scope") } }.exceptionOrNull() is IOException)
        assertTrue(runCatching { read(frames.copyOf(frames.size - 1), Path::of) }.exceptionOrNull() is IOException)
    }

    private fun observeRead(reader: Pipe.SourceChannel, reading: CompletableDeferred<Unit>): DataInputStream =
        DataInputStream(object : FilterInputStream(Channels.newInputStream(reader)) {
            override fun read(): Int {
                reading.complete(Unit)
                return super.read()
            }
        })
}
