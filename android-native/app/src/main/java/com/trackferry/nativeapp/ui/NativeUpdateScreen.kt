package com.trackferry.nativeapp.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.window.Dialog
import com.trackferry.nativeapp.design.GlassBottomSheet
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.trackferry.nativeapp.BuildConfig
import com.trackferry.nativeapp.R
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.spec
import com.trackferry.nativeapp.model.ServerConfig
import com.trackferry.nativeapp.network.NativeUpdates
import com.trackferry.nativeapp.network.AdminApiHelper
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 设置里的「版本与更新」：这台手机、服务端各一块小卡，版本号做大，状态用一颗点说话；
 * 有新版本的那块描金边、点变金色，已是最新就是安静的绿点。
 */
@Composable
internal fun VersionUpdatesCard(
    app: TrackFerryApp, canSettings: Boolean, fallbackServer: String, onOpenLogs: (() -> Unit)? = null,
) {
    val updates = app.nativeUpdates
    val status by updates.status.collectAsState()
    val transfer by updates.transfer.collectAsState()
    val notice by updates.serverNotice.collectAsState()
    val clipboard = LocalClipboardManager.current
    var notes by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val palette = LocalPalette.current
    val server = status.server
    val newerApp = NativeUpdates.isNewer(status.asset.version)

    LaunchedEffect(updates) { updates.refresh().join() }
    Column(
        modifier = Modifier.spec(id = "settings.versionUpdates", radius = DesignTokens.Layout.nowBarRadiusDp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp)) {
            Text("版本与更新", style = TextStyle(fontSize = DesignTokens.TypeSize.bodyLarge, fontWeight = FontWeight.SemiBold), color = palette.inkBright)
            BetaTag()
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier.clip(RoundedCornerShape(DesignTokens.Layout.space2xlDp)).clickable(enabled = !checking) { checking = true }
                    .padding(horizontal = DesignTokens.Layout.spaceLgDp, vertical = DesignTokens.Layout.spaceSmDp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp),
            ) {
                TfVectorIcon(icon = TfIcon.Refresh, tint = palette.ink2, size = DesignTokens.Layout.space2xlDp)
                Text(if (checking) "正在检查…" else "检查更新", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
            }
        }
        BetaNotice()

        val appBusy = transfer.phase != NativeUpdates.Phase.Idle
        VersionTile(
            label = "这台手机",
            version = "v${BuildConfig.VERSION_NAME}",
            status = when {
                newerApp || appBusy -> NativeUpdates.transferText(transfer).ifBlank {
                    "新版 ${status.asset.version} 到港" + if (status.asset.size > 0) " · ${NativeUpdates.mb(status.asset.size)}" else ""
                }
                else -> "已是最新"
            },
            attention = newerApp || appBusy,
            action = if ((newerApp || appBusy) && transfer.phase != NativeUpdates.Phase.Complete) {
                (if (transfer.phase == NativeUpdates.Phase.Ready) "立即安装" else "更新") to updates::open
            } else null,
        )

        val serverStatus = when {
            server.phase.isNotEmpty() -> when (server.phase) {
                "download" -> "正在下载" + if (server.total > 0) " ${NativeUpdates.mb(server.done)} / ${NativeUpdates.mb(server.total)}" else ""
                "check" -> "正在校验"
                else -> "正在重启服务端"
            }
            !server.newer -> if (server.current.isNotEmpty()) "已是最新" else "尚未连接"
            !canSettings -> "有新版本 ${server.latest}，请管理员更新"
            server.installable -> "可以升到 ${server.latest}"
            server.packaged -> "有新版本，在飞牛应用中心更新"
            server.image.isNotBlank() -> "有新版本，需要拉取新镜像"
            else -> "有新版本 ${server.latest}"
        }
        VersionTile(
            label = "服务端",
            version = (server.current.ifEmpty { fallbackServer }).let { if (it.isBlank()) "—" else "v" + it.trimStart('v') },
            status = serverStatus,
            attention = server.newer,
            action = when {
                !server.newer || !canSettings -> null
                server.installable -> "更新" to { confirm = true }
                server.image.isNotBlank() && !server.packaged -> "复制命令" to {
                    clipboard.setText(AnnotatedString("docker compose pull && docker compose up -d"))
                }
                else -> null
            },
        )

        if (notice.isNotBlank()) UpdateNote(notice)
        if (server.failed.isNotEmpty() && server.failed == server.latest) UpdateNote("新版本没能启动，已自动退回 ${server.current}")

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xlDp)) {
            if (server.notes.isNotBlank()) UpdateLink("看看新版本有什么", palette.stone) { notes = true }
            if (canSettings && onOpenLogs != null && (server.failed.isNotEmpty() || server.error.isNotEmpty())) {
                UpdateLink("查看运行日志", palette.ink2, onOpenLogs)
            }
            Spacer(Modifier.weight(1f))
            if (server.checkedAt > 0) {
                val minutes = ((System.currentTimeMillis() - server.checkedAt) / 60_000).coerceAtLeast(0)
                Text(if (minutes == 0L) "刚刚检查过" else "${minutes} 分钟前检查", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
            }
        }
    }
    LaunchedEffect(checking) {
        if (checking) {
            updates.refresh(checkRemote = true).join()
            checking = false
        }
    }
    if (notes) UpdateDialog("更新说明", { notes = false }) {
        NotesBox(server.notes, expanded = true)
        BetaNotice()
        UpdateButtons(primary = "知道了" to { notes = false })
    }
    if (confirm) UpdateDialog("更新服务端", { confirm = false }) {
        VersionJump(server.current, server.latest, "更新时音乐服务会中断约半分钟，音箱正在播放的会停一下。")
        if (server.notes.isNotEmpty()) NotesBox(server.notes, expanded = true)
        BetaNotice()
        UpdateButtons(
            secondary = "稍后" to { confirm = false },
            primary = "开始更新" to { confirm = false; updates.installServer() },
        )
    }
}

