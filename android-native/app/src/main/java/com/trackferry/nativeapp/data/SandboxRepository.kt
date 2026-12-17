package com.trackferry.nativeapp.data

import androidx.compose.ui.graphics.Color
import com.trackferry.nativeapp.core.LyricsParser
import com.trackferry.nativeapp.core.PinyinSearch
import com.trackferry.nativeapp.model.Album
import com.trackferry.nativeapp.model.Artist
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.model.AuthResult
import com.trackferry.nativeapp.model.ChartBoard
import com.trackferry.nativeapp.model.ChartItem
import com.trackferry.nativeapp.model.CommentItem
import com.trackferry.nativeapp.model.LibrarySnapshot
import com.trackferry.nativeapp.model.LyricLine
import com.trackferry.nativeapp.model.NeteaseAccountPlaylist
import com.trackferry.nativeapp.model.NeteasePlaylist
import com.trackferry.nativeapp.model.OutputKind
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.PairingSession
import com.trackferry.nativeapp.model.PlayHistoryEntry
import com.trackferry.nativeapp.model.Playlist
import com.trackferry.nativeapp.model.SandboxSimulationState
import com.trackferry.nativeapp.model.SyncedPlaylistEntry
import com.trackferry.nativeapp.model.SyncedPlaylistSummary
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.network.ClientApiService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import kotlin.math.abs

/**
 * 0ms 同步就绪的免登录测试模式数据源：
 * 12 首虚构曲目、4 张专辑、5 位歌手、4 个含跨端进度的歌单、4 平台×4 榜单（每榜 8 首）、
 * 6 条点歌/播放历史、精准逐字时间标签 `<mm:ss.xx>` 双语歌词、网易云风热评、
 * 以及客厅小爱 Pro / 卧室电视接力目标。
 */
class SandboxRepository : TrackFerryRepository {

    private val initialTracks: List<Track> = listOf(
        Track(
            id = "tf-01",
            title = "树洞",
            artist = "林间信号",
            artistId = "art-linjian",
            album = "夜渡来信",
            albumId = "alb-yedu",
            durationMs = 59_000L,
            qualityLabel = "FLAC · 24bit/96kHz",
            artwork = ArtworkPalette(Color(0xFF1F4D53), Color(0xFF0E252B), Color(0xFF9AD9D8), styleId = 0),
            isFavorite = true,
            isOfflineCached = true,
            sourcePlatform = "曲库",
            sourceKey = "library",
            chordProfile = 0,
        ),
        Track(
            id = "tf-02",
            title = "雨后蘑菇",
            artist = "林间信号",
            artistId = "art-linjian",
            album = "夜渡来信",
            albumId = "alb-yedu",
            durationMs = 53_000L,
            qualityLabel = "FLAC · 24bit/96kHz",
            artwork = ArtworkPalette(Color(0xFF2E6E6C), Color(0xFF163B3D), Color(0xFFE6C5B2), styleId = 1),
            isFavorite = true,
            isOfflineCached = true,
            sourcePlatform = "曲库",
            sourceKey = "library",
            chordProfile = 1,
        ),
        Track(
            id = "tf-03",
            title = "调频九十八点六",
            artist = "林间信号",
            artistId = "art-linjian",
            album = "夜渡来信",
            albumId = "alb-yedu",
            durationMs = 64_000L,
            qualityLabel = "FLAC · 16bit/44.1kHz",
            sampleRateHz = 44_100,
            bitDepth = 16,
            artwork = ArtworkPalette(Color(0xFF2A5B6B), Color(0xFF122B36), Color(0xFF8FD3D6), styleId = 2),
            isFavorite = false,
            isOfflineCached = true,
            sourcePlatform = "飞牛音乐",
            sourceKey = "feiniu",
            chordProfile = 2,
        ),
        Track(
            id = "tf-04",
            title = "青灯港",
            artist = "白露舟",
            artistId = "art-bailuzhou",
            album = "潮汐回声",
            albumId = "alb-chaoxi",
            durationMs = 72_000L,
            qualityLabel = "FLAC · 24bit/192kHz",
            sampleRateHz = 192_000,
            artwork = ArtworkPalette(Color(0xFF1C3B66), Color(0xFF0D1D38), Color(0xFF7CB9E8), styleId = 3),
            isFavorite = true,
            isOfflineCached = false,
            sourcePlatform = "曲库",
            sourceKey = "library",
            chordProfile = 3,
        ),
        Track(
            id = "tf-05",
            title = "晚风邮局",
            artist = "白露舟",
            artistId = "art-bailuzhou",
            album = "潮汐回声",
            albumId = "alb-chaoxi",
            durationMs = 68_000L,
            qualityLabel = "FLAC · 24bit/96kHz",
            artwork = ArtworkPalette(Color(0xFF473568), Color(0xFF1E1633), Color(0xFFCBB6F2), styleId = 4),
            isFavorite = false,
            isOfflineCached = false,
            sourcePlatform = "网易云",
            sourceKey = "netease",
            chordProfile = 4,
        ),
        Track(
            id = "tf-06",
            title = "月色胶片",
            artist = "南岸留声机",
            artistId = "art-nanan",
            album = "微蓝夏至",
            albumId = "alb-weilan",
            durationMs = 61_000L,
            qualityLabel = "FLAC · 24bit/48kHz",
            sampleRateHz = 48_000,
            artwork = ArtworkPalette(Color(0xFF6B3E52), Color(0xFF2B1722), Color(0xFFF3B7C3), styleId = 5),
            isFavorite = true,
            isOfflineCached = true,
            sourcePlatform = "曲库",
            sourceKey = "library",
            chordProfile = 5,
        ),
        Track(
            id = "tf-07",
            title = "雾山行",
            artist = "南岸留声机",
            artistId = "art-nanan",
            album = "微蓝夏至",
            albumId = "alb-weilan",
            durationMs = 75_000L,
            qualityLabel = "FLAC · 24bit/96kHz",
            artwork = ArtworkPalette(Color(0xFF265C4E), Color(0xFF0F2B24), Color(0xFF9FE0B4), styleId = 6),
            isFavorite = false,
            isOfflineCached = false,
            sourcePlatform = "飞牛音乐",
            sourceKey = "feiniu",
            chordProfile = 6,
        ),
        Track(
            id = "tf-08",
            title = "深潜鲸歌（纯音乐）",
            artist = "深海电台",
            artistId = "art-shenhai",
            album = "海屿来客",
            albumId = "alb-haiyu",
            durationMs = 80_000L,
            qualityLabel = "FLAC · 24bit/192kHz",
            sampleRateHz = 192_000,
            artwork = ArtworkPalette(Color(0xFF224259), Color(0xFF0A1A26), Color(0xFFA7D8F0), styleId = 7),
            isFavorite = false,
            isOfflineCached = true,
            isInstrumental = true,
            sourcePlatform = "曲库",
            sourceKey = "library",
            chordProfile = 7,
        ),
        Track(
            id = "tf-09",
            title = "潮汐时钟",
            artist = "白露舟",
            artistId = "art-bailuzhou",
            album = "潮汐回声",
            albumId = "alb-chaoxi",
            durationMs = 66_000L,
            qualityLabel = "FLAC · 24bit/96kHz",
            artwork = ArtworkPalette(Color(0xFF234D69), Color(0xFF0F2433), Color(0xFF98D4F5), styleId = 0),
            isFavorite = true,
            isOfflineCached = false,
            sourcePlatform = "QQ 音乐",
            sourceKey = "qq",
            chordProfile = 1,
        ),
        Track(
            id = "tf-10",
            title = "夏末纸船",
            artist = "南岸留声机",
            artistId = "art-nanan",
            album = "微蓝夏至",
            albumId = "alb-weilan",
            durationMs = 58_000L,
            qualityLabel = "FLAC · 24bit/48kHz",
            sampleRateHz = 48_000,
            artwork = ArtworkPalette(Color(0xFF564266), Color(0xFF221A2B), Color(0xFFE8C4F0), styleId = 2),
            isFavorite = false,
            isOfflineCached = true,
            sourcePlatform = "酷我",
            sourceKey = "kuwo",
            chordProfile = 3,
        ),
        Track(
            id = "tf-11",
            title = "青石小渡",
            artist = "青石渡口",
            artistId = "art-qingshi",
            album = "海屿来客",
            albumId = "alb-haiyu",
            durationMs = 70_000L,
            qualityLabel = "FLAC · 24bit/96kHz",
            artwork = ArtworkPalette(Color(0xFF255950), Color(0xFF0F2924), Color(0xFFB5E8D5), styleId = 4),
            isFavorite = true,
            isOfflineCached = false,
            sourcePlatform = "曲库",
            sourceKey = "library",
            chordProfile = 5,
        ),
        Track(
            id = "tf-12",
            title = "灯塔微澜",
            artist = "青石渡口",
            artistId = "art-qingshi",
            album = "海屿来客",
            albumId = "alb-haiyu",
            durationMs = 63_000L,
            qualityLabel = "FLAC · 24bit/192kHz",
            sampleRateHz = 192_000,
            artwork = ArtworkPalette(Color(0xFF1E3E5C), Color(0xFF0B1C2E), Color(0xFF9AC5EB), styleId = 6),
            isFavorite = false,
            isOfflineCached = false,
            sourcePlatform = "酷狗",
            sourceKey = "kugou",
            chordProfile = 6,
        ),
    )

