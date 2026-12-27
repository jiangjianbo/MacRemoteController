package com.macscreen.client

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.macscreen.core.H264Au
import com.macscreen.core.H264Display
import com.macscreen.core.MouseMapper
import com.macscreen.core.SurfaceFrameGate

/**
 * 投屏画面容器（T64）：JPEG（Mock 捕获）与 H.264（真实捕获，MediaCodec 硬解
 * Surface 直渲）双通道，哪个通道来帧就显示哪个，互斥切换。
 * 缩放/平移视口状态在容器层共享：JPEG 通道走 canvas 绘制变换，H.264 通道走
 * TextureView 矩阵变换；点击坐标经 [MouseMapper.normalizedZoomed] 逆映射。
 * 对外接口与原 VideoView（MJPEG 单通道）保持一致。
 */
class VideoPane(context: Context) : FrameLayout(context) {

    // ---- 视口状态：zoom 为相对 fit 的倍数；pan 为相对居中位置的偏移(px)。UI 线程写。 ----
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f

    val zoomFactor: Float get() = synchronized(lock) { zoom }
    val panOffset: Pair<Float, Float> get() = synchronized(lock) { panX to panY }
    val isZoomed: Boolean get() = synchronized(lock) { zoom > 1.01f }

    /** H.264 帧像素尺寸：初始取 screen-info 提示，解码器 format-change 修正。 */
    private var h264BufW = 0
    private var h264BufH = 0
    private var h264Active = false
    private var decoder: H264VideoDecoder? = null
    private var h264Surface: Surface? = null

    /** surface 门控（T72）：就绪前缓存最新 AU 不丢帧，就绪后补交。 */
    private val surfaceGate = SurfaceFrameGate()
    @Volatile private var warnedNoSurface = false

    private val lock = Object()

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val hintPaint = Paint().apply {
        color = Color.WHITE
        textSize = 48f
        textAlign = Paint.Align.CENTER
        isAntiAlias = true
    }

