package io.github.zaochuan5854.danmaku.engine

/**
 * エンジンの純粋な計算。Android に依存しないので JVM の単体テストで検証できる。
 */
object EngineMath {
    /** 前回描いたフレームがないことを表す [shouldDrawFrame] の引数。 */
    const val NO_PREVIOUS_FRAME_NANOS: Long = Long.MIN_VALUE

    private const val NANOS_PER_SECOND: Long = 1_000_000_000L
    private const val NANOS_PER_MILLI: Long = 1_000_000L

    /**
     * fps の間引きで余裕として引く時間 (1ms)。
     * vsync の細かな揺らぎで 1 フレーム飛ばしてしまうのを防ぐ。
     */
    const val DEFAULT_FRAME_MARGIN_NANOS: Long = 1_000_000L

    /** 文字サイズ (sp) を px に換算する。 */
    fun spToPx(sp: Float, density: Float): Float = sp * density

    /** ナノ秒 (System.nanoTime / Choreographer.frameTimeNanos) を秒に換算する。 */
    fun nanosToSeconds(nanos: Long): Double = nanos / NANOS_PER_SECOND.toDouble()

    /**
     * 今回の vsync [frameTimeNanos] で描くべきか。
     *
     * 前回描いた vsync [lastDrawnFrameTimeNanos] から目標間隔 [targetIntervalNanos]
     * (から [marginNanos] を引いた値) 経っていなければ false。
     * まだ 1 フレームも描いていない ([NO_PREVIOUS_FRAME_NANOS]) ときは true。
     */
    fun shouldDrawFrame(
        lastDrawnFrameTimeNanos: Long,
        frameTimeNanos: Long,
        targetIntervalNanos: Long,
        marginNanos: Long = DEFAULT_FRAME_MARGIN_NANOS,
    ): Boolean {
        if (lastDrawnFrameTimeNanos == NO_PREVIOUS_FRAME_NANOS) return true
        val interval = (targetIntervalNanos - marginNanos).coerceAtLeast(0L)
        return frameTimeNanos - lastDrawnFrameTimeNanos >= interval
    }

    /**
     * 表示中ディスプレイのリフレッシュレート [refreshRateHz] から vsync の周期 (ナノ秒) を求める。
     * 0 以下や NaN・無限大など使えない値のときは 0 (不明) を返す。
     */
    fun vsyncPeriodNanos(refreshRateHz: Float): Long {
        if (!(refreshRateHz > 0f) || refreshRateHz.isInfinite()) return 0L
        val period = NANOS_PER_SECOND / refreshRateHz.toDouble()
        if (!period.isFinite()) return 0L
        return period.toLong().coerceAtLeast(1L)
    }

    /** 非整数 fps も含めた目標間隔 (`1e9 / fps`、ナノ秒)。 */
    fun targetIntervalNanos(fps: Float): Long {
        require(fps > 0f && fps.isFinite()) { "fps must be positive and finite: $fps" }
        return (NANOS_PER_SECOND / fps.toDouble()).toLong()
    }

    /**
     * 目標 fps [fps] を、今の vsync 周期 [vsyncPeriodNanos] の整数倍 (最低 1 周期) に丸めた目標間隔。
     *
     * fps はハードウェアの最大リフレッシュレートを整数で割った値だが、`Surface.setFrameRate` の結果
     * 画面のモード自体が下がることがある (120Hz パネルで 60fps を要求すると 60Hz になる)。
     * 「divisor × 今の vsync 周期」だとそのとき 30fps に落ちるので、今の周期で何 vsync ごとに
     * 描けば目標 fps になるかを四捨五入で求める。
     */
    fun vsyncAlignedIntervalNanos(fps: Float, vsyncPeriodNanos: Long): Long {
        require(vsyncPeriodNanos > 0L) { "vsyncPeriodNanos must be positive: $vsyncPeriodNanos" }
        val ideal = targetIntervalNanos(fps)
        val vsyncs = ((ideal + vsyncPeriodNanos / 2) / vsyncPeriodNanos).coerceAtLeast(1L)
        return vsyncPeriodNanos * vsyncs
    }

    /**
     * 次のフレームコールバックを遅らせる時間 (ミリ秒、切り捨て)。0 なら通常どおり次の vsync を待つ
     * ([android.view.Choreographer.postFrameCallback])。
     *
     * 最後に描いた vsync [lastDrawnFrameTimeNanos] から目標間隔 [targetIntervalNanos] だけ進んだ
     * 時刻の vsync 周期の半分だけ手前まで寝る。手前で起きて次の vsync を要求するので、狙った
     * vsync でフレームコールバックが来る。
     * まだ 1 フレームも描いていない・間引きが不要 (目標間隔が vsync 周期以下)・既に起きる予定時刻を
     * 過ぎているときは 0。
     */
    fun framePacingDelayMillis(
        lastDrawnFrameTimeNanos: Long,
        nowNanos: Long,
        targetIntervalNanos: Long,
        vsyncPeriodNanos: Long,
    ): Int {
        if (lastDrawnFrameTimeNanos == NO_PREVIOUS_FRAME_NANOS) return 0
        if (vsyncPeriodNanos <= 0L || targetIntervalNanos <= vsyncPeriodNanos) return 0
        val wakeAtNanos =
            lastDrawnFrameTimeNanos + targetIntervalNanos - vsyncPeriodNanos / 2
        val delayNanos = wakeAtNanos - nowNanos
        if (delayNanos <= 0L) return 0
        return (delayNanos / NANOS_PER_MILLI).toInt()
    }

