package com.trackferry.nativeapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.SvgPathIcon
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.ThemePreset
import com.trackferry.nativeapp.design.rememberIosFlingBehavior
import com.trackferry.nativeapp.design.spec
import com.trackferry.nativeapp.model.DiscoveredServer
import com.trackferry.nativeapp.model.PerformanceTier
import com.trackferry.nativeapp.model.RouteStatus
import com.trackferry.nativeapp.model.SandboxSimulationState
import com.trackferry.nativeapp.model.ServerConfig

enum class MoreSubPage {
    Speakers,
    TV,
    Say,
    Flow,
    Settings,
    Diagnostics,
    About,
}

private data class MoreRowSpec(
    val page: MoreSubPage? = null,
    val label: String,
    val note: String,
    val iconPath: String,
    val listen: SheetRoute? = null,
)

private val listeningRows = listOf(
    MoreRowSpec(label = "最近播放", note = "在这台设备上听过的歌", iconPath = "M12 7v5l4 2M4 9a8 8 0 1 1 0 6M4 4v5h5", listen = SheetRoute.History),
    MoreRowSpec(label = "播放设置", note = "睡眠定时、歌词大小", iconPath = "M4 6h7m5 0h4M4 18h4m5 0h7M16 6a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0M13 18a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0", listen = SheetRoute.PlayerSettings),
    MoreRowSpec(label = "音质与音效", note = "播放音质、均衡器", iconPath = "M4 9v6M8 5v14M12 2v20M16 6v12M20 10v4", listen = SheetRoute.Sound),
    MoreRowSpec(label = "我的下载", note = "已下载的歌曲", iconPath = "M12 3v11m-4-4 4 4 4-4M4 16v4h16v-4", listen = SheetRoute.Downloads),
    MoreRowSpec(label = "我的账号", note = "个人资料、登录设备", iconPath = "M16 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0M4 21a8 6 0 0 1 16 0", listen = SheetRoute.Account),
    MoreRowSpec(label = "关于", note = "TrackFerry", iconPath = "M12 11v6M12 7v.5M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0", page = MoreSubPage.About),
)

private val moreRows = listOf(
    MoreRowSpec(
        page = MoreSubPage.Speakers,
        label = "音箱",
        note = "接管、音量、压住小爱的方式",
        iconPath = "M7 3.5h10a2 2 0 0 1 2 2v13a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-13a2 2 0 0 1 2-2zM12 10.5a3.4 3.4 0 1 1 0 6.8 3.4 3.4 0 0 1 0-6.8zM12 7h.01",
    ),
    MoreRowSpec(
        page = MoreSubPage.TV,
        label = "电视和投放",
        note = "配对电视，投放到 DLNA、Chromecast",
        iconPath = "M3 4h18v13H3zM12 17v4m-4 0h8",
    ),
    MoreRowSpec(
        page = MoreSubPage.Say,
        label = "怎么说",
        note = "能听懂的口令",
        iconPath = "M4 5.5h16v11h-9l-4.5 3.6v-3.6H4zM8.5 11h.01M12 11h.01M15.5 11h.01",
    ),
    MoreRowSpec(
        page = MoreSubPage.Flow,
        label = "流转",
        note = "每一次点歌怎么走的",
        iconPath = "M4 7h7c3 0 3 10 6 10h3M4 17h5M16 7h4M17.5 4.5 20 7l-2.5 2.5M17.5 14.5 20 17l-2.5 2.5",
    ),
    MoreRowSpec(
        page = MoreSubPage.Settings,
        label = "设置",
        note = "账号、曲库、音源、更新",
        iconPath = "M4 7h9M18 7h2M4 17h2M11 17h9M15.5 4.6a2.4 2.4 0 1 1 0 4.8 2.4 2.4 0 0 1 0-4.8zM8.5 14.6a2.4 2.4 0 1 1 0 4.8 2.4 2.4 0 0 1 0-4.8z",
    ),
)

private const val SUN_ICON_PATH =
    "M12 7.5a4.5 4.5 0 1 1 0 9 4.5 4.5 0 0 1 0-9zM12 2.5v2M12 19.5v2M4.5 12h-2M21.5 12h-2M5.6 5.6l1.4 1.4M17 17l1.4 1.4M18.4 5.6 17 7M7 17l-1.4 1.4"
private const val MOON_ICON_PATH =
    "M20.2 14.2A8.2 8.2 0 0 1 9.8 3.8a8.2 8.2 0 1 0 10.4 10.4z"
private const val SYSTEM_THEME_ICON_PATH =
    "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Zm0 2v14a7 7 0 0 1 0-14Z"

