package com.trackferry.nativeapp.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.trackferry.nativeapp.network.AdminApiHelper
import com.trackferry.nativeapp.network.ClientApiService
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trackferry.nativeapp.R
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.rememberIosFlingBehavior
import com.trackferry.nativeapp.model.ChartBoard
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.stage.CoverArtwork

private data class ChartPlatformSpec(
    val key: String,
    val name: String,
    val drawableRes: Int,
    val playsDirectly: Boolean = true,
)

/**
 * 榜单页（1:1 复刻 `web/src/pages/Charts.tsx` + `web/src/app.css` `.bd-*` 移动端布局）：
 * 1. 顶部平台切换栏 `.bd-plats`（未选中图标灰度降透明、选中全彩高亮 + 平滑弹簧滑块）；
 * 2. 榜单 Tab `.bd-charts`（大号粗字 + 圆胶囊曲库命中数徽章 + 琥珀金 3dp 下划线）；
 * 3. 统计数字行 `.bd-stats`（在榜 / 曲库有 / 平台有）；
 * 4. 主操作行 `.bd-acts`（实心高对比「播放全榜 N 首 / 播放这 N 首」+ 描边「存成歌单」）；
 * 5. 更新时间与说明 `.bd-when`（含 QQ 音乐提示与存成歌单成功反馈）；
 * 6. 纯文字底划线过滤 Tab `.bd-filter`（「全榜」/「只看曲库有的」）+ 榜单歌曲行 `.bd-row`。
 */
