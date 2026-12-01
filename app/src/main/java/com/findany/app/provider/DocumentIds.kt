package com.findany.app.provider

import com.findany.app.data.indexer.isIgnoredDirectory
import com.findany.app.data.shizuku.ShizukuWhitelist
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths

internal class DocumentIds(private val root: File) {
    private val safeUris = SafeUriHelper(root)
    private val chat = ShizukuWhitelist(root)
    private val canonicalRoot by lazy { root.canonicalFile }

    fun idFor(file: File): String? {
        val base = root.toPath()
        val path = file.toPath()
        if (path == base || !path.startsWith(base)) return null
        val relative = base.relativize(path).joinToString("/")
        return "$pathPrefix$relative".takeIf { relativePath(it, pathPrefix) != null }
    }

    fun chatIdFor(path: Path): String? = chat.appDataFilePath(path.toString())?.let {
        chatPrefix + root.toPath().relativize(path).joinToString("/")
    }

    fun chatPath(id: String): Path? = relativePath(id, chatPrefix)?.let(root.toPath()::resolve)
        ?.let { chat.appDataFilePath(it.toString()) }

    fun resolve(id: String, ignored: Set<Path> = emptySet()): File? {
        return try {
            val relative = relativePath(id, pathPrefix) ?: return null
            val file = safeUris.resolveStorageItem(root.toPath().resolve(relative).toFile()) ?: return null
            if (file != canonicalRoot.toPath().resolve(relative).toFile()) return null
            val directory = if (file.isDirectory) relative else relative.parent
            file.takeUnless { directory != null && isIgnoredDirectory(directory, ignored) }
        } catch (_: IOException) {
            null
        }
    }

    private fun relativePath(id: String, prefix: String): Path? {
        if (!id.startsWith(prefix) || '\u0000' in id) return null
        val parts = id.removePrefix(prefix).split('/')
        if (parts.any {
                it.isEmpty() || it == "." || it == ".." ||
                    (File.separatorChar != '/' && File.separatorChar in it)
            }) return null
        return try {
            Paths.get(parts.first(), *parts.drop(1).toTypedArray()).takeUnless { it.isAbsolute || it.root != null }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    companion object {
        const val pathPrefix = "path:"
        const val chatPrefix = "chat:"
    }
}

internal fun requireReadOnlyDocumentMode(mode: String) {
    if (mode != "r") throw SecurityException("FindAny documents are read-only")
}

internal fun DocumentIds.openableFile(id: String, ignored: Set<Path>): File =
    resolve(id, ignored)?.takeIf { it.isFile } ?: throw FileNotFoundException("Document unavailable")
