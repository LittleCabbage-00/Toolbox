package com.example.cryptoapp.Browser

internal object BrowserRecordIds {
    /** Timestamp-based IDs retain the existing storage format but cannot collide with live records. */
    fun next(now: Long, existing: Collection<Long>): Long {
        val used = existing.toHashSet()
        var candidate = now
        while (candidate in used) candidate++
        return candidate
    }

    /** Replace only selected slots; reject stale, duplicate or ambiguous IDs without changing data. */
    fun <T> reorder(current: List<T>, ids: List<Long>, idOf: (T) -> Long): List<T>? {
        val selected = ids.toHashSet()
        if (ids.size < 2 || selected.size != ids.size) return null
        val matching = current.filter { idOf(it) in selected }
        if (matching.size != ids.size) return null
        val byId = matching.associateBy(idOf)
        if (byId.size != ids.size) return null
        val ordered = ids.map { byId[it] ?: return null }.iterator()
        return current.map { if (idOf(it) in selected) ordered.next() else it }
    }
}
