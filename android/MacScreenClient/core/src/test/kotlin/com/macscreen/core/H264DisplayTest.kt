package com.macscreen.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * T73/T74：H.264 TextureView 显示几何回归防线。
 * T73 真机教训——均匀 scale 矩阵在宽高比不一致的视图上把画面纵向爆拉/横向压扁/平移错位；
 * 本测试钉死「按轴撤销 TextureView 预拉伸」且显示模型与 MouseMapper 触控逆映射严格一致。
 */
class H264DisplayTest {

    // 真机尺寸：Mac 1440x900 按 maxWidth=1080 编码 → 缓冲 1080x675；手机视图约 1080x2200
    private val bufW = 1080
    private val bufH = 675
    private val viewW = 1080
    private val viewH = 2200

    /** T73 回归：视图宽高比 ≠ 缓冲宽高比时，X/Y 缩放必须不相等（均匀 scale 必然变形）。 */
    @Test
    fun nonUniformScaleWhenAspectDiffers() {
        val args = H264Display.transformArgs(viewW, viewH, bufW, bufH, 1.0, 0.0, 0.0)
        assertNotNull(args)
        assertNotEquals(args[0], args[1], "宽高比不同时 scaleX/scaleY 必须不等，否则变形（T73 症状）")
    }

    /** 两方向的有效显示缩放必须一致（= fit×zoom），画面不变形。 */
    @Test
    fun effectiveDisplayScaleUniform() {
        val args = H264Display.transformArgs(viewW, viewH, bufW, bufH, 1.0, 0.0, 0.0)!!
        val effX = args[0].toDouble() * viewW / bufW
        val effY = args[1].toDouble() * viewH / bufH
        assertEquals(effX, effY, 1e-3)
        assertEquals(minOf(viewW.toDouble() / bufW, viewH.toDouble() / bufH), effX, 1e-3)
    }

    /** letterbox：横缓冲在竖视图下满宽显示、水平贴边居中、垂直居中。 */
    @Test
    fun letterboxFitsWidthAndCenters() {
        val args = H264Display.transformArgs(viewW, viewH, bufW, bufH, 1.0, 0.0, 0.0)!!
        val (sx, sy, tx, ty) = listOf(args[0], args[1], args[2], args[3])
        val drawW = sx.toDouble() * viewW          // 矩阵作用后的显示宽（缓冲被预拉伸 viewW 再缩 sx）
        val drawH = sy.toDouble() * viewH
        assertEquals(viewW.toDouble(), drawW, 1e-2, "受宽度约束时应满宽")
        assertEquals(0.0, tx.toDouble(), 1e-2, "水平居中无 pan 时贴边")
        assertEquals((viewH - drawH) / 2.0, ty.toDouble(), 1e-2, "垂直居中")
    }

    /** zoom 是相对 fit 的倍数：zoom=2 显示尺寸翻倍。 */
    @Test
    fun zoomDoublesDisplaySize() {
        val one = H264Display.transformArgs(viewW, viewH, bufW, bufH, 1.0, 0.0, 0.0)!!
        val two = H264Display.transformArgs(viewW, viewH, bufW, bufH, 2.0, 0.0, 0.0)!!
        assertEquals(one[0] * 2.0, two[0].toDouble(), 1e-3)
        assertEquals(one[1] * 2.0, two[1].toDouble(), 1e-3)
    }

    /**
     * 核心交叉验证（T73 修复的本质保障）：显示正变换（矩阵参数作用于缓冲点）与
     * MouseMapper.normalizedZoomed 触控逆映射必须严格同一模型——触控点按显示几何反推
     * 缓冲坐标，点哪打哪。放大态采样点取钳制后实际可见窗口内的缓冲坐标。
     */
    @Test
    fun roundTripWithMouseMapper() {
        // (zoom, panX, panY)：pan 经 anchoredPan/clampPan 产生（相对居中偏移，与触控一致）
        val zoomX = MouseMapper.anchoredPan(viewW.toDouble(), bufW.toDouble(), bufW * (viewW.toDouble() / bufW), 2.5, 500.0, 200.0)
        val zoomY = MouseMapper.anchoredPan(viewH.toDouble(), bufH.toDouble(), bufH * (minOf(viewW.toDouble() / bufW, viewH.toDouble() / bufH)), 2.5, 900.0, 250.0)
        val cases = listOf(
            1.0 to (0.0 to 0.0),
            2.5 to (zoomX to zoomY),
        )
        for ((zoom, pan) in cases) {
            val (panX, panY) = pan
            val args = H264Display.transformArgs(viewW, viewH, bufW, bufH, zoom, panX, panY)!!
            val (sx, sy, tx, ty) = listOf(
                args[0].toDouble(), args[1].toDouble(), args[2].toDouble(), args[3].toDouble())
            // 各 zoom 档取其可见窗口内的缓冲采样点（放大钳制后部分缓冲自然在视野外）
            val samples = if (zoom == 1.0) {
                listOf(0.0 to 0.0, bufW / 2.0 to bufH / 2.0, bufW - 1.0 to bufH - 1.0)
            } else {
                listOf(0.0 to 0.0, 200.0 to 250.0, 430.0 to 674.0)
            }
            for ((bx, by) in samples) {
                // 缓冲点 → 视图点：先被 TextureView 预拉伸到视图，再套矩阵
                val viewX = sx * (bx * viewW / bufW) + tx
                val viewY = sy * (by * viewH / bufH) + ty
                assertTrue(viewX >= -1e-2 && viewX <= viewW + 1e-2 && viewY >= -1e-2,
                    "zoom=$zoom 缓冲点($bx,$by) 显示应在视图内（${viewX},${viewY}）")
                val (nx, ny) = MouseMapper.normalizedZoomed(
                    viewW, viewH, bufW, bufH, zoom, panX, panY,
                    viewX.toFloat(), viewY.toFloat(), coerceToBounds = true)!!
                assertEquals(bx / bufW, nx, 1e-4, "zoom=$zoom X 逆映射应回到缓冲归一化坐标")
                assertEquals(by / bufH, ny, 1e-4, "zoom=$zoom Y 逆映射应回到缓冲归一化坐标")
            }
        }
    }

    /** 非法输入返回 null（调用方安全跳过）。 */
    @Test
    fun invalidArgsReturnNull() {
        assertNull(H264Display.transformArgs(0, viewH, bufW, bufH, 1.0, 0.0, 0.0))
        assertNull(H264Display.transformArgs(viewW, viewH, 0, bufH, 1.0, 0.0, 0.0))
        assertNull(H264Display.transformArgs(viewW, viewH, bufW, bufH, 0.0, 0.0, 0.0))
    }
}
