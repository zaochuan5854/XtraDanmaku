package io.github.zaochuan5854.danmaku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuSettingsResolverTest {
    private fun resolve(preset: DanmakuPowerPreset, hz: Float): EffectiveDanmakuSettings =
        DanmakuSettingsResolver.resolve(DanmakuSettings(preset = preset), hz)

    @Test
    fun presetResolutionTable() {
        data class Row(
            val hz: Float,
            val performanceFps: Float,
            val performanceDivisor: Int,
            val balanceFps: Float,
            val balanceDivisor: Int,
            val batteryFps: Float,
            val batteryDivisor: Int,
        )

        val rows = listOf(
            Row(60f, 60f, 1, 60f, 1, 30f, 2),
            Row(90f, 90f, 1, 45f, 2, 30f, 3),
            Row(120f, 120f, 1, 60f, 2, 30f, 4),
            Row(144f, 144f, 1, 72f, 2, 36f, 4),
        )
        for (row in rows) {
            val performance = resolve(DanmakuPowerPreset.PERFORMANCE, row.hz)
            assertEquals(row.performanceFps, performance.fps, 0f)
            assertEquals(row.performanceDivisor, performance.frameRateDivisor)
            assertEquals(100, performance.maxComments)
            assertTrue(performance.showEmotes)
            assertTrue(performance.adpfEnabled)
            assertFalse(performance.preferPowerEfficiency)
            assertFalse(performance.lowResolution)

            val balance = resolve(DanmakuPowerPreset.BALANCE, row.hz)
            assertEquals(row.balanceFps, balance.fps, 0f)
            assertEquals(row.balanceDivisor, balance.frameRateDivisor)
            assertEquals(50, balance.maxComments)
            assertTrue(balance.showEmotes)
            assertTrue(balance.adpfEnabled)
            assertTrue(balance.preferPowerEfficiency)
            assertFalse(balance.lowResolution)

            val battery = resolve(DanmakuPowerPreset.BATTERY, row.hz)
            assertEquals(row.batteryFps, battery.fps, 0f)
            assertEquals(row.batteryDivisor, battery.frameRateDivisor)
            assertEquals(30, battery.maxComments)
            assertTrue(battery.showEmotes)
            assertTrue(battery.adpfEnabled)
            assertTrue(battery.preferPowerEfficiency)
            assertFalse(battery.lowResolution)
        }
    }

    @Test
    fun batteryFallsBackToSmallestOptionWhenNoneAtMostThirtySix() {
        val battery = resolve(DanmakuPowerPreset.BATTERY, 165f)
        assertEquals(41.25f, battery.fps, 0f)
        assertEquals(4, battery.frameRateDivisor)
    }

    @Test
    fun customDivisorValidOnCurrentDisplayIsUsedAsIs() {
        val settings = DanmakuSettings(
            preset = DanmakuPowerPreset.CUSTOM,
            custom = DanmakuCustomPower(frameRateDivisor = 2, maxComments = 77),
        )
        val effective = DanmakuSettingsResolver.resolve(settings, 120f)
        assertEquals(2, effective.frameRateDivisor)
        assertEquals(60f, effective.fps, 0f)
        assertEquals(77, effective.maxComments)
    }

    @Test
    fun customDivisorInvalidOnCurrentDisplayFallsBackToNearestFps() {
        // 120Hz で d=3 は無効。120/3=40fps に一番近い選択肢は 30fps (d=4)。
        val on120 = DanmakuSettings(
            preset = DanmakuPowerPreset.CUSTOM,
            custom = DanmakuCustomPower(frameRateDivisor = 3),
        )
        val resolved120 = DanmakuSettingsResolver.resolve(on120, 120f)
        assertEquals(4, resolved120.frameRateDivisor)
        assertEquals(30f, resolved120.fps, 0f)

        // 144Hz で d=3 は無効。144/3=48fps に一番近い選択肢は 36fps (d=4)。
        val resolved144 = DanmakuSettingsResolver.resolve(on120, 144f)
        assertEquals(4, resolved144.frameRateDivisor)
        assertEquals(36f, resolved144.fps, 0f)

        // 90Hz で d=4 は無効。90/4=22.5fps に一番近い選択肢は 30fps (d=3)。
        val on90 = DanmakuSettings(
            preset = DanmakuPowerPreset.CUSTOM,
            custom = DanmakuCustomPower(frameRateDivisor = 4),
        )
        val resolved90 = DanmakuSettingsResolver.resolve(on90, 90f)
        assertEquals(3, resolved90.frameRateDivisor)
        assertEquals(30f, resolved90.fps, 0f)
    }

    @Test
    fun customResolvesAdpfLowResAndPreferEfficiency() {
        val settings = DanmakuSettings(
            preset = DanmakuPowerPreset.CUSTOM,
            custom = DanmakuCustomPower(
                frameRateDivisor = 2,
                maxComments = 120,
                showEmotes = false,
                adpfEnabled = false,
                lowResolution = true,
            ),
        )
        val effective = DanmakuSettingsResolver.resolve(settings, 120f)
        assertEquals(2, effective.frameRateDivisor)
        assertEquals(60f, effective.fps, 0f)
        assertEquals(120, effective.maxComments)
        assertFalse(effective.showEmotes)
        assertFalse(effective.adpfEnabled)
        assertTrue(effective.preferPowerEfficiency)
        assertTrue(effective.lowResolution)
    }

    @Test
    fun missingHardwareRateFallsBackToSixtyHz() {
        val balance = DanmakuSettingsResolver.resolve(
            DanmakuSettings(preset = DanmakuPowerPreset.BALANCE),
            0f,
        )
        assertEquals(60f, balance.fps, 0f)
        assertEquals(1, balance.frameRateDivisor)
    }

    @Test
    fun layerAlphaIsOpacityPercentWithoutObscuringCap() {
        assertEquals(1f, DanmakuSettingsResolver.layerAlpha(100), 0f)
        assertEquals(0.5f, DanmakuSettingsResolver.layerAlpha(50), 0f)
        assertEquals(0.1f, DanmakuSettingsResolver.layerAlpha(10), 0f)
        assertEquals(0.1f, DanmakuSettingsResolver.layerAlpha(0), 0f)
        assertEquals(1f, DanmakuSettingsResolver.layerAlpha(150), 0f)
    }
}
