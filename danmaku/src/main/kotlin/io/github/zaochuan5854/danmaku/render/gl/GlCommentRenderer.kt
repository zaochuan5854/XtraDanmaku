package io.github.zaochuan5854.danmaku.render.gl

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import io.github.zaochuan5854.danmaku.render.CommentMotion
import io.github.zaochuan5854.danmaku.render.CommentRenderer
import io.github.zaochuan5854.danmaku.render.EmotePlacement
import io.github.zaochuan5854.danmaku.render.LOW_RESOLUTION_SCALE
import io.github.zaochuan5854.danmaku.render.LayerControlRenderer
import io.github.zaochuan5854.danmaku.render.LowResolutionRenderer
import io.github.zaochuan5854.danmaku.render.PresentationTimeRenderer
import io.github.zaochuan5854.danmaku.render.RasterizedComment
import io.github.zaochuan5854.danmaku.render.TextCoverage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * OpenGL ES 3 による [CommentRenderer] の実装。docs/DESIGN.md 7 章「描画方式」の A。
 *
 * 描画先は呼び出し側がレイアウトに置いた [surfaceView] の Surface。SurfaceView の
 * SurfaceHolder に [SurfaceHolder.Callback2] を登録し、surfaceCreated / surfaceChanged /
 * surfaceDestroyed に追従して EGL window surface を作り直す。
 *
 * - 低解像度描画 (0.75 倍) はネイティブコードを使わず `SurfaceHolder.setFixedSize` で
 *   描画バッファを縮小する (メインスレッドで設定し、surfaceChanged で EGL surface を作り直す)。
 * - 表示レイヤー (SurfaceView の SurfaceControl) の表示・不透明度・表示範囲を
 *   [LayerControlRenderer] で制御する。コメント 0 件の間はレイヤーを隠す。
 *
 * 描画はインスタンス描画でバッチ化する:
 * - 文字の被覆率 (RG8: R = 塗り、G = 縁取り) はコメントアトラス (棚詰めページ) に置き、周囲に透明な余白を取る。
 *   ページ幅に入らない長いコメントはタイルに分けて同じアトラスに置き、隣のタイルの実画素を余白列へ写して
 *   継ぎ目が見えないようにする。空になったページは削除する。色はシェーダの uniform で適用する。
 * - エモート画像はキーごとに固定マスのエモートアトラス (RGBA) へ 1 回だけアップロードし、
 *   参照数が 0 のものから LRU で追い出す。表示中のコメントが使うものは消さない。
 * - 1 インスタンス = 1 四角形。テクスチャ (ページ) ごとに glDrawArraysInstanced 1 回で描く。
 *   インスタンスデータは追加・削除のときだけ更新する。文字とエモートでシェーダプログラムを分ける。
 * - 移動は頂点シェーダで行い、毎フレーム渡すのは基準時刻からの相対時刻 1 個だけ。
 *   基準が古くなったら全インスタンスの時刻を書き直す。
 *
 * 生成と [view] の参照はメインスレッド。それ以外のメソッドはすべてエンジンスレッドから呼ばれる。
 * EGL コンテキストの作成、Surface の受け取り、EGL window surface の生成・破棄はすべて
 * エンジンスレッドで行う。メインスレッドから来る [SurfaceHolder.Callback] や View のレイアウト変更は、
 * [lock] で保護した Surface の受け渡し用フィールドと、`@Volatile` のサイズ・切り替えフラグを更新する。
 */
