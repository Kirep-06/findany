package com.findany.app.provider

import com.findany.app.data.indexer.isIgnoredStorageItem
import com.findany.app.data.shizuku.ShizukuWhitelist
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths

internal class DocumentIds(private val root: File) {
    private val safeUris = SafeUriHelper(root)
    private val chat = ShizukuWhitelist(root)
    private val canonicalRoot by lazy { root.canonicalFile }

    fun relativeFor(file: File): String? {
        val base = root.toPath()
        val path = file.toPath()
        if (path == base || !path.startsWith(base)) return null
        val relative = base.relativize(path).joinToString("/")
        return relative.takeIf { relativePath(it) != null }
    }

    fun chatPath(relative: String): Path? = relativePath(relative)?.let(root.toPath()::resolve)
        ?.let { chat.appDataFilePath(it.toString()) }

    fun resolveDirectory(id: String, ignored: Set<Path>): File? {
        if (!id.startsWith(directoryPrefix)) return null
        return resolveLocal(id.removePrefix(directoryPrefix), ignored)?.takeIf(File::isDirectory)
    }

    fun resolveLocal(relativeName: String, ignored: Set<Path>): File? {
        return try {
            val relative = relativePath(relativeName) ?: return null
            val file = safeUris.resolveStorageItem(root.toPath().resolve(relative).toFile()) ?: return null
            if (file != canonicalRoot.toPath().resolve(relative).toFile()) return null
            file.takeUnless { isIgnoredStorageItem(relative, file.isDirectory, ignored) }
        } catch (_: IOException) {
            null
        }
    }

    private fun relativePath(relative: String): Path? {
        if ('\u0000' in relative) return null
        val parts = relative.split('/')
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
        const val directoryPrefix = "dir:"
    }
}

internal fun requireReadOnlyDocumentMode(mode: String) {
    if (mode != "r") throw SecurityException("FindAny documents are read-only")
}
