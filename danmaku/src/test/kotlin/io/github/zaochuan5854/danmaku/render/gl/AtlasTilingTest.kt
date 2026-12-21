package io.github.zaochuan5854.danmaku.render.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AtlasTilingTest {
    @Test
    fun fitsInOneTile() {
        val tiles = AtlasTiling.split(width = 100, maxTileWidth = 2046)
        assertEquals(listOf(AtlasTiling.Tile(0, 100)), tiles)
    }

    @Test
    fun splitsWideCommentFromLeftWithShortLastTile() {
        val tiles = AtlasTiling.split(width = 5000, maxTileWidth = 2046)
        assertEquals(
            listOf(
                AtlasTiling.Tile(x = 0, width = 2046),
                AtlasTiling.Tile(x = 2046, width = 2046),
                AtlasTiling.Tile(x = 4092, width = 908),
            ),
            tiles,
        )
        assertEquals(5000, tiles.sumOf { it.width })
        assertEquals(0, tiles.first().x)
        for (i in 1 until tiles.size) {
            assertEquals(tiles[i - 1].x + tiles[i - 1].width, tiles[i].x)
        }
    }

    @Test
    fun exactMultipleHasNoExtraTile() {
        val tiles = AtlasTiling.split(width = 4092, maxTileWidth = 2046)
        assertEquals(
            listOf(
                AtlasTiling.Tile(0, 2046),
                AtlasTiling.Tile(2046, 2046),
            ),
            tiles,
        )
    }

    @Test
    fun singlePixelAndMaxPlusOne() {
        assertEquals(listOf(AtlasTiling.Tile(0, 1)), AtlasTiling.split(1, 2046))
        assertEquals(
            listOf(AtlasTiling.Tile(0, 4), AtlasTiling.Tile(4, 1)),
            AtlasTiling.split(5, 4),
        )
    }

    @Test
    fun rejectsInvalidSplitArguments() {
        assertThrows(IllegalArgumentException::class.java) { AtlasTiling.split(0, 10) }
        assertThrows(IllegalArgumentException::class.java) { AtlasTiling.split(10, 0) }
    }

    @Test
    fun neighborPaddingCopiesRealNeighborColumnsExceptOuterEdges() {
        val tiles = AtlasTiling.split(width = 100, maxTileWidth = 40)
        assertEquals(3, tiles.size)
        val first = AtlasTiling.neighborPadding(tiles[0].x, tiles[0].width, 100, padding = 1)
        val middle = AtlasTiling.neighborPadding(tiles[1].x, tiles[1].width, 100, padding = 1)
        val last = AtlasTiling.neighborPadding(tiles[2].x, tiles[2].width, 100, padding = 1)
        assertEquals(AtlasTiling.NeighborPadding(left = 0, right = 1), first)
        assertEquals(AtlasTiling.NeighborPadding(left = 1, right = 1), middle)
        assertEquals(AtlasTiling.NeighborPadding(left = 1, right = 0), last)

        // アップロード元の列範囲がコメント内に収まり、端では外へはみ出さない。
        for (tile in tiles) {
            val pads = AtlasTiling.neighborPadding(tile.x, tile.width, 100, padding = 1)
            val sourceStart = tile.x - pads.left
            val sourceEnd = tile.x + tile.width + pads.right
            assertTrue(sourceStart >= 0)
            assertTrue(sourceEnd <= 100)
            val sourceWidth = sourceEnd - sourceStart
            assertEquals(tile.width + pads.left + pads.right, sourceWidth)
        }
    }

    @Test
    fun singleTileHasNoNeighborPadding() {
        val pads = AtlasTiling.neighborPadding(0, 100, 100, padding = 1)
        assertEquals(AtlasTiling.NeighborPadding(0, 0), pads)
    }

    @Test
    fun neighborPaddingWithWiderPaddingAndTinyTile() {
        // padding=2 でも端の画素数を超えて参照しない。
        val pads = AtlasTiling.neighborPadding(tileX = 1, tileWidth = 1, commentWidth = 3, padding = 2)
        assertEquals(AtlasTiling.NeighborPadding(left = 1, right = 1), pads)
        val zero = AtlasTiling.neighborPadding(tileX = 0, tileWidth = 3, commentWidth = 3, padding = 2)
        assertEquals(AtlasTiling.NeighborPadding(0, 0), zero)
        val noPadding = AtlasTiling.neighborPadding(tileX = 10, tileWidth = 20, commentWidth = 100, padding = 0)
        assertEquals(AtlasTiling.NeighborPadding(0, 0), noPadding)
    }

    @Test
    fun rejectsInvalidNeighborArguments() {
        assertThrows(IllegalArgumentException::class.java) {
            AtlasTiling.neighborPadding(tileX = -1, tileWidth = 5, commentWidth = 10, padding = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AtlasTiling.neighborPadding(tileX = 8, tileWidth = 5, commentWidth = 10, padding = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AtlasTiling.neighborPadding(tileX = 0, tileWidth = 5, commentWidth = 10, padding = -1)
        }
    }
}
