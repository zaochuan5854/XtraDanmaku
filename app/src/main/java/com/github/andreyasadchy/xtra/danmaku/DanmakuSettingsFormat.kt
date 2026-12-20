package com.github.andreyasadchy.xtra.danmaku

import io.github.zaochuan5854.danmaku.DanmakuFrameRateOption
import java.util.Locale

data class DanmakuFrameRateChoice(
    val value: String,
    val label: String,
)

/**
 * 設定画面で使う値の変換 (単位付き fps 表示、フレームレートの選択肢、プリセットの fps 解決)。
 * Android に依存しないので単体テストから直接呼べる。
 */
object DanmakuSettingsFormat {
    /** 例: 120f -> "120", 82.5f -> "82.5", 41.25f -> "41.25"。 */
    fun formatFps(fps: Float): String {
        if (!fps.isFinite()) return fps.toString()
        return String.format(Locale.US, "%.2f", fps).trimEnd('0').trimEnd('.')
    }

    /** DanmakuFrameRates.options の結果を ListPreference 用の (保存値, 表示ラベル) に変換する。 */
    fun buildFrameRateChoices(
        options: List<DanmakuFrameRateOption>,
        fpsLabel: (Float) -> String,
    ): List<DanmakuFrameRateChoice> = options.map {
        DanmakuFrameRateChoice(
            value = it.divisor.toString(),
            label = fpsLabel(it.fps),
        )
    }

    /** divisor に対応する fps。選択肢に無い divisor でも画面のリフレッシュレートから計算する。 */
    fun fpsForDivisor(divisor: Int, options: List<DanmakuFrameRateOption>): Float? {
        if (divisor <= 0 || options.isEmpty()) return null
        options.firstOrNull { it.divisor == divisor }?.let { return it.fps }
        val refreshRate = options.maxOfOrNull { it.fps * it.divisor } ?: return null
        if (!refreshRate.isFinite() || refreshRate <= 0f) return null
        return refreshRate / divisor
    }

    /** 保存済みの divisor 文字列から表示ラベルを作る。変換できない場合は null。 */
    fun frameRateLabelForValue(
        value: String?,
        options: List<DanmakuFrameRateOption>,
        fpsLabel: (Float) -> String,
    ): String? {
        val divisor = value?.toIntOrNull() ?: return null
        val fps = fpsForDivisor(divisor, options) ?: return null
        return fpsLabel(fps)
    }

    /**
     * プリセットが実際に使う fps。元リポジトリ README「Presets」と同じ決め方。
     * カスタムは呼び出し側で保存値から求めるので null。
     */
    fun resolvePresetFps(presetValue: String, options: List<DanmakuFrameRateOption>): Float? {
        if (options.isEmpty()) return null
        return when (presetValue) {
            "performance" -> (options.firstOrNull { it.divisor == 1 } ?: options.maxByOrNull { it.fps })?.fps
            "balance" -> (options.filter { it.fps <= 72f }.maxByOrNull { it.fps } ?: options.minByOrNull { it.fps })?.fps
            "battery" -> (options.filter { it.fps <= 36f }.maxByOrNull { it.fps } ?: options.minByOrNull { it.fps })?.fps
            else -> null
        }
    }
}
