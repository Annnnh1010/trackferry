package com.trackferry.nativeapp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import com.trackferry.nativeapp.network.AdminApiHelper
import com.trackferry.nativeapp.network.ClientApiService
import java.net.URLEncoder
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.core.PinyinSearch
import com.trackferry.nativeapp.core.SourceCatalog
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfMotion
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.rememberIosFlingBehavior
import com.trackferry.nativeapp.design.spec
import com.trackferry.nativeapp.model.Album
import com.trackferry.nativeapp.model.Artist
import com.trackferry.nativeapp.model.LibrarySnapshot
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.stage.CoverArtwork

@Composable
fun SearchScreen(
    library: LibrarySnapshot,
    currentTrackId: String?,
    activeOutput: OutputTarget,
    onlineSearchProvider: (String) -> List<Track>,
    onOpenOutputSheet: () -> Unit,
    onPlayTrack: (Track) -> Unit,
    onEnqueueNext: (Track) -> Unit,
    initialQuery: String = "",
    onConsumeInitialQuery: () -> Unit = {},
    onOpenArtist: (Artist) -> Boolean = { false },
    onOpenAlbum: (Album) -> Boolean = { false },
    onOpenOnlineShelf: (OnlineShelf) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val app = LocalContext.current.applicationContext as? TrackFerryApp
    val actions = LocalTrackFerryActions.current
    val listen = LocalListening.current
    val owner = if (listen) app?.playbackController?.listening?.partition.orEmpty() else ""
    val recent = if (listen) app?.playbackController?.listening?.recent?.collectAsState()?.value.orEmpty() else emptyList()
    val searchScope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var scopeTab by remember { mutableIntStateOf(0) } // 0 = 曲库, 1 = 在线音源
    var filterTab by remember { mutableIntStateOf(0) } // 0 全部, 1 歌曲, 2 歌手, 3 专辑
    var onlineSubmitNonce by remember { mutableIntStateOf(0) }
    var localSearchNear by remember { mutableStateOf(false) }
    var onlineExtraTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var onlinePage by remember { mutableIntStateOf(1) }
    var onlineHasMore by remember { mutableStateOf(false) }
    var onlinePaging by remember { mutableStateOf(false) }
    var onlineArtistsTotal by remember { mutableIntStateOf(0) }
    var onlineArtistsPage by remember { mutableIntStateOf(1) }
    var onlineArtistsMore by remember { mutableStateOf(false) }
    var onlineArtistsPaging by remember { mutableStateOf(false) }
    var onlineExtraArtists by remember { mutableStateOf<List<Artist>>(emptyList()) }
    var onlineAlbumsTotal by remember { mutableIntStateOf(0) }
    var onlineAlbumsPage by remember { mutableIntStateOf(1) }
    var onlineAlbumsMore by remember { mutableStateOf(false) }
    var onlineAlbumsPaging by remember { mutableStateOf(false) }
    var onlineExtraAlbums by remember { mutableStateOf<List<Album>>(emptyList()) }
    var onlineSearching by remember { mutableStateOf(false) }
    val sourceCatalog by SourceCatalog.state.collectAsState()
    var onlineSearchError by remember { mutableStateOf<String?>(null) }
    val history = remember(app) {
        mutableStateListOf<String>().apply {
            addAll(app?.preferences?.loadSearchHistory(owner).orEmpty())
        }
    }
    val recentSent = remember(app) {
        mutableStateListOf<Track>().apply {
            if (!listen) addAll(app?.preferences?.loadRecentSentTracks().orEmpty())
        }
    }

    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank()) {
            query = initialQuery
            scopeTab = 1
            onlineSubmitNonce++
            onConsumeInitialQuery()
        }
    }

    val isLive = AdminApiHelper.rememberIsLive(app)
    val trimmed = query.trim()

    val localSearchState by produceState(
        initialValue = Triple(emptyList<Track>(), emptyList<Artist>(), emptyList<Album>()),
        key1 = trimmed,
        key2 = isLive,
        key3 = library.catalogRevision to library.tracks,
    ) {
        if (trimmed.isEmpty()) {
            localSearchNear = false
            value = Triple(emptyList(), emptyList(), emptyList())
            return@produceState
        }
        localSearchNear = false
        val indexed = withContext(Dispatchers.Default) {
            val tracks = if (app != null && (isLive || library.trackCount != null)) {
                app.networkRepository.searchLocalTracks(trimmed, limit = 200)
            } else {
                PinyinSearch.searchTracks(library.tracks, trimmed)
            }
            val artists = library.artists.filter {
                it.name.contains(trimmed, ignoreCase = true) || PinyinSearch.matches(it.name, trimmed)
            }
            val albums = library.albums.filter {
                it.title.contains(trimmed, ignoreCase = true) ||
                    it.artist.contains(trimmed, ignoreCase = true) ||
                    PinyinSearch.matches(it.title, trimmed)
            }
            Triple(tracks, artists, albums)
        }
        value = indexed
        if (isLive && app != null) {
            delay(140L)
            val baseUrl = app.activeBaseUrl()
            val qualityKey = app.playbackStore.state.value.qualityTier.key
            val qEnc = URLEncoder.encode(trimmed, "UTF-8")
            val remote = AdminApiHelper.requestJson(app, "GET", "/api/library/search?q=$qEnc")
            if (remote.isSuccess) {
                val root = remote.getOrThrow()
                val rawTracksArr = root.optJSONArray("tracks")
                var anyNear = false
                if (rawTracksArr != null) {
                    for (i in 0 until rawTracksArr.length()) {
                        if (rawTracksArr.optJSONObject(i)?.optBoolean("near", false) == true) {
                            anyNear = true
                            break
                        }
                    }
                }
                localSearchNear = anyNear
                val tracks = ClientApiService.parseSearchJson(root.toString(), baseUrl = baseUrl, qualityKey = qualityKey)
                val artistsArr = root.optJSONArray("artists")
                val artists = buildList {
                    if (artistsArr != null) {
                        for (i in 0 until artistsArr.length()) {
                            val o = artistsArr.optJSONObject(i) ?: continue
                            val name = o.optString("name").ifBlank { continue }
                            val cov = o.optString("cover")
                            add(
                                Artist(
                                    id = "art-${abs(name.hashCode())}",
                                    name = name,
                                    bio = "",
                                    trackCount = o.optInt("tracks", 0),
                                    albumCount = o.optInt("albums", 1),
                                    artwork = ClientApiService.paletteForSeed(name),
                                    coverUrl = if (cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                                ),
                            )
                        }
                    }
                }
                val albumsArr = root.optJSONArray("albums")
                val albums = buildList {
                    if (albumsArr != null) {
                        for (i in 0 until albumsArr.length()) {
                            val o = albumsArr.optJSONObject(i) ?: continue
                            val name = o.optString("name").ifBlank { o.optString("album") }.ifBlank { continue }
                            val artist = o.optString("artist")
                            val aid = o.optString("id").ifBlank { "alb-${abs((name + artist).hashCode())}" }
                            val cov = o.optString("cover")
                            add(
                                Album(
                                    id = aid,
                                    title = name,
                                    artist = artist,
                                    artistId = "art-${abs(artist.hashCode())}",
                                    year = 0,
                                    trackIds = tracks.filter { it.album == name }.map { it.id },
                                    artwork = ClientApiService.paletteForSeed(aid + name),
                                    coverUrl = if (cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                                ),
                            )
                        }
                    }
                }
                value = Triple(
                    (indexed.first + tracks).distinctBy(Track::id).take(200),
                    artists.ifEmpty { indexed.second },
                    albums.ifEmpty { indexed.third },
                )
            }
        }
    }

    // 2. 在线搜索：先并行发起请求并在歌曲回来后立刻展示，不阻塞等待歌手/专辑；监听音源开关修订号自动重搜
    val onlineSearchState by produceState(
        initialValue = Triple(emptyList<Track>(), emptyList<Artist>(), emptyList<Album>()),
        key1 = trimmed,
        key2 = scopeTab,
        key3 = Triple(onlineSubmitNonce, isLive, sourceCatalog.revision),
    ) {
        if (trimmed.isEmpty() || scopeTab != 1) {
            if (trimmed.isEmpty()) {
                onlineExtraTracks = emptyList()
                onlinePage = 1
                onlineHasMore = false
                onlineExtraArtists = emptyList()
                onlineArtistsTotal = 0
                onlineArtistsPage = 1
                onlineArtistsMore = false
                onlineExtraAlbums = emptyList()
                onlineAlbumsTotal = 0
                onlineAlbumsPage = 1
                onlineAlbumsMore = false
                onlineSearching = false
                onlineSearchError = null
                value = Triple(emptyList(), emptyList(), emptyList())
            }
            return@produceState
        }
        onlineExtraTracks = emptyList()
        onlinePage = 1
        onlineHasMore = false
        onlineExtraArtists = emptyList()
        onlineArtistsTotal = 0
        onlineArtistsPage = 1
        onlineArtistsMore = false
        onlineExtraAlbums = emptyList()
        onlineAlbumsTotal = 0
        onlineAlbumsPage = 1
        onlineAlbumsMore = false
        onlineSearchError = null
        onlineSearching = true
        value = Triple(emptyList(), emptyList(), emptyList())
        try {
            delay(180L)
            if (isLive && app != null) {
                val baseUrl = app.activeBaseUrl()
                val token = app.serverConfig.value.deviceToken
                val qualityKey = app.playbackStore.state.value.qualityTier.key
                val qEnc = URLEncoder.encode(trimmed, "UTF-8")
                coroutineScope {
                    // 歌曲、歌手、专辑并行发出，歌曲回来立刻先上屏
                    val artistsDeferred = async {
                        AdminApiHelper.requestJson(app, "GET", "/api/library/online/artists?q=$qEnc")
                    }
                    val albumsDeferred = async {
                        AdminApiHelper.requestJson(app, "GET", "/api/library/online/albums?q=$qEnc")
                    }
                    val onlineJsonRes = AdminApiHelper.requestJson(app, "GET", "/api/library/online?q=$qEnc&page=1")
                    var songError: String? = null
                    val oTracks: List<Track> = if (onlineJsonRes.isSuccess) {
                        val root = onlineJsonRes.getOrThrow()
                        onlinePage = root.optInt("page", 1).coerceAtLeast(1)
                        onlineHasMore = root.optBoolean("more", false)
                        val parsed = ClientApiService.parseSearchJson(root.toString(), baseUrl = baseUrl, qualityKey = qualityKey)
                        if (parsed.isEmpty()) {
                            songError = summarizeOnlineSourceFailure(root.optJSONArray("sources"))
                        }
                        parsed
                    } else {
                        val primaryErr = onlineJsonRes.exceptionOrNull()?.message
                        val fallbackRes = app.apiService.search(baseUrl, token, trimmed, scope = "online", qualityKey = qualityKey)
                        if (fallbackRes.isSuccess) {
                            fallbackRes.getOrThrow()
                        } else {
                            songError = primaryErr?.takeIf { it.isNotBlank() }
                                ?: fallbackRes.exceptionOrNull()?.message
                                ?: "无法连接在线音源"
                            emptyList()
                        }
                    }

                    // 歌曲一回来立刻更新列表并结束主搜索态，无需等歌手和专辑
                    onlineSearchError = songError
                    value = Triple(oTracks, emptyList(), emptyList())
                    onlineSearching = false

                    val oArtists = artistsDeferred.await().getOrNull()?.let { obj ->
                        onlineArtistsTotal = obj.optInt("total", 0)
                        onlineArtistsPage = obj.optInt("page", 1).coerceAtLeast(1)
                        onlineArtistsMore = obj.optBoolean("more", false)
                        val arr = obj.optJSONArray("items") ?: obj.optJSONArray("artists")
                        buildList {
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val a = arr.optJSONObject(i) ?: continue
                                    val name = a.optString("name").ifBlank { continue }
                                    val cov = a.optString("cover")
                                    val srcKey = a.optString("source")
                                    val origin = a.optString("origin")
                                    add(
                                        Artist(
                                            id = a.optString("id").ifBlank { "on_art_${srcKey}_$name" },
                                            name = name,
                                            bio = srcKey,
                                            trackCount = a.optInt("songs", a.optInt("tracks", 0)),
                                            albumCount = a.optInt("albums", 0),
                                            artwork = ClientApiService.paletteForSeed(name),
                                            coverUrl = if (cov.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                                            sourceKey = srcKey,
                                            origin = origin,
                                        ),
                                    )
                                }
                            }
                        }
                    }.orEmpty().also { list ->
                        if (onlineArtistsTotal <= 0) onlineArtistsTotal = list.size
                    }
                    value = value.copy(second = oArtists)

                    val oAlbums = albumsDeferred.await().getOrNull()?.let { obj ->
                        onlineAlbumsTotal = obj.optInt("total", 0)
                        onlineAlbumsPage = obj.optInt("page", 1).coerceAtLeast(1)
                        onlineAlbumsMore = obj.optBoolean("more", false)
                        val arr = obj.optJSONArray("items") ?: obj.optJSONArray("albums")
                        buildList {
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val a = arr.optJSONObject(i) ?: continue
                                    val title = a.optString("name").ifBlank { a.optString("title") }.ifBlank { continue }
                                    val artist = a.optString("artist")
                                    val cov = a.optString("cover")
                                    val srcKey = a.optString("source")
                                    val origin = a.optString("origin")
                                    val releasedMs = a.optLong("released_ms", 0L)
                                    val year = if (releasedMs > 0L) {
                                        runCatching {
                                            java.time.Instant.ofEpochMilli(releasedMs).atZone(java.time.ZoneId.systemDefault()).year
                                        }.getOrDefault(0)
                                    } else a.optInt("year", 0)
                                    add(
                                        Album(
                                            id = a.optString("id").ifBlank { "on_alb_${srcKey}_$title" },
                                            title = title,
                                            artist = artist,
                                            artistId = "on_art_$artist",
                                            year = year,
                                            trackIds = emptyList(),
                                            artwork = ClientApiService.paletteForSeed(title + artist),
                                            coverUrl = if (cov.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                                            sourceKey = srcKey,
                                            origin = origin,
                                            songCount = a.optInt("songs", a.optInt("tracks", 0)),
                                        ),
                                    )
                                }
                            }
                        }
                    }.orEmpty().also { list ->
                        if (onlineAlbumsTotal <= 0) onlineAlbumsTotal = list.size
                    }
                    value = value.copy(third = oAlbums)
                }
                return@produceState
            }
            localSearchNear = false
            value = withContext(Dispatchers.Default) {
                val oTracks = onlineSearchProvider(trimmed)
                val oArtists = oTracks.groupBy { it.artist }.map { (name, songs) ->
                    Artist(
                        id = "on_art_$name",
                        name = name,
                        bio = "",
                        trackCount = songs.size,
                        albumCount = songs.map { it.album }.distinct().size,
                        artwork = songs.first().artwork,
                    )
                }
                val oAlbums = oTracks.filter { it.album.isNotBlank() }.groupBy { it.album }.map { (name, songs) ->
                    Album(
                        id = "on_alb_$name",
                        title = name,
                        artist = songs.first().artist,
                        artistId = songs.first().artistId,
                        year = 0,
                        trackIds = songs.map { it.id },
                        artwork = songs.first().artwork,
                    )
                }
                Triple(oTracks, oArtists, oAlbums)
            }
        } finally {
            onlineSearching = false
        }
    }

    val localTracks = localSearchState.first
    val localArtists = localSearchState.second
    val localAlbums = localSearchState.third
    val onlineTracks = remember(onlineSearchState.first, onlineExtraTracks) {
        if (onlineExtraTracks.isEmpty()) onlineSearchState.first
        else {
            val seen = HashSet<String>(onlineSearchState.first.size + onlineExtraTracks.size)
            buildList {
                onlineSearchState.first.forEach { if (seen.add(it.id)) add(it) }
                onlineExtraTracks.forEach { if (seen.add(it.id)) add(it) }
            }
        }
    }
    val onlineArtists = remember(onlineSearchState.second, onlineExtraArtists) {
        if (onlineExtraArtists.isEmpty()) onlineSearchState.second
        else (onlineSearchState.second + onlineExtraArtists).distinctBy { "${it.sourceKey}:${it.id}:${it.name}" }
    }
    val onlineAlbums = remember(onlineSearchState.third, onlineExtraAlbums) {
        if (onlineExtraAlbums.isEmpty()) onlineSearchState.third
        else (onlineSearchState.third + onlineExtraAlbums).distinctBy { "${it.sourceKey}:${it.id}:${it.title}" }
    }

    val activeTracks = if (scopeTab == 0) localTracks else onlineTracks
    val activeArtists = if (scopeTab == 0) localArtists else onlineArtists
    val activeAlbums = if (scopeTab == 0) localAlbums else onlineAlbums

    val recordHistory: (String) -> Unit = { word ->
        val w = word.trim()
        if (w.isNotEmpty()) {
            history.remove(w)
            history.add(0, w)
            if (history.size > 12) history.removeAt(history.lastIndex)
            app?.preferences?.saveSearchHistory(history.toList(), owner)
        }
    }
    val recordSent: (Track) -> Unit = record@{ track ->
        if (listen) return@record
        recentSent.removeAll { it.id == track.id }
        recentSent.add(0, track)
        if (recentSent.size > 12) recentSent.removeAt(recentSent.lastIndex)
        app?.preferences?.saveRecentSentTracks(recentSent.toList())
    }
    val loadMoreOnlineSongs: () -> Unit = {
        if (isLive && app != null && trimmed.isNotEmpty() && onlineHasMore && !onlinePaging) {
            onlinePaging = true
            val nextPage = onlinePage + 1
            val currentQ = trimmed
            searchScope.launch {
                val baseUrl = app.activeBaseUrl()
                val qualityKey = app.playbackStore.state.value.qualityTier.key
                val qEnc = URLEncoder.encode(currentQ, "UTF-8")
                AdminApiHelper.requestJson(app, "GET", "/api/library/online?q=$qEnc&page=$nextPage")
                    .onSuccess { root ->
                        if (query.trim() == currentQ) {
                            val pageTracks = ClientApiService.parseSearchJson(root.toString(), baseUrl = baseUrl, qualityKey = qualityKey)
                            val existingIds = onlineTracks.map { it.id }.toSet()
                            val fresh = pageTracks.filterNot { it.id in existingIds }
                            onlineExtraTracks = onlineExtraTracks + fresh
                            onlinePage = root.optInt("page", nextPage)
                            onlineHasMore = root.optBoolean("more", false) && fresh.isNotEmpty()
                        }
                    }
                onlinePaging = false
            }
        }
    }

    val loadMoreOnlineArtists: () -> Unit = {
        if (isLive && app != null && trimmed.isNotEmpty() && onlineArtistsMore && !onlineArtistsPaging) {
            onlineArtistsPaging = true
            val nextPage = onlineArtistsPage + 1
            val currentQ = trimmed
            searchScope.launch {
                val baseUrl = app.activeBaseUrl()
                val qEnc = URLEncoder.encode(currentQ, "UTF-8")
                AdminApiHelper.requestJson(app, "GET", "/api/library/online/artists?q=$qEnc&page=$nextPage")
                    .onSuccess { obj ->
                        if (query.trim() == currentQ) {
                            val arr = obj.optJSONArray("items") ?: obj.optJSONArray("artists")
                            val fresh = buildList {
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        val a = arr.optJSONObject(i) ?: continue
                                        val name = a.optString("name").ifBlank { continue }
                                        val cov = a.optString("cover")
                                        val srcKey = a.optString("source")
                                        add(
                                            Artist(
                                                id = a.optString("id").ifBlank { "on_art_${srcKey}_$name" },
                                                name = name,
                                                bio = srcKey,
                                                trackCount = a.optInt("songs", a.optInt("tracks", 0)),
                                                albumCount = a.optInt("albums", 0),
                                                artwork = ClientApiService.paletteForSeed(name),
                                                coverUrl = if (cov.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                                                sourceKey = srcKey,
                                                origin = a.optString("origin"),
                                            ),
                                        )
                                    }
                                }
                            }
                            onlineExtraArtists = onlineExtraArtists + fresh
                            onlineArtistsPage = obj.optInt("page", nextPage)
                            onlineArtistsMore = obj.optBoolean("more", false) && fresh.isNotEmpty()
                        }
                    }
                onlineArtistsPaging = false
            }
        }
    }
    val loadMoreOnlineAlbums: () -> Unit = {
        if (isLive && app != null && trimmed.isNotEmpty() && onlineAlbumsMore && !onlineAlbumsPaging) {
            onlineAlbumsPaging = true
            val nextPage = onlineAlbumsPage + 1
            val currentQ = trimmed
            searchScope.launch {
                val baseUrl = app.activeBaseUrl()
                val qEnc = URLEncoder.encode(currentQ, "UTF-8")
                AdminApiHelper.requestJson(app, "GET", "/api/library/online/albums?q=$qEnc&page=$nextPage")
                    .onSuccess { obj ->
                        if (query.trim() == currentQ) {
                            val arr = obj.optJSONArray("items") ?: obj.optJSONArray("albums")
                            val fresh = buildList {
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        val a = arr.optJSONObject(i) ?: continue
                                        val title = a.optString("name").ifBlank { a.optString("title") }.ifBlank { continue }
                                        val artist = a.optString("artist")
                                        val cov = a.optString("cover")
                                        val srcKey = a.optString("source")
                                        val releasedMs = a.optLong("released_ms", 0L)
                                        val year = if (releasedMs > 0L) {
                                            runCatching {
                                                java.time.Instant.ofEpochMilli(releasedMs).atZone(java.time.ZoneId.systemDefault()).year
                                            }.getOrDefault(0)
                                        } else a.optInt("year", 0)
                                        add(
                                            Album(
                                                id = a.optString("id").ifBlank { "on_alb_${srcKey}_$title" },
                                                title = title,
                                                artist = artist,
                                                artistId = "on_art_$artist",
                                                year = year,
                                                trackIds = emptyList(),
                                                artwork = ClientApiService.paletteForSeed(title + artist),
                                                coverUrl = if (cov.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                                                sourceKey = srcKey,
                                                origin = a.optString("origin"),
                                                songCount = a.optInt("songs", a.optInt("tracks", 0)),
                                            ),
                                        )
                                    }
                                }
                            }
                            onlineExtraAlbums = onlineExtraAlbums + fresh
                            onlineAlbumsPage = obj.optInt("page", nextPage)
                            onlineAlbumsMore = obj.optBoolean("more", false) && fresh.isNotEmpty()
                        }
                    }
                onlineAlbumsPaging = false
            }
        }
    }

    val fling = rememberIosFlingBehavior()
    val bottomClearance = maxOf(
        contentBottomClearance(hasNowBar = currentTrackId != null),
        imeBottom() + DesignTokens.Layout.gutterDp,
    )
    val inputStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.bodyLarge)
    val sectionTitleStyle = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = DesignTokens.Layout.gutterDp),
        ) {
            Spacer(Modifier.height(DesignTokens.Layout.chipRadiusDp))

            // 顶部：与 PWA Search.tsx:267 一致，左侧「搜索」大标题 + 右侧「播放到 本机 ▾」液态玻璃胶囊（y=22, h=44, r=22）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DesignTokens.Layout.chipHeightDp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "搜索",
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.displayLarge,
                    fontWeight = FontWeight.Bold,
                )
                Box(
                    modifier = Modifier
                        .height(DesignTokens.Layout.chipHeightDp)
                        .spec(id = "search.outputChip", radius = DesignTokens.Layout.chipRadiusDp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (listen) ListenPill("最近播放", "M12 7v5l4 2M4 9a8 8 0 1 1 0 6M4 4v5h5", "listen.search.history", onOpenOutputSheet)
                    else OutputPillBadge(activeOutput = activeOutput, onClick = onOpenOutputSheet)
                }
            }

            Spacer(Modifier.height(16.dp))

            // 圆角液态玻璃搜索框（x=18, y=82, w=376, h=52, r=26）
            LiquidGlassSurface(
                shape = RoundedCornerShape(DesignTokens.Layout.searchBoxRadiusDp),
                elevation = DesignTokens.Layout.dockCapsulePaddingDp * 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DesignTokens.Layout.searchBoxHeightDp)
                    .spec(id = "search.box", radius = DesignTokens.Layout.searchBoxRadiusDp),
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(DesignTokens.Layout.trackCoverSizeDp)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.Center,
                    ) {
                        TfVectorIcon(icon = TfIcon.Search, tint = palette.ink2, size = 19.dp)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .spec(id = "search.input", font = inputStyle),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = "歌名、歌手、专辑",
                                color = palette.ink3,
                                style = inputStyle.copy(color = palette.ink3),
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = inputStyle,
                            cursorBrush = SolidColor(palette.stone),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    recordHistory(query)
                                    onlineSubmitNonce++
                                }
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable {
                                    query = ""
                                    filterTab = 0
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            TfVectorIcon(icon = TfIcon.Close, tint = palette.ink2, size = 15.dp)
                        }
                    } else {
                        Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                    }
                }
            }

            AnimatedContent(
                targetState = trimmed.isEmpty(),
                transitionSpec = {
                    (fadeIn(tween(200, easing = FastOutSlowInEasing)) + slideInVertically(
                        animationSpec = tween(200, easing = FastOutSlowInEasing),
                        initialOffsetY = { 14 },
                    )) togetherWith fadeOut(tween(140))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                label = "SearchModeTransition",
            ) { isEmptyQuery ->
            if (isEmptyQuery) {
                // 空态：搜索框底边 y=134 → 距「推荐歌手」标题 y=175.5 间隔 41.5dp
                LazyColumn(
                    flingBehavior = fling,
                    contentPadding = PaddingValues(top = 41.5.dp, bottom = bottomClearance),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (recent.isNotEmpty()) item {
                        Column {
                            Row(Modifier.fillMaxWidth().height(DesignTokens.Layout.chipHeightDp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("最近播放", color = palette.inkBright, fontWeight = FontWeight.SemiBold, fontSize = DesignTokens.TypeSize.versionNumber)
                                Text("查看全部", color = palette.ink2, fontSize = DesignTokens.TypeSize.body,
                                    modifier = Modifier.clickable(onClick = onOpenOutputSheet).padding(vertical = DesignTokens.Layout.spaceXlDp))
                            }
                            val active = recent.indexOfFirst { it.track.id == currentTrackId }
                            recent.take(5).forEachIndexed { index, entry ->
                                RecentSongRow(entry, index == active, app?.playbackStore?.state?.value?.isPlaying == true,
                                    first = index == 0, preview = true) { onPlayTrack(entry.track) }
                            }
                        }
                    }
                    if (history.isNotEmpty()) {
                        item {
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "最近搜过",
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.caption,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "清空",
                                        color = palette.ink3,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                            .clickable {
                                                history.clear()
                                                app?.preferences?.saveSearchHistory(emptyList(), owner)
                                            }
                                            .padding(horizontal = 6.dp, vertical = 3.dp),
                                    )
                                }
                                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                    keyedItems(
                                        items = history,
                                        key = { it },
                                        contentType = { "search_history" },
                                    ) { item ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                                                .background(palette.elevated.copy(alpha = 0.65f))
                                                .border(0.6.dp, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.gutterDp))
                                                .clickable { query = item }
                                                .padding(horizontal = 14.dp, vertical = 7.dp),
                                        ) {
                                            Text(item, color = palette.ink, fontSize = DesignTokens.TypeSize.caption)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (recentSent.isNotEmpty()) {
                        item(key = "recent_sent") {
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "最近送过",
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.caption,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "清空",
                                        color = palette.ink3,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                            .clickable {
                                                recentSent.clear()
                                                app?.preferences?.saveRecentSentTracks(emptyList())
                                            }
                                            .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                                    )
                                }
                                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                recentSent.take(6).forEachIndexed { idx, sentTrack ->
                                    val isPlaying = sentTrack.id == currentTrackId
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                            .clickable {
                                                recordSent(sentTrack)
                                                onPlayTrack(sentTrack)
                                            }
                                            .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        CoverArtwork(
                                            artwork = sentTrack.artwork,
                                            size = DesignTokens.Layout.nowBarCoverSizeDp,
                                            cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                                            coverUrl = sentTrack.coverUrl,
                                        )
                                        Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = sentTrack.title,
                                                color = if (isPlaying) palette.stone else palette.inkBright,
                                                fontSize = DesignTokens.TypeSize.body,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = sentTrack.artist.ifBlank { "未知歌手" },
                                                color = palette.ink2,
                                                fontSize = DesignTokens.TypeSize.caption,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(DesignTokens.Layout.sheetHandleWidthDp)
                                                .clip(CircleShape)
                                                .clickable {
                                                    actions?.openTrackMenu(sentTrack) ?: onEnqueueNext(sentTrack)
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            TfVectorIcon(icon = TfIcon.MoreDots, tint = palette.ink2, size = DesignTokens.Layout.controlSecondaryIconDp)
                                        }
                                    }
                                    if (idx < minOf(recentSent.size, 6) - 1) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(DesignTokens.Glass.borderWidth)
                                                .background(palette.lineSoft),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (library.artists.isNotEmpty()) {
                        item {
                            Column {
                                Box(
                                    modifier = Modifier
                                        .height(25.dp)
                                        .spec(id = "search.sectionTitle", font = sectionTitleStyle),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    Text(
                                        text = "推荐歌手",
                                        color = palette.inkBright,
                                        style = sectionTitleStyle,
                                    )
                                }
                                Spacer(Modifier.height(9.5.dp))
                                val artistCols = adaptiveGridColumns(phone = 3, tablet = 5, largeTablet = 6)
                                val artistRows = remember(library.artists, artistCols) {
                                    library.artists.take(if (artistCols <= 3) 9 else artistCols * 2).chunked(artistCols)
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space3xlDp)) {
                                    artistRows.forEachIndexed { rowIdx, row ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                                        ) {
                                            row.forEachIndexed { colIdx, artist ->
                                                val isSecond = rowIdx == 0 && colIdx == 1
                                                Column(
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(105.5.dp)
                                                        .then(if (isSecond) Modifier.spec(id = "search.singer") else Modifier)
                                                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                                        .clickable {
                                                            query = artist.name
                                                            recordHistory(artist.name)
                                                        },
                                                ) {
                                                    Box(
                                                        modifier = if (isSecond) {
                                                            Modifier.spec(
                                                                id = "search.singerCover",
                                                                radius = DesignTokens.Layout.sheetHandleWidthDp,
                                                            )
                                                        } else {
                                                            Modifier
                                                        },
                                                    ) {
                                                        CoverArtwork(
                                                            artwork = artist.artwork,
                                                            size = DesignTokens.Layout.playerCoverDp,
                                                            cornerRadius = DesignTokens.Layout.sheetHandleWidthDp,
                                                            coverUrl = artist.coverUrl,
                                                        )
                                                    }
                                                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                                    Text(
                                                        text = artist.name,
                                                        color = palette.inkBright,
                                                        fontSize = DesignTokens.TypeSize.caption,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                            }
                                            repeat(artistCols - row.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (history.isEmpty()) {
                        item(key = "search_tip") {
                            Text(
                                text = "搜到后点一下就放。",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.caption,
                            )
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                Spacer(Modifier.height(14.dp))
                // 浮雕二段滑动胶囊：曲库 N | 在线音源 M（浅色纯白微投影，深色顶光液态玻璃）
                val scopeTrackShape = RoundedCornerShape(DesignTokens.Layout.chipRadiusDp)
                val scopeThumbShape = RoundedCornerShape(DesignTokens.Layout.gutterDp)
                val scopeTrackBg = if (palette.isDark) Color.Black.copy(alpha = 0.24f) else palette.ink.copy(alpha = 0.065f)
                val scopeThumbBrush = if (palette.isDark) {
                    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.11f)))
                } else {
                    Brush.verticalGradient(listOf(Color.White, Color.White.copy(alpha = 0.94f)))
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Layout.nowBarCoverSizeDp)
                        .clip(scopeTrackShape)
                        .background(scopeTrackBg)
                        .border(
                            DesignTokens.Glass.borderWidth * 0.7f,
                            if (palette.isDark) Color.White.copy(alpha = 0.08f) else palette.ink.copy(alpha = 0.08f),
                            scopeTrackShape,
                        ),
                ) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(DesignTokens.Layout.dockCapsulePaddingDp),
                    ) {
                        val halfW = maxWidth / 2
                        val lensXState = animateDpAsState(
                            targetValue = halfW * scopeTab,
                            animationSpec = TfMotion.jellySpring(),
                            label = "SearchScopeLens",
                        )
                        Box(
                            modifier = Modifier
                                .offset { IntOffset(lensXState.value.roundToPx(), 0) }
                                .width(halfW)
                                .fillMaxHeight()
                                .shadow(
                                    elevation = if (palette.isDark) 4.dp else 3.dp,
                                    shape = scopeThumbShape,
                                    ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.28f else 0.09f),
                                    spotColor = Color.Black.copy(alpha = if (palette.isDark) 0.34f else 0.12f),
                                )
                                .clip(scopeThumbShape)
                                .background(scopeThumbBrush)
                                .border(
                                    DesignTokens.Glass.borderWidth * 0.7f,
                                    if (palette.isDark) Color.White.copy(alpha = 0.22f) else Color.White,
                                    scopeThumbShape,
                                ),
                        )
                        Row(modifier = Modifier.fillMaxSize()) {
                            val localCountLabel = "${localTracks.size}${if (localTracks.size >= 200) "+" else ""}"
                            val onlineCountLabel = "${onlineTracks.size}${if (onlineHasMore) "+" else ""}"
                            listOf(
                                "曲库" to localCountLabel,
                                "在线音源" to onlineCountLabel,
                            ).forEachIndexed { idx, (label, countText) ->
                                val selected = scopeTab == idx
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(19.dp))
                                        .clickable {
                                            scopeTab = idx
                                            filterTab = 0
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        text = label,
                                        color = if (selected) palette.inkBright else palette.ink2,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = countText,
                                        color = if (selected) palette.ink2 else palette.ink3,
                                        fontSize = DesignTokens.TypeSize.caption,
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                // 二级过滤小胶囊行：全部 | 歌曲 N(+) | 歌手 M | 专辑 K（对齐 Search.tsx:204, 291-297）
                val songsMoreFlag = if (scopeTab == 0) localTracks.size >= 200 else onlineHasMore
                val artistsTotalDisplay = if (scopeTab == 0) localArtists.size else maxOf(onlineArtistsTotal, onlineArtists.size)
                val albumsTotalDisplay = if (scopeTab == 0) localAlbums.size else maxOf(onlineAlbumsTotal, onlineAlbums.size)
                val filterSpecs = listOf(
                    Triple(0, "全部", null as String?),
                    Triple(1, "歌曲", "${activeTracks.size}${if (songsMoreFlag) "+" else ""}"),
                    Triple(2, "歌手", artistsTotalDisplay.toString()),
                    Triple(3, "专辑", albumsTotalDisplay.toString()),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    filterSpecs.forEach { (idx, label, countText) ->
                        val selected = filterTab == idx
                        val disabled = !selected && countText == "0"
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    when {
                                        selected -> palette.lensRest
                                        disabled -> palette.elevated.copy(alpha = 0.25f)
                                        else -> palette.elevated.copy(alpha = 0.55f)
                                    }
                                )
                                .border(
                                    width = 0.6.dp,
                                    color = if (selected) palette.glassRimStart.copy(alpha = 0.35f) else palette.lineSoft,
                                    shape = RoundedCornerShape(16.dp),
                                )
                                .clickable(enabled = !disabled) { filterTab = idx }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = label,
                                color = when {
                                    selected -> palette.inkBright
                                    disabled -> palette.ink3.copy(alpha = 0.5f)
                                    else -> palette.ink2
                                },
                                fontSize = DesignTokens.TypeSize.caption,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            if (countText != null) {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = countText,
                                    color = if (disabled) palette.ink3.copy(alpha = 0.45f) else palette.ink3,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                val showArtists = (filterTab == 0 || filterTab == 2) && activeArtists.isNotEmpty()
                val showAlbums = (filterTab == 0 || filterTab == 3) && activeAlbums.isNotEmpty()
                val showSongs = (filterTab == 0 || filterTab == 1) && activeTracks.isNotEmpty()

                if (!showArtists && !showAlbums && !showSongs) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = DesignTokens.Layout.gutterDp),
                        ) {
                            when {
                                scopeTab == 1 && onlineSearching -> {
                                    LoadingState(title = "正在搜索在线音源…")
                                }
                                scopeTab == 1 && onlineSearchError != null -> {
                                    Text(
                                        text = "在线搜索失败：$onlineSearchError",
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.body,
                                        textAlign = TextAlign.Center,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                                    PwaButton(
                                        text = "重试",
                                        kind = PwaBtnKind.Quiet,
                                        onClick = { onlineSubmitNonce++ },
                                    )
                                }
                                else -> {
                                    Text(
                                        text = if (scopeTab == 0) "曲库里没有「$trimmed」" else "在线音源也没有找到「$trimmed」",
                                        color = palette.ink3,
                                        fontSize = DesignTokens.TypeSize.body,
                                    )
                                    if (scopeTab == 0) {
                                        Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                                                .background(palette.stone)
                                                .clickable { scopeTab = 1 }
                                                .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
                                        ) {
                                            Text(
                                                text = "在线找",
                                                color = palette.inkOnStone,
                                                fontSize = DesignTokens.TypeSize.caption,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val resultListState = rememberLazyListState()
                    LaunchedEffect(scopeTab, filterTab, trimmed) {
                        resultListState.scrollToItem(0)
                    }
                    LaunchedEffect(onlineArtists.firstOrNull()?.id, onlineAlbums.firstOrNull()?.id) {
                        if (scopeTab == 1 && (filterTab == 0 || filterTab == 2 || filterTab == 3)) {
                            resultListState.scrollToItem(0)
                        }
                    }
                    LazyColumn(
                        state = resultListState,
                        flingBehavior = fling,
                        contentPadding = PaddingValues(bottom = bottomClearance),
                        modifier = Modifier.weight(1f),
                    ) {
                        // 歌手结果行（1:1 复刻 Search.tsx:64-67：歌手 [来源图标+来源名] [N 首] [M 张专辑]，0 首绝不显示）
                        if (showArtists) {
                            val list = if (filterTab == 0) activeArtists.take(3) else activeArtists
                            keyedItemsIndexed(list, key = { idx, it -> "art_${scopeTab}_${it.id}_$idx" }) { idx, artist ->
                                val srcName = if (scopeTab == 1 && artist.sourceKey.isNotBlank()) {
                                    SourceCatalog.sourceDisplayName(artist.sourceKey, artist.origin, sourceCatalog)
                                } else ""
                                val tailParts = buildList {
                                    if (artist.trackCount > 0) add("${artist.trackCount} 首")
                                    if (scopeTab == 1 && artist.albumCount > 0) add("${artist.albumCount} 张专辑")
                                }.joinToString("　")
                                SearchGroupRow(
                                    title = artist.name,
                                    leadLabel = "歌手",
                                    sourceKey = if (scopeTab == 1) artist.sourceKey else "",
                                    origin = if (scopeTab == 1) artist.origin else "",
                                    sourceName = srcName,
                                    tailText = tailParts,
                                    artwork = artist.artwork,
                                    coverUrl = artist.coverUrl,
                                    isCircle = true,
                                    showDivider = idx < list.lastIndex || showAlbums || showSongs,
                                    onClick = {
                                        recordHistory(artist.name)
                                        if (scopeTab == 1 && artist.sourceKey.isNotBlank() && !artist.id.startsWith("on_art_")) {
                                            // 在线歌手：同网页，打开它的热门歌曲页，不再拿名字重搜
                                            onOpenOnlineShelf(
                                                OnlineShelf("artist", artist.sourceKey, artist.id, artist.name, "", artist.coverUrl, artist.artwork),
                                            )
                                        } else if (scopeTab != 0 || !onOpenArtist(artist)) {
                                            query = artist.name
                                        }
                                    },
                                    onPlay = {
                                        recordHistory(trimmed)
                                        val fromOnline = scopeTab == 1
                                        searchScope.launch {
                                            val songs = if (!fromOnline && app != null && !app.switchingRepository.isSandboxMode()) {
                                                withContext(Dispatchers.IO) { app.networkRepository.tracksForArtist(artist.name, artist.id) }
                                            } else {
                                                val candidates = if (fromOnline) onlineTracks else library.tracks
                                                com.trackferry.nativeapp.data.NetworkRepository.filterTracksForArtist(candidates, artist.name, artist.id)
                                            }
                                            if (songs.isNotEmpty()) {
                                                app?.haptics?.mediumClick()
                                                if (app != null) app.playbackController.playQueue(songs, 0)
                                                else onPlayTrack(songs.first())
                                            }
                                        }
                                    },
                                )
                            }
                            if (filterTab == 2 && scopeTab == 1 && onlineArtistsMore) {
                                item(key = "online_artists_load_more") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = DesignTokens.Layout.playerCoverRadiusDp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        PwaButton(
                                            text = if (onlineArtistsPaging) "正在加载…" else "加载更多",
                                            kind = PwaBtnKind.Quiet,
                                            enabled = !onlineArtistsPaging,
                                            onClick = loadMoreOnlineArtists,
                                        )
                                    }
                                }
                            }
                        }

                        // 专辑结果行（1:1 复刻 Search.tsx:68：专辑 [歌手] [来源图标+来源名] [N 首] [年份]）
                        if (showAlbums) {
                            val list = if (filterTab == 0) activeAlbums.take(4) else activeAlbums
                            keyedItemsIndexed(list, key = { idx, it -> "alb_${scopeTab}_${it.id}_$idx" }) { idx, album ->
                                val srcName = if (scopeTab == 1 && album.sourceKey.isNotBlank()) {
                                    SourceCatalog.sourceDisplayName(album.sourceKey, album.origin, sourceCatalog)
                                } else ""
                                val leadLabel = listOf("专辑", album.artist).filter { it.isNotBlank() }.joinToString("　")
                                val tailParts = buildList {
                                    if (album.songCount > 0) add("${album.songCount} 首")
                                    if (album.year > 0) add(album.year.toString())
                                }.joinToString("　")
                                SearchGroupRow(
                                    title = album.title,
                                    leadLabel = leadLabel,
                                    sourceKey = if (scopeTab == 1) album.sourceKey else "",
                                    origin = if (scopeTab == 1) album.origin else "",
                                    sourceName = srcName,
                                    tailText = tailParts,
                                    artwork = album.artwork,
                                    coverUrl = album.coverUrl,
                                    isCircle = false,
                                    showDivider = idx < list.lastIndex || showSongs,
                                    onClick = {
                                        recordHistory(album.title)
                                        if (scopeTab == 1 && album.sourceKey.isNotBlank() && !album.id.startsWith("on_alb_")) {
                                            // 在线专辑：同网页，打开专辑曲目页，不再拿专辑名重搜
                                            onOpenOnlineShelf(
                                                OnlineShelf("album", album.sourceKey, album.id, album.title, album.artist, album.coverUrl, album.artwork),
                                            )
                                        } else if (scopeTab != 0 || !onOpenAlbum(album)) {
                                            query = album.title
                                        }
                                    },
                                    onPlay = {
                                        recordHistory(trimmed)
                                        val fromOnline = scopeTab == 1
                                        searchScope.launch {
                                            val songs = when {
                                                fromOnline -> onlineTracks.filter { it.album == album.title }
                                                app != null -> withContext(Dispatchers.IO) {
                                                    val indexed = if (app.switchingRepository.isSandboxMode()) null else {
                                                        app.networkRepository.tracksForAlbum(album.id)?.ifEmpty {
                                                            app.networkRepository.tracksForAlbum(album.title).orEmpty()
                                                        }
                                                    }
                                                    indexed?.takeIf { it.isNotEmpty() }
                                                        ?: album.trackIds.mapNotNull(app.repository::getTrack)
                                                }
                                                else -> {
                                                    val byId = library.tracks.associateBy { it.id }
                                                    album.trackIds.mapNotNull(byId::get)
                                                }
                                            }
                                            if (songs.isNotEmpty()) {
                                                app?.haptics?.mediumClick()
                                                if (app != null) app.playbackController.playQueue(songs, 0)
                                                else onPlayTrack(songs.first())
                                            }
                                        }
                                    },
                                )
                            }
                            if (filterTab == 3 && scopeTab == 1 && onlineAlbumsMore) {
                                item(key = "online_albums_load_more") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = DesignTokens.Layout.playerCoverRadiusDp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        PwaButton(
                                            text = if (onlineAlbumsPaging) "正在加载…" else "加载更多",
                                            kind = PwaBtnKind.Quiet,
                                            enabled = !onlineAlbumsPaging,
                                            onClick = loadMoreOnlineAlbums,
                                        )
                                    }
                                }
                            }
                        }

                        // 歌曲结果行（50dp 封面，正在播压暗叠白色跳动三柱 EQ + 琥珀金歌名 + ··· 弹全局 TrackMenu；受限/不可播曲目置灰禁点）
                        if (showSongs) {
                            if (scopeTab == 0 && localSearchNear) {
                                item(key = "search_near_notice") {
                                    Text(
                                        text = "曲库里没有“$trimmed”，下面是差一个字的，看看是不是要找的",
                                        color = palette.ink3,
                                        fontSize = DesignTokens.TypeSize.caption,
                                        modifier = Modifier.padding(bottom = DesignTokens.Layout.trackCoverRadiusDp),
                                    )
                                }
                            }
                            keyedItemsIndexed(activeTracks, key = { idx, it -> "trk_${scopeTab}_${it.id}_$idx" }) { idx, track ->
                                val isPlaying = track.id == currentTrackId
                                val isUnavailable = track.restricted || track.dead.isNotBlank()
                                val noteText = when {
                                    track.dead.isNotBlank() -> "放不了"
                                    track.restricted -> "要会员"
                                    else -> track.note
                                }
                                val displaySourceName = if (scopeTab == 1) {
                                    SourceCatalog.sourceDisplayName(track.sourceKey, track.origin, sourceCatalog)
                                        .ifBlank { track.sourcePlatform }
                                } else ""
                                Column(modifier = Modifier.fillMaxWidth().alpha(if (isUnavailable) 0.50f else 1f)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 64.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable(enabled = !isUnavailable) {
                                                recordHistory(trimmed)
                                                recordSent(track)
                                                onPlayTrack(track)
                                            }
                                            .padding(vertical = 7.dp, horizontal = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier.size(50.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (scopeTab == 1 && track.coverUrl.isNullOrBlank()) {
                                                SourceBadgeIcon(
                                                    source = track.sourceKey,
                                                    origin = track.origin,
                                                    size = DesignTokens.Layout.trackCoverSizeDp,
                                                )
                                            } else {
                                                CoverArtwork(artwork = track.artwork, size = 50.dp, cornerRadius = 9.dp, coverUrl = track.coverUrl)
                                            }
                                            if (isPlaying) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .clip(RoundedCornerShape(9.dp))
                                                        .background(Color.Black.copy(alpha = 0.48f)),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    PlayingEqBars(color = Color.White, barWidth = 2.5.dp, maxHeight = 15.dp)
                                                }
                                            }
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = track.title,
                                                color = if (isPlaying) palette.stone else palette.inkBright,
                                                fontSize = DesignTokens.TypeSize.body,
                                                fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                                            ) {
                                                Text(
                                                    text = track.artist.ifBlank { "没有歌手信息" },
                                                    color = palette.ink2,
                                                    fontSize = DesignTokens.TypeSize.caption,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                if (scopeTab == 1 && displaySourceName.isNotBlank()) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                                                    ) {
                                                        SourceBadgeIcon(
                                                            source = track.sourceKey,
                                                            origin = track.origin,
                                                            size = DesignTokens.Layout.gutterDp - DesignTokens.Layout.dockCapsulePaddingDp,
                                                        )
                                                        Text(
                                                            text = displaySourceName,
                                                            color = palette.ink3,
                                                            fontSize = DesignTokens.TypeSize.dockLabel,
                                                            maxLines = 1,
                                                        )
                                                    }
                                                }
                                                if (scopeTab == 1 && noteText.isNotBlank()) {
                                                    Text(
                                                        text = noteText,
                                                        color = if (isUnavailable) palette.bad else palette.ink3,
                                                        fontSize = DesignTokens.TypeSize.dockLabel,
                                                        fontWeight = if (isUnavailable) FontWeight.Medium else FontWeight.Normal,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                        }
                                        // 对齐 Search.tsx:252：不可播（要会员/放不了）曲目隐藏右侧 ··· 菜单按钮
                                        if (!isUnavailable) {
                                            Box(
                                                modifier = Modifier
                                                    .size(36.dp)
                                                    .clip(CircleShape)
                                                    .clickable {
                                                        actions?.openTrackMenu(track) ?: onEnqueueNext(track)
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                TfVectorIcon(icon = TfIcon.MoreDots, tint = palette.ink2, size = 19.dp)
                                            }
                                        }
                                    }
                                    if (idx < activeTracks.lastIndex) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 64.dp)
                                                .height(0.5.dp)
                                                .background(palette.lineSoft),
                                        )
                                    }
                                }
                            }
                            if (scopeTab == 1 && onlineHasMore) {
                                item(key = "online_load_more") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = DesignTokens.Layout.playerCoverRadiusDp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        PwaButton(
                                            text = if (onlinePaging) "正在加载…" else "加载更多",
                                            kind = PwaBtnKind.Quiet,
                                            enabled = !onlinePaging,
                                            onClick = loadMoreOnlineSongs,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
            }
        }
    }
}

@Composable
private fun SearchGroupRow(
    title: String,
    leadLabel: String,
    sourceKey: String = "",
    origin: String = "",
    sourceName: String = "",
    tailText: String = "",
    artwork: com.trackferry.nativeapp.model.ArtworkPalette,
    coverUrl: String? = null,
    isCircle: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
    onPlay: () -> Unit,
) {
    val palette = LocalPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onClick)
                .padding(vertical = 7.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverArtwork(
                artwork = artwork,
                size = 50.dp,
                cornerRadius = if (isCircle) 25.dp else 9.dp,
                coverUrl = coverUrl,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.body,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                ) {
                    if (leadLabel.isNotBlank()) {
                        Text(
                            text = leadLabel,
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (sourceKey.isNotBlank() && sourceName.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                        ) {
                            SourceBadgeIcon(
                                source = sourceKey,
                                origin = origin.ifBlank { null },
                                size = DesignTokens.Layout.gutterDp - DesignTokens.Layout.dockCapsulePaddingDp,
                            )
                            Text(
                                text = sourceName,
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                                maxLines = 1,
                            )
                        }
                    }
                    if (tailText.isNotBlank()) {
                        Text(
                            text = tailText,
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(palette.elevated2.copy(alpha = 0.85f))
                    .border(0.6.dp, palette.lineSoft, CircleShape)
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) {
                TfVectorIcon(icon = TfIcon.Play, tint = palette.inkBright, size = 15.dp)
            }
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 64.dp)
                    .height(0.5.dp)
                    .background(palette.lineSoft),
            )
        }
    }
}

/** 所有在线音源均失败/超时/关闭时，从服务端 `sources` 汇总可读的失败原因；否则返回 null（视为正常无结果）。 */
private fun summarizeOnlineSourceFailure(sources: org.json.JSONArray?): String? {
    if (sources == null || sources.length() == 0) return null
    var enabledCount = 0
    val errors = mutableListOf<String>()
    for (i in 0 until sources.length()) {
        val o = sources.optJSONObject(i) ?: continue
        val state = o.optString("state").lowercase()
        if (state == "disabled" || state == "skipped") continue
        enabledCount++
        if (state == "error" || state == "timeout" || state == "open") {
            val label = ClientApiService.sourcePlatformLabel(o.optString("source"))
            val detail = o.optString("detail").ifBlank {
                when (state) {
                    "timeout" -> "超时"
                    "open" -> "暂时熔断"
                    else -> "请求失败"
                }
            }
            errors.add("$label（$detail）")
        }
    }
    if (enabledCount == 0) return "服务端尚未启用任何在线音源"
    if (errors.size == enabledCount) return errors.take(2).joinToString("；")
    return null
}
