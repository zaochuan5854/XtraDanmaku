package io.github.zaochuan5854.danmaku.render.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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
}
