package com.macscreen.client

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.macscreen.core.voice.VoiceRecognizer
import com.macscreen.core.voice.WavEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 流式语音适配器（T65）：应用侧 AudioRecord 采音，经 ParcelFileDescriptor 管道以
 * EXTRA_AUDIO_SOURCE 喂给识别服务，引擎不再自己开麦：
 *  - 没有引擎弹窗、没有 MiBrain 5 秒收音窗口（T60/T61 的倒计时引导不再需要）；
 *  - 引擎进程无需前台（T60 §12.1 的 HyperOS 麦克风墙不经过——麦克风由本应用打开）；
 *  - 官方契约（API 33 RecognizerIntent）：带 EXTRA_SEGMENTED_SESSION 时「会话仅在
 *    音频流关闭时结束」→ 时长决定权在本应用（写端关闭/用户点停/180 秒上限），
 *    长语音不再被 MiBrain recv_timeout=5 截断。
 *
 * 边界（官方文档明示）：extra 未设置或识别器不支持该特性时，识别器会「自己打开
 * 麦克风」——在小米上即服务式路径的权限墙（onError=INSUFFICIENT_PERMISSIONS）。
 * 因此写端关闭前的任何无结果错误都触发自动回退：用 fallbackFactory 重建
 * 界面式 → 服务式适配器重跑本次会话，对调用方完全透明（行为不劣化于 T60）。
 *
 * 仅 API 33+ 可用（常量与分段回调均为 API 33 引入）；tryCreate 在低版本返回 null，
 * 工厂走原链路。上限 180 秒（与云端/本地大模型录音上限一致），到点自动收尾。
 */
