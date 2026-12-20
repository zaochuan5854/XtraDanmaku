package io.github.zaochuan5854.danmaku

import kotlin.math.roundToInt

/**
 * 弾幕の描画領域の寸法計算 (Android に依存しない)。
 */
internal object DanmakuGeometry {
    /**
     * SurfaceView の高さ (px) と表示範囲 (%) から、配置計算に使う高さ H (px) を求める。
     *
     * 表示範囲は [DanmakuSettings.DISPLAY_AREA_RANGE] に丸める。
     * 高さが 0 以下のときは 0 を返す。
     */
    fun visibleHeightPx(viewHeightPx: Int, displayAreaPercent: Int): Int {
        if (viewHeightPx <= 0) return 0
        val percent = displayAreaPercent.coerceIn(DanmakuSettings.DISPLAY_AREA_RANGE)
        return (viewHeightPx * percent / 100.0).roundToInt().coerceAtLeast(1)
    }
}
