package com.findany.app.data.repository

import java.io.File
import java.nio.file.NoSuchFileException

internal class StoragePaths(private val root: File) {
    private val resolvedRoot = lazy { root.canonicalFile }
    private val canonicalRoot by resolvedRoot

    fun resolveInput(input: String): File? {
        if (!input.startsWith('/') || '\u0000' in input) return null
        val relative = when {
            input == root.path || input == canonicalRoot.path || input == "/sdcard" -> ""
            input.startsWith("${root.path}/") -> input.removePrefix("${root.path}/")
            input.startsWith("${canonicalRoot.path}/") -> input.removePrefix("${canonicalRoot.path}/")
            input.startsWith("/sdcard/") -> input.removePrefix("/sdcard/")
            input == "/storage" || input.startsWith("/storage/") -> return null
            else -> input
        }.trimStart('/')
        return insideRoot(File(canonicalRoot, relative), allowRoot = true)
    }

    fun resolveFile(path: String): File? = insideRoot(File(path), allowRoot = false)

    fun relativePath(path: String): String {
        val base = if (isWithin(path, root.path) || !resolvedRoot.isInitialized()) root.path else canonicalRoot.path
        if (!isWithin(path, base)) return path
        return path.substring(base.length).ifEmpty { "/" }
    }

    private fun insideRoot(file: File, allowRoot: Boolean): File? {
        fun allowed(it: File): Boolean =
            it.path.startsWith(canonicalRoot.path + File.separator) || (allowRoot && it == canonicalRoot)

        val canonical = file.canonicalFile.takeIf(::allowed) ?: return null
        val real = try {
            file.toPath().toRealPath().toFile()
        } catch (_: NoSuchFileException) {
            return canonical
        }
        return real.takeIf(::allowed)
    }

    private fun isWithin(path: String, base: String): Boolean = path == base || path.startsWith(base + File.separator)
}
