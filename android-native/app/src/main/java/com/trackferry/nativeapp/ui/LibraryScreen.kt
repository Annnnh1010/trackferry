package com.trackferry.nativeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import com.trackferry.nativeapp.data.NetworkRepository
import com.trackferry.nativeapp.network.AdminApiHelper
import com.trackferry.nativeapp.network.ClientApiService
import kotlinx.coroutines.launch
import java.net.URLEncoder
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.R
import com.trackferry.nativeapp.core.ListRules
import com.trackferry.nativeapp.core.PinyinSearch
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.rememberIosFlingBehavior
import com.trackferry.nativeapp.design.spec
import com.trackferry.nativeapp.model.Album
import com.trackferry.nativeapp.model.Artist
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.model.CatalogSort
import com.trackferry.nativeapp.model.LibrarySnapshot
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.Playlist
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.stage.CoverArtwork
import com.trackferry.nativeapp.stage.formatDuration
import kotlin.math.roundToInt

/** 在线专辑或在线歌手：id 形如 `album:来源:平台 id`，服务端按歌单接口 `/api/lists/{id}` 给曲目。 */
@androidx.compose.runtime.Immutable
data class OnlineShelf(
    val kind: String,
    val source: String,
    val rawId: String,
    val name: String,
    val from: String,
    val coverUrl: String?,
    val artwork: com.trackferry.nativeapp.model.ArtworkPalette,
) {
    val id: String get() = "$kind:$source:$rawId"
}

sealed interface LibraryRoute {
    data object Root : LibraryRoute
    data class AlbumDetail(val albumId: String, val result: Album? = null) : LibraryRoute
    data class ArtistDetail(val artistId: String, val result: Artist? = null) : LibraryRoute
    data class PlaylistDetail(val playlistId: String) : LibraryRoute
    data class NeteasePlaylistDetail(val playlistId: String) : LibraryRoute
    /** 在线专辑、在线歌手（搜索页里点开的），只读，同网页 FixedListPage。 */
    data class OnlineShelfDetail(val shelf: OnlineShelf, val parent: OnlineShelf? = null) : LibraryRoute
    data object Favorites : LibraryRoute
    data object PlaylistsCatalog : LibraryRoute
    data object AlbumsCatalog : LibraryRoute
    data object ArtistsCatalog : LibraryRoute
    data object Missing : LibraryRoute
}