class GlCommentRenderer(
    private val surfaceView: SurfaceView,
) : CommentRenderer, PresentationTimeRenderer, LowResolutionRenderer, LayerControlRenderer {
    private val appContext: Context = surfaceView.context.applicationContext
    private val debuggable = (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    private val mainHandler = Handler(Looper.getMainLooper())

    private val lock = Any()

    // --- メインスレッド (SurfaceHolder.Callback) とエンジンスレッドで共有する状態 ---
    private var surfaceGeneration: Long = 0L
    private var pendingSurface: Surface? = null
    private var pendingWidth: Int = 0
    private var pendingHeight: Int = 0
    private var engineHandler: Handler? = null
    private var releasing: Boolean = false
    private var released: Boolean = false
    private var destroyWaiter: CountDownLatch? = null

    // --- 低解像度描画・表示時刻指定・レイヤー制御 (メインスレッドとエンジンスレッドで共有) ---
    @Volatile private var lowResolutionEnabled: Boolean = false
    @Volatile private var presentationTimeSupported: Boolean = false
    @Volatile private var logicalWidth: Int = 0
    @Volatile private var logicalHeight: Int = 0
    @Volatile private var visibleHeightPx: Int = 0
    @Volatile private var desiredLayerVisible: Boolean = false
    @Volatile private var layerAlpha: Float = 1f

    // メインスレッドだけが触る。
    private var fixedSizeRequestedW: Int = -1
    private var fixedSizeRequestedH: Int = -1

    // エンジンスレッドだけが触る。
    private var presentationTimeForSwap: Long = NO_PRESENTATION_TIME

    // --- エンジンスレッドだけが触る状態 ---
    private var engineThreadRecorded = false
    private var appliedGeneration: Long = 0L

    private var eglAttempted = false
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglConfig: EGLConfig? = null
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglWindowSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var windowSurface: Surface? = null
    private var viewportWidth: Int = 0
    private var viewportHeight: Int = 0
    private var contextCurrent: Boolean = false
    private var surfacelessSupported: Boolean = false

    private var glResourcesCreated: Boolean = false
    private var glResourcesFailed: Boolean = false
    private var textProgramId: Int = 0
    private var emoteProgramId: Int = 0
    private var quadVboId: Int = 0
    private var textTimeLocation: Int = -1
    private var textViewportLocation: Int = -1
    private var textTextureLocation: Int = -1
    private var fillColorLocation: Int = -1
    private var outlineColorLocation: Int = -1
    private var emoteTimeLocation: Int = -1
    private var emoteViewportLocation: Int = -1
    private var emoteTextureLocation: Int = -1

    // 文字と縁取りの色 (RGB、不透明)。シェーダに渡す。
    private var fillColorR: Float = 1f
    private var fillColorG: Float = 1f
    private var fillColorB: Float = 1f
    private var outlineColorR: Float = 0f
    private var outlineColorG: Float = 0f
    private var outlineColorB: Float = 0f

    // デバッグビルドのアトラス統計ログ (10 秒ごと)。
    private var lastAtlasStatsLogNanos: Long = 0L

    private var requestedFps: Float? = null

    private var maxTextureSize: Int = 2048
    private var pageSize: Int = 2048
    private var emoteAtlasState: EmoteAtlasState? = null
    private val timeBase = MotionTimeBase()

    private val pages = ArrayList<DrawPage>()
    private val commentAtlasPages = ArrayList<DrawPage>()
    private val emotePages = ArrayList<DrawPage>()

    // スロット番号 -> そのコメントが使うインスタンスハンドル ID。
    private var slotHandles: Array<IntArray?> = arrayOfNulls(0)

    // インスタンスハンドル ID -> ページ・位置・解放情報。
    private var handlePage: Array<DrawPage?> = arrayOfNulls(0)
    private var handleIndex: IntArray = IntArray(0)
    private var handleKey: Array<String?> = arrayOfNulls(0)
    private var handleRegion: Array<ShelfAllocator.Region?> = arrayOfNulls(0)
    private var nextHandleId: Int = 0
    private var freeHandles: IntArray = IntArray(32)
    private var freeHandleCount: Int = 0

    // コンテキストが current でない間に届いた追加・削除。
    private val pendingOps = ArrayDeque<PendingOp>()

    // コンテキストが current でない間に頼まれた GL オブジェクトの削除。
    private var pendingDeleteTextures = IntArray(0)
    private var pendingDeleteTextureCount = 0
    private var pendingDeleteBuffers = IntArray(0)
    private var pendingDeleteBufferCount = 0
    private var pendingDeleteVaos = IntArray(0)
    private var pendingDeleteVaoCount = 0

    private val scratchId = IntArray(1)
    private val instanceScratch = FloatArray(InstanceList.STRIDE)
    private var uploadBuffer: ByteBuffer? = null
    private var uploadFloatBuffer: FloatBuffer? = null
    private val emoteUploadPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var zeroUploadBuffer: ByteBuffer? = null
    private var emoteCellBitmap: Bitmap? = null
    private var emoteCellCanvas: Canvas? = null
    private val emoteDstRect = RectF()

    private class DrawPage(
        val kind: Kind,
        val textureId: Int,
        val vaoId: Int,
        val vboId: Int,
        val allocator: ShelfAllocator?,
    ) {
        enum class Kind { COMMENT_ATLAS, EMOTE }

        val instances = InstanceList(INITIAL_PAGE_INSTANCE_CAPACITY)
        var gpuCapacity: Int = 0
        var needsFullUpload: Boolean = false
    }

    private sealed interface PendingOp {
        class Add(
            val slot: Int,
            val comment: RasterizedComment,
            val motion: CommentMotion,
        ) : PendingOp

        class Remove(val slot: Int) : PendingOp
    }

    internal val surfaceCallback: SurfaceHolder.Callback2 = object : SurfaceHolder.Callback2 {
        override fun surfaceCreated(holder: SurfaceHolder) {
            updateLogicalSizeIfUnset()
            val frame = holder.surfaceFrame
            val surface = holder.surface
            val synced = synchronized(lock) {
                if (releasing || released) return
                pendingSurface = surface
                if (frame.width() > 0 && frame.height() > 0) {
                    pendingWidth = frame.width()
                    pendingHeight = frame.height()
                } else {
                    val fallbackW = surfaceView.width
                    val fallbackH = surfaceView.height
                    if (fallbackW > 0 && fallbackH > 0) {
                        pendingWidth = fallbackW
                        pendingHeight = fallbackH
                    }
                }
                surfaceGeneration++
                true
            }
            if (synced) applyLayerStateOnMain()
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            updateLogicalSizeIfUnset()
            val surface = holder.surface
            val synced = synchronized(lock) {
                if (releasing || released) return
                pendingSurface = surface
                pendingWidth = width
                pendingHeight = height
                surfaceGeneration++
                true
            }
            if (synced) applyLayerStateOnMain()
        }

        override fun surfaceRedrawNeeded(holder: SurfaceHolder) = Unit

        override fun surfaceRedrawNeededAsync(holder: SurfaceHolder, finishDrawing: Runnable) {
            finishDrawing.run()
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            val latch: CountDownLatch?
            val handler: Handler?
            var generation = 0L
            synchronized(lock) {
                pendingSurface = null
                pendingWidth = 0
                pendingHeight = 0
                surfaceGeneration++
                generation = surfaceGeneration
                if (released) {
                    latch = null
                    handler = null
                } else {
                    handler = engineHandler
                    if (handler == null) {
                        latch = null
                    } else {
                        val l = CountDownLatch(1)
                        destroyWaiter = l
                        latch = l
                    }
                }
            }

            if (latch != null && handler != null) {
                val runnable = Runnable {
                    try {
                        val shouldDestroy: Boolean
                        synchronized(lock) {
                            shouldDestroy = !released && appliedGeneration <= generation
                        }
                        if (shouldDestroy) {
                            destroyWindowSurfaceOnEngine()
                        }
                        synchronized(lock) {
                            if (generation > appliedGeneration) appliedGeneration = generation
                            if (destroyWaiter === latch) destroyWaiter = null
                        }
                    } finally {
                        latch.countDown()
                    }
                }
                val posted = handler.post(runnable)
                if (!posted) {
                    synchronized(lock) {
                        if (destroyWaiter === latch) destroyWaiter = null
                    }
                    latch.countDown()
                } else {
                    try {
                        if (!latch.await(DESTROY_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                            Log.w(TAG, "Timed out waiting for engine thread to destroy EGL surface")
                        }
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                    } finally {
                        synchronized(lock) {
                            if (destroyWaiter === latch) destroyWaiter = null
                        }
                    }
                }
            }
        }
    }

    override val view: View
        get() = surfaceView

    private val layoutListener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return@OnLayoutChangeListener
        if (width == logicalWidth && height == logicalHeight) return@OnLayoutChangeListener
        logicalWidth = width
        logicalHeight = height
        syncFixedSizeOnMain()
    }

    init {
        if (surfaceView.width > 0 && surfaceView.height > 0) {
            logicalWidth = surfaceView.width
            logicalHeight = surfaceView.height
        }
        surfaceView.addOnLayoutChangeListener(layoutListener)
        surfaceView.holder.addCallback(surfaceCallback)
    }

    override val supportsPresentationTime: Boolean
        get() = presentationTimeSupported

    override fun drawFrameAt(presentationTimeNanos: Long) {
        val previous = presentationTimeForSwap
        presentationTimeForSwap = presentationTimeNanos
        try {
            drawFrame(presentationTimeNanos)
        } finally {
            presentationTimeForSwap = previous
        }
    }

    override fun setLowResolution(enabled: Boolean) {
        if (lowResolutionEnabled == enabled) return
        lowResolutionEnabled = enabled
        mainHandler.post { syncFixedSizeOnMain() }
    }

    override fun setLayerVisible(visible: Boolean) {
        if (desiredLayerVisible == visible) return
        desiredLayerVisible = visible
        mainHandler.post { applyLayerStateOnMain() }
    }

    override fun setLayerAlpha(alpha: Float) {
        val clamped = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 1f
        if (layerAlpha == clamped) return
        layerAlpha = clamped
        mainHandler.post { applyLayerStateOnMain() }
    }

    override fun setVisibleHeightPx(heightPx: Int) {
        visibleHeightPx = heightPx.coerceAtLeast(0)
    }

    private fun updateLogicalSizeIfUnset() {
        if (logicalWidth > 0 && logicalHeight > 0) return
        val width = surfaceView.width
        val height = surfaceView.height
        if (width > 0 && height > 0) {
            logicalWidth = width
            logicalHeight = height
        }
    }

    /**
     * メインスレッドで低解像度描画のバッファサイズを SurfaceHolder に反映する。
     * 低解像度が有効なら `setFixedSize(0.75 倍)`、無効に戻ったら `setSizeFromLayout()`。
     * SurfaceView は固定サイズの変更を layout で処理し、surfaceChanged を呼び直す。
     */
    private fun syncFixedSizeOnMain() {
        if (isReleased()) return
        val width = logicalWidth
        val height = logicalHeight
        if (width <= 0 || height <= 0) return
        if (lowResolutionEnabled) {
            val bufferW = (width * LOW_RESOLUTION_SCALE).roundToInt().coerceAtLeast(1)
            val bufferH = (height * LOW_RESOLUTION_SCALE).roundToInt().coerceAtLeast(1)
            if (fixedSizeRequestedW != bufferW || fixedSizeRequestedH != bufferH) {
                fixedSizeRequestedW = bufferW
                fixedSizeRequestedH = bufferH
                surfaceView.holder.setFixedSize(bufferW, bufferH)
            }
        } else if (fixedSizeRequestedW >= 0) {
            fixedSizeRequestedW = -1
            fixedSizeRequestedH = -1
            surfaceView.holder.setSizeFromLayout()
        }
    }

    /** レイヤーの表示と alpha を SurfaceControl のトランザクションで反映する (メインスレッド)。 */
    private fun applyLayerStateOnMain() {
        if (isReleased()) return
        val control = surfaceView.surfaceControl ?: return
        try {
            val transaction = SurfaceControl.Transaction()
            transaction.setVisibility(control, desiredLayerVisible)
            transaction.setAlpha(control, layerAlpha)
            transaction.apply()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to update layer state", e)
        }
    }

    override fun addComment(slot: Int, comment: RasterizedComment, motion: CommentMotion) {
        if (isReleased()) {
            comment.textCoverage?.release()
            return
        }
        if (slot < 0) {
            comment.textCoverage?.release()
            return
        }
        prepare()
        if (canUseGl()) {
            Trace.beginSection(TRACE_UPLOAD)
            try {
                internalAdd(slot, comment, motion)
            } finally {
                Trace.endSection()
            }
        } else {
            pendingOps.addLast(PendingOp.Add(slot, comment, motion))
        }
    }

    override fun removeComment(slot: Int) {
        if (slot < 0 || isReleased()) return
        prepare()
        if (canUseGl()) {
            internalRemoveSlot(slot)
        } else {
            pendingOps.addLast(PendingOp.Remove(slot))
        }
    }

    override fun drawFrame(frameTimeNanos: Long) {
        if (isReleased()) return
        prepare()
        if (!canUseGl()) return
        val surface = eglWindowSurface
        if (surface == EGL14.EGL_NO_SURFACE) return
        if (viewportWidth <= 0 || viewportHeight <= 0) return

        val frameSec = frameTimeNanos / NANOS_PER_SECOND
        if (!timeBase.isInitialized) {
            timeBase.setBase(frameSec)
        } else {
            val newBase = timeBase.nextBaseIfNeeded(frameSec)
            if (newBase != null) {
                rebaseTimeTo(newBase)
            }
        }

        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        var hasInstances = false
        for (i in pages.indices) {
            if (pages[i].instances.count > 0) {
                hasInstances = true
                break
            }
        }
        if (hasInstances) {
            // 座標 (CommentMotion) は SurfaceView の論理サイズ、バッファは低解像度なら縮小されている。
            // uViewport には論理サイズを渡し、glViewport はバッファ全体にする (表示側で拡大される)。
            val uniformWidth = if (logicalWidth > 0) logicalWidth else viewportWidth
            val uniformHeight = if (logicalHeight > 0) logicalHeight else viewportHeight
            // 表示範囲 (%) より下には描かない。バッファ座標は左下原点なので上端から切り取る。
            val clipHeight = visibleHeightPx
            if (clipHeight > 0 && clipHeight < uniformHeight) {
                val scaledClipHeight =
                    ((clipHeight.toLong() * viewportHeight + uniformHeight / 2L) / uniformHeight)
                        .toInt()
                        .coerceIn(1, viewportHeight)
                GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                GLES30.glScissor(
                    0,
                    viewportHeight - scaledClipHeight,
                    viewportWidth,
                    scaledClipHeight,
                )
            }
            val relativeTime = timeBase.relative(frameSec)
            val textProgram = textProgramId
            val emoteProgram = emoteProgramId
            GLES30.glUseProgram(textProgram)
            GLES30.glUniform2f(textViewportLocation, uniformWidth.toFloat(), uniformHeight.toFloat())
            GLES30.glUniform1f(textTimeLocation, relativeTime)
            GLES30.glUniform3f(fillColorLocation, fillColorR, fillColorG, fillColorB)
            GLES30.glUniform3f(outlineColorLocation, outlineColorR, outlineColorG, outlineColorB)
            GLES30.glUseProgram(emoteProgram)
            GLES30.glUniform2f(emoteViewportLocation, uniformWidth.toFloat(), uniformHeight.toFloat())
            GLES30.glUniform1f(emoteTimeLocation, relativeTime)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

            var boundProgram = 0
            for (i in pages.indices) {
                val page = pages[i]
                val count = page.instances.count
                if (count <= 0) continue
                val program =
                    if (page.kind == DrawPage.Kind.COMMENT_ATLAS) textProgram else emoteProgram
                if (program != boundProgram) {
                    GLES30.glUseProgram(program)
                    boundProgram = program
                }
                if (page.needsFullUpload) {
                    uploadAllInstances(page)
                }
                GLES30.glBindVertexArray(page.vaoId)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, page.textureId)
                GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count)
            }
            GLES30.glBindVertexArray(0)
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }

        if (debuggable) {
            checkGlError("drawFrame")
            logAtlasStatsIfDue(frameTimeNanos)
        }
        val presentationTime = presentationTimeForSwap
        if (presentationTime != NO_PRESENTATION_TIME && presentationTimeSupported) {
            if (!EGLExt.eglPresentationTimeANDROID(eglDisplay, surface, presentationTime)) {
                if (debuggable) {
                    Log.e(TAG, "eglPresentationTimeANDROID failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
                }
            }
        }
        if (!EGL14.eglSwapBuffers(eglDisplay, surface)) {
            if (debuggable) Log.e(TAG, "eglSwapBuffers failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
        }
    }

    override fun clear() {
        if (isReleased()) return
        prepare()
        dropPendingOps()
        internalClear()
        if (canUseGl() && eglWindowSurface != EGL14.EGL_NO_SURFACE &&
            viewportWidth > 0 && viewportHeight > 0
        ) {
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            if (debuggable) checkGlError("clear")
            EGL14.eglSwapBuffers(eglDisplay, eglWindowSurface)
        }
    }

    override fun setFrameRate(fps: Float) {
        if (isReleased()) return
        prepare()
        requestedFps = fps
        windowSurface?.let { applyFrameRate(it, fps) }
    }

    override fun setTextColors(textArgb: Int, outlineArgb: Int) {
        if (isReleased()) return
        fillColorR = ((textArgb shr 16) and 0xFF) / 255f
        fillColorG = ((textArgb shr 8) and 0xFF) / 255f
        fillColorB = (textArgb and 0xFF) / 255f
        outlineColorR = ((outlineArgb shr 16) and 0xFF) / 255f
        outlineColorG = ((outlineArgb shr 8) and 0xFF) / 255f
        outlineColorB = (outlineArgb and 0xFF) / 255f
    }

    override fun release() {
        ensureEngineThread()
        synchronized(lock) {
            if (released) return
            releasing = true
            pendingSurface = null
            pendingWidth = 0
            pendingHeight = 0
        }
        dropPendingOps()

        if (contextCurrent && glResourcesCreated) {
            flushPendingDeletes()
            for (i in pages.indices) {
                val page = pages[i]
                deleteGlObjectNow(TEXTURE, page.textureId)
                deleteGlObjectNow(BUFFER, page.vboId)
                deleteGlObjectNow(VAO, page.vaoId)
            }
            if (textProgramId != 0) {
                GLES30.glDeleteProgram(textProgramId)
                textProgramId = 0
            }
            if (emoteProgramId != 0) {
                GLES30.glDeleteProgram(emoteProgramId)
                emoteProgramId = 0
            }
            deleteGlObjectNow(BUFFER, quadVboId)
            quadVboId = 0
        }
        pendingDeleteTextureCount = 0
        pendingDeleteBufferCount = 0
        pendingDeleteVaoCount = 0
        pendingDeleteTextures = IntArray(0)
        pendingDeleteBuffers = IntArray(0)
        pendingDeleteVaos = IntArray(0)

        pages.clear()
        commentAtlasPages.clear()
        emotePages.clear()
        resetCommentState()
        emoteAtlasState = null
        timeBase.reset()

        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            destroyWindowSurfaceOnEngine()
            EGL14.eglMakeCurrent(
                eglDisplay,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT,
            )
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
            }
            EGL14.eglTerminate(eglDisplay)
        }
        eglWindowSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglConfig = null
        windowSurface = null
        viewportWidth = 0
        viewportHeight = 0
        contextCurrent = false
        glResourcesCreated = false
        glResourcesFailed = false
        textProgramId = 0
        emoteProgramId = 0
        textTimeLocation = -1
        textViewportLocation = -1
        textTextureLocation = -1
        fillColorLocation = -1
        outlineColorLocation = -1
        emoteTimeLocation = -1
        emoteViewportLocation = -1
        emoteTextureLocation = -1
        lastAtlasStatsLogNanos = 0L
        uploadBuffer = null
        uploadFloatBuffer = null
        zeroUploadBuffer = null
        emoteCellCanvas = null
        emoteCellBitmap?.let { if (!it.isRecycled) it.recycle() }
        emoteCellBitmap = null

        val waiter: CountDownLatch?
        synchronized(lock) {
            released = true
            pendingSurface = null
            surfaceGeneration++
            waiter = destroyWaiter
            destroyWaiter = null
        }
        waiter?.countDown()

        // SurfaceView は呼び出し側のものなので、コールバックとリスナーを外し、
        // レイヤーを隠してから返す (SurfaceControl.Transaction はメインスレッドで適用する)。
        mainHandler.post {
            try {
                surfaceView.surfaceControl?.let { control ->
                    SurfaceControl.Transaction().setVisibility(control, false).apply()
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to hide layer on release", e)
            }
            surfaceView.removeOnLayoutChangeListener(layoutListener)
            surfaceView.holder.removeCallback(surfaceCallback)
        }
    }

    // ---------------------------------------------------------------------
    // エンジンスレッド側の処理
    // ---------------------------------------------------------------------

    /**
     * デバッグビルドで、フレームループが回っている間に 10 秒ごとにアトラスの利用状況を logcat に出す。
     * 毎フレームの処理は時刻の比較だけで、文字列は出力するときだけ作る。
     */
    private fun logAtlasStatsIfDue(frameTimeNanos: Long) {
        val last = lastAtlasStatsLogNanos
        if (last == 0L) {
            lastAtlasStatsLogNanos = frameTimeNanos
            return
        }
        if (frameTimeNanos - last < ATLAS_STATS_INTERVAL_NANOS) return
        lastAtlasStatsLogNanos = frameTimeNanos
        var totalRegions = 0
        var totalFreeRects = 0
        for (i in commentAtlasPages.indices) {
            val allocator = commentAtlasPages[i].allocator ?: continue
            totalRegions += allocator.usedCount
            totalFreeRects += allocator.freeRectCount
        }
        val sb = StringBuilder(128)
        sb.append("atlas textPages=").append(commentAtlasPages.size)
        sb.append(" emotePages=").append(emotePages.size)
        sb.append(" regions=").append(totalRegions)
        sb.append(" freeRects=").append(totalFreeRects)
        sb.append(" textUsed=[")
        for (i in commentAtlasPages.indices) {
            if (i > 0) sb.append(", ")
            val allocator = commentAtlasPages[i].allocator ?: continue
            val tenths = (allocator.usedAreaRatio * 1000f).roundToInt()
            sb.append(tenths / 10).append('.').append(tenths % 10).append("%/free=")
            sb.append(allocator.freeRectCount)
        }
        sb.append(']')
        Log.i(TAG, sb.toString())
    }

    private fun ensureEngineThread() {
        if (engineThreadRecorded) return
        val looper = Looper.myLooper()
            ?: throw IllegalStateException("GlCommentRenderer must be used on a thread with a Looper")
        val handler = Handler(looper)
        synchronized(lock) {
            engineHandler = handler
        }
        engineThreadRecorded = true
    }

    private fun isReleased(): Boolean = synchronized(lock) { released }

    private fun canUseGl(): Boolean = contextCurrent && glResourcesCreated && !glResourcesFailed

    /** 呼び出しの先頭で EGL 初期化、Surface の反映、GL リソース準備、保留分の処理をまとめて行う。 */
    private fun prepare() {
        ensureEngineThread()
        ensureEglContext()
        syncSurfaceIfNeeded()
        if (contextCurrent) ensureGlResources()
        if (canUseGl()) {
            flushPendingDeletes()
            flushPendingOps()
        }
    }

    private fun ensureEglContext() {
        if (eglAttempted) return
        eglAttempted = true
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) {
            Log.e(TAG, "eglGetDisplay failed")
            return
        }
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            Log.e(TAG, "eglInitialize failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return
        }
        val extensions = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS)
        presentationTimeSupported = extensions?.contains("EGL_ANDROID_presentation_time") == true
        if (debuggable) {
            Log.d(TAG, "EGL extensions: eglPresentationTime=$presentationTimeSupported")
        }
        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
            numConfigs[0] == 0
        ) {
            Log.e(TAG, "eglChooseConfig failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            EGL14.eglTerminate(display)
            return
        }
        val config = configs[0]
        if (config == null) {
            EGL14.eglTerminate(display)
            return
        }
        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL14.EGL_NONE,
        )
        val context = EGL14.eglCreateContext(
            display,
            config,
            EGL14.EGL_NO_CONTEXT,
            contextAttribs,
            0,
        )
        if (context == EGL14.EGL_NO_CONTEXT) {
            Log.e(TAG, "eglCreateContext failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            EGL14.eglTerminate(display)
            return
        }
        eglDisplay = display
        eglConfig = config
        eglContext = context

        if (EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, context)) {
            contextCurrent = true
            surfacelessSupported = true
        } else {
            contextCurrent = false
            surfacelessSupported = false
        }
    }

    private fun syncSurfaceIfNeeded() {
        val generation: Long
        val surface: Surface?
        val width: Int
        val height: Int
        synchronized(lock) {
            if (appliedGeneration == surfaceGeneration) return
            generation = surfaceGeneration
            surface = pendingSurface
            width = pendingWidth
            height = pendingHeight
        }

        if (eglWindowSurface != EGL14.EGL_NO_SURFACE) {
            destroyWindowSurfaceOnEngine()
        }

        if (surface != null) {
            val fps = requestedFps
            if (fps != null) applyFrameRate(surface, fps)
            val config = eglConfig
            if (width > 0 && height > 0 && eglDisplay != EGL14.EGL_NO_DISPLAY &&
                eglContext != EGL14.EGL_NO_CONTEXT && config != null
            ) {
                createWindowSurfaceOnEngine(surface, width, height, config)
            }
        }

        synchronized(lock) {
            if (generation > appliedGeneration) appliedGeneration = generation
        }
    }

    private fun createWindowSurfaceOnEngine(
        surface: Surface,
        width: Int,
        height: Int,
        config: EGLConfig,
    ) {
        val display = eglDisplay
        val context = eglContext
        val eglSurface = EGL14.eglCreateWindowSurface(display, config, surface, EGL_NONE_ATTRIBS, 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            Log.e(TAG, "eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return
        }
        if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) {
            Log.e(TAG, "eglMakeCurrent(window) failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            EGL14.eglDestroySurface(display, eglSurface)
            contextCurrent = false
            return
        }
        eglWindowSurface = eglSurface
        windowSurface = surface
        val dimensions = IntArray(1)
        val fallbackWidth = width.takeIf { it > 0 } ?: logicalWidth
        val fallbackHeight = height.takeIf { it > 0 } ?: logicalHeight
        val bufferWidth = if (EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_WIDTH, dimensions, 0)) {
            dimensions[0]
        } else {
            fallbackWidth
        }
        val bufferHeight = if (EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_HEIGHT, dimensions, 0)) {
            dimensions[0]
        } else {
            fallbackHeight
        }
        viewportWidth = bufferWidth
        viewportHeight = bufferHeight
        contextCurrent = true
        EGL14.eglSwapInterval(display, 1)
        if (debuggable) {
            Log.d(
                TAG,
                "EGL window surface ${bufferWidth}x${bufferHeight} (reported ${width}x${height}) " +
                    "logical ${logicalWidth}x${logicalHeight} lowRes=$lowResolutionEnabled",
            )
        }
    }

    /** window surface を current から外して破棄する。コンテキストは可能なら surfaceless で current のままにする。 */
    private fun destroyWindowSurfaceOnEngine() {
        val display = eglDisplay
        val previewSurface = eglWindowSurface
        val context = eglContext
        if (display != EGL14.EGL_NO_DISPLAY && context != EGL14.EGL_NO_CONTEXT) {
            if (surfacelessSupported) {
                val made = EGL14.eglMakeCurrent(
                    display,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    context,
                )
                contextCurrent = made
            } else {
                EGL14.eglMakeCurrent(
                    display,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
                contextCurrent = false
            }
        } else {
            contextCurrent = false
        }
        if (display != EGL14.EGL_NO_DISPLAY && previewSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(display, previewSurface)
        }
        eglWindowSurface = EGL14.EGL_NO_SURFACE
        windowSurface = null
        viewportWidth = 0
        viewportHeight = 0
    }

    private fun ensureGlResources() {
        if (glResourcesCreated || glResourcesFailed) return

        val textProgram = createProgram(TEXT_FRAGMENT_SHADER_SOURCE)
        val emoteProgram = createProgram(EMOTE_FRAGMENT_SHADER_SOURCE)
        if (textProgram == 0 || emoteProgram == 0) {
            if (textProgram != 0) GLES30.glDeleteProgram(textProgram)
            if (emoteProgram != 0) GLES30.glDeleteProgram(emoteProgram)
            glResourcesFailed = true
            return
        }
        textProgramId = textProgram
        emoteProgramId = emoteProgram
        textTimeLocation = GLES30.glGetUniformLocation(textProgram, "uTime")
        textViewportLocation = GLES30.glGetUniformLocation(textProgram, "uViewport")
        textTextureLocation = GLES30.glGetUniformLocation(textProgram, "uTex")
        fillColorLocation = GLES30.glGetUniformLocation(textProgram, "uFillColor")
        outlineColorLocation = GLES30.glGetUniformLocation(textProgram, "uOutlineColor")
        GLES30.glUseProgram(textProgram)
        if (textTextureLocation >= 0) {
            GLES30.glUniform1i(textTextureLocation, 0)
        }
        emoteTimeLocation = GLES30.glGetUniformLocation(emoteProgram, "uTime")
        emoteViewportLocation = GLES30.glGetUniformLocation(emoteProgram, "uViewport")
        emoteTextureLocation = GLES30.glGetUniformLocation(emoteProgram, "uTex")
        GLES30.glUseProgram(emoteProgram)
        if (emoteTextureLocation >= 0) {
            GLES30.glUniform1i(emoteTextureLocation, 0)
        }
        GLES30.glUseProgram(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        // 単位四角形の VBO。
        val buffers = IntArray(1)
        GLES30.glGenBuffers(1, buffers, 0)
        quadVboId = buffers[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVboId)
        val quadData = ByteBuffer.allocateDirect(QUAD_VERTICES.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        quadData.put(QUAD_VERTICES)
        quadData.position(0)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            QUAD_VERTICES.size * 4,
            quadData,
            GLES30.GL_STATIC_DRAW,
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        val maxSize = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxSize, 0)
        maxTextureSize = if (maxSize[0] > 0) maxSize[0] else DEFAULT_PAGE_SIZE
        val cellSize = EmoteAtlasState.DEFAULT_CELL_SIZE_PX
        pageSize = (minOf(MAX_PAGE_SIZE, maxTextureSize) / cellSize) * cellSize
        if (pageSize < cellSize) pageSize = cellSize
        emoteAtlasState = EmoteAtlasState(
            pageSizePx = pageSize,
            cellSizePx = cellSize,
            paddingPx = ATLAS_PADDING,
        )
        emoteCellCanvas = null
        emoteCellBitmap?.let { if (!it.isRecycled) it.recycle() }
        val cellBitmap = Bitmap.createBitmap(cellSize, cellSize, Bitmap.Config.ARGB_8888)
        emoteCellBitmap = cellBitmap
        emoteCellCanvas = Canvas(cellBitmap)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glClearColor(0f, 0f, 0f, 0f)

        if (debuggable) checkGlError("ensureGlResources")
        glResourcesCreated = true
    }

    /** 頂点シェーダと [fragmentSource] をリンクしたプログラムを作る。失敗したら 0。 */
    private fun createProgram(fragmentSource: String): Int {
        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER_SOURCE)
        val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        if (vertexShader == 0 || fragmentShader == 0) {
            if (vertexShader != 0) GLES30.glDeleteShader(vertexShader)
            if (fragmentShader != 0) GLES30.glDeleteShader(fragmentShader)
            return 0
        }
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDetachShader(program, vertexShader)
        GLES30.glDetachShader(program, fragmentShader)
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)
        if (status[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES30.glGetProgramInfoLog(program)}")
            GLES30.glDeleteProgram(program)
            return 0
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) {
            Log.e(TAG, "glCreateShader failed")
            return 0
        }
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile failed: ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    // ---------------------------------------------------------------------
    // コメント登録・削除
    // ---------------------------------------------------------------------

    private fun internalAdd(slot: Int, comment: RasterizedComment, motion: CommentMotion) {
        ensureSlotStorage(slot)
        internalRemoveSlot(slot)

        val newBase = timeBase.nextBaseIfNeeded(motion.startSec)
        if (newBase != null) {
            rebaseTimeTo(newBase)
        }

        val emoteCount = comment.emotes.size
        val coverage = comment.textCoverage
        val maxTileWidth = (pageSize - 2 * ATLAS_PADDING).coerceAtLeast(1)
        val maxTileHeight = (pageSize - 2 * ATLAS_PADDING).coerceAtLeast(1)
        val canDrawText = coverage != null &&
            coverage.width > 0 &&
            coverage.height > 0 &&
            coverage.height <= maxTileHeight
        val tiles: List<AtlasTiling.Tile> =
            if (coverage != null && canDrawText) {
                AtlasTiling.split(coverage.width, maxTileWidth)
            } else {
                emptyList()
            }
        val slotHandleIds = IntArray(tiles.size + emoteCount)
        var slotHandleCount = 0

        if (coverage != null) {
            try {
                if (canDrawText) {
                    fillCommonInstanceFields(motion)
                    val pageWidth = pageSize.toFloat()
                    for (tile in tiles) {
                        var page: DrawPage? = null
                        var region: ShelfAllocator.Region? = null
                        for (i in commentAtlasPages.indices) {
                            val candidate = commentAtlasPages[i]
                            val allocated = candidate.allocator!!.allocate(tile.width, coverage.height)
                            if (allocated != null) {
                                page = candidate
                                region = allocated
                                break
                            }
                        }
                        if (page == null) {
                            val created = traced(TRACE_NEW_PAGE) { createCommentAtlasPage() }
                            val allocated = created.allocator!!.allocate(tile.width, coverage.height)
                            if (allocated != null) {
                                page = created
                                region = allocated
                            } else {
                                deletePage(created)
                            }
                        }
                        if (page == null || region == null) continue
                        traced(TRACE_TEXT_TILE) { uploadTextTile(page, region, coverage, tile.x, tile.width) }
                        instanceScratch[InstanceList.OFFSET_DX] = tile.x.toFloat()
                        instanceScratch[InstanceList.OFFSET_DY] = 0f
                        instanceScratch[InstanceList.OFFSET_WIDTH] = tile.width.toFloat()
                        instanceScratch[InstanceList.OFFSET_HEIGHT] = coverage.height.toFloat()
                        instanceScratch[InstanceList.OFFSET_U0] = region.x / pageWidth
                        instanceScratch[InstanceList.OFFSET_V0] = region.y / pageWidth
                        instanceScratch[InstanceList.OFFSET_U1] = (region.x + region.width) / pageWidth
                        instanceScratch[InstanceList.OFFSET_V1] = (region.y + region.height) / pageWidth
                        val handle = allocateHandle()
                        val index = page.instances.add(instanceScratch, handle)
                        handlePage[handle] = page
                        handleIndex[handle] = index
                        handleKey[handle] = null
                        handleRegion[handle] = region
                        onInstanceAdded(page, index)
                        if (slotHandleCount < slotHandleIds.size) {
                            slotHandleIds[slotHandleCount++] = handle
                        }
                    }
                }
            } finally {
                coverage.release()
            }
        }

        val emotes = comment.emotes
        var i = 0
        while (i < emotes.size) {
            val placement = emotes[i]
            i++
            val handle = addEmoteInstance(slot, placement, motion) ?: continue
            if (slotHandleCount < slotHandleIds.size) {
                slotHandleIds[slotHandleCount++] = handle
            }
        }

        slotHandles[slot] = if (slotHandleCount == slotHandleIds.size) {
            slotHandleIds
        } else {
            slotHandleIds.copyOf(slotHandleCount)
        }
    }

    private fun addEmoteInstance(slot: Int, placement: EmotePlacement, motion: CommentMotion): Int? {
        val state = emoteAtlasState ?: return null
        if (placement.width <= 0f || placement.height <= 0f) return null
        val result = state.acquire(placement.key)
        val cell = result.cellIndex
        val pageIndex = cell / state.cellsPerPage

        while (emotePages.size <= pageIndex) {
            val textureId = traced(TRACE_NEW_PAGE) { createEmptyPageTexture(pageSize, DrawPage.Kind.EMOTE) }
            val page = createDrawPage(DrawPage.Kind.EMOTE, textureId, null)
            emotePages.add(page)
        }
        val page = emotePages[pageIndex]
        if (result.isNew) {
            traced(TRACE_EMOTE_CELL) { uploadEmoteCell(page, cell, placement, state) }
        }

        fillCommonInstanceFields(motion)
        instanceScratch[InstanceList.OFFSET_DX] = placement.x
        instanceScratch[InstanceList.OFFSET_DY] = placement.y
        instanceScratch[InstanceList.OFFSET_WIDTH] = placement.width
        instanceScratch[InstanceList.OFFSET_HEIGHT] = placement.height
        state.copyUv(cell, instanceScratch, InstanceList.OFFSET_U0)

        val handle = allocateHandle()
        val index = page.instances.add(instanceScratch, handle)
        handlePage[handle] = page
        handleIndex[handle] = index
        handleKey[handle] = placement.key
        handleRegion[handle] = null
        onInstanceAdded(page, index)
        return handle
    }

    private fun fillCommonInstanceFields(motion: CommentMotion) {
        instanceScratch[InstanceList.OFFSET_T0] = timeBase.relative(motion.startSec)
        instanceScratch[InstanceList.OFFSET_START_X] = motion.startX.toFloat()
        instanceScratch[InstanceList.OFFSET_SPEED] = motion.speedPxPerSec.toFloat()
        instanceScratch[InstanceList.OFFSET_Y] = motion.y
    }

    private fun internalRemoveSlot(slot: Int) {
        if (slot < 0 || slot >= slotHandles.size) return
        val handles = slotHandles[slot] ?: return
        slotHandles[slot] = null
        for (i in handles.indices) {
            removeHandle(handles[i])
        }
    }

    private fun removeHandle(handle: Int) {
        val page = handlePage[handle] ?: return
        val index = handleIndex[handle]
        if (index >= 0 && index < page.instances.count) {
            val movedOwner = page.instances.removeAt(index)
            if (movedOwner >= 0) {
                handleIndex[movedOwner] = index
            }
            onInstanceRemoved(page, index, movedOwner >= 0)
        }

        if (page.kind == DrawPage.Kind.EMOTE) {
            val key = handleKey[handle]
            if (key != null) {
                emoteAtlasState?.release(key)
            }
        } else {
            val allocator = page.allocator
            val region = handleRegion[handle]
            if (allocator != null && region != null) {
                allocator.free(region)
                if (allocator.usedCount == 0) {
                    // 最後の 1 ページは残す (コメントがまばらなとき、1 件ごとに 16MB のページを作り直さない)。
                    // 全部消すのは clear() (一時停止・画面オフ) と release()。
                    if (commentAtlasPages.size > 1) {
                        deletePage(page)
                    } else {
                        allocator.reset()
                    }
                }
            } else {
                deletePage(page)
            }
        }

        handlePage[handle] = null
        handleIndex[handle] = -1
        handleKey[handle] = null
        handleRegion[handle] = null
        releaseHandleId(handle)
    }

    private fun rebaseTimeTo(newBase: Double) {
        if (timeBase.isInitialized) {
            val delta = newBase - timeBase.baseSec
            if (delta != 0.0) {
                for (i in pages.indices) {
                    val page = pages[i]
                    if (page.instances.count > 0) {
                        page.instances.rebaseTime(delta)
                        page.needsFullUpload = true
                    }
                }
            }
        }
        timeBase.setBase(newBase)
    }

    private fun internalClear() {
        for (i in pages.indices) {
            val page = pages[i]
            deleteTexture(page.textureId)
            deleteBuffer(page.vboId)
            deleteVao(page.vaoId)
        }
        pages.clear()
        commentAtlasPages.clear()
        emotePages.clear()
        resetCommentState()
        emoteAtlasState?.clear()
        timeBase.reset()
        lastAtlasStatsLogNanos = 0L
    }

    private fun resetCommentState() {
        slotHandles = arrayOfNulls(0)
        handlePage = arrayOfNulls(0)
        handleIndex = IntArray(0)
        handleKey = arrayOfNulls(0)
        handleRegion = arrayOfNulls(0)
        nextHandleId = 0
        freeHandles = IntArray(32)
        freeHandleCount = 0
    }

    private fun deletePage(page: DrawPage) {
        pages.remove(page)
        if (page.kind == DrawPage.Kind.COMMENT_ATLAS) {
            commentAtlasPages.remove(page)
        } else if (page.kind == DrawPage.Kind.EMOTE) {
            emotePages.remove(page)
        }
        deleteTexture(page.textureId)
        deleteBuffer(page.vboId)
        deleteVao(page.vaoId)
    }

    private fun ensureSlotStorage(slot: Int) {
        if (slot < slotHandles.size) return
        var newSize = maxOf(16, slotHandles.size * 2)
        while (newSize <= slot) newSize *= 2
        slotHandles = slotHandles.copyOf(newSize)
    }

    private fun allocateHandle(): Int {
        if (freeHandleCount > 0) {
            return freeHandles[--freeHandleCount]
        }
        val handle = nextHandleId++
        if (handle >= handlePage.size) {
            var newSize = maxOf(16, handlePage.size * 2)
            while (newSize <= handle) newSize *= 2
            handlePage = handlePage.copyOf(newSize)
            handleIndex = handleIndex.copyOf(newSize)
            handleKey = handleKey.copyOf(newSize)
            handleRegion = handleRegion.copyOf(newSize)
            handleIndex.fill(-1, handle + 1, newSize)
        }
        return handle
    }

    private fun releaseHandleId(handle: Int) {
        if (freeHandleCount == freeHandles.size) {
            freeHandles = freeHandles.copyOf(maxOf(32, freeHandles.size * 2))
        }
        freeHandles[freeHandleCount++] = handle
    }

    // ---------------------------------------------------------------------
    // テクスチャ・アトラス
    // ---------------------------------------------------------------------

    private fun createCommentAtlasPage(): DrawPage {
        val textureId = createEmptyPageTexture(pageSize, DrawPage.Kind.COMMENT_ATLAS)
        val allocator = ShelfAllocator(pageSize, pageSize, ATLAS_PADDING)
        val page = createDrawPage(DrawPage.Kind.COMMENT_ATLAS, textureId, allocator)
        commentAtlasPages.add(page)
        return page
    }

    private fun createDrawPage(
        kind: DrawPage.Kind,
        textureId: Int,
        allocator: ShelfAllocator?,
    ): DrawPage {
        GLES30.glGenBuffers(1, scratchId, 0)
        val vboId = scratchId[0]
        GLES30.glGenVertexArrays(1, scratchId, 0)
        val vaoId = scratchId[0]
        val page = DrawPage(kind, textureId, vaoId, vboId, allocator)

        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVboId)
        GLES30.glEnableVertexAttribArray(ATTRIB_POSITION)
        GLES30.glVertexAttribPointer(ATTRIB_POSITION, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glVertexAttribDivisor(ATTRIB_POSITION, 0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glEnableVertexAttribArray(ATTRIB_MOTION)
        GLES30.glVertexAttribPointer(
            ATTRIB_MOTION, 4, GLES30.GL_FLOAT, false, InstanceList.STRIDE_BYTES, 0,
        )
        GLES30.glVertexAttribDivisor(ATTRIB_MOTION, 1)
        GLES30.glEnableVertexAttribArray(ATTRIB_RECT)
        GLES30.glVertexAttribPointer(
            ATTRIB_RECT, 4, GLES30.GL_FLOAT, false, InstanceList.STRIDE_BYTES, 16,
        )
        GLES30.glVertexAttribDivisor(ATTRIB_RECT, 1)
        GLES30.glEnableVertexAttribArray(ATTRIB_UV)
        GLES30.glVertexAttribPointer(
            ATTRIB_UV, 4, GLES30.GL_FLOAT, false, InstanceList.STRIDE_BYTES, 32,
        )
        GLES30.glVertexAttribDivisor(ATTRIB_UV, 1)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        pages.add(page)
        return page
    }

    private fun createEmptyPageTexture(size: Int, kind: DrawPage.Kind): Int {
        val id = nextTextureId()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        configureTexture()
        if (kind == DrawPage.Kind.COMMENT_ATLAS) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RG8,
                size,
                size,
                0,
                GLES30.GL_RG,
                GLES30.GL_UNSIGNED_BYTE,
                null,
            )
        } else {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA8,
                size,
                size,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                null,
            )
        }
        return id
    }

    private fun configureTexture() {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    /**
     * RG8 の文字アトラスへ、[coverage] のうち [tileX] から [tileWidth] 列を書き込む。
     * 左右の余白列には隣のタイルの実画素を写し、コメントの外側の端と上下の余白は透明のままにする。
     */
    private fun uploadTextTile(
        page: DrawPage,
        region: ShelfAllocator.Region,
        coverage: TextCoverage,
        tileX: Int,
        tileWidth: Int,
    ) {
        val neighbors = AtlasTiling.neighborPadding(
            tileX = tileX,
            tileWidth = tileWidth,
            commentWidth = coverage.width,
            padding = ATLAS_PADDING,
        )
        val sourceX = tileX - neighbors.left
        val uploadWidth = neighbors.left + tileWidth + neighbors.right
        val buffer = coverage.buffer
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, page.textureId)
        clearPadding(page, region)
        buffer.position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, RG8_BYTES_PER_PIXEL)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, coverage.width)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_PIXELS, sourceX)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_ROWS, 0)
        try {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                region.x - neighbors.left,
                region.y,
                uploadWidth,
                coverage.height,
                GLES30.GL_RG,
                GLES30.GL_UNSIGNED_BYTE,
                buffer,
            )
        } finally {
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_PIXELS, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_ROWS, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        }
    }

    /**
     * [region] の周囲の余白を透明にする。領域の再利用で古い画素が余白に残り、線形補間でにじむのを防ぐ。
     * 余白付きのビットマップを作り直すとコメントごとに CPU でのコピーとメモリ確保が起きるので、
     * 細長い 4 本をゼロのバッファから直接書く。
     */
    private fun clearPadding(page: DrawPage, region: ShelfAllocator.Region) {
        val p = ATLAS_PADDING
        if (p <= 0) return
        val isText = page.kind == DrawPage.Kind.COMMENT_ATLAS
        val format = if (isText) GLES30.GL_RG else GLES30.GL_RGBA
        val bytesPerPixel = if (isText) RG8_BYTES_PER_PIXEL else BYTES_PER_PIXEL
        val outerW = region.width + 2 * p
        val zeros = zeroBuffer(maxOf(outerW, region.height) * p * bytesPerPixel)
        val target = GLES30.GL_TEXTURE_2D
        val type = GLES30.GL_UNSIGNED_BYTE
        if (isText) GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, RG8_BYTES_PER_PIXEL)
        try {
            GLES30.glTexSubImage2D(target, 0, region.x - p, region.y - p, outerW, p, format, type, zeros)
            zeros.position(0)
            GLES30.glTexSubImage2D(target, 0, region.x - p, region.y + region.height, outerW, p, format, type, zeros)
            zeros.position(0)
            GLES30.glTexSubImage2D(target, 0, region.x - p, region.y, p, region.height, format, type, zeros)
            zeros.position(0)
            GLES30.glTexSubImage2D(target, 0, region.x + region.width, region.y, p, region.height, format, type, zeros)
        } finally {
            if (isText) GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        }
    }

    private fun zeroBuffer(bytes: Int): ByteBuffer {
        val existing = zeroUploadBuffer
        if (existing != null && existing.capacity() >= bytes) {
            existing.position(0)
            return existing
        }
        // allocateDirect の中身は 0 で初期化される。以後は書き込まないので 0 のまま使い回せる。
        val buffer = ByteBuffer.allocateDirect(maxOf(bytes, pageSize * ATLAS_PADDING * BYTES_PER_PIXEL))
            .order(ByteOrder.nativeOrder())
        zeroUploadBuffer = buffer
        return buffer
    }

    private fun uploadEmoteCell(
        page: DrawPage,
        cellIndex: Int,
        placement: EmotePlacement,
        state: EmoteAtlasState,
    ) {
        val source = placement.image
        val srcW = source.width
        val srcH = source.height
        if (srcW <= 0 || srcH <= 0) return
        val cellSize = state.cellSizePx
        val padding = state.paddingPx
        val inner = EmoteAtlasState.innerContentSize(cellSize, padding)
        // 拡大はしない。小さい解像度を CPU で拡大してから GPU で縮小すると、ぼやけてちらつく。
        val scale = minOf(1f, inner.toFloat() / srcW, inner.toFloat() / srcH)
        val dstW = max(1, (srcW * scale).toInt()).coerceAtMost(inner)
        val dstH = max(1, (srcH * scale).toInt()).coerceAtMost(inner)

        val cellBitmap = ensureEmoteCellScratch(cellSize)
        val canvas = emoteCellCanvas!!
        // 前の画像が残らないよう消してから描く。
        cellBitmap.eraseColor(0)
        emoteDstRect.set(
            padding.toFloat(),
            padding.toFloat(),
            (padding + dstW).toFloat(),
            (padding + dstH).toFloat(),
        )
        canvas.drawBitmap(source, null, emoteDstRect, emoteUploadPaint)

        val local = cellIndex % state.cellsPerPage
        val col = local % state.cellsPerRow
        val row = local / state.cellsPerRow
        val cellX = col * cellSize
        val cellY = row * cellSize

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, page.textureId)
        GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, cellX, cellY, cellBitmap)

        val pageExtent = state.pageSizePx.toFloat()
        state.setUv(
            cellIndex,
            (cellX + padding) / pageExtent,
            (cellY + padding) / pageExtent,
            (cellX + padding + dstW) / pageExtent,
            (cellY + padding + dstH) / pageExtent,
        )
    }

    /** エモート 1 個をアップロードするときの使い回しの [Bitmap] を返す。 */
    private fun ensureEmoteCellScratch(size: Int): Bitmap {
        val existing = emoteCellBitmap
        if (existing != null && !existing.isRecycled &&
            existing.width == size && existing.height == size
        ) {
            if (emoteCellCanvas == null) emoteCellCanvas = Canvas(existing)
            return existing
        }
        emoteCellCanvas = null
        if (existing != null && !existing.isRecycled) existing.recycle()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        emoteCellBitmap = bitmap
        emoteCellCanvas = Canvas(bitmap)
        return bitmap
    }

    // ---------------------------------------------------------------------
    // インスタンスバッファ
    // ---------------------------------------------------------------------

    private fun onInstanceAdded(page: DrawPage, index: Int) {
        if (!canUseGl() || page.needsFullUpload) return
        if (page.instances.count > page.gpuCapacity) {
            uploadAllInstances(page)
        } else {
            uploadSingleInstance(page, index)
        }
    }

    private fun onInstanceRemoved(page: DrawPage, changedIndex: Int, moved: Boolean) {
        if (!canUseGl() || page.needsFullUpload) return
        if (moved && changedIndex < page.instances.count) {
            uploadSingleInstance(page, changedIndex)
        }
    }

    private fun ensureUploadCapacity(floats: Int) {
        val bytes = floats * 4
        val existing = uploadBuffer
        if (existing != null && existing.capacity() >= bytes) return
        var capacity = maxOf(256, existing?.capacity()?.times(2) ?: 0)
        while (capacity < bytes) capacity *= 2
        val buffer = ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder())
        uploadBuffer = buffer
        uploadFloatBuffer = buffer.asFloatBuffer()
    }

    private fun uploadSingleInstance(page: DrawPage, index: Int) {
        ensureUploadCapacity(InstanceList.STRIDE)
        val buffer = uploadBuffer!!
        val floats = uploadFloatBuffer!!
        buffer.clear()
        floats.clear()
        floats.put(page.instances.data, index * InstanceList.STRIDE, InstanceList.STRIDE)
        buffer.limit(InstanceList.STRIDE_BYTES)
        buffer.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, page.vboId)
        GLES30.glBufferSubData(
            GLES30.GL_ARRAY_BUFFER,
            index * InstanceList.STRIDE_BYTES,
            InstanceList.STRIDE_BYTES,
            buffer,
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun uploadAllInstances(page: DrawPage) {
        val count = page.instances.count
        page.needsFullUpload = false
        if (count <= 0) return
        val floatsCount = count * InstanceList.STRIDE
        ensureUploadCapacity(floatsCount)
        val buffer = uploadBuffer!!
        val floats = uploadFloatBuffer!!
        buffer.clear()
        floats.clear()
        floats.put(page.instances.data, 0, floatsCount)
        val byteCount = floatsCount * 4
        buffer.limit(byteCount)
        buffer.position(0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, page.vboId)
        if (page.gpuCapacity < count) {
            val newCapacity = maxOf(
                INITIAL_PAGE_INSTANCE_CAPACITY,
                count,
                if (page.gpuCapacity > 0) page.gpuCapacity * 2 else 0,
            )
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                newCapacity * InstanceList.STRIDE_BYTES,
                null,
                GLES30.GL_DYNAMIC_DRAW,
            )
            page.gpuCapacity = newCapacity
        }
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, byteCount, buffer)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    // ---------------------------------------------------------------------
    // 保留操作・削除
    // ---------------------------------------------------------------------

    private fun dropPendingOps() {
        while (pendingOps.isNotEmpty()) {
            val op = pendingOps.removeFirst()
            if (op is PendingOp.Add) {
                op.comment.textCoverage?.release()
            }
        }
    }

    private fun flushPendingOps() {
        while (pendingOps.isNotEmpty() && canUseGl()) {
            val op = pendingOps.removeFirst()
            when (op) {
                is PendingOp.Add -> internalAdd(op.slot, op.comment, op.motion)
                is PendingOp.Remove -> internalRemoveSlot(op.slot)
            }
        }
    }

    private fun nextTextureId(): Int {
        GLES30.glGenTextures(1, scratchId, 0)
        return scratchId[0]
    }

    private fun deleteTexture(id: Int) {
        if (id == 0) return
        if (canUseGl()) {
            deleteGlObjectNow(TEXTURE, id)
        } else {
            if (pendingDeleteTextureCount == pendingDeleteTextures.size) {
                pendingDeleteTextures = pendingDeleteTextures.copyOf(
                    maxOf(8, pendingDeleteTextures.size * 2),
                )
            }
            pendingDeleteTextures[pendingDeleteTextureCount++] = id
        }
    }

    private fun deleteBuffer(id: Int) {
        if (id == 0) return
        if (canUseGl()) {
            deleteGlObjectNow(BUFFER, id)
        } else {
            if (pendingDeleteBufferCount == pendingDeleteBuffers.size) {
                pendingDeleteBuffers = pendingDeleteBuffers.copyOf(
                    maxOf(8, pendingDeleteBuffers.size * 2),
                )
            }
            pendingDeleteBuffers[pendingDeleteBufferCount++] = id
        }
    }

    private fun deleteVao(id: Int) {
        if (id == 0) return
        if (canUseGl()) {
            deleteGlObjectNow(VAO, id)
        } else {
            if (pendingDeleteVaoCount == pendingDeleteVaos.size) {
                pendingDeleteVaos = pendingDeleteVaos.copyOf(
                    maxOf(8, pendingDeleteVaos.size * 2),
                )
            }
            pendingDeleteVaos[pendingDeleteVaoCount++] = id
        }
    }

    private fun deleteGlObjectNow(kind: Int, id: Int) {
        if (id == 0) return
        scratchId[0] = id
        when (kind) {
            TEXTURE -> GLES30.glDeleteTextures(1, scratchId, 0)
            BUFFER -> GLES30.glDeleteBuffers(1, scratchId, 0)
            VAO -> GLES30.glDeleteVertexArrays(1, scratchId, 0)
        }
    }

    private fun flushPendingDeletes() {
        if (!canUseGl()) return
        if (pendingDeleteTextureCount > 0) {
            for (i in 0 until pendingDeleteTextureCount) {
                deleteGlObjectNow(TEXTURE, pendingDeleteTextures[i])
            }
            pendingDeleteTextureCount = 0
        }
        if (pendingDeleteBufferCount > 0) {
            for (i in 0 until pendingDeleteBufferCount) {
                deleteGlObjectNow(BUFFER, pendingDeleteBuffers[i])
            }
            pendingDeleteBufferCount = 0
        }
        if (pendingDeleteVaoCount > 0) {
            for (i in 0 until pendingDeleteVaoCount) {
                deleteGlObjectNow(VAO, pendingDeleteVaos[i])
            }
            pendingDeleteVaoCount = 0
        }
    }

    private fun applyFrameRate(surface: Surface, fps: Float) {
        surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
    }

    private fun checkGlError(operation: String) {
        var error = GLES30.glGetError()
        while (error != GLES30.GL_NO_ERROR) {
            Log.e(TAG, "$operation: glError 0x${Integer.toHexString(error)}")
            error = GLES30.glGetError()
        }
    }

    private companion object {
        const val TAG = "GlCommentRenderer"
        const val EGL_OPENGL_ES3_BIT_KHR = 0x40

        /** Perfetto / systrace の区間名。コメント 1 件の登録 (テクスチャ・インスタンスの転送)。 */
        const val TRACE_UPLOAD = "Danmaku#upload"
        const val TRACE_TEXT_TILE = "Danmaku#textTile"
        const val TRACE_EMOTE_CELL = "Danmaku#emoteCell"
        const val TRACE_NEW_PAGE = "Danmaku#newPage"

        /** [block] を Perfetto / systrace の区間 [section] で囲む (計測していないときはほぼ無コスト)。 */
        private inline fun <T> traced(section: String, block: () -> T): T {
            Trace.beginSection(section)
            try {
                return block()
            } finally {
                Trace.endSection()
            }
        }
        const val DESTROY_TIMEOUT_MS = 1000L
        const val NO_PRESENTATION_TIME = Long.MIN_VALUE
        const val NANOS_PER_SECOND: Double = 1_000_000_000.0
        const val ATLAS_PADDING = 1
        const val BYTES_PER_PIXEL = 4
        const val RG8_BYTES_PER_PIXEL = 2
        const val MAX_PAGE_SIZE = 2048
        const val DEFAULT_PAGE_SIZE = 2048
        const val INITIAL_PAGE_INSTANCE_CAPACITY = 16

        /** デバッグビルドでアトラス統計を出す間隔 (ナノ秒)。 */
        const val ATLAS_STATS_INTERVAL_NANOS = 10_000_000_000L

        const val ATTRIB_POSITION = 0
        const val ATTRIB_MOTION = 1
        const val ATTRIB_RECT = 2
        const val ATTRIB_UV = 3

        const val TEXTURE = 0
        const val BUFFER = 1
        const val VAO = 2

        val EGL_NONE_ATTRIBS = intArrayOf(EGL14.EGL_NONE)

        const val VERTEX_SHADER_SOURCE = """#version 300 es
layout(location = 0) in vec2 aUnitPos;
layout(location = 1) in vec4 aMotion; // t0Rel, startX, speed, y
layout(location = 2) in vec4 aRect;   // dx, dy, width, height
layout(location = 3) in vec4 aUv;     // u0, v0, u1, v1
uniform float uTime;
uniform vec2 uViewport;
out vec2 vUv;
void main() {
    float left = aMotion.y - aMotion.z * (uTime - aMotion.x) + aRect.x;
    float top = aMotion.w + aRect.y;
    vec2 pixel = vec2(left + aUnitPos.x * aRect.z, top + aUnitPos.y * aRect.w);
    vec2 clip = vec2(pixel.x / uViewport.x * 2.0 - 1.0, 1.0 - pixel.y / uViewport.y * 2.0);
    gl_Position = vec4(clip, 0.0, 1.0);
    vUv = mix(aUv.xy, aUv.zw, aUnitPos);
}
"""

        const val TEXT_FRAGMENT_SHADER_SOURCE = """#version 300 es
// RG8: R = 塗りの被覆率、G = 縁取りの被覆率。色を掛けて premultiplied alpha で出す。
// UV は 2048px のページで 1 テクセル未満の精度が要るので highp (mediump だと端末により 1 テクセルずれる)。
precision highp float;
uniform sampler2D uTex;
uniform vec3 uFillColor;
uniform vec3 uOutlineColor;
in vec2 vUv;
out vec4 outColor;
void main() {
    vec2 coverage = texture(uTex, vUv).rg;
    float fillA = coverage.r;
    float outlineA = coverage.g;
    float alpha = fillA + outlineA * (1.0 - fillA);
    vec3 rgb = uFillColor * fillA + uOutlineColor * outlineA * (1.0 - fillA);
    outColor = vec4(rgb, alpha);
}
"""

        const val EMOTE_FRAGMENT_SHADER_SOURCE = """#version 300 es
// UV は 2048px のページで 1 テクセル未満の精度が要るので highp (mediump だと端末により 1 テクセルずれる)。
precision highp float;
uniform sampler2D uTex;
in vec2 vUv;
out vec4 outColor;
void main() {
    outColor = texture(uTex, vUv);
}
"""

        // 単位四角形 (左上原点、三角形ストリップ)。UV もそのまま使う。
        val QUAD_VERTICES = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f,
        )
    }
}
