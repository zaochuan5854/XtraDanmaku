package io.github.zaochuan5854.danmaku.render

/** 低解像度描画のときの描画バッファの縦横の倍率。 */
internal const val LOW_RESOLUTION_SCALE: Float = 0.75f

/**
 * `CommentRenderer` の公開インターフェースを変えずに、エンジンが GL 版だけの機能を制御するためのもの。
 * エンジンスレッドから呼ばれる。
 */
internal interface PresentationTimeRenderer {
    /** `EGL_ANDROID_presentation_time` で表示時刻を指定できるか。EGL 初期化後に確定する。 */
    val supportsPresentationTime: Boolean

    /** [presentationTimeNanos] に表示してほしい時刻として、その時刻のコメント位置で 1 フレーム描く。 */
    fun drawFrameAt(presentationTimeNanos: Long)
}

/** 描画バッファの解像度を切り替えられるレンダラ (GL 版のみ)。エンジンスレッドから呼ばれる。 */
internal interface LowResolutionRenderer {
    /** 低解像度描画 (0.75 倍のバッファ) を有効にするか。 */
    fun setLowResolution(enabled: Boolean)
}

/**
 * 描画レイヤー (SurfaceView の SurfaceControl) の表示・不透明度・表示範囲を操作する。
 * コメントが 0 件の間はレイヤーを隠し、合成の負荷をなくすために使う。
 * エンジンスレッドから呼ばれる。
 */
internal interface LayerControlRenderer {
    /** レイヤーを表示するか。false の間は SurfaceFlinger の合成対象から外れる。 */
    fun setLayerVisible(visible: Boolean)

    /** レイヤー全体の alpha (0..1)。描画コストなしで不透明度を適用する。 */
    fun setLayerAlpha(alpha: Float)

    /** 描画・表示を抑える高さ (SurfaceView の座標系の px)。0 以下なら制限なし。 */
    fun setVisibleHeightPx(heightPx: Int)
}
