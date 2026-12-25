package com.example.cryptoapp.Browser

import org.junit.Assert.*
import org.junit.Test

class BrowserRecordIdsTest {
    @Test fun idDoesNotCollideDuringSameMillisecond() {
        assertEquals(103L, BrowserRecordIds.next(100, listOf(100L, 101L, 102L)))
        assertEquals(100L, BrowserRecordIds.next(100, listOf(101L)))
    }

    @Test fun reorderPreservesUnselectedSlots() {
        assertEquals(listOf(3L, 2L, 1L, 4L),
            BrowserRecordIds.reorder(listOf(1L, 2L, 3L, 4L), listOf(3L, 1L)) { it })
    }

    @Test fun reorderRejectsMissingAndDuplicateIds() {
        val items = listOf(1L, 2L, 3L)
        assertNull(BrowserRecordIds.reorder(items, listOf(2L, 2L)) { it })
        assertNull(BrowserRecordIds.reorder(items, listOf(2L, 9L)) { it })
        assertNull(BrowserRecordIds.reorder(listOf(1L, 1L, 2L), listOf(1L, 2L)) { it })
    }
}
