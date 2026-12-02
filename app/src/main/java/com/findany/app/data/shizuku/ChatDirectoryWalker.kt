package com.findany.app.data.shizuku

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

internal fun walkChatDirectory(
    root: Path,
    whitelist: ShizukuWhitelist,
    checkReader: () -> Unit,
    withDirectory: (Path, (Path) -> Unit) -> Unit,
    emit: (ChatFile) -> Unit,
): ChatScanResult {
    val pending = ArrayDeque<Path>()
    pending.add(root)
    val unverified = linkedSetOf<Path>()
    while (pending.isNotEmpty()) {
        checkReader()
        val directory = pending.removeLast()
        var entered = false
        try {
            withDirectory(directory) { anchor ->
                Files.walkFileTree(anchor, emptySet(), 1, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        checkReader()
                        entered = true
                        if (directory != whitelist.appData) emit(chatFile(directory, attrs))
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        checkReader()
                        if (file == anchor) throw IOException("Scan directory changed type")
                        val child = directory.resolve(file.fileName)
                        if (whitelist.rootFor(child, attrs.isDirectory) == root) {
                            if (attrs.isDirectory) pending.add(child)
                            else if (attrs.isRegularFile) {
                                try {
                                    if (whitelist.isCanonical(child)) emit(chatFile(child, attrs))
                                    else unverified.add(child)
                                } catch (_: NoSuchFileException) {
                                    // The file disappeared after enumeration.
                                } catch (_: AccessDeniedException) {
                                    unverified.add(child)
                                }
                            }
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                        checkReader()
                        if (file == anchor) throw exc
                        when (exc) {
                            is NoSuchFileException -> Unit
                            is AccessDeniedException -> {
                                val child = directory.resolve(file.fileName)
                                if (whitelist.rootFor(child, true) == root || whitelist.rootFor(child) == root) {
                                    unverified.add(child)
                                }
                            }
                            else -> throw exc
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        checkReader()
                        if (exc != null) throw exc
                        return FileVisitResult.CONTINUE
                    }
                })
            }
        } catch (_: NoSuchFileException) {
            if (entered) unverified.add(directory)
            else if (directory == root) return ChatScanResult.Missing
        } catch (_: AccessDeniedException) {
            unverified.add(directory)
        }
    }
    return ChatScanResult(unverified = unverified)
}

private fun chatFile(path: Path, attrs: BasicFileAttributes) = ChatFile(
    path.toString(),
    if (attrs.isDirectory) 0L else attrs.size(),
    attrs.lastModifiedTime().toMillis(),
    attrs.isDirectory,
)
