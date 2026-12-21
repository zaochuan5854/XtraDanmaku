package io.github.zaochuan5854.danmaku.render

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * コメントの文字テクスチャの元データ (RG8)。
 *
 * 1 画素 2 バイトで、R = 塗り (fill) の被覆率、G = 縁取り (outline) の被覆率。
 * 行は `width * 2` バイトで詰めて並べる。色は持たず、描画時にシェーダで付ける。
 *
 * @property width コメントの幅 (px)。
 * @property height コメントの高さ (px)。
 * @property buffer バッファ (direct、RG8)。position 0、limit は `width * height * 2`。
 *   所有権は [release] するまで保持される。
 */
class TextCoverage internal constructor(
    val width: Int,
    val height: Int,
    val buffer: ByteBuffer,
    private val pool: CoverageBufferPool,
) {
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
        fun acquire(width: Int, height: Int, pool: CoverageBufferPool): TextCoverage {
            require(width > 0) { "width must be positive: $width" }
            require(height > 0) { "height must be positive: $height" }
            val bytes = width * height * 2
            return TextCoverage(width, height, pool.acquire(bytes), pool)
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
 * (Bitmap の rowBytes の余白をそのまま含んでよい)。出力は行あたり `width * 2` バイト。
 */
internal object CoverageInterleave {
    fun interleave(
        fill: ByteBuffer,
        fillRowBytes: Int,
        outline: ByteBuffer,
        outlineRowBytes: Int,
        width: Int,
        height: Int,
        out: ByteBuffer,
    ) {
        require(width > 0) { "width must be positive: $width" }
        require(height > 0) { "height must be positive: $height" }
        require(fillRowBytes >= width) { "fillRowBytes ($fillRowBytes) must be >= width ($width)" }
        require(outlineRowBytes >= width) {
            "outlineRowBytes ($outlineRowBytes) must be >= width ($width)"
        }
        val fillBytes = (height - 1) * fillRowBytes + width
        val outlineBytes = (height - 1) * outlineRowBytes + width
        val outBytes = width * height * 2
        require(fill.limit() >= fillBytes) { "fill buffer too small: ${fill.limit()} < $fillBytes" }
        require(outline.limit() >= outlineBytes) {
            "outline buffer too small: ${outline.limit()} < $outlineBytes"
        }
        require(out.limit() >= outBytes) { "out buffer too small: ${out.limit()} < $outBytes" }

        for (y in 0 until height) {
            val fillRow = y * fillRowBytes
            val outlineRow = y * outlineRowBytes
            val outRow = y * width * 2
            for (x in 0 until width) {
                val outIndex = outRow + x * 2
                out.put(outIndex, fill.get(fillRow + x))
                out.put(outIndex + 1, outline.get(outlineRow + x))
            }
        }
    }
}
