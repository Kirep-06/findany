package com.findany.app.data.shizuku

import androidx.annotation.StringRes
import com.findany.app.R
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.Paths

internal data class ShizukuAppPreset(
    val id: String,
    @StringRes val labelRes: Int,
    val packageName: String,
    val relativePath: String,
)

internal data class ShizukuWhitelist(
    private val storageRoot: File,
    val scanAllAppData: Boolean = false,
    val relativeRoots: List<String> = presets.map { it.relativePath },
    val ignoredDirectories: Set<String> = emptySet(),
) {
    val appData = storageRoot.toPath().resolve("Android/data")
    private val ignored = ignoredDirectories.mapNotNull(::relativeDirectory).map(storageRoot.toPath()::resolve)
    private val selected = relativeRoots.map {
        requireNotNull(customRoot(it)) { "Invalid Android/data subdirectory" }
    }.distinct().map(storageRoot.toPath()::resolve)
    val roots = if (scanAllAppData) listOf(appData) else selected.filter { path ->
        selected.none { it != path && path.startsWith(it) }
    }

    fun isAppData(path: Path): Boolean = path.startsWith(appData)

    fun rootFor(path: Path, isDirectory: Boolean = false): Path? {
        if (!isAppData(path) || path == appData || path.any { it.toString() in traversalSegments }) return null
        val directory = if (isDirectory) path else path.parent
        if (directory == appData || ignored.any { directory.startsWith(it) }) return null
        if (scanAllAppData && appData.relativize(directory).any { isRuntimeDirectory(it.toString()) }) return null
        return roots.firstOrNull { path.startsWith(it) && (isDirectory || path != it) }
    }

    fun shouldWalkRoot(root: Path): Boolean =
        root in roots && if (root == appData) ignored.none { root.startsWith(it) } else rootFor(root, true) == root

    fun pathForInput(input: String): Path? = try {
        val relative = when {
            input.startsWith("${storageRoot.path}/") -> input.removePrefix("${storageRoot.path}/")
            input.startsWith("/sdcard/") -> input.removePrefix("/sdcard/")
            input.startsWith('/') -> input.removePrefix("/")
            else -> ""
        }
        storageRoot.toPath().resolve(relative).takeIf(::isAppData)
    } catch (_: IllegalArgumentException) {
        null
    }

    fun appDataFilePath(path: String): Path? = try {
        Paths.get(path).takeIf {
            it.toString() == path && isAppData(it) && it.nameCount >= appData.nameCount + 2 && it == it.normalize()
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    fun filePath(path: String): Path? = appDataFilePath(path)?.takeIf { rootFor(it) != null }

    fun indexedPath(path: String, isDirectory: Boolean): Path? = try {
        Paths.get(path).takeIf { it.toString() == path && rootFor(it, isDirectory) != null }
    } catch (_: IllegalArgumentException) {
        null
    }

    fun resolve(path: String): File? = try {
        filePath(path)?.takeIf { isCanonical(it) && Files.isRegularFile(it, NOFOLLOW_LINKS) }?.toFile()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    fun isCanonical(path: Path): Boolean =
        isAppData(path) && path == path.normalize() && path.toFile().canonicalFile.toPath() == path && path.toRealPath() == path

    companion object {
        const val ownerStorage = "/storage/emulated/0"
        val presets = listOf(
            preset("wechat", R.string.shizuku_preset_wechat, "com.tencent.mm", "MicroMsg/Download"),
            preset("qq", R.string.shizuku_preset_qq, "com.tencent.mobileqq", "Tencent/QQfile_recv"),
            preset("tim", R.string.shizuku_preset_tim, "com.tencent.tim", "Tencent/TIMfile_recv"),
            preset("wecom", R.string.shizuku_preset_wecom, "com.tencent.wework", "files/filecache"),
            preset("dingtalk", R.string.shizuku_preset_dingtalk, "com.alibaba.android.rimet", "files/Download"),
            preset("lark", R.string.shizuku_preset_lark, "com.ss.android.lark", "files/Download"),
            preset("telegram", R.string.shizuku_preset_telegram, "org.telegram.messenger", "files/Telegram"),
        )
        private val traversalSegments = setOf(".", "..")
        private val runtimeDirectories = setOf(
            "cache", "code_cache", "webview", "app_webview", "gpu_cache", "shader_cache",
            "tmp", "temp", "log", "logs", "xlog", "crash", "tinker",
        )

        fun isValidCustomRoot(value: String): Boolean = customRoot(value) != null

        private fun customRoot(value: String): Path? =
            relativeDirectory(value)?.takeIf { value.startsWith("Android/data/") && it.nameCount >= 4 }

        private fun relativeDirectory(value: String): Path? {
            if ('\\' in value || value.split('/').any { it.isEmpty() || it in traversalSegments }) return null
            return try {
                Paths.get(value).takeUnless { it.root != null }
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun isRuntimeDirectory(name: String): Boolean =
            name.startsWith('.') || name.lowercase() in runtimeDirectories

        private fun preset(id: String, @StringRes label: Int, pkg: String, subdirectory: String) =
            ShizukuAppPreset(id, label, pkg, "Android/data/$pkg/$subdirectory")
    }
}
