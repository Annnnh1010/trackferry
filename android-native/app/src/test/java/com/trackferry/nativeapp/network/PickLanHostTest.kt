package com.trackferry.nativeapp.network

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class PickLanHostTest {
    private fun ip(s: String) = InetAddress.getByName(s)
    private val home = listOf(byteArrayOf(192.toByte(), 168.toByte(), 31, 7) to 24)

    @Test fun skipsDockerBridgeEvenWhenListedFirst() {
        assertEquals("192.168.31.20", pickLanHost(listOf(ip("172.17.0.1"), ip("192.168.31.20")), home))
    }

    @Test fun prefersSameSubnet() {
        val local = listOf(byteArrayOf(10, 0, 3, 9) to 24)
        assertEquals("10.0.3.5", pickLanHost(listOf(ip("192.168.1.2"), ip("10.0.3.5")), local))
    }

    @Test fun bridgeOnlyStillReturnsSomething() {
        assertEquals("172.17.0.1", pickLanHost(listOf(ip("172.17.0.1")), home))
    }

    @Test fun fallsBackToIpv6WithoutScope() {
        assertEquals("fd00:0:0:0:0:0:0:1", pickLanHost(listOf(ip("fd00::1")), home))
    }
}
