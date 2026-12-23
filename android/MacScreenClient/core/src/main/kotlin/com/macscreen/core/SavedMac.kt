package com.macscreen.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * 已连接电脑记录（T43 手机端设备记忆）。纯数据 + JSON 编解码（core 层无 Android 依赖，JVM 可测）。
 * - host/port：Mac 地址；name：Mac 端 serverName；macModel：Mac 型号（可选）
 * - deviceToken：配对签发的专用令牌（保存后免扫码直连）
 * - lastSeenMs：上次连接成功时间戳（epoch ms）
 */
data class SavedMac(
    val host: String,
    val port: Int,
    val name: String,
    val deviceToken: String,
    val macModel: String = "",
    val lastSeenMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("host", host)
        .put("port", port)
        .put("name", name)
        .put("deviceToken", deviceToken)
        .put("macModel", macModel)
        .put("lastSeenMs", lastSeenMs)

    companion object {
        fun fromJson(o: JSONObject): SavedMac = SavedMac(
            host = o.getString("host"),
            port = o.getInt("port"),
            name = o.optString("name", ""),
            deviceToken = o.getString("deviceToken"),
            macModel = o.optString("macModel", ""),
            lastSeenMs = o.optLong("lastSeenMs", 0L),
        )

        /** 从 JSON 数组字符串解析（坏元素跳过，异常输入返回空表）。 */
        fun listFromJson(json: String): List<SavedMac> =
            try {
                val arr = JSONArray(json)
                (0 until arr.length()).mapNotNull { i ->
                    try { fromJson(arr.getJSONObject(i)) } catch (_: Exception) { null }
                }
            } catch (_: Exception) { emptyList() }

        /** 列表编码（按 lastSeenMs 降序）。 */
        fun listToJson(items: List<SavedMac>): String {
            val arr = JSONArray()
            items.sortedByDescending { it.lastSeenMs }.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }
    }
}
