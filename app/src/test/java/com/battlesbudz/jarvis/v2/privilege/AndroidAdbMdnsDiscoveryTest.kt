package com.battlesbudz.jarvis.v2.privilege

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class AndroidAdbMdnsDiscoveryTest {
    @Test fun localHostAcceptsLoopbackAndOwnAddressOnly() {
        val own = InetAddress.getByName("192.168.0.12")
        val foreign = InetAddress.getByName("192.168.0.13")
        val local = setOf(own)
        assertTrue(AndroidAdbMdnsDiscovery.isLocalHost(InetAddress.getByName("127.0.0.1")) { local })
        assertTrue(AndroidAdbMdnsDiscovery.isLocalHost(own) { local })
        assertFalse(AndroidAdbMdnsDiscovery.isLocalHost(foreign) { local })
        assertFalse(AndroidAdbMdnsDiscovery.isLocalHost(null) { local })
    }
}
