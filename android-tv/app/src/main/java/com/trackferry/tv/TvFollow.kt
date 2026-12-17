package com.trackferry.tv

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.media3.common.Player
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs

// 跟随显示（#57）：声音留在小爱音箱或另一台电视上，这台电视不出声，只跟着显示封面、进度和歌词。

/** The device this television follows. */
internal data class FollowTarget(val id: String, val name: String, val kind: String)

private fun glyphOf(kind: String) = if (kind == "tv") TvGlyph.Screen else TvGlyph.Speaker

private fun FollowDevice.status(): String {
    val s = song
    return when {
        state == "offline" -> "离线，回到线上后才跟得上"
        s != null && state == "playing" -> "正在放 · ${s.title}" + if (s.artist.isNotBlank()) " — ${s.artist}" else ""
        s != null && state == "paused" -> "已暂停 · ${s.title}"
        else -> "现在没在放歌，选它也行，放歌后自动跟上"
    }
}

private fun stateLabel(state: String) = when (state) {
    "playing" -> "播放中"
    "paused" -> "已暂停"
    "offline" -> "离线"
    else -> "空闲"
}

internal val PanelRim = Brush.verticalGradient(listOf(Color(0x667CC1DC), Color(0x22B9D1E0), Color(0x44E8A994)))

/**
 * 选一台设备来跟随：在放的排前面，每台写明它此刻在放什么。名单每 3 秒刷新一次，
 * 读不到时也一直重试，返回键取消。
 */
