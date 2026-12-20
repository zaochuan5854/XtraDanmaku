package io.github.zaochuan5854.danmaku.core

import java.util.Locale
import java.util.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DanmakuFieldPerformanceTest {

    @Test
    fun placingWith300ActiveCommentsIsFast() {
        val capacity = 300
        val config = FieldConfig(
            widthPx = 1220f,
            heightPx = 2400f,
            durationSec = 4.0,
            binHeightPx = 8f,
            tieBreak = TieBreak.TOP,
        )
        val rnd = Random(123456L)
        val field = DanmakuField(capacity, config, Random(654321L))

        fun nextWidth(): Float = 90f + rnd.nextInt(400)
        fun nextHeight(): Float = 48f + rnd.nextInt(33)

        // 到着間隔を D / capacity にして、定期的に 1 件ずつ期限切れになる状態を作る。
        val dt = config.durationSec / capacity
        var now = -config.durationSec + dt
        repeat(capacity) {
            assertNotNull(field.place(now, nextWidth(), nextHeight()))
            now += dt
        }
        now = 0.0
        assertEquals(capacity, field.activeCount)

        // JIT を温める。
        repeat(2000) {
            now += dt
            field.evictExpired(now)
            field.place(now, nextWidth(), nextHeight())
        }

        var successes = 0
        var activeSum = 0L
        var placeNanos = 0L
        val loopStart = System.nanoTime()
        repeat(10000) {
            now += dt
            field.evictExpired(now)
            val t0 = System.nanoTime()
            val slot = field.place(now, nextWidth(), nextHeight())
            placeNanos += System.nanoTime() - t0
            if (slot != null) successes++
            activeSum += field.activeCount
        }
        val loopNanos = System.nanoTime() - loopStart

        val avgPlaceUs = placeNanos / 10000.0 / 1000.0
        val avgLoopUs = loopNanos / 10000.0 / 1000.0
        val avgActive = activeSum / 10000.0
        println(
            String.format(
                Locale.US,
                "DanmakuField performance: avg place = %.2f us, avg iter(with evictExpired) = %.2f us, " +
                    "avg active = %.1f, success = %d/10000",
                avgPlaceUs,
                avgLoopUs,
                avgActive,
                successes,
            ),
        )

        assertTrue(avgPlaceUs < 200.0, "place is too slow: ${avgPlaceUs}us")
        assertTrue(avgActive > 250.0, "active count was not maintained near 300: $avgActive")
        assertTrue(successes > 9000, "too many rejected placements: $successes/10000")
        field.checkInvariants()
    }
}