@Composable
internal fun AppUpdateSheetHost(app: TrackFerryApp, request: Int, required: Boolean) {
    val updates = app.nativeUpdates
    val status by updates.status.collectAsState()
    val transfer by updates.transfer.collectAsState()
    val me by app.currentMe.collectAsState()
    var openedRequest by remember { mutableStateOf(0) }
    var expanded by remember { mutableStateOf(false) }
    var editingProxy by remember(request) { mutableStateOf(false) }
    var proxy by remember(request) { mutableStateOf("") }
    var proxyMessage by remember(request) { mutableStateOf("") }
    var savingProxy by remember(request) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val palette = LocalPalette.current
    val target = transfer.version.ifEmpty { status.asset.version }
    if (request == 0 || request == openedRequest) return
    UpdateDialog(null, { openedRequest = request }) {
        VersionJump(
            from = BuildConfig.VERSION_NAME,
            to = if (transfer.phase == NativeUpdates.Phase.Complete) "" else target,
            caption = (if (status.asset.size > 0) "安装包 ${NativeUpdates.mb(status.asset.size)} · " else "") + "下载完再装，不打断播放",
        )
        if (status.server.notes.isNotBlank()) {
            NotesBox(status.server.notes, expanded = expanded, onToggle = { expanded = !expanded })
        }
        if (transfer.phase in setOf(NativeUpdates.Phase.Preparing, NativeUpdates.Phase.Download, NativeUpdates.Phase.Verify)) {
            if (transfer.total > 0) {
                val progress by animateFloatAsState((transfer.done.toDouble() / transfer.total).toFloat().coerceIn(0f, 1f), label = "update-progress")
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(DesignTokens.Layout.spaceXsDp).clip(CircleShape),
                    color = palette.stone, trackColor = palette.lineSoft, strokeCap = StrokeCap.Round,
                    gapSize = 0.dp, drawStopIndicator = {},
                )
            } else LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(DesignTokens.Layout.spaceXsDp).clip(CircleShape),
                color = palette.stone, trackColor = palette.lineSoft, strokeCap = StrokeCap.Round,
            )
        }
        Crossfade(targetState = transfer.phase, label = "update-phase") { phase ->
            if (phase == NativeUpdates.Phase.Complete) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp)) {
                    TfVectorIcon(icon = TfIcon.Check, tint = palette.ok, size = DesignTokens.Layout.space3xlDp)
                    Text(NativeUpdates.transferText(transfer), color = palette.ok, fontSize = DesignTokens.TypeSize.caption)
                }
            } else if (phase != NativeUpdates.Phase.Idle) {
                Text(NativeUpdates.transferText(transfer), color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
            }
        }
        if (transfer.phase == NativeUpdates.Phase.Failed && transfer.errorCode == "release_unreachable") {
            if (!me.canSettings) UpdateNote("连不上 GitHub，请管理员设置更新代理")
            else if (!editingProxy) {
                UpdateLink("连不上 GitHub？设置更新代理", palette.stone) {
                    editingProxy = true
                    scope.launch {
                        AdminApiHelper.requestJson(app, "GET", "/api/update").onSuccess {
                            if (proxy.isBlank()) proxy = it.optString("proxy")
                        }
                    }
                }
            } else {
                SubAddressField("更新代理（http、https 或 socks5）", proxy) { proxy = it }
                if (proxyMessage.isNotBlank()) UpdateNote(proxyMessage)
                UpdateButtons(primary = (if (savingProxy) "正在保存…" else "保存并重试") to {
                    if (!savingProxy) scope.launch {
                        savingProxy = true
                        AdminApiHelper.requestJson(app, "PUT", "/api/update/proxy", JSONObject().put("proxy", proxy.trim()))
                            .onSuccess { editingProxy = false; updates.start() }
                            .onFailure { proxyMessage = "代理设置未保存，请检查代理地址后重试" }
                        savingProxy = false
                    }
                })
            }
        }
        BetaNotice()
        Text(
            "更新会自动保存播放队列，装好后接着放。",
            color = palette.ink3, fontSize = DesignTokens.TypeSize.micro, lineHeight = DesignTokens.TypeSize.microLineHeight,
        )
        val primary: Pair<String, () -> Unit>? = when (transfer.phase) {
            NativeUpdates.Phase.Idle -> "开始更新" to updates::start
            NativeUpdates.Phase.Failed -> (if (transfer.message.contains("已保存进度")) "继续下载" else "重新下载") to updates::start
            NativeUpdates.Phase.Preparing, NativeUpdates.Phase.Download, NativeUpdates.Phase.Verify ->
                "后台下载" to { openedRequest = request }
            NativeUpdates.Phase.Ready -> "立即安装" to updates::install
            NativeUpdates.Phase.Permission -> "允许安装" to { updates.askPermission(context) }
            NativeUpdates.Phase.Complete, NativeUpdates.Phase.Installing -> null
        }
        UpdateButtons(secondary = (if (required) "返回" else "稍后") to { openedRequest = request }, primary = primary)
    }
}

