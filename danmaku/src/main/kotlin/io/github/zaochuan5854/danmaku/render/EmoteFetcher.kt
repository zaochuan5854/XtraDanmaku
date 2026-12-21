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
    private val diskLock = Any()
    private val inFlight = HashMap<String, Deferred<ByteArray?>>()

    /**
     * [key] の [scale] 版エモート画像 ([url] から取得) の取得を開始し、
     * 結果 (失敗なら null) を待てる [Deferred] を返す。
     * 同じキー・解像度の取得が進行中なら、同じ [Deferred] を返す。
     * [lowPriority] が true なら、通信するスレッドの優先度を下げる (先読み用)。
     */
    fun fetchAsync(
        key: String,
        scale: EmoteScale,
        url: String,
        lowPriority: Boolean = false,
    ): Deferred<ByteArray?> {
        val cacheKey = EmoteUrls.cacheKey(key, scale)
        synchronized(lock) {
            inFlight[cacheKey]?.let { return it }
        }

        val created = scope.async(start = CoroutineStart.LAZY) {
            if (lowPriority) loadLowPriority(key, scale, url) else load(key, scale, url)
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

    /** [key] の [scale] 版がディスクキャッシュにあるか。任意のスレッドから呼んでよい。 */
    fun hasCachedFile(key: String, scale: EmoteScale): Boolean {
        val file = diskCacheFile(key, scale)
        return try {
            file.isFile && file.length() > 0L
        } catch (_: SecurityException) {
            false
        }
    }

    /** ディスクキャッシュだけから [key] の [scale] 版を読む (通信しない)。ヒットしたら更新時刻を付ける。 */
    internal fun readCached(key: String, scale: EmoteScale): ByteArray? {
        val file = diskCacheFile(key, scale)
        return readFromDisk(file)?.also { touch(file) }
    }

    /**
     * ディスクキャッシュを合計 [maxBytes] 以下になるまで、最終更新時刻が古い順に消す。
     * 削除した合計バイト数を返す。任意のスレッドから呼んでよい。
     */
    fun trimDiskCache(maxBytes: Long = DISK_CACHE_MAX_BYTES): Long {
        if (maxBytes < 0L) return 0L
        return synchronized(diskLock) {
            val files = try {
                diskCacheDir.listFiles()?.filter { it.isFile }
            } catch (_: SecurityException) {
                null
            } ?: return@synchronized 0L
            var total = 0L
            for (file in files) total += file.length()
            if (total <= maxBytes) return@synchronized 0L
            val ordered = files.sortedWith(compareBy<File>({ it.lastModified() }, { it.name }))
            var freed = 0L
            for (file in ordered) {
                if (total <= maxBytes) break
                val size = file.length()
                if (file.delete()) {
                    total -= size
                    freed += size
                }
            }
            freed
        }
    }

    private fun diskCacheFile(key: String, scale: EmoteScale): File =
        File(diskCacheDir, EmoteUrls.diskCacheFileName(key, scale))

    private fun load(key: String, scale: EmoteScale, url: String): ByteArray? {
        val cacheFile = diskCacheFile(key, scale)
        readFromDisk(cacheFile)?.let {
            touch(cacheFile)
            return it
        }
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

    /** 先読み用。取得スレッドの優先度を下げて [load] する (終わったら元に戻す)。 */
    private fun loadLowPriority(key: String, scale: EmoteScale, url: String): ByteArray? {
        val thread = Thread.currentThread()
        val previousPriority = try {
            thread.priority
        } catch (_: SecurityException) {
            return load(key, scale, url)
        }
        val changed = try {
            if (previousPriority > Thread.MIN_PRIORITY) {
                thread.priority = Thread.MIN_PRIORITY
                true
            } else {
                false
            }
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
        try {
            return load(key, scale, url)
        } finally {
            if (changed) {
                try {
                    thread.priority = previousPriority
                } catch (_: SecurityException) {
                    // 戻せなくても続行する。
                } catch (_: IllegalArgumentException) {
                    // 同上。
                }
            }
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

    /** ディスクキャッシュの LRU 用に最終更新時刻を更新する。 */
    private fun touch(file: File) {
        try {
            file.setLastModified(System.currentTimeMillis())
        } catch (_: SecurityException) {
            // 更新できなくても読み出しはできる。
        }
    }

    private fun writeToDisk(file: File, bytes: ByteArray) {
        synchronized(diskLock) {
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

    companion object {
        /** ディスクキャッシュの上限 (50MB)。 */
        const val DISK_CACHE_MAX_BYTES: Long = 50L * 1024L * 1024L
    }
}
