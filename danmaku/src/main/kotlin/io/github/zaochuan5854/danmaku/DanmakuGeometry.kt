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

    /** [textScale] の下限。ミニプレーヤーなど極端に小さい表示でも読める大きさを保つ。 */
    const val MIN_TEXT_SCALE = 0.3f

    /**
     * 文字サイズの倍率。設定の文字サイズは「全画面 (動画の高さ = 画面の短辺) のときの大きさ」なので、
     * 描画領域の高さ [viewHeightPx] と画面の短辺 [referenceHeightPx] の比で縮める。
     * これで縦画面の小さな動画でも、全画面のときとほぼ同じ行数が入る。
     * 全画面より大きくはしない ([MIN_TEXT_SCALE]〜1)。どちらかが 0 以下なら 1。
     */
    fun textScale(viewHeightPx: Int, referenceHeightPx: Int): Float {
        if (viewHeightPx <= 0 || referenceHeightPx <= 0) return 1f
        return (viewHeightPx.toFloat() / referenceHeightPx).coerceIn(MIN_TEXT_SCALE, 1f)
    }
}
