package io.github.zaochuan5854.danmaku.render

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * エモート画像のバイト列を取得する。Android に依存しないので JVM の単体テストができる。
 *
 * - 通信には外から渡された [httpClient] を使う (自分で作らない)。
 * - ディスクキャッシュ [diskCacheDir] を読み書きする。失敗しても通信結果は返す。
 * - 同じエモートキー・解像度の取得は 1 回の通信にまとめる。呼び出し側が待つのをやめても取得は最後まで続ける。
 * - 取得したバイト列のデコード ([android.graphics.Bitmap] 化) はここでは行わない。
 *
 * スレッド安全。各メソッドは任意のスレッドから呼べる。
 */
class EmoteFetcher(
    private val httpClient: OkHttpClient,
    private val diskCacheDir: File,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val lock = Any()
    private val inFlight = HashMap<String, Deferred<ByteArray?>>()

    /**
     * [key] の [scale] 版エモート画像 ([url] から取得) の取得を開始し、
     * 結果 (失敗なら null) を待てる [Deferred] を返す。
     * 同じキー・解像度の取得が進行中なら、同じ [Deferred] を返す。
     */
    fun fetchAsync(key: String, scale: EmoteScale, url: String): Deferred<ByteArray?> {
        val cacheKey = EmoteUrls.cacheKey(key, scale)
        synchronized(lock) {
            inFlight[cacheKey]?.let { return it }
        }

        val created = scope.async(start = CoroutineStart.LAZY) {
            load(key, scale, url)
        }
        val raced = synchronized(lock) {
            val existing = inFlight[cacheKey]
            if (existing != null) {
                existing
            } else {
                inFlight[cacheKey] = created
                null
            }
        }
        if (raced != null) {
            created.cancel()
            return raced
        }
        created.invokeOnCompletion {
            synchronized(lock) {
                if (inFlight[cacheKey] === created) {
                    inFlight.remove(cacheKey)
                }
            }
        }
        created.start()
        return created
    }

    /** [fetchAsync] を待つだけの簡便メソッド。 */
    suspend fun fetch(key: String, scale: EmoteScale, url: String): ByteArray? =
        fetchAsync(key, scale, url).await()

    /** バックグラウンドの取得を止める。以後の取得は完了しない。 */
    fun close() {
        scope.cancel()
    }

    private fun load(key: String, scale: EmoteScale, url: String): ByteArray? {
        val cacheFile = File(diskCacheDir, EmoteUrls.diskCacheFileName(key, scale))
        readFromDisk(cacheFile)?.let { return it }
        if (url.isBlank()) return null

        return try {
            val request = Request.Builder()
                .url(url)
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bytes = response.body.bytes()
                if (bytes.isEmpty()) return null
                writeToDisk(cacheFile, bytes)
                bytes
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun readFromDisk(file: File): ByteArray? {
        return try {
            if (file.isFile && file.length() > 0L) file.readBytes() else null
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun writeToDisk(file: File, bytes: ByteArray) {
        try {
            val dir = file.parentFile ?: return
            if (!dir.isDirectory && !dir.mkdirs()) return
            val temp = File(dir, "${file.name}.tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) {
                file.writeBytes(bytes)
                temp.delete()
            }
        } catch (_: IOException) {
            // ディスクキャッシュは失敗しても続行する。
        } catch (_: SecurityException) {
            // 同上。
        }
    }
}
