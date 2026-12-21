package io.github.zaochuan5854.danmaku

import android.graphics.PixelFormat
import android.net.ConnectivityManager
import android.util.TypedValue
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import io.github.zaochuan5854.danmaku.engine.CommentOverlayEngine
import io.github.zaochuan5854.danmaku.render.DefaultCommentRasterizer
import io.github.zaochuan5854.danmaku.render.EmotePrefetcher
import io.github.zaochuan5854.danmaku.render.EmoteUrls
import io.github.zaochuan5854.danmaku.render.gl.GlCommentRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * プレーヤーの上の [SurfaceView] 1 枚に弾幕を流す。:danmaku の唯一の入口。
 *
 * 【モジュール間の契約】:app はこのクラスだけを使う。変更はオーケストレーターが行う。
 *
 * - [surfaceView] は呼び出し側がレイアウトに置く (動画の SurfaceView の上、コントロールの下)。
 *   このクラスが `setZOrderMediaOverlay(true)`、透過フォーマット、タッチ・フォーカス不可を設定するので、
 *   **[surfaceView] がウィンドウに attach される前** (Fragment の onViewCreated など) に作ること。
 * - 描画は専用スレッドで OpenGL ES 3。描画領域は [surfaceView] の大きさ × 表示範囲 %。
 *   大きさの変化 (回転・全画面切り替えなど) には自分で追従する。
 * - 表示中のコメントが 0 件の間は描画ループを止め、レイヤーも隠す (合成の負荷をなくす)。
 * - [prefetchEmotes] 以外のメソッドは **メインスレッド** から呼ぶ。[release] 後の呼び出しは何もしない。
 *   [prefetchEmotes] は任意のスレッドから呼んでよい。
 */
class DanmakuSession(
    private val surfaceView: SurfaceView,
    /** エモート画像の取得に使う。アプリの既存のクライアントを渡してよい。 */
    okHttpClient: OkHttpClient,
) {
    private val appContext = surfaceView.context.applicationContext
    private val resources = surfaceView.resources
    private val displayMetrics = resources.displayMetrics
    @Volatile private var released = false
    @Volatile private var currentSettings: DanmakuSettings = DanmakuSettings().coerced()

    /** 画面の短辺 (px)。文字サイズの基準。メインスレッドで更新し、ワーカースレッドが読む。 */
    @Volatile private var displayShortSidePx = 0
    private val windowManager = surfaceView.context.getSystemService(WindowManager::class.java)
    private val connectivityManager = appContext.getSystemService(ConnectivityManager::class.java)
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        updateDisplayShortSide()
    }

    private val renderer: GlCommentRenderer
    private val rasterizer: DefaultCommentRasterizer
    private val prefetcher: EmotePrefetcher
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine: CommentOverlayEngine

    init {
        surfaceView.setZOrderMediaOverlay(true)
        surfaceView.holder.setFormat(PixelFormat.TRANSLUCENT)
        surfaceView.isClickable = false
        surfaceView.isFocusable = false
        surfaceView.isFocusableInTouchMode = false
        surfaceView.isLongClickable = false

        updateDisplayShortSide()
        surfaceView.addOnLayoutChangeListener(layoutListener)

        renderer = GlCommentRenderer(surfaceView)
        rasterizer = DefaultCommentRasterizer(appContext, okHttpClient)
        prefetcher = rasterizer.createPrefetcher(prefetchScope) { isNetworkUnmetered() }
        engine = CommentOverlayEngine(
            renderer = renderer,
            rasterizer = rasterizer,
            spToPx = ::spToPx,
            referenceHeightPx = { displayShortSidePx },
        )
        // ディスクキャッシュが上限を超えていたら、古い順に裏で消す。
        prefetchScope.launch {
            rasterizer.trimDiskCache()
        }
    }

    /**
     * コメントの供給元を設定して流し始める。既に供給元があれば置き換える (流れているコメントはそのまま)。
     * [messages] は :danmaku 側のワーカーで collect する。
     */
    fun start(messages: Flow<DanmakuMessage>) {
        if (released) return
        engine.start(messages)
    }

    /** 供給元を止める。流れているコメントはそのまま流れきる。 */
    fun stop() {
        if (released) return
        engine.stopSource()
    }

    /**
     * 設定を反映する。不透明度・表示範囲・色はすぐに反映し (色は表示中のコメントにも付く)、
     * それ以外は変更後に届いたコメントから反映する。
     */
    fun updateSettings(settings: DanmakuSettings) {
        if (released) return
        currentSettings = settings.coerced()
        engine.updateSettings(currentSettings)
    }

    /**
     * false なら描画を止めて流れているコメントを全部消し、届いたコメントは捨てる
     * (画面が見えない・音声のみ・PiP・最小化中など)。true で再開する。
     */
    fun setRenderingEnabled(enabled: Boolean) {
        if (released) return
        engine.setRenderingEnabled(enabled)
    }

    /**
     * チャンネルのエモート画像を先読みしてディスクキャッシュに入れる (デコードはしない)。
     * **任意のスレッドから呼んでよい** (メインスレッドに限らない)。
     *
     * - 従量制でない回線 (Wi-Fi など) のときだけ取得する。従量制の回線では何もしない。
     *   開始時と各ダウンロードの前に確認し、従量制になったら静かに止まる。
     * - 呼ぶたびに前回の先読みを止め、[emotes] で置き換える (チャンネルの切り替えやエモート一覧の更新)。
     *   空のリストを渡すと止めるだけ。
     * - 解像度は現在の文字サイズの全画面 (文字の拡大率 1) でのエモートの高さ
     *   (`spToPx(textSizeSp) * 1.2`) から [EmoteUrls.selectTarget] で選ぶ。
     * - キャッシュにあるものは取得しない。同時接続数は最大 4 本、低優先度で取得する。
     */
    fun prefetchEmotes(emotes: Collection<DanmakuEmote>) {
        if (released) return
        if (emotes.isEmpty() || !isNetworkUnmetered()) {
            prefetcher.prefetch(emptyList())
            return
        }
        val emoteHeight = spToPx(currentSettings.textSizeSp) * EMOTE_HEIGHT_RATIO
        val targets = if (emotes.isEmpty()) {
            emptyList()
        } else {
            emotes.mapNotNull { EmoteUrls.selectTarget(it, emoteHeight) }
        }
        prefetcher.prefetch(targets)
    }

    /** 流れているコメントを全部消す (チャンネルの切り替えなど)。 */
    fun clear() {
        if (released) return
        engine.clear()
    }

    /** すべてのリソースを解放する。[surfaceView] は呼び出し側のもの。 */
    fun release() {
        if (released) return
        released = true
        prefetcher.cancel()
        prefetchScope.cancel()
        surfaceView.removeOnLayoutChangeListener(layoutListener)
        engine.release()
        rasterizer.close()
    }

    private fun spToPx(sp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, displayMetrics)

    /** 回線が従量制でない (Wi-Fi など) ときだけ true。確認できなければ false。 */
    private fun isNetworkUnmetered(): Boolean = try {
        connectivityManager?.isActiveNetworkMetered == false
    } catch (_: SecurityException) {
        false
    }

    /** 回転や折りたたみ端末の画面切り替えに追従するため、レイアウトのたびに取り直す。 */
    private fun updateDisplayShortSide() {
        val bounds = windowManager?.maximumWindowMetrics?.bounds ?: return
        val shortSide = minOf(bounds.width(), bounds.height())
        if (shortSide > 0) displayShortSidePx = shortSide
    }

    private companion object {
        const val EMOTE_HEIGHT_RATIO = 1.2f
    }
}
