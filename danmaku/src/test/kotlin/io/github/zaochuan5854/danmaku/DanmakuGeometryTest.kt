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

    @Test
    fun textScaleIsVideoHeightOverDisplayShortSide() {
        // XIG05 縦画面: 16:9 の動画は高さ 686px、画面の短辺は 1220px。
        assertEquals(686f / 1220f, DanmakuGeometry.textScale(686, 1220), 1e-6f)
        // 横画面の全画面: 動画の高さ = 画面の短辺 → 設定どおりの大きさ。
        assertEquals(1f, DanmakuGeometry.textScale(1220, 1220), 1e-6f)
    }

    @Test
    fun textScaleIsClampedAndFallsBackToOne() {
        assertEquals(1f, DanmakuGeometry.textScale(2712, 1220), 1e-6f)
        assertEquals(DanmakuGeometry.MIN_TEXT_SCALE, DanmakuGeometry.textScale(100, 1220), 1e-6f)
        assertEquals(1f, DanmakuGeometry.textScale(0, 1220), 1e-6f)
        assertEquals(1f, DanmakuGeometry.textScale(686, 0), 1e-6f)
    }
}
