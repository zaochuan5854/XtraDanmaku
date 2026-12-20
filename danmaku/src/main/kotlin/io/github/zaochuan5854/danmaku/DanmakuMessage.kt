package io.github.zaochuan5854.danmaku

/**
 * 弾幕として流すコメント 1 件。ユーザー名は持たない。
 *
 * 【モジュール間の契約】:app はこの型を作り、:danmaku はこの型だけを受け取る。変更はオーケストレーターが行う。
 *
 * @property id メッセージ ID (無ければ空文字)。
 * @property text 本文。
 * @property emotes 本文中のエモート。[DanmakuEmote.start] の昇順で、範囲は重ならない。
 */
data class DanmakuMessage(
    val id: String,
    val text: String,
    val emotes: List<DanmakuEmote>,
)

/**
 * 本文中のエモート 1 か所。Twitch / BTTV / FFZ / 7TV のどれでもよい。
 *
 * 位置は **Unicode コードポイント単位** (UTF-16 の char 単位ではない)。Twitch の `emotes` タグと同じ数え方。
 *
 * @property start 開始位置 (コードポイント、含む)。
 * @property endInclusive 終了位置 (コードポイント、含む)。
 * @property key エモート画像のキャッシュキー。同じ画像なら同じ値 (例: `"twitch:25"`, `"7tv:<id>"`)。
 *   解像度は含めない (:danmaku が解像度を付けて使う)。
 * @property url1x 1 倍 (約 28px) の画像 URL。
 * @property url2x 2 倍の画像 URL。無ければ null。
 * @property url4x 4 倍 (または最大) の画像 URL。無ければ null。
 *   アニメーション画像 (GIF / WebP) でもよい。:danmaku は最初のコマを静止画として描く。
 */
data class DanmakuEmote(
    val start: Int,
    val endInclusive: Int,
    val key: String,
    val url1x: String,
    val url2x: String?,
    val url4x: String?,
)
