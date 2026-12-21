package io.github.zaochuan5854.danmaku.render

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
 * - このインスタンス (= 1 つの DanmakuSession) で先読みに落とすのは合計 [maxBytes] まで
 *   (ディスクキャッシュの上限 50MB より十分小さく)。7TV のチャンネルエモートは 1000 個近くあり、4x は
 *   1 個 100KB を超えることも多い。全部落とすとキャッシュの上限を超えて次のセッションの整理で消され、
 *   毎回落とし直すことになるため。エモート一覧は段階的に届き、そのたびに [prefetch] が呼び直されるので、
 *   上限は呼び出しごとではなく累計で数える。リストの先頭 (チャンネルのエモート) から優先する。
 * - [prefetch] を呼ぶたびに前回の先読みを止めて置き換える。空のリストなら止めるだけ。
 * - 通信は [EmoteFetcher] に任せ、同じエモートの取得が進行中ならそれを共有する。
 * - 任意のスレッドから呼んでよい。
 */
internal class EmotePrefetcher(
    private val fetcher: EmoteFetcher,
    private val scope: CoroutineScope,
    private val isNetworkUnmetered: () -> Boolean,
    private val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val lock = Any()
    private var job: Job? = null

    /** これまでに先読みで落とした合計バイト数 (呼び直しても戻さない)。 */
    private val downloadedBytes = AtomicLong(0L)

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
                        if (downloadedBytes.get() >= maxBytes) return@launch
                        val index = next.getAndIncrement()
                        if (index >= targets.size) return@launch
                        val target = targets[index]
                        if (fetcher.hasCachedFile(target.emoteKey, target.scale)) continue
                        try {
                            val bytes = fetcher.fetchAsync(
                                key = target.emoteKey,
                                scale = target.scale,
                                url = target.url,
                                lowPriority = true,
                            ).await()
                            if (bytes != null) downloadedBytes.addAndGet(bytes.size.toLong())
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

        /** 1 回の先読みで落とす合計の上限 (20MB)。 */
        const val DEFAULT_MAX_BYTES: Long = 20L * 1024L * 1024L
    }
}
