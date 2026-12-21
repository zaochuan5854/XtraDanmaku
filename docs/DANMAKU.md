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

## 描画の最適化 (2026-12-21 計画)

統合ブランチは `feature/danmaku-perf` (master から)。下の 3 ブランチはここから切り、ここにマージする。
レビューとマージ、XIG05 での計測はオーケストレーターが行う。**作業ブランチの担当者は XIG05 を使わない**
(GL の instrumented test が必要なら、`/home/user/projects/AGENTS.md` の acem エミュレータ `127.0.0.1:5561` を使う)。

### 土台 (オーケストレーターがコミット済み)

- `CommentRasterizer` を 2 段階に分けた。`loadEmotes` (suspend、並行に呼んでよい) と
  `rasterize(message, style, emotes)` (suspend しない、1 本のワーカーから順に呼ぶ)。
- `DanmakuSession.prefetchEmotes(emotes)` (空実装)。
- 計測区間 (`android.os.Trace`): `Danmaku#frame`、`Danmaku#drain`、`Danmaku#rasterize`、`Danmaku#upload`。

### 作業ブランチ

| ブランチ | 内容 | 触ってよい場所 |
| --- | --- | --- |
| `feature/danmaku-perf-emotes` | (1) エモート待ちで後続をブロックしない・先読み・ディスクキャッシュの上限 | `DefaultCommentRasterizer` の `loadEmotes` / `loadEmoteBitmaps`、`EmoteImageStore`、`EmoteFetcher`、`EmoteUrls`、`CommentOverlayEngine` の `start` / `processMessage`、`DanmakuSession.prefetchEmotes`、:app の `DanmakuController`、AndroidManifest (権限) |
| `feature/danmaku-perf-textures` | (2) 長いコメントをアトラスに分割配置 (専用テクスチャの廃止)、(4) 文字テクスチャを RG8 に、(5) ビットマップ・バッファの使い回し、(6) アトラスの統計ログ | `DefaultCommentRasterizer` の描画部分 (`rasterize` 以降)、`CommentRasterizer.kt` の `RasterizedComment`、`render/gl/` |
| `feature/danmaku-perf-pacing` | (3) 転送のまとめ処理に時間の上限 | `CommentOverlayEngine` の `onCommentReady` / `drainPendingComments` / `onPresentFrame` まわり |

### (1) エモート
- 画像がメモリかディスクにあるコメントはすぐ描く。通信が要るコメントだけ、そのコメントだけが最大 300ms 待つ
  (後続のコメントは先に流れる。順番は最大 300ms 入れ替わってよい)。間に合わなければエモート名を文字で描く。
  - メモリだけの判定は `CommentRasterizer.peekEmotes` (非 suspend)。メモリに無ければ `loadEmotes` を IO コルーチンで
    走らせ、結果をワーカーに戻して `rasterize` する。待つコメントは同時 16 件までで、超えた分は待たずに
    メモリにある画像だけで描く。
  - 選んだ解像度が無くても、より大きい解像度がメモリかディスクにあればそれを使う (GL 側で縮小する)。
  - 待った後は `renderingEnabled`・`released`・世代 (`activeGeneration`)・最大同時表示数を確認し、無効なら捨てる。
    `clear()`・`start()`・`setRenderingEnabled(false)`・`release()` で世代を進め、`release()` は待ちをキャンセルする。
- 先読み: `prefetchEmotes` はディスクへの保存だけ (デコードしない)。**従量制でない回線のときだけ**
  (`ConnectivityManager.isActiveNetworkMetered == false`)。同時 4 本、低優先度、キャッシュにあるものは飛ばす、
  呼び直し・`release` で前回分を止める。:app は 7TV / BTTV / FFZ のエモート一覧を渡す (Twitch のエモートは一覧が無いので対象外)。
  解像度は現在の文字サイズの全画面のエモートの高さ (`spToPx(textSizeSp) * 1.2`) で選ぶ。
  `DanmakuController` は索引の作り直しとチャンネル・ViewModel の切り替えで先読みし、購読を止めたら空リストで止める。
  1 セッションで先読みに落とすのは累計 20MB まで (4x の 7TV エモートは 1 個 100KB を超えることが多く、全部落とすと
  キャッシュの上限を超えて毎回落とし直しになるため)。一覧はチャンネル → グローバルの順なのでチャンネルのものが優先される。
- ディスクキャッシュは 50MB を上限に古い順 (最終更新時刻) に消す。セッション開始時に裏で縮め、ヒット時は最終更新時刻を更新する。

### (2)(4)(5)(6) テクスチャ
- 文字は縁取りと塗りの濃さを 2 チャンネル (RG8) で持ち、色はシェーダで付ける (`fill×fA + outline×sA×(1−fA)`、
  premultiplied)。文字用とエモート用 (RGBA) でプログラムを分ける。
- 文字の被覆率バッファは内容の四辺に 1px の透明な余白を含み (`TextCoverage.border`、行幅は `strideWidth`)、
  余白の画素は 0 で埋める。アトラスへは余白込みのバッファから 1 タイルにつき `glTexSubImage2D` 1 回で転送する
  (行幅・読み飛ばし列を `UNPACK_ROW_LENGTH` / `UNPACK_SKIP_PIXELS` で指定する)。左右の余白列には隣のタイルの
  実画素 (コメントの端では 0)、上下の余白行には 0 が入る。
- ページ幅を超えるコメントは、ページに入る幅ごとに分けてアトラスに置き、四角形を複数並べる (継ぎ目が見えないこと)。
- ラスタライズ用のビットマップ、RG8 のバッファ、エモート転送用のビットマップは使い回す。
- デバッグビルドでは、アトラスのページ数・使用率を定期的に logcat に出す (断片化の計測用)。

