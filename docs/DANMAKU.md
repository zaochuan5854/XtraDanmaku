# 弾幕 (ニコニコ風コメント) 機能

Xtra のプレーヤーで、ライブ配信のチャットを動画の上に右から左へ流す。
描画部分は作者自身の別リポジトリ https://github.com/zaochuan5854/twitch-comment-overlay
(以下「元リポジトリ」) からコピーして Xtra 側で直す。元リポジトリの設計は同リポジトリの `docs/DESIGN.md`。

## 方針 (決定事項)

- **対象はライブ配信のみ** (アーカイブ / ダウンロード済み動画は後回し。VOD では流さない)。
- **minSdk は 30** (Xtra 全体)。API 30 未満の分岐は追加しない。
- **描画は OpenGL ES 3 のみ**。元リポジトリの Canvas 版 (`render/canvas/`、`RendererKind`) は持ち込まない。
  Choreographer へのフォールバック (EGL `presentation_time` 拡張が無い端末用のフレームタイミング) は残す。
- 描画先はプレーヤー全体 (`PlayerLayout`) に重ねた `SurfaceView` 1 枚。動画の領域 (`AspectRatioFrameLayout`) ではないので、
  全画面時は動画の横の黒い領域にも流れる
  (`setZOrderMediaOverlay(true)`、透過)。コメントが 0 件の間はレイヤーを隠す
  (`SurfaceView.getSurfaceControl()` + `SurfaceControl.Transaction.setVisibility`)。
- 文字サイズの設定値は全画面 (動画の高さ = 画面の短辺) のときの大きさ。動画の表示が小さいときは
  「描画領域の高さ / 画面の短辺」(0.3〜1) を掛けて縮め、縦画面でもほぼ同じ行数が入るようにする。
- コメントの元は Xtra の `ChatViewModel.danmakuMessages` (チャット欄の `newMessage` とは別。チャット欄の間引きに影響しない)。元リポジトリの IRC クライアント (`:twitch`) は持ち込まない。
- オーバーレイウィンドウ・前面サービス・通知・アクセシビリティ互換モード・DataStore・benchmark ビルドは持ち込まない。
- 設定は Xtra の SharedPreferences (`prefs()`) と Preference XML。

## モジュール

```
:danmaku-core   純 Kotlin (JVM)。配置計算。元リポジトリの :danmaku-core
:danmaku        Android ライブラリ。engine / render (GL) / エモート取得。入口は DanmakuSession
:app            Xtra。チャット → DanmakuMessage の変換、プレーヤーへの組み込み、設定画面
```

## モジュール間の契約 (変更はオーケストレーターのみ)

- `danmaku/src/main/kotlin/io/github/zaochuan5854/danmaku/`
  - `DanmakuMessage.kt` — 入力の型 (エモートは URL で持つ。位置はコードポイント単位)
  - `DanmakuSettings.kt` — 設定の型
  - `DanmakuSession.kt` — :app が使う唯一の入口
  - `DanmakuFrameRates.kt` — 設定画面用のフレームレート選択肢
- `app/src/main/java/com/github/andreyasadchy/xtra/danmaku/DanmakuPrefs.kt` — prefs のキー・既定値・読み出し

## 並列の作業ブランチ (すべて `feature/danmaku` から切り、`feature/danmaku` にマージする)

| ブランチ | 内容 | 触ってよい場所 |
| --- | --- | --- |
| `feature/danmaku-modules` | :danmaku-core と :danmaku の中身 (契約の TODO を実装) | `danmaku-core/`、`danmaku/` |
| `feature/danmaku-player` | チャット → DanmakuMessage 変換、プレーヤーへの組み込み、切り替えボタン | `app/` のプレーヤー・チャット周り、`values/strings_danmaku_player.xml` |
| `feature/danmaku-settings` | 設定画面 | `app/` の設定周り、`res/xml/danmaku_preferences.xml`、`values/strings_danmaku_settings.xml` |

## 動作確認

USB 接続の実機 **XIG05** (adb シリアル `24d12b4c`、Android 16 / API 36) を使う。
PC には別の端末も繋がっているので、adb は必ず `-s 24d12b4c` を付ける。

```bash
./gradlew :app:assembleDebug
adb -s 24d12b4c install -r app/build/outputs/apk/debug/app-debug.apk
adb -s 24d12b4c shell am start -n com.github.andreyasadchy.xtra.debug/com.github.andreyasadchy.xtra.ui.main.MainActivity
adb -s 24d12b4c exec-out screencap -p > /tmp/x.png
adb -s 24d12b4c logcat -v time | grep -iE "danmaku|AndroidRuntime"
```
