package com.findany.app.data.indexer

import android.content.ContentResolver
import android.content.ContentUris
import android.database.ContentObserver
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow

internal class MediaStoreWatcher(private val resolver: ContentResolver) {
    fun changes() = flow {
        val lock = Any()
        val pending = LinkedHashSet<Uri>()
        var changed = false
        val lastPaths = LinkedHashMap<Uri, String>()
        observe { uri ->
            synchronized(lock) {
                changed = true
                if (uri != null && pending.size < 256 && isItemUri(uri)) pending.add(uri)
            }
        }.collect {
            delay(1_000)
            val uris = synchronized(lock) {
                if (!changed) null else pending.toList().also {
                    changed = false
                    pending.clear()
                }
            } ?: return@collect
            val paths = buildSet {
                for (uri in uris) {
                    lastPaths.remove(uri)?.let(::add)
                    val path = lookupPath(uri) ?: continue
                    add(path)
                    lastPaths[uri] = path
                    if (lastPaths.size > 512) lastPaths.remove(lastPaths.keys.first())
                }
            }
            emit(paths)
        }
    }

    private fun observe(onChange: (Uri?) -> Unit) = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = onChange(selfChange, null)

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                onChange(uri)
                trySend(Unit)
            }
        }
        try {
            for (volume in listOf(MediaStore.VOLUME_EXTERNAL, MediaStore.VOLUME_EXTERNAL_PRIMARY)) {
                val collections = listOf(
                    MediaStore.Files.getContentUri(volume),
                    MediaStore.Images.Media.getContentUri(volume),
                    MediaStore.Video.Media.getContentUri(volume),
                    MediaStore.Audio.Media.getContentUri(volume),
                    MediaStore.Downloads.getContentUri(volume),
                )
                for (uri in collections) resolver.registerContentObserver(uri, true, observer)
            }
            awaitClose()
        } catch (_: SecurityException) {
            // Storage access may have been revoked since the activity checked it.
            close()
        } finally {
            resolver.unregisterContentObserver(observer)
        }
    }.buffer(Channel.CONFLATED)

    private fun isItemUri(uri: Uri): Boolean = try {
        uri.authority == MediaStore.AUTHORITY && ContentUris.parseId(uri) > 0L
    } catch (_: NumberFormatException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    }

    @Suppress("DEPRECATION")
    private fun lookupPath(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SQLiteException) {
        null
    }
}