### (3) 転送のまとめ処理
- `drainPendingComments` の 1 回の処理時間を `min(vsync 周期 / 4, 2ms)` までにし、残りは次のフレームへ。
  vsync 周期が不明なら 2ms。`onCommentReadyNow` の前後を `System.nanoTime` で測り、少なくとも 1 件は処理する。
- 待機キューは最大同時表示数 (`effective.maxComments`) を上限にし、超えた分は古いものから捨てる。
  転送前に、世代違い・描画無効・サイズ未確定・最大同時表示数に達した待機コメントを捨てる。
- 予算切れの残りは、PRESENT のフレームループが動いていれば次のフレームで処理し、
  ループ停止中や Choreographer フォールバック中はエンジンスレッドへの follow-up で処理する
  (待機コメントが取り残されないようにする)。

### 計測 (オーケストレーター)
XIG05、全画面・横向き・バランス、コメントの多いチャンネル。土台と統合後で比べる:
Perfetto の各区間の p95 / 最大、表示に間に合わなかったフレーム数、エモート付きコメントの表示までの時間、
`dumpsys meminfo` の GL メモリ、30 分間のアトラスのページ数。

### 計測結果 (2026-12-21、XIG05、デバッグビルド、同じ配信で土台 → 統合後の順に 60 秒ずつ)

| 区間 | 土台 平均 / p95 / 最大 (ms) | 統合後 平均 / p95 / 最大 (ms) |
| --- | --- | --- |
| `Danmaku#upload` (1 件の転送) | 2.19 / 5.91 / 10.95 | 1.84 / 4.45 / 8.29 |
| `Danmaku#drain` (まとめ処理) | 2.64 / 7.17 / 16.85 | 2.22 / 5.17 / 8.81 |
| `Danmaku#frame` | 2.46 / 4.76 / 12.22 | 2.42 / 4.81 / 13.93 |
| `Danmaku#rasterize` (ワーカー) | 1.75 / 4.39 / 8.06 | 2.20 / 5.37 / 11.18 |

- 転送の大半は文字タイルの `glTexSubImage2D` (`Danmaku#textTile` 平均 1.8ms)。下のページサイズの検証で、
  原因はドライバの待ちや複製ではなく、`glTexSubImage2D` 1 回ごとの固定の負荷だと分かった。
- ラスタライズは RG8 への詰め替えの分だけ増えた (ワーカースレッドなので描画には影響しない)。
  1 画素ずつ `ByteBuffer.get/put` すると 1 件 40ms 以上かかったので、配列で詰める。
- 1 フレームが長い回は、ほとんどが CPU の空き待ち (runnable)。描画スレッドの優先度は既定のまま (未対応)。
- 先読み: Wi-Fi ではチャンネルを開いて 10 秒で約 90 個・40 秒で約 140 個がキャッシュに入り、累計 20MB で止まる。
  従量制にした Wi-Fi では先読みせず、40 秒で 9 個 (表示したコメントの分だけ)。
- instrumented test (`:danmaku:connectedDebugAndroidTest`) は XIG05 で 2 件とも成功 (合成は DEVICE)。

### ページサイズの検証と、文字タイルの転送を 1 回にまとめた結果 (2026-12-21、XIG05)

ページサイズ 2048 / 1024 / 512 を同じ配信で 2 回ずつ計測した (60 秒ずつ、平均 / p95 ms)。

| ページ | `upload` | `drain` p95 | 余白消去 (4 回) | 本体の転送 | 本体の転送 ns/px |
| --- | --- | --- | --- | --- | --- |
| 2048 | 1.90 / 1.28 | 5.46 / 4.43 | 1.18 / 0.75 | 0.66 / 0.41 | 7.0 / 5.2 |
| 1024 | 2.03 / 2.34 | 6.35 / 7.53 | 0.94 / 1.06 | 0.56 / 0.51 | 7.3 / 6.2 |
| 512 | 3.43 / 5.93 | 8.84 / 16.58 | 0.78 / 1.02 | 0.35 / 0.42 | 7.0 / 7.9 |

(各欄は 1 回目 / 2 回目。余白消去・本体の転送は 1 タイルあたりの平均。)

- 本体の転送は 1 画素あたりの時間がページサイズによらず一定なので、ページ全体の複製は起きていない。
- 細い余白を 4 回書くだけの余白消去が、本体の転送より重い。`glTexSubImage2D` は 1 回ごとに 0.2〜0.3ms ほど
  かかる。ページを小さくするとタイルと呼び出しが増えて悪くなるので、2048 のままにする。
- そこで文字の被覆率に余白を最初から含め、1 タイル 1 回の転送にした。同じ配信で master と交互に 2 回ずつ計測:

| 区間 | 変更前 平均 / p95 (ms) | 変更後 平均 / p95 (ms) |
| --- | --- | --- |
| `Danmaku#textTile` | 1.94 / 3.46、2.21 / 4.65 | 1.15 / 2.19、0.87 / 2.15 |
| `Danmaku#upload` | 2.44 / 6.23、2.78 / 7.46 | 1.79 / 4.01、1.12 / 2.89 |
| `Danmaku#drain` | 2.97 / 7.10、3.26 / 8.12 | 2.30 / 4.79、1.68 / 3.73 |
| `Danmaku#frame` | 2.39 / 4.74、2.29 / 4.42 | 2.48 / 4.85、2.44 / 4.84 |

- 文字タイルの転送はほぼ半分、まとめ処理の p95 は 3.7〜4.8ms になった。1 フレームの描画時間は変わらない。
- PBO による非同期転送は、待ちではなく呼び出し回数が原因だったので行わない。
