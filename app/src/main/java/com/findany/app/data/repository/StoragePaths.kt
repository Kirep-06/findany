package com.findany.app.data.repository

import com.findany.app.data.indexer.isIgnoredStorageItem
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

internal inline fun <T> resolvePathText(input: String, allowTrim: Boolean, resolve: (String) -> T?): T? =
    resolve(input) ?: if (allowTrim) input.trim().takeIf { it != input }?.let(resolve) else null

internal class StoragePaths(private val root: File) {
    private val resolvedRoot = lazy { root.canonicalFile }
    private val canonicalRoot by resolvedRoot

    fun resolveInput(input: String): File? {
        if ('\u0000' in input) return null
        val relative = when {
            input == root.path || input == canonicalRoot.path || input == "/sdcard" -> ""
            input.startsWith(root.path + File.separator) -> input.removePrefix(root.path + File.separator)
            input.startsWith(canonicalRoot.path + File.separator) -> input.removePrefix(canonicalRoot.path + File.separator)
            input.startsWith("/sdcard/") -> input.removePrefix("/sdcard/")
            input == "/storage" || input.startsWith("/storage/") -> return null
            input.startsWith('/') -> input
            else -> return null
        }.trimStart('/')
        return insideRoot(File(canonicalRoot, relative), allowRoot = true)
    }

    fun resolveFile(path: String): File? = insideRoot(File(path), allowRoot = false)

    fun relativeSegments(file: File): Path? {
        val path = file.toPath().normalize()
        val base = root.toPath().normalize().takeIf(path::startsWith)
            ?: canonicalRoot.toPath().takeIf(path::startsWith)
            ?: return null
        return base.relativize(path)
    }

    fun isIgnored(file: File, directory: Boolean, ignored: Set<Path>): Boolean =
        relativeSegments(file)?.let { isIgnoredStorageItem(it, directory, ignored) } ?: true

    fun resolveSelectedDirectory(file: File): File? =
        file.takeIf(File::isAbsolute)?.let { insideRoot(it, allowRoot = true) }
            ?.takeIf { it.isDirectory && !isIgnored(it, directory = true, emptySet()) }

    fun readSearchItem(file: File, ignored: Set<Path>): Pair<File, BasicFileAttributes>? {
        val resolved = insideRoot(file, allowRoot = true) ?: return null
        val attributes = try {
            Files.readAttributes(resolved.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return null
        }
        if ((!attributes.isDirectory && !attributes.isRegularFile) || isIgnored(resolved, attributes.isDirectory, ignored)) {
            return null
        }
        return resolved to attributes
    }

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
