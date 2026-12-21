package io.github.zaochuan5854.danmaku.engine

import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.View
import io.github.zaochuan5854.danmaku.DanmakuGeometry
import io.github.zaochuan5854.danmaku.DanmakuMessage
import io.github.zaochuan5854.danmaku.DanmakuSettings
import io.github.zaochuan5854.danmaku.DanmakuSettingsResolver
import io.github.zaochuan5854.danmaku.EffectiveDanmakuSettings
import io.github.zaochuan5854.danmaku.FrameRateOptions
import io.github.zaochuan5854.danmaku.core.DanmakuField
import io.github.zaochuan5854.danmaku.core.FieldConfig
import io.github.zaochuan5854.danmaku.hardwareRefreshRateHz
import io.github.zaochuan5854.danmaku.render.CommentMotion
import io.github.zaochuan5854.danmaku.render.CommentRasterizer
import io.github.zaochuan5854.danmaku.render.CommentRenderer
import io.github.zaochuan5854.danmaku.render.CommentStyle
import io.github.zaochuan5854.danmaku.render.LayerControlRenderer
import io.github.zaochuan5854.danmaku.render.LowResolutionRenderer
import io.github.zaochuan5854.danmaku.render.PresentationTimeRenderer
import io.github.zaochuan5854.danmaku.render.RasterizedComment
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * 受信したコメントをビットマップ化し、配置計算 (danmaku-core) を経て描画するエンジン。
 *
 * スレッド:
 * - 公開メソッドはすべてメインスレッドから呼ばれる。
 * - [CommentRenderer] のメソッドと [DanmakuField] の操作は、専用の [HandlerThread] (エンジンスレッド) だけで行う。
 * - 供給元の Flow の収集と rasterize は、1 本のワーカー
 *   (`Dispatchers.Default.limitedParallelism(1)`) で順番に行う。エモート画像の読み込み
 *   (`loadEmotes`) だけは別の IO コルーチンで並行に待ち、終わったらワーカーに戻して rasterize する。
 * - 描画ループはエンジンスレッドで回す。既定の [FramePacing.PRESENT] では、次に表示する
 *   vsync の手前に Handler の 1 回の起床で描き、`EGL_ANDROID_presentation_time` で表示時刻を
 *   指定する (GL 版で拡張が使えるとき)。Canvas 版や拡張が使えない端末では
 *   [FramePacing.CHOREOGRAPHER] のフレームコールバックにフォールバックする。
 *   アクティブなコメントが 0 件になったらループを止める。
 * - ADPF (`PerformanceHintManager`) が有効なら、描画スレッドの 1 フレームの実時間を報告する。
 * - 低解像度描画が有効なら、GL 版の描画バッファを縦横 0.75 倍にする。
 */
