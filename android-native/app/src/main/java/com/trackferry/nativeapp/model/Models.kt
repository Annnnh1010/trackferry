package com.trackferry.nativeapp.model

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.trackferry.nativeapp.core.TfCoreBridge
import org.json.JSONArray

enum class PlayMode(val label: String, val wire: String) {
    Sequential("顺序播放", "order"),
    Loop("列表循环", "loop"),
    Shuffle("随机播放", "shuffle"),
    RepeatOne("单曲循环", "one"),
}

enum class QualityTier(val key: String, val label: String, val shortLabel: String, val bitrateKbps: Int) {
    Original("original", "原文件", "不转码 · 原始格式", 0),
    High320("320", "高码率", "320 kbps", 320),
    Standard192("192", "标准", "192 kbps", 192),
    Saver128("128", "省流", "128 kbps", 128),
}

enum class PerformanceTier(val key: String, val label: String, val waterFps: Int, val lyricBlurRadiusDp: Float, val enableGlassBlur: Boolean) {
    High("high", "高画质（60fps 水面 + 全效毛玻璃）", 60, 2.5f, true),
    Balanced("balanced", "均衡（30fps 水面 + 轻量毛玻璃）", 30, 1.5f, true),
    Low("low", "省电（静态渐变 + 纯色玻璃）", 0, 0f, false),
}

enum class OutputKind(val label: String) {
    Local("本机"),
    XiaoAi("小爱音箱"),
    Tv("电视"),
    Cast("投放设备"),
}

enum class CatalogSort(val label: String) {
    Added("最近添加"),
    Tracks("曲目数"),
    Name("名称"),
}

enum class RouteKind(val label: String) {
    Sandbox("免登录演示"),
    Lan("局域网直连"),
    Wan("公网反代"),
    Offline("离线模式"),
}

@Immutable
data class ArtworkPalette(
    val primary: Color,
    val secondary: Color,
    val accent: Color,
    val styleId: Int = 0,
)

@Immutable
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: String,
    val album: String,
    val albumId: String,
    val durationMs: Long,
    val qualityLabel: String = "",
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val coverUrl: String? = null,
    val artwork: ArtworkPalette,
    val isFavorite: Boolean = false,
    val isOfflineCached: Boolean = false,
    val isInstrumental: Boolean = false,
    val streamUrl: String? = null,
    val sourcePlatform: String = "曲库",
    val sourceKey: String = "library",
    val chordProfile: Int = 0,
    val addedMs: Long = 0L,
    val trackNo: Int = 0,
    val discNo: Int = 0,
    val origin: String = "",
    val restricted: Boolean = false,
    val dead: String = "",
    val note: String = "",
)

@Immutable
data class PlayHistoryEntry(
    val id: String,
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val sourceLabel: String,
    val outputName: String,
    val playedAtMs: Long,
    val artwork: ArtworkPalette,
    val coverUrl: String? = null,
    val outcomeLabel: String = "",
    val queryText: String = "",
    val onlineKey: String = "",
    val sourceKey: String = "",
    val origin: String = "",
    val deviceId: String = "",
    val isNative: Boolean = false,
    val isFavoriteCmd: Boolean = false,
    val runId: Long = 0L,
)

@Immutable
data class PairingSession(
    val pairId: String = "",
    val code: String = "",
    val status: String = "pending",
    val expiresAtMs: Long = 0L,
    val error: String? = null,
    val token: String = "",
    val deviceId: String = "",
    val serverId: String = "",
)

@Immutable
data class AuthResult(
    val ok: Boolean,
    val deviceId: String = "",
    val token: String = "",
    val error: String? = null,
    val serverId: String = "",
    val serverName: String = "",
)

@Immutable
data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: String,
    val year: Int,
    val trackIds: List<String>,
    val artwork: ArtworkPalette,
    val description: String = "",
    val coverUrl: String? = null,
    val addedMs: Long = 0L,
    val sourceKey: String = "",
    val origin: String = "",
    val songCount: Int = 0,
)

@Immutable
data class Artist(
    val id: String,
    val name: String,
    val bio: String,
    val trackCount: Int,
    val albumCount: Int,
    val artwork: ArtworkPalette,
    val coverUrl: String? = null,
    val sourceKey: String = "",
    val origin: String = "",
)

