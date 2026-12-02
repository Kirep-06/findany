package com.findany.app.data.shizuku

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class ChatFile(val path: String, val size: Long, val lastModified: Long, val isDir: Boolean)

internal data class ChatScanResult(val unverified: Set<Path> = emptySet(), val missing: Boolean = false) {
    companion object {
        val Complete = ChatScanResult()
        val Missing = ChatScanResult(missing = true)
    }
}

private const val ENTRY_FRAME = 1
private const val COMPLETE_FRAME = 2
private const val MISSING_FRAME = 3
private const val UNVERIFIED_FRAME = 5
internal const val CHAT_SCAN_BATCH_SIZE = 500

internal fun DataOutputStream.writeChatFile(file: ChatFile) {
    writeByte(ENTRY_FRAME)
    writeUTF(file.path)
    writeLong(file.size)
    writeLong(file.lastModified)
    writeBoolean(file.isDir)
}

internal fun DataOutputStream.writeChatScanResult(result: ChatScanResult) {
    for (path in result.unverified) {
        writeByte(UNVERIFIED_FRAME)
        writeUTF(path.toString())
    }
    writeByte(if (result.missing) MISSING_FRAME else COMPLETE_FRAME)
}

internal suspend fun readChatScan(
    input: DataInputStream,
    closeReader: () -> Unit,
    validate: (ChatFile) -> Unit,
    validateUnverified: (String) -> Path = { throw IOException("Unexpected unverified chat path") },
    onBatch: suspend (List<ChatFile>) -> Unit,
): ChatScanResult {
    val closed = AtomicBoolean()
    fun closeOnce() {
        if (closed.compareAndSet(false, true)) closeReader()
    }

    var hasEntries = false
    val unverified = linkedSetOf<Path>()
    try {
        while (true) {
            val batch = ArrayList<ChatFile>(CHAT_SCAN_BATCH_SIZE)
            val result = suspendCancellableCoroutine { continuation ->
                // Close the underlying descriptor directly. The buffered stream can hold its
                // monitor while waiting for the service to write the first (or next) frame.
                continuation.invokeOnCancellation {
                    try {
                        closeOnce()
                    } catch (_: IOException) {
                    }
                }
                continuation.resumeWith(runCatching {
                    var end: ChatScanResult? = null
                    while (continuation.isActive && batch.size < CHAT_SCAN_BATCH_SIZE && end == null) {
                        when (input.readUnsignedByte()) {
                            ENTRY_FRAME -> {
                                val file = ChatFile(input.readUTF(), input.readLong(), input.readLong(), input.readBoolean())
                                validate(file)
                                batch.add(file)
                                hasEntries = true
                            }
                            UNVERIFIED_FRAME -> unverified.add(validateUnverified(input.readUTF()))
                            COMPLETE_FRAME -> end = ChatScanResult(unverified)
                            MISSING_FRAME -> {
                                if (hasEntries || unverified.isNotEmpty()) {
                                    throw IOException("Missing chat scan root sent scan records")
                                }
                                end = ChatScanResult.Missing
                            }
                            else -> throw IOException("Invalid chat scan frame")
                        }
                    }
                    end
                })
            }
            if (batch.isNotEmpty()) onBatch(batch)
            if (result != null) return result
        }
    } finally {
        closeOnce()
    }
}
