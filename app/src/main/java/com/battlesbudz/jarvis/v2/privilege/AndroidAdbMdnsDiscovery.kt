package com.battlesbudz.jarvis.v2.privilege

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections

/** Finds this device's wireless-debugging ports advertised through Android's local service discovery. */
internal class AndroidAdbMdnsDiscovery(
    context: Context,
    private val pairingTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val connectTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val settleWindowMs: Long = DEFAULT_SETTLE_WINDOW_MS,
) {
    private val manager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager

    fun findEndpoint(serviceType: String, timeoutMs: Long): AdbEndpoint? {
        val nsd = manager ?: return null
        val monitor = Object()
        val pending = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        var discoveryFailed = false
        var result: AdbEndpoint? = null
        var resolvedAt = 0L
        var discovery: NsdManager.DiscoveryListener? = null
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onServiceFound(service: NsdServiceInfo) {
                synchronized(monitor) { pending.addLast(service); monitor.notifyAll() }
            }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, errorCode: Int) { synchronized(monitor) { discoveryFailed = true; monitor.notifyAll() } }
            override fun onStopDiscoveryFailed(type: String, errorCode: Int) = Unit
        }.also { discovery = it }
        val resolver = object : NsdManager.ResolveListener {
            override fun onResolveFailed(service: NsdServiceInfo, errorCode: Int) {
                synchronized(monitor) { resolving = false; monitor.notifyAll() }
            }
            override fun onServiceResolved(service: NsdServiceInfo) {
                synchronized(monitor) {
                    if (result == null && isLocalHost(service.host, ::localAddresses) && service.port in 1..65535) {
                        result = AdbEndpoint("127.0.0.1", service.port)
                        resolvedAt = android.os.SystemClock.elapsedRealtime()
                    }
                    resolving = false
                    monitor.notifyAll()
                }
            }
        }
        val startedAt = android.os.SystemClock.elapsedRealtime()
        return try {
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            synchronized(monitor) {
                while (true) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (discoveryFailed) break
                    if (result != null && now - resolvedAt >= settleWindowMs) break
                    if (now - startedAt >= timeoutMs) break
                    if (!resolving && pending.isNotEmpty()) {
                        resolving = true
                        nsd.resolveService(pending.removeFirst(), resolver)
                        continue
                    }
                    val wait = if (result == null) timeoutMs - (now - startedAt)
                        else minOf(timeoutMs - (now - startedAt), settleWindowMs - (now - resolvedAt))
                    monitor.wait(wait.coerceAtLeast(1))
                }
                result
            }
        } catch (_: Exception) {
            null
        } finally {
            discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        }
    }

    fun findPairingEndpoint(): AdbEndpoint? = findEndpoint(PAIRING_SERVICE_TYPE, pairingTimeoutMs)
    fun findConnectEndpoint(): AdbEndpoint? = findEndpoint(CONNECT_SERVICE_TYPE, connectTimeoutMs)

    private fun localAddresses(): Set<InetAddress> = runCatching {
        Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap { Collections.list(it.inetAddresses) }.toSet()
    }.getOrDefault(emptySet())

    companion object {
        const val PAIRING_SERVICE_TYPE = "_adb-tls-pairing._tcp"
        const val CONNECT_SERVICE_TYPE = "_adb-tls-connect._tcp"
        const val DEFAULT_TIMEOUT_MS = 6_000L
        const val DEFAULT_SETTLE_WINDOW_MS = 400L

        fun isLocalHost(host: InetAddress?, localAddresses: () -> Set<InetAddress>): Boolean =
            host != null && (host.isLoopbackAddress || host in localAddresses())
    }
}
