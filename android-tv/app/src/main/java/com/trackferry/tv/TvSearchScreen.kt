package com.trackferry.tv

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.SolidColor
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class TvSearchSource(val label: String) { Library("曲库"), Online("在线音源") }
internal data class TvSearchRequest(val text: String, val source: TvSearchSource)

internal class TvSearchState {
    var query by mutableStateOf("")
    var source by mutableStateOf(TvSearchSource.Library)
    var request by mutableStateOf<TvSearchRequest?>(null)
    var loaded: TvSearchRequest? = null
    var results by mutableStateOf(SearchResults(emptyList()))
    var recent by mutableStateOf(emptyList<TvSearchRequest>())
    var focused by mutableStateOf(0)
    /** 在线搜到的歌手、专辑：和网页一样直接问平台要，一页 20 个往后翻，不再从搜到的歌里凑。 */
    val artistsOnline = OnlineShelves("artist")
    val albumsOnline = OnlineShelves("album")

    /** 从别处（榜单上放不了的歌）带着歌名过来，直接到在线音源里找。 */
    fun lookOnline(text: String) {
        val term = text.trim().take(100)
        if (term.isEmpty()) return
        query = term; source = TvSearchSource.Online; focused = 0; loaded = null
        request = TvSearchRequest(term, TvSearchSource.Online)
    }
}

/** 在线搜到的歌手或专辑，一页页往后加；同一张（同名同主唱）只留先到的那份，和网页一样。 */
internal class OnlineShelves(val kind: String) {
    var items by mutableStateOf(emptyList<OnlineShelf>())
    var total by mutableStateOf(0)
    var more by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var page = 0

    fun reset() { items = emptyList(); total = 0; more = false; busy = false; page = 0 }

    fun add(p: OnlinePage) {
        fun key(x: OnlineShelf) = "${x.name}\u0000${singers(x.artist).firstOrNull().orEmpty()}".lowercase().filterNot(Char::isWhitespace)
        val seen = items.flatMap { listOf(it.list, key(it)) }.toHashSet()
        items = items + p.items.filter { it.list !in seen && key(it) !in seen }
        if (p.page <= 1) total = p.total
        page = p.page
        more = p.more
    }
}

