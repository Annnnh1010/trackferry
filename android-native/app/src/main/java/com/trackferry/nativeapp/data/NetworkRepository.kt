package com.trackferry.nativeapp.data

import android.content.Context
import androidx.compose.ui.graphics.Color
import com.trackferry.nativeapp.core.LyricsParser
import com.trackferry.nativeapp.core.PinyinSearch
import com.trackferry.nativeapp.core.SourceCatalog
import com.trackferry.nativeapp.core.TfCoreBridge
import com.trackferry.nativeapp.model.Album
import com.trackferry.nativeapp.model.Artist
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.model.AuthResult
import com.trackferry.nativeapp.model.ChartBoard
import com.trackferry.nativeapp.model.CommentItem
import com.trackferry.nativeapp.model.LibrarySnapshot
import com.trackferry.nativeapp.model.LyricLine
import com.trackferry.nativeapp.model.NeteasePlaylist
import com.trackferry.nativeapp.model.OutputKind
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.PairingSession
import com.trackferry.nativeapp.model.PlayHistoryEntry
import com.trackferry.nativeapp.model.Playlist
import com.trackferry.nativeapp.model.RouteKind
import com.trackferry.nativeapp.model.RouteStatus
import com.trackferry.nativeapp.model.SandboxSimulationState
import com.trackferry.nativeapp.model.ServerConfig
import com.trackferry.nativeapp.model.SyncedPlaylistSummary
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.network.ClientApiService
import com.trackferry.nativeapp.network.LibrarySyncPayload
import com.trackferry.nativeapp.network.HandoffPayload
import com.trackferry.nativeapp.network.HandoffRefItem
import com.trackferry.nativeapp.network.LiveEventClient
import com.trackferry.nativeapp.network.LiveSnapshot
import com.trackferry.nativeapp.network.RouteSelector
import com.trackferry.nativeapp.network.SongTech
import com.trackferry.nativeapp.network.SpeakerControlState
import com.trackferry.nativeapp.network.SpeakerHandoffSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.abs

/**
 * 真实远程服务端数据源：
 * - 对接 `/api/client/v1` 全套接口与 `RouteSelector` 双链路选路；
 * - 将曲库镜像与播放历史持久化至 `filesDir/library_mirror.json`，冷启动与断网时秒显上次数据；
 * - 所有网络写入均采用乐观更新 + 后台同步 + 降级容错。
 */
