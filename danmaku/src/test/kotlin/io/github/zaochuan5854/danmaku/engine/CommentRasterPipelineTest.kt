package io.github.zaochuan5854.danmaku.engine

import io.github.zaochuan5854.danmaku.DanmakuMessage
import io.github.zaochuan5854.danmaku.render.CommentRasterizer
import io.github.zaochuan5854.danmaku.render.CommentStyle
import io.github.zaochuan5854.danmaku.render.EmoteImages
import io.github.zaochuan5854.danmaku.render.RasterizedComment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommentRasterPipelineTest {

    private class FakeRasterizer(
        private val slowIds: Set<String>,
        private val gate: CompletableDeferred<Unit>,
    ) : CommentRasterizer {
        val loaded = mutableListOf<String>()
        var availableCalls = 0

        override suspend fun loadEmotes(message: DanmakuMessage, style: CommentStyle): EmoteImages {
            loaded.add(message.id)
            gate.await()
            return EmoteImages.EMPTY
        }

        override fun peekEmotes(message: DanmakuMessage, style: CommentStyle): EmoteImages? =
            if (message.id in slowIds) null else EmoteImages.EMPTY

        override fun peekAvailableEmotes(message: DanmakuMessage, style: CommentStyle): EmoteImages {
            availableCalls++
            return EmoteImages.EMPTY
        }

        override fun rasterize(
            message: DanmakuMessage,
            style: CommentStyle,
            emotes: EmoteImages,
        ): RasterizedComment? = RasterizedComment(1, 1, null, emptyList())
    }

    private val style = CommentStyle(
        textSizePx = 32f,
        textColorArgb = 0xFFFFFFFF.toInt(),
        outlineColorArgb = 0xFF000000.toInt(),
        showEmotes = true,
    )

    @Test
    fun `slow emote does not delay following comment`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val rasterizer = FakeRasterizer(setOf("slow"), gate)
        val ready = mutableListOf<Long>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = CommentRasterPipeline(
            rasterizer = rasterizer,
            rasterizeLock = Mutex(),
            workerDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            scope = this,
            isValid = { true },
            canRasterize = { true },
            rasterizeAction = { _, _, _ -> RasterizedComment(1, 1, null, emptyList()) },
            onReady = { generation, _ ->
                ready.add(generation)
                true
            },
            onRecycle = {},
            onError = { throw AssertionError(it) },
        )

        val source = launch(dispatcher) {
            pipeline.process(DanmakuMessage("slow", "slow text", emptyList()), style, 1L)
            pipeline.process(DanmakuMessage("fast", "fast text", emptyList()), style, 2L)
        }
        advanceUntilIdle()

        // 先のコメントはエモート取得を待っているが、後のコメントはもう描き終わっている。
        assertEquals(listOf("slow"), rasterizer.loaded)
        assertEquals(listOf(2L), ready)
        assertTrue(source.isCompleted)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(2L, 1L), ready)
    }

    @Test
    fun `over the waiting limit rasterizes immediately with memory only`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val rasterizer = FakeRasterizer(setOf("slow1", "slow2"), gate)
        val ready = mutableListOf<Long>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = CommentRasterPipeline(
            rasterizer = rasterizer,
            rasterizeLock = Mutex(),
            workerDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            scope = this,
            isValid = { true },
            canRasterize = { true },
            rasterizeAction = { _, _, _ -> RasterizedComment(1, 1, null, emptyList()) },
            onReady = { generation, _ ->
                ready.add(generation)
                true
            },
            onRecycle = {},
            onError = { throw AssertionError(it) },
            maxWaiting = 1,
        )

        launch(dispatcher) {
            pipeline.process(DanmakuMessage("slow1", "a", emptyList()), style, 1L)
            pipeline.process(DanmakuMessage("slow2", "b", emptyList()), style, 2L)
        }
        advanceUntilIdle()

        assertEquals(1, rasterizer.availableCalls)
        assertEquals(listOf(2L), ready)
        assertEquals(listOf("slow1"), rasterizer.loaded)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(2L, 1L), ready)
    }
}
