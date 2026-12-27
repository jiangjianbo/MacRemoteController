package com.macscreen.core

/**
 * H.264 TextureView 显示几何（T73）：把「fit letterbox × zoom 居中 + pan」绘制公式翻译成
 * TextureView transform 矩阵参数。
 *
 * 平台契约（T72/T73 真机教训，勿回退）：
 * - TextureView 只有**被绘制过**才有 SurfaceTexture（不可见视图不绘制，surface 永不就绪）；
 * - TextureView 会先把解码缓冲**拉伸铺满整个视图**，然后才套 transform 矩阵——所以 X/Y
 *   缩放必须分别乘 bufW/viewW、bufH/viewH 撤销预拉伸。均匀 scale 在宽高比不一致的视图上
 *   会把画面纵向爆拉、横向相对压扁、平移错位（T73 真机症状）。
 *
 * 矩阵作用后缓冲点 x 显示在 `scale*x + offset` 处（scale = fit*zoom，offset =
 * (view-drawSize)/2 + pan），与 [MouseMapper.normalizedZoomed] 触控逆映射严格同一模型
 * （往返交叉验证见 H264DisplayTest）。
 */
object H264Display {

    /**
     * 计算 TextureView transform 矩阵参数。
     *
     * @return `[scaleX, scaleY, transX, transY]`；视图/缓冲尺寸非法或 zoom 非正时返回 null。
     */
    fun transformArgs(
        viewW: Int, viewH: Int, bufW: Int, bufH: Int,
        zoom: Double, panX: Double, panY: Double,
    ): FloatArray? {
        if (viewW <= 0 || viewH <= 0 || bufW <= 0 || bufH <= 0 || zoom <= 0.0) return null
        val scale = minOf(viewW.toDouble() / bufW, viewH.toDouble() / bufH) * zoom
        val scaleX = scale * bufW / viewW
        val scaleY = scale * bufH / viewH
        val transX = (viewW - bufW * scale) / 2.0 + panX
        val transY = (viewH - bufH * scale) / 2.0 + panY
        return floatArrayOf(scaleX.toFloat(), scaleY.toFloat(), transX.toFloat(), transY.toFloat())
    }
}
