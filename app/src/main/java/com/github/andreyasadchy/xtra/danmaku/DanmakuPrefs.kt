package com.github.andreyasadchy.xtra.danmaku

import android.content.SharedPreferences
import io.github.zaochuan5854.danmaku.DanmakuCustomPower
import io.github.zaochuan5854.danmaku.DanmakuPowerPreset
import io.github.zaochuan5854.danmaku.DanmakuSettings

/**
 * 弾幕の設定の SharedPreferences (デフォルトの prefs()) のキーと読み出し。
 *
 * 【契約】設定画面 (danmaku_preferences.xml) とプレーヤー (DanmakuController) の両方がこれを使う。
 * キー・型・既定値を変えるときはオーケストレーターが行う。XML の defaultValue もここの既定値と揃えること。
 */
object DanmakuPrefs {
    /** Boolean。プレーヤーで弾幕を流すか (プレーヤーの切り替えボタンが書く)。 */
    const val ENABLED = "danmaku_enabled"
    const val DEFAULT_ENABLED = false

    /** Boolean。プレーヤーに切り替えボタンを出すか。 */
    const val BUTTON = "danmaku_button"
    const val DEFAULT_BUTTON = true

    /** Boolean。PiP 中は流さない。 */
    const val HIDE_IN_PIP = "danmaku_hide_in_pip"
    const val DEFAULT_HIDE_IN_PIP = true

    /** Int (SeekBarPreference)。流れる時間 (秒)。2〜10。 */
    const val DURATION = "danmaku_duration"
    const val DEFAULT_DURATION = 4

    /** Int (SeekBarPreference)。文字サイズ (sp)。12〜64。 */
    const val TEXT_SIZE = "danmaku_text_size"
    const val DEFAULT_TEXT_SIZE = 28

    /** Int (SeekBarPreference)。表示範囲 (%)。10〜100。 */
    const val DISPLAY_AREA = "danmaku_display_area"
    const val DEFAULT_DISPLAY_AREA = 100

    /** Int (SeekBarPreference)。不透明度 (%)。10〜100。 */
    const val OPACITY = "danmaku_opacity"
    const val DEFAULT_OPACITY = 100

    /** String。文字の色 "#RRGGBB"。 */
    const val TEXT_COLOR = "danmaku_text_color"
    const val DEFAULT_TEXT_COLOR = "#FFFFFF"

    /** String。縁取りの色 "#RRGGBB"。 */
    const val OUTLINE_COLOR = "danmaku_outline_color"
    const val DEFAULT_OUTLINE_COLOR = "#000000"

    /** String (ListPreference)。電力プリセット。値は [PRESET_VALUES]。 */
    const val PRESET = "danmaku_preset"
    const val DEFAULT_PRESET = "balance"
    val PRESET_VALUES = listOf("performance", "balance", "battery", "custom")

    /** String (ListPreference)。カスタムのフレームレートの divisor ("1", "2", ...)。 */
    const val CUSTOM_FPS_DIVISOR = "danmaku_custom_fps_divisor"
    const val DEFAULT_CUSTOM_FPS_DIVISOR = "2"

    /** Int (SeekBarPreference)。カスタムの最大同時表示数。10〜300。 */
    const val CUSTOM_MAX_COMMENTS = "danmaku_custom_max_comments"
    const val DEFAULT_CUSTOM_MAX_COMMENTS = 50

    /** Boolean。カスタムのエモート表示。 */
    const val CUSTOM_EMOTES = "danmaku_custom_emotes"
    const val DEFAULT_CUSTOM_EMOTES = true

    /** Boolean。カスタムの ADPF。 */
    const val CUSTOM_ADPF = "danmaku_custom_adpf"
    const val DEFAULT_CUSTOM_ADPF = true

    /** Boolean。カスタムの低解像度描画。 */
    const val CUSTOM_LOW_RESOLUTION = "danmaku_custom_low_resolution"
    const val DEFAULT_CUSTOM_LOW_RESOLUTION = false

    /** [DanmakuSettings] に関係するキー。変更を監視するときに使う。 */
    val SETTINGS_KEYS = setOf(
        DURATION, TEXT_SIZE, DISPLAY_AREA, OPACITY, TEXT_COLOR, OUTLINE_COLOR, PRESET,
        CUSTOM_FPS_DIVISOR, CUSTOM_MAX_COMMENTS, CUSTOM_EMOTES, CUSTOM_ADPF, CUSTOM_LOW_RESOLUTION,
    )

    fun read(prefs: SharedPreferences): DanmakuSettings = DanmakuSettings(
        durationSec = prefs.getInt(DURATION, DEFAULT_DURATION).toFloat(),
        textSizeSp = prefs.getInt(TEXT_SIZE, DEFAULT_TEXT_SIZE).toFloat(),
        displayAreaPercent = prefs.getInt(DISPLAY_AREA, DEFAULT_DISPLAY_AREA),
        textColor = parseColor(prefs.getString(TEXT_COLOR, null)) ?: 0xFFFFFF,
        outlineColor = parseColor(prefs.getString(OUTLINE_COLOR, null)) ?: 0x000000,
        opacityPercent = prefs.getInt(OPACITY, DEFAULT_OPACITY),
        preset = when (prefs.getString(PRESET, DEFAULT_PRESET)) {
            "performance" -> DanmakuPowerPreset.PERFORMANCE
            "battery" -> DanmakuPowerPreset.BATTERY
            "custom" -> DanmakuPowerPreset.CUSTOM
            else -> DanmakuPowerPreset.BALANCE
        },
        custom = DanmakuCustomPower(
            frameRateDivisor = prefs.getString(CUSTOM_FPS_DIVISOR, DEFAULT_CUSTOM_FPS_DIVISOR)?.toIntOrNull() ?: 2,
            maxComments = prefs.getInt(CUSTOM_MAX_COMMENTS, DEFAULT_CUSTOM_MAX_COMMENTS),
            showEmotes = prefs.getBoolean(CUSTOM_EMOTES, DEFAULT_CUSTOM_EMOTES),
            adpfEnabled = prefs.getBoolean(CUSTOM_ADPF, DEFAULT_CUSTOM_ADPF),
            lowResolution = prefs.getBoolean(CUSTOM_LOW_RESOLUTION, DEFAULT_CUSTOM_LOW_RESOLUTION),
        ),
    ).coerced()

    /** "#RRGGBB" / "RRGGBB" を 0xRRGGBB に。不正なら null。 */
    fun parseColor(value: String?): Int? {
        val hex = value?.trim()?.removePrefix("#") ?: return null
        if (hex.length != 6) return null
        return hex.toIntOrNull(16)
    }

    fun formatColor(rgb: Int): String = String.format("#%06X", rgb and 0xFFFFFF)
}
