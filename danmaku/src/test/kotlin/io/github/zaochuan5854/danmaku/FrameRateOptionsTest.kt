package io.github.zaochuan5854.danmaku

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameRateOptionsTest {
    private fun fpss(hz: Float): List<Float> = FrameRateOptions.optionsFor(hz).map { it.fps }
    private fun divisors(hz: Float): List<Int> = FrameRateOptions.optionsFor(hz).map { it.divisor }

    @Test
    fun sixtyHzOptions() {
        assertEquals(listOf(60f, 30f), fpss(60f))
        assertEquals(listOf(1, 2), divisors(60f))
    }

    @Test
    fun ninetyHzOptionsIncludeThirtyFpsAsDivisorThree() {
        assertEquals(listOf(90f, 45f, 30f), fpss(90f))
        assertEquals(listOf(1, 2, 3), divisors(90f))
    }

    @Test
    fun oneHundredTwentyHzOptions() {
        assertEquals(listOf(120f, 60f, 30f), fpss(120f))
        assertEquals(listOf(1, 2, 4), divisors(120f))
    }

    @Test
    fun oneHundredFortyFourHzOptions() {
        assertEquals(listOf(144f, 72f, 36f), fpss(144f))
        assertEquals(listOf(1, 2, 4), divisors(144f))
    }

    @Test
    fun oneHundredSixtyFiveHzOptionsCanBeNonInteger() {
        assertEquals(listOf(165f, 82.5f, 41.25f), fpss(165f))
        assertEquals(listOf(1, 2, 4), divisors(165f))
        assertEquals("165", FrameRateOptions.formatFps(165f))
        assertEquals("82.5", FrameRateOptions.formatFps(82.5f))
        assertEquals("41.25", FrameRateOptions.formatFps(41.25f))
    }

    @Test
    fun noisyRefreshRateIsNormalized() {
        // 119.99 は 120 として扱う。
        assertEquals(listOf(120f, 60f, 30f), fpss(119.99f))
        assertEquals("120", FrameRateOptions.formatFps(119.99f))
        assertEquals("120", FrameRateOptions.formatFps(120.00001f))
    }

    @Test
    fun hardwareRefreshRateUsesMaxSupportedModeWithSameSize() {
        val current = DisplayModeInfo(width = 1220, height = 2712, refreshRateHz = 60f)
        val modes = listOf(
            current,
            DisplayModeInfo(width = 1220, height = 2712, refreshRateHz = 90f),
            DisplayModeInfo(width = 1220, height = 2712, refreshRateHz = 120.00001f),
            DisplayModeInfo(width = 1080, height = 2400, refreshRateHz = 240f),
        )
        assertEquals(120.00001f, FrameRateOptions.maxHardwareRefreshRateHz(current, modes), 0f)
        // サイズの違うモードしかなければ現在のモードにフォールバックする。
        val otherSize = listOf(DisplayModeInfo(width = 1080, height = 2400, refreshRateHz = 240f))
        assertEquals(60f, FrameRateOptions.maxHardwareRefreshRateHz(current, otherSize), 0f)
    }

    @Test
    fun nearestOptionMapsLegacyFpsValuesToDivisor() {
        assertEquals(FrameRateOption(2, 60f), FrameRateOptions.nearestOption(120f, 60f))
        assertEquals(FrameRateOption(4, 30f), FrameRateOptions.nearestOption(120f, 30f))
        assertEquals(FrameRateOption(1, 120f), FrameRateOptions.nearestOption(120f, 120f))
        assertEquals(FrameRateOption(2, 45f), FrameRateOptions.nearestOption(90f, 60f))
        assertEquals(FrameRateOption(2, 72f), FrameRateOptions.nearestOption(144f, 60f))
        assertEquals(FrameRateOption(4, 41.25f), FrameRateOptions.nearestOption(165f, 60f))
    }
}
