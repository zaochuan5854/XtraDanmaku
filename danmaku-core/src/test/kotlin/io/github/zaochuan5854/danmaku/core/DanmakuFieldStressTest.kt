package io.github.zaochuan5854.danmaku.core

import java.util.Random
import kotlin.math.abs
import kotlin.math.round
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DanmakuFieldStressTest {

    private class Model(
        val startSec: Double,
        val startX: Double,
        val speed: Double,
        val height: Float,
        val y: Float,
        val endSec: Double,
    ) {
        fun xAt(nowSec: Double): Float =
            (startX - speed * (nowSec - startSec)).toFloat()
    }

    @Test
    fun randomizedSimulationKeepsInternalStateConsistent() {
        val capacity = 64
        val rng = Random(20261215L)
        var config = FieldConfig(
            widthPx = 1080f,
            heightPx = 600f,
            durationSec = 4.0,
            binHeightPx = 8f,
            tieBreak = TieBreak.RANDOM,
        )
        val field = DanmakuField(capacity, config, Random(987654321L))
        val models = arrayOfNulls<Model>(capacity)
        val evictedSlots = ArrayList<Int>()
        field.onEvicted = { evictedSlots.add(it) }

        var modelCount = 0
        var now = 0.0
        var placed = 0
        var rejected = 0
        var evictedTotal = 0

        fun drainEvictions() {
            for (slot in evictedSlots) {
                val model = models[slot]
                assertNotNull(model, "evicted slot $slot was not modeled active")
                models[slot] = null
                modelCount--
                evictedTotal++
            }
            evictedSlots.clear()
        }

        fun scanAndVerify(expectedNewSlot: Int?): Pair<Float, Float> {
            var newX = Float.NaN
            var newY = Float.NaN
            var seenCount = 0
            val seenSlots = HashSet<Int>()
            field.forEachActive(now) { slot, x, y ->
                seenCount++
                assertTrue(seenSlots.add(slot), "duplicate slot $slot in forEachActive")
                if (slot == expectedNewSlot) {
                    newX = x
                    newY = y
                } else {
                    val model = models[slot]
                        ?: throw AssertionError("forEachActive returned unmodeled slot $slot")
                    assertEquals(model.y, y, 1e-4f, "y mismatch for slot $slot")
                    assertEquals(model.xAt(now), x, 1e-3f, "x mismatch for slot $slot")
                }
            }
            val expectedCount = modelCount + if (expectedNewSlot != null) 1 else 0
            assertEquals(expectedCount, seenCount, "forEachActive count mismatch")
            return newX to newY
        }

        repeat(3000) { step ->
            now += rng.nextDouble() * 0.10
            if (step % 113 == 0) {
                now += rng.nextDouble() * 5.0
            }

            field.evictExpired(now)
            drainEvictions()
            for (slot in 0 until capacity) {
                val model = models[slot]
                if (model != null) {
                    assertTrue(model.endSec > now, "expired slot $slot still active")
                }
            }
            assertEquals(modelCount, field.activeCount)

            if (step % 701 == 700) {
                val beforeClear = modelCount
                field.clear()
                assertEquals(beforeClear, evictedSlots.size)
                drainEvictions()
                assertEquals(0, modelCount)
                assertEquals(0, field.activeCount)
                field.checkInvariants()
            }

            if (step % 197 == 196) {
                config = FieldConfig(
                    widthPx = 720f + rng.nextInt(800),
                    heightPx = 300f + rng.nextInt(500),
                    durationSec = 1.5 + rng.nextDouble() * 5.0,
                    binHeightPx = if (rng.nextBoolean()) 8f else 12f,
                    tieBreak = if (rng.nextBoolean()) TieBreak.TOP else TieBreak.RANDOM,
                )
                field.updateConfig(config)
                field.checkInvariants()
            }

            val width = 60f + rng.nextInt(440)
            val height = if (step % 211 == 0) {
                config.heightPx * (1.1f + rng.nextFloat())
            } else {
                24f + rng.nextInt(64)
            }

            val slot = field.place(now, width, height)
            drainEvictions()

            if (slot == null) {
                // 期限切れを除いた後に容量いっぱいだった場合のみ null。
                assertEquals(capacity, modelCount)
                assertEquals(capacity, field.activeCount)
                scanAndVerify(null)
                rejected++
            } else {
                assertTrue(slot in 0 until capacity)
                assertNull(models[slot], "place returned slot $slot which is still active")

                val (newX, newY) = scanAndVerify(slot)
                storeNewModel(slot, newX, newY, width, height, now, config, models)
                modelCount++
                placed++
                assertEquals(modelCount, field.activeCount)
            }

            field.checkInvariants()
            assertTrue(modelCount <= capacity)
        }

        // 残っているコメントをすべて期限切れにして除去し、取りこぼしがないことを確認する。
        now += 20.0
        field.evictExpired(now)
        drainEvictions()
        assertEquals(0, modelCount)
        assertEquals(0, field.activeCount)
        field.checkInvariants()
        assertEquals(placed, evictedTotal)
        assertEquals(placed + rejected, 3000)
        assertTrue(placed > 500, "too few placements: $placed")
        assertTrue(rejected > 0, "expected some rejections at capacity")
    }

    private fun storeNewModel(
        slot: Int,
        newX: Float,
        newY: Float,
        width: Float,
        height: Float,
        now: Double,
        config: FieldConfig,
        models: Array<Model?>,
    ) {
        val W = config.widthPx.toDouble()
        val D = config.durationSec
        val speed = (W + width.toDouble()) / D

        assertEquals(W.toFloat(), newX, 1e-2f, "new comment must start at x=W")
        assertTrue(newX.isFinite() && newY.isFinite())
        if (height > config.heightPx || height <= 0f) {
            assertEquals(0f, newY, 1e-4f, "tall comment must be placed at y=0")
        } else {
            assertTrue(newY >= 0f, "negative y: $newY")
            assertTrue(newY + height <= config.heightPx + 1e-3f, "y+h exceeds H: $newY+$height")
            val stepY = height / 4f
            val k = newY / stepY
            assertTrue(abs(k - round(k)) < 1e-2f, "y=$newY is not a multiple of h/4=$stepY")
        }
        models[slot] = Model(
            startSec = now,
            startX = W,
            speed = speed,
            height = height,
            y = newY,
            endSec = now + D,
        )
    }
}
