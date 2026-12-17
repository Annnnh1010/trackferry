package com.trackferry.nativeapp.data

import com.trackferry.nativeapp.model.ServerConfig
import com.trackferry.nativeapp.network.ClientApiService
import com.trackferry.nativeapp.network.PingProbe
import com.trackferry.nativeapp.network.PingResult
import com.trackferry.nativeapp.network.RouteSelector
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SwitchingRepositoryTest {

    @Test
    fun hotSwitchesBetweenSandboxAndNetworkAndPersistsMirror() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "tf-switch-test-${System.nanoTime()}").apply {
            mkdirs()
        }
        try {
            val serverConfig = MutableStateFlow(ServerConfig(isSandboxMode = true))
            val apiService = ClientApiService()
            val routeSelector = RouteSelector(PingProbe { _, _ -> PingResult(reachable = false) })

            val sandbox = SandboxRepository()
            val network = NetworkRepository(
                filesDir = tempDir,
                apiService = apiService,
                routeSelector = routeSelector,
                serverConfigProvider = { serverConfig.value },
            )
            val switching = SwitchingRepository(
                sandbox = sandbox,
                network = network,
                serverConfig = serverConfig,
            )

            // 初始为免登录演示模式：12 首曲目、6 条播放历史、3 个输出设备
            assertTrue(switching.isSandboxMode())
            assertEquals(12, switching.library.value.tracks.size)
            assertEquals(6, switching.playHistory.value.size)
            assertEquals(3, switching.outputTargets.value.size)

            // 热切换至真实服务端模式（尚无远端数据）
            serverConfig.value = serverConfig.value.copy(isSandboxMode = false)
            assertFalse(switching.isSandboxMode())
            assertEquals(0, switching.library.value.tracks.size)
            assertEquals(0, switching.playHistory.value.size)
            assertEquals(1, switching.outputTargets.value.size)

            val creation = kotlinx.coroutines.runBlocking { runCatching { switching.createPlaylist("离线未保存", "") } }
            assertTrue(creation.isFailure)
            assertEquals(0, switching.library.value.playlists.size)
            kotlinx.coroutines.runBlocking { network.awaitMirror() }
            network.saveMirrorToDisk()
            assertTrue(File(tempDir, "library_mirror.json").exists())

            // 验证冷启动可从 library_mirror.json 秒级恢复
            val restoredNetwork = NetworkRepository(
                filesDir = tempDir,
                apiService = apiService,
                routeSelector = routeSelector,
                serverConfigProvider = { serverConfig.value },
            )
            kotlinx.coroutines.runBlocking { restoredNetwork.awaitMirror() }
            assertEquals(0, restoredNetwork.library.value.playlists.size)

            // 热切回演示模式：演示模式歌单不受真实模式污染
            serverConfig.value = serverConfig.value.copy(isSandboxMode = true)
            assertTrue(switching.isSandboxMode())
            assertEquals(12, switching.library.value.tracks.size)
            assertEquals(4, switching.library.value.playlists.size)

            // 边缘状态流同步映射
            switching.updateSimulation { it.copy(hideCover = true) }
            assertTrue(switching.sandboxFaults.value.hideCover)
            assertTrue(sandbox.simulation.value.hideCover)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
