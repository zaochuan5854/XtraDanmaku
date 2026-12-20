package io.github.zaochuan5854.danmaku.render.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstanceListTest {
    private fun values(t0: Float): FloatArray =
        FloatArray(InstanceList.STRIDE) { i -> if (i == InstanceList.OFFSET_T0) t0 else i.toFloat() }

    @Test
    fun addAndReadBack() {
        val list = InstanceList(2)
        val a = list.add(values(1f), owner = 10)
        val b = list.add(values(2f), owner = 11)
        assertEquals(0, a)
        assertEquals(1, b)
        assertEquals(2, list.count)
        assertEquals(10, list.ownerAt(0))
        assertEquals(11, list.ownerAt(1))
        val out = FloatArray(InstanceList.STRIDE)
        list.copyInstance(1, out)
        assertEquals(2f, out[InstanceList.OFFSET_T0], 0f)
        assertEquals(5f, out[InstanceList.OFFSET_DY], 0f)
    }

    @Test
    fun removeAtSwapsLastIntoRemovedIndexAndReturnsMovedOwner() {
        val list = InstanceList(4)
        list.add(values(1f), owner = 10)
        list.add(values(2f), owner = 11)
        list.add(values(3f), owner = 12)
        assertEquals(3, list.count)

        val moved = list.removeAt(0)
        assertEquals(12, moved)
        assertEquals(2, list.count)
        assertEquals(12, list.ownerAt(0))
        assertEquals(3f, list.data[InstanceList.OFFSET_T0], 0f)
        assertEquals(11, list.ownerAt(1))
    }

    @Test
    fun removeLastReturnsMinusOne() {
        val list = InstanceList(4)
        list.add(values(1f), owner = 10)
        list.add(values(2f), owner = 11)
        assertEquals(-1, list.removeAt(1))
        assertEquals(1, list.count)
        assertEquals(10, list.ownerAt(0))
    }

    @Test
    fun growsWhenCapacityExceeded() {
        val list = InstanceList(1)
        val owners = (0 until 10).map { list.add(values(it.toFloat()), owner = it) }
        assertEquals((0 until 10).toList(), owners)
        assertEquals(10, list.count)
        assertTrue(list.capacity >= 10)
    }

    @Test
    fun rebaseTimeMovesRelativeStartTimes() {
        val list = InstanceList(4)
        list.add(values(10f), owner = 1)
        list.add(values(12.5f), owner = 2)
        list.rebaseTime(100.0)
        assertEquals(-90f, list.data[InstanceList.OFFSET_T0], 1e-4f)
        assertEquals(-87.5f, list.data[InstanceList.STRIDE + InstanceList.OFFSET_T0], 1e-4f)
        // 他のフィールドは変わらない。
        assertEquals(4f, list.data[InstanceList.OFFSET_DX], 0f)

        list.rebaseTime(0.0)
        assertEquals(-90f, list.data[InstanceList.OFFSET_T0], 1e-4f)
    }

    @Test
    fun clearResetsCountButKeepsCapacity() {
        val list = InstanceList(2)
        list.add(values(1f), owner = 1)
        val cap = list.capacity
        list.clear()
        assertEquals(0, list.count)
        assertEquals(cap, list.capacity)
    }
}