    private val initialAlbums: List<Album> = listOf(
        Album(
            id = "alb-yedu",
            title = "夜渡来信",
            artist = "林间信号",
            artistId = "art-linjian",
            year = 2025,
            trackIds = listOf("tf-01", "tf-02", "tf-03"),
            artwork = initialTracks[0].artwork,
            description = "在微雨与湖风之间录下的三封夜航信件，适合关灯佩戴耳机细听。",
        ),
        Album(
            id = "alb-chaoxi",
            title = "潮汐回声",
            artist = "白露舟",
            artistId = "art-bailuzhou",
            year = 2025,
            trackIds = listOf("tf-04", "tf-05", "tf-09"),
            artwork = initialTracks[3].artwork,
            description = "港口钟声、轮渡汽笛与晚风合成的蓝调民谣辑。",
        ),
        Album(
            id = "alb-weilan",
            title = "微蓝夏至",
            artist = "南岸留声机",
            artistId = "art-nanan",
            year = 2024,
            trackIds = listOf("tf-06", "tf-07", "tf-10"),
            artwork = initialTracks[5].artwork,
            description = "用老式磁带机重新母带化的三曲夏夜精选。",
        ),
        Album(
            id = "alb-haiyu",
            title = "海屿来客",
            artist = "深海电台",
            artistId = "art-shenhai",
            year = 2026,
            trackIds = listOf("tf-08", "tf-11", "tf-12"),
            artwork = initialTracks[7].artwork,
            description = "海岛声景与器乐合辑，面向夜间专注与助眠。",
        ),
    )

    private val initialArtists: List<Artist> = listOf(
        Artist("art-linjian", "林间信号", "独立声景与原声民谣组合，擅长用田野录音编织夜色。", 3, 1, initialTracks[0].artwork),
        Artist("art-bailuzhou", "白露舟", "海港叙事唱作人，以清冷吉他与长笛见长。", 3, 1, initialTracks[3].artwork),
        Artist("art-nanan", "南岸留声机", "复古模拟合成器与胶片质感编曲团队。", 3, 1, initialTracks[5].artwork),
        Artist("art-shenhai", "深海电台", "极简环境音乐与纯器乐实验计划。", 1, 1, initialTracks[7].artwork),
        Artist("art-qingshi", "青石渡口", "江南水乡独立乐队，融合木吉他与自然水声采样。", 2, 1, initialTracks[10].artwork),
    )

