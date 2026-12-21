package io.github.zaochuan5854.danmaku.render.gl

/**
 * 1 枚のテクスチャページ内に矩形を棚詰め (shelf) で配置するアロケータ。Android に依存しない。
 *
 * 各矩形は周囲に [padding] px の余白を含む箱として扱う。線形補間で隣の画素がにじまないよう、
 * 呼び出し側は透明な余白を [padding] 以上確保する。空いた領域は空き矩形として再利用し、
 * 隣接する空き矩形は可能な範囲で結合する。
 *
 * スレッド安全ではない。描画スレッドだけが触る。
 */
internal class ShelfAllocator(
    val width: Int,
    val height: Int,
    val padding: Int = 1,
) {
    init {
        require(width > 0) { "width must be positive: $width" }
        require(height > 0) { "height must be positive: $height" }
        require(padding >= 0) { "padding must be non-negative: $padding" }
    }

    /** 割り当てた矩形の内容領域 (余白を含まない)。左上原点。 */
    data class Region(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
    )

    private data class FreeRect(
        var x: Int,
        var y: Int,
        var w: Int,
        var h: Int,
    )

    private val freeRects = ArrayList<FreeRect>()

    // 新しい領域を置く次の棚。まだ一度も使っていないときは shelfHeight == 0。
    private var shelfY = 0
    private var shelfHeight = 0
    private var shelfX = 0
    private var usedArea: Long = 0L

    /** 現在割り当てられている矩形の数。0 ならページは空。 */
    var usedCount: Int = 0
        private set

    /** 割り当て済みの箱 (余白込み) の面積の合計 (px²)。 */
    val usedAreaPx: Long
        get() = usedArea

    /** ページ全体に対する割り当て済みの面積の割合 (0..1)。 */
    val usedAreaRatio: Float
        get() {
            val total = width.toLong() * height
            return if (total == 0L) 0f else usedArea.toFloat() / total
        }

    /** 空き矩形の数 (断片化の指標)。 */
    val freeRectCount: Int
        get() = freeRects.size

    /**
     * 内容サイズ [contentWidth] × [contentHeight] の矩形を割り当てる。
     * 置けなければ null。
     */
    fun allocate(contentWidth: Int, contentHeight: Int): Region? {
        require(contentWidth > 0) { "contentWidth must be positive: $contentWidth" }
        require(contentHeight > 0) { "contentHeight must be positive: $contentHeight" }

        val bw = contentWidth + 2 * padding
        val bh = contentHeight + 2 * padding
        if (bw > width || bh > height) return null
        val boxArea = bw.toLong() * bh

        // 空き領域から、余りが最も小さいものを選ぶ (best-fit)。
        var bestIndex = -1
        var bestWaste = Long.MAX_VALUE
        for (i in freeRects.indices) {
            val r = freeRects[i]
            if (r.w >= bw && r.h >= bh) {
                val waste = (r.w - bw).toLong() * (r.h - bh).toLong()
                if (waste < bestWaste) {
                    bestWaste = waste
                    bestIndex = i
                }
            }
        }
        if (bestIndex >= 0) {
            val r = freeRects.removeAt(bestIndex)
            val boxX = r.x
            val boxY = r.y
            splitRemainder(r, bw, bh)
            usedCount++
            usedArea += boxArea
            return Region(boxX + padding, boxY + padding, contentWidth, contentHeight)
        }

        // 現在の棚に右へ置けるか。
        if (shelfHeight > 0 && bh <= shelfHeight && shelfX + bw <= width) {
            val boxX = shelfX
            val boxY = shelfY
            shelfX += bw
            usedCount++
            usedArea += boxArea
            return Region(boxX + padding, boxY + padding, contentWidth, contentHeight)
        }

        // 新しい棚を開く。
        val newY = shelfY + shelfHeight
        if (newY + bh <= height) {
            shelfY = newY
            shelfHeight = bh
            shelfX = bw
            usedCount++
            usedArea += boxArea
            return Region(padding, newY + padding, contentWidth, contentHeight)
        }
        return null
    }

    /** [region] を解放する。解放した領域は次の [allocate] で再利用される。 */
    fun free(region: Region) {
        if (usedCount <= 0) return
        val boxX = region.x - padding
        val boxY = region.y - padding
        val boxW = region.width + 2 * padding
        val boxH = region.height + 2 * padding
        if (boxX < 0 || boxY < 0 || boxX + boxW > width || boxY + boxH > height) return
        usedCount--
        usedArea = (usedArea - boxW.toLong() * boxH).coerceAtLeast(0L)
        addFree(boxX, boxY, boxW, boxH)
    }

    /** すべての割り当てを捨てて空のページに戻す (空き矩形の断片化も解消する)。 */
    fun reset() {
        freeRects.clear()
        shelfY = 0
        shelfHeight = 0
        shelfX = 0
        usedCount = 0
        usedArea = 0L
    }

    private fun splitRemainder(r: FreeRect, bw: Int, bh: Int) {
        val remW = r.w - bw
        val remH = r.h - bh
        when {
            remW > 0 && remH > 0 -> {
                if (remW >= remH) {
                    addFree(r.x + bw, r.y, remW, r.h)
                    addFree(r.x, r.y + bh, bw, remH)
                } else {
                    addFree(r.x, r.y + bh, r.w, remH)
                    addFree(r.x + bw, r.y, remW, bh)
                }
            }
            remW > 0 -> addFree(r.x + bw, r.y, remW, r.h)
            remH > 0 -> addFree(r.x, r.y + bh, r.w, remH)
        }
    }

    private fun addFree(x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        var nx = x
        var ny = y
        var nw = w
        var nh = h
        var merged = true
        while (merged) {
            merged = false
            var i = 0
            while (i < freeRects.size) {
                val o = freeRects[i]
                if (o.y == ny && o.h == nh && (o.x + o.w == nx || nx + nw == o.x)) {
                    nx = minOf(nx, o.x)
                    nw += o.w
                    freeRects.removeAt(i)
                    merged = true
                    break
                }
                if (o.x == nx && o.w == nw && (o.y + o.h == ny || ny + nh == o.y)) {
                    ny = minOf(ny, o.y)
                    nh += o.h
                    freeRects.removeAt(i)
                    merged = true
                    break
                }
                i++
            }
        }
        freeRects.add(FreeRect(nx, ny, nw, nh))
    }
}
