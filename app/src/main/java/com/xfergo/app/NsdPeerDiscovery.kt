package com.xfergo.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.util.concurrent.ConcurrentHashMap

/** Same-network discovery; PIN and receiver approval remain mandatory. */
class NsdPeerDiscovery(context: Context) {
    private val manager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val resolving = ConcurrentHashMap.newKeySet<String>()

    fun advertise(port: Int, onStatus: (String) -> Unit = {}) {
        stopAdvertising()
        val info = NsdServiceInfo().apply {
            serviceName = "XferGo-${Build.MODEL.take(24).replace(Regex("[^A-Za-z0-9-]"), "")}"
            serviceType = SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) { onStatus("Nearby discovery is active.") }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { onStatus("Nearby discovery unavailable ($errorCode). Use IP and PIN instead.") }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { onStatus("Could not stop nearby advertisement ($errorCode).") }
        }
        registrationListener = listener
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { onStatus("Nearby discovery unavailable. Use IP and PIN instead.") }
    }

    fun discover(onPeer: (String, String) -> Unit, onStatus: (String) -> Unit = {}) {
        stopDiscovery()
        resolving.clear()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) { onStatus("Searching for nearby XferGo devices…") }
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType.trimEnd('.') != SERVICE_TYPE.trimEnd('.')) return
                val serviceKey = serviceInfo.serviceName
                if (!resolving.add(serviceKey)) return
                runCatching {
                    manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                            resolving.remove(serviceKey)
                        }
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            resolving.remove(serviceKey)
                            val host = info.host?.hostAddress
                            if (!host.isNullOrBlank() && info.port in 1..65535) onPeer(info.serviceName, host)
                        }
                    })
                }.onFailure { resolving.remove(serviceKey) }
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) { resolving.remove(serviceInfo.serviceName) }
            override fun onDiscoveryStopped(serviceType: String) { resolving.clear() }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { manager.stopServiceDiscovery(this) }
                onStatus("Nearby search failed ($errorCode). Check the same Wi-Fi/hotspot network.")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { runCatching { manager.stopServiceDiscovery(this) } }
        }
        discoveryListener = listener
        runCatching { manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { onStatus("Nearby search could not start.") }
    }

    fun stopDiscovery() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        runCatching { manager.stopServiceDiscovery(listener) }
        resolving.clear()
    }
    fun stopAdvertising() {
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching { manager.unregisterService(listener) }
    }
    fun close() { stopDiscovery(); stopAdvertising() }
    companion object { const val SERVICE_TYPE = "_xfergo._tcp." }
}