    private val initialPlaylists: List<Playlist> = listOf(
        Playlist(
            id = "pl-night-ferry",
            name = "夜渡听海 · 深夜常驻",
            description = "跨端进度已同步至第 2 首 0:23",
            trackIds = listOf("tf-01", "tf-02", "tf-04", "tf-06", "tf-08", "tf-11"),
            artwork = initialTracks[0].artwork,
            lastPlayedIndex = 1,
            lastPlayedPositionMs = 23_000L,
            updatedLabel = "刚才同步自客厅电视",
        ),
        Playlist(
            id = "pl-mist-morning",
            name = "晨雾清茶 · 无损精选",
            description = "24bit/96kHz 以上高解析曲目合集",
            trackIds = listOf("tf-02", "tf-03", "tf-05", "tf-07", "tf-09"),
            artwork = initialTracks[1].artwork,
            lastPlayedIndex = 2,
            lastPlayedPositionMs = 18_500L,
            updatedLabel = "昨天同步自书房桌面端",
        ),
        Playlist(
            id = "pl-focus-flow",
            name = "代码与雨声",
            description = "舒缓器乐与低密度人声",
            trackIds = listOf("tf-08", "tf-07", "tf-01", "tf-04", "tf-12"),
            artwork = initialTracks[7].artwork,
            lastPlayedIndex = 0,
            lastPlayedPositionMs = 12_000L,
            updatedLabel = "3 天前同步自客厅小爱",
        ),
        Playlist(
            id = "pl-weekend-drive",
            name = "海滨公路 · 车载巡航",
            description = "周末沿海岸线自驾的松弛歌单",
            trackIds = listOf("tf-09", "tf-10", "tf-11", "tf-12", "tf-06"),
            artwork = initialTracks[8].artwork,
            lastPlayedIndex = 1,
            lastPlayedPositionMs = 31_000L,
            updatedLabel = "上周同步自车载端",
        ),
    )

