package com.macscreen.client

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

/** Mac 端发现（Bonjour/NsdManager，系统内置 `_macscreen._tcp`）。 */
class NsdDiscovery(private val nsdManager: NsdManager, private val handler: Handler = Handler(Looper.getMainLooper())) {

    data class Found(val name: String, val host: String, val port: Int)

    /** 错误种类（T62）：文案不在此拼死，UI 按种类+错误码本地化。 */
    enum class ErrorKind { START_FAILED, RESOLVE_FAILED }

    interface Callback {
        fun onFound(service: Found)
        fun onLost(name: String)
        fun onError(kind: ErrorKind, errorCode: Int, detail: String?)
    }

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val found = mutableMapOf<String, Found>()

    fun start(cb: Callback) {
        stop()
        found.clear()
        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                handler.post { cb.onError(ErrorKind.START_FAILED, errorCode, null) }
            }
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                // 解析地址需要 Resolve，逐个解析
                resolve(serviceInfo, cb)
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                handler.post { cb.onLost(serviceInfo.serviceName) }
            }
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        nsdManager.discoverServices("_macscreen._tcp", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
    }

    private fun resolve(info: NsdServiceInfo, cb: Callback) {
        val resolver = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceResolved(info: NsdServiceInfo) {
                val host = info.host?.hostAddress ?: return
                val item = Found(info.serviceName, host, info.port)
                found[info.serviceName] = item
                handler.post { cb.onFound(item) }
            }
        }
        try {
            nsdManager.resolveService(info, resolver)
        } catch (e: Exception) {
            handler.post { cb.onError(ErrorKind.RESOLVE_FAILED, -1, e.message) }
        }
    }

    fun stop() {
        discoveryListener?.let {
            try { nsdManager.stopServiceDiscovery(it) } catch (_: Exception) {}
        }
        discoveryListener = null
    }
}
