package io.github.zaochuan5854.danmaku

/** [DanmakuSettings] と画面のハードウェアリフレッシュレートから解決した、実際に使う値。 */
internal data class EffectiveDanmakuSettings(
    val frameRateDivisor: Int,
    val fps: Float,
    val maxComments: Int,
    val showEmotes: Boolean,
    val adpfEnabled: Boolean,
    val preferPowerEfficiency: Boolean,
    val lowResolution: Boolean,
)

/**
 * 設定と画面のハードウェアリフレッシュレートから、エンジンとレンダラが使う値を求める純粋な計算。
 * 見た目の設定 (文字サイズ・色・不透明度・表示範囲・流れる時間) はプリセットの対象外。
 */
internal object DanmakuSettingsResolver {
    /** 画面情報が取れないときの仮のリフレッシュレート。表示情報が届いたら再解決する。 */
    private const val FALLBACK_HARDWARE_HZ = 60f

    /** バランスが選ぶ fps の上限。 */
    const val BALANCE_MAX_FPS: Float = 72f

    /** バッテリーが選ぶ fps の上限。 */
    const val BATTERY_MAX_FPS: Float = 36f

    fun resolve(settings: DanmakuSettings, hardwareHz: Float): EffectiveDanmakuSettings {
        val hz = FrameRateOptions.normalizeHardwareHz(hardwareHz).let { hz ->
            if (hz > 0f) hz else FALLBACK_HARDWARE_HZ
        }
        return when (settings.preset) {
            DanmakuPowerPreset.PERFORMANCE -> EffectiveDanmakuSettings(
                frameRateDivisor = 1,
                fps = hz,
                maxComments = 100,
                showEmotes = true,
                adpfEnabled = true,
                preferPowerEfficiency = false,
                lowResolution = false,
            )

            DanmakuPowerPreset.BALANCE -> {
                val option = FrameRateOptions.optionsFor(hz)
                    .firstOrNull { it.fps <= BALANCE_MAX_FPS }
                    ?: FrameRateOptions.optionsFor(hz).lastOrNull()
                    ?: FrameRateOption(1, hz)
                EffectiveDanmakuSettings(
                    frameRateDivisor = option.divisor,
                    fps = option.fps,
                    maxComments = 50,
                    showEmotes = true,
                    adpfEnabled = true,
                    preferPowerEfficiency = true,
                    lowResolution = false,
                )
            }

            DanmakuPowerPreset.BATTERY -> {
                val option = FrameRateOptions.optionsFor(hz)
                    .firstOrNull { it.fps <= BATTERY_MAX_FPS }
                    ?: FrameRateOptions.optionsFor(hz).lastOrNull()
                    ?: FrameRateOption(2, hz / 2f)
                EffectiveDanmakuSettings(
                    frameRateDivisor = option.divisor,
                    fps = option.fps,
                    maxComments = 30,
                    showEmotes = true,
                    adpfEnabled = true,
                    preferPowerEfficiency = true,
                    lowResolution = false,
                )
            }

            DanmakuPowerPreset.CUSTOM -> {
                val custom = settings.custom
                val option = FrameRateOptions.optionForStoredDivisor(hz, custom.frameRateDivisor)
                    ?: FrameRateOption(1, hz)
                EffectiveDanmakuSettings(
                    frameRateDivisor = option.divisor,
                    fps = option.fps,
                    maxComments = custom.maxComments.coerceIn(DanmakuSettings.MAX_COMMENTS_RANGE),
                    showEmotes = custom.showEmotes,
                    adpfEnabled = custom.adpfEnabled,
                    preferPowerEfficiency = true,
                    lowResolution = custom.lowResolution,
                )
            }
        }
    }

    /**
     * 不透明度 (%) をレイヤーの alpha (0..1) に直す。
     * 元のオーバーレイウィンドウのような上限 (0.8) は付けない。
     */
    fun layerAlpha(opacityPercent: Int): Float =
        opacityPercent.coerceIn(DanmakuSettings.OPACITY_RANGE) / 100f
}
