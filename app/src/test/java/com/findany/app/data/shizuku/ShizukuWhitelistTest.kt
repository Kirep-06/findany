package com.findany.app.data.shizuku

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShizukuWhitelistTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun onlyTheTwoChatFoldersAndTheirDescendantsAreAllowed() {
        val storage = temporaryFolder.newFolder("storage").canonicalFile
        val whitelist = ShizukuWhitelist(storage)
        val qq = whitelist.roots[0]
        val weChat = whitelist.roots[1]
        assertEquals(storage.toPath().resolve("Android/data/com.tencent.mobileqq/Tencent/QQfile_recv"), qq)
        assertEquals(storage.toPath().resolve("Android/data/com.tencent.mm/MicroMsg/Download"), weChat)
        for (root in whitelist.roots) {
            val file = root.resolve("2026/聊天文件.pdf").toFile().apply {
                parentFile!!.mkdirs()
                writeText("chat")
            }
            assertEquals(file, whitelist.resolve(file.path))
            assertEquals(root, whitelist.rootFor(file.toPath()))
            val relative = storage.toPath().relativize(file.toPath()).joinToString("/")
            assertEquals(file.toPath(), whitelist.pathForInput("/sdcard/$relative"))
            assertEquals(file.toPath(), whitelist.pathForInput("/$relative"))
            assertNull(whitelist.resolve(root.toString()))
        }
        val unrelated = File(storage, "Android/data/com.tencent.mm/MicroMsg/DownloadCopy/private.pdf").apply {
            parentFile!!.mkdirs()
            writeText("private")
        }
        assertNull(whitelist.resolve(unrelated.path))
        assertNull(whitelist.resolve(weChat.resolve("../DownloadCopy/private.pdf").toString()))
        assertNull(whitelist.resolve(qq.resolve("2026/../2026/聊天文件.pdf").toString()))
        assertNull(whitelist.resolve(qq.resolve("2026/./聊天文件.pdf").toString()))
        assertNull(whitelist.resolve(qq.resolve("missing.pdf").toString()))
    }

    @Test
    fun refusesEscapingFileLinksDirectoryLinksAndMovedRoots() {
        val storage = temporaryFolder.newFolder("storage").canonicalFile
        val outside = temporaryFolder.newFolder("outside").canonicalFile
        val secret = File(outside, "secret.pdf").apply { writeText("private") }.toPath()
        val whitelist = ShizukuWhitelist(storage)
        val qq = whitelist.roots[0]
        val weChat = whitelist.roots[1]
        Files.createDirectories(qq)
        Files.createDirectories(weChat.parent)
        link(qq.resolve("file.pdf"), secret)
        link(qq.resolve("directory"), outside.toPath())
        link(weChat, outside.toPath())
        assertNull(whitelist.resolve(qq.resolve("file.pdf").toString()))
        assertNull(whitelist.resolve(qq.resolve("directory/secret.pdf").toString()))
        assertNull(whitelist.resolve(weChat.resolve("secret.pdf").toString()))
    }

    private fun link(from: Path, target: Path) {
        try {
            Files.createSymbolicLink(from, target)
        } catch (exception: IOException) {
            if (!System.getProperty("os.name").startsWith("Windows")) throw exception
            assumeNoException(exception)
        }
    }
}