class CommentOverlayEngine(
    private val renderer: CommentRenderer,
    private val rasterizer: CommentRasterizer,
    /** sp → px の換算 (呼び出し側が TypedValue.applyDimension などで用意する)。 */
    private val spToPx: (Float) -> Float,
    /** 文字サイズの基準の高さ (画面の短辺、px)。ワーカースレッドから呼ぶ。[DanmakuGeometry.textScale]。 */
    private val referenceHeightPx: () -> Int = { 0 },
    /** フレームタイミング方式 (デバッグ・計測用に切り替え可能)。 */
    private val pacing: FramePacing = FramePacing.PRESENT,
) {
    // --- 複数スレッドから読む状態 ---
    @Volatile private var released = false
    @Volatile private var renderingEnabled = true
    @Volatile private var currentSettings: DanmakuSettings = DanmakuSettings().coerced()
    @Volatile private var hardwareRefreshRateHz: Float = 0f
    @Volatile private var effective: EffectiveDanmakuSettings =
        DanmakuSettingsResolver.resolve(currentSettings, hardwareRefreshRateHz)

    /** アクティブなコメント数。ワーカーがビットマップ化前に読む。 */
    @Volatile private var activeCount = 0

    /** start ごとに増やし、古い供給元から届いた結果を捨てる。 */
    private val activeGeneration = AtomicLong(0L)

    // --- メインスレッドで作る・触るもの ---
    private val view: View = renderer.view
    private val adpfController = AdpfController(view.context)
    private val engineThread = HandlerThread(THREAD_NAME).apply { start() }
    private val engineHandler = Handler(engineThread.looper)
    private val engineScope = CoroutineScope(SupervisorJob())
    private val workerDispatcher = Dispatchers.Default.limitedParallelism(1)
    private var sourceJob: Job? = null

    /**
     * [CommentRasterizer.rasterize] は同時に呼べない (Paint などを使い回す)。
     * rasterize は 1 本のワーカーから呼ぶが、念のため排他する。
     */
    private val rasterizeMutex = Mutex()
    private val rasterPipeline = CommentRasterPipeline(
        rasterizer = rasterizer,
        rasterizeLock = rasterizeMutex,
        workerDispatcher = workerDispatcher,
        ioDispatcher = Dispatchers.IO,
        scope = engineScope,
        isValid = { generation ->
            renderingEnabled && !released && generation == activeGeneration.get()
        },
        canRasterize = { generation ->
            renderingEnabled && !released && generation == activeGeneration.get() &&
                activeCount < effective.maxComments
        },
        rasterizeAction = { message, style, emotes ->
            Trace.beginSection(TRACE_RASTERIZE)
            try {
                rasterizer.rasterize(message, style, emotes)
            } finally {
                Trace.endSection()
            }
        },
        onReady = { generation, comment ->
            engineHandler.post { onCommentReady(generation, comment) }
        },
        onRecycle = ::recycleTextBitmap,
        onError = { e -> Log.w(TAG, "Failed to rasterize comment", e) },
    )
    private var lastLayoutWidth = -1
    private var lastLayoutHeight = -1

    // --- エンジンスレッドだけが読み書きする状態 ---
    private var choreographer: Choreographer? = null
    private val field = DanmakuField(
        capacity = MAX_CAPACITY,
        config = FieldConfig(1f, 1f, currentSettings.durationSec.toDouble()),
    )
    private var hasValidSize = false
    /** SurfaceView の論理サイズ (px)。 */
    private var layoutWidthPx = 0
    /** ワーカースレッドも文字サイズの倍率のために読む。 */
    @Volatile private var layoutHeightPx = 0
    /** 配置計算に使う表示領域の高さ H (表面ビューの高さ × 表示範囲 %)。 */
    private var fieldHeightPx = 0
    private var appliedDurationSec = currentSettings.durationSec
    private var appliedDisplayAreaPercent = currentSettings.displayAreaPercent
    private var appliedOpacityPercent = currentSettings.opacityPercent
    private var appliedEffective: EffectiveDanmakuSettings? = null
    private var appliedTargetIntervalNanos = 0L
    private var appliedVsyncPeriodNanos = 0L
    private var nominalVsyncPeriodNanos = 0L
    private var measuredVsyncPeriodNanos = 0L
    private var engineThreadId = 0
    private var frameLoopRunning = false
    private var lastDrawnFrameTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS

    // 1 フレーム 1 起床の表示時刻指定モード (PRESENT) の状態。
    private var usingPresentPacing = false
    private var phaseNanos = 0L
    private var phaseCalibratedAtNanos = 0L
    private var phaseRequestInFlight = false
    private var waitingForInitialPhase = false
    private var lastPhaseSampleNanos = 0L
    private var lastPresentationTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
    private var presentationDueNanos = 0L
    private var pendingPresentationTimeNanos = 0L
    private var pendingDueNanos = 0L
    private val pendingComments = PendingCommentQueue<PendingComment>(System::nanoTime)

    private class PendingComment(
        val generation: Long,
        val comment: RasterizedComment,
    )

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        onFrame(frameTimeNanos)
    }

    private val presentFrameRunnable = Runnable { onPresentFrame() }

    private val pendingDrainRunnable = Runnable { drainPendingComments() }

    private val phaseCallback = Choreographer.FrameCallback { frameTimeNanos ->
        onPhaseCalibrated(frameTimeNanos)
    }

    private val periodFollowUpRunnable = Runnable { requestPhaseCalibration() }

    private val layoutChangeListener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
        val width = right - left
        val height = bottom - top
        if (width == lastLayoutWidth && height == lastLayoutHeight) return@OnLayoutChangeListener
        lastLayoutWidth = width
        lastLayoutHeight = height
        postOnEngine { onViewSizeChanged(width, height) }
    }

    /** 表示中ディスプレイ (既定ディスプレイ) のリフレッシュレートをメインスレッドで読むためのもの。 */
    private val displayManager: DisplayManager? = view.context.getSystemService(DisplayManager::class.java)
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) updateRefreshRate()
        }
    }

    init {
        field.onEvicted = { slot -> onSlotEvicted(slot) }
        val initialDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: view.display
        hardwareRefreshRateHz = initialDisplay?.hardwareRefreshRateHz() ?: 0f
        effective = DanmakuSettingsResolver.resolve(currentSettings, hardwareRefreshRateHz)
        val initialVsyncPeriodNanos =
            EngineMath.vsyncPeriodNanos(initialDisplay?.mode?.refreshRate ?: 0f)

        engineHandler.post { initializeOnEngine() }

        val initialWidth = view.width
        val initialHeight = view.height
        lastLayoutWidth = initialWidth
        lastLayoutHeight = initialHeight
        if (initialWidth > 0 && initialHeight > 0) {
            postOnEngine { onViewSizeChanged(initialWidth, initialHeight) }
        }
        view.addOnLayoutChangeListener(layoutChangeListener)

        displayManager?.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        postOnEngine { onDisplayInfoChanged(initialVsyncPeriodNanos) }
    }

    /**
     * コメントの供給元を設定して受け付けを始める。
     * 既に供給元があれば止めて置き換える (流れているコメントは消さない)。
     */
    fun start(messages: Flow<DanmakuMessage>) {
        if (released) return
        cancelSource()
        sourceJob = engineScope.launch(workerDispatcher) {
            try {
                messages
                    .buffer(BUFFER_CAPACITY, BufferOverflow.DROP_OLDEST)
                    .collect { message -> processMessage(message) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Comment source failed", e)
            }
        }
    }

    /** 供給元を止める。流れているコメントはそのまま流れきる。 */
    fun stopSource() {
        if (released) return
        cancelSource()
    }

    /**
     * 設定を反映する。流れる時間・フレームレート・文字サイズ・色・エモート表示・最大同時表示数・
     * ADPF・低解像度描画が対象。変更後に届いたコメントから反映し、流れているコメントはそのまま流す。
     * 不透明度と表示範囲はすぐに反映する。
     */
    fun updateSettings(settings: DanmakuSettings) {
        if (released) return
        currentSettings = settings.coerced()
        publishEffective()
        postOnEngine { applySettingsOnEngine() }
    }

    /** 流れているコメントを全部消す (供給元はそのまま)。 */
    fun clear() {
        if (released) return
        // 待っているエモートの結果や描画中のコメントも、この世代のものは捨てる。
        activeGeneration.incrementAndGet()
        postOnEngine {
            stopFrameLoop()
            field.clear()
            activeCount = 0
            dropPendingComments()
            renderer.clear()
            hideLayer()
        }
    }

    private fun publishEffective() {
        effective = DanmakuSettingsResolver.resolve(currentSettings, hardwareRefreshRateHz)
    }

    /**
     * false (一時停止中・画面オフ) なら描画ループを止め、流れているコメントを全部消す。
     * false の間は届いたコメントをビットマップ化せずに捨てる。true で受け付けを再開する。
     */
    fun setRenderingEnabled(enabled: Boolean) {
        if (released) return
        if (renderingEnabled == enabled) return
        renderingEnabled = enabled
        if (!enabled) {
            // 止めた時点で待っていたエモートの結果も、再開後に流れないよう世代を進める。
            activeGeneration.incrementAndGet()
            engineHandler.post {
                if (released) return@post
                stopFrameLoop()
                field.clear()
                activeCount = 0
                dropPendingComments()
                renderer.clear()
                hideLayer()
            }
        }
    }

    /** すべて止めて [CommentRenderer.release] を呼び、エンジンスレッドを終了する。 */
    fun release() {
        if (released) return
        released = true
        renderingEnabled = false
        cancelSource()
        engineScope.cancel()
        view.removeOnLayoutChangeListener(layoutChangeListener)
        displayManager?.unregisterDisplayListener(displayListener)
        engineHandler.post {
            stopFrameLoop()
            field.clear()
            activeCount = 0
            dropPendingComments()
            hideLayer()
            try {
                renderer.release()
            } finally {
                adpfController.close()
                Looper.myLooper()?.quitSafely()
            }
        }
    }

    private fun postOnEngine(action: () -> Unit) {
        if (released) return
        engineHandler.post {
            if (!released) action()
        }
    }

    private fun cancelSource() {
        activeGeneration.incrementAndGet()
        sourceJob?.cancel()
        sourceJob = null
    }

    /**
     * 表示中ディスプレイのハードウェアリフレッシュレートと現在の vsync 周期をメインスレッドで読み、
     * プリセットを再解決してエンジンスレッドへ渡す。画面のモードは変えない (読むだけ)。
     * ハードウェアリフレッシュレートは同じ物理サイズのサポートモードの最大値を使う
     * (アプリが 60fps を要求すると現在のモードが 60Hz に落ちるため)。
     */
    private fun updateRefreshRate() {
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: view.display
        hardwareRefreshRateHz = display?.hardwareRefreshRateHz() ?: 0f
        publishEffective()
        val refreshRateHz = display?.mode?.refreshRate ?: 0f
        val periodNanos = EngineMath.vsyncPeriodNanos(refreshRateHz)
        postOnEngine { onDisplayInfoChanged(periodNanos) }
    }

    private fun onDisplayInfoChanged(periodNanos: Long) {
        onVsyncPeriodChanged(periodNanos)
        applyEffectiveOnEngine()
    }

    // --- ワーカースレッド ---

    private suspend fun processMessage(message: DanmakuMessage) {
        val generation = activeGeneration.get()
        val settings = currentSettings
        val resolved = effective
        if (!renderingEnabled || released || generation != activeGeneration.get()) return
        if (activeCount >= resolved.maxComments) return

        val style = CommentStyle(
            textSizePx = spToPx(settings.textSizeSp) *
                DanmakuGeometry.textScale(layoutHeightPx, referenceHeightPx()),
            textColorArgb = settings.textColor or OPAQUE_ALPHA,
            outlineColorArgb = settings.outlineColor or OPAQUE_ALPHA,
            showEmotes = resolved.showEmotes,
        )
        rasterPipeline.process(message, style, generation)
    }

    /** コメントを捨てる。文字の被覆率バッファだけをプールへ返し、エモート画像はキャッシュと共有なので触らない。 */
    private fun recycleTextBitmap(comment: RasterizedComment) {
        comment.textCoverage?.release()
    }

    // --- エンジンスレッド ---

    private fun initializeOnEngine() {
        choreographer = Choreographer.getInstance()
        engineThreadId = Process.myTid()
        val settings = currentSettings
        renderer.setTextColors(
            textArgb = settings.textColor or OPAQUE_ALPHA,
            outlineArgb = settings.outlineColor or OPAQUE_ALPHA,
        )
        appliedDurationSec = settings.durationSec
        appliedDisplayAreaPercent = settings.displayAreaPercent
        appliedOpacityPercent = settings.opacityPercent
        val layer = renderer as? LayerControlRenderer
        layer?.setLayerVisible(false)
        layer?.setLayerAlpha(DanmakuSettingsResolver.layerAlpha(settings.opacityPercent))
        applyEffectiveOnEngine()
    }

    private fun applySettingsOnEngine() {
        val settings = currentSettings
        renderer.setTextColors(
            textArgb = settings.textColor or OPAQUE_ALPHA,
            outlineArgb = settings.outlineColor or OPAQUE_ALPHA,
        )
        if (settings.durationSec != appliedDurationSec ||
            settings.displayAreaPercent != appliedDisplayAreaPercent
        ) {
            appliedDurationSec = settings.durationSec
            appliedDisplayAreaPercent = settings.displayAreaPercent
            if (hasValidSize) {
                fieldHeightPx = DanmakuGeometry.visibleHeightPx(
                    layoutHeightPx,
                    settings.displayAreaPercent,
                )
                (renderer as? LayerControlRenderer)?.setVisibleHeightPx(fieldHeightPx)
                if (layoutWidthPx > 0 && fieldHeightPx > 0) {
                    field.updateConfig(
                        FieldConfig(
                            widthPx = layoutWidthPx.toFloat(),
                            heightPx = fieldHeightPx.toFloat(),
                            durationSec = settings.durationSec.toDouble(),
                        ),
                    )
                }
            }
        }
        applyLayerControls(settings)
        applyEffectiveOnEngine()
    }

    /** 不透明度 (レイヤーの alpha) を反映する。描画コストなしで即座に効く。 */
    private fun applyLayerControls(settings: DanmakuSettings) {
        val layer = renderer as? LayerControlRenderer ?: return
        if (settings.opacityPercent != appliedOpacityPercent) {
            appliedOpacityPercent = settings.opacityPercent
            layer.setLayerAlpha(DanmakuSettingsResolver.layerAlpha(settings.opacityPercent))
        }
    }

    private fun showLayer() {
        (renderer as? LayerControlRenderer)?.setLayerVisible(true)
    }

    private fun hideLayer() {
        (renderer as? LayerControlRenderer)?.setLayerVisible(false)
    }

    private fun applyEffectiveOnEngine() {
        val next = effective
        val previous = appliedEffective
        appliedEffective = next

        if (previous == null ||
            next.frameRateDivisor != previous.frameRateDivisor ||
            next.fps != previous.fps
        ) {
            renderer.setFrameRate(next.fps)
        }
        if (previous == null || next.lowResolution != previous.lowResolution) {
            (renderer as? LowResolutionRenderer)?.setLowResolution(next.lowResolution)
        }

        val target = resolvedTargetIntervalNanos(next)
        val adpfChanged = previous == null ||
            next.adpfEnabled != previous.adpfEnabled ||
            next.preferPowerEfficiency != previous.preferPowerEfficiency ||
            appliedTargetIntervalNanos != target
        if (adpfChanged) {
            appliedTargetIntervalNanos = target
            adpfController.setEnabled(
                enabled = next.adpfEnabled,
                threadId = engineThreadId,
                targetNanos = target,
                preferPowerEfficiency = next.preferPowerEfficiency,
            )
        }
        if (previous != next) {
            Log.i(
                TAG,
                "Effective settings: preset=${currentSettings.preset} " +
                    "hardwareHz=${FrameRateOptions.formatFps(hardwareRefreshRateHz)} " +
                    "divisor=${next.frameRateDivisor} fps=${FrameRateOptions.formatFps(next.fps)} " +
                    "maxComments=${next.maxComments} emotes=${next.showEmotes} " +
                    "adpf=${next.adpfEnabled} preferEfficiency=${next.preferPowerEfficiency} " +
                    "lowRes=${next.lowResolution} targetNanos=$target",
            )
        }
    }

    private fun resolvedTargetIntervalNanos(resolved: EffectiveDanmakuSettings): Long {
        val periodNanos = appliedVsyncPeriodNanos
        if (periodNanos > 0L) {
            return EngineMath.vsyncAlignedIntervalNanos(resolved.fps, periodNanos)
        }
        return EngineMath.targetIntervalNanos(resolved.fps)
    }

    private fun resolvedTargetIntervalNanos(): Long =
        resolvedTargetIntervalNanos(appliedEffective ?: effective)

    private fun updateAdpfTargetIfNeeded() {
        val resolved = appliedEffective ?: return
        val target = resolvedTargetIntervalNanos(resolved)
        if (target == appliedTargetIntervalNanos) return
        appliedTargetIntervalNanos = target
        if (resolved.adpfEnabled) {
            adpfController.updateTarget(target)
        }
    }

    private fun onVsyncPeriodChanged(periodNanos: Long) {
        if (periodNanos == nominalVsyncPeriodNanos) return
        nominalVsyncPeriodNanos = periodNanos
        measuredVsyncPeriodNanos = 0L
        appliedVsyncPeriodNanos = periodNanos
        // vsync の並びが変わったので位相を取り直す。
        if (!frameLoopRunning || !usingPresentPacing) return
        if (periodNanos <= 0L) {
            fallbackToChoreographerLoop()
            return
        }
        engineHandler.removeCallbacks(presentFrameRunnable)
        cancelCalibrationCallbacks()
        waitingForInitialPhase = true
        requestPhaseCalibration()
    }

    private fun cancelCalibrationCallbacks() {
        phaseRequestInFlight = false
        choreographer?.removeFrameCallback(phaseCallback)
        engineHandler.removeCallbacks(periodFollowUpRunnable)
    }

    /**
     * Choreographer の frameTimeNanos から測った実測の vsync 周期を採用する。
     * DisplayManager の refreshRate は公称値 (XIG05 の 120Hz は実際には約 8.35ms 間隔) なので、
     * 測った周期のほうを使わないと描画時刻がだんだん vsync からずれる。
     */
    private fun applyMeasuredVsyncPeriod(periodNanos: Long) {
        if (periodNanos <= 0L) return
        val nominal = nominalVsyncPeriodNanos
        if (nominal > 0L) {
            // 2 周期以上飛んだサンプルなどを弾く。
            if (periodNanos < nominal * 3L / 4L || periodNanos > nominal * 5L / 4L) return
        }
        measuredVsyncPeriodNanos = periodNanos
        appliedVsyncPeriodNanos = periodNanos
        updateAdpfTargetIfNeeded()
    }

    private fun onViewSizeChanged(width: Int, height: Int) {
        val valid = width > 0 && height > 0
        if (valid == hasValidSize && (!valid || (width == layoutWidthPx && height == layoutHeightPx))) return

        if (hasValidSize || field.activeCount > 0) {
            // 画面回転などでサイズが変わったら、流れているコメントをすべて消す。
            stopFrameLoop()
            field.clear()
            activeCount = 0
            dropPendingComments()
            renderer.clear()
            hideLayer()
        }
        hasValidSize = valid
        layoutWidthPx = width
        layoutHeightPx = height
        val settings = currentSettings
        fieldHeightPx = if (valid) {
            DanmakuGeometry.visibleHeightPx(height, settings.displayAreaPercent)
        } else {
            0
        }
        (renderer as? LayerControlRenderer)?.setVisibleHeightPx(fieldHeightPx)
        if (valid) {
            appliedDurationSec = settings.durationSec
            appliedDisplayAreaPercent = settings.displayAreaPercent
            if (width > 0 && fieldHeightPx > 0) {
                field.updateConfig(
                    FieldConfig(
                        widthPx = width.toFloat(),
                        heightPx = fieldHeightPx.toFloat(),
                        durationSec = settings.durationSec.toDouble(),
                    ),
                )
            }
        }
    }

    /**
     * コメントの追加はテクスチャのアップロードを伴い数 ms かかることがある。
     * PRESENT 方式のフレームループ中は、次フレームの起床直前ではなくフレームを描いた後の
     * 余っている時間にまとめて処理する (起床時刻が遅れてフレームを落とすのを防ぐ)。
     */
    private fun onCommentReady(generation: Long, comment: RasterizedComment) {
        if (released || !renderingEnabled || generation != activeGeneration.get() || !hasValidSize) {
            recycleTextBitmap(comment)
            return
        }
        if (usingPresentPacing && frameLoopRunning) {
            pendingComments.addLast(
                item = PendingComment(generation, comment),
                maxSize = effective.maxComments,
            ) { dropped -> recycleTextBitmap(dropped.comment) }
            return
        }
        onCommentReadyNow(generation, comment)
    }

    private fun drainPendingComments() {
        if (pendingComments.isEmpty) return
        Trace.beginSection(TRACE_DRAIN)
        try {
            pendingComments.drain(
                budgetNanos = EngineMath.drainBudgetNanos(appliedVsyncPeriodNanos),
                canUpload = { pending -> canUploadPending(pending) },
                upload = { pending -> onCommentReadyNow(pending.generation, pending.comment) },
                onDrop = { pending -> recycleTextBitmap(pending.comment) },
            )
        } finally {
            Trace.endSection()
        }
        scheduleFollowUpDrainIfNeeded()
    }

    /** 転送前に、もう表示できない (古い・最大同時表示数を超えた) 待機コメントかを判定する。 */
    private fun canUploadPending(pending: PendingComment): Boolean {
        if (released || !renderingEnabled || pending.generation != activeGeneration.get() ||
            !hasValidSize
        ) {
            return false
        }
        return activeCount < effective.maxComments
    }

    /**
     * drain の予算切れで残ったコメントを、次のフレームが drain を呼ばない状態でも処理する。
     * PRESENT 方式のフレームループが動いていれば次の [onPresentFrame] が処理する。
     * Choreographer へのフォールバック中・ループ停止中はエンジンスレッドに follow-up を積む。
     */
    private fun scheduleFollowUpDrainIfNeeded() {
        if (pendingComments.isEmpty) return
        if (released) {
            dropPendingComments()
            return
        }
        if (frameLoopRunning && usingPresentPacing) return
        engineHandler.removeCallbacks(pendingDrainRunnable)
        engineHandler.post(pendingDrainRunnable)
    }

    private fun dropPendingComments() {
        engineHandler.removeCallbacks(pendingDrainRunnable)
        pendingComments.clear { pending -> recycleTextBitmap(pending.comment) }
    }

    private fun onCommentReadyNow(generation: Long, comment: RasterizedComment) {
        if (released || !renderingEnabled || generation != activeGeneration.get() || !hasValidSize) {
            recycleTextBitmap(comment)
            return
        }
        val nowSec = EngineMath.nanosToSeconds(System.nanoTime())
        field.evictExpired(nowSec)
        activeCount = field.activeCount
        if (activeCount >= effective.maxComments) {
            recycleTextBitmap(comment)
            return
        }
        val slot = field.place(nowSec, comment.width.toFloat(), comment.height.toFloat())
        if (slot == null) {
            recycleTextBitmap(comment)
            return
        }
        activeCount = field.activeCount
        val motion = CommentMotion(
            startSec = field.startSecOf(slot),
            startX = field.startXOf(slot),
            speedPxPerSec = field.speedOf(slot),
            y = field.yOf(slot),
        )
        renderer.addComment(slot, comment, motion)
        if (!frameLoopRunning) {
            showLayer()
            startFrameLoop()
        }
    }

    private fun onSlotEvicted(slot: Int) {
        renderer.removeComment(slot)
        activeCount = field.activeCount
    }

    private fun startFrameLoop() {
        if (frameLoopRunning || released || !renderingEnabled) return
        val choreographer = choreographer ?: return
        frameLoopRunning = true
        lastDrawnFrameTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
        lastPresentationTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
        if (canUsePresentPacing()) {
            usingPresentPacing = true
            startPresentLoop()
        } else {
            usingPresentPacing = false
            choreographer.postFrameCallback(frameCallback)
        }
    }

    private fun stopFrameLoop() {
        frameLoopRunning = false
        usingPresentPacing = false
        waitingForInitialPhase = false
        lastPhaseSampleNanos = 0L
        cancelCalibrationCallbacks()
        lastDrawnFrameTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
        lastPresentationTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
        // 遅延して登録したコールバックもここで消える。
        choreographer?.removeFrameCallback(frameCallback)
        engineHandler.removeCallbacks(presentFrameRunnable)
        hideLayer()
    }

    private fun canUsePresentPacing(): Boolean {
        if (pacing != FramePacing.PRESENT) return false
        if (appliedVsyncPeriodNanos <= 0L) return false
        val current = renderer
        return current is PresentationTimeRenderer && current.supportsPresentationTime
    }

    // --- PRESENT 方式 (1 フレーム 1 起床、EGL_ANDROID_presentation_time) ---

    private fun startPresentLoop() {
        waitingForInitialPhase = true
        lastPhaseSampleNanos = 0L
        requestPhaseCalibration()
    }

    private fun requestPhaseCalibration() {
        if (phaseRequestInFlight) return
        val choreographer = choreographer ?: return
        phaseRequestInFlight = true
        choreographer.postFrameCallback(phaseCallback)
    }

    private fun onPhaseCalibrated(frameTimeNanos: Long) {
        val previousSampleNanos = lastPhaseSampleNanos
        phaseNanos = frameTimeNanos
        phaseCalibratedAtNanos = System.nanoTime()
        phaseRequestInFlight = false
        lastPhaseSampleNanos = frameTimeNanos

        if (previousSampleNanos != 0L && frameTimeNanos > previousSampleNanos) {
            val elapsed = frameTimeNanos - previousSampleNanos
            val reference = appliedVsyncPeriodNanos
            if (elapsed >= MIN_PERIOD_SAMPLE_NANOS && reference > 0L) {
                val count = (elapsed + reference / 2L) / reference
                if (count > 0L) {
                    applyMeasuredVsyncPeriod(elapsed / count)
                }
            }
        }

        if (waitingForInitialPhase) {
            waitingForInitialPhase = false
            if (frameLoopRunning && !released && usingPresentPacing) {
                if (appliedVsyncPeriodNanos <= 0L) {
                    fallbackToChoreographerLoop()
                    return
                }
                scheduleFirstPresentFrame()
            }
        }

        // 初回 (またはリフレッシュレート変更後) は、0.5 秒後の位相サンプルとの差から
        // 公称値ではなく実際の vsync 周期を測る。
        if (measuredVsyncPeriodNanos <= 0L && frameLoopRunning && usingPresentPacing && !released) {
            engineHandler.removeCallbacks(periodFollowUpRunnable)
            engineHandler.postDelayed(periodFollowUpRunnable, PERIOD_FOLLOW_UP_DELAY_MS)
        }
    }

    private fun scheduleFirstPresentFrame() {
        if (!frameLoopRunning || released || !usingPresentPacing) return
        val periodNanos = appliedVsyncPeriodNanos
        if (periodNanos <= 0L) {
            fallbackToChoreographerLoop()
            return
        }
        val now = System.nanoTime()
        val target = EngineMath.nextVsyncAtOrAfter(
            phaseNanos = phaseNanos,
            periodNanos = periodNanos,
            earliestNanos = now + presentWakeLeadNanos(periodNanos),
        )
        schedulePresentFrame(targetNanos = target, dueNanos = target)
    }

    /**
     * 表示したい vsync の何ナノ秒前に起きるか。
     *
     * バッファは表示の 1 vsync 手前の SurfaceFlinger の合成サイクルに間に合う必要がある。
     * その書き込みウィンドウの中央 (1.5 vsync 手前) にキューが入るよう、描画時間の目安を足す。
     */
    private fun presentWakeLeadNanos(periodNanos: Long): Long =
        periodNanos * 3L / 2L + PRESENT_WORK_ALLOWANCE_NANOS

    private fun scheduleNextPresentFrame() {
        if (!frameLoopRunning || released || !usingPresentPacing) return
        val periodNanos = appliedVsyncPeriodNanos
        if (periodNanos <= 0L) {
            fallbackToChoreographerLoop()
            return
        }
        val now = System.nanoTime()
        val notBefore = now + presentWakeLeadNanos(periodNanos)
        val natural = EngineMath.selectPresentationTime(
            dueNanos = presentationDueNanos,
            lastPresentationNanos = lastPresentationTimeNanos,
            phaseNanos = phaseNanos,
            periodNanos = periodNanos,
        )
        val minBound = if (lastPresentationTimeNanos == EngineMath.NO_PREVIOUS_FRAME_NANOS) {
            notBefore
        } else {
            maxOf(notBefore, lastPresentationTimeNanos + periodNanos)
        }
        val forced = EngineMath.nextVsyncAtOrAfter(phaseNanos, periodNanos, minBound)
        val late = natural < forced
        val target = if (late) forced else natural
        val dueForThisFrame = if (late) target else presentationDueNanos
        schedulePresentFrame(targetNanos = target, dueNanos = dueForThisFrame)
        if (now - phaseCalibratedAtNanos >= PHASE_REFRESH_INTERVAL_NANOS) {
            requestPhaseCalibration()
        }
    }

    private fun schedulePresentFrame(targetNanos: Long, dueNanos: Long) {
        pendingPresentationTimeNanos = targetNanos
        pendingDueNanos = dueNanos
        val nowUptimeMillis = SystemClock.uptimeMillis()
        val nowNanos = System.nanoTime()
        val wakeLeadNanos = presentWakeLeadNanos(appliedVsyncPeriodNanos)
        val wakeAtNanos = targetNanos - wakeLeadNanos
        val wakeUptimeMillis = EngineMath.nanosToUptimeMillis(
            nowUptimeMillis = nowUptimeMillis,
            nowNanos = nowNanos,
            targetNanos = wakeAtNanos,
        )
        if (!engineHandler.postAtTime(presentFrameRunnable, wakeUptimeMillis)) {
            frameLoopRunning = false
            usingPresentPacing = false
        }
    }

    private fun onPresentFrame() {
        if (!frameLoopRunning || released) return
        val callbackStartNanos = System.nanoTime()
        if (!renderingEnabled || !usingPresentPacing) {
            stopFrameLoop()
            return
        }
        val targetNanos = pendingPresentationTimeNanos
        val dueForThisFrame = pendingDueNanos
        val nowSec = EngineMath.nanosToSeconds(targetNanos)
        Trace.beginSection(TRACE_FRAME)
        try {
            field.evictExpired(nowSec)
            activeCount = field.activeCount
            val current = renderer
            if (current is PresentationTimeRenderer && current.supportsPresentationTime) {
                current.drawFrameAt(targetNanos)
            } else {
                current.drawFrame(targetNanos)
            }
        } finally {
            Trace.endSection()
        }
        adpfController.report(System.nanoTime() - callbackStartNanos)
        lastPresentationTimeNanos = targetNanos
        presentationDueNanos = EngineMath.nextPresentationDue(
            dueNanos = dueForThisFrame,
            presentedNanos = targetNanos,
            targetIntervalNanos = resolvedTargetIntervalNanos(),
        )
        if (field.activeCount == 0) {
            // 最後のフレームを描いたら、次を登録せずループを止める。
            stopFrameLoop()
        } else if (renderingEnabled && !released) {
            scheduleNextPresentFrame()
        } else {
            stopFrameLoop()
        }
        // テクスチャのアップロードは次フレームの起床予約を済ませた後に、余っている時間で行う。
        drainPendingComments()
    }

    private fun fallbackToChoreographerLoop() {
        val choreographer = choreographer
        if (choreographer == null) {
            stopFrameLoop()
            return
        }
        usingPresentPacing = false
        waitingForInitialPhase = false
        cancelCalibrationCallbacks()
        engineHandler.removeCallbacks(presentFrameRunnable)
        lastDrawnFrameTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
        lastPresentationTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
        if (frameLoopRunning && !released && renderingEnabled) {
            choreographer.postFrameCallback(frameCallback)
        }
        // PRESENT 方式で溜めていたコメントは、もう onPresentFrame で処理されないのでここで追加する。
        drainPendingComments()
    }

    /**
     * 次のフレームコールバックを登録する。
     * 設定の目標間隔 (divisor × vsync 周期) が画面のリフレッシュレートより長ければ、
     * 次に描く vsync の手前まで遅らせる (vsync 周期が不明、または毎 vsync 描くならそのまま)。
     */
    private fun postNextFrame(choreographer: Choreographer) {
        val delayMillis = EngineMath.framePacingDelayMillis(
            lastDrawnFrameTimeNanos = lastDrawnFrameTimeNanos,
            nowNanos = System.nanoTime(),
            targetIntervalNanos = resolvedTargetIntervalNanos(),
            vsyncPeriodNanos = appliedVsyncPeriodNanos,
        )
        if (delayMillis > 0) {
            choreographer.postFrameCallbackDelayed(frameCallback, delayMillis.toLong())
        } else {
            choreographer.postFrameCallback(frameCallback)
        }
    }

    private fun onFrame(frameTimeNanos: Long) {
        if (!frameLoopRunning || released) return
        val callbackStartNanos = System.nanoTime()
        val choreographer = choreographer
        if (!renderingEnabled || choreographer == null) {
            frameLoopRunning = false
            lastDrawnFrameTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
            return
        }

        if (!EngineMath.shouldDrawFrame(
                lastDrawnFrameTimeNanos,
                frameTimeNanos,
                resolvedTargetIntervalNanos(),
            )
        ) {
            // 早く起きすぎた (遅延登録が狙った vsync より前に来た) ときの安全策。
            // 描かずに、最後に描いたフレームを基準に置き直す。
            postNextFrame(choreographer)
            return
        }

        lastDrawnFrameTimeNanos = frameTimeNanos
        val nowSec = EngineMath.nanosToSeconds(frameTimeNanos)
        Trace.beginSection(TRACE_FRAME)
        try {
            field.evictExpired(nowSec)
            activeCount = field.activeCount
            renderer.drawFrame(frameTimeNanos)
        } finally {
            Trace.endSection()
        }
        adpfController.report(System.nanoTime() - callbackStartNanos)

        if (field.activeCount == 0) {
            // 最後のフレームを描いたら、次のコールバックを登録せずループを止める。
            frameLoopRunning = false
            lastDrawnFrameTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
            hideLayer()
            return
        }
        if (renderingEnabled && !released) {
            postNextFrame(choreographer)
        } else {
            frameLoopRunning = false
            lastDrawnFrameTimeNanos = EngineMath.NO_PREVIOUS_FRAME_NANOS
        }
    }

    private companion object {
        const val TAG = "CommentOverlayEngine"
        const val OPAQUE_ALPHA: Int = -0x1000000 // 0xFF000000
        const val THREAD_NAME = "CommentOverlayEngine"

        // Perfetto / systrace で計測するための区間名 (docs/DANMAKU.md「描画の最適化」)。
        const val TRACE_FRAME = "Danmaku#frame"
        const val TRACE_DRAIN = "Danmaku#drain"
        const val TRACE_RASTERIZE = "Danmaku#rasterize"

        /** [DanmakuField] の容量。最大同時表示数はエンジン側で別途制限する。 */
        const val MAX_CAPACITY = 300

        /** 供給元のバッファ。溢れたら古いコメントを捨てる。 */
        const val BUFFER_CAPACITY = 64

        /** 描画にかかる時間の目安。1.5 vsync 手前の書き込みウィンドウ中央にキューを入れるために足す。 */
        const val PRESENT_WORK_ALLOWANCE_NANOS = 3_500_000L

        /** 実測の vsync 周期を求める 2 回目の位相サンプルまでの時間。 */
        const val PERIOD_FOLLOW_UP_DELAY_MS = 500L

        /** これより短い間隔の位相サンプルからは周期を測らない (ジッタの影響が大きい)。 */
        const val MIN_PERIOD_SAMPLE_NANOS = 50_000_000L

        /** 位相を Choreographer の frameTimeNanos で取り直す間隔。 */
        const val PHASE_REFRESH_INTERVAL_NANOS = 5_000_000_000L
    }
}
