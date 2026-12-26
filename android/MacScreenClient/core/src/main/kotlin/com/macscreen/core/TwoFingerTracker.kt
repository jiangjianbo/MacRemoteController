package com.macscreen.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 双指手势分类器（纯逻辑）：双指捏合（指距变化为主）= 本地缩放，双指同向平移
 * （中点位移为主）= 滚动 Mac 内容。两种模式在一次手势内互斥——未定型时两路累计
 * 位移谁先超过 [slopPx] 谁定型，定型后到手势结束不再变更（防滚动中途抖动出缩放）。
 * 全部手指抬起后调 [end] 复位，可开始下一次手势。
 */
class TwoFingerTracker(private val slopPx: Float = 20f) {

    enum class Mode { UNDECIDED, ZOOM, SCROLL }

    private var mode = Mode.UNDECIDED
    private var active = false
    private var initSpan = 0f
    private var lastSpan = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f
    private var spanAccum = 0f    // |指距逐帧变化| 累计（路径长度，单调不减）
    private var moveAccum = 0f    // |中点逐帧位移| 累计
    private var midDX = 0f        // 最近一次 update 的中点增量（SCROLL 模式滚动量来源）
    private var midDY = 0f

    val current: Mode get() = mode

    /** 第二根手指落下时开始跟踪。 */
    fun begin(x0: Float, y0: Float, x1: Float, y1: Float) {
        lastMidX = (x0 + x1) / 2f
        lastMidY = (y0 + y1) / 2f
        initSpan = span(x0, y0, x1, y1)
        lastSpan = initSpan
        spanAccum = 0f
        moveAccum = 0f
        midDX = 0f
        midDY = 0f
        mode = Mode.UNDECIDED
        active = true
    }

    /** 双指移动：更新累计位移并判定模式（定型后不再变更）。 */
    fun update(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (!active) return
        val midX = (x0 + x1) / 2f
        val midY = (y0 + y1) / 2f
        midDX = midX - lastMidX
        midDY = midY - lastMidY
        lastMidX = midX
        lastMidY = midY
        moveAccum += sqrt(midDX * midDX + midDY * midDY)
        val s = span(x0, y0, x1, y1)
        spanAccum += abs(s - lastSpan)
        lastSpan = s
        if (mode == Mode.UNDECIDED) {
            mode = when {
                spanAccum >= slopPx && spanAccum >= moveAccum -> Mode.ZOOM
                moveAccum >= slopPx && moveAccum > spanAccum -> Mode.SCROLL
                else -> Mode.UNDECIDED
            }
        }
    }

    /** 缩放倍率：当前指距 / 初始指距（ZOOM 模式乘以手势开始时的画面 zoom）。 */
    fun spanRatio(): Double =
        if (active && initSpan > 1f) (lastSpan / initSpan).toDouble() else 1.0

    /** 最近一次 update 的中点增量（SCROLL 模式经 MouseMapper.scrollDelta 映射后发送）。 */
    fun midDelta(): Pair<Float, Float> = midDX to midDY

    /** 手势结束（全部手指抬起 / 取消）：复位，随后可再次 begin。 */
    fun end() {
        active = false
        mode = Mode.UNDECIDED
    }

    private fun span(x0: Float, y0: Float, x1: Float, y1: Float): Float {
        val dx = x1 - x0
        val dy = y1 - y0
        return sqrt(dx * dx + dy * dy)
    }
}
