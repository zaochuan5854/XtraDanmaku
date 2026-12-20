package io.github.zaochuan5854.danmaku

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 実機 (XIG05) での描画確認。
 *
 * - コメントが流れる (スクリーンショットを /data/local/tmp に保存し、描画されたピクセル数を確認)。
 * - コメント 0 件の間は SurfaceFlinger のレイヤーが隠れる。
 * - 流れている間のレイヤーが CLIENT ではなく DEVICE 合成になる。
 * - リサイズ・回転・表示範囲・不透明度・低解像度描画に追従する。
 */
class DanmakuInstrumentationTest {
    private lateinit var instrumentation: Instrumentation
    private lateinit var uiAutomation: UiAutomation

    @Before
    fun setUp() {
        instrumentation = InstrumentationRegistry.getInstrumentation()
        uiAutomation = instrumentation.uiAutomation
    }

    private fun shell(command: String): String {
        val pfd = uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            input.bufferedReader(Charsets.UTF_8).readText()
        }
    }

    private fun dumpSurfaceFlinger(): String = shell("dumpsys SurfaceFlinger")

    private fun captureDump(name: String): String = dumpSurfaceFlinger()

    private fun saveScreenshot(name: String) {
        val result = shell("screencap -p /data/local/tmp/danmaku_${name}.png")
        Log.i(TAG, "screencap $name result='${result.trim()}'")
    }

    private fun waitForSurface(scenario: ActivityScenario<DanmakuTestActivity>, timeoutMs: Long = 5_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { activity ->
                ready = activity.surfaceReady && activity.surfaceWidth > 0 && activity.surfaceHeight > 0
            }
            if (ready) return
            Thread.sleep(50)
        }
        throw AssertionError("SurfaceView surface did not become ready")
    }

    private fun brightPixelCount(bitmap: Bitmap): Int {
        val width = bitmap.width
        val height = bitmap.height
        var count = 0
        val step = 4
        // Another app's PiP window can sit at the top-right of the display; check the
        // lower 65% of the screen where flowing comments still pass through.
        for (y in height * 30 / 100 until height * 95 / 100 step step) {
            for (x in width * 5 / 100 until width * 95 / 100 step step) {
                val pixel = bitmap.getPixel(x, y)
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                if (r + g + b > 240) count++
            }
        }
        return count
    }

    private fun isActivityResumed(scenario: ActivityScenario<DanmakuTestActivity>): Boolean {
        var resumed = false
        scenario.onActivity { resumed = it.resumedFlag }
        return resumed
    }

    private fun ensureForeground(scenario: ActivityScenario<DanmakuTestActivity>) {
        if (isActivityResumed(scenario)) return
        var packageName = ""
        scenario.onActivity { packageName = it.packageName }
        Log.i(TAG, "Activity is not resumed; bringing it back to front ($packageName)")
        shell("am start -n $packageName/${DanmakuTestActivity::class.java.name}")
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline) {
            if (isActivityResumed(scenario)) return
            Thread.sleep(50)
        }
        Log.w(TAG, "Activity did not resume after am start")
    }

    private fun captureScreenshotStats(
        scenario: ActivityScenario<DanmakuTestActivity>,
        name: String,
        minBright: Int = 0,
    ): Pair<Int, Int> {
        var lastError: String = ""
        repeat(6) {
            ensureForeground(scenario)
            val bitmap = uiAutomation.takeScreenshot()
            assertNotNull("screenshot failed: $name", bitmap)
            bitmap!!
            val resumedAfter = isActivityResumed(scenario)
            if (!resumedAfter) {
                bitmap.recycle()
                lastError = "activity was not in foreground during screenshot"
                Thread.sleep(500)
                return@repeat
            }
            val bright = brightPixelCount(bitmap)
            val width = bitmap.width
            val height = bitmap.height
            bitmap.recycle()
            if (bright < minBright) {
                lastError = "too few bright pixels ($bright < $minBright)"
                Log.w(TAG, "screenshot $name retry: $lastError")
                Thread.sleep(700)
                return@repeat
            }
            saveScreenshot(name)
            Log.i(TAG, "screenshot $name: ${width}x$height brightPixels=$bright")
            return width to bright
        }
        throw AssertionError("screenshot $name failed: $lastError")
    }

    private fun layerBlocks(dump: String): List<String> {
        val blocks = ArrayList<String>()
        var current: StringBuilder? = null
        for (line in dump.lines()) {
            if (line.startsWith("  Layer [")) {
                current?.let { blocks.add(it.toString()) }
                current = StringBuilder(line)
            } else if (current != null) {
                // レイヤーの属性には空行が混ざる。インデントのない行が来たらセクション終わり。
                if (line.isNotEmpty() && !line.startsWith(" ")) {
                    blocks.add(current.toString())
                    current = null
                } else {
                    current.append('\n').append(line)
                }
            }
        }
        current?.let { blocks.add(it.toString()) }
        return blocks
    }

    private fun matchingBlocks(dump: String): List<String> =
        layerBlocks(dump).filter { block -> block.contains("DanmakuTestActivity") }

    private fun surfaceViewBlocks(dump: String): List<String> =
        matchingBlocks(dump).filter { block ->
            val header = block.lineSequence().first()
            header.contains("SurfaceView[") && header.contains("(BLAST)")
        }

    private fun isVisibleBlock(block: String): Boolean =
        block.lineSequence().any { it.trimStart().startsWith("visible reason=") }

    private fun visibleSurfaceViewBlock(dump: String): String? =
        surfaceViewBlocks(dump).firstOrNull(::isVisibleBlock)

    private fun captureHiddenDump(
        scenario: ActivityScenario<DanmakuTestActivity>,
        phase: String,
    ): String {
        var lastDump = ""
        repeat(5) { attempt ->
            ensureForeground(scenario)
            Thread.sleep(300)
            val dump = captureDump(phase)
            lastDump = dump
            if (!isActivityResumed(scenario)) {
                Log.w(TAG, "hidden check $phase attempt $attempt: activity not resumed")
                Thread.sleep(500)
                return@repeat
            }
            val blocks = surfaceViewBlocks(dump)
            val visible = blocks.filter(::isVisibleBlock)
            Log.i(TAG, "hidden check $phase attempt $attempt: ${blocks.size} blocks, ${visible.size} visible")
            if (visible.isEmpty()) {
                blocks.firstOrNull()?.let { Log.i(TAG, "hidden check $phase block:\n$it") }
                return dump
            }
            Thread.sleep(800)
        }
        throw AssertionError("layer should be hidden in phase $phase")
    }

    private fun logVisibleBlock(phase: String, block: String) {
        Log.i(TAG, "visible check $phase:")
        for (line in block.lines()) {
            if (line.contains("visible reason") || line.contains("composition type") ||
                line.contains("alpha=") || line.contains("bounds=") || line.contains("geomBufferSize")
            ) {
                Log.i(TAG, "  ${line.trim()}")
            }
        }
    }

    private fun captureVisibleDeviceBlock(
        scenario: ActivityScenario<DanmakuTestActivity>,
        phase: String,
        requireDeviceComposition: Boolean = true,
    ): String {
        var lastBlock: String? = null
        var lastDump = ""
        repeat(6) { attempt ->
            ensureForeground(scenario)
            Thread.sleep(350)
            val dump = captureDump(phase)
            lastDump = dump
            if (!isActivityResumed(scenario)) {
                Log.w(TAG, "visible check $phase attempt $attempt: activity not resumed")
                Thread.sleep(700)
                return@repeat
            }
            val block = visibleSurfaceViewBlock(dump)
            lastBlock = block
            if (block != null) {
                logVisibleBlock("$phase#$attempt", block)
                if (requireDeviceComposition) {
                    if (block.contains("composition type=DEVICE") && !block.contains("composition type=CLIENT")) {
                        return block
                    }
                    Log.w(TAG, "visible check $phase attempt $attempt: not DEVICE composition")
                } else {
                    return block
                }
            } else {
                Log.w(TAG, "visible check $phase attempt $attempt: no visible SurfaceView layer")
            }
            Thread.sleep(900)
        }
        val block = lastBlock
        assertNotNull(
            "layer should be visible in phase $phase; surface blocks=${surfaceViewBlocks(lastDump).joinToString("\n")}",
            block,
        )
        assertTrue(
            "layer should be DEVICE composed in phase $phase, block=$block",
            block!!.contains("composition type=DEVICE"),
        )
        assertFalse(
            "layer should not be CLIENT composed in phase $phase",
            block.contains("composition type=CLIENT"),
        )
        return block
    }

    @Test
    fun endToEndOverlayLifecycle() {
        ActivityScenario.launch(DanmakuTestActivity::class.java).use { scenario ->
            waitForSurface(scenario)
            var frameRates: List<DanmakuFrameRateOption> = emptyList()
            scenario.onActivity { activity ->
                frameRates = DanmakuFrameRates.options(activity)
            }
            Log.i(TAG, "DanmakuFrameRates.options: $frameRates")
            assertTrue("frame rate options should not be empty", frameRates.isNotEmpty())
            assertEquals(
                "frame rate options should be ordered by descending fps",
                frameRates.map { it.fps }.sortedDescending(),
                frameRates.map { it.fps },
            )
            assertTrue("frame rate options should be at least 28 fps", frameRates.all { it.fps >= 28f && it.divisor >= 1 })
            Thread.sleep(800)

            // 1. コメント 0 件: レイヤーが隠れている。
            captureHiddenDump(scenario, "no_comments")
            val hiddenBright = captureScreenshotStats(scenario, "no_comments").second

            // 2. 擬似コメントを毎秒 5 件流す (エモート・長文・絵文字入り)。
            scenario.onActivity { activity ->
                activity.startPseudoComments(5.0)
            }
            Thread.sleep(4_000)
            captureVisibleDeviceBlock(scenario, "flowing")
            val stats = captureScreenshotStats(scenario, "flowing", 3_000)
            val flowingBright = stats.second

            // エモート画像が実ネットワークで取得されてディスクキャッシュに載っているかも確認する。
            scenario.onActivity { activity ->
                val emoteDir = File(activity.cacheDir, "danmaku_emotes")
                val files = emoteDir.listFiles()?.map { it.name }.orEmpty()
                Log.i(TAG, "emote cache files (${files.size}): $files")
            }

            // 3. 停止してクリア: コメント 0 件で再び隠れる。
            scenario.onActivity { activity ->
                activity.stopComments()
                activity.clearComments()
            }
            Thread.sleep(1_200)
            captureHiddenDump(scenario, "cleared")
            val clearedBright = captureScreenshotStats(scenario, "cleared").second

            // 4. 再開して表示範囲 50%・不透明度 50% に変更する。
            scenario.onActivity { activity ->
                activity.startPseudoComments(5.0)
            }
            Thread.sleep(2_000)
            scenario.onActivity { activity ->
                activity.session.updateSettings(
                    activity.defaultSettings().copy(
                        displayAreaPercent = 50,
                        opacityPercent = 50,
                    ),
                )
            }
            Thread.sleep(1_500)
            val halfBlock = captureVisibleDeviceBlock(scenario, "half_area_opacity")
            assertTrue(
                "opacity 50% should be applied as layer alpha=0.5",
                halfBlock.contains("alpha=0.500000"),
            )
            captureScreenshotStats(scenario, "half_area_opacity", 3_000)

            // 5. 設定を戻してリサイズ (SurfaceView を 60% の大きさにする)。
            scenario.onActivity { activity ->
                activity.session.updateSettings(activity.defaultSettings())
                activity.resizeSurfaceViewToFraction(0.6f)
            }
            Thread.sleep(2_500)
            captureVisibleDeviceBlock(scenario, "resized")
            val resizedStats = captureScreenshotStats(scenario, "resized", 3_000)
            assertTrue("comments should still draw after resize", resizedStats.second > 20)

            // 6. 元の大きさに戻して回転する。
            scenario.onActivity { activity ->
                activity.matchSurfaceViewToParent()
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            Thread.sleep(2_500)
            captureVisibleDeviceBlock(scenario, "landscape")
            val rotatedStats = captureScreenshotStats(scenario, "landscape", 3_000)

            // 7. カスタムプリセットの低解像度描画 (0.75 倍バッファ) に切り替える。
            scenario.onActivity { activity ->
                activity.session.updateSettings(
                    activity.defaultSettings().copy(
                        preset = DanmakuPowerPreset.CUSTOM,
                        custom = DanmakuCustomPower(
                            frameRateDivisor = 2,
                            maxComments = 50,
                            showEmotes = true,
                            adpfEnabled = true,
                            lowResolution = true,
                        ),
                    ),
                )
            }
            Thread.sleep(2_000)
            val lowResBlock = captureVisibleDeviceBlock(scenario, "low_resolution")
            assertTrue(
                "low-resolution rendering should scale the 0.75x buffer up (scale 1.3333)",
                lowResBlock.contains("scale x=1.3333") && lowResBlock.contains("y=1.3333"),
            )
            val lowResStats = captureScreenshotStats(scenario, "low_resolution", 3_000)
            assertTrue("comments should still draw in low resolution", lowResStats.second > 20)

            // 8. setRenderingEnabled(false) で消して隠し、true で再開する。
            scenario.onActivity { activity ->
                activity.session.setRenderingEnabled(false)
            }
            captureHiddenDump(scenario, "rendering_disabled")
            val disabledBright = captureScreenshotStats(scenario, "rendering_disabled").second
            scenario.onActivity { activity ->
                activity.session.setRenderingEnabled(true)
            }
            Thread.sleep(2_000)
            captureVisibleDeviceBlock(scenario, "rendering_resumed")
            val resumedStats = captureScreenshotStats(scenario, "rendering_resumed", 3_000)
            assertTrue(
                "comments should draw after rendering is re-enabled (disabled=$disabledBright resumed=${resumedStats.second})",
                resumedStats.second > disabledBright + 500,
            )

            scenario.onActivity { activity ->
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            Thread.sleep(500)

            assertTrue(
                "comments should draw bright pixels (hidden=$hiddenBright flowing=$flowingBright cleared=$clearedBright)",
                flowingBright > maxOf(hiddenBright + 1000, 4_000),
            )
            assertTrue(
                "cleared screen should be much darker than flowing (cleared=$clearedBright flowing=$flowingBright)",
                clearedBright < flowingBright / 3,
            )
            assertTrue("comments after resize should draw", resizedStats.second > 3_000)
            assertTrue("comments after rotation should draw", rotatedStats.second > 3_000)
            assertTrue("comments in low resolution should draw", lowResStats.second > 3_000)
        }
    }

    private companion object {
        const val TAG = "DanmakuInstrumentationTest"
    }
}
