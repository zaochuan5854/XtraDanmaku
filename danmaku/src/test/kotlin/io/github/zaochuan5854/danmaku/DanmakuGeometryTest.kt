package io.github.zaochuan5854.danmaku

import org.junit.Assert.assertEquals
import org.junit.Test

class DanmakuGeometryTest {
    @Test
    fun fullDisplayAreaUsesWholeViewHeight() {
        assertEquals(2712, DanmakuGeometry.visibleHeightPx(2712, 100))
    }

    @Test
    fun halfDisplayAreaUsesHalfViewHeight() {
        assertEquals(1356, DanmakuGeometry.visibleHeightPx(2712, 50))
    }

    @Test
    fun roundsToNearestPixel() {
        assertEquals(895, DanmakuGeometry.visibleHeightPx(2712, 33))
        assertEquals(610, DanmakuGeometry.visibleHeightPx(1220, 50))
    }

    @Test
    fun clampsPercentToSupportedRange() {
        assertEquals(271, DanmakuGeometry.visibleHeightPx(2712, 5))
        assertEquals(2712, DanmakuGeometry.visibleHeightPx(2712, 150))
    }

    @Test
    fun nonPositiveViewHeightReturnsZero() {
        assertEquals(0, DanmakuGeometry.visibleHeightPx(0, 100))
        assertEquals(0, DanmakuGeometry.visibleHeightPx(-100, 100))
    }
}
