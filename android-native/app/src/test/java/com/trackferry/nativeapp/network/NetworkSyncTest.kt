package com.trackferry.nativeapp.network

import com.trackferry.nativeapp.model.ServerConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkSyncTest {
    private val mine = ServerConfig(
        lanUrl = "http://192.168.1.10:18561", wanUrl = "https://mine.example.com", serverId = "srv", isSandboxMode = false,
    )

    @Test
    fun keepsOwnAwayWhenServerHasNone() {
        assertEquals(mine, mergeServerUrls(mine, "", "", emptyList()))
        assertEquals(mine, mergeServerUrls(mine, "http://192.168.1.10:18561", "", listOf("https://other.example.com")))
    }

    @Test
    fun takesServerAwayAndClearsOnlyTheRemovedOne() {
        assertEquals("https://new.example.com", mergeServerUrls(mine, "", "https://new.example.com/", emptyList()).wanUrl)
        assertEquals("", mergeServerUrls(mine, "", "", listOf("https://mine.example.com")).wanUrl)
    }

    @Test
    fun fillsHomeOnlyWhenMissing() {
        assertEquals("http://10.0.0.2:18561", mergeServerUrls(mine.copy(lanUrl = ""), "http://10.0.0.2:18561", "", emptyList()).lanUrl)
        assertEquals(mine.lanUrl, mergeServerUrls(mine, "http://10.0.0.2:18561", "", emptyList()).lanUrl)
    }

    @Test
    fun reachesChecksServerId() = runTest {
        val selector = RouteSelector(PingProbe { _, _ -> PingResult(reachable = true, serverId = "srv") })
        assertTrue(selector.reaches("http://10.0.0.2:18561", "srv"))
        assertFalse(selector.reaches("http://10.0.0.2:18561", "another"))
    }
}