    private val lyricsByTrackId: Map<String, List<LyricLine>> = mapOf(
        "tf-01" to LyricsParser.parse(
            """
            [00:02.00]<00:02.00>把<00:02.60>秘<00:03.20>密<00:03.90>说<00:04.50>给<00:05.10>树<00:05.80>洞
            [00:07.20]<00:07.20>它<00:07.90>从<00:08.50>来<00:09.10>不<00:09.80>回<00:10.50>答
            [00:12.00]<00:12.00>可<00:12.60>是<00:13.20>春<00:13.90>天<00:14.50>来<00:15.10>的<00:15.70>时<00:16.30>候
            [00:17.50]<00:17.50>满<00:18.20>树<00:18.90>都<00:19.60>开<00:20.30>了<00:21.00>花
            [00:23.00]<00:23.00>树<00:24.20>洞
            [00:26.50]<00:26.50>替<00:27.10>我<00:27.70>记<00:28.30>得<00:28.90>那<00:29.50>年<00:30.10>的<00:30.60>晚<00:31.00>风
            [00:31.20]<00:31.20>潮<00:31.90>水<00:32.60>退<00:33.30>去<00:34.00>后<00:34.70>岸<00:35.30>边<00:35.90>亮<00:36.40>灯
            [00:36.80]<00:36.80>小<00:37.50>鱼<00:38.20>游<00:38.90>过<00:39.60>水<00:40.30>纹<00:41.00>轻<00:41.70>缝
            [00:42.50]<00:42.50>不<00:43.20>必<00:43.90>急<00:44.60>着<00:45.30>抵<00:46.00>达<00:46.70>彼<00:47.40>岸
            [00:48.00]<00:48.00>此<00:48.80>刻<00:49.60>正<00:50.40>好<00:51.20>听<00:52.00>见<00:52.80>回<00:53.60>声
            """.trimIndent(),
            """
            [00:02.00]Whisper every secret into the hollow tree
            [00:07.20]It never says a word in return
            [00:12.00]Yet when spring finally arrives
            [00:17.50]Every branch blooms into light
            [00:23.00]Hollow tree
            [00:26.50]Keep the evening breeze for me
            [00:31.20]A lantern glows as the tide recedes
            [00:36.80]A little fish stitches time across the ripples
            [00:42.50]No need to hurry to the far shore
            [00:48.00]Right now the echo is enough
            """.trimIndent(),
        ),
        "tf-02" to LyricsParser.parse(
            """
            [00:01.50]<00:01.50>地<00:02.10>上<00:02.70>冒<00:03.30>出<00:03.90>小<00:04.50>小<00:05.10>的<00:05.70>伞
            [00:07.00]<00:07.00>我<00:07.60>们<00:08.20>蹲<00:08.80>下<00:09.40>来<00:10.00>看<00:10.60>了<00:11.20>很<00:11.80>久
            [00:14.00]<00:14.00>世<00:14.80>界<00:15.60>那<00:16.40>么<00:17.20>大
            [00:18.20]<00:18.20>这<00:19.00>里<00:19.80>刚<00:20.60>刚<00:21.40>好
            [00:22.80]<00:22.80>雨<00:23.40>滴<00:24.00>滚<00:24.60>落<00:25.20>进<00:25.80>青<00:26.40>苔<00:27.00>里
            [00:28.00]<00:28.00>空<00:28.70>气<00:29.40>里<00:30.10>有<00:30.80>松<00:31.50>针<00:32.20>清<00:33.00>甜
            [00:34.00]<00:34.00>云<00:34.80>层<00:35.60>散<00:36.40>开<00:37.20>一<00:38.00>角<00:38.80>晴<00:39.40>空
            [00:40.00]<00:40.00>把<00:40.80>下<00:41.60>午<00:42.40>折<00:43.20>成<00:44.00>一<00:44.80>只<00:45.60>纸<00:46.40>船
            """.trimIndent(),
            """
            [00:01.50]Tiny umbrellas sprout across the damp earth
            [00:07.00]We crouched down and watched for a long while
            [00:14.00]The world is vast
            [00:18.20]Yet right here fits just right
            [00:22.80]Raindrops roll from leaf tips into the moss
            [00:28.00]Pine needles and sweet earth fill the air
            [00:34.00]Clouds part to reveal a corner of clear sky
            [00:40.00]Folding the whole afternoon into a paper boat
            """.trimIndent(),
        ),
        "tf-03" to LyricsParser.parse(
            """
            [00:02.00]<00:02.00>旋<00:02.60>钮<00:03.20>转<00:03.80>过<00:04.40>九<00:05.00>十<00:05.60>八<00:06.20>点<00:06.80>六
            [00:07.50]<00:07.50>深<00:08.20>夜<00:08.90>电<00:09.60>台<00:10.30>传<00:11.00>来<00:11.70>海<00:12.40>浪
            [00:13.20]<00:13.20>电<00:13.90>流<00:14.60>沙<00:15.30>沙<00:16.00>像<00:16.70>旧<00:17.40>信<00:18.10>纸
            [00:19.00]<00:19.00>有<00:19.80>人<00:20.60>在<00:21.40>远<00:22.20>方<00:23.00>点<00:23.80>亮<00:24.60>灯
            [00:25.50]<00:25.50>如<00:26.30>果<00:27.10>你<00:27.90>听<00:28.70>见<00:29.50>这<00:30.30>频<00:31.10>率
            [00:32.00]<00:32.00>请<00:32.90>把<00:33.80>今<00:34.70>夜<00:35.60>交<00:36.50>给<00:37.40>晚<00:38.30>风
            """.trimIndent(),
            """
            [00:02.00]Tuning the dial past ninety-eight point six
            [00:07.50]Midnight radio carries waves from afar
            [00:13.20]Static crackles like turning old letters
            [00:19.00]Someone lights a desk lamp in another city
            [00:25.50]If you happen to catch this frequency
            [00:32.00]Hand tonight's weariness over to the breeze
            """.trimIndent(),
        ),
        "tf-04" to LyricsParser.parse(
            """
            [00:02.20]<00:02.20>青<00:02.90>灯<00:03.60>港<00:04.30>的<00:05.00>雾<00:05.70>在<00:06.40>午<00:07.10>夜<00:07.60>降
            [00:08.00]<00:08.00>最<00:08.80>后<00:09.60>一<00:10.40>班<00:11.20>渡<00:12.00>轮<00:12.80>拉<00:13.60>响
            [00:14.50]<00:14.50>水<00:15.30>面<00:16.10>把<00:16.90>月<00:17.70>光<00:18.50>拆<00:19.30>成<00:20.10>银
            [00:21.00]<00:21.00>每<00:21.80>一<00:22.60>片<00:23.40>都<00:24.20>写<00:25.00>着<00:25.80>你<00:26.80>名
            [00:28.00]<00:28.00>锚<00:29.00>链<00:30.00>轻<00:31.00>响<00:32.00>夜<00:33.00>色<00:34.00>温<00:35.00>柔
            """.trimIndent(),
            """
            [00:02.20]Mist settles over Green Lantern Harbor at midnight
            [00:08.00]The last ferry sounds its low horn
            [00:14.50]Ripples shatter the moonlight into silver
            [00:21.00]Every shard bears an unsent name
            [00:28.00]Anchor chains chime softly in the tender night
            """.trimIndent(),
        ),
        "tf-05" to LyricsParser.parse(
            """
            [00:02.00]<00:02.00>晚<00:02.80>风<00:03.60>邮<00:04.40>局<00:05.20>日<00:06.00>落<00:06.80>开<00:07.60>门
            [00:08.50]<00:08.50>邮<00:09.30>戳<00:10.10>是<00:10.90>褪<00:11.70>色<00:12.50>橘<00:13.30>印<00:14.10>章
            [00:15.00]<00:15.00>寄<00:15.90>给<00:16.80>十<00:17.70>年<00:18.60>后<00:19.50>的<00:20.40>老<00:21.30>歌
            [00:22.00]<00:22.00>愿<00:23.00>你<00:24.00>记<00:25.00>得<00:26.00>此<00:27.00>刻<00:28.00>心<00:29.00>跳
            """.trimIndent(),
        ),
        "tf-06" to LyricsParser.parse(
            """
            [00:01.80]<00:01.80>月<00:02.60>色<00:03.40>在<00:04.20>胶<00:05.00>片<00:05.80>上<00:06.60>显<00:07.40>影
            [00:08.00]<00:08.00>颗<00:08.80>粒<00:09.60>间<00:10.40>藏<00:11.20>夏<00:12.00>夜<00:12.80>蝉<00:13.60>鸣
            [00:14.20]<00:14.20>按<00:15.00>下<00:15.80>快<00:16.60>门<00:17.40>留<00:18.20>住<00:19.00>倒<00:19.80>影
            [00:20.50]<00:20.50>时<00:21.40>间<00:22.30>放<00:23.20>慢<00:24.10>了<00:25.00>呼<00:26.00>吸
            """.trimIndent(),
        ),
        "tf-07" to LyricsParser.parse(
            """
            [00:02.00]<00:02.00>清<00:02.80>晨<00:03.60>五<00:04.40>点<00:05.20>踏<00:06.00>入<00:06.80>雾<00:07.60>径
            [00:08.40]<00:08.40>竹<00:09.20>林<00:10.00>深<00:10.80>处<00:11.60>清<00:12.40>脆<00:13.20>泉<00:14.00>声
            [00:15.00]<00:15.00>远<00:15.90>处<00:16.80>山<00:17.70>脊<00:18.60>镀<00:19.50>上<00:20.40>淡<00:21.20>青
            [00:22.00]<00:22.00>每<00:23.00>一<00:24.00>步<00:25.00>都<00:26.00>在<00:27.00>画<00:28.00>卷<00:29.00>里
            """.trimIndent(),
        ),
        "tf-09" to LyricsParser.parse(
            """
            [00:02.00]<00:02.00>潮<00:02.70>汐<00:03.40>拨<00:04.10>动<00:04.80>港<00:05.50>口<00:06.20>的<00:06.90>钟
            [00:08.00]<00:08.00>涨<00:08.80>落<00:09.60>之<00:10.40>间<00:11.20>风<00:12.00>声<00:12.80>轻<00:13.60>涌
            [00:15.00]<00:15.00>你<00:15.90>说<00:16.80>星<00:17.70>光<00:18.60>会<00:19.50>指<00:20.40>引<00:21.30>舟
            [00:23.00]<00:23.00>回<00:24.00>到<00:25.00>最<00:26.00>温<00:27.00>暖<00:28.00>的<00:29.00>港<00:30.00>口
            """.trimIndent(),
            """
            [00:02.00]The tide turns the harbor clock
            [00:08.00]Between ebb and flow the wind rises softly
            [00:15.00]You said starlight would guide the boat
            [00:23.00]Back to the warmest harbor
            """.trimIndent(),
        ),
        "tf-10" to LyricsParser.parse(
            """
            [00:01.80]<00:01.80>夏<00:02.50>末<00:03.20>溪<00:03.90>边<00:04.60>放<00:05.30>一<00:06.00>只<00:06.70>船
            [00:07.80]<00:07.80>载<00:08.60>着<00:09.40>橘<00:10.20>子<00:11.00>汽<00:11.80>水<00:12.60>微<00:13.40>甜
            [00:14.60]<00:14.60>云<00:15.50>影<00:16.40>漂<00:17.30>过<00:18.20>石<00:19.10>桥<00:20.00>之<00:20.90>下
            [00:22.00]<00:22.00>蝉<00:23.00>声<00:24.00>慢<00:25.00>慢<00:26.00>落<00:27.00>进<00:28.00>晚<00:29.00>霞
            """.trimIndent(),
        ),
        "tf-11" to LyricsParser.parse(
            """
            [00:02.00]<00:02.00>青<00:02.70>石<00:03.40>台<00:04.10>阶<00:04.80>映<00:05.50>着<00:06.20>灯<00:06.90>影
            [00:08.20]<00:08.20>乌<00:09.00>篷<00:09.80>轻<00:10.60>摇<00:11.40>划<00:12.20>破<00:13.00>微<00:13.80>明
            [00:15.00]<00:15.00>茶<00:15.90>烟<00:16.80>袅<00:17.70>袅<00:18.60>漫<00:19.50>过<00:20.40>长<00:21.30>堤
            [00:22.50]<00:22.50>一<00:23.40>曲<00:24.30>清<00:25.20>弦<00:26.10>送<00:27.00>走<00:27.90>细<00:28.80>雨
            """.trimIndent(),
            """
            [00:02.00]Lanterns reflect across the bluestone steps
            [00:08.20]A black-awning boat glides through the dawn
            [00:15.00]Tea steam drifts softly along the embankment
            [00:22.50]A gentle melody sees off the fine rain
            """.trimIndent(),
        ),
        "tf-12" to LyricsParser.parse(
            """
            [00:02.00]<00:02.00>灯<00:02.80>塔<00:03.60>在<00:04.40>礁<00:05.20>石<00:06.00>上<00:06.80>守<00:07.60>望
            [00:08.80]<00:08.80>光<00:09.60>束<00:10.40>扫<00:11.20>过<00:12.00>微<00:12.80>澜<00:13.60>海<00:14.40>面
            [00:15.60]<00:15.60>远<00:16.50>航<00:17.40>的<00:18.30>船<00:19.20>鸣<00:20.10>笛<00:21.00>致<00:21.90>意
            [00:23.00]<00:23.00>风<00:24.00>浪<00:25.00>之<00:26.00>外<00:27.00>皆<00:28.00>是<00:29.00>宁<00:30.00>静
            """.trimIndent(),
        ),
    )

