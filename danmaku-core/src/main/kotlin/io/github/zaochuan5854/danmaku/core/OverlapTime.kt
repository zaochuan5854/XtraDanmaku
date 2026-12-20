package io.github.zaochuan5854.danmaku.core

/**
 * 左端の差 d(t) = x_B(t) - x_A(t) = dSlope * t + dIntercept で表される
 * 2 つのコメントの横方向の重なり時間 (秒) を解析的に求める。
 *
 * 横方向に重なる条件は -widthB < d(t) < widthA。
 * この条件を満たす区間と [fromSec, toSec] の交差の長さを返す。
 *
 * dSlope == 0.0 (同じ速さ) のときは d が定数なので、条件を満たせば
 * 区間全体の長さを、満たさなければ 0 を返す。
 */
fun overlapDurationSec(
    dSlope: Double,
    dIntercept: Double,
    widthA: Double,
    widthB: Double,
    fromSec: Double,
    toSec: Double,
): Double {
    if (toSec <= fromSec) return 0.0

    if (dSlope == 0.0) {
        return if (dIntercept > -widthB && dIntercept < widthA) {
            toSec - fromSec
        } else {
            0.0
        }
    }

    val t1 = (-widthB - dIntercept) / dSlope
    val t2 = (widthA - dIntercept) / dSlope
    val lo = if (t1 < t2) t1 else t2
    val hi = if (t1 < t2) t2 else t1

    val start = if (fromSec > lo) fromSec else lo
    val end = if (toSec < hi) toSec else hi
    return if (end > start) end - start else 0.0
}

/**
 * A, B の運動から横方向の重なり時間 (秒) を求める。
 *
 * x_A(t) = xAAtStart - speedA * (t - startA)
 * x_B(t) = xBAtStart - speedB * (t - startB)
 * 重なりを調べる区間は [startB, min(endA, endB)]。
 */
fun overlapDurationSec(
    startA: Double,
    xAAtStart: Double,
    speedA: Double,
    widthA: Double,
    endA: Double,
    startB: Double,
    xBAtStart: Double,
    speedB: Double,
    widthB: Double,
    endB: Double,
): Double {
    val from = startB
    val to = if (endA < endB) endA else endB
    if (to <= from) return 0.0

    // x_B(t) - x_A(t) = (speedA - speedB) * t
    //                   + (xBAtStart - xAAtStart + speedB * startB - speedA * startA)
    val dSlope = speedA - speedB
    val dIntercept = xBAtStart - xAAtStart + speedB * startB - speedA * startA
    return overlapDurationSec(dSlope, dIntercept, widthA, widthB, from, to)
}
