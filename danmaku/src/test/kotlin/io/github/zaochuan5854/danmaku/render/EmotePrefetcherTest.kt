package io.github.zaochuan5854.danmaku.render

import io.github.zaochuan5854.danmaku.DanmakuEmote
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EmotePrefetcherTest {

    private lateinit var server: MockWebServer
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cacheDir = Files.createTempDirectory("emote-prefetcher-test").toFile()
    }

    @After
    fun tearDown() {
        server.close()
        cacheDir.deleteRecursively()
    }

    private fun localClient(
        onRequest: (() -> Unit)? = null,
        beforeProceed: (() -> Unit)? = null,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            onRequest?.invoke()
            beforeProceed?.invoke()
            val request = chain.request()
            val localUrl = server.url(request.url.encodedPath)
            chain.proceed(request.newBuilder().url(localUrl).build())
        }
        .build()

    private fun shutdownClient(client: OkHttpClient) {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun emote(key: String, path: String): DanmakuEmote = DanmakuEmote(
        start = 0,
        endInclusive = 0,
        key = key,
        url1x = "https://cdn.example$path",
        url2x = null,
        url4x = null,
    )

    private fun targets(count: Int, prefix: String = "e"): List<EmoteTarget> =
        (0 until count).map { index ->
            EmoteUrls.selectTarget(
                emote("7tv:$prefix$index", "/$prefix/$index"),
                20f,
            )!!
        }

    @Test
    fun `prefetch skips emotes already in the disk cache`() = runTest {
        server.enqueue(MockResponse.Builder().body("new").build())
        val client = localClient()
        val fetcher = EmoteFetcher(
            httpClient = client,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val prefetcher = EmotePrefetcher(fetcher, scope, { true })
        try {
            cacheDir.mkdirs()
            val cachedKey = "7tv:cached"
            val cachedFile = File(cacheDir, EmoteUrls.diskCacheFileName(cachedKey, EmoteScale.X1))
            cachedFile.writeBytes("already-cached".toByteArray())

            val targets = listOf(
                EmoteUrls.selectTarget(emote(cachedKey, "/cached"), 20f)!!,
                EmoteUrls.selectTarget(emote("bttv:new", "/new"), 20f)!!,
            )
            prefetcher.prefetch(targets)
            advanceUntilIdle()

            assertEquals(1, server.requestCount)
            assertEquals("/new", server.takeRequest().url.encodedPath)
            assertTrue(cachedFile.isFile)
            assertEquals("already-cached", String(cachedFile.readBytes()))
            assertTrue(fetcher.hasCachedFile("bttv:new", EmoteScale.X1))
        } finally {
            prefetcher.cancel()
            scope.cancel()
            fetcher.close()
            shutdownClient(client)
        }
    }

    @Test
    fun `prefetch stops after the cumulative byte budget is used`() = runTest {
        repeat(10) { server.enqueue(MockResponse.Builder().body("0123456789").build()) }
        val client = localClient()
        val fetcher = EmoteFetcher(
            httpClient = client,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        // 1 本ずつ・10 バイトの画像を 25 バイトまで → 3 本目で上限を超えたら止まる。
        val prefetcher = EmotePrefetcher(fetcher, scope, { true }, maxConcurrent = 1, maxBytes = 25L)
        try {
            prefetcher.prefetch(targets(10))
            advanceUntilIdle()
            assertEquals(3, server.requestCount)

            // 上限は累計。一覧が更新されて呼び直されても、もう落とさない。
            prefetcher.prefetch(targets(10, prefix = "f"))
            advanceUntilIdle()
            assertEquals(3, server.requestCount)
        } finally {
            prefetcher.cancel()
            scope.cancel()
            fetcher.close()
            shutdownClient(client)
        }
    }

    @Test
    fun `prefetch does nothing on a metered network`() = runTest {
        val client = localClient()
        val fetcher = EmoteFetcher(
            httpClient = client,
            diskCacheDir = cacheDir,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        )
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val prefetcher = EmotePrefetcher(fetcher, scope, { false })
        try {
            prefetcher.prefetch(targets(3))
            advanceUntilIdle()
            assertEquals(0, server.requestCount)
            assertTrue(cacheDir.listFiles().isNullOrEmpty())
        } finally {
            prefetcher.cancel()
            scope.cancel()
            fetcher.close()
            shutdownClient(client)
        }
    }

    @Test
    fun `prefetch never exceeds four concurrent requests`() = runBlocking {
        val total = 12
        repeat(total) { server.enqueue(MockResponse.Builder().body("body-$it").build()) }
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val active = inFlight.incrementAndGet()
                maxInFlight.accumulateAndGet(active) { current, value -> maxOf(current, value) }
                try {
                    Thread.sleep(50)
                    val request = chain.request()
                    val localUrl = server.url(request.url.encodedPath)
                    chain.proceed(request.newBuilder().url(localUrl).build())
                } finally {
                    inFlight.decrementAndGet()
                }
            }
            .build()
        val fetcher = EmoteFetcher(
            httpClient = client,
            diskCacheDir = cacheDir,
            ioDispatcher = Dispatchers.IO,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val prefetcher = EmotePrefetcher(fetcher, scope, { true })
        try {
            prefetcher.prefetch(targets(total))
            prefetcher.awaitCurrent()
            assertEquals(total, server.requestCount)
            assertTrue("maxInFlight=${maxInFlight.get()}", maxInFlight.get() <= 4)
            assertTrue("maxInFlight=${maxInFlight.get()}", maxInFlight.get() >= 2)
        } finally {
            prefetcher.cancel()
            scope.cancel()
            fetcher.close()
            shutdownClient(client)
        }
    }

    @Test
    fun `calling prefetch again cancels the previous run`() = runBlocking {
        val firstRunStarted = CountDownLatch(4)
        val gate = CountDownLatch(1)
        val started = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val count = started.incrementAndGet()
                if (count <= 4) firstRunStarted.countDown()
                gate.await(5, TimeUnit.SECONDS)
                val request = chain.request()
                val localUrl = server.url(request.url.encodedPath)
                chain.proceed(request.newBuilder().url(localUrl).build())
            }
            .build()
        repeat(12) { server.enqueue(MockResponse.Builder().body("body-$it").build()) }
        val fetcher = EmoteFetcher(
            httpClient = client,
            diskCacheDir = cacheDir,
            ioDispatcher = Dispatchers.IO,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val prefetcher = EmotePrefetcher(fetcher, scope, { true })
        try {
            prefetcher.prefetch(targets(10, "first"))
            assertTrue("first run should start 4 requests", firstRunStarted.await(5, TimeUnit.SECONDS))

            prefetcher.prefetch(targets(1, "second"))
            gate.countDown()
            prefetcher.awaitCurrent()
            withTimeout(5_000) {
                while (server.requestCount < 5) delay(10)
            }
            // 前回の残り 6 件が始まっていないこと。
            delay(200)
            assertEquals(5, server.requestCount)
        } finally {
            gate.countDown()
            prefetcher.cancel()
            scope.cancel()
            fetcher.close()
            shutdownClient(client)
        }
    }
}
