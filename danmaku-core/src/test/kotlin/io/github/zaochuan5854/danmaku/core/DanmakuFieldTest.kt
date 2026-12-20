package io.github.zaochuan5854.danmaku.core

import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DanmakuFieldTest {

    private val defaultConfig = FieldConfig(
        widthPx = 1000f,
        heightPx = 500f,
        durationSec = 4.0,
    )

    private fun yOf(field: DanmakuField, nowSec: Double, slot: Int): Float {
        var y = Float.NaN
        field.forEachActive(nowSec) { s, _, sy ->
            if (s == slot) y = sy
        }
        return y
    }

    private fun xOf(field: DanmakuField, nowSec: Double, slot: Int): Float {
        var x = Float.NaN
        field.forEachActive(nowSec) { s, sx, _ ->
            if (s == slot) x = sx
        }
        return x
    }

    @Test
    fun emptyFieldPlacesAtTopAndCoordinatesMatchFormula() {
        val field = DanmakuField(4, defaultConfig)
        val slot = field.place(1.0, 100f, 50f)
        assertEquals(0, slot)
        assertEquals(1, field.activeCount)

        var count = 0
        field.forEachActive(1.0) { s, x, y ->
            count++
            assertEquals(slot, s)
            assertEquals(1000f, x, 1e-3f)
            assertEquals(0f, y, 1e-4f)
        }
        assertEquals(1, count)

        // v = (W + w) / D = (1000 + 100) / 4 = 275
        val expectedX = 1000.0 - 275.0 * 0.5
        var xAt = Float.NaN
        var yAt = Float.NaN
        field.forEachActive(1.5) { _, x, y ->
            xAt = x
            yAt = y
        }
        assertEquals(expectedX.toFloat(), xAt, 1e-3f)
        assertEquals(0f, yAt, 1e-4f)
        field.checkInvariants()
    }

    @Test
    fun twoSimultaneousCommentsArePlacedWithoutVerticalOverlap() {
        val field = DanmakuField(4, defaultConfig)
        val s0 = field.place(0.0, 100f, 50f)
        val s1 = field.place(0.0, 100f, 50f)
        assertNotNull(s0)
        assertNotNull(s1)
        assertNotEquals(s0, s1)
        assertEquals(2, field.activeCount)

        val y0 = yOf(field, 0.0, s0!!)
        val y1 = yOf(field, 0.0, s1!!)
        assertEquals(0f, y0, 1e-4f)
        // 高さ 50 の候補は 0, 12.5, 25, 37.5, 50。重なり 0 になる最初の位置は y=50。
        assertEquals(50f, y1, 1e-4f)
        field.checkInvariants()
    }

    @Test
    fun heightTallerThanFieldIsPlacedAtTop() {
        val field = DanmakuField(4, FieldConfig(1000f, 100f, 4.0))
        val s0 = field.place(0.0, 100f, 150f)!!
        val s1 = field.place(0.0, 100f, 120f)!!
        assertEquals(0f, yOf(field, 0.0, s0), 1e-4f)
        assertEquals(0f, yOf(field, 0.0, s1), 1e-4f)
        assertEquals(2, field.activeCount)
        field.checkInvariants()
    }

    @Test
    fun whenFieldIsFullCommentOverlapsAtMinimumCostPosition() {
        val config = FieldConfig(widthPx = 1000f, heightPx = 30f, durationSec = 4.0)
        val field = DanmakuField(4, config)
        val a = field.place(0.0, 100f, 20f)!!
        val b = field.place(0.0, 100f, 20f)!!
        assertEquals(0f, yOf(field, 0.0, a), 1e-4f)

        // 候補は 0, 5, 10。A[0,20] との縦の重なりは 20, 15, 10 なので
        // コスト 1.0, 0.75, 0.5 のうち最小の y=10 を選ぶ。
        assertEquals(10f, yOf(field, 0.0, b), 1e-4f)

        // さらに重ねる場合: どの候補も A と B の重なり量の合計が 20 で同点。
        // TOP なら最小の y=0 を選ぶ。
        val c = field.place(0.0, 100f, 20f)!!
        assertEquals(0f, yOf(field, 0.0, c), 1e-4f)
        field.checkInvariants()
    }

    @Test
    fun tieBreakTopChoosesSmallestY() {
        val config = FieldConfig(widthPx = 1000f, heightPx = 40f, durationSec = 4.0)
        val field = DanmakuField(5, config)
        val a = field.place(0.0, 100f, 20f)!!
        assertEquals(0f, yOf(field, 0.0, a), 1e-4f)
        val b = field.place(0.0, 100f, 20f)!!
        assertEquals(20f, yOf(field, 0.0, b), 1e-4f)

        // A[0,20] と B[20,40] がある状態で C[?, ?+20] を置くと、
        // どの候補 (0,5,10,15,20) でも A との重なり + B との重なり = 20 で同点。
        val c = field.place(0.0, 100f, 20f)!!
        assertEquals(0f, yOf(field, 0.0, c), 1e-4f)
        field.checkInvariants()
    }

    @Test
    fun tieBreakRandomChoosesAmongTiedCandidates() {
        val baseConfig = FieldConfig(widthPx = 1000f, heightPx = 40f, durationSec = 4.0)
        val candidates = floatArrayOf(0f, 5f, 10f, 15f, 20f)
        val seen = mutableSetOf<Int>()

        for (seed in 0 until 40) {
            val field = DanmakuField(5, baseConfig, Random(1000L + seed))
            field.place(0.0, 100f, 20f)
            field.place(0.0, 100f, 20f)
            field.updateConfig(baseConfig.copy(tieBreak = TieBreak.RANDOM))
            val c = field.place(0.0, 100f, 20f)!!
            val y = yOf(field, 0.0, c)
            val k = (y / 5f).roundToInt()
            assertTrue(k in 0..4, "unexpected y=$y")
            assertTrue(abs(y - candidates[k]) < 1e-3f, "unexpected y=$y")
            seen.add(k)
            field.checkInvariants()
        }
        assertTrue(seen.size >= 2, "RANDOM tie break always chose the same y: $seen")
    }

    @Test
    fun capacityFullDropsArrivalWithoutEvictingActiveComments() {
        val field = DanmakuField(2, defaultConfig)
        val evicted = mutableListOf<Int>()
        field.onEvicted = { evicted.add(it) }

        val s0 = field.place(0.0, 100f, 50f)!!
        val s1 = field.place(0.0, 100f, 50f)!!
        val x0Before = xOf(field, 1.0, s0)
        assertNull(field.place(1.0, 120f, 60f))
        assertEquals(2, field.activeCount)
        assertTrue(evicted.isEmpty())
        assertEquals(x0Before, xOf(field, 1.0, s0), 1e-4f)

        var count = 0
        field.forEachActive(1.0) { _, _, _ -> count++ }
        assertEquals(2, count)
        assertNotNull(s1)
        field.checkInvariants()
    }

    @Test
    fun expiredCommentsAreEvictedAndSlotsAreReusable() {
        val field = DanmakuField(2, defaultConfig)
        val a = field.place(0.0, 100f, 50f)!!
        val b = field.place(0.0, 100f, 50f)!!

        val removed = mutableListOf<Int>()
        field.evictExpired(3.999, onEvicted = { removed.add(it) })
        assertTrue(removed.isEmpty())
        assertEquals(2, field.activeCount)

        field.evictExpired(4.0, onEvicted = { removed.add(it) })
        assertEquals(2, removed.size)
        assertEquals(setOf(a, b), removed.toSet())
        assertEquals(0, field.activeCount)

        var count = 0
        field.forEachActive(4.0) { _, _, _ -> count++ }
        assertEquals(0, count)

        val reused = field.place(4.0, 100f, 50f)
        assertNotNull(reused)
        assertTrue(reused!! in 0 until 2)
        assertEquals(1, field.activeCount)
        field.checkInvariants()
    }

    @Test
    fun placeEvictsExpiredCommentsAndNotifiesRegisteredListener() {
        val evicted = mutableListOf<Int>()
        val field = DanmakuField(
            capacity = 1,
            config = defaultConfig,
            onEvicted = { evicted.add(it) },
        )
        val s0 = field.place(0.0, 100f, 50f)!!
        assertEquals(0, s0)

        // 期限前は容量超過で捨てる。
        assertNull(field.place(3.5, 120f, 40f))
        assertTrue(evicted.isEmpty())
        assertEquals(1, field.activeCount)

        // 期限ちょうど (t=4.0) では place 内部で除去され、通知された上で新しいコメントが置ける。
        val s1 = field.place(4.0, 120f, 40f)
        assertNotNull(s1)
        assertEquals(listOf(s0), evicted)
        assertEquals(1, field.activeCount)
        field.checkInvariants()
    }

    @Test
    fun clearRemovesAllCommentsAndNotifiesEverySlot() {
        val field = DanmakuField(4, defaultConfig)
        val registered = mutableListOf<Int>()
        field.onEvicted = { registered.add(it) }
        val s0 = field.place(0.0, 100f, 50f)!!
        val s1 = field.place(0.5, 100f, 50f)!!
        val s2 = field.place(1.0, 100f, 50f)!!

        val cleared = mutableListOf<Int>()
        field.clear { cleared.add(it) }
        assertEquals(3, cleared.size)
        assertEquals(setOf(s0, s1, s2), cleared.toSet())
        assertEquals(3, registered.size)
        assertEquals(cleared.toSet(), registered.toSet())
        assertEquals(0, field.activeCount)

        var count = 0
        field.forEachActive(1.0) { _, _, _ -> count++ }
        assertEquals(0, count)
        field.checkInvariants()

        val reused = field.place(1.0, 100f, 50f)
        assertNotNull(reused)
        assertEquals(1, field.activeCount)
        field.checkInvariants()
    }

    @Test
    fun forEachActiveMatchesFormulaForMultipleComments() {
        val config = FieldConfig(widthPx = 1200f, heightPx = 500f, durationSec = 5.0)
        val field = DanmakuField(5, config)
        val a = field.place(0.0, 200f, 40f)!!
        val b = field.place(1.2, 350f, 55f)!!
        assertEquals(0f, yOf(field, 1.2, a), 1e-4f)

        val vA = (1200.0 + 200.0) / 5.0 // 280
        val vB = (1200.0 + 350.0) / 5.0 // 310
        val now = 2.5
        val expectedXA = 1200.0 - vA * (now - 0.0) // 500
        val expectedXB = 1200.0 - vB * (now - 1.2) // 797

        var count = 0
        field.forEachActive(now) { slot, x, y ->
            count++
            when (slot) {
                a -> {
                    assertEquals(expectedXA.toFloat(), x, 1e-2f)
                    assertEquals(0f, y, 1e-4f)
                }
                b -> {
                    assertEquals(expectedXB.toFloat(), x, 1e-2f)
                    assertTrue(y >= 0f)
                }
                else -> throw AssertionError("unexpected slot $slot")
            }
        }
        assertEquals(2, count)
        field.checkInvariants()
    }

    @Test
    fun updateConfigKeepsExistingCommentsUnchanged() {
        val cfg1 = FieldConfig(widthPx = 1000f, heightPx = 500f, durationSec = 4.0)
        val cfg2 = FieldConfig(
            widthPx = 800f,
            heightPx = 400f,
            durationSec = 2.0,
            binHeightPx = 10f,
            tieBreak = TieBreak.RANDOM,
        )
        val field = DanmakuField(4, cfg1)
        val a = field.place(0.0, 100f, 50f)!!
        assertEquals(0f, yOf(field, 1.0, a), 1e-4f)
        // A の x(1.0) = 1000 - 275 * 1.0 = 725
        assertEquals(725f, xOf(field, 1.0, a), 1e-2f)

        val evicted = mutableListOf<Int>()
        field.onEvicted = { evicted.add(it) }
        field.updateConfig(cfg2)
        field.checkInvariants()

        // 設定変更後も既存コメントの座標は変わらない。
        assertEquals(725f, xOf(field, 1.0, a), 1e-2f)
        assertEquals(0f, yOf(field, 1.0, a), 1e-4f)

        val b = field.place(1.0, 100f, 50f)!!
        // B は新しい W=800, D=2 を使う: v = (800 + 100) / 2 = 450
        assertEquals(800f, xOf(field, 1.0, b), 1e-2f)
        assertEquals(800f - 450f * 0.5f, xOf(field, 1.5, b), 1e-2f)
        // A は古い W=1000, v=275 のまま: x(1.5) = 1000 - 275 * 1.5 = 587.5
        assertEquals(587.5f, xOf(field, 1.5, a), 1e-2f)

        // B の終了時刻は 1.0 + 2.0 = 3.0、A の終了時刻は 0.0 + 4.0 = 4.0 のまま。
        field.evictExpired(3.0)
        assertEquals(listOf(b), evicted)
        assertEquals(1, field.activeCount)
        // A の x(3.0) = 1000 - 275 * 3.0 = 175.0 (古い W, v のまま)
        assertEquals(175f, xOf(field, 3.0, a), 1e-2f)
        field.checkInvariants()
    }
}
