package io.github.zaochuan5854.danmaku.render

import io.github.zaochuan5854.danmaku.DanmakuEmote

/**
 * エモート画像の解像度。描く高さ以上で最小の解像度の URL を選ぶのに使う。
 *
 * @property label キャッシュキーに付ける解像度の名前。
 * @property nominalHeightPx おおよその高さ (px)。
 */
enum class EmoteScale(val label: String, val nominalHeightPx: Int) {
    X1("1x", 28),
    X2("2x", 56),
    X4("4x", 112),
}

/**
 * 描くエモート 1 件について選んだ URL と解像度。
 *
 * @property emoteKey [DanmakuEmote.key]。
 * @property scale 選んだ解像度。
 * @property url 取得する画像 URL。
 */
data class EmoteTarget(
    val emoteKey: String,
    val scale: EmoteScale,
    val url: String,
) {
    /** メモリ・ディスク共通のキャッシュキー (エモートのキー + 解像度)。 */
    val cacheKey: String
        get() = EmoteUrls.cacheKey(emoteKey, scale)
}

/**
 * エモート画像の URL 選択とキャッシュキーの純粋な関数。
 *
 * Twitch のほか BTTV / FFZ / 7TV の URL も [DanmakuEmote] に入ってくるので、
 * URL を組み立てずに渡された中から選ぶ。
 */
object EmoteUrls {
    /** 描く高さ [requiredHeightPx] 以上で最小の解像度を選ぶ。最大の 4x より大きい場合は 4x。 */
    fun selectScale(requiredHeightPx: Float): EmoteScale = when {
        !(requiredHeightPx > EmoteScale.X1.nominalHeightPx) -> EmoteScale.X1
        requiredHeightPx <= EmoteScale.X2.nominalHeightPx -> EmoteScale.X2
        else -> EmoteScale.X4
    }

    /**
     * [emote] の画像 URL のうち、描く高さ [requiredHeightPx] 以上で最小の解像度のものを選ぶ。
     * 描く高さ以上の URL が無ければ、利用できる最大の解像度の URL を選ぶ。
     * 利用できる URL が 1 つも無ければ null。
     */
    fun selectTarget(emote: DanmakuEmote, requiredHeightPx: Float): EmoteTarget? {
        val available = ArrayList<Pair<EmoteScale, String>>(3)
        if (emote.url1x.isNotBlank()) available.add(EmoteScale.X1 to emote.url1x)
        emote.url2x?.takeIf { it.isNotBlank() }?.let { available.add(EmoteScale.X2 to it) }
        emote.url4x?.takeIf { it.isNotBlank() }?.let { available.add(EmoteScale.X4 to it) }
        if (available.isEmpty()) return null

        val required = if (requiredHeightPx.isFinite() && requiredHeightPx > 0f) {
            requiredHeightPx
        } else {
            0f
        }
        val chosen = available.firstOrNull { it.first.nominalHeightPx >= required }
            ?: available.last()
        return EmoteTarget(
            emoteKey = emote.key,
            scale = chosen.first,
            url = chosen.second,
        )
    }

    /**
     * [selected] を先頭に、同じエモートで [selected] より大きい解像度の候補を小さい順に並べる。
     * 選んだ解像度がキャッシュに無いとき、より大きい解像度で代用するために使う
     * (GL 側で描く高さに縮小する)。URL が無い解像度は含めない。
     */
    fun candidateTargets(emote: DanmakuEmote, selected: EmoteTarget): List<EmoteTarget> {
        val result = ArrayList<EmoteTarget>(3)
        result.add(selected)
        if (selected.scale < EmoteScale.X2) {
            emote.url2x?.takeIf { it.isNotBlank() }?.let {
                result.add(EmoteTarget(emote.key, EmoteScale.X2, it))
            }
        }
        if (selected.scale < EmoteScale.X4) {
            emote.url4x?.takeIf { it.isNotBlank() }?.let {
                result.add(EmoteTarget(emote.key, EmoteScale.X4, it))
            }
        }
        return result
    }

    /**
     * [candidateTargets] の中で最初に [isCached] が true になるものを返す。どれも無ければ null。
     * 選んだ解像度が無いときは、より大きい解像度のキャッシュを使う。
     */
    fun selectCachedTarget(
        emote: DanmakuEmote,
        selected: EmoteTarget,
        isCached: (EmoteTarget) -> Boolean,
    ): EmoteTarget? = candidateTargets(emote, selected).firstOrNull(isCached)

    /** キャッシュのキー (メモリ・ディスクで共通。エモートのキー + 解像度)。 */
    fun cacheKey(key: String, scale: EmoteScale): String = "${key}_${scale.label}"

    /** ディスクキャッシュのファイル名。キーに任意の文字が入るので安全な文字に直す。 */
    fun diskCacheFileName(key: String, scale: EmoteScale): String {
        val cacheKey = cacheKey(key, scale)
        val safe = buildString(cacheKey.length) {
            for (ch in cacheKey) {
                append(if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '_')
            }
        }
        val hash = cacheKey.hashCode().toUInt().toString(16)
        return "${safe.ifEmpty { "_" }}_$hash.img"
    }
}