@Composable
fun LibraryScreen(
    library: LibrarySnapshot,
    currentTrackId: String?,
    activeOutput: OutputTarget,
    onOpenOutputSheet: () -> Unit,
    onOpenSearch: (String) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onPlayQueue: (List<Track>, Int) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onToggleDownload: (String) -> Unit,
    pendingRoute: LibraryRoute? = null,
    onConsumePendingRoute: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val actions = LocalTrackFerryActions.current
    var route by remember { mutableStateOf<LibraryRoute>(LibraryRoute.Root) }
    val tracksById = remember(library.tracks) { library.tracks.associateBy { it.id } }
    val application = LocalContext.current.applicationContext as? TrackFerryApp
    val mirrorRepository = application?.networkRepository?.takeIf { library.trackCount != null }

    LaunchedEffect(pendingRoute) {
        if (pendingRoute != null && (application?.currentMe?.value?.isLocalPlayer != true || pendingRoute != LibraryRoute.Missing)) {
            route = pendingRoute
            onConsumePendingRoute()
        }
    }

    val openMenu: (Track) -> Unit = { track ->
        actions?.openTrackMenu(track) ?: onPlayTrack(track)
    }
    val openCreate: () -> Unit = {
        actions?.openCreatePlaylist()
    }

    // 在线专辑、歌手是从搜索页点进来的：返回回到上一层（歌手页或搜索），跟网页的后退一致
    fun leaveOnlineShelf(r: LibraryRoute.OnlineShelfDetail) {
        if (r.parent != null) {
            route = LibraryRoute.OnlineShelfDetail(r.parent)
        } else {
            route = LibraryRoute.Root
            onOpenSearch("")
        }
    }
    BackHandler(enabled = LocalTabActive.current && route != LibraryRoute.Root) {
        val r = route
        if (r is LibraryRoute.OnlineShelfDetail) leaveOnlineShelf(r) else route = LibraryRoute.Root
    }

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = route,
            transitionSpec = {
                if (targetState != LibraryRoute.Root) {
                    (slideInHorizontally(
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
                        initialOffsetX = { (it * 0.26f).toInt() },
                    ) + fadeIn(tween(220, easing = FastOutSlowInEasing))) togetherWith
                        (slideOutHorizontally(
                            animationSpec = tween(220, easing = FastOutSlowInEasing),
                            targetOffsetX = { -(it * 0.10f).toInt() },
                        ) + fadeOut(tween(180)))
                } else {
                    (slideInHorizontally(
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
                        initialOffsetX = { -(it * 0.12f).toInt() },
                    ) + fadeIn(tween(220, easing = FastOutSlowInEasing))) togetherWith
                        (slideOutHorizontally(
                            animationSpec = tween(210, easing = FastOutSlowInEasing),
                            targetOffsetX = { (it * 0.28f).toInt() },
                        ) + fadeOut(tween(170)))
                }
            },
            label = "LibraryRouteTransition",
        ) { r ->
            when (r) {
            LibraryRoute.Root -> LibraryHomeContent(
                library = library,
                mirrorRepository = mirrorRepository,
                currentTrackId = currentTrackId,
                activeOutput = activeOutput,
                onOpenOutputSheet = onOpenOutputSheet,
                onOpenSearch = { onOpenSearch("") },
                onOpenAlbum = { route = LibraryRoute.AlbumDetail(it) },
                onOpenArtist = { route = LibraryRoute.ArtistDetail(it) },
                onOpenPlaylist = { route = LibraryRoute.PlaylistDetail(it) },
                onOpenFavorites = { route = LibraryRoute.Favorites },
                onOpenPlaylistsCatalog = { route = LibraryRoute.PlaylistsCatalog },
                onOpenAlbumsCatalog = { route = LibraryRoute.AlbumsCatalog },
                onOpenArtistsCatalog = { route = LibraryRoute.ArtistsCatalog },
                onOpenMissing = { route = LibraryRoute.Missing },
                onOpenCreatePlaylist = openCreate,
                onPlayQueue = onPlayQueue,
                onToggleFavorite = onToggleFavorite,
                onOpenTrackMenu = openMenu,
            )

            is LibraryRoute.AlbumDetail -> {
                val album = remember(library.albums, library.catalogRevision, r.albumId) {
                    library.albums.firstOrNull { it.id == r.albumId } ?: mirrorRepository?.findAlbum(r.albumId) ?: r.result
                }
                if (album != null) {
                    val tracks = remember(album, tracksById, library.catalogRevision) {
                        val indexed = mirrorRepository?.tracksForAlbum(album.id)?.ifEmpty {
                            mirrorRepository.tracksForAlbum(album.title).orEmpty()
                        }
                        indexed?.takeIf { it.isNotEmpty() }
                            ?: album.trackIds.mapNotNull { id -> tracksById[id] ?: mirrorRepository?.getTrack(id) }
                    }
                    AlbumDetailScreen(
                        album = album,
                        tracks = tracks,
                        currentTrackId = currentTrackId,
                        activeOutput = activeOutput,
                        onOpenOutputSheet = onOpenOutputSheet,
                        onOpenArtist = { artistId -> route = LibraryRoute.ArtistDetail(artistId) },
                        onBack = { route = LibraryRoute.Root },
                        onPlayFromIndex = { list, idx -> onPlayQueue(list, idx) },
                        onToggleFavorite = onToggleFavorite,
                        onOpenTrackMenu = openMenu,
                    )
                } else {
                    route = LibraryRoute.Root
                }
            }

            is LibraryRoute.ArtistDetail -> {
                val artist = remember(library.artists, library.catalogRevision, r.artistId) {
                    library.artists.firstOrNull { it.id == r.artistId } ?: mirrorRepository?.findArtist(r.artistId)
                        ?: r.result?.let { searchResult -> mirrorRepository?.findArtistByName(searchResult.name) ?: searchResult }
                }
                if (artist != null) {
                    val artCtx = LocalContext.current
                    val artApp = artCtx.applicationContext as? TrackFerryApp
                    val tracks = remember(artist, library.tracks, library.catalogRevision) {
                        if (artApp != null && !artApp.serverConfig.value.isSandboxMode) {
                            artApp.networkRepository.tracksForArtist(artist.name, artist.id)
                        } else {
                            NetworkRepository.filterTracksForArtist(library.tracks, artist.name, artist.id)
                        }
                    }
                    val artistAlbums = remember(artist, library.albums, tracks, library.catalogRevision) {
                        if (mirrorRepository != null) tracks.map { it.albumId }.distinct().mapNotNull(mirrorRepository::findAlbum)
                        else NetworkRepository.filterAlbumsForArtist(library.albums, artist.name, artist.id)
                    }
                    ArtistDetailScreen(
                        artist = artist,
                        albums = artistAlbums,
                        tracks = tracks,
                        currentTrackId = currentTrackId,
                        activeOutput = activeOutput,
                        onOpenOutputSheet = onOpenOutputSheet,
                        onOpenAlbum = { albumId -> route = LibraryRoute.AlbumDetail(albumId) },
                        onBack = { route = LibraryRoute.Root },
                        onPlayFromIndex = { list, idx -> onPlayQueue(list, idx) },
                        onToggleFavorite = onToggleFavorite,
                        onOpenTrackMenu = openMenu,
                    )
                } else {
                    route = LibraryRoute.Root
                }
            }

            is LibraryRoute.PlaylistDetail -> {
                val pl = remember(library.playlists, r.playlistId) {
                    library.playlists.firstOrNull { it.id == r.playlistId }
                }
                if (pl != null) {
                    val cachedTracks = application?.networkRepository?.getCachedPlaylistTracks(pl.guid.ifBlank { pl.id }).orEmpty()
                    var localTracks by remember(pl.id, pl.trackIds, tracksById, mirrorRepository) {
                        mutableStateOf<List<Track>?>(when {
                            pl.trackIds.isEmpty() -> emptyList()
                            mirrorRepository == null -> pl.trackIds.mapNotNull(tracksById::get)
                            else -> null
                        })
                    }
                    LaunchedEffect(pl.id, pl.trackIds, cachedTracks.isEmpty(), mirrorRepository, library.catalogRevision) {
                        if (cachedTracks.isEmpty() && mirrorRepository != null && pl.trackIds.isNotEmpty()) {
                            localTracks = mirrorRepository.tracksForPlaylist(pl.trackIds)
                        }
                    }
                    val tracks = cachedTracks.takeIf { it.isNotEmpty() } ?: localTracks
                    PlaylistDetailScreen(
                        playlist = pl,
                        tracks = tracks,
                        currentTrackId = currentTrackId,
                        activeOutput = activeOutput,
                        onOpenOutputSheet = onOpenOutputSheet,
                        onBack = { route = LibraryRoute.Root },
                        onPlayFromIndex = { list, idx -> onPlayQueue(list, idx) },
                        onToggleFavorite = onToggleFavorite,
                        onOpenTrackMenu = openMenu,
                        onRenamePlaylist = { nextName -> actions?.renamePlaylist(pl.id, nextName) },
                        onDeletePlaylist = { actions?.deletePlaylist(pl.id) },
                    )
                } else {
                    route = LibraryRoute.Root
                }
            }

            is LibraryRoute.NeteasePlaylistDetail -> {
                val ne = library.neteasePlaylists.firstOrNull { it.id == r.playlistId }
                if (ne != null) {
                    NeteasePlaylistDetailScreen(
                        playlist = ne,
                        currentTrackId = currentTrackId,
                        activeOutput = activeOutput,
                        onOpenOutputSheet = onOpenOutputSheet,
                        onBack = { route = LibraryRoute.PlaylistsCatalog },
                        onPlayTracks = { list, idx -> onPlayQueue(list, idx) },
                        onSyncNow = { actions?.syncNeteasePlaylist(ne.id) ?: Result.failure(IllegalStateException("未连接服务器")) },
                        onUnfollow = { actions?.unfollowNeteasePlaylist(ne.id) ?: Result.failure(IllegalStateException("未连接服务器")) },
                        onOpenSearch = { onOpenSearch("") },
                    )
                } else {
                    route = LibraryRoute.PlaylistsCatalog
                }
            }

            is LibraryRoute.OnlineShelfDetail -> {
                val sh = r.shelf
                val asList = remember(sh) {
                    com.trackferry.nativeapp.model.NeteasePlaylist(
                        id = sh.id,
                        name = sh.name,
                        trackCount = 0,
                        coverUrl = sh.coverUrl,
                        artwork = sh.artwork,
                    )
                }
                NeteasePlaylistDetailScreen(
                    playlist = asList,
                    currentTrackId = currentTrackId,
                    activeOutput = activeOutput,
                    onOpenOutputSheet = onOpenOutputSheet,
                    onBack = { leaveOnlineShelf(r) },
                    onPlayTracks = { list, idx -> onPlayQueue(list, idx) },
                    onSyncNow = { Result.success(Unit) },
                    onUnfollow = { Result.failure(UnsupportedOperationException()) },
                    onOpenSearch = { onOpenSearch("") },
                    online = sh,
                    onlineBackLabel = r.parent?.name ?: "搜索",
                    onOpenOnlineShelf = { route = LibraryRoute.OnlineShelfDetail(it, parent = sh) },
                )
            }

            LibraryRoute.Favorites -> {
                var favs by remember(mirrorRepository) { mutableStateOf(library.tracks.filter { it.isFavorite }) }
                var favoriteStatus by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(library.tracks, library.catalogRevision, mirrorRepository) {
                    if (mirrorRepository == null) {
                        favs = library.tracks.filter { it.isFavorite }
                        return@LaunchedEffect
                    }
                    favoriteStatus = "正在读取收藏…"
                    mirrorRepository.readFavorites().onSuccess {
                        favs = it.tracks
                        favoriteStatus = null
                    }.onFailure {
                        favs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { mirrorRepository.favoriteTracks().orEmpty() }
                        favoriteStatus = "收藏读取失败，仅显示本地曲库中的收藏"
                    }
                }
                FavoritesDetailScreen(
                    tracks = favs,
                    status = favoriteStatus,
                    fallbackArtwork = library.tracks.firstOrNull()?.artwork
                        ?: ArtworkPalette(Color(0xFF3E2628), Color(0xFF1F1619), Color(0xFFEC6A5C)),
                    currentTrackId = currentTrackId,
                    activeOutput = activeOutput,
                    onOpenOutputSheet = onOpenOutputSheet,
                    onBack = { route = LibraryRoute.Root },
                    onPlayFromIndex = { list, idx -> onPlayQueue(list, idx) },
                    onToggleFavorite = onToggleFavorite,
                    onOpenTrackMenu = openMenu,
                )
            }

            LibraryRoute.PlaylistsCatalog -> {
                val scope = rememberCoroutineScope()
                PlaylistsCatalogScreenV2(
                    library = library,
                    activeOutput = activeOutput,
                    onOpenOutputSheet = onOpenOutputSheet,
                    onBack = { route = LibraryRoute.Root },
                    onOpenPlaylist = { route = LibraryRoute.PlaylistDetail(it) },
                    onPlayPlaylist = { pl ->
                        scope.launch {
                            loadPlayablePlaylist(application, mirrorRepository, tracksById, pl)
                                .takeIf { it.isNotEmpty() }?.let { onPlayQueue(it, 0) }
                        }
                    },
                    onOpenNeteasePlaylist = { route = LibraryRoute.NeteasePlaylistDetail(it) },
                    onPlayNeteasePlaylist = { ne ->
                        val playable = ne.entries.mapNotNull { it.track }
                        if (playable.isNotEmpty()) onPlayQueue(playable, 0)
                    },
                    onFollowNetease = { link, liked ->
                        actions?.followNeteasePlaylist(link, liked) ?: Result.failure(UnsupportedOperationException())
                    },
                    onOpenCreatePlaylist = openCreate,
                )
            }

            LibraryRoute.AlbumsCatalog -> LibraryCatalogScreen(
                isArtists = false,
                albums = library.albums,
                artists = library.artists,
                activeOutput = activeOutput,
                onOpenOutputSheet = onOpenOutputSheet,
                onSwitchKind = { toArtists ->
                    route = if (toArtists) LibraryRoute.ArtistsCatalog else LibraryRoute.AlbumsCatalog
                },
                onBack = { route = LibraryRoute.Root },
                onOpenAlbum = { route = LibraryRoute.AlbumDetail(it) },
                onOpenArtist = { route = LibraryRoute.ArtistDetail(it) },
                repository = mirrorRepository,
                catalogRevision = library.catalogRevision,
                total = library.albumCount,
            )

            LibraryRoute.ArtistsCatalog -> LibraryCatalogScreen(
                isArtists = true,
                albums = library.albums,
                artists = library.artists,
                activeOutput = activeOutput,
                onOpenOutputSheet = onOpenOutputSheet,
                onSwitchKind = { toArtists ->
                    route = if (toArtists) LibraryRoute.ArtistsCatalog else LibraryRoute.AlbumsCatalog
                },
                onBack = { route = LibraryRoute.Root },
                onOpenAlbum = { route = LibraryRoute.AlbumDetail(it) },
                onOpenArtist = { route = LibraryRoute.ArtistDetail(it) },
                repository = mirrorRepository,
                catalogRevision = library.catalogRevision,
                total = library.artistCount,
            )

            LibraryRoute.Missing -> MissingTracksScreen(
                onBack = { route = LibraryRoute.Root },
                onSearchTrack = { q -> onOpenSearch(q) },
            )
            }
        }
    }
}

