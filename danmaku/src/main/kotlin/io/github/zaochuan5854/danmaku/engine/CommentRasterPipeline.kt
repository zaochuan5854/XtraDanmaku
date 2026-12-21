package io.github.zaochuan5854.danmaku.engine

import io.github.zaochuan5854.danmaku.DanmakuMessage
import io.github.zaochuan5854.danmaku.render.CommentRasterizer
import io.github.zaochuan5854.danmaku.render.CommentStyle
import io.github.zaochuan5854.danmaku.render.EmoteImages
import io.github.zaochuan5854.danmaku.render.RasterizedComment
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * コメント 1 件のラスタライズをスケジュールする。
 *
 * - エモート画像がすべてメモリにある (またはエモートを使わない) コメントは、ワーカーでその場で rasterize する。
 * - 無い場合は別のコルーチン (IO) で [CommentRasterizer.loadEmotes] を待ち、終わったらワーカーに戻して
 *   rasterize する。後続のコメントは待たない (順番は待ち時間の分だけ入れ替わってよい)。
 * - 待っているコメントが [maxWaiting] を超えたら待たずに、メモリにある画像だけで rasterize する
 *   (無いエモートは名前が文字で描かれる)。
 * - 待った後・rasterize の前後で [isValid] / [canRasterize] を確かめ、無効なら捨てる。
 * - rasterize は [rasterizeLock] で排他し、[workerDispatcher] の上でだけ呼ぶ。
 */
internal class CommentRasterPipeline(
    private val rasterizer: CommentRasterizer,
    private val rasterizeLock: Mutex,
    private val workerDispatcher: CoroutineDispatcher,
    private val ioDispatcher: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val isValid: (generation: Long) -> Boolean,
    private val canRasterize: (generation: Long) -> Boolean,
    private val rasterizeAction: suspend (DanmakuMessage, CommentStyle, EmoteImages) -> RasterizedComment?,
    private val onReady: (generation: Long, comment: RasterizedComment) -> Boolean,
    private val onRecycle: (RasterizedComment) -> Unit,
    private val onError: (Throwable) -> Unit,
    private val maxWaiting: Int = DEFAULT_MAX_WAITING,
) {
    private val waiting = AtomicInteger(0)

    /**
     * [message] を処理する。ワーカーから呼ぶ。
     * エモートの取得を待つ間も呼び出し側には戻るので、後続のコメントをブロックしない。
     */
    suspend fun process(message: DanmakuMessage, style: CommentStyle, generation: Long) {
        if (!isValid(generation)) return
        val cached = rasterizer.peekEmotes(message, style)
        if (cached != null) {
            rasterizeAndDeliver(message, style, cached, generation)
            return
        }
        val count = waiting.incrementAndGet()
        if (count > maxWaiting) {
            waiting.decrementAndGet()
            // 待ちすぎているときは待たず、メモリにある画像だけで描く。
            rasterizeAndDeliver(
                message = message,
                style = style,
                emotes = rasterizer.peekAvailableEmotes(message, style),
                generation = generation,
            )
            return
        }
        val launched = scope.launch(ioDispatcher) {
            try {
                val emotes = rasterizer.loadEmotes(message, style)
                if (!isValid(generation)) return@launch
                withContext(workerDispatcher) {
                    if (!isValid(generation) || !canRasterize(generation)) return@withContext
                    rasterizeAndDeliver(message, style, emotes, generation)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
            }
        }
        // コルーチンが始まる前にキャンセルされた場合も含めて、必ず待ち数を戻す。
        launched.invokeOnCompletion { waiting.decrementAndGet() }
    }

    private suspend fun rasterizeAndDeliver(
        message: DanmakuMessage,
        style: CommentStyle,
        emotes: EmoteImages,
        generation: Long,
    ) {
        if (!isValid(generation) || !canRasterize(generation)) return
        val comment = try {
            rasterizeLock.withLock { rasterizeAction(message, style, emotes) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
            return
        } ?: return
        if (!isValid(generation) || !currentCoroutineContext().isActive) {
            onRecycle(comment)
            return
        }
        if (!onReady(generation, comment)) {
            onRecycle(comment)
        }
    }

    companion object {
        /** 同時にエモートの取得を待つコメントの上限。超えた分は待たずに描く。 */
        const val DEFAULT_MAX_WAITING = 16
    }
}
