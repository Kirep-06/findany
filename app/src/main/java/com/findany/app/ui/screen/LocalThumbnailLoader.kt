package com.findany.app.ui.screen

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.ThumbnailUtils
import android.os.CancellationSignal
import android.os.Environment
import android.system.Os
import android.system.OsConstants.SEEK_SET
import android.util.DisplayMetrics
import android.util.LruCache
import android.util.Size
import android.util.TypedValue
import androidx.core.graphics.createBitmap
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.indexer.FileCategory
import com.findany.app.provider.SafeUriHelper
import com.findany.app.provider.localDocumentIdentity
import com.findany.app.provider.openLocalDocument
import java.io.Closeable
import java.io.File
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

private const val THUMBNAIL_SIZE = 96
private const val MAX_DECODE_EDGE = THUMBNAIL_SIZE * 8
private const val CACHE_BYTES = 8 * 1024 * 1024
private const val MAX_APK_BYTES = 512L * 1024 * 1024
private const val MAX_ICON_FILE_BYTES = 1024L * 1024

internal suspend fun <Source : Closeable, Image> decodeThumbnailSource(
    open: () -> Source,
    bounds: (Source) -> Pair<Int, Int>,
    decode: (Source, Int) -> Image?,
): Image? = open().use { source ->
    val (width, height) = bounds(source)
    if (width <= 0 || height <= 0) return null
    coroutineContext.ensureActive()
    decode(source, LocalThumbnailLoader.sampleSize(width, height))
}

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
        while (shortEdge / sample / 2 >= THUMBNAIL_SIZE || (longEdge - 1) / sample >= MAX_DECODE_EDGE) {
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
                    entry.extension == "apk" -> decodeApkIcon(context, file)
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

    private fun decodeApkIcon(context: Context, file: File): Bitmap? = openLocalDocument(file).use { descriptor ->
        val identity = localDocumentIdentity(descriptor, file)
        if (identity.size !in 1..MAX_APK_BYTES) return null
        val packageManager = context.packageManager
        val icon = ZipFile(file).use { archive ->
            if ((archive.getEntry("AndroidManifest.xml")?.size ?: -1L) !in 1..MAX_ICON_FILE_BYTES ||
                (archive.getEntry("resources.arsc")?.size ?: -1L) !in 1..(16 * MAX_ICON_FILE_BYTES)
            ) return null
            if (localDocumentIdentity(descriptor, file) != identity) return null
            val appInfo = packageManager.getPackageArchiveInfo(file.path, 0)?.applicationInfo ?: return null
            if (appInfo.icon == 0) return null
            appInfo.sourceDir = file.path
            appInfo.publicSourceDir = file.path
            val resources = packageManager.getResourcesForApplication(appInfo)
            if (!apkIconFits(resources, archive, appInfo.icon) || localDocumentIdentity(descriptor, file) != identity) {
                return null
            }
            resources.getDrawable(appInfo.icon, null)
        }
        val width = icon.intrinsicWidth
        val height = icon.intrinsicHeight
        if (maxOf(width, height) > MAX_DECODE_EDGE || localDocumentIdentity(descriptor, file) != identity) return null
        val scale = THUMBNAIL_SIZE.toFloat() / maxOf(width, height, 1)
        val targetWidth = if (width > 0 && height > 0) (width * scale).toInt().coerceAtLeast(1) else THUMBNAIL_SIZE
        val targetHeight = if (width > 0 && height > 0) (height * scale).toInt().coerceAtLeast(1) else THUMBNAIL_SIZE
        val left = (THUMBNAIL_SIZE - targetWidth) / 2
        val top = (THUMBNAIL_SIZE - targetHeight) / 2
        val bitmap = createBitmap(THUMBNAIL_SIZE, THUMBNAIL_SIZE, Bitmap.Config.ARGB_8888)
        icon.setBounds(left, top, left + targetWidth, top + targetHeight)
        icon.draw(Canvas(bitmap))
        bitmap
    }

    private fun apkIconFits(resources: Resources, archive: ZipFile, icon: Int): Boolean {
        var remainingElements = 128
        var remainingPixels = MAX_DECODE_EDGE.toLong() * MAX_DECODE_EDGE * 2
        val active = HashSet<Int>()
        fun check(id: Int): Boolean {
            if (id ushr 24 == 1) return true // Framework resources are installed by the OS.
            if (--remainingElements < 0 || active.size >= 8 || !active.add(id)) return false
            try {
                val value = TypedValue()
                resources.getValue(id, value, true)
                if (value.type == TypedValue.TYPE_DIMENSION) {
                    return kotlin.math.abs(value.getDimension(resources.displayMetrics)) <= MAX_DECODE_EDGE
                }
                val path = value.string?.toString() ?: return value.type != TypedValue.TYPE_ATTRIBUTE
                if ((archive.getEntry(path)?.size ?: -1L) !in 1..MAX_ICON_FILE_BYTES) return false
                if (path.endsWith(".xml")) {
                    resources.getXml(id).use { parser ->
                        while (parser.next() != XmlPullParser.END_DOCUMENT) {
                            if (parser.eventType != XmlPullParser.START_TAG) continue
                            if (--remainingElements < 0 || parser.depth > 16) return false
                            for (attribute in 0 until parser.attributeCount) {
                                val reference = parser.getAttributeResourceValue(attribute, 0)
                                if (reference != 0 && !check(reference)) return false
                            }
                        }
                    }
                    return true
                }
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resources.openRawResource(id).use { BitmapFactory.decodeStream(it, null, options) }
                val density = if (value.density == TypedValue.DENSITY_DEFAULT) DisplayMetrics.DENSITY_DEFAULT else value.density
                val scale = if (density == TypedValue.DENSITY_NONE) 1.0
                else maxOf(1.0, resources.displayMetrics.densityDpi.toDouble() / density)
                val width = kotlin.math.ceil(options.outWidth * scale).toLong()
                val height = kotlin.math.ceil(options.outHeight * scale).toLong()
                if (width !in 1..MAX_DECODE_EDGE.toLong() || height !in 1..MAX_DECODE_EDGE.toLong()) return false
                remainingPixels -= width * height
                return remainingPixels >= 0
            } finally {
                active.remove(id)
            }
        }
        return check(icon)
    }

    private suspend fun decodeImage(file: File): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val bitmap = decodeThumbnailSource(
            open = { openLocalDocument(file) },
            bounds = { descriptor ->
                localDocumentIdentity(descriptor, file)
                BitmapFactory.decodeFileDescriptor(descriptor.fileDescriptor, null, options)
                options.outWidth to options.outHeight
            },
            decode = { descriptor, sample ->
                Os.lseek(descriptor.fileDescriptor, 0L, SEEK_SET)
                options.inSampleSize = sample
                options.inJustDecodeBounds = false
                BitmapFactory.decodeFileDescriptor(descriptor.fileDescriptor, null, options)
            },
        ) ?: return null
        if (maxOf(bitmap.width, bitmap.height) > MAX_DECODE_EDGE) {
            bitmap.recycle()
            return null
        }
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
