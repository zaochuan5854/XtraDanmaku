package io.github.zaochuan5854.danmaku.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import io.github.zaochuan5854.danmaku.DanmakuEmote
import io.github.zaochuan5854.danmaku.DanmakuMessage
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient

/**
 * [CommentRasterizer] の標準実装。docs/DESIGN.md 7 章「コメントのビットマップ化」。
 *
 * - 1 行。文字は太字、縁取り ([Paint.Style.STROKE]、太さは文字サイズの 1/8、[Paint.Join.ROUND]) を
 *   描いてから塗りを重ねる。
 * - エモートは文字の高さ (文字サイズの 1.2 倍) に合わせて縦横比を保って行の中央に置く。文字と縁取りの
 *   被覆率には描き込まず、透明な場所を空けて [EmotePlacement] として返す。縁取りはしない。
 * - エモート画像は [httpClient] で取得し、メモリと `context.cacheDir/danmaku_emotes/` にキャッシュする。
 *   描く高さ以上で最小の解像度の URL を選ぶ。取得は最大 300ms 待ち、間に合わなければエモート名を
 *   文字として描く (取得は裏で続ける)。[CommentStyle.showEmotes] が false なら取得しない。
 * - 幅の上限は [MAX_BITMAP_WIDTH] px。超える場合は末尾を切り詰めて「…」を付ける。
 * - 文字は色を持たず、塗りの被覆率 (R) と縁取りの被覆率 (G) を [TextCoverage] (RG8) で返す。
 *   文字がなければ (エモートだけのコメントなど) `textCoverage` は null。
 * - 本文が空白だけなら null。
 *
 * スレッド:
 * - [loadEmotes] はスレッド安全で、複数のコメントについて並行に呼んでよい。
 * - [rasterize] は **同時に複数回呼ばれない前提** (ラスタライズ用の 1 本のワーカースレッドから順に呼ぶ)。
 *   [Paint]、[Canvas]、レイアウト用のバッファを使い回すため、複数スレッドから同時に呼んではならない。
 *
 * @param context `context.cacheDir/danmaku_emotes/` をディスクキャッシュに使う。
 * @param httpClient アプリ全体で共有する OkHttp クライアント。自分では作らない。
 */
