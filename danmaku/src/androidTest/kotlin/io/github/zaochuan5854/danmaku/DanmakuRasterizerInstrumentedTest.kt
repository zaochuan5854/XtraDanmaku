package io.github.zaochuan5854.danmaku

import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import io.github.zaochuan5854.danmaku.render.CommentStyle
import io.github.zaochuan5854.danmaku.render.DefaultCommentRasterizer
import io.github.zaochuan5854.danmaku.render.TextCoverage
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 端末上で [DefaultCommentRasterizer] のエモート取得・デコードとフォールバックを確認する。 */
class DanmakuRasterizerInstrumentedTest {

    @Test
    fun animatedGifIsRasterizedAsFirstFrameAndBrokenImageFallsBackToName() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val server = MockWebServer()
        server.start()
        val client = OkHttpClient()
        val rasterizer = DefaultCommentRasterizer(context, client)
        val unique = System.nanoTime()
        try {
            val gifBytes = Base64.decode(ANIMATED_GIF_BASE64, Base64.DEFAULT)
            server.enqueue(MockResponse.Builder().body(Buffer().write(gifBytes)).build())
            server.enqueue(MockResponse.Builder().body("not an image").build())

            val style = CommentStyle(
                textSizePx = 32f,
                textColorArgb = 0xFFFFFFFF.toInt(),
                outlineColorArgb = 0xFF000000.toInt(),
                showEmotes = true,
            )

            // 1. アニメーション GIF は最初のコマ (8x8) を静止画として使う。
            val gifEmote = DanmakuEmote(
                start = 6,
                endInclusive = 10,
                key = "test:gif-$unique",
                url1x = server.url("/anim.gif").toString(),
                url2x = null,
                url4x = null,
            )
            val gifMessage =
                DanmakuMessage(id = "gif", text = "hello Kappa", emotes = listOf(gifEmote))
            val gifComment = rasterizer.rasterize(
                gifMessage,
                style,
                rasterizer.loadEmotes(gifMessage, style),
            )
            assertNotNull("GIF emote comment should rasterize", gifComment)
            gifComment!!
            assertEquals(1, gifComment.emotes.size)
            val placement = gifComment.emotes[0]
            assertEquals("test:gif-${unique}_1x", placement.key)
            assertEquals(8, placement.image.width)
            assertEquals(8, placement.image.height)
            assertTrue(placement.width > 0f)
            assertTrue(placement.height > 0f)
            assertNotNull(gifComment.textCoverage)
            val gifCoverage = gifComment.textCoverage!!
            assertEquals(gifComment.width, gifCoverage.width)
            assertEquals(gifComment.height, gifCoverage.height)
            assertEquals(TextCoverage.BORDER_PX, gifCoverage.border)
            assertEquals(
                gifCoverage.strideWidth * gifCoverage.paddedHeight * 2,
                gifCoverage.buffer.limit(),
            )
            assertTrue(gifCoverage.buffer.isDirect)
            val stride = gifCoverage.strideWidth
            val border = gifCoverage.border
            for (y in 0 until gifCoverage.paddedHeight) {
                for (x in 0 until stride) {
                    val inContent = x >= border && x < stride - border &&
                        y >= border && y < gifCoverage.paddedHeight - border
                    if (inContent) continue
                    val offset = (y * stride + x) * 2
                    assertEquals("border pixel ($x, $y) R", 0, gifCoverage.buffer.get(offset).toInt())
                    assertEquals(
                        "border pixel ($x, $y) G",
                        0,
                        gifCoverage.buffer.get(offset + 1).toInt(),
                    )
                }
            }
            var fillPixels = 0
            var outlinePixels = 0
            for (i in 0 until gifCoverage.buffer.limit() step 2) {
                if ((gifCoverage.buffer.get(i).toInt() and 0xFF) > 0) fillPixels++
                if ((gifCoverage.buffer.get(i + 1).toInt() and 0xFF) > 0) outlinePixels++
            }
            assertTrue("text fill coverage should be drawn", fillPixels > 0)
            assertTrue("text outline coverage should be drawn", outlinePixels > 0)
            gifCoverage.release()

            // 2. デコードできない画像はエモート名を文字で描く (エモート配置なし)。
            val brokenEmote = DanmakuEmote(
                start = 6,
                endInclusive = 10,
                key = "test:broken-$unique",
                url1x = server.url("/broken").toString(),
                url2x = null,
                url4x = null,
            )
            val brokenMessage =
                DanmakuMessage(id = "broken", text = "hello Kappa", emotes = listOf(brokenEmote))
            val brokenComment = rasterizer.rasterize(
                brokenMessage,
                style,
                rasterizer.loadEmotes(brokenMessage, style),
            )
            assertNotNull("Fallback text comment should rasterize", brokenComment)
            brokenComment!!
            assertTrue("Broken emote should fall back to text", brokenComment.emotes.isEmpty())
            assertNotNull("Fallback comment should have text coverage", brokenComment.textCoverage)
            brokenComment.textCoverage?.release()

            assertEquals(2, server.requestCount)
        } finally {
            rasterizer.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            server.close()
        }
    }

    private companion object {
        // 8x8 の 2 コマアニメーション GIF (赤→緑)。
        const val ANIMATED_GIF_BASE64 =
            "R0lGODlhCAAIAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAACAAIAAAIDwABCBxIsKDBgwgTKkwYEAAh+QQBCgABACwAAAAACAAIAIEA/wAAAAAAAAAAAAAIDwABCBxIsKDBgwgTKkwYEAA7"
    }
}
