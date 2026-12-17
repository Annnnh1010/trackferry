package com.trackferry.nativeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.trackferry.nativeapp.design.spec
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.trackferry.nativeapp.BuildConfig
import com.trackferry.nativeapp.core.sourceTracks
import com.trackferry.nativeapp.core.totalArtists
import com.trackferry.nativeapp.core.totalTracks
import com.trackferry.nativeapp.core.SourceCatalog
import com.trackferry.nativeapp.R
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.network.AdminApiHelper
import com.trackferry.nativeapp.network.ClientApiService
import org.json.JSONArray
import org.json.JSONObject
import com.trackferry.nativeapp.core.TfCoreBridge
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.GlassBottomSheet
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.SvgPathIcon
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfSlider
import com.trackferry.nativeapp.design.TfSwitch
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.rememberIosFlingBehavior
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.model.DiscoveredServer
import com.trackferry.nativeapp.model.OutputKind
import com.trackferry.nativeapp.model.PerformanceTier
import com.trackferry.nativeapp.model.RouteStatus
import com.trackferry.nativeapp.model.SandboxSimulationState
import com.trackferry.nativeapp.model.ServerConfig
import com.trackferry.nativeapp.stage.CoverArtwork
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

private val subPageBottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + 38.dp

@Composable
private fun SourceBadgeIcon(
    sourceKey: String,
    size: Dp = 28.dp,
    cornerRadius: Dp = DesignTokens.Layout.trackCoverRadiusDp,
    modifier: Modifier = Modifier,
) {
    com.trackferry.nativeapp.ui.SourceBadgeIcon(
        source = sourceKey,
        size = size,
        modifier = modifier.clip(RoundedCornerShape(cornerRadius)),
    )
}

// ═════════════════════════════════════════════════════════════════════════════
// 子页通用组件：顶层弹窗包装器 & 正版音源图标
// ═════════════════════════════════════════════════════════════════════════════

@Composable
private fun SubPageGlassDialogSheet(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        GlassBottomSheet(
            visible = true,
            title = title,
            subtitle = subtitle,
            onDismiss = onDismiss,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                content = content,
            )
        }
    }
}

private fun defaultArtworkFor(seed: Int): ArtworkPalette = when (seed % 4) {
    0 -> ArtworkPalette(Color(0xFF4F7B82), Color(0xFF28464E), Color(0xFFD8B898), 0)
    1 -> ArtworkPalette(Color(0xFF6E7D6A), Color(0xFF324034), Color(0xFFE6C89E), 1)
    2 -> ArtworkPalette(Color(0xFF6B657E), Color(0xFF2C2A3B), Color(0xFFF0C6A8), 2)
    else -> ArtworkPalette(Color(0xFF4C687A), Color(0xFF1F3442), Color(0xFF9ED4D6), 3)
}

/** Canvas 绘制圆柱形小爱音箱机身（带顶部光环：接管琥珀金、观察青蓝、关闭暗灰） */
@Composable
internal fun SpeakerBodyIcon(
    mode: String,
    listening: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val rx = w * 0.39f
        val ry = h * 0.088f
        val cx = w * 0.5f
        val topY = h * 0.16f
        val botY = h * 0.86f

        // 底部投影（对齐 Speaker.tsx:156）
        drawOval(
            color = Color.Black.copy(alpha = 0.42f),
            topLeft = Offset(cx - rx * 1.02f, botY - ry * 0.35f),
            size = Size(rx * 2.04f, ry * 1.45f),
        )

        // 圆柱主体深黑金属渐变（对齐 Speaker.tsx:153, 157）
        val bodyPath = Path().apply {
            moveTo(cx - rx, topY)
            lineTo(cx - rx, botY)
            cubicTo(cx - rx, botY + ry * 1.25f, cx + rx, botY + ry * 1.25f, cx + rx, botY)
            lineTo(cx + rx, topY)
            close()
        }
        drawPath(
            path = bodyPath,
            brush = Brush.horizontalGradient(
                0f to Color(0xFF0B0E11),
                0.28f to Color(0xFF4A535B),
                0.55f to Color(0xFF262C32),
                1f to Color(0xFF07090B),
                startX = cx - rx,
                endX = cx + rx,
            ),
        )

        // 45° 斜向蜂窝网孔点阵（对齐 Speaker.tsx:154, 158）
        val meshTop = topY + ry * 1.1f
        val meshBot = botY + ry * 0.55f
        val step = (w * 0.072f).coerceAtLeast(2.2f)
        val dotR = step * 0.24f
        var row = 0
        var y = meshTop
        while (y < meshBot) {
            val offsetX = if (row % 2 == 0) 0f else step * 0.5f
            var x = (cx - rx) + step * 0.45f + offsetX
            while (x < cx + rx - step * 0.35f) {
                drawCircle(
                    color = Color.Black.copy(alpha = 0.45f),
                    radius = dotR,
                    center = Offset(x, y),
                )
                x += step
            }
            y += step * 0.88f
            row++
        }

        // 顶盖深黑椭圆（对齐 Speaker.tsx:159）
        drawOval(
            color = Color(0xFF15191D),
            topLeft = Offset(cx - rx, topY - ry),
            size = Size(rx * 2f, ry * 2f),
        )

        // 顶部状态光环（对齐 Speaker.tsx:160）
        val ringColor = when (mode) {
            "takeover" -> if (listening) palette.stone else palette.stone.copy(alpha = 0.55f)
            "observe" -> if (listening) palette.teal else palette.teal.copy(alpha = 0.5f)
            else -> Color(0xFF4B555D)
        }
        drawOval(
            color = ringColor,
            topLeft = Offset(cx - rx * 0.78f, topY - ry * 0.72f),
            size = Size(rx * 1.56f, ry * 1.44f),
            style = Stroke(width = 2.2.dp.toPx()),
        )
    }
}

// ═════════════════════════════════════════════════════════════════════════════
// 2. 电视和投放子页 (TVSubPage —— 1:1 复刻 TVDevices.tsx + CastDevices.tsx)
// ═════════════════════════════════════════════════════════════════════════════

private data class TvDeviceItem(
    val id: String,
    val name: String,
    val online: Boolean,
)

private data class CastDeviceItem(
    val id: String,
    val name: String,
    val kind: String, // "DLNA" | "Chromecast"
    val model: String,
    val on: Boolean,
    val online: Boolean,
    val present: Boolean,
)

@Composable
fun TVSubPage(onBack: () -> Unit) {
    val palette = LocalPalette.current
    val ctx = LocalContext.current
    val app = ctx.applicationContext as? TrackFerryApp
    val scope = rememberCoroutineScope()
    val isLive = AdminApiHelper.rememberIsLive(app)
    val currentMe by (app?.currentMe?.collectAsState()
        ?: remember { mutableStateOf(com.trackferry.nativeapp.model.ClientMeInfo()) })
    val canSettings = currentMe.canSettings

    val tvs = remember {
        demoSeed(app) { listOf(
            TvDeviceItem("tv_living", "客厅电视", true),
            TvDeviceItem("tv_bed", "卧室投影仪", false),
        ) }
    }
    val castDevices = remember {
        demoSeed(app) { listOf(
            CastDeviceItem("cast_1", "客厅回音壁", "DLNA", "Sonos Beam", on = true, online = true, present = true),
            CastDeviceItem("cast_2", "书房显示器", "Chromecast", "Google TV", on = false, online = false, present = true),
        ) }
    }

    var showPairSheet by remember { mutableStateOf(false) }
    var editingTv by remember { mutableStateOf<TvDeviceItem?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var localCastNote by remember { mutableStateOf<String?>(null) }

    fun applyTvDevicesJson(root: JSONObject, onlineIds: Set<String> = emptySet()) {
        val arr = root.optJSONArray("tvs")
            ?: root.optJSONArray("devices")
            ?: root.optJSONArray("items")
            ?: return
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                if (id.isBlank()) continue
                val online = obj.optBoolean("online", false) || id in onlineIds
                add(TvDeviceItem(id = id, name = obj.optString("name", id), online = online))
            }
        }
        tvs.clear()
        tvs.addAll(parsed)
    }

    fun applyCastDevicesJson(root: JSONObject) {
        val err = root.optString("error")
        if (err.isNotBlank()) localCastNote = err
        val arr = root.optJSONArray("devices") ?: root.optJSONArray("items") ?: return
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                if (id.isBlank()) continue
                add(
                    CastDeviceItem(
                        id = id,
                        name = obj.optString("name", id),
                        kind = obj.optString("kind", "DLNA").uppercase(),
                        model = obj.optString("model", ""),
                        on = obj.optBoolean("on", obj.optBoolean("enabled", false)),
                        online = obj.optBoolean("online", false),
                        present = obj.optBoolean("present", true),
                    ),
                )
            }
        }
        castDevices.clear()
        castDevices.addAll(parsed)
    }

    LaunchedEffect(app, isLive) {
        if (!isLive) return@LaunchedEffect
        AdminApiHelper.requestJson(app, "GET", "/api/client/v1/outputs")
            .onSuccess { applyTvDevicesJson(it) }
        AdminApiHelper.requestJson(app, "GET", "/api/cast")
            .onSuccess { applyCastDevicesJson(it) }
            .onFailure { err ->
                castDevices.clear()
                localCastNote = err.message ?: "投放服务未启用"
            }
    }

    LazyColumn(
        flingBehavior = rememberIosFlingBehavior(),
        contentPadding = PaddingValues(
            start = DesignTokens.Layout.gutterDp,
            end = DesignTokens.Layout.gutterDp,
            top = DesignTokens.Layout.trackCoverRadiusDp,
            bottom = subPageBottomClearance + navBarBottom(),
        ),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        item {
            GlassBackPill(label = "更多", onClick = onBack)
        }

        // ── 电视区块 ──
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "电视",
                    color = palette.inkBright,
                    fontSize = 32.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (canSettings) Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.stone)
                        .clickable {
                            app?.haptics?.lightTick()
                            showPairSheet = true
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        text = "配对电视",
                        color = palette.inkOnStone,
                        fontSize = DesignTokens.TypeSize.caption,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        item {
            if (tvs.isEmpty()) {
                Text(
                    text = "打开电视上的 TrackFerry，选择服务器后输入屏幕上的配对码。",
                    color = palette.ink2,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    tvs.forEachIndexed { idx, tv ->
                        if (idx > 0) {
                            Box(Modifier.fillMaxWidth().height(0.5.dp).background(palette.lineSoft))
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SvgPathIcon(
                                pathData = "M3 5h18v12H3zM8 20h8",
                                tint = palette.ink2,
                                size = DesignTokens.Layout.chipRadiusDp,
                            )
                            Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tv.name,
                                    color = palette.inkBright,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = if (tv.online) "在线" else "离线",
                                    color = if (tv.online) palette.ok else palette.ink3,
                                    fontSize = DesignTokens.TypeSize.micro,
                                )
                            }
                            if (canSettings) Text(
                                text = "重命名",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                    .clickable {
                                        app?.haptics?.lightTick()
                                        editingTv = tv
                                    }
                                    .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = 6.dp),
                            )
                            if (canSettings) Text(
                                text = "解除配对",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.caption,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                    .clickable {
                                        app?.haptics?.lightTick()
                                        tvs.removeAll { it.id == tv.id }
                                        if (AdminApiHelper.isLive(app)) {
                                            scope.launch {
                                                AdminApiHelper.requestJson(app, "DELETE", "/api/tv/devices/${tv.id}")
                                            }
                                        }
                                    }
                                    .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }

        // ── 投放区块 ──
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "投放",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.titleHero,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (scanning) "正在搜索…" else "重新搜索",
                        color = if (scanning) palette.ink3 else palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                            .clickable(enabled = canSettings && !scanning) {
                                app?.haptics?.lightTick()
                                scanning = true
                                scope.launch {
                                    if (AdminApiHelper.isLive(app)) {
                                        AdminApiHelper.requestJson(app, "POST", "/api/cast/scan")
                                            .onSuccess { applyCastDevicesJson(it) }
                                    } else {
                                        delay(1100L)
                                    }
                                    scanning = false
                                }
                            }
                            .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                    )
                }
                Text(
                    text = "打开的设备会出现在「播放到」和「切换输出」里，由服务器直接控制，手机关了也照样放。",
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.caption,
                    lineHeight = 19.sp,
                )

                // DLNA / Chromecast 设备列表
                Column(modifier = Modifier.fillMaxWidth()) {
                    castDevices.forEachIndexed { idx, dev ->
                        if (idx > 0) {
                            Box(Modifier.fillMaxWidth().height(0.5.dp).background(palette.lineSoft))
                        }
                        val stateLabel = when {
                            dev.on && dev.online -> "在线"
                            dev.on && dev.present -> "连接中"
                            dev.on -> "不在网络上"
                            dev.present -> "未打开"
                            else -> ""
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = DesignTokens.Layout.dockBottomMarginDp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TfVectorIcon(icon = TfIcon.Cast, tint = palette.ink2, size = 21.dp)
                            Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = dev.name,
                                    color = palette.inkBright,
                                    fontSize = DesignTokens.TypeSize.body,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = listOf(dev.kind, dev.model, stateLabel).filter { it.isNotBlank() }.joinToString(" · "),
                                    color = if (dev.on && dev.online) palette.ok else palette.ink3,
                                    fontSize = DesignTokens.TypeSize.micro,
                                )
                            }
                            TfSwitch(
                                checked = dev.on,
                                enabled = canSettings,
                                onCheckedChange = { checked ->
                                    val i = castDevices.indexOfFirst { it.id == dev.id }
                                    if (i >= 0) {
                                        castDevices[i] = dev.copy(on = checked, online = checked)
                                    }
                                    if (AdminApiHelper.isLive(app)) {
                                        scope.launch {
                                            AdminApiHelper.requestJson(
                                                app,
                                                "PUT",
                                                "/api/cast/${dev.id}",
                                                JSONObject().put("on", checked),
                                            ).onSuccess { listing ->
                                                applyCastDevicesJson(listing)
                                            }.onFailure { err ->
                                                val ri = castDevices.indexOfFirst { it.id == dev.id }
                                                if (ri >= 0) castDevices[ri] = dev
                                                localCastNote = err.message ?: "切换投放设备失败"
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }

                Box(Modifier.fillMaxWidth().height(0.5.dp).background(palette.lineSoft))

                // 从这台设备投放
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = DesignTokens.Layout.dockCapsulePaddingDp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "从这台设备投放",
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.body,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "用浏览器自带的 AirPlay 或 Cast，把本机正在放的声音送出去。",
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                            lineHeight = 18.sp,
                        )
                    }
                    Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                    Text(
                        text = "选择设备",
                        color = palette.ink,
                        fontSize = DesignTokens.TypeSize.caption,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                            .clickable {
                                app?.haptics?.lightTick()
                                localCastNote = "正在查找同一局域网内支持 Cast 的音频设备…"
                            }
                            .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
                    )
                }
                if (!localCastNote.isNullOrBlank()) {
                    Text(localCastNote.orEmpty(), color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                }
            }
        }
    }

    // 6 位配对码弹窗
    if (showPairSheet) {
        var pairCode by remember { mutableStateOf("") }
        var pairError by remember { mutableStateOf<String?>(null) }

        SubPageGlassDialogSheet(
            title = "配对电视",
            subtitle = "打开电视上的 TrackFerry，输入屏幕上显示的 6 位配对码",
            onDismiss = { showPairSheet = false },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.elevated.copy(alpha = 0.78f))
                        .border(0.7.dp, palette.lineSoft, RoundedCornerShape(14.dp))
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    if (pairCode.isEmpty()) {
                        Text("输入 6 位数字配对码", color = palette.ink3, fontSize = 16.sp)
                    }
                    BasicTextField(
                        value = pairCode,
                        onValueChange = { v ->
                            pairCode = v.filter { it.isDigit() }.take(6)
                            pairError = null
                        },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.titleHero,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 6.sp,
                        ),
                        cursorBrush = SolidColor(palette.stone),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (!pairError.isNullOrBlank()) {
                    Text(pairError.orEmpty(), color = palette.bad, fontSize = DesignTokens.TypeSize.micro)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Layout.chipHeightDp)
                        .clip(RoundedCornerShape(DesignTokens.Layout.chipRadiusDp))
                        .background(if (pairCode.length == 6) palette.stone else palette.stone.copy(alpha = 0.35f))
                        .clickable(enabled = pairCode.length == 6) {
                            if (!AdminApiHelper.isLive(app)) {
                                tvs.add(
                                    0,
                                    TvDeviceItem(
                                        id = "tv_${System.currentTimeMillis()}",
                                        name = "客厅电视 ${pairCode.takeLast(2)}",
                                        online = true,
                                    ),
                                )
                                showPairSheet = false
                            } else {
                                scope.launch {
                                    AdminApiHelper.requestJson(
                                        app,
                                        "POST",
                                        "/api/tv/devices",
                                        JSONObject().put("code", pairCode),
                                    ).onSuccess {
                                        val onlineIds = mutableSetOf<String>()
                                        AdminApiHelper.requestJson(app, "GET", "/api/tv/outputs").onSuccess { outRoot ->
                                            val arr = outRoot.optJSONArray("devices") ?: return@onSuccess
                                            for (i in 0 until arr.length()) {
                                                val o = arr.optJSONObject(i) ?: continue
                                                if (o.optBoolean("online", false)) {
                                                    o.optString("id").takeIf { it.isNotBlank() }?.let(onlineIds::add)
                                                }
                                            }
                                        }
                                        AdminApiHelper.requestJson(app, "GET", "/api/tv/devices")
                                            .onSuccess { applyTvDevicesJson(it, onlineIds) }
                                        showPairSheet = false
                                    }.onFailure { err ->
                                        pairError = err.message ?: "配对码无效或已过期"
                                    }
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("确认配对", color = palette.inkOnStone, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    // 重命名电视弹窗（1:1 复刻 TVDevices.tsx:63-69）
    val tvToEdit = editingTv
    if (tvToEdit != null) {
        var draftName by remember(tvToEdit.id) { mutableStateOf(tvToEdit.name) }
        SubPageGlassDialogSheet(
            title = "电视名称",
            onDismiss = { editingTv = null },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.elevated.copy(alpha = 0.78f))
                        .border(0.7.dp, palette.lineSoft, RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    if (draftName.isEmpty()) {
                        Text("例如 客厅电视", color = palette.ink3, fontSize = DesignTokens.TypeSize.body)
                    }
                    BasicTextField(
                        value = draftName,
                        onValueChange = { draftName = it.take(20) },
                        singleLine = true,
                        textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                        cursorBrush = SolidColor(palette.stone),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Layout.chipHeightDp)
                        .clip(RoundedCornerShape(DesignTokens.Layout.chipRadiusDp))
                        .background(if (draftName.trim().isNotEmpty()) palette.stone else palette.stone.copy(alpha = 0.35f))
                        .clickable(enabled = draftName.trim().isNotEmpty()) {
                            val nextName = draftName.trim()
                            val idx = tvs.indexOfFirst { it.id == tvToEdit.id }
                            if (idx >= 0) tvs[idx] = tvToEdit.copy(name = nextName)
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(
                                        app,
                                        "PUT",
                                        "/api/tv/devices/${tvToEdit.id}",
                                        JSONObject().put("name", nextName),
                                    )
                                }
                            }
                            editingTv = null
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("保存", color = palette.inkOnStone, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

// ═════════════════════════════════════════════════════════════════════════════
// 3. 怎么说子页 (SaySubPage —— 1:1 复刻 Say.tsx + step_24_shot_1 + step_26_shot_1)
// ═════════════════════════════════════════════════════════════════════════════

private data class SayPart(val text: String, val role: String? = null)
private data class SaySongRef(val title: String, val artist: String, val artwork: ArtworkPalette, val coverUrl: String? = null)
private data class SayWay(
    val key: String,
    val name: String,
    val parts: List<SayPart>,
    val note: String,
    val pic: SaySongRef?,
    val routeResult: String,
)
private data class SayExampleItem(val say: String, val then: String, val kind: String, val isNo: Boolean = false)
private data class SayCutScenario(val key: String, val say: String, val who: String, val after: String, val then: String)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SaySubPage(onBack: () -> Unit) {
    val palette = LocalPalette.current
    val app = LocalContext.current.applicationContext as? TrackFerryApp
    val sayScope = rememberCoroutineScope()
    val sayIsLive = AdminApiHelper.rememberIsLive(app)
    val libraryState = app?.repository?.library?.collectAsState()

    // 从服务端 GET /api/intent 拉取完整指南（对齐 Say.tsx:285 api.guide()），不显示多余顶栏文案
    var guideVerbs by remember { mutableStateOf(listOf("播放", "放一首", "我想听", "来一首", "帮我放", "唱一首")) }
    var guidePolite by remember { mutableStateOf(listOf("请", "帮我", "", "小爱，", "麻烦", "")) }
    var guideTails by remember { mutableStateOf(listOf("吧", "", "可以吗", "谢谢", "", "好吗")) }
    var guideExamples by remember { mutableStateOf<List<SayExampleItem>>(emptyList()) }
    var guideControls by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var guideNotMusic by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(app, sayIsLive) {
        if (!sayIsLive || app == null) return@LaunchedEffect
        AdminApiHelper.requestJson(app, "GET", "/api/intent").onSuccess { root ->
            fun strList(key: String): List<String> {
                val arr = root.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            }
            val v = strList("verbs")
            if (v.isNotEmpty()) guideVerbs = v
            val p = strList("polite")
            if (p.isNotEmpty()) guidePolite = p
            val tl = strList("tails")
            if (tl.isNotEmpty()) guideTails = tl
            val nm = strList("not_music")
            if (nm.isNotEmpty()) guideNotMusic = nm
            root.optJSONObject("controls")?.let { ctlObj ->
                val map = linkedMapOf<String, List<String>>()
                listOf("pause", "resume", "stop", "previous", "next").forEach { k ->
                    val arr = ctlObj.optJSONArray(k) ?: return@forEach
                    val ws = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                    if (ws.isNotEmpty()) map[k] = ws
                }
                if (map.isNotEmpty()) guideControls = map
            }
            val parsedEx = buildList {
                fun readEx(key: String, isNo: Boolean) {
                    val arr = root.optJSONArray(key) ?: return
                    for (idx in 0 until arr.length()) {
                        val o = arr.optJSONObject(idx) ?: continue
                        val say = o.optString("say")
                        if (say.isBlank()) continue
                        val rawKind = o.optString("kind")
                        val groupKey = when {
                            isNo -> "no"
                            rawKind == "artist" || rawKind == "random" -> "more"
                            rawKind == "version" -> "version"
                            rawKind == "list" -> "list"
                            rawKind == "favorite" -> "favorite"
                            else -> "song"
                        }
                        add(SayExampleItem(say = say, then = o.optString("then"), kind = groupKey, isNo = isNo))
                    }
                }
                readEx("yes", false)
                readEx("no", true)
            }
            if (parsedEx.isNotEmpty()) guideExamples = parsedEx
        }
    }

    val songs = remember(libraryState?.value) {
        val libTracks = libraryState?.value?.tracks.orEmpty().take(5)
        if (libTracks.isNotEmpty()) {
            libTracks.map { SaySongRef(it.title, it.artist, it.artwork, it.coverUrl) }
        } else {
            listOf(
                SaySongRef("灯塔", "雾港乐队", defaultArtworkFor(0)),
                SaySongRef("雨后蘑菇", "林间信号", defaultArtworkFor(1)),
                SaySongRef("夜航船", "青灯港", defaultArtworkFor(2)),
                SaySongRef("晴天", "周杰伦", defaultArtworkFor(3)),
            )
        }
    }

    val ways = remember(songs) {
        val a = songs[0]
        val b = songs.getOrElse(1) { a }
        val c = songs.getOrElse(2) { a }
        listOf(
            SayWay(
                key = "full",
                name = "歌手和歌名",
                parts = listOf(SayPart("播放", "口令"), SayPart(a.artist, "歌手"), SayPart("的"), SayPart(a.title, "歌名")),
                note = "最准的说法，同名歌也不会放错",
                pic = a,
                routeResult = "曲库会放 ${a.title}　${a.artist}",
            ),
            SayWay(
                key = "title",
                name = "只说歌名",
                parts = listOf(SayPart("我想听", "口令"), SayPart(b.title, "歌名")),
                note = "好几位歌手都唱过时，先放公认的原唱；想听另一版就带上歌手",
                pic = b,
                routeResult = "曲库会放 ${b.title}　${b.artist}",
            ),
            SayWay(
                key = "artist",
                name = "听一位歌手",
                parts = listOf(SayPart("播放", "口令"), SayPart(c.artist, "歌手"), SayPart("的歌")),
                note = "曲库里这位歌手的歌，随机一首接一首。想只放一首，在「设置 → 连续播放」里关掉",
                pic = c,
                routeResult = "曲库会放 ${c.title}　${c.artist}（随机连播）",
            ),
            SayWay(
                key = "any",
                name = "随便听听",
                parts = listOf(SayPart("随便放", "口令"), SayPart("一首歌")),
                note = "从曲库里随机挑一首。想一直放下去，在「设置 → 连续播放」里打开随机接着放",
                pic = null,
                routeResult = "曲库会放 ${a.title}　${a.artist}",
            ),
            SayWay(
                key = "list",
                name = "连着听",
                parts = listOf(SayPart("播放", "口令"), SayPart("我的收藏")),
                note = "连着放我的收藏；说“播放某某歌单”就播那个歌单",
                pic = null,
                routeResult = "曲库会放 我的收藏（共 ${songs.size} 首连播）",
            ),
            SayWay(
                key = "control",
                name = "播放控制",
                parts = listOf(SayPart("下一首", "口令")),
                note = "暂停、继续由小爱自己做；连播时的上一首、下一首由我们换；说“停止”，连播就结束",
                pic = null,
                routeResult = "交给小爱：播放控制",
            ),
        )
    }

    var selectedWayIdx by remember { mutableIntStateOf(0) }
    var holdAuto by remember { mutableStateOf(false) }
    var tryingWay by remember { mutableStateOf(false) }
    var shownResultKey by remember { mutableStateOf<String?>(null) }
    var shownResultText by remember { mutableStateOf<String?>(null) }
    var shownResultCover by remember { mutableStateOf<String?>(null) }
    var autoTabProgress by remember { mutableFloatStateOf(0f) }

    // 5.2s 自动轮播 + 底部进度线（对齐 Say.tsx:287-291 + app.css:541 .say-tabs .auto::after）
    LaunchedEffect(holdAuto, selectedWayIdx, ways.size) {
        autoTabProgress = 0f
        if (holdAuto || ways.isEmpty()) return@LaunchedEffect
        val totalMs = 5200L
        val stepMs = 40L
        var elapsed = 0L
        while (!holdAuto && elapsed < totalMs) {
            delay(stepMs)
            elapsed += stepMs
            autoTabProgress = (elapsed.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
        }
        if (!holdAuto) {
            selectedWayIdx = (selectedWayIdx + 1) % ways.size
        }
    }

    val activeWay = ways[selectedWayIdx.coerceIn(0, ways.lastIndex)]
    val showResult = shownResultKey == activeWay.key
    val displayPicCover = if (showResult && !shownResultCover.isNullOrBlank()) shownResultCover else activeWay.pic?.coverUrl

    // Talk 状态（非沙盒模式实调 POST /api/intent 获取真实 intent.Reading 口令解析结果）
    var talkInput by remember { mutableStateOf("") }
    var talkGroup by remember { mutableStateOf("song") }
    var remoteVerdict by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    LaunchedEffect(talkInput, app, sayIsLive) {
        val trimmed = talkInput.trim()
        if (trimmed.isEmpty() || !sayIsLive) {
            remoteVerdict = null
            return@LaunchedEffect
        }
        delay(220L)
        AdminApiHelper.requestJson(app, "POST", "/api/intent", JSONObject().put("text", trimmed))
            .onSuccess { obj ->
                val kind = obj.optString("kind")
                val title = obj.optString("title")
                val artist = obj.optString("artist")
                val control = obj.optString("control")
                val word = obj.optString("word")
                val why = obj.optString("why")
                val match = kind.isNotBlank() && kind != "none" && kind != "control"
                val explanation = when (why) {
                    "song" -> if (artist.isNotBlank()) "会找 $artist 的《$title》" else "会找《$title》"
                    "artist" -> "会随机播放 $artist 的歌"
                    "random" -> "会从曲库里随机放歌"
                    "version" -> if (artist.isNotBlank()) "会把当前歌曲换成 $artist 唱的版本" else "会给当前歌曲换一个版本"
                    "list", "playlist" -> "会连续播放歌单「${title.ifBlank { "收藏" }}」"
                    "favorite" -> "会把正在放的歌加入收藏"
                    "control" -> "播放控制（${control.ifBlank { "控制指令" }}），交给小爱自己处理"
                    "not_music" -> if (word.isNotBlank()) "不是点歌：包含「$word」，交给小爱处理" else "不是点歌，交给小爱处理"
                    "no_verb" -> "没有点歌动词，交给小爱处理"
                    "empty" -> ""
                    else -> if (match) "识别为点歌指令（$kind）" else "交给小爱处理"
                }
                if (explanation.isNotBlank()) remoteVerdict = match to explanation
            }
    }
    val talkVerdict = remoteVerdict ?: remember(talkInput) { evaluateSayVerdict(talkInput) }
    val defaultExamples = remember {
        listOf(
            SayExampleItem("播放周杰伦的晴天", "放周杰伦的《晴天》", "song"),
            SayExampleItem("我想听周杰伦唱的稻香", "放周杰伦的《稻香》", "song"),
            SayExampleItem("来一首后来", "放《后来》", "song"),
            SayExampleItem("小爱同学，放一首七里香吧", "称呼和语气词会去掉", "song"),
            SayExampleItem("播放林俊杰的歌", "林俊杰的歌随机一首接一首", "more"),
            SayExampleItem("随便放一首歌", "从曲库里随机挑一首", "more"),
            SayExampleItem("换个版本", "同一首歌，换另一位歌手唱的", "version"),
            SayExampleItem("放王菲的", "接着上一首，换成王菲唱的", "version"),
            SayExampleItem("播放我的收藏", "连着放你的收藏", "list"),
            SayExampleItem("播放深夜书房歌单", "连着放歌单“深夜书房”", "list"),
            SayExampleItem("收藏这首歌", "放歌时说：加入收藏", "favorite"),
            SayExampleItem("加入深夜书房歌单", "放歌时说：加入歌单“深夜书房”", "favorite"),
            SayExampleItem("今天天气怎么样", "不是点歌：有“天气”，交给小爱", "no", isNo = true),
            SayExampleItem("定个七点的闹钟", "不是点歌：有“闹钟”，交给小爱", "no", isNo = true),
            SayExampleItem("播放新闻", "不是点歌：有“新闻”，交给小爱", "no", isNo = true),
            SayExampleItem("暂停", "播放控制：暂停，小爱自己做", "no", isNo = true),
        )
    }
    val talkExamples = if (guideExamples.isNotEmpty()) guideExamples else defaultExamples

    // Over 状态
    val cutScenarios = remember {
        listOf(
            SayCutScenario("chat", "今天天气怎么样", "小爱回答", "same", "从断开的地方接着放"),
            SayCutScenario("fav", "收藏这首歌", "报一声结果", "same", "压住小爱的回答，报完结果歌接着放"),
            SayCutScenario("ver", "换个版本", "找另一位歌手", "next", "同一首歌，换人唱。也可以说“放某某的”"),
            SayCutScenario("song", "再点一首", "去找新歌", "next", "换成新的这首"),
            SayCutScenario("stop", "停止", "小爱停下", "stop", "安静下来，连播也结束。只想停一会儿就说“暂停”，用“继续播放”回来"),
            SayCutScenario("news", "播放新闻", "让给小爱", "out", "音箱归小爱"),
        )
    }
    var selectedCutKey by remember { mutableStateOf("chat") }
    val activeCut = cutScenarios.firstOrNull { it.key == selectedCutKey } ?: cutScenarios.first()

    // Openers 状态（优先用服务端 GET /api/intent 返回的真实词表）
    val verbs = guideVerbs
    val polites = guidePolite
    val tails = guideTails
    var selectedVerb by remember(verbs) { mutableStateOf(verbs.firstOrNull() ?: "播放") }

    // Kept 气泡轮换状态
    val keptShelves = remember {
        listOf(
            Triple("tell", "听人讲", listOf("播放新闻", "播放故事", "播放相声", "播放播客")),
            Triple("sleep", "哄睡", listOf("放一下雨声", "放一下海浪声", "放一下白噪音", "放点睡前音乐")),
            Triple("learn", "学东西", listOf("播放古诗", "播放课文", "播放英语")),
            Triple("watch", "看屏幕", listOf("我要看电影", "我要看动画片", "我要看视频")),
            Triple("ask", "问和提醒", listOf("今天天气怎么样", "定个七点的闹钟")),
        )
    }
    val keptIndices = remember { mutableStateMapOf<String, Int>() }
    var tapHint by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        flingBehavior = rememberIosFlingBehavior(),
        contentPadding = PaddingValues(
            start = DesignTokens.Layout.gutterDp,
            end = DesignTokens.Layout.gutterDp,
            top = DesignTokens.Layout.trackCoverRadiusDp,
            bottom = subPageBottomClearance + navBarBottom(),
        ),
        verticalArrangement = Arrangement.spacedBy(26.dp),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        item {
            GlassBackPill(label = "更多", onClick = onBack)
        }

        // ── 1. 首屏舞台 (say-scene, 1:1 复刻 Say.tsx:332-349 + app.css:537-541, 708) ──
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 居中大封面（188dp 无外白框，无压字倒影）；无图时显示正版 fish_idle
                if (activeWay.pic != null) {
                    CoverArtwork(
                        artwork = activeWay.pic.artwork,
                        size = DesignTokens.Layout.playerCoverDp * 2 + DesignTokens.Layout.sheetHandleWidthDp,
                        cornerRadius = DesignTokens.Layout.playerCoverRadiusDp,
                        coverUrl = displayPicCover,
                    )
                } else {
                    Box(
                        modifier = Modifier.size(DesignTokens.Layout.playerCoverDp * 2 + DesignTokens.Layout.sheetHandleWidthDp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(R.drawable.fish_idle),
                            contentDescription = "小鱼",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.dockHeightDp),
                        )
                    }
                }

                Spacer(Modifier.height(DesignTokens.Layout.controlSecondaryIconDp))

                // 居中「小爱同学」
                Text(
                    text = "小爱同学",
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.body,
                )

                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))

                // 超大号口令句（干净直铺，不再有糊字倒影），每个带 role 的词下方细线 + 标签
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        activeWay.parts.forEach { part ->
                            Column(
                                horizontalAlignment = Alignment.Start,
                                modifier = Modifier.padding(horizontal = DesignTokens.Layout.dockCapsulePaddingDp / 2),
                            ) {
                                Text(
                                    text = part.text,
                                    color = palette.inkBright,
                                    fontSize = DesignTokens.TypeSize.displayLarge,
                                    lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                                    fontWeight = FontWeight(480),
                                )
                                if (part.role != null) {
                                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                    Box(
                                        modifier = Modifier
                                            .width(DesignTokens.Layout.nowBarCoverSizeDp)
                                            .height(DesignTokens.Glass.borderWidth * 1.8f)
                                            .background(palette.ink3),
                                    )
                                    Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                                    Text(
                                        text = part.role,
                                        color = palette.ink3,
                                        fontSize = DesignTokens.TypeSize.caption,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(DesignTokens.Layout.gutterDp))

                    // 居中说明文字（点击「看看会放什么」后即时调 POST /api/route/try 展示真实结果）
                    Text(
                        text = if (showResult) (shownResultText ?: activeWay.routeResult) else activeWay.note,
                        color = if (showResult) palette.inkBright else palette.ink2,
                        fontSize = DesignTokens.TypeSize.body,
                        lineHeight = DesignTokens.TypeSize.bodyLineHeight,
                        fontWeight = if (showResult) FontWeight.Medium else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = DesignTokens.Layout.dockBottomMarginDp),
                    )

                    Spacer(Modifier.height(DesignTokens.Layout.gutterDp))

                    // 「看看会放什么」标准 .btn + 「不会出声」灰色小字（对齐 Say.tsx:343）
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                    ) {
                        Box(
                            modifier = Modifier
                                .heightIn(min = DesignTokens.Layout.chipHeightDp)
                                .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2))
                                .background(palette.ink.copy(alpha = if (palette.isDark) 0.15f else 0.10f))
                                .clickable(enabled = !tryingWay) {
                                    app?.haptics?.lightTick()
                                    holdAuto = true
                                    val saidText = activeWay.parts.joinToString("") { it.text }
                                    if (sayIsLive && app != null) {
                                        tryingWay = true
                                        sayScope.launch {
                                            AdminApiHelper.requestJson(app, "POST", "/api/route/try", JSONObject().put("text", saidText))
                                                .onSuccess { res ->
                                                    val route = res.optJSONObject("route") ?: res
                                                    val decision = route.optString("decision")
                                                    val src = route.optString("source").ifBlank { "library" }
                                                    val origin = route.optString("origin")
                                                    val title = route.optString("title")
                                                    val artist = route.optString("artist")
                                                    val cov = route.optString("cover")
                                                    val baseUrl = app.activeBaseUrl()
                                                    shownResultKey = activeWay.key
                                                    shownResultCover = if (cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null
                                                    shownResultText = if (decision == "native") {
                                                        "交给小爱：${route.optString("reason").ifBlank { "由小爱原声处理" }}"
                                                    } else {
                                                        val label = SourceCatalog.sourceDisplayName(src, origin)
                                                        "${label}会放 $title　$artist".trim()
                                                    }
                                                }
                                                .onFailure { err ->
                                                    shownResultKey = activeWay.key
                                                    shownResultText = err.message ?: activeWay.routeResult
                                                }
                                            tryingWay = false
                                        }
                                    } else {
                                        shownResultKey = activeWay.key
                                        shownResultText = activeWay.routeResult
                                    }
                                }
                                .padding(horizontal = DesignTokens.Layout.chipRadiusDp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (tryingWay) "正在找…" else "看看会放什么",
                                color = palette.ink,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight(520),
                            )
                        }
                        Text(
                            text = "不会出声",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.body,
                        )
                    }
                }

                Spacer(Modifier.height(DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.trackCoverRadiusDp))

                // 横向 6 个说法 Tab（底划线 + 自动轮播 5.2s 金色进度条，对齐 app.css:541, 708）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.chipRadiusDp),
                ) {
                    ways.forEachIndexed { idx, w ->
                        val selected = idx == selectedWayIdx
                        Column(
                            horizontalAlignment = Alignment.Start,
                            modifier = Modifier
                                .clickable {
                                    app?.haptics?.lightTick()
                                    holdAuto = true
                                    selectedWayIdx = idx
                                }
                                .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            Text(
                                text = w.name,
                                color = if (selected) palette.ink else palette.ink2,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            )
                            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                            Box(
                                modifier = Modifier
                                    .width(DesignTokens.Layout.nowBarCoverSizeDp + DesignTokens.Layout.playerCoverRadiusDp)
                                    .height(DesignTokens.Glass.borderWidth * 2.4f)
                                    .background(if (selected) palette.ink.copy(alpha = 0.25f) else Color.Transparent),
                            ) {
                                if (selected) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .fillMaxWidth(if (holdAuto) 1f else autoTabProgress)
                                            .background(if (holdAuto) palette.ink else palette.stone),
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(DesignTokens.Layout.gutterDp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Glass.borderWidth)
                        .background(palette.line),
                )
            }
        }

        // ── 2. 现场试一句 (Talk, 1:1 复刻 step_26_shot_1.png) ──
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "小爱同学，",
                        color = palette.ink2,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (talkInput.isEmpty()) {
                            Text(
                                text = "写一句试试",
                                color = palette.ink3,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        BasicTextField(
                            value = talkInput,
                            onValueChange = { talkInput = it.take(100) },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = palette.inkBright,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            cursorBrush = SolidColor(palette.stone),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.5.dp).background(palette.inkBright.copy(alpha = 0.78f)))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (talkInput.isNotBlank() && !talkVerdict.first) {
                        SourceBadgeIcon("xiaomi", size = DesignTokens.Layout.gutterDp, cornerRadius = 5.dp)
                    }
                    Text(
                        text = talkVerdict.second,
                        color = when {
                            talkInput.isBlank() -> palette.ink2
                            talkVerdict.first -> if (palette.isDark) palette.stone else Color(0xFF3C7C86)
                            else -> palette.ink2
                        },
                        fontSize = 14.sp,
                    )
                }

                // 6 个例句分组 Tab
                val talkGroups = listOf(
                    "song" to "点一首",
                    "more" to "歌手、随便听",
                    "version" to "换版本",
                    "list" to "收藏和歌单连播",
                    "favorite" to "加收藏、加歌单",
                    "no" to "不算点歌",
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    talkGroups.forEach { (key, label) ->
                        val selected = talkGroup == key
                        Column(
                            modifier = Modifier.clickable {
                                app?.haptics?.lightTick()
                                talkGroup = key
                            },
                        ) {
                            Text(
                                text = label,
                                color = if (selected) palette.inkBright else palette.ink2,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Spacer(Modifier.height(5.dp))
                            Box(
                                modifier = Modifier
                                    .width(if (selected) 36.dp else 0.dp)
                                    .height(1.8.dp)
                                    .background(if (selected) palette.inkBright else Color.Transparent),
                            )
                        }
                    }
                }

                // 例句列表（点击填入输入框并判定）
                val filteredExamples = talkExamples.filter { it.kind == talkGroup }
                Column(modifier = Modifier.fillMaxWidth()) {
                    filteredExamples.forEachIndexed { idx, ex ->
                        if (idx > 0) {
                            Box(Modifier.fillMaxWidth().height(0.5.dp).background(palette.lineSoft))
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    app?.haptics?.lightTick()
                                    talkInput = ex.say
                                }
                                .padding(vertical = 13.dp),
                        ) {
                            Text(
                                text = ex.say,
                                color = palette.inkBright,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (ex.isNo) {
                                    SourceBadgeIcon("xiaomi", size = 15.dp, cornerRadius = DesignTokens.Layout.dockCapsulePaddingDp)
                                }
                                Text(
                                    text = ex.then,
                                    color = palette.ink2,
                                    fontSize = DesignTokens.TypeSize.caption,
                                )
                            }
                        }
                    }
                }
            }
        }

        // ── 3. 放歌时开口 (Over —— 含 Canvas 80 根动态声波条) ──
        item {
            val songA = songs[0]
            val songB = songs.getOrElse(1) { SaySongRef("稻香", "周杰伦", defaultArtworkFor(2)) }
            val nextSong = if (activeCut.key == "ver") songA.copy(artist = songB.artist, artwork = songB.artwork) else songB

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                Text("放歌时开口", color = palette.inkBright, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

                // 6 个插话 Tab（极简下划线风格，对齐 PWA .over-says）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                ) {
                    cutScenarios.forEach { sc ->
                        val selected = sc.key == activeCut.key
                        Column(
                            modifier = Modifier.clickable {
                                app?.haptics?.lightTick()
                                selectedCutKey = sc.key
                            },
                        ) {
                            Text(
                                text = sc.say,
                                color = if (selected) palette.inkBright else palette.ink2,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                            Box(
                                modifier = Modifier
                                    .width(if (selected) DesignTokens.Layout.nowBarCoverSizeDp else 0.dp)
                                    .height(2.dp)
                                    .background(if (selected) palette.inkBright else Color.Transparent),
                            )
                        }
                    }
                }

                // 声波场景直接铺在背景上，不套大卡片外框
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    // 顶部：原歌 / 中间动作 / 右侧结果
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            CoverArtwork(artwork = songA.artwork, size = DesignTokens.Layout.controlSecondaryIconDp, cornerRadius = DesignTokens.Layout.dockCapsulePaddingDp, coverUrl = songA.coverUrl)
                            Text(songA.title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
                        }
                        Text(activeCut.who, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                        ) {
                            when (activeCut.after) {
                                "same" -> {
                                    if (activeCut.key == "fav") {
                                        TfVectorIcon(icon = TfIcon.HeartFilled, tint = palette.heart, size = DesignTokens.Layout.gutterDp)
                                        Text("已收藏", color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
                                    } else {
                                        Text("接着放", color = palette.stone, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                "next" -> {
                                    CoverArtwork(artwork = nextSong.artwork, size = DesignTokens.Layout.chipRadiusDp, cornerRadius = DesignTokens.Layout.dockCapsulePaddingDp, coverUrl = nextSong.coverUrl)
                                    Text(nextSong.title, color = palette.teal, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
                                }
                                "stop" -> {
                                    Text("安静", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                                }
                                else -> {
                                    SourceBadgeIcon("xiaomi", size = DesignTokens.Layout.gutterDp, cornerRadius = DesignTokens.Layout.dockCapsulePaddingDp)
                                    Text("小爱", color = palette.teal, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    // Canvas 80 根动态声波条
                    OverWaveCanvas(
                        scenarioKey = activeCut.key,
                        afterMode = activeCut.after,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(68.dp),
                    )

                    Text(
                        text = activeCut.then,
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        lineHeight = DesignTokens.TypeSize.captionLineHeight,
                    )
                }
            }
        }

        // ── 4. 用哪个词开头都行 (Openers) ──
        item {
            val song = songs.first()
            val idx = verbs.indexOf(selectedVerb).coerceAtLeast(0)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
            ) {
                Text("用哪个词开头都行", color = palette.inkBright, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    val polite = polites[idx % polites.size]
                    val tail = tails[idx % tails.size]
                    if (polite.isNotEmpty()) {
                        Text(polite, color = palette.ink3, fontSize = 16.sp)
                    }
                    Text(selectedVerb, color = palette.stone, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight.Bold)
                    Text(song.artist, color = palette.inkBright, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text("的", color = palette.ink2, fontSize = 18.sp)
                    Text(song.title, color = palette.inkBright, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    if (tail.isNotEmpty()) {
                        Text(tail, color = palette.ink3, fontSize = 16.sp)
                    }
                }
                // 纯文字开头词选择器（1:1 复刻 app.css:711 .openers li button，去掉黄色硬胶囊）
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.controlSecondaryIconDp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                ) {
                    verbs.forEach { v ->
                        val selected = v == selectedVerb
                        Text(
                            text = v,
                            color = if (selected) palette.inkBright else palette.ink3,
                            fontSize = DesignTokens.TypeSize.bodyLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier
                                .clickable {
                                    app?.haptics?.lightTick()
                                    selectedVerb = v
                                }
                                .padding(vertical = DesignTokens.Layout.sheetHandleHeightDp),
                        )
                    }
                }
                Text("灰色的说不说都行", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
            }
        }

        // ── 5. 去哪里找 (Where，直铺排版对齐 app.css:712) ──
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
            ) {
                Text("去哪里找", color = palette.inkBright, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight(520))
                WhereStepRow(
                    step = "1",
                    icons = { SourceBadgeIcon("library", size = DesignTokens.Layout.nowBarCoverSizeDp, cornerRadius = DesignTokens.Layout.playerCoverRadiusDp) },
                    title = "你的曲库",
                    desc = "先放你收藏的，再看原唱",
                )
                WhereStepRow(
                    step = "2",
                    icons = {
                        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                            SourceBadgeIcon("kuwo", size = DesignTokens.Layout.nowBarCoverSizeDp, cornerRadius = DesignTokens.Layout.playerCoverRadiusDp)
                            SourceBadgeIcon("kugou", size = DesignTokens.Layout.nowBarCoverSizeDp, cornerRadius = DesignTokens.Layout.playerCoverRadiusDp)
                            SourceBadgeIcon("migu", size = DesignTokens.Layout.nowBarCoverSizeDp, cornerRadius = DesignTokens.Layout.playerCoverRadiusDp)
                            SourceBadgeIcon("netease", size = DesignTokens.Layout.nowBarCoverSizeDp, cornerRadius = DesignTokens.Layout.playerCoverRadiusDp)
                        }
                    },
                    title = "线上",
                    desc = "曲库没有才问，只放免费完整版；登录网易云后，你账号能完整听的也放",
                )
                WhereStepRow(
                    step = "3",
                    icons = { SourceBadgeIcon("xiaomi", size = DesignTokens.Layout.nowBarCoverSizeDp, cornerRadius = DesignTokens.Layout.playerCoverRadiusDp) },
                    title = "小爱",
                    desc = "都没找到，交给它",
                )
            }
        }

        // ── 6. 不用说，点一下 (Taps，顶部分割线直铺对齐 app.css:853-854) ──
        item {
            val taps = listOf(
                Triple("把收藏、歌单送到音箱", "曲库页点收藏或歌单旁的播放键，选一台音箱。专辑和歌手页也有", "去曲库"),
                Triple("点名字难念的歌", "搜索页切到「在线音源」，找到后点播放键", "去搜索"),
                Triple("一首放完接着放", "「连续播放」里把「单曲播完」选成继续随机放，从曲库随机接歌", "去设置"),
                Triple("到点就停", "「音箱自动续播时长」管所有连播，也可以不限", "去设置"),
                Triple("压住小爱的回答", "接管的音箱可选普通、加强、等小爱说完。还听得到就往后换一档", "去音箱"),
                Triple("暂停、停止、调音量", "“此刻”选中音箱就能按，音箱页也有", "去此刻"),
            )
            Column(modifier = Modifier.fillMaxWidth()) {
                Text("不用说，点一下", color = palette.inkBright, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight(520))
                Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                taps.forEach { (title, how, to) ->
                    Box(Modifier.fillMaxWidth().height(DesignTokens.Glass.borderWidth).background(palette.line))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                app?.haptics?.lightTick()
                                tapHint = "已记住：返回后可前往「${to.removePrefix("去")}」操作"
                            }
                            .padding(vertical = DesignTokens.Layout.gutterDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            Text(to, color = palette.stone, fontSize = DesignTokens.TypeSize.caption)
                        }
                        Text(how, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption, lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight)
                    }
                }
                if (!tapHint.isNullOrBlank()) {
                    Text(tapHint.orEmpty(), color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                }
            }
        }

        // ── 7. 控制播放，也用说的 (Remote，两列直铺对齐 app.css:751, 757) ──
        item {
            val remoteItems = listOf(
                Triple(TfIcon.Pause, "pause", listOf("暂停", "暂停播放", "先停一下")),
                Triple(TfIcon.Play, "resume", listOf("继续", "继续播放", "接着放")),
                Triple(TfIcon.Close, "stop", listOf("停止", "停止播放", "别放了")),
                Triple(TfIcon.Prev, "previous", listOf("上一首", "换上一首")),
                Triple(TfIcon.Next, "next", listOf("下一首", "切歌", "换一首")),
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
            ) {
                Text("控制播放，也用说的", color = palette.inkBright, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight(520))
                remoteItems.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                    ) {
                        pair.forEach { (icon, key, fallbackWords) ->
                            val words = guideControls[key]?.takeIf { it.isNotEmpty() } ?: fallbackWords
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                            ) {
                                TfVectorIcon(icon = icon, tint = palette.ink, size = DesignTokens.Layout.controlSecondaryIconDp)
                                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                                words.forEachIndexed { idx, w ->
                                    Text(
                                        text = w,
                                        color = if (idx == 0) palette.ink else palette.ink3,
                                        fontSize = if (idx == 0) DesignTokens.TypeSize.titleHero else DesignTokens.TypeSize.body,
                                        fontWeight = if (idx == 0) FontWeight(480) else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        // ── 8. 这些还是小爱来 (Kept：1:1 对齐 app.css:715, 724 移动端 2 列无边框 6dp 方块网格) ──
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                ) {
                    SourceBadgeIcon("xiaomi", size = DesignTokens.Layout.nowBarCoverSizeDp - DesignTokens.Layout.dockCapsulePaddingDp, cornerRadius = DesignTokens.Layout.trackCoverRadiusDp)
                    Text("这些还是小爱来", color = palette.inkBright, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight.SemiBold)
                }
                val keptRows = keptShelves.chunked(2)
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp)) {
                    keptRows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                        ) {
                            rowItems.forEach { (key, title, phrases) ->
                                val n = (keptIndices[key] ?: 0) % phrases.size
                                val glyphPath = when (key) {
                                    "listen" -> "M4 13a8 8 0 0 1 16 0M4 13v5a2 2 0 0 0 2 2h1v-7H4zm16 0v5a2 2 0 0 1-2 2h-1v-7h3z"
                                    "sleep" -> "M19 14.5A7.5 7.5 0 0 1 9.5 5a7.5 7.5 0 1 0 9.5 9.5z"
                                    "learn" -> "M4 5.5A2.5 2.5 0 0 1 6.5 3H20v16H6.5A2.5 2.5 0 0 0 4 21.5V5.5z"
                                    "watch" -> "M3 6h18v12H3zM8 21h8M12 18v3"
                                    else -> "M12 7v5l3 2M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z"
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(DesignTokens.Layout.playerCoverDp * 2 + DesignTokens.Layout.gutterDp * 2)
                                        .clip(RoundedCornerShape(DesignTokens.Layout.dockCapsulePaddingDp))
                                        .background(palette.elevated.copy(alpha = if (palette.isDark) 0.78f else 0.88f))
                                        .clickable {
                                            app?.haptics?.lightTick()
                                            keptIndices[key] = n + 1
                                        }
                                        .padding(
                                            horizontal = DesignTokens.Layout.gutterDp,
                                            vertical = DesignTokens.Layout.gutterDp + DesignTokens.Layout.dockCapsulePaddingDp / 2,
                                        ),
                                ) {
                                    SvgPathIcon(
                                        pathData = glyphPath,
                                        tint = palette.ink,
                                        size = DesignTokens.Layout.nowBarCoverSizeDp - DesignTokens.Layout.dockCapsulePaddingDp,
                                    )
                                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                                    Text(
                                        text = title,
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = FontWeight.Normal,
                                    )
                                    Spacer(Modifier.weight(1f))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(DesignTokens.Layout.dockCapsulePaddingDp))
                                            .background(palette.elevated2.copy(alpha = if (palette.isDark) 0.92f else 0.72f))
                                            .padding(
                                                horizontal = DesignTokens.Layout.dockBottomMarginDp,
                                                vertical = DesignTokens.Layout.trackCoverRadiusDp,
                                            ),
                                    ) {
                                        Text(
                                            text = phrases[n],
                                            color = palette.ink,
                                            fontSize = DesignTokens.TypeSize.body,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (phrases.size > 1) {
                                        Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                                            phrases.indices.forEach { dot ->
                                                Box(
                                                    modifier = Modifier
                                                        .size(DesignTokens.Layout.sheetHandleHeightDp)
                                                        .clip(CircleShape)
                                                        .background(if (dot == n) palette.ink else palette.line),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (rowItems.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // ── 9. 从这几首开始 ──
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                Text("从这几首开始", color = palette.inkBright, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp)) {
                    keyedItems(songs.take(5), key = { it.title + "\n" + it.artist }) { s ->
                        Column(
                            modifier = Modifier.width(124.dp),
                            horizontalAlignment = Alignment.Start,
                        ) {
                            CoverArtwork(
                                artwork = s.artwork,
                                size = 124.dp,
                                cornerRadius = 14.dp,
                                coverUrl = s.coverUrl,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "播放${s.artist}的${s.title}",
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.micro,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.elevated.copy(alpha = 0.65f))
                        .border(0.6.dp, palette.lineSoft, RoundedCornerShape(14.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text("去曲库看看", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun WhereStepRow(
    step: String,
    icons: @Composable () -> Unit,
    title: String,
    desc: String,
) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
    ) {
        Text(
            text = step,
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 2.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
            ) {
                icons()
                Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
            }
            Text(desc, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun OverWaveCanvas(
    scenarioKey: String,
    afterMode: String,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val infinite = rememberInfiniteTransition(label = "OverWave")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "OverWavePhase",
    )

    val barCount = 80
    val cutIdx = 28
    val backIdx = 42

    Canvas(modifier = modifier) {
        val step = size.width / barCount
        val barW = (step * 0.54f).coerceAtLeast(2f)
        val midY = size.height * 0.5f

        fun loud(i: Int, seed: Float): Float {
            val f = sin(i * 0.25f + seed) * 0.30f +
                sin(i * 0.71f + seed * 2.3f) * 0.24f +
                sin(i * 2.05f + seed * 0.7f) * 0.20f
            return (0.52f + f).coerceIn(0.14f, 0.96f)
        }

        for (i in 0 until barCount) {
            val breath = 0.92f + 0.08f * sin(phase + i * 0.35f)
            val (hFrac, color) = when {
                i < cutIdx -> loud(i, 1f) * breath to palette.stone
                i < backIdx -> 0.08f to palette.ink3.copy(alpha = 0.4f)
                afterMode == "same" -> loud(i - (backIdx - cutIdx), 1f) * breath to palette.stone
                afterMode == "next" -> loud(i, if (scenarioKey == "ver") 4.2f else 7.7f) * breath to palette.teal
                afterMode == "out" -> (0.28f + 0.52f * abs(sin(i * 0.9f) * sin(i * 0.17f))) * breath to Color(0xFF42A5B5)
                else -> 0.08f to palette.ink3.copy(alpha = 0.35f)
            }
            val barH = size.height * hFrac
            val x = i * step + (step - barW) * 0.5f
            drawRoundRect(
                color = color,
                topLeft = Offset(x, midY - barH * 0.5f),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f),
            )
        }
    }
}

private fun evaluateSayVerdict(input: String): Pair<Boolean, String> {
    val raw = input.trim()
    if (raw.isEmpty()) return false to "算不算点歌，当场告诉你"
    val q = raw
        .removePrefix("小爱同学")
        .trimStart('，', ',', ' ')
        .trimEnd('吧', '呀', '啊', '呢', '。', '！', '？')
    return when {
        listOf("天气", "闹钟", "新闻", "故事", "相声", "雨声", "古诗", "电影").any { q.contains(it) } -> {
            val word = listOf("天气", "闹钟", "新闻", "故事", "相声", "雨声", "古诗", "电影").first { q.contains(it) }
            false to "不是点歌：有“$word”，交给小爱"
        }
        q == "暂停" || q == "暂停播放" -> false to "播放控制：暂停，小爱自己做"
        q == "继续" || q == "继续播放" -> false to "播放控制：继续，小爱自己做"
        q == "停止" || q == "停止播放" -> false to "播放控制：停止，小爱自己做"
        q == "下一首" || q == "上一首" -> false to "播放控制：$q，小爱自己做"
        q.contains("取消收藏") || q.contains("移出收藏") -> true to "放歌时说：移出收藏"
        q.contains("收藏这首") || q.contains("加收藏") -> true to "放歌时说：加入收藏"
        q.contains("加入") && q.contains("歌单") -> true to "放歌时说：加入歌单"
        q.contains("我的收藏") -> true to "连着放我的收藏"
        q.contains("歌单") -> true to "连着放歌单“${q.replace("播放", "").replace("歌单", "").trim()}”"
        q.contains("换个版本") || q.contains("换一版") -> true to "接着上一首：换一位歌手唱的"
        q.startsWith("放") && q.endsWith("的") && q.length >= 3 -> {
            val singer = q.removePrefix("放").removeSuffix("的")
            true to "接着上一首：换成${singer}唱的；没点过歌就放${singer}的任意一首"
        }
        q.contains("随便") -> true to "点歌：随机一首"
        q.endsWith("的歌") && q.length > 4 -> {
            val singer = q.replace(Regex("^(播放|放一首|我想听|来一首|帮我放|唱一首|放)"), "").removeSuffix("的歌")
            true to "点歌：${singer}的歌，随机一首接一首"
        }
        listOf("播放", "放一首", "我想听", "来一首", "帮我放", "唱一首").any { q.startsWith(it) } -> {
            val body = q.replace(Regex("^(播放|放一首|我想听|来一首|帮我放|唱一首)"), "").trim()
            val idx = body.indexOf("的")
            if (idx in 1 until body.lastIndex) {
                val artist = body.substring(0, idx).removeSuffix("唱")
                val title = body.substring(idx + 1)
                true to "点歌：${artist}的《$title》"
            } else {
                true to "点歌：《${body.ifBlank { "这首歌" }}》"
            }
        }
        else -> false to "不是点歌：开头没有“播放”“我想听”这类词，交给小爱"
    }
}

// ═════════════════════════════════════════════════════════════════════════════
// 4. 流转子页 (FlowSubPage —— 1:1 复刻 FlowPage.tsx + River.tsx + step_30_shot_1)
// ═════════════════════════════════════════════════════════════════════════════

private data class FlowLayerProbe(
    val sourceKey: String,
    val name: String,
    val stateLabel: String, // "命中" | "未找到" | "跳过"
    val ms: Int,
    val isHit: Boolean,
)

private data class FlowTakeoverStep(
    val atSec: String,
    val label: String,
    val ok: Boolean = true,
)

private data class FlowRecord(
    val id: String,
    val said: String,
    val deviceId: String,
    val device: String,
    val timeLabel: String,
    val songTitle: String,
    val artist: String,
    val artwork: ArtworkPalette,
    val coverUrl: String? = null,
    val hitSourceKey: String, // "library" | "subsonic-*" | "kuwo" | "kugou" | "migu" | "netease" | "xiaomi"
    val hitSourceName: String,
    val hitOrigin: String = "",
    val kind: String = "command", // "command" | "push" | "try" | "test"
    val listName: String = "",
    val seenMs: Long = 0L,
    val heardMs: Int,
    val lookupMs: Int,
    val takeoverMs: Int,
    val soundMs: Int,
    val basis: String,
    val xiaoaiAnswer: String,
    val probes: List<FlowLayerProbe>,
    val steps: List<FlowTakeoverStep>,
    val isTry: Boolean = false,
) {
    val totalMs: Int get() = (heardMs + lookupMs + takeoverMs + soundMs).coerceAtLeast(1)
    val isNative: Boolean get() = hitSourceKey == "xiaomi"
}

/** 1:1 复刻 Web `River.tsx:43-76` `buildLanes`：根据启用音源与本次流经节点动态生成河道（支持 Subsonic 服务器）。 */
private fun buildFlowLanes(activeOnline: List<String>, record: FlowRecord?): List<Pair<String, String>> {
    val builtins = listOf("kuwo", "kugou", "migu", "netease")
    val activeSet = activeOnline.toSet()
    val visitedSet = buildSet {
        record?.probes?.forEach { add(it.sourceKey) }
        if (record != null && !record.isNative && record.hitSourceKey.isNotBlank()) add(record.hitSourceKey)
    }
    val servers = mutableListOf<String>()
    fun pushServer(name: String) {
        if (SourceCatalog.isServer(name) && name !in servers) servers.add(name)
    }
    activeOnline.forEach { pushServer(it) }
    record?.probes?.forEach { pushServer(it.sourceKey) }
    if (record != null && !record.isNative) pushServer(record.hitSourceKey)

    val hasHub = servers.isNotEmpty()
    val keptBuiltins = builtins.filter { b ->
        if (!hasHub) activeOnline.isEmpty() || b in activeSet || b in visitedSet
        else b in activeSet || b in visitedSet
    }.ifEmpty { if (!hasHub) builtins else emptyList() }

    val keys = buildList {
        add("library")
        addAll(servers)
        addAll(keptBuiltins)
        add("xiaomi")
    }
    return keys.map { k -> k to SourceCatalog.stopLabel(k) }
}

private data class FlowSpeakerEar(
    val id: String,
    val name: String,
    val listening: Boolean,
    val everySec: Float,
    val lastMs: Int,
    val recorded: Int,
    val ignored: Int,
)

@Composable
fun FlowSubPage(onBack: () -> Unit) {
    val palette = LocalPalette.current
    val app = LocalContext.current.applicationContext as? TrackFerryApp
    val flowScope = rememberCoroutineScope()
    val flowIsLive = AdminApiHelper.rememberIsLive(app)

    val ears = remember {
        demoSeed(app) { listOf(
            FlowSpeakerEar("spk_study", "书房音箱", listening = true, everySec = 1.5f, lastMs = 84, recorded = 3, ignored = 5),
            FlowSpeakerEar("spk_bed", "卧室小爱", listening = true, everySec = 1.5f, lastMs = 92, recorded = 12, ignored = 14),
            FlowSpeakerEar("spk_living", "客厅小爱", listening = false, everySec = 3.0f, lastMs = 110, recorded = 26, ignored = 31),
        ) }
    }

    LaunchedEffect(app, flowIsLive) {
        if (!flowIsLive) return@LaunchedEffect
        suspend fun refreshObserver() {
            AdminApiHelper.requestJson(app, "GET", "/api/observer").onSuccess { root ->
                val intervalSec = (root.optLong("interval_ms", 1500L).coerceAtLeast(500L) / 1000f)
                val arr = root.optJSONArray("devices") ?: return@onSuccess
                val parsed = buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("device_id").ifBlank { obj.optString("id") }
                        if (id.isBlank()) continue
                        val idle = obj.optBoolean("idle", false)
                        val lastPoll = obj.optString("last_poll_at")
                        val lastOk = obj.optString("last_ok_at")
                        val lagMs = runCatching {
                            if (lastPoll.isNotBlank() && lastOk.isNotBlank()) {
                                kotlin.math.abs(java.time.Instant.parse(lastOk).toEpochMilli() - java.time.Instant.parse(lastPoll).toEpochMilli()).toInt()
                            } else 0
                        }.getOrDefault(0)
                        add(
                            FlowSpeakerEar(
                                id = id,
                                name = obj.optString("name", id),
                                listening = obj.optString("state") == "listening",
                                everySec = if (idle) intervalSec * 2f else intervalSec,
                                lastMs = lagMs,
                                recorded = obj.optInt("recorded", 0),
                                ignored = obj.optInt("ignored", 0),
                            ),
                        )
                    }
                }
                ears.clear()
                ears.addAll(parsed)
            }
        }
        refreshObserver()
        var lastRefreshMs = 0L
        AdminApiHelper.streamSse(app, "/api/live") { ev, _ ->
            if (ev == "observer" || ev == "command" || ev == "takeover" || ev == "message") {
                val now = System.currentTimeMillis()
                if (now - lastRefreshMs >= 1_200L) {
                    lastRefreshMs = now
                    refreshObserver()
                }
            }
        }
    }

    val records = remember {
        demoSeed(app) { listOf(
            FlowRecord(
                id = "f1",
                said = "播放雾港乐队的灯塔",
                deviceId = "spk_bed",
                device = "卧室小爱",
                timeLabel = "21:14",
                songTitle = "灯塔",
                artist = "雾港乐队",
                artwork = defaultArtworkFor(0),
                hitSourceKey = "library",
                hitSourceName = "曲库",
                heardMs = 280,
                lookupMs = 110,
                takeoverMs = 460,
                soundMs = 640,
                basis = "曲库直接命中《灯塔》· 雾港乐队（歌手与歌名精确匹配）",
                xiaoaiAnswer = "好的，为你播放灯塔（已压住）",
                probes = listOf(
                    FlowLayerProbe("library", "曲库", "命中", 110, true),
                    FlowLayerProbe("kuwo", "酷我", "跳过", 0, false),
                    FlowLayerProbe("kugou", "酷狗", "跳过", 0, false),
                    FlowLayerProbe("migu", "咪咕", "跳过", 0, false),
                    FlowLayerProbe("netease", "网易云", "跳过", 0, false),
                ),
                steps = listOf(
                    FlowTakeoverStep("0.0s", "收到点歌"),
                    FlowTakeoverStep("0.1s", "压住小爱"),
                    FlowTakeoverStep("0.4s", "推送音频"),
                    FlowTakeoverStep("0.9s", "确认出声"),
                ),
            ),
            FlowRecord(
                id = "f2",
                said = "我想听雨后蘑菇",
                deviceId = "spk_study",
                device = "书房音箱",
                timeLabel = "20:52",
                songTitle = "雨后蘑菇",
                artist = "林间信号",
                artwork = defaultArtworkFor(1),
                hitSourceKey = "netease",
                hitSourceName = "网易云",
                heardMs = 240,
                lookupMs = 390,
                takeoverMs = 490,
                soundMs = 620,
                basis = "曲库未找到，线上按顺位查到网易云完整版《雨后蘑菇》",
                xiaoaiAnswer = "正在播放雨后蘑菇（已压住）",
                probes = listOf(
                    FlowLayerProbe("library", "曲库", "未找到", 65, false),
                    FlowLayerProbe("kuwo", "酷我", "未找到", 120, false),
                    FlowLayerProbe("kugou", "酷狗", "未找到", 105, false),
                    FlowLayerProbe("migu", "咪咕", "未找到", 98, false),
                    FlowLayerProbe("netease", "网易云", "命中", 142, true),
                ),
                steps = listOf(
                    FlowTakeoverStep("0.0s", "收到点歌"),
                    FlowTakeoverStep("0.1s", "压住小爱"),
                    FlowTakeoverStep("0.5s", "推送音频"),
                    FlowTakeoverStep("1.1s", "确认出声"),
                ),
            ),
            FlowRecord(
                id = "f3",
                said = "播放青灯港的夜航船",
                deviceId = "spk_living",
                device = "客厅小爱",
                timeLabel = "19:38",
                songTitle = "夜航船",
                artist = "青灯港",
                artwork = defaultArtworkFor(2),
                hitSourceKey = "kuwo",
                hitSourceName = "酷我",
                heardMs = 230,
                lookupMs = 320,
                takeoverMs = 440,
                soundMs = 580,
                basis = "曲库未找到，酷我命中完整版《夜航船》",
                xiaoaiAnswer = "好的，为你播放（已压住）",
                probes = listOf(
                    FlowLayerProbe("library", "曲库", "未找到", 52, false),
                    FlowLayerProbe("kuwo", "酷我", "命中", 185, true),
                    FlowLayerProbe("kugou", "酷狗", "跳过", 0, false),
                    FlowLayerProbe("migu", "咪咕", "跳过", 0, false),
                    FlowLayerProbe("netease", "网易云", "跳过", 0, false),
                ),
                steps = listOf(
                    FlowTakeoverStep("0.0s", "收到点歌"),
                    FlowTakeoverStep("0.1s", "压住小爱"),
                    FlowTakeoverStep("0.4s", "推送音频"),
                    FlowTakeoverStep("0.9s", "确认出声"),
                ),
            ),
        ) }
    }

    var activeOnlineSources by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedEarId by remember { mutableStateOf("") } // "" = 全部
    var selectedRecordId by remember { mutableStateOf<String?>(records.firstOrNull()?.id) }
    var tryText by remember { mutableStateOf("") }

    LaunchedEffect(app, flowIsLive) {
        if (!flowIsLive || app == null) return@LaunchedEffect
        val baseUrl = app.activeBaseUrl()
        fun formatClock(ms: Long, fallback: String = ""): String {
            if (ms > 0L) {
                val zdt = runCatching {
                    java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
                }.getOrNull()
                if (zdt != null) return "%02d:%02d".format(zdt.hour, zdt.minute)
            }
            return fallback.let { if (it.length >= 16) it.substring(11, 16) else it }.ifBlank { "--:--" }
        }
        fun stepNameZh(step: String): String = when (step) {
            "hush", "quiet", "stop", "pause" -> "压住小爱"
            "play", "push", "url", "send" -> "推送音频"
            "verify", "playing", "landed", "confirm" -> "确认出声"
            "abort", "cancel" -> "已取消"
            "error", "fail" -> "失败"
            else -> step
        }

        // 1) 先学习启用的在线音源与 Subsonic 名称/角标（对齐 FlowPage.tsx:109-114）
        AdminApiHelper.requestJson(app, "GET", "/api/sources").onSuccess { srcRoot ->
            val arr = srcRoot.optJSONArray("sources")
            SourceCatalog.learnFromSourcesJson(arr, whole = true)
            if (arr != null) {
                activeOnlineSources = (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    if (o.optBoolean("enabled", false)) o.optString("source").takeIf { it.isNotBlank() } else null
                }
            }
        }

        // 2) 拉取接管运行记录（补全主动推送/连播记录与真实接管步骤耗时，对齐 FlowPage.tsx:108, 135-137）
        val runsByCmdId = mutableMapOf<Long, JSONObject>()
        val pushRecords = mutableListOf<FlowRecord>()
        AdminApiHelper.requestJson(app, "GET", "/api/takeover/runs?limit=120").onSuccess { runsRoot ->
            val rArr = runsRoot.optJSONArray("runs") ?: return@onSuccess
            for (i in 0 until rArr.length()) {
                val r = rArr.optJSONObject(i) ?: continue
                val rKind = r.optString("kind")
                val cmdId = r.optLong("command_id", 0L)
                if (rKind == "command" && cmdId > 0L) {
                    runsByCmdId[cmdId] = r
                } else if (rKind == "push") {
                    val rid = r.optLong("id", i.toLong())
                    val startedMs = r.optLong("started_ms", 0L)
                    val title = r.optString("title").ifBlank { r.optString("query").ifBlank { "推送音频" } }
                    val artist = r.optString("artist")
                    val devId = r.optString("device_id")
                    val devName = r.optString("device_name").ifBlank { devId.ifBlank { "音箱" } }
                    val src = r.optString("source").ifBlank { "library" }
                    val origin = r.optString("origin")
                    val listName = r.optString("list")
                    val cov = r.optString("cover")
                    val coverUrl = if (cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null
                    val stepsArr = r.optJSONArray("steps")
                    var landedMs = 0
                    val steps = buildList {
                        if (stepsArr != null) {
                            for (j in 0 until stepsArr.length()) {
                                val st = stepsArr.optJSONObject(j) ?: continue
                                val atMs = st.optInt("at_ms", 0)
                                val stCode = st.optString("step")
                                if (stCode in setOf("playing", "verify", "landed", "confirm") && landedMs == 0) landedMs = atMs
                                add(
                                    FlowTakeoverStep(
                                        atSec = String.format(java.util.Locale.US, "%.1fs", atMs / 1000f),
                                        label = st.optString("detail").ifBlank { stepNameZh(stCode) },
                                        ok = st.optBoolean("ok", stCode != "error" && stCode != "fail"),
                                    ),
                                )
                            }
                        }
                    }
                    val totalDur = r.optInt("ms", landedMs).coerceAtLeast(300)
                    pushRecords.add(
                        FlowRecord(
                            id = "r$rid",
                            said = if (listName.isNotBlank()) "连播 $listName · $title" else title,
                            deviceId = devId,
                            device = devName,
                            timeLabel = formatClock(startedMs),
                            songTitle = title,
                            artist = artist,
                            artwork = ClientApiService.paletteForSeed("push-$rid-$title"),
                            coverUrl = coverUrl,
                            hitSourceKey = src,
                            hitSourceName = SourceCatalog.sourceDisplayName(src, origin),
                            hitOrigin = SourceCatalog.resolveOrigin(origin).orEmpty(),
                            kind = "push",
                            listName = listName,
                            seenMs = startedMs,
                            heardMs = 0,
                            lookupMs = 0,
                            takeoverMs = (landedMs.takeIf { it > 0 } ?: (totalDur / 2)),
                            soundMs = (totalDur - (landedMs.takeIf { it > 0 } ?: (totalDur / 2))).coerceAtLeast(180),
                            basis = if (listName.isNotBlank()) "主动推送歌单「$listName」到 $devName" else "主动推送《$title》到 $devName",
                            xiaoaiAnswer = "",
                            probes = emptyList(),
                            steps = steps,
                        ),
                    )
                }
            }
        }

        // 3) 拉取语音口令记录并关联真实接管步骤、封面与上游来源
        AdminApiHelper.requestJson(app, "GET", "/api/commands?limit=50").onSuccess { root ->
            val arr = root.optJSONArray("commands") ?: return@onSuccess
            val remote = buildList {
                for (i in 0 until arr.length()) {
                    val c = arr.optJSONObject(i) ?: continue
                    val cmdId = c.optLong("id", i.toLong())
                    val id = "c$cmdId"
                    val said = c.optString("query").ifBlank { c.optString("text") }
                    val seenMs = c.optLong("seen_ms", 0L)
                    val at = formatClock(seenMs, c.optString("created_at"))
                    val route = c.optJSONObject("route")
                    val title = route?.optString("title").orEmpty()
                        .ifBlank { c.optString("intent_title") }
                        .ifBlank { said.take(16) }
                    val artist = route?.optString("artist").orEmpty()
                        .ifBlank { c.optString("intent_artist") }
                    val src = route?.optString("source").orEmpty()
                        .ifBlank { route?.optString("layer").orEmpty() }
                        .ifBlank { if (c.optString("stage") == "taken_over") "library" else "native" }
                    val origin = route?.optString("origin").orEmpty()
                    val cov = route?.optString("cover").orEmpty()
                    val coverUrl = if (cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null
                    val stageLabel = when (c.optString("stage")) {
                        "taken_over" -> "已接管播放"
                        "observed" -> "仅观察记录"
                        "native" -> "交回小爱原声"
                        "skipped" -> "已跳过"
                        else -> "已记录"
                    }
                    val decision = route?.optString("decision").orEmpty()
                    val reason = route?.optString("reason").orEmpty()
                    val basisText = buildString {
                        val bArr = route?.optJSONArray("basis")
                        if (bArr != null && bArr.length() > 0) {
                            val parts = (0 until bArr.length()).mapNotNull { idx ->
                                val f = bArr.optJSONObject(idx) ?: return@mapNotNull null
                                val label = f.optString("name").ifBlank { f.optString("label") }
                                val value = f.optString("text").ifBlank { f.optString("value") }.ifBlank { f.optString("detail") }
                                listOf(label, value).filter { it.isNotBlank() }.joinToString("：").ifBlank { null }
                            }
                            append(parts.joinToString(" · "))
                        }
                    }.ifBlank { reason }.ifBlank { stageLabel }

                    val parsedProbes = buildList {
                        val layersArr = route?.optJSONArray("layers")
                        if (layersArr != null) {
                            for (j in 0 until layersArr.length()) {
                                val l = layersArr.optJSONObject(j) ?: continue
                                val lName = l.optString("name")
                                val lState = l.optString("state")
                                val isHit = lState == "hit" || lState == "ok" || lState == "selected"
                                val stateLabel = when (lState) {
                                    "hit", "ok", "selected" -> "命中"
                                    "miss", "empty", "not_found" -> "未找到"
                                    "skip", "skipped", "off", "disabled" -> "跳过"
                                    else -> l.optString("detail").ifBlank { lState.ifBlank { "已探测" } }
                                }
                                add(
                                    FlowLayerProbe(
                                        sourceKey = lName.ifBlank { "library" },
                                        name = SourceCatalog.stopLabel(lName),
                                        stateLabel = stateLabel,
                                        ms = l.optInt("ms", 0),
                                        isHit = isHit,
                                    ),
                                )
                            }
                        }
                    }

                    val heardMsVal = (c.optLong("seen_ms", 0L) - c.optLong("upstream_ms", 0L)).coerceIn(0L, 60_000L).toInt()
                    val lookupMsVal = route?.optInt("ms", 0) ?: 0
                    val linkedRun = runsByCmdId[cmdId]
                    var takeoverMsVal = 0
                    var soundMsVal = 0
                    val parsedSteps = buildList {
                        val rSteps = linkedRun?.optJSONArray("steps")
                        if (rSteps != null && rSteps.length() > 0) {
                            var landedAt = 0
                            for (j in 0 until rSteps.length()) {
                                val st = rSteps.optJSONObject(j) ?: continue
                                val atMs = st.optInt("at_ms", 0)
                                val stCode = st.optString("step")
                                if (stCode in setOf("playing", "verify", "landed", "confirm") && landedAt == 0) landedAt = atMs
                                add(
                                    FlowTakeoverStep(
                                        atSec = String.format(java.util.Locale.US, "%.1fs", atMs / 1000f),
                                        label = st.optString("detail").ifBlank { stepNameZh(stCode) },
                                        ok = st.optBoolean("ok", stCode != "error" && stCode != "fail"),
                                    ),
                                )
                            }
                            val runTotal = linkedRun.optInt("ms", landedAt).coerceAtLeast(landedAt)
                            takeoverMsVal = if (landedAt > 0) landedAt else runTotal
                            soundMsVal = (runTotal - takeoverMsVal).coerceAtLeast(if (decision != "native") 300 else 0)
                        } else {
                            add(FlowTakeoverStep("0.0s", "收到音箱口令「${said.take(18)}」"))
                            if (lookupMsVal > 0) {
                                add(FlowTakeoverStep(String.format(java.util.Locale.US, "%.1fs", lookupMsVal / 1000f), "路由决策：$decision · $basisText"))
                            }
                            if (stageLabel.isNotBlank()) {
                                add(FlowTakeoverStep(String.format(java.util.Locale.US, "%.1fs", (heardMsVal + lookupMsVal) / 1000f), stageLabel, ok = c.optString("stage") != "skipped"))
                            }
                        }
                    }

                    val normalizedHitKey = when {
                        decision == "native" || src == "native" || src == "xiaomi" -> "xiaomi"
                        else -> src
                    }
                    val resolvedOrigin = if (normalizedHitKey == "xiaomi") "" else SourceCatalog.resolveOrigin(origin).orEmpty()
                    add(
                        FlowRecord(
                            id = id,
                            said = said.ifBlank { "语音点歌" },
                            deviceId = c.optString("device_id"),
                            device = c.optString("device_name").ifBlank { c.optString("device_id", "音箱") },
                            timeLabel = at,
                            songTitle = title,
                            artist = artist,
                            artwork = ClientApiService.paletteForSeed("cmd-$cmdId-$title"),
                            coverUrl = coverUrl,
                            hitSourceKey = normalizedHitKey,
                            hitSourceName = if (normalizedHitKey == "xiaomi") "小爱原声" else SourceCatalog.sourceDisplayName(normalizedHitKey, origin),
                            hitOrigin = resolvedOrigin,
                            kind = "command",
                            seenMs = seenMs,
                            heardMs = heardMsVal,
                            lookupMs = lookupMsVal,
                            takeoverMs = takeoverMsVal,
                            soundMs = soundMsVal,
                            basis = basisText,
                            xiaoaiAnswer = c.optString("answer", ""),
                            probes = parsedProbes,
                            steps = parsedSteps,
                        ),
                    )
                }
            }
            val merged = (remote + pushRecords).sortedByDescending { it.seenMs }.take(24)
            records.clear()
            records.addAll(merged)
            if (selectedRecordId == null) selectedRecordId = merged.firstOrNull()?.id
        }
    }

    val filteredRecords = remember(records.toList(), selectedEarId) {
        records.filter { selectedEarId.isEmpty() || it.isTry || it.deviceId == selectedEarId }
    }
    val activeRecord = filteredRecords.firstOrNull { it.id == selectedRecordId } ?: filteredRecords.firstOrNull()

    var progress by remember(activeRecord?.id) { mutableFloatStateOf(0f) }
    var playing by remember(activeRecord?.id) { mutableStateOf(activeRecord != null) }

    LaunchedEffect(activeRecord?.id, playing) {
        if (activeRecord == null || !playing) return@LaunchedEffect
        while (playing && progress < 1f) {
            delay(28L)
            progress = (progress + 0.014f).coerceAtMost(1f)
            if (progress >= 1f) playing = false
        }
    }

    val listeningEars = ears.filter { it.listening && (selectedEarId.isEmpty() || it.id == selectedEarId) }
    val currentMs = if (activeRecord != null) (progress * activeRecord.totalMs).roundToInt() else 0
    val phaseLabel = if (activeRecord == null) {
        ""
    } else {
        when {
            currentMs < activeRecord.heardMs -> "听到了"
            currentMs < activeRecord.heardMs + activeRecord.lookupMs -> "正在查找"
            activeRecord.isNative -> "交给小爱"
            currentMs < activeRecord.heardMs + activeRecord.lookupMs + activeRecord.takeoverMs -> "正在接管"
            else -> "已出声"
        }
    }

    fun submitTrySentence() {
        val q = tryText.trim()
        if (q.isEmpty()) return
        app?.haptics?.lightTick()
        tryText = ""
        val targetDevice = ears.firstOrNull { it.id == selectedEarId } ?: ears.firstOrNull()
            ?: FlowSpeakerEar("", "试一句", listening = false, everySec = 0f, lastMs = 0, recorded = 0, ignored = 0)
        if (AdminApiHelper.isLive(app)) {
            flowScope.launch {
                AdminApiHelper.requestJson(app, "POST", "/api/route/try", JSONObject().put("text", q))
                    .onSuccess { res ->
                        val route = res.optJSONObject("route") ?: res
                        val decision = route.optString("decision")
                        val reason = route.optString("reason")
                        val src = route.optString("source").ifBlank { if (decision == "native") "xiaomi" else "library" }
                        val hitKey = if (decision == "native" || src == "native") "xiaomi" else src
                        val hitName = when {
                            hitKey == "library" -> "曲库"
                            hitKey == "kuwo" -> "酷我"
                            hitKey == "kugou" -> "酷狗"
                            hitKey == "migu" -> "咪咕"
                            hitKey == "netease" -> "网易云"
                            hitKey == "xiaomi" -> "小爱原声"
                            hitKey.startsWith("subsonic-") -> SourceCatalog.stopLabel(hitKey)
                            else -> hitKey
                        }
                        val probes = buildList {
                            val layers = route.optJSONArray("layers")
                            if (layers != null) {
                                for (j in 0 until layers.length()) {
                                    val l = layers.optJSONObject(j) ?: continue
                                    val lName = l.optString("name")
                                    val lState = l.optString("state")
                                    val isHit = lState == "hit" || lState == "ok" || lState == "selected"
                                    val stLbl = when (lState) {
                                        "hit", "ok", "selected" -> "命中"
                                        "miss", "empty", "not_found" -> "未找到"
                                        "skip", "skipped", "off" -> "跳过"
                                        else -> l.optString("detail").ifBlank { lState.ifBlank { "已探测" } }
                                    }
                                    val nm = when {
                                        lName == "library" -> "曲库"
                                        lName == "kuwo" -> "酷我"
                                        lName == "kugou" -> "酷狗"
                                        lName == "migu" -> "咪咕"
                                        lName == "netease" -> "网易云"
                                        lName == "xiaomi" -> "小爱"
                                        lName.startsWith("subsonic-") -> SourceCatalog.stopLabel(lName)
                                        else -> lName
                                    }
                                    add(FlowLayerProbe(lName.ifBlank { "library" }, nm, stLbl, l.optInt("ms", 0), isHit))
                                }
                            }
                        }
                        val basisStr = buildString {
                            val bArr = route.optJSONArray("basis")
                            if (bArr != null && bArr.length() > 0) {
                                val parts = (0 until bArr.length()).mapNotNull { idx ->
                                    val f = bArr.optJSONObject(idx) ?: return@mapNotNull null
                                    val label = f.optString("name").ifBlank { f.optString("label") }
                                    val value = f.optString("text").ifBlank { f.optString("value") }.ifBlank { f.optString("detail") }
                                    listOf(label, value).filter { it.isNotBlank() }.joinToString("：").ifBlank { null }
                                }
                                append(parts.joinToString(" · "))
                            }
                        }.ifBlank { reason }.ifBlank { "路由决策：$decision" }
                        val ms = route.optInt("ms", 0)
                        val rec = FlowRecord(
                            id = "try_${System.currentTimeMillis()}",
                            said = q,
                            deviceId = targetDevice.id,
                            device = "试一句",
                            timeLabel = "刚刚",
                            songTitle = route.optString("title").ifBlank { q.take(16) },
                            artist = route.optString("artist"),
                            artwork = defaultArtworkFor(records.size),
                            hitSourceKey = hitKey,
                            hitSourceName = hitName,
                            heardMs = 0,
                            lookupMs = ms,
                            takeoverMs = 0,
                            soundMs = 0,
                            basis = basisStr,
                            xiaoaiAnswer = "试一句仅预览路由，不会在音箱出声",
                            probes = probes,
                            steps = listOf(FlowTakeoverStep(String.format(java.util.Locale.US, "%.1fs", ms / 1000f), "预览完成 · $basisStr")),
                            isTry = true,
                        )
                        records.add(0, rec)
                        selectedRecordId = rec.id
                        progress = 0f
                        playing = true
                    }
            }
            return
        }
        val verdict = evaluateSayVerdict(q)
        val isNative = !verdict.first
        val clean = q.replace(Regex("^(小爱同学[，, ]*)?(播放|放一首|我想听|来一首|帮我放|唱一首)"), "").trim()
        val idxOf = clean.indexOf("的")
        val artist = if (idxOf in 1 until clean.lastIndex) clean.substring(0, idxOf) else "精选歌手"
        val title = if (idxOf in 1 until clean.lastIndex) clean.substring(idxOf + 1) else clean.ifBlank { q }
        val hitKey = when {
            isNative -> "xiaomi"
            q.contains("灯塔") || q.contains("雾港") -> "library"
            q.contains("晴天") || q.contains("周杰伦") -> "netease"
            q.contains("稻香") -> "kuwo"
            else -> "kugou"
        }
        val hitName = when (hitKey) {
            "library" -> "曲库"
            "kuwo" -> "酷我"
            "kugou" -> "酷狗"
            "migu" -> "咪咕"
            "netease" -> "网易云"
            else -> "小爱"
        }
        val newRec = FlowRecord(
            id = "try_${System.currentTimeMillis()}",
            said = q,
            deviceId = targetDevice.id,
            device = targetDevice.name,
            timeLabel = "刚刚",
            songTitle = title,
            artist = artist,
            artwork = defaultArtworkFor(records.size),
            hitSourceKey = hitKey,
            hitSourceName = hitName,
            heardMs = 220,
            lookupMs = if (hitKey == "library") 120 else 340,
            takeoverMs = if (isNative) 0 else 420,
            soundMs = if (isNative) 300 else 580,
            basis = if (isNative) verdict.second else "试一句模拟：$hitName 命中《$title》· $artist",
            xiaoaiAnswer = if (isNative) "由小爱直接回答" else "试一句不会真正出声",
            probes = listOf(
                FlowLayerProbe("library", "曲库", if (hitKey == "library") "命中" else "未找到", 78, hitKey == "library"),
                FlowLayerProbe("kuwo", "酷我", if (hitKey == "kuwo") "命中" else if (hitKey == "library") "跳过" else "未找到", 130, hitKey == "kuwo"),
                FlowLayerProbe("kugou", "酷狗", if (hitKey == "kugou") "命中" else if (hitKey in listOf("library", "kuwo")) "跳过" else "未找到", 118, hitKey == "kugou"),
                FlowLayerProbe("migu", "咪咕", "跳过", 0, false),
                FlowLayerProbe("netease", "网易云", if (hitKey == "netease") "命中" else "跳过", 145, hitKey == "netease"),
            ),
            steps = if (isNative) {
                emptyList()
            } else {
                listOf(
                    FlowTakeoverStep("0.0s", "听到"),
                    FlowTakeoverStep("0.1s", "查找"),
                    FlowTakeoverStep("0.4s", "接管"),
                    FlowTakeoverStep("0.9s", "出声"),
                )
            },
            isTry = true,
        )
        records.add(0, newRec)
        selectedRecordId = newRec.id
        progress = 0f
        playing = true
    }

    LazyColumn(
        flingBehavior = rememberIosFlingBehavior(),
        contentPadding = PaddingValues(
            start = DesignTokens.Layout.gutterDp,
            end = DesignTokens.Layout.gutterDp,
            top = DesignTokens.Layout.trackCoverRadiusDp,
            bottom = subPageBottomClearance + navBarBottom(),
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        item {
            GlassBackPill(label = "更多", onClick = onBack)
        }

        // 横向音箱筛选胶囊条（1:1 对齐 step_30_shot_1.png）
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp)) {
                item {
                    EarFilterPill(
                        title = "全部",
                        subtitle = "${ears.size} 台",
                        selected = selectedEarId.isEmpty(),
                        isAll = true,
                        onClick = {
                            app?.haptics?.lightTick()
                            selectedEarId = ""
                            selectedRecordId = records.firstOrNull()?.id
                        },
                    )
                }
                keyedItems(ears, key = { it.id }) { ear ->
                    EarFilterPill(
                        title = ear.name,
                        subtitle = if (ear.listening) "正在听" else "没有在听",
                        selected = selectedEarId == ear.id,
                        isAll = false,
                        onClick = {
                            app?.haptics?.lightTick()
                            selectedEarId = ear.id
                            selectedRecordId = records.firstOrNull { it.deviceId == ear.id || it.isTry }?.id
                        },
                    )
                }
            }
        }

        // flow-head 大标题 + 副标题
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = activeRecord?.let { "“${it.said}”" } ?: "等一句话",
                    color = palette.inkBright,
                    fontSize = 30.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (activeRecord != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                    ) {
                        Text(phaseLabel, color = palette.inkBright, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        if (!activeRecord.isNative) {
                            Text("${activeRecord.songTitle}　${activeRecord.artist}", color = palette.ink2, fontSize = 14.sp)
                        }
                        // .flow-from 胶囊（对齐 FlowPage.tsx:198-202：含 Subsonic 上游双层角标与「经 Subsonic」标）
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(palette.ink.copy(alpha = 0.07f))
                                .border(DesignTokens.Glass.borderWidth, palette.ink.copy(alpha = 0.12f), CircleShape)
                                .padding(
                                    start = DesignTokens.Layout.trackCoverRadiusDp - DesignTokens.Layout.dockCapsulePaddingDp / 2,
                                    end = DesignTokens.Layout.playerCoverRadiusDp,
                                    top = DesignTokens.Layout.dockCapsulePaddingDp / 2,
                                    bottom = DesignTokens.Layout.dockCapsulePaddingDp / 2,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                        ) {
                            SourceBadgeIcon(
                                source = activeRecord.hitSourceKey,
                                origin = activeRecord.hitOrigin.ifBlank { null },
                                size = DesignTokens.Layout.gutterDp,
                            )
                            Text(activeRecord.hitSourceName, color = palette.ink, fontSize = DesignTokens.TypeSize.caption)
                            if (SourceCatalog.isServer(activeRecord.hitSourceKey) && activeRecord.hitOrigin.isNotBlank()) {
                                Text("经 ${SourceCatalog.stopLabel(activeRecord.hitSourceKey)}", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                            }
                        }
                    }
                } else {
                    Text(
                        text = if (listeningEars.isNotEmpty()) "${listeningEars.joinToString("、") { it.name }} 在听" else "没有音箱在听",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.body,
                    )
                }
            }
        }

        // 竖屏河流 Canvas 舞台（动态河道，支持 Subsonic 与真实封面，1:1 对齐新版 River.tsx）
        item {
            FlowVerticalRiverStage(
                record = activeRecord,
                progress = progress,
                listeningNames = listeningEars.map { it.name },
                activeOnlineSources = activeOnlineSources,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DesignTokens.Layout.playerCoverDp * 6),
            )
        }

        // 分段耗时进度条 (Scrub：直接裸放在水面背景上，对齐 step_28_shot_2.png)
        if (activeRecord != null) {
            item {
                FlowTimelineScrub(
                    record = activeRecord,
                    progress = progress,
                    playing = playing,
                    onTogglePlay = {
                        if (progress >= 0.99f) {
                            progress = 0f
                            playing = true
                        } else {
                            playing = !playing
                        }
                    },
                    onSeek = { p ->
                        playing = false
                        progress = p.coerceIn(0f, 1f)
                    },
                )
            }
        }

        // 横向历史流转条 (flow-list：56dp 全圆角胶囊 + 36dp 圆形图标) + 试一句胶囊表单
        item {
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp)) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp)) {
                    keyedItems(filteredRecords, key = { it.id }) { rec ->
                        val selected = rec.id == activeRecord?.id
                        LiquidGlassSurface(
                            shape = RoundedCornerShape(DesignTokens.Layout.nowBarRadiusDp),
                            elevation = if (selected) DesignTokens.Layout.dockCapsulePaddingDp else 1.dp,
                            fillOverride = if (selected) {
                                if (palette.isDark) palette.lensRest else Color.White.copy(alpha = 0.88f)
                            } else {
                                palette.elevated.copy(alpha = if (palette.isDark) 0.42f else 0.48f)
                            },
                            modifier = Modifier
                                .height(DesignTokens.Layout.nowBarHeightDp)
                                .clickable {
                                    app?.haptics?.lightTick()
                                    selectedRecordId = rec.id
                                    progress = 0f
                                    playing = true
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(start = DesignTokens.Layout.trackCoverRadiusDp, end = DesignTokens.Layout.gutterDp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                            ) {
                                if (rec.isNative) {
                                    Box(
                                        modifier = Modifier
                                            .size(DesignTokens.Layout.nowBarCoverSizeDp)
                                            .clip(CircleShape)
                                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.1f else 0.06f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        SourceBadgeIcon("xiaomi", size = DesignTokens.Layout.chipRadiusDp, cornerRadius = DesignTokens.Layout.dockCapsulePaddingDp)
                                    }
                                } else {
                                    CoverArtwork(
                                        artwork = rec.artwork,
                                        size = DesignTokens.Layout.nowBarCoverSizeDp,
                                        cornerRadius = DesignTokens.Layout.chipRadiusDp,
                                        coverUrl = rec.coverUrl,
                                    )
                                }
                                Column {
                                    Text(
                                        text = rec.said,
                                        color = if (selected) palette.inkBright else palette.ink,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                                    ) {
                                        SourceBadgeIcon(
                                            source = rec.hitSourceKey,
                                            origin = rec.hitOrigin.ifBlank { null },
                                            size = DesignTokens.Layout.dockBottomMarginDp + DesignTokens.Layout.dockCapsulePaddingDp / 2,
                                        )
                                        Text(
                                            text = when {
                                                rec.isTry -> "试一句  ${rec.timeLabel}"
                                                rec.kind == "push" -> "${if (rec.listName.isNotBlank()) "连播${rec.listName} " else "推送到"}${rec.device}  ${rec.timeLabel}"
                                                else -> "${rec.device}  ${rec.timeLabel}"
                                            },
                                            color = palette.ink2,
                                            fontSize = DesignTokens.TypeSize.micro,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 「试一句，看它怎么走」52dp 全圆角胶囊 + 右侧极简箭头
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Layout.searchBoxHeightDp)
                        .clip(RoundedCornerShape(DesignTokens.Layout.searchBoxRadiusDp))
                        .background(palette.elevated.copy(alpha = if (palette.isDark) 0.52f else 0.56f))
                        .border(DesignTokens.Glass.borderWidth, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.searchBoxRadiusDp))
                        .padding(start = DesignTokens.Layout.gutterDp, end = DesignTokens.Layout.dockBottomMarginDp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (tryText.isEmpty()) {
                            Text("试一句，看它怎么走", color = palette.ink3, fontSize = DesignTokens.TypeSize.body)
                        }
                        BasicTextField(
                            value = tryText,
                            onValueChange = { tryText = it.take(100) },
                            singleLine = true,
                            textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                            cursorBrush = SolidColor(palette.stone),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                    Box(
                        modifier = Modifier
                            .size(DesignTokens.Layout.nowBarCoverSizeDp)
                            .clip(CircleShape)
                            .clickable(enabled = tryText.isNotBlank()) { submitTrySentence() },
                        contentAlignment = Alignment.Center,
                    ) {
                        SvgPathIcon(
                            pathData = "M3 12h16M13 6l6 6-6 6",
                            tint = if (tryText.isNotBlank()) palette.inkBright else palette.ink3,
                            size = DesignTokens.Layout.gutterDp,
                            strokeWidthDp = 1.8.dp,
                        )
                    }
                }
            }
        }

        // ── 下方详情区 (flow-more：直接铺在水面背景上，无大卡片外框，1:1 对齐 step_28_shot_2.png) ──
        if (activeRecord != null) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.controlSecondaryIconDp),
                ) {
                    // 为什么这样（标题 + 细线 + 两列表格）
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "为什么这样",
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.sheetTitle,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                        Box(Modifier.fillMaxWidth().height(DesignTokens.Glass.borderWidth).background(palette.lineSoft))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = DesignTokens.Layout.dockBottomMarginDp),
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                        ) {
                            Text("听成", color = palette.ink3, fontSize = DesignTokens.TypeSize.body, modifier = Modifier.width(64.dp))
                            Text(
                                text = if (activeRecord.isNative) "播放控制" else "点歌：${activeRecord.songTitle}",
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Box(Modifier.fillMaxWidth().height(DesignTokens.Glass.borderWidth).background(palette.lineSoft))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = DesignTokens.Layout.dockBottomMarginDp),
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                        ) {
                            Text(
                                text = if (activeRecord.isNative) "交给小爱" else "去哪里找",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.body,
                                modifier = Modifier.width(64.dp),
                            )
                            Text(
                                text = activeRecord.basis,
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    // 问过谁
                    if (!activeRecord.isNative) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            Text(
                                text = "问过谁",
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.sheetTitle,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Box(Modifier.fillMaxWidth().height(DesignTokens.Glass.borderWidth).background(palette.lineSoft))
                            activeRecord.probes.forEach { probe ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    SourceBadgeIcon(probe.sourceKey, size = DesignTokens.Layout.chipRadiusDp, cornerRadius = DesignTokens.Layout.dockCapsulePaddingDp)
                                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                                    Text(
                                        text = probe.name,
                                        color = if (probe.isHit) palette.inkBright else palette.ink2,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = if (probe.isHit) FontWeight.SemiBold else FontWeight.Normal,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = probe.stateLabel,
                                        color = if (probe.isHit) palette.ok else palette.ink3,
                                        fontSize = DesignTokens.TypeSize.caption,
                                    )
                                    Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                                    Text(
                                        text = if (probe.ms > 0) "${probe.ms} ms" else "—",
                                        color = palette.ink3,
                                        fontSize = DesignTokens.TypeSize.micro,
                                    )
                                }
                            }
                        }
                    }

                    // 接管步骤
                    if (activeRecord.steps.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            Text(
                                text = "接管",
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.sheetTitle,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Box(Modifier.fillMaxWidth().height(DesignTokens.Glass.borderWidth).background(palette.lineSoft))
                            activeRecord.steps.forEach { st ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                                ) {
                                    Text(st.atSec, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro, modifier = Modifier.width(DesignTokens.Layout.nowBarCoverSizeDp))
                                    Box(Modifier.size(DesignTokens.Layout.trackCoverRadiusDp).clip(CircleShape).background(if (st.ok) palette.ok else palette.bad))
                                    Text(st.label, color = palette.ink, fontSize = DesignTokens.TypeSize.body)
                                }
                            }
                        }
                    }

                    // 小爱回答（直接裸放）
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Text(
                            text = "小爱",
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.sheetTitle,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(activeRecord.xiaoaiAnswer, color = palette.ink2, fontSize = DesignTokens.TypeSize.body)
                    }
                }
            }
        }

        // 在听：1:1 对齐 web/src/app.css:573, 1072 .pulses li（无边框 6% 浅透底 22dp 圆角行，不套玻璃卡片壳）
        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                Text(
                    text = "在听",
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.titleHero,
                    fontWeight = FontWeight.SemiBold,
                )
                ears.forEach { ear ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(DesignTokens.Layout.chipRadiusDp))
                            .background(palette.ink.copy(alpha = 0.06f))
                            .padding(
                                horizontal = DesignTokens.Layout.gutterDp,
                                vertical = DesignTokens.Layout.dockBottomMarginDp + DesignTokens.Layout.dockCapsulePaddingDp / 2,
                            ),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(DesignTokens.Layout.trackCoverRadiusDp)
                                    .clip(CircleShape)
                                    .background(if (ear.listening) palette.ok else palette.ink3),
                            )
                            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                            Text(
                                text = ear.name,
                                color = palette.ink,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (ear.listening) "正在听" else "已暂停",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                            )
                            Text(
                                text = "每 ${ear.everySec} 秒看一次，上次用了 ${ear.lastMs} ms",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                            )
                        }
                        Text(
                            text = "点歌 ${ear.recorded}，其他 ${ear.ignored}",
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EarFilterPill(
    title: String,
    subtitle: String,
    selected: Boolean,
    isAll: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    LiquidGlassSurface(
        shape = RoundedCornerShape(26.dp),
        elevation = if (selected) 5.dp else 1.dp,
        fillOverride = if (selected) {
            if (palette.isDark) palette.lensRest else Color.White.copy(alpha = 0.84f)
        } else {
            palette.elevated.copy(alpha = if (palette.isDark) 0.45f else 0.46f)
        },
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(start = DesignTokens.Layout.trackCoverRadiusDp, end = 16.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(palette.ink.copy(alpha = if (palette.isDark) 0.12f else 0.08f)),
                contentAlignment = Alignment.Center,
            ) {
                if (isAll) {
                    TfVectorIcon(icon = TfIcon.Spectrum, tint = palette.ink, size = 16.dp)
                } else {
                    SvgPathIcon(
                        pathData = "M7 3h10a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zm5 12.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z",
                        tint = palette.ink2,
                        size = 16.dp,
                    )
                }
            }
            Column {
                Text(
                    text = title,
                    color = if (selected) palette.inkBright else palette.ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.dockLabel,
                )
            }
        }
    }
}

/**
 * 竖屏河流 Canvas 舞台（1:1 复刻 River.tsx 竖屏拓扑与 step_30_shot_1.png）：
 * 顶部 25 根声波点阵 -> 中上部 TrackFerry + 双层涟漪 + 正版小鱼 ->
 * 中部 6 枚正版音源图标（曲库/酷我/酷狗/咪咕/网易云/小爱）-> 接管胶囊 -> 底部圆形音箱节点
 */
@Composable
private fun FlowVerticalRiverStage(
    record: FlowRecord?,
    progress: Float,
    listeningNames: List<String>,
    activeOnlineSources: List<String> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val infinite = rememberInfiniteTransition(label = "VerticalRiver")
    val animPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "RiverCycle",
    )

    val lanes = remember(activeOnlineSources, record?.id, record?.hitSourceKey) {
        buildFlowLanes(activeOnlineSources, record)
    }
    val hitIndex = remember(record?.hitSourceKey, lanes) {
        if (record == null) -1 else lanes.indexOfFirst { it.first == record.hitSourceKey }
    }
    val heardFrac = if (record == null) 0f else (progress / 0.24f).coerceIn(0f, 1f)
    val lookupFrac = if (record == null) 0f else ((progress - 0.20f) / 0.30f).coerceIn(0f, 1f)
    val takeoverFrac = if (record == null) 0f else ((progress - 0.48f) / 0.30f).coerceIn(0f, 1f)
    val soundFrac = if (record == null) 0f else ((progress - 0.74f) / 0.26f).coerceIn(0f, 1f)

    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            val earPt = Offset(w * 0.50f, h * 0.055f)
            val mindPt = Offset(w * 0.50f, h * 0.245f)
            val gatePt = Offset(w * 0.47f, h * 0.725f)
            val spkPt = Offset(w * 0.50f, h * 0.905f)

            val laneMargin = when {
                lanes.size <= 3 -> 0.18f
                lanes.size == 4 -> 0.12f
                lanes.size == 5 -> 0.085f
                else -> 0.06f
            }
            val laneSpan = 1f - laneMargin * 2f
            val lanePts = List(lanes.size) { i ->
                val x = if (lanes.size <= 1) w * 0.5f else w * (laneMargin + laneSpan * i / (lanes.size - 1))
                Offset(x, h * 0.48f)
            }

            val bedColor = palette.teal.copy(alpha = if (palette.isDark) 0.18f else 0.24f)
            val dustColor = palette.teal.copy(alpha = if (palette.isDark) 0.36f else 0.44f)
            val goldColor = palette.stone
            val paleColor = palette.teal

            fun cubicPath(a: Offset, b: Offset): Path = Path().apply {
                val midY = (a.y + b.y) * 0.5f
                moveTo(a.x, a.y)
                cubicTo(a.x, midY, b.x, midY, b.x, b.y)
            }

            fun evalCubic(a: Offset, b: Offset, t: Float): Offset {
                val u = 1f - t
                val midY = (a.y + b.y) * 0.5f
                val x = u * u * u * a.x + 3 * u * u * t * a.x + 3 * u * t * t * b.x + t * t * t * b.x
                val y = u * u * u * a.y + 3 * u * u * t * midY + 3 * u * t * t * midY + t * t * t * b.y
                return Offset(x, y)
            }

            // 1. 静态河床曲线：ear -> mind
            val earStart = Offset(earPt.x, earPt.y + 14.dp.toPx())
            drawLine(bedColor, earStart, mindPt, strokeWidth = 1.4.dp.toPx(), cap = StrokeCap.Round)

            // mind -> 6 个音源
            lanePts.forEachIndexed { idx, pt ->
                val targetTop = Offset(pt.x, pt.y - DesignTokens.Layout.controlSecondaryIconDp.toPx())
                drawPath(cubicPath(mindPt, targetTop), bedColor, style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round))

                val outStart = Offset(pt.x, pt.y + 34.dp.toPx())
                if (idx == lanes.lastIndex) {
                    // 小爱直连底部音箱
                    drawPath(cubicPath(outStart, spkPt), bedColor, style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round))
                } else {
                    drawPath(cubicPath(outStart, gatePt), bedColor, style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round))
                }
            }
            // gate -> spk
            drawPath(cubicPath(gatePt, spkPt), bedColor, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round))

            // 静谧水尘粒子（在每条线上缓慢漂移）
            for (k in 0..2) {
                val t = (animPhase + k * 0.33f) % 1f
                val pHear = Offset(earStart.x, earStart.y + (mindPt.y - earStart.y) * t)
                drawCircle(dustColor, radius = 1.6.dp.toPx(), center = pHear)
                lanePts.forEachIndexed { idx, pt ->
                    val pIn = evalCubic(mindPt, Offset(pt.x, pt.y - DesignTokens.Layout.controlSecondaryIconDp.toPx()), (t + idx * 0.11f) % 1f)
                    drawCircle(dustColor, radius = 1.4.dp.toPx(), center = pIn)
                    val outStart = Offset(pt.x, pt.y + 34.dp.toPx())
                    val dest = if (idx == lanes.lastIndex) spkPt else gatePt
                    val pOut = evalCubic(outStart, dest, (t + idx * 0.17f) % 1f)
                    drawCircle(dustColor, radius = 1.3.dp.toPx(), center = pOut)
                }
            }

            // 2. 高亮流转线路与流动光点
            if (record != null) {
                if (heardFrac > 0f) {
                    val hearEnd = Offset(earStart.x, earStart.y + (mindPt.y - earStart.y) * heardFrac)
                    drawLine(goldColor.copy(alpha = 0.25f), earStart, hearEnd, strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(goldColor, earStart, hearEnd, strokeWidth = 2.2.dp.toPx(), cap = StrokeCap.Round)
                }
                if (lookupFrac > 0f && hitIndex in lanePts.indices) {
                    val hitPt = lanePts[hitIndex]
                    val hitTop = Offset(hitPt.x, hitPt.y - DesignTokens.Layout.controlSecondaryIconDp.toPx())
                    val activeColor = if (record.isNative) paleColor else goldColor
                    drawPath(cubicPath(mindPt, hitTop), activeColor.copy(alpha = 0.22f), style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
                    drawPath(cubicPath(mindPt, hitTop), activeColor, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round))
                    val dotIn = evalCubic(mindPt, hitTop, (animPhase * 1.4f) % 1f)
                    drawCircle(activeColor, radius = 3.5.dp.toPx(), center = dotIn)
                }
                if (takeoverFrac > 0f && hitIndex in lanePts.indices) {
                    val hitPt = lanePts[hitIndex]
                    val outStart = Offset(hitPt.x, hitPt.y + 34.dp.toPx())
                    val dest = if (record.isNative) spkPt else gatePt
                    val activeColor = if (record.isNative) paleColor else goldColor
                    drawPath(cubicPath(outStart, dest), activeColor.copy(alpha = 0.22f), style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
                    drawPath(cubicPath(outStart, dest), activeColor, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round))
                    val dotOut = evalCubic(outStart, dest, (animPhase * 1.3f) % 1f)
                    drawCircle(activeColor, radius = 3.5.dp.toPx(), center = dotOut)
                }
                if (!record.isNative && soundFrac > 0f) {
                    drawPath(cubicPath(gatePt, spkPt), goldColor.copy(alpha = 0.24f), style = Stroke(DesignTokens.Layout.trackCoverRadiusDp.toPx(), cap = StrokeCap.Round))
                    drawPath(cubicPath(gatePt, spkPt), goldColor, style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round))
                    val dotSpk = evalCubic(gatePt, spkPt, (animPhase * 1.5f) % 1f)
                    drawCircle(goldColor, radius = DesignTokens.Layout.dockCapsulePaddingDp.toPx(), center = dotSpk)
                }
            }

            // 3. TrackFerry 中部双层椭圆涟漪
            for (ring in 0..1) {
                val f = (animPhase + ring * 0.5f) % 1f
                val rx = (14f + f * 44f).dp.toPx()
                val ry = rx * 0.36f
                drawOval(
                    color = paleColor.copy(alpha = 0.34f * (1f - f)),
                    topLeft = Offset(mindPt.x - rx, mindPt.y + DesignTokens.Layout.dockBottomMarginDp.toPx() - ry),
                    size = Size(rx * 2f, ry * 2f),
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }

            // 4. 顶部 25 根声波点阵
            val hearing = record != null && heardFrac in 0.01f..0.99f
            val earColor = when {
                hearing -> goldColor
                listeningNames.isNotEmpty() -> palette.ink.copy(alpha = 0.72f)
                else -> palette.ink3.copy(alpha = 0.45f)
            }
            for (i in 0 until 25) {
                val z = (i - 12) / 12f
                val round = exp(-z * z * 2.2f)
                val v = 0.5f + 0.5f * sin(animPhase * 2f * PI.toFloat() * (if (hearing) 3f else 1f) + i * 1.2f)
                val barH = when {
                    hearing -> (4f + 22f * v) * round + 1.5f
                    listeningNames.isNotEmpty() -> (2.5f + 7f * v) * round + 1.5f
                    else -> 2.8f * round + 1.2f
                }.dp.toPx()
                val x = earPt.x + (i - 12) * 3.8.dp.toPx()
                drawLine(
                    color = earColor,
                    start = Offset(x, earPt.y - barH * 0.5f),
                    end = Offset(x, earPt.y + barH * 0.5f),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }

        // 顶部右侧「正在听 / 没有在听」标签
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = DesignTokens.Layout.dockBottomMarginDp, end = 6.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                text = if (record != null) record.device else if (listeningNames.isNotEmpty()) "正在听" else "没有在听",
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.caption,
                fontWeight = FontWeight.SemiBold,
            )
            if (record != null) {
                Text(
                    text = String.format("%.1f 秒听到", record.heardMs / 1000f),
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.dockLabel,
                )
            } else if (listeningNames.isNotEmpty()) {
                Text(
                    text = listeningNames.take(2).joinToString("、"),
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.dockLabel,
                )
            }
        }

        // 中上部：正版小鱼缓缓游动 + 右侧 TrackFerry 标签
        val fishBobX = sin(animPhase * 2f * PI.toFloat()) * 6f
        val fishBobY = cos(animPhase * 2f * PI.toFloat()) * 4f
        Image(
            painter = painterResource(R.drawable.fish_idle),
            contentDescription = "TrackFerry 小鱼",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 80.dp, end = 88.dp)
                .offset { IntOffset(fishBobX.roundToInt(), fishBobY.roundToInt()) }
                .size(68.dp),
        )
        Text(
            text = if (record != null && lookupFrac >= 1f) "${record.lookupMs} ms 想好" else "TrackFerry",
            color = palette.inkBright,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 104.dp, end = DesignTokens.Layout.dockBottomMarginDp),
        )

        // 中部动态河道正版音源图标（含 Subsonic 服务器与命中曲目真封面 + 上游角标，对齐新版 River.tsx）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = DesignTokens.Layout.playerCoverDp * 2 + DesignTokens.Layout.chipHeightDp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            lanes.forEach { (key, label) ->
                val isHit = record != null && record.hitSourceKey == key && lookupFrac > 0.35f
                val showHitCover = isHit && !record!!.isNative && !record.coverUrl.isNullOrBlank()
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .alpha(if (record == null || isHit || lookupFrac < 0.5f) 1f else 0.42f),
                ) {
                    Box(
                        modifier = Modifier
                            .then(
                                if (isHit) {
                                    Modifier
                                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                        .border(DesignTokens.Glass.borderWidth * 2.2f, palette.stone, RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                        .padding(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        if (showHitCover) {
                            CoverArtwork(
                                artwork = record!!.artwork,
                                size = DesignTokens.Layout.nowBarCoverSizeDp,
                                cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                                coverUrl = record.coverUrl,
                            )
                        } else {
                            SourceBadgeIcon(
                                source = key,
                                origin = if (isHit) record?.hitOrigin?.ifBlank { null } else null,
                                size = DesignTokens.Layout.nowBarCoverSizeDp,
                            )
                        }
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp - DesignTokens.Layout.dockCapsulePaddingDp / 2))
                    Text(
                        text = label,
                        color = if (isHit) palette.inkBright else palette.ink2,
                        fontSize = DesignTokens.TypeSize.micro,
                        fontWeight = if (isHit) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 「接管」节点胶囊
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 318.dp, end = DesignTokens.Layout.gutterDp)
                .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                .background(if (palette.isDark) palette.elevated2.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.88f))
                .border(0.6.dp, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                .padding(horizontal = 16.dp, vertical = 7.dp),
        ) {
            Text(
                text = if (record != null && !record.isNative && takeoverFrac > 0.2f) "接管 · 推送音频" else "接管",
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.caption,
                fontWeight = FontWeight.SemiBold,
            )
        }

        // 底部圆形「音箱」节点（命中出声时显示歌曲封面 + 进度）
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(palette.elevated2)
                    .border(
                        width = if (soundFrac > 0.6f) 2.dp else 1.dp,
                        color = if (soundFrac > 0.6f) palette.stone else palette.line,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (record != null && !record.isNative && soundFrac > 0.3f) {
                    CoverArtwork(
                        artwork = record.artwork,
                        size = DesignTokens.Layout.nowBarCoverSizeDp,
                        cornerRadius = DesignTokens.Layout.chipRadiusDp,
                        coverUrl = record.coverUrl,
                    )
                } else {
                    SvgPathIcon(
                        pathData = "M7 3h10a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zm5 12.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z",
                        tint = palette.ink2,
                        size = 20.dp,
                    )
                }
            }
            Column {
                Text(
                    text = record?.device ?: "音箱",
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.caption,
                    fontWeight = FontWeight.SemiBold,
                )
                if (record != null && soundFrac > 0.4f) {
                    Text(
                        text = if (record.isNative) "由小爱回答" else String.format("%.1f 秒出声", record.totalMs / 1000f),
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.dockLabel,
                    )
                }
            }
        }
    }
}

@Composable
private fun FlowTimelineScrub(
    record: FlowRecord,
    progress: Float,
    playing: Boolean,
    onTogglePlay: () -> Unit,
    onSeek: (Float) -> Unit,
) {
    val palette = LocalPalette.current
    val total = record.totalMs.coerceAtLeast(1).toFloat()
    val segs = listOf(
        Triple("听到", record.heardMs / total, palette.teal),
        Triple("查找", record.lookupMs / total, palette.stone),
        Triple("接管", record.takeoverMs / total, palette.peach),
        Triple("出声", record.soundMs / total, palette.ok),
    ).filter { it.second > 0f }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(palette.elevated2)
                    .clickable(onClick = onTogglePlay),
                contentAlignment = Alignment.Center,
            ) {
                TfVectorIcon(
                    icon = if (playing) TfIcon.Pause else TfIcon.Play,
                    tint = palette.stone,
                    size = 15.dp,
                )
            }
            Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Layout.playerCoverRadiusDp)
                        .clip(RoundedCornerShape(5.dp)),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    segs.forEach { (_, weight, color) ->
                        Box(
                            modifier = Modifier
                                .weight(weight.coerceAtLeast(0.08f))
                                .fillMaxHeight()
                                .background(color.copy(alpha = 0.78f)),
                        )
                    }
                }
                TfSlider(
                    value = progress,
                    onValueChange = onSeek,
                    activeColor = Color.Transparent,
                    trackColor = Color.Transparent,
                    thumbColor = palette.inkBright,
                    modifier = Modifier.height(DesignTokens.Layout.chipRadiusDp),
                )
            }
            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
            Text(
                text = if (playing && progress < 0.99f) "实时" else String.format("%.1f 秒", (progress * record.totalMs) / 1000f),
                color = if (playing && progress < 0.99f) palette.stone else palette.ink2,
                fontSize = DesignTokens.TypeSize.dockLabel,
                fontWeight = if (playing && progress < 0.99f) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            segs.forEach { (label, frac, color) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(DesignTokens.Layout.dockCapsulePaddingDp))
                    Text(
                        text = "$label ${String.format("%.1fs", (frac * record.totalMs) / 1000f)}",
                        color = palette.ink3,
                        fontSize = 10.sp,
                    )
                }
            }
        }
    }
}

// ═════════════════════════════════════════════════════════════════════════════
// 5. 设置子页 (SettingsSubPage —— 1:1 复刻 Account.tsx 及全部 19 个 PWA 设置组件)
// ═════════════════════════════════════════════════════════════════════════════

private enum class SettingLight { Ok, Warn, Bad, Off }

private data class OnlineSourceItem(
    val key: String,
    val name: String,
    val enabled: Boolean,
    val lastAt: String? = null,
    val lastMs: Int = 0,
    val brand: String = "",
    val lastError: String = "",
)

private data class SubsonicServerItem(
    val id: String,
    val name: String,
    val type: String,
    val url: String,
    val user: String,
    val enabled: Boolean,
    val keep: Boolean = false,
    val keepMp3: Boolean = false,
    val castMp3: Boolean = false,
)

private data class HookTargetItem(
    val id: String,
    val provider: String,
    val name: String,
    val target: String,
    val enabled: Boolean,
    val events: List<String>,
    val keyword: String = "",
    val chatId: String = "",
    val threadId: Int = 0,
    val templates: Map<String, String> = emptyMap(),
    val statusText: String = "待测试",
    val statusOk: Boolean? = null,
)

private data class LogRowItem(
    val seq: Int,
    val time: String,
    val level: String, // "info" | "warn" | "error" | "debug"
    val message: String,
    val attrs: Map<String, String> = emptyMap(),
)

private data class AcquireLayoutOption(
    val id: String,
    val label: String,
    val sample: String,
)

@Composable
internal fun ListeningAbout(back: () -> Unit) {
    val palette = LocalPalette.current
    val app = LocalContext.current.applicationContext as? TrackFerryApp
    val layout = DesignTokens.Layout
    var funding by remember { mutableStateOf(FundingCache.current()) }
    var partners by remember { mutableStateOf(false) }
    LaunchedEffect(app) { if (app != null) funding = FundingCache.prefetch(app) }
    BackHandler(enabled = LocalTabActive.current && partners) { partners = false }
    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = layout.gutterDp, end = layout.gutterDp, top = layout.gutterDp,
            bottom = layout.dockHeightDp + layout.nowBarHeightDp + layout.sheetHandleWidthDp + navBarBottom()),
        verticalArrangement = Arrangement.spacedBy(layout.gutterDp),
    ) {
        item { GlassBackPill(label = "更多", onClick = back) }
        item { Text("关于", fontSize = DesignTokens.TypeSize.displayLarge, fontWeight = FontWeight.SemiBold, color = palette.inkBright) }
        item {
            LiquidGlassSurface(shape = RoundedCornerShape(layout.nowBarRadiusDp), elevation = layout.hairlineDp * 0,
                modifier = Modifier.fillMaxWidth().spec("listen.about", layout.nowBarRadiusDp)) {
                Column(Modifier.padding(layout.gutterDp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(layout.gutterDp)) {
                        Image(painterResource(R.drawable.fish_mark), "TrackFerry", Modifier.size(layout.listenOptionHeightDp))
                        Column(Modifier.weight(1f)) {
                            Image(painterResource(R.drawable.brand_wordmark), "TrackFerry",
                                Modifier.height(layout.controlSecondaryIconDp), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(palette.inkBright))
                            Text("小爱点歌，曲库优先", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                        }
                    }
                    Spacer(Modifier.height(layout.space2xlDp))
                    if (app != null) VersionUpdatesCard(app, false, "")
                    SettingThinDivider()
                    AboutDetails(app?.nativeUpdates?.status?.collectAsState()?.value?.server?.current.orEmpty(), funding) { partners = true }
                }
            }
        }
    }
    if (partners) Box(Modifier.fillMaxSize().background(palette.bg)) {
        PartnersFullScreen(funding, onBack = { partners = false }, backLabel = "关于")
    }
}

@Composable
private fun AboutDetails(serverVersion: String, funding: FundingViewData, openPartners: () -> Unit) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val layout = DesignTokens.Layout
    val sizes = DesignTokens.TypeSize
    val version = serverVersion.removePrefix("v").ifBlank { BuildConfig.VERSION_NAME }
    val base = "https://github.com/madrays/trackferry/releases/download/v$version"
    var open by remember { mutableStateOf(false) }
    val angle by animateFloatAsState(if (open) 180f else 0f, label = "AppsDlChev")
    Row(Modifier.fillMaxWidth().padding(vertical = layout.dockCapsulePaddingDp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable { open = !open }.padding(vertical = layout.dockCapsulePaddingDp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(layout.trackCoverRadiusDp)) {
            Text("下载应用", color = palette.ink2, fontSize = sizes.caption, fontWeight = FontWeight.SemiBold, maxLines = 1)
            TfVectorIcon(TfIcon.ChevronDown, palette.ink3, size = layout.dockBottomMarginDp, modifier = Modifier.rotate(angle))
        }
        Row(Modifier.clip(CircleShape).background(palette.ink.copy(alpha = 0.06f))
            .clickable { openExternalUrl(context, GITHUB_RELEASES_URL) }
            .padding(horizontal = layout.dockBottomMarginDp, vertical = layout.trackCoverRadiusDp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(layout.dockCapsulePaddingDp)) {
            Text("v$version", color = palette.inkBright, fontSize = sizes.micro, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text("所有版本 ↗", color = palette.ink2, fontSize = sizes.micro, maxLines = 1)
        }
    }
    AnimatedVisibility(visible = open) {
        Column(Modifier.fillMaxWidth().padding(top = layout.trackCoverRadiusDp), verticalArrangement = Arrangement.spacedBy(layout.trackCoverRadiusDp)) {
            data class Download(val title: String, val note: String, val files: List<Pair<String, String>>, val beta: Boolean = false)
            listOf(
                Download("安卓手机", "原生版，锁屏后台照样播；公测中，可能有不稳定的地方", listOf("APK" to "trackferry-android-$version.apk"), true),
                Download("Windows", "原生桌面端，公测中；首次安装若被拦，点「更多信息」→「仍要运行」", listOf("安装包" to "trackferry-windows-$version-x64-setup.exe"), true),
                Download("电视盒子", "大屏看曲库", listOf("64 位" to "trackferry-tv-$version-android-arm64-v8a.apk", "32 位" to "trackferry-tv-$version-android-armeabi-v7a.apk")),
                Download("飞牛 NAS", "应用中心直接装", listOf("x86" to "trackferry-$version-fnos-x86.fpk", "ARM" to "trackferry-$version-fnos-arm.fpk")),
            ).forEach { (title, note, files, beta) ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(layout.dockBottomMarginDp)).background(palette.elevated.copy(alpha = 0.5f))
                    .padding(horizontal = layout.dockBottomMarginDp, vertical = layout.playerCoverRadiusDp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(layout.spaceSmDp)) {
                            Text(title, color = palette.inkBright, fontSize = sizes.body, fontWeight = FontWeight.Medium)
                            if (beta) BetaTag()
                        }
                        Text(note, color = palette.ink3, fontSize = sizes.micro, lineHeight = sizes.microLineHeight)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(layout.sheetHandleHeightDp)) {
                        files.forEach { (label, file) ->
                            Text("↓ $label", color = palette.ink, fontSize = sizes.micro, fontWeight = FontWeight.Medium,
                                modifier = Modifier.clip(RoundedCornerShape(layout.playerCoverRadiusDp)).background(palette.elevated2)
                                    .clickable { openExternalUrl(context, "$base/$file") }
                                    .padding(horizontal = layout.playerCoverRadiusDp, vertical = layout.sheetHandleHeightDp))
                        }
                    }
                }
            }
            Text("安卓和 Windows 原生端还在公测（Beta），不保证稳定，升级前建议先备份服务端数据目录。电视盒子拿不准就装 32 位，老盒子也能跑；文件都在 GitHub Releases。",
                color = palette.ink3, fontSize = sizes.micro, lineHeight = sizes.captionLineHeight)
        }
    }
    SettingThinDivider()
    FundingAndCrewSection(funding = funding, onOpenPartners = openPartners)
    SettingThinDivider()
    Row(Modifier.fillMaxWidth().clickable { openExternalUrl(context, GITHUB_AUTHOR_URL) }.padding(top = layout.dockCapsulePaddingDp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Text("Crafted by ", color = palette.ink3, fontSize = sizes.micro)
        Text("madrays ↗", color = palette.ink2, fontSize = sizes.micro, fontWeight = FontWeight.Medium)
    }
}

private data class SettingsSnapshot(
    val libraryLoaded: Boolean = false,
    val xiaomiLoaded: Boolean = false,
    val feiniuLinked: Boolean = false,
    val feiniuServing: Boolean = false,
    val feiniuUrl: String = "",
    val feiniuServerName: String = "",
    val feiniuUser: String = "",
    val feiniuVersion: String = "",
    val feiniuLinkedAt: String = "",
    val feiniuLastScan: String = "",
    val feiniuTracks: Int? = null,
    val feiniuSyncInterval: String = "每 6 小时",
    val navidromeLinked: Boolean = false,
    val navidromeServing: Boolean = false,
    val navidromeUrl: String = "",
    val navidromeUser: String = "",
    val jellyfinLinked: Boolean = false,
    val jellyfinServing: Boolean = false,
    val jellyfinUrl: String = "",
    val jellyfinUser: String = "",
    val embyLinked: Boolean = false,
    val embyServing: Boolean = false,
    val embyUrl: String = "",
    val embyUser: String = "",
    val folderServing: Boolean = false,
    val folderTracks: Int? = null,
    val folderWhy: String = "",
    val folderScanInterval: String = "每 6 小时",
    val serverArtistCount: Int = 0,
    val customLibOrder: List<String> = listOf("feiniu", "navidrome", "jellyfin", "emby", "files"),
    val listsHome: String = "local",
    val castMp3: Boolean = false,
    val onlineQuality: String = "high",
    val qualitySpeakers: List<Triple<String, String, Boolean>> = emptyList(),
    val xiaomiLinked: Boolean = false,
    val xiaomiUserId: String = "",
    val xiaomiLinkedAt: String = "",
    val xiaomiTokenNote: String = "",
    val xiaomiLastPoll: String = "",
    val savedStreamUrl: String = "",
    val streamUrlFrom: String = "",
)

private object SettingsSnapshotCache {
    private val cache = mutableMapOf<String, SettingsSnapshot>()

    @Synchronized
    fun get(scope: String): SettingsSnapshot? = cache[scope]

    @Synchronized
    fun update(scope: String, transform: (SettingsSnapshot) -> SettingsSnapshot) {
        cache[scope] = transform(cache[scope] ?: SettingsSnapshot())
    }
}

@Composable
fun SettingsSubPage(
    performanceTier: PerformanceTier,
    serverConfig: ServerConfig,
    routeStatus: RouteStatus,
    discoveredServers: List<DiscoveredServer>,
    simulation: SandboxSimulationState,
    cacheUsedMb: Int,
    onSelectPerformanceTier: (PerformanceTier) -> Unit,
    onUpdateServerConfig: (ServerConfig) -> Unit,
    onRunRouteProbe: () -> Unit,
    onStartDiscovery: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenEqSheet: () -> Unit,
    onOpenQualitySheet: () -> Unit,
    onUpdateSimulation: ((SandboxSimulationState) -> SandboxSimulationState) -> Unit,
    onBack: () -> Unit,
) {
    val palette = LocalPalette.current
    val ctx = LocalContext.current
    val app = ctx.applicationContext as? TrackFerryApp
    val currentMe by (app?.currentMe?.collectAsState() ?: remember { mutableStateOf(com.trackferry.nativeapp.model.ClientMeInfo()) })
    val canSettings = currentMe.canSettings
    LaunchedEffect(app, serverConfig.deviceToken) { app?.refreshCurrentMe() }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var neteaseLinked by remember { mutableStateOf(false) }
    var neteaseUser by remember { mutableStateOf("") }
    var updateProxySaved by remember { mutableStateOf("") }
    var updatePackaged by remember { mutableStateOf(false) }
    var updateEarly by remember { mutableStateOf(false) }
    var editingHookId by remember { mutableStateOf<String?>(null) }
    var confirmDeleteHookId by remember { mutableStateOf<String?>(null) }
    var hookPreviewText by remember { mutableStateOf<String?>(null) }
    var hookSecretBanner by remember { mutableStateOf<String?>(null) }
    var expandedLogSeq by remember { mutableStateOf<Int?>(null) }
    var updateProxyOpen by remember { mutableStateOf(false) }
    var updateProxyDraft by remember { mutableStateOf("") }
    var updateProxyMsg by remember { mutableStateOf<String?>(null) }

    val cacheStatsState = app?.audioCacheManager?.cacheStats?.collectAsState()
    val cacheStats = cacheStatsState?.value
    val libraryState = app?.repository?.library?.collectAsState()
    val library = libraryState?.value

    // 所有设置卡片默认收起，单行展示要点（完全对齐 Setting.tsx）
    val expandedMap = remember { mutableStateMapOf<String, Boolean>() }
    val isExpanded: (String) -> Boolean = { id -> expandedMap[id] == true }
    val toggleCard: (String) -> Unit = { id ->
        app?.haptics?.lightTick()
        expandedMap[id] = !(expandedMap[id] == true)
    }
    var logsSheetOpen by remember { mutableStateOf(false) }
    var backupSheetOpen by remember { mutableStateOf(false) }
    var logQuery by remember { mutableStateOf("") }
    val openCard: (String) -> Unit = { id ->
        app?.haptics?.lightTick()
        expandedMap[id] = true
    }

    // ── 分组 0：客户端连接 状态 ──
    var lanDraft by remember(serverConfig.lanUrl) { mutableStateOf(serverConfig.lanUrl) }
    var wanDraft by remember(serverConfig.wanUrl) { mutableStateOf(serverConfig.wanUrl) }
    var pairCode by remember { mutableStateOf<String?>(null) }
    var authNotice by remember { mutableStateOf<String?>(null) }

    // ── 分组 1：曲库 状态（对齐 Account.tsx + Feiniu.tsx + LibraryServer.tsx + Folder.tsx + LibraryOrder.tsx + ListsSettings.tsx）──
    val defaultTrackCount = library?.totalTracks() ?: 0
    val defaultArtistCount = library?.totalArtists() ?: 0
    val liveMode = AdminApiHelper.isLive(app)
    val libraryPrefs = remember(ctx) { ctx.getSharedPreferences("library-visibility", android.content.Context.MODE_PRIVATE) }
    val libraryScope = serverConfig.serverId.ifBlank { serverConfig.lanUrl.ifBlank { serverConfig.wanUrl } }.hashCode().toString()
    val previousLibraries = remember(libraryScope) { libraryPrefs.getStringSet(libraryScope, null)?.toSet() }
    val cached = remember(libraryScope, liveMode) { if (liveMode) SettingsSnapshotCache.get(libraryScope) else null }
    var libraryReported by remember(libraryScope, liveMode) { mutableStateOf(cached?.libraryLoaded == true || !liveMode) }
    var libraryLoadFinished by remember(libraryScope, liveMode) { mutableStateOf(cached?.libraryLoaded == true || !liveMode) }
    var xiaomiReported by remember(libraryScope, liveMode) { mutableStateOf(cached?.xiaomiLoaded == true || !liveMode) }

    // 同时开着几个来源时，文件夹自己的歌数；只开文件夹时为 null，就是整个曲库的歌数
    var folderTracks by remember(libraryScope, liveMode) { mutableStateOf(cached?.folderTracks) }
    var serverArtistCount by remember(libraryScope, liveMode) { mutableIntStateOf(cached?.serverArtistCount ?: 0) }

    // 飞牛音乐（无真实连接时保持干净状态，不编造假内网 IP 与假账号）
    var feiniuLinked by remember(libraryScope, liveMode) { mutableStateOf(cached?.feiniuLinked ?: (previousLibraries?.contains("feiniu") == true)) }
    var feiniuServing by remember(libraryScope, liveMode) { mutableStateOf(cached?.feiniuServing ?: (previousLibraries?.contains("feiniu") == true)) }
    var feiniuUrl by remember(libraryScope, liveMode) { mutableStateOf(cached?.feiniuUrl.orEmpty()) }
    var feiniuServerName by remember(libraryScope, liveMode) { mutableStateOf(cached?.feiniuServerName.orEmpty()) }
    var feiniuUser by remember(libraryScope, liveMode) { mutableStateOf(cached?.feiniuUser.orEmpty()) }
    var feiniuVersion by remember(libraryScope, liveMode) { mutableStateOf(cached?.feiniuVersion.orEmpty()) }
    var feiniuLinkedAt by remember(libraryScope, liveMode) { mutableStateOf(cached?.feiniuLinkedAt.orEmpty()) }
    var feiniuLastScan by remember(libraryScope, liveMode) { mutableStateOf(cached?.feiniuLastScan.orEmpty()) }
    val feiniuDiscovered = remember { mutableStateListOf<Triple<String, String, Boolean>>() } // base, label, gate
    var feiniuDiscovering by remember { mutableStateOf(false) }
    var feiniuTracks by remember(libraryScope, liveMode) { mutableIntStateOf(cached?.feiniuTracks ?: defaultTrackCount) }
    var folderWhy by remember(libraryScope, liveMode) { mutableStateOf(cached?.folderWhy.orEmpty()) }
    var folderForgetMsg by remember { mutableStateOf<String?>(null) }
    var xiaomiLinkedAt by remember(libraryScope, liveMode) { mutableStateOf(cached?.xiaomiLinkedAt.orEmpty()) }
    var xiaomiTokenNote by remember(libraryScope, liveMode) { mutableStateOf(cached?.xiaomiTokenNote.orEmpty()) }
    var xiaomiLastPoll by remember(libraryScope, liveMode) { mutableStateOf(cached?.xiaomiLastPoll.orEmpty()) }
    var storageSongsPlace by remember { mutableStateOf("data") }
    var storageSongsCanCache by remember { mutableStateOf(false) }
    var storageTranscodePlace by remember { mutableStateOf("data") }
    var storageTranscodeCanCache by remember { mutableStateOf(false) }
    var storageCacheDir by remember { mutableStateOf("") }
    val acquirePlaces = remember { mutableStateListOf<QuadAcquirePlace>() }
    val acquireTasks = remember { mutableStateListOf<AcquireTaskItem>() }
    var showAcquireQueueDialog by remember { mutableStateOf(false) }
    var selectedAcquireTaskId by remember { mutableStateOf<String?>(null) }
    var acquireQueueBusy by remember { mutableStateOf(false) }
    var acquireQueueMsg by remember { mutableStateOf<String?>(null) }
    var acquireStatusReady by remember { mutableStateOf<Boolean?>(null) }
    var acquireEffectiveDir by remember { mutableStateOf("") }
    var acquireStatusError by remember { mutableStateOf("") }
    val acquireFromNames = remember { mutableStateListOf<String>() }
    val acquireTargetNames = remember { mutableStateListOf<String>() }
    var feiniuSyncInterval by remember(libraryScope, liveMode) { mutableStateOf(cached?.feiniuSyncInterval ?: "每 6 小时") }
    var feiniuEditing by remember { mutableStateOf(false) }
    var feiniuConfirmUnlink by remember { mutableStateOf(false) }
    var feiniuDraftUrl by remember { mutableStateOf("") }
    var feiniuDraftUser by remember { mutableStateOf("") }
    var feiniuDraftPw by remember { mutableStateOf("") }
    var feiniuShowCode by remember { mutableStateOf(false) }
    var feiniuDraftCode by remember { mutableStateOf("") }
    var feiniuSyncing by remember { mutableStateOf(false) }
    var feiniuNotice by remember { mutableStateOf<String?>(null) }
    var unlinkingLibKind by remember { mutableStateOf<String?>(null) }

    // Navidrome / Jellyfin / Emby（默认未连接，若上次已启用则先按缓存值占位避免首屏闪烁）
    var navidromeLinked by remember(libraryScope, liveMode) { mutableStateOf(cached?.navidromeLinked ?: (previousLibraries?.contains("navidrome") == true)) }
    var navidromeServing by remember(libraryScope, liveMode) { mutableStateOf(cached?.navidromeServing ?: (previousLibraries?.contains("navidrome") == true)) }
    var navidromeFormOpen by remember { mutableStateOf(false) }
    var navidromeUrl by remember(libraryScope, liveMode) { mutableStateOf(cached?.navidromeUrl.orEmpty()) }
    var navidromeUser by remember(libraryScope, liveMode) { mutableStateOf(cached?.navidromeUser.orEmpty()) }
    var navidromePw by remember { mutableStateOf("") }
    var navidromeConfirmUnlink by remember { mutableStateOf(false) }
    var navidromeNotice by remember { mutableStateOf<String?>(null) }

    var jellyfinLinked by remember(libraryScope, liveMode) { mutableStateOf(cached?.jellyfinLinked ?: (previousLibraries?.contains("jellyfin") == true)) }
    var jellyfinServing by remember(libraryScope, liveMode) { mutableStateOf(cached?.jellyfinServing ?: (previousLibraries?.contains("jellyfin") == true)) }
    var jellyfinFormOpen by remember { mutableStateOf(false) }
    var jellyfinUrl by remember(libraryScope, liveMode) { mutableStateOf(cached?.jellyfinUrl.orEmpty()) }
    var jellyfinByKey by remember { mutableStateOf(false) }
    var jellyfinUser by remember(libraryScope, liveMode) { mutableStateOf(cached?.jellyfinUser.orEmpty()) }
    var jellyfinSecret by remember { mutableStateOf("") }
    var jellyfinConfirmUnlink by remember { mutableStateOf(false) }
    var jellyfinNotice by remember { mutableStateOf<String?>(null) }

    var embyLinked by remember(libraryScope, liveMode) { mutableStateOf(cached?.embyLinked ?: (previousLibraries?.contains("emby") == true)) }
    var embyServing by remember(libraryScope, liveMode) { mutableStateOf(cached?.embyServing ?: (previousLibraries?.contains("emby") == true)) }
    var embyFormOpen by remember { mutableStateOf(false) }
    var embyUrl by remember(libraryScope, liveMode) { mutableStateOf(cached?.embyUrl.orEmpty()) }
    var embyByKey by remember { mutableStateOf(false) }
    var embyUser by remember(libraryScope, liveMode) { mutableStateOf(cached?.embyUser.orEmpty()) }
    var embySecret by remember { mutableStateOf("") }
    var embyConfirmUnlink by remember { mutableStateOf(false) }
    var embyNotice by remember { mutableStateOf<String?>(null) }

    // 音乐文件夹
    var folderServing by remember(libraryScope, liveMode) { mutableStateOf(cached?.folderServing ?: (previousLibraries?.contains("files") == true)) }
    var folderScanInterval by remember(libraryScope, liveMode) { mutableStateOf(cached?.folderScanInterval ?: "每 6 小时") }
    var folderScanning by remember { mutableStateOf(false) }
    var folderInfoExpanded by remember { mutableStateOf(false) }

    // 更多曲库折叠 & 来源顺序
    var showMoreLibraries by remember { mutableStateOf(false) }
    val activeLibraryKeys = buildList {
        if (feiniuServing) add("feiniu")
        if (navidromeServing) add("navidrome")
        if (jellyfinServing) add("jellyfin")
        if (embyServing) add("emby")
        if (folderServing) add("files")
    }
    val customLibOrder = remember(libraryScope, liveMode) {
        mutableStateListOf<String>().apply {
            addAll(cached?.customLibOrder ?: listOf("feiniu", "navidrome", "jellyfin", "emby", "files"))
        }
    }
    val visibleLibraries = if (libraryReported || previousLibraries == null) activeLibraryKeys.toSet() else previousLibraries
    val effectiveOrder = customLibOrder.filter { it in visibleLibraries }
    LaunchedEffect(libraryScope, libraryReported, activeLibraryKeys) {
        if (libraryReported && canSettings) libraryPrefs.edit().putStringSet(libraryScope, activeLibraryKeys.toSet()).apply()
    }

    // 收藏和歌单（对齐 ListsSettings.tsx）
    var listsHome by remember(libraryScope, liveMode) { mutableStateOf(cached?.listsHome ?: "local") } // "local" | "server"
    var pendingListsHome by remember { mutableStateOf<String?>(null) }
    var listsCopiedMsg by remember { mutableStateOf<String?>(null) }
    val hasActiveServerLib = feiniuServing || navidromeServing || jellyfinServing || embyServing

    // ── 分组 2：播放 —— 音质（对齐 QualityCard.tsx，持久化至 AppPreferences）──
    var webBitrate by remember { mutableIntStateOf(app?.preferences?.loadWebBitrate() ?: 0) } // 0=原文件, 320, 192, 128
    var webCodec by remember { mutableStateOf(app?.preferences?.loadWebCodec() ?: "aac") } // "mp3" | "aac"
    var castMp3 by remember(libraryScope, liveMode) { mutableStateOf(cached?.castMp3 ?: false) }
    val qualitySpeakers = remember(libraryScope, liveMode) {
        mutableStateListOf<Triple<String, String, Boolean>>().apply {
            cached?.qualitySpeakers?.let(::addAll)
        }
    }
    var onlineQuality by remember(libraryScope, liveMode) { mutableStateOf(cached?.onlineQuality ?: "high") } // "high" | "standard"

    // ── 分组 3：小爱音箱 状态（对齐 Account.tsx + AddressCard.tsx + Listening.tsx + Playing.tsx）──
    var xiaomiLinked by remember(libraryScope, liveMode) { mutableStateOf(cached?.xiaomiLinked ?: false) }
    var xiaomiUserId by remember(libraryScope, liveMode) { mutableStateOf(cached?.xiaomiUserId.orEmpty()) }
    var confirmUnlinkXiaomi by remember { mutableStateOf(false) }
    var xiaomiNotice by remember { mutableStateOf<String?>(null) }

    var savedStreamUrl by remember(libraryScope, liveMode, serverConfig.lanUrl) {
        mutableStateOf(cached?.savedStreamUrl?.takeIf { it.isNotBlank() } ?: serverConfig.lanUrl)
    }
    var draftStreamUrl by remember(savedStreamUrl) { mutableStateOf(savedStreamUrl) }
    var streamUrlFrom by remember(libraryScope, liveMode) { mutableStateOf(cached?.streamUrlFrom.orEmpty()) }
    var streamUrlTesting by remember { mutableStateOf(false) }
    var streamUrlResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    // 离开设置页时把最新首屏摘要写入内存快照，避免下次进设置时开关和状态闪烁跳动
    DisposableEffect(libraryScope, liveMode) {
        onDispose {
            if (liveMode && (libraryReported || xiaomiReported)) {
                SettingsSnapshotCache.update(libraryScope) { old ->
                    old.copy(
                        libraryLoaded = old.libraryLoaded || libraryReported,
                        xiaomiLoaded = old.xiaomiLoaded || xiaomiReported,
                        feiniuLinked = feiniuLinked,
                        feiniuServing = feiniuServing,
                        feiniuUrl = feiniuUrl,
                        feiniuServerName = feiniuServerName,
                        feiniuUser = feiniuUser,
                        feiniuVersion = feiniuVersion,
                        feiniuLinkedAt = feiniuLinkedAt,
                        feiniuLastScan = feiniuLastScan,
                        feiniuTracks = feiniuTracks,
                        feiniuSyncInterval = feiniuSyncInterval,
                        navidromeLinked = navidromeLinked,
                        navidromeServing = navidromeServing,
                        navidromeUrl = navidromeUrl,
                        navidromeUser = navidromeUser,
                        jellyfinLinked = jellyfinLinked,
                        jellyfinServing = jellyfinServing,
                        jellyfinUrl = jellyfinUrl,
                        jellyfinUser = jellyfinUser,
                        embyLinked = embyLinked,
                        embyServing = embyServing,
                        embyUrl = embyUrl,
                        embyUser = embyUser,
                        folderServing = folderServing,
                        folderTracks = folderTracks,
                        folderWhy = folderWhy,
                        folderScanInterval = folderScanInterval,
                        serverArtistCount = serverArtistCount,
                        customLibOrder = customLibOrder.toList(),
                        listsHome = listsHome,
                        castMp3 = castMp3,
                        onlineQuality = onlineQuality,
                        qualitySpeakers = qualitySpeakers.toList(),
                        xiaomiLinked = xiaomiLinked,
                        xiaomiUserId = xiaomiUserId,
                        xiaomiLinkedAt = xiaomiLinkedAt,
                        xiaomiTokenNote = xiaomiTokenNote,
                        xiaomiLastPoll = xiaomiLastPoll,
                        savedStreamUrl = savedStreamUrl,
                        streamUrlFrom = streamUrlFrom,
                    )
                }
            }
        }
    }

    var listenOn by remember { mutableStateOf(true) }
    var listenIntervalSec by remember { mutableStateOf("1 秒") }
    var listenIdleOn by remember { mutableStateOf(true) }
    var listenQuietMin by remember { mutableIntStateOf(10) }
    var listenIdleSec by remember { mutableStateOf("6 秒") }
    var listenTogether by remember { mutableStateOf(true) }
    var listenSleepOn by remember { mutableStateOf(false) }
    var listenSleepFrom by remember { mutableStateOf("01:00") }
    var listenSleepTo by remember { mutableStateOf("07:00") }
    var listenSleepError by remember { mutableStateOf<String?>(null) }

    var playingSingleRandom by remember { mutableStateOf(true) }
    var playingPool by remember { mutableStateOf("library") } // "library" | "favorites"
    var playingHours by remember { mutableStateOf("3 小时") }

    // ── 分组 4：找歌 状态（严格对齐后端 4 个内置在线音源，不再编造 qq）──
    val onlineSources = remember {
        mutableStateListOf(
            OnlineSourceItem("kuwo", "酷我", true, lastAt = null, lastMs = 0),
            OnlineSourceItem("kugou", "酷狗", true, lastAt = null, lastMs = 0),
            OnlineSourceItem("migu", "咪咕", true, lastAt = null, lastMs = 0),
            OnlineSourceItem("netease", "网易云", true, lastAt = null, lastMs = 0),
        )
    }
    var fillMetaOn by remember { mutableStateOf(true) }
    var cacheSongsOn by remember { mutableStateOf(true) }
    var cachedSongsCount by remember { mutableIntStateOf(12) }
    var cachedSongsMb by remember { mutableIntStateOf(86) }
    var serverCacheLimitMb by remember { mutableIntStateOf(4096) }

    val subsonicServers = remember { mutableStateListOf<SubsonicServerItem>() }
    var subsonicMax by remember { mutableIntStateOf(8) }
    var showAddSubsonic by remember { mutableStateOf(false) }
    var subDraftUrl by remember { mutableStateOf("") }
    var subDraftUser by remember { mutableStateOf("") }
    var subDraftPw by remember { mutableStateOf("") }
    var subDraftName by remember { mutableStateOf("") }
    var subProbePassed by remember { mutableStateOf(false) }
    var subProbeNote by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var subDroppingId by remember { mutableStateOf<String?>(null) }
    var subNoteExpanded by remember { mutableStateOf(false) }

    // 转存（AcquireCard.tsx：默认值对齐 flat + lrc=true，路径 /data/downloads + cache）
    val acquireLayouts = remember {
        listOf(
            AcquireLayoutOption("flat", "歌手 - 歌名", "周杰伦 - 晴天.flac"),
            AcquireLayoutOption("title_first", "歌名 - 歌手", "晴天 - 周杰伦.flac"),
            AcquireLayoutOption("artist_dir", "歌手 / 歌手 - 歌名", "周杰伦/周杰伦 - 晴天.flac"),
            AcquireLayoutOption("nested", "歌手 / 专辑 / 歌手 - 歌名", "周杰伦/叶惠美/周杰伦 - 晴天.flac"),
            AcquireLayoutOption("track_nested", "歌手 / 专辑 / 曲号 - 歌名", "周杰伦/叶惠美/03 - 晴天.flac"),
        )
    }
    var acquirePlace by remember { mutableStateOf("music") }
    var acquireAutoFav by remember { mutableStateOf(true) }
    var acquireAutoPlaylist by remember { mutableStateOf(true) }
    var acquireAutoScan by remember { mutableStateOf(true) }
    var acquireQuality by remember { mutableStateOf("lossless") } // "lossless" | "high"
    var acquireDupPolicy by remember { mutableStateOf("skip") } // "skip" | "upgrade"
    var acquireLayoutId by remember { mutableStateOf("flat") }
    var acquireSubdir by remember { mutableStateOf("") }
    var acquireSubdirSaved by remember { mutableStateOf("") }
    var acquireSubdirDirty by remember { mutableStateOf(false) }
    var acquireEmbedTags by remember { mutableStateOf(true) }
    var acquireEmbedCover by remember { mutableStateOf(true) }
    var acquireAlbumCover by remember { mutableStateOf(false) }
    var acquireEmbedLyrics by remember { mutableStateOf(true) }
    var acquireLrc by remember { mutableStateOf(true) }
    var acquireScanNote by remember { mutableStateOf<String?>(null) }
    var acquireSavedCount by remember { mutableIntStateOf(0) }
    var acquireSavedMb by remember { mutableIntStateOf(0) }

    // 歌曲热评（Comments.tsx）
    var commentsOn by remember { mutableStateOf(true) }
    var commentsCovers by remember { mutableStateOf(true) }

    // ── 分组 5：设备与安全 状态（主题状态绑定 TrackFerryApp 全局持久化，不再局部假 remember）──
    var transcodeMb by remember { mutableIntStateOf(24) }
    var coversMb by remember { mutableIntStateOf(18) }
    var thumbsMb by remember { mutableIntStateOf(9) }
    var cacheClearSure by remember { mutableStateOf<String?>(null) }
    var cacheNotice by remember { mutableStateOf<String?>(null) }

    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val appThemeModeState = app?.themeMode?.collectAsState()
    val appLightPresetState = app?.lightPreset?.collectAsState()
    val appDarkPresetState = app?.darkPreset?.collectAsState()
    val themeMode = appThemeModeState?.value ?: "system"
    val lightPreset = appLightPresetState?.value?.key ?: "mist"
    val darkPreset = appDarkPresetState?.value?.key ?: "night"

    var deviceName by remember { mutableStateOf("Android 手机") }
    var deviceNameDraft by remember { mutableStateOf("Android 手机") }
    var deviceNameMsg by remember { mutableStateOf<String?>(null) }

    var haEnabled by remember { mutableStateOf(false) }
    var haHasToken by remember { mutableStateOf(false) }
    var haConnected by remember { mutableIntStateOf(0) }
    var haGeneratedToken by remember { mutableStateOf<String?>(null) }
    var haAskingRotate by remember { mutableStateOf(false) }
    var haCopied by remember { mutableStateOf(false) }

    val hookTargets = remember { mutableStateListOf<HookTargetItem>() }
    var addingHookProvider by remember { mutableStateOf<String?>(null) }
    var hookDraftUrl by remember { mutableStateOf("") }
    var hookDraftToken by remember { mutableStateOf("") }
    var hookDraftChat by remember { mutableStateOf("") }
    var hookDraftThread by remember { mutableStateOf("") }
    var hookDraftSigning by remember { mutableStateOf("") }
    var hookDraftKeyword by remember { mutableStateOf("") }
    var hookDraftName by remember { mutableStateOf("") }
    var hookFormError by remember { mutableStateOf<String?>(null) }
    val hookDraftEvents = remember { mutableStateListOf("song.failed", "song.missing", "list.sync_failed") }
    var hookHelpExpanded by remember { mutableStateOf(false) }

    var logLevelFilter by remember { mutableStateOf("") }
    var logPaused by remember { mutableStateOf(false) }
    var diagToast by remember { mutableStateOf<String?>(null) }
    val logTopics = remember { mutableStateListOf<String>() }
    val logEntries = remember {
        demoSeed(app) { listOf(
            LogRowItem(4, "18:45:12", "info", "路由就绪 · ${routeStatus.kind.label} (${routeStatus.latencyMs}ms)"),
            LogRowItem(3, "18:44:50", "info", "曲库同步完成 · 共 $defaultTrackCount 首曲目"),
            LogRowItem(2, "18:42:08", "debug", "在线音源检查 · 酷我 186ms"),
            LogRowItem(1, "18:40:01", "info", "音频缓存目录挂载完成 · 上限 ${serverConfig.cacheLimitMb} MB"),
        ) }
    }

    var backupTab by remember { mutableStateOf("export") } // "export" | "import"
    var bkSettings by remember { mutableStateOf(true) }
    var bkDevices by remember { mutableStateOf(true) }
    var bkSubsonic by remember { mutableStateOf(true) }
    var bkAlarms by remember { mutableStateOf(true) }
    var bkCreds by remember { mutableStateOf(false) }
    var backupToast by remember { mutableStateOf<String?>(null) }

    var showChangePwForm by remember { mutableStateOf(false) }
    var curPw by remember { mutableStateOf("") }
    var nextPw by remember { mutableStateOf("") }
    var pwMsg by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    // ── 分组 6：关于 状态（对齐 Account.tsx About）──
    var serverVersionText by remember { mutableStateOf(BuildConfig.VERSION_NAME) }

    fun parseLogRow(row: JSONObject, fallbackSeq: Int): LogRowItem {
        val ts = row.optString("time").let { if (it.length >= 19) it.substring(11, 19) else it }
        val topic = row.optString("topic").trim()
        val msg = row.optString("msg").ifBlank { row.optString("message", "") }
        val attrsMap = linkedMapOf<String, String>()
        row.optJSONObject("attrs")?.let { a ->
            val keys = a.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                attrsMap[k] = a.opt(k)?.toString().orEmpty()
            }
        }
        return LogRowItem(
            seq = row.optInt("seq", fallbackSeq),
            time = ts.ifBlank { "--:--:--" },
            level = row.optString("level", "info").lowercase(),
            message = if (topic.isNotBlank() && !msg.startsWith(topic)) "$topic　$msg" else msg,
            attrs = attrsMap,
        )
    }

    fun parseServerLogs(obj: JSONObject) {
        val arr = obj.optJSONArray("entries") ?: obj.optJSONArray("logs") ?: return
        val topicsSet = linkedSetOf<String>()
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val topic = row.optString("topic").trim()
                if (topic.isNotBlank()) topicsSet.add(topic)
                add(parseLogRow(row, i + 1))
            }
        }
        // 后端已按最新在前返回，绝不再二次 reversed()
        logEntries.clear()
        logEntries.addAll(parsed)
        logTopics.clear()
        logTopics.addAll(topicsSet)
    }

    fun parseSecMs(label: String): Long {
        val sec = label.removeSuffix(" 秒").trim().toDoubleOrNull() ?: 1.0
        return (sec * 1000.0).toLong()
    }

    fun formatSecLabel(ms: Long): String {
        val sec = ms / 1000.0
        return if (sec % 1.0 == 0.0) "${sec.toInt()} 秒" else "$sec 秒"
    }

    fun pushListeningSettings(
        on: Boolean = listenOn,
        intervalLabel: String = listenIntervalSec,
        idleOn: Boolean = listenIdleOn,
        quietMin: Int = listenQuietMin,
        idleLabel: String = listenIdleSec,
        together: Boolean = listenTogether,
        sleepOn: Boolean = listenSleepOn,
        sleepFrom: String = listenSleepFrom,
        sleepTo: String = listenSleepTo,
    ) {
        if (!AdminApiHelper.isLive(app)) return
        val intervalMs = parseSecMs(intervalLabel)
        val idleMs = maxOf(parseSecMs(idleLabel), intervalMs)
        scope.launch {
            val body = JSONObject()
                .put("listen", on)
                .put("interval_ms", intervalMs)
                .put("idle", idleOn)
                .put("quiet_min", quietMin)
                .put("idle_ms", idleMs)
                .put("together", together)
                .put("sleep", sleepOn)
                .put("sleep_from", sleepFrom)
                .put("sleep_to", sleepTo)
            AdminApiHelper.requestJson(app, "PUT", "/api/listening", body)
        }
    }

    fun pushPlayingSettings(
        singleRandom: Boolean = playingSingleRandom,
        pool: String = playingPool,
        hoursLabel: String = playingHours,
    ) {
        if (!AdminApiHelper.isLive(app)) return
        val hours = if (hoursLabel == "不限") 0 else hoursLabel.removeSuffix(" 小时").trim().toIntOrNull() ?: 3
        scope.launch {
            val body = JSONObject()
                .put("single", singleRandom)
                .put("pool", pool)
                .put("hours", hours)
            AdminApiHelper.requestJson(app, "PUT", "/api/playing", body)
        }
    }

    fun applyAcquireOverview(obj: JSONObject, tasksOnly: Boolean = false) {
        if (!tasksOnly) {
            obj.optJSONObject("settings")?.let { st ->
                st.optString("place").takeIf { it.isNotBlank() }?.let { acquirePlace = it }
                acquireAutoFav = st.optBoolean("auto_favorite", acquireAutoFav)
                acquireAutoPlaylist = st.optBoolean("auto_playlist", acquireAutoPlaylist)
                acquireAutoScan = st.optBoolean("auto_scan", acquireAutoScan)
                st.optString("prefer_quality").takeIf { it.isNotBlank() }?.let { acquireQuality = it }
                st.optString("duplicate_policy").takeIf { it.isNotBlank() }?.let { acquireDupPolicy = it }
                st.optString("layout").takeIf { it.isNotBlank() }?.let { acquireLayoutId = it }
                val remoteSubdir = st.optString("subdir", "")
                acquireSubdirSaved = remoteSubdir
                if (!acquireSubdirDirty) {
                    acquireSubdir = remoteSubdir
                }
                acquireEmbedTags = st.optBoolean("embed_tags", acquireEmbedTags)
                acquireEmbedCover = st.optBoolean("embed_cover", acquireEmbedCover)
                acquireAlbumCover = st.optBoolean("save_album_cover", acquireAlbumCover)
                acquireEmbedLyrics = st.optBoolean("embed_lyrics", acquireEmbedLyrics)
                acquireLrc = st.optBoolean("lrc", acquireLrc)
            }
        }
        obj.optJSONObject("status")?.let { st ->
            if (st.has("ready")) acquireStatusReady = st.optBoolean("ready", false)
            acquireEffectiveDir = st.optString("effective_dir").ifBlank { st.optString("dir") }
            acquireStatusError = st.optString("error")
            acquireSavedCount = st.optInt("downloaded_files", st.optInt("files", 0))
            acquireSavedMb = (st.optLong("downloaded_bytes", st.optLong("bytes", 0L)) / (1024L * 1024L)).toInt()
            val fromArr = st.optJSONArray("from")
            if (fromArr != null) {
                acquireFromNames.clear()
                for (i in 0 until fromArr.length()) {
                    val f = fromArr.optJSONObject(i) ?: continue
                    val nm = f.optString("name").ifBlank { f.optString("source") }
                    if (nm.isNotBlank()) acquireFromNames.add(nm)
                }
            }
            val targetArr = st.optJSONArray("targets")
            if (targetArr != null) {
                acquireTargetNames.clear()
                for (i in 0 until targetArr.length()) {
                    val tg = targetArr.optJSONObject(i) ?: continue
                    val nm = tg.optString("name").ifBlank { tg.optString("kind") }
                    if (nm.isNotBlank()) acquireTargetNames.add(nm)
                }
            }
            val plArr = st.optJSONArray("places")
            if (plArr != null) {
                acquirePlaces.clear()
                for (i in 0 until plArr.length()) {
                    val p = plArr.optJSONObject(i) ?: continue
                    val id = p.optString("id").ifBlank { continue }
                    val label = p.optString("label").ifBlank { id }
                    val root = p.optString("root")
                    val says = p.optString("says")
                    val ok = p.optBoolean("mounted", true) && p.optBoolean("writable", true)
                    acquirePlaces.add(QuadAcquirePlace(id, label, root, says, ok))
                }
            }
        }
        parseAcquireTasksJson(obj)?.let { parsed ->
            acquireTasks.clear()
            acquireTasks.addAll(parsed)
        }
    }

    fun refreshAcquireOverview(onDone: ((String?) -> Unit)? = null) {
        if (!AdminApiHelper.isLive(app)) {
            onDone?.invoke(null)
            return
        }
        scope.launch {
            AdminApiHelper.requestJson(app, "GET", "/api/acquire")
                .onSuccess { obj ->
                    applyAcquireOverview(obj)
                    onDone?.invoke(null)
                }
                .onFailure { err ->
                    onDone?.invoke(err.message ?: "刷新转存队列失败")
                }
        }
    }

    fun retryAcquireTasks(taskId: String = "", closeDetailOnSuccess: Boolean = false) {
        if (acquireQueueBusy) return
        if (!AdminApiHelper.isLive(app)) {
            val updated = acquireTasks.map { t ->
                if (t.isFailed && (taskId.isBlank() || t.id == taskId)) {
                    t.copy(status = "queued", message = "", updatedMs = System.currentTimeMillis())
                } else t
            }
            acquireTasks.clear()
            acquireTasks.addAll(sortAcquireTasks(updated))
            acquireQueueMsg = if (taskId.isBlank()) "已重新排队失败任务（演示）" else "已重新排队这首歌（演示）"
            if (closeDetailOnSuccess) selectedAcquireTaskId = null
            return
        }
        acquireQueueBusy = true
        acquireQueueMsg = null
        scope.launch {
            val body = JSONObject().apply {
                if (taskId.isNotBlank()) put("id", taskId)
            }
            AdminApiHelper.requestJson(app, "POST", "/api/acquire/tasks/retry", body)
                .onSuccess { res ->
                    res.optJSONObject("overview")?.let(::applyAcquireOverview) ?: refreshAcquireOverview()
                    val msg = if (taskId.isBlank()) "已重新排队失败任务" else "已重新排队这首歌"
                    acquireQueueMsg = msg
                    acquireScanNote = msg
                    if (closeDetailOnSuccess) selectedAcquireTaskId = null
                }
                .onFailure { err ->
                    val msg = err.message ?: "重试失败"
                    acquireQueueMsg = msg
                    acquireScanNote = msg
                }
            acquireQueueBusy = false
        }
    }

    fun clearFinishedAcquireTasks() {
        if (acquireQueueBusy) return
        if (!AdminApiHelper.isLive(app)) {
            val kept = acquireTasks.filter { it.isActive }
            acquireTasks.clear()
            acquireTasks.addAll(kept)
            acquireQueueMsg = "已清理已完成记录（演示）"
            if (selectedAcquireTaskId != null && acquireTasks.none { it.id == selectedAcquireTaskId }) {
                selectedAcquireTaskId = null
            }
            return
        }
        acquireQueueBusy = true
        acquireQueueMsg = null
        scope.launch {
            AdminApiHelper.requestJson(app, "DELETE", "/api/acquire/tasks")
                .onSuccess { res ->
                    res.optJSONObject("overview")?.let(::applyAcquireOverview) ?: refreshAcquireOverview()
                    val removed = res.optInt("removed", 0)
                    val msg = if (removed > 0) "已清理 $removed 条已完成记录" else "没有可清理的已完成记录"
                    acquireQueueMsg = msg
                    acquireScanNote = msg
                    if (selectedAcquireTaskId != null && acquireTasks.none { it.id == selectedAcquireTaskId }) {
                        selectedAcquireTaskId = null
                    }
                }
                .onFailure { err ->
                    val msg = err.message ?: "清理失败"
                    acquireQueueMsg = msg
                    acquireScanNote = msg
                }
            acquireQueueBusy = false
        }
    }

    fun pushAcquireSettings(includeSubdir: Boolean = false, onSuccessNote: String? = null) {
        if (!AdminApiHelper.isLive(app)) {
            if (includeSubdir) {
                acquireSubdirSaved = acquireSubdir.trim()
                acquireSubdirDirty = false
            }
            if (onSuccessNote != null) acquireScanNote = onSuccessNote
            return
        }
        val subdirToSend = if (includeSubdir) acquireSubdir.trim() else acquireSubdirSaved
        scope.launch {
            val body = JSONObject()
                .put("place", acquirePlace)
                .put("auto_favorite", acquireAutoFav)
                .put("auto_playlist", acquireAutoPlaylist)
                .put("auto_scan", acquireAutoScan)
                .put("prefer_quality", acquireQuality)
                .put("duplicate_policy", acquireDupPolicy)
                .put("layout", acquireLayoutId)
                .put("subdir", subdirToSend)
                .put("embed_tags", acquireEmbedTags)
                .put("embed_cover", acquireEmbedCover)
                .put("save_album_cover", acquireAlbumCover)
                .put("embed_lyrics", acquireEmbedLyrics)
                .put("lrc", acquireLrc)
            AdminApiHelper.requestJson(app, "PUT", "/api/acquire/settings", body)
                .onSuccess {
                    if (includeSubdir) {
                        acquireSubdirSaved = subdirToSend
                        acquireSubdirDirty = false
                    }
                    applyAcquireOverview(it, tasksOnly = false)
                    if (onSuccessNote != null) acquireScanNote = onSuccessNote
                }
                .onFailure { err -> acquireScanNote = err.message ?: "保存转存设置失败" }
        }
    }

    val acquireActiveCount = acquireTasks.count { it.isActive }
    val acquireWatching = showAcquireQueueDialog || isExpanded("acquire")
    LaunchedEffect(acquireWatching, acquireActiveCount, liveMode) {
        if (!liveMode || !acquireWatching) return@LaunchedEffect
        AdminApiHelper.requestJson(app, "GET", "/api/acquire").onSuccess { applyAcquireOverview(it, tasksOnly = true) }
        while (acquireTasks.any { it.isActive }) {
            delay(2_400L)
            AdminApiHelper.requestJson(app, "GET", "/api/acquire").onSuccess { applyAcquireOverview(it, tasksOnly = true) }
        }
    }

    var storageDataDir by remember { mutableStateOf("/data") }
    var storageFreeBytes by remember { mutableStateOf(0L) }
    var storageTotalBytes by remember { mutableStateOf(0L) }
    var xiaomiLoginOpen by remember { mutableStateOf(false) }
    var xiaomiLoginTab by remember { mutableStateOf("qr") }
    var xiaomiQrBytes by remember { mutableStateOf<ByteArray?>(null) }
    var xiaomiQrState by remember { mutableStateOf("") }
    var xiaomiPwUser by remember { mutableStateOf("") }
    var xiaomiPwPass by remember { mutableStateOf("") }
    var xiaomiPwChallenge by remember { mutableStateOf("") } // "" | "captcha" | "verify"
    var xiaomiPwCaptchaBytes by remember { mutableStateOf<ByteArray?>(null) }
    var xiaomiPwCode by remember { mutableStateOf("") }
    var neteaseQrUrl by remember { mutableStateOf("") }
    var neteaseQrState by remember { mutableStateOf("") }
    var neteaseLoginErr by remember { mutableStateOf<String?>(null) }
    var backupPreviewNote by remember { mutableStateOf<String?>(null) }
    var backupPendingJson by remember { mutableStateOf<String?>(null) }
    var backupDryRunSummary by remember { mutableStateOf<String?>(null) }

    fun triggerDownloadDiagnostics(onToast: (String) -> Unit = {}) {
        if (!AdminApiHelper.isLive(app)) {
            val msg = "脱敏诊断包已准备好（演示）"
            diagToast = msg
            onToast(msg)
            return
        }
        diagToast = "正在导出脱敏诊断包…"
        onToast("正在导出脱敏诊断包…")
        scope.launch {
            AdminApiHelper.requestBytes(app, "GET", "/api/diagnostics")
                .onSuccess { bytes ->
                    val file = java.io.File(ctx.cacheDir, "trackferry-diagnostics.txt")
                    runCatching { file.writeBytes(bytes) }
                    clipboard.setText(AnnotatedString(bytes.decodeToString().take(80_000)))
                    val msg = "已导出脱敏诊断包（${bytes.size / 1024} KB，已写入缓存并复制）"
                    diagToast = msg
                    onToast(msg)
                }
                .onFailure { err ->
                    val msg = err.message ?: "导出诊断包失败"
                    diagToast = msg
                    onToast(msg)
                }
        }
    }

    fun parseEveryMinutes(label: String): Int = when (label) {
        "每 5 分钟" -> 5
        "每 15 分钟" -> 15
        "每 30 分钟" -> 30
        "每 1 小时" -> 60
        "每 3 小时" -> 180
        "每 6 小时" -> 360
        "每 12 小时" -> 720
        "每 24 小时" -> 1440
        else -> 0
    }

    fun formatEveryMinutes(minutes: Int): String = when (minutes) {
        5 -> "每 5 分钟"
        15 -> "每 15 分钟"
        30 -> "每 30 分钟"
        60 -> "每 1 小时"
        180 -> "每 3 小时"
        360 -> "每 6 小时"
        720 -> "每 12 小时"
        1440 -> "每 24 小时"
        else -> "关"
    }

    fun formatDiskSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val tb = 1024.0 * 1024.0 * 1024.0 * 1024.0
        val gb = 1024.0 * 1024.0 * 1024.0
        val mb = 1024.0 * 1024.0
        return when {
            bytes >= tb -> String.format(java.util.Locale.US, "%.1f TB", bytes / tb)
            bytes >= gb -> String.format(java.util.Locale.US, "%.1f GB", bytes / gb)
            else -> String.format(java.util.Locale.US, "%.0f MB", bytes / mb)
        }
    }

    fun pushLibraryEvery(minutes: Int) {
        if (!AdminApiHelper.isLive(app)) return
        scope.launch {
            AdminApiHelper.requestJson(app, "PUT", "/api/library/every", JSONObject().put("minutes", minutes))
        }
    }

    fun pushLibraryOrder(order: List<String>) {
        if (!AdminApiHelper.isLive(app)) return
        // 后端 SourceFiles 键名就是 "files"，且强校验 order 仅含当前已启用的来源
        scope.launch {
            AdminApiHelper.requestJson(app, "PUT", "/api/library/sources", JSONObject().put("order", JSONArray(order)))
        }
    }

    fun pushMediaServerConnect(
        kind: String,
        url: String,
        user: String,
        secret: String,
        byKey: Boolean,
        onResult: (Boolean, String) -> Unit,
    ) {
        if (!AdminApiHelper.isLive(app)) {
            onResult(true, "连上了，正在设为曲库（演示）")
            return
        }
        scope.launch {
            val body = JSONObject().put("url", url.trim())
            if (byKey) {
                body.put("key", secret.trim())
                if (user.isNotBlank()) body.put("user", user.trim())
            } else {
                body.put("user", user.trim()).put("password", secret)
            }
            AdminApiHelper.requestJson(app, "POST", "/api/library/servers/$kind", body)
                .onSuccess { res ->
                    val rep = res.optJSONObject("report")
                    val ok = rep?.optBoolean("ok", true) ?: true
                    if (ok) {
                        SettingsSnapshotCache.update(libraryScope) { old ->
                            when (kind) {
                                "navidrome" -> old.copy(navidromeLinked = true, navidromeServing = true, navidromeUrl = url.trim(), navidromeUser = user.trim())
                                "jellyfin" -> old.copy(jellyfinLinked = true, jellyfinServing = true, jellyfinUrl = url.trim(), jellyfinUser = user.trim())
                                "emby" -> old.copy(embyLinked = true, embyServing = true, embyUrl = url.trim(), embyUser = user.trim())
                                else -> old
                            }
                        }
                        onResult(true, "连上了，正在同步曲库")
                    } else {
                        val errMsg = rep?.optString("error").orEmpty().ifBlank {
                            val steps = rep?.optJSONArray("steps")
                            val failed = if (steps != null) {
                                (0 until steps.length()).mapNotNull { steps.optJSONObject(it) }
                                    .firstOrNull { !it.optBoolean("ok", true) }
                                    ?.optString("detail")
                            } else null
                            failed.orEmpty().ifBlank { "连接未通过，请检查地址与账号" }
                        }
                        onResult(false, errMsg)
                    }
                }
                .onFailure { err -> onResult(false, err.message ?: "连接失败") }
        }
    }

    fun pushMediaServerUnlink(kind: String) {
        if (unlinkingLibKind == kind) return
        fun applyUnlinked() {
            when (kind) {
                "feiniu" -> {
                    feiniuLinked = false
                    feiniuServing = false
                    feiniuConfirmUnlink = false
                    feiniuEditing = false
                    feiniuNotice = "已断开飞牛音乐"
                    expandedMap["feiniu"] = false
                }
                "navidrome" -> {
                    navidromeLinked = false
                    navidromeServing = false
                    navidromeConfirmUnlink = false
                    navidromeFormOpen = false
                    navidromeNotice = "已断开 Navidrome"
                    expandedMap["navidrome"] = false
                }
                "jellyfin" -> {
                    jellyfinLinked = false
                    jellyfinServing = false
                    jellyfinConfirmUnlink = false
                    jellyfinFormOpen = false
                    jellyfinNotice = "已断开 Jellyfin"
                    expandedMap["jellyfin"] = false
                }
                "emby" -> {
                    embyLinked = false
                    embyServing = false
                    embyConfirmUnlink = false
                    embyFormOpen = false
                    embyNotice = "已断开 Emby"
                    expandedMap["emby"] = false
                }
            }
            SettingsSnapshotCache.update(libraryScope) { old ->
                when (kind) {
                    "feiniu" -> old.copy(feiniuLinked = false, feiniuServing = false)
                    "navidrome" -> old.copy(navidromeLinked = false, navidromeServing = false)
                    "jellyfin" -> old.copy(jellyfinLinked = false, jellyfinServing = false)
                    "emby" -> old.copy(embyLinked = false, embyServing = false)
                    else -> old
                }
            }
        }
        if (!AdminApiHelper.isLive(app)) {
            applyUnlinked()
            return
        }
        val path = if (kind == "feiniu") "/api/feiniu" else "/api/library/servers/$kind"
        unlinkingLibKind = kind
        scope.launch {
            AdminApiHelper.requestJson(app, "DELETE", path)
                .onSuccess {
                    applyUnlinked()
                    scope.launch { app?.repository?.syncLibrary() }
                }
                .onFailure { err ->
                    val msg = err.message?.ifBlank { null } ?: "断开失败，请稍后重试"
                    when (kind) {
                        "feiniu" -> feiniuNotice = msg
                        "navidrome" -> navidromeNotice = msg
                        "jellyfin" -> jellyfinNotice = msg
                        "emby" -> embyNotice = msg
                    }
                }
            unlinkingLibKind = null
        }
    }

    fun pushCacheSetting(limitMb: Int? = null, on: Boolean? = null) {
        if (!AdminApiHelper.isLive(app)) return
        scope.launch {
            val body = JSONObject().apply {
                if (limitMb != null) put("limit_mb", limitMb)
                if (on != null) put("on", on)
            }
            AdminApiHelper.requestJson(app, "PUT", "/api/cache", body)
        }
    }

    fun pushLibrarySourcesSwitch(field: String, on: Boolean, serverKind: String? = null) {
        if (!AdminApiHelper.isLive(app)) return
        scope.launch {
            val body = if (serverKind != null) {
                JSONObject().put("server", JSONObject().put("kind", serverKind).put("on", on))
            } else {
                JSONObject().put(field, on)
            }
            AdminApiHelper.requestJson(app, "PUT", "/api/library/sources", body)
        }
    }

    // 非沙盒模式全量同步真实 NAS 设置状态（首屏 5 个接口优先并发，其余并发补齐，避免串行卡住首屏）
    LaunchedEffect(app, serverConfig.isSandboxMode, serverConfig.lanUrl, serverConfig.wanUrl, libraryScope) {
        if (!AdminApiHelper.isLive(app)) return@LaunchedEffect
        coroutineScope {
            // ── 第一批：首屏立即可见的 5 个接口（占满同主机并发槽，1 个 RTT 内到位）──
            launch {
                val res = AdminApiHelper.requestJson(app, "GET", "/api/library")
                res.onSuccess { obj ->
                    obj.optString("quality").takeIf { it.isNotBlank() }?.let { onlineQuality = it }
                    if (obj.has("cast_mp3")) castMp3 = obj.optBoolean("cast_mp3", castMp3)
                    obj.optJSONObject("fill")?.let { fillMetaOn = it.optBoolean("on", fillMetaOn) }
                    val useObj = obj.optJSONObject("use")
                    folderWhy = useObj?.optString("folder_why").orEmpty().ifBlank { obj.optString("folder_why", "") }
                    val everyMin = obj.optInt("every_minutes", -1)
                    if (everyMin >= 0) {
                        val lbl = formatEveryMinutes(everyMin)
                        feiniuSyncInterval = lbl
                        folderScanInterval = lbl
                    }
                    useObj?.let { use ->
                        feiniuServing = use.optBoolean("feiniu", feiniuServing)
                        folderServing = use.optBoolean("folder", folderServing)
                        val srvsArr = use.optJSONArray("servers")
                        if (srvsArr != null) {
                            for (i in 0 until srvsArr.length()) {
                                val s = srvsArr.optJSONObject(i) ?: continue
                                val on = s.optBoolean("on", false)
                                val hasLinked = s.has("linked")
                                val linked = s.optBoolean("linked", false)
                                when (s.optString("kind")) {
                                    "navidrome" -> {
                                        navidromeServing = on
                                        if (hasLinked) navidromeLinked = linked
                                    }
                                    "jellyfin" -> {
                                        jellyfinServing = on
                                        if (hasLinked) jellyfinLinked = linked
                                    }
                                    "emby" -> {
                                        embyServing = on
                                        if (hasLinked) embyLinked = linked
                                    }
                                }
                            }
                        }
                        val orderArr = use.optJSONArray("order")
                        libraryReported = true
                        if (orderArr != null && orderArr.length() > 0) {
                            val parsedOrder = buildList {
                                for (i in 0 until orderArr.length()) {
                                    orderArr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                                }
                            }
                            if (parsedOrder.isNotEmpty()) {
                                val remaining = customLibOrder.filterNot { it in parsedOrder }
                                customLibOrder.clear()
                                customLibOrder.addAll(parsedOrder + remaining)
                            }
                        }
                    }
                    // 后端把曲目数、歌手数和上次扫描报告放在嵌套的 library 对象里（/api/feiniu 不含 tracks）
                    obj.optJSONObject("library")?.let { lib ->
                        val totalTracks = lib.optInt("tracks", -1)
                        val totalArtists = lib.optInt("artists", -1)
                        if (totalArtists >= 0) serverArtistCount = totalArtists
                        val last = lib.optJSONObject("last")
                        val feiniuReport: JSONObject? = when {
                            last == null -> null
                            last.optString("source") == "feiniu" -> last
                            else -> {
                                val parts = last.optJSONArray("parts")
                                var hit: JSONObject? = null
                                if (parts != null) {
                                    for (i in 0 until parts.length()) {
                                        val p = parts.optJSONObject(i) ?: continue
                                        if (p.optString("source") == "feiniu") {
                                            hit = p
                                            break
                                        }
                                    }
                                }
                                hit
                            }
                        }
                        val fnFinishedMs = feiniuReport?.optLong("finished_ms", 0L)?.takeIf { it > 0L }
                            ?: last?.optLong("finished_ms", 0L)?.takeIf { it > 0L }
                            ?: 0L
                        if (fnFinishedMs > 0L) {
                            feiniuLastScan = runCatching {
                                val zdt = java.time.Instant.ofEpochMilli(fnFinishedMs).atZone(java.time.ZoneId.systemDefault())
                                "%02d-%02d %02d:%02d".format(zdt.monthValue, zdt.dayOfMonth, zdt.hour, zdt.minute)
                            }.getOrDefault("")
                        }
                        folderTracks = sourceTracks(last, "files")
                        (sourceTracks(last, "feiniu") ?: totalTracks.takeIf { it >= 0 && feiniuServing })?.let { feiniuTracks = it }
                    }
                    val arr = obj.optJSONArray("sources")
                    if (arr != null) {
                        SourceCatalog.learnFromSourcesJson(arr, whole = true)
                        val parsed = buildList {
                            for (i in 0 until arr.length()) {
                                val s = arr.optJSONObject(i) ?: continue
                                val key = s.optString("source").ifBlank { s.optString("name") }.trim()
                                if (key.isBlank()) continue
                                val label = when (key) {
                                    "kuwo" -> "酷我"
                                    "kugou" -> "酷狗"
                                    "migu" -> "咪咕"
                                    "netease" -> "网易云"
                                    else -> s.optString("label").ifBlank { SourceCatalog.stopLabel(key) }
                                }
                                val lastAtMs = s.optLong("last_at_ms", 0L)
                                val lastAtStr = if (lastAtMs > 0L) {
                                    runCatching {
                                        val zdt = java.time.Instant.ofEpochMilli(lastAtMs).atZone(java.time.ZoneId.systemDefault())
                                        "%02d:%02d".format(zdt.hour, zdt.minute)
                                    }.getOrNull()
                                } else null
                                add(
                                    OnlineSourceItem(
                                        key = key,
                                        name = label,
                                        enabled = s.optBoolean("enabled", true),
                                        lastAt = lastAtStr,
                                        lastMs = s.optInt("last_ms", 0),
                                        brand = s.optString("brand").trim(),
                                        lastError = s.optString("last_error").trim(),
                                    ),
                                )
                            }
                        }
                        if (parsed.isNotEmpty()) {
                            onlineSources.clear()
                            onlineSources.addAll(parsed)
                        }
                    }
                    SettingsSnapshotCache.update(libraryScope) { old ->
                        old.copy(
                            libraryLoaded = true,
                            feiniuServing = feiniuServing,
                            navidromeServing = navidromeServing,
                            jellyfinServing = jellyfinServing,
                            embyServing = embyServing,
                            folderServing = folderServing,
                            folderTracks = folderTracks,
                            folderWhy = folderWhy,
                            folderScanInterval = folderScanInterval,
                            feiniuSyncInterval = feiniuSyncInterval,
                            feiniuLastScan = feiniuLastScan,
                            feiniuTracks = feiniuTracks,
                            serverArtistCount = serverArtistCount,
                            customLibOrder = customLibOrder.toList(),
                            castMp3 = castMp3,
                            onlineQuality = onlineQuality,
                        )
                    }
                }
                libraryLoadFinished = true
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/xiaomi").onSuccess { obj ->
                    val acc = obj.optJSONObject("account") ?: obj
                    xiaomiLinked = acc.optBoolean("linked", false)
                    xiaomiUserId = acc.optString("user_id", "")
                    xiaomiLinkedAt = acc.optString("linked_at", "")
                    xiaomiTokenNote = acc.optString("token_obtained_at")
                        .ifBlank { acc.optString("token_updated_at") }
                        .ifBlank { acc.optString("expires_at") }
                    xiaomiLastPoll = acc.optJSONObject("last_sync")?.optString("at").orEmpty()
                        .ifBlank { acc.optString("last_poll_at") }
                    xiaomiReported = true
                    SettingsSnapshotCache.update(libraryScope) { old ->
                        old.copy(
                            xiaomiLoaded = true,
                            xiaomiLinked = xiaomiLinked,
                            xiaomiUserId = xiaomiUserId,
                            xiaomiLinkedAt = xiaomiLinkedAt,
                            xiaomiTokenNote = xiaomiTokenNote,
                            xiaomiLastPoll = xiaomiLastPoll,
                        )
                    }
                }.onFailure {
                    xiaomiReported = true
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/devices").onSuccess { obj ->
                    val arr = obj.optJSONArray("devices") ?: return@onSuccess
                    qualitySpeakers.clear()
                    for (i in 0 until arr.length()) {
                        val d = arr.optJSONObject(i) ?: continue
                        val id = d.optString("device_id")
                        val name = d.optString("alias").ifBlank { d.optString("name", id) }
                        if (id.isNotBlank() && d.optBoolean("in_account", true) && d.optString("mode") != "off") {
                            qualitySpeakers.add(Triple(id, name, d.optBoolean("mp3", false)))
                        }
                    }
                    SettingsSnapshotCache.update(libraryScope) { old ->
                        old.copy(qualitySpeakers = qualitySpeakers.toList())
                    }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/lists").onSuccess { obj ->
                    obj.optString("home").takeIf { it == "local" || it == "server" }?.let {
                        listsHome = it
                        SettingsSnapshotCache.update(libraryScope) { old -> old.copy(listsHome = it) }
                    }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/feiniu").onSuccess { obj ->
                    val fn = obj.optJSONObject("feiniu") ?: obj
                    val use = obj.optJSONObject("use")
                    feiniuLinked = fn.optBoolean("linked", false)
                    feiniuServing = use?.optBoolean("feiniu", feiniuLinked) ?: feiniuLinked
                    feiniuUrl = fn.optString("base", "")
                    feiniuUser = fn.optString("user", "")
                    feiniuServerName = fn.optString("server", "")
                    feiniuVersion = fn.optString("version", "")
                    feiniuLinkedAt = fn.optString("linked_at", "")
                    val t = fn.optInt("tracks", -1)
                    if (t >= 0) feiniuTracks = t
                    SettingsSnapshotCache.update(libraryScope) { old ->
                        old.copy(
                            feiniuLinked = feiniuLinked,
                            feiniuServing = feiniuServing,
                            feiniuUrl = feiniuUrl,
                            feiniuUser = feiniuUser,
                            feiniuServerName = feiniuServerName,
                            feiniuVersion = feiniuVersion,
                            feiniuLinkedAt = feiniuLinkedAt,
                            feiniuTracks = feiniuTracks,
                        )
                    }
                }
            }

            // ── 第二批：其余设置项并发补齐 ──
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/library/servers").onSuccess { obj ->
                    val arr = obj.optJSONArray("libraries") ?: return@onSuccess
                    for (i in 0 until arr.length()) {
                        val s = arr.optJSONObject(i) ?: continue
                        val kind = s.optString("kind")
                        val linked = s.optBoolean("linked", false)
                        val url = s.optString("url")
                        val user = s.optString("user")
                        when (kind) {
                            "navidrome" -> {
                                navidromeLinked = linked
                                if (url.isNotBlank()) navidromeUrl = url
                                if (user.isNotBlank()) navidromeUser = user
                            }
                            "jellyfin" -> {
                                jellyfinLinked = linked
                                if (url.isNotBlank()) jellyfinUrl = url
                                if (user.isNotBlank()) jellyfinUser = user
                            }
                            "emby" -> {
                                embyLinked = linked
                                if (url.isNotBlank()) embyUrl = url
                                if (user.isNotBlank()) embyUser = user
                            }
                        }
                    }
                    SettingsSnapshotCache.update(libraryScope) { old ->
                        old.copy(
                            navidromeLinked = navidromeLinked,
                            navidromeUrl = navidromeUrl,
                            navidromeUser = navidromeUser,
                            jellyfinLinked = jellyfinLinked,
                            jellyfinUrl = jellyfinUrl,
                            jellyfinUser = jellyfinUser,
                            embyLinked = embyLinked,
                            embyUrl = embyUrl,
                            embyUser = embyUser,
                        )
                    }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/public-url").onSuccess { obj ->
                    val u = obj.optString("url")
                    streamUrlFrom = obj.optString("from")
                    if (u.isNotBlank()) {
                        savedStreamUrl = u
                        draftStreamUrl = u
                    }
                    SettingsSnapshotCache.update(libraryScope) { old ->
                        old.copy(savedStreamUrl = savedStreamUrl, streamUrlFrom = streamUrlFrom)
                    }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/status").onSuccess { obj ->
                    obj.optJSONObject("build")?.optString("version")?.takeIf { it.isNotBlank() }?.let { serverVersionText = it }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/me").onSuccess { obj ->
                    obj.optString("name").takeIf { it.isNotBlank() }?.let {
                        deviceName = it
                        deviceNameDraft = it
                    }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/comments/settings").onSuccess { obj ->
                    commentsOn = obj.optBoolean("on", commentsOn)
                    commentsCovers = obj.optBoolean("covers", commentsCovers)
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/home").onSuccess { obj ->
                    haEnabled = obj.optBoolean("enabled", haEnabled)
                    haHasToken = obj.optBoolean("has_token", haHasToken)
                    haConnected = obj.optInt("connected", 0)
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/listening").onSuccess { obj ->
                    listenOn = obj.optBoolean("listen", listenOn)
                    obj.optLong("interval_ms", 0L).takeIf { it > 0L }?.let { listenIntervalSec = formatSecLabel(it) }
                    listenIdleOn = obj.optBoolean("idle", listenIdleOn)
                    obj.optInt("quiet_min", 0).takeIf { it > 0 }?.let { listenQuietMin = it }
                    obj.optLong("idle_ms", 0L).takeIf { it > 0L }?.let { listenIdleSec = formatSecLabel(it) }
                    listenTogether = obj.optBoolean("together", listenTogether)
                    listenSleepOn = obj.optBoolean("sleep", listenSleepOn)
                    obj.optString("sleep_from").takeIf { it.length == 5 }?.let { listenSleepFrom = it }
                    obj.optString("sleep_to").takeIf { it.length == 5 }?.let { listenSleepTo = it }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/playing").onSuccess { obj ->
                    playingSingleRandom = obj.optBoolean("single", playingSingleRandom)
                    obj.optString("pool").takeIf { it.isNotBlank() }?.let { playingPool = it }
                    val h = obj.optInt("hours", -1)
                    if (h >= 0) playingHours = if (h == 0) "不限" else "$h 小时"
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/sources/netease/account").onSuccess { obj ->
                    neteaseLinked = obj.optBoolean("linked", false)
                    neteaseUser = obj.optString("name").ifBlank { obj.optString("nickname") }.ifBlank { obj.optString("user") }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/update").onSuccess { obj ->
                    obj.optString("current").takeIf { it.isNotBlank() }?.let { serverVersionText = it }
                    obj.optString("proxy").takeIf { it.isNotBlank() }?.let { updateProxySaved = it; updateProxyDraft = it }
                    updatePackaged = obj.optBoolean("packaged", false)
                    updateEarly = obj.optBoolean("early", false)
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/sources/subsonic").onSuccess { obj ->
                    obj.optInt("max", 8).takeIf { it > 0 }?.let { subsonicMax = it }
                    val arr = obj.optJSONArray("servers") ?: return@onSuccess
                    SourceCatalog.learnFromSubsonicJson(arr, whole = true)
                    subsonicServers.clear()
                    for (i in 0 until arr.length()) {
                        val s = arr.optJSONObject(i) ?: continue
                        val health = s.optJSONObject("health")
                        subsonicServers.add(
                            SubsonicServerItem(
                                id = s.optString("id"),
                                name = s.optString("name").ifBlank { "Subsonic 服务器" },
                                type = s.optString("type", "subsonic"),
                                url = s.optString("url"),
                                user = s.optString("user"),
                                enabled = health?.optBoolean("enabled", true) ?: s.optBoolean("enabled", true),
                                keep = s.optBoolean("keep", false),
                                keepMp3 = s.optBoolean("keep_mp3", false),
                                castMp3 = s.optBoolean("cast_mp3", false),
                            ),
                        )
                    }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/acquire").onSuccess(::applyAcquireOverview)
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/storage").onSuccess { obj ->
                    val lim = obj.optInt("limit_mb", 0)
                    if (lim != 0) serverCacheLimitMb = lim
                    obj.optJSONObject("data")?.let { d ->
                        d.optString("dir").takeIf { it.isNotBlank() }?.let { storageDataDir = it }
                        storageFreeBytes = d.optLong("free_bytes", 0L)
                        storageTotalBytes = d.optLong("disk_bytes", 0L)
                    }
                    obj.optJSONObject("cache_dir")?.let { c ->
                        storageCacheDir = c.optString("dir", "")
                    }
                    obj.optJSONObject("songs_place")?.let { sp ->
                        sp.optString("place").takeIf { it == "data" || it == "cache" }?.let { storageSongsPlace = it }
                        storageSongsCanCache = sp.optBoolean("can_cache", false)
                    }
                    obj.optJSONObject("transcode")?.let { tp ->
                        tp.optString("place").takeIf { it == "data" || it == "cache" }?.let { storageTranscodePlace = it }
                        storageTranscodeCanCache = tp.optBoolean("can_cache", false)
                    }
                    obj.optJSONObject("songs")?.let {
                        if (it.has("on")) cacheSongsOn = it.optBoolean("on", cacheSongsOn)
                        cachedSongsCount = it.optInt("songs", it.optInt("count", 0))
                        cachedSongsMb = (it.optLong("bytes", 0L) / (1024L * 1024L)).toInt()
                    }
                    val parts = obj.optJSONArray("parts")
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val p = parts.optJSONObject(i) ?: continue
                            val mb = (p.optLong("bytes", 0L) / (1024L * 1024L)).toInt()
                            when (p.optString("kind")) {
                                "mp3" -> transcodeMb = mb
                                "covers" -> coversMb = mb
                                "thumbs" -> thumbsMb = mb
                            }
                        }
                    }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/hooks").onSuccess { obj ->
                    val arr = obj.optJSONArray("hooks") ?: return@onSuccess
                    hookTargets.clear()
                    for (i in 0 until arr.length()) {
                        val h = arr.optJSONObject(i) ?: continue
                        val evArr = h.optJSONArray("events")
                        val evs = buildList {
                            if (evArr != null) {
                                for (j in 0 until evArr.length()) evArr.optString(j).takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                        val tplObj = h.optJSONObject("templates")
                        val tplMap = buildMap<String, String> {
                            if (tplObj != null) {
                                val keys = tplObj.keys()
                                while (keys.hasNext()) {
                                    val k = keys.next()
                                    put(k, tplObj.optString(k))
                                }
                            }
                        }
                        hookTargets.add(
                            HookTargetItem(
                                id = h.optString("id"),
                                provider = h.optString("provider", "generic"),
                                name = h.optString("name").ifBlank { h.optString("provider", "推送目标") },
                                target = h.optString("target").ifBlank { h.optString("url") },
                                enabled = h.optBoolean("on", true),
                                events = evs,
                                keyword = h.optString("keyword", ""),
                                chatId = h.optString("chat_id", ""),
                                threadId = h.optInt("thread_id", 0),
                                templates = tplMap,
                            ),
                        )
                    }
                }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/logs?limit=250").onSuccess { parseServerLogs(it) }
            }
        }
    }
    var fundingData by remember { mutableStateOf(FundingCache.current()) }
    var showPartnersPage by remember { mutableStateOf(false) }
    val activeBaseUrl = app?.activeBaseUrl().orEmpty()
    LaunchedEffect(activeBaseUrl, serverConfig.isSandboxMode, serverConfig.deviceToken) {
        if (app != null) fundingData = FundingCache.prefetch(app)
    }
    BackHandler(enabled = showPartnersPage) {
        showPartnersPage = false
    }

    fun libNameOf(key: String): String = when (key) {
        "feiniu" -> "飞牛音乐"
        "navidrome" -> "Navidrome"
        "jellyfin" -> "Jellyfin"
        "emby" -> "Emby"
        "files" -> "音乐文件夹"
        else -> key
    }

    // 至少启用 1 个曲库时才折叠未启用项；全未启用时全部直接展开（对齐 Account.tsx）
    val foldedLibKeys = if (visibleLibraries.isEmpty()) {
        emptyList()
    } else {
        listOf("feiniu", "navidrome", "jellyfin", "emby", "files").filter { key ->
            when (key) {
                "feiniu" -> key !in visibleLibraries && !feiniuEditing
                "navidrome" -> key !in visibleLibraries && !navidromeFormOpen
                "jellyfin" -> key !in visibleLibraries && !jellyfinFormOpen
                "emby" -> key !in visibleLibraries && !embyFormOpen
                "files" -> key !in visibleLibraries
                else -> false
            }
        }
    }
    val visibleTopLibKeys = listOf("feiniu", "navidrome", "jellyfin", "emby", "files").filter { it !in foldedLibKeys }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        flingBehavior = rememberIosFlingBehavior(),
        contentPadding = PaddingValues(
            start = DesignTokens.Layout.gutterDp,
            end = DesignTokens.Layout.gutterDp,
            top = DesignTokens.Layout.trackCoverRadiusDp,
            bottom = subPageBottomClearance + navBarBottom(),
        ),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        item { GlassBackPill(label = "更多", onClick = onBack) }

        item {
            Text(
                text = "设置",
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.displayLarge,
                lineHeight = 40.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = DesignTokens.Layout.dockCapsulePaddingDp, bottom = 6.dp),
            )
        }

        // ═════════════════════════════════════════════════════════════════════
        // 分组 1：曲库（100% 照 Account.tsx，首屏直接展示曲库，不被客户端工具顶偏）
        // ═════════════════════════════════════════════════════════════════════
        if (canSettings) {
        item { SettingGroupHeader("曲库") }

        // 已启用的曲库卡片（默认：飞牛音乐）
        visibleTopLibKeys.forEach { libKey ->
            item(key = "lib_top_$libKey") {
                when (libKey) {
                    "feiniu" -> {
                        val wantsForm = feiniuEditing || (!feiniuLinked && isExpanded("feiniu"))
                        val stateText = when {
                            wantsForm && !feiniuLinked -> "连上后打开"
                            !feiniuLinked -> "未连接"
                            !feiniuServing -> "已关，账号还连着"
                            feiniuSyncing -> "正在同步"
                            else -> "$feiniuTracks 首"
                        }
                        val saysText = when {
                            wantsForm && !feiniuLinked -> "选一台飞牛或填写地址，再用飞牛音乐里的账号登录"
                            feiniuLinked -> "$feiniuServerName · $feiniuUser${if (!feiniuServing) "。关着时曲库不从这里读，再打开不用重新登录" else ""}"
                            else -> "打开后它的歌、封面、歌词、收藏和歌单都进曲库；可以和别的曲库一起开"
                        }
                        SettingSwitchedCard(
                            title = "飞牛音乐",
                            says = saysText,
                            icon = { PlatformDrawableIcon(platformKeyOrName = "feiniu", size = DesignTokens.Layout.nowBarCoverSizeDp) },
                            light = if (feiniuServing) SettingLight.Ok else SettingLight.Off,
                            stateLabel = stateText,
                            checked = feiniuServing || (wantsForm && !feiniuLinked),
                            onCheckedChange = { next ->
                                if (next && !feiniuLinked) {
                                    feiniuEditing = true
                                    expandedMap["feiniu"] = true
                                } else {
                                    feiniuServing = next
                                    if (!next) {
                                        feiniuEditing = false
                                        expandedMap["feiniu"] = false
                                    }
                                    pushLibrarySourcesSwitch("feiniu", next)
                                }
                            },
                            expanded = (feiniuServing || wantsForm || feiniuLinked) && isExpanded("feiniu"),
                            canExpand = feiniuServing || wantsForm || feiniuLinked,
                            onToggleExpand = { if (feiniuServing || wantsForm || feiniuLinked) toggleCard("feiniu") },
                        ) {
                            if (feiniuLinked && !feiniuEditing) {
                                if (feiniuServing) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.controlSecondaryIconDp),
                                    ) {
                                        SettingTallyItem(value = "$feiniuTracks", label = "首歌")
                                        SettingTallyItem(value = "${if (serverArtistCount > 0) serverArtistCount else defaultArtistCount}", label = "位歌手")
                                        SettingTallyItem(
                                            value = feiniuLastScan.takeIf { it.isNotBlank() } ?: if (AdminApiHelper.isLive(app)) "已同步" else "演示",
                                            label = "最近同步",
                                        )
                                    }
                                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                                }
                                @OptIn(ExperimentalLayoutApi::class)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                ) {
                                    if (feiniuServing) {
                                        SubActionPill(if (feiniuSyncing) "正在同步…" else "立即同步") {
                                            if (!feiniuSyncing) {
                                                feiniuSyncing = true
                                                scope.launch {
                                                    if (AdminApiHelper.isLive(app)) {
                                                        AdminApiHelper.requestJson(app, "POST", "/api/library/scan")
                                                            .onSuccess { feiniuNotice = "已通知服务端重新同步曲库" }
                                                            .onFailure { feiniuNotice = it.message ?: "触发同步失败" }
                                                    } else {
                                                        delay(500L)
                                                        feiniuTracks = library?.tracks?.size ?: feiniuTracks
                                                        feiniuNotice = "同步完成，共 $feiniuTracks 首"
                                                    }
                                                    feiniuSyncing = false
                                                }
                                            }
                                        }
                                    }
                                    SubActionPill("换个用户") {
                                        feiniuConfirmUnlink = false
                                        feiniuDraftUrl = feiniuUrl
                                        feiniuDraftUser = feiniuUser
                                        feiniuDraftPw = ""
                                        feiniuEditing = true
                                    }
                                    SubActionPill(
                                        label = if (unlinkingLibKind == "feiniu") "正在断开…" else "断开",
                                        enabled = unlinkingLibKind != "feiniu",
                                    ) { feiniuConfirmUnlink = !feiniuConfirmUnlink }
                                }
                                if (feiniuConfirmUnlink) {
                                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                                    SettingConfirmBox(
                                        text = "会删掉保存的登录，曲库里只来自飞牛的歌下次同步时清掉。飞牛里的内容不受影响。",
                                        confirmLabel = if (unlinkingLibKind == "feiniu") "正在断开…" else "确认断开",
                                        onConfirm = { pushMediaServerUnlink("feiniu") },
                                        onCancel = { feiniuConfirmUnlink = false },
                                    )
                                }
                                if (feiniuServing) {
                                    SettingThinDivider()
                                    SettingChoiceRow(
                                        title = "自动同步",
                                        subtitle = "飞牛里新加的歌、收藏和歌单隔多久读一次，没变化时几乎不费资源",
                                        options = listOf("每 5 分钟", "每 15 分钟", "每 30 分钟", "每 1 小时", "每 3 小时", "每 6 小时", "每 12 小时", "每 24 小时", "关"),
                                        selected = feiniuSyncInterval,
                                        onSelect = {
                                            feiniuSyncInterval = it
                                            pushLibraryEvery(parseEveryMinutes(it))
                                        },
                                    )
                                }
                                SettingThinDivider()
                                SettingKeyValueRow("地址", feiniuUrl.ifBlank { "未填写" })
                                if (feiniuVersion.isNotBlank()) {
                                    SettingKeyValueRow("版本", feiniuVersion)
                                }
                                if (feiniuLinkedAt.isNotBlank()) {
                                    SettingKeyValueRow("连接", feiniuLinkedAt)
                                }
                            } else {
                                if (AdminApiHelper.isLive(app)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                    ) {
                                        SubActionPill(if (feiniuDiscovering) "正在发现…" else "自动发现局域网飞牛") {
                                            if (!feiniuDiscovering) {
                                                feiniuDiscovering = true
                                                scope.launch {
                                                    AdminApiHelper.requestJson(app, "GET", "/api/feiniu/discover")
                                                        .onSuccess { obj ->
                                                            feiniuDiscovered.clear()
                                                            val arr = obj.optJSONArray("servers")
                                                            if (arr != null) {
                                                                for (i in 0 until arr.length()) {
                                                                    val s = arr.optJSONObject(i) ?: continue
                                                                    val b = s.optString("base").ifBlank { continue }
                                                                    val nm = s.optString("name").ifBlank { b }
                                                                    val ver = s.optString("version")
                                                                    val lbl = if (ver.isNotBlank()) "$nm ($ver)" else nm
                                                                    feiniuDiscovered.add(Triple(b, lbl, s.optBoolean("gate", false)))
                                                                }
                                                            }
                                                            if (feiniuDiscovered.isEmpty()) {
                                                                val fallback = obj.optString("http_base")
                                                                if (fallback.isNotBlank()) {
                                                                    feiniuDraftUrl = fallback
                                                                    feiniuNotice = "已填入候选地址：$fallback"
                                                                } else {
                                                                    feiniuNotice = "局域网未自动发现飞牛音乐，请手动填写地址"
                                                                }
                                                            }
                                                        }
                                                        .onFailure { err -> feiniuNotice = err.message ?: "自动发现失败" }
                                                    feiniuDiscovering = false
                                                }
                                            }
                                        }
                                    }
                                    if (feiniuDiscovered.isNotEmpty()) {
                                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp)) {
                                            feiniuDiscovered.forEach { (base, lbl, gate) ->
                                                SubActionPill("填入：$lbl") {
                                                    feiniuDraftUrl = base
                                                    if (gate) feiniuShowCode = true
                                                    feiniuNotice = "已填入 $base"
                                                }
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                }
                                SubAddressField(label = "飞牛地址", value = feiniuDraftUrl, onValueChange = { feiniuDraftUrl = it })
                                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                                Text(
                                    text = if (feiniuDraftUrl.trim().startsWith("http://", ignoreCase = true)) {
                                        "如果飞牛没有跳转到 HTTPS，登录凭据和会话会通过未加密的连接传输。请只在可信局域网使用。"
                                    } else {
                                        "粘贴打开飞牛音乐的完整地址。使用 HTTP 80 端口时，可填 http://192.168.1.10:80。"
                                    },
                                    color = palette.ink3,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                )
                                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                SubAddressField(label = "用户名", value = feiniuDraftUser, onValueChange = { feiniuDraftUser = it })
                                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                SubPasswordField(label = "密码", value = feiniuDraftPw, onValueChange = { feiniuDraftPw = it })
                                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                if (feiniuShowCode) {
                                    SubPasswordField(label = "访问码", value = feiniuDraftCode, onValueChange = { feiniuDraftCode = it })
                                } else {
                                    Text(
                                        text = "填写访问码",
                                        color = palette.stone,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        modifier = Modifier.clickable { feiniuShowCode = true },
                                    )
                                }
                                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                    SubActionPill("连接", accent = true) {
                                        if (feiniuDraftUrl.isBlank() || feiniuDraftUser.isBlank()) {
                                            feiniuNotice = "请填写飞牛地址和用户名"
                                        } else if (!AdminApiHelper.isLive(app)) {
                                            feiniuUrl = feiniuDraftUrl.trim()
                                            feiniuUser = feiniuDraftUser.trim()
                                            feiniuLinked = true
                                            feiniuServing = true
                                            feiniuEditing = false
                                            feiniuNotice = null
                                        } else {
                                            feiniuNotice = "正在连接飞牛音乐…"
                                            scope.launch {
                                                val body = JSONObject()
                                                    .put("base", feiniuDraftUrl.trim())
                                                    .put("user", feiniuDraftUser.trim())
                                                    .put("password", feiniuDraftPw)
                                                    .put("code", feiniuDraftCode.trim())
                                                AdminApiHelper.requestJson(app, "POST", "/api/feiniu", body)
                                                    .onSuccess {
                                                        feiniuUrl = feiniuDraftUrl.trim()
                                                        feiniuUser = feiniuDraftUser.trim()
                                                        feiniuDraftPw = ""
                                                        feiniuLinked = true
                                                        feiniuServing = true
                                                        feiniuEditing = false
                                                        feiniuNotice = "连接成功，正在同步曲库"
                                                    }
                                                    .onFailure { err ->
                                                        feiniuNotice = err.message ?: "连接飞牛音乐失败"
                                                    }
                                            }
                                        }
                                    }
                                    SubActionPill("取消") {
                                        feiniuEditing = false
                                        if (!feiniuLinked) expandedMap["feiniu"] = false
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "密码只用于登录，不保存。平时用飞牛账号授权登录的用户，要先在飞牛音乐里设过密码。",
                                    color = palette.ink3,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                )
                            }
                            if (!feiniuNotice.isNullOrBlank()) {
                                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                Text(feiniuNotice.orEmpty(), color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                            }
                        }
                    }

                    "navidrome" -> LibraryServerSettingCard(
                        name = "Navidrome",
                        defaultPort = 4533,
                        supportsApiKey = false,
                        tokenHint = "密码只用来算出一个令牌，不保存；改了密码，令牌就跟着失效。",
                        keyHint = null,
                        linked = navidromeLinked,
                        serving = navidromeServing,
                        formOpen = navidromeFormOpen,
                        url = navidromeUrl,
                        user = navidromeUser,
                        secret = navidromePw,
                        byKey = false,
                        confirmUnlink = navidromeConfirmUnlink,
                        unlinking = unlinkingLibKind == "navidrome",
                        notice = navidromeNotice,
                        expanded = (navidromeServing || navidromeFormOpen || navidromeLinked) && isExpanded("navidrome"),
                        onToggleExpand = { if (navidromeServing || navidromeFormOpen || navidromeLinked) toggleCard("navidrome") },
                        onUrlChange = { navidromeUrl = it },
                        onUserChange = { navidromeUser = it },
                        onSecretChange = { navidromePw = it },
                        onByKeyChange = {},
                        onToggleServing = { next ->
                            if (next && !navidromeLinked) {
                                navidromeFormOpen = true
                                expandedMap["navidrome"] = true
                            } else {
                                navidromeServing = next
                                if (!next) {
                                    navidromeFormOpen = false
                                    expandedMap["navidrome"] = false
                                }
                                pushLibrarySourcesSwitch("", next, serverKind = "navidrome")
                            }
                        },
                        onConnect = {
                            if (navidromeUrl.isNotBlank() && navidromeUser.isNotBlank()) {
                                navidromeNotice = "正在探测并连接 Navidrome…"
                                pushMediaServerConnect("navidrome", navidromeUrl, navidromeUser, navidromePw, false) { ok, msg ->
                                    if (ok) {
                                        navidromeLinked = true
                                        navidromeServing = true
                                        navidromeFormOpen = false
                                        navidromePw = ""
                                    }
                                    navidromeNotice = msg
                                }
                            }
                        },
                        onCancelForm = {
                            navidromeFormOpen = false
                            if (!navidromeLinked) expandedMap["navidrome"] = false
                        },
                        onEditUser = { navidromeConfirmUnlink = false; navidromeFormOpen = true },
                        onAskUnlink = { navidromeConfirmUnlink = !navidromeConfirmUnlink },
                        onConfirmUnlink = { pushMediaServerUnlink("navidrome") },
                        onCancelUnlink = { navidromeConfirmUnlink = false },
                        onSync = {
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "POST", "/api/library/scan")
                                        .onSuccess { navidromeNotice = "已通知服务端同步 Navidrome" }
                                        .onFailure { navidromeNotice = it.message ?: "触发同步失败" }
                                }
                            } else {
                                navidromeNotice = "已触发 Navidrome 同步"
                            }
                        },
                    )

                    "jellyfin" -> LibraryServerSettingCard(
                        name = "Jellyfin",
                        defaultPort = 8096,
                        supportsApiKey = true,
                        tokenHint = "密码只用来换 Jellyfin 发的访问令牌，不保存；在 Jellyfin 控制台的「设备」里能看到并随时撤销。",
                        keyHint = "在 Jellyfin 控制台 → 高级 → API 密钥里新建一把，名字写 TrackFerry 好认。密钥只存在这台机器上，不用了就在那里撤销；断开连接不会撤销它。",
                        linked = jellyfinLinked,
                        serving = jellyfinServing,
                        formOpen = jellyfinFormOpen,
                        url = jellyfinUrl,
                        user = jellyfinUser,
                        secret = jellyfinSecret,
                        byKey = jellyfinByKey,
                        confirmUnlink = jellyfinConfirmUnlink,
                        unlinking = unlinkingLibKind == "jellyfin",
                        notice = jellyfinNotice,
                        expanded = (jellyfinServing || jellyfinFormOpen || jellyfinLinked) && isExpanded("jellyfin"),
                        onToggleExpand = { if (jellyfinServing || jellyfinFormOpen || jellyfinLinked) toggleCard("jellyfin") },
                        onUrlChange = { jellyfinUrl = it },
                        onUserChange = { jellyfinUser = it },
                        onSecretChange = { jellyfinSecret = it },
                        onByKeyChange = { jellyfinByKey = it; jellyfinSecret = "" },
                        onToggleServing = { next ->
                            if (next && !jellyfinLinked) {
                                jellyfinFormOpen = true
                                expandedMap["jellyfin"] = true
                            } else {
                                jellyfinServing = next
                                if (!next) {
                                    jellyfinFormOpen = false
                                    expandedMap["jellyfin"] = false
                                }
                                pushLibrarySourcesSwitch("", next, serverKind = "jellyfin")
                            }
                        },
                        onConnect = {
                            if (jellyfinUrl.isNotBlank() && (jellyfinByKey || jellyfinUser.isNotBlank())) {
                                jellyfinNotice = "正在探测并连接 Jellyfin…"
                                pushMediaServerConnect("jellyfin", jellyfinUrl, jellyfinUser, jellyfinSecret, jellyfinByKey) { ok, msg ->
                                    if (ok) {
                                        jellyfinLinked = true
                                        jellyfinServing = true
                                        jellyfinFormOpen = false
                                        jellyfinSecret = ""
                                    }
                                    jellyfinNotice = msg
                                }
                            }
                        },
                        onCancelForm = {
                            jellyfinFormOpen = false
                            if (!jellyfinLinked) expandedMap["jellyfin"] = false
                        },
                        onEditUser = { jellyfinConfirmUnlink = false; jellyfinFormOpen = true },
                        onAskUnlink = { jellyfinConfirmUnlink = !jellyfinConfirmUnlink },
                        onConfirmUnlink = { pushMediaServerUnlink("jellyfin") },
                        onCancelUnlink = { jellyfinConfirmUnlink = false },
                        onSync = {
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "POST", "/api/library/scan")
                                        .onSuccess { jellyfinNotice = "已通知服务端同步 Jellyfin" }
                                        .onFailure { jellyfinNotice = it.message ?: "触发同步失败" }
                                }
                            } else {
                                jellyfinNotice = "已触发 Jellyfin 同步"
                            }
                        },
                    )

                    "emby" -> LibraryServerSettingCard(
                        name = "Emby",
                        defaultPort = 8096,
                        supportsApiKey = true,
                        tokenHint = "密码只用来换 Emby 发的访问令牌，不保存；在 Emby 控制台的「设备」里能看到并随时撤销。",
                        keyHint = "在 Emby 控制台 → 高级 → API 密钥里新建一把，名字写 TrackFerry 好认。密钥只存在这台机器上，不用了就在那里撤销；断开连接不会撤销它。",
                        linked = embyLinked,
                        serving = embyServing,
                        formOpen = embyFormOpen,
                        url = embyUrl,
                        user = embyUser,
                        secret = embySecret,
                        byKey = embyByKey,
                        confirmUnlink = embyConfirmUnlink,
                        unlinking = unlinkingLibKind == "emby",
                        notice = embyNotice,
                        expanded = (embyServing || embyFormOpen || embyLinked) && isExpanded("emby"),
                        onToggleExpand = { if (embyServing || embyFormOpen || embyLinked) toggleCard("emby") },
                        onUrlChange = { embyUrl = it },
                        onUserChange = { embyUser = it },
                        onSecretChange = { embySecret = it },
                        onByKeyChange = { embyByKey = it; embySecret = "" },
                        onToggleServing = { next ->
                            if (next && !embyLinked) {
                                embyFormOpen = true
                                expandedMap["emby"] = true
                            } else {
                                embyServing = next
                                if (!next) {
                                    embyFormOpen = false
                                    expandedMap["emby"] = false
                                }
                                pushLibrarySourcesSwitch("", next, serverKind = "emby")
                            }
                        },
                        onConnect = {
                            if (embyUrl.isNotBlank() && (embyByKey || embyUser.isNotBlank())) {
                                embyNotice = "正在探测并连接 Emby…"
                                pushMediaServerConnect("emby", embyUrl, embyUser, embySecret, embyByKey) { ok, msg ->
                                    if (ok) {
                                        embyLinked = true
                                        embyServing = true
                                        embyFormOpen = false
                                        embySecret = ""
                                    }
                                    embyNotice = msg
                                }
                            }
                        },
                        onCancelForm = {
                            embyFormOpen = false
                            if (!embyLinked) expandedMap["emby"] = false
                        },
                        onEditUser = { embyConfirmUnlink = false; embyFormOpen = true },
                        onAskUnlink = { embyConfirmUnlink = !embyConfirmUnlink },
                        onConfirmUnlink = { pushMediaServerUnlink("emby") },
                        onCancelUnlink = { embyConfirmUnlink = false },
                        onSync = {
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "POST", "/api/library/scan")
                                        .onSuccess { embyNotice = "已通知服务端同步 Emby" }
                                        .onFailure { embyNotice = it.message ?: "触发同步失败" }
                                }
                            } else {
                                embyNotice = "已触发 Emby 同步"
                            }
                        },
                    )

                    "files" -> FolderSettingCard(
                        serving = folderServing,
                        scanning = folderScanning,
                        trackCount = folderTracks ?: defaultTrackCount,
                        artistCount = defaultArtistCount,
                        scanInterval = folderScanInterval,
                        infoExpanded = folderInfoExpanded,
                        expanded = folderServing && isExpanded("folder"),
                        onToggleServing = { next ->
                            folderServing = next
                            if (!next) expandedMap["folder"] = false
                            pushLibrarySourcesSwitch("folder", next)
                        },
                        onToggleExpand = { if (folderServing) toggleCard("folder") },
                        onSelectInterval = {
                            folderScanInterval = it
                            pushLibraryEvery(parseEveryMinutes(it))
                        },
                        onScan = {
                            if (!folderScanning) {
                                folderScanning = true
                                scope.launch {
                                    if (AdminApiHelper.isLive(app)) {
                                        AdminApiHelper.requestJson(app, "POST", "/api/library/scan")
                                    } else {
                                        delay(500L)
                                    }
                                    folderScanning = false
                                }
                            }
                        },
                        onToggleInfo = { folderInfoExpanded = !folderInfoExpanded },
                        folderWhy = folderWhy,
                        forgetMessage = folderForgetMsg,
                        onForgetEmpty = {
                            if (!AdminApiHelper.isLive(app)) {
                                folderForgetMsg = "已清理空目录记录（演示）"
                            } else {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "POST", "/api/library/forget-empty")
                                        .onSuccess { folderForgetMsg = "已通知服务端清理空目录记录并重新扫描" }
                                        .onFailure { err -> folderForgetMsg = err.message ?: "清理失败" }
                                }
                            }
                        },
                        loading = liveMode && !libraryLoadFinished && previousLibraries == null,
                        trackCountReady = libraryReported || (folderTracks ?: defaultTrackCount) > 0,
                    )
                }
            }
        }

        // 收藏和歌单（对齐 ListsSettings.tsx）
        item {
            val homeLabel = if (listsHome == "local") "TrackFerry" else "曲库服务器"
            SettingAccordionCard(
                title = "收藏和歌单",
                says = "新歌单默认建在哪；收藏两边都会记",
                icon = { SettingNotesIcon(tint = palette.ink2) },
                light = SettingLight.Ok,
                stateLabel = homeLabel,
                expanded = isExpanded("lists"),
                onToggle = { toggleCard("lists") },
            ) {
                SettingRadioCardOption(
                    title = "TrackFerry",
                    subtitle = "存在这台 NAS 上，曲库的歌、在线的歌都能放；榜单存成歌单也用它",
                    selected = listsHome == "local",
                    enabled = true,
                    onClick = { pendingListsHome = if (listsHome == "local") null else "local" },
                )
                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                SettingRadioCardOption(
                    title = "曲库服务器",
                    subtitle = if (hasActiveServerLib) "语音点歌单找服务器上的，只放得进服务器自己有的歌" else "还没有开着的曲库服务器",
                    selected = listsHome == "server",
                    enabled = hasActiveServerLib,
                    onClick = { pendingListsHome = if (listsHome == "server") null else "server" },
                )
                if (pendingListsHome != null) {
                    val targetName = if (pendingListsHome == "local") "TrackFerry" else "曲库服务器"
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    SettingConfirmBox(
                        text = "改成默认用$targetName？两边已有的收藏和歌单都不动，曲库页里照样能按来源看到。",
                        confirmLabel = "确认切换",
                        destructive = false,
                        onConfirm = onConfirm@{
                            // 连点两下时第二次已被清空，直接忽略，别用 !! 让应用闪退
                            val target = pendingListsHome ?: return@onConfirm
                            listsHome = target
                            pendingListsHome = null
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "PUT", "/api/lists/home", JSONObject().put("home", target))
                                        .onFailure { listsCopiedMsg = it.message ?: "切换存放位置失败" }
                                }
                            }
                        },
                        onCancel = { pendingListsHome = null },
                    )
                }
                if (hasActiveServerLib) {
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    SubActionPill("把曲库服务器上的复制一份过来") {
                        if (!AdminApiHelper.isLive(app)) {
                            listsCopiedMsg = "没有新的可复制，本地已经都有了（演示）"
                        } else {
                            listsCopiedMsg = "正在从曲库服务器复制…"
                            scope.launch {
                                AdminApiHelper.requestJson(app, "POST", "/api/lists/copy-feiniu")
                                    .onSuccess { obj ->
                                        val favs = obj.optInt("favorites", 0)
                                        val pls = obj.optInt("lists", 0)
                                        val songs = obj.optInt("songs", 0)
                                        listsCopiedMsg = if (favs + pls + songs == 0) {
                                            "没有新的可复制，本地已经都有了"
                                        } else {
                                            "已复制 $favs 首收藏、$pls 个歌单（共 $songs 首）"
                                        }
                                    }
                                    .onFailure { listsCopiedMsg = it.message ?: "复制失败" }
                            }
                        }
                    }
                }
                if (!listsCopiedMsg.isNullOrBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    Text(listsCopiedMsg.orEmpty(), color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                }
            }
        }

        // 「更多曲库 · N 个未启用」折叠按钮（对齐 Account.tsx:157-160）
        if (foldedLibKeys.isNotEmpty()) {
            item {
                val arrowDeg by animateFloatAsState(if (showMoreLibraries) 180f else 0f, label = "MoreLibsChevron")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                        .background(palette.elevated.copy(alpha = 0.42f))
                        .border(0.6.dp, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.gutterDp))
                        .clickable {
                            app?.haptics?.lightTick()
                            showMoreLibraries = !showMoreLibraries
                        }
                        .padding(horizontal = 16.dp, vertical = DesignTokens.Layout.dockBottomMarginDp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TfVectorIcon(
                        icon = TfIcon.ChevronDown,
                        tint = palette.ink2,
                        size = 13.dp,
                        modifier = Modifier.rotate(arrowDeg),
                    )
                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                    Text("更多曲库", color = palette.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(6.dp))
                    Text("· ${foldedLibKeys.size} 个未启用", color = palette.ink3, fontSize = 12.5.sp)
                }
            }

            if (showMoreLibraries) {
                foldedLibKeys.forEach { libKey ->
                    item(key = "lib_folded_$libKey") {
                        when (libKey) {
                            "feiniu" -> SettingSwitchedCard(
                                title = "飞牛音乐",
                                says = if (feiniuLinked) "$feiniuServerName · $feiniuUser。关着时曲库不从这里读，再打开不用重新登录" else "打开后它的歌、封面、歌词、收藏和歌单都进曲库；可以和别的曲库一起开",
                                icon = { PlatformDrawableIcon(platformKeyOrName = "feiniu", size = DesignTokens.Layout.chipRadiusDp) },
                                light = SettingLight.Off,
                                stateLabel = if (feiniuLinked) "已关，账号还连着" else "未连接",
                                checked = false,
                                onCheckedChange = { next ->
                                    if (next) {
                                        if (feiniuLinked) {
                                            feiniuServing = true
                                            pushLibrarySourcesSwitch("feiniu", true)
                                        } else {
                                            feiniuEditing = true
                                            expandedMap["feiniu"] = true
                                        }
                                    }
                                },
                                expanded = feiniuLinked && isExpanded("feiniu"),
                                canExpand = feiniuLinked,
                                onToggleExpand = { if (feiniuLinked) toggleCard("feiniu") },
                            ) {
                                if (feiniuLinked) {
                                    @OptIn(ExperimentalLayoutApi::class)
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                    ) {
                                        SubActionPill("换个用户") {
                                            feiniuConfirmUnlink = false
                                            feiniuDraftUrl = feiniuUrl
                                            feiniuDraftUser = feiniuUser
                                            feiniuDraftPw = ""
                                            feiniuEditing = true
                                            expandedMap["feiniu"] = true
                                        }
                                        SubActionPill(
                                            label = if (unlinkingLibKind == "feiniu") "正在断开…" else "断开",
                                            enabled = unlinkingLibKind != "feiniu",
                                        ) { feiniuConfirmUnlink = !feiniuConfirmUnlink }
                                    }
                                    if (feiniuConfirmUnlink) {
                                        Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                                        SettingConfirmBox(
                                            text = "会删掉保存的登录，曲库里只来自飞牛的歌下次同步时清掉。飞牛里的内容不受影响。",
                                            confirmLabel = if (unlinkingLibKind == "feiniu") "正在断开…" else "确认断开",
                                            onConfirm = { pushMediaServerUnlink("feiniu") },
                                            onCancel = { feiniuConfirmUnlink = false },
                                        )
                                    }
                                    if (feiniuUrl.isNotBlank()) {
                                        SettingThinDivider()
                                        SettingKeyValueRow("地址", feiniuUrl)
                                    }
                                    if (!feiniuNotice.isNullOrBlank()) {
                                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                        Text(feiniuNotice.orEmpty(), color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                                    }
                                }
                            }

                            "navidrome" -> LibraryServerSettingCard(
                                name = "Navidrome",
                                defaultPort = 4533,
                                supportsApiKey = false,
                                tokenHint = "密码只用来算出一个令牌，不保存；改了密码，令牌就跟着失效。",
                                keyHint = null,
                                linked = navidromeLinked,
                                serving = navidromeServing,
                                formOpen = navidromeFormOpen,
                                url = navidromeUrl,
                                user = navidromeUser,
                                secret = navidromePw,
                                byKey = false,
                                confirmUnlink = navidromeConfirmUnlink,
                                unlinking = unlinkingLibKind == "navidrome",
                                notice = navidromeNotice,
                                expanded = navidromeLinked && isExpanded("navidrome"),
                                onToggleExpand = { if (navidromeLinked) toggleCard("navidrome") },
                                onUrlChange = { navidromeUrl = it },
                                onUserChange = { navidromeUser = it },
                                onSecretChange = { navidromePw = it },
                                onByKeyChange = {},
                                onToggleServing = { next ->
                                    if (next) {
                                        if (navidromeLinked) {
                                            navidromeServing = true
                                            pushLibrarySourcesSwitch("", true, serverKind = "navidrome")
                                        } else {
                                            navidromeFormOpen = true
                                            expandedMap["navidrome"] = true
                                        }
                                    }
                                },
                                onConnect = {
                                    if (navidromeUrl.isNotBlank() && navidromeUser.isNotBlank()) {
                                        pushMediaServerConnect("navidrome", navidromeUrl, navidromeUser, navidromePw, false) { ok, msg ->
                                            if (ok) { navidromeLinked = true; navidromeServing = true; navidromeFormOpen = false; navidromePw = "" }
                                            navidromeNotice = msg
                                        }
                                    }
                                },
                                onCancelForm = { navidromeFormOpen = false },
                                onEditUser = { navidromeConfirmUnlink = false; navidromeFormOpen = true; expandedMap["navidrome"] = true },
                                onAskUnlink = { navidromeConfirmUnlink = !navidromeConfirmUnlink },
                                onConfirmUnlink = { pushMediaServerUnlink("navidrome") },
                                onCancelUnlink = { navidromeConfirmUnlink = false },
                                onSync = { if (AdminApiHelper.isLive(app)) scope.launch { AdminApiHelper.requestJson(app, "POST", "/api/library/scan") } },
                            )

                            "jellyfin" -> LibraryServerSettingCard(
                                name = "Jellyfin",
                                defaultPort = 8096,
                                supportsApiKey = true,
                                tokenHint = "密码只用来换 Jellyfin 发的访问令牌，不保存；在 Jellyfin 控制台的「设备」里能看到并随时撤销。",
                                keyHint = "在 Jellyfin 控制台 → 高级 → API 密钥里新建一把，名字写 TrackFerry 好认。密钥只存在这台机器上，不用了就在那里撤销；断开连接不会撤销它。",
                                linked = jellyfinLinked,
                                serving = jellyfinServing,
                                formOpen = jellyfinFormOpen,
                                url = jellyfinUrl,
                                user = jellyfinUser,
                                secret = jellyfinSecret,
                                byKey = jellyfinByKey,
                                confirmUnlink = jellyfinConfirmUnlink,
                                unlinking = unlinkingLibKind == "jellyfin",
                                notice = jellyfinNotice,
                                expanded = jellyfinLinked && isExpanded("jellyfin"),
                                onToggleExpand = { if (jellyfinLinked) toggleCard("jellyfin") },
                                onUrlChange = { jellyfinUrl = it },
                                onUserChange = { jellyfinUser = it },
                                onSecretChange = { jellyfinSecret = it },
                                onByKeyChange = { jellyfinByKey = it },
                                onToggleServing = { next ->
                                    if (next) {
                                        if (jellyfinLinked) {
                                            jellyfinServing = true
                                            pushLibrarySourcesSwitch("", true, serverKind = "jellyfin")
                                        } else {
                                            jellyfinFormOpen = true
                                            expandedMap["jellyfin"] = true
                                        }
                                    }
                                },
                                onConnect = {
                                    if (jellyfinUrl.isNotBlank() && (jellyfinByKey || jellyfinUser.isNotBlank())) {
                                        pushMediaServerConnect("jellyfin", jellyfinUrl, jellyfinUser, jellyfinSecret, jellyfinByKey) { ok, msg ->
                                            if (ok) { jellyfinLinked = true; jellyfinServing = true; jellyfinFormOpen = false; jellyfinSecret = "" }
                                            jellyfinNotice = msg
                                        }
                                    }
                                },
                                onCancelForm = { jellyfinFormOpen = false },
                                onEditUser = { jellyfinConfirmUnlink = false; jellyfinFormOpen = true; expandedMap["jellyfin"] = true },
                                onAskUnlink = { jellyfinConfirmUnlink = !jellyfinConfirmUnlink },
                                onConfirmUnlink = { pushMediaServerUnlink("jellyfin") },
                                onCancelUnlink = { jellyfinConfirmUnlink = false },
                                onSync = { if (AdminApiHelper.isLive(app)) scope.launch { AdminApiHelper.requestJson(app, "POST", "/api/library/scan") } },
                            )

                            "emby" -> LibraryServerSettingCard(
                                name = "Emby",
                                defaultPort = 8096,
                                supportsApiKey = true,
                                tokenHint = "密码只用来换 Emby 发的访问令牌，不保存；在 Emby 控制台的「设备」里能看到并随时撤销。",
                                keyHint = "在 Emby 控制台 → 高级 → API 密钥里新建一把，名字写 TrackFerry 好认。密钥只存在这台机器上，不用了就在那里撤销；断开连接不会撤销它。",
                                linked = embyLinked,
                                serving = embyServing,
                                formOpen = embyFormOpen,
                                url = embyUrl,
                                user = embyUser,
                                secret = embySecret,
                                byKey = embyByKey,
                                confirmUnlink = embyConfirmUnlink,
                                unlinking = unlinkingLibKind == "emby",
                                notice = embyNotice,
                                expanded = embyLinked && isExpanded("emby"),
                                onToggleExpand = { if (embyLinked) toggleCard("emby") },
                                onUrlChange = { embyUrl = it },
                                onUserChange = { embyUser = it },
                                onSecretChange = { embySecret = it },
                                onByKeyChange = { embyByKey = it },
                                onToggleServing = { next ->
                                    if (next) {
                                        if (embyLinked) {
                                            embyServing = true
                                            pushLibrarySourcesSwitch("", true, serverKind = "emby")
                                        } else {
                                            embyFormOpen = true
                                            expandedMap["emby"] = true
                                        }
                                    }
                                },
                                onConnect = {
                                    if (embyUrl.isNotBlank() && (embyByKey || embyUser.isNotBlank())) {
                                        pushMediaServerConnect("emby", embyUrl, embyUser, embySecret, embyByKey) { ok, msg ->
                                            if (ok) { embyLinked = true; embyServing = true; embyFormOpen = false; embySecret = "" }
                                            embyNotice = msg
                                        }
                                    }
                                },
                                onCancelForm = { embyFormOpen = false },
                                onEditUser = { embyConfirmUnlink = false; embyFormOpen = true; expandedMap["emby"] = true },
                                onAskUnlink = { embyConfirmUnlink = !embyConfirmUnlink },
                                onConfirmUnlink = { pushMediaServerUnlink("emby") },
                                onCancelUnlink = { embyConfirmUnlink = false },
                                onSync = { if (AdminApiHelper.isLive(app)) scope.launch { AdminApiHelper.requestJson(app, "POST", "/api/library/scan") } },
                            )

                            "files" -> FolderSettingCard(
                                serving = false,
                                scanning = false,
                                trackCount = folderTracks ?: defaultTrackCount,
                                artistCount = defaultArtistCount,
                                scanInterval = folderScanInterval,
                                infoExpanded = false,
                                expanded = false,
                                onToggleServing = { next ->
                                    if (next) {
                                        folderServing = true
                                        pushLibrarySourcesSwitch("folder", true)
                                    }
                                },
                                onToggleExpand = {},
                                onSelectInterval = {
                                    folderScanInterval = it
                                    pushLibraryEvery(parseEveryMinutes(it))
                                },
                                onScan = { if (AdminApiHelper.isLive(app)) scope.launch { AdminApiHelper.requestJson(app, "POST", "/api/library/scan") } },
                                onToggleInfo = { folderInfoExpanded = !folderInfoExpanded },
                            )
                        }
                    }
                }
            }
        }

        // 来源顺序（仅在开启 > 1 个曲库时显示，对齐 Account.tsx:109 + LibraryOrder.tsx）
        if (effectiveOrder.size > 1) {
            item {
                SettingAccordionCard(
                    title = "来源顺序",
                    says = "同一首歌几处都有时只显示一份，放排在前面的；它连不上就换下一份",
                    icon = { SourceBadgeIcon("library", size = DesignTokens.Layout.chipRadiusDp, cornerRadius = 6.dp) },
                    light = SettingLight.Ok,
                    stateLabel = "${effectiveOrder.size} 个来源",
                    expanded = isExpanded("order"),
                    onToggle = { toggleCard("order") },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        effectiveOrder.forEachIndexed { idx, key ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                    .background(palette.elevated.copy(alpha = 0.52f))
                                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("${idx + 1}", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                                Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                                Text(libNameOf(key), color = palette.inkBright, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                SubMiniOrderButton("↑", enabled = idx > 0) {
                                    val fromPos = customLibOrder.indexOf(key)
                                    val prevKey = effectiveOrder[idx - 1]
                                    val toPos = customLibOrder.indexOf(prevKey)
                                    if (fromPos >= 0 && toPos >= 0) {
                                        customLibOrder[fromPos] = prevKey
                                        customLibOrder[toPos] = key
                                        val enabledSet = effectiveOrder.toSet()
                                        pushLibraryOrder(customLibOrder.filter { it in enabledSet })
                                    }
                                }
                                Spacer(Modifier.width(6.dp))
                                SubMiniOrderButton("↓", enabled = idx < effectiveOrder.lastIndex) {
                                    val fromPos = customLibOrder.indexOf(key)
                                    val nextKey = effectiveOrder[idx + 1]
                                    val toPos = customLibOrder.indexOf(nextKey)
                                    if (fromPos >= 0 && toPos >= 0) {
                                        customLibOrder[fromPos] = nextKey
                                        customLibOrder[toPos] = key
                                        val enabledSet = effectiveOrder.toSet()
                                        pushLibraryOrder(customLibOrder.filter { it in enabledSet })
                                    }
                                }
                            }
                        }
                    }
                    SettingThinDivider()
                    SettingKeyValueRow("判断重复", "歌名、歌手相同，时长相差 3 秒以内；同一个来源里的两份不算重复")
                    SettingKeyValueRow("收藏", "点收藏，每个有这首歌的服务器都会记上；文件夹里的歌记在这台 NAS 上")
                    SettingKeyValueRow("歌单", "收藏和歌单存在服务器上时，各服务器的歌单都列出来；往歌单里加歌，加的是那个服务器上的那份")
                }
            }
        }
        } // end if (canSettings) 曲库

        // ═════════════════════════════════════════════════════════════════════
        // ═════════════════════════════════════════════════════════════════════
        item { SettingGroupHeader("播放") }
        if (currentMe.canChangeMode && app != null) item {
            LiquidGlassSurface(shape = RoundedCornerShape(DesignTokens.Layout.nowBarRadiusDp),
                elevation = DesignTokens.Layout.hairlineDp * 0, blurRadius = DesignTokens.Layout.hairlineDp * 0) {
                ModeRow(listening = false) { app.openExperience() }
            }
        }

        item {
            val serverCfg by (app?.serverConfig?.collectAsState() ?: remember { mutableStateOf(com.trackferry.nativeapp.model.ServerConfig()) })
            val hasBoth = serverCfg.lanUrl.isNotBlank() && serverCfg.wanUrl.isNotBlank() && serverCfg.lanUrl != serverCfg.wanUrl
            val usingAway = app?.isAwayQualityContext() == true
            val activeTier = if (usingAway) serverCfg.wanQuality else serverCfg.lanQuality
            fun tierLabel(t: com.trackferry.nativeapp.model.QualityTier) = if (t == com.trackferry.nativeapp.model.QualityTier.Original) "原文件" else "${t.bitrateKbps}k"
            fun parseTier(label: String) = when (label) {
                "320k" -> com.trackferry.nativeapp.model.QualityTier.High320
                "192k" -> com.trackferry.nativeapp.model.QualityTier.Standard192
                "128k" -> com.trackferry.nativeapp.model.QualityTier.Saver128
                else -> com.trackferry.nativeapp.model.QualityTier.Original
            }
            val convertingSpeakers = qualitySpeakers.count { it.third }
            val localSummary = if (hasBoth) {
                "在家 ${tierLabel(serverCfg.lanQuality)} · 在外 ${tierLabel(serverCfg.wanQuality)}"
            } else if (activeTier != com.trackferry.nativeapp.model.QualityTier.Original) {
                "本机 ${activeTier.bitrateKbps}k${if (webCodec == "aac") " AAC" else " MP3"}"
            } else {
                "本机原文件"
            }
            val qualitySays = listOfNotNull(
                localSummary,
                if (castMp3) "投屏 MP3" else null,
                if (convertingSpeakers > 0) "$convertingSpeakers 台音箱转 MP3" else null,
                if (onlineQuality == "standard") "线上省流量" else null,
            ).joinToString(" · ")

            SettingAccordionCard(
                title = "音质",
                says = qualitySays,
                icon = { SettingNotesIcon(tint = palette.ink2) },
                expanded = isExpanded("quality"),
                onToggle = { toggleCard("quality") },
            ) {
                // 块 1：曲库（单地址显示一行并绑定当前实际生效线路，双地址分「在家」「在外」两行，不出现 LAN/WAN）
                SettingQualityTile(title = "曲库", subtitle = "音乐文件夹、飞牛、Navidrome、Jellyfin、Emby") {
                    if (hasBoth) {
                        SettingSegmentedRow(
                            title = "在家",
                            subtitle = if (serverCfg.lanQuality == com.trackferry.nativeapp.model.QualityTier.Original) "原文件直出" else "超过 ${serverCfg.lanQuality.bitrateKbps}k 时先转小再放",
                            options = listOf("原文件", "320k", "192k", "128k"),
                            selected = tierLabel(serverCfg.lanQuality),
                            onSelect = { label -> app?.setHomeQuality(parseTier(label)) },
                        )
                        SettingThinDivider()
                        SettingSegmentedRow(
                            title = "在外",
                            subtitle = "走手机流量或在外线路时用这个音质",
                            options = listOf("原文件", "320k", "192k", "128k"),
                            selected = tierLabel(serverCfg.wanQuality),
                            onSelect = { label -> app?.setAwayQuality(parseTier(label)) },
                        )
                    } else {
                        SettingSegmentedRow(
                            title = if (usingAway) "本机播放（当前：在外/流量）" else "本机播放",
                            subtitle = if (activeTier == com.trackferry.nativeapp.model.QualityTier.Original) "只管这台设备，原文件直出" else "比 ${activeTier.bitrateKbps}k 大的先转小再放",
                            options = listOf("原文件", "320k", "192k", "128k"),
                            selected = tierLabel(activeTier),
                            onSelect = { label ->
                                val tier = parseTier(label)
                                app?.setCurrentRouteQuality(tier, applyImmediately = false)
                            },
                        )
                    }
                    val needsCodec = serverCfg.lanQuality != com.trackferry.nativeapp.model.QualityTier.Original || serverCfg.wanQuality != com.trackferry.nativeapp.model.QualityTier.Original
                    if (needsCodec) {
                        SettingThinDivider()
                        SettingSegmentedRow(
                            title = "转成",
                            subtitle = if (webCodec == "aac") "AAC，同样码率比 MP3 好听" else "MP3，哪里都能放",
                            options = listOf("MP3", "AAC"),
                            selected = webCodec.uppercase(),
                            onSelect = {
                                val next = it.lowercase()
                                webCodec = next
                                app?.preferences?.saveWebCodec(next)
                            },
                        )
                    }
                    SettingThinDivider()
                    SettingSegmentedRow(
                        title = "投屏",
                        subtitle = if (castMp3) "无损歌先转成 320k MP3" else "电视或投放设备放不了 FLAC 时选 MP3",
                        options = listOf("原文件", "MP3"),
                        selected = if (castMp3) "MP3" else "原文件",
                        onSelect = { sel ->
                            val next = sel == "MP3"
                            castMp3 = next
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "PUT", "/api/library/cast", JSONObject().put("mp3", next))
                                }
                            }
                        },
                    )
                    if (qualitySpeakers.isNotEmpty()) {
                        SettingThinDivider()
                        qualitySpeakers.forEachIndexed { idx, (spkId, spkName, mp3On) ->
                            SubToggleRow(
                                title = spkName,
                                subtitle = if (mp3On) "无损歌先转成 320k MP3" else "音箱放无损不出声时打开",
                                checked = mp3On,
                                onCheckedChange = { next ->
                                    qualitySpeakers[idx] = Triple(spkId, spkName, next)
                                    if (AdminApiHelper.isLive(app)) {
                                        scope.launch {
                                            AdminApiHelper.requestJson(app, "PATCH", "/api/devices/$spkId", JSONObject().put("mp3", next))
                                        }
                                    }
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))

                // 块 2：在线音源（1:1 对齐 QualityCard.tsx）
                SettingQualityTile(title = "在线音源", subtitle = "酷我、酷狗、咪咕、网易云") {
                    SettingSegmentedRow(
                        title = "音质",
                        subtitle = if (onlineQuality == "high") "免费接口多是 128k，网易云会员可到 320k" else "一律 128k，起播快；音乐服务器的歌也给 MP3",
                        options = listOf("要最高", "省流量"),
                        selected = if (onlineQuality == "high") "要最高" else "省流量",
                        onSelect = { sel ->
                            val next = if (sel == "要最高") "high" else "standard"
                            onlineQuality = next
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "PUT", "/api/sources/quality", JSONObject().put("quality", next))
                                }
                            }
                        },
                    )
                }

                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))

                // 块 3：音乐服务器（1:1 对齐 QualityCard.tsx）
                SettingQualityTile(title = "音乐服务器", subtitle = "") {
                    if (subsonicServers.isEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("还没加服务器", color = palette.ink, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
                                Text("加了之后，投屏和存到本机的格式在这里选", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                            }
                            Text(
                                text = "去添加",
                                color = palette.stone,
                                fontSize = DesignTokens.TypeSize.caption,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clickable { openCard("servers") }
                                    .padding(horizontal = DesignTokens.Layout.sheetHandleHeightDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                            )
                        }
                    } else {
                        subsonicServers.forEachIndexed { idx, srv ->
                            if (idx > 0) SettingThinDivider()
                            Text(srv.name, color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                            SettingSegmentedRow(
                                title = "投屏",
                                subtitle = if (srv.castMp3) "MP3，哪台设备都认得" else "原文件，取不到时给 MP3",
                                options = listOf("原文件", "MP3"),
                                selected = if (srv.castMp3) "MP3" else "原文件",
                                onSelect = { sel ->
                                    val next = srv.copy(castMp3 = sel == "MP3")
                                    subsonicServers[idx] = next
                                    if (AdminApiHelper.isLive(app)) {
                                        scope.launch {
                                            val body = JSONObject()
                                                .put("keep", next.keep)
                                                .put("mp3", next.keepMp3)
                                                .put("cast_mp3", next.castMp3)
                                            AdminApiHelper.requestJson(app, "PUT", "/api/sources/subsonic/${srv.id}/keep", body)
                                        }
                                    }
                                },
                            )
                            if (srv.keep) {
                                Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                                SettingSegmentedRow(
                                    title = "存到本机",
                                    subtitle = if (srv.keepMp3) "存 MP3，哪台设备都能放" else "存原文件，放不了无损的设备另取 MP3",
                                    options = listOf("原文件", "MP3"),
                                    selected = if (srv.keepMp3) "MP3" else "原文件",
                                    onSelect = { sel ->
                                        val next = srv.copy(keepMp3 = sel == "MP3")
                                        subsonicServers[idx] = next
                                        if (AdminApiHelper.isLive(app)) {
                                            scope.launch {
                                                val body = JSONObject()
                                                    .put("keep", next.keep)
                                                    .put("mp3", next.keepMp3)
                                                    .put("cast_mp3", next.castMp3)
                                                AdminApiHelper.requestJson(app, "PUT", "/api/sources/subsonic/${srv.id}/keep", body)
                                            }
                                        }
                                    },
                                )
                            } else {
                                Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("存到本机", color = palette.ink, fontSize = DesignTokens.TypeSize.body)
                                        Text("没打开，听过的歌不存", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                                    }
                                    Text(
                                        text = "去打开",
                                        color = palette.stone,
                                        fontSize = DesignTokens.TypeSize.caption,
                                        modifier = Modifier.clickable { openCard("servers") },
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                Text(
                    text = "每首歌实际的格式和码率，在“此刻”页歌名下面。",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.caption,
                )
            }
        }

        // ═════════════════════════════════════════════════════════════════════
        // 分组 3：小爱音箱（100% 照 Account.tsx + AddressCard.tsx + Listening.tsx + Playing.tsx）
        // ═════════════════════════════════════════════════════════════════════
        if (canSettings) {
        item { SettingGroupHeader("小爱音箱") }

        // 小米账号（Account.tsx:170-195）
        item {
            SettingAccordionCard(
                title = "小米账号",
                says = "用来读取音箱听到的话和控制播放",
                icon = { PlatformDrawableIcon(platformKeyOrName = "xiaoai", size = DesignTokens.Layout.nowBarCoverSizeDp) },
                light = if (!xiaomiReported) null else if (xiaomiLinked) SettingLight.Ok else SettingLight.Warn,
                stateLabel = if (!xiaomiReported) null else if (xiaomiLinked) "已关联" else "未关联",
                expanded = isExpanded("xiaomi"),
                onToggle = { toggleCard("xiaomi") },
            ) {
                if (xiaomiLinked) {
                    SettingKeyValueRow("小米 ID", xiaomiUserId.ifBlank { "已绑定" })
                    if (xiaomiLinkedAt.isNotBlank()) {
                        SettingKeyValueRow("关联", xiaomiLinkedAt)
                    }
                    if (xiaomiTokenNote.isNotBlank()) {
                        SettingKeyValueRow("访问令牌", xiaomiTokenNote)
                    }
                    if (xiaomiLastPoll.isNotBlank()) {
                        SettingKeyValueRow("读取音箱", xiaomiLastPoll)
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    SubActionPill(if (xiaomiLinked) "重新登录" else "关联小米账号", accent = !xiaomiLinked) {
                        confirmUnlinkXiaomi = false
                        if (!AdminApiHelper.isLive(app)) {
                            xiaomiLinked = true
                            xiaomiNotice = "已更新小米账号登录（演示）"
                        } else {
                            xiaomiLoginTab = "qr"
                            xiaomiQrBytes = null
                            xiaomiPwChallenge = ""
                            xiaomiPwCaptchaBytes = null
                            xiaomiPwCode = ""
                            xiaomiQrState = "正在获取米家二维码…"
                            xiaomiLoginOpen = true
                            scope.launch {
                                AdminApiHelper.requestJson(app, "POST", "/api/xiaomi/qr")
                                    .onSuccess { qrRes ->
                                        val qrId = qrRes.optString("id")
                                        val pngPath = if (qrId.isNotBlank()) {
                                            "/api/xiaomi/qr.png?id=${java.net.URLEncoder.encode(qrId, "UTF-8")}"
                                        } else "/api/xiaomi/qr.png"
                                        AdminApiHelper.requestBytes(app, "GET", pngPath)
                                            .onSuccess { bytes ->
                                                xiaomiQrBytes = bytes
                                                xiaomiQrState = "请用米家 App 扫描二维码并确认"
                                            }
                                            .onFailure { xiaomiQrState = it.message ?: "二维码图片加载失败" }
                                    }
                                    .onFailure { xiaomiQrState = it.message ?: "启动扫码登录失败" }
                            }
                        }
                    }
                    if (xiaomiLinked && !confirmUnlinkXiaomi) {
                        SubActionPill("解除关联") { confirmUnlinkXiaomi = true }
                    }
                }
                if (confirmUnlinkXiaomi) {
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    SettingConfirmBox(
                        text = "解除后会删除 NAS 上的小米登录凭据，不再读取口令。音箱设置会保留，下次关联后恢复。",
                        confirmLabel = "确认解除",
                        onConfirm = {
                            xiaomiLinked = false
                            confirmUnlinkXiaomi = false
                            xiaomiNotice = null
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "DELETE", "/api/xiaomi")
                                        .onFailure { xiaomiNotice = it.message ?: "解除关联失败" }
                                }
                            }
                        },
                        onCancel = { confirmUnlinkXiaomi = false },
                    )
                }
                if (xiaomiLoginOpen) {
                    LaunchedEffect(xiaomiLoginOpen, xiaomiLoginTab) {
                        if (!xiaomiLoginOpen || xiaomiLoginTab != "qr" || !AdminApiHelper.isLive(app)) return@LaunchedEffect
                        while (xiaomiLoginOpen && xiaomiLoginTab == "qr") {
                            delay(1500L)
                            AdminApiHelper.requestJson(app, "GET", "/api/xiaomi/qr").onSuccess { st ->
                                val state = st.optString("state")
                                when (state) {
                                    "linked", "done", "ok", "confirmed" -> {
                                        AdminApiHelper.requestJson(app, "GET", "/api/xiaomi").onSuccess { x ->
                                            val acc = x.optJSONObject("account") ?: x
                                            xiaomiLinked = acc.optBoolean("linked", true)
                                            xiaomiUserId = acc.optString("user_id", xiaomiUserId)
                                        }
                                        xiaomiNotice = "小米账号已关联成功"
                                        xiaomiLoginOpen = false
                                    }
                                    "expired", "failed" -> xiaomiQrState = st.optString("error").ifBlank { "二维码已失效，请重新打开" }
                                    else -> Unit
                                }
                            }
                        }
                    }
                    SubPageGlassDialogSheet(
                        title = "关联小米账号",
                        subtitle = "登录凭据仅保存在你的 NAS 本机",
                        onDismiss = {
                            xiaomiLoginOpen = false
                            xiaomiPwChallenge = ""
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "DELETE", "/api/xiaomi/qr")
                                    AdminApiHelper.requestJson(app, "DELETE", "/api/xiaomi/password")
                                }
                            }
                        },
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                        ) {
                            SegmentedRow(
                                options = listOf("米家扫码", "账号密码"),
                                selected = if (xiaomiLoginTab == "qr") "米家扫码" else "账号密码",
                                onSelect = { xiaomiLoginTab = if (it == "米家扫码") "qr" else "password" },
                            )
                            if (xiaomiLoginTab == "qr") {
                                val qrBmp = remember(xiaomiQrBytes) {
                                    xiaomiQrBytes?.let { runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                                        .background(palette.elevated.copy(alpha = 0.65f))
                                        .padding(DesignTokens.Layout.gutterDp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                        if (qrBmp != null) {
                                            Image(
                                                bitmap = qrBmp.asImageBitmap(),
                                                contentDescription = "米家登录二维码",
                                                modifier = Modifier
                                                    .size(DesignTokens.Layout.playerCoverDp * 2)
                                                    .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp)),
                                            )
                                        }
                                        Text(
                                            text = xiaomiQrState.ifBlank { "请用米家 App 扫一扫" },
                                            color = palette.ink2,
                                            fontSize = DesignTokens.TypeSize.caption,
                                        )
                                    }
                                }
                            } else {
                                SubAddressField(label = "小米账号 / 手机号 / 邮箱", value = xiaomiPwUser, onValueChange = { xiaomiPwUser = it })
                                SubPasswordField(label = "密码", value = xiaomiPwPass, onValueChange = { xiaomiPwPass = it })
                                if (xiaomiPwChallenge == "need_captcha") {
                                    val capBmp = remember(xiaomiPwCaptchaBytes) {
                                        xiaomiPwCaptchaBytes?.let { runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
                                    }
                                    if (capBmp != null) {
                                        Image(
                                            bitmap = capBmp.asImageBitmap(),
                                            contentDescription = "小米图形验证码",
                                            modifier = Modifier
                                                .height(DesignTokens.Layout.dockHeightDp)
                                                .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp)),
                                        )
                                    }
                                    SubAddressField(label = "图形验证码", value = xiaomiPwCode, onValueChange = { xiaomiPwCode = it })
                                    Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                        SubActionPill("提交验证码", accent = true) {
                                            scope.launch {
                                                AdminApiHelper.requestJson(app, "POST", "/api/xiaomi/password/captcha", JSONObject().put("code", xiaomiPwCode.trim()))
                                                    .onSuccess { res ->
                                                        val st = res.optString("state")
                                                        if (st == "linked" || res.optBoolean("linked", false)) {
                                                            AdminApiHelper.requestJson(app, "GET", "/api/xiaomi").onSuccess { x ->
                                                                val acc = x.optJSONObject("account") ?: x
                                                                xiaomiLinked = acc.optBoolean("linked", true)
                                                                xiaomiUserId = acc.optString("user_id", xiaomiUserId)
                                                            }
                                                            xiaomiLinked = true
                                                            xiaomiPwChallenge = ""
                                                            xiaomiNotice = "小米账号登录成功"
                                                            xiaomiLoginOpen = false
                                                        } else if (st == "need_verify") {
                                                            xiaomiPwChallenge = "need_verify"
                                                            xiaomiPwCode = ""
                                                            xiaomiQrState = res.optString("message").ifBlank { "请输入短信或邮箱二次验证码" }
                                                        } else if (st == "need_captcha") {
                                                            xiaomiPwCode = ""
                                                            xiaomiQrState = res.optString("message").ifBlank { "验证码不正确，已刷新，请重试" }
                                                            AdminApiHelper.requestBytes(app, "GET", "/api/xiaomi/password/captcha.png")
                                                                .onSuccess { xiaomiPwCaptchaBytes = it }
                                                        } else {
                                                            xiaomiQrState = res.optString("message").ifBlank { "请重试验证码" }
                                                        }
                                                    }
                                                    .onFailure { xiaomiQrState = it.message ?: "验证码提交失败" }
                                            }
                                        }
                                        SubActionPill("换一张") {
                                            scope.launch {
                                                AdminApiHelper.requestJson(app, "POST", "/api/xiaomi/password/captcha/refresh").onSuccess {
                                                    AdminApiHelper.requestBytes(app, "GET", "/api/xiaomi/password/captcha.png").onSuccess { xiaomiPwCaptchaBytes = it }
                                                }
                                            }
                                        }
                                    }
                                } else if (xiaomiPwChallenge == "need_verify") {
                                    SubAddressField(label = "二次验证码（短信 / 邮箱）", value = xiaomiPwCode, onValueChange = { xiaomiPwCode = it })
                                    SubActionPill("提交二次验证", accent = true) {
                                        scope.launch {
                                            AdminApiHelper.requestJson(app, "POST", "/api/xiaomi/password/verify", JSONObject().put("code", xiaomiPwCode.trim()))
                                                .onSuccess { res ->
                                                    val st = res.optString("state")
                                                    if (st == "linked" || res.optBoolean("linked", false)) {
                                                        AdminApiHelper.requestJson(app, "GET", "/api/xiaomi").onSuccess { x ->
                                                            val acc = x.optJSONObject("account") ?: x
                                                            xiaomiLinked = acc.optBoolean("linked", true)
                                                            xiaomiUserId = acc.optString("user_id", xiaomiUserId)
                                                        }
                                                        xiaomiLinked = true
                                                        xiaomiPwChallenge = ""
                                                        xiaomiNotice = "小米账号登录成功"
                                                        xiaomiLoginOpen = false
                                                    } else {
                                                        xiaomiQrState = res.optString("message").ifBlank { "验证未完成，请核对验证码" }
                                                    }
                                                }
                                                .onFailure { xiaomiQrState = it.message ?: "二次验证失败" }
                                        }
                                    }
                                } else {
                                    SubActionPill("登录", accent = true) {
                                        if (xiaomiPwUser.isBlank() || xiaomiPwPass.isBlank()) {
                                            xiaomiQrState = "请填写小米账号和密码"
                                        } else {
                                            xiaomiQrState = "正在登录小米账号…"
                                            scope.launch {
                                                val body = JSONObject().put("account", xiaomiPwUser.trim()).put("password", xiaomiPwPass)
                                                AdminApiHelper.requestJson(app, "POST", "/api/xiaomi/password", body)
                                                    .onSuccess { res ->
                                                        xiaomiPwPass = ""
                                                        val st = res.optString("state")
                                                        when (st) {
                                                            "linked", "done", "ok" -> {
                                                                AdminApiHelper.requestJson(app, "GET", "/api/xiaomi").onSuccess { x ->
                                                                    val acc = x.optJSONObject("account") ?: x
                                                                    xiaomiLinked = acc.optBoolean("linked", true)
                                                                    xiaomiUserId = acc.optString("user_id", xiaomiUserId)
                                                                }
                                                                xiaomiLinked = true
                                                                xiaomiNotice = "小米账号登录成功"
                                                                xiaomiLoginOpen = false
                                                            }
                                                            "need_captcha" -> {
                                                                xiaomiPwChallenge = "need_captcha"
                                                                xiaomiPwCode = ""
                                                                xiaomiQrState = res.optString("message").ifBlank { "请输入下方图形验证码" }
                                                                AdminApiHelper.requestBytes(app, "GET", "/api/xiaomi/password/captcha.png")
                                                                    .onSuccess { xiaomiPwCaptchaBytes = it }
                                                            }
                                                            "need_verify" -> {
                                                                xiaomiPwChallenge = "need_verify"
                                                                xiaomiPwCode = ""
                                                                xiaomiQrState = res.optString("message").ifBlank { "请输入小米发送的二次验证码" }
                                                            }
                                                            else -> {
                                                                xiaomiQrState = res.optString("message").ifBlank { "登录未完成（$st），可改用米家扫码" }
                                                            }
                                                        }
                                                    }
                                                    .onFailure { xiaomiQrState = it.message ?: "密码登录失败" }
                                            }
                                        }
                                    }
                                }
                                if (xiaomiQrState.isNotBlank()) {
                                    Text(xiaomiQrState, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                                }
                            }
                        }
                    }
                }
                if (!xiaomiNotice.isNullOrBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    Text(xiaomiNotice.orEmpty(), color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                }
            }
        }

        // 音箱取歌地址（AddressCard.tsx:88-158）
        item {
            val isLocalDraft = draftStreamUrl.contains("127.0.0.1") || draftStreamUrl.contains("localhost", ignoreCase = true)
            SettingAccordionCard(
                title = "音箱取歌地址",
                says = savedStreamUrl.ifBlank { "音箱靠这个地址拿音频。没设好时，音箱会答应了却一直不出声" },
                icon = {
                    SvgPathIcon(
                        pathData = "M10 14a4.5 4.5 0 0 0 6.4 0l3-3a4.5 4.5 0 0 0-6.4-6.4l-1.2 1.2M14 10a4.5 4.5 0 0 0-6.4 0l-3 3a4.5 4.5 0 0 0 6.4 6.4l1.2-1.2",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                light = if (savedStreamUrl.isBlank()) SettingLight.Warn else SettingLight.Ok,
                stateLabel = if (savedStreamUrl.isBlank()) "还没设置" else "已设置",
                expanded = isExpanded("address"),
                onToggle = { toggleCard("address") },
            ) {
                SubAddressField(
                    label = "音箱能打开的地址",
                    value = draftStreamUrl,
                    onValueChange = {
                        draftStreamUrl = it
                        streamUrlResult = null
                    },
                )
                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    SubActionPill(
                        label = if (streamUrlTesting) "正在试…" else "保存并试一下",
                        accent = true,
                    ) {
                        val trimmed = draftStreamUrl.trim().trimEnd('/')
                        if (trimmed.isBlank()) return@SubActionPill
                        val lower = trimmed.lowercase()
                        if (lower.contains("://") && !lower.startsWith("http://") && !lower.startsWith("https://")) {
                            streamUrlResult = false to "只支持 http:// 或 https:// 开头的地址。"
                            return@SubActionPill
                        }
                        if (lower.contains("127.0.0.1") || lower.contains("localhost") || lower.contains("::1")) {
                            streamUrlResult = false to "127.0.0.1、localhost 或 ::1 指的是音箱自己，要填这台 NAS 在局域网里的地址。"
                            return@SubActionPill
                        }
                        streamUrlTesting = true
                        scope.launch {
                            if (!AdminApiHelper.isLive(app)) {
                                delay(350L)
                                savedStreamUrl = trimmed
                                streamUrlTesting = false
                                streamUrlResult = true to "已保存。通了：用这个地址能拿到这台 TrackFerry 的音频（14 毫秒）。"
                            } else {
                                AdminApiHelper.requestJson(app, "PUT", "/api/public-url", JSONObject().put("url", trimmed))
                                    .onSuccess {
                                        savedStreamUrl = trimmed
                                        streamUrlFrom = "page"
                                        AdminApiHelper.requestJson(app, "POST", "/api/public-url/check", JSONObject().put("url", trimmed))
                                            .onSuccess { chk ->
                                                val ok = chk.optBoolean("ok", false)
                                                val ms = chk.optLong("ms", 0L)
                                                val why = chk.optString("why")
                                                val status = chk.optInt("status", 0)
                                                val detail = chk.optString("detail")
                                                val msg = when {
                                                    ok -> "已保存。通了：用这个地址能拿到这台 TrackFerry 的音频（${ms} 毫秒）。"
                                                    why == "other" -> "已保存，但这个地址打开的不是这台 TrackFerry（${ms} 毫秒）。"
                                                    why == "status" -> "已保存，但 /stream/ 返回 HTTP $status，反向代理可能漏转了音频路径。"
                                                    else -> "已保存，但从 NAS 侧没连上：${detail.ifBlank { "网络不可达或路由未回环" }}。"
                                                }
                                                streamUrlResult = ok to msg
                                            }
                                            .onFailure { err ->
                                                streamUrlResult = false to (err.message ?: "探测失败")
                                            }
                                    }
                                    .onFailure { err ->
                                        streamUrlResult = false to (err.message ?: "保存地址失败")
                                    }
                                streamUrlTesting = false
                            }
                        }
                    }
                    if (streamUrlFrom == "page") {
                        SubActionPill("恢复默认") {
                            scope.launch {
                                AdminApiHelper.requestJson(app, "PUT", "/api/public-url", JSONObject().put("empty", true))
                                    .onSuccess { res ->
                                        val u = res.optString("url")
                                        savedStreamUrl = u
                                        draftStreamUrl = u
                                        streamUrlFrom = res.optString("from")
                                        streamUrlResult = true to "已恢复成安装时的地址。"
                                    }
                                    .onFailure { err -> streamUrlResult = false to (err.message ?: "恢复失败") }
                            }
                        }
                    }
                }
                if (isLocalDraft && streamUrlResult == null) {
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    Text(
                        text = "127.0.0.1 和 localhost 指的是音箱自己，要填这台 NAS 在局域网里的地址。",
                        color = palette.bad,
                        fontSize = DesignTokens.TypeSize.micro,
                    )
                }
                streamUrlResult?.let { (ok, text) ->
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    Text(text, color = if (ok) palette.ok else palette.bad, fontSize = DesignTokens.TypeSize.micro, lineHeight = DesignTokens.TypeSize.bodyLarge)
                }
                SettingThinDivider()
                Text("音箱和 NAS 在同一个家", color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                Text(
                    text = "填 NAS 的局域网地址和端口，例如 192.168.1.10:18561，后面不用加路径。",
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.micro,
                    lineHeight = DesignTokens.TypeSize.bodyLarge,
                )
                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                Text("音箱在别处", color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                Text(
                    text = "填反向代理后的完整网址，例如 https://music.example.com。代理要连 /stream/ 一起转，只转网页的话音箱连得上却没声音。",
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.micro,
                    lineHeight = DesignTokens.TypeSize.bodyLarge,
                )
            }
        }

        // 听歌识别（Listening.tsx:75-119）
        item {
            SettingAccordionCard(
                title = "听歌识别",
                says = "多久问一次小米音箱听到了什么。说“小爱同学，放晴天”靠的就是它",
                icon = {
                    SvgPathIcon(
                        pathData = "M7 9.5a5 5 0 1 1 9.2 2.7c-.9 1.4-2.2 2.1-2.2 3.8a2.7 2.7 0 0 1-5.2.9M9.6 9.6a2.4 2.4 0 1 1 4 1.8",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                light = if (!listenOn) SettingLight.Warn else null,
                stateLabel = if (listenOn) "开" else "关",
                expanded = isExpanded("listen"),
                onToggle = { toggleCard("listen") },
            ) {
                SubToggleRow(
                    title = "听音箱说的话",
                    subtitle = "关掉后语音点歌不再响应，从网页、电视推歌照常",
                    checked = listenOn,
                    onCheckedChange = {
                        listenOn = it
                        pushListeningSettings(on = it)
                    },
                )
                if (listenOn) {
                    SettingThinDivider()
                    SettingChoiceRow(
                        title = "多久读一次",
                        subtitle = "越短出歌越快。默认 1 秒；常被拒或音箱五台以上时调到 2 秒",
                        options = listOf("1 秒", "1.5 秒", "2 秒", "3 秒", "4 秒", "5 秒", "8 秒", "10 秒"),
                        selected = listenIntervalSec,
                        onSelect = { sel ->
                            listenIntervalSec = sel
                            val nextMs = parseSecMs(sel)
                            if (parseSecMs(listenIdleSec) < nextMs) {
                                listenIdleSec = sel
                            }
                            pushListeningSettings(intervalLabel = sel, idleLabel = listenIdleSec)
                        },
                    )
                    SettingThinDivider()
                    SubToggleRow(
                        title = "没人说话时放慢",
                        subtitle = "音箱 $listenQuietMin 分钟没人说话就改用下面的间隔，一有人说话马上恢复。放慢时第一句点歌会慢一点",
                        checked = listenIdleOn,
                        onCheckedChange = {
                            listenIdleOn = it
                            pushListeningSettings(idleOn = it)
                        },
                    )
                    if (listenIdleOn) {
                        Spacer(Modifier.height(6.dp))
                        SettingChoiceRow(
                            title = "多久没人说话算安静",
                            subtitle = "短一些更省请求，但家里说话少时，隔一阵再点歌常赶上放慢；常在固定时段用音箱的，可以调长",
                            options = listOf("3 分钟", "5 分钟", "10 分钟", "20 分钟", "30 分钟", "60 分钟"),
                            selected = "$listenQuietMin 分钟",
                            onSelect = { label ->
                                val qm = label.removeSuffix(" 分钟").toIntOrNull() ?: 10
                                listenQuietMin = qm
                                pushListeningSettings(quietMin = qm)
                            },
                        )
                        Spacer(Modifier.height(6.dp))
                        val minIdleMs = parseSecMs(listenIntervalSec)
                        val idleOptions = listOf("4 秒", "6 秒", "10 秒", "15 秒", "20 秒", "30 秒")
                            .filter { parseSecMs(it) >= minIdleMs }
                            .ifEmpty { listOf("10 秒", "15 秒", "20 秒", "30 秒") }
                        SettingChoiceRow(
                            title = "放慢后多久读一次",
                            subtitle = "",
                            options = idleOptions,
                            selected = if (listenIdleSec in idleOptions) listenIdleSec else idleOptions.first(),
                            onSelect = { sel ->
                                listenIdleSec = sel
                                pushListeningSettings(idleLabel = sel)
                            },
                        )
                    }
                    SettingThinDivider()
                    SubToggleRow(
                        title = "被限流时所有音箱一起等",
                        subtitle = "一台被拒，同账号的音箱一起歇一会儿（最多 5 分钟），更不容易一直被拒",
                        checked = listenTogether,
                        onCheckedChange = {
                            listenTogether = it
                            pushListeningSettings(together = it)
                        },
                    )
                    SettingThinDivider()
                    SubToggleRow(
                        title = "睡眠时段",
                        subtitle = "这段时间完全不读，说话点歌没反应，网页送歌照常",
                        checked = listenSleepOn,
                        onCheckedChange = {
                            listenSleepOn = it
                            pushListeningSettings(sleepOn = it)
                        },
                    )
                    if (listenSleepOn) {
                        Spacer(Modifier.height(6.dp))
                        Text("从几点到几点", color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                        Text("结束早于开始时跨过零点，例如 23:00 到 07:00", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                        Spacer(Modifier.height(6.dp))
                        val hhmmRe = remember { Regex("^([01]\\d|2[0-3]):[0-5]\\d$") }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                SubAddressField(
                                    label = "开始",
                                    value = listenSleepFrom,
                                    onValueChange = { v ->
                                        listenSleepFrom = v.take(5)
                                        if (!hhmmRe.matches(listenSleepFrom)) {
                                            listenSleepError = "请按 HH:MM 填写（例如 01:00）"
                                        } else if (listenSleepFrom == listenSleepTo) {
                                            listenSleepError = "开始与结束时间不能相同"
                                        } else {
                                            listenSleepError = null
                                            pushListeningSettings(sleepFrom = listenSleepFrom, sleepTo = listenSleepTo)
                                        }
                                    },
                                )
                            }
                            Text("到", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption, modifier = Modifier.padding(top = 14.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                SubAddressField(
                                    label = "结束",
                                    value = listenSleepTo,
                                    onValueChange = { v ->
                                        listenSleepTo = v.take(5)
                                        if (!hhmmRe.matches(listenSleepTo)) {
                                            listenSleepError = "请按 HH:MM 填写（例如 07:00）"
                                        } else if (listenSleepFrom == listenSleepTo) {
                                            listenSleepError = "开始与结束时间不能相同"
                                        } else {
                                            listenSleepError = null
                                            pushListeningSettings(sleepFrom = listenSleepFrom, sleepTo = listenSleepTo)
                                        }
                                    },
                                )
                            }
                        }
                        if (!listenSleepError.isNullOrBlank()) {
                            Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                            Text(listenSleepError.orEmpty(), color = palette.bad, fontSize = DesignTokens.TypeSize.micro)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "按你这台设备的时间填。NAS 和你这里同一个时区。",
                            color = palette.ink3,
                            fontSize = 11.5.sp,
                        )
                    }
                }
            }
        }

        // 连续播放（Playing.tsx:25-44，完整 9 档时长，默认 3 小时）
        item {
            SettingAccordionCard(
                title = "连续播放",
                says = "放完接着放什么，音箱、本机、电视和投放都一样",
                icon = { SettingNotesIcon(tint = palette.ink2) },
                expanded = isExpanded("playing"),
                onToggle = { toggleCard("playing") },
            ) {
                SettingChoiceRow(
                    title = "单曲播完",
                    subtitle = "手动排入队列的歌曲先播；标记了排除的歌单曲目不会被自动抽中。",
                    options = listOf("播完停止", "继续随机放音乐"),
                    selected = if (playingSingleRandom) "继续随机放音乐" else "播完停止",
                    onSelect = { sel ->
                        val next = sel == "继续随机放音乐"
                        playingSingleRandom = next
                        pushPlayingSettings(singleRandom = next)
                    },
                )
                if (playingSingleRandom) {
                    SettingThinDivider()
                    SettingChoiceRow(
                        title = "随机音乐来源",
                        subtitle = "音乐收藏里没有可抽的歌曲时，从音乐曲库补上。",
                        options = listOf("音乐曲库", "音乐收藏"),
                        selected = if (playingPool == "library") "音乐曲库" else "音乐收藏",
                        onSelect = { sel ->
                            val next = if (sel == "音乐曲库") "library" else "favorites"
                            playingPool = next
                            pushPlayingSettings(pool = next)
                        },
                    )
                }
                SettingThinDivider()
                Text("按列表播放", color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                Text("歌单、专辑、歌手和收藏按自己的队列继续，到尾按当前播放模式停止或循环。", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                SettingThinDivider()
                val playingHourChoices = buildList {
                    val base = listOf("1 小时", "2 小时", "3 小时", "4 小时", "6 小时", "8 小时", "12 小时", "24 小时", "不限")
                    addAll(base)
                    if (playingHours !in base) add(playingHours)
                }
                SettingChoiceRow(
                    title = "音箱自动续播时长",
                    subtitle = "达到时限后，播放完正在放的这一首。",
                    options = playingHourChoices,
                    selected = playingHours,
                    onSelect = { sel ->
                        playingHours = sel
                        pushPlayingSettings(hoursLabel = sel)
                    },
                )
            }
        }

        // ═════════════════════════════════════════════════════════════════════
        // 分组 4：找歌（100% 照 Sources.tsx + Servers.tsx + AcquireCard.tsx + Comments.tsx）
        // ═════════════════════════════════════════════════════════════════════
        item { SettingGroupHeader("找歌") }

        // 在线音源（Sources.tsx:34-80 + Netease.tsx:15-112）
        item {
            val enabledSrcCount = onlineSources.count { it.enabled }
            var neteaseConfirmLogout by remember { mutableStateOf(false) }
            var neteaseLoginOpen by remember { mutableStateOf(false) }
            var neteasePasteMode by remember { mutableStateOf(false) }
            var neteaseCookieDraft by remember { mutableStateOf("") }

            SettingAccordionCard(
                title = "在线音源",
                says = "曲库没有的歌到这里找，排在前面的优先",
                icon = {
                    SvgPathIcon(
                        pathData = "M3 8.5c3-2.4 6-2.4 9 0s6 2.4 9 0M3 15.5c3-2.4 6-2.4 9 0s6 2.4 9 0",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                light = if (enabledSrcCount > 0) SettingLight.Ok else SettingLight.Off,
                stateLabel = if (enabledSrcCount > 0) "启用 $enabledSrcCount 个" else "都关着",
                expanded = isExpanded("sources"),
                onToggle = { toggleCard("sources") },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                    onlineSources.forEachIndexed { idx, src ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                .background(palette.elevated.copy(alpha = 0.48f))
                                .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${idx + 1}", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro, modifier = Modifier.width(DesignTokens.Layout.gutterDp))
                            SourceBadgeIcon(
                                source = src.key,
                                brand = src.brand.ifBlank { null },
                                size = DesignTokens.Layout.controlSecondaryIconDp,
                            )
                            Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = src.name,
                                    color = if (src.enabled) palette.inkBright else palette.ink3,
                                    fontSize = DesignTokens.TypeSize.body,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (src.key == "netease" && src.enabled) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                    ) {
                                        Text(
                                            text = if (neteaseLinked) (neteaseUser.ifBlank { "已登录" }) else "没登录，只放免费的",
                                            color = palette.ink3,
                                            fontSize = DesignTokens.TypeSize.micro,
                                        )
                                        if (neteaseLinked) {
                                            if (neteaseConfirmLogout) {
                                                Text(
                                                    text = "确认退出",
                                                    color = palette.bad,
                                                    fontSize = DesignTokens.TypeSize.micro,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier.clickable {
                                                        neteaseLinked = false
                                                        neteaseUser = ""
                                                        neteaseConfirmLogout = false
                                                        if (AdminApiHelper.isLive(app)) {
                                                            scope.launch { AdminApiHelper.requestJson(app, "DELETE", "/api/sources/netease/account") }
                                                        }
                                                    },
                                                )
                                                Text(
                                                    text = "取消",
                                                    color = palette.ink3,
                                                    fontSize = DesignTokens.TypeSize.micro,
                                                    modifier = Modifier.clickable { neteaseConfirmLogout = false },
                                                )
                                            } else {
                                                Text(
                                                    text = "退出",
                                                    color = palette.stone,
                                                    fontSize = DesignTokens.TypeSize.micro,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier.clickable { neteaseConfirmLogout = true },
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = "扫码登录",
                                                color = palette.stone,
                                                fontSize = DesignTokens.TypeSize.micro,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.clickable {
                                                    neteasePasteMode = false
                                                    neteaseLoginErr = null
                                                    neteaseQrUrl = ""
                                                    neteaseQrState = if (AdminApiHelper.isLive(app)) "正在向 NAS 获取网易云扫码链接…" else ""
                                                    neteaseLoginOpen = true
                                                    if (AdminApiHelper.isLive(app)) {
                                                        scope.launch {
                                                            AdminApiHelper.requestJson(app, "POST", "/api/sources/netease/qr")
                                                                .onSuccess { res ->
                                                                    neteaseQrUrl = res.optString("url")
                                                                    neteaseQrState = "等待网易云 App 扫码确认（也可复制链接或改用 Cookie 登录）"
                                                                }
                                                                .onFailure { neteaseQrState = it.message ?: "获取扫码会话失败" }
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                } else {
                                    val statusLine = buildString {
                                        when {
                                            !src.enabled -> append("已关闭")
                                            src.lastAt != null -> append("上次 ${src.lastAt} · ${src.lastMs}ms")
                                            else -> append("启动后还没用过")
                                        }
                                        if (src.enabled && src.lastError.isNotBlank()) {
                                            append("，").append(src.lastError)
                                        }
                                    }
                                    Text(
                                        text = statusLine,
                                        color = if (src.enabled && src.lastError.isNotBlank()) palette.bad else palette.ink3,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            TfSwitch(
                                checked = src.enabled,
                                onCheckedChange = { on ->
                                    onlineSources[idx] = src.copy(enabled = on)
                                    if (src.key.startsWith("subsonic-")) {
                                        val srvId = src.key.removePrefix("subsonic-")
                                        val sIdx = subsonicServers.indexOfFirst { it.id == srvId }
                                        if (sIdx >= 0) subsonicServers[sIdx] = subsonicServers[sIdx].copy(enabled = on)
                                    }
                                    if (AdminApiHelper.isLive(app)) {
                                        scope.launch {
                                            AdminApiHelper.requestJson(
                                                app,
                                                "PATCH",
                                                "/api/sources/${src.key}",
                                                JSONObject().put("enabled", on),
                                            ).onSuccess { res ->
                                                SourceCatalog.learnFromSourcesJson(res.optJSONArray("sources"), whole = true)
                                                SourceCatalog.notifySourcesChanged(src.key, on)
                                            }.onFailure {
                                                onlineSources[idx] = src
                                                if (src.key.startsWith("subsonic-")) {
                                                    val srvId = src.key.removePrefix("subsonic-")
                                                    val sIdx = subsonicServers.indexOfFirst { it.id == srvId }
                                                    if (sIdx >= 0) subsonicServers[sIdx] = subsonicServers[sIdx].copy(enabled = src.enabled)
                                                }
                                            }
                                        }
                                    } else {
                                        SourceCatalog.notifySourcesChanged(src.key, on)
                                    }
                                },
                            )
                        }
                    }
                }
                if (neteaseLoginOpen) {
                    LaunchedEffect(neteaseLoginOpen, neteasePasteMode, neteaseQrUrl) {
                        if (!neteaseLoginOpen || neteasePasteMode || neteaseQrUrl.isBlank() || !AdminApiHelper.isLive(app)) return@LaunchedEffect
                        while (neteaseLoginOpen && !neteasePasteMode) {
                            delay(2000L)
                            AdminApiHelper.requestJson(app, "GET", "/api/sources/netease/qr").onSuccess { res ->
                                val st = res.optString("state")
                                if (st == "done") {
                                    val acc = res.optJSONObject("account")
                                    neteaseLinked = acc?.optBoolean("linked", true) ?: true
                                    neteaseUser = acc?.optString("name").orEmpty()
                                        .ifBlank { acc?.optString("nickname").orEmpty() }
                                        .ifBlank { "已登录" }
                                    neteaseLoginOpen = false
                                } else if (st == "expired") {
                                    neteaseQrState = "二维码已过期，请关闭后重试或粘贴 Cookie"
                                }
                            }
                        }
                    }
                    SubPageGlassDialogSheet(
                        title = "登录网易云音乐",
                        subtitle = "登录凭据只留在这台机器的 data/private",
                        onDismiss = {
                            neteaseLoginOpen = false
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch { AdminApiHelper.requestJson(app, "DELETE", "/api/sources/netease/qr") }
                            }
                        },
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                        ) {
                            if (neteasePasteMode) {
                                Text("1. 电脑浏览器打开 music.163.com 并登录", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                                Text("2. 按 F12，进“应用程序 → Cookie”", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                                Text("3. 复制 MUSIC_U 那一行的值，贴到这里", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                                SubPasswordField(
                                    label = "MUSIC_U",
                                    value = neteaseCookieDraft,
                                    onValueChange = { neteaseCookieDraft = it; neteaseLoginErr = null },
                                )
                                SubActionPill(label = "登录", accent = true) {
                                    val cookie = neteaseCookieDraft.trim()
                                    if (cookie.isEmpty()) {
                                        neteaseLoginErr = "请粘贴 MUSIC_U 凭据"
                                    } else if (!AdminApiHelper.isLive(app)) {
                                        neteaseLinked = true
                                        neteaseUser = "已登录"
                                        neteaseCookieDraft = ""
                                        neteaseLoginOpen = false
                                    } else {
                                        neteaseLoginErr = "正在验证凭据…"
                                        scope.launch {
                                            AdminApiHelper.requestJson(app, "POST", "/api/sources/netease/account", JSONObject().put("cookie", cookie))
                                                .onSuccess { acc ->
                                                    neteaseLinked = acc.optBoolean("linked", true)
                                                    neteaseUser = acc.optString("name").ifBlank { acc.optString("nickname") }.ifBlank { "已登录" }
                                                    neteaseCookieDraft = ""
                                                    neteaseLoginErr = null
                                                    neteaseLoginOpen = false
                                                }
                                                .onFailure { err -> neteaseLoginErr = err.message ?: "凭据校验失败" }
                                        }
                                    }
                                }
                                if (!neteaseLoginErr.isNullOrBlank()) {
                                    Text(neteaseLoginErr.orEmpty(), color = palette.bad, fontSize = DesignTokens.TypeSize.micro)
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                                        .background(palette.elevated.copy(alpha = 0.65f))
                                        .padding(DesignTokens.Layout.gutterDp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                        Text(
                                            text = if (serverConfig.isSandboxMode) "连接服务器后将在此获取网易云扫码登录" else neteaseQrState.ifBlank { "用网易云音乐 App 扫一扫" },
                                            color = palette.ink2,
                                            fontSize = DesignTokens.TypeSize.caption,
                                        )
                                        if (neteaseQrUrl.isNotBlank()) {
                                            SubActionPill("复制扫码登录链接") {
                                                clipboard.setText(AnnotatedString(neteaseQrUrl))
                                                neteaseQrState = "已复制登录链接，可直接发送并在网易云中打开确认"
                                            }
                                        }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                SubActionPill(if (neteasePasteMode) "改用扫码" else "扫码登不上？粘贴凭据") {
                                    neteasePasteMode = !neteasePasteMode
                                }
                                SubActionPill("关闭") { neteaseLoginOpen = false }
                            }
                        }
                    }
                }
                SettingThinDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("在线音质", color = palette.ink, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
                        Text(
                            text = "${if (onlineQuality == "high") "要最高" else "省流量"}。和本机播放器、音箱的音质放在一起，在“音质”里改",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.micro,
                        )
                    }
                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                    SubActionPill("去改") { openCard("quality") }
                }
                SettingThinDivider()
                SubToggleRow(
                    title = "补全封面和歌词",
                    subtitle = if (fillMetaOn) "到开着的平台上找同一首的封面和歌词，曲库都有封面了" else "关着：缺的封面显示占位图",
                    checked = fillMetaOn,
                    onCheckedChange = { on ->
                        fillMetaOn = on
                        if (AdminApiHelper.isLive(app)) {
                            scope.launch { AdminApiHelper.requestJson(app, "PUT", "/api/library/fill", JSONObject().put("on", on)) }
                        }
                    },
                )
                SettingThinDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("听过的歌留一份", color = palette.ink, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
                        Text(
                            text = if (cacheSongsOn) "已存 $cachedSongsCount 首，$cachedSongsMb MB" else "关着：每次都从线上取",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.micro,
                        )
                    }
                    Spacer(Modifier.width(DesignTokens.Layout.sheetHandleHeightDp))
                    SubActionPill("去看看") { openCard("storage") }
                    Spacer(Modifier.width(DesignTokens.Layout.sheetHandleHeightDp))
                    TfSwitch(
                        checked = cacheSongsOn,
                        onCheckedChange = { on ->
                            cacheSongsOn = on
                            pushCacheSetting(on = on)
                        },
                    )
                }
            }
        }

        // Subsonic 服务器（Servers.tsx:142-246）
        item {
            val enabledSubCount = subsonicServers.count { it.enabled }
            SettingAccordionCard(
                title = "Subsonic 服务器",
                says = if (subsonicServers.isNotEmpty()) "算作在线音源一起问，排在所有平台前面" else "Gonic、Airsonic 这类服务器上的歌，不当曲库也能搜、能点、能放",
                icon = {
                    Image(
                        painter = painterResource(id = R.drawable.srv_subsonic),
                        contentDescription = "Subsonic",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(DesignTokens.Layout.nowBarCoverSizeDp)
                            .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp)),
                    )
                },
                light = if (subsonicServers.isEmpty()) SettingLight.Off else if (enabledSubCount > 0) SettingLight.Ok else SettingLight.Off,
                stateLabel = if (subsonicServers.isEmpty()) null else if (enabledSubCount > 0) "$enabledSubCount 台在用" else "都关着",
                expanded = isExpanded("servers"),
                onToggle = { toggleCard("servers") },
            ) {
                if (subsonicServers.isEmpty() && !showAddSubsonic) {
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        listOf(
                            "Navidrome" to R.drawable.srv_navidrome,
                            "Gonic" to R.drawable.srv_gonic,
                            "Airsonic" to R.drawable.srv_airsonic,
                            "Funkwhale" to R.drawable.srv_funkwhale,
                            "LMS" to null,
                            "及其他 Subsonic 服务器" to R.drawable.srv_subsonic,
                        ).forEach { (srvLabel, srvIcon) ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                    .background(palette.elevated.copy(alpha = 0.55f))
                                    .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.sheetHandleHeightDp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                            ) {
                                if (srvIcon != null) {
                                    Image(
                                        painter = painterResource(id = srvIcon),
                                        contentDescription = srvLabel,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .size(DesignTokens.Layout.gutterDp)
                                            .clip(RoundedCornerShape(DesignTokens.Layout.dockCapsulePaddingDp)),
                                    )
                                }
                                Text(srvLabel, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                            }
                        }
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                    SettingBulletPoint("不进曲库，点歌时现搜", "曲库里没有的歌，和在线音源一起问，排在各平台前面")
                    SettingBulletPoint("能放原文件", "浏览器和放得了无损的音箱拿原文件，其余由服务器转成 MP3")
                    SettingBulletPoint("填地址和账号就行", "先连上试一遍，能搜到歌才加进来")
                    Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                    Text(
                        text = "Navidrome、Jellyfin、Emby 想整个当曲库用，到上面的“曲库”里连。",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                    SubActionPill("添加服务器", accent = true, modifier = Modifier.fillMaxWidth()) { showAddSubsonic = true }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp)) {
                        subsonicServers.forEachIndexed { idx, srv ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(palette.elevated.copy(alpha = 0.48f))
                                    .padding(DesignTokens.Layout.dockBottomMarginDp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    SourceBadgeIcon(
                                        source = "subsonic-${srv.id}",
                                        brand = srv.type.ifBlank { "subsonic" },
                                        size = DesignTokens.Layout.controlSecondaryIconDp,
                                    )
                                    Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(srv.name, color = palette.inkBright, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Text("${srv.url} · ${srv.user}", color = palette.ink3, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    TfSwitch(
                                        checked = srv.enabled,
                                        onCheckedChange = { on ->
                                            subsonicServers[idx] = srv.copy(enabled = on)
                                            val srcKey = "subsonic-${srv.id}"
                                            val oIdx = onlineSources.indexOfFirst { it.key == srcKey }
                                            if (oIdx >= 0) onlineSources[oIdx] = onlineSources[oIdx].copy(enabled = on)
                                            if (AdminApiHelper.isLive(app)) {
                                                scope.launch {
                                                    AdminApiHelper.requestJson(app, "PATCH", "/api/sources/$srcKey", JSONObject().put("enabled", on))
                                                        .onSuccess { res ->
                                                            SourceCatalog.learnFromSourcesJson(res.optJSONArray("sources"), whole = true)
                                                            SourceCatalog.notifySourcesChanged(srcKey, on)
                                                        }
                                                        .onFailure {
                                                            subsonicServers[idx] = srv
                                                            if (oIdx >= 0) onlineSources[oIdx] = onlineSources[oIdx].copy(enabled = srv.enabled)
                                                        }
                                                }
                                            } else {
                                                SourceCatalog.notifySourcesChanged(srcKey, on)
                                            }
                                        },
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                SubToggleRow(
                                    title = "听过的存到本机",
                                    subtitle = if (srv.keep) "音箱放过约 20 秒整首存下" else "不存，每次都从服务器取",
                                    checked = srv.keep,
                                    onCheckedChange = { on ->
                                        subsonicServers[idx] = srv.copy(keep = on)
                                        if (AdminApiHelper.isLive(app)) {
                                            scope.launch {
                                                AdminApiHelper.requestJson(app, "PUT", "/api/sources/subsonic/${srv.id}/keep", JSONObject().put("keep", on))
                                            }
                                        }
                                    },
                                )
                                if (srv.keep) {
                                    SettingSegmentedRow(
                                        title = "存成",
                                        subtitle = "原文件更占地方；存不了的改存 MP3",
                                        options = listOf("原文件", "MP3"),
                                        selected = if (srv.keepMp3) "MP3" else "原文件",
                                        onSelect = { sel ->
                                            val mp3 = sel == "MP3"
                                            subsonicServers[idx] = srv.copy(keepMp3 = mp3)
                                            if (AdminApiHelper.isLive(app)) {
                                                scope.launch {
                                                    AdminApiHelper.requestJson(app, "PUT", "/api/sources/subsonic/${srv.id}/keep", JSONObject().put("mp3", mp3))
                                                }
                                            }
                                        },
                                    )
                                }
                                SettingSegmentedRow(
                                    title = "投屏",
                                    subtitle = "投到电视和投放设备时用原文件还是 MP3",
                                    options = listOf("原文件", "MP3"),
                                    selected = if (srv.castMp3) "MP3" else "原文件",
                                    onSelect = { sel ->
                                        val mp3 = sel == "MP3"
                                        subsonicServers[idx] = srv.copy(castMp3 = mp3)
                                        if (AdminApiHelper.isLive(app)) {
                                            scope.launch {
                                                AdminApiHelper.requestJson(app, "PUT", "/api/sources/subsonic/${srv.id}/keep", JSONObject().put("cast_mp3", mp3))
                                            }
                                        }
                                    },
                                )
                                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                SubActionPill("移除") { subDroppingId = if (subDroppingId == srv.id) null else srv.id }
                                if (subDroppingId == srv.id) {
                                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                    SettingConfirmBox(
                                        text = "移除后不再问「${srv.name}」，保存的令牌或密码一并删掉。服务器上的歌不受影响；收藏和歌单里它的歌会显示为暂时放不了。",
                                        confirmLabel = "移除",
                                        onConfirm = {
                                            val targetId = srv.id
                                            if (!AdminApiHelper.isLive(app)) {
                                                subsonicServers.removeAll { it.id == targetId }
                                                subDroppingId = null
                                            } else {
                                                scope.launch {
                                                    AdminApiHelper.requestJson(app, "DELETE", "/api/sources/subsonic/$targetId")
                                                        .onSuccess {
                                                            subsonicServers.removeAll { it.id == targetId }
                                                            subDroppingId = null
                                                        }
                                                        .onFailure { err ->
                                                            subProbeNote = false to (err.message ?: "移除失败，请稍后重试")
                                                            subDroppingId = null
                                                        }
                                                }
                                            }
                                        },
                                        onCancel = { subDroppingId = null },
                                    )
                                }
                            }
                        }
                        if (!showAddSubsonic && subsonicServers.size < subsonicMax) {
                            SubActionPill("+ 再加一台服务器") {
                                showAddSubsonic = true
                                subProbePassed = false
                                subProbeNote = null
                            }
                        }
                    }
                }

                if (showAddSubsonic) {
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    SubAddressField(label = "地址", value = subDraftUrl, onValueChange = { subDraftUrl = it; subProbePassed = false; subProbeNote = null })
                    Text("服务器网页的地址，带端口；反向代理有子路径的，子路径也写上", color = palette.ink3, fontSize = 11.5.sp)
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    SubAddressField(label = "用户名", value = subDraftUser, onValueChange = { subDraftUser = it; subProbePassed = false; subProbeNote = null })
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    SubPasswordField(label = "密码（必填）", value = subDraftPw, onValueChange = { subDraftPw = it; subProbePassed = false; subProbeNote = null })
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    SubAddressField(label = "名字（可不填）", value = subDraftName, onValueChange = { subDraftName = it })
                    subProbeNote?.let { (ok, msg) ->
                        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                        Text(msg, color = if (ok) palette.ok else palette.bad, fontSize = DesignTokens.TypeSize.micro)
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                        SubActionPill("先探测") {
                            if (subDraftUrl.isBlank() || subDraftUser.isBlank() || subDraftPw.isBlank()) {
                                subProbeNote = false to "请填完整地址、用户名和密码"
                                return@SubActionPill
                            }
                            if (!AdminApiHelper.isLive(app)) {
                                subProbePassed = true
                                subProbeNote = true to "探测通过（演示），可加入音源"
                            } else {
                                subProbeNote = true to "正在探测服务器…"
                                scope.launch {
                                    val body = JSONObject()
                                        .put("url", subDraftUrl.trim())
                                        .put("user", subDraftUser.trim())
                                        .put("password", subDraftPw)
                                    AdminApiHelper.requestJson(app, "POST", "/api/sources/subsonic/try", body)
                                        .onSuccess { obj ->
                                            val ok = obj.optBoolean("ok", false)
                                            subProbePassed = ok
                                            val sampleCount = obj.optJSONArray("samples")?.length() ?: 0
                                            val errText = obj.optString("error")
                                            val stepsArr = obj.optJSONArray("steps")
                                            val lastDetail = if (stepsArr != null && stepsArr.length() > 0) {
                                                stepsArr.optJSONObject(stepsArr.length() - 1)?.optString("detail").orEmpty()
                                            } else ""
                                            val msg = when {
                                                ok && sampleCount > 0 -> "探测通过（试搜到 $sampleCount 首可播曲目），可以加入"
                                                ok -> "探测通过，可以保存"
                                                errText.isNotBlank() -> errText
                                                lastDetail.isNotBlank() -> lastDetail
                                                else -> "探测未通过"
                                            }
                                            subProbeNote = ok to msg
                                        }
                                        .onFailure { err ->
                                            subProbePassed = false
                                            subProbeNote = false to (err.message ?: "探测失败")
                                        }
                                }
                            }
                        }
                        SubActionPill("加入音源", accent = true) {
                            if (subDraftUrl.isBlank() || subDraftUser.isBlank() || subDraftPw.isBlank()) {
                                subProbeNote = false to "请填完整地址、用户名和密码"
                                return@SubActionPill
                            }
                            if (!subProbePassed) {
                                subProbeNote = false to "请先点「先探测」确认连接通过后再加入"
                                return@SubActionPill
                            }
                            if (!AdminApiHelper.isLive(app)) {
                                subsonicServers.add(
                                    SubsonicServerItem(
                                        id = "sub_${System.currentTimeMillis()}",
                                        name = subDraftName.trim().ifBlank { "Subsonic 服务器" },
                                        type = "subsonic",
                                        url = subDraftUrl.trim(),
                                        user = subDraftUser.trim(),
                                        enabled = true,
                                    ),
                                )
                                subDraftUrl = ""; subDraftUser = ""; subDraftPw = ""; subDraftName = ""
                                subProbePassed = false; subProbeNote = null; showAddSubsonic = false
                            } else {
                                scope.launch {
                                    val body = JSONObject()
                                        .put("url", subDraftUrl.trim())
                                        .put("user", subDraftUser.trim())
                                        .put("password", subDraftPw)
                                        .put("name", subDraftName.trim())
                                    AdminApiHelper.requestJson(app, "POST", "/api/sources/subsonic", body)
                                        .onSuccess { res ->
                                            val srv = res.optJSONObject("server") ?: res
                                            subsonicServers.add(
                                                SubsonicServerItem(
                                                    id = srv.optString("id").ifBlank { "sub_${System.currentTimeMillis()}" },
                                                    name = srv.optString("name").ifBlank { subDraftName.trim().ifBlank { "Subsonic 服务器" } },
                                                    type = srv.optString("type", "subsonic"),
                                                    url = srv.optString("url").ifBlank { subDraftUrl.trim() },
                                                    user = srv.optString("user").ifBlank { subDraftUser.trim() },
                                                    enabled = true,
                                                    keep = srv.optBoolean("keep", false),
                                                    keepMp3 = srv.optBoolean("keep_mp3", false),
                                                    castMp3 = srv.optBoolean("cast_mp3", false),
                                                ),
                                            )
                                            subDraftUrl = ""; subDraftUser = ""; subDraftPw = ""; subDraftName = ""
                                            subProbePassed = false; subProbeNote = null; showAddSubsonic = false
                                        }
                                        .onFailure { err -> subProbeNote = false to (err.message ?: "保存服务器失败") }
                                }
                            }
                        }
                        SubActionPill("取消") { showAddSubsonic = false }
                    }
                }

                SettingThinDivider()
                Text(
                    text = if (subNoteExpanded) "▾ 账号和密码怎么存" else "▸ 账号和密码怎么存",
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.micro,
                    modifier = Modifier.clickable { subNoteExpanded = !subNoteExpanded },
                )
                if (subNoteExpanded) {
                    Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                    Text(
                        text = "能用令牌的只存令牌；标着“存了密码”的只能存密码。都放在 NAS 的私有目录里，页面上不显示。\n搜歌只发歌名和歌手。歌经 TrackFerry 中转给音箱和浏览器，服务器地址和账号不会交给它们。",
                        color = palette.ink3,
                        fontSize = 11.5.sp,
                        lineHeight = DesignTokens.TypeSize.bodyLarge,
                    )
                }
            }
        }

        // 转存（AcquireCard.tsx:121-224）
        item {
            val activeLayout = acquireLayouts.firstOrNull { it.id == acquireLayoutId } ?: acquireLayouts[3]
            val samplePath = listOf(
                acquireSubdir.trim(),
                activeLayout.sample.replace(".flac", if (acquireQuality == "high") ".mp3" else ".flac"),
            ).filter { it.isNotBlank() }.joinToString("/")
            val acquireReady = acquireStatusReady ?: subsonicServers.any { it.enabled }
            val effectiveDir = acquireEffectiveDir.ifBlank {
                when (acquirePlace) {
                    "music" -> "/music"
                    "cache" -> "/cache/downloads"
                    else -> "/data/downloads"
                }
            }
            val acquireStateLabel = when {
                acquireReady && acquireActiveCount > 0 -> "$acquireActiveCount 首处理中"
                acquireReady -> "可用"
                else -> "没有可用服务器"
            }

            SettingAccordionCard(
                title = "转存",
                says = if (acquireReady) "存到 $effectiveDir" else "把音乐服务器上的歌存进自己的曲库",
                icon = { TfVectorIcon(icon = TfIcon.Download, tint = palette.ink2, size = DesignTokens.Layout.chipRadiusDp) },
                light = if (acquireReady) SettingLight.Ok else SettingLight.Off,
                stateLabel = acquireStateLabel,
                expanded = isExpanded("acquire"),
                onToggle = { toggleCard("acquire") },
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    if (acquireReady) {
                        SubActionPill("扫描曲库") {
                            if (!AdminApiHelper.isLive(app)) {
                                acquireScanNote = "已通知曲库服务器扫描，新歌一般几十秒内出现在曲库里"
                            } else {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "POST", "/api/acquire/scan")
                                        .onSuccess { res ->
                                            res.optJSONObject("overview")?.let(::applyAcquireOverview)
                                            acquireScanNote = "已通知曲库服务器扫描，新歌一般几十秒内出现在曲库里"
                                        }
                                        .onFailure { err -> acquireScanNote = err.message ?: "触发扫描失败" }
                                }
                            }
                        }
                    }
                    SubActionPill("转存队列（${acquireTasks.size}）") {
                        selectedAcquireTaskId = null
                        acquireQueueMsg = null
                        showAcquireQueueDialog = true
                        refreshAcquireOverview()
                    }
                }
                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                Text("存到哪里", color = palette.inkBright, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                if (acquirePlaces.isNotEmpty()) {
                    acquirePlaces.forEachIndexed { pIdx, p ->
                        if (pIdx > 0) Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                        SettingRadioCardOption(
                            title = if (p.root.isNotBlank()) "${p.label} · ${p.root}" else p.label,
                            subtitle = p.says.ifBlank { if (p.writable) "目录可用" else "当前不可写" },
                            selected = acquirePlace == p.id,
                            enabled = p.writable,
                            onClick = { acquirePlace = p.id; pushAcquireSettings() },
                        )
                    }
                } else {
                    SettingRadioCardOption(
                        title = "音乐文件夹 · /music",
                        subtitle = "曲库直接扫描，存进去就能放",
                        selected = acquirePlace == "music",
                        enabled = true,
                        onClick = { acquirePlace = "music"; pushAcquireSettings() },
                    )
                    Spacer(Modifier.height(6.dp))
                    SettingRadioCardOption(
                        title = "数据目录 · /data/downloads",
                        subtitle = "和数据库放在同一块盘",
                        selected = acquirePlace == "data",
                        enabled = true,
                        onClick = { acquirePlace = "data"; pushAcquireSettings() },
                    )
                    Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                    SettingRadioCardOption(
                        title = "缓存目录 · /cache/downloads",
                        subtitle = "放在单独挂载的缓存盘，不占数据盘空间",
                        selected = acquirePlace == "cache",
                        enabled = true,
                        onClick = { acquirePlace = "cache"; pushAcquireSettings() },
                    )
                }
                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                Text("只列出已经有的目录。换位置后，之前转存的歌留在原处，曲库照样认得。", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)

                Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                // 3 栏状态概览（1:1 对齐 AcquireCard.tsx .acq-status）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                        .background(palette.elevated.copy(alpha = 0.5f))
                        .padding(DesignTokens.Layout.dockBottomMarginDp),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp)) {
                        Text("从这里转存", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                        Text(
                            text = acquireFromNames.joinToString("、")
                                .ifBlank { subsonicServers.filter { it.enabled }.joinToString("、") { it.name } }
                                .ifBlank { "还没有打开的音乐服务器" },
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                        )
                    }
                    Column(modifier = Modifier.weight(0.8f), verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp)) {
                        Text("已存入", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                        Text("$acquireSavedCount 首", color = palette.inkBright, fontSize = DesignTokens.TypeSize.bodyLarge, fontWeight = FontWeight.Medium)
                        Text("$acquireSavedMb MB", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp)) {
                        Text("入库后扫描", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                        Text(
                            text = acquireTargetNames.joinToString("、")
                                .ifBlank { if (feiniuServing) "飞牛音乐" else "音乐文件夹" },
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                        )
                    }
                }

                SettingThinDivider()
                Text("什么时候转存", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                SubToggleRow(
                    title = "收藏在线歌时转存",
                    subtitle = "点红心或对音箱说“收藏这首歌”时一并转存，扫描完点亮曲库服务器上的红心",
                    checked = acquireAutoFav,
                    onCheckedChange = { acquireAutoFav = it; pushAcquireSettings() },
                )
                SubToggleRow(
                    title = "加入曲库歌单时转存",
                    subtitle = "在线歌加进曲库服务器的歌单时，先转存再写进去",
                    checked = acquireAutoPlaylist,
                    onCheckedChange = { acquireAutoPlaylist = it; pushAcquireSettings() },
                )
                SubToggleRow(
                    title = "存好后通知曲库扫描",
                    subtitle = "关掉后要等曲库服务器自己定时扫描，或在这里手动点“扫描曲库”",
                    checked = acquireAutoScan,
                    onCheckedChange = { acquireAutoScan = it; pushAcquireSettings() },
                )

                SettingThinDivider()
                Text("存成什么样", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                SettingSegmentedRow(
                    title = "音质",
                    subtitle = if (acquireQuality == "lossless") "服务器有 FLAC 等无损文件时存无损，没有再存 MP3" else "统一存 320k MP3，省空间",
                    options = listOf("无损优先", "320k MP3"),
                    selected = if (acquireQuality == "lossless") "无损优先" else "320k MP3",
                    onSelect = { acquireQuality = if (it == "无损优先") "lossless" else "high"; pushAcquireSettings() },
                )
                Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                SettingSegmentedRow(
                    title = "曲库里已经有",
                    subtitle = if (acquireDupPolicy == "skip") "同名同歌手的歌已在曲库里就不再转存" else "曲库里只有 MP3 时，再转存一份无损的换上",
                    options = listOf("跳过", "升级无损"),
                    selected = if (acquireDupPolicy == "skip") "跳过" else "升级无损",
                    onSelect = { acquireDupPolicy = if (it == "跳过") "skip" else "upgrade"; pushAcquireSettings() },
                )
                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                SettingChoiceRow(
                    title = "文件名和文件夹",
                    subtitle = samplePath,
                    options = acquireLayouts.map { it.label },
                    selected = activeLayout.label,
                    onSelect = { sel ->
                        acquireLayoutId = acquireLayouts.firstOrNull { it.label == sel }?.id ?: "flat"
                        pushAcquireSettings()
                    },
                )
                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                SubAddressField(
                    label = "放进子文件夹（留空直接放在上面选的位置；最多三层，例如“TrackFerry/新歌”）",
                    value = acquireSubdir,
                    onValueChange = {
                        acquireSubdir = it.take(120)
                        acquireSubdirDirty = acquireSubdir.trim() != acquireSubdirSaved
                    },
                )
                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                SubActionPill("保存子文件夹") {
                    pushAcquireSettings(includeSubdir = true, onSuccessNote = "已保存子文件夹设置")
                }

                SettingThinDivider()
                Text("一起写进去", color = palette.inkBright, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                SubToggleRow("歌名、歌手、专辑", "写进音频文件的标签，曲库服务器按它归类", acquireEmbedTags) { acquireEmbedTags = it; pushAcquireSettings() }
                SubToggleRow("封面", "把服务器返回的封面大图嵌进文件里", acquireEmbedCover) { acquireEmbedCover = it; pushAcquireSettings() }
                SubToggleRow("专辑文件夹放 cover.jpg", "只在按专辑分文件夹时生效，方便别的播放器认封面", acquireAlbumCover) { acquireAlbumCover = it; pushAcquireSettings() }
                SubToggleRow("歌词", "带时间轴的歌词嵌进文件，播放器里能跟着滚动", acquireEmbedLyrics) { acquireEmbedLyrics = it; pushAcquireSettings() }
                SubToggleRow("同名 .lrc 文件", "在歌旁边再放一份歌词文件，给不读内嵌歌词的播放器用", acquireLrc) { acquireLrc = it; pushAcquireSettings() }

                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                Text(
                    text = "只从你自己接入的标准 Subsonic 服务器同步文件到本机曲库（比如把另一处住处 NAS 里的自建曲库存回这台机器）。存入的音频仅限个人与家庭自用，请勿传播；版权归词曲作者、唱片公司与原平台所有，请支持正版。",
                    color = palette.ink3,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                )
                if (!acquireReady && acquireStatusError.isNotBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.spaceSmDp))
                    Text(acquireStatusError, color = palette.bad, fontSize = DesignTokens.TypeSize.caption)
                }
                if (!acquireScanNote.isNullOrBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.spaceSmDp))
                    Text(acquireScanNote.orEmpty(), color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                }
                if (acquireTasks.isNotEmpty()) {
                    SettingThinDivider()
                    AcquireQueueSummarySection(
                        tasks = acquireTasks.toList(),
                        busy = acquireQueueBusy,
                        showFailedBanner = true,
                        onRetryAllFailed = { retryAcquireTasks() },
                        onOpenAll = {
                            selectedAcquireTaskId = null
                            acquireQueueMsg = null
                            showAcquireQueueDialog = true
                            refreshAcquireOverview()
                        },
                        onOpenTask = { taskId ->
                            selectedAcquireTaskId = taskId
                            acquireQueueMsg = null
                            showAcquireQueueDialog = true
                            refreshAcquireOverview()
                        },
                    )
                }
            }
        }

        // 歌曲热评（Comments.tsx:264-273 —— 开关卡片）
        item {
            SettingSwitchedCard(
                title = "歌曲热评",
                says = "播放页在歌词旁边轮播网易云的热评",
                icon = { TfVectorIcon(icon = TfIcon.Comment, tint = palette.ink2, size = DesignTokens.Layout.chipRadiusDp) },
                light = if (commentsOn) SettingLight.Ok else SettingLight.Off,
                stateLabel = if (commentsOn) (if (commentsCovers) "开 · 含翻唱" else "开 · 仅原版") else "关",
                checked = commentsOn,
                onCheckedChange = { on ->
                    commentsOn = on
                    if (!on) expandedMap["comments"] = false
                    if (AdminApiHelper.isLive(app)) {
                        scope.launch {
                            AdminApiHelper.requestJson(
                                app,
                                "PUT",
                                "/api/comments/settings",
                                JSONObject().put("on", on).put("covers", commentsCovers),
                            )
                        }
                    }
                },
                expanded = commentsOn && isExpanded("comments"),
                onToggleExpand = { if (commentsOn) toggleCard("comments") },
            ) {
                SubToggleRow(
                    title = "原版找不到时，用翻唱版的热评",
                    subtitle = "原版没版权时，找同名、评论最多的翻唱版，并注明是谁唱的",
                    checked = commentsCovers,
                    onCheckedChange = {
                        commentsCovers = it
                        if (AdminApiHelper.isLive(app)) {
                            scope.launch {
                                AdminApiHelper.requestJson(
                                    app,
                                    "PUT",
                                    "/api/comments/settings",
                                    JSONObject().put("on", commentsOn).put("covers", it),
                                )
                            }
                        }
                    },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "热评只读不写、不需要登录；按歌名和歌手匹配，结果在 NAS 上存 7 天。网易云限流时会自动停 5 分钟再试，不影响播放。",
                    color = palette.ink3,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                )
            }
        }
        } // end if (canSettings) 小爱音箱 + 找歌

        // ═════════════════════════════════════════════════════════════════════
        // 分组 5：设备与安全（100% 照 Storage.tsx + ThisDevice.tsx + HomeAssistant.tsx + Hooks.tsx + OpsCards.tsx + PasswordCard）
        // ═════════════════════════════════════════════════════════════════════
        item { SettingGroupHeader("设备与安全") }

        // 缓存与空间（1:1 对齐 Storage.tsx:113-228：正式模式展示服务端共享缓存上限与占用，沙盒模式展示本机演示）
        if (canSettings) {
        item {
            val liveStorage = AdminApiHelper.rememberIsLive(app)
            val localUsedMb = cacheStats?.usedMb ?: cacheUsedMb
            val limitMb = if (liveStorage) serverCacheLimitMb else (cacheStats?.limitMb ?: serverConfig.cacheLimitMb)
            val songsUsedMb = if (cacheSongsOn) cachedSongsMb else 0
            val totalUsedMb = if (liveStorage) {
                songsUsedMb + transcodeMb + coversMb + thumbsMb
            } else {
                localUsedMb + songsUsedMb + transcodeMb + coversMb + thumbsMb
            }
            val pct = if (limitMb > 0) ((totalUsedMb * 100f) / limitMb.coerceAtLeast(1)).roundToInt().coerceIn(0, 100) else 0
            val limitChoices = listOf(
                512 to "上限 512 MB",
                1024 to "上限 1 GB",
                2048 to "上限 2 GB",
                4096 to "上限 4 GB",
                5120 to "上限 5 GB",
                10240 to "上限 10 GB",
                20480 to "上限 20 GB",
                51200 to "上限 50 GB",
                -1 to "不限",
            )
            val currentLimitLabel = limitChoices.firstOrNull { it.first == limitMb }?.second
                ?: if (limitMb <= 0) "不限" else "上限 ${if (limitMb >= 1024) "${limitMb / 1024} GB" else "$limitMb MB"}"
            val limitSummary = if (limitMb <= 0) "不限大小" else currentLimitLabel
            val scaleMb = maxOf(limitMb.coerceAtLeast(0), totalUsedMb, 1).toFloat()

            SettingAccordionCard(
                title = "缓存与空间",
                says = "缓存用了 $totalUsedMb MB，$limitSummary",
                icon = {
                    SvgPathIcon(
                        pathData = "M4.5 6.5c0 1.5 3.4 2.8 7.5 2.8s7.5-1.3 7.5-2.8-3.4-2.8-7.5-2.8-7.5 1.3-7.5 2.8zm0 0v11c0 1.5 3.4 2.8 7.5 2.8s7.5-1.3 7.5-2.8v-11M4.5 12c0 1.5 3.4 2.8 7.5 2.8s7.5-1.3 7.5-2.8",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                light = SettingLight.Ok,
                stateLabel = if (limitMb > 0) "$pct%" else "$totalUsedMb MB",
                expanded = isExpanded("storage"),
                onToggle = { toggleCard("storage") },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "$totalUsedMb MB",
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.lyricActive,
                            fontWeight = FontWeight(560),
                        )
                        Text(
                            text = if (limitMb > 0) "共 ${currentLimitLabel.removePrefix("上限 ")} 上限 · 已用 $pct%" else "不限大小，磁盘只剩 1 GB 时不再存新的",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.caption,
                        )
                    }
                    SettingPickButton(
                        options = limitChoices.map { it.second },
                        selected = currentLimitLabel,
                        onSelect = { label ->
                            val picked = limitChoices.firstOrNull { it.second == label }?.first ?: 4096
                            serverCacheLimitMb = picked
                            pushCacheSetting(limitMb = picked)
                            if (picked > 0) {
                                onUpdateServerConfig(serverConfig.copy(cacheLimitMb = picked))
                            }
                        },
                        modifier = Modifier.width(DesignTokens.Layout.controlMainIconDp * 3 + DesignTokens.Layout.gutterDp),
                    )
                }
                Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Layout.playerCoverRadiusDp)
                        .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp))
                        .background(palette.lineSoft),
                ) {
                    val segs = listOf(
                        songsUsedMb to palette.stone,
                        transcodeMb to palette.ok,
                        coversMb to palette.teal,
                        thumbsMb to palette.peach,
                    )
                    segs.forEach { (mb, col) ->
                        val frac = (mb / scaleMb).coerceIn(0f, 1f)
                        if (frac > 0.005f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .weight(frac)
                                    .background(col),
                            )
                        }
                    }
                    val rest = (1f - (totalUsedMb / scaleMb).coerceIn(0f, 1f)).coerceAtLeast(0f)
                    if (rest > 0.005f) {
                        Spacer(Modifier.weight(rest))
                    }
                }
                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                ) {
                    listOf(
                        Triple("线上听过的歌", "$songsUsedMb MB", palette.stone),
                        Triple("转码的文件", "$transcodeMb MB", palette.ok),
                        Triple("线上封面", "$coversMb MB", palette.teal),
                        Triple("曲库小封面", "$thumbsMb MB", palette.peach),
                    ).forEach { (name, sz, col) ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                            Box(modifier = Modifier.size(DesignTokens.Layout.trackCoverRadiusDp).clip(RoundedCornerShape(DesignTokens.Layout.dockCapsulePaddingDp / 2)).background(col))
                            Text(name, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                            Text(sz, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                        }
                    }
                }
                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                Text(
                    text = "这几样共用一个上限，超了先删最久没用的，不分是哪一种；十分钟内刚用过的不删。数据库不算在内。",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.micro,
                    lineHeight = DesignTokens.TypeSize.captionLineHeight,
                )
                SettingThinDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                        .background(palette.elevated.copy(alpha = 0.55f))
                        .border(DesignTokens.Glass.borderWidth, palette.line, RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                        .padding(DesignTokens.Layout.dockBottomMarginDp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("数据目录", color = palette.inkBright, fontSize = DesignTokens.TypeSize.dockLabelLineHeight, fontWeight = FontWeight(520))
                        Text(
                            text = "在用",
                            color = palette.ok,
                            fontSize = DesignTokens.TypeSize.dockLabel,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                .background(palette.ok.copy(alpha = 0.14f))
                                .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp / 2),
                        )
                    }
                    Text(storageDataDir, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro, fontFamily = FontFamily.Monospace)
                    val diskUsedFrac = if (storageTotalBytes > 0L) {
                        ((storageTotalBytes - storageFreeBytes).coerceAtLeast(0L).toFloat() / storageTotalBytes.toFloat()).coerceIn(0.02f, 1f)
                    } else 0.32f
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(DesignTokens.Layout.dockCapsulePaddingDp)
                            .clip(CircleShape)
                            .background(palette.lineSoft),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(diskUsedFrac)
                                .clip(CircleShape)
                                .background(palette.ink2),
                        )
                    }
                    Text(
                        text = if (storageTotalBytes > 0L) {
                            "剩 ${formatDiskSize(storageFreeBytes)}，共 ${formatDiskSize(storageTotalBytes)}"
                        } else {
                            "演示环境（连接服务器后显示真实磁盘余量）"
                        },
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.micro,
                    )
                    Text("数据库和设置、线上听过的歌、转码的文件、线上封面、曲库小封面", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro, lineHeight = DesignTokens.TypeSize.captionLineHeight)
                }
                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                        .background(palette.elevated.copy(alpha = 0.45f))
                        .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                ) {
                    Text(
                        text = if (storageCacheDir.isNotBlank()) {
                            "已挂载独立缓存目录（$storageCacheDir），下方可按项选择存放在数据目录或缓存目录。"
                        } else {
                            "缓存现在和数据库放在一起。想放到别的盘：给容器挂一个目录到 /cache，重启后听过的歌、转码的文件就能选放哪。"
                        },
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                    )
                }
                if (storageSongsCanCache || storageTranscodeCanCache) {
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    if (storageSongsCanCache) {
                        SettingSegmentedRow(
                            title = "听过的歌放哪",
                            subtitle = "切换后后台自动迁移已有缓存",
                            options = listOf("数据目录", "缓存目录"),
                            selected = if (storageSongsPlace == "cache") "缓存目录" else "数据目录",
                            onSelect = { sel ->
                                val next = if (sel == "缓存目录") "cache" else "data"
                                storageSongsPlace = next
                                if (AdminApiHelper.isLive(app)) {
                                    scope.launch {
                                        AdminApiHelper.requestJson(app, "PUT", "/api/storage/songs", JSONObject().put("place", next))
                                            .onSuccess { cacheNotice = "听过的歌已切换至$sel" }
                                            .onFailure { err -> cacheNotice = err.message ?: "切换存放目录失败" }
                                    }
                                }
                            },
                        )
                    }
                    if (storageTranscodeCanCache) {
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        SettingSegmentedRow(
                            title = "转码的文件放哪",
                            subtitle = "切换后转码产物写入对应磁盘",
                            options = listOf("数据目录", "缓存目录"),
                            selected = if (storageTranscodePlace == "cache") "缓存目录" else "数据目录",
                            onSelect = { sel ->
                                val next = if (sel == "缓存目录") "cache" else "data"
                                storageTranscodePlace = next
                                if (AdminApiHelper.isLive(app)) {
                                    scope.launch {
                                        AdminApiHelper.requestJson(app, "PUT", "/api/storage/transcode", JSONObject().put("place", next))
                                            .onSuccess { cacheNotice = "转码文件已切换至$sel" }
                                            .onFailure { err -> cacheNotice = err.message ?: "切换存放目录失败" }
                                    }
                                }
                            },
                        )
                    }
                }
                SettingThinDivider()
                SettingStoragePartRow(
                    dotColor = palette.stone,
                    title = "线上听过的歌",
                    placeTag = if (storageSongsPlace == "cache") "缓存目录" else "数据目录",
                    path = if (storageSongsPlace == "cache" && storageCacheDir.isNotBlank()) "$storageCacheDir/songs" else "$storageDataDir/cache/songs",
                    summary = if (cacheSongsOn) "$cachedSongsCount 首 · $cachedSongsMb MB" else "不存",
                    description = "音箱放满 20 秒的线上歌整首存一份，下次直接从这里放。关掉会清掉已存的。",
                    trailingSwitch = cacheSongsOn to { on ->
                        cacheSongsOn = on
                        pushCacheSetting(on = on)
                    },
                    canClear = cacheSongsOn && cachedSongsCount > 0,
                    confirming = cacheClearSure == "songs",
                    onAskClear = { cacheClearSure = "songs" },
                    onConfirmClear = {
                        cachedSongsCount = 0; cachedSongsMb = 0; cacheClearSure = null
                        if (AdminApiHelper.isLive(app)) {
                            scope.launch { AdminApiHelper.requestJson(app, "DELETE", "/api/cache") }
                        }
                    },
                    onCancelClear = { cacheClearSure = null },
                )
                SettingStoragePartRow(
                    dotColor = palette.teal,
                    title = "转码的文件",
                    placeTag = if (storageTranscodePlace == "cache") "缓存目录" else "数据目录",
                    path = if (storageTranscodePlace == "cache" && storageCacheDir.isNotBlank()) "$storageCacheDir/mp3" else "$storageDataDir/cache/mp3",
                    summary = "$transcodeMb MB",
                    description = "无损歌转成的 MP3 / AAC，下次直接用；清掉只是要重新转。",
                    canClear = transcodeMb > 0,
                    confirming = cacheClearSure == "mp3",
                    onAskClear = { cacheClearSure = "mp3" },
                    onConfirmClear = {
                        transcodeMb = 0; cacheClearSure = null
                        if (AdminApiHelper.isLive(app)) {
                            scope.launch { AdminApiHelper.requestJson(app, "DELETE", "/api/storage/mp3") }
                        }
                    },
                    onCancelClear = { cacheClearSure = null },
                )
                SettingStoragePartRow(
                    dotColor = palette.peach,
                    title = "线上封面",
                    placeTag = "数据目录",
                    path = "/data/cache/covers",
                    summary = "$coversMb MB",
                    description = "线上的歌、补全来的专辑封面图片，原图存一份，页面和音箱都从这里取。",
                    canClear = coversMb > 0,
                    confirming = cacheClearSure == "covers",
                    onAskClear = { cacheClearSure = "covers" },
                    onConfirmClear = {
                        coversMb = 0; cacheClearSure = null
                        if (AdminApiHelper.isLive(app)) {
                            scope.launch { AdminApiHelper.requestJson(app, "DELETE", "/api/storage/covers") }
                        }
                    },
                    onCancelClear = { cacheClearSure = null },
                )
                SettingStoragePartRow(
                    dotColor = palette.ok,
                    title = "曲库小封面",
                    placeTag = "数据目录",
                    path = "/data/cache/thumbs",
                    summary = "$thumbsMb MB",
                    description = "曲库页列表用的缩小图，从歌曲文件里的封面做出来；清掉后翻到时再做。",
                    canClear = thumbsMb > 0,
                    confirming = cacheClearSure == "thumbs",
                    onAskClear = { cacheClearSure = "thumbs" },
                    onConfirmClear = {
                        thumbsMb = 0; cacheClearSure = null
                        if (AdminApiHelper.isLive(app)) {
                            scope.launch { AdminApiHelper.requestJson(app, "DELETE", "/api/storage/thumbs") }
                        }
                    },
                    onCancelClear = { cacheClearSure = null },
                )
                SettingStoragePartRow(
                    dotColor = palette.ink3,
                    title = "数据库",
                    placeTag = "数据目录",
                    path = "/data/trackferry.db",
                    summary = "固定在数据目录",
                    description = "设置、播放记录、曲库目录、收藏和歌单都在这一个文件里。不是缓存，不算进上限，不能清。",
                    canClear = false,
                    confirming = false,
                    onAskClear = {},
                    onConfirmClear = {},
                    onCancelClear = {},
                )
                if (!cacheNotice.isNullOrBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    Text(cacheNotice.orEmpty(), color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                }
            }
        }
        } // end if (canSettings) 缓存与空间

        // 这台设备（ThisDevice.tsx:43-94）
        item {
            val activePresetLabel = when {
                themeMode == "light" || (themeMode == "system" && !palette.isDark) ->
                    if (lightPreset == "mist") "晨雾青" else "暖宣纸"
                else ->
                    if (darkPreset == "night") "夜渡深青" else "玄墨纯黑"
            }
            val modeHint = if (themeMode == "system") "当前随系统为「$activePresetLabel」" else "当前固定为「$activePresetLabel」"
            val tierLabels = listOf(PerformanceTier.High to "高", PerformanceTier.Balanced to "中", PerformanceTier.Low to "低")
            val currentTierShort = tierLabels.firstOrNull { it.first == performanceTier }?.second ?: "高"

            SettingAccordionCard(
                title = "这台设备",
                says = "每台设备各有名字与外观。往音箱送歌时会写上是哪台设备点的",
                icon = {
                    SvgPathIcon(
                        pathData = "M7 3h10a2.2 2.2 0 0 1 2.2 2.2v13.6A2.2 2.2 0 0 1 17 21H7a2.2 2.2 0 0 1-2.2-2.2V5.2A2.2 2.2 0 0 1 7 3zm4 14.5h2",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                light = SettingLight.Ok,
                stateLabel = deviceName,
                expanded = isExpanded("me"),
                onToggle = { toggleCard("me") },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        SubAddressField(
                            label = "名字（最多 20 个字）",
                            value = deviceNameDraft,
                            onValueChange = { deviceNameDraft = it.take(20); deviceNameMsg = null },
                        )
                    }
                    SubActionPill("保存", accent = deviceNameDraft.trim().isNotEmpty() && deviceNameDraft.trim() != deviceName) {
                        val trimmed = deviceNameDraft.trim()
                        if (trimmed.isNotEmpty()) {
                            if (!AdminApiHelper.isLive(app)) {
                                deviceName = trimmed
                                deviceNameMsg = "已改名"
                            } else {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "PUT", "/api/me", JSONObject().put("name", trimmed))
                                        .onSuccess { obj ->
                                            val saved = obj.optString("name").ifBlank { trimmed }
                                            deviceName = saved
                                            deviceNameDraft = saved
                                            deviceNameMsg = "已改名"
                                        }
                                        .onFailure { err -> deviceNameMsg = err.message ?: "改名失败" }
                                }
                            }
                        }
                    }
                }
                if (!deviceNameMsg.isNullOrBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                    Text(deviceNameMsg.orEmpty(), color = palette.ok, fontSize = DesignTokens.TypeSize.micro)
                }
                SettingThinDivider()
                SettingSegmentedRow(
                    title = "外观",
                    subtitle = modeHint,
                    options = listOf("跟随系统", "浅色", "深色"),
                    selected = when (themeMode) {
                        "light" -> "浅色"
                        "dark" -> "深色"
                        else -> "跟随系统"
                    },
                    onSelect = { sel ->
                        val nextMode = when (sel) {
                            "浅色" -> "light"
                            "dark", "深色" -> "dark"
                            else -> "system"
                        }
                        app?.setThemeMode(nextMode, systemDark = systemDark)
                    },
                )
                SettingThinDivider()
                Text("日间主题", color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                Text("浅色模式或白天跟随系统时使用", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    Box(modifier = Modifier.weight(1f)) {
                        SettingRadioCardOption("晨雾青", "清冷微青与琉璃海青", lightPreset == "mist", true) {
                            app?.setThemePreset(com.trackferry.nativeapp.design.ThemePreset.Mist, keepSystemModeIfMatched = true, systemDark = systemDark)
                        }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        SettingRadioCardOption("暖宣纸", "温润纸色与朱砂锦鲤橘", lightPreset == "paper", true) {
                            app?.setThemePreset(com.trackferry.nativeapp.design.ThemePreset.Paper, keepSystemModeIfMatched = true, systemDark = systemDark)
                        }
                    }
                }
                SettingThinDivider()
                Text("夜间主题", color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                Text("深色模式或夜晚跟随系统时使用", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    Box(modifier = Modifier.weight(1f)) {
                        SettingRadioCardOption("夜渡深青", "深青夜水与琥珀灯火", darkPreset == "night", true) {
                            app?.setThemePreset(com.trackferry.nativeapp.design.ThemePreset.Night, keepSystemModeIfMatched = true, systemDark = systemDark)
                        }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        SettingRadioCardOption("玄墨纯黑", "暗室 OLED 极净黑底", darkPreset == "obsidian", true) {
                            app?.setThemePreset(com.trackferry.nativeapp.design.ThemePreset.Obsidian, keepSystemModeIfMatched = true, systemDark = systemDark)
                        }
                    }
                }
                SettingThinDivider()
                Text("各台设备自己记着的", color = palette.ink, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                Text(
                    text = "外观主题、播放位置、本机列表、音效和歌词字号只在这台设备上；设置、收藏和歌单全家共用",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.micro,
                    lineHeight = DesignTokens.TypeSize.bodyLarge,
                )
            }
        }

        // Home Assistant（HomeAssistant.tsx:41-54 —— 开关卡片）
        if (canSettings) {
        item {
            @Suppress("DEPRECATION")
            val haClipboard = LocalClipboardManager.current
            val haLight = when {
                !haEnabled -> SettingLight.Off
                haHasToken -> SettingLight.Ok
                else -> SettingLight.Warn
            }
            val haState = when {
                !haEnabled -> "已关闭"
                !haHasToken -> "还没有令牌"
                haConnected > 0 -> "已连接 $haConnected 处"
                else -> "等待连接"
            }
            SettingSwitchedCard(
                title = "Home Assistant",
                says = "把音箱正在放的歌、歌词、封面和点歌口令实时给它，也能控制音箱",
                icon = {
                    SvgPathIcon(
                        pathData = "M4 11.5 12 4.5l8 7M6 10v9.5h12V10M12 19.5v-5M9 12.5l3 2 3-2",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                light = haLight,
                stateLabel = haState,
                checked = haEnabled,
                onCheckedChange = { on ->
                    haEnabled = on
                    if (!on) {
                        haGeneratedToken = null
                        haAskingRotate = false
                        expandedMap["home"] = false
                    } else {
                        expandedMap["home"] = true
                    }
                    if (AdminApiHelper.isLive(app)) {
                        scope.launch {
                            AdminApiHelper.requestJson(app, "PUT", "/api/home", JSONObject().put("enabled", on))
                        }
                    }
                },
                expanded = haEnabled && isExpanded("home"),
                onToggleExpand = { if (haEnabled) toggleCard("home") },
            ) {
                SettingKeyValueRow("服务地址", savedStreamUrl.ifBlank { "未设置" })
                SettingKeyValueRow("令牌", if (haHasToken) "已设置，只用于这个接口" else "还没有生成")
                if (!haGeneratedToken.isNullOrBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                            .background(palette.elevated.copy(alpha = 0.65f))
                            .padding(DesignTokens.Layout.dockBottomMarginDp),
                    ) {
                        Text("只显示这一次，复制后填到 Home Assistant：", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                        Text(haGeneratedToken.orEmpty(), color = palette.inkBright, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        SubActionPill(if (haCopied) "已复制" else "复制") {
                            haClipboard.setText(AnnotatedString(haGeneratedToken.orEmpty()))
                            haCopied = true
                        }
                    }
                }
                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                if (haAskingRotate) {
                    SettingConfirmBox(
                        text = "换新后旧令牌立即失效，Home Assistant 要重新填写。",
                        confirmLabel = "换新",
                        onConfirm = {
                            if (!AdminApiHelper.isLive(app)) {
                                haHasToken = true
                                haGeneratedToken = "tfha_demo_${(100000..999999).random()}"
                                haCopied = false
                                haAskingRotate = false
                            } else {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "POST", "/api/home/token")
                                        .onSuccess { obj ->
                                            haHasToken = true
                                            haGeneratedToken = obj.optString("token")
                                            haCopied = false
                                            haAskingRotate = false
                                        }
                                }
                            }
                        },
                        onCancel = { haAskingRotate = false },
                    )
                } else {
                    SubActionPill(if (haHasToken) "换新令牌" else "生成令牌", accent = !haHasToken) {
                        if (haHasToken) {
                            haAskingRotate = true
                        } else if (!AdminApiHelper.isLive(app)) {
                            haHasToken = true
                            haGeneratedToken = "tfha_demo_${(100000..999999).random()}"
                            haCopied = false
                        } else {
                            scope.launch {
                                AdminApiHelper.requestJson(app, "POST", "/api/home/token")
                                    .onSuccess { obj ->
                                        haHasToken = true
                                        haGeneratedToken = obj.optString("token")
                                        haCopied = false
                                    }
                            }
                        }
                    }
                }
            }
        }

        // 事件推送（Hooks.tsx:89-123）
        item {
            val activeHooks = hookTargets.count { it.enabled }
            val providerNames = mapOf(
                "dingtalk" to "钉钉",
                "feishu" to "飞书",
                "wecom" to "企业微信",
                "telegram" to "Telegram",
                "slack" to "Slack",
                "discord" to "Discord",
                "generic" to "通用 Webhook",
            )
            val eventWords = mapOf(
                "song.started" to "音箱开始播放",
                "song.played" to "本机开始播放",
                "song.finished" to "音箱播放完毕",
                "song.failed" to "音箱播放失败",
                "song.missing" to "歌曲未找到",
                "list.synced" to "歌单刷新成功",
                "list.sync_failed" to "歌单刷新失败",
                "command" to "音箱听到口令",
            )
            SettingAccordionCard(
                title = "事件推送",
                says = "订阅播放、音箱和歌单事件，发送到群聊或自动化服务",
                icon = {
                    SvgPathIcon(
                        pathData = "M4 12h10M10 7.5 14.5 12 10 16.5M18.5 5v14",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                light = if (activeHooks > 0) SettingLight.Ok else SettingLight.Off,
                stateLabel = if (hookTargets.isEmpty()) "未设置" else "$activeHooks 个目标已启用",
                expanded = isExpanded("hooks"),
                onToggle = { toggleCard("hooks") },
            ) {
                if (hookTargets.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                        hookTargets.forEachIndexed { idx, hook ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                    .background(palette.elevated.copy(alpha = 0.5f))
                                    .padding(DesignTokens.Layout.dockBottomMarginDp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    HookProviderLogo(provider = hook.provider, large = true)
                                    Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(hook.name, color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
                                        Text(
                                            text = "${providerNames[hook.provider] ?: hook.provider} · ${hook.target}",
                                            color = palette.ink3,
                                            fontSize = DesignTokens.TypeSize.caption,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        text = if (!hook.enabled) "已停用" else hook.statusText,
                                        color = if (hook.statusOk == true) palette.ok else palette.ink3,
                                        fontSize = DesignTokens.TypeSize.micro,
                                    )
                                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                                    TfSwitch(
                                        checked = hook.enabled,
                                        onCheckedChange = { on ->
                                            hookTargets[idx] = hook.copy(enabled = on)
                                            if (AdminApiHelper.isLive(app)) {
                                                scope.launch {
                                                    // 后端约定：未改地址时 url 传 "" 保留原真实地址，避免把脱敏 target 当新 URL 提交报 400
                                                    val body = JSONObject()
                                                        .put("provider", hook.provider)
                                                        .put("name", hook.name)
                                                        .put("url", "")
                                                        .put("on", on)
                                                        .put("events", JSONArray(hook.events))
                                                        .apply {
                                                            if (hook.keyword.isNotBlank()) put("keyword", hook.keyword)
                                                            if (hook.chatId.isNotBlank()) put("chat_id", hook.chatId)
                                                            if (hook.threadId != 0) put("thread_id", hook.threadId)
                                                            if (hook.templates.isNotEmpty()) {
                                                                val tpl = JSONObject()
                                                                hook.templates.forEach { (k, v) -> tpl.put(k, v) }
                                                                put("templates", tpl)
                                                            }
                                                        }
                                                    AdminApiHelper.requestJson(app, "PUT", "/api/hooks/${hook.id}", body)
                                                        .onFailure { hookTargets[idx] = hook }
                                                }
                                            }
                                        },
                                    )
                                }
                                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                                Text(
                                    text = hook.events.mapNotNull { eventWords[it] }.joinToString(" · ").ifBlank { "未选择事件" },
                                    color = palette.ink3,
                                    fontSize = DesignTokens.TypeSize.caption,
                                )
                                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                    SubActionPill(if (hook.provider == "generic") "发送测试事件" else "发测试消息") {
                                        if (!AdminApiHelper.isLive(app)) {
                                            hookTargets[idx] = hook.copy(statusText = "测试通过（演示）", statusOk = true)
                                        } else {
                                            hookTargets[idx] = hook.copy(statusText = "正在发送测试…", statusOk = null)
                                            scope.launch {
                                                val ev = hook.events.firstOrNull().orEmpty()
                                                val path = if (ev.isNotBlank()) "/api/hooks/${hook.id}/try?event=$ev" else "/api/hooks/${hook.id}/try"
                                                AdminApiHelper.requestJson(app, "POST", path)
                                                    .onSuccess { res ->
                                                        val ok = res.optBoolean("ok", true)
                                                        val msg = res.optString("error").ifBlank { if (ok) "测试发送成功" else "测试失败" }
                                                        hookTargets[idx] = hook.copy(statusText = msg, statusOk = ok)
                                                    }
                                                    .onFailure { err ->
                                                        hookTargets[idx] = hook.copy(statusText = err.message ?: "测试失败", statusOk = false)
                                                    }
                                            }
                                        }
                                    }
                                    SubActionPill("编辑") {
                                        editingHookId = hook.id
                                        addingHookProvider = hook.provider
                                        hookDraftName = hook.name
                                        hookDraftUrl = ""
                                        hookDraftToken = ""
                                        hookDraftChat = hook.chatId
                                        hookDraftThread = if (hook.threadId != 0) hook.threadId.toString() else ""
                                        hookDraftSigning = ""
                                        hookDraftKeyword = hook.keyword
                                        hookDraftEvents.clear()
                                        hookDraftEvents.addAll(hook.events)
                                        hookPreviewText = null
                                        hookFormError = null
                                    }
                                    if (hook.provider == "generic") {
                                        SubActionPill("换新密钥") {
                                            if (AdminApiHelper.isLive(app)) {
                                                scope.launch {
                                                    AdminApiHelper.requestJson(app, "POST", "/api/hooks/${hook.id}/secret")
                                                        .onSuccess { res ->
                                                            val sec = res.optString("secret").ifBlank { res.optString("signing_secret") }
                                                            hookSecretBanner = if (sec.isNotBlank()) "新签名密钥（仅显示一次）：$sec" else "已轮换签名密钥"
                                                        }
                                                        .onFailure { err -> hookSecretBanner = err.message ?: "轮换密钥失败" }
                                                }
                                            } else {
                                                hookSecretBanner = "新签名密钥（演示）：tfhk_demo_${(100000..999999).random()}"
                                            }
                                        }
                                    }
                                    SubActionPill("删除") {
                                        confirmDeleteHookId = hook.id
                                    }
                                }
                                if (confirmDeleteHookId == hook.id) {
                                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                    SettingConfirmBox(
                                        text = "确定删除推送目标「${hook.name}」？删除后将不再推送事件。",
                                        confirmLabel = "确认删除",
                                        onConfirm = {
                                            confirmDeleteHookId = null
                                            val removed = hookTargets.firstOrNull { it.id == hook.id } ?: return@SettingConfirmBox
                                            hookTargets.remove(removed)
                                            if (AdminApiHelper.isLive(app)) {
                                                scope.launch {
                                                    AdminApiHelper.requestJson(app, "DELETE", "/api/hooks/${removed.id}")
                                                }
                                            }
                                        },
                                        onCancel = { confirmDeleteHookId = null },
                                    )
                                }
                            }
                        }
                    }
                    if (!hookSecretBanner.isNullOrBlank()) {
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        Text(hookSecretBanner.orEmpty(), color = palette.stone, fontSize = DesignTokens.TypeSize.micro)
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                }

                val providerHelp = mapOf(
                    "dingtalk" to "复制已有自定义群机器人的 Webhook。机器人开启加签或关键词时，填写下面对应的值。",
                    "feishu" to "在群设置 → 群机器人 → 添加机器人 → 自定义机器人中复制 Webhook。开启签名或关键词时，填写下面对应的值。",
                    "wecom" to "在企业微信群设置的「消息推送」或「群机器人」中复制 Webhook。",
                    "telegram" to "用 BotFather 创建机器人，并将它加入接收消息的群组或频道。私聊需要先向机器人发送一条消息。",
                    "slack" to "在 Slack 应用的 Incoming Webhooks 中添加目标频道，再复制该频道的 Webhook。",
                    "discord" to "在频道设置 → 整合 → Webhook 中创建 Webhook，再复制地址。",
                    "generic" to "给 Home Assistant、n8n 或自己的服务发送带 TrackFerry 签名的 JSON。",
                )
                if (addingHookProvider != null) {
                    val pKey = addingHookProvider!!
                    val pName = providerNames[pKey] ?: pKey
                    Text("推送平台", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                    Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                    ) {
                        providerNames.forEach { (key, label) ->
                            HookPresetChip(
                                provider = key,
                                label = label,
                                selected = key == pKey,
                                onClick = { addingHookProvider = key },
                            )
                        }
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    Text(
                        text = providerHelp[pKey].orEmpty(),
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                        lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                    )
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    if (pKey == "telegram") {
                        SubPasswordField(label = "Bot Token（必填）", value = hookDraftToken, onValueChange = { hookDraftToken = it; hookFormError = null })
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        SubAddressField(label = "聊天 ID（必填）", value = hookDraftChat, onValueChange = { hookDraftChat = it; hookFormError = null })
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        SubAddressField(label = "话题 ID（选填，数字）", value = hookDraftThread, onValueChange = { hookDraftThread = it.filter(Char::isDigit).take(12) })
                    } else {
                        SubAddressField(label = "Webhook 地址", value = hookDraftUrl, onValueChange = { hookDraftUrl = it; hookFormError = null })
                        if (pKey == "dingtalk" || pKey == "feishu") {
                            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                            SubPasswordField(label = "签名密钥（可选）", value = hookDraftSigning, onValueChange = { hookDraftSigning = it })
                            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                            SubAddressField(label = "安全关键词（可选）", value = hookDraftKeyword, onValueChange = { hookDraftKeyword = it.take(40) })
                        }
                    }
                    hookFormError?.let { err ->
                        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                        Text(err, color = palette.bad, fontSize = DesignTokens.TypeSize.micro)
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    SubAddressField(label = "显示名称（选填）", value = hookDraftName, onValueChange = { hookDraftName = it.take(40) })
                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                    Text("事件订阅（已选 ${hookDraftEvents.size} 项）", color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        eventWords.forEach { (evKey, evLabel) ->
                            val picked = evKey in hookDraftEvents
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                    .background(if (picked) palette.stone else palette.elevated2)
                                    .clickable {
                                        if (picked) hookDraftEvents.remove(evKey) else hookDraftEvents.add(evKey)
                                    }
                                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
                            ) {
                                Text(evLabel, color = if (picked) palette.inkOnStone else palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                            }
                        }
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                    Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                        SubActionPill("预览消息") {
                            val ev = hookDraftEvents.firstOrNull() ?: "song.started"
                            if (!AdminApiHelper.isLive(app)) {
                                hookPreviewText = "【预览】正在播放《树洞》- 林间信号"
                            } else {
                                scope.launch {
                                    val req = JSONObject()
                                        .put("event", ev)
                                        .put("keyword", hookDraftKeyword.trim())
                                    AdminApiHelper.requestJson(app, "POST", "/api/hooks/preview", req)
                                        .onSuccess { res -> hookPreviewText = res.optString("text").ifBlank { "预览成功" } }
                                        .onFailure { err -> hookPreviewText = err.message ?: "预览失败" }
                                }
                            }
                        }
                    }
                    if (!hookPreviewText.isNullOrBlank()) {
                        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                        Text(hookPreviewText.orEmpty(), color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                    Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                        SubActionPill(if (editingHookId != null) "保存修改" else "保存目标", accent = true, modifier = Modifier.weight(1f)) {
                            val isEdit = editingHookId != null
                            val target = if (pKey == "telegram") hookDraftChat.trim() else hookDraftUrl.trim()
                            if (!isEdit && pKey == "telegram" && (hookDraftToken.isBlank() || hookDraftChat.isBlank())) {
                                hookFormError = "Telegram 需要填写 Bot Token 和聊天 ID"
                                return@SubActionPill
                            }
                            if (!isEdit && pKey != "telegram" && target.isBlank()) {
                                hookFormError = "请填写 Webhook 地址"
                                return@SubActionPill
                            }
                            if (hookDraftEvents.isEmpty()) {
                                hookFormError = "请至少勾选一个事件"
                                return@SubActionPill
                            }
                            if (!AdminApiHelper.isLive(app)) {
                                if (isEdit) {
                                    val i = hookTargets.indexOfFirst { it.id == editingHookId }
                                    if (i >= 0) {
                                        val old = hookTargets[i]
                                        hookTargets[i] = old.copy(
                                            provider = pKey,
                                            name = hookDraftName.trim().ifBlank { pName },
                                            target = target.ifBlank { old.target },
                                            events = hookDraftEvents.toList(),
                                            keyword = hookDraftKeyword.trim(),
                                            chatId = hookDraftChat.trim(),
                                            threadId = hookDraftThread.toIntOrNull() ?: 0,
                                        )
                                    }
                                } else {
                                    hookTargets.add(
                                        HookTargetItem(
                                            id = "hk_${System.currentTimeMillis()}",
                                            provider = pKey,
                                            name = hookDraftName.trim().ifBlank { pName },
                                            target = target,
                                            enabled = true,
                                            events = hookDraftEvents.toList(),
                                        ),
                                    )
                                }
                                hookDraftUrl = ""; hookDraftToken = ""; hookDraftChat = ""; hookDraftThread = ""
                                hookDraftSigning = ""; hookDraftKeyword = ""; hookDraftName = ""; hookFormError = null
                                hookPreviewText = null; editingHookId = null; addingHookProvider = null
                            } else {
                                scope.launch {
                                    val body = JSONObject()
                                        .put("provider", pKey)
                                        .put("name", hookDraftName.trim().ifBlank { pName })
                                        .put("url", hookDraftUrl.trim())
                                        .put("bot_token", hookDraftToken.trim())
                                        .put("chat_id", hookDraftChat.trim())
                                        .put("thread_id", hookDraftThread.toIntOrNull() ?: 0)
                                        .put("signing_secret", hookDraftSigning.trim())
                                        .put("keyword", hookDraftKeyword.trim())
                                        .put("on", true)
                                        .put("events", org.json.JSONArray(hookDraftEvents.toList()))
                                    val reqMethod = if (isEdit) "PUT" else "POST"
                                    val reqPath = if (isEdit) "/api/hooks/$editingHookId" else "/api/hooks"
                                    AdminApiHelper.requestJson(app, reqMethod, reqPath, body)
                                        .onSuccess { res ->
                                            val updated = HookTargetItem(
                                                id = res.optString("id").ifBlank { editingHookId ?: "hk_${System.currentTimeMillis()}" },
                                                provider = pKey,
                                                name = res.optString("name").ifBlank { hookDraftName.trim().ifBlank { pName } },
                                                target = res.optString("target").ifBlank { target },
                                                enabled = res.optBoolean("on", true),
                                                events = hookDraftEvents.toList(),
                                                keyword = res.optString("keyword", hookDraftKeyword.trim()),
                                                chatId = res.optString("chat_id", hookDraftChat.trim()),
                                                threadId = res.optInt("thread_id", hookDraftThread.toIntOrNull() ?: 0),
                                            )
                                            val i = hookTargets.indexOfFirst { it.id == updated.id }
                                            if (i >= 0) hookTargets[i] = updated else hookTargets.add(updated)
                                            hookDraftUrl = ""; hookDraftToken = ""; hookDraftChat = ""; hookDraftThread = ""
                                            hookDraftSigning = ""; hookDraftKeyword = ""; hookDraftName = ""; hookFormError = null
                                            hookPreviewText = null; editingHookId = null; addingHookProvider = null
                                        }
                                        .onFailure { err -> hookFormError = err.message ?: "保存推送目标失败" }
                                }
                            }
                        }
                        SubActionPill("取消", modifier = Modifier.weight(1f)) {
                            editingHookId = null
                            hookPreviewText = null
                            addingHookProvider = null
                        }
                    }
                } else if (hookTargets.isEmpty()) {
                    Text("选择推送目标", color = palette.ink2, fontSize = DesignTokens.TypeSize.dockLabelLineHeight)
                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                    ) {
                        providerNames.forEach { (key, label) ->
                            HookPresetChip(
                                provider = key,
                                label = label,
                                selected = false,
                                onClick = { addingHookProvider = key },
                            )
                        }
                    }
                } else if (hookTargets.size < 10) {
                    SubActionPill("添加推送目标", modifier = Modifier.fillMaxWidth()) { addingHookProvider = "generic" }
                }

                SettingThinDivider()
                Text(
                    text = if (hookHelpExpanded) "▾ 通用 Webhook 格式与验签" else "▸ 通用 Webhook 格式与验签",
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.micro,
                    modifier = Modifier.clickable { hookHelpExpanded = !hookHelpExpanded },
                )
                if (hookHelpExpanded) {
                    Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                    Text(
                        text = "请求：POST JSON，事件名在请求头 X-TrackFerry-Event，签名使用 HMAC-SHA256 十六进制。后台推送失败后间隔 2 秒、10 秒、30 秒重试。",
                        color = palette.ink3,
                        fontSize = 11.5.sp,
                        lineHeight = DesignTokens.TypeSize.bodyLarge,
                    )
                }
            }
        }

        // 运行日志与诊断（1:1 对齐 OpsCards.tsx:79-92：不可折叠按钮卡，点「查看日志」弹 GlassBottomSheet）
        item {
            SettingActionCard(
                title = "运行日志与诊断",
                says = "实时查看脱敏日志，一键导出诊断包（不含凭据与 Subsonic 地址）",
                icon = {
                    SvgPathIcon(
                        pathData = "M4 6h16M4 12h10M4 18h14",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                actions = {
                    SubActionPill("查看日志", modifier = Modifier.weight(1f)) { logsSheetOpen = true }
                    SubActionPill("诊断包", modifier = Modifier.weight(1f)) {
                        triggerDownloadDiagnostics()
                    }
                },
                footer = if (!diagToast.isNullOrBlank()) {
                    { Text(diagToast.orEmpty(), color = palette.ok, fontSize = DesignTokens.TypeSize.micro) }
                } else null,
            )
        }

        // 配置备份与恢复（1:1 对齐 OpsCards.tsx:248-254：不可折叠按钮卡，点「备份与恢复」弹 GlassBottomSheet）
        item {
            SettingActionCard(
                title = "配置备份与恢复",
                says = "自主选择导出范围（含可选凭据），跨机换路径恢复可预览差异与改写地址",
                icon = {
                    SvgPathIcon(
                        pathData = "M12 3v11m0 0-4-4m4 4 4-4M4 16v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                actions = {
                    SubActionPill("备份与恢复", modifier = Modifier.weight(1f)) { backupSheetOpen = true }
                },
                footer = if (!backupToast.isNullOrBlank()) {
                    { Text(backupToast.orEmpty(), color = palette.teal, fontSize = DesignTokens.TypeSize.micro) }
                } else null,
            )
        }
        } // end if (canSettings) HA / Hooks / Logs / Backup

        // 我的账号与改密码（1:1 对齐 Account.tsx + MyAccount.tsx）
        item {
            SettingActionCard(
                title = "我的账号 · ${currentMe.displayName}",
                says = if (currentMe.role == "unknown") "等待服务端确认账号权限" else "${if (currentMe.isAdmin) "管理员" else "家庭成员"}（${currentMe.username}）· 修改密码后你的其他设备会退出登录",
                icon = {
                    SvgPathIcon(
                        pathData = "M5 10.5h14a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-5.5a2 2 0 0 1 2-2zm3 0V8a4 4 0 0 1 8 0v2.5M12 14.5v2",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                actions = {
                    if (!showChangePwForm) {
                        SubActionPill("修改密码", modifier = Modifier.weight(1f)) {
                            showChangePwForm = true
                            pwMsg = null
                        }
                    }
                    SubActionPill("退出登录", modifier = Modifier.weight(1f)) {
                        app?.signOut()
                    }
                },
                footer = if (showChangePwForm || pwMsg != null) {
                    {
                        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                            if (showChangePwForm) {
                                SubPasswordField(label = "当前密码", value = curPw, onValueChange = { curPw = it })
                                SubPasswordField(label = "新密码（至少 8 位）", value = nextPw, onValueChange = { nextPw = it })
                                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                    SubActionPill("保存", accent = true) {
                                        if (curPw.isBlank() || nextPw.length < 8) {
                                            pwMsg = false to "请填写当前密码，且新密码至少 8 位"
                                        } else if (!AdminApiHelper.isLive(app)) {
                                            curPw = ""
                                            nextPw = ""
                                            showChangePwForm = false
                                            pwMsg = true to "已修改（演示）。其他设备已退出登录。"
                                        } else {
                                            scope.launch {
                                                val body = JSONObject().put("current", curPw).put("new", nextPw)
                                                AdminApiHelper.requestJson(app, "PUT", "/api/me/password", body)
                                                    .onSuccess {
                                                        curPw = ""
                                                        nextPw = ""
                                                        showChangePwForm = false
                                                        pwMsg = true to "已修改。你的其他设备已退出登录。"
                                                    }
                                                    .onFailure { err -> pwMsg = false to (err.message ?: "修改密码失败") }
                                            }
                                        }
                                    }
                                    SubActionPill("取消") { showChangePwForm = false }
                                }
                            }
                            pwMsg?.let { (ok, text) ->
                                Text(text, color = if (ok) palette.ok else palette.bad, fontSize = DesignTokens.TypeSize.micro)
                            }
                        }
                    }
                } else null,
            )
        }

        if (canSettings && currentMe.isAdmin && app != null && !serverConfig.isSandboxMode) {
            item {
                var managingFamily by remember { mutableStateOf(false) }
                val actions = LocalTrackFerryActions.current
                SettingActionCard(
                    title = "家庭成员",
                    says = "给家人开账号，分配歌单和闹钟音箱，管理登录设备。",
                    icon = {
                        SvgPathIcon(
                            pathData = "M16 19v-1.5a3.5 3.5 0 0 0-3.5-3.5h-5A3.5 3.5 0 0 0 4 17.5V19M10 8.5a3.2 3.2 0 1 0 0-6.4 3.2 3.2 0 0 0 0 6.4zM20 19v-1.5a3.5 3.5 0 0 0-2.5-3.35",
                            tint = palette.ink2,
                            size = DesignTokens.Layout.chipRadiusDp,
                        )
                    },
                    actions = { SubActionPill("管理家庭成员", accent = true) { managingFamily = true } },
                    footer = if (currentMe.canChangeMode && actions != null) ({
                        SubActionPill("成员播放权限", modifier = Modifier.fillMaxWidth()) {
                            actions.openPlayerPanel(SheetRoute.PlaybackMembers)
                        }
                    }) else null,
                )
                if (managingFamily) FamilyManager(app) { managingFamily = false }
            }
        }

        // 客户端独有：服务器连接、演示模式与动画档位（独立收拢，不混入原版「这台设备」）
        item {
            val tierLabels = listOf(PerformanceTier.High to "高", PerformanceTier.Balanced to "中", PerformanceTier.Low to "低")
            val currentTierShort = tierLabels.firstOrNull { it.first == performanceTier }?.second ?: "高"
            val currentRouteLabel = when (routeStatus.kind) {
                com.trackferry.nativeapp.model.RouteKind.Lan -> "在家"
                com.trackferry.nativeapp.model.RouteKind.Wan -> "在外"
                com.trackferry.nativeapp.model.RouteKind.Offline -> "离线"
                com.trackferry.nativeapp.model.RouteKind.Sandbox -> "演示模式"
            }
            SettingAccordionCard(
                title = "连接",
                says = when {
                    serverConfig.isSandboxMode -> "当前为演示模式，可配置地址连接这台 TrackFerry"
                    routeStatus.kind == com.trackferry.nativeapp.model.RouteKind.Offline -> "连不上服务端，恢复后会自动重连"
                    else -> "这台设备现在走：$currentRouteLabel · ${routeStatus.latencyMs}ms"
                },
                icon = {
                    SvgPathIcon(
                        pathData = "M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71",
                        tint = palette.ink2,
                        size = DesignTokens.Layout.chipRadiusDp,
                    )
                },
                light = if (serverConfig.isSandboxMode || routeStatus.kind == com.trackferry.nativeapp.model.RouteKind.Offline) SettingLight.Off else SettingLight.Ok,
                stateLabel = currentRouteLabel,
                expanded = isExpanded("client_conn"),
                onToggle = { toggleCard("client_conn") },
            ) {
                val serverKey = serverConfig.serverId.ifBlank { serverConfig.lanUrl.ifBlank { "default" } }
                val keepVerifyFlow = ConnectionSetupDraftStore.hasActiveFlow(serverKey)
                val canAdminConn = currentMe.isAdmin && AdminApiHelper.isLive(app) &&
                    (routeStatus.kind != com.trackferry.nativeapp.model.RouteKind.Offline || keepVerifyFlow)
                if (canAdminConn && app != null) {
                    ConnectionSetup(app, lanDraft, { lanDraft = it }, onStartDiscovery)
                } else if (serverConfig.isSandboxMode) {
                    SubAddressField(label = "在家", value = lanDraft, onValueChange = { lanDraft = it })
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    SubAddressField(label = "在外", value = wanDraft, onValueChange = { wanDraft = it })
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        SubActionPill(label = "保存", accent = true) {
                            val lan = normalizeAddress(lanDraft)
                            val wan = normalizeAddress(wanDraft)
                            when {
                                lan == null || wan == null -> authNotice = "地址格式不对"
                                lan.isBlank() && wan.isBlank() -> authNotice = "至少保留一个地址"
                                else -> {
                                    authNotice = if (wan.startsWith("http://")) PUBLIC_HTTP_WARNING else null
                                    onUpdateServerConfig(serverConfig.copy(lanUrl = lan, wanUrl = wan))
                                    onRunRouteProbe()
                                }
                            }
                        }
                        SubActionPill(label = "查找家里服务器") { onStartDiscovery() }
                    }
                } else {
                    Text(
                        text = "这台设备现在走：$currentRouteLabel",
                        color = palette.ink,
                        fontSize = DesignTokens.TypeSize.body,
                    )
                    if (routeStatus.kind == com.trackferry.nativeapp.model.RouteKind.Offline) {
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        Text("在外面？填一次在外网址即可连上，不用重新登录。", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        SubAddressField(label = "在外网址", value = wanDraft, onValueChange = { wanDraft = it })
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        SubActionPill(label = "用这个网址连接", accent = true) {
                            val wan = normalizeAddress(wanDraft)
                            if (wan.isNullOrBlank()) {
                                authNotice = "请填写正确的网址"
                            } else {
                                authNotice = if (wan.startsWith("http://")) PUBLIC_HTTP_WARNING else null
                                onUpdateServerConfig(serverConfig.copy(wanUrl = wan))
                                onRunRouteProbe()
                            }
                        }
                    }
                }
                if (!authNotice.isNullOrBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    Text(authNotice.orEmpty(), color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                }
                if (discoveredServers.isNotEmpty()) {
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    discoveredServers.forEach { srv ->
                        Text(
                            text = "发现实例：${srv.name} (${srv.baseUrl})",
                            color = palette.teal,
                            fontSize = DesignTokens.TypeSize.micro,
                            modifier = Modifier
                                .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                .clickable {
                                    if (serverConfig.serverId.isNotBlank() && srv.serverId != serverConfig.serverId) {
                                        authNotice = "这是另一台服务端，要换过去请先退出登录"
                                    } else {
                                        lanDraft = srv.baseUrl
                                    }
                                }
                                .padding(vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                        )
                    }
                }
                if (com.trackferry.nativeapp.BuildConfig.DEBUG) {
                    SettingThinDivider()
                    SubToggleRow(
                        title = "演示模式",
                        subtitle = "仅调试版：用虚构曲库看界面",
                        checked = serverConfig.isSandboxMode,
                        onCheckedChange = { enabled ->
                            onUpdateServerConfig(serverConfig.copy(isSandboxMode = enabled))
                        },
                    )
                }
                SettingThinDivider()
                SettingSegmentedRow(
                    title = "水面与动画档位",
                    subtitle = "熄屏或退后台自动停止渲染",
                    options = tierLabels.map { it.second },
                    selected = currentTierShort,
                    onSelect = { short ->
                        val picked = tierLabels.firstOrNull { it.second == short }?.first ?: PerformanceTier.High
                        onSelectPerformanceTier(picked)
                    },
                )
            }
        }

        // ═════════════════════════════════════════════════════════════════════
        // 分组 6：关于（100% 照 Account.tsx:266-310 About）
        // ═════════════════════════════════════════════════════════════════════
        item {
            LiquidGlassSurface(
                shape = RoundedCornerShape(DesignTokens.Layout.nowBarRadiusDp),
                elevation = 0.dp,
                blurRadius = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = DesignTokens.Layout.trackCoverRadiusDp),
            ) {
                Column(modifier = Modifier.padding(DesignTokens.Layout.gutterDp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.fish_mark),
                            contentDescription = "TrackFerry",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(64.dp),
                        )
                        Spacer(Modifier.width(DesignTokens.Layout.gutterDp))
                        Column(modifier = Modifier.weight(1f)) {
                            Image(
                                painter = painterResource(id = R.drawable.brand_wordmark),
                                contentDescription = "TrackFerry",
                                contentScale = ContentScale.Fit,
                                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(palette.inkBright),
                                modifier = Modifier
                                    .height(DesignTokens.Layout.controlSecondaryIconDp)
                                    .width(120.dp),
                            )
                            Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                            Text("小爱点歌，曲库优先", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                            Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    if (app != null) VersionUpdatesCard(app, canSettings, serverVersionText, onOpenLogs = { logsSheetOpen = true })
                    if (canSettings && updatePackaged) {
                        Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                        SubToggleRow(
                            title = "抢先更新",
                            subtitle = if (updateEarly) {
                                "已打开：有新版本时这里会出现「更新到」按钮。"
                            } else {
                                "新版本一发布就能在这里装，装前自动备份，起不来会自动退回。"
                            },
                            checked = updateEarly,
                            onCheckedChange = { on ->
                                updateEarly = on
                                if (AdminApiHelper.isLive(app)) {
                                    scope.launch {
                                        AdminApiHelper.requestJson(app, "PUT", "/api/update/early", JSONObject().put("on", on))
                                            .onSuccess { res ->
                                                updateEarly = res.optBoolean("early", on)
                                                app?.nativeUpdates?.refresh()
                                            }
                                            .onFailure { updateEarly = !on }
                                    }
                                }
                            },
                        )
                    }
                    Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                    if (canSettings && !updateProxyOpen) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                        ) {
                            Text(
                                text = if (updateProxySaved.isNotBlank()) "更新代理 $updateProxySaved" else "连不上 GitHub 时可以设置代理，只用于检查和下载更新",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                text = if (updateProxySaved.isNotBlank()) "修改" else "设置代理",
                                color = palette.ink,
                                fontSize = DesignTokens.TypeSize.caption,
                                textDecoration = TextDecoration.Underline,
                                modifier = Modifier
                                    .clickable {
                                        updateProxyDraft = updateProxySaved
                                        updateProxyMsg = null
                                        updateProxyOpen = true
                                    }
                                    .padding(vertical = DesignTokens.Layout.dockCapsulePaddingDp / 2),
                            )
                        }
                    } else if (canSettings) {
                        SubAddressField(
                            label = "更新代理（http、https 或 socks5）",
                            value = updateProxyDraft,
                            onValueChange = { updateProxyDraft = it },
                        )
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                            SubActionPill("保存并测试", accent = true) {
                                val nextProxy = updateProxyDraft.trim()
                                if (!AdminApiHelper.isLive(app)) {
                                    updateProxySaved = nextProxy
                                    updateProxyOpen = false
                                    updateProxyMsg = if (nextProxy.isNotBlank()) "已保存，经代理连得上 GitHub" else "已改为直接连接"
                                } else {
                                    scope.launch {
                                        AdminApiHelper.requestJson(app, "PUT", "/api/update/proxy", JSONObject().put("proxy", nextProxy))
                                            .onSuccess { obj ->
                                                updateProxySaved = nextProxy
                                                updateProxyOpen = false
                                                val err = obj.optString("error")
                                                updateProxyMsg = when {
                                                    err.isNotBlank() -> "已保存，但探测失败：$err"
                                                    nextProxy.isNotBlank() -> "已保存，经代理连得上 GitHub"
                                                    else -> "已改为直接连接"
                                                }
                                            }
                                            .onFailure { err -> updateProxyMsg = err.message ?: "保存代理失败" }
                                    }
                                }
                            }
                            if (updateProxySaved.isNotBlank()) {
                                SubActionPill("不用代理") {
                                    if (!AdminApiHelper.isLive(app)) {
                                        updateProxySaved = ""
                                        updateProxyOpen = false
                                        updateProxyMsg = "已改为直接连接"
                                    } else {
                                        scope.launch {
                                            AdminApiHelper.requestJson(app, "PUT", "/api/update/proxy", JSONObject().put("proxy", ""))
                                                .onSuccess {
                                                    updateProxySaved = ""
                                                    updateProxyOpen = false
                                                    updateProxyMsg = "已改为直接连接"
                                                }
                                                .onFailure { err -> updateProxyMsg = err.message ?: "清除代理失败" }
                                        }
                                    }
                                }
                            }
                            SubActionPill("取消") { updateProxyOpen = false }
                        }
                    }
                    if (!updateProxyMsg.isNullOrBlank()) {
                        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                        Text(updateProxyMsg.orEmpty(), color = palette.ok, fontSize = DesignTokens.TypeSize.micro)
                    }
                    SettingThinDivider()

                    AboutDetails(serverVersionText, fundingData) { showPartnersPage = true }
                }
            }
        }
    }

    // 运行日志弹窗（1:1 对齐 OpsCards.tsx LogsSheet + ops.css）
    if (logsSheetOpen) {
        @Suppress("DEPRECATION")
        val clipboard = LocalClipboardManager.current
        var logTopicFilter by remember { mutableStateOf("全部主题") }
        var logCopyToast by remember { mutableStateOf<String?>(null) }
        val filteredLogs = logEntries.filter { row ->
            (logLevelFilter.isBlank() || row.level == logLevelFilter) &&
                (logTopicFilter == "全部主题" || row.message.contains(logTopicFilter, ignoreCase = true)) &&
                (logQuery.isBlank() || row.message.contains(logQuery, ignoreCase = true))
        }
        Dialog(
            onDismissRequest = { logsSheetOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            GlassBottomSheet(
                visible = true,
                title = "运行日志",
                onDismiss = { logsSheetOpen = false },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    // 1. 4 段式日志级别（.ops-levels）
                    SegmentedRow(
                        options = listOf("全部", "注意", "错误", "调试"),
                        selected = when (logLevelFilter) {
                            "warn" -> "注意"
                            "error" -> "错误"
                            "debug" -> "调试"
                            else -> "全部"
                        },
                        onSelect = { sel ->
                            logLevelFilter = when (sel) {
                                "注意" -> "warn"
                                "错误" -> "error"
                                "调试" -> "debug"
                                else -> ""
                            }
                        },
                    )
                    // 2. 并排两列筛选（.ops-filter-row：左 Pick 按主题筛选 + 右搜索框）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val dynamicTopics = listOf("全部主题") + logTopics
                        SettingPickButton(
                            options = dynamicTopics,
                            selected = if (logTopicFilter in dynamicTopics) logTopicFilter else "全部主题",
                            onSelect = { logTopicFilter = it },
                            modifier = Modifier.weight(0.9f),
                        )
                        Box(
                            modifier = Modifier
                                .weight(1.1f)
                                .height(DesignTokens.Layout.chipHeightDp)
                                .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                .background(palette.elevated.copy(alpha = 0.72f))
                                .border(DesignTokens.Glass.borderWidth, palette.line, RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (logQuery.isEmpty()) {
                                Text("筛选关键字…", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                            }
                            BasicTextField(
                                value = logQuery,
                                onValueChange = { logQuery = it },
                                singleLine = true,
                                textStyle = TextStyle(color = palette.ink, fontSize = DesignTokens.TypeSize.caption),
                                cursorBrush = SolidColor(palette.stone),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    LaunchedEffect(logsSheetOpen, logPaused, app) {
                        if (!logsSheetOpen || logPaused || !AdminApiHelper.isLive(app)) return@LaunchedEffect
                        AdminApiHelper.streamSse(app, "/api/logs/stream") { _, data ->
                            runCatching {
                                val rowObj = JSONObject(data)
                                val item = parseLogRow(rowObj, (logEntries.firstOrNull()?.seq ?: 0) + 1)
                                if (logEntries.none { it.seq == item.seq && it.time == item.time && it.message == item.message }) {
                                    logEntries.add(0, item)
                                    if (logEntries.size > 300) logEntries.removeAt(logEntries.lastIndex)
                                }
                            }
                        }
                    }
                    // 3. 操作行（.ops-action-row：左暂停/刷新，右推到底下载诊断包）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SubActionPill(if (logPaused) "恢复跟随" else "暂停刷新") { logPaused = !logPaused }
                        SubActionPill("刷新") {
                            if (AdminApiHelper.isLive(app)) {
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "GET", "/api/logs?limit=250")
                                        .onSuccess {
                                            parseServerLogs(it)
                                            logCopyToast = "已刷新最新日志"
                                        }
                                        .onFailure { err -> logCopyToast = err.message ?: "刷新日志失败" }
                                }
                            } else {
                                logCopyToast = "演示模式暂无新增服务器日志"
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        SubActionPill("下载诊断包") {
                            triggerDownloadDiagnostics { logCopyToast = it }
                        }
                    }
                    // 4. 等宽三列日志列表（.ops-log-box）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                            .background(palette.elevated.copy(alpha = 0.65f))
                            .border(DesignTokens.Glass.borderWidth, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp)),
                    ) {
                        if (filteredLogs.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = DesignTokens.Layout.controlMainIconDp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("暂无符合条件的日志记录", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                            }
                        } else {
                            filteredLogs.forEachIndexed { idx, row ->
                                val attrsOpen = expandedLogSeq == row.seq && row.attrs.isNotEmpty()
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (row.attrs.isNotEmpty()) {
                                                expandedLogSeq = if (attrsOpen) null else row.seq
                                            }
                                            val extra = if (row.attrs.isNotEmpty()) " " + row.attrs.entries.joinToString(" ") { "${it.key}=${it.value}" } else ""
                                            clipboard.setText(AnnotatedString("${row.time} [${row.level}] ${row.message}$extra"))
                                            logCopyToast = if (row.attrs.isNotEmpty()) "已复制日志（点击可展开/收起字段）" else "已复制该条日志"
                                        }
                                        .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        Text(
                                            text = row.time,
                                            color = palette.ink3,
                                            fontSize = DesignTokens.TypeSize.micro,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.width(DesignTokens.Layout.nowBarHeightDp),
                                        )
                                        Text(
                                            text = row.level.uppercase(),
                                            color = when (row.level) {
                                                "error" -> palette.bad
                                                "warn" -> palette.stone
                                                "debug" -> palette.ink3
                                                else -> palette.ink2
                                            },
                                            fontSize = DesignTokens.TypeSize.dockLabel,
                                            fontWeight = FontWeight.SemiBold,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.width(DesignTokens.Layout.nowBarCoverSizeDp),
                                        )
                                        Text(
                                            text = if (row.attrs.isNotEmpty()) "${row.message} [${row.attrs.size}]" else row.message,
                                            color = palette.ink,
                                            fontSize = DesignTokens.TypeSize.micro,
                                            lineHeight = DesignTokens.TypeSize.captionLineHeight,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (attrsOpen) {
                                        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                                        Text(
                                            text = row.attrs.entries.joinToString("\n") { "${it.key}: ${it.value}" },
                                            color = palette.ink3,
                                            fontSize = DesignTokens.TypeSize.dockLabel,
                                            lineHeight = DesignTokens.TypeSize.microLineHeight,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.padding(start = DesignTokens.Layout.playerCoverDp),
                                        )
                                    }
                                }
                                if (idx < filteredLogs.take(20).lastIndex) {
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
                    if (!logCopyToast.isNullOrBlank()) {
                        Text(logCopyToast.orEmpty(), color = palette.ok, fontSize = DesignTokens.TypeSize.micro)
                    }
                    Text(
                        text = "点击任意一行可复制；日志和诊断包均自动剔除密码、令牌、Cookie、取流令牌及 Subsonic 地址与账号。",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                        lineHeight = DesignTokens.TypeSize.captionLineHeight,
                    )
                }
            }
        }
    }

    // 配置备份与恢复弹窗（1:1 对齐 OpsCards.tsx BackupSheet + ops.css）
    if (backupSheetOpen) {
        Dialog(
            onDismissRequest = { backupSheetOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            GlassBottomSheet(
                visible = true,
                title = "配置备份与恢复",
                onDismiss = { backupSheetOpen = false },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    SegmentedRow(
                        options = listOf("导出备份", "导入恢复"),
                        selected = if (backupTab == "export") "导出备份" else "导入恢复",
                        onSelect = { backupTab = if (it == "导出备份") "export" else "import" },
                    )
                    if (backupTab == "export") {
                        @Composable
                        fun OpsOptRow(title: String, subtitle: String, checked: Boolean, highlightCred: Boolean = false, onToggle: (Boolean) -> Unit) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                    .background(palette.elevated.copy(alpha = 0.65f))
                                    .then(
                                        if (highlightCred) Modifier.border(DesignTokens.Glass.borderWidth, palette.stone.copy(alpha = 0.35f), RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                        else Modifier,
                                    )
                                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                            ) {
                                SubToggleRow(title, subtitle, checked, onToggle)
                            }
                        }
                        OpsOptRow("应用设置", "听歌识别、连续播放、在线源排序与音质", bkSettings) { bkSettings = it }
                        OpsOptRow("音箱偏好", "接入模式、压住小爱方式、无损转 MP3 与带屏封面", bkDevices) { bkDevices = it }
                        OpsOptRow("Subsonic 偏好", "音频缓存、兼容格式与角标", bkSubsonic) { bkSubsonic = it }
                        OpsOptRow("音乐闹钟规则", "时间、法定调休与音源（恢复后默认关闭）", bkAlarms) { bkAlarms = it }
                        OpsOptRow("同时包含账号与服务器凭据", "小米、Subsonic、飞牛、网易云等登录态（换机一键迁移）", bkCreds, highlightCred = true) { bkCreds = it }
                        if (bkCreds) {
                            Text(
                                text = "提示：已勾选凭据，导出的 JSON 将包含私有登录态，请妥善保存在本地，切勿发送给他人或上传到工单。",
                                color = palette.stone,
                                fontSize = DesignTokens.TypeSize.caption,
                                lineHeight = DesignTokens.TypeSize.captionLineHeight,
                            )
                        }
                        SubActionPill("导出备份 JSON", accent = true, modifier = Modifier.fillMaxWidth()) {
                            if (!AdminApiHelper.isLive(app)) {
                                backupToast = if (bkCreds) "已导出含凭据的配置备份（演示）" else "配置备份已导出（演示）"
                                backupSheetOpen = false
                            } else {
                                backupPreviewNote = "正在向 NAS 导出备份…"
                                scope.launch {
                                    val q = buildString {
                                        append("settings=").append(if (bkSettings) "1" else "0")
                                        append("&devices=").append(if (bkDevices) "1" else "0")
                                        append("&subsonic=").append(if (bkSubsonic) "1" else "0")
                                        append("&alarms=").append(if (bkAlarms) "1" else "0")
                                        append("&credentials=").append(if (bkCreds) "1" else "0")
                                    }
                                    AdminApiHelper.requestBytes(app, "GET", "/api/config/export?$q")
                                        .onSuccess { bytes ->
                                            val file = java.io.File(ctx.cacheDir, "trackferry-backup.json")
                                            runCatching { file.writeBytes(bytes) }
                                            clipboard.setText(AnnotatedString(bytes.decodeToString()))
                                            backupToast = "已导出配置备份（${bytes.size / 1024} KB），已存至缓存并复制到剪贴板"
                                            backupPreviewNote = null
                                            backupSheetOpen = false
                                        }
                                        .onFailure { err ->
                                            backupPreviewNote = err.message ?: "导出配置备份失败"
                                        }
                                }
                            }
                        }
                        if (!backupPreviewNote.isNullOrBlank()) {
                            Text(backupPreviewNote.orEmpty(), color = palette.bad, fontSize = DesignTokens.TypeSize.micro)
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                .background(palette.elevated.copy(alpha = 0.65f))
                                .border(DesignTokens.Glass.borderWidth, palette.line, RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                .padding(DesignTokens.Layout.gutterDp),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                        ) {
                            Text(
                                text = "可从剪贴板或最近导出的缓存备份（trackferry-backup.json）做整包 dry-run 预检，确认差异后再导入恢复。",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                                lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                            )
                            SubActionPill("从剪贴板 / 缓存备份预检", accent = true) {
                                if (!AdminApiHelper.isLive(app)) {
                                    backupToast = "预检通过（演示）"
                                    backupSheetOpen = false
                                } else {
                                    val cachedFile = java.io.File(ctx.cacheDir, "trackferry-backup.json")
                                    val rawText = clipboard.getText()?.text?.trim()?.takeIf { it.startsWith("{") }
                                        ?: cachedFile.takeIf { it.isFile }?.readText()?.trim().orEmpty()
                                    if (!rawText.startsWith("{")) {
                                        backupPreviewNote = "未在剪贴板或本地缓存中找到备份 JSON，请先复制备份内容"
                                    } else {
                                        backupPreviewNote = "正在执行 dry-run 预检…"
                                        backupPendingJson = null
                                        backupDryRunSummary = null
                                        scope.launch {
                                            runCatching { JSONObject(rawText) }.onFailure {
                                                backupPreviewNote = "备份 JSON 格式不正确"
                                            }.onSuccess { body ->
                                                AdminApiHelper.requestJson(app, "POST", "/api/config/import?dry_run=1", body)
                                                    .onSuccess { rep ->
                                                        val applied = rep.optInt("applied_settings", 0)
                                                        val devices = rep.optJSONArray("applied_devices")?.length() ?: rep.optInt("applied_devices", 0)
                                                        val alarms = rep.optJSONArray("imported_alarms")?.length() ?: rep.optInt("imported_alarms", 0)
                                                        backupPendingJson = rawText
                                                        backupDryRunSummary = "预检通过：将恢复 $applied 项设置、$devices 台音箱偏好、$alarms 条闹钟规则"
                                                        backupPreviewNote = null
                                                    }
                                                    .onFailure { err ->
                                                        backupPreviewNote = err.message ?: "预检失败"
                                                    }
                                            }
                                        }
                                    }
                                }
                            }
                            if (!backupDryRunSummary.isNullOrBlank() && !backupPendingJson.isNullOrBlank()) {
                                Text(backupDryRunSummary.orEmpty(), color = palette.ok, fontSize = DesignTokens.TypeSize.caption)
                                SubActionPill("确认正式导入恢复", accent = true, modifier = Modifier.fillMaxWidth()) {
                                    val jsonToImport = backupPendingJson ?: return@SubActionPill
                                    backupPreviewNote = "正在写入配置到 NAS…"
                                    scope.launch {
                                        runCatching { JSONObject(jsonToImport) }.onSuccess { body ->
                                            AdminApiHelper.requestJson(app, "POST", "/api/config/import", body)
                                                .onSuccess { rep ->
                                                    val applied = rep.optInt("applied_settings", 0)
                                                    backupToast = "配置已正式导入恢复（应用 $applied 项设置）"
                                                    backupPendingJson = null
                                                    backupDryRunSummary = null
                                                    backupPreviewNote = null
                                                    backupSheetOpen = false
                                                }
                                                .onFailure { err ->
                                                    backupPreviewNote = err.message ?: "正式导入失败"
                                                }
                                        }
                                    }
                                }
                            }
                            if (!backupPreviewNote.isNullOrBlank()) {
                                Text(backupPreviewNote.orEmpty(), color = palette.bad, fontSize = DesignTokens.TypeSize.micro)
                            }
                        }
                    }
                }
            }
        }
    }

    // 转存任务队列与单首详情弹窗（复用共享 AcquireQueueDialog，位于顶层 Dialog 绝不与底部播放条/Dock 冲突）
    if (showAcquireQueueDialog) {
        AcquireQueueDialog(
            tasks = acquireTasks.toList(),
            selectedTaskId = selectedAcquireTaskId,
            busy = acquireQueueBusy,
            message = acquireQueueMsg,
            onSelectTask = {
                acquireQueueMsg = null
                selectedAcquireTaskId = it
            },
            onRetry = { taskId, closeDetail ->
                retryAcquireTasks(taskId = taskId, closeDetailOnSuccess = closeDetail)
            },
            onClearFinished = ::clearFinishedAcquireTasks,
            onRefresh = {
                refreshAcquireOverview { err ->
                    acquireQueueMsg = err ?: "已刷新转存队列"
                }
            },
            onDismiss = {
                showAcquireQueueDialog = false
                selectedAcquireTaskId = null
            },
        )
    }

    // 「同路人」全屏页丝滑水平推入/弹出覆层（保留设置页滚动位置不回顶）
    AnimatedVisibility(
        visible = showPartnersPage,
        enter = slideInHorizontally(
            animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
            initialOffsetX = { (it * 0.28f).toInt() },
        ) + fadeIn(tween(220, easing = FastOutSlowInEasing)),
        exit = slideOutHorizontally(
            animationSpec = tween(210, easing = FastOutSlowInEasing),
            targetOffsetX = { (it * 0.30f).toInt() },
        ) + fadeOut(tween(170)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.bg),
        ) {
            PartnersFullScreen(
                funding = fundingData,
                onBack = { showPartnersPage = false },
            )
        }
    }
    }
}

// ═════════════════════════════════════════════════════════════════════════════
// 设置页私有辅助组件（严格对齐 settings.css 与 Setting.tsx）
// ═════════════════════════════════════════════════════════════════════════════

@Composable
private fun SettingGroupHeader(title: String) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = DesignTokens.Layout.controlSecondaryIconDp, bottom = DesignTokens.Layout.dockCapsulePaddingDp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.8.sp,
        )
        Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
        Box(
            modifier = Modifier
                .weight(1f)
                .height(0.6.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(palette.lineSoft, Color.Transparent),
                    ),
                ),
        )
    }
}

@Composable
private fun SettingNotesIcon(tint: Color) {
    SvgPathIcon(
        pathData = "M9 18V6l10-2v12M6.5 18a2.5 2.5 0 1 0 0 .01M16.5 16a2.5 2.5 0 1 0 0 .01",
        tint = tint,
        size = DesignTokens.Layout.chipRadiusDp,
    )
}

@Composable
private fun SettingAccordionCard(
    title: String,
    says: String,
    icon: @Composable () -> Unit,
    expanded: Boolean,
    onToggle: () -> Unit,
    light: SettingLight? = null,
    stateLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val palette = LocalPalette.current
    val chevronAngle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "SettingChevron",
    )
    val lightColor = when (light) {
        SettingLight.Ok -> palette.ok
        SettingLight.Warn -> palette.stone
        SettingLight.Bad -> palette.bad
        SettingLight.Off -> palette.ink3
        null -> Color.Transparent
    }

    LiquidGlassSurface(
        shape = RoundedCornerShape(DesignTokens.Layout.nowBarRadiusDp),
        elevation = 0.dp,
        blurRadius = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp)
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(DesignTokens.Layout.nowBarCoverSizeDp)
                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                        .background(palette.elevated.copy(alpha = 0.65f)),
                    contentAlignment = Alignment.Center,
                ) {
                    icon()
                }
                Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                Column(modifier = Modifier.weight(1f)) {
                    // 对齐 Setting.tsx:51 与真实截图：标题与状态圆点/状态字在同一行，says 占满整宽
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = title,
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.bodyLarge,
                            fontWeight = FontWeight(560),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (light != null || !stateLabel.isNullOrBlank()) {
                            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (light != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(DesignTokens.Layout.trackCoverRadiusDp)
                                            .clip(CircleShape)
                                            .background(lightColor),
                                    )
                                    if (!stateLabel.isNullOrBlank()) Spacer(Modifier.width(DesignTokens.Layout.sheetHandleHeightDp))
                                }
                                if (!stateLabel.isNullOrBlank()) {
                                    Text(
                                        text = stateLabel,
                                        color = if (light == SettingLight.Bad) palette.bad else palette.ink2,
                                        fontSize = DesignTokens.TypeSize.dockLabelLineHeight,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    if (says.isNotBlank()) {
                        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                        Text(
                            text = says,
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                            lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                            maxLines = if (expanded) Int.MAX_VALUE else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                TfVectorIcon(
                    icon = TfIcon.ChevronDown,
                    tint = palette.ink3,
                    size = 13.dp,
                    modifier = Modifier.rotate(chevronAngle),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f)) + fadeIn(tween(180)),
                exit = shrinkVertically(animationSpec = spring(dampingRatio = 0.90f, stiffness = 480f)) + fadeOut(tween(140)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .height(0.5.dp)
                            .background(palette.lineSoft),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        content()
                    }
                }
            }
        }
    }
}

/** 开关卡片（对齐 Setting.tsx 的 toggle 属性：右侧直接放 Switch，开启后点击头部可展开正文） */
@Composable
private fun SettingSwitchedCard(
    title: String,
    says: String,
    icon: @Composable () -> Unit,
    light: SettingLight?,
    stateLabel: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    showSwitch: Boolean = true,
    canExpand: Boolean = checked,
    content: @Composable () -> Unit,
) {
    val palette = LocalPalette.current
    val lightColor = when (light) {
        SettingLight.Ok -> palette.ok
        SettingLight.Warn -> palette.stone
        SettingLight.Bad -> palette.bad
        SettingLight.Off -> palette.ink3
        null -> Color.Transparent
    }

    val chevronAngle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "SwitchedSettingChevron",
    )
    LiquidGlassSurface(
        shape = RoundedCornerShape(DesignTokens.Layout.nowBarRadiusDp),
        elevation = 0.dp,
        blurRadius = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp)
                    .clickable(enabled = canExpand, onClick = onToggleExpand)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(DesignTokens.Layout.nowBarCoverSizeDp)
                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                        .background(palette.elevated.copy(alpha = 0.65f)),
                    contentAlignment = Alignment.Center,
                ) {
                    icon()
                }
                Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = title,
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.bodyLarge,
                            fontWeight = FontWeight(560),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (light != null || !stateLabel.isNullOrBlank()) {
                            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                            if (light != null) {
                                Box(
                                    modifier = Modifier
                                        .size(DesignTokens.Layout.trackCoverRadiusDp)
                                        .clip(CircleShape)
                                        .background(lightColor),
                                )
                                if (!stateLabel.isNullOrBlank()) Spacer(Modifier.width(DesignTokens.Layout.sheetHandleHeightDp))
                            }
                            if (!stateLabel.isNullOrBlank()) {
                                Text(
                                    text = stateLabel,
                                    color = if (light == SettingLight.Bad) palette.bad else palette.ink2,
                                    fontSize = DesignTokens.TypeSize.dockLabelLineHeight,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (says.isNotBlank()) {
                        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                        // 对齐 settings.css:68：开关卡片收起时说明不截断，让用户完整看到原因
                        Text(
                            text = says,
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                            lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                        )
                    }
                }
                if (showSwitch) {
                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                    TfSwitch(
                        checked = checked,
                        onCheckedChange = onCheckedChange,
                    )
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f)) + fadeIn(tween(180)),
                exit = shrinkVertically(animationSpec = spring(dampingRatio = 0.90f, stiffness = 480f)) + fadeOut(tween(140)),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .height(0.5.dp)
                            .background(palette.lineSoft),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        content()
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryServerSettingCard(
    name: String,
    defaultPort: Int,
    supportsApiKey: Boolean,
    tokenHint: String,
    keyHint: String?,
    linked: Boolean,
    serving: Boolean,
    formOpen: Boolean,
    url: String,
    user: String,
    secret: String,
    byKey: Boolean,
    confirmUnlink: Boolean,
    unlinking: Boolean = false,
    notice: String?,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onUrlChange: (String) -> Unit,
    onUserChange: (String) -> Unit,
    onSecretChange: (String) -> Unit,
    onByKeyChange: (Boolean) -> Unit,
    onToggleServing: (Boolean) -> Unit,
    onConnect: () -> Unit,
    onCancelForm: () -> Unit,
    onEditUser: () -> Unit,
    onAskUnlink: () -> Unit,
    onConfirmUnlink: () -> Unit,
    onCancelUnlink: () -> Unit,
    onSync: () -> Unit,
) {
    val palette = LocalPalette.current
    val stateText = when {
        formOpen && !linked -> "连上后打开"
        !linked -> "未连接"
        !serving -> "已关，账号还连着"
        else -> "已连接"
    }
    val saysText = when {
        formOpen && !linked -> "填 $name 的地址和账号，连上就用它当曲库"
        linked -> "$name · ${user.ifBlank { "默认用户" }}${if (!serving) "。关着时曲库不从这里读，再打开不用重新登录" else ""}"
        else -> "打开后它的歌、封面、歌词、收藏和歌单都进曲库；可以和别的曲库一起开"
    }
    SettingSwitchedCard(
        title = name,
        says = saysText,
        icon = {
            val srvDrawable = when (name.lowercase()) {
                "navidrome" -> R.drawable.srv_navidrome
                "jellyfin" -> R.drawable.srv_jellyfin
                "emby" -> R.drawable.srv_emby
                "airsonic" -> R.drawable.srv_airsonic
                "funkwhale" -> R.drawable.srv_funkwhale
                "gonic" -> R.drawable.srv_gonic
                else -> R.drawable.srv_subsonic
            }
            Image(
                painter = painterResource(id = srvDrawable),
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(DesignTokens.Layout.nowBarCoverSizeDp)
                    .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp)),
            )
        },
        light = if (serving) SettingLight.Ok else SettingLight.Off,
        stateLabel = stateText,
        checked = serving || formOpen,
        onCheckedChange = onToggleServing,
        expanded = expanded,
        canExpand = serving || formOpen || linked,
        onToggleExpand = onToggleExpand,
    ) {
        if (formOpen) {
            SubAddressField(label = "地址", value = url, onValueChange = onUrlChange)
            Text("$name 网页的地址，带端口（默认 $defaultPort）；反向代理有子路径的，子路径也写上", color = palette.ink3, fontSize = 11.5.sp)
            if (supportsApiKey) {
                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                SegmentedRow(
                    options = listOf("账号密码", "API 密钥"),
                    selected = if (byKey) "API 密钥" else "账号密码",
                    onSelect = { onByKeyChange(it == "API 密钥") },
                )
            }
            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
            SubAddressField(label = if (byKey) "用户名（可不填）" else "用户名", value = user, onValueChange = onUserChange)
            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
            SubPasswordField(label = if (byKey) "API 密钥" else "密码", value = secret, onValueChange = onSecretChange)
            Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                SubActionPill("连接", accent = true, onClick = onConnect)
                SubActionPill("取消", onClick = onCancelForm)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (byKey && !keyHint.isNullOrBlank()) keyHint else tokenHint,
                color = palette.ink3,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            )
        } else if (linked) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
            ) {
                if (serving) {
                    SubActionPill("立即同步", onClick = onSync)
                }
                SubActionPill("换个用户", onClick = onEditUser)
                SubActionPill(
                    label = if (unlinking) "正在断开…" else "断开",
                    enabled = !unlinking,
                    onClick = onAskUnlink,
                )
            }
            if (confirmUnlink) {
                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                SettingConfirmBox(
                    text = "断开后删除保存的令牌${if (serving) "，曲库里 $name 的歌随之清掉" else ""}。$name 里的内容不受影响，再连上会重新读回来。",
                    confirmLabel = if (unlinking) "正在断开…" else "确认断开",
                    onConfirm = onConfirmUnlink,
                    onCancel = onCancelUnlink,
                )
            }
            if (url.isNotBlank()) {
                SettingThinDivider()
                SettingKeyValueRow("地址", url)
            }
        }
        if (!notice.isNullOrBlank()) {
            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
            Text(notice, color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
        }
    }
}

private data class QuadAcquirePlace(
    val id: String,
    val label: String,
    val root: String,
    val says: String,
    val writable: Boolean,
)

@Composable
private fun FolderSettingCard(
    serving: Boolean,
    scanning: Boolean,
    trackCount: Int,
    artistCount: Int,
    scanInterval: String,
    infoExpanded: Boolean,
    expanded: Boolean,
    onToggleServing: (Boolean) -> Unit,
    onToggleExpand: () -> Unit,
    onSelectInterval: (String) -> Unit,
    onScan: () -> Unit,
    onToggleInfo: () -> Unit,
    folderWhy: String = "",
    forgetMessage: String? = null,
    onForgetEmpty: (() -> Unit)? = null,
    loading: Boolean = false,
    trackCountReady: Boolean = true,
) {
    val palette = LocalPalette.current
    SettingSwitchedCard(
        title = "音乐文件夹",
        says = if (!loading && !serving) "打开后扫描挂进来的音乐文件夹，读标签、封面和歌词" else "",
        icon = {
            SvgPathIcon(
                pathData = "M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z",
                tint = palette.ink2,
                size = DesignTokens.Layout.chipRadiusDp,
            )
        },
        light = when {
            loading -> null
            serving -> SettingLight.Ok
            else -> SettingLight.Off
        },
        stateLabel = when {
            loading -> null
            !serving -> "已关"
            scanning -> "正在扫描"
            trackCountReady -> "$trackCount 首"
            else -> null
        },
        checked = serving,
        onCheckedChange = onToggleServing,
        expanded = expanded,
        onToggleExpand = onToggleExpand,
        showSwitch = !loading,
    ) {
        SettingChoiceRow(
            title = "自动扫描",
            subtitle = "$artistCount 位歌手",
            options = listOf("每 15 分钟", "每 30 分钟", "每 1 小时", "每 3 小时", "每 6 小时", "每 12 小时", "每 24 小时", "关"),
            selected = scanInterval,
            onSelect = onSelectInterval,
        )
        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
            SubActionPill(if (scanning) "正在扫描…" else "立即扫描", onClick = onScan)
            if (onForgetEmpty != null) {
                SubActionPill("清掉空记录", onClick = onForgetEmpty)
            }
        }
        if (folderWhy.isNotBlank()) {
            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
            Text(folderWhy, color = palette.bad, fontSize = DesignTokens.TypeSize.micro)
        }
        if (!forgetMessage.isNullOrBlank()) {
            Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
            Text(forgetMessage, color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
        }
        SettingThinDivider()
        Text(
            text = if (infoExpanded) "▾ 文件夹信息" else "▸ 文件夹信息",
            color = palette.ink2,
            fontSize = 12.5.sp,
            modifier = Modifier.clickable(onClick = onToggleInfo),
        )
        if (infoExpanded) {
            Spacer(Modifier.height(6.dp))
            SettingKeyValueRow("容器里的路径", "/music")
            SettingKeyValueRow("读取内容", "曲目标签、内嵌封面、同目录的封面图片和 .lrc 歌词")
            SettingKeyValueRow("支持格式", "MP3、FLAC、M4A、AAC、OGG、WAV")
            SettingKeyValueRow("专辑分组", "按专辑名分。同名专辑看专辑艺术家，没写就看是否在同一文件夹。")
            SettingKeyValueRow("自动扫描", "只读新增或改过的文件。目录读不了时，会保留该目录已收录的歌曲。")
        }
    }
}

@Composable
private fun SettingTallyItem(value: String, label: String) {
    val palette = LocalPalette.current
    Column {
        Text(value, color = palette.inkBright, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight.SemiBold)
        Text(label, color = palette.ink3, fontSize = 11.5.sp)
    }
}

@Composable
private fun SettingQualityTile(
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.elevated.copy(alpha = 0.45f))
            .padding(DesignTokens.Layout.dockBottomMarginDp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = palette.inkBright, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                Text(subtitle, color = palette.ink3, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
        content()
    }
}

@Composable
/** 不可折叠按钮卡片（1:1 对齐 Setting.tsx st-nofold：运行日志、备份与恢复、管理密码） */
private fun SettingActionCard(
    title: String,
    says: String,
    icon: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    footer: (@Composable () -> Unit)? = null,
) {
    val palette = LocalPalette.current
    LiquidGlassSurface(
        shape = RoundedCornerShape(DesignTokens.Layout.nowBarRadiusDp),
        elevation = 0.dp,
        blurRadius = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.dockBottomMarginDp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(DesignTokens.Layout.nowBarCoverSizeDp)
                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                        .background(palette.elevated.copy(alpha = 0.65f)),
                    contentAlignment = Alignment.Center,
                ) {
                    icon()
                }
                Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.bodyLarge,
                        fontWeight = FontWeight(560),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (says.isNotBlank()) {
                        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                        Text(
                            text = says,
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                            lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                        )
                    }
                }
            }
            Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                content = actions,
            )
            if (footer != null) {
                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                footer()
            }
        }
    }
}

/** 悬浮液态玻璃下拉选择按钮（1:1 复刻 Pick.tsx + pick.css：彻底摆脱原生 DropdownMenu，自绘圆角 18dp 玻璃浮层与金色选中勾） */
@Composable
internal fun SettingPickButton(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val density = LocalDensity.current
    var expanded by remember { mutableStateOf(false) }
    var anchorWidthPx by remember { mutableIntStateOf(0) }
    var anchorHeightPx by remember { mutableIntStateOf(0) }
    val chevronAngle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 460f),
        label = "PickChevron",
    )
    val borderColor by animateColorAsState(
        targetValue = if (expanded) palette.stone else palette.lineSoft,
        animationSpec = tween(180),
        label = "PickBorder",
    )

    Box(
        modifier = modifier.onGloballyPositioned { coords ->
            anchorWidthPx = coords.size.width
            anchorHeightPx = coords.size.height
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DesignTokens.Layout.chipHeightDp)
                .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                .background(if (expanded) palette.elevated2 else palette.elevated2.copy(alpha = 0.85f))
                .border(
                    width = if (expanded) 1.5.dp else DesignTokens.Glass.borderWidth,
                    color = borderColor,
                    shape = RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp),
                )
                .clickable { expanded = !expanded }
                .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = selected,
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.body,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
            TfVectorIcon(
                icon = TfIcon.ChevronDown,
                tint = if (expanded) palette.stone else palette.ink2,
                size = DesignTokens.Layout.dockBottomMarginDp,
                modifier = Modifier.rotate(chevronAngle),
            )
        }

        if (expanded) {
            val menuWidthDp = with(density) {
                anchorWidthPx.toDp().coerceAtLeast(DesignTokens.Layout.playerCoverDp * 2)
            }
            val yOffsetPx = anchorHeightPx + with(density) { DesignTokens.Layout.sheetHandleHeightDp.roundToPx() }
            val menuFill = if (palette.isDark) {
                palette.sheetSolid.copy(alpha = 0.90f)
            } else {
                Color.White.copy(alpha = 0.92f)
            }
            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(0, yOffsetPx),
                onDismissRequest = { expanded = false },
                properties = PopupProperties(focusable = true),
            ) {
                val popupProgress = remember { Animatable(0f) }
                LaunchedEffect(Unit) {
                    popupProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = spring(dampingRatio = 0.82f, stiffness = 520f),
                    )
                }
                val pVal = popupProgress.value.coerceIn(0f, 1f)
                LiquidGlassSurface(
                    shape = RoundedCornerShape(DesignTokens.Layout.gutterDp),
                    elevation = 0.dp,
                    fillOverride = menuFill,
                    blurRadius = DesignTokens.Glass.blurRadius,
                    modifier = Modifier
                        .width(menuWidthDp)
                        .graphicsLayer {
                            alpha = pVal
                            val sc = 0.94f + 0.06f * pVal
                            scaleX = sc
                            scaleY = sc
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = DesignTokens.Layout.controlPlayMaxWidthDp)
                            .verticalScroll(rememberScrollState())
                            .padding(DesignTokens.Layout.sheetHandleHeightDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2),
                    ) {
                        options.forEach { opt ->
                            val on = opt == selected
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = DesignTokens.Layout.chipHeightDp)
                                    .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                    .background(if (on) palette.stone.copy(alpha = 0.14f) else Color.Transparent)
                                    .clickable {
                                        onSelect(opt)
                                        expanded = false
                                    }
                                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = opt,
                                    color = if (on) palette.stone else palette.inkBright,
                                    fontSize = DesignTokens.TypeSize.body,
                                    fontWeight = if (on) FontWeight(560) else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (on) {
                                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                                    TfVectorIcon(
                                        icon = TfIcon.Check,
                                        tint = palette.stone,
                                        size = DesignTokens.Layout.dockBottomMarginDp,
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

/** 分段选择设置项（1:1 对齐 QualityCard.tsx .q-row + .q-seg 与 AcquireCard.tsx Choose） */
@Composable
private fun SettingSegmentedRow(
    title: String,
    subtitle: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val palette = LocalPalette.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                Text(
                    text = subtitle,
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.caption,
                    lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                )
            }
        }
        SegmentedRow(
            options = options,
            selected = selected,
            onSelect = onSelect,
        )
    }
}

/** 带下拉的设置项（1:1 对齐 settings.css:93 .settings .kept:has(.choose)：手机端强制换行，下拉占满整行） */
@Composable
private fun SettingChoiceRow(
    title: String,
    subtitle: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val palette = LocalPalette.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                Text(
                    text = subtitle,
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.caption,
                    lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                )
            }
        }
        SettingPickButton(
            options = options,
            selected = selected,
            onSelect = onSelect,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SettingRadioCardOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) palette.stone.copy(alpha = 0.14f) else palette.elevated.copy(alpha = 0.48f))
            .border(
                width = if (selected) 1.dp else 0.6.dp,
                color = if (selected) palette.stone else palette.lineSoft,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (enabled) palette.inkBright else palette.ink3,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(2.dp))
            Text(subtitle, color = palette.ink3, fontSize = 11.5.sp, lineHeight = 16.sp)
        }
        if (selected) {
            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
            Text("✓", color = palette.stone, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SettingConfirmBox(
    text: String,
    confirmLabel: String,
    destructive: Boolean = true,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val palette = LocalPalette.current
    val bg = if (destructive) palette.danger.copy(alpha = 0.12f) else palette.elevated.copy(alpha = 0.65f)
    val bd = if (destructive) palette.danger.copy(alpha = 0.32f) else palette.lineSoft
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(0.6.dp, bd, RoundedCornerShape(14.dp))
            .padding(DesignTokens.Layout.dockBottomMarginDp),
    ) {
        Text(text, color = palette.ink, fontSize = DesignTokens.TypeSize.micro, lineHeight = DesignTokens.TypeSize.bodyLarge)
        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                    .background(if (destructive) palette.danger else palette.stone)
                    .clickable(onClick = onConfirm)
                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = 7.dp),
            ) {
                Text(
                    text = confirmLabel,
                    color = if (destructive) Color.White else palette.inkOnStone,
                    fontSize = DesignTokens.TypeSize.micro,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            SubActionPill("取消", onClick = onCancel)
        }
    }
}

@Composable
private fun SettingBulletPoint(title: String, detail: String) {
    val palette = LocalPalette.current
    Column(modifier = Modifier.padding(vertical = 3.dp)) {
        Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
        Text(detail, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro, lineHeight = 16.sp)
    }
}

@Composable
private fun SettingStoragePartRow(
    dotColor: Color,
    title: String,
    placeTag: String,
    path: String,
    summary: String,
    description: String,
    trailingSwitch: Pair<Boolean, (Boolean) -> Unit>? = null,
    canClear: Boolean,
    confirming: Boolean,
    onAskClear: () -> Unit,
    onConfirmClear: () -> Unit,
    onCancelClear: () -> Unit,
) {
    val palette = LocalPalette.current
    var whatOpen by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(DesignTokens.Layout.trackCoverRadiusDp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
            Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(DesignTokens.Layout.dockCapsulePaddingDp))
            Text(
                text = placeTag,
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.dockLabel,
                modifier = Modifier
                    .clip(RoundedCornerShape(DesignTokens.Layout.dockCapsulePaddingDp))
                    .background(palette.elevated2.copy(alpha = 0.7f))
                    .padding(horizontal = DesignTokens.Layout.dockCapsulePaddingDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
            )
            Spacer(Modifier.weight(1f))
            Text(summary, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
        }
        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
        Text(
            text = "${if (whatOpen) "▾" else "▸"} 这是什么 · $path",
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.micro,
            modifier = Modifier.clickable { whatOpen = !whatOpen },
        )
        if (whatOpen) {
            Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
            Text(description, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro, lineHeight = DesignTokens.TypeSize.captionLineHeight)
        }
        if (trailingSwitch != null || canClear || confirming) {
            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
            ) {
                trailingSwitch?.let { (checked, onToggle) ->
                    TfSwitch(
                        checked = checked,
                        onCheckedChange = onToggle,
                    )
                }
                if (canClear && !confirming) {
                    SubActionPill("清空", onClick = onAskClear)
                }
                if (confirming) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                            .background(palette.danger)
                            .clickable(onClick = onConfirmClear)
                            .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                    ) {
                        Text("确定清空", color = Color.White, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.SemiBold)
                    }
                    SubActionPill("取消", onClick = onCancelClear)
                }
            }
        }
    }
}

@Composable
internal fun SettingThinDivider() {
    val palette = LocalPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp)
            .height(0.5.dp)
            .background(palette.lineSoft),
    )
}

@Composable
private fun SettingKeyValueRow(label: String, value: String) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.Layout.dockCapsulePaddingDp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, color = palette.ink3, fontSize = 12.5.sp)
        Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
        Text(
            text = value,
            color = palette.inkBright,
            fontSize = 12.5.sp,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SubMiniOrderButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
            .background(if (enabled) palette.elevated2 else palette.elevated.copy(alpha = 0.35f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
    ) {
        Text(
            text = label,
            color = if (enabled) palette.ink else palette.ink3.copy(alpha = 0.45f),
            fontSize = DesignTokens.TypeSize.dockLabel,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
internal fun SubPasswordField(label: String, value: String, onValueChange: (String) -> Unit) {
    val palette = LocalPalette.current
    Column {
        Text(label, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                .background(palette.elevated.copy(alpha = 0.72f))
                .border(0.6.dp, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption),
                cursorBrush = SolidColor(palette.stone),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun SegmentedRow(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val palette = LocalPalette.current
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    val trackShape = RoundedCornerShape(DesignTokens.Layout.chipRadiusDp)
    val pillShape = RoundedCornerShape(DesignTokens.Layout.gutterDp)
    val trackBg = if (palette.isDark) Color.Black.copy(alpha = 0.24f) else palette.ink.copy(alpha = 0.065f)
    val thumbBrush = if (palette.isDark) {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.11f)))
    } else {
        Brush.verticalGradient(listOf(Color.White, Color.White.copy(alpha = 0.94f)))
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(DesignTokens.Layout.nowBarCoverSizeDp)
            .clip(trackShape)
            .background(trackBg)
            .border(
                DesignTokens.Glass.borderWidth * 0.7f,
                if (palette.isDark) Color.White.copy(alpha = 0.08f) else palette.ink.copy(alpha = 0.08f),
                trackShape,
            )
            .padding(DesignTokens.Layout.dockCapsulePaddingDp),
    ) {
        val count = options.size.coerceAtLeast(1)
        val itemWidth = maxWidth / count
        val indicatorOffsetState = animateDpAsState(
            targetValue = itemWidth * selectedIndex,
            animationSpec = spring(dampingRatio = 0.80f, stiffness = 460f),
            label = "SegmentPillOffset",
        )
        Box(
            modifier = Modifier
                .offset { IntOffset(indicatorOffsetState.value.roundToPx(), 0) }
                .width(itemWidth)
                .fillMaxHeight()
                .shadow(
                    elevation = if (palette.isDark) 4.dp else 3.dp,
                    shape = pillShape,
                    ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.28f else 0.09f),
                    spotColor = Color.Black.copy(alpha = if (palette.isDark) 0.34f else 0.12f),
                )
                .clip(pillShape)
                .background(thumbBrush)
                .border(
                    DesignTokens.Glass.borderWidth * 0.7f,
                    if (palette.isDark) Color.White.copy(alpha = 0.22f) else Color.White,
                    pillShape,
                ),
        )
        Row(modifier = Modifier.fillMaxSize()) {
            options.forEach { opt ->
                val isSel = opt == selected
                val textColor by animateColorAsState(
                    targetValue = if (isSel) palette.inkBright else palette.ink2,
                    animationSpec = tween(160),
                    label = "SegmentTextColor",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                        .clickable { onSelect(opt) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = opt,
                        color = textColor,
                        fontSize = DesignTokens.TypeSize.micro,
                        fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SubToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.Layout.dockCapsulePaddingDp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.ink, fontSize = DesignTokens.TypeSize.body)
            Text(subtitle, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
        }
        Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
        TfSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

/** 虚构内容只在演示模式下出现；真实连接从空列表开始，等服务端返回。 */
internal fun <T> demoSeed(app: TrackFerryApp?, items: () -> List<T>): androidx.compose.runtime.snapshots.SnapshotStateList<T> =
    androidx.compose.runtime.mutableStateListOf<T>().apply {
        if (app == null || app.serverConfig.value.isSandboxMode) addAll(items())
    }

/** 留空表示不用这个地址；格式不对返回 null。公网没写协议时按 HTTPS 记，要明文就写 http://。 */
private fun normalizeAddress(raw: String): String? {
    if (raw.isBlank()) return ""
    return com.trackferry.nativeapp.network.ServerAddress.candidates(raw).firstOrNull()
}

@Composable
internal fun SubAddressField(label: String, value: String, onValueChange: (String) -> Unit) {
    val palette = LocalPalette.current
    Column {
        Text(label, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                .background(palette.elevated.copy(alpha = 0.72f))
                .border(0.6.dp, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = palette.ink, fontSize = DesignTokens.TypeSize.caption),
                cursorBrush = SolidColor(palette.stone),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 事件推送平台 Logo（1:1 对齐 Hooks.tsx ProviderLogo + settings.css .hook-logo） */
@Composable
private fun HookProviderLogo(
    provider: String,
    large: Boolean = false,
) {
    val palette = LocalPalette.current
    val boxSize = if (large) DesignTokens.Layout.dockCapsuleRadiusDp else DesignTokens.Layout.controlSecondaryIconDp
    val radius = if (large) DesignTokens.Layout.trackCoverRadiusDp else DesignTokens.Layout.sheetHandleHeightDp
    val resId = when (provider) {
        "dingtalk" -> R.drawable.hook_dingtalk
        "feishu" -> R.drawable.hook_feishu
        "wecom" -> R.drawable.hook_wecom
        "telegram" -> R.drawable.hook_telegram
        "slack" -> R.drawable.hook_slack
        "discord" -> R.drawable.hook_discord
        else -> null
    }
    Box(
        modifier = Modifier
            .size(boxSize)
            .clip(RoundedCornerShape(radius))
            .background(if (resId != null) Color.White else palette.elevated2)
            .border(
                DesignTokens.Glass.borderWidth * 0.6f,
                if (resId != null) palette.lineSoft else palette.line,
                RoundedCornerShape(radius),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (resId != null) {
            Image(
                painter = painterResource(id = resId),
                contentDescription = provider,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(DesignTokens.Layout.dockCapsulePaddingDp / 2),
            )
        } else {
            SvgPathIcon(
                pathData = "M4 12h10M10 7.5 14.5 12 10 16.5M18.5 5v14",
                tint = palette.ink2,
                size = DesignTokens.Layout.gutterDp,
            )
        }
    }
}

/** 事件推送平台选择按钮（1:1 对齐 Hooks.tsx .hook-preset：Logo + 平台名，选中带底部金色线） */
@Composable
private fun HookPresetChip(
    provider: String,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
            .background(if (selected) palette.elevated2 else palette.elevated.copy(alpha = 0.45f))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = DesignTokens.Layout.nowBarCoverSizeDp)
                .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
        ) {
            HookProviderLogo(provider = provider, large = false)
            Text(
                text = label,
                color = if (selected) palette.inkBright else palette.ink2,
                fontSize = DesignTokens.TypeSize.caption,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            )
        }
        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                    .background(palette.stone),
            )
        }
    }
}

@Composable
internal fun SubActionPill(
    label: String,
    accent: Boolean = false,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    Box(
        modifier = modifier
            .heightIn(min = DesignTokens.Layout.chipHeightDp)
            .clip(RoundedCornerShape(DesignTokens.Layout.chipRadiusDp))
            .background(if (accent) palette.stone else palette.elevated2)
            .then(
                if (accent) Modifier
                else Modifier.border(DesignTokens.Glass.borderWidth, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.chipRadiusDp)),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (!enabled) palette.ink3 else if (accent) palette.inkOnStone else palette.ink,
            fontSize = DesignTokens.TypeSize.body,
            fontWeight = if (accent) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}
