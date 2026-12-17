package com.trackferry.tv

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * 歌曲热评，与网页同一份：服务器去网易云取、按歌手认原版、找不到用翻唱版，开关也在网页设置里。
 * 电视上没有点按，所以分两处：封面那一列慢慢浮起几条气泡，只看不按；
 * 顶栏的「热评」打开整页，用上下键一条条往下读。
 */
internal data class TvComment(val id: Long, val user: String, val text: String, val likes: Long, val at: Long)
internal data class TvComments(val on: Boolean, val by: String, val matched: String, val total: Long, val items: List<TvComment>, val more: Boolean, val next: Int) {
    /** 哪一版的热评，写在整页的标题下面。 */
    val source: String get() = when {
        by.isNotBlank() && matched == "cover" -> "网易云 · 来自 $by 的版本"
        matched == "original" -> "网易云 · 按歌名找到"
        else -> "网易云"
    }
    companion object {
        val None = TvComments(false, "", "", 0, emptyList(), false, 0)
        fun of(o: JSONObject) = TvComments(o.optBoolean("on", true), o.optString("by"), o.optString("matched"), o.optLong("total"),
            o.optJSONArray("items").objects().map { TvComment(it.optLong("id"), it.optString("user"), it.optString("text").trim(), it.optLong("likes"), it.optLong("at")) }
                .filter { it.text.isNotBlank() },
            o.optBoolean("more"), o.optInt("next"))
    }
}

internal fun likes(n: Long): String = when {
    n >= 100_000_000 -> "%.1f 亿".format(Locale.ROOT, n / 100_000_000.0).replace(".0 ", " ")
    n >= 10_000 -> "%.1f 万".format(Locale.ROOT, n / 10_000.0).replace(".0 ", " ")
    else -> "%,d".format(Locale.ROOT, n)
}

private fun year(ms: Long): String = if (ms <= 0) "" else Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.YEAR).toString()

/** 取这首歌的热评。没有服务器、取不到、关掉了，都是空的，不打扰。 */
@Composable
internal fun rememberComments(nas: NasConnection?, title: String, artist: String, online: String?): TvComments {
    var page by remember(nas, title, artist, online) { mutableStateOf(TvComments.None) }
    LaunchedEffect(nas, title, artist, online) {
        if (nas == null || title.isBlank()) return@LaunchedEffect
        delay(1200) // 切歌连按时不必每首都去问
        for (attempt in 0 until 2) {
            try { page = withContext(Dispatchers.IO) { nas.comments(title, artist, online) }; return@LaunchedEffect }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { delay(4000) }
        }
    }
    return page
}

private class Floating(val n: Long, val c: TvComment, val lane: Float, val life: Int) {
    /** 自己的高度（像素），量到了才知道要升多高才让出位置。 */
    var height = 0
    /** 已经升过自己一个身位，下一条可以出来了。 */
    var clear by mutableStateOf(false)
}
private val Rise = CubicBezierEasing(.3f, .1f, .5f, 1f)

/**
 * 封面那一列里浮起的气泡：同时最多三条，上一条升过自己一个身位下一条才冒出来，不会叠在一起；
 * 越长浮得越慢，到顶淡掉。
 * 深色毛玻璃似的底、暖白字，压在封面上也读得清；只看不按，不抢遥控器的焦点。
 */
