package io.github.zaochuan5854.danmaku.render.gl

/**
 * コメントアトラスのタイル分割。Android に依存しない。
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
}
