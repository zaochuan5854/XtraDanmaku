package io.github.zaochuan5854.danmaku.core

enum class TieBreak {
    TOP,
    RANDOM,
}

data class FieldConfig(
    val widthPx: Float,
    val heightPx: Float,
    val durationSec: Double,
    val binHeightPx: Float = 8f,
    val tieBreak: TieBreak = TieBreak.TOP,
) {
    init {
        require(widthPx.isFinite() && widthPx > 0f) {
            "widthPx must be finite and positive: $widthPx"
        }
        require(heightPx.isFinite() && heightPx > 0f) {
            "heightPx must be finite and positive: $heightPx"
        }
        require(durationSec.isFinite() && durationSec > 0.0) {
            "durationSec must be finite and positive: $durationSec"
        }
        require(binHeightPx.isFinite() && binHeightPx > 0f) {
            "binHeightPx must be finite and positive: $binHeightPx"
        }
    }
}
