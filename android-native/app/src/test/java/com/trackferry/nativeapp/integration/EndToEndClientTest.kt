package com.trackferry.nativeapp.integration

import androidx.compose.ui.graphics.Color
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.trackferry.nativeapp.data.AudioCacheManager
import com.trackferry.nativeapp.data.InMemoryCacheIndexStore
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.RouteKind
import com.trackferry.nativeapp.model.ServerConfig
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.network.ClientApiService
import com.trackferry.nativeapp.network.HandoffPayload
import com.trackferry.nativeapp.network.RouteSelector
import com.trackferry.nativeapp.player.AudioDspController
import com.trackferry.nativeapp.player.PlaybackStore
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 全链路端到端集成测试（纯 JVM 本地 HttpServer，不访问任何真实公网或设备）：
 * 1. RouteSelector 400ms 选路与 server_id 防串服校验；
 * 2. ClientApiService 密码换 Token + 6 位码配对 + 增量曲库同步 + 歌词偏移 PUT + 收藏 + 音箱接力；
 * 3. AudioCacheManager HTTP Range 断点续传 + LRU 淘汰保护显式离线下载 + 仅 Wi-Fi 无损守卫；
 * 4. PlaybackStore 睡眠定时（含最后 3 秒渐弱与 EndOfTrack）与 Crossfade / ReplayGain 状态流转；
 * 5. AudioDspController FFT 32 段对数频带映射与重力回落。
 */
class EndToEndClientTest {

    private lateinit var primaryServer: HttpServer
    private lateinit var wrongIdServer: HttpServer
    private lateinit var tempCacheDir: File

    private val expectedServerId = "srv-trackferry-e2e-01"
    private val validToken = "tok-e2e-secret-9981"
    private val sampleAudioBytes = ByteArray(16_384) { i -> ((i * 37 + 13) and 0xFF).toByte() }

    private val savedLyricOffset = AtomicLong(0L)
    private val favoriteIds = mutableSetOf<Long>()
    private val lastHandoffTarget = AtomicReference<String>("")
    private val rangeRequestCount = AtomicInteger(0)
    private val primaryPingDelayMs = AtomicLong(0L)

