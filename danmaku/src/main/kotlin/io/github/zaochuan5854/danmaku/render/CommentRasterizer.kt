package io.github.zaochuan5854.danmaku.render

import android.graphics.Bitmap
import io.github.zaochuan5854.danmaku.DanmakuMessage

/**
 * コメントの見た目。
 *
 * @property textSizePx 文字サイズ (px)。
 * @property textColorArgb 文字の色 (ARGB、アルファ 0xFF)。描画側 ([CommentRenderer.setTextColors]) が使う。
 * @property outlineColorArgb 縁取りの色 (ARGB、アルファ 0xFF)。描画側 ([CommentRenderer.setTextColors]) が使う。
 * @property showEmotes false ならエモートを画像にせず、エモート名の文字として描く。
 */
data class CommentStyle(
    val textSizePx: Float,
    val textColorArgb: Int,
    val outlineColorArgb: Int,
    val showEmotes: Boolean,
)

/**
 * コメント内に置くエモート 1 個。座標と大きさはコメントの左上を原点とする px。
 *
 * @property key エモート画像のキャッシュキー ([io.github.zaochuan5854.danmaku.DanmakuEmote.key] と解像度)。
 *   同じキーなら [image] は同じ画像。GL 版は GPU 側のエモートアトラスをこのキーで引く。
 * @property image 原寸のエモート画像 (ARGB_8888、HARDWARE ではない)。エモートキャッシュと共有しているので、
 *   受け取った側は **recycle も変更もしてはいけない**。
 * @property x コメント左端からの x。
 * @property y コメント上端からの y。
 * @property width 描く幅 (原寸から拡大縮小してよい)。
 * @property height 描く高さ。
 */
class EmotePlacement(
    val key: String,
    val image: Bitmap,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

/**
 * ビットマップ化したコメント 1 件。
 *
 * @property width コメントの幅 (px)。配置計算の w。
 * @property height コメントの高さ (px)。配置計算の h。
 * @property textCoverage 文字と縁取りの被覆率 (RG8)。サイズは [width] × [height]。エモートの場所は 0
 *   (プレースホルダー)。文字がない (エモートだけのコメント) なら null。所有権は受け取った側に移り、
 *   不要になったら [TextCoverage.release] を呼ぶ。
 * @property emotes コメント内のエモート。[CommentStyle.showEmotes] が false なら空。
 */
class RasterizedComment(
    val width: Int,
    val height: Int,
    val textCoverage: TextCoverage?,
    val emotes: List<EmotePlacement>,
)

/**
 * コメント内のエモート画像。キーは [EmoteUrls.selectTarget] で選んだ `EmoteTarget.cacheKey`。
 * 画像はエモートキャッシュと共有しているので、受け取った側は recycle も変更もしてはいけない。
 */
class EmoteImages(val bitmaps: Map<String, Bitmap>) {
    companion object {
        val EMPTY = EmoteImages(emptyMap())
    }
}

/**
 * コメント 1 件をビットマップ化する。2 段階に分かれている。
 *
 * 1. [loadEmotes]: コメント内のエモート画像を揃える。取得を待つことがあるので suspend。
 *    **複数のコメントについて並行に呼んでよい** (スレッド安全)。
 * 2. [rasterize]: 揃えた画像を使って描く。suspend しない。**同時に複数回呼ばない**
 *    (Paint などを使い回すため、ラスタライズ用の 1 本のワーカーから順に呼ぶ)。
 *
 * 描き方:
 * - 1 行。縁取りと塗りを別々の被覆率プレーン (RG8 の G / R) に描く。
 * - エモートは文字に描き込まず、透明な場所を空けて [RasterizedComment.emotes] で返す。
 *   [EmoteImages] に画像がないエモートは、エモート名を文字として描く。
 */
interface CommentRasterizer {
    /**
     * [message] のエモート画像を揃える。[CommentStyle.showEmotes] が false なら [EmoteImages.EMPTY]。
     * 揃わなかったエモートは結果に含めない (rasterize が名前を文字で描く)。
     */
    suspend fun loadEmotes(message: DanmakuMessage, style: CommentStyle): EmoteImages

    /**
     * メモリキャッシュだけを見て [message] のエモート画像を集める (取得もディスク読みもしない)。
     * 必要なエモートが 1 つでもメモリに無ければ null。
     * エモートが無い・[CommentStyle.showEmotes] が false など、待つものが無ければ [EmoteImages.EMPTY]。
     * 任意のスレッドから呼んでよい。
     */
    fun peekEmotes(message: DanmakuMessage, style: CommentStyle): EmoteImages?

    /**
     * メモリキャッシュにあるエモートだけを集める (無いものは含めない)。
     * [peekEmotes] が null のとき、待たずに描く (エモート名を文字で描く) のに使う。
     * 任意のスレッドから呼んでよい。
     */
    fun peekAvailableEmotes(message: DanmakuMessage, style: CommentStyle): EmoteImages

    /** 本文が空白だけなどで描くものがなければ null。 */
    fun rasterize(message: DanmakuMessage, style: CommentStyle, emotes: EmoteImages): RasterizedComment?
}
