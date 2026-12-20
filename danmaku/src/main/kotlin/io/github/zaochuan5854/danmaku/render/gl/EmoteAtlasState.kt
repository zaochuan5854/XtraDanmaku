package io.github.zaochuan5854.danmaku.render.gl

/**
 * エモートアトラスのセル管理。Android に依存しない。
 *
 * 固定サイズのマスをページ状に並べ、同じキーは同じマス (セル) を共有する。
 * 表示中のインスタンスが参照している間は追い出さない (参照数)。いっぱいなら参照数 0 のものから
 * LRU (最後に使ったのが古いもの) で追い出す。参照 0 のものしかなく、それでも空きがなければ
 * ページを増やす。
 */
internal class EmoteAtlasState(
    val pageSizePx: Int,
    val cellSizePx: Int = DEFAULT_CELL_SIZE_PX,
    val paddingPx: Int = 1,
) {
    init {
        require(pageSizePx > 0) { "pageSizePx must be positive: $pageSizePx" }
        require(cellSizePx > 0) { "cellSizePx must be positive: $cellSizePx" }
        require(pageSizePx % cellSizePx == 0) {
            "pageSizePx ($pageSizePx) must be a multiple of cellSizePx ($cellSizePx)"
        }
        require(paddingPx >= 0 && paddingPx * 2 < cellSizePx) {
            "invalid paddingPx: $paddingPx"
        }
    }

    class AcquireResult(
        val cellIndex: Int,
        /** このキーを新しく置いた (アップロードが必要) なら true。既存キーの再利用なら false。 */
        val isNew: Boolean,
        /** 新しいページが必要になったなら true (GL 側でテクスチャを作る)。 */
        val pageAdded: Boolean,
    )

    private class Entry(
        var key: String,
        var refCount: Int,
        var lastUsed: Long,
    ) {
        var u0: Float = 0f
        var v0: Float = 0f
        var u1: Float = 0f
        var v1: Float = 0f
    }

    val cellsPerRow: Int = pageSizePx / cellSizePx
    val cellsPerPage: Int = cellsPerRow * cellsPerRow

    /** 作成済みページ数。 */
    var pageCount: Int = 0
        private set

    /** 一度でも割り当てたセルの数 (割り当て済みセルは常に 0 until assignedCount に詰まっている)。 */
    private val cells = ArrayList<Entry>()
    private val keyToIndex = HashMap<String, Int>()
    private var accessCounter = 0L

    /**
     * [key] の参照を 1 つ増やし、使うセルを返す。
     * 新規なら [AcquireResult.isNew] が true なので、呼び出し側は画像をアップロードして UV を設定する。
     */
    fun acquire(key: String): AcquireResult {
        val existing = keyToIndex[key]
        if (existing != null) {
            val entry = cells[existing]
            entry.refCount++
            entry.lastUsed = ++accessCounter
            return AcquireResult(existing, isNew = false, pageAdded = false)
        }

        val oldPageCount = pageCount
        val cellIndex: Int
        val capacity = pageCount * cellsPerPage
        if (cells.size < capacity) {
            // まだ使っていないセル (新しく増やしたページの残り)。
            cellIndex = cells.size
        } else {
            // 参照 0 のものから LRU で追い出す。
            var lruIndex = -1
            var oldest = Long.MAX_VALUE
            for (i in cells.indices) {
                val e = cells[i]
                if (e.refCount == 0 && e.lastUsed < oldest) {
                    oldest = e.lastUsed
                    lruIndex = i
                }
            }
            if (lruIndex >= 0) {
                keyToIndex.remove(cells[lruIndex].key)
                cellIndex = lruIndex
            } else {
                // すべて参照中。ページを増やす。
                pageCount++
                cellIndex = cells.size
            }
        }

        val entry = Entry(key, refCount = 1, lastUsed = ++accessCounter)
        if (cellIndex == cells.size) {
            cells.add(entry)
        } else {
            cells[cellIndex] = entry
        }
        keyToIndex[key] = cellIndex
        return AcquireResult(
            cellIndex = cellIndex,
            isNew = true,
            pageAdded = pageCount > oldPageCount,
        )
    }

    /** [key] の参照を 1 つ減らす。参照が 0 になってもセルはキャッシュとして残す。 */
    fun release(key: String) {
        val index = keyToIndex[key] ?: return
        val entry = cells[index]
        if (entry.refCount <= 0) return
        entry.refCount--
        entry.lastUsed = ++accessCounter
    }

    /** [cellIndex] の UV 矩形を設定する。 */
    fun setUv(cellIndex: Int, u0: Float, v0: Float, u1: Float, v1: Float) {
        val entry = cells[cellIndex]
        entry.u0 = u0
        entry.v0 = v0
        entry.u1 = u1
        entry.v1 = v1
    }

    /** [cellIndex] の UV 矩形を [out] の [offset] から (u0, v0, u1, v1) の順で書き込む。 */
    fun copyUv(cellIndex: Int, out: FloatArray, offset: Int) {
        val entry = cells[cellIndex]
        out[offset] = entry.u0
        out[offset + 1] = entry.v0
        out[offset + 2] = entry.u1
        out[offset + 3] = entry.v1
    }

    /** すべてのセルとページを破棄する。GL 側も全ページのテクスチャを削除すること。 */
    fun clear() {
        cells.clear()
        keyToIndex.clear()
        pageCount = 0
        accessCounter = 0L
    }

    // --- テスト・デバッグ用 ---

    internal fun cellOf(key: String): Int = keyToIndex[key] ?: -1

    internal fun refCountOf(key: String): Int = keyToIndex[key]?.let { cells[it].refCount } ?: 0

    internal fun lastUsedOf(key: String): Long = keyToIndex[key]?.let { cells[it].lastUsed } ?: -1L

    internal fun assignedCellCount(): Int = cells.size

    companion object {
        const val DEFAULT_CELL_SIZE_PX = 128

        /** セル内で画像を描く領域。周囲に [paddingPx] の透明な余白を残す。 */
        fun innerContentSize(cellSizePx: Int, paddingPx: Int): Int = cellSizePx - 2 * paddingPx
    }
}
