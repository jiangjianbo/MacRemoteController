package com.macscreen.client

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import com.macscreen.core.H264Au
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MediaCodec 硬件 H.264 解码器（T64 / T86 优化）：Mac 端 VideoToolbox 输出的 Annex-B 访问单元
 * → 硬解 → Surface 直渲（零拷贝，不经内存 Bitmap）。
 * Mac 端在首个访问单元与每个关键帧前内嵌 SPS/PPS，解码器直接从流内拾取参数集，
 * 无需单独喂 csd；解码异常（流错位/尺寸剧变）置 failed，调用方等下一个带 SPS 的
 * 访问单元时重建（关键帧间隔 2s，恢复窗口有界）。
 *
 * T86 生命周期：输入/输出队列均使用非阻塞轮询（空闲短暂让出，不在持锁状态阻塞 10ms）；
 * stop() 先置停止标记并中断 drain 线程（不持锁 join，有限等待），最后再释放 codec，
 * 避免界面销毁/重建时被 10ms 轮询拖住，也避免持锁等待与 submit 互锁。
 */
class H264VideoDecoder(private val onSizeChanged: (w: Int, h: Int) -> Unit) {

    private val stateLock = Any()
    private var codec: MediaCodec? = null
    private var drainThread: Thread? = null
    private val running = AtomicBoolean(false)

    /** 解码异常标志；重建需等待流内参数集（hasSps 的访问单元）。 */
    @Volatile var failed = false
        private set

    private var ptsBaseUs = -1L

    /** 在 [surface] 上启动；width/height 为流提示尺寸（screen-info），格式占位用，
     *  实际尺寸以输出 format-change 为准。重复调用幂等。 */
    fun start(surface: Surface, width: Int, height: Int) {
        synchronized(stateLock) {
            if (running.get()) return
        }
        // 上一次失败/异常遗留的 codec 与线程先清理，避免泄漏
        stopQuietly()

        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        var created: MediaCodec? = null
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
            // 实时投屏优先低延迟
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            created = c
            c.configure(format, surface, null, 0)
            c.start()
            synchronized(stateLock) {
                if (running.get()) {
                    // 并发 start：后到者直接释放自己的临时 codec
                    releaseCodec(c)
                    return
                }
                codec = c
                created = null
                ptsBaseUs = -1L
                failed = false
                running.set(true)
                drainThread = Thread { drainLoop(c) }.also {
                    it.isDaemon = true
                    it.name = "h264-drain"
                    it.start()
                }
            }
            AppLog.i("H264", "解码器已启动（提示 ${w}x${h}）")
        } catch (t: Throwable) {
            AppLog.e("H264", "解码器启动失败：${t.message}")
            created?.let { releaseCodec(it) }
            synchronized(stateLock) {
                running.set(false)
                codec = null
                drainThread = null
            }
        }
    }

    private fun drainLoop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running.get()) {
            try {
                when (val idx = c.dequeueOutputBuffer(info, 0)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = c.outputFormat
                        val w = f.getInteger(MediaFormat.KEY_WIDTH)
                        val h = f.getInteger(MediaFormat.KEY_HEIGHT)
                        AppLog.i("H264", "解码输出 ${w}x${h}")
                        onSizeChanged(w, h)
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER,
                    MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> {
                        // 非阻塞轮询：空闲短暂让出 CPU（stop 时 interrupt 立即退出）
                        try {
                            Thread.sleep(2)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                    else -> if (idx >= 0) {
                        // true = 渲染到 Surface
                        c.releaseOutputBuffer(idx, true)
                    }
                }
            } catch (t: Throwable) {
                // stop() 主动释放 codec 时可能抛 IllegalStateException，不算解码故障
                if (!running.get()) break
                AppLog.e("H264", "解码异常，等待重建：${t.message}")
                failed = true
                running.set(false)
                break
            }
        }
    }

    /** 提交一个 Annex-B 访问单元（IO 线程可调）。未启动/已失败则丢弃；
     *  输入缓冲拿不到（拥塞）时丢帧——实时流丢帧即最新帧，无需排队。 */
    fun submit(accessUnit: ByteArray) {
        // isIDR 单趟无拷贝扫描放在锁外，减少持锁时间
        val flags = if (H264Au.isIDR(accessUnit)) MediaCodec.BUFFER_FLAG_SYNC_FRAME else 0
        synchronized(stateLock) {
            if (!running.get()) return
            val c = codec ?: return
            try {
                val idx = c.dequeueInputBuffer(0)
                if (idx < 0) return
                val buf = c.getInputBuffer(idx) ?: return
                buf.clear()
                buf.put(accessUnit)
                // Mac 帧不带时间戳；用本机单调时钟，无 B 帧（顺序=渲染顺序），等距即可
                val nowUs = System.nanoTime() / 1000
                if (ptsBaseUs < 0) ptsBaseUs = nowUs
                c.queueInputBuffer(idx, 0, accessUnit.size, nowUs - ptsBaseUs, flags)
            } catch (t: Throwable) {
                if (running.get()) AppLog.e("H264", "提交失败：${t.message}")
            }
        }
    }

    /** 停止并释放（幂等）。不持锁 join：先停线程再摘 codec，有限等待后释放。 */
    fun stop() {
        running.set(false)
        val t: Thread?
        synchronized(stateLock) {
            t = drainThread
            drainThread = null
        }
        t?.interrupt()
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(300)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        val c: MediaCodec?
        synchronized(stateLock) {
            c = codec
            codec = null
            ptsBaseUs = -1L
        }
        c?.let { releaseCodec(it) }
    }

    /** 启动前静默清理遗留 codec/线程（不改变 failed 语义由调用侧决定）。 */
    private fun stopQuietly() {
        val t: Thread?
        val c: MediaCodec?
        synchronized(stateLock) {
            if (codec == null && drainThread == null) return
            running.set(false)
            t = drainThread
            drainThread = null
            c = codec
            codec = null
        }
        t?.interrupt()
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.join(300)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        c?.let { releaseCodec(it) }
    }

    private fun releaseCodec(c: MediaCodec) {
        try { c.stop() } catch (_: Throwable) {}
        try { c.release() } catch (_: Throwable) {}
    }
}
