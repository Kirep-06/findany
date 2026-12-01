package com.findany.app.ui.screen

import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.data.indexer.FileCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalThumbnailLoaderTest {
    private val image = FileEntryEntity(
        path = "/storage/emulated/0/DCIM/photo.jpg",
        name = "photo.jpg",
        nameLower = "photo.jpg",
        parentPath = "/storage/emulated/0/DCIM",
        extension = "jpg",
        category = FileCategory.IMAGE.code,
        size = 2_048,
        lastModified = 1_000,
        isDir = false,
        sourceType = LOCAL_SOURCE,
    )
    private val apk = image.copy(
        path = "/storage/emulated/0/DCIM/app.apk",
        name = "app.apk",
        nameLower = "app.apk",
        extension = "apk",
        category = FileCategory.APK.code,
    )

    @Test
    fun cacheKeyIncludesPathModificationTimeAndSize() {
        val key = LocalThumbnailLoader.cacheKey(image)
        assertEquals("/storage/emulated/0/DCIM/photo.jpg|1000|2048", key)
        assertNotEquals(key, LocalThumbnailLoader.cacheKey(image.copy(path = "/other/photo.jpg")))
        assertNotEquals(key, LocalThumbnailLoader.cacheKey(image.copy(lastModified = 1_001)))
        assertNotEquals(key, LocalThumbnailLoader.cacheKey(image.copy(size = 2_049)))
    }

    @Test
    fun acceptsLocalMediaFiles() {
        assertTrue(LocalThumbnailLoader.canLoad(image))
        assertTrue(LocalThumbnailLoader.canLoad(image.copy(category = FileCategory.VIDEO.code)))
    }

    @Test
    fun acceptsOnlyLocalSingleApkFilesForAppIcons() {
        assertTrue(LocalThumbnailLoader.canLoad(apk))
        assertTrue(LocalThumbnailLoader.canLoad(apk.copy(category = FileCategory.OTHER.code)))
        assertFalse(LocalThumbnailLoader.canLoad(apk.copy(extension = "apks")))
        assertFalse(LocalThumbnailLoader.canLoad(apk.copy(extension = "xapk")))
        assertFalse(LocalThumbnailLoader.canLoad(apk.copy(sourceType = SHIZUKU_SOURCE)))
        assertFalse(LocalThumbnailLoader.canLoad(apk.copy(isDir = true)))
    }

    @Test
    fun skipsNonLocalDirectoriesAndOtherTypes() {
        val skipped = listOf(
            image.copy(sourceType = SHIZUKU_SOURCE),
            image.copy(sourceType = SHIZUKU_SOURCE, category = FileCategory.VIDEO.code),
            image.copy(sourceType = 42),
            image.copy(isDir = true),
        ) + FileCategory.entries.filter { it != FileCategory.IMAGE && it != FileCategory.VIDEO }
            .map { image.copy(category = it.code) }
        for (entry in skipped) {
            assertFalse(LocalThumbnailLoader.canLoad(entry))
        }
    }

    @Test
    fun samplesNormalImagesByPowersOfTwoToCoverTheCrop() {
        assertEquals(32, LocalThumbnailLoader.sampleSize(4_032, 3_072))
        assertEquals(16, LocalThumbnailLoader.sampleSize(3_024, 4_032))
        assertEquals(1, LocalThumbnailLoader.sampleSize(191, 191))
        assertEquals(2, LocalThumbnailLoader.sampleSize(192, 192))
    }

    @Test
    fun limitsWideOrTallDecodesAndHandlesInvalidBounds() {
        assertEquals(16, LocalThumbnailLoader.sampleSize(12_000, 100))
        assertEquals(16, LocalThumbnailLoader.sampleSize(100, 12_000))
        assertEquals(1, LocalThumbnailLoader.sampleSize(0, 100))
        assertEquals(1, LocalThumbnailLoader.sampleSize(100, -1))
    }
}
