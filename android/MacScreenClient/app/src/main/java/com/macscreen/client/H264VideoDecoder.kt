package com.macscreen.client

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import com.macscreen.core.H264Au
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MediaCodec 硬件 H.264 解码器（T64）：Mac 端 VideoToolbox 输出的 Annex-B 访问单元
 * → 硬解 → Surface 直渲（零拷贝，不经内存 Bitmap）。
 * Mac 端在首个访问单元与每个关键帧前内嵌 SPS/PPS，解码器直接从流内拾取参数集，
 * 无需单独喂 csd；解码异常（流错位/尺寸剧变）置 failed，调用方等下一个带 SPS 的
 * 访问单元时重建（关键帧间隔 2s，恢复窗口有界）。
 */
class H264VideoDecoder(private val onSizeChanged: (w: Int, h: Int) -> Unit) {

    private var codec: MediaCodec? = null
    private var drainThread: Thread? = null
    private val running = AtomicBoolean(false)

    /** 解码异常标志；重建需等待流内参数集（hasSps 的访问单元）。 */
    @Volatile var failed = false
        private set

    private var ptsBaseUs = -1L

    /** 在 [surface] 上启动；width/height 为流提示尺寸（screen-info），格式占位用，
     *  实际尺寸以输出 format-change 为准。重复调用幂等。 */
    @Synchronized
    fun start(surface: Surface, width: Int, height: Int) {
        if (running.get()) return
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
            // 实时投屏优先低延迟
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, surface, null, 0)
            codec.start()
            this.codec = codec
            ptsBaseUs = -1L
            failed = false
            running.set(true)
            drainLoop()
            AppLog.i("H264", "解码器已启动（提示 ${w}x${h}）")
        } catch (t: Throwable) {
            AppLog.e("H264", "解码器启动失败：${t.message}")
            releaseCodec()
        }
    }

    private fun drainLoop() {
        drainThread = Thread {
            val info = MediaCodec.BufferInfo()
            while (running.get()) {
                val c = codec ?: break
                try {
                    when (val idx = c.dequeueOutputBuffer(info, 10_000)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = c.outputFormat
                            val w = f.getInteger(MediaFormat.KEY_WIDTH)
                            val h = f.getInteger(MediaFormat.KEY_HEIGHT)
                            AppLog.i("H264", "解码输出 ${w}x${h}")
                            onSizeChanged(w, h)
                        }
                        MediaCodec.INFO_TRY_AGAIN_LATER, MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> {}
                        else -> if (idx >= 0) {
                            // true = 渲染到 Surface
                            c.releaseOutputBuffer(idx, true)
                        }
                    }
                } catch (t: Throwable) {
                    AppLog.e("H264", "解码异常，等待重建：${t.message}")
                    failed = true
                    running.set(false)
                    break
                }
            }
        }.also { it.isDaemon = true; it.name = "h264-drain"; it.start() }
    }

    /** 提交一个 Annex-B 访问单元（IO 线程可调）。未启动/已失败则丢弃；
     *  输入缓冲拿不到（拥塞）时丢帧——实时流丢帧即最新帧，无需排队。 */
    @Synchronized
    fun submit(accessUnit: ByteArray) {
        if (!running.get()) return
        val c = codec ?: return
        try {
            val idx = c.dequeueInputBuffer(10_000)
            if (idx < 0) return
            val buf = c.getInputBuffer(idx) ?: return
            buf.clear()
            buf.put(accessUnit)
            // Mac 帧不带时间戳；用本机单调时钟，无 B 帧（顺序=渲染顺序），等距即可
            val nowUs = System.nanoTime() / 1000
            if (ptsBaseUs < 0) ptsBaseUs = nowUs
            val flags = if (H264Au.isIDR(accessUnit)) MediaCodec.BUFFER_FLAG_SYNC_FRAME else 0
            c.queueInputBuffer(idx, 0, accessUnit.size, nowUs - ptsBaseUs, flags)
        } catch (t: Throwable) {
            AppLog.e("H264", "提交失败：${t.message}")
        }
    }

    /** 停止并释放（幂等）。 */
    @Synchronized
    fun stop() {
        running.set(false)
        drainThread?.let { try { it.join(500) } catch (_: InterruptedException) {} }
        drainThread = null
        releaseCodec()
    }

    private fun releaseCodec() {
        try { codec?.stop() } catch (_: Throwable) {}
        try { codec?.release() } catch (_: Throwable) {}
        codec = null
    }
}
