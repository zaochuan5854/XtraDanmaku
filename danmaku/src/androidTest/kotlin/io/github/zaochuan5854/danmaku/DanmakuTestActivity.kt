package io.github.zaochuan5854.danmaku

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.OkHttpClient

/**
 * 計装テスト用の Activity。レイアウトに置いた SurfaceView 1 枚に [DanmakuSession] で
 * 擬似コメント (エモート・長文・絵文字を含む) を流す。
 */
class DanmakuTestActivity : Activity() {
    lateinit var session: DanmakuSession
        private set
    lateinit var surfaceView: SurfaceView
        private set

    @Volatile var surfaceReady: Boolean = false
        private set
    @Volatile var surfaceWidth: Int = 0
        private set
    @Volatile var surfaceHeight: Int = 0
        private set
    @Volatile var resumedFlag: Boolean = false
        private set

    private lateinit var root: FrameLayout
    private var httpClient: OkHttpClient? = null
    private val sequence = AtomicInteger(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surfaceView = SurfaceView(this)

        // 契約: SurfaceView がウィンドウに attach される前に DanmakuSession を作る。
        val client = OkHttpClient()
        httpClient = client
        session = DanmakuSession(surfaceView, client)

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceWidth = width
                surfaceHeight = height
                surfaceReady = true
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
            }
        })

        root.addView(
            surfaceView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(root)
        session.updateSettings(defaultSettings())
    }

    override fun onResume() {
        super.onResume()
        resumedFlag = true
    }

    override fun onPause() {
        resumedFlag = false
        super.onPause()
    }

    override fun onDestroy() {
        session.release()
        val client = httpClient
        httpClient = null
        if (client != null) {
            // 接続のクローズはネットワーク処理なのでメインスレッドで行わない。
            Thread {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }. apply {
                isDaemon = true
                start()
            }
        }
        super.onDestroy()
    }

    fun defaultSettings(): DanmakuSettings = DanmakuSettings(
        durationSec = 5f,
        textSizeSp = 32f,
        displayAreaPercent = 100,
        textColor = 0xFFFFFF,
        outlineColor = 0x000000,
        opacityPercent = 100,
        preset = DanmakuPowerPreset.BALANCE,
    )

    fun startPseudoComments(ratePerSec: Double = 5.0) {
        session.start(pseudoMessages(ratePerSec))
    }

    fun stopComments() {
        session.stop()
    }

    fun clearComments() {
        session.clear()
    }

    fun spanSurfaceView(width: Int, height: Int) {
        val params = surfaceView.layoutParams
        params.width = width
        params.height = height
        surfaceView.layoutParams = params
        root.requestLayout()
    }

    fun matchSurfaceViewToParent() {
        val params = surfaceView.layoutParams
        params.width = ViewGroup.LayoutParams.MATCH_PARENT
        params.height = ViewGroup.LayoutParams.MATCH_PARENT
        surfaceView.layoutParams = params
        root.requestLayout()
    }

    fun resizeSurfaceViewToFraction(fraction: Float) {
        val width = (root.width * fraction).toInt().coerceAtLeast(1)
        val height = (root.height * fraction).toInt().coerceAtLeast(1)
        spanSurfaceView(width, height)
        Log.i(TAG, "resizeSurfaceViewToFraction($fraction) -> ${width}x$height")
    }

    private fun pseudoMessages(ratePerSec: Double): Flow<DanmakuMessage> = flow {
        val intervalMs = (1_000.0 / ratePerSec).toLong().coerceAtLeast(1L)
        var localIndex = 0
        while (true) {
            emit(nextMessage(sequence.getAndIncrement(), localIndex))
            localIndex++
            delay(intervalMs)
        }
    }

    private fun nextMessage(seq: Int, variant: Int): DanmakuMessage {
        return when (variant % 6) {
            0 -> {
                val text = "hello Kappa world #$seq"
                DanmakuMessage(
                    id = "msg-$seq",
                    text = text,
                    emotes = listOf(emoteFor(text, "Kappa", KAPPA)),
                )
            }

            1 -> {
                val text = "これはとても長いコメントです。画面の幅を超えて流れると末尾が省略されます。" +
                    "長文テスト $seq 😀🎉"
                DanmakuMessage(id = "msg-$seq", text = text, emotes = emptyList())
            }

            2 -> {
                val text = "😀 Kappa 🎉 すごい #$seq"
                DanmakuMessage(
                    id = "msg-$seq",
                    text = text,
                    emotes = listOf(emoteFor(text, "Kappa", KAPPA)),
                )
            }

            3 -> {
                val text = "Keepo と Kreygasm と Kappa #$seq"
                DanmakuMessage(
                    id = "msg-$seq",
                    text = text,
                    emotes = listOf(
                        emoteFor(text, "Keepo", KEEPO),
                        emoteFor(text, "Kreygasm", KREYGASM),
                        emoteFor(text, "Kappa", KAPPA),
                    ),
                )
            }

            4 -> {
                val text = "日本語のコメントです 配信おつ！👍 #$seq"
                DanmakuMessage(id = "msg-$seq", text = text, emotes = emptyList())
            }

            else -> {
                val text = "Kappa"
                DanmakuMessage(
                    id = "msg-$seq",
                    text = text,
                    emotes = listOf(emoteFor(text, "Kappa", KAPPA)),
                )
            }
        }
    }

    private fun emoteFor(text: String, name: String, info: EmoteInfo): DanmakuEmote {
        val charIndex = text.indexOf(name)
        require(charIndex >= 0)
        val start = text.codePointCount(0, charIndex)
        val length = name.codePointCount(0, name.length)
        return DanmakuEmote(
            start = start,
            endInclusive = start + length - 1,
            key = info.key,
            url1x = info.url1x,
            url2x = info.url2x,
            url4x = info.url4x,
        )
    }

    private data class EmoteInfo(
        val key: String,
        val url1x: String,
        val url2x: String,
        val url4x: String,
    )

    companion object {
        private const val TAG = "DanmakuTestActivity"

        private fun twitchEmote(id: String) = EmoteInfo(
            key = "twitch:$id",
            url1x = "https://static-cdn.jtvnw.net/emoticons/v2/$id/default/dark/1.0",
            url2x = "https://static-cdn.jtvnw.net/emoticons/v2/$id/default/dark/2.0",
            url4x = "https://static-cdn.jtvnw.net/emoticons/v2/$id/default/dark/3.0",
        )

        private val KAPPA = twitchEmote("25")
        private val KEEPO = twitchEmote("1902")
        private val KREYGASM = twitchEmote("41")
    }
}
