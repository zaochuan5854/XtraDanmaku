package io.github.zaochuan5854.danmaku.render.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmoteAtlasStateTest {
    @Test
    fun sameKeyReusesCellAndCountsReferences() {
        val state = EmoteAtlasState(pageSizePx = 256, cellSizePx = 128)
        val first = state.acquire("a")
        assertTrue(first.isNew)
        assertTrue(first.pageAdded)
        assertEquals(0, first.cellIndex)
        assertEquals(1, state.refCountOf("a"))

        val second = state.acquire("a")
        assertFalse(second.isNew)
        assertFalse(second.pageAdded)
        assertEquals(first.cellIndex, second.cellIndex)
        assertEquals(2, state.refCountOf("a"))

        state.release("a")
        assertEquals(1, state.refCountOf("a"))
        state.release("a")
        assertEquals(0, state.refCountOf("a"))
        // 参照 0 でもキャッシュとして残る。
        assertEquals(first.cellIndex, state.cellOf("a"))
        assertFalse(state.acquire("a").isNew)
    }

    @Test
    fun evictsOnlyUnreferencedLeastRecentlyUsedCell() {
        // 1 ページ 2x2 = 4 マス。
        val state = EmoteAtlasState(pageSizePx = 256, cellSizePx = 128)
        val a = state.acquire("a").cellIndex
        val b = state.acquire("b").cellIndex
        val c = state.acquire("c").cellIndex
        val d = state.acquire("d").cellIndex
        assertEquals(1, state.pageCount)

        state.release("a")
        state.acquire("b") // b を最近使ったことにする (参照 2)
        state.release("b") // 参照 1 のまま
        state.release("c") // c は a より新しい
        // a が最も古い参照 0。
        val e = state.acquire("e")
        assertTrue(e.isNew)
        assertFalse(e.pageAdded)
        assertEquals(a, e.cellIndex)
        assertEquals(-1, state.cellOf("a"))
        assertEquals(1, state.refCountOf("b"))
        assertEquals(0, state.refCountOf("c"))
        assertEquals(1, state.refCountOf("d"))
        assertNotEquals(b, e.cellIndex)
        assertEquals(c, state.cellOf("c"))
        assertEquals(d, state.cellOf("d"))
    }

    @Test
    fun allReferencedAddsNewPage() {
        val state = EmoteAtlasState(pageSizePx = 256, cellSizePx = 128) // 4 cells per page
        repeat(4) { i ->
            val r = state.acquire("k$i")
            assertTrue(r.isNew)
            assertEquals(if (i == 0) true else false, r.pageAdded)
        }
        assertEquals(1, state.pageCount)

        val fifth = state.acquire("k4")
        assertTrue(fifth.isNew)
        assertTrue(fifth.pageAdded)
        assertEquals(2, state.pageCount)
        assertEquals(4, fifth.cellIndex)
        // 参照中のものは消えない。
        repeat(4) { assertEquals(1, state.refCountOf("k$it")) }
    }

    @Test
    fun unusedCellsOnNewPageAreUsedBeforeEvictingAgain() {
        val state = EmoteAtlasState(pageSizePx = 256, cellSizePx = 128) // 4 cells
        repeat(4) { state.acquire("a$it") }
        // 全部参照中 -> 新しいページ。その後 release して参照 0 を作っても、まず新ページの空きを使う。
        state.acquire("b0")
        state.release("a0")
        state.release("a1")
        val next = state.acquire("b1")
        assertEquals(5, next.cellIndex)
        assertFalse(next.pageAdded)
        assertEquals(0, state.cellOf("a0"))
    }

    @Test
    fun uvRoundTripAndClear() {
        val state = EmoteAtlasState(pageSizePx = 256, cellSizePx = 128)
        val cell = state.acquire("a").cellIndex
        state.setUv(cell, 0.1f, 0.2f, 0.3f, 0.4f)
        val out = FloatArray(8)
        state.copyUv(cell, out, 3)
        assertEquals(0.1f, out[3], 0f)
        assertEquals(0.2f, out[4], 0f)
        assertEquals(0.3f, out[5], 0f)
        assertEquals(0.4f, out[6], 0f)

        state.clear()
        assertEquals(0, state.pageCount)
        assertEquals(-1, state.cellOf("a"))
        assertEquals(0, state.assignedCellCount())
    }
}
