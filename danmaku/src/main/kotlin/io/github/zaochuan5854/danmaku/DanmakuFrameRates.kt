package io.github.zaochuan5854.danmaku

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display

/**
 * フレームレートの選択肢 1 つ。画面のハードウェアリフレッシュレートを [divisor] で割った [fps]。
 *
 * 【モジュール間の契約】設定画面 (:app) がカスタムプリセットの選択肢を出すのに使う。
 */
data class DanmakuFrameRateOption(
    val divisor: Int,
    val fps: Float,
)

object DanmakuFrameRates {
    /**
     * [context] の画面で選べるフレームレート。fps の降順 (例: 120Hz → 120 / 60 / 30)。
     * 決め方は元リポジトリの README「Frame-rate choices」と同じ。メインスレッドから呼んでよい。
     */
    fun options(context: Context): List<DanmakuFrameRateOption> {
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val display: Display? = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: context.display
        val hardwareHz = display?.hardwareRefreshRateHz() ?: 0f
        val hz = if (hardwareHz > 0f) hardwareHz else FALLBACK_HARDWARE_HZ
        return FrameRateOptions.optionsFor(hz).map { option ->
            DanmakuFrameRateOption(divisor = option.divisor, fps = option.fps)
        }
    }

    private const val FALLBACK_HARDWARE_HZ = 60f
}
