package io.github.zaochuan5854.danmaku.render

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * コメントの文字テクスチャの元データ (RG8)。
 *
 * 1 画素 2 バイトで、R = 塗り (fill) の被覆率、G = 縁取り (outline) の被覆率。
 * 内容の周囲に [border] px の透明な (0 の) 余白を四辺に付け、行は `strideWidth * 2` バイトで
 * 詰めて並べる。内容の画素 (x, y) は余白込みの (x + border, y + border) にある。
 * 色は持たず、描画時にシェーダで付ける。
 *
 * @property width コメントの幅 (px)。余白を含まない内容の幅。
 * @property height コメントの高さ (px)。余白を含まない内容の高さ。
 * @property border 内容の周囲に付ける透明な余白の幅 (px)。
 * @property strideWidth 余白込みの 1 行の幅 (px)。`width + 2 * border`。
 * @property paddedHeight 余白込みの高さ (px)。`height + 2 * border`。
 * @property buffer バッファ (direct、RG8)。position 0、limit は `strideWidth * paddedHeight * 2`。
 *   所有権は [release] するまで保持される。
 */
class TextCoverage internal constructor(
    val width: Int,
    val height: Int,
    val border: Int,
    val buffer: ByteBuffer,
    private val pool: CoverageBufferPool,
) {
    val strideWidth: Int = width + 2 * border
    val paddedHeight: Int = height + 2 * border

    private val released = AtomicBoolean(false)

    /** 解放済みかどうか (テスト用)。 */
    internal val isReleased: Boolean
        get() = released.get()

    /**
     * バッファをプールへ返す。何度呼んでも 1 回だけ返す。
     * 解放後は [buffer] を読んではならない。
     */
    fun release() {
        if (released.compareAndSet(false, true)) {
            pool.release(buffer)
        }
    }

    internal companion object {
        const val BORDER_PX = 1

        fun acquire(
            width: Int,
            height: Int,
            pool: CoverageBufferPool,
            border: Int = BORDER_PX,
        ): TextCoverage {
            require(width > 0) { "width must be positive: $width" }
            require(height > 0) { "height must be positive: $height" }
            require(border >= 0) { "border must be non-negative: $border" }
            val bytes = (width + 2 * border) * (height + 2 * border) * 2
            return TextCoverage(width, height, border, pool.acquire(bytes), pool)
        }
    }
}

/**
 * [TextCoverage] の RG8 バッファを再利用する小さなプール。スレッド安全。
 * ワーカースレッドが取得し、描画側が解放して戻す。
 */
