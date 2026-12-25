package com.example.cryptoapp.Browser

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

class BoundedPrefetchCacheTest {
    private val pending = ArrayDeque<Runnable>()
    private val executor = Executor { pending.addLast(it) }

    @Test fun sharedBudgetIncludesRunningAndCompletedEntries() {
        val cache = BoundedPrefetchCache<String, String>(2)
        assertTrue(cache.offer("video-a", executor) { "a" })
        assertTrue(cache.offer("audio-b", executor) { "b" })
        assertFalse(cache.offer("video-c", executor) { "c" })
        pending.removeFirst().run()
        assertEquals("a", cache.get("video-a")!!.get())
        assertFalse(cache.offer("video-c", executor) { "c" })
        cache.discard("video-a")
        assertTrue(cache.offer("video-c", executor) { "c" })
        cache.close()
    }

    @Test fun discardedRunningEntryRetainsSlotUntilWorkerFinishes() {
        val cache = BoundedPrefetchCache<String, String>(1)
        assertTrue(cache.offer("a", executor) { "a" })
        cache.discard("a")
        assertNull(cache.get("a"))
        assertFalse(cache.offer("b", executor) { "b" })
        pending.removeFirst().run()
        assertTrue(cache.offer("b", executor) { "b" })
        cache.close()
    }

    @Test fun failedPrefetchReleasesCapacityAndStaleWaiterCannotDiscardReplacement() {
        val cache = BoundedPrefetchCache<String, String>(1)
        assertTrue(cache.offer("a", executor) { throw java.io.IOException("failed") })
        val old = cache.get("a")!!
        pending.removeFirst().run()
        assertTrue(old.isCompletedExceptionally)
        assertNull(cache.get("a"))
        assertTrue(cache.offer("a", executor) { "new" })
        cache.discard("a", old)
        assertNotNull(cache.get("a"))
        pending.removeFirst().run()
        assertEquals("new", cache.get("a")!!.get())
        cache.close()
    }

    @Test fun rejectionDoesNotLeakCapacityAndCloseCancelsWaiters() {
        val cache = BoundedPrefetchCache<String, String>(1)
        assertFalse(cache.offer("a", Executor { throw RejectedExecutionException() }) { "a" })
        assertTrue(cache.offer("b", executor) { "b" })
        val waiter = cache.get("b")!!
        cache.close()
        assertTrue(waiter.isCancelled)
        assertFalse(cache.offer("c", executor) { "c" })
    }
}