    private val commentsMap = MutableStateFlow<Map<String, List<CommentItem>>>(
        mapOf(
            "tf-01" to listOf(
                CommentItem("c1", "渡口守夜人", "「可是春天来的时候，满树都开了花」——每次下班路上听到这句，耳机里就像真的起风了。", 4821, "2 小时前", tag = "热评"),
                CommentItem("c2", "青瓷小鱼", "在 NAS 里存了 24bit/96kHz 母带，夜渡深青主题配 AGSL 水面波纹绝配。", 2319, "昨天", tag = "精选"),
                CommentItem("c3", "北纬三十度", "把秘密说给树洞，把歌单交给 TrackFerry，回家切客厅小爱无缝接力太舒服了。", 1140, "3 天前"),
                CommentItem("c4", "林间微光", "前奏那几声低音和弦一出来，整个人瞬间安静下来。", 876, "5 天前"),
            ),
            "tf-02" to listOf(
                CommentItem("c5", "晴空纸船", "切到晨雾青主题听《雨后蘑菇》，满屏清透的淡湖青，真的像雨后刚放晴。", 3190, "1 小时前", tag = "热评"),
                CommentItem("c6", "松针与茶", "「世界那么大，这里刚刚好」——很温柔的治愈感。", 1842, "2 天前"),
            ),
            "tf-04" to listOf(
                CommentItem("c7", "潮汐观测员", "24bit/192kHz 细节拉满，人声和低频层次分明。", 1520, "昨天", tag = "热评"),
                CommentItem("c8", "晚航轮渡", "每次加班到十一点听《青灯港》，都会觉得城市安静下来了。", 945, "4 天前"),
            ),
            "tf-09" to listOf(
                CommentItem("c9", "海岸线旅人", "《潮汐时钟》的副歌鼓点像极了拍岸的海浪，开车听太上头。", 2104, "3 小时前", tag = "热评"),
            ),
            "tf-11" to listOf(
                CommentItem("c10", "烟雨江南客", "青石渡口的木吉他泛音太通透了，闭眼就是清晨的乌篷船。", 1680, "5 小时前", tag = "热评"),
            ),
        )
    )

    private val initialNeteasePlaylists: List<NeteasePlaylist> by lazy {
        val now = System.currentTimeMillis()
        val likedEntries = listOf(
            SyncedPlaylistEntry(
                ref = "ne-like-1",
                title = initialTracks[0].title,
                artist = initialTracks[0].artist,
                album = initialTracks[0].album,
                durationMs = initialTracks[0].durationMs,
                state = "library",
                track = initialTracks[0],
            ),
            SyncedPlaylistEntry(
                ref = "ne-like-2",
                title = initialTracks[1].title,
                artist = initialTracks[1].artist,
                album = initialTracks[1].album,
                durationMs = initialTracks[1].durationMs,
                state = "library",
                track = initialTracks[1],
            ),
            SyncedPlaylistEntry(
                ref = "ne-like-3",
                title = initialTracks[3].title,
                artist = initialTracks[3].artist,
                album = initialTracks[3].album,
                durationMs = initialTracks[3].durationMs,
                state = "library",
                track = initialTracks[3],
            ),
            SyncedPlaylistEntry(
                ref = "ne-like-4",
                title = "灯塔与雾",
                artist = "潮汐电台",
                album = "海雾信号",
                durationMs = 248_000L,
                state = "online",
                sourcePlatform = "网易云",
                track = initialTracks[5],
            ),
            SyncedPlaylistEntry(
                ref = "ne-like-5",
                title = "晚班渡轮（未发行 Demo）",
                artist = "旧港乐队",
                album = "港湾记录",
                durationMs = 212_000L,
                state = "missing",
            ),
        )
        val nightEntries = listOf(
            SyncedPlaylistEntry(
                ref = "ne-night-1",
                title = initialTracks[2].title,
                artist = initialTracks[2].artist,
                album = initialTracks[2].album,
                durationMs = initialTracks[2].durationMs,
                state = "library",
                track = initialTracks[2],
            ),
            SyncedPlaylistEntry(
                ref = "ne-night-2",
                title = initialTracks[4].title,
                artist = initialTracks[4].artist,
                album = initialTracks[4].album,
                durationMs = initialTracks[4].durationMs,
                state = "library",
                track = initialTracks[4],
            ),
            SyncedPlaylistEntry(
                ref = "ne-night-3",
                title = "纸船驶向深蓝",
                artist = "白露弦乐",
                album = "夏末水声",
                durationMs = 236_000L,
                state = "online",
                sourcePlatform = "QQ 音乐",
                track = initialTracks[6],
            ),
        )
        listOf(
            NeteasePlaylist(
                id = "mirror:ne:liked",
                name = "我喜欢的音乐",
                trackCount = likedEntries.size,
                liked = true,
                syncedAtMs = now - 18 * 60_000L,
                artwork = initialTracks[0].artwork,
                entries = likedEntries,
                summary = SyncedPlaylistSummary(total = 5, library = 3, online = 1, byName = 0, missing = 1),
            ),
            NeteasePlaylist(
                id = "mirror:ne:28491032",
                name = "夜航民谣选",
                trackCount = nightEntries.size,
                liked = false,
                syncedAtMs = now - 3 * 3600_000L,
                artwork = initialTracks[2].artwork,
                entries = nightEntries,
                summary = SyncedPlaylistSummary(total = 3, library = 2, online = 1, byName = 0, missing = 0),
            ),
        )
    }

