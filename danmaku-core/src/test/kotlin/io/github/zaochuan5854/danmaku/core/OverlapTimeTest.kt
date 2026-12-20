package io.github.zaochuan5854.danmaku.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OverlapTimeTest {

    @Test
    fun sameSpeedCommentsOverlapForWholeSharedWindow() {
        // A: t=0, W=1000, D=4, w=100 -> v=275。B: t=1.2 ではなく 0.2 開始、同じ速さ。
        // d(t) = 55 (定数) で -100 < 55 < 100 なので [0.2, min(4.0, 4.2)] 全体で重なる。
        val result = overlapDurationSec(
            startA = 0.0, xAAtStart = 1000.0, speedA = 275.0, widthA = 100.0, endA = 4.0,
            startB = 0.2, xBAtStart = 1000.0, speedB = 275.0, widthB = 100.0, endB = 4.2,
        )
        assertEquals(3.8, result, 1e-9)
    }

    @Test
    fun sameSpeedCommentsDoNotOverlapWhenTooFarApart() {
        // d(t) = 275 (定数) >= widthA=100 なので重ならない。
        val result = overlapDurationSec(
            startA = 0.0, xAAtStart = 1000.0, speedA = 275.0, widthA = 100.0, endA = 4.0,
            startB = 1.0, xBAtStart = 1000.0, speedB = 275.0, widthB = 100.0, endB = 5.0,
        )
        assertEquals(0.0, result, 1e-12)
    }

    @Test
    fun sameSpeedBoundaryTouchIsNotOverlap() {
        // d = widthA ちょうど (接しているだけ) は重なりではない。
        assertEquals(0.0, overlapDurationSec(0.0, 100.0, 100.0, 100.0, 0.0, 3.0), 1e-12)
        // d = -widthB ちょうども重なりではない。
        assertEquals(0.0, overlapDurationSec(0.0, -100.0, 100.0, 100.0, 0.0, 3.0), 1e-12)
        // 条件を満たす定数なら全区間。
        assertEquals(3.0, overlapDurationSec(0.0, 0.0, 100.0, 100.0, 0.0, 3.0), 1e-12)
    }

    @Test
    fun laterFasterCommentCatchesUp() {
        // A: t=0, v=275, w=100, e=4。B: t=1, v=400, w=600, e=5。
        // d(t) = 400 - 125t。100 < d まで追いつくのは t=2.4。
        // 区間 [1, min(4, 5)] との交差は [2.4, 4] で長さ 1.6。
        val result = overlapDurationSec(
            startA = 0.0, xAAtStart = 1000.0, speedA = 275.0, widthA = 100.0, endA = 4.0,
            startB = 1.0, xBAtStart = 1000.0, speedB = 400.0, widthB = 600.0, endB = 5.0,
        )
        assertEquals(1.6, result, 1e-9)
    }

    @Test
    fun laterFasterCommentDoesNotCatchUpBeforeAEnds() {
        // A: t=0, v=275, w=100, e=4。B: t=1, v=287.5, w=150, e=5。
        // d(t) = 287.5 - 12.5t が 100 未満になるのは t > 15 だが A は t=4 で終わる。
        val result = overlapDurationSec(
            startA = 0.0, xAAtStart = 1000.0, speedA = 275.0, widthA = 100.0, endA = 4.0,
            startB = 1.0, xBAtStart = 1000.0, speedB = 287.5, widthB = 150.0, endB = 5.0,
        )
        assertEquals(0.0, result, 1e-12)
    }

    @Test
    fun laterSlowerCommentNeverCatchesUp() {
        // A: t=0, v=275, w=100, e=4。B: t=1, v=262.5, w=50, e=5。
        // 開始時点で d=275 > widthA=100、B の方が遅いので d は増える一方。
        val result = overlapDurationSec(
            startA = 0.0, xAAtStart = 1000.0, speedA = 275.0, widthA = 100.0, endA = 4.0,
            startB = 1.0, xBAtStart = 1000.0, speedB = 262.5, widthB = 50.0, endB = 5.0,
        )
        assertEquals(0.0, result, 1e-12)
    }

    @Test
    fun overlapAtStart() {
        // A: t=0, v=275, w=100, e=4。B: t=0.1, v=400, w=600, e=4.1。
        // 開始時点で d=27.5 で既に重なっており、A が終わる t=4 まで重なり続ける。
        val result = overlapDurationSec(
            startA = 0.0, xAAtStart = 1000.0, speedA = 275.0, widthA = 100.0, endA = 4.0,
            startB = 0.1, xBAtStart = 1000.0, speedB = 400.0, widthB = 600.0, endB = 4.1,
        )
        assertEquals(3.9, result, 1e-9)
    }

    @Test
    fun directLinearFunctionMatchesExpectedInterval() {
        // d(t) = 400 - 125t、-600 < d < 100 は 2.4 < t < 8.0。
        // [0.1, 4.0] との交差は [2.4, 4.0] で 1.6。
        val result = overlapDurationSec(
            dSlope = -125.0,
            dIntercept = 400.0,
            widthA = 100.0,
            widthB = 600.0,
            fromSec = 0.1,
            toSec = 4.0,
        )
        assertEquals(1.6, result, 1e-9)
    }

    @Test
    fun noOverlapWhenActiveWindowsDoNotIntersect() {
        val result = overlapDurationSec(
            startA = 0.0, xAAtStart = 1000.0, speedA = 275.0, widthA = 100.0, endA = 1.0,
            startB = 2.0, xBAtStart = 1000.0, speedB = 275.0, widthB = 100.0, endB = 6.0,
        )
        assertEquals(0.0, result, 1e-12)
    }
}
