package io.github.zaochuan5854.danmaku

import android.view.SurfaceView
import kotlinx.coroutines.flow.Flow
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
 * - すべてのメソッドは **メインスレッド** から呼ぶ。[release] 後の呼び出しは何もしない。
 */
class DanmakuSession(
    surfaceView: SurfaceView,
    /** エモート画像の取得に使う。アプリの既存のクライアントを渡してよい。 */
    okHttpClient: OkHttpClient,
) {
    /**
     * コメントの供給元を設定して流し始める。既に供給元があれば置き換える (流れているコメントはそのまま)。
     * [messages] は :danmaku 側のワーカーで collect する。
     */
    fun start(messages: Flow<DanmakuMessage>) {
        TODO("implemented on feature/danmaku-modules")
    }

    /** 供給元を止める。流れているコメントはそのまま流れきる。 */
    fun stop() {
        TODO("implemented on feature/danmaku-modules")
    }

    /**
     * 設定を反映する。不透明度と表示範囲はすぐに、それ以外は変更後に届いたコメントから反映する。
     */
    fun updateSettings(settings: DanmakuSettings) {
        TODO("implemented on feature/danmaku-modules")
    }

    /**
     * false なら描画を止めて流れているコメントを全部消し、届いたコメントは捨てる
     * (画面が見えない・音声のみ・PiP・最小化中など)。true で再開する。
     */
    fun setRenderingEnabled(enabled: Boolean) {
        TODO("implemented on feature/danmaku-modules")
    }

    /** 流れているコメントを全部消す (チャンネルの切り替えなど)。 */
    fun clear() {
        TODO("implemented on feature/danmaku-modules")
    }

    /** すべてのリソースを解放する。[surfaceView] は呼び出し側のもの。 */
    fun release() {
        TODO("implemented on feature/danmaku-modules")
    }
}
