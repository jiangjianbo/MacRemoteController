package com.macscreen.core

import kotlin.test.*

class ApkUpdateTest {
    @Test
    fun parseHelloAckWithApkUrlAndPort() {
        val json = """{"op":"hello-ack","ok":true,"protocol":1,"serverName":"Mac","mock":false,
            "apkVersion":"1.22-t80","apkCode":25,
            "apkUrl":"https://github.com/jiangjianbo/MacRemoteController/releases/download/v0.1/app.apk"}"""
        val resp = ServerResponse.parse(json.toByteArray(Charsets.UTF_8))
        assertTrue(resp is ServerResponse.HelloAck)
        assertEquals("1.22-t80", resp.apkVersion)
        assertEquals(25, resp.apkCode)
        assertEquals("https://github.com/jiangjianbo/MacRemoteController/releases/download/v0.1/app.apk",
            resp.apkUrl)
        assertNull(resp.apkPort)

        val local = ServerResponse.parse(
            """{"op":"hello-ack","ok":true,"protocol":1,"serverName":"Mac","mock":false,
                "apkVersion":"1.2","apkCode":3,"apkPort":6608}""".toByteArray())
        assertTrue(local is ServerResponse.HelloAck)
        assertEquals(6608, local.apkPort)
        assertNull(local.apkUrl)
    }

    @Test
    fun resolvePrefersApkUrlOverLocalPort() {
        val url = "https://github.com/jiangjianbo/MacRemoteController/releases/download/v0.1/app.apk"
        assertEquals(url, ApkUpdateUrl.resolve(url, 6608, "192.168.1.5"))
    }

    @Test
    fun resolveFallsBackToLocalFileShare() {
        assertEquals("http://192.168.1.5:6608/file",
            ApkUpdateUrl.resolve(null, 6608, "192.168.1.5"))
        // apkUrl 非法时同样回退
        assertEquals("http://192.168.1.5:6608/file",
            ApkUpdateUrl.resolve("not-a-url", 6608, "192.168.1.5"))
    }

    @Test
    fun resolveReturnsNullWithoutSource() {
        assertNull(ApkUpdateUrl.resolve(null, null, "192.168.1.5"))
        assertNull(ApkUpdateUrl.resolve(null, 0, "192.168.1.5"))
        assertNull(ApkUpdateUrl.resolve(null, 6608, ""))
        assertNull(ApkUpdateUrl.resolve("ftp://example.com/app.apk", 0, "h"))
    }

    @Test
    fun isHttpUrlValidation() {
        assertTrue(ApkUpdateUrl.isHttpUrl("http://192.168.1.5:6608/file"))
        assertTrue(ApkUpdateUrl.isHttpUrl("https://github.com/a/b.apk"))
        assertFalse(ApkUpdateUrl.isHttpUrl(""))
        assertFalse(ApkUpdateUrl.isHttpUrl("/file"))
        assertFalse(ApkUpdateUrl.isHttpUrl("ftp://example.com/a.apk"))
        assertFalse(ApkUpdateUrl.isHttpUrl("http://"))
    }
}