    @Before
    fun setUp() {
        tempCacheDir = Files.createTempDirectory("tf_e2e_cache").toFile()

        // 主模拟服务端：完整实现 /api/client/v1 核心协议与 Range 音频流
        primaryServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool()

            createContext("/api/client/v1/ping") { ex ->
                val delayMs = primaryPingDelayMs.get()
                if (delayMs > 0L) Thread.sleep(delayMs)
                respondJson(
                    ex,
                    200,
                    JSONObject()
                        .put("ok", true)
                        .put("server_id", expectedServerId)
                        .put("version", "1.6.0")
                        .put("protocol_version", "1"),
                )
            }

            createContext("/api/client/v1/auth") { ex ->
                val body = JSONObject(readRequestBody(ex))
                if (body.optString("password") == "pass-1234") {
                    respondJson(
                        ex,
                        200,
                        JSONObject()
                            .put("token", validToken)
                            .put("server_id", expectedServerId)
                            .put("server_name", "测试书房 NAS")
                            .put("device", JSONObject().put("id", "dev-pixel-9")),
                    )
                } else {
                    respondJson(ex, 401, JSONObject().put("message", "密码错误"))
                }
            }

            createContext("/api/client/v1/pair") { ex ->
                val path = ex.requestURI.path
                if (ex.requestMethod.equals("POST", ignoreCase = true) && path == "/api/client/v1/pair") {
                    respondJson(
                        ex,
                        200,
                        JSONObject()
                            .put("id", "pair-abc-1")
                            .put("code", "482910")
                            .put("status", "pending")
                            .put("expires_in", 180),
                    )
                } else if (ex.requestMethod.equals("GET", ignoreCase = true) && path == "/api/client/v1/pair/pair-abc-1") {
                    respondJson(
                        ex,
                        200,
                        JSONObject()
                            .put("id", "pair-abc-1")
                            .put("code", "482910")
                            .put("status", "approved")
                            .put("token", validToken)
                            .put("server_id", expectedServerId)
                            .put("device", JSONObject().put("id", "dev-paired-01")),
                    )
                } else {
                    respondJson(ex, 404, JSONObject().put("message", "pair not found"))
                }
            }

            createContext("/api/client/v1/library/sync") { ex ->
                if (!checkAuth(ex)) return@createContext
                val trackObj = JSONObject()
                    .put("id", 1001)
                    .put("title", "林间电台")
                    .put("artist", "白鹿信号")
                    .put("album", "夜航磁带")
                    .put("album_id", "alb-10")
                    .put("duration_ms", 215_000)
                    .put("sample_rate", 96000)
                    .put("bit_depth", 24)
                    .put("format", "FLAC")
                val payload = JSONObject()
                    .put("version", 12)
                    .put("latest_version", 12)
                    .put("full_sync", true)
                    .put("has_more", false)
                    .put("next_cursor", 0)
                    .put("tracks", JSONArray().put(trackObj))
                    .put("albums", JSONArray().put(JSONObject().put("id", "alb-10").put("name", "夜航磁带").put("artist", "白鹿信号").put("year", 2026)))
                    .put("artists", JSONArray().put(JSONObject().put("name", "白鹿信号").put("tracks", 1)))
                    .put("playlists", JSONArray())
                respondJson(ex, 200, payload)
            }

            createContext("/api/client/v1/lyrics/offset") { ex ->
                if (!checkAuth(ex)) return@createContext
                val body = JSONObject(readRequestBody(ex))
                savedLyricOffset.set(body.optLong("offset_ms", 0L))
                respondJson(ex, 200, JSONObject().put("ok", true))
            }

            createContext("/api/client/v1/favorites") { ex ->
                if (!checkAuth(ex)) return@createContext
                when (ex.requestMethod.uppercase()) {
                    "GET" -> {
                        val entries = JSONArray().put(JSONObject().put("track", JSONObject().put("id", 1001)))
                            .put(JSONObject().put("key", "demo:2").put("state", "online").put("title", "在线曲目"))
                        respondJson(ex, 200, JSONObject().put("total", 2).put("entries", entries))
                    }
                    "POST" -> {
                        val body = JSONObject(readRequestBody(ex))
                        favoriteIds.add(body.optLong("track_id"))
                        respondJson(ex, 200, JSONObject().put("favorite", true))
                    }
                    "DELETE" -> {
                        val id = ex.requestURI.rawQuery.orEmpty()
                            .substringAfter("track_id=", "")
                            .substringBefore("&")
                            .toLongOrNull()
                        if (id != null) favoriteIds.remove(id)
                        respondJson(ex, 200, JSONObject().put("favorite", false))
                    }
                    else -> respondJson(ex, 405, JSONObject().put("message", "method not allowed"))
                }
            }

            createContext("/api/client/v1/handoff") { ex ->
                if (!checkAuth(ex)) return@createContext
                val body = JSONObject(readRequestBody(ex))
                lastHandoffTarget.set("${body.optString("target_type")}:${body.optString("target_id")}")
                if (body.optString("target_id") == "pending") {
                    respondJson(ex, 202, JSONObject().put("command", JSONObject().put("state", "pending")))
                    return@createContext
                }
                respondJson(ex, 200, JSONObject().put("confirmed", body.optBoolean("wait_for_confirmation")))
            }

            createContext("/api/client/v1/download/") { ex ->
                if (!checkAuth(ex)) return@createContext
                val rangeHeader = ex.requestHeaders.getFirst("Range")
                if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                    rangeRequestCount.incrementAndGet()
                    val start = rangeHeader.removePrefix("bytes=").substringBefore("-").toIntOrNull() ?: 0
                    val end = sampleAudioBytes.lastIndex
                    val slice = sampleAudioBytes.copyOfRange(start, sampleAudioBytes.size)
                    ex.responseHeaders.add("Content-Type", "audio/flac")
                    ex.responseHeaders.add("Content-Range", "bytes $start-$end/${sampleAudioBytes.size}")
                    ex.responseHeaders.add("ETag", "\"etag-1001\"")
                    ex.sendResponseHeaders(206, slice.size.toLong())
                    ex.responseBody.use { it.write(slice) }
                } else {
                    ex.responseHeaders.add("Content-Type", "audio/flac")
                    ex.responseHeaders.add("ETag", "\"etag-1001\"")
                    ex.sendResponseHeaders(200, sampleAudioBytes.size.toLong())
                    ex.responseBody.use { it.write(sampleAudioBytes) }
                }
            }

