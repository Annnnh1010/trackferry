package com.trackferry.nativeapp.network

import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.RouteKind
import com.trackferry.nativeapp.model.ServerConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class RouteSelectorTest {

    @Test
    fun selectsLanOnWifiWhenReachableAndServerIdMatches() = runTest {
        val selector = RouteSelector(
            probe = PingProbe { url, _ ->
                if (url.startsWith("http://192.168.")) {
                    PingResult(reachable = true, serverId = "srv-home-1", latencyMs = 6)
                } else {
                    PingResult(reachable = true, serverId = "srv-home-1", latencyMs = 42)
                }
            }
        )
        val config = ServerConfig(
            lanUrl = "http://192.168.1.10:18561",
            wanUrl = "https://music.example.com",
            serverId = "srv-home-1",
            isSandboxMode = false,
            lanQuality = QualityTier.Original,
            wanQuality = QualityTier.High320,
        )

        val (route, quality) = selector.selectRoute(config, isOnWifi = true)
        assertEquals(RouteKind.Lan, route.kind)
        assertEquals(QualityTier.Original, quality)
        assertEquals(6, route.latencyMs)
    }

    @Test
    fun fallsBackToWanWhenLanServerIdMismatchesOrOnCellular() = runTest {
        val selector = RouteSelector(
            probe = PingProbe { url, _ ->
                if (url.startsWith("http://192.168.")) {
                    PingResult(reachable = true, serverId = "wrong-server", latencyMs = 5)
                } else {
                    PingResult(reachable = true, serverId = "srv-home-1", latencyMs = 38)
                }
            }
        )
        val config = ServerConfig(
            lanUrl = "http://192.168.1.10:18561",
            wanUrl = "https://music.example.com",
            serverId = "srv-home-1",
            isSandboxMode = false,
            lanQuality = QualityTier.Original,
            wanQuality = QualityTier.Standard192,
        )

        val (routeWifi, qualityWifi) = selector.selectRoute(config, isOnWifi = true)
        assertEquals(RouteKind.Wan, routeWifi.kind)
        assertEquals(QualityTier.Standard192, qualityWifi)

        val (routeCell, qualityCell) = selector.selectRoute(config, isOnWifi = false)
        assertEquals(RouteKind.Wan, routeCell.kind)
        assertEquals(QualityTier.Standard192, qualityCell)
    }

    @Test
    fun entersOfflineWhenBothRoutesFail() = runTest {
        val selector = RouteSelector(probe = PingProbe { _, _ -> PingResult(reachable = false) })
        val config = ServerConfig(isSandboxMode = false)
        val (route, _) = selector.selectRoute(config, isOnWifi = true)
        assertEquals(RouteKind.Offline, route.kind)
    }
}
