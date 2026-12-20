package io.github.zaochuan5854.danmaku.render.gl

/**
 * 1 ページ分のインスタンス配列。Android に依存しない。
 *
 * 1 インスタンスは 12 個の float:
 * `[t0Rel, startX, speed, y, dx, dy, width, height, u0, v0, u1, v1]`。
 * [t0Rel] は基準時刻からの相対配置時刻 (秒)。
 *
 * 削除は末尾要素との swap-remove で行い、GPU 側は変わる位置だけ更新できるようにする。
 * 各インスタンスは所有者 ID ([ownerAt]) を持ち、末尾要素が移動したときに呼び出し側が
 * その所有者の位置情報を更新できる。
 */
internal class InstanceList(initialCapacity: Int = 8) {
    init {
        require(initialCapacity > 0) { "initialCapacity must be positive: $initialCapacity" }
    }

    var count: Int = 0
        private set

    var data: FloatArray = FloatArray(initialCapacity * STRIDE)
        private set

    var owners: IntArray = IntArray(initialCapacity)
        private set

    val capacity: Int
        get() = owners.size

    /** 末尾に追加し、追加した位置を返す。 */
    fun add(values: FloatArray, owner: Int): Int {
        require(values.size >= STRIDE) { "values must have at least $STRIDE elements" }
        if (count == capacity) grow()
        val index = count
        System.arraycopy(values, 0, data, index * STRIDE, STRIDE)
        owners[index] = owner
        count = index + 1
        return index
    }

    /**
     * [index] のインスタンスを末尾要素で置き換えて削除する。
     * 末尾要素 (所有者 [ownerAt]) が [index] に移動した場合はその所有者 ID を返す。
     * 末尾を消しただけなら -1。
     */
    fun removeAt(index: Int): Int {
        require(index in 0 until count) { "index out of bounds: $index (count=$count)" }
        val last = count - 1
        count = last
        if (index == last) return -1
        System.arraycopy(data, last * STRIDE, data, index * STRIDE, STRIDE)
        val movedOwner = owners[last]
        owners[index] = movedOwner
        return movedOwner
    }

    fun ownerAt(index: Int): Int {
        require(index in 0 until count) { "index out of bounds: $index (count=$count)" }
        return owners[index]
    }

    /** [index] のインスタンスを [out] の先頭 [STRIDE] 要素にコピーする。 */
    fun copyInstance(index: Int, out: FloatArray) {
        require(index in 0 until count) { "index out of bounds: $index (count=$count)" }
        System.arraycopy(data, index * STRIDE, out, 0, STRIDE)
    }

    /**
     * 基準時刻を [deltaBaseSec] 秒後に移したときの相対配置時刻へ、全インスタンスを書き直す。
     * `newT0 = oldT0 - deltaBaseSec`。
     */
    fun rebaseTime(deltaBaseSec: Double) {
        if (deltaBaseSec == 0.0) return
        var i = 0
        while (i < count) {
            val offset = i * STRIDE
            data[offset] = (data[offset].toDouble() - deltaBaseSec).toFloat()
            i++
        }
    }

    fun clear() {
        count = 0
    }

    private fun grow() {
        val newCapacity = capacity * 2
        data = data.copyOf(newCapacity * STRIDE)
        owners = owners.copyOf(newCapacity)
    }

    companion object {
        const val STRIDE: Int = 12
        const val STRIDE_BYTES: Int = STRIDE * 4

        // インスタンス内のオフセット。
        const val OFFSET_T0: Int = 0
        const val OFFSET_START_X: Int = 1
        const val OFFSET_SPEED: Int = 2
        const val OFFSET_Y: Int = 3
        const val OFFSET_DX: Int = 4
        const val OFFSET_DY: Int = 5
        const val OFFSET_WIDTH: Int = 6
        const val OFFSET_HEIGHT: Int = 7
        const val OFFSET_U0: Int = 8
        const val OFFSET_V0: Int = 9
        const val OFFSET_U1: Int = 10
        const val OFFSET_V1: Int = 11
    }
}
