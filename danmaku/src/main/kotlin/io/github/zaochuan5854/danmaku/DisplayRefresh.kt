package io.github.zaochuan5854.danmaku

import android.view.Display

/**
 * 画面のハードウェアリフレッシュレート (Hz)。現在のモードではなく、同じ物理サイズの
 * サポートモードのうち最大のものを使う。アプリが 60fps を要求すると表示モードが 60Hz に
 * 落ちることがあるため、現在のモードのレートは使わない。
 */
internal fun Display.hardwareRefreshRateHz(): Float {
    val current = mode ?: return refreshRate
    val currentInfo = DisplayModeInfo(
        width = current.physicalWidth,
        height = current.physicalHeight,
        refreshRateHz = current.refreshRate,
    )
    val modes = supportedModes.map { mode ->
        DisplayModeInfo(
            width = mode.physicalWidth,
            height = mode.physicalHeight,
            refreshRateHz = mode.refreshRate,
        )
    }
    return FrameRateOptions.maxHardwareRefreshRateHz(currentInfo, modes)
}