    /**
     * [phaseNanos] を基準とする周期 [periodNanos] の vsync の並びで、[earliestNanos] 以降の最初の時刻。
     * [phaseNanos] はどこか 1 つの vsync の時刻であればよい (過去でも未来でもよい)。
     */
    fun nextVsyncAtOrAfter(phaseNanos: Long, periodNanos: Long, earliestNanos: Long): Long {
        require(periodNanos > 0L) { "periodNanos must be positive: $periodNanos" }
        val index = Math.floorDiv(earliestNanos - phaseNanos, periodNanos)
        var vsync = phaseNanos + index * periodNanos
        if (vsync < earliestNanos) vsync += periodNanos
        return vsync
    }

    /**
     * 次に表示する vsync の時刻を選ぶ。
     *
     * [dueNanos] は理想の表示時刻。そこから [toleranceNanos] だけ手前の vsync も許す
     * (周期の丸め誤差 1ns 程度で 1 vsync 余計に飛ばさないため)。
     * [lastPresentationNanos] より前の vsync は選ばず (最低でも 1 周期後)、
     * [notBeforeNanos] が指定されていればそれ以降の vsync を選ぶ。
     */
    fun selectPresentationTime(
        dueNanos: Long,
        lastPresentationNanos: Long,
        phaseNanos: Long,
        periodNanos: Long,
        toleranceNanos: Long = DEFAULT_FRAME_MARGIN_NANOS,
        notBeforeNanos: Long = Long.MIN_VALUE,
    ): Long {
        require(periodNanos > 0L) { "periodNanos must be positive: $periodNanos" }
        var earliest = dueNanos - toleranceNanos
        if (lastPresentationNanos != NO_PREVIOUS_FRAME_NANOS) {
            earliest = maxOf(earliest, lastPresentationNanos + periodNanos)
        }
        if (notBeforeNanos != Long.MIN_VALUE) {
            earliest = maxOf(earliest, notBeforeNanos)
        }
        return nextVsyncAtOrAfter(phaseNanos, periodNanos, earliest)
    }

    /**
     * 1 フレームを表示した後、次のフレームの理想の表示時刻 [dueNanos] を進める。
     *
     * 通常は [dueNanos] + [targetIntervalNanos] (端数を持ち越すので、90fps のように vsync の
     * 整数倍でない fps でも平均が設定 fps になる)。実際に選んだ [presentedNanos] が理想より
     * [targetIntervalNanos] + [toleranceNanos] 以上遅れた (フレームを落とした) ときは
     * [presentedNanos] に合わせ直す。
     */
    fun nextPresentationDue(
        dueNanos: Long,
        presentedNanos: Long,
        targetIntervalNanos: Long,
        toleranceNanos: Long = DEFAULT_FRAME_MARGIN_NANOS,
    ): Long {
        if (presentedNanos - dueNanos > targetIntervalNanos + toleranceNanos) {
            return presentedNanos + targetIntervalNanos
        }
        return dueNanos + targetIntervalNanos
    }

    /**
     * [System.nanoTime] の時刻 [targetNanos] を、[nowNanos] の時点の uptimeMillis [nowUptimeMillis]
     * に対応する uptimeMillis に換算する (Handler.postAtTime 用)。手前方向へ 1ms 未満切り捨てるので、
     * 指定した時刻より後に起きることはない。既に過ぎていれば [nowUptimeMillis]。
     */
    fun nanosToUptimeMillis(nowUptimeMillis: Long, nowNanos: Long, targetNanos: Long): Long {
        val delta = targetNanos - nowNanos
        if (delta <= 0L) return nowUptimeMillis
        return nowUptimeMillis + delta / NANOS_PER_MILLI
    }

    /** 1 回のテクスチャ転送まとめ処理 (drain) に使う時間予算の上限 (2ms)。 */
    const val MAX_DRAIN_BUDGET_NANOS: Long = 2_000_000L

    /**
     * テクスチャ転送待ちのコメントをまとめて処理する 1 回の時間予算 (ナノ秒)。
     * vsync 周期 [vsyncPeriodNanos] の 1/4 と [MAX_DRAIN_BUDGET_NANOS] の小さいほう。
     * 周期が不明 (0 以下) なら上限の 2ms。
     */
    fun drainBudgetNanos(vsyncPeriodNanos: Long): Long {
        if (vsyncPeriodNanos <= 0L) return MAX_DRAIN_BUDGET_NANOS
        return minOf(vsyncPeriodNanos / 4L, MAX_DRAIN_BUDGET_NANOS)
    }
}