@Immutable
data class Playlist(
    val id: String,
    val name: String,
    val description: String,
    val trackIds: List<String>,
    val artwork: ArtworkPalette,
    val lastPlayedIndex: Int = 0,
    val lastPlayedPositionMs: Long = 0L,
    val updatedLabel: String = "刚刚同步",
    val isLocal: Boolean = true,
    val fromLabel: String = "",
    val guid: String = "",
    val trackCount: Int = 0,
    val readOnly: Boolean = false,
    val coverUrl: String? = null,
    val canManage: Boolean = true,
    val managersLabel: String = "",
)

/** 当前登录用户身份与权限能力（来自 `GET /api/client/v1/me`）。 */
@Immutable
data class ClientMeInfo(
    val userId: Long = 1L,
    val username: String = "admin",
    val displayName: String = "管理员",
    val role: String = "admin",
    val canSettings: Boolean = true,
    val allAlarmDevices: Boolean = true,
    val alarmDevices: Set<String> = emptySet(),
    val manageLists: String = "all",
    val experienceMode: String = "legacy",
    val canChangeMode: Boolean = false,
    val serverId: String = "",
    val networkHomeUrl: String = "",
    val networkAwayUrl: String = "",
    /** 管理员删除过的在外地址：只有本机存的是其中之一才清掉。 */
    val networkAwayRemoved: List<String> = emptyList(),
    val networkCanTranscode: Boolean = true,
) {
    val isLocalPlayer: Boolean get() = experienceMode == "local_player"
    val canUseHomeControl: Boolean get() = experienceMode == "home_control" || experienceMode == "legacy"
    val isAdmin: Boolean get() = role.equals("admin", ignoreCase = true)
    companion object {
        val Unconfirmed = ClientMeInfo(0L, "", "身份待确认", "unknown", false, false, emptySet(), "none", "unconfirmed")
    }
    val canManageAnyAlarm: Boolean get() = alarmAccess(null)
    fun canManageSpeakerAlarm(deviceId: String): Boolean = alarmAccess(deviceId)

    private fun alarmAccess(deviceId: String?): Boolean =
        TfCoreBridge.clientPolicy("alarm") {
            put("all", allAlarmDevices)
            put("devices", JSONArray(alarmDevices))
            put("device", deviceId)
        } as? Boolean ?: (!TfCoreBridge.isNativeAvailable &&
            (allAlarmDevices || if (deviceId == null) alarmDevices.isNotEmpty() else deviceId in alarmDevices))
}

@Immutable
data class SyncedPlaylistSummary(
    val total: Int = 0,
    val library: Int = 0,
    val online: Int = 0,
    val byName: Int = 0,
    val missing: Int = 0,
)

@Immutable
data class SyncedPlaylistEntry(
    val ref: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val state: String = "library", // "library" | "online" | "missing"
    val sourcePlatform: String? = null,
    val sourceKey: String = "",
    val origin: String = "",
    val why: String? = null,
    val track: Track? = null,
)

@Immutable
data class NeteasePlaylist(
    val id: String,
    val name: String,
    val trackCount: Int,
    val liked: Boolean = false,
    val syncedAtMs: Long = 0L,
    val syncError: String? = null,
    val coverUrl: String? = null,
    val artwork: ArtworkPalette,
    val entries: List<SyncedPlaylistEntry> = emptyList(),
    val summary: SyncedPlaylistSummary = SyncedPlaylistSummary(),
)

@Immutable
data class NeteaseAccountPlaylist(
    val id: String,
    val name: String,
    val count: Int,
    val liked: Boolean = false,
    val mine: Boolean = true,
    val owner: String = "",
    val followed: Boolean = false,
    val coverUrl: String? = null,
    val artwork: ArtworkPalette,
)

@Immutable
data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

@Immutable
data class LyricLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val translation: String? = null,
    val words: List<LyricWord> = emptyList(),
)

@Immutable
data class CommentItem(
    val id: String,
    val author: String,
    val content: String,
    val likeCount: Int,
    val timeLabel: String,
    val liked: Boolean = false,
    val tag: String? = null,
    val timestampMs: Long = 0L,
)

