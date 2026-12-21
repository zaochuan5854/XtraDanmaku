package io.github.zaochuan5854.danmaku.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

/**
 * エモート画像のメモリキャッシュ ([LruCache]、バイト数で上限) とディスクキャッシュ [diskCacheDir] を持つ。
 *
 * 取得が [timeoutMillis] に間に合わなければ null を返すが、通信は裏で続けてキャッシュに入れる。
 */
internal class EmoteImageStore(
    diskCacheDir: File,
    httpClient: OkHttpClient,
) {
    private val fetcher = EmoteFetcher(httpClient, diskCacheDir)
    private val memoryCache = object : LruCache<String, Bitmap>(MEMORY_CACHE_MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingDecodes = ConcurrentHashMap<String, Job>()

    /**
     * [target] のエモート画像を返す。メモリになければディスクまたは通信から取得する。
     * [timeoutMillis] 以内に取得できなければ null を返し、取得はバックグラウンドで続ける。
     * アニメーション画像 (GIF / animated WebP) はデコードできる最初のコマを静止画として返す。
     */
    suspend fun getBitmap(target: EmoteTarget, timeoutMillis: Long): Bitmap? {
        val key = target.cacheKey
        memoryCache.get(key)?.let { return it }

        val bytesDeferred = fetcher.fetchAsync(target.emoteKey, target.scale, target.url)
        val bytes = withTimeoutOrNull(timeoutMillis) { bytesDeferred.await() }
        if (bytes != null) {
            return decodeAndCache(key, bytes)
        }
        if (!bytesDeferred.isCompleted) {
            scheduleBackgroundDecode(key, bytesDeferred)
        }
        return null
    }

    /** メモリキャッシュにあるときだけ返す (ディスクも通信も見ない)。任意のスレッドから呼んでよい。 */
    fun peekBitmap(target: EmoteTarget): Bitmap? = memoryCache.get(target.cacheKey)

    /** [target] がディスクキャッシュにあるか。任意のスレッドから呼んでよい。 */
    fun hasOnDisk(target: EmoteTarget): Boolean = fetcher.hasCachedFile(target.emoteKey, target.scale)

    /**
     * メモリかディスクにある画像だけを返す (通信しない)。ディスクから読んだ場合はメモリに載せる。
     * ディスクヒット時は最終更新時刻を更新する。
     */
    suspend fun getCachedBitmap(target: EmoteTarget): Bitmap? {
        val key = target.cacheKey
        memoryCache.get(key)?.let { return it }
        val bytes = withContext(Dispatchers.IO) {
            fetcher.readCached(target.emoteKey, target.scale)
        } ?: return null
        return decodeAndCache(key, bytes)
    }

    internal fun trimDiskCache(maxBytes: Long = EmoteFetcher.DISK_CACHE_MAX_BYTES): Long =
        fetcher.trimDiskCache(maxBytes)

    internal fun createPrefetcher(
        scope: CoroutineScope,
        isNetworkUnmetered: () -> Boolean,
    ): EmotePrefetcher = EmotePrefetcher(fetcher, scope, isNetworkUnmetered)

    fun close() {
        fetcher.close()
        decodeScope.cancel()
        pendingDecodes.clear()
        memoryCache.evictAll()
    }

    private fun decodeAndCache(key: String, bytes: ByteArray): Bitmap? {
        // GL の GLUtils でアップロードできるよう、通常の (HARDWARE ではない) ARGB_8888 でデコードする。
        // BitmapFactory は GIF / animated WebP も最初のコマを静止画としてデコードする。
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        memoryCache.put(key, bitmap)
        return bitmap
    }

    private fun scheduleBackgroundDecode(key: String, bytesDeferred: Deferred<ByteArray?>) {
        val job = pendingDecodes.computeIfAbsent(key) {
            decodeScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val bytes = bytesDeferred.await()
                    if (bytes != null) {
                        decodeAndCache(key, bytes)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // 取得に失敗したら何もしない。
                } finally {
                    val currentJob = coroutineContext[Job]
                    if (currentJob != null) {
                        pendingDecodes.remove(key, currentJob)
                    }
                }
            }
        }
        job.start()
    }

    private companion object {
        const val MEMORY_CACHE_MAX_BYTES = 8 * 1024 * 1024
    }
}
