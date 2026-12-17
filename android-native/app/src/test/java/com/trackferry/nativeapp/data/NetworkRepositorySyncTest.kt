package com.trackferry.nativeapp.data

import com.sun.net.httpserver.HttpServer
import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.RouteKind
import com.trackferry.nativeapp.model.RouteStatus
import com.trackferry.nativeapp.model.ServerConfig
import com.trackferry.nativeapp.network.ClientApiService
import com.trackferry.nativeapp.network.RouteSelector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 大曲库同步与本机镜像读写回归测试：
 * 用 35,000 首虚构曲目走完「分页全量同步 -> 落盘多行镜像 -> 重启重读 -> 增量 catalog_tag 复用」，
 * 验证数据完整性、单页失败重试以及用时上限。
 */
class NetworkRepositorySyncTest {

    private lateinit var server: HttpServer
    private lateinit var filesDir: File

    private val totalTracks = 35_000
    private val totalAlbums = 500
    private val totalArtists = 250
    private val catalogTagValue = "tag-35k-v1"
    private val validToken = "tok-35k-test"
    private val serverId = "srv-35k-test"

    private val failPageOnce = AtomicBoolean(true)
    private val lastIncrementalCatalogParam = AtomicReference("")

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("tf_sync_35k").toFile()

        // 预先拼好首屏专辑和歌手 JSON 片段，避免测试服务端本身成为耗时瓶颈
        val albumsJson = buildString(totalAlbums * 96) {
            append('[')
            for (a in 0 until totalAlbums) {
                if (a > 0) append(',')
                val artistIdx = a % totalArtists
                append("{\"id\":\"alb-").append(a)
                append("\",\"name\":\"虚构专辑").append(a)
                append("\",\"artist\":\"虚构歌手").append(artistIdx)
                append("\",\"tracks\":").append(totalTracks / totalAlbums)
                append(",\"added_ms\":").append(1_700_000_000_000L + a)
                append('}')
            }
            append(']')
        }
        val artistsJson = buildString(totalArtists * 72) {
            append('[')
            for (ar in 0 until totalArtists) {
                if (ar > 0) append(',')
                append("{\"name\":\"虚构歌手").append(ar)
                append("\",\"tracks\":").append(totalTracks / totalArtists)
                append(",\"albums\":").append(totalAlbums / totalArtists)
                append('}')
            }
            append(']')
        }

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool()

            createContext("/api/client/v1/ping") { ex ->
                respond(ex, 200, """{"ok":true,"server_id":"$serverId","version":"1.20.0","protocol_version":"1"}""")
            }

            createContext("/api/client/v1/outputs") { ex ->
                respond(ex, 200, """{"speakers":[],"tvs":[]}""")
            }

            createContext("/api/lists/netease") { ex ->
                respond(ex, 200, """{"linked":false,"lists":[]}""")
            }

            createContext("/api/lists/netease/mine") { ex ->
                respond(ex, 200, """{"lists":[]}""")
            }

            createContext("/api/client/v1/library/sync") { ex ->
                val params = parseQuery(ex.requestURI.rawQuery.orEmpty())
                val since = params["since"]?.toLongOrNull() ?: 0L
                val cursor = params["cursor"]?.toLongOrNull() ?: 0L
                val limit = (params["limit"]?.toIntOrNull() ?: 1000).coerceIn(1, 1000)
                val catalogParam = params["catalog"].orEmpty()

                // 模拟增量同步：catalog_tag 一致时省略 albums/artists
                if (since > 0L && cursor == 0L) {
                    lastIncrementalCatalogParam.set(catalogParam)
                    val sameTag = catalogParam == catalogTagValue
                    val body = buildString {
                        append("{\"version\":100,\"latest_version\":100,\"full_sync\":false,\"has_more\":false,\"next_cursor\":0,")
                        append("\"tracks\":[],\"deleted_track_ids\":[],")
                        append("\"albums\":").append(if (sameTag) "[]" else albumsJson).append(',')
                        append("\"artists\":").append(if (sameTag) "[]" else artistsJson).append(',')
                        append("\"catalog_tag\":\"").append(catalogTagValue).append("\",")
                        append("\"playlists\":[],\"deleted_playlist_ids\":[]}")
                    }
                    respond(ex, 200, body)
                    return@createContext
                }

                // 故意让第 3 页第一次返回 500，验证单页失败重试不会作废整次同步
                if (cursor == 2000L && failPageOnce.compareAndSet(true, false)) {
                    respond(ex, 500, """{"error":"transient","message":"模拟偶发抖动"}""")
                    return@createContext
                }

                val startId = cursor.toInt() + 1
                val endId = minOf(totalTracks, startId + limit - 1)
                val hasMore = endId < totalTracks
                val nextCursor = if (hasMore) endId.toLong() else 0L

                val body = buildString((endId - startId + 1) * 180 + if (cursor == 0L) albumsJson.length + artistsJson.length else 64) {
                    append("{\"version\":100,\"latest_version\":100,\"full_sync\":true,\"has_more\":")
                    append(hasMore)
                    append(",\"next_cursor\":").append(nextCursor)
                    append(",\"tracks\":[")
                    for (id in startId..endId) {
                        if (id > startId) append(',')
                        val albIdx = (id - 1) % totalAlbums
                        val artIdx = albIdx % totalArtists
                        append("{\"id\":").append(id)
                        append(",\"title\":\"虚构曲目").append(id)
                        append("\",\"artist\":\"虚构歌手").append(artIdx)
                        append("\",\"album\":\"虚构专辑").append(albIdx)
                        append("\",\"album_id\":\"alb-").append(albIdx)
                        append("\",\"duration_ms\":210000,\"format\":\"flac\",\"sample_rate\":44100,\"bits\":16,\"disc_no\":1,\"track_no\":")
                        append(((id - 1) / totalAlbums) + 1)
                        append('}')
                    }
                    append("],\"deleted_track_ids\":[],\"albums\":")
                    append(if (cursor == 0L) albumsJson else "[]")
                    append(",\"artists\":")
                    append(if (cursor == 0L) artistsJson else "[]")
                    append(",\"catalog_tag\":\"")
                    append(if (cursor == 0L) catalogTagValue else "")
                    append("\",\"playlists\":[],\"deleted_playlist_ids\":[]}")
                }
                respond(ex, 200, body)
            }

