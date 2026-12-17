package com.trackferry.nativeapp.network

import com.trackferry.nativeapp.model.OutputKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientApiServiceTest {

    @Test
    fun parsesAuthAndPairingResponses() {
        val authJson = """
            {
              "token": "tf_dev_secret_token",
              "server_id": "srv-uuid-01",
              "device": { "id": "dev-123", "name": "Pixel 9" }
            }
        """.trimIndent()
        val auth = ClientApiService.parseAuthResponseJson(authJson)
        assertTrue(auth.ok)
        assertEquals("tf_dev_secret_token", auth.token)
        assertEquals("dev-123", auth.deviceId)
        assertEquals("srv-uuid-01", auth.serverId)

        val pairJson = """
            {
              "id": "pair-99",
              "code": "654321",
              "status": "approved",
              "expires_in": 180,
              "token": "tf_pair_token",
              "server_id": "srv-uuid-01",
              "device": { "id": "dev-456" }
            }
        """.trimIndent()
        val session = ClientApiService.parsePairingJson(pairJson, nowMs = 1_000_000L)
        assertEquals("pair-99", session.pairId)
        assertEquals("654321", session.code)
        assertEquals("approved", session.status)
        assertEquals("tf_pair_token", session.token)
        assertEquals("dev-456", session.deviceId)
        assertEquals(1_180_000L, session.expiresAtMs)
    }

    @Test
    fun parsesLibrarySyncOutputsLyricsAndComments() {
        val syncJson = """
            {
              "version": 12,
              "latest_version": 12,
              "full_sync": true,
              "has_more": false,
              "next_cursor": 0,
              "tracks": [
                {
                  "id": 42,
                  "title": "海风来信",
                  "artist": "测试乐队",
                  "album": "港湾",
                  "album_id": "alb-1",
                  "duration_ms": 215000,
                  "format": "flac",
                  "sample_rate": 96000,
                  "bits": 24,
                  "cover": "cov-42",
                  "favorite": true
                }
              ],
              "deleted_track_ids": [7],
              "albums": [
                { "id": "alb-1", "name": "港湾", "artist": "测试乐队", "tracks": 1 }
              ],
              "artists": [
                { "name": "测试乐队", "tracks": 1 }
              ],
              "playlists": [
                { "id": "pl-1", "name": "常听歌单", "count": 1 }
              ],
              "deleted_playlist_ids": ["pl-old"]
            }
        """.trimIndent()

        val payload = ClientApiService.parseLibrarySyncJson(
            body = syncJson,
            baseUrl = "http://192.168.1.10:18561",
            token = "tok123",
            qualityKey = "original",
        )
        assertEquals(12L, payload.version)
        assertTrue(payload.fullSync)
        assertFalse(payload.hasMore)
        assertEquals(1, payload.tracks.size)
        val track = payload.tracks.first()
        assertEquals("42", track.id)
        assertEquals("FLAC · 24bit/96kHz", track.qualityLabel)
        assertTrue(track.isFavorite)
        assertEquals("http://192.168.1.10:18561/api/client/v1/cover/cov-42?size=600", track.coverUrl)
        assertEquals("http://192.168.1.10:18561/api/client/v1/stream/42?quality=original", track.streamUrl)
        assertEquals(listOf("7"), payload.deletedTrackIds)
        assertEquals(listOf("pl-old"), payload.deletedPlaylistIds)

        val outputsJson = """
            {
              "speakers": [
                { "id": "sp-1", "type": "speaker", "name": "客厅小爱", "online": true, "current_title": "树洞" }
              ],
              "tvs": [
                { "id": "tv-1", "type": "tv", "kind": "tv", "name": "卧室电视", "online": false },
                { "id": "cast-1", "type": "tv", "kind": "dlna", "name": "客厅功放", "online": true }
              ],
              "now_ms": 1700000000000
            }
        """.trimIndent()
        val outputs = ClientApiService.parseOutputsJson(outputsJson)
        assertEquals(4, outputs.size)
        assertEquals(OutputKind.Local, outputs[0].kind)
        assertEquals(OutputKind.XiaoAi, outputs[1].kind)
        assertTrue(outputs[1].subtitle.contains("树洞"))
        assertEquals(OutputKind.Tv, outputs[2].kind)
        assertFalse(outputs[2].isOnline)
        assertEquals(OutputKind.Cast, outputs[3].kind)
        assertTrue(outputs[3].isOnline)

        val lyrics = ClientApiService.parseLyricsJson("""{"lrc":"[00:01.00]你好","translation":"[00:01.00]Hello","offset_ms":250}""")
        assertEquals("[00:01.00]你好", lyrics.lrc)
        assertEquals("[00:01.00]Hello", lyrics.translation)
        assertEquals(250L, lyrics.offsetMs)

        // Go comments.Page 真实结构（字段为 user/text/likes/at/total/more/next）
        val realCommentsJson = """
            {
              "on": true,
              "matched": "123456",
              "total": 88,
              "more": true,
              "next": 30,
              "items": [
                {"id": 9001, "user": "渡口旅人", "text": "夜航时的风声很温柔", "likes": 321, "at": 1700000000000}
              ]
            }
        """.trimIndent()
        val cmtPage = ClientApiService.parseCommentsPageJson(realCommentsJson)
        assertTrue(cmtPage.on)
        assertEquals(88L, cmtPage.total)
        assertTrue(cmtPage.more)
        assertEquals(30, cmtPage.nextOffset)
        assertEquals(1, cmtPage.items.size)
        assertEquals("渡口旅人", cmtPage.items.first().author)
        assertEquals("夜航时的风声很温柔", cmtPage.items.first().content)
        assertEquals(321, cmtPage.items.first().likeCount)
    }

    @Test
    fun buildsAuthenticatedMediaAndCoverUrls() {
        val api = ClientApiService()
        assertEquals(
            "https://music.example.com/api/client/v1/stream/42?quality=320",
            api.streamUrl("https://music.example.com/", "42", "320", "abc"),
        )
        assertEquals(
            "https://music.example.com/api/client/v1/cover/cov9?size=600",
            api.coverUrl("https://music.example.com", "cov9", 600, "abc"),
        )
        assertEquals(
            "https://music.example.com/api/client/v1/live?token=abc",
            api.liveEventsUrl("https://music.example.com", "abc"),
        )
    }

    @Test
    fun enforcesStrictPingOnlineCandidateMdnsAndChartContracts() {
        // 1. 反代返回 200 HTML 或缺 server_id 时必须判定不可达
        assertFalse(ClientApiService.parsePingJson("<html>Login</html>", 10).reachable)
        assertFalse(ClientApiService.parsePingJson("""{"version":"1.0.0"}""", 10).reachable)
        assertTrue(ClientApiService.parsePingJson("""{"server_id":"srv-01","version":"1.20.0"}""", 10).reachable)

        // 2. 在线搜索 Candidate.key、migu、subsonic-* 以及缺 format 不兜底 FLAC
        val searchJson = """
            {
              "online": [
                {"source":"migu","key":"migu:9981","title":"晴空","artist":"白昼","duration_ms":210000,"restricted":false},
                {"source":"subsonic-nas1","origin":"qq","key":"subsonic-nas1:abc","title":"星港","artist":"灯塔","duration_ms":198000}
              ]
            }
        """.trimIndent()
        val found = ClientApiService.parseSearchJson(searchJson, baseUrl = "http://192.168.1.2:18561")
        assertEquals(2, found.size)
        assertEquals("migu:9981", found[0].id)
        assertEquals("migu", found[0].sourceKey)
        assertEquals("咪咕", found[0].sourcePlatform)
        assertEquals("", found[0].qualityLabel)
        assertTrue(found[0].streamUrl!!.contains("/api/client/v1/stream/online%3Amigu%3A9981"))
        assertEquals("subsonic-nas1", found[1].sourceKey)
        assertEquals("qq", found[1].origin)

        // 3. 榜单详情真实 entries 与 summary 解析
        val chartJson = """
            {
              "platform":"netease",
              "key":"hot",
              "name":"热歌榜",
              "summary":{"total":2,"library":1,"online":1,"by_name":0,"missing":0},
              "entries":[
                {"rank":1,"state":"library","track_id":101,"title":"夜航","artist":"林舟","duration_ms":200000},
                {"rank":2,"state":"online","online":"netease:555","title":"远岸","artist":"海风","duration_ms":180000}
              ]
            }
        """.trimIndent()
        val boards = ClientApiService.parseChartsJson(chartJson, defaultPlatform = "netease", baseUrl = "http://192.168.1.2:18561")
        assertEquals(1, boards.size)
        assertEquals("hot", boards[0].key)
        assertEquals(2, boards[0].items.size)
        assertEquals("101", boards[0].items[0].track.id)
        assertEquals("netease:555", boards[0].items[1].track.id)
        assertEquals(1, boards[0].summary?.library)

        // 4. mDNS TXT 读取后端 port / client_proto，不误连 TV 18562 TLS 端口
        val srv = ServerDiscovery.parseTxtRecords(
            attrs = mapOf(
                "protocol" to "1".toByteArray(),
                "id" to "123456".toByteArray(),
                "name" to "客厅 NAS".toByteArray(),
                "port" to "18561".toByteArray(),
                "client_proto" to "1".toByteArray(),
                "server_id" to "srv-mdns-01".toByteArray(),
            ),
            resolvedHost = "192.168.1.10",
            resolvedPort = 18562,
            serviceName = "TrackFerry 123456",
        )
        assertEquals(18561, srv.port)
        assertEquals("srv-mdns-01", srv.serverId)
        assertEquals("客厅 NAS", srv.name)

        // 5. AudioCacheManager 复合主键 (trackId, quality) 隔离，切音质不误命中旧码率
        val tmpDir = kotlin.io.path.createTempDirectory("tf_cache_test").toFile()
        try {
            val cacheMgr = com.trackferry.nativeapp.data.AudioCacheManager(
                cacheDir = tmpDir,
                indexStore = com.trackferry.nativeapp.data.InMemoryCacheIndexStore(),
            )
            cacheMgr.putLocalFile("42", byteArrayOf(1, 2, 3, 4), quality = "original")
            cacheMgr.putLocalFile("42", byteArrayOf(5, 6), quality = "192")
            assertEquals(4L, cacheMgr.getCompleteFile("42", "original")?.length())
            assertEquals(2L, cacheMgr.getCompleteFile("42", "192")?.length())
            assertEquals(null, cacheMgr.getCompleteFile("42", "320"))
        } finally {
            tmpDir.deleteRecursively()
        }

        // 6. LyricsParser 解析 [offset:] 符合 LRC 规范与 PWA（正值提前 => 时间戳减去 offset）与纯文本歌词回退 + 间奏检测
        val offsetLines = com.trackferry.nativeapp.core.LyricsParser.parse("[offset:500]\n[00:05.00]第一句\n[00:25.00]第二句")
        assertEquals(2, offsetLines.size)
        assertEquals(4500L, offsetLines.first().startMs)
        assertEquals(24500L, offsetLines[1].startMs)
        assertTrue(com.trackferry.nativeapp.core.LyricsParser.isInterlude(offsetLines, activeIndex = 0, positionMs = 15_000L, offsetMs = 0L))
        val negOffsetLines = com.trackferry.nativeapp.core.LyricsParser.parse("[offset:-400]\n[00:01.00]延后一句")
        assertEquals(1400L, negOffsetLines.first().startMs)
        val plainLines = com.trackferry.nativeapp.core.LyricsParser.parse("这是无时间轴的第一句\n第二句歌词")
        assertEquals(2, plainLines.size)
        assertEquals(-1L, plainLines.first().startMs)
        assertEquals("这是无时间轴的第一句", plainLines.first().text)
    }

    @Test
    fun parsePlaylistEntriesAndChartsAndChorusContracts() {
        // 1. lists.List 解析 trackCount / coverId / guid
        val listJson = """
            {"playlists":[{"guid":"local:abc","name":"深夜书房","coverId":"cov_1","trackCount":12,"local":true}]}
        """.trimIndent()
        val pls = ClientApiService.parsePlaylistsJson(listJson)
        assertEquals(1, pls.size)
        assertEquals("local:abc", pls[0].guid)
        assertEquals(12, pls[0].trackCount)

        // 2. /api/library/playlists/{guid} 的 entries 完整解析曲库+在线+失效并保留 ref
        val detailJson = """
            {
              "guid": "local:abc",
              "name": "深夜书房",
              "resume": {"index": 1, "position_ms": 42000},
              "entries": [
                {"ref": "lib:42", "state": "library", "track": {"id": 42, "title": "夜航", "artist": "周杰伦 / 费玉清", "duration_ms": 210000}},
                {"ref": "on:netease:998", "state": "online", "key": "netease:998", "source": "netease", "title": "云端", "artist": "林风", "duration_ms": 180000},
                {"ref": "on:qq:777", "state": "missing", "title": "缺歌", "artist": "未知", "why": "全平台不可播"}
              ]
            }
        """.trimIndent()
        val entries = ClientApiService.parsePlaylistEntriesJson(detailJson, baseUrl = "http://10.0.0.2:18561")
        assertEquals(3, entries.size)
        assertEquals("lib:42", entries[0].second)
        assertEquals("on:netease:998", entries[1].second)
        assertEquals("on:qq:777", entries[2].second)
        assertEquals("missing", entries[2].first.sourceKey)
        assertEquals(null, entries[2].first.streamUrl)

        val detailPayload = ClientApiService.parsePlaylistDetailJson(detailJson, "fallback")
        assertEquals(1, detailPayload.lastPlayedIndex)
        assertEquals(42000L, detailPayload.lastPlayedPositionMs)

        // 2b. /api/library/playlists/{guid} 嵌套 list 子对象解包
        val nestedListJson = """
            {
              "list": {"guid": "fn:pl-9", "name": "飞牛精选", "description": "从飞牛同步"},
              "resume": {"index": 2, "position_ms": 15000},
              "entries": []
            }
        """.trimIndent()
        val nestedPayload = ClientApiService.parsePlaylistDetailJson(nestedListJson, "fallback")
        assertEquals("fn:pl-9", nestedPayload.id)
        assertEquals("飞牛精选", nestedPayload.name)
        assertEquals(2, nestedPayload.lastPlayedIndex)
        assertEquals(15000L, nestedPayload.lastPlayedPositionMs)

        // 3. 榜单 synced_ms + missing 不兜底 library + online 已含 by_name
        val chartJson = """
            {
              "platform": "netease",
              "key": "hot",
              "title": "热歌榜",
              "synced_ms": 1700000000000,
              "summary": {"total": 10, "library": 3, "online": 5, "by_name": 2, "missing": 2},
              "entries": [
                {"rank": 1, "state": "missing", "title": "下架歌", "artist": "歌手甲", "why": "版权下架"}
              ]
            }
        """.trimIndent()
        val boards = ClientApiService.parseChartsJson(chartJson, defaultPlatform = "netease", baseUrl = "http://10.0.0.2:18561")
        assertEquals(1, boards.size)
        assertTrue(boards[0].updatedLabel.isNotBlank())
        assertEquals("missing", boards[0].items[0].state)
        assertEquals("missing", boards[0].items[0].track.sourceKey)
        assertEquals(null, boards[0].items[0].track.streamUrl)

        // 4. 合唱歌手拆分与匹配
        val track = entries[0].first
        assertEquals(listOf("周杰伦", "费玉清"), com.trackferry.nativeapp.data.NetworkRepository.splitArtistNames(track.artist))
        assertTrue(com.trackferry.nativeapp.data.NetworkRepository.trackMatchesArtist(track, "费玉清"))
        assertTrue(com.trackferry.nativeapp.data.NetworkRepository.trackMatchesArtist(track, "周杰伦"))
    }

    @Test
    fun parsesLibraryOnlineSongsField() {
        // /api/library/online 真实返回结构：把在线候选歌曲放在 songs 字段
        val onlineResp = """
            {
              "songs": [
                {
                  "key": "netease:1859245",
                  "source": "netease",
                  "title": "海港微光",
                  "artist": "林雾",
                  "album": "白昼航线",
                  "duration_ms": 234000,
                  "cover": "https://img.example.com/1859245.jpg",
                  "restricted": false,
                  "dead": ""
                },
                {
                  "key": "kuwo:90210",
                  "source": "kuwo",
                  "title": "雨后初晴",
                  "artist": "陈屿",
                  "album": "晴空集",
                  "duration_ms": 198000,
                  "restricted": true,
                  "dead": "试听片段"
                }
              ],
              "sources": [{"source": "netease", "found": 1}, {"source": "kuwo", "found": 1}],
              "page": 1,
              "more": false
            }
        """.trimIndent()
        val parsed = ClientApiService.parseSearchJson(onlineResp, baseUrl = "http://192.168.1.2:18561")
        assertEquals(2, parsed.size)
        assertEquals("netease:1859245", parsed[0].id)
        assertEquals("海港微光", parsed[0].title)
        assertEquals("林雾", parsed[0].artist)
        assertEquals("白昼航线", parsed[0].album)
        assertEquals("netease", parsed[0].sourceKey)
        assertEquals("网易云", parsed[0].sourcePlatform)
        assertEquals("https://img.example.com/1859245.jpg", parsed[0].coverUrl)
        assertTrue(parsed[0].streamUrl!!.contains("/api/client/v1/stream/online%3Anetease%3A1859245"))
        assertFalse(parsed[0].restricted)

        assertEquals("kuwo:90210", parsed[1].id)
        assertEquals("kuwo", parsed[1].sourceKey)
        assertEquals("酷我", parsed[1].sourcePlatform)
        assertTrue(parsed[1].restricted)
        assertEquals("试听片段", parsed[1].dead)
    }

    @Test
    fun parsesSongTechAndPreservesOnlineKeyOverNumericId() {
        val tech = ClientApiService.parseSongTechJson(
            """
            {
              "format": "flac",
              "bits": 24,
              "sample_rate": 96000,
              "kbps": 2840,
              "tier": "hires",
              "label": "FLAC 24bit 96kHz",
              "known": true,
              "origin": "feiniu",
              "origin_name": "飞牛音乐",
              "upstream": "qq",
              "source": "subsonic-srv01"
            }
            """.trimIndent(),
        )
        assertEquals("hires", tech.tier)
        assertEquals("FLAC 24/96", tech.shortLabel())
        assertEquals("feiniu", tech.origin)
        assertEquals("飞牛音乐", tech.originName)
        assertEquals("qq", tech.upstream)
        assertEquals("subsonic-srv01", tech.source)
        assertTrue(tech.known)

        // 同时存在纯数字 id 与带冒号的 key 时，必须保留完整 key 作为在线曲目主键与取流引用
        val mixedResp = """
            {
              "songs": [
                {
                  "id": 991234,
                  "key": "subsonic-srv01:tx_991234",
                  "source": "subsonic-srv01",
                  "origin": "qq",
                  "title": "夜曲",
                  "artist": "周杰伦",
                  "note": "FLAC 无损",
                  "restricted": false
                }
              ]
            }
        """.trimIndent()
        val tracks = ClientApiService.parseSearchJson(mixedResp, baseUrl = "http://192.168.1.2:18561")
        assertEquals(1, tracks.size)
        assertEquals("subsonic-srv01:tx_991234", tracks[0].id)
        assertEquals("subsonic-srv01", tracks[0].sourceKey)
        assertEquals("qq", tracks[0].origin)
        assertEquals("QQ 音乐", tracks[0].sourcePlatform)
        assertEquals("FLAC 无损", tracks[0].note)
        assertTrue(tracks[0].streamUrl!!.contains("online%3Asubsonic-srv01%3Atx_991234"))
    }
}
