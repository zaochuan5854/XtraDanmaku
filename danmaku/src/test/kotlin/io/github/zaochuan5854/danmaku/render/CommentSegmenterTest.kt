package io.github.zaochuan5854.danmaku.render

import io.github.zaochuan5854.danmaku.DanmakuEmote
import io.github.zaochuan5854.danmaku.DanmakuMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentSegmenterTest {

    private fun emote(key: String, start: Int, endInclusive: Int): DanmakuEmote = DanmakuEmote(
        start = start,
        endInclusive = endInclusive,
        key = key,
        url1x = "https://cdn.example/$key/1x.png",
        url2x = "https://cdn.example/$key/2x.png",
        url4x = "https://cdn.example/$key/4x.png",
    )

    private fun split(text: String, vararg emotes: DanmakuEmote): List<CommentSegment> =
        splitComment(DanmakuMessage(id = "msg", text = text, emotes = emotes.toList()))

    @Test
    fun plainTextIsOneTextSegment() {
        assertEquals(
            listOf(CommentSegment.Text("hello world")),
            split("hello world"),
        )
    }

    @Test
    fun singleEmoteInsideText() {
        val kappa = emote("twitch:25", 6, 10)
        assertEquals(
            listOf(
                CommentSegment.Text("hello "),
                CommentSegment.Emote(kappa, "Kappa"),
                CommentSegment.Text("!"),
            ),
            split("hello Kappa!", kappa),
        )
    }

    @Test
    fun multipleEmotesWithTextBetween() {
        val text = "a Kappa b PogChamp c"
        val kappa = emote("twitch:25", 2, 6)
        val pog = emote("twitch:88", 10, 17)
        assertEquals(
            listOf(
                CommentSegment.Text("a "),
                CommentSegment.Emote(kappa, "Kappa"),
                CommentSegment.Text(" b "),
                CommentSegment.Emote(pog, "PogChamp"),
                CommentSegment.Text(" c"),
            ),
            split(text, kappa, pog),
        )
    }

    @Test
    fun adjacentEmotesHaveNoEmptyTextSegment() {
        val kappa = emote("twitch:25", 0, 4)
        val pog = emote("twitch:88", 5, 7)
        assertEquals(
            listOf(
                CommentSegment.Emote(kappa, "Kappa"),
                CommentSegment.Emote(pog, "Pog"),
            ),
            split("KappaPog", kappa, pog),
        )
    }

    @Test
    fun emoteOnlyText() {
        val kappa = emote("twitch:25", 0, 4)
        assertEquals(
            listOf(CommentSegment.Emote(kappa, "Kappa")),
            split("Kappa", kappa),
        )
    }

    @Test
    fun emoteUrlsAndKeyArePassedThrough() {
        val custom = DanmakuEmote(
            start = 0,
            endInclusive = 0,
            key = "7tv:abc",
            url1x = "https://cdn.example/1x.webp",
            url2x = null,
            url4x = "https://cdn.example/4x.webp",
        )
        assertEquals(
            listOf(CommentSegment.Emote(custom, "😀")),
            split("😀", custom),
        )
    }

    @Test
    fun surrogatePairsAreCountedAsOneCodePoint() {
        // 😀 = 1 コードポイント (UTF-16 では 2 char)、👍 = 1 コードポイント。
        val text = "\uD83D\uDE00Kappa\uD83D\uDCAF"
        val kappa = emote("twitch:25", 1, 5)
        assertEquals(
            listOf(
                CommentSegment.Text("\uD83D\uDE00"),
                CommentSegment.Emote(kappa, "Kappa"),
                CommentSegment.Text("\uD83D\uDCAF"),
            ),
            split(text, kappa),
        )
    }

    @Test
    fun emoteCanCoverAnEmojiCodePoint() {
        val text = "\uD83D\uDE00hi"
        val emoji = emote("twitch:1", 0, 0)
        assertEquals(
            listOf(
                CommentSegment.Emote(emoji, "\uD83D\uDE00"),
                CommentSegment.Text("hi"),
            ),
            split(text, emoji),
        )
    }

    @Test
    fun ignoresOutOfRangeRanges() {
        assertEquals(
            listOf(CommentSegment.Text("abcdef")),
            split(
                "abcdef",
                emote("1", -1, 2),
                emote("2", 0, 6),
                emote("3", 10, 12),
            ),
        )
    }

    @Test
    fun ignoresReverseRange() {
        assertEquals(
            listOf(CommentSegment.Text("abcdef")),
            split("abcdef", emote("1", 4, 2)),
        )
    }

    @Test
    fun ignoresOverlappingRangeAndTreatsItsRemainderAsText() {
        val first = emote("1", 1, 3)
        assertEquals(
            listOf(
                CommentSegment.Text("a"),
                CommentSegment.Emote(first, "bcd"),
                CommentSegment.Text("ef"),
            ),
            split("abcdef", first, emote("2", 2, 4)),
        )
    }

    @Test
    fun ignoresRangeStartingAtPreviousEnd() {
        val first = emote("1", 0, 1)
        assertEquals(
            listOf(
                CommentSegment.Emote(first, "ab"),
                CommentSegment.Text("cdef"),
            ),
            split("abcdef", first, emote("2", 1, 2)),
        )
    }

    @Test
    fun ignoresRangeBeforePreviousRange() {
        val first = emote("1", 2, 4)
        assertEquals(
            listOf(
                CommentSegment.Text("ab"),
                CommentSegment.Emote(first, "cde"),
                CommentSegment.Text("f"),
            ),
            split("abcdef", first, emote("0", 0, 0)),
        )
    }

    @Test
    fun emptyTextReturnsEmptyList() {
        assertTrue(split("").isEmpty())
        assertTrue(split("", emote("1", 0, 0)).isEmpty())
    }
}
