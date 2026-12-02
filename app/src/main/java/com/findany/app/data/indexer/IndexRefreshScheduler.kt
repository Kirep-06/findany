package com.findany.app.data.indexer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

internal class IndexRefreshScheduler(
    scope: CoroutineScope,
    private val now: () -> Long,
    private val refresh: suspend (Set<String>) -> Boolean,
    private val onComplete: () -> Unit,
) {
    private val lock = Any()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val paths = LinkedHashSet<String>()
    private var pending = false
    private var running = false
    private var lastFinished: Long? = null

    init {
        scope.launch {
            for (signal in wake) {
                val batch = synchronized(lock) {
                    pending = false
                    running = true
                    paths.toSet().also { paths.clear() }
                }
                val completed = try {
                    refresh(batch)
                } finally {
                    synchronized(lock) {
                        running = false
                        lastFinished = now()
                    }
                }
                if (completed) onComplete()
            }
        }
    }

    fun request(mediaPaths: Set<String>? = null, force: Boolean = false) {
        synchronized(lock) {
            val recent = lastFinished?.let { now() - it < 5_000L } == true
            // A query triggered by notification can use the refreshed index.
            if (!force && mediaPaths == null && (pending || running || recent)) return
            for (path in mediaPaths.orEmpty()) {
                if (paths.size >= 512) break
                paths.add(path)
            }
            pending = true
            wake.trySend(Unit)
        }
    }
}