@Composable
internal fun TvFollowPicker(nas: NasConnection, onPick: (FollowTarget) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var list by remember { mutableStateOf<List<FollowDevice>?>(null) }
        var error by remember { mutableStateOf("") }
        val first = remember { FocusRequester() }
        val close = remember { FocusRequester() }
        LaunchedEffect(nas) {
            while (true) {
                try {
                    list = withContext(Dispatchers.IO) { nas.follows() }
                    error = ""
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.tvMessage("读不到设备，请检查服务器连接") }
                delay(3_000)
            }
        }
        val loaded = list
        val filled = !loaded.isNullOrEmpty()
        LaunchedEffect(filled, loaded == null) {
            withFrameNanos {}
            runCatching { if (filled) first.requestFocus() else if (loaded != null) close.requestFocus() }
        }
        Box(Modifier.fillMaxSize().background(Color(0xB8060A0D)), contentAlignment = Alignment.Center) {
            val shape = RoundedCornerShape(26.dp)
            Column(Modifier.widthIn(max = 700.dp).fillMaxWidth(.64f).clip(shape)
                .background(Brush.verticalGradient(listOf(Color(0xF71B2731), Color(0xF70E151A)))).border(1.dp, PanelRim, shape)
                .padding(horizontal = 30.dp, vertical = 26.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(54.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(0x664996A1), Color(0x88E6AC98)))), contentAlignment = Alignment.Center) {
                        StageIcon(TvGlyph.Speaker, Modifier.size(26.dp), Ink)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("跟随播放", color = Ink, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                        Text("电视不出声，只跟着显示封面、进度和歌词", color = Muted, fontSize = 15.sp)
                    }
                }
                when {
                    loaded == null -> Text(if (error.isBlank()) "正在找能跟随的设备…" else "$error，正在重试…", Modifier.padding(vertical = 22.dp),
                        color = if (error.isBlank()) Muted else Accent, fontSize = 17.sp)
                    loaded.isEmpty() -> Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("还没有可以跟随的设备", color = Ink, fontSize = 19.sp)
                        Text("在网页「音箱」页加上小爱音箱，或让另一台电视连上，就会出现在这里", color = Muted, fontSize = 15.sp)
                    }
                    else -> {
                        if (error.isNotBlank()) Text("$error，显示的是刚才的状态", color = Accent, fontSize = 14.sp)
                        LazyColumn(Modifier.heightIn(max = 340.dp), contentPadding = PaddingValues(2.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            keyedItemsIndexed(loaded, key = { _, d -> d.kind + ":" + d.id }) { i, d ->
                                FollowRow(d, if (i == 0) Modifier.focusRequester(first) else Modifier) { onPick(FollowTarget(d.id, d.name, d.kind)) }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("声音留在你选的设备上 · 按返回键取消", Modifier.weight(1f), color = Muted.copy(alpha = .72f), fontSize = 13.sp)
                    if (loaded != null && loaded.isEmpty()) TvButton("知道了", Modifier.focusRequester(close), onClick = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun FollowRow(d: FollowDevice, modifier: Modifier, onClick: () -> Unit) {
    val away = d.state == "offline"
    StageTile(modifier.fillMaxWidth(), onClick = onClick) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(if (d.sounding) Accent.copy(alpha = .16f) else Glass), contentAlignment = Alignment.Center) {
                StageIcon(glyphOf(d.kind), Modifier.size(22.dp), if (d.sounding) Accent else Ink.copy(alpha = if (away) .38f else .82f))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                FitText(d.name, color = Ink.copy(alpha = if (away) .5f else 1f), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                FitText((if (d.kind == "tv") "电视 · " else "音箱 · ") + d.status(), color = Muted, fontSize = 14.sp)
            }
            StatePill(d.state)
        }
    }
}

@Composable
private fun StatePill(state: String) {
    val lit = state == "playing"
    val shape = RoundedCornerShape(20.dp)
    Row(Modifier.clip(shape).background(if (lit) Accent.copy(alpha = .14f) else Glass).padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(when (state) { "playing" -> Accent; "paused" -> Teal; else -> Muted.copy(alpha = .5f) }))
        Text(stateLabel(state), color = if (lit) Accent else Muted, fontSize = 12.sp)
    }
}

private enum class FollowPanel { Main, Lyrics, Comments }

/**
 * 跟随页：样子和按键都照正常播放页来——封面、歌名、来源、热评气泡、滚动歌词，顶上能开全屏歌词和热评，
 * 返回键先收起面板。只是这台电视不出声、不能拖进度。
 *
 * 进度：每秒问一次那台设备放到哪，其间自己往前走。服务器答的是它答话那一刻的进度，按一来一回的正中对时；
 * 差得多（拖动、换歌、暂停）立刻对上，差得少就每次往回收一半，几秒内收拢，偏差不会一直留着。
 */
@Composable
internal fun TvFollowScreen(nas: NasConnection, target: FollowTarget, onSwitch: () -> Unit, onExit: () -> Unit) {
    var now by remember(target) { mutableStateOf<FollowDevice?>(null) }
    var lost by remember(target) { mutableStateOf(false) }
    var gone by remember(target) { mutableStateOf(false) }
    var panel by remember { mutableStateOf(FollowPanel.Main) }
    var from by remember { mutableStateOf(FollowPanel.Main) }
    val position = remember(target) { mutableLongStateOf(0L) }
    val exit = remember { FocusRequester() }
    val lyricsFocus = remember { FocusRequester() }
    val talkFocus = remember { FocusRequester() }
    val view = LocalView.current
    val awake by ScreenSettings.awake.collectAsState()
    DisposableEffect(view, awake) {
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = false }
    }
    fun close() { from = panel; panel = FollowPanel.Main }
    BackHandler(panel != FollowPanel.Main, onBack = ::close)
    LaunchedEffect(panel) {
        withFrameNanos {}
        runCatching {
            when {
                panel != FollowPanel.Main -> exit.requestFocus()
                from == FollowPanel.Lyrics -> runCatching { lyricsFocus.requestFocus() }.getOrElse { exit.requestFocus() }
                from == FollowPanel.Comments -> runCatching { talkFocus.requestFocus() }.getOrElse { exit.requestFocus() }
                else -> exit.requestFocus()
            }
        }
    }
    LaunchedEffect(nas, target) {
        var misses = 0
        while (true) {
            try {
                now = withContext(Dispatchers.IO) { nas.follow(target.id) }
                gone = false; lost = false; misses = 0
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e is TvHttpError && e.status == 404) gone = true
                else if (++misses >= 3) lost = true
            }
            delay(if (lost || gone) 4_000 else 1_000)
        }
    }
    val d = now
    val song = d?.song
    val songKey = song?.let { if (it.id > 0) "t${it.id}" else it.online.ifBlank { it.title + "\u0000" + it.artist } }.orEmpty()
    var anchorKey by remember(target) { mutableStateOf("") }
    LaunchedEffect(d) {
        if (d == null) return@LaunchedEffect
        val at = SystemClock.elapsedRealtime()
        val told = d.position + if (d.playing) at - d.at else 0
        val off = told - position.longValue
        val start = when {
            songKey != anchorKey || !d.playing || abs(off) > 1_500 -> told
            abs(off) < 40 -> position.longValue
            else -> position.longValue + off / 2 // 小偏差每次收一半，几次就收拢，不跳行
        }
        anchorKey = songKey
        position.longValue = start
        while (d.playing) {
            delay(33)
            val moved = start + SystemClock.elapsedRealtime() - at
            position.longValue = if (d.duration > 0) moved.coerceAtMost(d.duration) else moved
        }
    }
    var lyrics by remember(songKey) { mutableStateOf<TrackLyrics?>(null) }
    var reading by remember(songKey) { mutableStateOf(song != null) }
    LaunchedEffect(nas, songKey) {
        val s = song ?: return@LaunchedEffect
        reading = true
        // 音箱刚开始放时服务器可能还在找歌词：读到空的也隔几秒再问，别一次没有就一直空着
        for (attempt in 0 until 4) {
            try {
                val got = withContext(Dispatchers.IO) {
                    when {
                        s.id > 0 -> nas.lyrics(s.id)
                        s.online.isNotBlank() -> nas.onlineLyrics(s.online)
                        else -> TrackLyrics(emptyList(), 0)
                    }
                }
                if (got.lines.isNotEmpty() || lyrics == null) lyrics = got
                if (got.lines.isNotEmpty() || s.id <= 0 && s.online.isBlank()) break
                if (attempt < 3) reading = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
            delay(5_000L * (attempt + 1))
        }
        reading = false
    }
    // 热评和正常播放页同一份：曲库的歌按歌名和歌手找，在线歌再带上它的 key
    val talkOnline = song?.online?.takeIf { song.id <= 0 && it.isNotBlank() }
    val talk = rememberComments(nas, song?.title.orEmpty(), song?.artist.orEmpty(), talkOnline)
    val art = rememberSongArt(nas, song?.cover.orEmpty(), song?.title.orEmpty(), song?.artist.orEmpty(), song?.album.orEmpty(), large = true, quick = false)
    val seed = song?.album?.ifBlank { song.title } ?: target.name
    val tone = remember(art, seed) { coverTone(art, seed) }
    // 歌没了、换了台，面板也收起来
    LaunchedEffect(song == null) { if (song == null && panel != FollowPanel.Main) close() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 580.dp
        val short = maxHeight < 450.dp
        val gutter = maxWidth * .075f
        val coverSide = minOf(maxWidth * .33f, maxHeight * .50f)
        AmbientStage(art, tone, d?.playing == true, focus = Offset(.25f, .46f))
        Column(Modifier.fillMaxSize().padding(horizontal = gutter, vertical = if (short) 10.dp else 17.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                GlyphButton(if (panel == FollowPanel.Main) "结束跟随" else "返回此刻", TvGlyph.Back, Modifier.focusRequester(exit),
                    onClick = if (panel == FollowPanel.Main) onExit else ::close)
                Spacer(Modifier.width(4.dp))
                FerryBrand()
                Spacer(Modifier.width(14.dp))
                FollowChip(target, when {
                    gone -> "已移除"
                    lost -> "重连中"
                    d == null -> "连接中"
                    else -> stateLabel(d.state)
                }, d?.playing == true && !lost)
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (panel == FollowPanel.Main) {
                        if (song != null && talk.items.isNotEmpty()) StageNav("热评", TvGlyph.Talk, Modifier.focusRequester(talkFocus)) { panel = FollowPanel.Comments }
                        if (song != null) StageNav("全屏歌词", TvGlyph.Lyrics, Modifier.focusRequester(lyricsFocus)) { panel = FollowPanel.Lyrics }
                        TvButton("换一台", onClick = onSwitch)
                    }
                    StageClock()
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val lines = lyrics?.lines.orEmpty()
                val offset = lyrics?.offset ?: 0
                when {
                    gone -> FollowNotice(target.kind, "${target.name} 已经不在设备列表里", "按「换一台」选别的设备")
                    d == null -> FollowNotice(target.kind, if (lost) "连不上服务器" else "正在连上 ${target.name}…", if (lost) "网络恢复后会自动接着跟" else "")
                    song == null -> FollowNotice(target.kind,
                        if (d.state == "offline") "${target.name} 离线了" else "${target.name} 现在没在放歌",
                        if (d.state == "offline") "回到线上后自动接着跟" else "开始放歌后自动跟上")
                    panel == FollowPanel.Lyrics -> FullLyrics(lines, position, offset,
                        Playback(0, emptyList(), null, song.title, song.artist, song.album, song.cover, d.duration, Player.STATE_READY, d.playing,
                            d.playing, false, false, false, false, song.source, song.origin, song.byName),
                        art, seed, reading, short, Modifier.fillMaxSize())
                    panel == FollowPanel.Comments -> Box(Modifier.fillMaxSize().padding(top = 18.dp), contentAlignment = Alignment.TopCenter) {
                        CommentsPanel(nas, song.title, song.artist, talkOnline, talk, Modifier.widthIn(max = 980.dp))
                    }
                    else -> {
                        val index by remember(lines, offset) { derivedStateOf { lineIndex(lines, position.longValue + offset) } }
                        Row(Modifier.fillMaxSize().padding(top = if (short) 6.dp else 14.dp, bottom = if (short) 4.dp else 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(if (short) 30.dp else 60.dp), verticalAlignment = Alignment.CenterVertically) {
                            val breath = rememberBreath(d.playing)
                            Box(contentAlignment = Alignment.Center) {
                                GlowCover(seed, art, tone, Modifier.heightIn(max = coverSide).aspectRatio(1f, matchHeightConstraintsFirst = true).graphicsLayer {
                                    val b = breath.floatValue; scaleX = b; scaleY = b
                                }, radius = 20, glow = if (short) 22.dp else 40.dp)
                                if (!short) CommentBubbles(talk.items, Modifier.matchParentSize())
                            }
                            Column(Modifier.weight(1f).fillMaxHeight()) {
                                FitText(song.title, Modifier.padding(top = if (short) 2.dp else 8.dp), color = Ink,
                                    fontSize = when { short -> 24.sp; compact -> 30.sp; else -> 44.sp }, lineHeight = when { short -> 29.sp; compact -> 36.sp; else -> 52.sp },
                                    fontWeight = FontWeight.SemiBold, letterSpacing = (-.5).sp)
                                val credit = listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString("  ·  ")
                                val source = song.source.takeIf { song.id <= 0 && it.isNotBlank() }
                                if (credit.isNotBlank() || source != null) Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (credit.isNotBlank()) FitText(credit, Modifier.weight(1f, fill = false), color = Ink.copy(alpha = .70f),
                                        fontSize = if (short) 14.sp else 18.sp)
                                    source?.let { SourceTag(it, song.origin, size = if (short) 16.dp else 20.dp, text = if (short) 12.sp else 14.sp, color = Ink.copy(alpha = .72f)) }
                                }
                                LyricFlow(lines, index, position, offset, reading, tone, Modifier.weight(1f).fillMaxWidth().padding(top = if (short) 6.dp else 14.dp),
                                    size = when { short -> 22.sp; compact -> 27.sp; else -> 33.sp }, gap = if (short) 10.dp else 16.dp, lead = .42f)
                            }
                        }
                    }
                }
            }
            // 进度和正常播放页同一条小鱼线，只看不能拖：声音不在这台电视上
            if (song != null && d != null && panel == FollowPanel.Main) {
                FishTrack(position, d.duration, Modifier.fillMaxWidth(), fish = if (short) 20.dp else 26.dp)
                FollowTimes(position, d.duration, d.state == "paused")
            }
        }
    }
}

@Composable
private fun FollowChip(target: FollowTarget, state: String, lit: Boolean) {
    val shape = RoundedCornerShape(22.dp)
    Row(Modifier.clip(shape).background(Glass).border(1.dp, PanelRim, shape).padding(horizontal = 14.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (lit) Accent else Muted.copy(alpha = .5f)))
        StageIcon(glyphOf(target.kind), Modifier.size(15.dp), Ink)
        FitText("跟随 ${target.name}", color = Ink, fontSize = 14.sp, modifier = Modifier.widthIn(max = 220.dp))
        Text("· $state · 电视静音", color = Muted, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun FollowTimes(position: LongState, duration: Long, paused: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(clock(position.longValue), color = Muted, fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        if (paused) Text("已暂停", Modifier.padding(end = 10.dp), color = Teal, fontSize = 13.sp)
        if (duration > 0) Text(clock(duration), color = Muted, fontSize = 13.sp)
    }
}

@Composable
private fun FollowNotice(kind: String, title: String, hint: String) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(84.dp).clip(CircleShape).background(Glass).border(1.dp, PanelRim, CircleShape), contentAlignment = Alignment.Center) {
            StageIcon(glyphOf(kind), Modifier.size(38.dp), Ink.copy(alpha = .8f))
        }
        Text(title, color = Ink, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (hint.isNotBlank()) Text(hint, color = Muted, fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}