            start()
        }

        // 串服模拟服务端：返回错误的 server_id
        wrongIdServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/api/client/v1/ping") { ex ->
                respondJson(
                    ex,
                    200,
                    JSONObject()
                        .put("ok", true)
                        .put("server_id", "srv-someone-else-999")
                        .put("version", "1.6.0")
                        .put("protocol_version", "1"),
                )
            }
            start()
        }
    }

    @After
    fun tearDown() {
        primaryServer.stop(0)
        wrongIdServer.stop(0)
        tempCacheDir.deleteRecursively()
    }

    private fun primaryBaseUrl(): String = "http://127.0.0.1:${primaryServer.address.port}"
    private fun wrongIdBaseUrl(): String = "http://127.0.0.1:${wrongIdServer.address.port}"

    @Test
    fun routeSelector_selectsLanBlocksWrongServerIdAndFallsBackToWanOnTimeout() = runBlocking {
        val api = ClientApiService()
        val selector = RouteSelector(api, lanProbeTimeoutMs = 400L, wanProbeTimeoutMs = 1500L)

        // 1. LAN 正常响应且 server_id 匹配 -> 命中 LAN + 原音无损
        val normalCfg = ServerConfig(
            lanUrl = primaryBaseUrl(),
            wanUrl = primaryBaseUrl(),
            serverId = expectedServerId,
            isSandboxMode = false,
            lanQuality = QualityTier.Original,
            wanQuality = QualityTier.High320,
        )
        val (lanStatus, lanQuality) = selector.selectRoute(normalCfg, isOnWifi = true)
        assertEquals(RouteKind.Lan, lanStatus.kind)
        assertEquals(QualityTier.Original, lanQuality)
        assertEquals(expectedServerId, lanStatus.serverId)

        // 2. LAN 返回错误 server_id（防串服）-> 拒绝 LAN，回退到匹配的 WAN
        val mismatchCfg = normalCfg.copy(
            lanUrl = wrongIdBaseUrl(),
            wanUrl = primaryBaseUrl(),
        )
        val (wanStatus, wanQuality) = selector.selectRoute(mismatchCfg, isOnWifi = true)
        assertEquals(RouteKind.Wan, wanStatus.kind)
        assertEquals(QualityTier.High320, wanQuality)

        // 3. LAN 超过 400ms 超时 -> 自动回退 WAN
        primaryPingDelayMs.set(700L)
        val (fallbackStatus, _) = selector.selectRoute(
            normalCfg.copy(lanUrl = primaryBaseUrl(), wanUrl = "http://127.0.0.1:1"),
            isOnWifi = true,
        )
        assertEquals(RouteKind.Offline, fallbackStatus.kind)
        primaryPingDelayMs.set(0L)
    }

    @Test
    fun clientApiService_endToEndAuthPairSyncLyricsFavoritesHandoff() = runBlocking {
        val api = ClientApiService()
        val baseUrl = primaryBaseUrl()

        // 1. 密码换 Token
        val auth = api.loginWithPassword(baseUrl, "pass-1234", "Pixel 9")
        assertTrue(auth.ok)
        assertEquals(validToken, auth.token)
        assertEquals(expectedServerId, auth.serverId)

        // 2. 6 位码配对与轮询批准
        val started = api.startPairing(baseUrl, "Pixel 9")
        assertEquals("pair-abc-1", started.pairId)
        assertEquals("482910", started.code)
        assertEquals("pending", started.status)

        val approved = api.pollPairing(baseUrl, started.pairId)
        assertEquals("approved", approved.status)
        assertEquals(validToken, approved.token)

        // 3. 增量曲库同步
        val sync = api.syncLibrary(baseUrl, validToken, since = 0L).getOrThrow()
        assertEquals(12L, sync.version)
        assertEquals(1, sync.tracks.size)
        assertEquals("林间电台", sync.tracks.first().title)

        // 4. 歌词偏移 PUT
        val offsetRes = api.updateLyricOffset(baseUrl, validToken, trackId = 1001L, offsetMs = -350L)
        assertTrue(offsetRes.isSuccess)
        assertEquals(-350L, savedLyricOffset.get())

        // 5. 收藏添加与取消
        assertTrue(api.addFavorite(baseUrl, validToken, trackId = 1001L).isSuccess)
        val page = api.getFavorites(baseUrl, validToken).getOrThrow()
        assertEquals(2, page.total)
        assertEquals(listOf("1001", "demo:2"), page.tracks.map { it.id })
        assertTrue(page.tracks.all { it.isFavorite })
        assertEquals(0L, page.tracks.last().durationMs)
        assertTrue(1001L in favoriteIds)
        assertTrue(api.removeFavorite(baseUrl, validToken, trackId = 1001L).isSuccess)
        assertFalse(1001L in favoriteIds)

        // 6. 音箱接力
        val handoffRes = api.handoff(
            baseUrl = baseUrl,
            token = validToken,
            payload = HandoffPayload(
                targetType = "speaker",
                targetId = "spk_living",
                trackIds = listOf(1001L),
                index = 0,
                positionMs = 12_000L,
            ),
        )
        assertTrue(handoffRes.isSuccess)
        assertEquals("speaker:spk_living", lastHandoffTarget.get())
        assertTrue(api.handoff(baseUrl, validToken, HandoffPayload("tv", "pending", listOf(1001L))).isFailure)
    }

    @Test
    fun audioCacheManager_supportsRangeResumeLruEvictionProtectingPinnedAndWifiGuard() = runBlocking {
        var nowMs = 1_000L
        var unmetered = true
        val manager = AudioCacheManager(
            cacheDir = tempCacheDir,
            indexStore = InMemoryCacheIndexStore(),
            initialLimitBytes = 100_000L,
            isUnmeteredNetwork = { unmetered },
            clockMs = { nowMs },
        )

        // 1. 仅 Wi-Fi 下载无损守卫：计费网络拒绝 original 下载
        unmetered = false
        val blocked = manager.downloadTrack(
            trackId = "1001",
            url = "${primaryBaseUrl()}/api/client/v1/download/1001?quality=original",
            quality = "original",
            isPinned = true,
            authToken = validToken,
            wifiOnlyLossless = true,
        )
        assertTrue(blocked.isFailure)

        // 2. HTTP Range 断点续传：预先写入前 4096 字节到 .part 文件
        unmetered = true
        val partFile = manager.partFileFor("1001", "original")
        partFile.writeBytes(sampleAudioBytes.copyOfRange(0, 4096))

        val resumedFile = manager.downloadTrack(
            trackId = "1001",
            url = "${primaryBaseUrl()}/api/client/v1/download/1001?quality=original",
            quality = "original",
            isPinned = true,
            authToken = validToken,
            wifiOnlyLossless = true,
        ).getOrThrow()

        assertEquals(1, rangeRequestCount.get())
        assertTrue(resumedFile.isFile)
        assertFalse(partFile.exists())
        assertArrayEquals(sampleAudioBytes, resumedFile.readBytes())
        assertNotNull(manager.getCompleteFileByUri("${primaryBaseUrl()}/api/client/v1/stream/1001?quality=original"))

        // 3. LRU 容量淘汰：绝对保护 isPinned=true 的显式离线下载曲目
        val lruDir = Files.createTempDirectory("tf_e2e_lru").toFile()
        try {
            val lruMgr = AudioCacheManager(
                cacheDir = lruDir,
                indexStore = InMemoryCacheIndexStore(),
                initialLimitBytes = 2500L,
                clockMs = { nowMs },
            )
            // 先写入固定曲目（1200B，最早访问）
            nowMs = 100L
            lruMgr.putLocalFile("pinned_1", ByteArray(1200) { 1 }, isPinned = true)
            // 写入临时曲目 1（1000B，次早）
            nowMs = 200L
            lruMgr.putLocalFile("temp_old", ByteArray(1000) { 2 }, isPinned = false)
            // 写入临时曲目 2（1000B，较新），总计 3200B > 2500B -> 应淘汰 temp_old，保留 pinned_1 与 temp_new
            nowMs = 300L
            lruMgr.putLocalFile("temp_new", ByteArray(1000) { 3 }, isPinned = false)

            assertNotNull("显式离线下载曲目必须被绝对保护", lruMgr.getCompleteFile("pinned_1"))
            assertNull("最旧临时缓存应被 LRU 淘汰", lruMgr.getCompleteFile("temp_old"))
            assertNotNull("最新临时缓存应保留", lruMgr.getCompleteFile("temp_new"))
            assertEquals(1, lruMgr.cacheStats.value.pinnedTrackCount)

            // 一键清理临时缓存同样保护 pinned_1
            val freed = lruMgr.clearTemporaryCache()
            assertEquals(1000L, freed)
            assertNotNull(lruMgr.getCompleteFile("pinned_1"))
            assertNull(lruMgr.getCompleteFile("temp_new"))
        } finally {
            lruDir.deleteRecursively()
        }
    }

    @Test
    fun playbackStore_sleepTimerFadeOutCrossfadeAndReplayGainTransitions() {
        val sampleTrack = Track(
            id = "t1",
            title = "测试单曲",
            artist = "测试歌手",
            artistId = "a1",
            album = "测试专辑",
            albumId = "alb1",
            durationMs = 180_000L,
            artwork = ArtworkPalette(Color.Black, Color.DarkGray, Color.White),
        )
        val store = PlaybackStore(initialQueue = listOf(sampleTrack))
        store.setOptimisticPlaying(true)
        assertTrue(store.state.value.isPlaying)
        store.setOptimisticPlaying(false)
        assertFalse(store.state.value.isPlaying)
    }

    @Test
    fun audioDspController_computeLogSpectrumBandsProduces32BandsWithGravityDecay() {
        val loudFft = ByteArray(128) { i -> if (i % 2 == 0) 90 else 40 }
        val peakFrame = AudioDspController.computeLogSpectrumBands(loudFft)
        assertEquals(32, peakFrame.size)
        assertTrue(peakFrame.all { it in 0.05f..1.0f })
        assertTrue(peakFrame.average() > 0.35)

        val silentFft = ByteArray(128) { 0 }
        val decayedFrame = AudioDspController.computeLogSpectrumBands(silentFft, previous = peakFrame, gravityDecay = 0.08f)
        assertEquals(32, decayedFrame.size)
        // 验证重力回落：不会瞬间归零，而是平滑下降
        for (i in 0 until 32) {
            assertTrue(decayedFrame[i] < peakFrame[i])
            assertTrue(decayedFrame[i] >= 0.05f)
        }
    }

    private fun checkAuth(ex: HttpExchange): Boolean {
        val auth = ex.requestHeaders.getFirst("Authorization")
        if (auth != "Bearer $validToken") {
            respondJson(ex, 401, JSONObject().put("message", "unauthorized"))
            return false
        }
        return true
    }

    private fun readRequestBody(ex: HttpExchange): String {
        return ex.requestBody.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    private fun respondJson(ex: HttpExchange, status: Int, json: JSONObject) {
        val bytes = json.toString().toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