    @Volatile private var bitmap: Bitmap? = null
    private var frameCount = 0
    private var lastFpsAt = System.currentTimeMillis()
    private var lastFps = 0

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
            synchronized(lock) { h264Surface = Surface(st) }
            surfaceGate.onSurfaceReady()
            applyH264Transform()
            // 补交 surface 就绪前缓存的首批帧（T72：不可见/未绘制的 TextureView 没有
            // SurfaceTexture，帧会被无声丢弃——真机「等待画面」的根因）
            surfaceGate.takePending()?.let { onH264Frame(it) }
        }
        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
            applyH264Transform()
        }
        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            synchronized(lock) {
                decoder?.stop()
                decoder = null
                h264Surface?.release()
                h264Surface = null
            }
            surfaceGate.onSurfaceLost()
            st.release()
            return true
        }
        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
    }

    val h264View = TextureView(context).apply {
        // TextureView 不支持背景 drawable：View.setBackgroundColor → setBackground 会抛
        // UnsupportedOperationException（小米 HyperOS 真机实测，配对进入投屏页必闪退，T70）。
        // 黑底由容器（下方 init 里 VideoPane 自身）提供：TextureView 首帧前透明，露容器黑底。
        surfaceTextureListener = surfaceListener
    }
    private val jpegView = JpegLayer(context)

    init {
        // 容器黑底：两层视图首帧前透明时露黑，替代被禁用的 TextureView 背景（T70）
        setBackgroundColor(Color.BLACK)
        // JPEG 在上层：非 H.264 态显示「等待画面」提示；H.264 态整体隐藏
        addView(h264View, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(jpegView, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // h264View 保持 VISIBLE（T72）：TextureView 只有被绘制过才有 SurfaceTexture，
        // 初始 INVISIBLE 会让 surface 永不就绪、解码器永远起不来（真机「等待画面」根因）。
        // 未激活时它被上层 jpegView（黑底+等待提示）盖住，视觉不变。
    }

    // ---- JPEG 通道（Mock 捕获源） ----

    /** 收到 JPEG 帧（IO 线程调用）。 */
    fun onJpegFrame(jpeg: ByteArray) {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return
        val old: Bitmap?
        synchronized(lock) {
            old = bitmap
            bitmap = bmp
            countFrameLocked()
        }
        old?.recycle()
        if (h264Active) showH264(false)
        jpegView.postInvalidate()
    }

    // ---- H.264 通道（真实捕获源） ----

    /** screen-info 下发的流提示尺寸（Mac 实际编码尺寸），主线程调用。 */
    fun setH264Size(w: Int, h: Int) {
        synchronized(lock) {
            h264BufW = w
            h264BufH = h
        }
        applyH264Transform()
    }

    /** 收到 H.264 Annex-B 访问单元（IO 线程调用）。 */
    fun onH264Frame(au: ByteArray) {
        synchronized(lock) { countFrameLocked() }
        var d = decoder
        if (d == null || d.failed) {
            val surface = synchronized(lock) { h264Surface }
            if (surface == null) {
                // T72 防御（SurfaceFrameGate 缓存，surface 回调补交）：正常路径 init 即可见、
                // surface 先于订阅就绪；走到这里说明异常时序，强制转可见（触发 SurfaceTexture
                // 创建）并缓存最新 AU，任何帧不得无声丢弃。
                surfaceGate.offer(au)
                if (!warnedNoSurface) {
                    warnedNoSurface = true
                    AppLog.i("H264", "Surface 未就绪：转可见并缓存最新 AU 待补交")
                }
                post { h264View.visibility = View.VISIBLE }
                return
            }
            // 解码器异常后的重建必须等流内参数集；首次启动可直入（首帧自带 SPS）
            if (d != null && !H264Au.hasSps(au)) return
            synchronized(lock) {
                decoder?.stop()
                val nd = H264VideoDecoder { w, h -> onDecoderSize(w, h) }
                val hint = synchronized(lock) { h264BufW to h264BufH }
                nd.start(surface, hint.first, hint.second)
                decoder = nd
            }
            d = decoder
            AppLog.i("H264", "解码器重建")
        }
        d?.submit(au)
        if (!h264Active) showH264(true)
    }

    private fun onDecoderSize(w: Int, h: Int) {
        synchronized(lock) {
            h264BufW = w
            h264BufH = h
        }
        post { applyH264Transform() }
    }

    private fun showH264(active: Boolean) {
        h264Active = active
        post {
            h264View.visibility = if (active) View.VISIBLE else View.INVISIBLE
            jpegView.visibility = if (active) View.INVISIBLE else View.VISIBLE
            jpegView.invalidate()
            applyH264Transform()
        }
    }

    /** 按共享视口状态变换 H.264 层（fit×zoom 居中 + pan），主线程调用。 */
    private fun applyH264Transform() {
        val (bw, bh) = synchronized(lock) { h264BufW to h264BufH }
        if (bw < 2 || bh < 2 || h264View.width == 0 || h264View.height == 0) return
        val (z, px, py) = synchronized(lock) { Triple(zoom, panX, panY) }
        // T73：TextureView 先把缓冲拉伸铺满视图再套矩阵，参数由 H264Display 按轴撤销
        // 预拉伸计算（单测含与 MouseMapper 触控映射的往返交叉验证）
        val args = H264Display.transformArgs(h264View.width, h264View.height, bw, bh,
            z.toDouble(), px.toDouble(), py.toDouble()) ?: return
        val m = Matrix()
        m.setScale(args[0], args[1])
        m.postTranslate(args[2], args[3])
        h264View.setTransform(m)
    }

    // ---- 视口操作（接口与原 VideoView 一致） ----

    /** 当前帧像素尺寸（供坐标映射）：H.264 态取解码尺寸，否则取 JPEG 位图尺寸。 */
    fun imageSize(): Pair<Int, Int> = synchronized(lock) {
        if (h264Active) h264BufW to h264BufH
        else (bitmap?.width ?: 0) to (bitmap?.height ?: 0)
    }

    /** 以 focus 点为锚点设置目标缩放（1..5 倍）：放大/缩小过程中焦点下的画面点保持不动。 */
    fun applyZoom(targetZoom: Float, focusX: Float, focusY: Float) {
        val bufW: Int
        val bufH: Int
        synchronized(lock) {
            bufW = if (h264Active) h264BufW else (bitmap?.width ?: 0)
            bufH = if (h264Active) h264BufH else (bitmap?.height ?: 0)
            if (bufW < 2 || bufH < 2 || width == 0 || height == 0) {
                zoom = targetZoom.coerceIn(1f, 5f)
            } else {
                val fit = minOf(width.toFloat() / bufW, height.toFloat() / bufH)
                val oldScale = fit * zoom
                val newZoom = targetZoom.coerceIn(1f, 5f)
                val dxOld = (width - bufW * oldScale) / 2f + panX
                val dyOld = (height - bufH * oldScale) / 2f + panY
                val imgX = (focusX - dxOld) / oldScale
                val imgY = (focusY - dyOld) / oldScale
                zoom = newZoom
                panX = MouseMapper.anchoredPan(
                    width.toDouble(), bufW.toDouble(), (bufW * fit).toDouble(), zoom.toDouble(),
                    focusX.toDouble(), imgX.toDouble()).toFloat()
                panY = MouseMapper.anchoredPan(
                    height.toDouble(), bufH.toDouble(), (bufH * fit).toDouble(), zoom.toDouble(),
                    focusY.toDouble(), imgY.toDouble()).toFloat()
            }
        }
        postInvalidate()
        applyH264Transform()
    }

    /** 平移增量（px），越界自动钳制（放大不足/未放大时锁居中）。 */
    fun panBy(dx: Float, dy: Float) {
        val bufW: Int
        val bufH: Int
        synchronized(lock) {
            bufW = if (h264Active) h264BufW else (bitmap?.width ?: 0)
            bufH = if (h264Active) h264BufH else (bitmap?.height ?: 0)
            if (bufW < 2 || bufH < 2 || width == 0 || height == 0) return
            val fit = minOf(width.toFloat() / bufW, height.toFloat() / bufH)
            panX = MouseMapper.clampPan(width.toDouble(), (bufW * fit).toDouble(),
                zoom.toDouble(), (panX + dx).toDouble()).toFloat()
            panY = MouseMapper.clampPan(height.toDouble(), (bufH * fit).toDouble(),
                zoom.toDouble(), (panY + dy).toDouble()).toFloat()
        }
        postInvalidate()
        applyH264Transform()
    }

    /** 复位到无缩放居中状态（还原按钮）。 */
    fun resetView() {
        synchronized(lock) {
            zoom = 1f
            panX = 0f
            panY = 0f
        }
        postInvalidate()
        applyH264Transform()
    }

    /** 清空画面并停掉解码器（断开时调用）；SurfaceTexture 保留供重连复用。 */
    fun clear() {
        synchronized(lock) {
            bitmap?.recycle()
            bitmap = null
            decoder?.stop()
            decoder = null
        }
        if (h264Active) showH264(false)
        jpegView.postInvalidate()
    }

    private fun countFrameLocked() {
        frameCount++
        val now = System.currentTimeMillis()
        if (now - lastFpsAt >= 1000) {
            lastFps = frameCount
            frameCount = 0
            lastFpsAt = now
        }
    }

    /** JPEG 绘制层：后台解码 JPEG → 主线程绘制，视口变换读容器状态。 */
    private inner class JpegLayer(context: Context) : View(context) {
        override fun onDraw(canvas: Canvas) {
            // 绘制全程持锁：防止 onJpegFrame 里 recycle 上一帧时 onDraw 正在绘制该帧
            synchronized(lock) {
                canvas.drawColor(Color.BLACK)
                val bmp = bitmap ?: run {
                    canvas.drawText(context.getString(R.string.waiting_screen),
                                    width / 2f, height / 2f, hintPaint)
                    return
                }
                val fit = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
                val scale = fit * zoom
                val drawW = bmp.width * scale
                val drawH = bmp.height * scale
                val dx = (width - drawW) / 2f + panX
                val dy = (height - drawH) / 2f + panY
                canvas.drawBitmap(bmp, null, RectF(dx, dy, dx + drawW, dy + drawH), paint)
            }
        }
    }
}
