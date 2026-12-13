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

    fun findEndpoint(serviceType: String, timeoutMs: Long): AdbEndpoint? =
        findEndpoints(serviceType, timeoutMs).firstOrNull()

    /**
     * Every local endpoint advertised for [serviceType]. mDNS can return a
     * stale record (an old wireless-debugging port) alongside the live one;
     * taking only the first resolved port can pin every retry to a dead port.
     * Callers try each candidate in turn, as Mika's AdbConnectPort does.
     */
    fun findEndpoints(serviceType: String, timeoutMs: Long): List<AdbEndpoint> {
        val nsd = manager ?: return emptyList()
        val monitor = Object()
        val pending = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        var discoveryFailed = false
        val results = LinkedHashSet<AdbEndpoint>()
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
                    if (isLocalHost(service.host, ::localAddresses) && service.port in 1..65535) {
                        if (results.add(AdbEndpoint("127.0.0.1", service.port)) && resolvedAt == 0L) {
                            resolvedAt = android.os.SystemClock.elapsedRealtime()
                        }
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
                    if (results.isNotEmpty() && pending.isEmpty() && !resolving &&
                        now - resolvedAt >= settleWindowMs) break
                    if (now - startedAt >= timeoutMs) break
                    if (!resolving && pending.isNotEmpty()) {
                        resolving = true
                        nsd.resolveService(pending.removeFirst(), resolver)
                        continue
                    }
                    val wait = if (results.isEmpty()) timeoutMs - (now - startedAt)
                        else minOf(timeoutMs - (now - startedAt),
                            (settleWindowMs - (now - resolvedAt)).coerceAtLeast(1))
                    monitor.wait(wait.coerceAtLeast(1))
                }
                results.toList()
            }
        } catch (_: Exception) {
            emptyList()
        } finally {
            discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        }
    }

    fun findPairingEndpoint(): AdbEndpoint? = findEndpoint(PAIRING_SERVICE_TYPE, pairingTimeoutMs)
    fun findConnectEndpoint(): AdbEndpoint? = findEndpoint(CONNECT_SERVICE_TYPE, connectTimeoutMs)
    fun findConnectEndpoints(): List<AdbEndpoint> = findEndpoints(CONNECT_SERVICE_TYPE, connectTimeoutMs)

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