    private val initialNeteaseAccountPlaylists: List<NeteaseAccountPlaylist> by lazy {
        listOf(
            NeteaseAccountPlaylist(
                id = "liked",
                name = "我喜欢的音乐",
                count = 5,
                liked = true,
                mine = true,
                followed = true,
                artwork = initialTracks[0].artwork,
            ),
            NeteaseAccountPlaylist(
                id = "28491032",
                name = "夜航民谣选",
                count = 3,
                liked = false,
                mine = true,
                followed = true,
                artwork = initialTracks[2].artwork,
            ),
            NeteaseAccountPlaylist(
                id = "91028374",
                name = "雨天听钢琴与木吉他",
                count = 4,
                liked = false,
                mine = false,
                owner = "渡口收藏家",
                followed = false,
                artwork = initialTracks[4].artwork,
            ),
        )
    }

    private val _library = MutableStateFlow(
        LibrarySnapshot(
            tracks = initialTracks,
            albums = initialAlbums,
            artists = initialArtists,
            playlists = initialPlaylists,
            neteasePlaylists = initialNeteasePlaylists,
            neteaseLinked = true,
            neteaseAccountPlaylists = initialNeteaseAccountPlaylists,
            downloadedTrackIds = initialTracks.filter { it.isOfflineCached }.map { it.id }.toSet(),
            cacheUsedMb = 290,
        )
    )
    override val library: StateFlow<LibrarySnapshot> = _library.asStateFlow()

    private val _outputTargets = MutableStateFlow(
        listOf(
            OutputTarget("local", "本机", "这台设备", OutputKind.Local, isOnline = true, volume = 1f),
            OutputTarget("xiaoai-living", "客厅小爱", "小爱音箱", OutputKind.XiaoAi, isOnline = true, volume = 0.62f),
            OutputTarget("tv-bedroom", "卧室电视", "TrackFerry TV", OutputKind.Tv, isOnline = true, volume = 0.55f),
        )
    )
    override val outputTargets: StateFlow<List<OutputTarget>> = _outputTargets.asStateFlow()

    private val _simulation = MutableStateFlow(SandboxSimulationState())
    override val simulation: StateFlow<SandboxSimulationState> = _simulation.asStateFlow()

    private val nowMs = System.currentTimeMillis()
    private val _playHistory = MutableStateFlow(
        listOf(
            PlayHistoryEntry(
                id = "hist-init-1",
                trackId = "tf-01",
                title = "树洞",
                artist = "林间信号",
                album = "夜渡来信",
                sourceLabel = "曲库",
                outputName = "本机",
                playedAtMs = nowMs - 4 * 60_000L,
                artwork = initialTracks[0].artwork,
            ),
            PlayHistoryEntry(
                id = "hist-init-2",
                trackId = "tf-02",
                title = "雨后蘑菇",
                artist = "林间信号",
                album = "夜渡来信",
                sourceLabel = "曲库",
                outputName = "客厅小爱 Pro",
                playedAtMs = nowMs - 18 * 60_000L,
                artwork = initialTracks[1].artwork,
            ),
            PlayHistoryEntry(
                id = "hist-init-3",
                trackId = "tf-04",
                title = "青灯港",
                artist = "白露舟",
                album = "潮汐回声",
                sourceLabel = "曲库",
                outputName = "卧室电视",
                playedAtMs = nowMs - 45 * 60_000L,
                artwork = initialTracks[3].artwork,
            ),
            PlayHistoryEntry(
                id = "hist-init-4",
                trackId = "tf-09",
                title = "潮汐时钟",
                artist = "白露舟",
                album = "潮汐回声",
                sourceLabel = "QQ 音乐",
                outputName = "本机",
                playedAtMs = nowMs - 2 * 3600_000L,
                artwork = initialTracks[8].artwork,
            ),
            PlayHistoryEntry(
                id = "hist-init-5",
                trackId = "tf-11",
                title = "青石小渡",
                artist = "青石渡口",
                album = "海屿来客",
                sourceLabel = "曲库",
                outputName = "客厅小爱 Pro",
                playedAtMs = nowMs - 5 * 3600_000L,
                artwork = initialTracks[10].artwork,
            ),
            PlayHistoryEntry(
                id = "hist-init-6",
                trackId = "tf-06",
                title = "月色胶片",
                artist = "南岸留声机",
                album = "微蓝夏至",
                sourceLabel = "曲库",
                outputName = "本机",
                playedAtMs = nowMs - 12 * 3600_000L,
                artwork = initialTracks[5].artwork,
            ),
        )
    )
    override val playHistory: StateFlow<List<PlayHistoryEntry>> = _playHistory.asStateFlow()

    override fun getTrack(trackId: String): Track? {
        return _library.value.tracks.firstOrNull { it.id == trackId }
    }

