package io.github.zaochuan5854.danmaku.render.gl

/**
 * コメントアトラスのタイル分割と、タイル端の補間用の隣接画素の決め方。Android に依存しない。
 */
internal object AtlasTiling {
    /** コメント内のタイル 1 枚。[x] はコメント左端からのオフセット (px)。 */
    data class Tile(val x: Int, val width: Int)

    /**
     * 幅 [width] のコメントを、1 タイル [maxTileWidth] 以下になるように左から順に分ける。
     * 最後のタイルだけが短くなることがある。
     */
    fun split(width: Int, maxTileWidth: Int): List<Tile> {
        require(width > 0) { "width must be positive: $width" }
        require(maxTileWidth > 0) { "maxTileWidth must be positive: $maxTileWidth" }
        val tiles = ArrayList<Tile>((width + maxTileWidth - 1) / maxTileWidth)
        var x = 0
        while (x < width) {
            val tileWidth = minOf(maxTileWidth, width - x)
            tiles.add(Tile(x, tileWidth))
            x += tileWidth
        }
        return tiles
    }

    /**
     * タイルの左右の余白列へ写す隣接画素の列数。
     * コメントの外側にあたる端は 0 (余白は透明のまま)、それ以外は [padding] 列まで写す。
     */
    data class NeighborPadding(val left: Int, val right: Int)

    /**
     * 位置 [tileX]・幅 [tileWidth] のタイルについて、左右の余白へ写す隣の画素の列数を返す。
     * 左は `tileX` より前の実画素から、右は `tileX + tileWidth` 以降の実画素から取る。
     */
    fun neighborPadding(
        tileX: Int,
        tileWidth: Int,
        commentWidth: Int,
        padding: Int,
    ): NeighborPadding {
        require(commentWidth > 0) { "commentWidth must be positive: $commentWidth" }
        require(tileWidth > 0) { "tileWidth must be positive: $tileWidth" }
        require(tileX >= 0 && tileX + tileWidth <= commentWidth) {
            "tile out of comment bounds: tileX=$tileX tileWidth=$tileWidth commentWidth=$commentWidth"
        }
        require(padding >= 0) { "padding must be non-negative: $padding" }
        val left = minOf(padding, tileX)
        val right = minOf(padding, commentWidth - (tileX + tileWidth))
        return NeighborPadding(left = left, right = right)
    }
}