private suspend fun loadPlayablePlaylist(
    app: TrackFerryApp?,
    mirrorRepository: NetworkRepository?,
    tracksById: Map<String, Track>,
    playlist: Playlist,
): List<Track> {
    val guid = playlist.guid.ifBlank { playlist.id }
    val cached = app?.networkRepository?.getCachedPlaylistTracks(guid).orEmpty().filterNot { it.sourceKey == "missing" }
    if (cached.isNotEmpty()) return cached
    val local = mirrorRepository?.tracksForPlaylist(playlist.trackIds) ?: playlist.trackIds.mapNotNull { id ->
        tracksById[id] ?: app?.repository?.getTrack(id)
    }
    if (local.isNotEmpty() || app == null || !AdminApiHelper.isLive(app)) return local
    val encId = URLEncoder.encode(guid, "UTF-8").replace("+", "%20")
    val root = AdminApiHelper.requestJson(app, "GET", "/api/library/playlists/$encId").getOrNull() ?: return emptyList()
    val tracks = ClientApiService.parsePlaylistEntriesJson(
        body = root.toString(),
        baseUrl = app.activeBaseUrl(),
        qualityKey = app.playbackStore.state.value.qualityTier.key,
    ).map { it.first }
    val playable = tracks.filterNot { it.sourceKey == "missing" }
    if (playable.isNotEmpty()) app.networkRepository.cachePlaylistTracks(guid, tracks, root.optInt("total", tracks.size))
    return playable
}

