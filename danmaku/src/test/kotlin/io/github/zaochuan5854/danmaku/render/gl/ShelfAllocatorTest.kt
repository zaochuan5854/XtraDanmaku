package io.github.zaochuan5854.danmaku.render.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfAllocatorTest {
    @Test
    fun allocatesInShelvesWithPadding() {
        val allocator = ShelfAllocator(100, 100, padding = 1)
        val a = allocator.allocate(30, 10)
        val b = allocator.allocate(20, 10)
        val c = allocator.allocate(10, 30)
        assertNotNull(a)
        assertNotNull(b)
        assertNotNull(c)
        a!!
        b!!
        c!!
        assertEquals(3, allocator.usedCount)
        assertEquals(1, a.x)
        assertEquals(1, a.y)
        // a の箱の幅は 32。次の箱は x=32 から。
        assertEquals(33, b.x)
        assertEquals(1, b.y)
        // 新しい棚は a の箱の高さ 12 のあと。
        assertEquals(1, c.x)
        assertEquals(13, c.y)
    }

    @Test
    fun returnsNullWhenOutOfSpace() {
        val allocator = ShelfAllocator(40, 40, padding = 1)
        assertNotNull(allocator.allocate(38, 34))
        assertNull(allocator.allocate(4, 4))
        assertNull(allocator.allocate(100, 10))
    }

    @Test
    fun freedRegionIsReused() {
        val allocator = ShelfAllocator(64, 64, padding = 1)
        val a = allocator.allocate(20, 10)!!
        val b = allocator.allocate(20, 10)!!
        assertTrue(a.x != b.x || a.y != b.y)
        assertEquals(2, allocator.usedCount)

        allocator.free(a)
        assertEquals(1, allocator.usedCount)

        val c = allocator.allocate(20, 10)!!
        assertEquals(a.x, c.x)
        assertEquals(a.y, c.y)
        assertEquals(2, allocator.usedCount)
    }

    @Test
    fun freedLargerRegionSplitsForSmallerAllocationAndMergesBack() {
        val allocator = ShelfAllocator(200, 200, padding = 1)
        val big = allocator.allocate(100, 50)!!
        val other = allocator.allocate(50, 50)!!
        assertNotNull(other)
        allocator.free(big)

        val small1 = allocator.allocate(20, 20)!!
        val small2 = allocator.allocate(20, 20)!!
        val small3 = allocator.allocate(20, 20)!!
        assertNotNull(small1)
        assertNotNull(small2)
        assertNotNull(small3)
        assertEquals(4, allocator.usedCount)

        // 現在割り当てている矩形 (余白込みの箱) は互いに重ならない。
        val regions = listOf(small1, small2, small3, other)
        for (i in regions.indices) {
            for (j in i + 1 until regions.size) {
                val a = regions[i]
                val b = regions[j]
                assertFalse(
                    "boxes overlap: $a and $b",
                    a.x - 1 < b.x + b.width + 1 && b.x - 1 < a.x + a.width + 1 &&
                        a.y - 1 < b.y + b.height + 1 && b.y - 1 < a.y + a.height + 1,
                )
            }
        }

        allocator.free(small1)
        allocator.free(small2)
        allocator.free(small3)
        allocator.free(other)
        allocator.free(other) // 二重解放は無視される。
        assertEquals(0, allocator.usedCount)

        // 結合されていれば、最初と同じ大きさの領域をまた 1 枚で取れる。
        val again = allocator.allocate(100, 50)
        assertNotNull(again)
    }

    @Test
    fun paddedBoxesNeverCrossPageBounds() {
        val allocator = ShelfAllocator(50, 50, padding = 2)
        val regions = ArrayList<ShelfAllocator.Region>()
        var w = 5
        while (true) {
            val r = allocator.allocate(w, (w % 17) + 1) ?: break
            assertTrue(r.x >= 2 && r.y >= 2)
            assertTrue(r.x + r.width + 2 <= 50)
            assertTrue(r.y + r.height + 2 <= 50)
            regions.add(r)
            w += 3
            if (w > 40) w = 5
            if (regions.size > 50) break
        }
        assertTrue(regions.isNotEmpty())
    }

    @Test
    fun usedCountTracksAllocations() {
        val allocator = ShelfAllocator(100, 100)
        assertEquals(0, allocator.usedCount)
        val r = allocator.allocate(10, 10)!!
        assertEquals(1, allocator.usedCount)
        allocator.free(r)
        assertEquals(0, allocator.usedCount)
    }

    @Test
    fun statsTrackUsedAreaAndFreeRects() {
        val allocator = ShelfAllocator(100, 100, padding = 1)
        assertEquals(0f, allocator.usedAreaRatio, 0f)
        assertEquals(0, allocator.freeRectCount)

        val a = allocator.allocate(20, 10)!!
        // 箱は 22 x 12 = 264 px²。
        assertEquals(264L, allocator.usedAreaPx)
        assertEquals(0.0264f, allocator.usedAreaRatio, 1e-6f)
        assertEquals(0, allocator.freeRectCount)

        val b = allocator.allocate(30, 10)!!
        assertEquals(264L + 32L * 12L, allocator.usedAreaPx)
        assertEquals(2, allocator.usedCount)

        allocator.free(a)
        assertEquals(32L * 12L, allocator.usedAreaPx)
        assertEquals(1, allocator.freeRectCount)

        allocator.free(b)
        assertEquals(0L, allocator.usedAreaPx)
        assertEquals(0f, allocator.usedAreaRatio, 0f)
        assertEquals(1, allocator.freeRectCount)

        allocator.reset()
        assertEquals(0L, allocator.usedAreaPx)
        assertEquals(0, allocator.freeRectCount)
    }

    @Test
    fun resetReturnsToEmptyPage() {
        val allocator = ShelfAllocator(100, 100, padding = 1)
        // 断片化させる: 幅の違う矩形を詰めてから飛び飛びに解放する。
        val regions = (1..8).map { allocator.allocate(10 + it, 20)!! }
        regions.filterIndexed { i, _ -> i % 2 == 0 }.forEach { allocator.free(it) }
        assertNull(allocator.allocate(98, 98))

        allocator.reset()
        assertEquals(0, allocator.usedCount)
        val full = allocator.allocate(98, 98)
        assertNotNull(full)
        assertEquals(1, full!!.x)
        assertEquals(1, full.y)
    }
}
