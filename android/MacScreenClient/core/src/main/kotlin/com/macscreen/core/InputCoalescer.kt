package com.macscreen.core

/**
 * 待发送输入操作（T87，纯 JVM 逻辑可测）。
 *
 * 发送侧把尚未写出的高频连续手势先放入 [InputCoalescer]：
 * - 连续相邻的同动作 `drag`/`move` 只保留最新坐标（动作/无回执标记不同不合并）；
 * - 相邻 `scroll` 合并 `dx`/`dy`（`noAck` 不同不合并，避免改变回执语义）；
 * - [Raw]（离散点击/抬起/文本/按键/日志等任意请求）与离散鼠标动作作为边界，
 *   绝不跨它们合并或重排顺序。
 */
sealed class InputOp {
    /** 鼠标指令；连续 `drag`/`move` 可合并，离散 `down`/`up`/`click` 等不合并。 */
    data class Mouse(
        val action: String,
        val nx: Double,
        val ny: Double,
        val noAck: Boolean = false,
    ) : InputOp()

    /** 滚轮增量；相邻增量可合并。 */
    data class Scroll(
        val dx: Double,
        val dy: Double,
        val noAck: Boolean = false,
    ) : InputOp()

    /** 任意已编码请求（作为不可合并边界，保持字节原样）。 */
    class Raw(val request: ByteArray) : InputOp() {
        override fun equals(other: Any?): Boolean =
            other is Raw && request.contentEquals(other.request)

        override fun hashCode(): Int = request.contentHashCode()
    }
}

/** 编码为协议 JSON 请求字节。 */
fun InputOp.encode(): ByteArray = when (this) {
    is InputOp.Mouse -> Requests.mouse(action, nx, ny, noAck)
    is InputOp.Scroll -> Requests.scroll(dx, dy, noAck)
    is InputOp.Raw -> request
}

/** 合并待发连续手势的纯逻辑队列（线程安全，供 app 发送线程/主线程共用）。 */
class InputCoalescer {
    private val lock = Any()
    private val pending = ArrayList<InputOp>()

    /** 入队一条操作；仅当栈顶为可合并的同类操作时原地合并。 */
    fun add(op: InputOp) {
        synchronized(lock) {
            val lastIndex = pending.size - 1
            if (lastIndex >= 0) {
                val last = pending[lastIndex]
                val merged = merge(last, op)
                if (merged != null) {
                    pending[lastIndex] = merged
                    return
                }
            }
            pending.add(op)
        }
    }

    /** 取走当前全部待发操作（保持顺序）并清空队列。 */
    fun drain(): List<InputOp> {
        synchronized(lock) {
            if (pending.isEmpty()) return emptyList()
            val out = ArrayList<InputOp>(pending)
            pending.clear()
            return out
        }
    }

    fun clear() {
        synchronized(lock) { pending.clear() }
    }

    val size: Int
        get() = synchronized(lock) { pending.size }

    private fun merge(last: InputOp, next: InputOp): InputOp? {
        if (last is InputOp.Mouse && next is InputOp.Mouse &&
            last.noAck == next.noAck &&
            last.action == next.action &&
            (last.action == "drag" || last.action == "move")
        ) {
            // 连续拖动/移动只保留最新坐标
            return next
        }
        if (last is InputOp.Scroll && next is InputOp.Scroll &&
            last.noAck == next.noAck
        ) {
            return InputOp.Scroll(last.dx + next.dx, last.dy + next.dy, last.noAck)
        }
        return null
    }
}
