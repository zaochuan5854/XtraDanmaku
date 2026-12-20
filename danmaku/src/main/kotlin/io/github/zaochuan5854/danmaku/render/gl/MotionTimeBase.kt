package io.github.zaochuan5854.danmaku.render.gl

/**
 * シェーダに渡す時刻の基準。Android に依存しない。
 *
 * 時刻は基準時刻からの差 (float) で渡す。基準が古くなり float の精度が落ちる前に
 * 今の時刻へ基準を移す。
 */
internal class MotionTimeBase(
    val maxSpanSec: Double = DEFAULT_MAX_SPAN_SEC,
) {
    init {
        require(maxSpanSec > 0.0 && maxSpanSec.isFinite()) {
            "maxSpanSec must be finite and positive: $maxSpanSec"
        }
    }

    /** 基準時刻 (秒)。未初期化なら NaN。 */
    var baseSec: Double = Double.NaN
        private set

    val isInitialized: Boolean
        get() = !baseSec.isNaN()

    /**
     * [timeSec] を使う前に基準を設定・移動すべきなら新しい基準時刻を返す。
     * そのままでよければ null。
     */
    fun nextBaseIfNeeded(timeSec: Double): Double? {
        if (!timeSec.isFinite()) return null
        if (!isInitialized) return timeSec
        val elapsed = timeSec - baseSec
        if (elapsed >= maxSpanSec || elapsed <= -maxSpanSec) return timeSec
        return null
    }

    fun setBase(newBaseSec: Double) {
        baseSec = newBaseSec
    }

    fun reset() {
        baseSec = Double.NaN
    }

    /** [timeSec] の基準からの相対時刻 (float 秒)。 */
    fun relative(timeSec: Double): Float = (timeSec - baseSec).toFloat()

    companion object {
        /** float で 600 秒までなら約 36μs の分解能があり、位置の誤差は無視できる。 */
        const val DEFAULT_MAX_SPAN_SEC: Double = 600.0
    }
}