@Composable
private fun LibraryHomeContent(
    library: LibrarySnapshot,
    mirrorRepository: NetworkRepository?,
    currentTrackId: String?,
    activeOutput: OutputTarget,
    onOpenOutputSheet: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenPlaylistsCatalog: () -> Unit,
    onOpenAlbumsCatalog: () -> Unit,
    onOpenArtistsCatalog: () -> Unit,
    onOpenMissing: () -> Unit,
    onOpenCreatePlaylist: () -> Unit,
    onPlayQueue: (List<Track>, Int) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenTrackMenu: (Track) -> Unit,
) {
    val palette = LocalPalette.current
    val app = LocalContext.current.applicationContext as? TrackFerryApp
    val isLive = AdminApiHelper.rememberIsLive(app)
    val fling = rememberIosFlingBehavior()
    var missingCount by remember { mutableStateOf(0) }
    val listen = LocalListening.current
    LaunchedEffect(app, isLive) {
        if (isLive && app != null) {
            launch { app.networkRepository.refreshPlaylists() }
        }
        if (listen) return@LaunchedEffect
        val (loaded, _) = loadMissingTracks(app)
        missingCount = loaded.size
    }
    val bottomClearance = contentBottomClearance(hasNowBar = currentTrackId != null)
    var favorites by remember(mirrorRepository) { mutableStateOf(library.tracks.filter { it.isFavorite }) }
    var favoriteTotal by remember(mirrorRepository) { mutableStateOf<Int?>(null) }
    val favoriteScope = rememberCoroutineScope()
    LaunchedEffect(mirrorRepository, library.tracks, library.catalogRevision, isLive) {
        if (mirrorRepository == null) {
            favorites = library.tracks.filter { it.isFavorite }
            favoriteTotal = favorites.size
        } else {
            mirrorRepository.readFavorites(12).onSuccess {
                favorites = it.tracks
                favoriteTotal = it.total
            }.onFailure {
                favorites = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { mirrorRepository.favoriteTracks(12).orEmpty() }
                favoriteTotal = null
            }
        }
    }
    fun playFavorites(index: Int) {
        val selected = favorites.getOrNull(index) ?: return
        favoriteScope.launch {
            val all = if (mirrorRepository == null || favoriteTotal == favorites.size) favorites
                else mirrorRepository.readFavorites().getOrNull()?.tracks
                    ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { mirrorRepository.favoriteTracks().orEmpty() }
            val playable = all.filterNot { it.sourceKey == "missing" }
            val start = playable.indexOfFirst { it.id == selected.id }
            if (start >= 0) onPlayQueue(playable, start)
            else app?.playbackStore?.setErrorMessage("这首歌暂时无法播放")
        }
    }
    var drawRequest by remember { mutableStateOf(0) }
    var shelf by remember(mirrorRepository) { mutableStateOf<NetworkRepository.LibraryShelf?>(null) }
    var lastDrawRequest by remember(mirrorRepository) { mutableStateOf(0) }
    LaunchedEffect(mirrorRepository, library.catalogRevision, drawRequest) {
        if (mirrorRepository != null) {
            val previous = shelf.takeIf { drawRequest != lastDrawRequest }
            mirrorRepository.randomLibraryShelf(previous)?.let { shelf = it }
            lastDrawRequest = drawRequest
        }
    }
    val wallAlbums = shelf?.albums ?: remember(library.albums, drawRequest) {
        if (drawRequest == 0 || mirrorRepository != null) library.albums else library.albums.shuffled()
    }
    val pickTracks = shelf?.tracks ?: remember(library.tracks, drawRequest) {
        (if (drawRequest == 0 || mirrorRepository != null) library.tracks else library.tracks.shuffled()).take(12)
    }
    val tracksById = remember(library.tracks) { library.tracks.associateBy(Track::id) }

    val allSongs = remember(mirrorRepository) { AllSongsState() }
    val homeListState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(allSongs, allSongs.request, library.catalogRevision, isLive) {
        allSongs.load(app, mirrorRepository, library, isLive)
    }
    val allSongsScope = rememberCoroutineScope()
    var drawingSongs by remember { mutableStateOf(false) }
    val context = LocalContext.current

    LazyColumn(
        state = homeListState,
        flingBehavior = fling,
        contentPadding = PaddingValues(top = DesignTokens.Layout.controlSecondaryIconDp, bottom = bottomClearance),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        // 顶行：与 PWA 曲库页一致，左对齐「播放到 本机 ▾」液态玻璃胶囊（x=18, y=24, h=44, r=22）
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (!listen) Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Layout.chipHeightDp)
                        .padding(horizontal = DesignTokens.Layout.gutterDp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .height(DesignTokens.Layout.chipHeightDp)
                            .spec(id = "library.outputChip", radius = DesignTokens.Layout.chipRadiusDp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        OutputPillBadge(activeOutput = activeOutput, onClick = onOpenOutputSheet)
                    }
                }
                if (library.tracks.isEmpty() && library.isSyncing) {
                    LoadingState(
                        title = "正在同步曲库…",
                        hint = "第一次打开要把曲库同步到这台手机，歌多的话需要一会儿",
                    )
                } else if (library.tracks.isEmpty()) {
                    if (!listen) Spacer(Modifier.height(DesignTokens.Layout.space2xlDp))
                    val noticeRadius = 6.dp
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(DesignTokens.Layout.nowBarHeightDp)
                            .spec(id = "library.notice", radius = noticeRadius)
                            .clip(RoundedCornerShape(noticeRadius))
                            .background(palette.elevated.copy(alpha = 0.72f))
                            .padding(horizontal = DesignTokens.Layout.gutterDp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = when {
                                library.isSyncing -> "正在从服务端同步曲库…"
                                library.syncError != null -> "曲库没同步下来：${library.syncError}"
                                listen -> "曲库里还没有歌，可以去搜索已接入的音乐。"
                                else -> "曲库里还没有歌，去设置里关联飞牛音乐或曲库服务器。"
                            },
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 曲库标题 + 副标题 + 搜索入口条（对齐 Library.tsx .lib-head 与 spec.json）
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DesignTokens.Layout.gutterDp),
            ) {
                if (!listen || library.tracks.isEmpty()) Spacer(Modifier.height(DesignTokens.Layout.space2xlDp))
                val titleStyle = TextStyle(
                    fontSize = DesignTokens.TypeSize.lyricIdleLineHeight,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight(480),
                )
                val count = library.trackCount ?: library.tracks.size
                if (listen) Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceXlDp),
                ) {
                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f)) {
                        val label = "%,d 首歌".format(java.util.Locale.CHINA, count)
                        val compact = maxWidth < DesignTokens.Layout.gutterDp * label.length
                        val style = if (compact) titleStyle.copy(fontSize = DesignTokens.TypeSize.lyricActive) else titleStyle
                        Text(label, color = palette.inkBright, style = style, maxLines = 1,
                            modifier = Modifier.spec("library.title", font = style))
                    }
                    RandomPlay(app, count > 0)
                } else Box(
                    modifier = Modifier
                        .height(36.dp)
                        .spec(id = "library.title", font = titleStyle),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "$count 首歌",
                        color = palette.inkBright,
                        style = titleStyle,
                    )
                }
                Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                Box(
                    modifier = Modifier.height(DesignTokens.Layout.chipRadiusDp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val subText = if (library.tracks.isNotEmpty()) {
                        buildString {
                            if (library.albums.isNotEmpty()) append("${library.albumCount ?: library.albums.size} 张专辑，")
                            append(if (library.isSyncing && library.artists.isEmpty()) "正在同步，歌手和专辑稍后出现" else "${library.artistCount ?: library.artists.size} 位歌手")
                        }
                    } else {
                        "0 位歌手"
                    }
                    Text(
                        text = subText,
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(DesignTokens.Layout.controlSecondaryIconDp))
                LiquidGlassSurface(
                    shape = RoundedCornerShape(DesignTokens.Layout.searchBoxRadiusDp),
                    elevation = DesignTokens.Layout.dockCapsulePaddingDp * 0,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Layout.searchBoxHeightDp)
                        .spec(id = "library.search", radius = DesignTokens.Layout.searchBoxRadiusDp)
                        .clickable(onClick = onOpenSearch),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = DesignTokens.Layout.gutterDp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TfVectorIcon(icon = TfIcon.Search, tint = palette.ink2, size = DesignTokens.Layout.gutterDp)
                        Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                        Text(
                            text = "歌名、歌手、专辑",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.bodyLarge,
                        )
                    }
                }
            }
        }

        // 倾斜 -2.2° 三行缓慢横向自动漂移专辑封面墙 + 「换一批」（对齐 Library.tsx:519-520；沙盒/正常有收藏曲库直接展示）
        val showWall = wallAlbums.size > 11 || (wallAlbums.isNotEmpty() && favorites.isNotEmpty())
        if (showWall) {
            item(key = "library_cover_wall") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(DesignTokens.Layout.controlSecondaryIconDp))
                    DriftingCoverWall(
                        albums = wallAlbums,
                        onOpenAlbum = onOpenAlbum,
                    )
                    Spacer(Modifier.height(DesignTokens.Layout.gutterDp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = DesignTokens.Layout.gutterDp),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LibraryMissingPill(
                            count = missingCount,
                            onClick = onOpenMissing,
                        )
                        Row(
                            modifier = Modifier
                                .height(DesignTokens.Layout.chipHeightDp)
                                .clip(CircleShape)
                                .background(palette.ink.copy(alpha = 0.10f))
                                .border(DesignTokens.Glass.borderWidth * 0.65f, palette.ink.copy(alpha = 0.16f), CircleShape)
                                .clickable { drawRequest += 1 }
                                .padding(horizontal = DesignTokens.Layout.gutterDp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            TfVectorIcon(icon = TfIcon.Refresh, tint = palette.ink2, size = DesignTokens.Layout.gutterDp - DesignTokens.Layout.dockCapsulePaddingDp / 2)
                            Text(
                                text = "换一批",
                                color = palette.ink,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight(520),
                            )
                        }
                    }
                }
            }
        } else if (missingCount > 0 && pickTracks.isEmpty()) {
            item(key = "library_missing_bar") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = DesignTokens.Layout.gutterDp,
                            end = DesignTokens.Layout.gutterDp,
                            top = DesignTokens.Layout.gutterDp,
                        ),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LibraryMissingPill(
                        count = missingCount,
                        onClick = onOpenMissing,
                    )
                }
            }
        }

        // 「收藏的」货架（4 行一页横滑分页）
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(DesignTokens.Layout.chipHeightDp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .padding(horizontal = DesignTokens.Layout.gutterDp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                            .clickable(onClick = onOpenFavorites)
                            .padding(end = 6.dp),
                    ) {
                        CoverArtwork(
                            artwork = favorites.firstOrNull()?.artwork
                                ?: library.tracks.firstOrNull()?.artwork
                                ?: ArtworkPalette(palette.waterTop, palette.waterBot, palette.teal),
                            size = 36.dp,
                            cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                            coverUrl = favorites.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
                                ?: library.tracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl,
                        )
                        Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                        Text(
                            text = "收藏的",
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.titleHero,
                            fontWeight = FontWeight(520),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = favoriteTotal?.toString() ?: "离线",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.dockLabelLineHeight,
                        )
                    }
                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                    if (favorites.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .height(DesignTokens.Layout.sheetHandleWidthDp - DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                .clip(CircleShape)
                                .background(palette.ink.copy(alpha = if (palette.isDark) 0.15f else 0.10f))
                                .clickable { playFavorites(favorites.indexOfFirst { it.sourceKey != "missing" }) }
                                .padding(horizontal = DesignTokens.Layout.gutterDp - DesignTokens.Layout.dockCapsulePaddingDp / 2),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            TfVectorIcon(
                                icon = TfIcon.Play,
                                tint = palette.ink,
                                size = DesignTokens.Layout.dockBottomMarginDp,
                            )
                            Text(
                                text = "播放收藏",
                                color = palette.ink,
                                fontSize = DesignTokens.TypeSize.caption,
                                fontWeight = FontWeight(520),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    ShelfMoreLink(text = "看全部", onClick = onOpenFavorites)
                }

                if (favorites.isNotEmpty()) {
                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                    val pages = remember(favorites) { favorites.take(12).chunked(4) }
                    val pagerState = rememberPagerState(pageCount = { pages.size })
                    HorizontalPager(
                        state = pagerState,
                        contentPadding = PaddingValues(horizontal = DesignTokens.Layout.gutterDp),
                        pageSpacing = DesignTokens.Layout.dockBottomMarginDp,
                        modifier = Modifier.fillMaxWidth(),
                    ) { pageIndex ->
                        val pageTracks = pages[pageIndex]
                        Column(modifier = Modifier.fillMaxWidth()) {
                            pageTracks.forEachIndexed { localIdx, track ->
                                val globalIdx = pageIndex * 4 + localIdx
                                LibraryPagedTrackRow(
                                    track = track,
                                    isPlayingCurrent = track.id == currentTrackId,
                                    showDivider = localIdx < pageTracks.lastIndex,
                                    onClick = { playFavorites(globalIdx) },
                                    onToggleFavorite = { onToggleFavorite(track.id) },
                                    onOpenMenu = { onOpenTrackMenu(track) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 「歌单」货架（library.shelfTitle y=382.5, library.listTile x=18 y=436 w=136 h=172）
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(68.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                        .padding(horizontal = DesignTokens.Layout.gutterDp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val shelfStyle = TextStyle(
                        fontSize = DesignTokens.TypeSize.titleHero,
                        fontWeight = FontWeight(520),
                    )
                    Text(
                        text = "歌单",
                        color = palette.inkBright,
                        style = shelfStyle,
                        modifier = Modifier.spec(
                            id = "library.shelfTitle",
                            font = shelfStyle,
                        ),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = library.playlists.size.toString(),
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.dockLabelLineHeight,
                    )
                    Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                    Text(
                        text = "新建本地歌单",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                            .clickable(onClick = onOpenCreatePlaylist)
                            .padding(horizontal = 6.dp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                    )
                    Spacer(Modifier.weight(1f))
                    ShelfMoreLink(text = "看全部", onClick = onOpenPlaylistsCatalog)
                }
                Spacer(Modifier.height(DesignTokens.Layout.gutterDp + DesignTokens.Layout.dockBottomMarginDp))
                val homeScope = rememberCoroutineScope()
                LazyRow(
                    contentPadding = PaddingValues(horizontal = DesignTokens.Layout.gutterDp),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    keyedItemsIndexed(library.playlists, key = { _, it -> it.id }) { idx, pl ->
                        PlaylistSquareTile(
                            playlist = pl,
                            markSpec = idx == 0,
                            onOpen = { onOpenPlaylist(pl.id) },
                            onPlay = {
                                homeScope.launch {
                                    loadPlayablePlaylist(app, mirrorRepository, tracksById, pl)
                                        .takeIf { it.isNotEmpty() }?.let { onPlayQueue(it, 0) }
                                }
                            },
                        )
                    }
                }
            }
        }

        // 「随手翻到的」货架（对齐 Library.tsx:523-525，4 行一页横滑分页；无封面墙时把「缺歌 + 换一批」放在标题行右侧）
        if (pickTracks.isNotEmpty()) {
            item(key = "library_picks") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(32.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = DesignTokens.Layout.gutterDp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "随手翻到的",
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.titleHero,
                            fontWeight = FontWeight(520),
                        )
                        if (!showWall) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LibraryMissingPill(
                                    count = missingCount,
                                    onClick = onOpenMissing,
                                )
                                Row(
                                    modifier = Modifier
                                        .height(DesignTokens.Layout.chipHeightDp)
                                        .clip(CircleShape)
                                        .background(palette.ink.copy(alpha = 0.10f))
                                        .border(DesignTokens.Glass.borderWidth * 0.65f, palette.ink.copy(alpha = 0.16f), CircleShape)
                                        .clickable { drawRequest += 1 }
                                        .padding(horizontal = DesignTokens.Layout.gutterDp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                ) {
                                    TfVectorIcon(icon = TfIcon.Refresh, tint = palette.ink2, size = DesignTokens.Layout.gutterDp - DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                    Text(
                                        text = "换一批",
                                        color = palette.ink,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = FontWeight(520),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                    val pickPages = remember(pickTracks) { pickTracks.chunked(4) }
                    val pickPagerState = rememberPagerState(pageCount = { pickPages.size })
                    HorizontalPager(
                        state = pickPagerState,
                        contentPadding = PaddingValues(horizontal = DesignTokens.Layout.gutterDp),
                        pageSpacing = DesignTokens.Layout.dockBottomMarginDp,
                        modifier = Modifier.fillMaxWidth(),
                    ) { pageIndex ->
                        val pageTracks = pickPages[pageIndex]
                        Column(modifier = Modifier.fillMaxWidth()) {
                            pageTracks.forEachIndexed { localIdx, track ->
                                val globalIdx = pageIndex * 4 + localIdx
                                LibraryPagedTrackRow(
                                    track = track,
                                    isPlayingCurrent = track.id == currentTrackId,
                                    showDivider = localIdx < pageTracks.lastIndex,
                                    onClick = { onPlayQueue(pickTracks, globalIdx) },
                                    onToggleFavorite = { onToggleFavorite(track.id) },
                                    onOpenMenu = { onOpenTrackMenu(track) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 「新到的专辑」货架（对齐 Library.tsx:529）
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(32.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = DesignTokens.Layout.gutterDp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "新到的专辑",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.titleHero,
                        fontWeight = FontWeight(520),
                    )
                    ShelfMoreLink(text = "看全部", onClick = onOpenAlbumsCatalog)
                }
                Spacer(Modifier.height(12.dp))
                LazyRow(
                    contentPadding = PaddingValues(horizontal = DesignTokens.Layout.gutterDp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    keyedItems(library.albums, key = { it.id }) { album ->
                        AlbumSquareTile(
                            album = album,
                            size = 136.dp,
                            onClick = { onOpenAlbum(album.id) },
                        )
                    }
                }
            }
        }

        // 「歌手」货架（圆形 3 列网格）
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DesignTokens.Layout.gutterDp),
            ) {
                Spacer(Modifier.height(32.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "歌手",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.titleHero,
                        fontWeight = FontWeight(520),
                    )
                    ShelfMoreLink(text = "看全部", onClick = onOpenArtistsCatalog)
                }
                Spacer(Modifier.height(12.dp))
                val artistCols = adaptiveGridColumns(phone = 3, tablet = 5, largeTablet = 6)
                val artistRows = remember(library.artists, artistCols) {
                    library.artists.take(if (artistCols <= 3) 9 else artistCols * 2).chunked(artistCols)
                }
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space3xlDp)) {
                    artistRows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceXlDp),
                        ) {
                            rowItems.forEach { artist ->
                                ArtistCircleTile(
                                    artist = artist,
                                    onClick = { onOpenArtist(artist.id) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(artistCols - rowItems.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        allSongsSection(
            state = allSongs,
            drawingSongs = drawingSongs,
            onRandom = {
                if (!drawingSongs) allSongsScope.launch {
                    drawingSongs = true
                    try {
                        val songs = if (isLive && app != null) {
                            app.apiService.getHereRandomList(
                                app.activeBaseUrl(), app.serverConfig.value.deviceToken,
                                app.playbackStore.state.value.qualityTier.key, libraryRandom = true,
                            ).getOrNull()?.second.orEmpty()
                        } else library.tracks.shuffled().take(ListRules.FOLLOW)
                        if (songs.isNotEmpty()) onPlayQueue(songs, 0)
                        else android.widget.Toast.makeText(context, "暂时没有可随机播放的歌曲", android.widget.Toast.LENGTH_SHORT).show()
                    } finally { drawingSongs = false }
                }
            },
            currentTrackId = currentTrackId,
            onPlayQueue = onPlayQueue,
            onToggleFavorite = onToggleFavorite,
            onOpenTrackMenu = onOpenTrackMenu,
            onTurnPage = { page ->
                // 全部歌曲是最后一块：翻页时把标题行滚回顶部，再换这一页
                val head = homeListState.layoutInfo.totalItemsCount - allSongs.items.size - 2
                allSongsScope.launch { if (head >= 0) homeListState.scrollToItem(head) }
                allSongs.go(page)
            },
        )
    }
}

/**
 * 曲库最下方「全部歌曲」：与网页同一份服务端分页，手机一页 20 首，翻页只换这一页。
 * 几万首的曲库也只有一页在内存里；连不上服务器时退回本地已同步的曲库。
 */
internal class AllSongsState {
    var sort by mutableStateOf("added")
    var page by mutableStateOf(1)
    var pages by mutableStateOf(1)
    var total by mutableStateOf(0)
    var items by mutableStateOf<List<Track>>(emptyList())
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var request by mutableStateOf(0)
    private var wanted = 1
    private val mirrorCursors = HashMap<Int, org.json.JSONObject?>()

    fun go(target: Int) {
        wanted = target.coerceIn(1, pages.coerceAtLeast(1))
        request += 1
    }

    fun sortBy(next: String) {
        if (next == sort) return
        sort = next
        wanted = 1
        request += 1
    }

    suspend fun load(app: TrackFerryApp?, mirror: NetworkRepository?, library: LibrarySnapshot, live: Boolean) {
        loading = true
        val target = wanted
        val sortKey = sort
        if (live && app != null) {
            val result = AdminApiHelper.requestJson(app, "GET", "/api/library/tracks?page=$target&size=$PAGE_SIZE&sort=$sortKey")
            val root = result.getOrNull()
            if (root != null && root.has("items")) {
                val baseUrl = app.activeBaseUrl()
                val quality = app.playbackStore.state.value.qualityTier.key
                show(
                    ClientApiService.parseSearchJson(root.toString(), baseUrl = baseUrl, qualityKey = quality),
                    root.optInt("page", target), root.optInt("pages", 1), root.optInt("total", 0),
                )
                return
            }
        }
        if (mirror != null && library.trackCount != null) {
            // 本地镜像只有按收录时间的游标：记下每页起点，跳页从最近一个已知页往后走
            val size = PAGE_SIZE
            val total = library.trackCount ?: 0
            val pageCount = ((total + size - 1) / size).coerceAtLeast(1)
            val goal = target.coerceIn(1, pageCount)
            if (cursorRevision != library.catalogRevision) {
                mirrorCursors.clear()
                cursorRevision = library.catalogRevision
            }
            val walked = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { walkMirror(mirror, goal, size) }
            val rows = walked?.second
            val at = walked?.first ?: 1
            if (rows != null) {
                show(rows, at, pageCount, total)
                return
            }
        }
        if (library.tracks.isNotEmpty()) {
            val all = if (sortKey == "name") {
                val collator = java.text.Collator.getInstance(java.util.Locale.CHINA)
                library.tracks.sortedWith { a, b -> collator.compare(a.title, b.title) }
            } else {
                library.tracks
            }
            val chunks = all.chunked(PAGE_SIZE)
            val goal = target.coerceIn(1, chunks.size)
            show(chunks[goal - 1], goal, chunks.size, all.size)
            return
        }
        loading = false
        error = if (live) "没取到歌曲列表，稍后再试。" else null
    }

    private var cursorRevision: Any? = null

    private companion object {
        /** 手机一屏放不下 50 首，一页 20 首，翻页按钮离得近。 */
        const val PAGE_SIZE = ListRules.LIBRARY_PAGE
    }

    /** 从最近一个已知页往后走到 goal；返回实际到达的页和这一页的歌。 */
    private fun walkMirror(mirror: NetworkRepository, goal: Int, size: Int): Pair<Int, List<Track>>? {
        var at = mirrorCursors.keys.filter { it <= goal }.maxOrNull() ?: 1
        var after = if (at == 1) null else mirrorCursors[at]
        while (true) {
            val got = mirror.trackPage(after, size) ?: return null
            if (at == goal || got.next == null) return at to got.rows
            after = got.next
            at += 1
            mirrorCursors[at] = after
        }
    }

    private fun show(rows: List<Track>, at: Int, pageCount: Int, count: Int) {
        items = rows
        page = at
        wanted = at
        pages = pageCount.coerceAtLeast(1)
        total = count
        error = null
        loading = false
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.allSongsSection(
    state: AllSongsState,
    drawingSongs: Boolean,
    onRandom: () -> Unit,
    currentTrackId: String?,
    onPlayQueue: (List<Track>, Int) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenTrackMenu: (Track) -> Unit,
    onTurnPage: (Int) -> Unit,
) {
    if (state.total == 0 && state.items.isEmpty() && state.error == null) return
    item(key = "all_songs_head") {
        val palette = LocalPalette.current
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = DesignTokens.Layout.gutterDp)) {
            Spacer(Modifier.height(DesignTokens.Layout.space3xlDp * 2))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "全部歌曲",
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.titleHero,
                    fontWeight = FontWeight(520),
                )
                Spacer(Modifier.width(DesignTokens.Layout.spaceSmDp))
                Text(
                    text = "%,d".format(state.total),
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.dockLabelLineHeight,
                )
                Spacer(Modifier.weight(1f))
                if (state.items.isNotEmpty()) {
                    Text(
                        text = if (drawingSongs) "取歌中" else "随机播放",
                        color = palette.stone,
                        fontSize = DesignTokens.TypeSize.caption,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.spaceMdDp))
                            .clickable(enabled = !drawingSongs, onClick = onRandom)
                            .padding(horizontal = DesignTokens.Layout.spaceMdDp, vertical = DesignTokens.Layout.spaceSmDp),
                    )
                    Text(
                        text = "播放本页",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.spaceMdDp))
                            .clickable { onPlayQueue(state.items, 0) }
                            .padding(horizontal = DesignTokens.Layout.spaceMdDp, vertical = DesignTokens.Layout.spaceSmDp),
                    )
                }
            }
            Spacer(Modifier.height(DesignTokens.Layout.spaceLgDp))
            // 排序：分段选择，选中项墨色实底
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(DesignTokens.Layout.spaceLgDp))
                    .background(palette.ink.copy(alpha = if (palette.isDark) 0.10f else 0.055f))
                    .padding(DesignTokens.Layout.spaceXsDp),
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xsDp),
            ) {
                listOf("added" to "最近收录", "name" to "歌名").forEach { (key, label) ->
                    val on = state.sort == key
                    Text(
                        text = label,
                        color = if (on) palette.bg else palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.spaceSmDp))
                            .background(if (on) palette.ink else Color.Transparent)
                            .clickable { state.sortBy(key) }
                            .padding(horizontal = DesignTokens.Layout.space2xlDp, vertical = DesignTokens.Layout.spaceSmDp),
                    )
                }
            }
            Spacer(Modifier.height(DesignTokens.Layout.spaceSmDp))
            state.error?.let {
                Text(text = it, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption, modifier = Modifier.padding(vertical = DesignTokens.Layout.spaceLgDp))
            }
            if (state.items.isEmpty() && state.error == null) {
                Text(text = "正在加载歌曲…", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption, modifier = Modifier.padding(vertical = DesignTokens.Layout.spaceLgDp))
            }
        }
    }
    val rows = state.items
    keyedItemsIndexed(rows, key = { _, it -> "all_songs_" + it.id }) { idx, track ->
        Box(
            modifier = Modifier
                .padding(horizontal = DesignTokens.Layout.gutterDp)
                .graphicsLayer { alpha = if (state.loading) 0.55f else 1f },
        ) {
            LibraryPagedTrackRow(
                track = track,
                isPlayingCurrent = track.id == currentTrackId,
                showDivider = idx < rows.lastIndex,
                onClick = { onPlayQueue(rows, idx) },
                onToggleFavorite = { onToggleFavorite(track.id) },
                onOpenMenu = { onOpenTrackMenu(track) },
            )
        }
    }
    item(key = "all_songs_pager") {
        if (state.pages > 1) AllSongsPager(state, onTurnPage)
    }
}

@Composable
private fun AllSongsPager(state: AllSongsState, onTurnPage: (Int) -> Unit) {
    val palette = LocalPalette.current
    var draft by remember(state.page) { mutableStateOf(state.page.toString()) }
    val well = palette.ink.copy(alpha = if (palette.isDark) 0.10f else 0.055f)
    @Composable
    fun PagerButton(label: String, enabled: Boolean, target: Int) {
        Text(
            text = label,
            color = if (enabled) palette.ink else palette.ink3.copy(alpha = 0.5f),
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight(520),
            modifier = Modifier
                .clip(RoundedCornerShape(DesignTokens.Layout.spaceLgDp))
                .background(well)
                .clickable(enabled = enabled) { onTurnPage(target) }
                .padding(horizontal = DesignTokens.Layout.space2xlDp, vertical = DesignTokens.Layout.spaceMdDp),
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.space3xlDp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp, Alignment.CenterHorizontally),
    ) {
        PagerButton("上一页", state.page > 1, state.page - 1)
        // 页码框：输入页码后按键盘上的「前往」跳页
        BasicTextField(
            value = draft,
            onValueChange = { v -> draft = v.filter(Char::isDigit).take(6) },
            singleLine = true,
            textStyle = TextStyle(color = palette.ink, fontSize = DesignTokens.TypeSize.caption, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(palette.ink),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                imeAction = androidx.compose.ui.text.input.ImeAction.Go,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = {
                val target = draft.toIntOrNull()
                if (target != null && target in 1..state.pages && target != state.page) onTurnPage(target)
                else draft = state.page.toString()
            }),
            modifier = Modifier
                .width(DesignTokens.Layout.nowBarHeightDp)
                .clip(RoundedCornerShape(DesignTokens.Layout.spaceMdDp))
                .background(well)
                .padding(vertical = DesignTokens.Layout.spaceMdDp),
        )
        Text(text = "/ ${state.pages}", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
        PagerButton("下一页", state.page < state.pages, state.page + 1)
    }
}

/**
 * 倾斜 -2.2° 三行缓慢横向自动漂移专辑封面墙（对齐 Library.tsx 的 Wall）。
 */
@Composable
private fun DriftingCoverWall(
    albums: List<Album>,
    onOpenAlbum: (String) -> Unit,
) {
    val palette = LocalPalette.current
    val density = LocalDensity.current
    val tileSizeDp = 96.dp
    val spacingDp = 10.dp
    val stepPx = with(density) { (tileSizeDp + spacingDp).toPx() }

    // 固定均匀抽样 8 张封面（3 行 × 双份 16 张 = 48 张封顶），既保证任意屏宽严丝合缝，又杜绝大曲库塞进上千非 Lazy 节点引发掉帧与 OOM
    val baseList = remember(albums) {
        if (albums.isEmpty()) emptyList()
        else List(8) { idx -> albums[(idx * albums.size / 8).coerceIn(0, albums.lastIndex)] }
    }
    val tabActive = LocalTabActive.current
    val progressState = if (tabActive) {
        val infinite = rememberInfiniteTransition(label = "CoverWallDrift")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 42000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "CoverWallOffset",
        )
    } else {
        null
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(318.dp)
            .clipToBounds(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(spacingDp),
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center)
                .graphicsLayer {
                    rotationZ = -2.2f
                    scaleX = 1.08f
                    scaleY = 1.08f
                },
        ) {
            repeat(3) { rowIndex ->
                val rowAlbums = remember(baseList, rowIndex) {
                    val shifted = baseList.indices.map { i -> baseList[(i + rowIndex * 2) % baseList.size] }
                    shifted + shifted
                }
                val cyclePx = stepPx * baseList.size
                val reverse = rowIndex % 2 == 1
                Row(
                    horizontalArrangement = Arrangement.spacedBy(spacingDp),
                    modifier = Modifier
                        .wrapContentWidth(align = Alignment.Start, unbounded = true)
                        .graphicsLayer {
                            val p = progressState?.value ?: 0f
                            translationX = if (reverse) -(1f - p) * cyclePx else -p * cyclePx
                        },
                ) {
                    rowAlbums.forEach { album ->
                        Box(
                            modifier = Modifier
                                .requiredSize(tileSizeDp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onOpenAlbum(album.id) },
                        ) {
                            CoverArtwork(
                                artwork = album.artwork,
                                size = tileSizeDp,
                                cornerRadius = 10.dp,
                                coverUrl = album.coverUrl,
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomCenter)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)),
                                        ),
                                    )
                                    .padding(horizontal = 5.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    text = album.title,
                                    color = Color.White.copy(alpha = 0.92f),
                                    fontSize = 9.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        // 左右柔边渐隐
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(18.dp)
                .align(Alignment.CenterStart)
                .background(Brush.horizontalGradient(listOf(palette.bg.copy(alpha = 0.72f), Color.Transparent))),
        )
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(18.dp)
                .align(Alignment.CenterEnd)
                .background(Brush.horizontalGradient(listOf(Color.Transparent, palette.bg.copy(alpha = 0.72f)))),
        )
    }
}

@Composable
private fun LibraryPagedTrackRow(
    track: Track,
    isPlayingCurrent: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    val palette = LocalPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 62.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(vertical = 7.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(DesignTokens.Layout.trackCoverSizeDp)) {
                CoverArtwork(
                    artwork = track.artwork,
                    size = DesignTokens.Layout.trackCoverSizeDp,
                    cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                    coverUrl = track.coverUrl,
                )
                if (isPlayingCurrent) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                            .background(Color.Black.copy(alpha = 0.48f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        PlayingEqBars(
                            color = Color.White,
                            barWidth = DesignTokens.Layout.dockCapsulePaddingDp * 0.6f,
                            maxHeight = DesignTokens.Layout.dockBottomMarginDp,
                        )
                    }
                }
                // 1:1 对齐 PWA app.css:687 `.play-btn { background: var(--ink); color: var(--ink-inv); }`
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(
                            x = DesignTokens.Layout.dockCapsulePaddingDp,
                            y = DesignTokens.Layout.dockCapsulePaddingDp,
                        )
                        .size(DesignTokens.Layout.dockLensRadiusDp - DesignTokens.Layout.sheetHandleHeightDp)
                        .clip(CircleShape)
                        .background(palette.ink)
                        .clickable(onClick = onClick),
                    contentAlignment = Alignment.Center,
                ) {
                    TfVectorIcon(
                        icon = TfIcon.Play,
                        tint = palette.inkInv,
                        size = DesignTokens.Layout.playerCoverRadiusDp,
                        modifier = Modifier.offset(x = DesignTokens.Glass.borderWidth),
                    )
                }
            }
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = if (isPlayingCurrent) palette.stone else palette.inkBright,
                    fontSize = DesignTokens.TypeSize.body,
                    fontWeight = if (isPlayingCurrent) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · "),
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onToggleFavorite),
                contentAlignment = Alignment.Center,
            ) {
                TfVectorIcon(
                    icon = if (track.isFavorite) TfIcon.HeartFilled else TfIcon.HeartOutline,
                    tint = if (track.isFavorite) palette.heart else palette.ink3,
                    size = 16.dp,
                )
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onOpenMenu),
                contentAlignment = Alignment.Center,
            ) {
                TfVectorIcon(icon = TfIcon.MoreDots, tint = palette.ink3, size = 18.dp)
            }
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 59.dp)
                    .height(0.5.dp)
                    .background(palette.lineSoft),
            )
        }
    }
}