@Composable
internal fun TvSearchScreen(nas: NasConnection, state: TvSearchState, gutter: Dp, short: Boolean,
                            revoked: () -> Unit, open: (Collection) -> Unit, playOne: (NasTrack) -> Unit,
                            playInOrder: (List<NasTrack>, Int) -> Unit, changed: () -> Unit = {}) {
    var retry by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(state.request != null && state.loaded != state.request) }
    var error by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val resultFocus = remember { FocusRequester() }
    val inputFocus = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val request = state.request
    val result = state.results.takeIf { state.loaded == request && request != null }
    val results = result?.tracks.orEmpty()
    fun submit(text: String = state.query, source: TvSearchSource = state.source) {
        val term = text.trim()
        if (term.isEmpty()) return
        keyboard?.hide()
        state.query = term
        state.source = source
        state.focused = 0
        state.loaded = null
        state.request = TvSearchRequest(term, source)
        retry++
    }
    fun clear() {
        state.query = ""
        state.request = null
        state.loaded = null
        state.focused = 0
        error = ""
        busy = false
        runCatching { inputFocus.requestFocus() }
    }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        if (request == null) runCatching { inputFocus.requestFocus() }
    }
    LaunchedEffect(nas, request, retry) {
        if (request == null || request == state.loaded) return@LaunchedEffect
        busy = true
        error = ""
        try {
            val online = request.source == TvSearchSource.Online
            state.artistsOnline.reset()
            state.albumsOnline.reset()
            val (matches, artists, albums) = withContext(Dispatchers.IO) {
                coroutineScope {
                    // 歌、歌手、专辑一起问；歌手、专辑没回应只是少了那一排，不算搜失败
                    fun shelf(kind: String) = async { if (online) try { nas.onlineShelves(kind, request.text) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } else null }
                    val artists = shelf("artist")
                    val albums = shelf("album")
                    val songs = nas.search(request.text, online)
                    Triple(songs, artists.await(), albums.await())
                }
            }
            // 回到主线程再改界面状态
            artists?.let(state.artistsOnline::add)
            albums?.let(state.albumsOnline::add)
            state.results = matches
            state.loaded = request
            state.recent = (listOf(request) + state.recent.filterNot { it == request }).take(6)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is TvHttpError && e.status == 401) revoked()
            else error = e.tvMessage(if (request.source == TvSearchSource.Online) "暂时无法搜索在线音源" else "暂时无法搜索曲库")
        } finally { busy = false }
    }
    val collections = remember(request, results) {
        if (request?.source != TvSearchSource.Library) emptyList() else searchCollections(request.text, results)
    }
    val artists = collections.filter { it.source == "artist" }
    val albums = collections.filter { it.source == "album" }
    // 在线那边也先列歌手和专辑，点开和曲库的一样是一张歌单
    val singersOnline = state.artistsOnline.items.takeIf { request?.source == TvSearchSource.Online }.orEmpty()
    val albumsOnline = state.albumsOnline.items.takeIf { request?.source == TvSearchSource.Online }.orEmpty()
    fun more(shelves: OnlineShelves) {
        val r = request ?: return
        if (shelves.busy || !shelves.more) return
        shelves.busy = true
        scope.launch {
            try { shelves.add(withContext(Dispatchers.IO) { nas.onlineShelves(shelves.kind, r.text, shelves.page + 1) }) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (e is TvHttpError && e.status == 401) revoked() else shelves.more = false }
            finally { shelves.busy = false }
        }
    }
    // Songs come after the full-width rows (a heading and a row for each kind, and the songs heading).
    val lead = (if (artists.isNotEmpty() || singersOnline.isNotEmpty()) 2 else 0) + (if (albums.isNotEmpty() || albumsOnline.isNotEmpty()) 2 else 0) + 1
    val landing = remember(request, retry, results) { state.focused.coerceIn(0, (results.size - 1).coerceAtLeast(0)) }
    LaunchedEffect(request, retry, results) {
        if (results.getOrNull(landing) == null) return@LaunchedEffect
        grid.scrollToItem(if (landing == 0) 0 else lead + landing)
        withFrameNanos {}
        runCatching { resultFocus.requestFocus() }
    }
    val gap = if (short) 8.dp else 12.dp
    Column(Modifier.fillMaxSize().padding(horizontal = gutter), verticalArrangement = Arrangement.spacedBy(gap)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            StagePanel(Modifier.weight(1f), padding = 5.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        TvInput(state.query, { state.query = it.take(100) }, "歌名、歌手、专辑", Modifier.focusRequester(inputFocus), glyph = TvGlyph.Search, inset = false) { submit() }
                    }
                    if (state.query.isNotEmpty()) GlyphButton("清空搜索", TvGlyph.Close) { clear() }
                }
            }
            StagePanel(padding = 3.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TvSearchSource.entries.forEach { source ->
                        StageNav(source.label, if (source == TvSearchSource.Library) TvGlyph.Queue else TvGlyph.Discover, selected = source == state.source) {
                            if (state.source != source) {
                                state.source = source
                                if (state.query.isNotBlank() && request != null) submit(source = source)
                            } else if (state.query.isNotBlank() && !busy) submit()
                        }
                    }
                }
            }
        }
        // 在线歌行尾的下载键：能下时才出现，按下后键上写这首到了哪一步
        var acquire by remember { mutableStateOf<TvAcquire?>(null) }
        var acquirePoll by remember { mutableStateOf(0) }
        val missed = remember { mutableStateMapOf<String, Boolean>() } // 没加进队列的，键上写「重试」
        val hasOnline = results.any { it.id <= 0 }
        LaunchedEffect(nas, hasOnline, acquirePoll) {
            if (!hasOnline) return@LaunchedEffect
            while (true) {
                try { acquire = withContext(Dispatchers.IO) { nas.acquire() } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { }
                if (acquire?.tasks?.any { it.active } != true) return@LaunchedEffect
                delay(3_000)
            }
        }
        fun taskOf(t: NasTrack): TvAcquireTask? = acquire?.tasks?.let { tasks ->
            tasks.firstOrNull { t.online.isNotBlank() && it.key == t.online }
                ?: tasks.firstOrNull { it.title.equals(t.title, true) && it.artist.equals(t.artist, true) }
        }
        fun download(t: NasTrack) {
            val task = taskOf(t)
            if (task != null && task.status != "failed") return
            missed.remove(t.online)
            scope.launch {
                try {
                    val (_, a) = withContext(Dispatchers.IO) { nas.enqueueAcquire(t) }
                    acquire = a
                    acquirePoll++
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { if (e is TvHttpError && e.status == 401) revoked() else missed[t.online] = true }
            }
        }
        // 长按一首：收藏、加入歌单、转存到曲库
        var acting by remember { mutableStateOf<NasTrack?>(null) }
        acting?.let { t -> TvSongActions(nas, t, onDismiss = { acting = null }, changed = changed) }
        when {
            request == null -> SearchLanding(state.recent) { submit(it.text, it.source) }
            error.isNotEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(error, color = Accent, fontSize = 16.sp)
                TvButton("再搜一次", primary = true) { submit(request.text, request.source) }
            }
            busy || result == null -> Text("正在${if (request.source == TvSearchSource.Online) "在线音源" else "曲库"}里找「${request.text}」…", color = Muted, fontSize = 16.sp)
            results.isEmpty() && singersOnline.isEmpty() && albumsOnline.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (request.source == TvSearchSource.Library) "曲库里没有找到「${request.text}」" else "在线音源也没有找到「${request.text}」", color = Ink, fontSize = 20.sp)
                if (request.source == TvSearchSource.Library) TvButton("去在线音源找", primary = true) { submit(request.text, TvSearchSource.Online) }
            }
            else -> LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize().focusRestorer(), state = grid,
                contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (shelves in listOf(state.artistsOnline, state.albumsOnline)) {
                    val shown = if (shelves.kind == "artist") singersOnline else albumsOnline
                    if (shown.isEmpty()) continue
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        SearchHeading(if (shelves.kind == "artist") "歌手" else "专辑", if (shelves.total > 0) "共 ${shelves.total} ${if (shelves.kind == "artist") "位" else "张"}，往右翻到底接着加载" else "")
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                            keyedItems(shown, key = { "o/${it.list}" }) { OnlineShelfCard(nas, it, short) { open(it.collection) } }
                            if (shelves.more) item(key = "o/${shelves.kind}/more") { MoreCard(short, shelves.busy) { more(shelves) } }
                        }
                    }
                }
                if (artists.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { SearchHeading("歌手") }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                            keyedItems(artists, key = { "a/${it.name}" }) { SearchCollection(nas, it, round = true, short = short) { open(it) } }
                        }
                    }
                }
                if (albums.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { SearchHeading("专辑") }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                            keyedItems(albums, key = { "b/${it.id}" }) { SearchCollection(nas, it, round = false, short = short) { open(it) } }
                        }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val count = if (results.size == 50 && request.source == TvSearchSource.Library) "50+" else results.size.toString()
                    val unavailable = result.unavailable
                    SearchHeading("歌曲  $count", if (unavailable.isNotEmpty()) "${unavailable.joinToString("、", transform = { tvSourceName(it) })}这次没有回应" else "")
                }
                keyedItemsIndexed(results, key = { index, track -> "${track.online}/${track.id}/$index" }) { index, track ->
                    val canGet = track.id <= 0 && acquire?.let { it.on && it.ready } == true
                    val task = if (track.id <= 0) taskOf(track) else null
                    val key = when {
                        missed[track.online] == true -> "重试"
                        task != null -> task.label
                        canGet -> ""
                        else -> null
                    }
                    SearchHit(nas, track, Modifier.then(if (index == landing) Modifier.focusRequester(resultFocus) else Modifier)
                        .onFocusChanged { if (it.isFocused) state.focused = index }, hold = { acting = track },
                        download = key, onDownload = { download(track) }) {
                        if (!track.restricted) { state.focused = index; playOne(track) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchHeading(title: String, note: String = "") {
    Row(Modifier.padding(top = 6.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        if (note.isNotEmpty()) Text(note, color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun SearchLanding(recent: List<TvSearchRequest>, again: (TvSearchRequest) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("按确认键输入；曲库没有的可切到在线音源", color = Muted, fontSize = 15.sp)
        if (recent.isNotEmpty()) {
            Text("最近搜过", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                keyedItems(recent, key = { "${it.source}/${it.text}" }) { entry ->
                    StageNav("${entry.text.take(16)}${if (entry.source == TvSearchSource.Online) " · 在线" else ""}", TvGlyph.Search) { again(entry) }
                }
            }
        }
    }
}

@Composable
private fun SearchCollection(nas: NasConnection, item: Collection, round: Boolean, short: Boolean, open: () -> Unit) {
    val bitmap = rememberArtwork(nas, item.cover)
    var focused by remember { mutableStateOf(false) }
    val side = if (short) 84.dp else 112.dp
    Surface(onClick = open, modifier = Modifier.tapToClick(onClick = open).width(side + 12.dp).onFocusChanged { focused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.White.copy(alpha = .08f)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f, pressedScale = .99f)) {
        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val shape = if (round) CircleShape else RoundedCornerShape(10.dp)
            Box(Modifier.size(side).clip(shape).border(if (focused) 2.dp else 1.dp, if (focused) StageGlass else SolidColor(Color(0x22FFFFFF)), shape)) {
                FerryCover(item.title, bitmap, Modifier.fillMaxSize(), radius = 0)
            }
            FitText(item.title, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (!round && item.artist.isNotBlank()) FitText(item.artist, color = Muted, fontSize = 11.sp)
        }
    }
}

private fun searchCollections(query: String, tracks: List<NasTrack>): List<Collection> {
    fun String.normalized() = lowercase().filterNot(Char::isWhitespace)
    val term = query.normalized()
    val artists = tracks.flatMap { t -> singers(t.artist)
        .filter { it.normalized().contains(term) }.map { Collection(it, "artist", name = it, cover = t.cover) } }
        .distinctBy { it.title.normalized() }.take(3)
    val albums = tracks.filter { it.albumId.isNotBlank() && it.album.normalized().contains(term) }
        .distinctBy { it.albumId }.take(4).map { Collection(it.album, "album", it.albumId, artist = it.artist, cover = it.cover) }
    return artists + albums
}

/** 自己加的音乐服务器的名字，最近一次从 NAS 读到的；读到新的，用到它的地方跟着重画。 */
internal var tvLabels: Map<String, String> by mutableStateOf(emptyMap())

/** 搜到的歌都画封面；出自哪家在右侧用来源图标加名字标出。 */
@Composable
private fun ResultArtwork(nas: NasConnection, track: NasTrack, modifier: Modifier) {
    FerryCover(track.title, rememberSongArt(nas, track.cover, track.title, track.artist, track.album), modifier, radius = 8)
}

@Composable
private fun SearchHit(nas: NasConnection, track: NasTrack, modifier: Modifier, hold: () -> Unit,
                      download: String? = null, onDownload: () -> Unit = {}, open: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            StageTile(modifier.weight(1f), quiet = true, onLongClick = hold, onClick = open) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    ResultArtwork(nas, track, Modifier.size(36.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        FitText(track.title, color = Ink.copy(alpha = if (track.restricted) .68f else 1f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        FitText(listOf(track.artist.ifBlank { "没有歌手信息" }, track.album, if (track.dead.isNotEmpty()) "放不了" else if (track.restricted) "要会员" else track.note)
                            .filter { it.isNotBlank() }.joinToString(" · "), color = Muted, fontSize = 12.sp)
                    }
                    // 出自哪家：原始平台的图标和名字，Subsonic 服务器作角标
                    if (track.source.isNotBlank()) SourceTag(track.source, track.origin, Modifier.widthIn(max = 150.dp))
                    if (track.duration > 0) Text(clock(track.duration), color = Muted, fontSize = 12.sp)
                    StageIcon(if (track.restricted) TvGlyph.Lock else TvGlyph.Play, Modifier.size(14.dp), if (track.restricted) Accent else Teal)
                }
            }
            // 转存到曲库：null 是下不了，不占位；空字符串只画图标；其余写这首到了哪一步
            if (download != null) StageTile(Modifier, quiet = true, onClick = onDownload) {
                Row(Modifier.height(46.dp).padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    StageIcon(TvGlyph.Download, Modifier.size(16.dp), if (download == "没下成" || download == "重试") Accent else Teal)
                    if (download.isNotEmpty()) Text(download, color = Muted, fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(1.dp).background(Color.White.copy(alpha = .08f)))
    }
}

/** 在线搜到的歌手、专辑卡片：样子和曲库的一样，下面写出自哪家、几首、哪年。 */
@Composable
private fun OnlineShelfCard(nas: NasConnection, shelf: OnlineShelf, short: Boolean, open: () -> Unit) {
    val bitmap = rememberArtwork(nas, shelf.cover)
    var focused by remember { mutableStateOf(false) }
    val side = if (short) 84.dp else 112.dp
    val artist = shelf.kind == "artist"
    Surface(onClick = open, modifier = Modifier.tapToClick(onClick = open).width(side + 12.dp).onFocusChanged { focused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.White.copy(alpha = .08f)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f, pressedScale = .99f)) {
        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val shape = if (artist) CircleShape else RoundedCornerShape(10.dp)
            Box(Modifier.size(side).clip(shape).border(if (focused) 2.dp else 1.dp, if (focused) StageGlass else SolidColor(Color(0x22FFFFFF)), shape)) {
                FerryCover(shelf.name, bitmap, Modifier.fillMaxSize(), radius = 0)
            }
            FitText(shelf.name, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (!artist && shelf.artist.isNotBlank()) FitText(shelf.artist, color = Muted, fontSize = 11.sp)
            val year = if (shelf.released > 0) java.util.Calendar.getInstance().apply { timeInMillis = shelf.released }.get(java.util.Calendar.YEAR).toString() else ""
            FitText(listOf(tvSourceName(shelf.source), if (shelf.songs > 0) "${shelf.songs} 首" else "", if (artist) "" else year).filter { it.isNotBlank() }.joinToString("  "),
                color = Muted, fontSize = 11.sp)
        }
    }
}

/** 一排最后的「加载更多」：按下接着要下一页，和网页的加载更多一样。 */
@Composable
private fun MoreCard(short: Boolean, busy: Boolean, load: () -> Unit) {
    val side = if (short) 84.dp else 112.dp
    Surface(onClick = load, modifier = Modifier.tapToClick(onClick = load).width(side + 12.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.White.copy(alpha = .08f)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f, pressedScale = .99f)) {
        Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(side).clip(RoundedCornerShape(10.dp)).border(1.dp, SolidColor(Color(0x22FFFFFF)), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Text(if (busy) "正在加载…" else "加载更多", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}
