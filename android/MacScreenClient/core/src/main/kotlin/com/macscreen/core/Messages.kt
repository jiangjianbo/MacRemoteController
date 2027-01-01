package com.macscreen.core

import org.json.JSONObject

/** 窗口信息（Mac 端下发的 windows 事件元素）。 */
data class WindowInfo(
    val id: Long,
    val title: String,
    val appName: String,
    val x: Double, val y: Double, val w: Double, val h: Double,
    val onScreen: Boolean,
) {
    companion object {
        fun fromJson(o: JSONObject): WindowInfo = WindowInfo(
            id = o.optLong("id", -1),
            title = o.optString("title", ""),
            appName = o.optString("appName", ""),
            x = o.optDouble("x", 0.0), y = o.optDouble("y", 0.0),
            w = o.optDouble("w", 0.0), h = o.optDouble("h", 0.0),
            onScreen = o.optBoolean("onScreen", true),
        )
    }
}

/** 屏幕信息（screen-info 事件）。 */
data class ScreenInfo(
    val widthPts: Double, val heightPts: Double,
    val pixelWidth: Int, val pixelHeight: Int,
    val fps: Int, val quality: Double, val maxWidth: Int,
    val mock: Boolean,
) {
    companion object {
        fun fromJson(o: JSONObject): ScreenInfo = ScreenInfo(
            widthPts = o.optDouble("width", 0.0), heightPts = o.optDouble("height", 0.0),
            pixelWidth = o.optInt("pixelWidth", 0), pixelHeight = o.optInt("pixelHeight", 0),
            fps = o.optInt("fps", 0), quality = o.optDouble("quality", 0.0),
            maxWidth = o.optInt("maxWidth", 0), mock = o.optBoolean("mock", false),
        )
    }
}

/** Mac 端响应（JSON 控制事件）。 */
sealed class ServerResponse {
    abstract val op: String
    /** 请求 id 回带。 */
    var requestId: Any? = null

    data class HelloAck(
        val ok: Boolean, val protocolVersion: Int,
        val serverName: String, val mock: Boolean,
        /** 配对签发的专用令牌（T43，免扫码直连用；老 Mac 端为 null）。 */
        val deviceToken: String? = null,
        /** Mac 型号（T43，手机列表展示用）。 */
        val macModel: String? = null,
        /** 电脑上有可下载的新版客户端 APK（T46 更新提示；老 Mac 端/无更新信息为 null）。 */
        val apkVersion: String? = null,
        val apkCode: Int? = null,
        /** 文件分享服务端口（debug Mac；据此 GET http://<Mac>:<port>/file 下载 APK）。 */
        val apkPort: Int? = null,
        /** APK 绝对下载地址（T80 release Mac 从 GitHub 最新 Release 下发）。 */
        val apkUrl: String? = null,
    ) : ServerResponse() { override val op get() = "hello-ack" }

    data class Error(val code: String, val message: String) : ServerResponse() { override val op get() = "error" }

    class Pong : ServerResponse() { override val op get() = "pong" }

    data class Status(val fields: JSONObject) : ServerResponse() { override val op get() = "status" }

    data class Windows(val list: List<WindowInfo>) : ServerResponse() { override val op get() = "windows" }

    data class ScreenInfoEvent(val info: ScreenInfo) : ServerResponse() { override val op get() = "screen-info" }

    data class CaptureState(val enabled: Boolean, val permission: Boolean, val mock: Boolean) :
        ServerResponse() { override val op get() = "capture-state" }

    data class Ok(val action: String, val echo: JSONObject) : ServerResponse() { override val op get() = "ok" }

    data class Unknown(override val op: String, val fields: JSONObject) : ServerResponse()

    companion object {
        fun parse(bytes: ByteArray): ServerResponse {
            val obj = JSONObject(String(bytes, Charsets.UTF_8))
            return parse(obj)
        }

        fun parse(obj: JSONObject): ServerResponse {
            val op = obj.optString("op", "")
            val resp = when (op) {
                "hello-ack" -> HelloAck(
                    ok = obj.optBoolean("ok", false),
                    protocolVersion = obj.optInt("protocol", 0),
                    serverName = obj.optString("serverName", ""),
                    mock = obj.optBoolean("mock", false),
                    deviceToken = obj.optString("deviceToken", "").ifEmpty { null },
                    macModel = obj.optString("macModel", "").ifEmpty { null },
                    apkVersion = obj.optString("apkVersion", "").ifEmpty { null },
                    apkCode = obj.optInt("apkCode", 0).takeIf { it > 0 },
                    apkPort = obj.optInt("apkPort", 0).takeIf { it > 0 },
                    apkUrl = obj.optString("apkUrl", "").ifEmpty { null },
                )
                "error" -> Error(obj.optString("code", ""), obj.optString("message", ""))
                "pong" -> Pong()
                "status" -> Status(obj)
                "windows" -> {
                    val arr = obj.optJSONArray("list") ?: org.json.JSONArray()
                    Windows((0 until arr.length()).map { WindowInfo.fromJson(arr.getJSONObject(it)) })
                }
                "screen-info" -> ScreenInfoEvent(ScreenInfo.fromJson(obj))
                "capture-state" -> CaptureState(
                    obj.optBoolean("enabled", false),
                    obj.optBoolean("permission", false),
                    obj.optBoolean("mock", false),
                )
                "ok" -> Ok(obj.optString("action", ""), obj.optJSONObject("echo") ?: JSONObject())
                else -> Unknown(op, obj)
            }
            if (obj.has("id")) resp.requestId = obj.get("id")
            return resp
        }
    }
}

