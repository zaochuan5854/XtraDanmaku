package io.github.zaochuan5854.danmaku.core

import java.util.Random
import kotlin.math.ceil
import kotlin.math.floor

/**
 * コメントの縦位置の配置計算とアクティブコメントの管理を行う。
 *
 * 状態は描画スレッドだけが所有する想定で、ロックは持たない。
 * place / evictExpired / forEachActive は定常状態でメモリ確保をしない
 * (ビンの容量が足りなくなったときの一時的な拡張を除く)。
 *
 * @param capacity 最大同時表示数。スロット番号は 0 until capacity。
 * @param config 配置計算の設定。
 * @param random TieBreak.RANDOM の同点選択に使う乱数。
 * @param onEvicted スロットが除去されたときの通知先。place 内部の期限切れ除去、
 *   [evictExpired]、[clear] のすべてで呼ばれる。呼び出し側が
 *   [evictExpired] や [clear] に個別のコールバックも渡した場合は両方が呼ばれる。
 */
class DanmakuField(
    private val capacity: Int,
    config: FieldConfig,
    private val random: Random = Random(),
    var onEvicted: ((slot: Int) -> Unit)? = null,
) {
    private var config: FieldConfig = config

    // Structure of Arrays: スロットごとの状態。
    private val active = BooleanArray(capacity)
    private val startSecArr = DoubleArray(capacity)
    private val endSecArr = DoubleArray(capacity)
    private val startXArr = DoubleArray(capacity)
    private val speedArr = DoubleArray(capacity)
    private val widthArr = FloatArray(capacity)
    private val heightArr = FloatArray(capacity)
    private val yArr = FloatArray(capacity)

    private var activeCountInternal = 0

    /** 現在アクティブなコメント数。 */
    val activeCount: Int
        get() = activeCountInternal

    // 配置済みスロットの動き。x(t) = startX − speed × (t − startSec)。
    // アクティブでないスロットの値は意味を持たない。描画側が自分で x を計算するために使う。

    /** [slot] の配置時刻 (place に渡した nowSec)。 */
    fun startSecOf(slot: Int): Double = startSecArr[slot]

    /** [slot] の配置時の左端 x (配置時のフィールド幅 W)。 */
    fun startXOf(slot: Int): Double = startXArr[slot]

    /** [slot] の速さ (px/秒、左向きを正)。 */
    fun speedOf(slot: Int): Double = speedArr[slot]

    /** [slot] の上端 y。 */
    fun yOf(slot: Int): Float = yArr[slot]

    // 空きスロットのスタック。pop すると 0, 1, 2, ... の順に使う。
    private val freeSlots = IntArray(capacity) { capacity - 1 - it }
    private var freeCount = capacity

    // 終了時刻の最小ヒープ (スロット番号を保持し、endSecArr で比較する)。
    private val heap = IntArray(capacity)
    private var heapSize = 0

    // 縦方向のビンによる空間インデックス。
    private var binHeightPx: Double = config.binHeightPx.toDouble()
    private var binCount: Int = computeBinCount(config)
    private var bins: Array<IntArray> = Array(binCount) { IntArray(INITIAL_BIN_CAPACITY) }
    private var binSizes = IntArray(binCount)

    // 1 回の place 内でのコスト計算用の世代番号とキャッシュ。
    // seenStampArr: 同じ候補で同じコメントを二重に数えないための世代番号。
    private val seenStampArr = IntArray(capacity)
    private var candidateStamp = 0
    // weightStampArr / weightArr: 新コメント B に対する A ごとの
    // (T_AB / D) / h_B を 1 回の place につき 1 度だけ計算して使い回す。
    private val weightStampArr = IntArray(capacity)
    private val weightArr = DoubleArray(capacity)
    private var placeStamp = 0

    init {
        require(capacity > 0) { "capacity must be positive: $capacity" }
    }

    /**
     * 現在時刻 nowSec に幅 width・高さ height のコメントを配置し、スロット番号を返す。
     * 期限切れのコメントを除去してもなおアクティブ数が capacity に達している場合は
     * 配置せず null を返す (到着したコメントを捨てる)。
     */
    fun place(nowSec: Double, width: Float, height: Float): Int? {
        require(width.isFinite() && width >= 0f) {
            "width must be finite and non-negative: $width"
        }
        require(height.isFinite() && height >= 0f) {
            "height must be finite and non-negative: $height"
        }

        evictExpiredInternal(nowSec, null)
        if (activeCountInternal >= capacity) return null

        val cfg = config
        val W = cfg.widthPx.toDouble()
        val H = cfg.heightPx.toDouble()
        val D = cfg.durationSec
        val w = width.toDouble()
        val h = height.toDouble()
        val speedB = (W + w) / D
        val endB = nowSec + D

        val bestY: Float = if (height <= 0f || h > H) {
            0f
        } else {
            findBestY(nowSec, height, W, D, w, h, speedB, endB)
        }

        val slot = freeSlots[--freeCount]
        active[slot] = true
        startSecArr[slot] = nowSec
        endSecArr[slot] = endB
        startXArr[slot] = W
        speedArr[slot] = speedB
        widthArr[slot] = width
        heightArr[slot] = height
        yArr[slot] = bestY
        activeCountInternal++
        addToBins(slot)
        heapPush(slot)
        return slot
    }

    private fun findBestY(
        nowSec: Double,
        height: Float,
        W: Double,
        D: Double,
        w: Double,
        h: Double,
        speedB: Double,
        endB: Double,
    ): Float {
        val heightLimit = config.heightPx
        val isRandom = config.tieBreak == TieBreak.RANDOM

        placeStamp = nextStamp(placeStamp, weightStampArr)

        val step = height * 0.25f
        var bestY = 0f
        var bestCost = Double.POSITIVE_INFINITY
        var tieCount = 0

        var k = 0
        while (true) {
            val candY = k * step
            if (candY + height > heightLimit) break

            candidateStamp = nextStamp(candidateStamp, seenStampArr)
            val stamp = candidateStamp
            val candYDouble = candY.toDouble()
            val candBottom = candYDouble + h

            var cost = 0.0
            val binLo = binIndex(candYDouble)
            val binHi = binIndex(candBottom)
            var b = binLo
            while (b <= binHi) {
                val arr = bins[b]
                val size = binSizes[b]
                var i = 0
                while (i < size) {
                    val slot = arr[i]
                    i++
                    if (seenStampArr[slot] == stamp) continue
                    seenStampArr[slot] = stamp

                    if (weightStampArr[slot] != placeStamp) {
                        weightStampArr[slot] = placeStamp
                        val tAB = overlapDurationSec(
                            startSecArr[slot],
                            startXArr[slot],
                            speedArr[slot],
                            widthArr[slot].toDouble(),
                            endSecArr[slot],
                            nowSec,
                            W,
                            speedB,
                            w,
                            endB,
                        )
                        weightArr[slot] = if (tAB > 0.0) tAB / (D * h) else 0.0
                    }

                    val weight = weightArr[slot]
                    if (weight == 0.0) continue

                    val yA = yArr[slot].toDouble()
                    val top = if (yA > candYDouble) yA else candYDouble
                    val bottomA = yA + heightArr[slot].toDouble()
                    val bottom = if (bottomA < candBottom) bottomA else candBottom
                    val overlapY = bottom - top
                    if (overlapY > 0.0) {
                        cost += weight * overlapY
                    }
                }
                b++
            }

            if (isRandom) {
                if (cost < bestCost - TIE_EPS) {
                    bestCost = cost
                    bestY = candY
                    tieCount = 1
                } else if (cost <= bestCost + TIE_EPS) {
                    if (cost < bestCost) bestCost = cost
                    tieCount++
                    if (random.nextInt(tieCount) == 0) {
                        bestY = candY
                    }
                }
            } else {
                if (cost < bestCost - TIE_EPS) {
                    bestCost = cost
                    bestY = candY
                    if (bestCost <= TIE_EPS) break
                }
            }
            k++
        }
        return bestY
    }

    /**
     * 終了時刻を過ぎたコメントを除去し、除去したスロットごとに通知する。
     */
    fun evictExpired(nowSec: Double, onEvicted: (slot: Int) -> Unit = {}) {
        evictExpiredInternal(nowSec, onEvicted)
    }

    private fun evictExpiredInternal(nowSec: Double, extraCallback: ((Int) -> Unit)?) {
        while (heapSize > 0) {
            val slot = heap[0]
            if (endSecArr[slot] > nowSec) break
            heapPop()
            active[slot] = false
            activeCountInternal--
            removeFromBins(slot)
            freeSlots[freeCount++] = slot
            notifyEvicted(slot, extraCallback)
        }
    }

    /**
     * アクティブなコメントの現在の左端 x と上端 y を渡す。
     * 期限切れの除去は行わないので、必要なら事前に [evictExpired] を呼ぶ。
     */
    fun forEachActive(nowSec: Double, action: (slot: Int, x: Float, y: Float) -> Unit) {
        var slot = 0
        while (slot < capacity) {
            if (active[slot]) {
                val x = (startXArr[slot] - speedArr[slot] * (nowSec - startSecArr[slot])).toFloat()
                action(slot, x, yArr[slot])
            }
            slot++
        }
    }

    /**
     * 設定を更新する。変更後に置くコメントから反映され、既存のコメントは
     * 配置時の W・D・速さ・終了時刻のまま流れきる。
     */
    fun updateConfig(config: FieldConfig) {
        val old = this.config
        this.config = config
        if (old.heightPx != config.heightPx || old.binHeightPx != config.binHeightPx) {
            binHeightPx = config.binHeightPx.toDouble()
            val newBinCount = computeBinCount(config)
            if (newBinCount != binCount) {
                binCount = newBinCount
                bins = Array(binCount) { IntArray(INITIAL_BIN_CAPACITY) }
                binSizes = IntArray(binCount)
            } else {
                binSizes.fill(0)
            }
            var slot = 0
            while (slot < capacity) {
                if (active[slot]) addToBins(slot)
                slot++
            }
        }
    }

    /**
     * 全コメントを除去する (画面回転時などに使う)。
     */
    fun clear(onEvicted: (slot: Int) -> Unit = {}) {
        var slot = 0
        while (slot < capacity) {
            if (active[slot]) {
                active[slot] = false
                activeCountInternal--
                notifyEvicted(slot, onEvicted)
            }
            slot++
        }
        heapSize = 0
        binSizes.fill(0)
        freeCount = capacity
        var i = 0
        while (i < capacity) {
            freeSlots[i] = capacity - 1 - i
            i++
        }
        seenStampArr.fill(0)
        candidateStamp = 0
        weightStampArr.fill(0)
        placeStamp = 0
    }

    private fun notifyEvicted(slot: Int, extraCallback: ((Int) -> Unit)?) {
        if (extraCallback != null) extraCallback.invoke(slot)
        onEvicted?.invoke(slot)
    }

    private fun nextStamp(current: Int, stamps: IntArray): Int {
        if (current == Int.MAX_VALUE) {
            stamps.fill(0)
            return 1
        }
        return current + 1
    }

    // --- 縦方向のビン ---

    private fun binIndex(y: Double): Int {
        val idx = floor(y / binHeightPx).toInt()
        return when {
            idx < 0 -> 0
            idx >= binCount -> binCount - 1
            else -> idx
        }
    }

    private fun addToBins(slot: Int) {
        val top = yArr[slot].toDouble()
        val bottom = top + heightArr[slot].toDouble()
        val lo = binIndex(top)
        val hi = binIndex(bottom)
        var b = lo
        while (b <= hi) {
            var arr = bins[b]
            val size = binSizes[b]
            if (size == arr.size) {
                val newCapacity = if (arr.isEmpty()) INITIAL_BIN_CAPACITY else arr.size * 2
                arr = arr.copyOf(newCapacity)
                bins[b] = arr
            }
            arr[size] = slot
            binSizes[b] = size + 1
            b++
        }
    }

    private fun removeFromBins(slot: Int) {
        val top = yArr[slot].toDouble()
        val bottom = top + heightArr[slot].toDouble()
        val lo = binIndex(top)
        val hi = binIndex(bottom)
        var b = lo
        while (b <= hi) {
            val arr = bins[b]
            var size = binSizes[b]
            var i = 0
            while (i < size) {
                if (arr[i] == slot) {
                    size--
                    arr[i] = arr[size]
                    break
                }
                i++
            }
            binSizes[b] = size
            b++
        }
    }

    // --- 終了時刻の最小ヒープ ---

    private fun heapLess(a: Int, b: Int): Boolean {
        val ea = endSecArr[a]
        val eb = endSecArr[b]
        if (ea != eb) return ea < eb
        return a < b
    }

    private fun heapPush(slot: Int) {
        var i = heapSize
        heapSize = i + 1
        while (i > 0) {
            val parent = (i - 1) ushr 1
            val parentSlot = heap[parent]
            if (!heapLess(slot, parentSlot)) break
            heap[i] = parentSlot
            i = parent
        }
        heap[i] = slot
    }

    private fun heapPop(): Int {
        val root = heap[0]
        val newSize = heapSize - 1
        heapSize = newSize
        if (newSize > 0) {
            val last = heap[newSize]
            var i = 0
            while (true) {
                val left = i * 2 + 1
                if (left >= newSize) break
                val right = left + 1
                var child = left
                if (right < newSize && heapLess(heap[right], heap[left])) {
                    child = right
                }
                if (!heapLess(heap[child], last)) break
                heap[i] = heap[child]
                i = child
            }
            heap[i] = last
        }
        return root
    }

    // --- テスト用の内部状態チェック ---

    internal fun checkInvariants() {
        var count = 0
        var s = 0
        while (s < capacity) {
            if (active[s]) count++
            s++
        }
        check(activeCountInternal == count) {
            "activeCount=$activeCountInternal but active flags=$count"
        }

        check(heapSize == activeCountInternal) {
            "heapSize=$heapSize but activeCount=$activeCountInternal"
        }
        val inHeap = BooleanArray(capacity)
        var i = 0
        while (i < heapSize) {
            val slot = heap[i]
            check(slot in 0 until capacity) { "heap contains invalid slot $slot" }
            check(active[slot]) { "heap contains inactive slot $slot" }
            check(!inHeap[slot]) { "heap contains duplicate slot $slot" }
            inHeap[slot] = true
            if (i > 0) {
                val parent = (i - 1) / 2
                check(!heapLess(heap[i], heap[parent])) {
                    "heap order violated at $i (${heap[i]}) and $parent (${heap[parent]})"
                }
            }
            i++
        }
        var activeSlot = 0
        while (activeSlot < capacity) {
            if (active[activeSlot]) {
                check(inHeap[activeSlot]) { "active slot $activeSlot missing from heap" }
            }
            activeSlot++
        }

        check(freeCount == capacity - activeCountInternal) {
            "freeCount=$freeCount but expected ${capacity - activeCountInternal}"
        }
        val inFree = BooleanArray(capacity)
        i = 0
        while (i < freeCount) {
            val slot = freeSlots[i]
            check(slot in 0 until capacity) { "free list contains invalid slot $slot" }
            check(!active[slot]) { "free list contains active slot $slot" }
            check(!inFree[slot]) { "free list contains duplicate slot $slot" }
            inFree[slot] = true
            i++
        }
        s = 0
        while (s < capacity) {
            check(active[s] == !inFree[s]) {
                "slot $s active=${active[s]} but inFree=${inFree[s]}"
            }
            s++
        }

        // ビン: すべてのアクティブコメントが正しい範囲にちょうど 1 回入っている。
        val expected = Array(binCount) { BooleanArray(capacity) }
        s = 0
        while (s < capacity) {
            if (active[s]) {
                val top = yArr[s].toDouble()
                val bottom = top + heightArr[s].toDouble()
                val lo = binIndex(top)
                val hi = binIndex(bottom)
                var b = lo
                while (b <= hi) {
                    expected[b][s] = true
                    b++
                }
            }
            s++
        }
        var b = 0
        while (b < binCount) {
            val size = binSizes[b]
            check(size <= bins[b].size) { "bin $b size $size exceeds array ${bins[b].size}" }
            val seen = BooleanArray(capacity)
            i = 0
            while (i < size) {
                val slot = bins[b][i]
                check(slot in 0 until capacity) { "bin $b contains invalid slot $slot" }
                check(active[slot]) { "bin $b contains inactive slot $slot" }
                check(expected[b][slot]) { "bin $b contains slot $slot outside its vertical range" }
                check(!seen[slot]) { "bin $b contains duplicate slot $slot" }
                seen[slot] = true
                i++
            }
            s = 0
            while (s < capacity) {
                if (expected[b][s]) {
                    check(seen[s]) { "bin $b is missing slot $s" }
                }
                s++
            }
            b++
        }
    }

    private companion object {
        const val INITIAL_BIN_CAPACITY = 8
        const val TIE_EPS = 1e-9

        fun computeBinCount(config: FieldConfig): Int {
            val count = ceil(config.heightPx.toDouble() / config.binHeightPx.toDouble()).toInt()
            return if (count < 1) 1 else count
        }
    }
}
