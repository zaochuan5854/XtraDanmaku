package io.github.zaochuan5854.danmaku

/**
 * 弾幕の設定。元の twitch-comment-overlay の `OverlaySettings` から、オーバーレイウィンドウ固有の
 * もの (alpha の上限など) を除いたもの。
 *
 * 【モジュール間の契約】:app が SharedPreferences から作り、:danmaku が使う。変更はオーケストレーターが行う。
 *
 * フレームレート・最大同時表示数・エモート表示・ADPF・低解像度描画は電力プリセット ([preset]) で決まる。
 * [preset] が [DanmakuPowerPreset.CUSTOM] のときだけ [custom] の値を使う。
 * 見た目の設定 (流れる時間・文字サイズ・色・不透明度・表示範囲) はプリセットの対象外。
 */
data class DanmakuSettings(
    /** 流れる時間 (画面を横切る秒数)。[DURATION_RANGE]。 */
    val durationSec: Float = 4f,
    /**
     * 文字サイズ (sp)。[TEXT_SIZE_RANGE]。全画面 (動画の高さ = 画面の短辺) のときの大きさで、
     * 動画の表示が小さいときは高さの比で縮める (縦画面でもほぼ同じ行数が入る)。
     */
    val textSizeSp: Float = 28f,
    /** 表示範囲。描画領域の上端から何 % まで。[DISPLAY_AREA_RANGE]。 */
    val displayAreaPercent: Int = 100,
    /** 文字の色 (0xRRGGBB)。 */
    val textColor: Int = 0xFFFFFF,
    /** 縁取りの色 (0xRRGGBB)。 */
    val outlineColor: Int = 0x000000,
    /** 不透明度 (%)。[OPACITY_RANGE]。レイヤーの alpha で適用する (描画コストなし、上限なし)。 */
    val opacityPercent: Int = 100,
    /** 電力プリセット。 */
    val preset: DanmakuPowerPreset = DanmakuPowerPreset.BALANCE,
    /** カスタムプリセットの値。 */
    val custom: DanmakuCustomPower = DanmakuCustomPower(),
) {
    companion object {
        val DURATION_RANGE = 2f..10f
        val TEXT_SIZE_RANGE = 12f..64f
        val DISPLAY_AREA_RANGE = 10..100
        val MAX_COMMENTS_RANGE = 10..300
        val OPACITY_RANGE = 10..100

        /** 色の選択肢 (ニコニコ動画の基本色に合わせた並び)。0xRRGGBB。 */
        val COLOR_PRESETS: List<Int> = listOf(
            0xFFFFFF, // white
            0xFF0000, // red
            0xFF8080, // pink
            0xFFC000, // orange
            0xFFFF00, // yellow
            0x00FF00, // green
            0x00FFFF, // cyan
            0x0000FF, // blue
            0xC000FF, // purple
            0x000000, // black
        )
    }

    /** 範囲外の値を範囲内に丸めたコピー。 */
    fun coerced(): DanmakuSettings = copy(
        durationSec = durationSec.coerceIn(DURATION_RANGE),
        textSizeSp = textSizeSp.coerceIn(TEXT_SIZE_RANGE),
        displayAreaPercent = displayAreaPercent.coerceIn(DISPLAY_AREA_RANGE),
        textColor = textColor and 0xFFFFFF,
        outlineColor = outlineColor and 0xFFFFFF,
        opacityPercent = opacityPercent.coerceIn(OPACITY_RANGE),
        custom = custom.copy(
            frameRateDivisor = custom.frameRateDivisor.coerceAtLeast(1),
            maxComments = custom.maxComments.coerceIn(MAX_COMMENTS_RANGE),
        ),
    )
}

/** 電力プリセット。内容は元リポジトリの README「Presets」と同じ。 */
enum class DanmakuPowerPreset {
    PERFORMANCE,
    BALANCE,
    BATTERY,
    CUSTOM,
}

/**
 * カスタムプリセットの値。フレームレートは fps ではなく画面のリフレッシュレートを割る整数
 * [frameRateDivisor] で持つ (fps = hz / d)。
 */
data class DanmakuCustomPower(
    val frameRateDivisor: Int = 2,
    val maxComments: Int = 50,
    val showEmotes: Boolean = true,
    val adpfEnabled: Boolean = true,
    val lowResolution: Boolean = false,
)