            start()
        }
    }

    @After
    fun tearDown() {
        server.stop(0)
        filesDir.deleteRecursively()
    }

    @Test
    fun syncsWritesAndReloads35000TracksWithinBudget() = runBlocking {
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val cfg = ServerConfig(
            lanUrl = baseUrl,
            deviceToken = validToken,
            serverId = serverId,
            isSandboxMode = false,
            lanQuality = QualityTier.Original,
        )
        val route = RouteStatus(kind = RouteKind.Lan, activeUrl = baseUrl, serverId = serverId)
        val api = ClientApiService()
        val selector = RouteSelector(api)
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            // 1. 全量同步 35,000 首并落盘镜像
            val repo1 = NetworkRepository(
                filesDir = filesDir,
                apiService = api,
                routeSelector = selector,
                serverConfigProvider = { cfg },
                routeStatusProvider = { route },
                scope = scope1,
            )
            val syncStartNs = System.nanoTime()
            val syncRes = repo1.syncLibrary()
            val syncElapsedMs = (System.nanoTime() - syncStartNs) / 1_000_000L

            assertTrue("同步应成功，实际失败：${syncRes.exceptionOrNull()}", syncRes.isSuccess)
            assertEquals(totalTracks, syncRes.getOrThrow())
            val snap1 = repo1.library.value
            assertEquals(totalTracks, snap1.tracks.size)
            assertEquals(totalAlbums, snap1.albums.size)
            assertEquals(totalArtists, snap1.artists.size)
            assertEquals(totalTracks / totalAlbums, snap1.albums.first().trackIds.size)
            assertTrue("35,000 首全量同步+写镜像耗时 ${syncElapsedMs}ms 超过 20,000ms 上限", syncElapsedMs < 20_000L)

            val mirrorFile = File(filesDir, "library_mirror.json")
            assertTrue("镜像文件必须已落盘", mirrorFile.isFile && mirrorFile.length() > 0L)
            val lineCount = mirrorFile.bufferedReader().use { reader ->
                var n = 0
                while (reader.readLine() != null) n++
                n
            }
            assertEquals("第一行元信息 + 35,000 行曲目", totalTracks + 1, lineCount)

            // 2. 模拟冷启动：新建仓库从磁盘镜像重新读出全部 35,000 首
            val reloadStartNs = System.nanoTime()
            val repo2 = NetworkRepository(
                filesDir = filesDir,
                apiService = api,
                routeSelector = selector,
                serverConfigProvider = { cfg },
                routeStatusProvider = { route },
                scope = scope2,
            )
            repo2.awaitMirror()
            val reloadElapsedMs = (System.nanoTime() - reloadStartNs) / 1_000_000L

            val snap2 = repo2.library.value
            assertEquals(totalTracks, snap2.tracks.size)
            assertEquals(totalAlbums, snap2.albums.size)
            assertEquals(totalArtists, snap2.artists.size)
            assertEquals(totalTracks / totalAlbums, snap2.albums.first().trackIds.size)
            assertEquals("虚构曲目1", snap2.tracks.first().title)
            assertEquals("虚构曲目$totalTracks", snap2.tracks.last().title)
            assertTrue("35,000 首镜像重读耗时 ${reloadElapsedMs}ms 超过 10,000ms 上限", reloadElapsedMs < 10_000L)

            // 3. 重启后增量同步：应携带 catalog_tag，服务端不重发 albums/artists 时本地保持完整
            val incRes = repo2.syncLibrary()
            assertTrue(incRes.isSuccess)
            assertEquals(catalogTagValue, lastIncrementalCatalogParam.get())
            assertEquals(totalTracks, repo2.library.value.tracks.size)
            assertEquals(totalAlbums, repo2.library.value.albums.size)
            assertEquals(totalArtists, repo2.library.value.artists.size)
        } finally {
            scope1.cancel()
            scope2.cancel()
        }
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null else pair.substring(0, idx) to pair.substring(idx + 1)
        }.toMap()
    }

    private fun respond(ex: com.sun.net.httpserver.HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
