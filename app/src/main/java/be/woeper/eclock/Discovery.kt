package be.woeper.eclock

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.Inet4Address

/** Finds eClock32 clocks, eSensor32 and eSensorDual32 sensors on the network (mDNS, service _http._tcp, names eCLOCK32_xxxxxx, eSENSOR32_xxxxxx, eSENDUAL_xxxxxx). */
class Discovery(context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val _found = MutableStateFlow<Map<String, String>>(emptyMap())     // name -> IPv4 address
    val found: StateFlow<Map<String, String>> = _found

    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var running = false

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) {
            if (DeviceKind.from(info.serviceName) != null) {            // eCLOCK..., eSENSOR32_..., eSENDUAL_...
                synchronized(this@Discovery) { queue.addLast(info) }
                next()
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) { _found.value = _found.value - info.serviceName }
        override fun onDiscoveryStarted(serviceType: String) {}
        override fun onDiscoveryStopped(serviceType: String) {}
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { running = false }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
    }

    @Synchronized
    private fun next() {
        if (resolving || queue.isEmpty()) return
        resolving = true
        val info = queue.removeFirst()
        @Suppress("DEPRECATION")
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { done() }
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val addr = serviceInfo.host
                if (addr is Inet4Address) addr.hostAddress?.let { _found.value = _found.value + (serviceInfo.serviceName to it) }
                done()
            }
        })
    }

    @Synchronized
    private fun done() { resolving = false; next() }

    fun start() {
        if (running) return
        running = true
        try { nsd.discoverServices("_http._tcp.", NsdManager.PROTOCOL_DNS_SD, listener) } catch (e: Exception) { running = false }
    }

    fun stop() {
        if (!running) return
        running = false
        try { nsd.stopServiceDiscovery(listener) } catch (e: Exception) {}
    }
}
