package com.example.cryptoapp.Utils

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

internal object BoundedIo {
    class LimitExceeded : IOException("Input exceeds configured limit")

    /** Copy at most [limit] bytes; reject an oversized stream rather than filling the destination. */
    fun copy(input: InputStream, output: OutputStream, limit: Long): Long {
        require(limit >= 0)
        val buffer = ByteArray(64 * 1024)
        var written = 0L
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val remaining = limit - written
            // Read at most one extra byte so an unknown-length stream is rejected as soon as possible.
            val requested = if (remaining >= buffer.size) buffer.size else (remaining + 1).toInt()
            val count = input.read(buffer, 0, requested)
            if (count < 0) return written
            if (count.toLong() > remaining) throw LimitExceeded()
            output.write(buffer, 0, count)
            written += count
        }
    }

    /** Power-of-two Android bitmap sample factor; bound dimensions and estimated decoded pixels. */
    fun imageSampleSize(width: Int, height: Int, maxDimension: Int, maxPixels: Long): Int {
        require(width > 0 && height > 0 && maxDimension > 0 && maxPixels > 0)
        var sample = 1
        while (true) {
            val w = (width.toLong() + sample - 1) / sample
            val h = (height.toLong() + sample - 1) / sample
            if (maxOf(w, h) <= maxDimension && w * h <= maxPixels) return sample
            check(sample <= Int.MAX_VALUE / 2) { "Image dimensions cannot be sampled within budget" }
            sample *= 2
        }
    }
}
