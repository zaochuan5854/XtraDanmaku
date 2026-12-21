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

    /** テスト・単発用。リストから索引を作って変換する。 */
    fun convert(
        message: ChatMessage,
        localTwitchEmotes: List<TwitchEmote> = emptyList(),
        thirdPartyEmotes: List<Emote> = emptyList(),
        personalEmoteSets: Map<String, List<Emote>> = emptyMap(),
        stvUsers: List<STVUser> = emptyList(),
    ): DanmakuMessage? = convert(
        message = message,
        index = DanmakuEmoteIndex.build(localTwitchEmotes, thirdPartyEmotes, personalEmoteSets),
        personalEmoteSetIdOf = { userId -> stvUsers.firstOrNull { it.userId == userId }?.emoteSetId },
    )

    /**
     * [message] を変換する。流さないものは null。
     *
     * - 対象は本文のある通常のユーザーメッセージ ([ChatMessage.USER_MESSAGE]) だけ。
     *   [ChatMessage.REPLY_MESSAGE] はチャット欄の「返信先の引用」の行で、返信の本文は別の
     *   USER_MESSAGE として届くので流さない (流すと過去の発言が重複して流れる)。
     * - [personalEmoteSetIdOf] は送信者のユーザー ID から 7TV 個人エモートセットの ID を返す。
     */
    fun convert(
        message: ChatMessage,
        index: DanmakuEmoteIndex,
        personalEmoteSetIdOf: (String) -> String?,
    ): DanmakuMessage? {
        if (message.type != ChatMessage.USER_MESSAGE) return null
        if (!message.systemMsg.isNullOrBlank()) return null
        val text = message.message
        if (text.isNullOrBlank()) return null

        val codePointLength = text.codePointCount(0, text.length)
        if (codePointLength == 0) return null

        val twitchEmotes = convertTwitchEmotes(
            codePointLength = codePointLength,
            messageEmotes = message.emotes,
            index = index,
        )
        val personalEmotes = message.userId
            ?.let(personalEmoteSetIdOf)
            ?.let(index::personalSet)
        val thirdPartyEmotes = convertThirdPartyEmotes(
            text = text,
            personalEmotes = personalEmotes,
            index = index,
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
        index: DanmakuEmoteIndex,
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
            val local = index.localTwitch(id)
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

    /**
     * 先読み ([io.github.zaochuan5854.danmaku.DanmakuSession.prefetchEmotes]) 用に、
     * サードパーティのエモート一覧を [DanmakuEmote] に変換する。位置は使わないので 0。
     * 画像 URL が無いものと `localData` のものは除く。
     */
    fun prefetchEmotes(emotes: Collection<Emote>): List<DanmakuEmote> =
        emotes.mapNotNull { toDanmakuEmote(it, start = 0, endInclusive = 0) }

    private fun convertThirdPartyEmotes(
        text: String,
        personalEmotes: Map<String, Emote>?,
        index: DanmakuEmoteIndex,
        occupied: List<DanmakuEmote>,
    ): List<DanmakuEmote> {
        if (index.thirdPartyIsEmpty && personalEmotes.isNullOrEmpty()) return emptyList()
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
                    val emote = personalEmotes?.get(word) ?: index.thirdParty(word)
                    if (emote != null) {
                        toDanmakuEmote(emote, start, endInclusive)?.let { result.add(it) }
                    }
                }
            }
            if (space == -1) break
            codePointOffset += wordCodePoints + 1
            utf16Offset = space + 1
        }
        return result
    }

    private fun toDanmakuEmote(emote: Emote, start: Int, endInclusive: Int): DanmakuEmote? {
        if (emote.localData != null) return null
        val url1x = emote.url1x?.takeIf { it.isNotBlank() } ?: return null
        return DanmakuEmote(
            start = start,
            endInclusive = endInclusive,
            key = emoteKey(emote),
            url1x = url1x,
            url2x = emote.url2x?.takeIf { it.isNotBlank() },
            url4x = emote.url4x?.takeIf { it.isNotBlank() },
        )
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

/**
 * エモートを名前・ID で引く索引。メッセージごとにエモート一覧 (7TV などで数千件になる) を
 * 走査しないよう、一覧が変わったときだけ作り直す。作った後は読み取り専用なので、どのスレッドから読んでもよい。
 * 同じ名前が複数あるときは、チャット欄 (`ChatAdapterUtils`) と同じく一覧で先に出てくる方を使う。
 */
class DanmakuEmoteIndex private constructor(
    private val localTwitchById: Map<String, TwitchEmote>,
    private val thirdPartyByName: Map<String, Emote>,
    private val personalSets: Map<String, Map<String, Emote>>,
) {
    val thirdPartyIsEmpty: Boolean get() = thirdPartyByName.isEmpty()

    fun localTwitch(id: String): TwitchEmote? = localTwitchById[id]

    fun thirdParty(name: String): Emote? = thirdPartyByName[name]

    fun personalSet(setId: String): Map<String, Emote>? = personalSets[setId]

    companion object {
        val EMPTY = DanmakuEmoteIndex(emptyMap(), emptyMap(), emptyMap())

        fun build(
            localTwitchEmotes: List<TwitchEmote>,
            thirdPartyEmotes: List<Emote>,
            personalEmoteSets: Map<String, List<Emote>>,
        ): DanmakuEmoteIndex = DanmakuEmoteIndex(
            localTwitchById = HashMap<String, TwitchEmote>().apply {
                for (emote in localTwitchEmotes) {
                    val id = emote.id ?: continue
                    if (emote.localData == null) putIfAbsent(id, emote)
                }
            },
            thirdPartyByName = byName(thirdPartyEmotes),
            personalSets = personalEmoteSets.mapValues { (_, emotes) -> byName(emotes) },
        )

        private fun byName(emotes: List<Emote>): Map<String, Emote> =
            HashMap<String, Emote>(emotes.size * 2).apply {
                for (emote in emotes) {
                    val name = emote.name ?: continue
                    putIfAbsent(name, emote)
                }
            }
    }
}