@Composable
internal fun PlaylistSquareTile(
    playlist: Playlist,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    markSpec: Boolean = false,
) {
    val palette = LocalPalette.current
    val coverRadius = 14.dp
    Column(
        modifier = modifier
            .width(136.dp)
            .height(172.dp)
            .then(if (markSpec) Modifier.spec(id = "library.listTile") else Modifier)
            .clickable(onClick = onOpen),
    ) {
        Box(
            modifier = Modifier
                .size(136.dp)
                .then(if (markSpec) Modifier.spec(id = "library.listCover", radius = coverRadius) else Modifier),
        ) {
            CoverArtwork(artwork = playlist.artwork, size = 136.dp, cornerRadius = coverRadius, coverUrl = playlist.coverUrl)
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .border(0.7.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) {
                TfVectorIcon(icon = TfIcon.Play, tint = Color.White, size = 14.dp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = playlist.name,
            color = palette.inkBright,
            fontSize = DesignTokens.TypeSize.body,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AlbumSquareTile(
    album: Album,
    size: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    Column(
        modifier = modifier
            .width(size)
            .clickable(onClick = onClick),
    ) {
        CoverArtwork(artwork = album.artwork, size = size, cornerRadius = 14.dp, coverUrl = album.coverUrl)
        Spacer(Modifier.height(7.dp))
        Text(
            text = album.title,
            color = palette.inkBright,
            fontSize = DesignTokens.TypeSize.body,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = album.artist,
            color = palette.ink2,
            fontSize = DesignTokens.TypeSize.micro,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ArtistCircleTile(
    artist: Artist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        CoverArtwork(artwork = artist.artwork, size = 78.dp, cornerRadius = 39.dp, coverUrl = artist.coverUrl)
        Spacer(Modifier.height(7.dp))
        Text(
            text = artist.name,
            color = palette.inkBright,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "${artist.trackCount} 首",
            color = palette.ink3,
            fontSize = 11.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun ShelfMoreLink(text: String, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = text, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
        Spacer(Modifier.width(2.dp))
        TfVectorIcon(icon = TfIcon.ChevronRight, tint = palette.ink3, size = 13.dp)
    }
}

@Composable
internal fun CatalogFilterBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
) {
    val palette = LocalPalette.current
    LiquidGlassSurface(
        shape = RoundedCornerShape(20.dp),
        elevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TfVectorIcon(icon = TfIcon.Search, tint = palette.ink3, size = 16.dp)
            Spacer(Modifier.width(8.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(placeholder, color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption),
                    cursorBrush = SolidColor(palette.stone),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .clickable { onQueryChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    TfVectorIcon(icon = TfIcon.Close, tint = palette.ink2, size = 13.dp)
                }
            }
        }
    }
}

/**
 * 统一液态玻璃返回胶囊：`‹ 更多` / `‹ 曲库`，内容严格垂直居中。
 */
@Composable
fun GlassBackPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    LiquidGlassSurface(
        shape = RoundedCornerShape(20.dp),
        elevation = 4.dp,
        modifier = modifier
            .height(38.dp)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(start = 10.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TfVectorIcon(icon = TfIcon.Back, tint = palette.ink, size = 16.dp)
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                color = palette.ink,
                fontSize = DesignTokens.TypeSize.caption,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/**
 * 顶行输出胶囊：`播放到 本机 ▾`，内容严格垂直居中。
 */
@Composable
fun OutputPillBadge(
    activeOutput: OutputTarget,
    onClick: () -> Unit,
) {
    if (LocalListening.current) {
        val app = LocalContext.current.applicationContext as? TrackFerryApp
        if (app?.playbackStore?.state?.collectAsState()?.value?.currentTrack != null)
            ListenPill("播放列表", "M4 6h10M4 11h8M4 16h5M19 4v12a3 3 0 1 1-3-3h3M19 4l3 1", "listen.detail.queue", onClick)
        return
    }
    val palette = LocalPalette.current
    LiquidGlassSurface(
        shape = RoundedCornerShape(22.dp),
        elevation = 4.dp,
        modifier = Modifier
            .height(38.dp)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutputDeviceGlyph(
                kind = activeOutput.kind,
                tint = palette.ink2,
                iconSize = DesignTokens.Layout.gutterDp - DesignTokens.Layout.dockCapsulePaddingDp,
            )
            Spacer(Modifier.width(6.dp))
            Text(text = "播放到 ", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
            Text(
                text = activeOutput.name,
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.caption,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.width(3.dp))
            TfVectorIcon(icon = TfIcon.ChevronDown, tint = palette.ink3, size = 13.dp)
        }
    }
}

/**
 * 正在播三柱跳动 EQ 动画组件（供曲库、榜单、搜索共用）。
 */
@Composable
fun PlayingEqBars(
    color: Color,
    barWidth: Dp = 2.5.dp,
    maxHeight: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "PlayingEq")
    // 只拿 State，不在组合阶段读值：柱高在绘制阶段取，跳动时零重组零重排
    val h1 = infinite.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(420), RepeatMode.Reverse),
        label = "EqBar1",
    )
    val h2 = infinite.animateFloat(
        initialValue = 0.9f,
        targetValue = 0.28f,
        animationSpec = infiniteRepeatable(tween(340), RepeatMode.Reverse),
        label = "EqBar2",
    )
    val h3 = infinite.animateFloat(
        initialValue = 0.4f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(500), RepeatMode.Reverse),
        label = "EqBar3",
    )
    Row(
        modifier = modifier.height(maxHeight),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        listOf(h1, h2, h3).forEach { frac ->
            Box(
                modifier = Modifier
                    .width(barWidth)
                    .fillMaxHeight()
                    .drawBehind {
                        val h = size.height * frac.value
                        val r = 1.dp.toPx()
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(0f, size.height - h),
                            size = Size(size.width, h),
                            cornerRadius = CornerRadius(r, r),
                        )
                    },
            )
        }
    }
}

/**
 * 正版彩色平台与 Subsonic 服务器图标（委托给全局统一 `SourceBadgeIcon`）。
 */
@Composable
fun PlatformDrawableIcon(
    platformKeyOrName: String,
    size: Dp = 16.dp,
    modifier: Modifier = Modifier,
    origin: String? = null,
    brand: String? = null,
) {
    SourceBadgeIcon(
        source = platformKeyOrName,
        origin = origin,
        brand = brand,
        size = size,
        modifier = modifier,
    )
}

@Composable
fun TrackListRow(
    track: Track,
    isPlayingCurrent: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(DesignTokens.Layout.trackCoverSizeDp)) {
            CoverArtwork(
                artwork = track.artwork,
                size = DesignTokens.Layout.trackCoverSizeDp,
                cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                coverUrl = track.coverUrl,
            )
            if (isPlayingCurrent) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                        .background(Color.Black.copy(alpha = 0.48f)),
                    contentAlignment = Alignment.Center,
                ) {
                    PlayingEqBars(color = Color.White, barWidth = 2.5.dp, maxHeight = 14.dp)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = if (isPlayingCurrent) palette.stone else palette.inkBright,
                fontSize = DesignTokens.TypeSize.body,
                fontWeight = if (isPlayingCurrent) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (track.durationMs > 0L) "${track.artist} · ${formatDuration(track.durationMs)}" else track.artist,
                color = palette.ink2,
                fontSize = DesignTokens.TypeSize.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailing != null) {
            trailing()
        } else {
            TfVectorIcon(icon = TfIcon.MoreDots, tint = palette.ink3, size = 18.dp)
        }
    }
}
