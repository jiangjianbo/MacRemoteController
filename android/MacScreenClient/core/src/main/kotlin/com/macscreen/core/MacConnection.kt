package com.macscreen.core

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** 传输抽象（测试用管道流注入）。 */
interface Transport {
    fun open(host: String, port: Int, timeoutMs: Int)
    /** 阻塞读；返回字节数，0 表示超时无数据（连接仍存活），-1 表示流结束。 */
    fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int
    fun write(bytes: ByteArray)
    fun close()
    val remoteAddress: String?
}

/** 真实 TCP 实现。 */
class SocketTransport : Transport {
    private var socket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null

    override val remoteAddress: String?
        get() = socket?.remoteSocketAddress?.toString()

    override fun open(host: String, port: Int, timeoutMs: Int) {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), timeoutMs)
        socket = s
        input = s.getInputStream()
        output = s.getOutputStream()
    }

    override fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
        val s = socket ?: return -1
        return try {
            s.soTimeout = timeoutMs.coerceAtLeast(1)
            input?.read(buf, off, len) ?: -1
        } catch (e: java.net.SocketTimeoutException) {
            0
        } catch (e: IOException) {
            -1
        }
    }

    override fun write(bytes: ByteArray) {
        output?.let {
            it.write(bytes)
            it.flush()
        }
    }

    override fun close() {
        try { socket?.close() } catch (_: IOException) {}
        socket = null
    }
}

/**
 * 连接/握手失败的错误码（T62）：UI 侧据此本地化提示；异常 message 仍是中文，仅供日志。
 * 手机端按码映射文案，新增码需同步补 strings。
 */
enum class ConnectError {
    ALREADY_CONNECTED, PAIR_KEY_MISSING, PAIR_KEY_INVALID, ACK_DECRYPT_FAILED,
    AUTH_REJECTED, HANDSHAKE_TIMEOUT, NOT_CONNECTED,
}

/**
 * 连接失败异常：[code] 供 UI 本地化；[remoteCode] 是 Mac 端 error 事件带回的错误码
 * （如 "auth"），握手被服务端显式拒绝时才有值。
 */
class MacConnectException(
    val code: ConnectError,
    message: String,
    val remoteCode: String? = null,
) : IOException(message)

/** 读线程结束原因（T62 结构化，供 UI 本地化）；[detail] 为技术细节（异常消息等）。 */
data class CloseReason(val code: String, val detail: String? = null) {
    companion object {
        /** 对端关闭 / 本端 close() / 流结束。 */
        const val PEER_CLOSED = "peer-closed"
        /** 底层读抛异常。 */
        const val READ_ERROR = "read-error"
        /** 帧 / JSON 处理过程抛异常。 */
        const val PROCESS_ERROR = "process-error"
    }
}

/** 连接监听器。 */
interface MacConnectionListener {
    /** 已鉴权握手完成。 */
    fun onHelloAck(ack: ServerResponse.HelloAck)
    /** 收到屏幕信息。 */
    fun onScreenInfo(info: ScreenInfo)
    /** 收到 JPEG 帧（Mock 捕获源）。 */
    fun onFrame(jpeg: ByteArray)
    /** 收到 H.264 Annex-B 访问单元（真实捕获源，MediaCodec 逐 AU 送解码）。默认忽略。 */
    fun onH264Frame(accessUnit: ByteArray) {}
    /** 收到其他 JSON 事件。 */
    fun onEvent(response: ServerResponse)
    /** 连接断开；reason 为 null 表示原因未知。 */
    fun onClosed(reason: CloseReason?)
}

/**
 * 手机端连接客户端：读线程 + 帧解码 + 事件分发。
 * 握手（hello/鉴权）为同步阻塞，业务事件回调在 IO 线程。
 */
class MacConnection(private val transport: Transport) {

    @Volatile var connected = false
        private set

    private var reader: Thread? = null
    private val decoder = FrameDecoder()
    private val lock = Object()
    // 发送可能来自多个线程（握手线程、App 的发送线程池），加锁保证整帧原子写出
    private val writeLock = Object()

