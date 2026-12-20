package io.github.zaochuan5854.danmaku.render

import io.github.zaochuan5854.danmaku.DanmakuEmote
import io.github.zaochuan5854.danmaku.DanmakuMessage

/**
 * コメント本文を、文字の部分とエモートの部分に分けた 1 要素。
 */
sealed interface CommentSegment {
    /** 通常の文字列。 */
    data class Text(val text: String) : CommentSegment

    /**
     * エモート 1 か所。
     *
     * @property emote 本文中のエモート (位置はコードポイント単位)。画像 URL とキャッシュキーを持つ。
     * @property name 本文中の元の文字列 (画像を表示できないときの代わりに描く)。
     */
    data class Emote(val emote: DanmakuEmote, val name: String) : CommentSegment
}

/**
 * [DanmakuMessage] の本文を [CommentSegment] の並びに分割する。Android に依存しない純粋な関数。
 *
 * - 位置は [DanmakuMessage.emotes] と同じく Unicode コードポイント単位。サロゲートペア (絵文字) を
 *   1 文字として扱う。
 * - 範囲は渡された順に調べる。範囲外 (`start < 0`、`endInclusive >= コードポイント数`)、
 *   逆順 (`start > endInclusive`)、および既に採用した範囲と重なる (または前の範囲より前に戻る)
 *   範囲は無視し、その部分は文字として扱う。
 * - 本文が空なら空のリストを返す。
 */
fun splitComment(message: DanmakuMessage): List<CommentSegment> {
    val text = message.text
    val codePointCount = text.codePointCount(0, text.length)
    if (codePointCount == 0) return emptyList()

    val segments = ArrayList<CommentSegment>()
    var textStartCodePoint = 0
    var lastAcceptedEnd = -1

    for (range in message.emotes) {
        val start = range.start
        val end = range.endInclusive
        val isValid = start >= 0 &&
            end < codePointCount &&
            start <= end &&
            start > lastAcceptedEnd
        if (!isValid) continue

        if (start > textStartCodePoint) {
            val from = text.offsetByCodePoints(0, textStartCodePoint)
            val to = text.offsetByCodePoints(0, start)
            segments.add(CommentSegment.Text(text.substring(from, to)))
        }
        val emoteFrom = text.offsetByCodePoints(0, start)
        val emoteTo = text.offsetByCodePoints(0, end + 1)
        segments.add(
            CommentSegment.Emote(
                emote = range,
                name = text.substring(emoteFrom, emoteTo),
            ),
        )
        textStartCodePoint = end + 1
        lastAcceptedEnd = end
    }

    if (textStartCodePoint < codePointCount) {
        val from = text.offsetByCodePoints(0, textStartCodePoint)
        segments.add(CommentSegment.Text(text.substring(from)))
    }
    return segments
}