class NetworkRepository(
    private val filesDir: File,
    private val apiService: ClientApiService,
    private val routeSelector: RouteSelector,
    private val serverConfigProvider: () -> ServerConfig,
    private val routeStatusProvider: () -> RouteStatus = { RouteStatus() },
    private val onUpdateServerConfig: (ServerConfig) -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val isOnWifiProvider: () -> Boolean = { true },
    private val audioCacheManagerProvider: () -> AudioCacheManager? = { null },
) : TrackFerryRepository {

    constructor(
        context: Context,
        apiService: ClientApiService,
        routeSelector: RouteSelector,
        serverConfigProvider: () -> ServerConfig,
        routeStatusProvider: () -> RouteStatus = { RouteStatus() },
        onUpdateServerConfig: (ServerConfig) -> Unit = {},
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        isOnWifiProvider: () -> Boolean = { true },
        audioCacheManagerProvider: () -> AudioCacheManager? = { null },
    ) : this(
        filesDir = context.filesDir,
        apiService = apiService,
        routeSelector = routeSelector,
        serverConfigProvider = serverConfigProvider,
        routeStatusProvider = routeStatusProvider,
        onUpdateServerConfig = onUpdateServerConfig,
        scope = scope,
        isOnWifiProvider = isOnWifiProvider,
        audioCacheManagerProvider = audioCacheManagerProvider,
    )

    private val mirrorFile: File get() = File(filesDir, "library_mirror.json")
    private val libraryStateFile: File get() = File(filesDir, "library_state.json")
    private val rustDbFile: File get() = File(filesDir, "tf_library.sqlite3")
    private val mirrorAccess = ReentrantReadWriteLock()
    @Volatile private var sqliteMirror = 0L
    private val openedArtists = ConcurrentHashMap<String, Artist>()

    private fun ensureSqliteMirror(): Long {
        if (!TfCoreBridge.isNativeAvailable) return 0L
        return mirrorAccess.write {
            if (sqliteMirror == 0L) {
                filesDir.mkdirs()
                sqliteMirror = TfCoreBridge.openMirror(rustDbFile.absolutePath)
            }
            sqliteMirror
        }
    }

    private fun mirrorCall(handle: Long, command: String): JSONObject? = mirrorAccess.read {
        if (handle == 0L || handle != sqliteMirror) null else TfCoreBridge.mirrorCall(handle, command)
    }

    private fun mirrorResult(handle: Long, command: String): Any? {
        val response = mirrorCall(handle, command) ?: error("本地曲库已关闭")
        check(response.optBoolean("ok")) { response.optString("error", "本地曲库操作失败") }
        return response.opt("data").takeUnless { it == JSONObject.NULL }
    }

    private fun mirrorQuery(command: JSONObject): Any? {
        val handle = sqliteMirror
        if (handle == 0L) return null
        return runCatching { mirrorResult(handle, command.toString()) }.getOrNull()
    }

    private fun mirrorBaseUrl(): String {
        val cfg = serverConfigProvider()
        return resolveConnection()?.first ?: cfg.lanUrl.ifBlank { cfg.wanUrl }.trimEnd('/')
    }

    private fun mirrorTrack(obj: JSONObject): Track {
        val track = ClientApiService.parseTrackObject(obj, mirrorBaseUrl(), "", activeQualityKey())
        return track.copy(isOfflineCached = track.id in _library.value.downloadedTrackIds)
    }

    private fun <T> mirrorRows(array: JSONArray?, convert: (JSONObject) -> T): List<T> = buildList {
        if (array != null) for (index in 0 until array.length()) {
            array.optJSONObject(index)?.let { add(convert(it)) }
        }
    }

    internal data class CatalogPage<T>(val rows: List<T>, val next: JSONObject?, val reset: Boolean)

    private fun <T> mirrorPage(
        kind: String, after: JSONObject?, limit: Int, order: String = "default", convert: (JSONObject) -> T,
    ): CatalogPage<T>? {
        val page = mirrorQuery(JSONObject().put("op", "page").put("kind", kind).put("limit", limit)
            .put("after", after ?: JSONObject.NULL).put("order", order)) as? JSONObject ?: return null
        return CatalogPage(mirrorRows(page.optJSONArray("rows"), convert),
            page.optJSONObject("next"), page.optBoolean("reset"))
    }

    internal fun albumPage(after: JSONObject?, limit: Int = 60, order: String = "default"): CatalogPage<Album>? =
        mirrorPage("albums", after, limit, order) { ClientApiService.parseMirrorAlbum(it, mirrorBaseUrl()) }

    internal fun artistPage(after: JSONObject?, limit: Int = 60, order: String = "default"): CatalogPage<Artist>? =
        mirrorPage("artists", after, limit, order) {
            ClientApiService.parseMirrorArtist(it, mirrorBaseUrl()).also { artist -> openedArtists[artist.id] = artist }
        }

    /** 本地镜像里的歌曲，按收录时间从新到旧，游标分页（「全部歌曲」离线时用）。 */
    internal fun trackPage(after: JSONObject?, limit: Int = 50): CatalogPage<Track>? =
        mirrorPage("tracks", after, limit, convert = ::mirrorTrack)

    internal fun findArtist(id: String): Artist? = openedArtists[id]

    internal fun findArtistByName(name: String): Artist? =
        (mirrorQuery(JSONObject().put("op", "artist_by_name").put("name", name)) as? JSONObject)
            ?.let { ClientApiService.parseMirrorArtist(it, mirrorBaseUrl()) }

    internal fun findAlbum(id: String): Album? =
        (mirrorQuery(JSONObject().put("op", "album").put("id", id)) as? JSONObject)
            ?.let { ClientApiService.parseMirrorAlbum(it, mirrorBaseUrl()) }

    internal fun tracksForAlbum(id: String): List<Track>? =
        (mirrorQuery(JSONObject().put("op", "album_tracks").put("id", id)) as? JSONArray)
            ?.let { mirrorRows(it, ::mirrorTrack) }

    internal fun favoriteTracks(limit: Int = 0): List<Track>? =
        (mirrorQuery(JSONObject().put("op", "favorites").put("limit", limit)) as? JSONArray)
            ?.let { mirrorRows(it, ::mirrorTrack) }

    private val favoriteWrites = Mutex()
    private val onlineFavorites = ConcurrentHashMap<String, Track>()
    internal var onFavoriteConfirmed: (String, Boolean) -> Unit = { _, _ -> }
    internal var onWriteError: (String) -> Unit = {}

    internal suspend fun readFavorites(limit: Int = 0): Result<ClientApiService.FavoritePage> = withContext(Dispatchers.IO) {
        val generation = syncGeneration.get()
        val (baseUrl, token) = resolveConnection()
            ?: return@withContext Result.failure(IllegalStateException("离线，仅显示本地收藏"))
        val tracks = mutableListOf<Track>()
        var total: Int
        do {
            val page = apiService.getFavorites(baseUrl, token, tracks.size,
                if (limit == 0) 200 else minOf(200, limit - tracks.size), qualityKey = activeQualityKey())
                .getOrElse { return@withContext Result.failure(it) }
            if (generation != syncGeneration.get()) return@withContext Result.failure(IllegalStateException("服务端已切换"))
            total = page.total
            if (page.tracks.isEmpty() && tracks.size < total)
                return@withContext Result.failure(IllegalStateException("收藏清单不完整"))
            tracks.addAll(page.tracks)
        } while (tracks.size < total && (limit == 0 || tracks.size < limit))
        if (limit == 0) onlineFavorites.clear()
        tracks.filter { it.id.toLongOrNull() == null }.forEach { onlineFavorites[it.id] = it }
        Result.success(ClientApiService.FavoritePage(tracks, total))
    }

    internal data class LibraryShelf(val tracks: List<Track>, val albums: List<Album>)

    internal suspend fun randomLibraryShelf(previous: LibraryShelf?): LibraryShelf? = withContext(Dispatchers.IO) {
        val request = JSONObject().put("op", "shelf")
            .put("previous_tracks", JSONArray(previous?.tracks.orEmpty().map(Track::id)))
            .put("previous_albums", JSONArray(previous?.albums.orEmpty().map(Album::id)))
        val sample = mirrorQuery(request) as? JSONObject ?: return@withContext null
        val baseUrl = mirrorBaseUrl()
        LibraryShelf(
            tracks = mirrorRows(sample.optJSONArray("tracks"), ::mirrorTrack),
            albums = mirrorRows(sample.optJSONArray("albums")) { ClientApiService.parseMirrorAlbum(it, baseUrl) },
        )
    }

    internal suspend fun tracksForPlaylist(ids: List<String>): List<Track> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        val request = JSONObject().put("op", "tracks_by_ids").put("ids", JSONArray(ids))
        val rows = mirrorQuery(request) as? JSONArray
        if (rows == null) ids.mapNotNull(::getTrack) else mirrorRows(rows, ::mirrorTrack)
    }

    private fun publishMirror(stats: JSONObject) {
        mirrorVersion = stats.optLong("version")
        catalogTag = stats.optString("catalog_tag")
        val tracks = mirrorPage("tracks", null, 60, convert = ::mirrorTrack)?.rows.orEmpty()
        val albums = albumPage(null, 24)?.rows.orEmpty()
        val artists = artistPage(null, 24)?.rows.orEmpty()
        _library.update { current ->
            current.copy(
                tracks = tracks, albums = albums, artists = artists,
                trackCount = stats.optInt("track_count"), albumCount = stats.optInt("album_count"),
                artistCount = stats.optInt("artist_count"), catalogRevision = current.catalogRevision + 1,
            )
        }
    }

    @Volatile
    private var rustDbHandle: Long = 0L

    @Synchronized
    private fun ensureRustLibraryHandle(): Long {
        if (!TfCoreBridge.isNativeAvailable) return 0L
        if (ensureSqliteMirror() != 0L) return 0L
        if (rustDbHandle != 0L) return rustDbHandle
        runCatching {
            filesDir.mkdirs()
            rustDbHandle = TfCoreBridge.openLibrary(rustDbFile.absolutePath)
            android.util.Log.i("TfCore", "已挂载原生 Rust 核心：${TfCoreBridge.coreVersion()}，db=${rustDbFile.name}，handle=$rustDbHandle")
        }
        return rustDbHandle
    }

    /** 离线/本地曲库快速检索：优先走 Rust `tf-core` SQLite FTS5 + 拼音 + 简繁索引，无原生库或索引未热时平滑回退 Kotlin。 */
    fun searchLocalTracks(query: String, limit: Int = 200): List<Track> {
        val trimmed = query.trim()
        val snapTracks = _library.value.tracks
        if (trimmed.isEmpty()) return snapTracks.take(limit)
        val indexed = mirrorQuery(JSONObject().put("op", "search").put("query", trimmed).put("limit", limit))
        if (indexed is JSONArray) return mirrorRows(indexed, ::mirrorTrack)
        val handle = ensureRustLibraryHandle()
        if (handle != 0L) {
            val res = TfCoreBridge.searchTracksJson(handle, trimmed, limit)
            val arr = rustTrackArray(res)
            if (arr != null && arr.length() > 0) {
                val byId = HashMap<String, Track>(snapTracks.size)
                snapTracks.forEach { byId[it.id] = it }
                val hit = ArrayList<Track>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    // 搜索结果每项是 {track, score, match_reason}，按歌手查是直接的曲目
                    val o = item.optJSONObject("track") ?: item
                    val id = o.optString("id").ifBlank { o.opt("id")?.toString().orEmpty() }
                    val existing = byId[id]
                    if (existing != null) hit.add(existing)
                }
                if (hit.isNotEmpty()) return hit
            }
        }
        return PinyinSearch.searchTracks(snapTracks, trimmed).take(limit)
    }

    /** 按歌手查询曲库曲目：优先走 Rust `tf-core` 同源简繁与合唱拆词索引，未命中或无原生库时回退内存过滤。 */
    fun tracksForArtist(artistName: String, artistId: String = ""): List<Track> {
        val snapTracks = _library.value.tracks
        val indexed = mirrorQuery(JSONObject().put("op", "artist_tracks").put("name", artistName))
        if (indexed is JSONArray) return mirrorRows(indexed, ::mirrorTrack)
        val handle = ensureRustLibraryHandle()
        if (handle != 0L && artistName.isNotBlank()) {
            val res = TfCoreBridge.tracksByArtistJson(handle, artistName)
            val arr = rustTrackArray(res)
            if (arr != null && arr.length() > 0) {
                val byId = HashMap<String, Track>(snapTracks.size)
                snapTracks.forEach { byId[it.id] = it }
                val hit = ArrayList<Track>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    // 搜索结果每项是 {track, score, match_reason}，按歌手查是直接的曲目
                    val o = item.optJSONObject("track") ?: item
                    val id = o.optString("id").ifBlank { o.opt("id")?.toString().orEmpty() }
                    val existing = byId[id]
                    if (existing != null) hit.add(existing)
                }
                if (hit.isNotEmpty()) return hit
            }
        }
        return filterTracksForArtist(snapTracks, artistName, artistId)
    }

    @Volatile
    private var mirrorVersion: Long = 0L

    @Volatile
    private var catalogTag: String = ""

    private val _library = MutableStateFlow(LibrarySnapshot())
    override val library: StateFlow<LibrarySnapshot> = _library.asStateFlow()

    @Volatile private var homeAllowed = true
    val canUseHomeControl get() = homeAllowed
    private val homeGeneration = AtomicLong()
    val liveClient = LiveEventClient(scope = scope) { if (homeAllowed) resolveConnection() else null }
    val liveState: StateFlow<LiveSnapshot> = liveClient.state

    private val _outputTargets = MutableStateFlow(
        listOf(
            OutputTarget(
                id = "local",
                name = "本机",
                subtitle = "Android 手机 · 实时直出",
                kind = OutputKind.Local,
                isOnline = true,
                volume = 1f,
            )
        )
    )
    override val outputTargets: StateFlow<List<OutputTarget>> = _outputTargets.asStateFlow()

    private val _simulation = MutableStateFlow(SandboxSimulationState())
    override val simulation: StateFlow<SandboxSimulationState> = _simulation.asStateFlow()

    private val _playHistory = MutableStateFlow<List<PlayHistoryEntry>>(emptyList())
    override val playHistory: StateFlow<List<PlayHistoryEntry>> = _playHistory.asStateFlow()

    /** 每次异步回填歌词、热评或榜单缓存后递增，驱动订阅方重组。 */
    private val _dataRevision = MutableStateFlow(0)
    val dataRevision: StateFlow<Int> = _dataRevision.asStateFlow()

    private val syncMutex = Mutex()
    private val syncGeneration = AtomicLong(0L)
    private val lyricsCache = ConcurrentHashMap<String, List<LyricLine>>()
    private val lyricOffsetsCache = ConcurrentHashMap<String, Long>()
    private val commentsCache = ConcurrentHashMap<String, List<CommentItem>>()
    private val chartsCache = ConcurrentHashMap<String, List<ChartBoard>>()
    private val searchCache = ConcurrentHashMap<String, List<Track>>()
    private val playlistTracksCache = ConcurrentHashMap<String, List<Track>>()
    private val playlistEntryRefMap = ConcurrentHashMap<String, String>()
    private val inflightLyrics = ConcurrentHashMap.newKeySet<String>()
    private val inflightComments = ConcurrentHashMap.newKeySet<String>()
    private val inflightCharts = ConcurrentHashMap.newKeySet<String>()

    private fun encodePathSegment(raw: String): String =
        java.net.URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    fun rememberPlaylistEntryRef(playlistId: String, trackId: String, ref: String) {
        if (ref.isNotBlank()) {
            playlistEntryRefMap["$playlistId|$trackId"] = ref
        }
    }

    /** 歌单曲目独立存入 playlistTracksCache，绝不污染全局 _library.tracks（防止在线曲/失效曲混入曲库统计与流重写）。 */
    fun cachePlaylistTracks(playlistId: String, tracks: List<Track>, totalCount: Int = tracks.size) {
        playlistTracksCache[playlistId] = tracks
        _library.update { snap ->
            snap.copy(
                playlists = snap.playlists.map { pl ->
                    if (pl.id == playlistId || pl.guid == playlistId) {
                        pl.copy(
                            trackIds = tracks.map { it.id },
                            trackCount = maxOf(totalCount, tracks.size),
                        )
                    } else pl
                },
            )
        }
    }

    fun getCachedPlaylistTracks(playlistId: String): List<Track> = playlistTracksCache[playlistId].orEmpty()

    fun streamRefForTrackId(trackId: String): String =
        if (trackId.toLongOrNull() != null) trackId else "online:${trackId.removePrefix("online:")}"

    fun cachedLyricOffsetMs(trackId: String): Long? = lyricOffsetsCache[trackId]

    fun updateLyricOffsetRemote(trackId: String, offsetMs: Long) {
        lyricOffsetsCache[trackId] = offsetMs
        val numId = trackId.toLongOrNull() ?: return
        scope.launch {
            val (baseUrl, token) = resolveConnection() ?: return@launch
            apiService.updateLyricOffset(baseUrl, token, numId, offsetMs)
        }
    }

    // 几万首的镜像要读一会儿，不能挡住启动；同步和写盘都等它读完
    private val mirrorLoad = scope.launch(Dispatchers.IO) { loadMirrorFromDisk() }

    internal suspend fun awaitMirror() = mirrorLoad.join()

    override fun getTrack(trackId: String): Track? {
        return _library.value.tracks.firstOrNull { it.id == trackId }
            ?: (mirrorQuery(JSONObject().put("op", "track").put("id", trackId)) as? JSONObject)?.let(::mirrorTrack)
            ?: onlineFavorites[trackId]
            ?: playlistTracksCache.values.asSequence().flatten().firstOrNull { it.id == trackId }
            ?: searchCache.values.flatten().firstOrNull { it.id == trackId }
            ?: chartsCache.values.flatten().flatMap { it.items }.map { it.track }.firstOrNull { it.id == trackId }
    }

    override fun getLyrics(trackId: String): List<LyricLine> {
        if (_simulation.value.forceInstrumental) return emptyList()
        lyricsCache[trackId]?.let { return it }
        if (inflightLyrics.add(trackId)) {
            scope.launch {
                try {
                    val (baseUrl, token) = resolveConnection() ?: return@launch
                    val numericId = trackId.toLongOrNull()
                    val res = apiService.getLyrics(
                        baseUrl = baseUrl,
                        token = token,
                        trackId = numericId,
                        onlineKey = if (numericId == null) trackId.removePrefix("online:") else null,
                    )
                    res.onSuccess { payload ->
                        lyricsCache[trackId] = LyricsParser.parse(payload.lrc, payload.translation)
                        lyricOffsetsCache[trackId] = payload.offsetMs
                        _dataRevision.update { it + 1 }
                    }
                } finally {
                    inflightLyrics.remove(trackId)
                }
            }
        }
        return emptyList()
    }

    override fun getComments(trackId: String): List<CommentItem> {
        val track = getTrack(trackId)
        return fetchCommentsInternal(
            cacheKey = trackId,
            title = track?.title.orEmpty(),
            artist = track?.artist.orEmpty(),
            onlineKey = if (trackId.toLongOrNull() == null) trackId.removePrefix("online:") else null,
        )
    }

    /** 携带完整曲目元信息读取热评：避免在线搜索/远程音箱曲目不在本地曲库缓存时丢失 title/artist 导致评论为空。 */
    fun getCommentsForTrack(track: Track): List<CommentItem> {
        val onlineKey = if (track.id.toLongOrNull() == null || !isLibraryTrack(track)) {
            resolveOnlineKeyForTrack(track)
        } else null
        return fetchCommentsInternal(
            cacheKey = track.id,
            title = track.title,
            artist = track.artist,
            onlineKey = onlineKey,
        )
    }

    private fun fetchCommentsInternal(
        cacheKey: String,
        title: String,
        artist: String,
        onlineKey: String?,
    ): List<CommentItem> {
        commentsCache[cacheKey]?.let { return it }
        if (title.isBlank() && onlineKey.isNullOrBlank()) return emptyList()
        if (inflightComments.add(cacheKey)) {
            scope.launch {
                try {
                    val (baseUrl, token) = resolveConnection() ?: return@launch
                    val res = apiService.getComments(
                        baseUrl = baseUrl,
                        token = token,
                        title = title,
                        artist = artist,
                        onlineKey = onlineKey,
                    )
                    res.onSuccess { list ->
                        commentsCache[cacheKey] = list
                        _dataRevision.update { it + 1 }
                    }
                } finally {
                    inflightComments.remove(cacheKey)
                }
            }
        }
        return emptyList()
    }

    override fun getCharts(platform: String): List<ChartBoard> {
        val key = platformKeyForApi(platform)
        chartsCache[platform]?.let { return it }
        chartsCache[key]?.let { return it }
        if (inflightCharts.add(key)) {
            scope.launch {
                try {
                    val (baseUrl, token) = resolveConnection() ?: return@launch
                    val res = apiService.getCharts(
                        baseUrl = baseUrl,
                        token = token,
                        platform = key,
                        qualityKey = activeQualityKey(),
                    )
                    res.onSuccess { boards ->
                        if (boards.isNotEmpty()) {
                            chartsCache[platform] = boards
                            chartsCache[key] = boards
                            _dataRevision.update { it + 1 }
                        }
                    }
                } finally {
                    inflightCharts.remove(key)
                }
            }
        }
        return emptyList()
    }

    override fun getOnlineSearchResults(query: String): List<Track> {
        val q = query.trim()
        if (q.isEmpty()) return _library.value.tracks.take(8)
        searchCache[q]?.let { return it }
        scope.launch {
            val (baseUrl, token) = resolveConnection() ?: return@launch
            apiService.search(
                baseUrl = baseUrl,
                token = token,
                query = q,
                scope = "online",
                qualityKey = activeQualityKey(),
            ).onSuccess { list ->
                searchCache[q] = list
                _dataRevision.update { it + 1 }
            }
        }
        return searchLocalTracks(q)
    }

    override fun toggleFavorite(trackId: String) {
        val targetTrack = getTrack(trackId)
        writeFavorite(trackId, targetTrack, targetTrack?.isFavorite != true)
    }

    override fun setFavorite(track: Track, enabled: Boolean) {
        writeFavorite(track.id, getTrack(track.id) ?: track, enabled)
    }

    private fun writeFavorite(trackId: String, targetTrack: Track?, nextFav: Boolean) {
        val generation = syncGeneration.get()
        scope.launch(Dispatchers.IO) {
            favoriteWrites.withLock {
                if (generation != syncGeneration.get()) return@launch
                val (baseUrl, token) = resolveConnection() ?: return@launch onWriteError("未连接服务器，收藏未修改")
                val numericId = trackId.toLongOrNull()
                val key = if (numericId == null) trackId.removePrefix("online:") else null
                val result = if (nextFav) apiService.addFavorite(baseUrl, token, numericId, key, targetTrack?.title, targetTrack?.artist)
                    else apiService.removeFavorite(baseUrl, token, numericId, key)
                if (generation != syncGeneration.get()) return@launch
                result.getOrElse {
                    onWriteError(it.message ?: "收藏未确认，请刷新")
                    _library.update { snapshot -> snapshot.copy(catalogRevision = snapshot.catalogRevision + 1) }
                    return@launch
                }
                syncMutex.withLock {
                    if (generation != syncGeneration.get()) return@launch
                    if (sqliteMirror != 0L && numericId != null) {
                        mirrorCall(sqliteMirror, JSONObject().put("op", "set_favorite").put("id", trackId)
                            .put("enabled", nextFav).toString())
                    }
                    if (numericId == null && targetTrack != null) {
                        if (nextFav) onlineFavorites[trackId] = targetTrack.copy(isFavorite = true)
                        else onlineFavorites.remove(trackId)
                    }
                    _library.update { snap -> snap.copy(
                        tracks = snap.tracks.map { if (it.id == trackId) it.copy(isFavorite = nextFav) else it },
                        catalogRevision = snap.catalogRevision + 1,
                    ) }
                    onFavoriteConfirmed(trackId, nextFav)
                    persistMirrorAsync()
                }
            }
        }
    }

    override suspend fun addTrackToPlaylist(playlistId: String, trackId: String) {
        val track = withContext(Dispatchers.IO) { getTrack(trackId) }
        val song = JSONObject().apply {
            val number = trackId.toLongOrNull()
            if (number != null) put("track_id", number)
            else put("key", track?.let(::resolveOnlineKeyForTrack) ?: trackId.removePrefix("online:"))
            track?.let {
                put("title", it.title)
                put("artist", it.artist)
            }
        }
        if (!homeAllowed) {
            song.remove("title")
            song.remove("artist")
            val reply = confirmedWrite("POST", "/api/library/playlists/${encodePathSegment(playlistId)}/tracks", song).getOrThrow()
            if (reply.optBoolean("queued")) onWriteError("正在转存，入库后自动加入歌单")
            else if (reply.getBoolean("changed")) {
                if (track != null) playlistTracksCache.computeIfPresent(playlistId) { _, rows -> rows + track }
                updatePlaylist(playlistId) { it.copy(trackIds = it.trackIds + trackId, trackCount = it.trackCount + 1) }
            }
            return
        }
        val body = JSONObject().put("ids", JSONArray().put(playlistId)).put("song", song)
        val response = confirmedWrite("POST", "/api/lists/playlist-writes", body).getOrThrow()
        val result = TfCoreBridge.writeOutcome(response, listOf(playlistId)) ?: error("未收到歌单写入结果")
        check(result.getString("error").isBlank()) { result.getString("error") }
        if (result.optInt("queued") > 0) {
            onWriteError("正在转存，入库后自动加入歌单")
            return
        }
        if (result.optInt("changed") > 0) {
            if (track != null) playlistTracksCache.computeIfPresent(playlistId) { _, rows -> rows + track }
            updatePlaylist(playlistId) { it.copy(trackIds = it.trackIds + trackId, trackCount = it.trackCount + 1) }
        }
    }

    private fun updatePlaylist(id: String, change: (Playlist) -> Playlist) {
        _library.update { snapshot ->
            snapshot.copy(playlists = snapshot.playlists.map { if (it.id == id || it.guid == id) change(it) else it })
        }
        persistMirrorAsync()
    }

    override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        val ref = playlistEntryRefMap["$playlistId|$trackId"] ?: error("未找到歌单条目标识，请刷新歌单")
        val body = JSONObject().put("ref", ref)
        val response = confirmedWrite("DELETE", "/api/lists/${encodePathSegment(playlistId)}/items", body).getOrThrow()
        check(response.optBoolean("changed")) { "歌单已有变化，请刷新后再试" }
        playlistTracksCache.computeIfPresent(playlistId) { _, rows ->
            val index = rows.indexOfFirst { it.id == trackId }
            if (index < 0) rows else rows.toMutableList().apply { removeAt(index) }
        }
        updatePlaylist(playlistId) {
            it.copy(trackIds = it.trackIds - trackId, trackCount = (it.trackCount - 1).coerceAtLeast(0))
        }
    }

    override suspend fun createPlaylist(name: String, description: String): Playlist {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "请输入歌单名" }
        val response = confirmedWrite("POST", "/api/lists", JSONObject().put("name", trimmed)).getOrThrow()
        val id = response.optString("guid").ifBlank { response.optString("id") }
        check(id.isNotBlank()) { "未收到歌单编号，请刷新" }
        val playlist = Playlist(
            id = id,
            name = response.optString("name", trimmed),
            description = "0 首曲目",
            trackIds = emptyList(),
            artwork = ClientApiService.paletteForSeed(id + trimmed),
            updatedLabel = "刚刚创建",
            guid = id,
            isLocal = true,
        )
        _library.update { snap ->
            snap.copy(playlists = listOf(playlist) + snap.playlists.filterNot { it.id == id })
        }
        persistMirrorAsync()
        return playlist
    }

    override suspend fun renamePlaylist(playlistId: String, name: String) {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "请输入歌单名" }
        confirmedWrite("PATCH", "/api/lists/${encodePathSegment(playlistId)}", JSONObject().put("name", trimmed)).getOrThrow()
        updatePlaylist(playlistId) { it.copy(name = trimmed, updatedLabel = "刚刚重命名") }
    }

    override suspend fun deletePlaylist(playlistId: String) {
        confirmedWrite("DELETE", "/api/lists/${encodePathSegment(playlistId)}", null).getOrThrow()
        playlistTracksCache.remove(playlistId)
        playlistEntryRefMap.keys.removeAll { it.startsWith("$playlistId|") }
        _library.update { snap ->
            snap.copy(playlists = snap.playlists.filterNot { it.id == playlistId })
        }
        persistMirrorAsync()
    }

    private suspend fun confirmedWrite(method: String, path: String, body: JSONObject?): Result<JSONObject> =
        withContext(Dispatchers.IO) {
            val generation = syncGeneration.get()
            val (baseUrl, token) = resolveConnection()
                ?: return@withContext Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
            postAdminJson(baseUrl, token, method, path, body).mapCatching { response ->
                check(generation == syncGeneration.get()) { "服务端已切换" }
                response
            }
        }

    override suspend fun followNeteasePlaylist(linkOrId: String?, liked: Boolean): Result<NeteasePlaylist> {
        val key = if (liked) "liked" else linkOrId?.trim().orEmpty()
        if (key.isEmpty()) return Result.failure(IllegalArgumentException("请输入网易云歌单的分享链接或 ID"))
        val snap = _library.value
        val existing = snap.neteasePlaylists.firstOrNull { (liked && it.liked) || it.id.endsWith(":$key") }
        if (existing != null) return Result.success(existing)
        val body = if (liked) JSONObject().put("liked", true) else JSONObject().put("link", key)
        val response = confirmedWrite("POST", "/api/lists/netease", body).getOrElse { return Result.failure(it) }
        val list = response.optJSONObject("list") ?: response
        val id = list.optString("guid").ifBlank { list.optString("id") }
        if (id.isBlank()) return Result.failure(IllegalStateException("未收到歌单编号"))
        val created = NeteasePlaylist(
            id = id,
            name = list.optString("name", "网易云歌单"),
            trackCount = list.optInt("trackCount"),
            liked = liked,
            syncedAtMs = list.optLong("synced_ms"),
            artwork = ClientApiService.paletteForSeed(id),
            entries = emptyList(),
            summary = SyncedPlaylistSummary(),
        )
        _library.update { current ->
            current.copy(
                neteasePlaylists = listOf(created) + current.neteasePlaylists.filterNot { it.id == id },
                neteaseAccountPlaylists = current.neteaseAccountPlaylists.map { item ->
                    if ((liked && item.liked) || item.id == key) item.copy(followed = true) else item
                },
            )
        }
        _dataRevision.update { it + 1 }
        return Result.success(created)
    }

    override suspend fun syncNeteasePlaylist(id: String): Result<Unit> {
        val result = confirmedWrite("POST", "/api/lists/${encodePathSegment(id)}/sync", JSONObject()).mapCatching {
            check(it.optString("guid") == id) { "服务端未确认这张歌单" }
            check(it.optString("sync_error").isBlank()) { it.optString("sync_error") }
            it
        }
        _library.update { current ->
            current.copy(
                neteasePlaylists = current.neteasePlaylists.map { pl ->
                    if (pl.id != id) pl else result.fold(
                        onSuccess = { pl.copy(syncedAtMs = it.optLong("synced_ms", pl.syncedAtMs), trackCount = it.optInt("trackCount", pl.trackCount), syncError = null) },
                        onFailure = { pl.copy(syncError = it.message ?: "同步失败") },
                    )
                }
            )
        }
        return result.map { Unit }
    }

    override suspend fun unfollowNeteasePlaylist(id: String): Result<Unit> {
        confirmedWrite("DELETE", "/api/lists/${encodePathSegment(id)}", null).getOrElse { return Result.failure(it) }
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
        val board = boards.firstOrNull { it.key == chartKey || it.boardName == chartKey } ?: boards.firstOrNull()
        val tracks = board?.items?.map { it.track }.orEmpty()
        val platKey = platformKeyForApi(platform)
        val cKey = board?.key?.ifBlank { chartKey } ?: chartKey
        val result = confirmedWrite("POST", "/api/charts/${encodePathSegment(platKey)}/${encodePathSegment(cKey)}/save", JSONObject()).getOrNull() ?: return null
        val saved = result.optJSONObject("list") ?: result
        val savedId = saved.optString("guid").ifBlank { saved.optString("id") }.ifBlank { return null }
        val playlist = Playlist(
            id = savedId,
            guid = savedId,
            name = saved.optString("name", "${board?.platform ?: platform} · ${board?.boardName ?: chartKey}"),
            description = "来自榜单收藏（${tracks.size} 首）",
            trackIds = tracks.map { it.id },
            artwork = tracks.firstOrNull()?.artwork ?: ClientApiService.paletteForSeed(savedId),
            updatedLabel = "刚刚转存",
            trackCount = saved.optInt("trackCount", tracks.size),
        )
        if (tracks.isNotEmpty()) {
            playlistTracksCache[savedId] = tracks
        }
        _library.update { snap ->
            snap.copy(
                playlists = listOf(playlist) + snap.playlists,
            )
        }
        persistMirrorAsync()
        return playlist
    }

    private fun postAdminJson(baseUrl: String, token: String, method: String, path: String, body: JSONObject?): Result<JSONObject> {
        return runCatching {
            val media = "application/json; charset=utf-8".toMediaType()
            val reqBody = body?.toString()?.toRequestBody(media)
            val builder = okhttp3.Request.Builder()
                .url("${baseUrl.trimEnd('/')}$path")
                .header("Authorization", "Bearer $token")
                .header("X-Requested-With", "trackferry")
            when (method.uppercase()) {
                "POST" -> builder.post(reqBody ?: "{}".toRequestBody(media))
                "PATCH" -> builder.patch(reqBody ?: "{}".toRequestBody(media))
                "PUT" -> builder.put(reqBody ?: "{}".toRequestBody(media))
                "DELETE" -> if (reqBody != null) builder.delete(reqBody) else builder.delete()
                else -> builder.get()
            }
            val client = apiService.okHttpClient()
            val timeout = when {
                body?.optBoolean("wait_for_confirmation") == true -> 30L
                path.endsWith("/sync") || path == "/api/lists/netease" -> 65L
                else -> 0L
            }
            val transport = if (timeout > 0) client.newBuilder()
                .readTimeout(timeout, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(timeout + 5, java.util.concurrent.TimeUnit.SECONDS).build() else client
            transport.newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty().trim()
                if (!resp.isSuccessful) error(ClientApiService.extractErrorMessage(text, "HTTP ${resp.code}"))
                if (text.isBlank()) JSONObject() else JSONObject(text)
            }
        }
    }

    override fun recordPlayHistory(track: Track, outputName: String) {
        val entry = PlayHistoryEntry(
            id = "hist-${System.currentTimeMillis()}-${abs(track.id.hashCode()) % 1000}",
            trackId = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            sourceLabel = track.sourcePlatform,
            outputName = outputName.ifBlank { "本机" },
            playedAtMs = System.currentTimeMillis(),
            artwork = track.artwork,
        )
        _playHistory.update { list ->
            (listOf(entry) + list.filterNot { it.trackId == track.id && (entry.playedAtMs - it.playedAtMs) < 30_000L })
                .take(100)
        }
        persistMirrorAsync()
    }

    /** 切服或退出登录时清空全部内存缓存与磁盘镜像，彻底防止跨服串数据。 */
    @Synchronized
    fun clearLocalMirrorAndCaches() {
        syncGeneration.incrementAndGet()
        mirrorVersion = 0L
        catalogTag = ""
        lyricsCache.clear()
        lyricOffsetsCache.clear()
        commentsCache.clear()
        chartsCache.clear()
        searchCache.clear()
        playlistTracksCache.clear()
        onlineFavorites.clear()
        playlistEntryRefMap.clear()
        inflightLyrics.clear()
        inflightComments.clear()
        inflightCharts.clear()
        _library.value = LibrarySnapshot(cacheUsedMb = audioCacheManagerProvider()?.cacheStats?.value?.usedMb ?: 0)
        _playHistory.value = emptyList()
        _outputTargets.value = listOf(
            OutputTarget(
                id = "local",
                name = "本机",
                subtitle = "Android 手机 · 实时直出",
                kind = OutputKind.Local,
                isOnline = true,
                volume = 1f,
            )
        )
        _dataRevision.update { it + 1 }
        openedArtists.clear()
        runCatching {
            mirrorAccess.write {
                if (sqliteMirror != 0L) {
                    TfCoreBridge.closeMirror(sqliteMirror)
                    sqliteMirror = 0L
                }
                if (rustDbHandle != 0L) {
                    TfCoreBridge.closeLibrary(rustDbHandle)
                    rustDbHandle = 0L
                }
                if (rustDbFile.exists()) rustDbFile.delete()
                File(rustDbFile.absolutePath + "-wal").takeIf { it.exists() }?.delete()
                File(rustDbFile.absolutePath + "-shm").takeIf { it.exists() }?.delete()
            }
        }
        runCatching { if (mirrorFile.exists()) mirrorFile.delete() }
        runCatching { if (libraryStateFile.exists()) libraryStateFile.delete() }
    }

    override fun toggleDownload(trackId: String) {
        val cacheMgr = audioCacheManagerProvider()
        val exists = trackId in _library.value.downloadedTrackIds
        if (exists) {
            cacheMgr?.removeTrack(trackId)
            _library.update { snap ->
                val nextSet = snap.downloadedTrackIds - trackId
                snap.copy(
                    downloadedTrackIds = nextSet,
                    tracks = snap.tracks.map { t ->
                        if (t.id == trackId) t.copy(isOfflineCached = false) else t
                    },
                    cacheUsedMb = cacheMgr?.cacheStats?.value?.usedMb ?: snap.cacheUsedMb,
                )
            }
            persistMirrorAsync()
            return
        }
        val track = getTrack(trackId)
        val conn = resolveConnection()
        if (cacheMgr != null && track != null && conn != null) {
            val (baseUrl, token) = conn
            val qualityKey = activeQualityKey()
            val streamRef = if (track.id.toLongOrNull() != null) track.id else "online:${track.id.removePrefix("online:")}"
            val url = apiService.downloadUrl(baseUrl, streamRef, qualityKey)
            val cfg = serverConfigProvider()
            scope.launch {
                val res = cacheMgr.downloadTrack(
                    trackId = trackId,
                    url = url,
                    quality = qualityKey,
                    isPinned = true,
                    authToken = token,
                    wifiOnlyLossless = cfg.wifiOnlyLosslessDownload,
                )
                if (res.isSuccess) {
                    _library.update { snap ->
                        val nextSet = snap.downloadedTrackIds + trackId
                        snap.copy(
                            downloadedTrackIds = nextSet,
                            tracks = snap.tracks.map { t ->
                                if (t.id == trackId) t.copy(isOfflineCached = true) else t
                            },
                            cacheUsedMb = cacheMgr.cacheStats.value.usedMb,
                        )
                    }
                    persistMirrorAsync()
                }
            }
        }
    }

    suspend fun reportPlaylistProgress(
        playlistId: String,
        track: Track,
        positionMs: Long,
        finished: Boolean,
        sessionMs: Long,
    ): Result<Boolean> {
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到服务端"))
        val numId = track.id.toLongOrNull()?.takeIf { it > 0L }
        val onlineKey = if (numId == null) {
            track.id.removePrefix("online:").let { raw ->
                if (raw.contains(':')) raw else "${track.sourceKey.ifBlank { "online" }}:$raw"
            }
        } else null
        return apiService.reportPlaylistProgress(
            baseUrl = baseUrl,
            token = token,
            playlistId = playlistId,
            trackId = numId,
            onlineKey = onlineKey,
            positionMs = positionMs,
            finished = finished,
            sessionMs = sessionMs,
            sampledMs = System.currentTimeMillis(),
        )
    }

    override fun updateSimulation(transform: (SandboxSimulationState) -> SandboxSimulationState) {
        _simulation.update(transform)
    }

    override suspend fun syncLibrary(): Result<Int> {
        // 歌单列表独立并发拉取，不阻塞在几万首曲目的同步锁里，进曲库秒显飞牛/远程/本地歌单
        scope.launch { refreshPlaylists() }
        return syncMutex.withLock {
            mirrorLoad.join()
            val gen = syncGeneration.get()
            _library.update { it.copy(isSyncing = true) }
            var error: String? = null
            try {
                // 几万首的合并不能占着主线程
                withContext(Dispatchers.Default) { syncLibraryPages(gen) }
                    .onFailure { error = it.message ?: "同步曲库失败" }
            } finally {
                _library.update { it.copy(isSyncing = false, syncError = error) }
            }
        }
    }

    /** 独立拉取全部来源歌单（飞牛音乐、Navidrome、Jellyfin、Emby、本地），不等待曲库全量分页同步。 */
    suspend fun refreshPlaylists(): Result<List<Playlist>> = withContext(Dispatchers.IO) {
        val gen = syncGeneration.get()
        val (baseUrl, token) = resolveConnection()
            ?: return@withContext Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        postAdminJson(baseUrl, token, "GET", "/api/library/playlists?source=all", null).map { res ->
            val allPlaylists = ClientApiService.parsePlaylistsJson(res.toString(), baseUrl)
            android.util.Log.i("TfCore", "歌单已刷新：count=${allPlaylists.size}，rawKeys=${res.names()}")
            if (gen == syncGeneration.get() && res.optJSONArray("playlists") != null &&
                (allPlaylists.isNotEmpty() || res.optJSONArray("unavailable").let { it == null || it.length() == 0 })) {
                val prevById = _library.value.playlists.associateBy { it.id }
                val mergedPls = allPlaylists.map { pl ->
                    val prev = prevById[pl.id] ?: prevById[pl.guid]
                    if (pl.trackIds.isEmpty() && prev != null && prev.trackIds.isNotEmpty()) {
                        pl.copy(trackIds = prev.trackIds)
                    } else pl
                }
                _library.update { cur -> cur.copy(playlists = mergedPls) }
                val handle = ensureRustLibraryHandle()
                val plArr = res.optJSONArray("playlists")
                if (handle != 0L && plArr != null) {
                    TfCoreBridge.replacePlaylistsJson(handle, plArr.toString())
                }
                persistMirrorAsync()
            }
            allPlaylists
        }.onFailure { err ->
            android.util.Log.w("TfCore", "歌单刷新失败：${err.message}")
        }
    }

    private suspend fun fetchSyncPage(baseUrl: String, token: String, since: Long, cursor: Long, qualityKey: String) =
        apiService.syncLibrary(baseUrl, token, since = since, limit = 1000, cursor = cursor, qualityKey = qualityKey, catalogTag = catalogTag)

    private suspend fun syncLibraryPages(gen: Long): Result<Int> {
        val cfg = serverConfigProvider()
        val token = cfg.deviceToken
        if (token.isBlank()) {
            return Result.failure(IllegalStateException("尚未登录或配对，缺少设备令牌"))
        }
        val baseUrl = resolveActiveBaseUrl(cfg)
            ?: return Result.failure(IllegalStateException("服务端地址不可达，已保持本地曲库镜像"))
        val handle = ensureSqliteMirror()
        if (handle != 0L) return syncSqlitePages(handle, gen, baseUrl, token)

        val qualityKey = activeQualityKey()
        var cursor = 0L
        var currentSince = mirrorVersion
        var isFull = false
        val accumulatedTracks = mutableListOf<Track>()
        val deletedTrackIds = mutableSetOf<String>()
        val deletedPlaylistIds = mutableSetOf<String>()
        var catalog: LibrarySyncPayload? = null
        var latestPlaylists: List<Playlist> = emptyList()
        var newestVersion = mirrorVersion
        var completedAllPages = false

        // 单页 1000 首，安全上限 200 页（支持 20 万首大型曲库），消除原 4000 首截断丢曲
        for (page in 0 until 200) {
            if (gen != syncGeneration.get()) return Result.success(0)
            var res = fetchSyncPage(baseUrl, token, currentSince, cursor, qualityKey)
            // 大曲库要取几十页，偶尔一页失败不该让整次同步作废
            for (retry in 1..2) {
                if (res.isSuccess || gen != syncGeneration.get()) break
                delay(retry * 1_000L)
                res = fetchSyncPage(baseUrl, token, currentSince, cursor, qualityKey)
            }
            val payload = res.getOrElse { return Result.failure(it) }
            if (payload.rawJson.isNotBlank()) {
                val handle = ensureRustLibraryHandle()
                if (handle != 0L) {
                    TfCoreBridge.applySyncPageJson(handle, payload.rawJson, page == 0)
                }
            }
            if (page == 0 && payload.fullSync) {
                isFull = true
            }
            accumulatedTracks.addAll(payload.tracks)
            deletedTrackIds.addAll(payload.deletedTrackIds)
            deletedPlaylistIds.addAll(payload.deletedPlaylistIds)
            if (payload.catalogTag.isNotBlank()) catalog = payload
            if (payload.playlists.isNotEmpty()) latestPlaylists = payload.playlists
            newestVersion = maxOf(newestVersion, payload.version, payload.latestVersion)
            // 第一次同步边收边显示，不用等全部收完
            if (isFull && mirrorVersion == 0L && payload.hasMore && page % 5 == 0) {
                val soFar = accumulatedTracks.toList()
                _library.update {
                    if (gen == syncGeneration.get() && soFar.size > it.tracks.size) it.copy(tracks = soFar) else it
                }
            }

            if (!payload.hasMore) {
                completedAllPages = true
                break
            }
            if (payload.fullSync || isFull) {
                if (payload.nextCursor <= cursor) {
                    completedAllPages = true
                    break
                }
                cursor = payload.nextCursor
            } else {
                // 增量同步分页：后端以 version 推进下一页 since（无 nextCursor），不可按 nextCursor<=cursor 提前退出
                if (payload.version <= currentSince) {
                    completedAllPages = true
                    break
                }
                currentSince = payload.version
            }
        }

        if (gen != syncGeneration.get()) return Result.success(0)

        val currentSnap = _library.value
        val cacheMgr = audioCacheManagerProvider()
        val downloaded = cacheMgr?.getPinnedTrackIds() ?: currentSnap.downloadedTrackIds
        val mergedTrackMap = linkedMapOf<String, Track>()
        if (!isFull) {
            currentSnap.tracks.forEach { mergedTrackMap[it.id] = it }
        }
        accumulatedTracks.forEach { t ->
            mergedTrackMap[t.id] = t.copy(isOfflineCached = t.id in downloaded)
        }
        deletedTrackIds.forEach { mergedTrackMap.remove(it) }

        val mergedTracks = mergedTrackMap.values.map { t ->
            if (t.sourceKey == "missing") {
                t.copy(streamUrl = null)
            } else {
                val streamRef = streamRefForTrackId(t.id)
                val stream = apiService.streamUrl(baseUrl, streamRef, qualityKey)
                t.copy(streamUrl = stream)
            }
        }

        // 专辑和歌手由服务端归好类，这里直接换上；标记没变时清单为空，沿用手里的
        val fresh = catalog?.takeIf { it.catalogTag != catalogTag }
        val mergedAlbums = fillAlbumTracks(fresh?.albums ?: currentSnap.albums, mergedTracks)
        val mergedArtists = fresh?.artists ?: currentSnap.artists

        val playlistMap = linkedMapOf<String, Playlist>()
        if (!isFull) {
            currentSnap.playlists.forEach { playlistMap[it.id] = it }
        }
        latestPlaylists.forEach { pl ->
            val prev = playlistMap[pl.id]
            playlistMap[pl.id] = if (pl.trackIds.isEmpty() && prev != null) {
                pl.copy(trackIds = prev.trackIds)
            } else pl
        }
        deletedPlaylistIds.forEach { playlistMap.remove(it) }

        if (gen != syncGeneration.get()) return Result.success(0)

        if (completedAllPages) {
            mirrorVersion = newestVersion
            catalog?.let { catalogTag = it.catalogTag }
        }
        _library.value = currentSnap.copy(
            tracks = mergedTracks,
            albums = mergedAlbums,
            artists = mergedArtists,
            playlists = playlistMap.values.toList(),
            downloadedTrackIds = downloaded,
            cacheUsedMb = cacheMgr?.cacheStats?.value?.usedMb ?: currentSnap.cacheUsedMb,
        )
        saveMirrorToDisk()

        refreshLibrarySideData(gen, baseUrl, token)
        return Result.success(mergedTracks.size)
    }

    private suspend fun syncSqlitePages(handle: Long, gen: Long, baseUrl: String, token: String): Result<Int> {
        var begun = false
        return try {
            var next = mirrorResult(handle, """{"op":"begin"}""") as JSONObject
            begun = true
            while (true) {
                if (gen != syncGeneration.get()) return Result.success(0)
                var response = apiService.syncLibraryRaw(baseUrl, token, next.optLong("since"), 1000,
                    next.optLong("cursor"), next.optString("catalog_tag"))
                var failedAttempts = 0
                while (response.isFailure && gen == syncGeneration.get()) {
                    failedAttempts++
                    val retryDelay = (TfCoreBridge.clientPolicy("library_retry") {
                        put("failed_attempts", failedAttempts)
                    } as? Number)?.toLong() ?: if (failedAttempts <= 2) 250L * failedAttempts else -1L
                    if (retryDelay < 0) break
                    delay(retryDelay)
                    if (gen != syncGeneration.get()) return Result.success(0)
                    response = apiService.syncLibraryRaw(baseUrl, token, next.optLong("since"), 1000,
                        next.optLong("cursor"), next.optString("catalog_tag"))
                }
                if (gen != syncGeneration.get()) return Result.success(0)
                val raw = response.getOrThrow()
                next = mirrorResult(handle, """{"op":"apply","page":$raw}""") as? JSONObject ?: break
            }
            if (gen != syncGeneration.get()) return Result.success(0)
            val stats = mirrorResult(handle, """{"op":"commit"}""") as JSONObject
            begun = false
            if (gen != syncGeneration.get()) return Result.success(0)
            publishMirror(stats)
            saveMirrorToDisk()
            scope.launch { refreshLibrarySideData(gen, baseUrl, token) }
            Result.success(stats.optInt("track_count"))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            if (begun) mirrorCall(handle, """{"op":"abort"}""")
        }
    }

    private suspend fun refreshLibrarySideData(gen: Long, baseUrl: String, token: String) {
        // 顺带刷新可接力输出设备、在线音源元信息（含 Subsonic 名称/角标）与网易云关注歌单，失败不影响曲库同步结果
        val epoch = homeGeneration.get()
        fun current() = homeAllowed && epoch == homeGeneration.get() && gen == syncGeneration.get()
        if (current()) {
            liveClient.ensureRunning()
        } else {
            return
        }
        apiService.getOutputs(baseUrl, token).onSuccess { targets ->
            publishOutputs(epoch, targets)
        }
        if (!current()) return
        postAdminJson(baseUrl, token, "GET", "/api/sources", null).onSuccess { res ->
            if (current()) {
                SourceCatalog.learnFromSourcesJson(res.optJSONArray("sources"), whole = true)
            }
        }
        // 拉取完整歌单列表（含飞牛音乐、Navidrome、Jellyfin、Emby 与本地歌单），解决 /api/client/v1/library/sync 仅返回部分本地歌单的问题
        if (!current()) return
        refreshPlaylists()
        if (!current()) return
        postAdminJson(baseUrl, token, "GET", "/api/lists/netease", null).onSuccess { res ->
            if (!current()) return@onSuccess
            val linkedFlag = if (res.has("linked")) res.optBoolean("linked", false) else null
            val arr = res.optJSONArray("lists") ?: res.optJSONArray("playlists") ?: res.optJSONArray("items")
            val parsed: List<NeteasePlaylist>? = if (arr != null) {
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("guid").ifBlank { o.optString("id") }.ifBlank { continue }
                        val name = o.optString("name", "网易云歌单")
                        val cov = o.optString("coverId").ifBlank { o.optString("cover") }
                        add(
                            NeteasePlaylist(
                                id = id,
                                name = name,
                                trackCount = o.optInt("trackCount", o.optInt("tracks", 0)),
                                liked = o.optBoolean("liked", false),
                                syncedAtMs = o.optLong("synced_ms", 0L),
                                syncError = o.optString("sync_error").ifBlank { null },
                                coverUrl = if (cov.isNotBlank()) apiService.coverUrl(baseUrl, cov) else null,
                                artwork = ClientApiService.paletteForSeed(id + name),
                            ),
                        )
                    }
                }
            } else null
            _library.update { cur ->
                cur.copy(
                    neteaseLinked = linkedFlag ?: cur.neteaseLinked,
                    neteasePlaylists = parsed ?: cur.neteasePlaylists,
                    neteaseAccountPlaylists = if (linkedFlag == false) emptyList() else cur.neteaseAccountPlaylists,
                )
            }
        }
        if (!current()) return
        postAdminJson(baseUrl, token, "GET", "/api/lists/netease/mine", null).onSuccess { res ->
            if (!current()) return@onSuccess
            val arr = res.optJSONArray("lists") ?: res.optJSONArray("playlists") ?: res.optJSONArray("items")
            val followedIds = _library.value.neteasePlaylists.map { it.id.substringAfterLast(':') }.toSet()
            val hasLiked = _library.value.neteasePlaylists.any { it.liked }
            val parsed: List<com.trackferry.nativeapp.model.NeteaseAccountPlaylist> = if (arr != null) {
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id").ifBlank { o.optString("guid") }.ifBlank { continue }
                        val name = o.optString("name", "网易云歌单")
                        val liked = o.optBoolean("liked", false)
                        val cov = o.optString("cover").ifBlank { o.optString("coverId") }
                        val followedVal = o.opt("followed")
                        val isFollowed = when (followedVal) {
                            is Boolean -> followedVal
                            is String -> followedVal.isNotBlank()
                            else -> false
                        } || id in followedIds || (liked && hasLiked)
                        add(
                            com.trackferry.nativeapp.model.NeteaseAccountPlaylist(
                                id = id,
                                name = name,
                                count = o.optInt("count", o.optInt("trackCount", 0)),
                                liked = liked,
                                mine = o.optBoolean("mine", true),
                                owner = o.optString("owner", ""),
                                followed = isFollowed,
                                coverUrl = if (cov.isNotBlank()) apiService.coverUrl(baseUrl, cov) else null,
                                artwork = ClientApiService.paletteForSeed("ne-acc-$id-$name"),
                            ),
                        )
                    }
                }
            } else emptyList()
            _library.update { cur -> cur.copy(neteaseLinked = true, neteaseAccountPlaylists = parsed) }
        }

    }

    @Synchronized
    private fun publishOutputs(epoch: Long, targets: List<OutputTarget>) {
        if (homeAllowed && epoch == homeGeneration.get() && targets.isNotEmpty()) _outputTargets.value = targets
    }

    @Synchronized
    fun setHomeControlAllowed(allowed: Boolean) {
        if (homeAllowed == allowed) return
        homeAllowed = allowed
        homeGeneration.incrementAndGet()
        if (!allowed) {
            liveClient.stop()
            _outputTargets.update { targets -> targets.filter { it.kind == OutputKind.Local } }
        }
    }

    fun resumeHomeControl() {
        val (base, token) = resolveConnection() ?: return
        val generation = syncGeneration.get()
        scope.launch { refreshLibrarySideData(generation, base, token) }
    }

    override suspend fun loginWithPassword(
        baseUrl: String,
        password: String,
        deviceName: String,
        username: String?,
    ): AuthResult {
        val result = apiService.loginWithPassword(baseUrl, password, deviceName, username = username)
        if (result.ok && result.token.isNotBlank()) {
            applyAuthCredentials(
                baseUrl = baseUrl,
                token = result.token,
                deviceId = result.deviceId,
                serverId = result.serverId,
                serverName = result.serverName,
            )
        }
        return result
    }

    override suspend fun startPairing(baseUrl: String, deviceName: String): PairingSession {
        return apiService.startPairing(baseUrl, deviceName)
    }

    override suspend fun pollPairing(baseUrl: String, pairId: String): PairingSession {
        val session = apiService.pollPairing(baseUrl, pairId)
        if (session.status == "approved" && session.token.isNotBlank()) {
            applyAuthCredentials(
                baseUrl = baseUrl,
                token = session.token,
                deviceId = session.deviceId,
                serverId = session.serverId,
                serverName = "",
            )
            scope.launch { syncLibrary() }
        }
        return session
    }

    /** 主动刷新可接力输出设备列表（打开「看哪台音箱」或「切换输出」前调用）。 */
    suspend fun refreshOutputs(): Result<List<OutputTarget>> {
        val epoch = homeGeneration.get()
        if (!homeAllowed) {
            val local = _outputTargets.value.firstOrNull { it.kind == OutputKind.Local } ?: OutputTarget(
                id = "local", name = "本机", subtitle = "Android 手机 · 实时直出",
                kind = OutputKind.Local, isOnline = true, volume = 1f,
            )
            _outputTargets.value = listOf(local)
            return Result.success(listOf(local))
        }
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        return apiService.getOutputs(baseUrl, token).map { targets ->
            publishOutputs(epoch, targets)
            if (epoch == homeGeneration.get() && homeAllowed) targets else _outputTargets.value
        }
    }

    /** 查询指定曲目的真实音质、存放来源与上游分类（对齐 `GET /api/tech`）。 */
    suspend fun fetchSongTech(track: Track, kbps: Int? = null, codec: String? = null): Result<SongTech> {
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        val numId = track.id.toLongOrNull()
        val isLibrary = numId != null && numId > 0L && isLibraryTrack(track)
        return if (isLibrary) {
            apiService.getSongTech(baseUrl, token, trackId = numId, kbps = kbps, codec = codec)
        } else {
            val onlineKey = resolveOnlineKeyForTrack(track)
            apiService.getSongTech(baseUrl, token, onlineKey = onlineKey)
        }
    }

    suspend fun takeSpeakerSnapshot(deviceId: String, qualityKey: String = "original"): Result<SpeakerHandoffSnapshot> {
        if (!homeAllowed) return Result.failure(IllegalStateException("当前使用纯听模式"))
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        return apiService.getSpeakerHandoffSnapshot(baseUrl, token, deviceId, qualityKey)
    }

    suspend fun fetchHereRandomList(qualityKey: String = "original"): Result<Pair<String, List<Track>>> {
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        return apiService.getHereRandomList(baseUrl, token, qualityKey)
    }

    suspend fun fetchSpeakerControlState(deviceId: String): Result<SpeakerControlState> {
        if (!homeAllowed) return Result.failure(IllegalStateException("当前使用纯听模式"))
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        return apiService.getSpeakerControlState(baseUrl, token, deviceId)
    }

    suspend fun enqueueAcquire(track: Track): Result<String> {
        if (!homeAllowed) return Result.failure(IllegalStateException("当前使用纯听模式"))
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        val onlineKey = resolveOnlineKeyForTrack(track)
        return apiService.enqueueAcquire(baseUrl, token, onlineKey, track.title, track.artist, track.album)
    }

    suspend fun resolveCoverUrlForLive(rawCover: String): String? {
        if (rawCover.isBlank()) return null
        val (baseUrl, _) = resolveConnection() ?: return null
        return apiService.coverUrl(baseUrl, rawCover)
    }

    /** 按当前连接与音质档位实时补算曲目播放流地址，防止接力或 SSE 同步出的曲目缺少 streamUrl 导致本机无法起播。 */
    suspend fun resolveStreamUrlForTrack(track: Track, qualityKey: String = "original"): String? {
        if (!track.streamUrl.isNullOrBlank()) return track.streamUrl
        val (baseUrl, _) = resolveConnection() ?: return null
        val numId = track.id.toLongOrNull()
        val ref = when {
            numId != null && numId > 0L && isLibraryTrack(track) -> numId.toString()
            track.id.startsWith("online:") -> track.id
            track.id.contains(':') -> "online:${track.id}"
            track.sourceKey.isNotBlank() && !isLibraryTrack(track) && track.id.isNotBlank() && !track.id.startsWith("remote-") ->
                "online:${track.sourceKey}:${track.id}"
            else -> return null
        }
        return apiService.streamUrl(baseUrl, ref, qualityKey.ifBlank { "original" })
    }

    suspend fun ensurePlayableTrack(track: Track, qualityKey: String = "original"): Track {
        val url = resolveStreamUrlForTrack(track, qualityKey)
        return if (!url.isNullOrBlank() && track.streamUrl != url) track.copy(streamUrl = url) else track
    }

    suspend fun pauseSpeakerHandoff(deviceId: String, runId: Long): Result<Boolean> {
        if (!homeAllowed) return Result.failure(IllegalStateException("当前使用纯听模式"))
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        return apiService.pauseSpeakerHandoff(baseUrl, token, deviceId, runId)
    }

    private fun isLibraryTrack(track: Track): Boolean {
        if (track.id.contains(':')) return false
        val sk = track.sourceKey.trim().lowercase()
        return sk.isBlank() || sk == "library" || sk == "feiniu" || sk == "folder" ||
            sk == "navidrome" || sk == "jellyfin" || sk == "emby"
    }

    private fun resolveOnlineKeyForTrack(track: Track): String {
        val raw = track.id.removePrefix("online:").trim()
        return if (raw.contains(':')) raw else "${track.sourceKey.ifBlank { "online" }}:$raw"
    }

    suspend fun handoffToRemote(
        target: OutputTarget,
        queue: List<Track>,
        index: Int,
        positionMs: Long,
        mode: String = "order",
        playlistId: String? = null,
        listName: String? = null,
        drift: Boolean? = null,
        sessionMs: Long = 0L,
        explicitItems: List<HandoffRefItem>? = null,
    ): Result<Boolean> {
        if (!homeAllowed) return Result.failure(IllegalStateException("当前使用纯听模式"))
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        val targetType = when (target.kind) {
            OutputKind.XiaoAi -> "speaker"
            OutputKind.Tv, OutputKind.Cast -> "tv"
            OutputKind.Local -> return Result.success(true)
        }
        // 使用 items 同时承载曲库曲目与在线曲目，严格区分曲库数字 ID 与在线键，彻底避免 404/400
        val refItems = explicitItems ?: queue.map { track ->
            val numId = track.id.toLongOrNull()
            if (numId != null && numId > 0L && isLibraryTrack(track)) {
                HandoffRefItem(id = numId, title = track.title, artist = track.artist)
            } else {
                HandoffRefItem(online = resolveOnlineKeyForTrack(track), title = track.title, artist = track.artist)
            }
        }
        if (refItems.isEmpty()) {
            return Result.failure(IllegalStateException("当前没有可接力的曲目"))
        }
        val safeIdx = index.coerceIn(0, (refItems.size - 1).coerceAtLeast(0))
        val payload = HandoffPayload(
            targetType = targetType,
            targetId = target.id,
            items = refItems,
            index = safeIdx,
            positionMs = positionMs.coerceAtLeast(0L),
            mode = mode,
            listName = listName,
            playlistId = playlistId,
            sessionMs = sessionMs,
            drift = drift,
        )
        // 小爱音箱优先走 /api/devices/{id}/handoff，等待音箱真正确认响起来才返回成功（1:1 对齐网页 SwitchOutput）
        return if (target.kind == OutputKind.XiaoAi) {
            apiService.speakerHandoffReceive(baseUrl, token, target.id, payload)
        } else {
            apiService.handoff(baseUrl, token, payload)
        }
    }

    data class TvSnapshot(
        val device: String, val revision: String, val entry: String, val tracks: List<Track>,
        val index: Int, val position: Long, val phase: String, val mode: String, val volume: Int?,
        val list: String, val playlistId: String?, val drift: Boolean,
    )

    suspend fun tvSnapshot(id: String): Result<TvSnapshot> = withContext(Dispatchers.IO) {
        if (!homeAllowed) return@withContext Result.failure(IllegalStateException("当前使用纯听模式"))
        val (base, token) = resolveConnection()
            ?: return@withContext Result.failure(IllegalStateException("未连接服务器"))
        postAdminJson(base, token, "GET", "/api/client/v1/outputs/${encodePathSegment(id)}/snapshot", null).mapCatching { response ->
            val state = response.getJSONObject("playback")
            val items = response.getJSONArray("items")
            val quality = activeQualityKey()
            val tracks = List(items.length()) { index ->
                ClientApiService.parseTrackObject(items.getJSONObject(index), base, token, quality)
            }
            check(state.optInt("count") == tracks.size) { "正在等待电视同步队列" }
            TvSnapshot(id, state.optString("revision"), state.optString("entry"), tracks, state.optInt("index"),
                state.optLong("position_ms"), state.optString("phase"), state.optString("mode"),
                state.optInt("volume", -1).takeIf { it in 0..100 }, state.optString("list"),
                state.optString("playlist_id").ifBlank { null }, state.optBoolean("drift"))
        }
    }

    suspend fun tvQueueCommand(snapshot: TvSnapshot, action: String, index: Int): Result<Unit> {
        if (!homeAllowed) return Result.failure(IllegalStateException("当前使用纯听模式"))
        if (snapshot.revision.isBlank() || index !in snapshot.tracks.indices)
            return Result.failure(IllegalStateException("队列已更新，请刷新"))
        val body = JSONObject().put("action", action).put("index", index).put("revision", snapshot.revision)
            .put("entry", snapshot.entry).put("wait_for_confirmation", true)
        return confirmedWrite("POST", "/api/client/v1/outputs/${encodePathSegment(snapshot.device)}/commands", body)
            .mapCatching { check(it.optBoolean("confirmed")) { "电视未确认操作" } }
    }

    suspend fun queueRemote(target: OutputTarget, track: Track, next: Boolean): Result<String> {
        if (!homeAllowed) return Result.failure(IllegalStateException("当前使用纯听模式"))
        val tv = target.kind == OutputKind.Tv || target.kind == OutputKind.Cast
        val body = TfCoreBridge.clientPolicy("queue_insert") {
            put("tv", tv)
            put("next", next)
            put("id", if (isLibraryTrack(track)) track.id else resolveOnlineKeyForTrack(track))
            put("title", track.title)
            put("artist", track.artist)
        } as? JSONObject ?: return Result.failure(IllegalStateException("无法生成队列操作"))
        if (body.has("error")) return Result.failure(IllegalStateException(body.optString("error")))
        val device = encodePathSegment(target.id)
        val path = if (tv) "/api/client/v1/outputs/$device/commands" else "/api/devices/$device/play"
        return confirmedWrite("POST", path, body).mapCatching {
            if (tv) check(it.optBoolean("confirmed")) { "电视未确认队列操作" }
            if (!tv && !it.optBoolean("queued")) "已向音箱发送播放请求"
            else if (next) "已加入下一首" else "已放到队尾"
        }
    }

    suspend fun sendRemoteControl(
        target: OutputTarget,
        action: String,
        volume: Int? = null,
        mode: String? = null,
        positionMs: Long? = null,
    ): Result<JSONObject> {
        if (!homeAllowed) return Result.failure(IllegalStateException("当前使用纯听模式"))
        val (baseUrl, token) = resolveConnection()
            ?: return Result.failure(IllegalStateException("未连接到 TrackFerry 服务端"))
        if (target.kind == OutputKind.Local) return Result.success(JSONObject())
        val body = JSONObject().apply {
            put("action", action)
            if (volume != null) put("volume", volume.coerceIn(0, 100))
            if (!mode.isNullOrBlank()) put("mode", mode)
            if (positionMs != null) {
                if (target.kind == OutputKind.Tv || target.kind == OutputKind.Cast) {
                    put("position_ms", positionMs.coerceAtLeast(0L))
                } else {
                    put("position", positionMs.coerceAtLeast(0L))
                }
            }
        }
        val path = when (target.kind) {
            OutputKind.Tv, OutputKind.Cast -> "/api/client/v1/outputs/${encodePathSegment(target.id)}/commands"
            OutputKind.XiaoAi -> "/api/devices/${encodePathSegment(target.id)}/control"
            OutputKind.Local -> return Result.success(JSONObject())
        }
        // 调用方（播放控制）在主线程协程里，这里必须切到 IO，否则抛 NetworkOnMainThreadException（无消息）
        val tv = target.kind == OutputKind.Tv || target.kind == OutputKind.Cast
        if (tv) body.put("wait_for_confirmation", true)
        return withContext(Dispatchers.IO) {
            postAdminJson(baseUrl, token, "POST", path, body).mapCatching {
                if (tv) check(it.optBoolean("confirmed")) { "电视未确认操作" }
                it
            }
        }
    }

    private fun applyAuthCredentials(
        baseUrl: String,
        token: String,
        deviceId: String,
        serverId: String,
        serverName: String,
    ) {
        val cleanUrl = baseUrl.trimEnd('/')
        val current = serverConfigProvider()
        // HTTPS 或公网地址记成「公网地址」，局域网明文记成「局域网地址」
        val isHttpsWan = cleanUrl.startsWith("https://") ||
            !com.trackferry.nativeapp.network.ServerGate.isLocalHost(cleanUrl.toHttpUrlOrNull()?.host.orEmpty())
        // 换了另一台服务端，原来那台的另一个地址就不能留着
        val sameServer = serverId.isBlank() || current.serverId.isBlank() || serverId == current.serverId
        val updated = current.copy(
            lanUrl = if (!isHttpsWan && cleanUrl.isNotBlank()) cleanUrl else if (sameServer) current.lanUrl else "",
            wanUrl = if (isHttpsWan && cleanUrl.isNotBlank()) cleanUrl else if (sameServer) current.wanUrl else "",
            deviceId = deviceId.ifBlank { current.deviceId },
            deviceToken = token,
            serverId = serverId.ifBlank { current.serverId },
            serverName = serverName.ifBlank { current.serverName },
            isSandboxMode = false,
        )
        onUpdateServerConfig(updated)
    }

    private suspend fun resolveActiveBaseUrl(cfg: ServerConfig): String? {
        val route = routeStatusProvider()
        if (route.kind == RouteKind.Lan || route.kind == RouteKind.Wan) {
            if (route.activeUrl.startsWith("http://") || route.activeUrl.startsWith("https://")) {
                return route.activeUrl.trimEnd('/')
            }
        }
        val (selected, _) = routeSelector.selectRoute(cfg.copy(isSandboxMode = false), isOnWifi = isOnWifiProvider())
        if (selected.activeUrl.startsWith("http://") || selected.activeUrl.startsWith("https://")) {
            return selected.activeUrl.trimEnd('/')
        }
        val preferred = if (isOnWifiProvider()) {
            cfg.lanUrl.takeIf { it.isNotBlank() } ?: cfg.wanUrl.takeIf { it.isNotBlank() }
        } else {
            cfg.wanUrl.takeIf { it.isNotBlank() } ?: cfg.lanUrl.takeIf { it.isNotBlank() }
        }
        return preferred?.trimEnd('/')
    }

    private fun resolveConnection(): Pair<String, String>? {
        val cfg = serverConfigProvider()
        val token = cfg.deviceToken
        if (token.isBlank()) return null
        val routeUrl = routeStatusProvider().activeUrl
        val baseUrl = when {
            routeUrl.startsWith("http://") || routeUrl.startsWith("https://") -> routeUrl.trimEnd('/')
            !isOnWifiProvider() && cfg.wanUrl.isNotBlank() -> cfg.wanUrl.trimEnd('/')
            cfg.lanUrl.isNotBlank() -> cfg.lanUrl.trimEnd('/')
            cfg.wanUrl.isNotBlank() -> cfg.wanUrl.trimEnd('/')
            else -> return null
        }
        return baseUrl to token
    }

    private fun activeQualityKey(): String {
        val cfg = serverConfigProvider()
        val route = routeStatusProvider()
        return when (route.kind) {
            RouteKind.Wan -> cfg.wanQuality.key
            else -> cfg.lanQuality.key
        }
    }

    private fun platformKeyForApi(platform: String): String {
        return when (platform.trim().lowercase()) {
            "网易云", "网易云音乐", "netease" -> "netease"
            "酷我", "酷我音乐", "kuwo" -> "kuwo"
            "酷狗", "酷狗音乐", "kugou" -> "kugou"
            "qq", "qq 音乐", "qq音乐" -> "qq"
            else -> platform.trim().lowercase()
        }
    }

    /** 把曲目编号填进服务端给的专辑里，按碟号、音轨号排好。 */
    private fun fillAlbumTracks(albums: List<Album>, tracks: List<Track>): List<Album> {
        val byAlbum = tracks.groupBy { it.albumId }
        val order = compareBy<Track>({ it.discNo }, { it.trackNo }, { it.title })
        return albums.map { a -> a.copy(trackIds = byAlbum[a.id].orEmpty().sortedWith(order).map { it.id }) }
    }

    companion object {
        fun splitArtistNames(raw: String): List<String> =
            com.trackferry.nativeapp.core.ArtistNameMatcher.splitArtistNames(raw)

        fun artistMatches(credit: String, artistName: String): Boolean =
            com.trackferry.nativeapp.core.ArtistNameMatcher.matches(credit, artistName)

        fun trackMatchesArtist(track: Track, artistName: String, artistId: String = ""): Boolean {
            if (artistId.isNotBlank() && track.artistId == artistId) return true
            if (artistName.isBlank()) return false
            return com.trackferry.nativeapp.core.ArtistNameMatcher.matches(track.artist, artistName)
        }

        /** 针对大曲库过滤优化：先归一化目标歌手名，避免对每首歌重复做繁简与标点归一。 */
        fun filterTracksForArtist(tracks: List<Track>, artistName: String, artistId: String = ""): List<Track> {
            val wantNorm = com.trackferry.nativeapp.core.ArtistNameMatcher.norm(artistName)
            if (wantNorm.isEmpty() && artistId.isBlank()) return emptyList()
            return tracks.filter { track ->
                (artistId.isNotBlank() && track.artistId == artistId) ||
                    com.trackferry.nativeapp.core.ArtistNameMatcher.matchesNormalized(track.artist, wantNorm)
            }
        }

        fun filterAlbumsForArtist(albums: List<Album>, artistName: String, artistId: String = ""): List<Album> {
            val wantNorm = com.trackferry.nativeapp.core.ArtistNameMatcher.norm(artistName)
            if (wantNorm.isEmpty() && artistId.isBlank()) return emptyList()
            return albums.filter { alb ->
                (artistId.isNotBlank() && alb.artistId == artistId) ||
                    com.trackferry.nativeapp.core.ArtistNameMatcher.matchesNormalized(alb.artist, wantNorm)
            }
        }
    }

    private fun persistMirrorAsync() {
        scope.launch {
            mirrorLoad.join()
            saveMirrorToDisk()
        }
    }

    private fun trackToMirror(t: Track): JSONObject = JSONObject()
        .put("id", t.id)
        .put("title", t.title)
        .put("artist", t.artist)
        .put("artist_id", t.artistId)
        .put("album", t.album)
        .put("album_id", t.albumId)
        .put("duration_ms", t.durationMs)
        .put("quality_label", t.qualityLabel)
        .put("sample_rate", t.sampleRateHz)
        .put("bit_depth", t.bitDepth)
        .put("cover_url", t.coverUrl ?: "")
        .put("stream_url", t.streamUrl ?: "")
        .put("favorite", t.isFavorite)
        .put("offline", t.isOfflineCached)
        .put("instrumental", t.isInstrumental)
        .put("source_platform", t.sourcePlatform)
        .put("source_key", t.sourceKey)
        .put("chord_profile", t.chordProfile)
        .put("added_ms", t.addedMs)
        .put("disc_no", t.discNo)
        .put("track_no", t.trackNo)

    @Synchronized
    internal fun saveMirrorToDisk(): Boolean {
        return runCatching {
            if (!filesDir.exists()) filesDir.mkdirs()
            val sqlite = sqliteMirror != 0L
            val destination = if (sqlite) libraryStateFile else mirrorFile
            val snap = _library.value
            val root = JSONObject().apply {
                put("version", mirrorVersion)
                put("catalog_tag", catalogTag)
                if (!sqlite) put("albums", JSONArray().apply {
                    snap.albums.forEach { a ->
                        put(
                            JSONObject()
                                .put("id", a.id)
                                .put("name", a.title)
                                .put("artist", a.artist)
                                .put("cover_url", a.coverUrl ?: "")
                                .put("added_ms", a.addedMs)
                        )
                    }
                })
                if (!sqlite) put("artists", JSONArray().apply {
                    snap.artists.forEach { a ->
                        put(
                            JSONObject()
                                .put("name", a.name)
                                .put("cover_url", a.coverUrl ?: "")
                                .put("tracks", a.trackCount)
                                .put("albums", a.albumCount)
                        )
                    }
                })
                put("cache_used_mb", snap.cacheUsedMb)
                put("downloaded_ids", JSONArray(snap.downloadedTrackIds.toList()))
                put("playlists", JSONArray().apply {
                    snap.playlists.forEach { pl ->
                        put(
                            JSONObject()
                                .put("id", pl.id)
                                .put("guid", pl.guid)
                                .put("name", pl.name)
                                .put("description", pl.description)
                                .put("track_ids", JSONArray(pl.trackIds))
                                .put("track_count", pl.trackCount)
                                .put("cover_url", pl.coverUrl ?: "")
                                .put("local", pl.isLocal)
                                .put("read_only", pl.readOnly)
                                .put("can_manage", pl.canManage)
                                .put("managers_label", pl.managersLabel)
                                .put("from_source", pl.fromLabel)
                                .put("last_played_index", pl.lastPlayedIndex)
                                .put("last_played_position_ms", pl.lastPlayedPositionMs)
                                .put("updated_label", pl.updatedLabel)
                        )
                    }
                })
                put("play_history", JSONArray().apply {
                    _playHistory.value.forEach { h ->
                        put(
                            JSONObject()
                                .put("id", h.id)
                                .put("track_id", h.trackId)
                                .put("title", h.title)
                                .put("artist", h.artist)
                                .put("album", h.album)
                                .put("source_label", h.sourceLabel)
                                .put("output_name", h.outputName)
                                .put("played_at_ms", h.playedAtMs)
                        )
                    }
                })
            }
            val tmp = File(filesDir, "${destination.name}.tmp")
            // 第一行是除曲目外的全部内容，之后每行一首歌：几万首一次拼成整段 JSON 会撑爆内存
            tmp.bufferedWriter().use { out ->
                out.write(root.toString())
                if (!sqlite) snap.tracks.forEach { t ->
                    out.write("\n")
                    out.write(trackToMirror(t).toString())
                }
            }
            if (!tmp.renameTo(destination)) {
                tmp.copyTo(destination, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    @Synchronized
    internal fun loadMirrorFromDisk() {
        runCatching {
            val handle = ensureSqliteMirror()
            if (handle == 0L) {
                if (mirrorFile.exists()) mirrorFile.bufferedReader().use { readMirror(it) }
                return
            }
            var stats = mirrorResult(handle, """{"op":"stats"}""") as JSONObject
            if (mirrorFile.exists()) {
                val loaded = mirrorFile.bufferedReader().use { readMirror(it) }
                if (loaded && _library.value.tracks.isNotEmpty()) stats = importLegacyMirror(handle)
                publishMirror(stats)
                if (loaded && saveMirrorToDisk()) mirrorFile.delete()
            } else {
                if (libraryStateFile.exists()) libraryStateFile.bufferedReader().use { readMirror(it) }
                publishMirror(stats)
            }
        }
    }

    private fun importLegacyMirror(handle: Long): JSONObject {
        val snapshot = _library.value
        val version = mirrorVersion
        val tag = catalogTag
        mirrorResult(handle, """{"op":"begin","force":true}""")
        try {
            val size = 500
            for (offset in snapshot.tracks.indices step size) {
                val end = (offset + size).coerceAtMost(snapshot.tracks.size)
                val tracks = JSONArray(snapshot.tracks.subList(offset, end).map { row ->
                    trackToMirror(row).put("format", row.qualityLabel.substringBefore(' '))
                        .put("is_instrumental", row.isInstrumental)
                })
                val page = JSONObject().put("version", version).put("full_sync", true)
                    .put("has_more", end < snapshot.tracks.size).put("next_cursor", end)
                    .put("tracks", tracks)
                if (offset == 0) {
                    page.put("catalog_tag", tag)
                    page.put("albums", JSONArray(snapshot.albums.map { album ->
                        JSONObject().put("id", album.id).put("name", album.title).put("artist", album.artist)
                            .put("cover", album.coverUrl ?: "").put("added_ms", album.addedMs)
                            .put("tracks", album.trackIds.size)
                    }))
                    page.put("artists", JSONArray(snapshot.artists.map { artist ->
                        JSONObject().put("name", artist.name).put("cover", artist.coverUrl ?: "")
                            .put("tracks", artist.trackCount).put("albums", artist.albumCount)
                    }))
                }
                mirrorResult(handle, """{"op":"apply","page":$page}""")
            }
            return mirrorResult(handle, """{"op":"commit"}""") as JSONObject
        } finally {
            mirrorCall(handle, """{"op":"abort"}""")
        }
    }

    private fun readMirror(lines: java.io.BufferedReader): Boolean {
        val raw = lines.readLine().orEmpty()
        if (raw.isBlank()) return false
        val root = JSONObject(raw)
        val oldTracks = root.optJSONArray("tracks")
        if (!root.has("catalog_tag") && oldTracks == null) return false
        val cacheUsedMb = root.optInt("cache_used_mb", 0)
        val downloadedArr = root.optJSONArray("downloaded_ids") ?: JSONArray()
        val downloadedIds = buildSet {
            for (i in 0 until downloadedArr.length()) {
                val v = downloadedArr.optString(i)
                if (v.isNotBlank()) add(v)
            }
        }
        val tracks = buildList {
            var index = 0
            while (true) {
                val obj = if (oldTracks != null) {
                    if (index >= oldTracks.length()) break
                    oldTracks.optJSONObject(index++) ?: continue
                } else {
                    JSONObject(lines.readLine() ?: break)
                }
                val id = obj.optString("id").ifBlank { continue }
                val title = obj.optString("title", "未命名曲目")
                val album = obj.optString("album", "未知专辑")
                add(
                    Track(
                        id = id,
                        title = title,
                        artist = obj.optString("artist", "未知歌手"),
                        artistId = obj.optString("artist_id", "art-0"),
                        album = album,
                        albumId = obj.optString("album_id", "alb-0"),
                        durationMs = obj.optLong("duration_ms").coerceAtLeast(0L),
                        qualityLabel = obj.optString("quality_label", ""),
                        sampleRateHz = obj.optInt("sample_rate", 0),
                        bitDepth = obj.optInt("bit_depth", 0),
                        coverUrl = obj.optString("cover_url").ifBlank { null },
                        artwork = ClientApiService.paletteForSeed("$id-$album-$title"),
                        isFavorite = obj.optBoolean("favorite", false),
                        isOfflineCached = obj.optBoolean("offline", id in downloadedIds),
                        isInstrumental = obj.optBoolean("instrumental", false),
                        streamUrl = obj.optString("stream_url").ifBlank { null },
                        sourcePlatform = obj.optString("source_platform", "曲库"),
                        sourceKey = obj.optString("source_key", "library"),
                        chordProfile = obj.optInt("chord_profile", 0),
                        addedMs = obj.optLong("added_ms", 0L),
                        discNo = obj.optInt("disc_no", 0),
                        trackNo = obj.optInt("track_no", 0),
                    )
                )
            }
        }
        val playlistsArr = root.optJSONArray("playlists") ?: JSONArray()
        val playlists = buildList(playlistsArr.length()) {
            for (i in 0 until playlistsArr.length()) {
                val obj = playlistsArr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { continue }
                val name = obj.optString("name", "未命名歌单")
                val idsArr = obj.optJSONArray("track_ids") ?: JSONArray()
                val ids = buildList(idsArr.length()) {
                    for (j in 0 until idsArr.length()) {
                        val v = idsArr.optString(j)
                        if (v.isNotBlank()) add(v)
                    }
                }
                add(
                    Playlist(
                        id = id,
                        name = name,
                        description = obj.optString("description"),
                        trackIds = ids,
                        artwork = ClientApiService.paletteForSeed(id + name),
                        lastPlayedIndex = obj.optInt("last_played_index", 0),
                        lastPlayedPositionMs = obj.optLong("last_played_position_ms", 0L),
                        updatedLabel = obj.optString("updated_label", "离线镜像"),
                        guid = obj.optString("guid", id),
                        trackCount = obj.optInt("track_count", ids.size),
                        coverUrl = obj.optString("cover_url").ifBlank { null },
                        isLocal = obj.optBoolean("local", false),
                        readOnly = obj.optBoolean("read_only", false),
                        fromLabel = obj.optString("from_source", ""),
                        canManage = obj.optBoolean("can_manage", true),
                        managersLabel = obj.optString("managers_label", ""),
                    )
                )
            }
        }
        val albumsArr = root.optJSONArray("albums") ?: JSONArray()
        val albums = List(albumsArr.length()) { i ->
            val o = albumsArr.getJSONObject(i)
            val id = o.optString("id")
            val name = o.optString("name")
            val artist = o.optString("artist")
            Album(
                id = id,
                title = name,
                artist = artist,
                artistId = "art-${abs(artist.hashCode())}",
                year = 0,
                trackIds = emptyList(),
                artwork = ClientApiService.paletteForSeed(id + name),
                coverUrl = o.optString("cover_url").ifBlank { null },
                addedMs = o.optLong("added_ms", 0L),
            )
        }
        val artistsArr = root.optJSONArray("artists") ?: JSONArray()
        val artists = List(artistsArr.length()) { i ->
            val o = artistsArr.getJSONObject(i)
            val name = o.optString("name")
            Artist(
                id = "art-${abs(name.hashCode())}",
                name = name,
                bio = "",
                trackCount = o.optInt("tracks", 0),
                albumCount = o.optInt("albums", 0),
                artwork = ClientApiService.paletteForSeed(name),
                coverUrl = o.optString("cover_url").ifBlank { null },
            )
        }
        mirrorVersion = root.optLong("version", 0L)
        catalogTag = root.optString("catalog_tag")
        _library.value = LibrarySnapshot(
            tracks = tracks,
            albums = fillAlbumTracks(albums, tracks),
            artists = artists,
            playlists = playlists,
            downloadedTrackIds = downloadedIds,
            cacheUsedMb = cacheUsedMb,
        )

        val histArr = root.optJSONArray("play_history") ?: JSONArray()
        val history = buildList(histArr.length()) {
            for (i in 0 until histArr.length()) {
                val obj = histArr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { "hist-$i" }
                val trackId = obj.optString("track_id").ifBlank { continue }
                val title = obj.optString("title", "未命名曲目")
                val album = obj.optString("album", "未知专辑")
                add(
                    PlayHistoryEntry(
                        id = id,
                        trackId = trackId,
                        title = title,
                        artist = obj.optString("artist", "未知歌手"),
                        album = album,
                        sourceLabel = obj.optString("source_label", "曲库"),
                        outputName = obj.optString("output_name", "本机"),
                        playedAtMs = obj.optLong("played_at_ms", 0L),
                        artwork = ClientApiService.paletteForSeed("$trackId-$album-$title"),
                    )
                )
            }
        }
        _playHistory.value = history
        return true
    }
}

/**
 * tf-core 的 JNI 统一返回 `{"ok": true, "data": [...]}`；失败时 `ok` 为假。
 * 以前这里读 `tracks` 字段，永远取不到，每次都静默退回内存遍历。
 */
internal fun rustTrackArray(res: org.json.JSONObject?): org.json.JSONArray? {
    if (res == null || !res.optBoolean("ok", false)) {
        res?.optString("error")?.takeIf { it.isNotBlank() }?.let { android.util.Log.w("TfCore", "原生曲库查询失败：$it") }
        return null
    }
    return res.optJSONArray("data")
}
