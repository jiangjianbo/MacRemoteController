package com.macscreen.core

import org.json.JSONObject
import kotlin.test.*

class HelloCipherTest {
    private val key = "a".repeat(64)

    @Test
    fun sealOpenRoundTrip() {
        val payload = JSONObject()
            .put("op", "hello")
            .put("token", "tok- secret")
            .put("deviceId", "uuid-1")
            .put("deviceToken", "dt-1")
        val envelope = HelloCipher.seal(payload, key)!!
        // 信封结构：外层仅 op/enc/data，无明文敏感字段
        assertEquals("hello", envelope.optString("op"))
        assertEquals("v1", envelope.optString("enc"))
        assertTrue(envelope.optString("data").isNotEmpty())
        assertFalse(envelope.has("token"))
        assertFalse(envelope.has("deviceId"))
        assertFalse(envelope.has("deviceToken"))

        val inner = HelloCipher.open(envelope, key)!!
        assertEquals(payload.toString(), inner.toString(), "往返应等值")
    }

    @Test
    fun wrongKeyOrTamperedDataReturnsNull() {
        val payload = JSONObject().put("op", "hello").put("token", "t")
        val envelope = HelloCipher.seal(payload, key)!!

        assertNull(HelloCipher.open(envelope, "b".repeat(64)), "错误密钥必须解密失败")
        val tampered = JSONObject(envelope.toString()).put("data", envelope.getString("data").dropLast(4) + "AAAA")
        assertNull(HelloCipher.open(tampered, key), "篡改密文必须解密失败")
        assertNull(HelloCipher.open(envelope, "short"), "非法长度密钥返回 null")
        assertNull(HelloCipher.seal(payload, "zz".repeat(32)), "非 hex 密钥返回 null")
    }

    @Test
    fun isEnvelopeDetects() {
        val envelope = HelloCipher.seal(JSONObject().put("op", "hello"), key)!!
        assertTrue(HelloCipher.isEnvelope(envelope))
        assertFalse(HelloCipher.isEnvelope(JSONObject().put("op", "ping")))
    }

    @Test
    fun pairingUriCarriesPairKey() {
        val content = "macscreen://connect?host=192.168.1.5&port=9700&token=abc&name=Mac&k=" + key
        val info = PairingUri.parse(content)!!
        assertEquals(key, info.pairKey)
        assertEquals("192.168.1.5", info.host)

        // 无 k（异常 QR）→ pairKey 空，上层应拒绝连接
        val noKey = PairingUri.parse("macscreen://connect?host=h&port=1&token=t")!!
        assertEquals("", noKey.pairKey)
    }
}
