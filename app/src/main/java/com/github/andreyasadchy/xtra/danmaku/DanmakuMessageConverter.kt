package com.github.andreyasadchy.xtra.danmaku

import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.model.chat.STVUser
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import io.github.zaochuan5854.danmaku.DanmakuEmote
import io.github.zaochuan5854.danmaku.DanmakuMessage

/**
 * チャットの [ChatMessage] を弾幕の [DanmakuMessage] に変換する。
 *
 * 対象はライブの通常のユーザーメッセージと返信。ユーザー名は含めない。
 * [DanmakuEmote] の位置はすべて Unicode コードポイント単位。
 */
object DanmakuMessageConverter {

    fun convert(
        message: ChatMessage,
        localTwitchEmotes: List<TwitchEmote> = emptyList(),
        thirdPartyEmotes: List<Emote> = emptyList(),
        personalEmoteSets: Map<String, List<Emote>> = emptyMap(),
        stvUsers: List<STVUser> = emptyList(),
    ): DanmakuMessage? {
        val text: String
        val emoteSource: ChatMessage
        val bodyMessage: ChatMessage
        when (message.type) {
            ChatMessage.USER_MESSAGE -> {
                if (!message.systemMsg.isNullOrBlank()) return null
                val body = message.message
                if (body.isNullOrBlank()) return null
                text = body
                emoteSource = message
                bodyMessage = message
            }
            ChatMessage.REPLY_MESSAGE -> {
                if (!message.systemMsg.isNullOrBlank()) return null
                val body = message.reply?.message
                if (body.isNullOrBlank()) return null
                text = body
                val parent = message.replyParent?.takeIf {
                    it.type == ChatMessage.USER_MESSAGE && it.message == body
                }
                emoteSource = parent ?: message
                bodyMessage = parent ?: message
            }
            else -> return null
        }

        val codePointLength = text.codePointCount(0, text.length)
        if (codePointLength == 0) return null

        val twitchEmotes = convertTwitchEmotes(
            codePointLength = codePointLength,
            messageEmotes = emoteSource.emotes,
            localTwitchEmotes = localTwitchEmotes,
        )
        val thirdPartyEmotes = convertThirdPartyEmotes(
            text = text,
            bodyMessage = bodyMessage,
            personalEmoteSets = personalEmoteSets,
            stvUsers = stvUsers,
            thirdPartyEmotes = thirdPartyEmotes,
            occupied = twitchEmotes,
        )

        val emotes = (twitchEmotes + thirdPartyEmotes).sortedBy { it.start }
        return DanmakuMessage(
            id = message.id.orEmpty(),
            text = text,
            emotes = emotes,
        )
    }

    private fun convertTwitchEmotes(
        codePointLength: Int,
        messageEmotes: List<TwitchEmote>?,
        localTwitchEmotes: List<TwitchEmote>,
    ): List<DanmakuEmote> {
        if (messageEmotes.isNullOrEmpty()) return emptyList()
        val candidates = mutableListOf<DanmakuEmote>()
        for (emote in messageEmotes) {
            val id = emote.id?.takeIf { it.isNotBlank() } ?: continue
            // ダウンロード済み動画用の localData エモートは対象外
            if (emote.localData != null) continue
            val start = emote.begin
            val end = emote.end.coerceAtMost(codePointLength - 1)
            if (start < 0 || start >= codePointLength || end < start) continue
            val local = localTwitchEmotes.firstOrNull { it.id == id && it.localData == null }
            val url1x = emote.url1x?.takeIf { it.isNotBlank() }
                ?: local?.url1x?.takeIf { it.isNotBlank() }
                ?: continue
            val url2x = emote.url2x?.takeIf { it.isNotBlank() }
                ?: local?.url2x?.takeIf { it.isNotBlank() }
            val url4x = emote.url4x?.takeIf { it.isNotBlank() }
                ?: local?.url4x?.takeIf { it.isNotBlank() }
            candidates.add(
                DanmakuEmote(
                    start = start,
                    endInclusive = end,
                    key = "twitch:$id",
                    url1x = url1x,
                    url2x = url2x,
                    url4x = url4x,
                )
            )
        }
        val result = mutableListOf<DanmakuEmote>()
        for (candidate in candidates.sortedBy { it.start }) {
            if (result.none { overlaps(it, candidate) }) {
                result.add(candidate)
            }
        }
        return result
    }

    private fun convertThirdPartyEmotes(
        text: String,
        bodyMessage: ChatMessage,
        personalEmoteSets: Map<String, List<Emote>>,
        stvUsers: List<STVUser>,
        thirdPartyEmotes: List<Emote>,
        occupied: List<DanmakuEmote>,
    ): List<DanmakuEmote> {
        if (thirdPartyEmotes.isEmpty() && personalEmoteSets.isEmpty()) return emptyList()
        val personalEmotes = bodyMessage.userId?.let { userId ->
            stvUsers.firstOrNull { it.userId == userId }?.emoteSetId?.let { setId ->
                personalEmoteSets[setId]
            }
        }
        val result = mutableListOf<DanmakuEmote>()
        var utf16Offset = 0
        var codePointOffset = 0
        while (utf16Offset <= text.length) {
            val space = text.indexOf(' ', utf16Offset)
            val wordEnd = if (space == -1) text.length else space
            val wordCodePoints = text.codePointCount(utf16Offset, wordEnd)
            if (wordCodePoints > 0) {
                val word = text.substring(utf16Offset, wordEnd)
                val start = codePointOffset
                val endInclusive = codePointOffset + wordCodePoints - 1
                val isOccupied = occupied.any { overlaps(start, endInclusive, it) } ||
                    result.any { overlaps(start, endInclusive, it) }
                if (!isOccupied) {
                    val emote = personalEmotes?.firstOrNull { it.name == word }
                        ?: thirdPartyEmotes.firstOrNull { it.name == word }
                    if (emote != null && emote.localData == null) {
                        val url1x = emote.url1x?.takeIf { it.isNotBlank() }
                        if (url1x != null) {
                            result.add(
                                DanmakuEmote(
                                    start = start,
                                    endInclusive = endInclusive,
                                    key = emoteKey(emote),
                                    url1x = url1x,
                                    url2x = emote.url2x?.takeIf { it.isNotBlank() },
                                    url4x = emote.url4x?.takeIf { it.isNotBlank() },
                                )
                            )
                        }
                    }
                }
            }
            if (space == -1) break
            codePointOffset += wordCodePoints + 1
            utf16Offset = space + 1
        }
        return result
    }

    private fun emoteKey(emote: Emote): String {
        val source = when (emote.source) {
            Emote.PERSONAL_STV, Emote.CHANNEL_STV, Emote.GLOBAL_STV -> "7tv"
            Emote.CHANNEL_BTTV, Emote.GLOBAL_BTTV -> "bttv"
            Emote.CHANNEL_FFZ, Emote.GLOBAL_FFZ -> "ffz"
            else -> "emote"
        }
        return "$source:${emote.name}"
    }

    private fun overlaps(a: DanmakuEmote, b: DanmakuEmote): Boolean =
        a.start <= b.endInclusive && b.start <= a.endInclusive

    private fun overlaps(start: Int, endInclusive: Int, other: DanmakuEmote): Boolean =
        start <= other.endInclusive && other.start <= endInclusive
}
