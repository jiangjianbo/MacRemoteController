package com.macscreen.core

import org.json.JSONObject
import kotlin.test.*

class MessagesTest {
    @Test
    fun parseHelloAck() {
        val json = """{"op":"hello-ack","ok":true,"protocol":1,"serverName":"TestMac","mock":true,"id":7}"""
        val resp = ServerResponse.parse(json.toByteArray(Charsets.UTF_8))
        assertTrue(resp is ServerResponse.HelloAck)
        assertTrue(resp.ok)
        assertEquals(1, resp.protocolVersion)
        assertEquals("TestMac", resp.serverName)
        // org.json 把无小数点的数字解析为 Integer，统一按数值比较
        assertEquals(7L, (resp.requestId as? Number)?.toLong())
    }

    @Test
    fun parseError() {
        val resp = ServerResponse.parse("""{"op":"error","code":"auth","message":"token 错误"}""".toByteArray())
        assertTrue(resp is ServerResponse.Error)
        assertEquals("auth", resp.code)
        assertEquals("token 错误", resp.message)
    }

    @Test
    fun parseWindows() {
        val json = """{"op":"windows","list":[
            {"id":1,"title":"终端","appName":"Terminal","x":0,"y":0,"w":800,"h":600,"onScreen":true},
            {"id":2,"title":"Notes","appName":"Notes","x":10,"y":20,"w":300,"h":200,"onScreen":false}]}"""
        val resp = ServerResponse.parse(json.toByteArray())
        assertTrue(resp is ServerResponse.Windows)
        assertEquals(2, resp.list.size)
        assertEquals("终端", resp.list[0].title)
        assertEquals(800.0, resp.list[0].w)
        assertFalse(resp.list[1].onScreen)
    }

    @Test
    fun parseScreenInfoAndCaptureState() {
        val si = ServerResponse.parse(
            """{"op":"screen-info","width":1440,"height":900,"pixelWidth":1280,"pixelHeight":800,
                "fps":12,"quality":0.6,"maxWidth":1280,"mock":true}""".toByteArray()
        ) as ServerResponse.ScreenInfoEvent
        assertEquals(1440.0, si.info.widthPts)
        assertEquals(12, si.info.fps)
        assertTrue(si.info.mock)

        val cs = ServerResponse.parse(
            """{"op":"capture-state","enabled":true,"permission":false,"mock":true}""".toByteArray()
        ) as ServerResponse.CaptureState
        assertTrue(cs.enabled)
        assertFalse(cs.permission)
    }

    @Test
    fun parseOkWithEcho() {
        val resp = ServerResponse.parse(
            """{"op":"ok","action":"type-text","echo":{"text":"你好","submit":true}}""".toByteArray()
        ) as ServerResponse.Ok
        assertEquals("type-text", resp.action)
        assertEquals("你好", resp.echo.getString("text"))
        assertTrue(resp.echo.getBoolean("submit"))
    }

    @Test
    fun parseUnknownOp() {
        val resp = ServerResponse.parse("""{"op":"future-op"}""".toByteArray())
        assertTrue(resp is ServerResponse.Unknown)
        assertEquals("future-op", resp.op)
    }

    @Test
    fun requestBuildersProduceExpectedJSON() {
        assertEquals("""{"op":"ping"}""", String(Requests.ping()))
        assertEquals("""{"op":"list-windows"}""", String(Requests.listWindows()))
        val mouse = JSONObject(String(Requests.mouse("click", 0.5, 0.25)))
        assertEquals("mouse", mouse.getString("op"))
        assertEquals("click", mouse.getString("action"))
        assertEquals(0.5, mouse.getDouble("x"), 1e-9)
        val key = JSONObject(String(Requests.pressKey("return", listOf("command", "shift"))))
        assertEquals("return", key.getString("key"))
        assertEquals(2, key.getJSONArray("modifiers").length())
        val text = JSONObject(String(Requests.typeText("你好世界", true)))
        assertEquals("你好世界", text.getString("text"))
        assertTrue(text.getBoolean("submit"))
    }