internal class CoverageBufferPool(
    private val maxPooledBuffers: Int = DEFAULT_MAX_POOLED_BUFFERS,
) {
    init {
        require(maxPooledBuffers >= 0) { "maxPooledBuffers must be non-negative: $maxPooledBuffers" }
    }

    private val lock = Any()
    private val buffers = ArrayList<ByteBuffer>()

    /** いまプールに残っているバッファ数。 */
    val pooledCount: Int
        get() = synchronized(lock) { buffers.size }

    /**
     * [byteCount] バイト以上入るバッファを返す。プールにあるうち最も小さいものを使い、
     * なければ新しく直接バッファを割り当てる。position は 0、limit は [byteCount]。
     */
    fun acquire(byteCount: Int): ByteBuffer {
        require(byteCount > 0) { "byteCount must be positive: $byteCount" }
        val reused: ByteBuffer? = synchronized(lock) {
            var bestIndex = -1
            var bestCapacity = Int.MAX_VALUE
            for (i in buffers.indices) {
                val capacity = buffers[i].capacity()
                if (capacity >= byteCount && capacity < bestCapacity) {
                    bestIndex = i
                    bestCapacity = capacity
                }
            }
            if (bestIndex >= 0) buffers.removeAt(bestIndex) else null
        }
        val buffer = reused ?: ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
        buffer.clear()
        buffer.limit(byteCount)
        return buffer
    }

    /** バッファを返す。プールが満杯なら捨てる (GC に任せる)。 */
    fun release(buffer: ByteBuffer) {
        buffer.clear()
        synchronized(lock) {
            if (buffers.size < maxPooledBuffers) {
                buffers.add(buffer)
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_POOLED_BUFFERS: Int = 8
    }
}

/** ラスタライザと描画側で共有するプール。 */
internal val sharedCoverageBufferPool = CoverageBufferPool()

/**
 * 2 枚の ALPHA_8 平面 (塗り・縁取り) を RG8 の 1 本のバッファへ交互に詰める。Android に依存しない。
 *
 * 入力は行頭から [fillRowBytes] / [outlineRowBytes] バイトごとに行が並んでいる
 * (Bitmap の rowBytes の余白をそのまま含んでよい)。出力は行あたり `(width + 2 * border) * 2` バイトで、
 * 内容の周囲 [border] px は 0 の透明な余白になる。
 *
 * 1 画素ずつ ByteBuffer の get / put を呼ぶと境界チェックで非常に遅い (実機で 1 件 40ms 以上) ので、
 * 本体は配列どうしで詰める。
 */
internal object CoverageInterleave {
    /**
     * 配列版 (ラスタライザが使う)。[out] の先頭
     * `(width + 2 * border) * (height + 2 * border) * 2` バイトに書く。
     */
    fun interleave(
        fill: ByteArray,
        fillRowBytes: Int,
        outline: ByteArray,
        outlineRowBytes: Int,
        width: Int,
        height: Int,
        out: ByteArray,
        border: Int = 0,
    ) {
        validate(
            fill.size,
            fillRowBytes,
            outline.size,
            outlineRowBytes,
            width,
            height,
            out.size,
            border,
        )
        val strideWidth = width + 2 * border
        val paddedHeight = height + 2 * border
        val outBytes = strideWidth * paddedHeight * 2
        // [out] は使い回しの配列で前の内容が残っているので、余白も含めた範囲を 0 で埋めてから書く。
        out.fill(0, 0, outBytes)
        var o = (border * strideWidth + border) * 2
        for (y in 0 until height) {
            var f = y * fillRowBytes
            var s = y * outlineRowBytes
            val end = f + width
            while (f < end) {
                out[o] = fill[f]
                out[o + 1] = outline[s]
                o += 2
                f++
                s++
            }
            o += border * 4
        }
    }

    /** ByteBuffer 版。入力は position 0 から読み、[out] の position 0 から書く (position は変えない)。 */
    fun interleave(
        fill: ByteBuffer,
        fillRowBytes: Int,
        outline: ByteBuffer,
        outlineRowBytes: Int,
        width: Int,
        height: Int,
        out: ByteBuffer,
        border: Int = 0,
    ) {
        validate(
            fill.limit(),
            fillRowBytes,
            outline.limit(),
            outlineRowBytes,
            width,
            height,
            out.limit(),
            border,
        )
        val fillArray = ByteArray(fill.limit()).also { fill.duplicate().apply { position(0) }.get(it) }
        val outlineArray =
            ByteArray(outline.limit()).also { outline.duplicate().apply { position(0) }.get(it) }
        val outArray = ByteArray((width + 2 * border) * (height + 2 * border) * 2)
        interleave(
            fillArray,
            fillRowBytes,
            outlineArray,
            outlineRowBytes,
            width,
            height,
            outArray,
            border,
        )
        out.duplicate().apply { position(0) }.put(outArray)
    }

    private fun validate(
        fillSize: Int,
        fillRowBytes: Int,
        outlineSize: Int,
        outlineRowBytes: Int,
        width: Int,
        height: Int,
        outSize: Int,
        border: Int,
    ) {
        require(width > 0) { "width must be positive: $width" }
        require(height > 0) { "height must be positive: $height" }
        require(border >= 0) { "border must be non-negative: $border" }
        require(fillRowBytes >= width) { "fillRowBytes ($fillRowBytes) must be >= width ($width)" }
        require(outlineRowBytes >= width) {
            "outlineRowBytes ($outlineRowBytes) must be >= width ($width)"
        }
        val fillBytes = (height - 1) * fillRowBytes + width
        val outlineBytes = (height - 1) * outlineRowBytes + width
        val outBytes = (width + 2 * border) * (height + 2 * border) * 2
        require(fillSize >= fillBytes) { "fill buffer too small: $fillSize < $fillBytes" }
        require(outlineSize >= outlineBytes) { "outline buffer too small: $outlineSize < $outlineBytes" }
        require(outSize >= outBytes) { "out buffer too small: $outSize < $outBytes" }
    }
}
