package com.findany.app.ui.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.ThumbnailUtils
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.util.LruCache
import android.util.Size
import androidx.core.graphics.createBitmap
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.indexer.FileCategory
import com.findany.app.provider.SafeUriHelper
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val THUMBNAIL_SIZE = 96
private const val MAX_DECODE_EDGE = THUMBNAIL_SIZE * 8
private const val CACHE_BYTES = 8 * 1024 * 1024

internal object LocalThumbnailLoader {
    private val cache by lazy {
        object : LruCache<String, Bitmap>(CACHE_BYTES) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
        }
    }
    private val paths by lazy { SafeUriHelper(Environment.getExternalStorageDirectory()) }
    private val decoder = Dispatchers.IO.limitedParallelism(2)

    fun canLoad(entry: FileEntryEntity): Boolean {
        if (entry.sourceType != LOCAL_SOURCE || entry.isDir) return false
        return when (entry.extension) {
            "apk" -> true
            "apks", "xapk" -> false
            else -> entry.category == FileCategory.IMAGE.code || entry.category == FileCategory.VIDEO.code
        }
    }

    fun cacheKey(entry: FileEntryEntity): String = "${entry.path}|${entry.lastModified}|${entry.size}"

    fun sampleSize(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 1
        val shortEdge = minOf(width, height)
        val longEdge = maxOf(width, height)
        var sample = 1
        // Cover the crop when possible, while bounding the allocation for very wide or tall images.
        while (shortEdge / sample / 2 >= THUMBNAIL_SIZE || longEdge / sample > MAX_DECODE_EDGE) {
            sample *= 2
        }
        return sample
    }

    suspend fun load(context: Context, entry: FileEntryEntity): Bitmap? {
        if (!canLoad(entry)) return null
        val key = cacheKey(entry)
        cache.get(key)?.let { return it }
        return try {
            withContext(decoder) {
                cache.get(key)?.let { return@withContext it }
                val file = paths.resolveFile(File(entry.path)) ?: return@withContext null
                ensureActive()
                val bitmap = when {
                    entry.extension == "apk" -> decodeApkIcon(context, entry.path)
                    entry.category == FileCategory.IMAGE.code -> decodeImage(file)
                    else -> decodeVideo(file)
                }
                ensureActive()
                bitmap?.also { cache.put(key, it) }
            }
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun decodeApkIcon(context: Context, path: String): Bitmap? {
        val packageManager = context.packageManager
        val appInfo = packageManager.getPackageArchiveInfo(path, 0)?.applicationInfo ?: return null
        if (appInfo.icon == 0) return null
        appInfo.sourceDir = path
        appInfo.publicSourceDir = path
        val icon = appInfo.loadIcon(packageManager)
        if (Build.VERSION.SDK_INT >= 30 && packageManager.isDefaultApplicationIcon(icon)) return null

        val width = icon.intrinsicWidth
        val height = icon.intrinsicHeight
        val scale = THUMBNAIL_SIZE.toFloat() / maxOf(width, height, 1)
        val targetWidth = if (width > 0 && height > 0) (width * scale).toInt().coerceAtLeast(1) else THUMBNAIL_SIZE
        val targetHeight = if (width > 0 && height > 0) (height * scale).toInt().coerceAtLeast(1) else THUMBNAIL_SIZE
        val left = (THUMBNAIL_SIZE - targetWidth) / 2
        val top = (THUMBNAIL_SIZE - targetHeight) / 2
        val bitmap = createBitmap(THUMBNAIL_SIZE, THUMBNAIL_SIZE, Bitmap.Config.ARGB_8888)
        icon.setBounds(left, top, left + targetWidth, top + targetHeight)
        icon.draw(Canvas(bitmap))
        return bitmap
    }

    private suspend fun decodeImage(file: File): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        coroutineContext.ensureActive()
        options.inSampleSize = sampleSize(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
        if (bitmap.width == THUMBNAIL_SIZE && bitmap.height == THUMBNAIL_SIZE) return bitmap
        return try {
            coroutineContext.ensureActive()
            val edge = minOf(bitmap.width, bitmap.height)
            val left = (bitmap.width - edge) / 2
            val top = (bitmap.height - edge) / 2
            val crop = Rect(left, top, left + edge, top + edge)
            val target = Rect(0, 0, THUMBNAIL_SIZE, THUMBNAIL_SIZE)
            createBitmap(THUMBNAIL_SIZE, THUMBNAIL_SIZE).also {
                Canvas(it).drawBitmap(bitmap, crop, target, Paint(Paint.FILTER_BITMAP_FLAG))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun decodeVideo(file: File): Bitmap? = suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        if (continuation.isActive) {
            continuation.resumeWith(runCatching {
                ThumbnailUtils.createVideoThumbnail(file, Size(THUMBNAIL_SIZE, THUMBNAIL_SIZE), signal)
            })
        }
    }
}
