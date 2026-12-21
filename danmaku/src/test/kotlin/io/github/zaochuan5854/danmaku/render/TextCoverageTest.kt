package io.github.zaochuan5854.danmaku.render

import java.nio.ByteBuffer
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TextCoverageTest {
    @Test
    fun interleaveReadsRowsWithSourcePadding() {
        val width = 3
        val height = 2
        val fillRowBytes = 5
        val outlineRowBytes = 4
        val fill = ByteBuffer.wrap(
            byteArrayOf(
                1, 2, 3, 91, 92,
                4, 5, 6, 93, 94,
            ),
        )
        val outline = ByteBuffer.wrap(
            byteArrayOf(
                10, 20, 30, 81,
                40, 50, 60, 82,
            ),
        )
        val out = ByteBuffer.allocate(width * height * 2)

        CoverageInterleave.interleave(
            fill = fill,
            fillRowBytes = fillRowBytes,
            outline = outline,
            outlineRowBytes = outlineRowBytes,
            width = width,
            height = height,
            out = out,
        )

        val expected = byteArrayOf(
            1, 10, 2, 20, 3, 30,
            4, 40, 5, 50, 6, 60,
        )
        val actual = ByteArray(expected.size)
        out.position(0)
        out.get(actual)
        assertArrayEquals(expected, actual)
        assertEquals(0, fill.position())
        assertEquals(0, outline.position())
    }

    @Test
    fun interleaveRespectsOutputLimitAndRejectsTooSmallBuffers() {
        val fill = ByteBuffer.wrap(byteArrayOf(1, 2))
        val outline = ByteBuffer.wrap(byteArrayOf(3, 4))
        val tooSmallOut = ByteBuffer.allocate(3)
        assertThrows(IllegalArgumentException::class.java) {
            CoverageInterleave.interleave(fill, 2, outline, 2, 2, 1, tooSmallOut)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CoverageInterleave.interleave(fill, 1, outline, 2, 2, 1, ByteBuffer.allocate(4))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CoverageInterleave.interleave(fill, 2, outline, 1, 2, 1, ByteBuffer.allocate(4))
        }
        assertThrows(IllegalArgumentException::class.java) {
            CoverageInterleave.interleave(fill, 2, outline, 2, 0, 1, ByteBuffer.allocate(4))
        }
    }

    @Test
    fun interleaveWithoutRowPadding() {
        val fill = ByteBuffer.wrap(byteArrayOf(7, 8, 9, 10))
        val outline = ByteBuffer.wrap(byteArrayOf(70, 80, 90, 100))
        val out = ByteBuffer.allocate(8)
        CoverageInterleave.interleave(fill, 2, outline, 2, 2, 2, out)
        val actual = ByteArray(8).also {
            out.position(0)
            out.get(it)
        }
        assertArrayEquals(
            byteArrayOf(7, 70, 8, 80, 9, 90, 10, 100),
            actual,
        )
    }

    @Test
    fun interleaveWithBorderPlacesContentAndZeroesGarbageBorders() {
        val border = 1
        val width = 2
        val height = 2
        val fill = byteArrayOf(1, 2, 3, 4)
        val outline = byteArrayOf(10, 20, 30, 40)
        // 使い回しの配列に前の内容が残っている状況を再現する。
        val out = ByteArray((width + 2 * border) * (height + 2 * border) * 2) { 0x7F }
        CoverageInterleave.interleave(
            fill = fill,
            fillRowBytes = width,
            outline = outline,
            outlineRowBytes = width,
            width = width,
            height = height,
            out = out,
            border = border,
        )
        val expected = byteArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 1, 10, 2, 20, 0, 0,
            0, 0, 3, 30, 4, 40, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0,
        )
        assertArrayEquals(expected, out)
    }

    @Test
    fun interleaveWithBorderValidatesPaddedOutputSize() {
        val fill = byteArrayOf(1, 2)
        val outline = byteArrayOf(3, 4)
        val paddedBytes = (2 + 2 * 1) * (1 + 2 * 1) * 2
        assertEquals(24, paddedBytes)
        assertThrows(IllegalArgumentException::class.java) {
            CoverageInterleave.interleave(
                fill = fill,
                fillRowBytes = 2,
                outline = outline,
                outlineRowBytes = 2,
                width = 2,
                height = 1,
                out = ByteArray(paddedBytes - 1),
                border = 1,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            CoverageInterleave.interleave(
                fill = fill,
                fillRowBytes = 2,
                outline = outline,
                outlineRowBytes = 2,
                width = 2,
                height = 1,
                out = ByteArray(paddedBytes),
                border = -1,
            )
        }
        val out = ByteArray(paddedBytes) { 0x55 }
        CoverageInterleave.interleave(
            fill = fill,
            fillRowBytes = 2,
            outline = outline,
            outlineRowBytes = 2,
            width = 2,
            height = 1,
            out = out,
            border = 1,
        )
        val expected = byteArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0,
            0, 0, 1, 3, 2, 4, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0,
        )
        assertArrayEquals(expected, out)

        val fillBuffer = ByteBuffer.wrap(fill)
        val outlineBuffer = ByteBuffer.wrap(outline)
        assertThrows(IllegalArgumentException::class.java) {
            CoverageInterleave.interleave(
                fill = fillBuffer,
                fillRowBytes = 2,
                outline = outlineBuffer,
                outlineRowBytes = 2,
                width = 2,
                height = 1,
                out = ByteBuffer.allocate(paddedBytes - 1),
                border = 1,
            )
        }
        val outBuffer = ByteBuffer.allocate(paddedBytes)
        CoverageInterleave.interleave(
            fill = fillBuffer,
            fillRowBytes = 2,
            outline = outlineBuffer,
            outlineRowBytes = 2,
            width = 2,
            height = 1,
            out = outBuffer,
            border = 1,
        )
        val actual = ByteArray(paddedBytes).also {
            outBuffer.position(0)
            outBuffer.get(it)
        }
        assertArrayEquals(expected, actual)
    }

    @Test
    fun poolReusesBufferAndLimitsRetention() {
        val pool = CoverageBufferPool(maxPooledBuffers = 2)
        val first = pool.acquire(64)
        assertTrue(first.isDirect)
        assertEquals(0, first.position())
        assertEquals(64, first.limit())
        assertEquals(0, pool.pooledCount)

        pool.release(first)
        assertEquals(1, pool.pooledCount)
        val reused = pool.acquire(32)
        assertSame(first, reused)
        assertEquals(0, reused.position())
        assertEquals(32, reused.limit())
        assertEquals(0, pool.pooledCount)

        val second = pool.acquire(128)
        val third = pool.acquire(128)
        pool.release(second)
        pool.release(third)
        assertEquals(2, pool.pooledCount)
        // 3 本目はプールが満杯なので保持しない (解放しても例外にならない)。
        val fourth = pool.acquire(128)
        assertNotNull(fourth)
        pool.release(fourth)
        assertEquals(2, pool.pooledCount)
    }

    @Test
    fun poolChoosesSmallestFittingBuffer() {
        val pool = CoverageBufferPool(maxPooledBuffers = 4)
        val small = pool.acquire(32)
        val medium = pool.acquire(64)
        val large = pool.acquire(256)
        pool.release(large)
        pool.release(small)
        pool.release(medium)

        val forMedium = pool.acquire(60)
        assertSame(medium, forMedium)
        val forLarge = pool.acquire(200)
        assertSame(large, forLarge)
        val forTiny = pool.acquire(10)
        assertSame(small, forTiny)
    }

    @Test
    fun textCoverageReleaseIsIdempotentAndReturnsBuffer() {
        val pool = CoverageBufferPool(maxPooledBuffers = 4)
        val coverage = TextCoverage.acquire(width = 4, height = 3, pool = pool)
        assertEquals(4, coverage.width)
        assertEquals(3, coverage.height)
        assertEquals(TextCoverage.BORDER_PX, coverage.border)
        assertEquals(6, coverage.strideWidth)
        assertEquals(5, coverage.paddedHeight)
        assertEquals(60, coverage.buffer.limit())
        assertTrue(coverage.buffer.isDirect)
        assertFalse(coverage.isReleased)
        assertEquals(0, pool.pooledCount)

        coverage.release()
        assertTrue(coverage.isReleased)
        assertEquals(1, pool.pooledCount)
        coverage.release()
        assertEquals(1, pool.pooledCount)

        val again = TextCoverage.acquire(width = 2, height = 3, pool = pool)
        assertSame(coverage.buffer, again.buffer)
        assertEquals(4, again.strideWidth)
        assertEquals(5, again.paddedHeight)
        assertEquals(40, again.buffer.limit())
        assertEquals(0, again.buffer.position())
        again.release()
    }

    @Test
    fun textCoverageBufferLimitIncludesBorder() {
        val pool = CoverageBufferPool(maxPooledBuffers = 1)
        val coverage = TextCoverage.acquire(width = 5, height = 4, pool = pool, border = 2)
        assertEquals(5, coverage.width)
        assertEquals(4, coverage.height)
        assertEquals(2, coverage.border)
        assertEquals(9, coverage.strideWidth)
        assertEquals(8, coverage.paddedHeight)
        assertEquals(9 * 8 * 2, coverage.buffer.limit())
        coverage.release()
    }

    @Test
    fun poolIsThreadSafeAndNeverHandsOutSameBufferTwice() {
        val pool = CoverageBufferPool(maxPooledBuffers = 2)
        val threadCount = 4
        val iterations = 200
        val inFlight = Collections.synchronizedSet(
            Collections.newSetFromMap(IdentityHashMap<ByteBuffer, Boolean>()),
        )
        val failure = AtomicBoolean(false)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(threadCount)
        try {
            val futures = (0 until threadCount).map { threadId ->
                executor.submit {
                    start.await()
                    repeat(iterations) {
                        val buffer = pool.acquire(64)
                        if (!inFlight.add(buffer)) {
                            failure.set(true)
                        }
                        buffer.putInt(0, threadId)
                        Thread.yield()
                        if (buffer.getInt(0) != threadId) {
                            failure.set(true)
                        }
                        if (!inFlight.remove(buffer)) {
                            failure.set(true)
                        }
                        pool.release(buffer)
                    }
                }
            }
            start.countDown()
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
        assertFalse("a buffer was used by two threads at once", failure.get())
        assertTrue(pool.pooledCount <= 2)
    }
}
