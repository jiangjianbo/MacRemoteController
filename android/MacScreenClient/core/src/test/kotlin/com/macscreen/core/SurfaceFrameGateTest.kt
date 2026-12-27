package com.macscreen.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * T72/T74：surface 门控回归防线。
 * T72 真机教训——TextureView 不可见/未绘制时 SurfaceTexture 永不就绪，帧被无声丢弃导致
 * 「一直等待画面」。本测试钉死门控语义：surface 就绪前任何 AU 都必须进缓存（不丢），
 * 就绪后一次性补交最新帧，就绪后到达的帧直通解码。
 */
class SurfaceFrameGateTest {

    /** T72 核心场景：surface 未就绪时收到多帧 → 全部不丢，就绪后补交最新一帧（一次性）。 */
    @Test
    fun framesBeforeSurfaceReadyAreBufferedNotDropped() {
        val gate = SurfaceFrameGate()
        assertFalse(gate.isReady)
        assertEquals(null, gate.offer("au1".toByteArray()), "未就绪不直通")
        assertEquals(null, gate.offer("au2".toByteArray()), "未就绪不直通")
        assertEquals(null, gate.takePending(), "未就绪时不得提前取走（保持缓存等 surface）")
        gate.onSurfaceReady()
        assertTrue(gate.isReady)
        assertTrue(gate.takePending()!!.contentEquals("au2".toByteArray()), "就绪后补交最新缓存帧")
        assertNull(gate.takePending(), "补交一次性，取后清空")
    }

    /** 就绪后到达的帧直通（不经缓存）。 */
    @Test
    fun passesThroughWhenReady() {
        val gate = SurfaceFrameGate()
        gate.onSurfaceReady()
        val au = "au".toByteArray()
        assertTrue(gate.offer(au) === au, "就绪后原样直通给调用方提交解码器")
        assertNull(gate.takePending(), "直通帧不重复进缓存")
    }

    /** surface 销毁清缓存：视图分离/重建后不得补交陈帧。 */
    @Test
    fun surfaceLostClearsPending() {
        val gate = SurfaceFrameGate()
        assertEquals(null, gate.offer("stale".toByteArray()))
        gate.onSurfaceLost()
        assertFalse(gate.isReady)
        gate.onSurfaceReady()
        assertNull(gate.takePending(), "重建后的 surface 不得补交销毁前的陈帧")
    }

    /** 销毁后再收帧重新走缓存路径。 */
    @Test
    fun offerAfterLostBuffersAgain() {
        val gate = SurfaceFrameGate()
        gate.onSurfaceReady()
        gate.onSurfaceLost()
        assertEquals(null, gate.offer("fresh".toByteArray()))
        gate.onSurfaceReady()
        assertTrue(gate.takePending()!!.contentEquals("fresh".toByteArray()))
    }
}