/** 请求构造器（手机 → Mac）。 */
object Requests {
    /**
     * hello 握手（T43 设备记忆）。
     * - token：扫码配对拿到的全局令牌（首次配对路径）；deviceToken 直连路径可不传。
     * - deviceId：手机安装级稳定 UUID（Mac 端目录主键）；deviceToken：配对时签发的
     *   专用令牌（保存后免扫码直连）；model：手机型号；osVersion：系统版本
     *   （如 "Android 15"，T51 握手上报，Mac 列表展示）。
     */
    fun hello(token: String? = null, deviceName: String,
              deviceId: String? = null, deviceToken: String? = null,
              model: String? = null, osVersion: String? = null): ByteArray {
        val o = JSONObject().put("op", "hello")
        if (!token.isNullOrEmpty()) o.put("token", token)
        o.put("deviceName", deviceName)
        if (!deviceId.isNullOrEmpty()) o.put("deviceId", deviceId)
        if (!deviceToken.isNullOrEmpty()) o.put("deviceToken", deviceToken)
        if (!model.isNullOrEmpty()) o.put("model", model)
        if (!osVersion.isNullOrEmpty()) o.put("osVersion", osVersion)
        return o.toString().toByteArray()
    }

    fun ping(): ByteArray = JSONObject().put("op", "ping").toString().toByteArray()

    fun getStatus(): ByteArray = JSONObject().put("op", "get-status").toString().toByteArray()

    /**
     * 订阅视频帧。
     * @param active 画面是否在前台活跃：退后台传 false（不退订！Mac 降到 1fps 保活，
     *               回前台免重连）；默认 true。
     * @param viewportW 手机视口宽度 px：Mac 按 min(设置 maxWidth, 视口) 缩放省带宽。
     */
    fun subscribe(video: Boolean, active: Boolean = true, viewportW: Int? = null): ByteArray {
        val o = JSONObject().put("op", "subscribe").put("video", video)
        if (!active) o.put("active", false)
        if (viewportW != null && viewportW > 0) o.put("viewportW", viewportW)
        return o.toString().toByteArray()
    }

    fun setCapture(enabled: Boolean? = null, fps: Int? = null, quality: Double? = null, maxWidth: Int? = null): ByteArray {
        val o = JSONObject().put("op", "set-capture")
        enabled?.let { o.put("enabled", it) }
        fps?.let { o.put("fps", it) }
        quality?.let { o.put("quality", it) }
        maxWidth?.let { o.put("maxWidth", it) }
        return o.toString().toByteArray()
    }

    fun listWindows(): ByteArray = JSONObject().put("op", "list-windows").toString().toByteArray()

    fun activateWindow(windowId: Long): ByteArray =
        JSONObject().put("op", "activate-window").put("windowId", windowId).toString().toByteArray()

    /**
     * 鼠标指令。T87：`noAck=true` 时携带 `no-ack:true`，Mac 成功注入不回 ok（连续拖动省回执），
     * 失败仍回 error；缺省 false 不写字段，保持与老 Mac 端兼容。
     */
    fun mouse(action: String, nx: Double, ny: Double, noAck: Boolean = false): ByteArray {
        val o = JSONObject().put("op", "mouse").put("action", action)
            .put("x", nx).put("y", ny)
        if (noAck) o.put("no-ack", true)
        return o.toString().toByteArray()
    }

    /** 滚轮增量指令；`noAck` 语义同 [mouse]。 */
    fun scroll(dx: Double, dy: Double, noAck: Boolean = false): ByteArray {
        val o = JSONObject().put("op", "scroll").put("dx", dx).put("dy", dy)
        if (noAck) o.put("no-ack", true)
        return o.toString().toByteArray()
    }

    fun typeText(text: String, submit: Boolean = false): ByteArray =
        JSONObject().put("op", "type-text").put("text", text).put("submit", submit).toString().toByteArray()

    fun pressKey(key: String, modifiers: List<String> = emptyList()): ByteArray =
        JSONObject().put("op", "press-key").put("key", key)
            .put("modifiers", org.json.JSONArray(modifiers)).toString().toByteArray()

    /**
     * 调试日志上报（T55，debug 包默认开启）：text 为批量日志文本（多行，一段会话日志的
     * 增量）；Mac 端按设备追加落盘 logs/phone-logs/，超限轮转。须在 hello 鉴权后发送。
     */
    fun uploadLog(text: String): ByteArray =
        JSONObject().put("op", "upload-log").put("text", text).toString().toByteArray()
}

/** macscreen://connect 二维码内容解析。 */
object PairingUri {
    data class Info(val host: String, val port: Int, val token: String, val name: String,
                    /** T44 握手加密密钥（64 hex，QR 带外下发）。 */
                    val pairKey: String = "")

    /** 解析 macscreen://connect?host=..&port=..&token=..&name=..&k=..；非法返回 null。 */
    fun parse(content: String): Info? {
        if (!content.startsWith("macscreen://connect?")) return null
        val query = content.substringAfter("?")
        val params = query.split("&")
            .mapNotNull {
                val idx = it.indexOf('=')
                if (idx <= 0) null else
                    java.net.URLDecoder.decode(it.substring(0, idx), "UTF-8") to
                    java.net.URLDecoder.decode(it.substring(idx + 1), "UTF-8")
            }
            .toMap()
        val host = params["host"] ?: return null
        val port = params["port"]?.toIntOrNull() ?: return null
        val token = params["token"] ?: return null
        return Info(host, port, token, params["name"] ?: "Mac", params["k"] ?: "")
    }
}
