package com.trackferry.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 长按一首歌弹出的操作，和网页歌曲菜单对应：收藏、加入歌单、转存到曲库、去搜一下。
 */
@Composable
internal fun TvSongActions(nas: NasConnection, song: NasTrack, onDismiss: () -> Unit, look: ((String) -> Unit)? = null, changed: () -> Unit = {}) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val track = song
        val online = track.id <= 0
        val key = if (online) track.online.takeIf { it.isNotBlank() } else track.id.toString()
        var favorite by remember { mutableStateOf<Boolean?>(null) }
        var acquire by remember { mutableStateOf<TvAcquire?>(null) }
        var task by remember { mutableStateOf<TvAcquireTask?>(null) }
        var busy by remember { mutableStateOf(false) }
        var said by remember { mutableStateOf("") }
        var picking by remember { mutableStateOf(false) }
        var poll by remember { mutableStateOf(0) } // 点了下载就加一，重新开始看进度
        val first = remember { FocusRequester() }
        val scope = rememberCoroutineScope()
        LaunchedEffect(key) {
            if (key == null) return@LaunchedEffect
            favorite = orNull { withContext(Dispatchers.IO) { if (online) nas.onlineFavorite(key) else nas.favorite(track.id) } }
        }
        LaunchedEffect(key, online, poll) {
            if (!online || key == null) return@LaunchedEffect
            // 看能不能转存、这首是不是已经在队列里；下着就隔几秒再看一眼
            while (true) {
                try {
                    val a = withContext(Dispatchers.IO) { nas.acquire() }
                    acquire = a
                    task = a.tasks.firstOrNull { t -> t.id == task?.id } ?: a.tasks.firstOrNull { it.key == key }
                        ?: a.tasks.firstOrNull { it.title.equals(track.title, true) && it.artist.equals(track.artist, true) }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { }
                if (task?.active != true) { delay(10_000); if (task?.active != true) return@LaunchedEffect }
                delay(3_000)
            }
        }
        LaunchedEffect(picking) { withFrameNanos {}; if (!picking) runCatching { first.requestFocus() } }
        BackHandler(picking) { picking = false }
        fun act(work: suspend () -> String) {
            if (busy) return
            busy = true
            scope.launch {
                said = try { work() } catch (e: CancellationException) { throw e } catch (e: Exception) { e.tvMessage("没办成，稍后再试") }
                finally { busy = false }
            }
        }
        Box(Modifier.fillMaxSize().background(Color(0xB8060A0D)), contentAlignment = Alignment.Center) {
            val shape = RoundedCornerShape(24.dp)
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(.56f).heightIn(max = 620.dp).clip(shape)
                .background(Brush.verticalGradient(listOf(Color(0xF71B2731), Color(0xF70E151A)))).border(1.dp, PanelRim, shape)
                .padding(horizontal = 28.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (picking) {
                    TvPlaylistPicker(nas, PlaylistSong(track)) { message -> said = message; picking = false; changed() }
                    return@Column
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        FitText(track.title, color = Ink, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                        FitText(listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "没有歌手信息" },
                            color = Muted, fontSize = 14.sp)
                    }
                    if (online) TrackOrigin(song, Modifier.widthIn(max = 180.dp))
                    else SourceTag("library", "", Modifier.widthIn(max = 180.dp), size = 16.dp, text = 13.sp, color = Gold)
                }
                var focusSet = false
                fun mod(): Modifier = if (!focusSet) { focusSet = true; Modifier.fillMaxWidth().focusRequester(first) } else Modifier.fillMaxWidth()
                if (key != null) {
                    ActionRow(if (favorite == true) "取消收藏" else "收藏", TvGlyph.Favorite, mod(), enabled = !busy, on = favorite == true) {
                        act {
                            if (online) {
                                val want = !(favorite ?: withContext(Dispatchers.IO) { nas.onlineFavorite(key) })
                                val (saved, targets) = withContext(Dispatchers.IO) { nas.setOnlineFavorite(key, want) }
                                favorite = saved
                                changed()
                                val bad = targets.firstOrNull { !it.ok }
                                when {
                                    bad != null -> bad.message.ifBlank { "「${bad.name}」那边没存上" }
                                    targets.any { it.status == "queued" } -> "已收藏，转存好后同步到曲库服务器"
                                    saved -> "已收藏"
                                    else -> "已取消收藏"
                                }
                            } else {
                                val saved = withContext(Dispatchers.IO) { nas.setFavorite(track.id, !(favorite ?: nas.favorite(track.id))) }
                                favorite = saved
                                changed()
                                if (saved) "已收藏" else "已取消收藏"
                            }
                        }
                    }
                    ActionRow("加入歌单", TvGlyph.Add, mod(), enabled = !busy) { said = ""; picking = true }
                    val t = task
                    val canGet = acquire?.let { it.on && it.ready } == true
                    if (online && (canGet || t != null)) ActionRow(when {
                        t == null -> "转存到曲库"
                        t.status == "failed" -> "没转存成，重试"
                        else -> "转存到曲库 · ${t.label}"
                    }, TvGlyph.Download, mod(), enabled = !busy, note = acquire?.via?.takeIf { it.isNotEmpty() && t == null }?.let { "经$it" } ?: "") {
                        if (t != null && t.status != "failed") { said = "《${track.title}》${t.label}"; return@ActionRow }
                        act {
                            val (added, a) = withContext(Dispatchers.IO) { nas.enqueueAcquire(track) }
                            acquire = a
                            task = added
                            poll++
                            if (added?.status == "existed") "《${track.title}》曲库里已经有了" else "《${track.title}》已加入转存队列"
                        }
                    }
                }
                if (look != null) ActionRow("去搜一下", TvGlyph.Search, mod()) { onDismiss(); look("${track.title} ${track.artist}".trim()) }
                ActionRow("关闭", TvGlyph.Close, mod(), onClick = onDismiss)
                if (said.isNotBlank() || busy) Text(if (busy) "正在处理…" else said, color = if (busy) Muted else Ink, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun ActionRow(label: String, glyph: TvGlyph, modifier: Modifier, enabled: Boolean = true, on: Boolean = false, note: String = "", onClick: () -> Unit) {
    FerryTile(modifier, onClick = onClick, enabled = enabled) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            StageIcon(glyph, Modifier.size(18.dp), if (on) Accent else Ink)
            FitText(label, Modifier.weight(1f), color = Ink, fontSize = 17.sp)
            if (note.isNotBlank()) Text(note, color = Muted, fontSize = 12.sp, maxLines = 1)
        }
    }
}