@Composable
internal fun CommentBubbles(items: List<TvComment>, modifier: Modifier) {
    if (items.isEmpty()) return
    val up = remember(items) { mutableStateListOf<Floating>() }
    LaunchedEffect(items) {
        // 短的先上，读起来轻；长的也会轮到，只是收成三行
        val order = items.sortedBy { if (it.text.length <= 60) 0 else 1 }
        val lanes = floatArrayOf(.04f, .20f, .08f, .16f, 0f, .24f)
        var n = 0L
        while (true) {
            val last = up.lastOrNull()
            if (up.size < 3 && (last == null || last.clear)) {
                val c = order[(n % order.size).toInt()]
                up += Floating(n, c, lanes[(n % lanes.size).toInt()], (10_000 + c.text.length * 40).coerceAtMost(15_000))
                n++
                delay(2_000) // 再空也不连着冒
            }
            delay(300)
        }
    }
    BoxWithConstraints(modifier) {
        val h = maxHeight
        val rise = with(LocalDensity.current) { h.toPx() * .78f }
        val gap = with(LocalDensity.current) { 14.dp.toPx() }
        up.forEach { f ->
            key(f.n) {
                val t = remember { Animatable(0f) }
                LaunchedEffect(Unit) {
                    launch { snapshotFlow { t.value }.first { f.height > 0 && rise * it > f.height + gap }; f.clear = true }
                    t.animateTo(1f, tween(f.life, easing = Rise))
                    f.clear = true
                    up.remove(f)
                }
                val v = t.value
                // 只在封面这一列里：靠右的那条就窄一点，不伸进歌词
                Bubble(f.c, Modifier.align(Alignment.BottomStart).widthIn(max = maxWidth * (1f - f.lane))
                    .onSizeChanged { f.height = it.height }
                    .offset(x = maxWidth * f.lane, y = -(h * .78f) * v)
                    .graphicsLayer { alpha = when { v < .1f -> v / .1f; v > .72f -> ((1f - v) / .28f).coerceAtLeast(0f); else -> 1f } })
            }
        }
    }
}

@Composable
private fun Bubble(c: TvComment, modifier: Modifier) {
    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 7.dp)
    Column(modifier.clip(shape)
        .background(Brush.linearGradient(listOf(Color.White.copy(alpha = .10f), Color.White.copy(alpha = .02f))))
        .background(Color(0xC20A1216))
        .border(1.dp, Color.White.copy(alpha = .10f), shape)
        .padding(horizontal = 16.dp, vertical = 11.dp)) {
        Text(c.text, color = Ink.copy(alpha = .93f), fontSize = 17.sp, lineHeight = 26.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
            FitText(c.user, Modifier.weight(1f, fill = false), color = Ink.copy(alpha = .55f), fontSize = 12.sp)
            Text("♥ ${likes(c.likes)}", color = Color(0xFFF28B95).copy(alpha = .85f), fontSize = 12.sp)
        }
    }
}

/** 整页热评：标题、哪一版、一条条往下读；读到底自动接下一页。 */
@Composable
internal fun CommentsPanel(nas: NasConnection, title: String, artist: String, online: String?, first: TvComments, modifier: Modifier) {
    val items = remember(first) { mutableStateListOf<TvComment>().apply { addAll(first.items) } }
    var next by remember(first) { mutableStateOf(first.next) }
    var more by remember(first) { mutableStateOf(first.more) }
    var busy by remember(first) { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(first) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (!more || busy || last < items.size - 4) return@collect
            busy = true
            launch {
                try {
                    val p = withContext(Dispatchers.IO) { nas.comments(title, artist, online, next) }
                    val seen = items.map { it.id }.toHashSet()
                    items += p.items.filter { seen.add(it.id) }
                    next = p.next; more = p.more && p.items.isNotEmpty()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { more = false }
                finally { busy = false }
            }
        }
    }
    Column(modifier) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("热评", color = Ink, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            FitText("共 ${likes(first.total)} 条 · ${first.source}", Modifier.padding(bottom = 5.dp), color = Muted, fontSize = 14.sp)
        }
        LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 5.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            keyedItemsIndexed(items, key = { _, c -> c.id }) { _, c ->
                // 能聚焦才能用遥控器往下走；按确定什么也不做
                FerryTile(Modifier.fillMaxWidth(), {}) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            FitText(c.user, Modifier.widthIn(max = 420.dp), color = Ink.copy(alpha = .72f), fontSize = 14.sp)
                            year(c.at).takeIf { it.isNotEmpty() }?.let { Text(it, color = Muted, fontSize = 13.sp) }
                            Box(Modifier.weight(1f))
                            Text("♥ ${likes(c.likes)}", color = Color(0xFFF28B95), fontSize = 13.sp)
                        }
                        Text(c.text, Modifier.padding(top = 6.dp), color = Ink, fontSize = 20.sp, lineHeight = 33.sp)
                    }
                }
            }
            if (busy) item { Text("正在加载…", Modifier.fillMaxWidth().padding(16.dp), color = Muted, fontSize = 14.sp) }
        }
    }
}
