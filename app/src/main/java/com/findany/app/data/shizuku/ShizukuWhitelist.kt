package com.findany.app.data.shizuku

import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths

internal class ShizukuWhitelist(private val storageRoot: File) {
    val roots: List<Path> = listOf(
        "Android/data/com.tencent.mobileqq/Tencent/QQfile_recv",
        "Android/data/com.tencent.mm/MicroMsg/Download",
    ).map { storageRoot.toPath().resolve(it) }

    fun rootFor(path: Path, allowRoot: Boolean = false): Path? {
        if (path.any { it.toString() == ".." || it.toString() == "." }) return null
        return roots.firstOrNull { path.startsWith(it) && (allowRoot || path != it) }
    }

    fun pathForInput(input: String): Path? = try {
        val relative = when {
            input.startsWith("${storageRoot.path}/") -> input.removePrefix("${storageRoot.path}/")
            input.startsWith("/sdcard/") -> input.removePrefix("/sdcard/")
            input.startsWith('/') -> input.removePrefix("/")
            else -> ""
        }
        storageRoot.toPath().resolve(relative).takeIf { rootFor(it, allowRoot = true) != null }
    } catch (_: IllegalArgumentException) {
        null
    }

    fun filePath(path: String): Path? = try {
        Paths.get(path).takeIf { it.toString() == path && rootFor(it) != null }
    } catch (_: IllegalArgumentException) {
        null
    }

    fun resolve(path: String): File? = try {
        filePath(path)?.takeIf(::isCanonical)?.toFile()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    fun isCanonical(path: Path): Boolean =
        path.toFile().canonicalFile.toPath() == path && path.toRealPath() == path

    companion object {
        const val ownerStorage = "/storage/emulated/0"
    }
}
