package com.macscreen.core

import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * T44 握手加密（与 mac/iOS HelloCipher 格式一致）：
 * 信封 = {"op":"hello","enc":"v1","data":base64(12B nonce || AES-256-GCM 密文 || 16B tag)}，
 * 内层为原 JSON。hello 一律信封（强加密，无明文回退）；密钥随二维码下发（QR 带外信道）。
 */
object HelloCipher {
    private const val VERSION = "v1"
    private const val NONCE_LEN = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun isEnvelope(dict: JSONObject): Boolean =
        dict.optString("enc") == VERSION && dict.optString("data").isNotEmpty()

    /** 加密：内层 payload → 信封（外层保留 op）。密钥为 64 hex。 */
    fun seal(payload: JSONObject, pairKeyHex: String): JSONObject? {
        val key = keyFrom(pairKeyHex) ?: return null
        return try {
            val nonce = ByteArray(NONCE_LEN).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            val ct = cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
            val out = ByteArray(NONCE_LEN + ct.size)
            nonce.copyInto(out); ct.copyInto(out, NONCE_LEN)
            JSONObject()
                .put("op", payload.optString("op", "hello"))
                .put("enc", VERSION)
                .put("data", java.util.Base64.getEncoder().encodeToString(out))
        } catch (_: Exception) { null }
    }

    /** 确定性加密（直接加密给定 JSON 字符串；三端互操作测试向量基准）。 */
    fun sealJSONString(json: String, pairKeyHex: String, nonceHex: String): JSONObject? {
        val key = keyFrom(pairKeyHex) ?: return null
        if (nonceHex.length != 24) return null
        return try {
            val nonce = ByteArray(NONCE_LEN)
            for (i in 0 until NONCE_LEN) {
                val hi = Character.digit(nonceHex[i * 2], 16)
                val lo = Character.digit(nonceHex[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                nonce[i] = ((hi shl 4) or lo).toByte()
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            val ct = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
            val out = ByteArray(NONCE_LEN + ct.size)
            nonce.copyInto(out); ct.copyInto(out, NONCE_LEN)
            JSONObject()
                .put("op", "hello")
                .put("enc", VERSION)
                .put("data", java.util.Base64.getEncoder().encodeToString(out))
        } catch (_: Exception) { null }
    }

    /** 确定性加密（指定 24 hex nonce；仅供跨实现互操作测试向量，生产路径用 seal）。 */
    fun sealWithNonce(payload: JSONObject, pairKeyHex: String, nonceHex: String): JSONObject? {
        val key = keyFrom(pairKeyHex) ?: return null
        if (nonceHex.length != 24) return null
        return try {
            val nonce = ByteArray(NONCE_LEN)
            for (i in 0 until NONCE_LEN) {
                val hi = Character.digit(nonceHex[i * 2], 16)
                val lo = Character.digit(nonceHex[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                nonce[i] = ((hi shl 4) or lo).toByte()
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            val ct = cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8))
            val out = ByteArray(NONCE_LEN + ct.size)
            nonce.copyInto(out); ct.copyInto(out, NONCE_LEN)
            JSONObject()
                .put("op", payload.optString("op", "hello"))
                .put("enc", VERSION)
                .put("data", java.util.Base64.getEncoder().encodeToString(out))
        } catch (_: Exception) { null }
    }

    /** 解密：信封 → 内层 payload；版本/格式/密钥/标签任一不符返回 null。 */
    fun open(envelope: JSONObject, pairKeyHex: String): JSONObject? {
        val key = keyFrom(pairKeyHex) ?: return null
        if (envelope.optString("enc") != VERSION) return null
        return try {
            val all = java.util.Base64.getDecoder().decode(envelope.optString("data"))
            if (all.size <= NONCE_LEN) return null
            val nonce = all.copyOfRange(0, NONCE_LEN)
            val ct = all.copyOfRange(NONCE_LEN, all.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            String(cipher.doFinal(ct), Charsets.UTF_8).let { JSONObject(it) }
        } catch (_: Exception) { null }
    }

    /** 64 hex → 32 字节 AES 密钥；非法返回 null。 */
    private fun keyFrom(hex: String): SecretKeySpec? {
        if (hex.length != 64) return null
        val bytes = ByteArray(32)
        for (i in 0 until 32) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null   // 非 hex 字符
            bytes[i] = ((hi shl 4) or lo).toByte()
        }
        return SecretKeySpec(bytes, "AES")
    }
}
