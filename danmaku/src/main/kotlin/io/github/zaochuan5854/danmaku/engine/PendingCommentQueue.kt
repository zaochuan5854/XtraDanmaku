package io.github.zaochuan5854.danmaku.engine

/**
 * テクスチャ転送待ちのコメントを溜める行列と、1 回の drain の時間予算の制御。
 * Android に依存しないので、時計を差し替えて JVM の単体テストで検証できる。
 *
 * @param clockNanos 単調時計 (ナノ秒)。通常は [System.nanoTime]。
 */
internal class PendingCommentQueue<T>(
    private val clockNanos: () -> Long = System::nanoTime,
) {
    private val items = ArrayDeque<T>()

    val isEmpty: Boolean get() = items.isEmpty()
    val size: Int get() = items.size

    /**
     * 末尾に追加する。上限 [maxSize] を超えたら古いものから [onDrop] に渡して捨てる。
     * [maxSize] が 1 未満なら 1 件だけ残す。
     */
    fun addLast(item: T, maxSize: Int, onDrop: (T) -> Unit) {
        items.addLast(item)
        val cap = maxSize.coerceAtLeast(1)
        while (items.size > cap) {
            onDrop(items.removeFirst())
        }
    }

    /**
     * 先頭から順に取り出して [upload] する。
     *
     * - [canUpload] が false の要素は [onDrop] に渡して飛ばす (転送しないので予算を消費しない)。
     * - 転送の前後を [clockNanos] で測り、drain 開始から [budgetNanos] 以上経ったら残りを次回に回す。
     * - 1 回の呼び出しで最低 1 件は転送する ([budgetNanos] が 0 以下でも)。
     */
    fun drain(
        budgetNanos: Long,
        canUpload: (T) -> Boolean,
        upload: (T) -> Unit,
        onDrop: (T) -> Unit,
    ) {
        if (items.isEmpty()) return
        val drainStartNanos = clockNanos()
        var uploaded = 0
        while (items.isNotEmpty()) {
            if (uploaded > 0 && clockNanos() - drainStartNanos >= budgetNanos) return
            val item = items.removeFirst()
            if (!canUpload(item)) {
                onDrop(item)
                continue
            }
            upload(item)
            uploaded++
            val nowNanos = clockNanos()
            if (nowNanos - drainStartNanos >= budgetNanos) return
        }
    }

    /** 行列を空にする。捨てた要素はすべて [onDrop] に渡す。 */
    fun clear(onDrop: (T) -> Unit) {
        while (items.isNotEmpty()) {
            onDrop(items.removeFirst())
        }
    }
}
