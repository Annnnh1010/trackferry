package com.trackferry.tv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 要加进歌单的一首歌：曲库的歌带 id，在线歌带 key，标题只用来显示。 */
internal data class PlaylistSong(val ref: SongRef, val title: String) {
    constructor(t: NasTrack) : this(SongRef.of(t), t.title)
}

/**
 * 选一张歌单把歌加进去，和网页「加入歌单」同一套规矩：
 * 曲库的歌哪张都能加；在线歌只有转存开着并允许自动加歌单时，才能加进飞牛等曲库服务器的歌单（先转存再加），否则只列本地歌单。
 * 只读的歌单（同步来的、榜单）不列。
 */
@Composable
internal fun TvPlaylistPicker(nas: NasConnection, song: PlaylistSong, onResult: (String) -> Unit) {
    var lists by remember(nas) { mutableStateOf<List<Collection>?>(null) }
    var remoteOK by remember(nas) { mutableStateOf(false) }
    var error by remember(nas) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val first = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(nas, retry) {
        error = ""
        try {
            val all = withContext(Dispatchers.IO) { nas.playlists() }
            if (song.ref.online) remoteOK = orNull { withContext(Dispatchers.IO) { nas.acquire() } }?.let { it.ready && it.autoPlaylist } == true
            lists = all.filter { !it.readOnly && (!song.ref.online || remoteOK || it.local) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.tvMessage("无法读取歌单") }
    }
    LaunchedEffect(lists) { if (!lists.isNullOrEmpty()) { withFrameNanos {}; runCatching { first.requestFocus() } } }
    val several = lists.orEmpty().map { it.artist }.distinct().size > 1
    fun put(item: Collection) {
        if (saving) return
        scope.launch {
            saving = true
            error = ""
            try {
                val targets = withContext(Dispatchers.IO) { nas.writePlaylists(listOf(item.id), song.ref) }
                val bad = targets.firstOrNull { !it.ok }
                when {
                    bad != null -> error = bad.message.ifBlank { "没能加入「${item.title}」" }
                    targets.any { it.status == "queued" } -> onResult("正在转存《${song.title}》到曲库，入库后自动加入「${item.title}」")
                    targets.any { it.status == "changed" } -> onResult("已加入「${item.title}」")
                    else -> onResult("「${item.title}」里已经有这首歌")
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.tvMessage("无法加入歌单") }
            finally { saving = false }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("加入歌单", color = Ink, fontSize = 32.sp)
        FitText(song.title, color = Muted, fontSize = 16.sp)
        if (song.ref.online && lists != null && !remoteOK) Text("在线歌只能加进本地歌单", color = Muted, fontSize = 13.sp)
        if (error.isNotBlank()) Text(error, color = Accent, fontSize = 15.sp)
        when (val loaded = lists) {
            null -> if (error.isBlank()) Text("正在读取歌单…", color = Muted) else TvButton("重试") { retry++ }
            emptyList<Collection>() -> Text("还没有能加的歌单", color = Muted)
            else -> LazyColumn(contentPadding = PaddingValues(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                keyedItems(loaded, key = { it.id }) { item ->
                    FerryTile(Modifier.fillMaxWidth().then(if (item == loaded.first()) Modifier.focusRequester(first) else Modifier),
                        enabled = !saving, onClick = { put(item) }) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            FitText(item.title, Modifier.weight(1f), color = Ink, fontSize = 18.sp)
                            // 歌单在哪台服务器上、有几首，和网页一样
                            val where = if (several) item.artist.ifBlank { if (item.local) "TrackFerry 本地" else "" } else ""
                            Text(listOf(where, "${item.count} 首").filter { it.isNotBlank() }.joinToString(" · "), color = Muted, fontSize = 14.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
        if (saving) Text("正在加入…", color = Muted, fontSize = 14.sp)
    }
}