/** 必须更新：整页挡住。一只鱼、一句大白话、两个出口。 */
@Composable
internal fun RequiredUpdatePage(app: TrackFerryApp) {
    val palette = LocalPalette.current
    Box(
        modifier = Modifier.fillMaxSize()
            .background(Brush.verticalGradient(0f to palette.waterTop, 0.62f to palette.bg, 1f to palette.bg)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.statusBarsPadding().navigationBarsPadding().padding(horizontal = DesignTokens.Layout.space6xlDp).widthIn(max = DesignTokens.Layout.updateGateMaxWidthDp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(DesignTokens.Layout.updateGateRingDp)) {
                Box(Modifier.fillMaxSize().padding(DesignTokens.Layout.hairlineDp).border(DesignTokens.Layout.hairlineDp, palette.line, CircleShape))
                Box(Modifier.size(DesignTokens.Layout.updateGateRingInnerDp).border(DesignTokens.Layout.hairlineDp, palette.stone.copy(alpha = 0.45f), CircleShape))
                Image(painter = painterResource(R.drawable.fish_mark), contentDescription = null, modifier = Modifier.size(DesignTokens.Layout.updateGateFishDp))
            }
            Spacer(Modifier.height(DesignTokens.Layout.space5xlDp))
            Text("渡船换新了", color = palette.inkBright, fontSize = DesignTokens.TypeSize.updateHero, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp)
            Spacer(Modifier.height(DesignTokens.Layout.spaceLgDp))
            Text(
                "这台服务端已经升级，旧版 App 接不上它了。更新一下就能继续听，歌单和播放记录都在服务端，不会丢。",
                color = palette.ink2, fontSize = DesignTokens.TypeSize.body, lineHeight = DesignTokens.TypeSize.bodyLineHeight,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(DesignTokens.Layout.space7xlDp))
            UpdatePrimaryButton("立即更新", Modifier.fillMaxWidth(), app.nativeUpdates::open)
            Spacer(Modifier.height(DesignTokens.Layout.spaceLgDp))
            UpdateSecondaryButton("换一个服务端", Modifier.fillMaxWidth()) { app.signOut(); app.updateServerConfig(ServerConfig()) }
            Spacer(Modifier.height(DesignTokens.Layout.space4xlDp))
            Text("原生客户端仍是 Beta，可能不稳定；碰到问题欢迎反馈", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
        }
    }
}

/** 首页右上角的新版本提醒：金点 + 一句话 + 一个动作，可以关掉（三天内不再提醒）。 */
@Composable
internal fun UpdateHomeReminder(app: TrackFerryApp, modifier: Modifier = Modifier) {
    val updates = app.nativeUpdates
    val status by updates.status.collectAsState()
    val transfer by updates.transfer.collectAsState()
    val me by app.currentMe.collectAsState()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("trackferry_updates", android.content.Context.MODE_PRIVATE) }
    val server = me.canSettings && status.server.newer
    val completed = !server && transfer.phase == NativeUpdates.Phase.Complete
    val version = if (server) status.server.latest else if (completed) transfer.version else status.asset.version
    val key = "hide_${if (server) "server" else if (completed) "complete" else "app"}_$version"
    var dismissed by remember(key) { mutableStateOf(prefs.getLong(key, 0) > System.currentTimeMillis()) }
    if (dismissed || version.isBlank() || (!server && !completed && !NativeUpdates.isNewer(version))) return
    var serverPrompt by remember { mutableStateOf(false) }
    val palette = LocalPalette.current
    LiquidGlassSurface(
        shape = RoundedCornerShape(DesignTokens.Layout.chipRadiusDp),
        elevation = DesignTokens.Glass.borderWidth,
        modifier = modifier.spec(id = "home.updateReminder", radius = DesignTokens.Layout.chipRadiusDp),
    ) {
        Row(
            modifier = Modifier.padding(start = DesignTokens.Layout.space2xlDp, end = DesignTokens.Layout.spaceXsDp, top = DesignTokens.Layout.spaceXsDp, bottom = DesignTokens.Layout.spaceXsDp),
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(DesignTokens.Layout.spaceLgDp)) {
                Box(Modifier.size(DesignTokens.Layout.spaceLgDp).background(palette.stone.copy(alpha = 0.3f), CircleShape))
                Box(Modifier.size(DesignTokens.Layout.spaceSmDp).background(if (completed) palette.ok else palette.stone, CircleShape))
            }
            Text(
                when {
                    completed -> "已更新到 $version"
                    server -> "服务端可以升到 $version"
                    else -> "新版 $version 到港了"
                },
                color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, maxLines = 1,
            )
            Box(
                modifier = Modifier.clip(CircleShape).background(palette.stone)
                    .clickable { if (server) serverPrompt = true else updates.open() }
                    .padding(horizontal = DesignTokens.Layout.space2xlDp, vertical = DesignTokens.Layout.spaceSmDp),
            ) {
                Text(if (server || completed) "查看" else "更新", color = palette.inkOnStone, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(DesignTokens.Layout.space7xlDp).clip(CircleShape).clickable {
                    dismissed = true
                    prefs.edit().putLong(key, System.currentTimeMillis() + 3L * 24 * 60 * 60 * 1000).apply()
                },
            ) {
                TfVectorIcon(icon = TfIcon.Close, tint = palette.ink3, size = DesignTokens.Layout.spaceXlDp)
            }
        }
    }
    if (serverPrompt) UpdateDialog("服务端更新", { serverPrompt = false }) { VersionUpdatesCard(app, me.canSettings, status.server.current) }
}

