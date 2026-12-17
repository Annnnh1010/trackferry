package com.trackferry.tv

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class PickLanHostTest {
    @Test fun manualAddressesKeepPortAndProxyPrefix() {
        assertEquals(18562, serverAddress("demo.local")?.port)
        assertEquals(443, serverAddress("demo.local:443")?.port)
        assertEquals(18443, serverAddress("[::1]:18443")?.port)
        assertEquals(443, serverAddress("https://demo.invalid")?.port)
        assertEquals("https://demo.invalid:8443/music/api/tv/v1/info",
            serverAddress("https://demo.invalid:8443/music/")?.newBuilder()?.addPathSegments("api/tv/v1/info")?.build()?.toString())
        assertEquals(null, serverAddress("http://demo.invalid"))
        assertEquals(null, serverAddress("https://demo.invalid/?token=demo"))
        assertEquals(null, serverAddress("https://user@demo.invalid"))
    }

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