@Composable
fun MoreScreen(
    themePreset: ThemePreset,
    themeMode: String = "system",
    performanceTier: PerformanceTier,
    serverConfig: ServerConfig,
    routeStatus: RouteStatus,
    discoveredServers: List<DiscoveredServer>,
    simulation: SandboxSimulationState,
    cacheUsedMb: Int,
    onSelectTheme: (ThemePreset) -> Unit,
    onSelectPerformanceTier: (PerformanceTier) -> Unit,
    onUpdateServerConfig: (ServerConfig) -> Unit,
    onRunRouteProbe: () -> Unit,
    onStartDiscovery: () -> Unit,
    onOpenEqSheet: () -> Unit,
    onOpenQualitySheet: () -> Unit,
    onUpdateSimulation: ((SandboxSimulationState) -> SandboxSimulationState) -> Unit,
    localPlayerMode: Boolean = false,
    pendingSubPage: MoreSubPage? = null,
    onConsumePendingSubPage: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var activeSubPage by remember { mutableStateOf<MoreSubPage?>(null) }
    LaunchedEffect(activeSubPage) { activeSubPage?.let { com.trackferry.nativeapp.core.DiagLog.i("页面", "更多 · ${it.name}") } }
    androidx.compose.runtime.LaunchedEffect(pendingSubPage) {
        if (pendingSubPage != null) {
            activeSubPage = pendingSubPage
            onConsumePendingSubPage()
        }
    }
    val actions = LocalTrackFerryActions.current
    BackHandler(enabled = LocalTabActive.current && activeSubPage != null) {
        activeSubPage = null
    }

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = activeSubPage,
            transitionSpec = {
                // 透明玻璃页叠在共享水纹背景上，不能同时淡入淡出重叠，否则两页文字会叠出残影。
                // 先让退出页快速淡出完毕，再让目标页轻滑淡入，任意一帧两页都不会重叠。
                val exitMs = 75
                val enterMs = 165
                if (targetState != null) {
                    (slideInHorizontally(
                        animationSpec = tween(enterMs, delayMillis = exitMs, easing = FastOutSlowInEasing),
                        initialOffsetX = { (it * 0.08f).toInt() },
                    ) + fadeIn(tween(enterMs, delayMillis = exitMs, easing = FastOutSlowInEasing))) togetherWith
                        (slideOutHorizontally(
                            animationSpec = tween(exitMs, easing = FastOutSlowInEasing),
                            targetOffsetX = { -(it * 0.04f).toInt() },
                        ) + fadeOut(tween(exitMs)))
                } else {
                    (slideInHorizontally(
                        animationSpec = tween(enterMs, delayMillis = exitMs, easing = FastOutSlowInEasing),
                        initialOffsetX = { -(it * 0.06f).toInt() },
                    ) + fadeIn(tween(enterMs, delayMillis = exitMs, easing = FastOutSlowInEasing))) togetherWith
                        (slideOutHorizontally(
                            animationSpec = tween(exitMs, easing = FastOutSlowInEasing),
                            targetOffsetX = { (it * 0.08f).toInt() },
                        ) + fadeOut(tween(exitMs)))
                }
            },
            label = "MoreSubPageTransition",
        ) { page ->
            when (page) {
                null -> MoreHomeContent(
                        themePreset = themePreset,
                        themeMode = themeMode,
                        onOpenThemeSheet = { actions?.openThemeSheet() },
                        onOpenSubPage = { activeSubPage = it },
                        onListen = if (localPlayerMode) actions?.openPlayerPanel else null,
                    )

                MoreSubPage.Speakers -> SpeakersAlarmsPage(
                    onBack = { activeSubPage = null },
                )

                MoreSubPage.TV -> TVSubPage(
                    onBack = { activeSubPage = null },
                )

                MoreSubPage.Say -> SaySubPage(
                    onBack = { activeSubPage = null },
                )

                MoreSubPage.Flow -> FlowSubPage(
                    onBack = { activeSubPage = null },
                )

                MoreSubPage.Diagnostics -> DiagnosticsSubPage(
                    onBack = { activeSubPage = null },
                )

                MoreSubPage.About -> ListeningAbout { activeSubPage = null }
                MoreSubPage.Settings -> SettingsSubPage(
                    performanceTier = performanceTier,
                    serverConfig = serverConfig,
                    routeStatus = routeStatus,
                    discoveredServers = discoveredServers,
                    simulation = simulation,
                    cacheUsedMb = cacheUsedMb,
                    onSelectPerformanceTier = onSelectPerformanceTier,
                    onUpdateServerConfig = onUpdateServerConfig,
                    onRunRouteProbe = onRunRouteProbe,
                    onStartDiscovery = onStartDiscovery,
                    onOpenEqSheet = onOpenEqSheet,
                    onOpenQualitySheet = onOpenQualitySheet,
                    onUpdateSimulation = onUpdateSimulation,
                    onBack = { activeSubPage = null },
                )
            }
        }
    }
}

