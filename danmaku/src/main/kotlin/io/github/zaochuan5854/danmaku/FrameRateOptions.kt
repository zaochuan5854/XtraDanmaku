package io.github.zaochuan5854.danmaku

import java.util.Locale
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

/** 画面のモード 1 つ分の情報。ハードウェアの最大リフレッシュレートを求めるのに使う。 */
internal data class DisplayModeInfo(
    val width: Int,
    val height: Int,
    val refreshRateHz: Float,
)

/** フレームレートの選択肢 1 つ。画面のリフレッシュレートを [divisor] で割った fps。 */
internal data class FrameRateOption(
    val divisor: Int,
    val fps: Float,
)

/**
 * フレームレートの選択肢を画面のハードウェアリフレッシュレートから作る純粋な計算。
 *
 * 固定の fps 一覧 (30/60/90/120) だと、画面のリフレッシュレートを割り切れない fps
 * (例: 90Hz で 60fps) はフレーム間隔が 1 vsync と 2 vsync を交互に取ってガタつく。
 * 画面のリフレッシュレートを整数 d で割った fps だけを候補にすると、フレーム間隔が
 * 常に d × vsync 周期で揃う。
 */
internal object FrameRateOptions {
    /** 選択肢に含める最低 fps。 */
    const val MIN_FPS: Float = 28f

    /** d=3 を例外的に含める fps の範囲。60Hz 機で 20fps になるのを防ぐ。 */
    private const val TRIPLE_MIN_FPS: Float = 28f
    private const val TRIPLE_MAX_FPS: Float = 32f

    private val BASE_DIVISORS = intArrayOf(1, 2, 4)

    /**
     * 119.99 のような公称値の揺れを 120 に丸める。82.5 のようにはっきり非整数の値はそのまま残す
     * (差が 0.5 未満のときだけ整数にする)。
     */
    fun normalizeHardwareHz(hz: Float): Float {
        if (!(hz > 0f) || !hz.isFinite()) return 0f
        val nearest = round(hz)
        return if (abs(hz - nearest) < 0.5f) nearest else hz
    }

    /** 同じ物理サイズのモードのうち最大のリフレッシュレート。取れなければ現在のモードの値。 */
    fun maxHardwareRefreshRateHz(
        currentMode: DisplayModeInfo?,
        supportedModes: List<DisplayModeInfo>,
    ): Float {
        if (currentMode == null) {
            return supportedModes.maxOfOrNull { it.refreshRateHz } ?: 0f
        }
        var max = 0f
        for (mode in supportedModes) {
            if (mode.width == currentMode.width &&
                mode.height == currentMode.height &&
                mode.refreshRateHz > max
            ) {
                max = mode.refreshRateHz
            }
        }
        return if (max > 0f) max else currentMode.refreshRateHz
    }

    /**
     * ハードウェアリフレッシュレート [hardwareHz] で使えるフレームレートの選択肢 (fps の降順)。
     *
     * - d=1, 2, 4 は hz/d >= 28 のとき含める。
     * - d=3 は hz/3 が 28〜32 に収まり、かつ d=2, 4 のどちらも 28〜32 に入らないときだけ含める。
     */
    fun optionsFor(hardwareHz: Float): List<FrameRateOption> {
        val hz = normalizeHardwareHz(hardwareHz)
        if (hz <= 0f) return emptyList()
        val divisors = ArrayList<Int>(4)
        for (d in BASE_DIVISORS) {
            if (hz / d >= MIN_FPS) divisors.add(d)
        }
        val tripleFps = hz / 3f
        if (tripleFps >= TRIPLE_MIN_FPS && tripleFps <= TRIPLE_MAX_FPS) {
            val alreadyHasNearThirty = listOf(2, 4).any { d ->
                val fps = hz / d
                fps >= TRIPLE_MIN_FPS && fps <= TRIPLE_MAX_FPS
            }
            if (!alreadyHasNearThirty) divisors.add(3)
        }
        divisors.sort()
        return divisors.map { d -> FrameRateOption(divisor = d, fps = hz / d) }
    }

    /** fps の大きさを表示用に整える。119.99 のような値は 120 と出す。 */
    fun formatFps(fps: Float): String {
        if (!(fps > 0f) || !fps.isFinite()) return "0"
        val nearest = round(fps)
        if (abs(fps - nearest) < 0.05f) return nearest.toInt().toString()
        val rounded = (fps * 100f).roundToInt() / 100f
        return String.format(Locale.US, "%.2f", rounded).trimEnd('0').trimEnd('.')
    }

    /** [fps] に最も近い選択肢。同距離なら fps が高い方 (divisor が小さい方)。 */
    fun nearestOption(hardwareHz: Float, fps: Float): FrameRateOption? {
        val options = optionsFor(hardwareHz)
        if (options.isEmpty()) return null
        if (!(fps > 0f) || !fps.isFinite()) return options.first()
        return options.minByOrNull { abs(it.fps - fps) }
    }

    /**
     * 保存された divisor を今の画面の選択肢に解決する。
     * divisor が選択肢にないときは、その divisor だったときの fps (hz / divisor) に最も近い選択肢にする。
     */
    fun optionForStoredDivisor(hardwareHz: Float, divisor: Int): FrameRateOption? {
        val hz = normalizeHardwareHz(hardwareHz)
        val options = optionsFor(hz)
        if (options.isEmpty()) return null
        val safeDivisor = divisor.coerceAtLeast(1)
        options.firstOrNull { it.divisor == safeDivisor }?.let { return it }
        return nearestOption(hz, hz / safeDivisor)
    }
}
