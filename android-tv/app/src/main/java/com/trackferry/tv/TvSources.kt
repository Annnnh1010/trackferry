package com.trackferry.tv

import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * 歌的来源怎么显示，和网页 route.ts、SourceIcon.tsx 同一套规矩：
 * Subsonic 服务器上的歌显示它真正出自的平台（QQ 音乐、网易云、酷我……），服务器作为右下角角标。
 */

/** 一台音乐服务器的角标：服务器软件，或用户自己换上的图（data URL）。 */
internal data class TvServerMark(val brand: String, val badge: String)

/** 自己加的音乐服务器的角标，最近一次从 NAS 读到的；读到新的，图标跟着重画。 */
internal var tvServers: Map<String, TvServerMark> by mutableStateOf(emptyMap())

/** 来源分类的标准名字。 */
private val originLabels = mapOf(
    "qq" to "QQ 音乐", "qishui" to "汽水音乐", "netease" to "网易云", "kuwo" to "酷我", "kugou" to "酷狗", "migu" to "咪咕",
    "bili" to "哔哩哔哩", "ytm" to "YouTube Music", "apple" to "Apple Music", "deezer" to "Deezer", "qianqian" to "千千音乐", "xiami" to "虾米",
)

internal fun resolveOrigin(origin: String): String? = origin.trim().lowercase().takeIf { it in originLabels }
internal fun isServer(source: String) = source.startsWith("subsonic-")

/** 一首歌出自哪：先写原始平台，没有再写音源或服务器的名字。 */
internal fun tvSourceName(source: String, origin: String = ""): String {
    resolveOrigin(origin)?.let { up -> originLabels[up]?.let { return it } }
    return when (source.trim().lowercase()) {
        "kuwo" -> "酷我"
        "kugou" -> "酷狗"
        "migu" -> "咪咕"
        "netease" -> "网易云"
        "feiniu" -> "飞牛音乐"
        "folder" -> "音乐文件夹"
        "xiaomi", "xiaoai" -> "小爱"
        "navidrome" -> "Navidrome"
        "jellyfin" -> "Jellyfin"
        "emby" -> "Emby"
        "library", "" -> "曲库"
        else -> tvLabels[source] ?: if (isServer(source)) "我的服务器" else source
    }
}

/** 名字后面补一句经过哪台服务器，和网页悬停提示一样：「QQ 音乐（经 家里的 Navidrome）」。 */
internal fun tvSourceVia(source: String, origin: String): String {
    val up = resolveOrigin(origin)
    if (up != null && originLabels[up] != null && isServer(source)) return "${originLabels[up]}（经 ${tvLabels[source] ?: "我的服务器"}）"
    return tvSourceName(source, origin)
}

/** 平台自己的图标。 */
private fun platformIcon(key: String): Int? = when (key.trim().lowercase()) {
    "library" -> R.drawable.fish_mark
    "feiniu" -> R.drawable.source_feiniu
    "xiaomi", "xiaoai" -> R.drawable.source_xiaoai
    "kuwo" -> R.drawable.source_kuwo
    "kugou" -> R.drawable.source_kugou
    "migu" -> R.drawable.source_migu
    "netease" -> R.drawable.source_netease
    "qq" -> R.drawable.source_qq
    "qishui" -> R.drawable.source_qishui
    "bili" -> R.drawable.source_bili
    "ytm" -> R.drawable.source_ytm
    "deezer" -> R.drawable.source_deezer
    "qianqian" -> R.drawable.source_qianqian
    else -> null
}

private fun isBuiltInTile(key: String): Boolean = key in setOf("apple", "xiami", "folder")

/** 矢量品牌色块：与网页 SourceIcon.tsx 保持一致（Apple Music / 虾米 / 音乐文件夹）。 */
@Composable
private fun BuiltInTile(kind: String, modifier: Modifier) {
    val brush = when (kind) {
        "apple" -> Brush.verticalGradient(listOf(Color(0xFFFA586A), Color(0xFFD82243)))
        "xiami" -> Brush.verticalGradient(listOf(Color(0xFFFF8F2B), Color(0xFFE0580C)))
        "folder" -> Brush.verticalGradient(listOf(Color(0xFFF7CF72), Color(0xFFE08A3C)))
        else -> Brush.verticalGradient(listOf(Color(0xFF8FDCC0), Color(0xFF2B7A66)))
    }
    Box(modifier.background(brush), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val s = size.minDimension / 24f
            when (kind) {
                "folder" -> {
                    drawRoundRect(Color.White, Offset(5f * s, 8.2f * s), Size(14f * s, 9.8f * s), CornerRadius(1.7f * s))
                    drawRoundRect(Color.White, Offset(5f * s, 6.5f * s), Size(6.4f * s, 3.6f * s), CornerRadius(1.2f * s))
                }
                "apple", "xiami" -> {
                    drawCircle(Color.White, radius = 2.5f * s, center = Offset(9.5f * s, 16.4f * s))
                    drawLine(Color.White, Offset(11.8f * s, 16f * s), Offset(11.8f * s, 6.8f * s), strokeWidth = 2f * s)
                    drawLine(Color.White, Offset(11.4f * s, 7.2f * s), Offset(16.8f * s, 5.8f * s), strokeWidth = 2.2f * s)
                }
            }
        }
    }
}