@Immutable
data class ChartItem(
    val rank: Int,
    val delta: Int = 0,
    val track: Track,
    val state: String = "online",
    val why: String? = null,
)

@Immutable
data class ChartBoard(
    val platform: String,
    val boardName: String,
    val updatedLabel: String,
    val items: List<ChartItem>,
    val key: String = "",
    val summary: SyncedPlaylistSummary? = null,
)

@Immutable
data class OutputTarget(
    val id: String,
    val name: String,
    val subtitle: String,
    val kind: OutputKind,
    val isOnline: Boolean = true,
    val volume: Float = 0.72f,
)

@Immutable
data class EqBand(
    val frequencyHz: Int,
    val label: String,
    val gainDb: Float,
)

@Immutable
data class EqPreset(
    val id: String,
    val name: String,
    val gainsDb: List<Float>,
)

@Immutable
data class ServerConfig(
    val lanUrl: String = "",
    val wanUrl: String = "",
    val serverId: String = "",
    val serverName: String = "",
    val deviceId: String = "",
    val deviceToken: String = "",
    val isSandboxMode: Boolean = false,
    val lanQuality: QualityTier = QualityTier.Original,
    val wanQuality: QualityTier = QualityTier.High320,
    val wifiOnlyLosslessDownload: Boolean = true,
    val cacheLimitMb: Int = 4096,
)

@Immutable
data class RouteStatus(
    val kind: RouteKind = RouteKind.Offline,
    val activeUrl: String = "",
    val latencyMs: Int = 0,
    val serverId: String = "",
    val bannerMessage: String? = null,
    val minClientProtocol: Int = 1,
)

@Immutable
data class DiscoveredServer(
    val name: String,
    val host: String,
    val port: Int,
    val serverId: String,
    val protocolVersion: String = "1",
) {
    val baseUrl: String get() = if (host.contains(':')) "http://[$host]:$port" else "http://$host:$port"
}

@Immutable
data class SandboxSimulationState(
    val slowNetworkMs: Long = 0L,
    val hideCover: Boolean = false,
    val forceInstrumental: Boolean = false,
    val weakNetworkDowngrade: Boolean = false,
    val offlineCacheHit: Boolean = false,
    val routeNotice: String? = null,
)

@Immutable
data class PlaybackSnapshot(
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = 0,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playMode: PlayMode = PlayMode.Sequential,
    val qualityTier: QualityTier = QualityTier.Original,
    val qualityApplyNonce: Long = 0L,
    val outputTargetId: String = "local",
    val volume: Float = 1f,
    val lyricOffsetMs: Long = 0L,
    val showTranslation: Boolean = true,
    val showCommentBubbles: Boolean = true,
    val pendingSeekTargetMs: Long? = null,
    val pendingSeekStartedAtMs: Long = 0L,
    val isScrubbing: Boolean = false,
    val scrubPreviewMs: Long = 0L,
    val errorMessage: String? = null,
    val remoteQueueCount: Int = 0,
    val remoteQueueListName: String = "",
    val remotePhase: String = "",
) {
    val currentTrack: Track? get() = queue.getOrNull(currentIndex)
    val displayPositionMs: Long
        get() = when {
            isScrubbing -> scrubPreviewMs
            pendingSeekTargetMs != null -> pendingSeekTargetMs
            else -> positionMs
        }.coerceIn(0L, durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE)
}

@Immutable
data class LibrarySnapshot(
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val neteasePlaylists: List<NeteasePlaylist> = emptyList(),
    val neteaseLinked: Boolean = false,
    val neteaseAccountPlaylists: List<NeteaseAccountPlaylist> = emptyList(),
    val downloadedTrackIds: Set<String> = emptySet(),
    val cacheUsedMb: Int = 186,
    /** 正在从服务端取曲库；此时歌少或为空不代表服务端没有歌。 */
    val isSyncing: Boolean = false,
    /** 上次同步失败的原因，成功后清空。 */
    val syncError: String? = null,
    val trackCount: Int? = null,
    val albumCount: Int? = null,
    val artistCount: Int? = null,
    val catalogRevision: Long = 0,
)
