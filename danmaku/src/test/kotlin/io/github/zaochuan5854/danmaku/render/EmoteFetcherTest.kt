package io.github.zaochuan5854.danmaku.render

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EmoteFetcherTest {

    private lateinit var server: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cacheDir = Files.createTempDirectory("emote-fetcher-test").toFile()
        okHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val localUrl = server.url(request.url.encodedPath)
                chain.proceed(request.newBuilder().url(localUrl).build())
            }
            .build()
    }

    @After
    fun tearDown() {
        okHttpClient.dispatcher.executorService.shutdown()
        okHttpClient.connectionPool.evictAll()
        server.close()
        cacheDir.deleteRecursively()
    }

    private fun twitchUrl(id: String, scale: String): String =
        "https://static-cdn.jtvnw.net/emoticons/v2/$id/default/dark/$scale"

    @Test
    fun `concurrent requests for the same emote share one http request`() = runTest {
        val body = "emote-bytes".toByteArray()
        server.enqueue(MockResponse.Builder().body("emote-bytes").build())
        val fetcher = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val url = twitchUrl("25", "2.0")
            val first = fetcher.fetchAsync("twitch:25", EmoteScale.X2, url)
            val second = fetcher.fetchAsync("twitch:25", EmoteScale.X2, url)
            assertSame(first, second)

            advanceUntilIdle()

            assertArrayEquals(body, first.await())
            assertArrayEquals(body, second.await())
            assertEquals(1, server.requestCount)
            val request = server.takeRequest()
            assertEquals("/emoticons/v2/25/default/dark/2.0", request.url.encodedPath)
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun `separate scales use separate urls and cache entries`() = runTest {
        server.enqueue(MockResponse.Builder().body("small").build())
        server.enqueue(MockResponse.Builder().body("large").build())
        val fetcher = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val small = fetcher.fetchAsync("twitch:25", EmoteScale.X1, twitchUrl("25", "1.0"))
            val large = fetcher.fetchAsync("twitch:25", EmoteScale.X4, twitchUrl("25", "3.0"))
            advanceUntilIdle()

            assertEquals("small", String(small.await()!!))
            assertEquals("large", String(large.await()!!))
            assertEquals(2, server.requestCount)
            assertEquals("/emoticons/v2/25/default/dark/1.0", server.takeRequest().url.encodedPath)
            assertEquals("/emoticons/v2/25/default/dark/3.0", server.takeRequest().url.encodedPath)
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun `different emote keys with the same url use separate cache entries`() = runTest {
        server.enqueue(MockResponse.Builder().body("alpha").build())
        server.enqueue(MockResponse.Builder().body("beta").build())
        val fetcher = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val sharedUrl = "https://cdn.example/shared/1x.png"
            val first = fetcher.fetchAsync("twitch:1", EmoteScale.X1, sharedUrl)
            val second = fetcher.fetchAsync("7tv:1", EmoteScale.X1, sharedUrl)
            advanceUntilIdle()
            assertEquals("alpha", String(first.await()!!))
            assertEquals("beta", String(second.await()!!))
            assertEquals(2, server.requestCount)

            // ディスクキャッシュから同じキーの結果が返り、余計な通信をしない。
            val cached = fetcher.fetchAsync("twitch:1", EmoteScale.X1, sharedUrl)
            advanceUntilIdle()
            assertEquals("alpha", String(cached.await()!!))
            assertEquals(2, server.requestCount)
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun `suspend fetch returns the body`() = runTest {
        server.enqueue(MockResponse.Builder().body("hello").build())
        val fetcher = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val result = async {
                fetcher.fetch("twitch:25", EmoteScale.X1, twitchUrl("25", "1.0"))
            }
            advanceUntilIdle()
            assertArrayEquals("hello".toByteArray(), result.await())
            assertEquals(1, server.requestCount)
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun `http error returns null`() = runTest {
        server.enqueue(MockResponse.Builder().code(404).body("not found").build())
        val fetcher = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val deferred = fetcher.fetchAsync("twitch:25", EmoteScale.X1, twitchUrl("25", "1.0"))
            advanceUntilIdle()
            assertNull(deferred.await())
            assertEquals(1, server.requestCount)
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun `http error is not cached and a retry succeeds`() = runTest {
        server.enqueue(MockResponse.Builder().code(500).build())
        server.enqueue(MockResponse.Builder().body("recovered").build())
        val fetcher = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val url = twitchUrl("25", "1.0")
            val failed = fetcher.fetchAsync("twitch:25", EmoteScale.X1, url)
            advanceUntilIdle()
            assertNull(failed.await())

            val retried = fetcher.fetchAsync("twitch:25", EmoteScale.X1, url)
            advanceUntilIdle()
            assertArrayEquals("recovered".toByteArray(), retried.await())
            assertEquals(2, server.requestCount)
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun `blank url returns null without a request`() = runTest {
        val fetcher = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val deferred = fetcher.fetchAsync("twitch:25", EmoteScale.X1, "  ")
            advanceUntilIdle()
            assertNull(deferred.await())
            assertEquals(0, server.requestCount)
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun `disk cache hit updates lastModified`() = runTest {
        server.enqueue(MockResponse.Builder().body("cached").build())
        val fetcher = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val url = twitchUrl("25", "1.0")
            val first = fetcher.fetchAsync("twitch:25", EmoteScale.X1, url)
            advanceUntilIdle()
            assertArrayEquals("cached".toByteArray(), first.await())
            val file = File(cacheDir, EmoteUrls.diskCacheFileName("twitch:25", EmoteScale.X1))
            assertTrue(file.isFile)
            val old = 1_000_000L
            assertTrue(file.setLastModified(old))

            val second = fetcher.fetchAsync("twitch:25", EmoteScale.X1, url)
            advanceUntilIdle()
            assertArrayEquals("cached".toByteArray(), second.await())
            assertEquals(1, server.requestCount)
            assertTrue(file.lastModified() > old)
            assertTrue(fetcher.hasCachedFile("twitch:25", EmoteScale.X1))
            assertFalse(fetcher.hasCachedFile("twitch:25", EmoteScale.X2))
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun `trimDiskCache deletes oldest files until under the cap`() {
        val fetcher = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(),
        )
        try {
            cacheDir.mkdirs()
            val oldest = File(cacheDir, "oldest.img").apply {
                writeBytes(ByteArray(400))
                setLastModified(1_000L)
            }
            val middle = File(cacheDir, "middle.img").apply {
                writeBytes(ByteArray(400))
                setLastModified(2_000L)
            }
            val newest = File(cacheDir, "newest.img").apply {
                writeBytes(ByteArray(400))
                setLastModified(3_000L)
            }
            assertEquals(1200L, oldest.length() + middle.length() + newest.length())

            val freed = fetcher.trimDiskCache(1_000L)
            assertEquals(400L, freed)
            assertFalse(oldest.exists())
            assertTrue(middle.exists())
            assertTrue(newest.exists())
            assertEquals(800L, cacheDir.listFiles()!!.sumOf { it.length() })

            // 上限より大きい 1 ファイルは削除される。
            assertEquals(800L, fetcher.trimDiskCache(100L))
            assertEquals(0L, cacheDir.listFiles()!!.sumOf { it.length() })
            assertEquals(0L, fetcher.trimDiskCache(100L))
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun `second fetcher reads from disk cache without network`() = runTest {
        server.enqueue(MockResponse.Builder().body("disk-cached").build())
        val first = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        val second = EmoteFetcher(
            httpClient = okHttpClient,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        try {
            val url = twitchUrl("25", "2.0")
            val firstDeferred = first.fetchAsync("twitch:25", EmoteScale.X2, url)
            advanceUntilIdle()
            assertArrayEquals("disk-cached".toByteArray(), firstDeferred.await())
            assertEquals(1, server.requestCount)

            val secondDeferred = second.fetchAsync("twitch:25", EmoteScale.X2, url)
            advanceUntilIdle()
            assertArrayEquals("disk-cached".toByteArray(), secondDeferred.await())
            assertEquals(1, server.requestCount)
        } finally {
            first.close()
            second.close()
        }
    }
}