    @Test
    fun subscribeBackwardCompatibleDefaults() {
        // 老用法：不带 active/viewportW，产出的 JSON 与 T42 之前字段完全一致（老 Mac 端可解析）
        val plain = JSONObject(String(Requests.subscribe(true)))
        assertEquals("subscribe", plain.getString("op"))
        assertTrue(plain.getBoolean("video"))
        assertFalse(plain.has("active"))
        assertFalse(plain.has("viewportW"))
        val off = JSONObject(String(Requests.subscribe(false)))
        assertEquals("subscribe", off.getString("op"))
        assertFalse(off.getBoolean("video"))
        assertFalse(off.has("active"))
        assertFalse(off.has("viewportW"))
    }

    @Test
    fun mouseAndScrollCarryOptionalNoAck() {
        // T87：缺省不写 no-ack（与老 Mac 端完全兼容），显式 true 才携带
        val plainMouse = JSONObject(String(Requests.mouse("click", 0.5, 0.25)))
        assertFalse(plainMouse.has("no-ack"))
        val drag = JSONObject(String(Requests.mouse("drag", 0.4, 0.6, noAck = true)))
        assertEquals("drag", drag.getString("action"))
        assertTrue(drag.getBoolean("no-ack"))
        assertEquals(0.4, drag.getDouble("x"), 1e-9)

        val plainScroll = JSONObject(String(Requests.scroll(2.0, -3.0)))
        assertFalse(plainScroll.has("no-ack"))
        assertEquals(2.0, plainScroll.getDouble("dx"), 1e-9)
        assertEquals(-3.0, plainScroll.getDouble("dy"), 1e-9)
        val silentScroll = JSONObject(String(Requests.scroll(2.0, -3.0, noAck = true)))
        assertTrue(silentScroll.getBoolean("no-ack"))
    }

    @Test
    fun subscribeCarriesActiveAndViewport() {
        // 退后台保活（T42）：active=false 不退订；视口宽度按 min(设置, 视口) 缩放用
        val bg = JSONObject(String(Requests.subscribe(true, active = false, viewportW = 720)))
        assertEquals("subscribe", bg.getString("op"))
        assertTrue(bg.getBoolean("video"))
        assertFalse(bg.getBoolean("active"))
        assertEquals(720, bg.getInt("viewportW"))

        // 回前台：active=true 时不写 active 字段（与默认一致，报文最小）
        val fg = JSONObject(String(Requests.subscribe(true, active = true, viewportW = 1080)))
        assertFalse(fg.has("active"))
        assertEquals(1080, fg.getInt("viewportW"))

        // 非法视口不应写入报文
        val bad = JSONObject(String(Requests.subscribe(true, viewportW = 0)))
        assertFalse(bad.has("viewportW"))
        val neg = JSONObject(String(Requests.subscribe(true, viewportW = -5)))
        assertFalse(neg.has("viewportW"))
    }

    @Test
    fun pairingUriParse() {
        val info = PairingUri.parse(
            "macscreen://connect?host=192.168.1.5&port=6607&token=t0k%26en&name=%E5%BC%A0%E4%B8%89%E7%9A%84Mac"
        )
        assertNotNull(info)
        assertEquals("192.168.1.5", info.host)
        assertEquals(6607, info.port)
        assertEquals("t0k&en", info.token)
        assertEquals("张三的Mac", info.name)
    }

    @Test
    fun pairingUriRejectsGarbage() {
        assertNull(PairingUri.parse("https://example.com"))
        assertNull(PairingUri.parse("macscreen://connect?host=1.2.3.4"))
        assertNull(PairingUri.parse("macscreen://connect?host=1.2.3.4&port=abc&token=x"))
    }