private fun isKnownServerBrand(key: String): Boolean = key.trim().lowercase() in setOf(
    "navidrome", "gonic", "airsonic", "airsonic-advanced", "funkwhale", "jellyfin", "emby", "subsonic",
)

/** 服务器软件的徽标，认不出的用 Subsonic 的。 */
private fun serverIcon(brand: String): Int = when (brand) {
    "navidrome" -> R.drawable.server_navidrome
    "gonic" -> R.drawable.server_gonic
    "airsonic", "airsonic-advanced" -> R.drawable.server_airsonic
    "funkwhale" -> R.drawable.server_funkwhale
    "jellyfin" -> R.drawable.server_jellyfin
    "emby" -> R.drawable.server_emby
    else -> R.drawable.server_subsonic
}

/** 用户换上的角标图：在后台解码、缩到够用的大小，最多记 2 MB。 */
private val badges = object : LruCache<String, ImageBitmap>(2 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}
private fun decodeBadge(data: String): ImageBitmap? = try {
    val bytes = Base64.decode(data.substringAfter(','), Base64.DEFAULT)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    // 角标最大画到几十个点，缩到边长不小于 96 像素就够
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= 96 && bounds.outHeight / (sample * 2) >= 96) sample *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
} catch (e: Exception) { null }

@Composable
private fun ServerMark(source: String, modifier: Modifier, brand: String = "") {
    val mark = tvServers[source]
    val data = mark?.badge?.takeIf { it.startsWith("data:image/") }
    var custom by remember(data) { mutableStateOf(data?.let { badges.get(it) }) }
    LaunchedEffect(data) {
        if (data != null && custom == null) custom = withContext(Dispatchers.IO) { decodeBadge(data) }?.also { badges.put(data, it) }
    }
    val shown = custom
    val resolvedBrand = brand.ifBlank { mark?.brand.orEmpty() }.lowercase()
    if (shown != null) Image(shown, null, modifier, contentScale = ContentScale.Crop)
    else Image(painterResource(serverIcon(resolvedBrand)), null, modifier.background(Color.White).padding(1.dp), contentScale = ContentScale.Fit)
}

/**
 * 来源图标：内置平台画它自己的；Subsonic 服务器上的歌画原始平台，右下角叠服务器角标；
 * 曲库媒体服务器（Navidrome/Jellyfin/Emby 等）画对应服务器徽标。
 * 角标画在图标外框之内（外框比图标大一圈），列表、焦点框都裁不到它。
 */
@Composable
internal fun SourceIcon(source: String, origin: String, size: Dp, modifier: Modifier = Modifier, brand: String = "") {
    val normSource = source.trim().lowercase()
    val up = resolveOrigin(origin)
    val mainKey = up ?: normSource
    val mainRes = platformIcon(mainKey)
    val mainTile = if (mainRes == null && isBuiltInTile(mainKey)) mainKey else null
    val hasMain = mainRes != null || mainTile != null
    val subsonicServer = isServer(normSource)
    val libraryServer = normSource == "server" || isKnownServerBrand(normSource)
    val corner = size * .52f
    Box(modifier.size(size + if (subsonicServer && hasMain) corner * .3f else 0.dp)) {
        val shape = RoundedCornerShape(size * .24f)
        when {
            mainRes != null -> Image(painterResource(mainRes), null, Modifier.size(size).clip(shape), contentScale = ContentScale.Crop)
            mainTile != null -> BuiltInTile(mainTile, Modifier.size(size).clip(shape))
            subsonicServer -> ServerMark(source, Modifier.size(size).clip(shape), brand = brand)
            libraryServer -> ServerMark("", Modifier.size(size).clip(shape), brand = brand.ifBlank { normSource })
            else -> Box(Modifier.size(size).clip(shape).background(Teal.copy(alpha = .3f)))
        }
        if (subsonicServer && hasMain) ServerMark(source, Modifier.align(Alignment.BottomEnd).size(corner).clip(CircleShape)
            .border(1.dp, Color(0xFF16222B), CircleShape), brand = brand)
    }
}

/** 图标加名字，列表右侧、播放页歌手那一行用。 */
@Composable
internal fun SourceTag(
    source: String,
    origin: String,
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
    text: TextUnit = 12.sp,
    color: Color = Muted,
    brand: String = "",
    label: String = "",
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        SourceIcon(source, origin, size, brand = brand)
        FitText(label.ifBlank { tvSourceName(source, origin) }, color = color, fontSize = text)
    }
}

/** 列表右侧那一格：在线歌的来源图标加名字。 */
@Composable
internal fun TrackOrigin(t: NasTrack, modifier: Modifier = Modifier) {
    if (t.id <= 0 && !t.byName && t.source.isNotBlank()) SourceTag(t.source, t.origin, modifier)
}
