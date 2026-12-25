package com.example.cryptoapp.Browser

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/** A shared capacity budget for queued, running and completed prefetches across all HLS playlists. */
internal class BoundedPrefetchCache<K, V>(private val capacity: Int) {
    private class Entry<V> {
        val future = CompletableFuture<V>()
        var discarded = false
    }

    private val entries = HashMap<K, Entry<V>>()
    private var closed = false

    @Synchronized
    fun offer(key: K, executor: Executor, fetch: () -> V): Boolean {
        if (closed || entries.size >= capacity || entries.containsKey(key)) return false
        val entry = Entry<V>()
        entries[key] = entry
        try {
            executor.execute {
                try {
                    if (!entry.future.isCancelled) entry.future.complete(fetch())
                } catch (error: Throwable) {
                    entry.future.completeExceptionally(error)
                    if (error is Error) throw error
                } finally {
                    synchronized(this) {
                        if ((entry.discarded || entry.future.isCompletedExceptionally) && entries[key] === entry) entries.remove(key)
                    }
                }
            }
            return true
        } catch (_: RejectedExecutionException) {
            entries.remove(key)
            entry.future.cancel(false)
            return false
        }
    }

    @Synchronized
    fun get(key: K): CompletableFuture<V>? = entries[key]?.takeUnless { it.discarded }?.future

    @Synchronized
    fun discard(key: K, expected: CompletableFuture<V>? = null) {
        val entry = entries[key] ?: return
        if (expected != null && entry.future !== expected) return
        if (entry.future.isDone) entries.remove(key)
        else entry.discarded = true // Wait for the running worker before releasing its slot.
    }

    @Synchronized
    fun close() {
        closed = true
        entries.values.forEach { it.future.cancel(false) }
        entries.clear()
    }
}