/** 更新相关弹窗的统一外壳；title 为空时由内容自己画头部（例如 VersionJump）。 */
@Composable
internal fun UpdateDialog(title: String?, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    // 和「更多」里其他弹窗一样：全屏 Dialog 里放液态玻璃抽屉，模糊、折射和下滑关闭都沿用同一套
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        GlassBottomSheet(visible = true, title = title.orEmpty(), onDismiss = onDismiss) {
            Column(
                modifier = Modifier.fillMaxWidth().spec(id = "appUpdate.dialog", radius = DesignTokens.Layout.nowBarRadiusDp)
                    .verticalScroll(rememberScrollState()).padding(bottom = DesignTokens.Layout.spaceMdDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space3xlDp),
            ) { content() }
        }
    }
}

/** Beta 提醒：版本卡和每个更新弹窗都放一份，说清楚「还不稳」以及出事怎么办。 */
@Composable
internal fun BetaNotice(modifier: Modifier = Modifier) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.space2xlDp)
    Row(
        modifier = modifier.fillMaxWidth().clip(shape).background(palette.stone.copy(alpha = 0.10f))
            .border(DesignTokens.Layout.hairlineDp, palette.stone.copy(alpha = 0.28f), shape).padding(horizontal = DesignTokens.Layout.space2xlDp, vertical = DesignTokens.Layout.spaceXlDp),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp),
    ) {
        BetaTag()
        Text(
            "这一版是 Beta：功能还在快速迭代，可能遇到闪退、播放中断或显示不对，不建议当作唯一的播放方式。" +
                "升级前请先备份服务端数据目录，碰到问题欢迎反馈，我们会尽快修。",
            color = palette.ink2, fontSize = DesignTokens.TypeSize.caption, lineHeight = DesignTokens.TypeSize.captionLineHeight,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun BetaTag() {
    val palette = LocalPalette.current
    Box(
        modifier = Modifier.border(DesignTokens.Layout.hairlineDp, palette.stone, RoundedCornerShape(DesignTokens.Layout.spaceSmDp)).padding(horizontal = DesignTokens.Layout.spaceSmDp, vertical = DesignTokens.Layout.hairlineDp),
    ) {
        Text("BETA", color = palette.stone, fontSize = DesignTokens.TypeSize.tag, fontWeight = FontWeight.Bold, letterSpacing = 0.08.em)
    }
}

/** 弹窗头部：鱼徽 + 「新版到港 · BETA」+ 大号「v旧 → v新」。 */
@Composable
private fun VersionJump(from: String, to: String, caption: String) {
    val palette = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xlDp)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(DesignTokens.Layout.updateBadgeDp).clip(RoundedCornerShape(DesignTokens.Layout.space3xlDp)).background(palette.waterTop),
        ) {
            Image(painter = painterResource(R.drawable.fish_mark), contentDescription = null, modifier = Modifier.size(DesignTokens.Layout.updateBadgeFishDp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xsDp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp)) {
                Text(if (to.isEmpty()) "TrackFerry" else "新版到港", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                BetaTag()
            }
            Text(
                buildAnnotatedString {
                    append("v" + from.trimStart('v'))
                    if (to.isNotEmpty()) {
                        withStyle(SpanStyle(color = palette.ink3, fontWeight = FontWeight.Normal)) { append("  →  ") }
                        withStyle(SpanStyle(color = palette.stone)) { append("v" + to.trimStart('v')) }
                    }
                },
                color = palette.inkBright, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp,
            )
            Text(caption, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro, lineHeight = DesignTokens.TypeSize.microLineHeight)
        }
    }
}

