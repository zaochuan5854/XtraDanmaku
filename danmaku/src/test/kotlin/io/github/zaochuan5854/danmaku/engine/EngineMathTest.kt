package io.github.zaochuan5854.danmaku.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineMathTest {
    @Test
    fun spToPxMultipliesByDensity() {
        assertEquals(77f, EngineMath.spToPx(28f, 2.75f), 0f)
        assertEquals(28f, EngineMath.spToPx(28f, 1f), 0f)
    }

    @Test
    fun nanosToSecondsConvertsNanoseconds() {
        assertEquals(1.5, EngineMath.nanosToSeconds(1_500_000_000L), 0.0)
        assertEquals(0.0, EngineMath.nanosToSeconds(0L), 0.0)
    }

    @Test
    fun firstFrameIsAlwaysDrawn() {
        assertTrue(
            EngineMath.shouldDrawFrame(
                lastDrawnFrameTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS,
                frameTimeNanos = 0L,
                targetIntervalNanos = EngineMath.targetIntervalNanos(60f),
            ),
        )
    }

    @Test
    fun framesFasterThanConfiguredFpsAreSkipped() {
        val last = 1_000_000_000L
        val interval = EngineMath.targetIntervalNanos(60f) - EngineMath.DEFAULT_FRAME_MARGIN_NANOS
        assertFalse(EngineMath.shouldDrawFrame(last, last + interval - 1, EngineMath.targetIntervalNanos(60f)))
        assertTrue(EngineMath.shouldDrawFrame(last, last + interval, EngineMath.targetIntervalNanos(60f)))
        assertTrue(EngineMath.shouldDrawFrame(last, last + interval + 1, EngineMath.targetIntervalNanos(60f)))
    }

    @Test
    fun marginAllowsOneMillisecondJitter() {
        val last = 1_000_000_000L
        val exact = EngineMath.targetIntervalNanos(60f)
        assertFalse(EngineMath.shouldDrawFrame(last, last + exact - 1_000_000 - 1, exact))
        assertTrue(EngineMath.shouldDrawFrame(last, last + exact - 1_000_000, exact))
    }

    @Test
    fun thirtyFpsDrawsEveryOtherSixtyHzVsync() {
        val vsync = 16_666_667L
        val interval = EngineMath.targetIntervalNanos(30f)
        var lastDrawn = EngineMath.NO_PREVIOUS_FRAME_NANOS
        var drawnFrames = 0
        var t = 0L
        repeat(60) {
            if (EngineMath.shouldDrawFrame(lastDrawn, t, interval)) {
                lastDrawn = t
                drawnFrames++
            }
            t += vsync
        }
        assertEquals(30, drawnFrames)
    }

    @Test
    fun highRefreshRateIsThinnedToSixtyFps() {
        val vsync = 8_333_333L
        val interval = EngineMath.targetIntervalNanos(60f)
        var lastDrawn = EngineMath.NO_PREVIOUS_FRAME_NANOS
        var drawnFrames = 0
        var t = 0L
        repeat(120) {
            if (EngineMath.shouldDrawFrame(lastDrawn, t, interval)) {
                lastDrawn = t
                drawnFrames++
            }
            t += vsync
        }
        assertEquals(60, drawnFrames)
    }

    @Test
    fun vsyncPeriodIsInverseOfRefreshRate() {
        assertEquals(8_333_333L, EngineMath.vsyncPeriodNanos(120f))
        assertEquals(11_111_111L, EngineMath.vsyncPeriodNanos(90f))
        assertEquals(16_666_666L, EngineMath.vsyncPeriodNanos(60f))
        assertEquals(0L, EngineMath.vsyncPeriodNanos(0f))
        assertEquals(0L, EngineMath.vsyncPeriodNanos(-60f))
        assertEquals(0L, EngineMath.vsyncPeriodNanos(Float.NaN))
        assertEquals(0L, EngineMath.vsyncPeriodNanos(Float.POSITIVE_INFINITY))
    }

    @Test
    fun pacingDelayWakesHalfVsyncBeforeTargetFrame() {
        val last = 1_000_000_000L
        val vsync = EngineMath.vsyncPeriodNanos(120f) // 8_333_333
        val now = last + 500_000L
        val interval = EngineMath.targetIntervalNanos(60f)
        // 目標時刻 = last + 1e9/60 - vsync/2 = last + 12_500_000。now から 12_000_000 ns 後。
        assertEquals(12, EngineMath.framePacingDelayMillis(last, now, interval, vsync))
        // 1 ナノ秒でも遅い現在時刻なら切り捨てで 1ms 短くなる。
        assertEquals(11, EngineMath.framePacingDelayMillis(last, now + 1, interval, vsync))
    }

    @Test
    fun pacingDelayIsZeroWhenNoPacingOrAlreadyDue() {
        val last = 1_000_000_000L
        val vsync120 = EngineMath.vsyncPeriodNanos(120f)
        val interval60 = EngineMath.targetIntervalNanos(60f)
        val interval120 = EngineMath.targetIntervalNanos(120f)
        // まだ 1 フレームも描いていない
        assertEquals(
            0,
            EngineMath.framePacingDelayMillis(EngineMath.NO_PREVIOUS_FRAME_NANOS, last, interval60, vsync120),
        )
        // fps ≥ リフレッシュレート (毎 vsync 描く)
        assertEquals(0, EngineMath.framePacingDelayMillis(last, last + 1_000_000L, interval120, vsync120))
        // リフレッシュレート不明 (フォールバック)
        assertEquals(0, EngineMath.framePacingDelayMillis(last, last + 1_000_000L, interval60, 0L))
        // 起きる予定時刻を過ぎている
        assertEquals(0, EngineMath.framePacingDelayMillis(last, last + 12_500_000L, interval60, vsync120))
        assertEquals(0, EngineMath.framePacingDelayMillis(last, last + 20_000_000L, interval60, vsync120))
    }

    /**
     * エンジンのフレームループを模擬する。各コールバックで [shouldDrawFrame] なら描き、
     * [framePacingDelayMillis] の遅延だけ寝てから次に来る vsync 境界でコールバックが来る。
     * 返り値は描いた vsync の番号 (0 始まり)。
     */
    private fun simulateDrawnVsyncIndices(
        fps: Float,
        refreshRateHz: Float,
        drawCostNanos: Long,
        vsyncCount: Int,
    ): List<Long> {
        val vsync = EngineMath.vsyncPeriodNanos(refreshRateHz)
        val interval = EngineMath.targetIntervalNanos(fps)
        var lastDrawn = EngineMath.NO_PREVIOUS_FRAME_NANOS
        val drawn = mutableListOf<Long>()
        var index = 0L
        while (index < vsyncCount) {
            val frameTime = index * vsync
            if (EngineMath.shouldDrawFrame(lastDrawn, frameTime, interval)) {
                lastDrawn = frameTime
                drawn += index
            }
            val now = frameTime + drawCostNanos
            val delayMs = EngineMath.framePacingDelayMillis(lastDrawn, now, interval, vsync)
            val wakeAt = now + delayMs * 1_000_000L
            // vsync を要求してから次に返ってくる境界は wakeAt より後。
            index = wakeAt / vsync + 1
        }
        return drawn
    }

    @Test
    fun sixtyFpsOn120HzDrawsEverySecondVsync() {
        val drawn = simulateDrawnVsyncIndices(
            fps = 60f,
            refreshRateHz = 120f,
            drawCostNanos = 500_000L,
            vsyncCount = 120,
        )
        // 0, 2, 4, ... の 60 回。3 vsync 空く箇所がない。
        assertEquals((0 until 120 step 2).map { it.toLong() }, drawn)
    }

    @Test
    fun thirtyFpsOn120HzDrawsEveryFourthVsync() {
        val drawn = simulateDrawnVsyncIndices(
            fps = 30f,
            refreshRateHz = 120f,
            drawCostNanos = 500_000L,
            vsyncCount = 120,
        )
        assertEquals((0 until 120 step 4).map { it.toLong() }, drawn)
    }

    @Test
    fun heavyFrameStillDrawsEverySecondVsyncOn120Hz() {
        // 描画にほぼ目標間隔 (16.67ms) 近くかかり起きる余裕がない場合でも、狙いの vsync で描く。
        val drawn = simulateDrawnVsyncIndices(
            fps = 60f,
            refreshRateHz = 120f,
            drawCostNanos = 12_000_000L,
            vsyncCount = 120,
        )
        assertEquals((0 until 120 step 2).map { it.toLong() }, drawn)
    }

    @Test
    fun fpsAtRefreshRateDrawsEveryVsyncWithoutPacing() {
        val drawn = simulateDrawnVsyncIndices(
            fps = 120f,
            refreshRateHz = 120f,
            drawCostNanos = 500_000L,
            vsyncCount = 24,
        )
        assertEquals((0 until 24).map { it.toLong() }, drawn)
    }

    @Test
    fun nextVsyncAtOrAfterFindsFirstVsyncOnGrid() {
        val phase = 1_000_000_000L
        val period = 8_353_333L
        assertEquals(phase, EngineMath.nextVsyncAtOrAfter(phase, period, phase))
        assertEquals(phase, EngineMath.nextVsyncAtOrAfter(phase, period, phase - 1))
        assertEquals(phase + period, EngineMath.nextVsyncAtOrAfter(phase, period, phase + 1))
        assertEquals(phase + 2 * period, EngineMath.nextVsyncAtOrAfter(phase, period, phase + period + 1))

        val beforePhase = EngineMath.nextVsyncAtOrAfter(phase, period, phase - period * 2 - 5)
        assertEquals(phase - period * 2, beforePhase)
    }

    @Test
    fun selectPresentationTimePicksEverySecondVsyncForSixtyFps() {
        val period = 8_353_333L
        val phase = 500_000_000L
        val tolerance = EngineMath.DEFAULT_FRAME_MARGIN_NANOS
        var last = EngineMath.NO_PREVIOUS_FRAME_NANOS
        var due = phase + period * 2
        val selected = mutableListOf<Long>()
        repeat(120) {
            val target = EngineMath.selectPresentationTime(
                dueNanos = due,
                lastPresentationNanos = last,
                phaseNanos = phase,
                periodNanos = period,
                toleranceNanos = tolerance,
            )
            selected += target
            last = target
            due = EngineMath.nextPresentationDue(
                dueNanos = due,
                presentedNanos = target,
                targetIntervalNanos = EngineMath.targetIntervalNanos(60f),
                toleranceNanos = tolerance,
            )
        }
        val expected = (1..120).map { phase + it * 2 * period }
        assertEquals(expected, selected)
    }

    @Test
    fun selectPresentationTimeToleratesRoundingErrorWithoutSkippingAVsync() {
        val period = 8_333_333L
        val phase = 0L
        val last = phase + 2 * period
        // 30fps の理想間隔 33_333_333 は 4 vsync (33_333_332) より 1ns 長い。
        val target = EngineMath.selectPresentationTime(
            dueNanos = last + EngineMath.targetIntervalNanos(30f),
            lastPresentationNanos = last,
            phaseNanos = phase,
            periodNanos = period,
        )
        assertEquals(last + 4 * period, target)
        assertEquals(
            last + 5 * period,
            EngineMath.selectPresentationTime(
                dueNanos = last + EngineMath.targetIntervalNanos(30f),
                lastPresentationNanos = last,
                phaseNanos = phase,
                periodNanos = period,
                toleranceNanos = 0L,
            ),
        )
    }

    @Test
    fun presentationDueKeepsFractionalVsyncForNinetyFps() {
        val period = 8_353_333L
        val phase = 0L
        val tolerance = EngineMath.DEFAULT_FRAME_MARGIN_NANOS
        var due = phase
        var last = EngineMath.NO_PREVIOUS_FRAME_NANOS
        var totalSteps = 0L
        val steps = mutableListOf<Long>()
        repeat(120) {
            val target = EngineMath.selectPresentationTime(
                dueNanos = due,
                lastPresentationNanos = last,
                phaseNanos = phase,
                periodNanos = period,
                toleranceNanos = tolerance,
            )
            if (last != EngineMath.NO_PREVIOUS_FRAME_NANOS) {
                val step = (target - last) / period
                assertEquals(target - last, step * period)
                steps += step
                totalSteps += step
            }
            last = target
            due = EngineMath.nextPresentationDue(
                dueNanos = due,
                presentedNanos = target,
                targetIntervalNanos = EngineMath.targetIntervalNanos(90f),
                toleranceNanos = tolerance,
            )
        }
        // 120Hz で 90fps: 1 vsync と 2 vsync を混ぜて 120 フレームで約 160 vsync。
        assertTrue(steps.all { it == 1L || it == 2L })
        assertTrue(totalSteps in 156L..164L)
    }

    @Test
    fun presentationDueResyncsAfterDroppedFrames() {
        val interval = EngineMath.targetIntervalNanos(60f)
        val due = 1_000_000_000L
        val onTime = EngineMath.nextPresentationDue(
            dueNanos = due,
            presentedNanos = due + 100_000L,
            targetIntervalNanos = interval,
        )
        assertEquals(due + interval, onTime)
        val late = EngineMath.nextPresentationDue(
            dueNanos = due,
            presentedNanos = due + interval * 2,
            targetIntervalNanos = interval,
        )
        assertEquals(due + interval * 3, late)
    }

    @Test
    fun nanosToUptimeMillisFloorsAndHandlesPast() {
        val nowUptime = 10_000L
        val nowNanos = 50_000_000_000L
        assertEquals(10_015L, EngineMath.nanosToUptimeMillis(nowUptime, nowNanos, nowNanos + 15_999_999L))
        assertEquals(10_000L, EngineMath.nanosToUptimeMillis(nowUptime, nowNanos, nowNanos - 1L))
        assertEquals(10_000L, EngineMath.nanosToUptimeMillis(nowUptime, nowNanos, nowNanos))
    }

    @Test
    fun drainBudgetIsQuarterVsyncCappedAtTwoMilliseconds() {
        // 60Hz / 120Hz は 1/4 が 2ms を超えるので上限の 2ms。
        assertEquals(2_000_000L, EngineMath.drainBudgetNanos(EngineMath.vsyncPeriodNanos(60f)))
        assertEquals(2_000_000L, EngineMath.drainBudgetNanos(EngineMath.vsyncPeriodNanos(120f)))
        // 240Hz (4_166_666ns) の 1/4。
        assertEquals(1_041_666L, EngineMath.drainBudgetNanos(EngineMath.vsyncPeriodNanos(240f)))
        assertEquals(1_000_000L, EngineMath.drainBudgetNanos(4_000_000L))
        // vsync 周期が不明なら 2ms。
        assertEquals(2_000_000L, EngineMath.drainBudgetNanos(0L))
        assertEquals(2_000_000L, EngineMath.drainBudgetNanos(-1L))
    }

    @Test
    fun divisorPacingKeepsIntegerVsyncIntervalsEvenOnRealPeriod() {
        val period = 8_353_333L
        var lastDrawn = EngineMath.NO_PREVIOUS_FRAME_NANOS
        val drawn = mutableListOf<Long>()
        var index = 0L
        repeat(120) {
            val frameTime = index * period
            if (EngineMath.shouldDrawFrame(
                    lastDrawn,
                    frameTime,
                    targetIntervalNanos = period * 2,
                )
            ) {
                lastDrawn = frameTime
                drawn += index
            }
            index++
        }
        val steps = drawn.zipWithNext { a, b -> b - a }
        assertEquals(60, drawn.size)
        assertTrue(steps.all { it == 2L })
    }

    @Test
    fun vsyncAlignedIntervalFollowsCurrentDisplayMode() {
        val p120 = 8_353_000L // XIG05 の実測 120Hz 周期
        val p60 = 16_666_667L
        // 120Hz のまま: 60fps は 2 vsync、30fps は 4 vsync、120fps は 1 vsync。
        assertEquals(p120 * 2, EngineMath.vsyncAlignedIntervalNanos(60f, p120))
        assertEquals(p120 * 4, EngineMath.vsyncAlignedIntervalNanos(30f, p120))
        assertEquals(p120, EngineMath.vsyncAlignedIntervalNanos(120f, p120))
        // setFrameRate(60) で画面が 60Hz に下がっても 60fps のまま (30fps に落ちない)。
        assertEquals(p60, EngineMath.vsyncAlignedIntervalNanos(60f, p60))
        assertEquals(p60 * 2, EngineMath.vsyncAlignedIntervalNanos(30f, p60))
        // 画面より高い fps は 1 vsync に丸める。
        assertEquals(p60, EngineMath.vsyncAlignedIntervalNanos(120f, p60))
        // 90Hz パネルの 30fps (1/3) は 3 vsync。
        assertEquals(11_111_111L * 3, EngineMath.vsyncAlignedIntervalNanos(30f, 11_111_111L))
    }
}