    /** 阻塞连接并完成 hello 鉴权。失败抛 [MacConnectException]（见 [ConnectError]）。 */
    fun connect(host: String, port: Int, token: String, deviceName: String,
                listener: MacConnectionListener, timeoutMs: Int = 5000,
                deviceId: String? = null, deviceToken: String? = null,
                model: String? = null, osVersion: String? = null,
                pairKey: String? = null): ServerResponse.HelloAck {
        synchronized(lock) {
            if (connected) throw MacConnectException(ConnectError.ALREADY_CONNECTED, "已连接")
            val inner = Requests.hello(token = token, deviceName = deviceName,
                                       deviceId = deviceId, deviceToken = deviceToken,
                                       model = model, osVersion = osVersion)
            // T44：hello 一律加密信封（无 pairKey 直接失败——密钥只能来自扫码配对）
            val pk = pairKey
                ?: throw MacConnectException(ConnectError.PAIR_KEY_MISSING, "缺少配对密钥，请扫码配对")
            val envelope = HelloCipher.seal(JSONObject(String(inner)), pk)
                ?: throw MacConnectException(ConnectError.PAIR_KEY_INVALID, "配对密钥无效（应为 64 位 hex），请重新扫码")
            transport.open(host, port, timeoutMs)
            transport.write(ProtocolFrame.json(envelope.toString().toByteArray()).encoded())

            // 同步等待 hello-ack / error / 断开（复用同一解码器，多余帧缓存）
            var ack: ServerResponse.HelloAck? = null
            val helloDeadline = System.currentTimeMillis() + timeoutMs
            while (ack == null && System.currentTimeMillis() < helloDeadline) {
                val budget = (helloDeadline - System.currentTimeMillis()).toInt().coerceIn(1, 250)
                val frames = readSomeFrames(budget)
                for (frame in frames) {
                    when (frame.kind) {
                        ProtocolFrame.Kind.JSON -> {
                            // T44：hello-ack 为信封，解密取内层再解析
                            val raw = JSONObject(String(frame.payload))
                            val payload: ByteArray =
                                if (HelloCipher.isEnvelope(raw)) {
                                    HelloCipher.open(raw, pk)?.toString()?.toByteArray()
                                        ?: throw MacConnectException(ConnectError.ACK_DECRYPT_FAILED,
                                            "hello-ack 解密失败，配对密钥可能已轮换，请重新扫码")
                                } else {
                                    frame.payload
                                }
                            when (val resp = ServerResponse.parse(payload)) {
                            is ServerResponse.HelloAck -> {
                                if (resp.ok) ack = resp
                                else throw MacConnectException(ConnectError.AUTH_REJECTED, "鉴权失败：服务器拒绝 hello")
                            }
                            is ServerResponse.Error -> {
                                transport.close()
                                throw MacConnectException(ConnectError.AUTH_REJECTED,
                                    "鉴权失败：${resp.code} ${resp.message}", remoteCode = resp.code)
                            }
                            else -> { /* 握手期间的其他事件，握手完成后交给回调 */ }
                            }
                        }
                        ProtocolFrame.Kind.JPEG, ProtocolFrame.Kind.H264 -> { /* 握手期间不应有帧，忽略 */ }
                    }
                    if (ack != null) break
                }
                if (frames.isEmpty()) Thread.sleep(5)  // 避免忙转
            }
            val helloAck = ack ?: run {
                transport.close()
                throw MacConnectException(ConnectError.HANDSHAKE_TIMEOUT, "握手超时")
            }
            connected = true
            startReader(listener)
            return helloAck
        }
    }

    private fun readSomeFrames(timeoutMs: Int): List<ProtocolFrame> {
        val buf = ByteArray(16 * 1024)
        val n = try {
            transport.read(buf, 0, buf.size, timeoutMs)
        } catch (e: Exception) {
            -1
        }
        return if (n > 0) decoder.feed(buf, 0, n) else emptyList()
    }

    private fun startReader(listener: MacConnectionListener) {
        reader = Thread {
            val buf = ByteArray(32 * 1024)
            var closeReason = CloseReason(CloseReason.PEER_CLOSED)
            while (connected) {
                val n = try {
                    transport.read(buf, 0, buf.size, 15000)
                } catch (e: Exception) {
                    null
                }
                if (n == null) {
                    closeReason = CloseReason(CloseReason.READ_ERROR)
                    break
                }
                if (n < 0) break
                // n == 0：空闲超时，连接仍存活，继续等下一批数据
                // 解析/回调异常不允许杀死进程：转为优雅断开
                try {
                    for (frame in decoder.feed(buf, 0, n)) {
                        when (frame.kind) {
                            ProtocolFrame.Kind.JPEG -> listener.onFrame(frame.payload)
                            ProtocolFrame.Kind.H264 -> listener.onH264Frame(frame.payload)
                            ProtocolFrame.Kind.JSON -> {
                                when (val resp = ServerResponse.parse(frame.payload)) {
                                    is ServerResponse.HelloAck -> listener.onHelloAck(resp)
                                    is ServerResponse.ScreenInfoEvent -> listener.onScreenInfo(resp.info)
                                    else -> listener.onEvent(resp)
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    closeReason = CloseReason(CloseReason.PROCESS_ERROR, t.message)
                    break
                }
            }
            connected = false
            transport.close()
            try {
                listener.onClosed(closeReason)
            } catch (_: Throwable) {}
        }.also { it.name = "macscreen-reader"; it.isDaemon = true; it.start() }
    }

    /** 发送 JSON 请求（线程安全：加锁保证整帧不被并发写交错）。 */
    fun send(requestBytes: ByteArray) {
        if (!connected) throw MacConnectException(ConnectError.NOT_CONNECTED, "未连接")
        val frame = ProtocolFrame.json(requestBytes).encoded()
        synchronized(writeLock) { transport.write(frame) }
    }

    /**
     * 批量发送多条 JSON 请求（T87）：按顺序编码为多个帧后一次写出，减少系统调用与锁竞争。
     * 与 [send] 共用写锁，不与其他线程的写入交错。
     */
    fun sendBatch(requests: List<ByteArray>) {
        if (requests.isEmpty()) return
        if (!connected) throw MacConnectException(ConnectError.NOT_CONNECTED, "未连接")
        val out = java.io.ByteArrayOutputStream()
        for (req in requests) {
            val frame = ProtocolFrame.json(req).encoded()
            out.write(frame, 0, frame.size)
        }
        synchronized(writeLock) { transport.write(out.toByteArray()) }
    }

    fun close() {
        connected = false
        transport.close()
    }
}
