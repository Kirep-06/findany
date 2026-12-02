package com.findany.app.provider

import com.findany.app.data.indexer.FileCategory
import com.findany.app.data.indexer.fileExtension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerMimeFilterTest {
    @Test
    fun selectsTheExpectedCategoryForCommonRequests() {
        val categories = mapOf(
            "image/*" to FileCategory.IMAGE,
            "image/png" to FileCategory.IMAGE,
            "video/*" to FileCategory.VIDEO,
            "audio/*" to FileCategory.AUDIO,
            "application/pdf" to FileCategory.DOCUMENT,
            "application/vnd.android.package-archive" to FileCategory.APK,
            "application/zip" to FileCategory.ARCHIVE,
        )
        for ((mime, category) in categories) {
            val filter = checkNotNull(PickerMimeFilter.fromIntentType(mime))
            assertEquals(mime, category, filter.category {
                when (it) {
                    "image/png" -> "png"
                    "application/zip" -> "zip"
                    else -> null
                }
            })
        }
    }

    @Test
    fun unrestrictedOrMalformedRequestsDefaultToAll() {
        for (value in listOf(null, "", "*/*", "missing-subtype", "*/pdf")) {
            assertNull(PickerMimeFilter.fromIntentType(value))
        }
    }

    @Test
    fun exactPdfRequestDoesNotMatchOtherDocuments() {
        val filter = checkNotNull(PickerMimeFilter.fromIntentType(" Application/PDF; charset=UTF-8 "))
        assertTrue(filter.matches("pdf", ::mimeForExtension))
        assertFalse(filter.matches("txt", ::mimeForExtension))
        assertFalse(filter.matches("jpg", ::mimeForExtension))
    }

    @Test
    fun wildcardAcceptsTheWholeMimeFamily() {
        val filter = checkNotNull(PickerMimeFilter.fromIntentType("image/*"))
        assertTrue(filter.matches("jpg", ::mimeForExtension))
        assertTrue(filter.matches("png", ::mimeForExtension))
        assertFalse(filter.matches("mp4", ::mimeForExtension))
    }

    @Test
    fun packageArchiveRequestMatchesApkFiles() {
        val filter = checkNotNull(PickerMimeFilter.fromIntentType("application/vnd.android.package-archive"))
        assertTrue(filter.matches("apk", ::mimeForExtension))
        assertFalse(filter.matches("xapk", ::mimeForExtension))
    }

    @Test
    fun extrasNarrowWildcardIntentAndCanSpanMultipleCategories() {
        val filter = checkNotNull(PickerMimeFilter.fromIntentType("*/*", arrayOf("image/*", "application/pdf")))
        assertNull(filter.category { null })
        assertTrue(filter.matches("jpg", ::mimeForExtension))
        assertTrue(filter.matches("pdf", ::mimeForExtension))
        assertFalse(filter.matches("mp4", ::mimeForExtension))
    }

    @Test
    fun intersectingExtrasNarrowTheBaseMimeFamily() {
        val filter = checkNotNull(PickerMimeFilter.fromIntentType("image/*", arrayOf("image/png", "application/pdf")))
        assertTrue(filter.matches("png", ::mimeForExtension))
        assertFalse(filter.matches("jpg", ::mimeForExtension))
        assertFalse(filter.matches("pdf", ::mimeForExtension))
    }

    @Test
    fun exactUnknownTypeStillFiltersFiles() {
        val filter = checkNotNull(PickerMimeFilter.fromIntentType("application/octet-stream"))
        assertNull(filter.category { null })
        assertTrue(filter.matches("", ::mimeForExtension))
        assertFalse(filter.matches("pdf", ::mimeForExtension))
    }

    @Test
    fun wildcardExtrasIntersectAnExactRequestAndDisjointTypesAllowNoFiles() {
        val exact = checkNotNull(PickerMimeFilter.fromIntentType("image/png", arrayOf("image/*")))
        assertEquals("/png/", exact.indexedExtensionQuery(listOf("jpg", "png"), ::mimeForExtension))
        val disjoint = checkNotNull(PickerMimeFilter.fromIntentType("image/*", arrayOf("application/pdf")))
        assertEquals("", disjoint.indexedExtensionQuery(listOf("png", "pdf"), ::mimeForExtension))
    }

    @Test
    fun typescriptOverridesThePlatformMappingBeforeLookup() {
        val platform: (String) -> String? = { error("TypeScript must skip the Android MIME map") }
        for (name in listOf("app.ts", "types.d.ts", "Types.D.TS")) {
            val extension = fileExtension(name)
            assertEquals("text/typescript", fileMimeType(extension, platform))
            val video = checkNotNull(PickerMimeFilter.fromIntentType("video/*"))
            assertFalse(video.matches(extension))
            val text = checkNotNull(PickerMimeFilter.fromIntentType("text/*"))
            assertTrue(text.matches(extension))
        }
        assertEquals("video/mp2ts", fileMimeType("m2ts") { "video/mp2ts" })
        assertEquals("application/octet-stream", fileMimeType("unknown") { null })
    }

    private fun mimeForExtension(extension: String): String = when (extension) {
        "jpg" -> "image/jpeg"
        "png" -> "image/png"
        "mp4" -> "video/mp4"
        "pdf" -> "application/pdf"
        "apk" -> "application/vnd.android.package-archive"
        "txt" -> "text/plain"
        else -> "application/octet-stream"
    }
}