@Composable
private fun VersionTile(label: String, version: String, status: String, attention: Boolean, action: Pair<String, () -> Unit>?) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.gutterDp)
    Column(
        modifier = Modifier.fillMaxWidth().clip(shape)
            .background(if (attention) palette.stone.copy(alpha = 0.08f) else palette.elevated2)
            .border(DesignTokens.Glass.borderWidth, if (attention) palette.stone.copy(alpha = 0.5f) else palette.lineSoft, shape)
            .padding(horizontal = DesignTokens.Layout.space3xlDp, vertical = DesignTokens.Layout.space2xlDp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.hairlineDp)) {
                Text(label, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                Text(version, color = palette.inkBright, fontSize = DesignTokens.TypeSize.versionNumber, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp)
            }
            if (action != null) {
                Box(
                    modifier = Modifier.clip(CircleShape).background(palette.stone).clickable(onClick = action.second)
                        .padding(horizontal = DesignTokens.Layout.space3xlDp, vertical = DesignTokens.Layout.spaceSmDp),
                ) {
                    Text(action.first, color = palette.inkOnStone, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp)) {
            Box(Modifier.size(DesignTokens.Layout.spaceMdDp).background(if (attention) palette.stone else palette.ok, CircleShape))
            Text(status, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
        }
    }
}

@Composable
private fun NotesBox(source: String, expanded: Boolean, onToggle: (() -> Unit)? = null) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.space2xlDp)
    Column(
        modifier = Modifier.fillMaxWidth().clip(shape).background(palette.ink.copy(alpha = 0.05f))
            .border(DesignTokens.Glass.borderWidth, palette.lineSoft, shape).padding(horizontal = DesignTokens.Layout.space2xlDp, vertical = DesignTokens.Layout.spaceXlDp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp),
    ) {
        val summary = remember(source) { source.lineSequence().filter(String::isNotBlank).take(3).joinToString("\n") }
        UpdateMarkdown(if (expanded) source else summary)
        if (onToggle != null) UpdateLink(if (expanded) "收起" else "看完整更新说明", palette.stone, onToggle)
    }
}

