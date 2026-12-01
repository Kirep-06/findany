package com.findany.app.data.shizuku

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShizukuWhitelistTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun defaultsToTheSevenPresetSubdirectories() {
        val storage = temporaryFolder.newFolder("storage").canonicalFile
        val whitelist = ShizukuWhitelist(storage)
        val expected = mapOf(
            "com.tencent.mm" to "MicroMsg/Download",
            "com.tencent.mobileqq" to "Tencent/QQfile_recv",
            "com.tencent.tim" to "Tencent/TIMfile_recv",
            "com.tencent.wework" to "files/filecache",
            "com.alibaba.android.rimet" to "files/Download",
            "com.ss.android.lark" to "files/Download",
            "org.telegram.messenger" to "files/Telegram",
        )
        assertEquals(expected.map { (pkg, path) -> "Android/data/$pkg/$path" }, ShizukuWhitelist.presets.map { it.relativePath })
        assertEquals(expected.keys, ShizukuWhitelist.presets.map { it.packageName }.toSet())
        assertEquals(expected.size, ShizukuWhitelist.presets.map { it.id }.toSet().size)
        assertFalse(whitelist.scanAllAppData)
        for (root in whitelist.roots) {
            val file = createFile(root.resolve("2026/聊天文件.pdf"))
            assertEquals(file, whitelist.resolve(file.path))
            assertEquals(root, whitelist.rootFor(file.toPath()))
            val relative = storage.toPath().relativize(file.toPath()).joinToString("/")
            assertEquals(file.toPath(), whitelist.pathForInput("/sdcard/$relative"))
            assertEquals(file.toPath(), whitelist.pathForInput("/$relative"))
            assertNull(whitelist.resolve(root.toString()))
        }
        val weChat = whitelist.roots.first()
        assertNull(whitelist.resolve(createFile(weChat.resolveSibling("DownloadCopy/private.pdf")).path))
        assertNull(whitelist.resolve(weChat.resolve("2026/../2026/聊天文件.pdf").toString()))
        assertNull(whitelist.resolve(weChat.resolve("2026/./聊天文件.pdf").toString()))
        assertNull(whitelist.resolve(weChat.resolve("missing.pdf").toString()))
    }

    @Test
    fun scanAllIncludesUnknownPackagesAndStaysUnderAndroidData() {
        val storage = temporaryFolder.newFolder("storage").canonicalFile
        val whitelist = ShizukuWhitelist(storage, scanAllAppData = true, relativeRoots = emptyList())
        val appData = whitelist.appData
        val pkg = appData.resolve("com.example.unknown")
        val file = createFile(pkg.resolve("files/report.pdf"))
        val directFile = createFile(pkg.resolve("report.pdf"))
        assertEquals(listOf(appData), whitelist.roots)
        assertTrue(whitelist.shouldWalkRoot(appData))
        assertEquals(appData, whitelist.rootFor(pkg, isDirectory = true))
        assertEquals(file, whitelist.resolve(file.path))
        assertEquals(directFile, whitelist.resolve(directFile.path))
        assertNull(whitelist.resolve(pkg.toString()))
        assertNull(whitelist.rootFor(appData, isDirectory = true))
        assertNull(whitelist.resolve(createFile(appData.resolve("loose.pdf")).path))
        assertNull(whitelist.resolve(createFile(appData.resolveSibling("data-copy/com.example.unknown/files/report.pdf")).path))
        assertNull(whitelist.resolve(createFile(appData.resolveSibling("obb/com.example.unknown/files/report.pdf")).path))
        assertNull(whitelist.resolve(pkg.resolve("../com.example.unknown/report.pdf").toString()))
        assertNull(ShizukuWhitelist(storage).resolve(file.path))
    }

    @Test
    fun onlyScanAllSkipsRuntimeAndHiddenDirectoryNamesAndBothModesHonorUserIgnores() {
        val storage = temporaryFolder.newFolder("storage").canonicalFile
        val custom = "Android/data/com.example.app/files"
        val ignored = setOf("$custom/private")
        val selected = ShizukuWhitelist(storage, relativeRoots = listOf(custom), ignoredDirectories = ignored)
        val all = selected.copy(scanAllAppData = true)
        val directory = storage.toPath().resolve(custom)
        for (name in listOf("CaChe", "CODE_CACHE", "WebView", "app_webview", "gpu_cache", "Shader_Cache",
            "tmp", "TEMP", "log", "Logs", "xlog", "crash", "TINKER", ".hidden",
        )) {
            val folder = directory.resolve("nested").resolve(name)
            val file = createFile(folder.resolve("payload.txt"))
            assertNull(name, all.rootFor(folder, isDirectory = true))
            assertNull(name, all.resolve(file.path))
            assertEquals(name, file, selected.resolve(file.path))
        }
        val ignoredFile = createFile(directory.resolve("private/report.pdf"))
        assertNull(all.resolve(ignoredFile.path))
        assertNull(selected.resolve(ignoredFile.path))
        for (name in listOf("cache-copy/report.pdf", "private-copy/report.pdf", "logs", ".keep")) {
            val file = createFile(directory.resolve(name))
            assertEquals(file, all.resolve(file.path))
        }
        val ignoreAndroid = all.copy(ignoredDirectories = setOf("Android"))
        assertFalse(ignoreAndroid.shouldWalkRoot(all.appData))
        assertNull(ignoreAndroid.rootFor(directory, isDirectory = true))
    }

    @Test
    fun acceptsOnlyExplicitAppSubdirectoriesAsCustomRoots() {
        val storage = temporaryFolder.newFolder("storage").canonicalFile
        val custom = "Android/data/com.example.app/files"
        for (valid in listOf(custom, "$custom/下载 2026")) assertTrue(valid, ShizukuWhitelist.isValidCustomRoot(valid))
        for (invalid in listOf(
            "", "Android/data", "Android/data/", "Android/data/com.example.app", "Android/data/com.example.app/",
            "/Android/data/com.example.app/files", "Android/data-copy/com.example.app/files",
            "Android/obb/com.example.app/files", "Android/data/./files", "$custom/./Download",
            "$custom/../Download", "Android/data/../com.example.app/files", "$custom//Download",
            "Android/data/com.example.app\\files/Download", "$custom/\u0000",
        )) {
            assertFalse(invalid, ShizukuWhitelist.isValidCustomRoot(invalid))
            assertThrows(IllegalArgumentException::class.java) { ShizukuWhitelist(storage, relativeRoots = listOf(invalid)) }
        }
        val selected = ShizukuWhitelist(storage, relativeRoots = listOf(custom, "$custom/Download"))
        val root = storage.toPath().resolve(custom)
        val file = createFile(root.resolve("Download/report.pdf"))
        assertEquals(listOf(root), selected.roots)
        assertEquals(file, selected.resolve(file.path))
        assertNull(selected.resolve(createFile(root.resolveSibling("other/report.pdf")).path))
        assertNull(selected.copy(relativeRoots = emptyList()).resolve(file.path))
    }

    @Test
    fun refusesEscapingFileLinksDirectoryLinksAndMovedRoots() {
        val storage = temporaryFolder.newFolder("storage").canonicalFile
        val outside = temporaryFolder.newFolder("outside").canonicalFile
        val secret = File(outside, "secret.pdf").apply { writeText("private") }.toPath()
        val whitelist = ShizukuWhitelist(storage)
        val weChat = whitelist.roots[0]
        val qq = whitelist.roots[1]
        Files.createDirectories(qq)
        Files.createDirectories(weChat.parent)
        link(qq.resolve("file.pdf"), secret)
        link(qq.resolve("directory"), outside.toPath())
        link(weChat, outside.toPath())
        val customApp = whitelist.appData.resolve("com.example.custom")
        Files.createDirectories(customApp)
        link(customApp.resolve("files"), outside.toPath())
        val custom = whitelist.copy(relativeRoots = listOf("Android/data/com.example.custom/files"))
        for (scope in listOf(whitelist, whitelist.copy(scanAllAppData = true))) {
            assertNull(scope.resolve(qq.resolve("file.pdf").toString()))
            assertNull(scope.resolve(qq.resolve("directory/secret.pdf").toString()))
            assertNull(scope.resolve(weChat.resolve("secret.pdf").toString()))
        }
        assertNull(custom.resolve(customApp.resolve("files/secret.pdf").toString()))
    }

    @Test
    fun refusesAnAndroidDataRootReplacedWithASymlink() {
        val storage = temporaryFolder.newFolder("storage").canonicalFile
        val outside = temporaryFolder.newFolder("outside").canonicalFile.toPath()
        createFile(outside.resolve("com.example.app/files/secret.pdf"))
        val whitelist = ShizukuWhitelist(storage, scanAllAppData = true)
        Files.createDirectories(whitelist.appData.parent)
        link(whitelist.appData, outside)
        assertFalse(whitelist.isCanonical(whitelist.appData))
        assertNull(whitelist.resolve(whitelist.appData.resolve("com.example.app/files/secret.pdf").toString()))
    }

    private fun createFile(path: Path): File {
        Files.createDirectories(path.parent)
        return path.toFile().apply { writeText("app data") }
    }

    private fun link(from: Path, target: Path) {
        try {
            Files.createSymbolicLink(from, target)
        } catch (exception: IOException) {
            if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) throw exception
            assumeNoException(exception)
        }
    }
}
