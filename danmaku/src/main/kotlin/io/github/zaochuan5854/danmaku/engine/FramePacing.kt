package io.github.zaochuan5854.danmaku.engine

/**
 * 描画ループのフレームタイミング方式。デバッグ用に切り替えられる。
 *
 * - [CHOREOGRAPHER]: 従来の Choreographer のフレームコールバック (必要なら遅延登録)。
 * - [PRESENT]: エンジンスレッドの Handler で次に表示する vsync の手前に 1 回だけ起きて描き、
 *   `EGL_ANDROID_presentation_time` で表示時刻を指定する。GL 版で EGL 拡張が使えるときだけ有効。
 */
enum class FramePacing {
    CHOREOGRAPHER,
    PRESENT,
}
