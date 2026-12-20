package com.github.andreyasadchy.xtra.danmaku

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.Reply
import com.github.andreyasadchy.xtra.model.chat.STVUser
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuMessageConverterTest {

    private fun userMessage(
        text: String?,
        id: String? = "msg1",
        emotes: List<TwitchEmote>? = null,
        userId: String? = null,
        systemMsg: String? = null,
    ) = ChatMessage(
        type = ChatMessage.USER_MESSAGE,
        id = id,
        userId = userId,
        userName = "SomeoneElse",
        userLogin = "someoneelse",
        message = text,
        emotes = emotes,
        systemMsg = systemMsg,
    )

    private fun thirdPartyEmote(
        name: String,
        source: Int = Emote.GLOBAL_BTTV,
        url1x: String? = "https://cdn.example/$name/1x",
        url2x: String? = "https://cdn.example/$name/2x",
        url4x: String? = "https://cdn.example/$name/4x",
    ) = Emote(
        name = name,
        url1x = url1x,
        url2x = url2x,
        url3x = "https://cdn.example/$name/2x-dup",
        url4x = url4x,
        source = source,
    )

    @Test
    fun twitchEmotePositionsAreCodePointsWithSurrogatePairs() {
        val message = userMessage(
            text = "😀 Kappa 😀",
            id = "m1",
            emotes = listOf(TwitchEmote(id = "25", begin = 2, end = 6)),
        )

        val result = DanmakuMessageConverter.convert(message)

        assertNotNull(result)
        result!!
        assertEquals("😀 Kappa 😀", result.text)
        assertEquals("m1", result.id)
        assertEquals(1, result.emotes.size)
        val emote = result.emotes.single()
        assertEquals(2, emote.start)
        assertEquals(6, emote.endInclusive)
        assertEquals("twitch:25", emote.key)
        assertEquals("https://static-cdn.jtvnw.net/emoticons/v2/25/default/dark/1.0", emote.url1x)
        assertEquals("https://static-cdn.jtvnw.net/emoticons/v2/25/default/dark/2.0", emote.url2x)
        assertEquals("https://static-cdn.jtvnw.net/emoticons/v2/25/default/dark/3.0", emote.url4x)
    }

    @Test
    fun twitchEmoteUsesProvidedUrls() {
        val message = userMessage(
            text = "Kappa",
            emotes = listOf(
                TwitchEmote(
                    id = "123",
                    url1x = "https://cdn.test/1x.png",
                    url2x = "https://cdn.test/2x.png",
                    url4x = "https://cdn.test/4x.png",
                    begin = 0,
                    end = 4,
                )
            ),
        )

        val emote = DanmakuMessageConverter.convert(message)!!.emotes.single()
        assertEquals("twitch:123", emote.key)
        assertEquals("https://cdn.test/1x.png", emote.url1x)
        assertEquals("https://cdn.test/2x.png", emote.url2x)
        assertEquals("https://cdn.test/4x.png", emote.url4x)
    }

    @Test
    fun thirdPartyEmotePositionsUseCodePoints() {
        val message = userMessage("😀 Cat  🎉 Dog")
        val thirdParty = listOf(
            thirdPartyEmote("Cat", Emote.CHANNEL_BTTV),
            thirdPartyEmote("Dog", Emote.GLOBAL_FFZ),
        )

        val result = DanmakuMessageConverter.convert(
            message = message,
            thirdPartyEmotes = thirdParty,
        )!!

        // 😀(0) ' '(1) C(2)a(3)t(4) ' '(5) ' '(6) 🎉(7) ' '(8) D(9)o(10)g(11)
        assertEquals(2, result.emotes.size)
        val cat = result.emotes[0]
        assertEquals(2, cat.start)
        assertEquals(4, cat.endInclusive)
        assertEquals("bttv:Cat", cat.key)
        assertEquals("https://cdn.example/Cat/1x", cat.url1x)
        assertEquals("https://cdn.example/Cat/2x", cat.url2x)
        assertEquals("https://cdn.example/Cat/4x", cat.url4x)
        val dog = result.emotes[1]
        assertEquals(9, dog.start)
        assertEquals(11, dog.endInclusive)
        assertEquals("ffz:Dog", dog.key)
    }

    @Test
    fun twitchEmoteTakesPriorityOverOverlappingThirdPartyEmote() {
        val message = userMessage(
            text = "Kappa",
            emotes = listOf(TwitchEmote(id = "25", begin = 0, end = 4)),
        )

        val result = DanmakuMessageConverter.convert(
            message = message,
            thirdPartyEmotes = listOf(thirdPartyEmote("Kappa")),
        )!!

        assertEquals(1, result.emotes.size)
        assertEquals("twitch:25", result.emotes.single().key)
    }

    @Test
    fun nonOverlappingWordsStillMatchThirdPartyWhenAnotherWordHasTwitchEmote() {
        val message = userMessage(
            text = "Kappa Kappa",
            emotes = listOf(TwitchEmote(id = "25", begin = 0, end = 4)),
        )

        val result = DanmakuMessageConverter.convert(
            message = message,
            thirdPartyEmotes = listOf(thirdPartyEmote("Kappa")),
        )!!

        assertEquals(2, result.emotes.size)
        assertEquals("twitch:25", result.emotes[0].key)
        assertEquals(0, result.emotes[0].start)
        assertEquals(4, result.emotes[0].endInclusive)
        assertEquals("bttv:Kappa", result.emotes[1].key)
        assertEquals(6, result.emotes[1].start)
        assertEquals(10, result.emotes[1].endInclusive)
    }

    @Test
    fun systemNoticesAndEmptyBodiesAreExcluded() {
        assertNull(
            DanmakuMessageConverter.convert(
                ChatMessage(type = ChatMessage.SYSTEM_MESSAGE, message = "system text")
            )
        )
        assertNull(
            DanmakuMessageConverter.convert(
                ChatMessage(type = ChatMessage.NOTICE_MESSAGE, message = "notice text")
            )
        )
        assertNull(DanmakuMessageConverter.convert(userMessage(text = null)))
        assertNull(DanmakuMessageConverter.convert(userMessage(text = "")))
        assertNull(DanmakuMessageConverter.convert(userMessage(text = "   ")))
        assertNull(
            DanmakuMessageConverter.convert(
                userMessage(text = "hello", systemMsg = "Someone subscribed!")
            )
        )
        assertNull(
            DanmakuMessageConverter.convert(
                ChatMessage(type = ChatMessage.USER_MESSAGE, systemMsg = "joined the chat")
            )
        )
        assertNull(
            DanmakuMessageConverter.convert(
                ChatMessage(type = ChatMessage.REPLY_MESSAGE)
            )
        )
        assertNull(
            DanmakuMessageConverter.convert(
                ChatMessage(type = ChatMessage.REPLY_MESSAGE, reply = Reply(message = "  "))
            )
        )
    }

    @Test
    fun replyMessageConvertsBodyWithoutUserNameAndUsesParentEmotes() {
        val parent = userMessage(
            text = "😀 Kappa",
            id = "parent",
            userId = "u1",
            emotes = listOf(TwitchEmote(id = "25", begin = 2, end = 6)),
        )
        val reply = ChatMessage(
            type = ChatMessage.REPLY_MESSAGE,
            reply = Reply(
                threadParentId = "parent",
                userLogin = "someoneelse",
                userName = "SomeoneElse",
                message = "😀 Kappa",
            ),
            replyParent = parent,
        )

        val result = DanmakuMessageConverter.convert(reply)!!

        assertEquals("😀 Kappa", result.text)
        assertEquals("", result.id)
        assertTrue(!result.text.contains("SomeoneElse"))
        val emote = result.emotes.single()
        assertEquals(2, emote.start)
        assertEquals(6, emote.endInclusive)
        assertEquals("twitch:25", emote.key)
    }

    @Test
    fun personalEmoteSetIsMatchedBeforeThirdPartyEmotes() {
        val personal = Emote(
            name = "hello",
            url1x = "https://7tv.example/hello/1x.webp",
            url2x = "https://7tv.example/hello/2x.webp",
            url4x = "https://7tv.example/hello/4x.webp",
            source = Emote.PERSONAL_STV,
        )
        val global = thirdPartyEmote("hello")
        val sets = mapOf("set1" to listOf(personal))
        val users = listOf(STVUser(userId = "u1", emoteSetId = "set1"))

        val matched = DanmakuMessageConverter.convert(
            message = userMessage("hello", userId = "u1"),
            thirdPartyEmotes = listOf(global),
            personalEmoteSets = sets,
            stvUsers = users,
        )!!.emotes.single()
        assertEquals("7tv:hello", matched.key)
        assertEquals("https://7tv.example/hello/1x.webp", matched.url1x)
        assertEquals(0, matched.start)
        assertEquals(4, matched.endInclusive)

        val fallback = DanmakuMessageConverter.convert(
            message = userMessage("hello", userId = "u2"),
            thirdPartyEmotes = listOf(global),
            personalEmoteSets = sets,
            stvUsers = users,
        )!!.emotes.single()
        assertEquals("bttv:hello", fallback.key)
        assertEquals("https://cdn.example/hello/1x", fallback.url1x)
    }

    @Test
    fun localDataOnlyEmotesAreIgnored() {
        val twitchLocalOnly = TwitchEmote(
            id = "25",
            localData = Pair(0L, 4),
            url1x = null,
            url2x = null,
            url4x = null,
            begin = 0,
            end = 4,
        )
        val twitchWithLocalData = TwitchEmote(
            id = "25",
            localData = Pair(0L, 4),
            begin = 0,
            end = 4,
        )
        val thirdPartyLocalOnly = Emote(
            name = "Cat",
            localData = Pair(0L, 3),
            source = Emote.CHANNEL_STV,
        )

        assertEquals(
            emptyList<Any>(),
            DanmakuMessageConverter.convert(
                message = userMessage("Kappa", emotes = listOf(twitchLocalOnly)),
            )!!.emotes,
        )
        assertEquals(
            emptyList<Any>(),
            DanmakuMessageConverter.convert(
                message = userMessage("Kappa", emotes = listOf(twitchWithLocalData)),
            )!!.emotes,
        )
        assertEquals(
            emptyList<Any>(),
            DanmakuMessageConverter.convert(
                message = userMessage("Cat"),
                thirdPartyEmotes = listOf(thirdPartyLocalOnly),
            )!!.emotes,
        )
    }

    @Test
    fun invalidTwitchRangesAreIgnored() {
        val message = userMessage(
            text = "Hi",
            emotes = listOf(
                TwitchEmote(id = "1", begin = -1, end = 1),
                TwitchEmote(id = "2", begin = 5, end = 7),
                TwitchEmote(id = "3", begin = 1, end = 0),
            ),
        )

        val result = DanmakuMessageConverter.convert(message)!!
        assertTrue(result.emotes.isEmpty())
    }

    @Test
    fun outputEmotesAreSortedByStart() {
        val message = userMessage(
            text = "Cat 🎉 Dog",
            emotes = listOf(TwitchEmote(id = "99", begin = 6, end = 8)),
        )
        val result = DanmakuMessageConverter.convert(
            message = message,
            thirdPartyEmotes = listOf(
                thirdPartyEmote("Dog"),
                thirdPartyEmote("Cat"),
            ),
        )!!
        // Cat 0..2, 🎉 4, Dog 6..8 but Twitch occupies 6..8
        assertEquals(2, result.emotes.size)
        assertEquals(0, result.emotes[0].start)
        assertEquals("bttv:Cat", result.emotes[0].key)
        assertEquals(6, result.emotes[1].start)
        assertEquals("twitch:99", result.emotes[1].key)
    }
}