class StreamingVoiceRecognizer private constructor(
    private val activity: Activity,
    private val config: SpeechRecognitionConfig,
    private val component: ComponentName,
) : VoiceRecognizer {

    /** 回退适配器工厂：由工厂链注入（界面式 → 服务式）；流式早期失败时重跑会话。 */
    var fallbackFactory: (() -> VoiceRecognizer?)? = null

    /**
     * T76：流式被引擎拒绝而回退时的通知，参数=回退后是否为界面式弹窗路径。
     * 调用方（投屏页）据此把覆盖层提示从「可长段连续说话」切换成回退适配器的真实形态，
     * 否则提示许诺了长语音、实际会话落在引擎弹窗的 5 秒硬限里，用户被误导。
     */
    var onFallback: ((popup: Boolean) -> Unit)? = null

    /** 回退后实际干活的适配器（stop/destroy 转发，结果透传）。 */
    private var delegate: VoiceRecognizer? = null

    private var callback: ((String) -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var writeEnd: ParcelFileDescriptor? = null
    private var readEnd: ParcelFileDescriptor? = null
    private var startedAt = 0L
    private var delivered = false

    @Volatile private var stopped = false
    @Volatile private var writeClosed = false

    /** 分段结果累积与最新中间结果（仅取其一：分段优先，无分段时用中间结果）。 */
    private val segments = StringBuilder()
    private var lastPartial = ""

    /** 最近一次会话的结果性质：透传回退后界面式适配器的判定（供「说太久被截断」提示）。 */
    val lastOutcome: ActivityVoiceOutcome?
        get() = (delegate as? ActivityVoiceRecognizer)?.lastOutcome

    override fun start(onResult: (String) -> Unit) {
        callback = onResult
        startedAt = SystemClock.elapsedRealtime()
        val lang = config.languageTag.ifBlank { DEFAULT_LANGUAGE }
        AppLog.i(TAG, "流式识别：$component lang=$lang 上限=${MAX_DURATION_MS / 1000}s")
        val pipe = ParcelFileDescriptor.createPipe()
        readEnd = pipe[0]
        writeEnd = pipe[1]
        val rec = try {
            SpeechRecognizer.createSpeechRecognizer(activity, component)
        } catch (e: Exception) {
            AppLog.w(TAG, "创建识别器失败：${e.message}")
            cleanup()
            switchToFallback("create-fail:${e.message}")
            return
        }
        recognizer = rec
        rec.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            component = this@StreamingVoiceRecognizer.component
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // T88：本地识别模型模式（preferOffline=true）离线优先——Google 语音服务接喂音
            // 但其云端在大陆网络不可达（T76 实验 B）；装了离线包的语言走本机识别，
            // 不受 recv_timeout=5 类云端会话限制，是小米设备长语音的可用路径。
            if (config.preferOffline == true) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, WavEncoder.SAMPLE_RATE)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            // 分段会话模式：会话仅在音频关闭时结束（时长由本应用控制），分段回传长听写
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        }
        rec.startListening(intent)
        startWriter(pipe[1])
        // 会话上限：到点自动收尾（置停止位 → 写线程关写端 → 引擎回结果）
        handler.postDelayed({
            if (!delivered && delegate == null) {
                AppLog.i(TAG, "达到 ${MAX_DURATION_MS / 1000} 秒上限，自动收尾")
                stop()
            }
        }, MAX_DURATION_MS)
    }

    /** 用户点停：置停止位即可，写线程退出循环并关闭写端（EOF），引擎据此收尾回结果。 */
    override fun stop() {
        if (delegate != null) {
            delegate!!.stop()
            return
        }
        stopped = true
        // 兜底：收尾后引擎一直不回调也不能把界面卡死（调用方 8 秒看门狗之外的内部保险）
        handler.postDelayed({
            if (!delivered && delegate == null) {
                AppLog.w(TAG, "收尾后无回调，按已积累文本/空结果返回")
                deliver(accumulated())
            }
        }, POST_STOP_GUARD_MS)
    }

    override fun destroy() {
        delegate?.destroy()
        delegate = null
        cleanup()
    }

    /** 应用侧采音写入管道：写端由本线程持有，退出循环时关闭 = 结束会话信号。 */
    private fun startWriter(pipeWriteEnd: ParcelFileDescriptor) {
        // T88 实验钩子（仅 debug 构建）：files/voice-test.wav 存在时改从该 WAV 文件喂音，
        // 用于 adb 驱动的真机自动化验证（无需人声）；正式使用不会命中。
        val wav = debugWavFile()
        if (wav != null) {
            AppLog.i(TAG, "实验：从 WAV 文件喂音 ${wav.name} (${wav.length()}B)")
            streamWavIntoPipe(wav, pipeWriteEnd)
            return
        }
        val minBuf = AudioRecord.getMinBufferSize(
            WavEncoder.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val audio = if (minBuf > 0) AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, WavEncoder.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, 16384),
        ) else null
        if (audio == null || audio.state != AudioRecord.STATE_INITIALIZED) {
            AppLog.w(TAG, "AudioRecord 初始化失败（state=${audio?.state ?: -1}）")
            audio?.release()
            stopped = true
            writeClosed = true
            try { pipeWriteEnd.close() } catch (_: Exception) {}
            switchToFallback("audio-record-init-fail")
            return
        }
        Thread {
            val out = ParcelFileDescriptor.AutoCloseOutputStream(pipeWriteEnd)
            try {
                val buffer = ShortArray(3200)   // 100ms @16kHz
                audio.startRecording()
                while (!stopped) {
                    val n = audio.read(buffer, 0, buffer.size)
                    if (n > 0) {
                        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until n) bb.putShort(buffer[i])
                        out.write(bb.array())
                    }
                }
                audio.stop()
            } catch (e: Exception) {
                AppLog.w(TAG, "管道写入结束：${e.message}")
            } finally {
                try { audio.release() } catch (_: Exception) {}
                try { out.close() } catch (_: Exception) {}   // 关写端 = EOF = 引擎收尾
                writeClosed = true
            }
        }.also { it.start() }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {
            firstText(partialResults)?.let { if (it.isNotBlank()) lastPartial = it }
        }
        override fun onSegmentResults(segmentResults: Bundle) {
            firstText(segmentResults)?.let { if (it.isNotBlank()) segments.append(it) }
        }
        override fun onEndOfSegmentedSession() {
            deliver(accumulated())
        }
        override fun onResults(results: Bundle?) {
            val best = firstText(results)
            deliver(if (best.isNullOrBlank()) accumulated() else best)
        }
        override fun onError(code: Int) {
            if (delivered) return
            val acc = accumulated()
            if (acc.isNotBlank()) {
                deliver(acc)
                return
            }
            if (writeClosed) {
                // 已正常收尾仍无结果 = 无有效语音，按空结果返回（同取消语义）
                deliver("")
                return
            }
            // 写端未关就报错且无任何文本：引擎不支持喂音/拒绝会话（如自开麦撞权限墙）
            // → 回退既有适配器重跑本次会话
            switchToFallback(errorName(code))
        }
        override fun onEvent(event: Int, params: Bundle?) {}
    }

    /** 自动回退：清理流式资源后用 fallbackFactory 重建适配器重跑本次会话。 */
    private fun switchToFallback(reason: String) {
        if (delegate != null) return
        AppLog.w(TAG, "流式识别不可用（$reason），回退既有适配器重跑本次会话")
        cleanup()
        val cb = callback ?: return
        val alt = fallbackFactory?.invoke()
        if (alt == null) {
            handler.post { cb("") }
            return
        }
        delegate = alt
        onFallback?.invoke(alt is ActivityVoiceRecognizer)
        alt.start(cb)
    }

    private fun accumulated(): String =
        (if (segments.isNotEmpty()) segments.toString() else lastPartial).trim()

    private fun deliver(text: String) {
        if (delivered) return
        delivered = true
        handler.removeCallbacksAndMessages(null)
        AppLog.i(TAG, "流式识别结果：text=${if (text.isBlank()) "-" else "\"$text\""} " +
            "耗时=${SystemClock.elapsedRealtime() - startedAt}ms")
        val cb = callback
        handler.post { cb?.invoke(text) }
    }

    /** 释放流式资源（幂等）：写线程靠 stopped 标志与写端关闭自行退出并释放 AudioRecord。 */
    private fun cleanup() {
        stopped = true
        handler.removeCallbacksAndMessages(null)
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        try { writeEnd?.close() } catch (_: Exception) {}
        try { readEnd?.close() } catch (_: Exception) {}
        writeEnd = null
        readEnd = null
    }

    /** T88 实验源：debug 构建且 files/voice-test.wav 存在时返回该文件（喂音后删除防重复触发）。 */
    private fun debugWavFile(): java.io.File? {
        if (!isDebugBuild()) return null
        val f = java.io.File(activity.filesDir, "voice-test.wav")
        if (!f.exists() || f.length() <= 44L) return null
        // 用后即删：同一段音频只喂一次，之后恢复真实麦克风路径
        return f
    }

    /** T88：16kHz/单声道/PCM16 WAV 文件 → 管道，100ms 块按实时节奏写入；EOF 关写端收尾。 */
    private fun streamWavIntoPipe(wav: java.io.File, pipeWriteEnd: ParcelFileDescriptor) {
        Thread {
            val out = ParcelFileDescriptor.AutoCloseOutputStream(pipeWriteEnd)
            try {
                java.io.DataInputStream(wav.inputStream().buffered()).use { din ->
                    // 跳过 44 字节标准 WAV 头（WavEncoder 产物），到 PCM 数据
                    val header = ByteArray(44)
                    din.readFully(header)
                    val block = ByteArray(6400)   // 100ms @16k 16bit mono
                    while (!stopped) {
                        var off = 0
                        while (off < block.size) {
                            val n = din.read(block, off, block.size - off)
                            if (n < 0) {
                                if (off == 0) return@use
                                // 文件尾不足整块：补零凑整后发出
                                java.util.Arrays.fill(block, off, block.size, 0.toByte())
                            } else off += n
                        }
                        out.write(block)
                        Thread.sleep(100)   // 实时节奏，引擎 VAD 按正常语速判定
                    }
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "WAV 喂音结束：${e.message}")
            } finally {
                try { out.close() } catch (_: Exception) {}   // 关写端 = EOF = 引擎收尾
                writeClosed = true
                wav.delete()
            }
        }.also { it.start() }
    }

    private fun isDebugBuild(): Boolean =
        (activity.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    companion object {
        private const val TAG = "StreamingVoice"
        private const val DEFAULT_LANGUAGE = "zh-CN"

        /** 单次会话上限：到点自动收尾（与云端/本地大模型录音上限一致）。 */
        private const val MAX_DURATION_MS = 180_000L

        /** 用户点停后引擎收尾的内部保险（调用方 8 秒看门狗之外的二级兜底）。 */
        private const val POST_STOP_GUARD_MS = 10_000L

        private val TEXT_KEYS = arrayOf(SpeechRecognizer.RESULTS_RECOGNITION, RecognizerIntent.EXTRA_RESULTS)

        private fun firstText(bundle: Bundle?): String? {
            if (bundle == null) return null
            for (key in TEXT_KEYS) {
                val list = bundle.getStringArrayList(key) ?: continue
                for (t in list) if (!t.isNullOrBlank()) return t
            }
            return null
        }

        private fun errorName(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network-timeout"
            SpeechRecognizer.ERROR_NETWORK -> "network"
            SpeechRecognizer.ERROR_AUDIO -> "audio"
            SpeechRecognizer.ERROR_NO_MATCH -> "no-match"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "busy"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "insufficient-permissions"
            else -> "code=$code"
        }

        /** 能否走流式：API 33+ 且引擎包可解析出 RecognitionService 组件；否则 null（走原链路）。 */
        fun tryCreate(activity: Activity, config: SpeechRecognitionConfig): StreamingVoiceRecognizer? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                AppLog.i(TAG, "API<33 无 EXTRA_AUDIO_SOURCE，跳过流式")
                return null
            }
            val pkg = config.enginePkg.ifBlank { XiaomiVoiceRecognizer.preferredEnginePkg(activity) }
            if (pkg.isNullOrBlank()) return null
            val cn = VoiceEngines.resolve(activity, pkg) ?: return null
            return StreamingVoiceRecognizer(activity, config, cn)
        }
    }
}
