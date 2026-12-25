package com.example.cryptoapp

import com.example.cryptoapp.Utils.BoundedIo
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class BoundedIoTest {
    @Test fun acceptsExactLimit() {
        val source = ByteArray(100) { it.toByte() }
        val output = ByteArrayOutputStream()
        assertEquals(100L, BoundedIo.copy(ByteArrayInputStream(source), output, 100))
        assertArrayEquals(source, output.toByteArray())
    }

    @Test fun rejectsOversizedUnknownLengthWithoutWritingPastLimit() {
        val source = ByteArray(100_000)
        val output = ByteArrayOutputStream()
        try {
            BoundedIo.copy(ByteArrayInputStream(source), output, 70_000)
            fail("Expected limit rejection")
        } catch (_: BoundedIo.LimitExceeded) {
            assertTrue(output.size() <= 70_000)
        }
    }

    @Test fun largeImagePreviewIsSampledBeforeDecoding() {
        assertEquals(1, BoundedIo.imageSampleSize(1280, 720, 4096, 4_000_000))
        assertEquals(2, BoundedIo.imageSampleSize(3840, 2160, 4096, 4_000_000))
        assertEquals(8, BoundedIo.imageSampleSize(16000, 16000, 4096, 4_000_000))
        assertEquals(4, BoundedIo.imageSampleSize(10000, 100, 4096, 4_000_000))
    }
}