    override fun getLyrics(trackId: String): List<LyricLine> {
        if (_simulation.value.forceInstrumental) return emptyList()
        val track = getTrack(trackId)
        if (track?.isInstrumental == true) return emptyList()
        val baseId = trackId.removePrefix("online-")
        return lyricsByTrackId[trackId] ?: lyricsByTrackId[baseId].orEmpty()
    }

    override fun getComments(trackId: String): List<CommentItem> {
        val baseId = trackId.removePrefix("online-")
        return commentsMap.value[trackId]
            ?: commentsMap.value[baseId]
            ?: listOf(
                CommentItem("c-default-1", "夜渡听众", "深夜单曲循环中，水面波纹跟着旋律轻轻荡漾。", 612, "刚刚", tag = "热评"),
                CommentItem("c-default-2", "声景收藏家", "无损母带的空气感非常通透，推荐配合「清澈人声」或「原声直出」EQ。", 328, "昨天"),
            )
    }

    override fun getCharts(platform: String): List<ChartBoard> {
        val tracks = _library.value.tracks
        val sourceKey = ClientApiService.normalizeSourceKey(platform)
        val displayPlatform = ClientApiService.sourceDisplayName(sourceKey).let {
            if (it == "曲库") platform.ifBlank { "网易云" } else it
        }
        val shift = when (sourceKey) {
            "netease" -> 0
            "kuwo" -> 2
            "kugou" -> 4
            "qq" -> 6
            else -> 1
        }
        val count = minOf(8, tracks.size)
        fun rotated(offset: Int): List<ChartItem> {
            return List(count) { idx ->
                val base = tracks[(idx + shift + offset) % tracks.size]
                ChartItem(
                    rank = idx + 1,
                    delta = 0,
                    track = base.copy(
                        sourcePlatform = displayPlatform,
                        sourceKey = if (sourceKey == "library") "netease" else sourceKey,
                    ),
                )
            }
        }
        val specs = when (sourceKey) {
            "kuwo" -> listOf(
                Triple("hot", "热歌榜", 0),
                Triple("new", "新歌榜", 3),
                Triple("soaring", "飙升榜", 5),
                Triple("sales", "畅销榜", 7),
            )
            "kugou" -> listOf(
                Triple("hot", "TOP500", 0),
                Triple("new", "新歌榜", 3),
                Triple("soaring", "飙升榜", 5),
                Triple("viral", "网络红歌榜", 7),
            )
            "qq" -> listOf(
                Triple("hot", "热歌榜", 0),
                Triple("new", "新歌榜", 3),
                Triple("soaring", "飙升榜", 5),
                Triple("pop", "流行指数榜", 7),
            )
            else -> listOf(
                Triple("hot", "热歌榜", 0),
                Triple("new", "新歌榜", 3),
                Triple("soaring", "飙升榜", 5),
                Triple("original", "原创榜", 7),
            )
        }
        return specs.map { (key, title, offset) ->
            ChartBoard(
                platform = displayPlatform,
                boardName = title,
                updatedLabel = "今日 08:00 更新",
                items = rotated(offset),
                key = key,
            )
        }
    }

    override fun getOnlineSearchResults(query: String): List<Track> {
        val q = query.trim()
        val base = _library.value.tracks
        val matched = if (q.isEmpty()) base.take(6) else PinyinSearch.searchTracks(base, q)
        val sources = listOf(
            "netease" to "网易云",
            "qq" to "QQ 音乐",
            "kuwo" to "酷我",
            "kugou" to "酷狗",
        )
        return matched.mapIndexed { idx, t ->
            val (key, label) = sources[idx % sources.size]
            t.copy(
                id = "online-${t.id}",
                sourcePlatform = label,
                sourceKey = key,
                qualityLabel = "SQ 无损 · FLAC",
            )
        }
    }

    override fun setFavorite(track: Track, enabled: Boolean) {
        _library.update { snap ->
            snap.copy(tracks = snap.tracks.map { t -> if (t.id == track.id) t.copy(isFavorite = enabled) else t })
        }
    }

    override fun toggleFavorite(trackId: String) {
        _library.update { snap ->
            snap.copy(
                tracks = snap.tracks.map { t ->
                    if (t.id == trackId) t.copy(isFavorite = !t.isFavorite) else t
                }
            )
        }
    }

    override suspend fun addTrackToPlaylist(playlistId: String, trackId: String) {
        _library.update { snap ->
            snap.copy(
                playlists = snap.playlists.map { pl ->
                    if (pl.id == playlistId && trackId !in pl.trackIds) {
                        pl.copy(trackIds = pl.trackIds + trackId, updatedLabel = "刚刚添加")
                    } else pl
                }
            )
        }
    }