    @Test
    fun helloCarriesDeviceMemoryFields() {
        // T43 设备记忆：deviceId/deviceToken/model 可选字段；T51 osVersion 系统版本
        val full = JSONObject(String(Requests.hello(
            token = null, deviceName = "张三的手机",
            deviceId = "uuid-1", deviceToken = "tok-abc", model = "Pixel 7",
            osVersion = "Android 15")))
        assertEquals("hello", full.getString("op"))
        assertEquals("张三的手机", full.getString("deviceName"))
        assertFalse(full.has("token"), "直连路径不带全局令牌")
        assertEquals("uuid-1", full.getString("deviceId"))
        assertEquals("tok-abc", full.getString("deviceToken"))
        assertEquals("Pixel 7", full.getString("model"))
        assertEquals("Android 15", full.getString("osVersion"))

        // 配对路径：仅全局令牌 + deviceId（签发专用令牌用）
        val pairing = JSONObject(String(Requests.hello(
            token = "pair-token", deviceName = "手机",
            deviceId = "uuid-2", model = "Mi 13")))
        assertEquals("pair-token", pairing.getString("token"))
        assertEquals("uuid-2", pairing.getString("deviceId"))
        assertFalse(pairing.has("deviceToken"))
        assertFalse(pairing.has("osVersion"), "osVersion 未传时不落字段")
    }

    @Test
    fun helloLegacySignatureUnchanged() {
        val legacy = JSONObject(String(Requests.hello("tk", "phone")))
        assertEquals("hello", legacy.getString("op"))
        assertEquals("tk", legacy.getString("token"))
        assertEquals("phone", legacy.getString("deviceName"))
        assertFalse(legacy.has("deviceId"))
        assertFalse(legacy.has("deviceToken"))
    }

    @Test
    fun helloAckParsesDeviceTokenAndMacModel() {
        val ack = ServerResponse.parse(
            ("""{"op":"hello-ack","ok":true,"protocol":1,"serverName":"Mac","mock":false,""" +
             "\"deviceToken\":\"dt-1\",\"macModel\":\"MacBookPro16,1\"}").toByteArray())
        assertTrue(ack is ServerResponse.HelloAck)
        assertEquals("dt-1", (ack as ServerResponse.HelloAck).deviceToken)
        assertEquals("MacBookPro16,1", ack.macModel)

        // 老 Mac 端：无这两个字段 → null
        val old = ServerResponse.parse(
            """{"op":"hello-ack","ok":true,"protocol":1,"serverName":"Mac","mock":false}""".toByteArray())
        assertTrue(old is ServerResponse.HelloAck)
        assertNull((old as ServerResponse.HelloAck).deviceToken)
        assertNull(old.macModel)
    }

    @Test
    fun savedMacCodecRoundTrip() {
        val items = listOf(
            SavedMac(host = "192.168.1.5", port = 6607, name = "张三的Mac",
                     deviceToken = "tok-1", macModel = "MacBookPro16,1", lastSeenMs = 200L),
            SavedMac(host = "10.0.0.2", port = 9730, name = "工作室Mac",
                     deviceToken = "tok-2", lastSeenMs = 100L),
        )
        val json = SavedMac.listToJson(items)
        val back = SavedMac.listFromJson(json)
        assertEquals(items.sortedByDescending { it.lastSeenMs }, back, "往返应等值且按时间降序")

        // 坏输入容错：整串非法 → 空；单个元素缺字段 → 跳过该元素
        assertEquals(emptyList(), SavedMac.listFromJson("不是JSON"))
        assertEquals(1, SavedMac.listFromJson(
            """[{"host":"h","port":1,"deviceToken":"t"},{"host":"x"}]""").size)

        // 删除语义 = 过滤后重编码
        val afterDelete = back.filterNot { it.host == "192.168.1.5" && it.port == 6607 }
        assertEquals("tok-2", SavedMac.listFromJson(SavedMac.listToJson(afterDelete)).single().deviceToken)
    }

    @Test
    fun uploadLogCarriesText() {
        val o = JSONObject(String(Requests.uploadLog("line1\nline2")))
        assertEquals("upload-log", o.getString("op"))
        assertEquals("line1\nline2", o.getString("text"))
    }
}
