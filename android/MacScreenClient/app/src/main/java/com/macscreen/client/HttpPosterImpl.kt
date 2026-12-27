package com.macscreen.client

import com.macscreen.core.voice.HttpPoster
import java.net.HttpURLConnection
import java.net.URL

/** HttpPoster 真实实现（HttpURLConnection，平台内置）。 */
class HttpPosterImpl(private val connectTimeoutMs: Int = 10_000,
                     private val readTimeoutMs: Int = 30_000) : HttpPoster {

    override fun post(url: String, headers: Map<String, String>, contentType: String, body: ByteArray): HttpPoster.HttpResult {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            this.connectTimeout = connectTimeoutMs
            this.readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", contentType)
            for ((k, v) in headers) setRequestProperty(k, v)
        }
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respBody = stream?.readBytes() ?: ByteArray(0)
            return HttpPoster.HttpResult(code, respBody)
        } finally {
            conn.disconnect()
        }
    }

    /** GET（T59：本地大模型 /v1/models 探测）；连接失败以 errorMessage 报告而非抛异常。 */
    override fun get(url: String, headers: Map<String, String>): HttpPoster.HttpResult {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3000      // 探测是本机/局域网服务，快速失败
            readTimeout = 5000
            for ((k, v) in headers) setRequestProperty(k, v)
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respBody = stream?.readBytes() ?: ByteArray(0)
            return HttpPoster.HttpResult(code, respBody)
        } catch (e: java.io.IOException) {
            return HttpPoster.HttpResult(0, ByteArray(0), e.message ?: e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }
}
