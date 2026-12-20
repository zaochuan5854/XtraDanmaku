package com.github.andreyasadchy.xtra.danmaku

import io.github.zaochuan5854.danmaku.DanmakuFrameRateOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DanmakuSettingsFormatTest {

    private val options120 = listOf(
        DanmakuFrameRateOption(1, 120f),
        DanmakuFrameRateOption(2, 60f),
        DanmakuFrameRateOption(4, 30f),
    )

    @Test
    fun formatFps_trimsUnnecessaryDecimals() {
        assertEquals("120", DanmakuSettingsFormat.formatFps(120f))
        assertEquals("60", DanmakuSettingsFormat.formatFps(60f))
        assertEquals("82.5", DanmakuSettingsFormat.formatFps(82.5f))
        assertEquals("41.25", DanmakuSettingsFormat.formatFps(41.25f))
        assertEquals("0", DanmakuSettingsFormat.formatFps(0f))
    }

    @Test
    fun buildFrameRateChoices_usesDivisorAsValueAndFpsAsLabel() {
        val choices = DanmakuSettingsFormat.buildFrameRateChoices(options120) { fps ->
            "${DanmakuSettingsFormat.formatFps(fps)} fps"
        }
        assertEquals(listOf("1", "2", "4"), choices.map { it.value })
        assertEquals(listOf("120 fps", "60 fps", "30 fps"), choices.map { it.label })
    }

    @Test
    fun buildFrameRateChoices_handlesFractionalFps() {
        val options = listOf(
            DanmakuFrameRateOption(1, 165f),
            DanmakuFrameRateOption(2, 82.5f),
            DanmakuFrameRateOption(4, 41.25f),
        )
        val choices = DanmakuSettingsFormat.buildFrameRateChoices(options) { fps ->
            "${DanmakuSettingsFormat.formatFps(fps)} fps"
        }
        assertEquals(listOf("165 fps", "82.5 fps", "41.25 fps"), choices.map { it.label })
    }

    @Test
    fun fpsForDivisor_returnsOptionFpsOrCalculatesFromRefreshRate() {
        assertEquals(60f, DanmakuSettingsFormat.fpsForDivisor(2, options120))
        assertEquals(40f, DanmakuSettingsFormat.fpsForDivisor(3, options120))
        assertEquals(15f, DanmakuSettingsFormat.fpsForDivisor(4, listOf(
            DanmakuFrameRateOption(1, 60f),
            DanmakuFrameRateOption(2, 30f),
        )))
        assertNull(DanmakuSettingsFormat.fpsForDivisor(0, options120))
        assertNull(DanmakuSettingsFormat.fpsForDivisor(-2, options120))
        assertNull(DanmakuSettingsFormat.fpsForDivisor(1, emptyList()))
    }

    @Test
    fun frameRateLabelForValue_fallsBackWhenDivisorIsNotInOptions() {
        val label: (Float) -> String = { "${DanmakuSettingsFormat.formatFps(it)} fps" }
        assertEquals("60 fps", DanmakuSettingsFormat.frameRateLabelForValue("2", options120, label))
        assertEquals("40 fps", DanmakuSettingsFormat.frameRateLabelForValue("3", options120, label))
        assertNull(DanmakuSettingsFormat.frameRateLabelForValue("abc", options120, label))
        assertNull(DanmakuSettingsFormat.frameRateLabelForValue(null, options120, label))
    }

    @Test
    fun resolvePresetFps_matchesReadmeRules() {
        assertEquals(120f, DanmakuSettingsFormat.resolvePresetFps("performance", options120))
        assertEquals(60f, DanmakuSettingsFormat.resolvePresetFps("balance", options120))
        assertEquals(30f, DanmakuSettingsFormat.resolvePresetFps("battery", options120))
        assertNull(DanmakuSettingsFormat.resolvePresetFps("custom", options120))
        assertNull(DanmakuSettingsFormat.resolvePresetFps("performance", emptyList()))
    }

    @Test
    fun resolvePresetFps_usesLargestOptionBelowThreshold() {
        val options90 = listOf(
            DanmakuFrameRateOption(1, 90f),
            DanmakuFrameRateOption(2, 45f),
            DanmakuFrameRateOption(3, 30f),
        )
        assertEquals(45f, DanmakuSettingsFormat.resolvePresetFps("balance", options90))
        assertEquals(30f, DanmakuSettingsFormat.resolvePresetFps("battery", options90))

        val options144 = listOf(
            DanmakuFrameRateOption(1, 144f),
            DanmakuFrameRateOption(2, 72f),
            DanmakuFrameRateOption(4, 36f),
        )
        assertEquals(72f, DanmakuSettingsFormat.resolvePresetFps("balance", options144))
        assertEquals(36f, DanmakuSettingsFormat.resolvePresetFps("battery", options144))

        val slowOptions = listOf(
            DanmakuFrameRateOption(1, 50f),
            DanmakuFrameRateOption(2, 25f),
        )
        assertEquals(25f, DanmakuSettingsFormat.resolvePresetFps("battery", slowOptions))
    }

    @Test
    fun colorParsingAndFormatting() {
        assertEquals(0xFFFFFF, DanmakuPrefs.parseColor("#FFFFFF"))
        assertEquals(0xFF8800, DanmakuPrefs.parseColor("ff8800"))
        assertEquals(0x00FF00, DanmakuPrefs.parseColor(" #00ff00 "))
        assertNull(DanmakuPrefs.parseColor("12345"))
        assertNull(DanmakuPrefs.parseColor("GGGGGG"))
        assertNull(DanmakuPrefs.parseColor("1234567"))
        assertNull(DanmakuPrefs.parseColor(null))
        assertEquals("#FF8800", DanmakuPrefs.formatColor(0xFF8800))
        assertEquals("#112233", DanmakuPrefs.formatColor(0x112233))
        assertEquals("#FFFFFF", DanmakuPrefs.formatColor(-1))
    }
}
