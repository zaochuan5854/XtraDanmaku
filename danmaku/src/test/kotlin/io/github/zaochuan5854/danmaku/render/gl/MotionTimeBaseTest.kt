package io.github.zaochuan5854.danmaku.render.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTimeBaseTest {
    @Test
    fun initializesOnFirstUse() {
        val clock = MotionTimeBase(maxSpanSec = 600.0)
        assertFalse(clock.isInitialized)
        assertEquals(100.0, clock.nextBaseIfNeeded(100.0)!!, 0.0)
        clock.setBase(100.0)
        assertTrue(clock.isInitialized)
        assertEquals(1.5f, clock.relative(101.5), 1e-6f)
    }

    @Test
    fun doesNotMoveBaseBeforeSpanExpires() {
        val clock = MotionTimeBase(maxSpanSec = 600.0)
        clock.setBase(1000.0)
        assertNull(clock.nextBaseIfNeeded(1000.0))
        assertNull(clock.nextBaseIfNeeded(1599.999))
    }

    @Test
    fun movesBaseAtSpanBoundaryAndAfter() {
        val clock = MotionTimeBase(maxSpanSec = 600.0)
        clock.setBase(1000.0)
        assertNotNull(clock.nextBaseIfNeeded(1600.0))
        val newBase = clock.nextBaseIfNeeded(1600.0)!!
        clock.setBase(newBase)
        assertEquals(0f, clock.relative(1600.0), 0f)
    }

    @Test
    fun movesBaseOnLargeBackwardJump() {
        val clock = MotionTimeBase(maxSpanSec = 600.0)
        clock.setBase(1000.0)
        assertNull(clock.nextBaseIfNeeded(999.5))
        assertNotNull(clock.nextBaseIfNeeded(399.0))
    }

    @Test
    fun resetClearsBase() {
        val clock = MotionTimeBase()
        clock.setBase(50.0)
        clock.reset()
        assertFalse(clock.isInitialized)
    }
}
