package io.github.zaochuan5854.danmaku.render

import android.graphics.Bitmap
import io.github.zaochuan5854.danmaku.DanmakuMessage

/**
 * コメントの見た目。
 *
 * @property textSizePx 文字サイズ (px)。
 * @property textColorArgb 文字の色 (ARGB、アルファ 0xFF)。
 * @property outlineColorArgb 縁取りの色 (ARGB、アルファ 0xFF)。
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
 * @property textBitmap 文字と縁取り。サイズは [width] × [height]。エモートの場所は透明 (プレースホルダー)。
 *   文字がない (エモートだけのコメント) なら null。所有権は受け取った側に移る。
 * @property emotes コメント内のエモート。[CommentStyle.showEmotes] が false なら空。
 */
class RasterizedComment(
    val width: Int,
    val height: Int,
    val textBitmap: Bitmap?,
    val emotes: List<EmotePlacement>,
)

/**
 * コメント 1 件をビットマップ化する。docs/DESIGN.md 7 章「コメントのビットマップ化」。
 *
 * - 1 行。縁取りを描いてから塗りを描く。
 * - エモートは [RasterizedComment.textBitmap] に描き込まず、透明な場所を空けて [RasterizedComment.emotes] で返す。
 *   エモート画像を取得できなかったときは、エモート名を文字として textBitmap に描く。
 * - ワーカースレッドから呼ぶ。エモート画像の取得を待つことがあるため suspend。
 */
interface CommentRasterizer {
    /** 本文が空白だけなどで描くものがなければ null。 */
    suspend fun rasterize(message: DanmakuMessage, style: CommentStyle): RasterizedComment?
}