class DefaultCommentRasterizer(
    context: Context,
    httpClient: OkHttpClient,
) : CommentRasterizer {
    private val emoteStore = EmoteImageStore(
        diskCacheDir = File(context.cacheDir, EMOTE_CACHE_DIR_NAME),
        httpClient = httpClient,
    )

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        style = Paint.Style.FILL
        color = OPAQUE_BLACK
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = OPAQUE_BLACK
    }
    private val fontMetrics = Paint.FontMetrics()
    private val canvas = Canvas()

    // 塗り・縁取りの被覆率を描く使い回しの ALPHA_8 ビットマップ。
    private var fillScratch: Bitmap? = null
    private var strokeScratch: Bitmap? = null
    // ビットマップから画素を取り出す・RG8 に詰めるための使い回しの配列 (ヒープ)。
    private var fillPixels = ByteArray(0)
    private var strokePixels = ByteArray(0)
    private var interleaved = ByteArray(0)

    private val items = ArrayList<LayoutItem>()
    private var itemCount = 0

    override suspend fun loadEmotes(message: DanmakuMessage, style: CommentStyle): EmoteImages {
        val textSize = style.textSizePx
        if (!style.showEmotes || message.emotes.isEmpty() || message.text.isBlank() ||
            !textSize.isFinite() || textSize <= 0f
        ) {
            return EmoteImages.EMPTY
        }
        val bitmaps = loadEmoteBitmaps(splitComment(message), textSize * EMOTE_HEIGHT_RATIO)
        return if (bitmaps.isEmpty()) EmoteImages.EMPTY else EmoteImages(bitmaps)
    }

    override fun peekEmotes(message: DanmakuMessage, style: CommentStyle): EmoteImages? =
        peekEmoteImages(message, style, requireAll = true)

    override fun peekAvailableEmotes(message: DanmakuMessage, style: CommentStyle): EmoteImages =
        peekEmoteImages(message, style, requireAll = false) ?: EmoteImages.EMPTY

    /** メモリキャッシュだけを見てエモート画像を集める。待たずに描けるかの判定にも使う。 */
    private fun peekEmoteImages(
        message: DanmakuMessage,
        style: CommentStyle,
        requireAll: Boolean,
    ): EmoteImages? {
        val textSize = style.textSizePx
        if (!style.showEmotes || message.emotes.isEmpty() || message.text.isBlank() ||
            !textSize.isFinite() || textSize <= 0f
        ) {
            return EmoteImages.EMPTY
        }
        val lookups = emoteLookups(splitComment(message), textSize * EMOTE_HEIGHT_RATIO)
        if (lookups.isEmpty()) return EmoteImages.EMPTY
        val bitmaps = HashMap<String, Bitmap>(lookups.size * 2)
        for (lookup in lookups) {
            val selected = lookup.target
            val cached = EmoteUrls.selectCachedTarget(lookup.emote, selected) { candidate ->
                emoteStore.peekBitmap(candidate) != null
            }
            val bitmap = cached?.let { emoteStore.peekBitmap(it) }
            if (bitmap == null) {
                if (requireAll) return null
            } else {
                // 大きい解像度で代用した場合も、rasterize が選んだ解像度のキーで引けるようにする。
                bitmaps[selected.cacheKey] = bitmap
            }
        }
        return if (bitmaps.isEmpty()) EmoteImages.EMPTY else EmoteImages(bitmaps)
    }

    /** ディスクキャッシュを [maxBytes] 以下に縮める (セッション開始時に裏で呼ぶ)。 */
    internal fun trimDiskCache(maxBytes: Long = EmoteFetcher.DISK_CACHE_MAX_BYTES): Long =
        emoteStore.trimDiskCache(maxBytes)

    /** このラスタライザーのエモートキャッシュを共有する先読みを作る。 */
    internal fun createPrefetcher(
        scope: CoroutineScope,
        isNetworkUnmetered: () -> Boolean,
    ): EmotePrefetcher = emoteStore.createPrefetcher(scope, isNetworkUnmetered)

    private class EmoteLookup(val emote: DanmakuEmote, val target: EmoteTarget)

    private fun emoteLookups(
        segments: List<CommentSegment>,
        emoteHeight: Float,
    ): List<EmoteLookup> {
        val lookups = LinkedHashMap<String, EmoteLookup>()
        for (segment in segments) {
            if (segment is CommentSegment.Emote) {
                val target = EmoteUrls.selectTarget(segment.emote, emoteHeight) ?: continue
                lookups.putIfAbsent(target.cacheKey, EmoteLookup(segment.emote, target))
            }
        }
        return lookups.values.toList()
    }

    override fun rasterize(
        message: DanmakuMessage,
        style: CommentStyle,
        emotes: EmoteImages,
    ): RasterizedComment? {
        val textSize = style.textSizePx
        if (message.text.isBlank() || !textSize.isFinite() || textSize <= 0f) return null

        try {
            return rasterizeInternal(message, style, emotes.bitmaps)
        } finally {
            resetItems()
            canvas.setBitmap(null)
        }
    }

    /** エモート取得のキャンセルとキャッシュの破棄 (セッション解放時)。 */
    internal fun close() {
        emoteStore.close()
    }

    private fun rasterizeInternal(
        message: DanmakuMessage,
        style: CommentStyle,
        emoteBitmaps: Map<String, Bitmap>,
    ): RasterizedComment? {
        val textSize = style.textSizePx
        val outlineWidth = textSize * OUTLINE_WIDTH_RATIO
        val padding = outlineWidth

        fillPaint.textSize = textSize
        strokePaint.textSize = textSize
        strokePaint.strokeWidth = outlineWidth
        fillPaint.getFontMetrics(fontMetrics)
        val textHeight = fontMetrics.descent - fontMetrics.ascent
        val emoteHeight = textSize * EMOTE_HEIGHT_RATIO
        val lineHeight = maxOf(textHeight, emoteHeight)

        val segments = splitComment(message)

        clearItemCount()
        var totalWidth = 0f
        for (segment in segments) {
            when (segment) {
                is CommentSegment.Text -> {
                    val width = fillPaint.measureText(segment.text)
                    addTextItem(segment.text, width)
                    totalWidth += width
                }

                is CommentSegment.Emote -> {
                    val target = EmoteUrls.selectTarget(segment.emote, emoteHeight)
                    val bitmap = target?.let { emoteBitmaps[it.cacheKey] }
                    if (style.showEmotes && target != null && bitmap != null &&
                        bitmap.height > 0 && bitmap.width > 0
                    ) {
                        val width = emoteHeight * (bitmap.width.toFloat() / bitmap.height.toFloat())
                        addEmoteItem(
                            key = target.cacheKey,
                            bitmap = bitmap,
                            width = width,
                        )
                        totalWidth += width
                    } else {
                        val width = fillPaint.measureText(segment.name)
                        addTextItem(segment.name, width)
                        totalWidth += width
                    }
                }
            }
        }
        if (itemCount == 0) return null

        val maxContentWidth = floor(MAX_BITMAP_WIDTH - 2f * padding)
        if (totalWidth > maxContentWidth) {
            totalWidth = truncateToWidth(maxContentWidth)
        }

        val commentWidth = ceil(totalWidth + 2f * padding).toInt().coerceIn(1, MAX_BITMAP_WIDTH)
        val commentHeight = ceil(lineHeight + 2f * padding).toInt().coerceAtLeast(1)
        val baseline = padding + (lineHeight - textHeight) / 2f - fontMetrics.ascent
        val emoteTop = padding + (lineHeight - emoteHeight) / 2f

        var hasText = false
        for (i in 0 until itemCount) {
            val item = items[i]
            if (item.emoteKey == null && !item.text.isNullOrBlank()) {
                hasText = true
                break
            }
        }

        val textCoverage: TextCoverage? = if (hasText) {
            rasterizeCoverage(commentWidth, commentHeight, baseline, padding)
        } else {
            null
        }

        val emoteCount = items.countEmoteItems()
        val emotes = if (emoteCount == 0) {
            emptyList()
        } else {
            val list = ArrayList<EmotePlacement>(emoteCount)
            var x = padding
            for (i in 0 until itemCount) {
                val item = items[i]
                val key = item.emoteKey
                val image = item.bitmap
                if (key != null && image != null) {
                    list.add(
                        EmotePlacement(
                            key = key,
                            image = image,
                            x = x,
                            y = emoteTop,
                            width = item.width,
                            height = emoteHeight,
                        ),
                    )
                }
                x += item.width
            }
            list
        }

        return RasterizedComment(
            width = commentWidth,
            height = commentHeight,
            textCoverage = textCoverage,
            emotes = emotes,
        )
    }

    /**
     * 文字の縁取りと塗りを別々の ALPHA_8 ビットマップに描き、RG8 の被覆率バッファへ詰める。
     * ビットマップと Canvas は使い回し、必要に応じて大きくする。
     */
    private fun rasterizeCoverage(
        width: Int,
        height: Int,
        baseline: Float,
        padding: Float,
    ): TextCoverage {
        ensureScratchBitmaps(width, height)
        val fill = fillScratch!!
        val stroke = strokeScratch!!
        fill.eraseColor(0)
        stroke.eraseColor(0)

        try {
            // 縁取りの被覆率。
            canvas.setBitmap(stroke)
            var x = padding
            for (i in 0 until itemCount) {
                val item = items[i]
                val text = item.text
                if (item.emoteKey == null && text != null) {
                    canvas.drawText(text, x, baseline, strokePaint)
                }
                x += item.width
            }
            // 塗りの被覆率。エモートの場所は 0 のまま残す。
            canvas.setBitmap(fill)
            x = padding
            for (i in 0 until itemCount) {
                val item = items[i]
                val text = item.text
                if (item.emoteKey == null && text != null) {
                    canvas.drawText(text, x, baseline, fillPaint)
                }
                x += item.width
            }
        } finally {
            canvas.setBitmap(null)
        }

        val fillRowBytes = fill.rowBytes
        val strokeRowBytes = stroke.rowBytes
        // 使う行だけでよいが、copyPixelsToBuffer はビットマップ全体を写すので全体分を確保する。
        val fillBytes = fillRowBytes * fill.height
        val strokeBytes = strokeRowBytes * stroke.height
        if (fillPixels.size < fillBytes) fillPixels = ByteArray(fillBytes)
        if (strokePixels.size < strokeBytes) strokePixels = ByteArray(strokeBytes)
        fill.copyPixelsToBuffer(ByteBuffer.wrap(fillPixels, 0, fillBytes))
        stroke.copyPixelsToBuffer(ByteBuffer.wrap(strokePixels, 0, strokeBytes))

        val border = TextCoverage.BORDER_PX
        val outBytes = (width + 2 * border) * (height + 2 * border) * 2
        if (interleaved.size < outBytes) interleaved = ByteArray(outBytes)
        CoverageInterleave.interleave(
            fill = fillPixels,
            fillRowBytes = fillRowBytes,
            outline = strokePixels,
            outlineRowBytes = strokeRowBytes,
            width = width,
            height = height,
            out = interleaved,
            border = border,
        )

        val coverage = TextCoverage.acquire(width, height, sharedCoverageBufferPool, border = border)
        val buffer = coverage.buffer
        buffer.position(0)
        buffer.put(interleaved, 0, outBytes)
        buffer.position(0)
        return coverage
    }

    private fun ensureScratchBitmaps(width: Int, height: Int) {
        val currentFill = fillScratch
        val currentStroke = strokeScratch
        if (currentFill != null && currentStroke != null &&
            currentFill.width >= width && currentFill.height >= height
        ) {
            return
        }
        val oldWidth = currentFill?.width ?: 0
        val oldHeight = currentFill?.height ?: 0
        if (currentFill != null && !currentFill.isRecycled) currentFill.recycle()
        if (currentStroke != null && !currentStroke.isRecycled) currentStroke.recycle()
        val scratchWidth = maxOf(width, oldWidth)
        val scratchHeight = maxOf(height, oldHeight)
        fillScratch = Bitmap.createBitmap(scratchWidth, scratchHeight, Bitmap.Config.ALPHA_8)
        strokeScratch = Bitmap.createBitmap(scratchWidth, scratchHeight, Bitmap.Config.ALPHA_8)
    }

    private suspend fun loadEmoteBitmaps(
        segments: List<CommentSegment>,
        emoteHeight: Float,
    ): Map<String, Bitmap> {
        val lookups = emoteLookups(segments, emoteHeight)
        if (lookups.isEmpty()) return emptyMap()

        return coroutineScope {
            val bitmaps = lookups.map { lookup ->
                async { loadEmoteBitmap(lookup) }
            }.awaitAll()
            val result = HashMap<String, Bitmap>()
            for (i in lookups.indices) {
                bitmaps[i]?.let { result[lookups[i].target.cacheKey] = it }
            }
            result
        }
    }

    /**
     * 1 個分のエモート画像を揃える。選んだ解像度がメモリ・ディスクに無くても、より大きい解像度が
     * キャッシュにあればそれを使う。どれもキャッシュに無ければ選んだ解像度を取得する。
     */
    private suspend fun loadEmoteBitmap(lookup: EmoteLookup): Bitmap? {
        val selected = lookup.target
        val memory = EmoteUrls.selectCachedTarget(lookup.emote, selected) { candidate ->
            emoteStore.peekBitmap(candidate) != null
        }
        memory?.let { emoteStore.peekBitmap(it) }?.let { return it }

        val disk = EmoteUrls.selectCachedTarget(lookup.emote, selected) { candidate ->
            emoteStore.hasOnDisk(candidate)
        }
        if (disk != null) {
            emoteStore.getCachedBitmap(disk)?.let { return it }
        }
        return emoteStore.getBitmap(selected, EMOTE_FETCH_TIMEOUT_MS)
    }

    /**
     * 幅が上限を超えているとき、末尾を切り詰めて「…」を付ける。
     * 戻り値は切り詰め後の内容幅。
     */
    private fun truncateToWidth(maxContentWidth: Float): Float {
        val ellipsisWidth = fillPaint.measureText(ELLIPSIS)
        val available = maxContentWidth - ellipsisWidth
        var used = 0f
        var kept = 0
        var partialText: String? = null
        var partialWidth = 0f

        for (i in 0 until itemCount) {
            val item = items[i]
            if (used + item.width <= available + WIDTH_EPSILON) {
                used += item.width
                kept++
                continue
            }
            val text = item.text
            if (item.emoteKey == null && text != null) {
                val prefixEnd = maxFittingPrefixEnd(text, available - used)
                if (prefixEnd > 0) {
                    val prefix = text.substring(0, prefixEnd)
                    partialText = prefix
                    partialWidth = fillPaint.measureText(prefix)
                }
            }
            break
        }

        var outCount = kept
        if (partialText != null) {
            setTextItem(outCount, partialText, partialWidth)
            outCount++
            used += partialWidth
        }
        setTextItem(outCount, ELLIPSIS, ellipsisWidth)
        outCount++
        used += ellipsisWidth
        itemCount = outCount
        return used
    }

    /** [text] の先頭から [maxWidth] に収まる最大のコードポイント単位のプレフィックスの UTF-16 終了位置。 */
    private fun maxFittingPrefixEnd(text: String, maxWidth: Float): Int {
        if (maxWidth <= 0f) return 0
        val codePointCount = text.codePointCount(0, text.length)
        var low = 0
        var high = codePointCount
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            val endUtf16 = text.offsetByCodePoints(0, mid)
            if (fillPaint.measureText(text, 0, endUtf16) <= maxWidth + WIDTH_EPSILON) {
                low = mid
            } else {
                high = mid - 1
            }
        }
        return if (low == 0) 0 else text.offsetByCodePoints(0, low)
    }

    private fun addTextItem(text: String, width: Float) {
        setTextItem(itemCount, text, width)
        itemCount++
    }

    private fun addEmoteItem(key: String, bitmap: Bitmap, width: Float) {
        while (items.size <= itemCount) {
            items.add(LayoutItem())
        }
        val item = items[itemCount]
        item.text = null
        item.emoteKey = key
        item.bitmap = bitmap
        item.width = width
        itemCount++
    }

    private fun setTextItem(index: Int, text: String, width: Float) {
        while (items.size <= index) {
            items.add(LayoutItem())
        }
        val item = items[index]
        item.text = text
        item.emoteKey = null
        item.bitmap = null
        item.width = width
    }

    private fun List<LayoutItem>.countEmoteItems(): Int {
        var count = 0
        for (i in 0 until itemCount) {
            if (this[i].emoteKey != null) count++
        }
        return count
    }

    private fun clearItemCount() {
        itemCount = 0
    }

    private fun resetItems() {
        for (item in items) {
            item.text = null
            item.emoteKey = null
            item.bitmap = null
            item.width = 0f
        }
        itemCount = 0
    }

    private class LayoutItem {
        var text: String? = null
        var emoteKey: String? = null
        var bitmap: Bitmap? = null
        var width: Float = 0f
    }

    companion object {
        /** 返すテクスチャの幅の上限 (px)。GPU のテクスチャ上限を超えないため。 */
        const val MAX_BITMAP_WIDTH: Int = 4096

        /** エモート画像の取得を待つ最大時間 (ミリ秒)。 */
        const val EMOTE_FETCH_TIMEOUT_MS: Long = 300L

        private const val OPAQUE_BLACK: Int = 0xFF000000.toInt()
        private const val EMOTE_CACHE_DIR_NAME = "danmaku_emotes"
        private const val OUTLINE_WIDTH_RATIO = 1f / 8f
        private const val EMOTE_HEIGHT_RATIO = 1.2f
        private const val ELLIPSIS = "…"
        private const val WIDTH_EPSILON = 0.001f
    }
}