@Composable
fun ChartsScreen(
    currentTrackId: String?,
    boardsProvider: (String) -> List<ChartBoard>,
    onPlayTrack: (Track) -> Unit,
    onEnqueueNext: (Track) -> Unit,
    onSearchTrack: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val app = LocalContext.current.applicationContext as? TrackFerryApp
    val libraryState = app?.repository?.library?.collectAsState()
    val libraryTrackIds = remember(libraryState?.value?.tracks) {
        libraryState?.value?.tracks?.map { it.id }?.toSet().orEmpty()
    }

    val platforms = remember {
        listOf(
            ChartPlatformSpec("netease", "网易云", R.drawable.src_netease, playsDirectly = true),
            ChartPlatformSpec("kuwo", "酷我", R.drawable.src_kuwo, playsDirectly = true),
            ChartPlatformSpec("kugou", "酷狗", R.drawable.src_kugou, playsDirectly = true),
            ChartPlatformSpec("qq", "QQ 音乐", R.drawable.src_qq, playsDirectly = false),
        )
    }
    val scope = rememberCoroutineScope()
    var selectedPlatformKey by remember { mutableStateOf(platforms.first().key) }
    var selectedBoardIdx by remember { mutableIntStateOf(0) }
    var onlyLibrary by remember { mutableStateOf(false) }
    var savedNotice by remember { mutableStateOf<String?>(null) }
    var loadingBoard by remember { mutableStateOf(false) }
    var boardError by remember { mutableStateOf<String?>(null) }

    // 正式模式下缓存服务端返回的各平台榜单列表与单榜详情，彻底解决正式模式 100% 空白
    val livePlatformBoards = remember { mutableStateMapOf<String, List<ChartBoard>>() }
    val liveBoardDetails = remember { mutableStateMapOf<String, ChartBoard>() }

    val activePlatform = platforms.firstOrNull { it.key == selectedPlatformKey } ?: platforms.first()
    val isLive = AdminApiHelper.rememberIsLive(app)

    LaunchedEffect(selectedPlatformKey, isLive) {
        if (!isLive || app == null) return@LaunchedEffect
        if (livePlatformBoards[selectedPlatformKey].isNullOrEmpty()) {
            loadingBoard = true
            boardError = null
            AdminApiHelper.requestJson(app, "GET", "/api/charts/$selectedPlatformKey")
                .onSuccess { obj ->
                    val arr = obj.optJSONArray("charts") ?: obj.optJSONArray("items")
                    val list = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val c = arr.optJSONObject(i) ?: continue
                                val cKey = c.optString("key").ifBlank { c.optString("id") }
                                val cName = c.optString("title").ifBlank { c.optString("name", cKey) }
                                val sumObj = c.optJSONObject("summary")
                                val summary = sumObj?.let { s ->
                                    com.trackferry.nativeapp.model.SyncedPlaylistSummary(
                                        total = s.optInt("total", c.optInt("trackCount", 0)),
                                        library = s.optInt("library", c.optInt("library", 0)),
                                        online = s.optInt("online", 0),
                                        byName = s.optInt("by_name", 0),
                                        missing = s.optInt("missing", 0),
                                    )
                                }
                                val syncedMs = c.optLong("synced_ms", 0L)
                                val updatedLbl = if (syncedMs > 0L) {
                                    val zdt = runCatching {
                                        java.time.Instant.ofEpochMilli(syncedMs).atZone(java.time.ZoneId.systemDefault())
                                    }.getOrNull()
                                    if (zdt != null) "%02d-%02d %02d:%02d".format(zdt.monthValue, zdt.dayOfMonth, zdt.hour, zdt.minute) else ""
                                } else ""
                                if (cKey.isNotBlank()) {
                                    add(
                                        ChartBoard(
                                            platform = activePlatform.name,
                                            boardName = cName,
                                            updatedLabel = updatedLbl,
                                            items = emptyList(),
                                            key = cKey,
                                            summary = summary,
                                        )
                                    )
                                }
                            }
                        }
                    }
                    if (list.isNotEmpty()) {
                        livePlatformBoards[selectedPlatformKey] = list
                    }
                }
                .onFailure { err ->
                    boardError = err.message ?: "获取榜单列表失败"
                }
            loadingBoard = false
        }
    }

    val boards = if (isLive) {
        livePlatformBoards[selectedPlatformKey].orEmpty().map { b ->
            liveBoardDetails["$selectedPlatformKey:${b.key}"] ?: b
        }
    } else {
        remember(activePlatform.name) { boardsProvider(activePlatform.name) }
    }
    val activeBoard = boards.getOrNull(selectedBoardIdx) ?: boards.firstOrNull()

    LaunchedEffect(selectedPlatformKey, activeBoard?.key, isLive) {
        if (!isLive || app == null) return@LaunchedEffect
        val key = activeBoard?.key.orEmpty()
        if (key.isBlank()) return@LaunchedEffect
        val cacheKey = "$selectedPlatformKey:$key"
        if (liveBoardDetails[cacheKey] != null) return@LaunchedEffect
        loadingBoard = true
        boardError = null
        val baseUrl = app.activeBaseUrl()
        val token = app.serverConfig.value.deviceToken
        val qualityKey = app.playbackStore.state.value.qualityTier.key
        app.apiService.getCharts(
            baseUrl = baseUrl,
            token = token,
            platform = selectedPlatformKey,
            chartKey = key,
            qualityKey = qualityKey,
        ).onSuccess { loaded ->
            loaded.firstOrNull()?.let { detail ->
                liveBoardDetails[cacheKey] = detail.copy(
                    platform = activePlatform.name,
                    boardName = activeBoard?.boardName?.ifBlank { detail.boardName } ?: detail.boardName,
                    key = key,
                )
            }
        }.onFailure { err ->
            boardError = err.message ?: "加载榜单曲目失败"
        }
        loadingBoard = false
    }

    val fling = rememberIosFlingBehavior()
    val actions = LocalTrackFerryActions.current
    val bottomClearance = contentBottomClearance(hasNowBar = currentTrackId != null, extra = DesignTokens.Layout.gutterDp)

    val totalCount = activeBoard?.summary?.total ?: activeBoard?.items?.size ?: 0
    val libraryHitCount = remember(activeBoard, libraryTrackIds) {
        activeBoard?.summary?.library
            ?: activeBoard?.items?.count { it.state == "library" || it.track.id in libraryTrackIds || it.track.sourceKey == "library" }
            ?: 0
    }
    val directOnlineCount = activeBoard?.summary?.let { (it.online - it.byName).coerceAtLeast(0) }
        ?: if (activePlatform.playsDirectly) (totalCount - libraryHitCount).coerceAtLeast(0) else 0
    val byNameCount = activeBoard?.summary?.byName
        ?: if (!activePlatform.playsDirectly) (totalCount - libraryHitCount).coerceAtLeast(0) else 0
    val missingCount = activeBoard?.summary?.missing ?: 0
    val visibleItems = remember(activeBoard, onlyLibrary, libraryTrackIds) {
        val all = activeBoard?.items.orEmpty()
        if (!onlyLibrary) all
        else all.filter {
            it.state != "missing" && (it.state == "library" || it.track.id in libraryTrackIds || it.track.sourceKey == "library")
        }
    }
    val dimIconFilter = remember {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.28f) })
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            flingBehavior = fling,
            contentPadding = PaddingValues(
                start = DesignTokens.Layout.gutterDp,
                end = DesignTokens.Layout.gutterDp,
                top = DesignTokens.Layout.gutterDp,
                bottom = bottomClearance,
            ),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            item(key = "charts_header") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // 1. 顶部平台切换栏 `.bd-plats`（高级浮雕凹槽 + 浅色纯白柔影/深色顶光液态玻璃滑块）
            val selectedPlatformIdx = platforms.indexOfFirst { it.key == activePlatform.key }.coerceAtLeast(0)
            val platBarShape = RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp)
            val platPillShape = RoundedCornerShape(DesignTokens.Layout.nowBarCoverRadiusDp)
            val trackBg = if (palette.isDark) Color.Black.copy(alpha = 0.24f) else palette.ink.copy(alpha = 0.065f)
            val thumbBrush = if (palette.isDark) {
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.11f)))
            } else {
                Brush.verticalGradient(listOf(Color.White, Color.White.copy(alpha = 0.94f)))
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DesignTokens.Layout.nowBarCoverSizeDp + DesignTokens.Layout.dockCapsulePaddingDp)
                    .clip(platBarShape)
                    .background(trackBg)
                    .border(
                        DesignTokens.Glass.borderWidth * 0.7f,
                        if (palette.isDark) Color.White.copy(alpha = 0.08f) else palette.ink.copy(alpha = 0.08f),
                        platBarShape,
                    ),
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(DesignTokens.Layout.dockCapsulePaddingDp),
                ) {
                    val segW = maxWidth / platforms.size.coerceAtLeast(1)
                    val sliderOffsetState = animateDpAsState(
                        targetValue = segW * selectedPlatformIdx,
                        animationSpec = spring(dampingRatio = 0.80f, stiffness = 460f),
                        label = "ChartPlatformSlider",
                    )
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(sliderOffsetState.value.roundToPx(), 0) }
                            .width(segW)
                            .fillMaxHeight()
                            .shadow(
                                elevation = if (palette.isDark) 4.dp else 3.dp,
                                shape = platPillShape,
                                ambientColor = Color.Black.copy(alpha = if (palette.isDark) 0.30f else 0.09f),
                                spotColor = Color.Black.copy(alpha = if (palette.isDark) 0.36f else 0.12f),
                            )
                            .clip(platPillShape)
                            .background(thumbBrush)
                            .border(
                                DesignTokens.Glass.borderWidth * 0.7f,
                                if (palette.isDark) Color.White.copy(alpha = 0.22f) else Color.White,
                                platPillShape,
                            ),
                    )
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        platforms.forEach { spec ->
                            val selected = spec.key == activePlatform.key
                            val labelColor by animateColorAsState(
                                targetValue = if (selected) palette.inkBright else palette.ink3,
                                animationSpec = tween(180),
                                label = "ChartPlatText",
                            )
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(platPillShape)
                                    .clickable {
                                        selectedPlatformKey = spec.key
                                        selectedBoardIdx = 0
                                        onlyLibrary = false
                                        savedNotice = null
                                    }
                                    .padding(horizontal = DesignTokens.Layout.dockCapsulePaddingDp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Image(
                                    painter = painterResource(id = spec.drawableRes),
                                    contentDescription = spec.name,
                                    contentScale = ContentScale.Crop,
                                    colorFilter = if (selected) null else dimIconFilter,
                                    alpha = if (selected) 1f else 0.68f,
                                    modifier = Modifier
                                        .size(DesignTokens.Layout.gutterDp)
                                        .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp)),
                                )
                                Spacer(Modifier.width(DesignTokens.Layout.sheetHandleHeightDp))
                                Text(
                                    text = spec.name,
                                    color = labelColor,
                                    fontSize = DesignTokens.TypeSize.caption,
                                    fontWeight = if (selected) FontWeight(560) else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Clip,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))

            // 2. 榜单 Tab `.bd-charts`（严格对齐 web/src/fit.ts：整行完整放下不溢出不截断，按榜单数量自适应字号）
            val boardTabFontSize = when {
                boards.size <= 2 -> 19.sp
                boards.size == 3 -> 17.sp
                boards.size == 4 -> 15.sp
                else -> 13.5.sp
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                boards.forEachIndexed { idx, board ->
                    val selected = idx == selectedBoardIdx
                    val hitCount = remember(board, libraryTrackIds) {
                        board.summary?.library
                            ?: board.items.count { it.state != "missing" && (it.state == "library" || it.track.id in libraryTrackIds || it.track.sourceKey == "library") }
                    }
                    val tabColor by animateColorAsState(
                        targetValue = if (selected) palette.inkBright else palette.ink.copy(alpha = 0.42f),
                        animationSpec = tween(200),
                        label = "ChartTabColor",
                    )
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                            .clickable {
                                selectedBoardIdx = idx
                                onlyLibrary = false
                                savedNotice = null
                            }
                            .padding(horizontal = DesignTokens.Layout.dockCapsulePaddingDp, vertical = DesignTokens.Layout.sheetHandleHeightDp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = board.boardName,
                                color = tabColor,
                                fontSize = boardTabFontSize,
                                fontWeight = FontWeight(650),
                                maxLines = 1,
                                softWrap = false,
                            )
                            if (hitCount > 0) {
                                Spacer(Modifier.width(DesignTokens.Layout.dockCapsulePaddingDp))
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(
                                            if (selected) palette.stone.copy(alpha = 0.18f)
                                            else palette.ink.copy(alpha = 0.10f),
                                        )
                                        .padding(horizontal = DesignTokens.Layout.sheetHandleHeightDp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = hitCount.toString(),
                                        color = if (selected) palette.stone else palette.ink2,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight(520),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                        val lineWidth by animateDpAsState(
                            targetValue = if (selected) DesignTokens.Layout.nowBarCoverSizeDp else DesignTokens.Layout.dockCapsulePaddingDp * 0,
                            animationSpec = spring(dampingRatio = 0.80f, stiffness = 440f),
                            label = "ChartTabUnderline",
                        )
                        Box(
                            modifier = Modifier
                                .width(lineWidth)
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(palette.stone),
                        )
                    }
                }
            }

            if (activeBoard != null) {
                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))

                // 3. 统计数字行 `.bd-stats`（大数字 20sp 在上，标签 12sp 在下）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.chipRadiusDp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BoardStatItem(label = "在榜", value = totalCount.toString(), valueColor = palette.ink2)
                    BoardStatItem(label = "曲库有", value = libraryHitCount.toString(), valueColor = palette.stone)
                    if (directOnlineCount > 0) {
                        BoardStatItem(label = "平台有", value = directOnlineCount.toString(), valueColor = palette.ink2)
                    }
                    if (byNameCount > 0) {
                        BoardStatItem(label = "按歌名找", value = byNameCount.toString(), valueColor = palette.ink2)
                    }
                    if (missingCount > 0) {
                        BoardStatItem(label = "放不了", value = missingCount.toString(), valueColor = palette.ink3)
                    }
                }

                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))

                // 4. 主操作按钮行 `.bd-acts`（严格对齐 app.css .btn border-radius: 6px 圆角方块）
                val btnShape = RoundedCornerShape(6.dp)
                val playableVisible = remember(visibleItems) {
                    visibleItems.filterNot { it.state == "missing" || it.track.sourceKey == "missing" }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val playLabel = if (onlyLibrary) "播放这 ${playableVisible.size} 首" else "播放全榜 ${playableVisible.size} 首"
                    Row(
                        modifier = Modifier
                            .heightIn(min = DesignTokens.Layout.nowBarCoverSizeDp)
                            .clip(btnShape)
                            .background(palette.ink)
                            .clickable(enabled = playableVisible.isNotEmpty()) {
                                val tracks = playableVisible.map { it.track }
                                if (tracks.isNotEmpty()) {
                                    app?.playbackController?.playQueue(tracks, 0) ?: onPlayTrack(tracks.first())
                                }
                            }
                            .padding(horizontal = DesignTokens.Layout.gutterDp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TfVectorIcon(
                            icon = TfIcon.Play,
                            tint = palette.bg,
                            size = DesignTokens.Layout.dockBottomMarginDp,
                        )
                        Spacer(Modifier.width(DesignTokens.Layout.sheetHandleHeightDp))
                        Text(
                            text = playLabel,
                            color = palette.bg,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .heightIn(min = DesignTokens.Layout.nowBarCoverSizeDp)
                            .clip(btnShape)
                            .border(DesignTokens.Glass.borderWidth, palette.ink.copy(alpha = 0.22f), btnShape)
                            .clickable {
                                if (isLive && app != null && activeBoard.key.isNotBlank()) {
                                    savedNotice = "正在保存为歌单…"
                                    scope.launch {
                                        AdminApiHelper.requestJson(app, "POST", "/api/charts/$selectedPlatformKey/${activeBoard.key}/save")
                                            .onSuccess { res ->
                                                val listObj = res.optJSONObject("list") ?: res
                                                val savedName = listObj.optString("name").ifBlank { "${activeBoard.platform}·${activeBoard.boardName}" }
                                                val added = res.optInt("added", activeBoard.items.size)
                                                savedNotice = "存好了：歌单“$savedName”，$added 首"
                                                app.networkRepository.syncLibrary()
                                            }
                                            .onFailure { err ->
                                                savedNotice = err.message ?: "保存歌单失败"
                                            }
                                    }
                                } else {
                                    val repo = app?.repository
                                    if (repo != null && app.switchingRepository.isSandboxMode()) {
                                        val plName = "${activeBoard.platform}·${activeBoard.boardName}"
                                        scope.launch {
                                            val created = repo.createPlaylist(plName, "")
                                            activeBoard.items.forEach { repo.addTrackToPlaylist(created.id, it.track.id) }
                                            savedNotice = "存好了：歌单“${created.name}”，${activeBoard.items.size} 首"
                                        }
                                    } else savedNotice = "未能连接榜单，无法保存"
                                }
                            }
                            .padding(horizontal = DesignTokens.Layout.gutterDp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "存成歌单",
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))

                // 5. 更新时间与平台说明 `.bd-when`
                Text(
                    text = "${activeBoard.platform} · ${activeBoard.updatedLabel}",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.micro,
                )
                if (!activePlatform.playsDirectly) {
                    Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                    Text(
                        text = "QQ 音乐的歌这里放不了：曲库没有的，按歌名到开着的平台上找。",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.micro,
                    )
                }

                if (loadingBoard && activeBoard.items.isEmpty() && boardError.isNullOrBlank()) {
                    LoadingState(title = "正在读取榜单…")
                } else if (!savedNotice.isNullOrBlank() || !boardError.isNullOrBlank() || loadingBoard) {
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    val noticeText = when {
                        !boardError.isNullOrBlank() -> boardError.orEmpty()
                        else -> savedNotice.orEmpty()
                    }
                    if (noticeText.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                .background(palette.stone.copy(alpha = 0.14f))
                                .border(
                                    DesignTokens.Glass.borderWidth * 0.7f,
                                    palette.stone.copy(alpha = 0.35f),
                                    RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp),
                                )
                                .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = noticeText,
                                color = if (!boardError.isNullOrBlank()) palette.bad else palette.stoneSoft,
                                fontSize = DesignTokens.TypeSize.micro,
                                modifier = Modifier.weight(1f),
                            )
                            TfVectorIcon(
                                icon = TfIcon.Close,
                                tint = palette.ink3,
                                size = DesignTokens.Layout.dockBottomMarginDp,
                                modifier = Modifier.clickable {
                                    savedNotice = null
                                    boardError = null
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))

                // 6. 纯文字底划线过滤 Tab `.bd-filter`（「全榜」/「只看曲库有的」）
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.chipRadiusDp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChartUnderlineFilterTab(
                        label = "全榜",
                        selected = !onlyLibrary,
                        onClick = { onlyLibrary = false },
                    )
                    ChartUnderlineFilterTab(
                        label = "只看曲库有的",
                        selected = onlyLibrary,
                        onClick = { onlyLibrary = true },
                    )
                }

                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))

                // `.bd-list` 顶部分割线
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Glass.borderWidth * 0.7f)
                        .background(palette.line),
                )
            }
                }
            }

            if (activeBoard != null) {
                if (visibleItems.isEmpty()) {
                    item(key = "charts_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = DesignTokens.Layout.dockHeightDp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (onlyLibrary) "这张榜上的歌，曲库里一首都还没有。" else "没有。",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.body,
                            )
                        }
                    }
                } else {
                    keyedItemsIndexed(
                        items = visibleItems,
                        key = { _, it -> "${activeBoard.platform}_${activeBoard.boardName}_${it.rank}" },
                        contentType = { _, _ -> "chart_row" },
                    ) { idx, item ->
                                val isPlaying = item.track.id == currentTrackId
                                val isMissing = item.state == "missing" || item.track.sourceKey == "missing"
                                val inLibrary = !isMissing && (item.state == "library" || item.track.id in libraryTrackIds || item.track.sourceKey == "library")
                                val rankText = item.rank.toString().padStart(2, '0')
                                val rankColor = when {
                                    isMissing -> palette.ink3.copy(alpha = 0.55f)
                                    inLibrary -> palette.stone
                                    item.rank <= 3 -> palette.inkBright
                                    else -> palette.ink3
                                }
                                val titleSize = when (item.rank) {
                                    1 -> 19.sp
                                    2, 3 -> 17.sp
                                    else -> 16.sp
                                }
                                val titleWeight = when (item.rank) {
                                    1 -> FontWeight(700)
                                    2 -> FontWeight(680)
                                    3 -> FontWeight(660)
                                    else -> FontWeight(560)
                                }

                                Column(modifier = Modifier.fillMaxWidth().alpha(if (isMissing) 0.50f else 1f)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = !isMissing) {
                                                val playable = visibleItems.filterNot { it.state == "missing" || it.track.sourceKey == "missing" }.map { it.track }
                                                val targetIdx = playable.indexOfFirst { it.id == item.track.id }.coerceAtLeast(0)
                                                if (playable.isNotEmpty()) {
                                                    app?.playbackController?.playQueue(playable, targetIdx) ?: onPlayTrack(item.track)
                                                }
                                            }
                                            .padding(vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = rankText,
                                            color = rankColor,
                                            fontSize = DesignTokens.TypeSize.caption,
                                            fontWeight = if (item.rank <= 3 || inLibrary) FontWeight.SemiBold else FontWeight.Normal,
                                            modifier = Modifier.width(26.dp),
                                        )
                                        Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                                        Box(contentAlignment = Alignment.Center) {
                                            CoverArtwork(
                                                artwork = item.track.artwork,
                                                size = DesignTokens.Layout.chipHeightDp,
                                                cornerRadius = DesignTokens.Layout.dockCapsulePaddingDp,
                                                coverUrl = item.track.coverUrl,
                                            )
                                            if (isPlaying) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(DesignTokens.Layout.chipHeightDp)
                                                        .clip(RoundedCornerShape(DesignTokens.Layout.dockCapsulePaddingDp))
                                                        .background(Color.Black.copy(alpha = 0.44f)),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    PlayingEqBars(color = Color.White, barWidth = 2.5.dp, maxHeight = 14.dp)
                                                }
                                            }
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.track.title,
                                                color = if (isPlaying) palette.stone else palette.inkBright,
                                                fontSize = titleSize,
                                                fontWeight = titleWeight,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = item.track.artist.ifBlank { "没有歌手信息" },
                                                color = palette.ink3,
                                                fontSize = DesignTokens.TypeSize.caption,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                                        // 移动端来源状态：曲库琥珀金胶囊、缺歌展示「去搜」/「放不了」、在线歌留平台小图标
                                        if (isMissing) {
                                            val searchText = listOf(item.track.title, item.track.artist).filter { it.isNotBlank() }.joinToString(" ")
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(palette.ink.copy(alpha = 0.08f))
                                                    .then(
                                                        if (onSearchTrack != null && searchText.isNotBlank()) {
                                                            Modifier.clickable { onSearchTrack(searchText) }
                                                        } else Modifier,
                                                    )
                                                    .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp / 2),
                                            ) {
                                                Text(
                                                    text = if (onSearchTrack != null) "去搜" else (item.why?.take(8) ?: "放不了"),
                                                    color = palette.ink2,
                                                    fontSize = DesignTokens.TypeSize.micro,
                                                )
                                            }
                                        } else if (inLibrary) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(palette.stone.copy(alpha = 0.12f))
                                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    text = "曲库",
                                                    color = palette.stone,
                                                    fontSize = DesignTokens.TypeSize.micro,
                                                    fontWeight = FontWeight(560),
                                                )
                                            }
                                        } else {
                                            PlatformDrawableIcon(
                                                platformKeyOrName = item.track.sourceKey.ifBlank { activeBoard.platform },
                                                origin = item.track.origin.ifBlank { null },
                                                size = 16.dp,
                                            )
                                        }
                                        Spacer(Modifier.width(DesignTokens.Layout.dockCapsulePaddingDp))
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .clickable(enabled = !isMissing) {
                                                    actions?.openTrackMenu(item.track) ?: onEnqueueNext(item.track)
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (!isMissing) {
                                                TfVectorIcon(icon = TfIcon.MoreDots, tint = palette.ink2, size = DesignTokens.Layout.gutterDp)
                                            }
                                        }
                                    }
                                    if (idx < visibleItems.lastIndex) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(0.5.dp)
                                                .background(palette.ink.copy(alpha = 0.07f)),
                                        )
                                    }
                                }
                            }
                }
            }
        }
    }
}

@Composable
private fun BoardStatItem(
    label: String,
    value: String,
    valueColor: Color,
) {
    val palette = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = value,
            color = valueColor,
            fontSize = 20.sp,
            fontWeight = FontWeight(650),
        )
        Text(
            text = label,
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.micro,
        )
    }
}

@Composable
private fun ChartUnderlineFilterTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val textColor by animateColorAsState(
        targetValue = if (selected) palette.inkBright else palette.ink3,
        animationSpec = tween(180),
        label = "BoardFilterText",
    )
    val underlineWidth by animateDpAsState(
        targetValue = if (selected) 28.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 460f),
        label = "BoardFilterLine",
    )
    Column(
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = DesignTokens.TypeSize.body,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .width(underlineWidth)
                .height(2.dp)
                .clip(CircleShape)
                .background(palette.stone),
        )
    }
}
