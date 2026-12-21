package io.github.zaochuan5854.danmaku.render

import io.github.zaochuan5854.danmaku.DanmakuEmote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmoteUrlsTest {
    private fun emote(
        key: String = "twitch:25",
        url1x: String = "https://cdn.example/$key/1x.png",
        url2x: String? = "https://cdn.example/$key/2x.png",
        url4x: String? = "https://cdn.example/$key/4x.png",
    ) = DanmakuEmote(
        start = 0,
        endInclusive = 0,
        key = key,
        url1x = url1x,
        url2x = url2x,
        url4x = url4x,
    )

    @Test
    fun selectsSmallestScaleWhoseHeightIsAtLeastDrawHeight() {
        assertEquals(EmoteScale.X1, EmoteUrls.selectScale(1f))
        assertEquals(EmoteScale.X1, EmoteUrls.selectScale(28f))
        assertEquals(EmoteScale.X2, EmoteUrls.selectScale(28.1f))
        assertEquals(EmoteScale.X2, EmoteUrls.selectScale(56f))
        assertEquals(EmoteScale.X4, EmoteUrls.selectScale(56.1f))
        assertEquals(EmoteScale.X4, EmoteUrls.selectScale(112f))
        assertEquals(EmoteScale.X4, EmoteUrls.selectScale(300f))
        assertEquals(EmoteScale.X1, EmoteUrls.selectScale(0f))
        assertEquals(EmoteScale.X1, EmoteUrls.selectScale(Float.NaN))
    }

    @Test
    fun selectTargetPicksUrlAtOrAboveDrawHeight() {
        val full = emote()
        val small = EmoteUrls.selectTarget(full, 28f)!!
        assertEquals("twitch:25", small.emoteKey)
        assertEquals(EmoteScale.X1, small.scale)
        assertEquals("https://cdn.example/twitch:25/1x.png", small.url)

        val medium = EmoteUrls.selectTarget(full, 28.1f)!!
        assertEquals(EmoteScale.X2, medium.scale)
        assertEquals("https://cdn.example/twitch:25/2x.png", medium.url)

        val large = EmoteUrls.selectTarget(full, 60f)!!
        assertEquals(EmoteScale.X4, large.scale)
        assertEquals("https://cdn.example/twitch:25/4x.png", large.url)

        val huge = EmoteUrls.selectTarget(full, 500f)!!
        assertEquals(EmoteScale.X4, huge.scale)
    }

    @Test
    fun selectTargetFallsBackToLargestAvailableUrl() {
        val onlySmallAndLarge = emote(url2x = null)
        val at40 = EmoteUrls.selectTarget(onlySmallAndLarge, 40f)!!
        assertEquals(EmoteScale.X4, at40.scale)
        assertEquals("https://cdn.example/twitch:25/4x.png", at40.url)

        val onlySmallAndMedium = emote(url4x = null)
        val at80 = EmoteUrls.selectTarget(onlySmallAndMedium, 80f)!!
        assertEquals(EmoteScale.X2, at80.scale)
        assertEquals("https://cdn.example/twitch:25/2x.png", at80.url)

        val onlySmall = emote(url2x = null, url4x = null)
        val fallback = EmoteUrls.selectTarget(onlySmall, 40f)!!
        assertEquals(EmoteScale.X1, fallback.scale)
        assertEquals("https://cdn.example/twitch:25/1x.png", fallback.url)
    }

    @Test
    fun selectTargetSkipsBlankUrls() {
        val partial = emote(url1x = " ", url2x = "", url4x = "https://cdn.example/only4x.png")
        val target = EmoteUrls.selectTarget(partial, 20f)!!
        assertEquals(EmoteScale.X4, target.scale)
        assertEquals("https://cdn.example/only4x.png", target.url)

        val none = emote(url1x = "", url2x = null, url4x = null)
        assertNull(EmoteUrls.selectTarget(none, 20f))
    }

    @Test
    fun largerCachedScaleIsUsedWhenSelectedScaleIsMissing() {
        val full = emote()
        val selected = EmoteUrls.selectTarget(full, 20f)!!
        assertEquals(EmoteScale.X1, selected.scale)
        assertEquals(
            listOf(EmoteScale.X1, EmoteScale.X2, EmoteScale.X4),
            EmoteUrls.candidateTargets(full, selected).map { it.scale },
        )
        assertEquals(
            EmoteUrls.cacheKey("twitch:25", EmoteScale.X2),
            EmoteUrls.selectCachedTarget(full, selected) {
                it.scale == EmoteScale.X2 || it.scale == EmoteScale.X4
            }?.cacheKey,
        )
        assertEquals(
            EmoteUrls.cacheKey("twitch:25", EmoteScale.X4),
            EmoteUrls.selectCachedTarget(full, selected) { it.scale == EmoteScale.X4 }?.cacheKey,
        )
        assertNull(EmoteUrls.selectCachedTarget(full, selected) { false })

        val selected2 = EmoteUrls.selectTarget(full, 40f)!!
        assertEquals(EmoteScale.X2, selected2.scale)
        assertEquals(
            listOf(EmoteScale.X2, EmoteScale.X4),
            EmoteUrls.candidateTargets(full, selected2).map { it.scale },
        )

        val selected4 = EmoteUrls.selectTarget(full, 80f)!!
        assertEquals(EmoteScale.X4, selected4.scale)
        assertEquals(
            listOf(EmoteScale.X4),
            EmoteUrls.candidateTargets(full, selected4).map { it.scale },
        )

        val missing2x = emote(url2x = null)
        val small = EmoteUrls.selectTarget(missing2x, 20f)!!
        assertEquals(
            listOf(EmoteScale.X1, EmoteScale.X4),
            EmoteUrls.candidateTargets(missing2x, small).map { it.scale },
        )
    }

    @Test
    fun cacheKeyIncludesEmoteKeyAndScale() {
        val key = EmoteUrls.cacheKey("twitch:25", EmoteScale.X2)
        assertEquals("twitch:25_2x", key)
        assertNotEquals(
            EmoteUrls.cacheKey("twitch:25", EmoteScale.X1),
            EmoteUrls.cacheKey("twitch:25", EmoteScale.X2),
        )
        assertNotEquals(
            EmoteUrls.cacheKey("twitch:25", EmoteScale.X2),
            EmoteUrls.cacheKey("7tv:25", EmoteScale.X2),
        )
        assertEquals(
            "twitch:25_1x",
            EmoteTarget("twitch:25", EmoteScale.X1, "https://cdn.example/x").cacheKey,
        )
    }

    @Test
    fun diskCacheFileNameSanitizesKeyAndKeepsDistinctEntriesApart() {
        val name = EmoteUrls.diskCacheFileName("7tv/../weird:key", EmoteScale.X4)
        assertTrue(name.endsWith(".img"))
        assertFalse(name.contains('/'))
        assertFalse(name.contains(':'))
        assertFalse(name.contains(".."))
        assertEquals(name, EmoteUrls.diskCacheFileName("7tv/../weird:key", EmoteScale.X4))
        assertNotEquals(
            EmoteUrls.diskCacheFileName("a:b", EmoteScale.X1),
            EmoteUrls.diskCacheFileName("a_b", EmoteScale.X1),
        )
        assertNotEquals(
            EmoteUrls.diskCacheFileName("same", EmoteScale.X1),
            EmoteUrls.diskCacheFileName("same", EmoteScale.X2),
        )
    }
}
