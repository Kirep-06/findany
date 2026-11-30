package com.findany.app.data.indexer

import android.content.ContentResolver
import android.database.ContentObserver
import android.provider.MediaStore
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce

internal class MediaStoreWatcher(private val resolver: ContentResolver) {
    @OptIn(FlowPreview::class)
    fun changes() = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        try {
            for (volume in listOf(MediaStore.VOLUME_EXTERNAL, MediaStore.VOLUME_EXTERNAL_PRIMARY)) {
                resolver.registerContentObserver(MediaStore.Files.getContentUri(volume), true, observer)
            }
            awaitClose()
        } catch (_: SecurityException) {
            // Storage access may have been revoked since the activity checked it.
            close()
        } finally {
            resolver.unregisterContentObserver(observer)
        }
    }.debounce(3_000L).buffer(Channel.CONFLATED)
}
