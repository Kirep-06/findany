package com.findany.app.data.indexer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexRefreshSchedulerTest {
    @Test
    fun mergesRefreshRequestsAndNotifiesOnlyAfterSuccessfulCompletion() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val batches = Channel<Set<String>>(Channel.UNLIMITED)
        val finished = Channel<Boolean>()
        val notifications = Channel<Unit>(Channel.UNLIMITED)
        var now = 100L
        try {
            val scheduler = IndexRefreshScheduler(scope, { now }, refresh = {
                batches.send(it)
                finished.receive()
            }, onComplete = { notifications.trySend(Unit) })

            withTimeout(3_000) {
                repeat(5) { scheduler.request() }
                assertEquals(emptySet<String>(), batches.receive())
                assertTrue(notifications.tryReceive().isFailure)
                scheduler.request()
                scheduler.request(mediaPaths = setOf("/a", "/b"))
                scheduler.request(mediaPaths = setOf("/b", "/c"))
                scheduler.request(force = true)
                finished.send(true)
                notifications.receive()
                assertEquals(setOf("/a", "/b", "/c"), batches.receive())
                finished.send(true)
                notifications.receive()

                scheduler.request()
                now += 5_001
                scheduler.request()
                assertEquals(emptySet<String>(), batches.receive())
                finished.send(false)
                scheduler.request(force = true)
                assertEquals(emptySet<String>(), batches.receive())
                assertTrue(notifications.tryReceive().isFailure)
            }
        } finally {
            scope.cancel()
        }
    }
}