@Composable
private fun UpdateButtons(primary: Pair<String, () -> Unit>?, secondary: Pair<String, () -> Unit>? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp)) {
        if (secondary != null) UpdateSecondaryButton(secondary.first, Modifier.weight(1f), secondary.second)
        if (primary != null) UpdatePrimaryButton(primary.first, Modifier.weight(1f), primary.second)
    }
}

@Composable
private fun UpdatePrimaryButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.heightIn(min = DesignTokens.Layout.chipHeightDp).clip(CircleShape)
            .background(palette.stone).clickable(onClick = onClick).padding(horizontal = DesignTokens.Layout.gutterDp),
    ) {
        Text(label, color = palette.inkOnStone, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun UpdateSecondaryButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.heightIn(min = DesignTokens.Layout.chipHeightDp).clip(CircleShape)
            .border(DesignTokens.Glass.borderWidth, palette.line, CircleShape)
            .clickable(onClick = onClick).padding(horizontal = DesignTokens.Layout.gutterDp),
    ) {
        Text(label, color = palette.ink2, fontSize = DesignTokens.TypeSize.body, maxLines = 1)
    }
}

@Composable
private fun UpdateLink(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text, color = color, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(DesignTokens.Layout.spaceMdDp)).clickable(onClick = onClick).padding(vertical = DesignTokens.Layout.spaceXsDp),
    )
}

@Composable
private fun UpdateNote(text: String) {
    Text(text, color = LocalPalette.current.ink2, fontSize = DesignTokens.TypeSize.caption, lineHeight = DesignTokens.TypeSize.captionLineHeight)
}

@Composable
private fun UpdateMarkdown(source: String) {
    val text = remember(source) {
        buildAnnotatedString {
            source.lineSequence().filter(String::isNotBlank).forEachIndexed { at, row ->
                if (at > 0) append('\n')
                val line = row.trim()
                val header = line.startsWith("#")
                val content = line.trimStart('#', ' ').replace(Regex("^[-*] "), "• ")
                content.split("**").forEachIndexed { index, part ->
                    if (header || index % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part) }
                    else append(part.replace("`", ""))
                }
            }
        }
    }
    Text(text, color = LocalPalette.current.ink2, fontSize = DesignTokens.TypeSize.caption, lineHeight = DesignTokens.TypeSize.bodyLineHeight)
}