@Composable
internal fun MoreHomeContent(
    themePreset: ThemePreset,
    themeMode: String = "system",
    onOpenThemeSheet: () -> Unit,
    onOpenSubPage: (MoreSubPage) -> Unit,
    onListen: ((SheetRoute) -> Unit)? = null,
) {
    val rows = if (onListen == null) moreRows else listeningRows
    val palette = LocalPalette.current
    val fling = rememberIosFlingBehavior()
    val bottomClearance = contentBottomClearance(hasNowBar = true)
    val titleStyle = TextStyle(
        fontSize = DesignTokens.TypeSize.displayLarge,
        lineHeight = 41.sp,
        fontWeight = FontWeight.SemiBold,
    )

    LazyColumn(
        flingBehavior = fling,
        contentPadding = PaddingValues(
            start = DesignTokens.Layout.gutterDp,
            end = DesignTokens.Layout.gutterDp,
            top = 42.dp,
            bottom = bottomClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        // 顶栏：左大字「更多」+ 右侧外观胶囊按钮 ThemePillButton
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(41.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    modifier = Modifier
                        .height(41.dp)
                        .spec(id = "more.title", font = titleStyle),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "更多",
                        color = palette.inkBright,
                        style = titleStyle,
                    )
                }
                ThemePillButton(
                    themePreset = themePreset,
                    themeMode = themeMode,
                    onClick = onOpenThemeSheet,
                )
            }
        }

        // 极简圆角列表卡片：仅 5 项（与 More.tsx 一字不差）
        item {
            val groupRadius = DesignTokens.Layout.chipRadiusDp
            LiquidGlassSurface(
                shape = RoundedCornerShape(groupRadius),
                elevation = DesignTokens.Layout.dockCapsulePaddingDp * 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .spec(id = "more.group", radius = groupRadius),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    rows.forEachIndexed { idx, row ->
                        val rowHeight = if (idx < rows.lastIndex) 71.5.dp else 72.dp
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rowHeight)
                                .then(if (row.listen == SheetRoute.PlayerSettings) Modifier.spec("listen.more.settings",
                                    padLeft = DesignTokens.Layout.gutterDp, padRight = DesignTokens.Layout.gutterDp) else Modifier)
                                .clickable { row.page?.let(onOpenSubPage) ?: row.listen?.let { onListen?.invoke(it) } }
                                .padding(horizontal = DesignTokens.Layout.gutterDp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SvgPathIcon(
                                pathData = row.iconPath,
                                tint = palette.ink,
                                size = DesignTokens.Layout.controlSecondaryIconDp,
                                strokeWidthDp = 1.65.dp,
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = row.label,
                                    color = palette.inkBright,
                                    fontSize = DesignTokens.TypeSize.body,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = row.note,
                                    color = palette.ink2,
                                    fontSize = DesignTokens.TypeSize.caption,
                                )
                            }
                            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                            TfVectorIcon(
                                icon = TfIcon.ChevronRight,
                                tint = palette.ink3,
                                size = 15.dp,
                            )
                        }
                        if (idx < rows.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 58.dp, end = DesignTokens.Layout.gutterDp)
                                    .height(0.5.dp)
                                    .background(palette.lineSoft),
                            )
                        }
                    }
                }
            }
        }

        // 列表下方一行小字入口：诊断日志（列表本身与网页保持一致）
        if (onListen == null) item {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "诊断日志 · 闪退和报错记录",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.caption,
                    modifier = Modifier
                        .clip(RoundedCornerShape(DesignTokens.Layout.spaceLgDp))
                        .clickable { onOpenSubPage(MoreSubPage.Diagnostics) }
                        .padding(horizontal = DesignTokens.Layout.spaceXlDp, vertical = DesignTokens.Layout.spaceMdDp),
                )
            }
        }
    }
}

/**
 * PWA 原版外观胶囊按钮：日/月图标 + 当前主题名（如 `夜渡深青`），垂直居中。
 */
@Composable
private fun ThemePillButton(
    themePreset: ThemePreset,
    themeMode: String = "system",
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val pillRadius = DesignTokens.Layout.gutterDp
    val pillStyle = TextStyle(
        fontSize = DesignTokens.TypeSize.caption,
        fontWeight = FontWeight(520),
    )
    LiquidGlassSurface(
        shape = RoundedCornerShape(pillRadius),
        elevation = DesignTokens.Layout.dockCapsulePaddingDp,
        modifier = Modifier
            .height(36.dp)
            .widthIn(min = 100.dp)
            .spec(
                id = "more.themePill",
                radius = pillRadius,
                font = pillStyle,
                padLeft = 11.dp,
                padRight = 13.dp,
            )
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(start = 11.dp, end = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            SvgPathIcon(
                pathData = when (themeMode) {
                    "system" -> SYSTEM_THEME_ICON_PATH
                    "light" -> SUN_ICON_PATH
                    else -> MOON_ICON_PATH
                },
                tint = palette.stone,
                size = 16.dp,
                strokeWidthDp = 1.7.dp,
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = themePreset.label,
                color = palette.inkBright,
                style = pillStyle,
            )
        }
    }
}
