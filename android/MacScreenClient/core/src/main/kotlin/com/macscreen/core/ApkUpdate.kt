package com.macscreen.core

import java.net.URI

/**
 * APK 更新下载地址解析（T80）：release Mac 下发 GitHub Release 资产直链 `apkUrl`；
 * debug Mac 下发局域网文件分享端口 `apkPort`（`http://<host>:<port>/file`）。
 * 优先使用合法的绝对 http(s) apkUrl，否则回退本地分享地址，均不可用返回 null。
 */
object ApkUpdateUrl {
    fun resolve(apkUrl: String?, apkPort: Int?, host: String): String? {
        val url = apkUrl?.trim().orEmpty()
        if (isHttpUrl(url)) return url
        if (apkPort != null && apkPort > 0 && host.isNotBlank()) {
            return "http://$host:$apkPort/file"
        }
        return null
    }

    /** 仅接受带 host 的绝对 http/https 地址（防止相对路径或其它 scheme）。 */
    fun isHttpUrl(value: String): Boolean {
        if (value.isBlank()) return false
        return try {
            val uri = URI(value)
            val scheme = uri.scheme?.lowercase()
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }
}