    override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        _library.update { snap ->
            snap.copy(
                playlists = snap.playlists.map { pl ->
                    if (pl.id == playlistId && trackId in pl.trackIds) {
                        pl.copy(trackIds = pl.trackIds.filterNot { it == trackId }, updatedLabel = "刚刚更新")
                    } else pl
                }
            )
        }
    }

    override suspend fun createPlaylist(name: String, description: String): Playlist {
        val trimmed = name.trim().ifBlank { "新建歌单" }
        val id = "pl-sandbox-${UUID.randomUUID().toString().take(8)}"
        val playlist = Playlist(
            id = id,
            name = trimmed,
            description = description.trim().ifBlank { "自定义收藏歌单" },
            trackIds = emptyList(),
            artwork = ClientApiService.paletteForSeed(id + trimmed),
            updatedLabel = "刚刚创建",
        )
        _library.update { snap ->
            snap.copy(playlists = listOf(playlist) + snap.playlists)
        }
        return playlist
    }

    override suspend fun renamePlaylist(playlistId: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        _library.update { snap ->
            snap.copy(
                playlists = snap.playlists.map { pl ->
                    if (pl.id == playlistId) pl.copy(name = trimmed, updatedLabel = "刚刚重命名") else pl
                }
            )
        }
    }

    override suspend fun deletePlaylist(playlistId: String) {
        _library.update { snap ->
            snap.copy(playlists = snap.playlists.filterNot { it.id == playlistId })
        }
    }

    override suspend fun followNeteasePlaylist(linkOrId: String?, liked: Boolean): Result<NeteasePlaylist> {
        val snap = _library.value
        val key = if (liked) "liked" else linkOrId?.trim().orEmpty()
        if (key.isEmpty()) return Result.failure(IllegalArgumentException("请输入网易云歌单的分享链接或 ID"))
        val existing = snap.neteasePlaylists.firstOrNull {
            (liked && it.liked) || it.id.endsWith(":$key") || it.id == key
        }
        if (existing != null) return Result.success(existing)

        val accountMatch = snap.neteaseAccountPlaylists.firstOrNull {
            (liked && it.liked) || it.id == key
        }
        val title = accountMatch?.name ?: if (liked) "我喜欢的音乐" else "网易云歌单 ${key.takeLast(6)}"
        val pickedTracks = snap.tracks.take(4)
        val entries = pickedTracks.mapIndexed { idx, t ->
            SyncedPlaylistEntry(
                ref = "ne-sync-$key-$idx",
                title = t.title,
                artist = t.artist,
                album = t.album,
                durationMs = t.durationMs,
                state = if (idx < 3) "library" else "online",
                sourcePlatform = if (idx < 3) null else "网易云",
                track = t,
            )
        }
        val created = NeteasePlaylist(
            id = "mirror:ne:$key",
            name = title,
            trackCount = entries.size,
            liked = liked,
            syncedAtMs = System.currentTimeMillis(),
            artwork = accountMatch?.artwork ?: ClientApiService.paletteForSeed("ne-$key-$title"),
            entries = entries,
            summary = SyncedPlaylistSummary(
                total = entries.size,
                library = entries.count { it.state == "library" },
                online = entries.count { it.state == "online" },
                byName = 0,
                missing = 0,
            ),
        )
        _library.update { current ->
            current.copy(
                neteasePlaylists = listOf(created) + current.neteasePlaylists,
                neteaseAccountPlaylists = current.neteaseAccountPlaylists.map { item ->
                    if ((liked && item.liked) || item.id == key) item.copy(followed = true) else item
                },
            )
        }
        return Result.success(created)
    }

    override suspend fun syncNeteasePlaylist(id: String): Result<Unit> {
        _library.update { current ->
            current.copy(
                neteasePlaylists = current.neteasePlaylists.map { pl ->
                    if (pl.id == id) pl.copy(syncedAtMs = System.currentTimeMillis(), syncError = null) else pl
                }
            )
        }
        return Result.success(Unit)
    }

    override suspend fun unfollowNeteasePlaylist(id: String): Result<Unit> {
        val rawKey = id.substringAfterLast(':')
        _library.update { current ->
            current.copy(
                neteasePlaylists = current.neteasePlaylists.filterNot { it.id == id },
                neteaseAccountPlaylists = current.neteaseAccountPlaylists.map { item ->
                    if (item.id == rawKey || (rawKey == "liked" && item.liked)) item.copy(followed = false) else item
                },
            )
        }
        return Result.success(Unit)
    }

    override suspend fun saveChartAsPlaylist(platform: String, chartKey: String): Playlist? {
        val boards = getCharts(platform)
        val board = boards.firstOrNull { it.boardName == chartKey }
            ?: boards.firstOrNull { it.boardName.contains(chartKey, ignoreCase = true) }
            ?: boards.firstOrNull()
            ?: return null
        val tracks = board.items.map { it.track }
        if (tracks.isEmpty()) return null

        val id = "pl-chart-${abs((board.platform + board.boardName).hashCode())}-${System.currentTimeMillis() % 10000}"
        val playlist = Playlist(
            id = id,
            name = "${board.platform} · ${board.boardName}",
            description = "来自榜单转存（${tracks.size} 首）",
            trackIds = tracks.map { it.id },
            artwork = tracks.first().artwork,
            updatedLabel = "刚刚转存自榜单",
        )
        _library.update { snap ->
            snap.copy(playlists = listOf(playlist) + snap.playlists)
        }
        return playlist
    }

    override fun recordPlayHistory(track: Track, outputName: String) {
        val now = System.currentTimeMillis()
        val entry = PlayHistoryEntry(
            id = "hist-$now-${abs(track.id.hashCode()) % 1000}",
            trackId = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            sourceLabel = track.sourcePlatform,
            outputName = outputName.ifBlank { "本机" },
            playedAtMs = now,
            artwork = track.artwork,
        )
        _playHistory.update { list ->
            (listOf(entry) + list.filterNot { it.trackId == track.id && (now - it.playedAtMs) < 5_000L })
                .take(100)
        }
    }

    override fun toggleDownload(trackId: String) {
        _library.update { snap ->
            val exists = trackId in snap.downloadedTrackIds
            val nextSet = if (exists) snap.downloadedTrackIds - trackId else snap.downloadedTrackIds + trackId
            snap.copy(
                downloadedTrackIds = nextSet,
                tracks = snap.tracks.map { t ->
                    if (t.id == trackId) t.copy(isOfflineCached = !exists) else t
                },
                cacheUsedMb = (nextSet.size * 42 + 38).coerceAtLeast(38),
            )
        }
    }

    override fun updateSimulation(transform: (SandboxSimulationState) -> SandboxSimulationState) {
        _simulation.update(transform)
    }

    override suspend fun syncLibrary(): Result<Int> {
        return Result.success(_library.value.tracks.size)
    }

    override suspend fun loginWithPassword(
        baseUrl: String,
        password: String,
        deviceName: String,
        username: String?,
    ): AuthResult {
        return AuthResult(
            ok = true,
            deviceId = "sandbox-device",
            token = "sandbox-token",
            serverId = "tf-sandbox-01",
            serverName = "演示模式 · TrackFerry",
        )
    }

    override suspend fun startPairing(baseUrl: String, deviceName: String): PairingSession {
        return PairingSession(
            pairId = "pair-sandbox-${System.currentTimeMillis() % 10000}",
            code = "482916",
            status = "pending",
            expiresAtMs = System.currentTimeMillis() + 180_000L,
            error = null,
        )
    }

    override suspend fun pollPairing(baseUrl: String, pairId: String): PairingSession {
        return PairingSession(
            pairId = pairId,
            code = "482916",
            status = "approved",
            expiresAtMs = System.currentTimeMillis() + 180_000L,
            error = null,
            token = "sandbox-token",
            deviceId = "sandbox-device",
            serverId = "tf-sandbox-01",
        )
    }
}
