package io.github.zaochuan5854.danmaku.engine

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.util.Log

/**
 * Android の ADPF (`PerformanceHintManager`) のヒントセッションを管理する。
 *
 * 描画スレッドの tid と目標時間 (1 フレームの表示間隔) を OS に伝え、毎フレームの実時間を報告する。
 * API 31 未満や、セッションを作れなかった端末では何もしない。
 * すべてのメソッドはエンジンスレッドから呼ばれる。
 */
internal class AdpfController(context: Context) {
    private val appContext = context.applicationContext

    private interface Handle {
        fun report(actualNanos: Long)
        fun updateTarget(targetNanos: Long)
        fun close()
    }

    private var handle: Handle? = null
    private var enabled: Boolean = false
    private var threadId: Int = 0
    private var targetNanos: Long = 0L
    private var preferPowerEfficiency: Boolean = true

    /**
     * 有効・無効と目標時間、省電力優先フラグを反映する。無効になったら閉じ、有効に戻ったら作り直す。
     * 省電力優先フラグは API 35 以降の `setPreferPowerEfficiency` に渡す。
     * 作成に失敗したら何もしない (次回設定変更まで再試行しない)。
     */
    fun setEnabled(
        enabled: Boolean,
        threadId: Int,
        targetNanos: Long,
        preferPowerEfficiency: Boolean,
    ) {
        this.enabled = enabled
        this.threadId = threadId
        this.targetNanos = targetNanos
        if (!enabled) {
            close()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val existing = handle
        val preferChanged = this.preferPowerEfficiency != preferPowerEfficiency
        this.preferPowerEfficiency = preferPowerEfficiency
        if (existing != null && !preferChanged) {
            existing.updateTarget(targetNanos)
            return
        }
        if (existing != null) close()
        handle = createHandle(threadId, targetNanos, preferPowerEfficiency)
    }

    /** 目標時間の変更に合わせて更新する。 */
    fun updateTarget(targetNanos: Long) {
        this.targetNanos = targetNanos
        if (!enabled) return
        handle?.updateTarget(targetNanos)
    }

    /** 1 フレームの実時間を報告する。セッションがなければ何もしない。 */
    fun report(actualNanos: Long) {
        if (actualNanos <= 0L) return
        handle?.report(actualNanos)
    }

    /** セッションを閉じる。 */
    fun close() {
        val current = handle ?: return
        handle = null
        try {
            current.close()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to close ADPF session", e)
        }
    }

    private fun createHandle(
        threadId: Int,
        targetNanos: Long,
        preferPowerEfficiency: Boolean,
    ): Handle? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return try {
            createHandleOnApi31(threadId, targetNanos, preferPowerEfficiency)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to create ADPF session", e)
            null
        }
    }

    private fun createHandleOnApi31(
        threadId: Int,
        targetNanos: Long,
        preferPowerEfficiency: Boolean,
    ): Handle? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val manager = appContext.getSystemService(PerformanceHintManager::class.java)
        if (manager == null) {
            Log.w(TAG, "ADPF unavailable: PerformanceHintManager service not found")
            return null
        }
        val session = manager.createHintSession(intArrayOf(threadId), targetNanos)
        if (session == null) {
            Log.w(TAG, "ADPF unavailable: createHintSession returned null")
            return null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            try {
                session.setPreferPowerEfficiency(preferPowerEfficiency)
            } catch (e: RuntimeException) {
                Log.w(TAG, "setPreferPowerEfficiency failed", e)
            }
        }
        Log.i(
            TAG,
            "ADPF hint session created: tid=$threadId target=${targetNanos}ns " +
                "preferPowerEfficiency=$preferPowerEfficiency",
        )
        return object : Handle {
            override fun report(actualNanos: Long) {
                try {
                    session.reportActualWorkDuration(actualNanos)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "reportActualWorkDuration failed", e)
                }
            }

            override fun updateTarget(targetNanos: Long) {
                try {
                    session.updateTargetWorkDuration(targetNanos)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "updateTargetWorkDuration failed", e)
                }
            }

            override fun close() {
                session.close()
                Log.i(TAG, "ADPF hint session closed")
            }
        }
    }

    private companion object {
        const val TAG = "AdpfController"
    }
}
