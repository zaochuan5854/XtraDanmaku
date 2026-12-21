package io.github.zaochuan5854.danmaku.render

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * チャンネルのエモート画像を先読みしてディスクキャッシュに入れる (デコードはしない)。
 * Android に依存しないので JVM の単体テストができる。
 *
 * - 従量制でない回線のときだけ動く ([isNetworkUnmetered])。開始時と各ダウンロードの前に確認し、
 *   従量制になったら静かに止まる。
 * - 同時ダウンロードは最大 [maxConcurrent] 本。ディスクキャッシュにあるものは飛ばす。
 * - [prefetch] を呼ぶたびに前回の先読みを止めて置き換える。空のリストなら止めるだけ。
 * - 通信は [EmoteFetcher] に任せ、同じエモートの取得が進行中ならそれを共有する。
 * - 任意のスレッドから呼んでよい。
 */
internal class EmotePrefetcher(
    private val fetcher: EmoteFetcher,
    private val scope: CoroutineScope,
    private val isNetworkUnmetered: () -> Boolean,
    private val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
) {
    private val lock = Any()
    private var job: Job? = null

    /** 前回の先読みを止め、[targets] の取得を始める。空なら止めるだけ。 */
    fun prefetch(targets: List<EmoteTarget>) {
        synchronized(lock) {
            job?.cancel()
            job = null
            if (targets.isEmpty() || !isNetworkUnmetered()) return
            job = scope.launch {
                runPrefetch(targets)
            }
        }
    }

    /** 進行中の先読みを止める。 */
    fun cancel() {
        synchronized(lock) {
            job?.cancel()
            job = null
        }
    }

    /** テスト用。いまの先読みが終わる (止まる) まで待つ。 */
    internal suspend fun awaitCurrent() {
        val current = synchronized(lock) { job }
        current?.join()
    }

    private suspend fun runPrefetch(targets: List<EmoteTarget>) {
        val next = AtomicInteger(0)
        val workers = minOf(maxConcurrent, targets.size).coerceAtLeast(1)
        coroutineScope {
            repeat(workers) {
                launch {
                    while (true) {
                        // 各ダウンロードの前に確認し、従量制になったら静かに止まる。
                        if (!isNetworkUnmetered()) return@launch
                        val index = next.getAndIncrement()
                        if (index >= targets.size) return@launch
                        val target = targets[index]
                        if (fetcher.hasCachedFile(target.emoteKey, target.scale)) continue
                        try {
                            fetcher.fetchAsync(
                                key = target.emoteKey,
                                scale = target.scale,
                                url = target.url,
                                lowPriority = true,
                            ).await()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 1 件失敗しても続ける。次に呼ばれたときに再度取得する。
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT = 4
    }
}
