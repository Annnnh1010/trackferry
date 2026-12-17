package com.trackferry.nativeapp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import com.trackferry.nativeapp.design.TfSwitch
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.data.NetworkRepository
import com.trackferry.nativeapp.network.AdminApiHelper
import com.trackferry.nativeapp.network.ClientApiService
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import com.trackferry.nativeapp.core.PinyinSearch
import com.trackferry.nativeapp.core.SourceCatalog
import com.trackferry.nativeapp.core.TitleOrder
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.GlassBottomSheet
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.rememberIosFlingBehavior
import com.trackferry.nativeapp.model.Album
import com.trackferry.nativeapp.model.Artist
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.model.CatalogSort
import com.trackferry.nativeapp.model.LibrarySnapshot
import com.trackferry.nativeapp.model.NeteaseAccountPlaylist
import com.trackferry.nativeapp.model.NeteasePlaylist
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.Playlist
import com.trackferry.nativeapp.model.SyncedPlaylistEntry
import com.trackferry.nativeapp.model.SyncedPlaylistSummary
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.stage.CoverArtwork
import com.trackferry.nativeapp.stage.formatDuration

internal enum class PwaBtnKind { Default, Primary, Quiet, Danger }

/**
 * 1:1 复刻 PWA `.back`（`app.css:508` + `library-catalog.css:36-43`）：
 * 纯返回箭头 + 文字，无背景、无边框、无胶囊。
 */
@Composable
internal fun LibraryBackLink(
    label: String,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier
            .heightIn(min = DesignTokens.Layout.chipHeightDp)
            .clickable(onClick = onClick)
            .padding(end = DesignTokens.Layout.playerCoverRadiusDp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
    ) {
        TfVectorIcon(icon = TfIcon.Back, tint = palette.ink2, size = DesignTokens.Layout.gutterDp)
        Text(
            text = label,
            color = palette.ink2,
            fontSize = DesignTokens.TypeSize.body,
            fontWeight = FontWeight(520),
        )
    }
}

/**
 * 1:1 复刻 PWA `.btn` / `.btn-primary` / `.btn-quiet` / `.btn-danger` / `.btn-small`（`app.css:403-407`）：
 * 圆角固定 6dp，`.btn-quiet` 完全无背景，`.btn` 使用柔和底色而非硬反黑/白。
 */
@Composable
internal fun PwaButton(
    text: String,
    onClick: () -> Unit,
    kind: PwaBtnKind = PwaBtnKind.Default,
    small: Boolean = false,
    enabled: Boolean = true,
    icon: TfIcon? = null,
) {
    val palette = LocalPalette.current
    val radius = DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2
    val shape = RoundedCornerShape(radius)
    val bg = when (kind) {
        PwaBtnKind.Primary -> palette.stone
        PwaBtnKind.Danger -> palette.heart
        PwaBtnKind.Quiet -> Color.Transparent
        PwaBtnKind.Default -> palette.ink.copy(alpha = if (palette.isDark) 0.11f else 0.08f)
    }
    val fg = when (kind) {
        PwaBtnKind.Primary -> palette.inkOnStone
        PwaBtnKind.Danger -> Color.White
        PwaBtnKind.Quiet -> palette.ink2
        PwaBtnKind.Default -> palette.inkBright
    }
    val minH = if (small) DesignTokens.Layout.sheetHandleWidthDp else DesignTokens.Layout.chipHeightDp
    val hPad = if (kind == PwaBtnKind.Quiet) DesignTokens.Layout.dockBottomMarginDp else DesignTokens.Layout.gutterDp
    Row(
        modifier = Modifier
            .heightIn(min = minH)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(shape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = hPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
    ) {
        if (icon != null) {
            TfVectorIcon(icon = icon, tint = fg, size = DesignTokens.Layout.dockBottomMarginDp)
        }
        Text(
            text = text,
            color = fg,
            fontSize = if (small) DesignTokens.TypeSize.caption else DesignTokens.TypeSize.body,
            fontWeight = FontWeight(520),
            maxLines = 1,
        )
    }
}

/**
 * 1:1 复刻 PWA `.kind-chips`（`app.css:1449-1454` + `AddTo.tsx:58-63 ListSourcePicker`）。
 */
@Composable
private fun PwaKindChips(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val palette = LocalPalette.current
    val chipShape = RoundedCornerShape(DesignTokens.Layout.gutterDp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { opt ->
            val isSelected = opt == selected
            Box(
                modifier = Modifier
                    .heightIn(min = DesignTokens.Layout.dockLensRadiusDp)
                    .clip(chipShape)
                    .background(if (isSelected) palette.ink.copy(alpha = 0.16f) else Color.Transparent)
                    .then(
                        if (isSelected) Modifier
                        else Modifier.border(
                            width = DesignTokens.Glass.borderWidth,
                            color = palette.ink.copy(alpha = 0.14f),
                            shape = chipShape,
                        )
                    )
                    .clickable { onSelect(opt) }
                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = opt,
                    color = palette.inkBright.copy(alpha = if (isSelected) 1f else 0.78f),
                    fontSize = DesignTokens.TypeSize.caption,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 1:1 移植 `web/src/pages/Library.tsx` 的 `PlaylistsPage`（全部歌单页）+ `NeteaseShelf` + `FollowNetease`：
 * - 顶部：纯文字 `← 曲库` + 输出设备胶囊；
 * - `.list-head`：`歌单` + `N 个` + `.btn-quiet`「新建本地歌单」；
 * - 多来源时显示 `.kind-chips`（`全部歌单` / `TrackFerry 本地`）；
 * - 仅 `lists.size > 12` 时显示 `找歌单` 过滤框；
 * - 2 列歌单网格；
 * - 下方完整移植 `NeteaseShelf`（网易云歌单 + 添加/收起展开 `FollowNetease` + 2 列网格点击直达 `NeteasePlaylistDetailScreen`）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaylistsCatalogScreenV2(
    library: LibrarySnapshot,
    activeOutput: OutputTarget,
    onOpenOutputSheet: () -> Unit,
    onBack: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onPlayPlaylist: (Playlist) -> Unit,
    onOpenNeteasePlaylist: (String) -> Unit,
    onPlayNeteasePlaylist: (NeteasePlaylist) -> Unit,
    onFollowNetease: suspend (String?, Boolean) -> Result<NeteasePlaylist>,
    onOpenCreatePlaylist: () -> Unit,
) {
    val palette = LocalPalette.current
    var query by remember { mutableStateOf("") }
    var sourceFilter by remember { mutableStateOf("全部歌单") }
    var addingNetease by remember { mutableStateOf(false) }

    val hasRemoteSources = remember(library.playlists) { library.playlists.any { !it.isLocal } }
    val sourceOptions = remember(hasRemoteSources) {
        if (hasRemoteSources) listOf("全部歌单", "TrackFerry 本地", "曲库歌单")
        else listOf("全部歌单", "TrackFerry 本地")
    }
    val sourceFiltered = remember(library.playlists, sourceFilter) {
        when (sourceFilter) {
            "TrackFerry 本地" -> library.playlists.filter { it.isLocal }
            "曲库歌单" -> library.playlists.filter { !it.isLocal }
            else -> library.playlists
        }
    }
    val filtered = remember(sourceFiltered, query) {
        val k = query.trim().lowercase()
        if (k.isEmpty()) sourceFiltered
        else sourceFiltered.filter { it.name.lowercase().contains(k) || PinyinSearch.matches(it.name, k) }
    }
    val bottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp + navBarBottom()
    val playlistCols = adaptiveGridColumns(phone = 2, tablet = 4, largeTablet = 4)

    LazyColumn(
        flingBehavior = rememberIosFlingBehavior(),
        contentPadding = PaddingValues(
            start = DesignTokens.Layout.gutterDp,
            end = DesignTokens.Layout.gutterDp,
            top = DesignTokens.Layout.trackCoverRadiusDp,
            bottom = bottomClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        item(key = "pls_top") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                LibraryBackLink(label = "曲库", onClick = onBack)
                OutputPillBadge(activeOutput = activeOutput, onClick = onOpenOutputSheet)
            }
        }
        item(key = "pls_head") {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "歌单",
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.displayLarge,
                    lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                    fontWeight = FontWeight(520),
                )
                Text(
                    text = "${sourceFiltered.size} 个",
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.body,
                )
                PwaButton(
                    text = if (hasRemoteSources) "新建歌单" else "新建本地歌单",
                    kind = PwaBtnKind.Quiet,
                    small = true,
                    onClick = onOpenCreatePlaylist,
                )
            }
        }
        if (hasRemoteSources) {
            item(key = "pls_sources") {
                PwaKindChips(
                    options = sourceOptions,
                    selected = sourceFilter,
                    onSelect = {
                        sourceFilter = it
                        query = ""
                    },
                )
            }
        }
        if (sourceFiltered.size > 12) {
            item(key = "pls_filter") {
                CatalogFilterBar(query = query, onQueryChange = { query = it }, placeholder = "找歌单")
            }
        }
        if (sourceFiltered.isEmpty()) {
            item(key = "pls_empty") {
                Text(
                    text = when (sourceFilter) {
                        "TrackFerry 本地" -> "还没有本地歌单。"
                        "曲库歌单" -> "这个曲库还没有歌单。"
                        else -> "还没有歌单。"
                    },
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.body,
                )
            }
        } else if (filtered.isEmpty()) {
            item(key = "pls_nomatch") {
                Text(
                    text = "没有叫这个名字的歌单。",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.body,
                )
            }
        } else {
            val rows = filtered.chunked(playlistCols)
            keyedItems(
                items = rows,
                key = { row -> "pls_row_" + row.joinToString("|") { it.id } },
                contentType = { "grid_row" },
            ) { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    row.forEach { pl ->
                        PlaylistSquareTile(
                            playlist = pl,
                            onOpen = { onOpenPlaylist(pl.id) },
                            onPlay = { onPlayPlaylist(pl) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(playlistCols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }

        // 1:1 移植 Library.tsx:240 + 955-1019 `NeteaseShelf`（网易云歌单）
        if (sourceFilter == "全部歌单" || sourceFilter == "TrackFerry 本地") {
            item(key = "ne_shelf_head") {
                Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "网易云歌单",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.titleHero,
                        fontWeight = FontWeight(520),
                    )
                    if (library.neteasePlaylists.isNotEmpty()) {
                        Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                        Text(
                            text = library.neteasePlaylists.size.toString(),
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.body,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = if (addingNetease) "收起" else "添加",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                            .clickable { addingNetease = !addingNetease }
                            .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.sheetHandleHeightDp),
                    )
                }
            }

            item(key = "ne_follow_panel") {
                AnimatedVisibility(
                    visible = addingNetease,
                    enter = expandVertically(spring(dampingRatio = 0.86f, stiffness = 420f)) + fadeIn(tween(180)),
                    exit = shrinkVertically(spring(dampingRatio = 0.90f, stiffness = 460f)) + fadeOut(tween(140)),
                ) {
                    FollowNeteasePanel(
                        linked = library.neteaseLinked,
                        accountPlaylists = library.neteaseAccountPlaylists,
                        onFollow = { link, liked, openAfter ->
                            val res = onFollowNetease(link, liked)
                            res.onSuccess { created ->
                                if (openAfter) {
                                    addingNetease = false
                                    onOpenNeteasePlaylist(created.id)
                                }
                            }
                            res
                        },
                    )
                }
            }

            if (library.neteasePlaylists.isEmpty() && !addingNetease) {
                item(key = "ne_empty") {
                    Text(
                        text = "把网易云的歌单同步过来：只读，每天自动刷新，曲库有的歌放曲库的。",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.body,
                    )
                }
            } else if (library.neteasePlaylists.isNotEmpty()) {
                val neRows = library.neteasePlaylists.chunked(playlistCols)
                keyedItems(
                    items = neRows,
                    key = { row -> "ne_row_" + row.joinToString("|") { it.id } },
                    contentType = { "ne_grid_row" },
                ) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                    ) {
                        row.forEach { ne ->
                            NeteasePlaylistTile(
                                playlist = ne,
                                onOpen = { onOpenNeteasePlaylist(ne.id) },
                                onPlay = { onPlayNeteasePlaylist(ne) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(playlistCols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NeteasePlaylistTile(
    playlist: NeteasePlaylist,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
            .clickable(onClick = onOpen),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            CoverArtwork(
                artwork = playlist.artwork,
                size = DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.dockHeightDp,
                cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                coverUrl = playlist.coverUrl,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(DesignTokens.Layout.trackCoverRadiusDp)
                    .size(DesignTokens.Layout.sheetHandleWidthDp)
                    .clip(CircleShape)
                    .background(palette.bg.copy(alpha = 0.72f))
                    .clickable(onClick = onPlay),
                contentAlignment = Alignment.Center,
            ) {
                TfVectorIcon(icon = TfIcon.Play, tint = palette.inkBright, size = DesignTokens.Layout.dockBottomMarginDp)
            }
        }
        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
        Text(
            text = playlist.name,
            color = palette.inkBright,
            fontSize = DesignTokens.TypeSize.body,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = if (playlist.syncError != null) "上次没刷新成" else "${playlist.trackCount} 首",
            color = if (playlist.syncError != null) palette.heart else palette.ink3,
            fontSize = DesignTokens.TypeSize.caption,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 1:1 移植 `web/src/pages/Library.tsx:980-1019` 的 `FollowNetease`。
 */
@Composable
private fun FollowNeteasePanel(
    linked: Boolean,
    accountPlaylists: List<NeteaseAccountPlaylist>,
    onFollow: suspend (String?, Boolean, Boolean) -> Result<NeteasePlaylist>,
) {
    val palette = LocalPalette.current
    var link by remember { mutableStateOf("") }
    val followScope = rememberCoroutineScope()
    var following by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val cardShape = RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp)
    val inputShape = RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(palette.ink.copy(alpha = if (palette.isDark) 0.06f else 0.045f))
            .border(DesignTokens.Glass.borderWidth * 0.75f, palette.lineSoft, cardShape)
            .padding(DesignTokens.Layout.gutterDp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = DesignTokens.Layout.nowBarCoverSizeDp)
                    .clip(inputShape)
                    .background(palette.ink.copy(alpha = if (palette.isDark) 0.09f else 0.065f))
                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (link.isEmpty()) {
                    Text(
                        text = "网易云歌单的分享链接或 ID",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = link,
                    onValueChange = {
                        link = it
                        errorMsg = null
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                    cursorBrush = SolidColor(palette.stone),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            PwaButton(
                text = "同步",
                kind = PwaBtnKind.Default,
                small = true,
                enabled = link.trim().isNotEmpty() && !following,
                onClick = {
                    following = true
                    errorMsg = null
                    followScope.launch {
                        onFollow(link.trim(), false, true).onSuccess { link = "" }
                            .onFailure { errorMsg = it.message ?: "同步失败" }
                        following = false
                    }
                },
            )
        }

        if (errorMsg != null) {
            Text(text = errorMsg!!, color = palette.heart, fontSize = DesignTokens.TypeSize.caption)
        }

        if (linked) {
            Text(
                text = "已连接的网易云账号里的歌单：",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
            )
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                accountPlaylists.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = DesignTokens.Layout.nowBarHeightDp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                    ) {
                        CoverArtwork(
                            artwork = item.artwork,
                            size = DesignTokens.Layout.nowBarCoverSizeDp,
                            cornerRadius = DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2,
                            coverUrl = item.coverUrl,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (item.liked) "我喜欢的音乐" else item.name,
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = buildString {
                                append("${item.count} 首")
                                if (!item.mine && item.owner.isNotBlank()) append("　${item.owner}")
                            }
                            Text(
                                text = sub,
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.micro,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (item.followed) {
                            Text(
                                text = "已同步",
                                color = palette.stone,
                                fontSize = DesignTokens.TypeSize.caption,
                                modifier = Modifier.padding(horizontal = DesignTokens.Layout.dockBottomMarginDp),
                            )
                        } else {
                            PwaButton(
                                text = "同步",
                                kind = PwaBtnKind.Quiet,
                                small = true,
                                enabled = !following,
                                onClick = {
                                    following = true
                                    errorMsg = null
                                    followScope.launch {
                                        onFollow(if (item.liked) null else item.id, item.liked, false)
                                            .onFailure { errorMsg = it.message ?: "同步失败" }
                                        following = false
                                    }
                                },
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                text = "在设置里连上网易云账号，就能直接从账号里挑，也能同步“我喜欢的音乐”。",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
            )
        }

        Text(
            text = "只从网易云单向同步，每天刷新一次；这里只能看、不能改。",
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.caption,
        )
    }
}

/**
 * 在线歌手页里的「专辑」横排，同网页 `OnlineAlbums`：一页页往后加载，点开是在线专辑页。
 */
@Composable
private fun OnlineArtistAlbumsRail(app: TrackFerryApp?, artist: OnlineShelf, onOpen: (OnlineShelf) -> Unit) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var items by remember(artist.id) { mutableStateOf<List<OnlineShelf>>(emptyList()) }
    var info by remember(artist.id) { mutableStateOf(Triple(0, false, 1)) } // total, more, page
    var busy by remember(artist.id) { mutableStateOf(false) }
    var years by remember(artist.id) { mutableStateOf<Map<String, String>>(emptyMap()) }
    fun load(page: Int) {
        if (app == null || busy) return
        busy = true
        scope.launch {
            val src = URLEncoder.encode(artist.source, "UTF-8").replace("+", "%20")
            val rid = URLEncoder.encode(artist.rawId, "UTF-8").replace("+", "%20")
            AdminApiHelper.requestJson(app, "GET", "/api/library/online/artists/$src/$rid/albums?page=$page").onSuccess { obj ->
                val base = app.activeBaseUrl()
                val arr = obj.optJSONArray("items")
                val got = buildList {
                    if (arr != null) for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = o.optString("name").ifBlank { continue }
                        val id = o.optString("id").ifBlank { continue }
                        val cov = o.optString("cover")
                        add(
                            OnlineShelf(
                                kind = "album",
                                source = o.optString("source").ifBlank { artist.source },
                                rawId = id,
                                name = name,
                                from = o.optString("artist"),
                                coverUrl = if (cov.isNotBlank() && base.isNotBlank()) app.apiService.coverUrl(base, cov) else null,
                                artwork = ClientApiService.paletteForSeed(name + id),
                            ) to listOf(
                                o.optLong("released_ms", 0L).takeIf { it > 0L }?.let { java.util.Calendar.getInstance().apply { timeInMillis = it }.get(java.util.Calendar.YEAR).toString() },
                                o.optInt("songs", 0).takeIf { it > 0 }?.let { "$it 首" },
                            ).filterNotNull().joinToString(" · "),
                        )
                    }
                }
                years = years + got.associate { it.first.id to it.second }
                val fresh = got.map { it.first }
                items = if (page > 1) items + fresh.filter { f -> items.none { it.id == f.id } } else fresh
                info = Triple(obj.optInt("total", 0), obj.optBoolean("more", false), obj.optInt("page", page).coerceAtLeast(page))
            }
            busy = false
        }
    }
    LaunchedEffect(artist.id) { load(1) }
    if (items.isEmpty()) return
    val tile = DesignTokens.Layout.playerCoverDp
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(text = "专辑", color = palette.inkBright, fontSize = DesignTokens.TypeSize.sheetTitle, fontWeight = FontWeight.SemiBold)
            if (info.first > 0) {
                Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                Text(text = info.first.toString(), color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp)) {
            keyedItems(items, key = { it.id }) { alb ->
                Column(
                    modifier = Modifier
                        .width(tile)
                        .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                        .clickable { onOpen(alb) },
                ) {
                    CoverArtwork(
                        artwork = alb.artwork,
                        size = tile,
                        cornerRadius = DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2,
                        coverUrl = alb.coverUrl,
                    )
                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                    Text(text = alb.name, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val sub = years[alb.id].orEmpty()
                    if (sub.isNotBlank()) Text(text = sub, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro, maxLines = 1)
                }
            }
            if (info.second) {
                item(key = "online_albums_more") {
                    Box(
                        modifier = Modifier
                            .size(tile)
                            .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2))
                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.06f))
                            .clickable(enabled = !busy) { load(info.third + 1) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = if (busy) "加载中…" else "加载更多", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    }
                }
            }
        }
    }
}

/**
 * 1:1 移植 `web/src/pages/Library.tsx:1069-1162` 的 `FixedListPage`（网易云同步歌单只读详情页）：
 * - 封面 + `网易云 · 只读` + 歌单名 + `SumLine` + `Meter` 双色占比条 + 同步时间说明；
 * - `.fixed-acts`：播放全部 / 只看曲库有的 / 现在刷新 / 导出曲库没有的 / 不再同步（确认抽屉）；
 * - `随机播放设置` 折叠区；
 * - 曲目列表（来源状态：曲库 / 平台名 / 放不了 / 没找到）+ 折叠区「暂时放不了的 N 首」。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NeteasePlaylistDetailScreen(
    playlist: NeteasePlaylist,
    currentTrackId: String?,
    activeOutput: OutputTarget,
    onOpenOutputSheet: () -> Unit,
    onBack: () -> Unit,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onSyncNow: suspend () -> Result<Unit>,
    onUnfollow: suspend () -> Result<Unit>,
    onOpenSearch: () -> Unit,
    online: OnlineShelf? = null,
    onlineBackLabel: String = "搜索",
    onOpenOnlineShelf: (OnlineShelf) -> Unit = {},
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val isLive = AdminApiHelper.rememberIsLive(app)
    val scope = rememberCoroutineScope()
    val bottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp + navBarBottom()
    var onlyLibrary by remember(playlist.id) { mutableStateOf(false) }
    var query by remember(playlist.id) { mutableStateOf("") }
    var statusNotice by remember(playlist.id) { mutableStateOf<String?>(null) }
    var confirmDrop by remember { mutableStateOf(false) }
    var showMissingExpanded by remember(playlist.id) { mutableStateOf(false) }
    var syncNonce by remember(playlist.id) { mutableStateOf(0) }
    var syncing by remember(playlist.id) { mutableStateOf(false) }
    var remoteEntries by remember(playlist.id) { mutableStateOf<List<SyncedPlaylistEntry>?>(null) }
    var remoteSummary by remember(playlist.id) { mutableStateOf<SyncedPlaylistSummary?>(null) }
    var remoteSyncedAtMs by remember(playlist.id) { mutableStateOf(playlist.syncedAtMs) }
    var randomExcluded by remember(playlist.id) { mutableStateOf(false) }
    var orderedOnce by remember(playlist.id) { mutableStateOf(false) }
    var rememberProgress by remember(playlist.id) { mutableStateOf(false) }
    var sortByTitle by remember(playlist.id) { mutableStateOf(false) }
    // 在线专辑、歌手页以服务端给的名字、出处、封面为准（同网页 FixedListPage 读 list）
    var shownName by remember(playlist.id) { mutableStateOf(playlist.name) }
    var shownFrom by remember(playlist.id) { mutableStateOf(online?.from.orEmpty()) }
    var shownCover by remember(playlist.id) { mutableStateOf(playlist.coverUrl) }
    var shownSource by remember(playlist.id) { mutableStateOf(online?.source.orEmpty()) }

    LaunchedEffect(playlist.id, isLive, syncNonce) {
        if (!isLive || app == null) return@LaunchedEffect
        val encId = URLEncoder.encode(playlist.id, "UTF-8").replace("+", "%20")
        AdminApiHelper.requestJson(app, "GET", "/api/lists/$encId").onSuccess { root ->
            randomExcluded = root.optBoolean("random_excluded", false)
            root.optJSONObject("listening")?.let { l ->
                orderedOnce = l.optBoolean("ordered", false)
                rememberProgress = l.optBoolean("remember", false)
                sortByTitle = l.optBoolean("by_title", false)
            }
            val listObj = root.optJSONObject("list") ?: root
            if (online != null) {
                listObj.optString("name").takeIf { it.isNotBlank() }?.let { shownName = it }
                listObj.optString("from").takeIf { it.isNotBlank() }?.let { shownFrom = it }
                listObj.optString("source").takeIf { it.isNotBlank() }?.let { shownSource = it }
                val cov = listObj.optString("coverId").ifBlank { listObj.optString("cover") }
                val base = app.activeBaseUrl()
                if (cov.isNotBlank() && base.isNotBlank()) shownCover = app.apiService.coverUrl(base, cov)
            }
            val synced = listObj.optLong("synced_ms", root.optLong("synced_ms", remoteSyncedAtMs))
            if (synced > 0L) remoteSyncedAtMs = synced
            val sumObj = root.optJSONObject("summary") ?: listObj.optJSONObject("summary")
            val entriesArr = root.optJSONArray("entries")
            val baseUrl = app.activeBaseUrl()
            val qualityKey = app.playbackStore.state.value.qualityTier.key
            val parsedEntries = buildList {
                if (entriesArr != null) {
                    for (i in 0 until entriesArr.length()) {
                        val e = entriesArr.optJSONObject(i) ?: continue
                        val state = e.optString("state", "missing")
                        val title = e.optString("title").ifBlank { continue }
                        val artist = e.optString("artist")
                        val album = e.optString("album")
                        val ref = e.optString("ref").ifBlank { "ne-$i" }
                        val trackObj = e.optJSONObject("track")
                        val onlineObj = e.optJSONObject("online")
                        // 曲库歌的时长在 track 里，条目本身常不带；都没有就留空，不显示假的 3:00
                        val knownDurMs = e.optLong("duration_ms", 0L).takeIf { it > 0L }
                            ?: trackObj?.optLong("duration_ms", 0L)?.takeIf { it > 0L }
                            ?: onlineObj?.optLong("duration_ms", 0L)?.takeIf { it > 0L }
                            ?: 0L
                        val durMs = knownDurMs.takeIf { it > 0L } ?: 180_000L
                        val srcRaw = e.optString("source").ifBlank { onlineObj?.optString("source").orEmpty() }
                        val originRaw = e.optString("origin").ifBlank { onlineObj?.optString("origin").orEmpty() }.trim()
                        val srcKey = if (srcRaw.isNotBlank()) ClientApiService.normalizeSourceKey(srcRaw) else ""
                        val byName = e.optBoolean("by_name", false) // 自己的平台放不了，播放时按歌名去别处找
                        val srcLabel = if (srcKey.isNotBlank()) SourceCatalog.sourceDisplayName(srcKey, originRaw) else null
                        val onlineKey = e.optString("key")
                            .ifBlank { onlineObj?.optString("key").orEmpty() }
                            .ifBlank { ref.removePrefix("on:").takeIf { ref.startsWith("on:") }.orEmpty() }
                        val builtTrack = when {
                            trackObj != null -> {
                                val tid = trackObj.optLong("id", 0L).takeIf { it > 0L }?.toString() ?: ref
                                val cov = trackObj.optString("cover")
                                Track(
                                    id = tid,
                                    title = trackObj.optString("title", title),
                                    artist = trackObj.optString("artist", artist),
                                    artistId = "",
                                    album = trackObj.optString("album", album),
                                    albumId = trackObj.optString("album_id"),
                                    durationMs = trackObj.optLong("duration_ms", durMs).coerceAtLeast(1_000L),
                                    coverUrl = if (cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                                    artwork = ClientApiService.paletteForSeed(tid + title),
                                    streamUrl = if (baseUrl.isNotBlank()) app.apiService.streamUrl(baseUrl, tid, qualityKey) else null,
                                    sourcePlatform = "曲库",
                                    sourceKey = "library",
                                )
                            }
                            state != "missing" && onlineKey.isNotBlank() -> {
                                val cov = e.optString("cover").ifBlank { onlineObj?.optString("cover").orEmpty() }
                                val cleanKey = onlineKey.removePrefix("online:")
                                Track(
                                    id = "online:$cleanKey",
                                    title = onlineObj?.optString("title").orEmpty().ifBlank { title },
                                    artist = onlineObj?.optString("artist").orEmpty().ifBlank { artist },
                                    artistId = "",
                                    album = onlineObj?.optString("album").orEmpty().ifBlank { album },
                                    albumId = "",
                                    durationMs = onlineObj?.optLong("duration_ms", durMs)?.coerceAtLeast(1_000L) ?: durMs,
                                    coverUrl = if (cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                                    artwork = ClientApiService.paletteForSeed(cleanKey + title),
                                    streamUrl = if (baseUrl.isNotBlank()) app.apiService.streamUrl(baseUrl, "online:$cleanKey", qualityKey) else null,
                                    sourcePlatform = srcLabel ?: "在线",
                                    sourceKey = srcKey.ifBlank { ClientApiService.normalizeSourceKey(srcRaw) },
                                    origin = originRaw,
                                )
                            }
                            else -> null
                        }
                        add(
                            SyncedPlaylistEntry(
                                ref = ref,
                                title = title,
                                artist = artist,
                                album = album,
                                durationMs = knownDurMs,
                                state = state,
                                sourcePlatform = if (byName) "按歌名找" else srcLabel,
                                sourceKey = if (byName) "" else srcKey,
                                origin = if (byName) "" else originRaw,
                                why = e.optString("why").ifBlank { null },
                                track = builtTrack,
                            ),
                        )
                    }
                }
            }
            if (parsedEntries.isNotEmpty() || entriesArr != null) {
                remoteEntries = parsedEntries
            }
            if (sumObj != null) {
                remoteSummary = SyncedPlaylistSummary(
                    total = sumObj.optInt("total", parsedEntries.size),
                    library = sumObj.optInt("library", parsedEntries.count { it.state == "library" }),
                    online = sumObj.optInt("online", parsedEntries.count { it.state == "online" }),
                    byName = sumObj.optInt("by_name", 0),
                    missing = sumObj.optInt("missing", parsedEntries.count { it.state == "missing" }),
                )
            } else if (entriesArr != null) {
                remoteSummary = SyncedPlaylistSummary(
                    total = parsedEntries.size,
                    library = parsedEntries.count { it.state == "library" },
                    online = parsedEntries.count { it.state == "online" },
                    missing = parsedEntries.count { it.state == "missing" },
                )
            }
        }
    }

    fun syncNeteaseListening(ordered: Boolean = orderedOnce, rememberProg: Boolean = rememberProgress, byTitle: Boolean = sortByTitle) {
        if (!isLive || app == null) return
        scope.launch {
            val encId = URLEncoder.encode(playlist.id, "UTF-8").replace("+", "%20")
            val body = JSONObject()
                .put("ordered", ordered)
                .put("remember", rememberProg)
                .put("by_title", byTitle)
            AdminApiHelper.requestJson(app, "PUT", "/api/lists/$encId/listening", body)
        }
    }

    val effectiveEntries = remoteEntries ?: playlist.entries
    val effectiveSummary = remoteSummary ?: playlist.summary

    val k = query.trim().lowercase()
    val filteredEntries = remember(effectiveEntries, onlyLibrary, k, sortByTitle) {
        val base = effectiveEntries.filter { e ->
            (!onlyLibrary || e.state == "library") &&
                (k.isEmpty() || "${e.title} ${e.artist} ${e.album}".lowercase().contains(k) || PinyinSearch.matches(e.title, k))
        }
        if (sortByTitle) TitleOrder.sorted(base) { it.title } else base
    }
    val playableEntries = remember(filteredEntries) {
        filteredEntries.filter { it.state != "missing" || it.why != null }
    }
    val missingEntries = remember(filteredEntries) {
        filteredEntries.filter { it.state == "missing" && it.why == null }
    }
    val playableTracks = remember(playableEntries) {
        playableEntries.mapNotNull { it.track }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            flingBehavior = rememberIosFlingBehavior(),
            contentPadding = PaddingValues(
                start = DesignTokens.Layout.gutterDp,
                end = DesignTokens.Layout.gutterDp,
                top = DesignTokens.Layout.trackCoverRadiusDp,
                bottom = bottomClearance,
            ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            item(key = "ne_nav") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    LibraryBackLink(label = if (online != null) onlineBackLabel else "曲库", onClick = onBack)
                    OutputPillBadge(activeOutput = activeOutput, onClick = onOpenOutputSheet)
                }
            }

            item(key = "ne_head") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                ) {
                    val headCover = DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.dockHeightDp
                    CoverArtwork(
                        artwork = playlist.artwork,
                        size = headCover,
                        // 在线歌手是圆头像（网页 .list-art.is-artist）
                        cornerRadius = if (online?.kind == "artist") headCover / 2 else DesignTokens.Layout.dockBottomMarginDp,
                        coverUrl = shownCover,
                    )
                    Text(
                        text = when {
                            online?.kind == "album" -> "在线专辑" + shownFrom.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                            online != null -> "在线歌手 · 最热的在前"
                            playlist.liked -> "网易云 · 我喜欢的音乐 · 只读"
                            else -> "网易云 · 只读"
                        },
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                    Text(
                        text = shownName,
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.displayLarge,
                        lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                        fontWeight = FontWeight(520),
                    )
                    SumLineRow(summary = effectiveSummary)
                    SummaryMeterBar(summary = effectiveSummary)
                    Text(
                        text = if (online != null) {
                            "曲目来自${ClientApiService.sourcePlatformLabel(shownSource).ifBlank { "在线平台" }}；曲库有的放曲库的，放不了的换一家在线音源"
                        } else "${formatAgo(remoteSyncedAtMs)}同步，每天自动刷新",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        val playCount = if (onlyLibrary) effectiveSummary.library else (effectiveSummary.library + effectiveSummary.online)
                        if (playCount > 0 && playableTracks.isNotEmpty()) {
                            PwaButton(
                                text = if (onlyLibrary) "播放这 $playCount 首" else "播放全部 $playCount 首",
                                kind = PwaBtnKind.Default,
                                icon = TfIcon.Play,
                                onClick = {
                                    app?.playbackController?.playQueue(playableTracks, 0, playlistId = playlist.id, ordered = orderedOnce)
                                        ?: onPlayTracks(playableTracks, 0)
                                },
                            )
                        }
                        if (effectiveSummary.library > 0 && effectiveSummary.library < effectiveSummary.library + effectiveSummary.online) {
                            PwaButton(
                                text = if (onlyLibrary) "看全部" else "只看曲库有的",
                                kind = PwaBtnKind.Quiet,
                                small = true,
                                onClick = { onlyLibrary = !onlyLibrary },
                            )
                        }
                        if (online == null) PwaButton(
                            text = if (syncing) "正在刷新…" else "现在刷新",
                            enabled = !syncing,
                            kind = PwaBtnKind.Quiet,
                            small = true,
                            onClick = {
                                syncing = true
                                statusNotice = null
                                scope.launch {
                                    onSyncNow()
                                        .onSuccess {
                                            statusNotice = "刷新好了"
                                            syncNonce += 1
                                        }
                                        .onFailure { statusNotice = it.message ?: "刷新失败" }
                                    syncing = false
                                }
                            },
                        )
                        if (effectiveSummary.library < effectiveSummary.total) {
                            PwaButton(
                                text = "导出曲库没有的",
                                kind = PwaBtnKind.Quiet,
                                small = true,
                                onClick = {
                                    if (isLive && app != null) {
                                        scope.launch {
                                            val encId = URLEncoder.encode(playlist.id, "UTF-8").replace("+", "%20")
                                            AdminApiHelper.requestBytes(app, "GET", "/api/lists/$encId/missing.csv")
                                                .onSuccess { bytes ->
                                                    val csvText = bytes.decodeToString()
                                                    runCatching {
                                                        java.io.File(context.cacheDir, "trackferry-list-missing.csv").writeBytes(bytes)
                                                    }
                                                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("${playlist.name} 缺歌清单", csvText))
                                                    statusNotice = "已导出缺失曲目 CSV（已保存到缓存并复制到剪贴板）"
                                                }
                                                .onFailure { err ->
                                                    statusNotice = err.message ?: "导出缺失曲目失败"
                                                }
                                        }
                                    } else {
                                        statusNotice = "已整理 ${effectiveSummary.total - effectiveSummary.library} 首曲库缺失曲目"
                                    }
                                },
                            )
                        }
                        if (online == null) PwaButton(
                            text = "不再同步",
                            kind = PwaBtnKind.Quiet,
                            small = true,
                            onClick = { confirmDrop = true },
                        )
                    }
                }
            }

            if (online?.kind == "artist") {
                item(key = "ne_online_albums") {
                    OnlineArtistAlbumsRail(app = app, artist = online, onOpen = onOpenOnlineShelf)
                }
                item(key = "ne_hot_songs") {
                    Text(
                        text = "热门歌曲",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.sheetTitle,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (statusNotice != null) {
                item(key = "ne_notice") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2))
                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.06f))
                            .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                    ) {
                        Text(text = statusNotice!!, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption)
                    }
                }
            }

            if (online == null) item(key = "ne_random_rule") {
                LibraryRandomRuleSection(
                    noun = "歌单",
                    listeningEnabled = true,
                    sortByTitle = sortByTitle,
                    onSortByTitleChange = {
                        sortByTitle = it
                        syncNeteaseListening(byTitle = it)
                    },
                    randomExcluded = randomExcluded,
                    onRandomExcludedChange = { ex ->
                        randomExcluded = ex
                        if (isLive && app != null) {
                            scope.launch {
                                val encId = URLEncoder.encode(playlist.id, "UTF-8").replace("+", "%20")
                                AdminApiHelper.requestJson(app, "PUT", "/api/lists/$encId/random-exclusion", JSONObject().put("exclude", ex))
                            }
                        }
                    },
                    orderedOnce = orderedOnce,
                    onOrderedOnceChange = {
                        orderedOnce = it
                        syncNeteaseListening(ordered = it)
                    },
                    rememberProgress = rememberProgress,
                    onRememberProgressChange = {
                        rememberProgress = it
                        syncNeteaseListening(rememberProg = it)
                    },
                )
            }

            val deadCount = effectiveEntries.count { it.why != null }
            if (deadCount > 0) {
                item(key = "ne_dead") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2))
                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.06f))
                            .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Text(text = "有 $deadCount 首刚试过放不了，放的时候会自动跳过", color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                        Text(text = "多是会员歌，或者平台下架了，别家也找不到。半天后会再试；点那一首可以去搜别的版本，补进曲库也能放。", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                    }
                }
            }

            if (effectiveSummary.total > 30) {
                item(key = "ne_filter") {
                    CatalogFilterBar(query = query, onQueryChange = { query = it }, placeholder = "在这里面找")
                }
            }

            keyedItemsIndexed(
                items = playableEntries,
                key = { _, e -> "ne_e_${playlist.id}_${e.ref}" },
                contentType = { _, _ -> "synced_entry" },
            ) { idx, entry ->
                SyncedEntryRow(
                    entry = entry,
                    isCurrent = entry.track?.id != null && entry.track.id == currentTrackId,
                    showDivider = idx < playableEntries.lastIndex,
                    onClick = {
                        val trackIdx = playableTracks.indexOfFirst { it.id == entry.track?.id }
                        if (trackIdx >= 0) {
                            app?.playbackController?.playQueue(playableTracks, trackIdx, playlistId = playlist.id, ordered = orderedOnce)
                                ?: onPlayTracks(playableTracks, trackIdx)
                        } else {
                            onOpenSearch()
                        }
                    },
                )
            }

            if (missingEntries.isNotEmpty()) {
                item(key = "ne_missing_fold") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = DesignTokens.Layout.trackCoverRadiusDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showMissingExpanded = !showMissingExpanded }
                                .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "暂时放不了的 ${missingEntries.size} 首",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = if (showMissingExpanded) "收起" else "展开",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.micro,
                            )
                        }
                        AnimatedVisibility(visible = showMissingExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                Text(
                                    text = "在线的平台都找不到能放的版本。补进曲库就能放，或者点放大镜去搜一下。",
                                    color = palette.ink3,
                                    fontSize = DesignTokens.TypeSize.caption,
                                )
                                missingEntries.forEachIndexed { idx, entry ->
                                    SyncedEntryRow(
                                        entry = entry,
                                        isCurrent = false,
                                        showDivider = idx < missingEntries.lastIndex,
                                        onClick = onOpenSearch,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (confirmDrop) {
            Dialog(
                onDismissRequest = { confirmDrop = false },
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                GlassBottomSheet(
                    visible = true,
                    title = "不再同步",
                    onDismiss = { confirmDrop = false },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp)) {
                        Text(
                            text = "不再同步“${playlist.name}”？只删掉这里的副本，网易云那边不动。",
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.body,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PwaButton(text = "取消", kind = PwaBtnKind.Quiet, small = true, onClick = { confirmDrop = false })
                            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                            PwaButton(
                                text = "不再同步",
                                kind = PwaBtnKind.Danger,
                                small = true,
                                onClick = {
                                    confirmDrop = false
                                    scope.launch {
                                        onUnfollow().onSuccess { onBack() }
                                            .onFailure { statusNotice = it.message ?: "取消同步失败" }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SumLineRow(summary: SyncedPlaylistSummary) {
    val palette = LocalPalette.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
    ) {
        Text("共 ${summary.total} 首", color = palette.ink2, fontSize = DesignTokens.TypeSize.body)
        Text("曲库有 ${summary.library}", color = palette.stone, fontSize = DesignTokens.TypeSize.body)
        val onlineExact = (summary.online - summary.byName).coerceAtLeast(0)
        if (onlineExact > 0) {
            Text("平台有 $onlineExact", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body)
        }
        if (summary.byName > 0) {
            Text("按歌名找 ${summary.byName}", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body)
        }
        if (summary.missing > 0) {
            Text("暂时放不了 ${summary.missing}", color = palette.ink3, fontSize = DesignTokens.TypeSize.body)
        }
    }
}

@Composable
private fun SummaryMeterBar(summary: SyncedPlaylistSummary) {
    val palette = LocalPalette.current
    val total = summary.total.coerceAtLeast(1).toFloat()
    val libFrac = (summary.library / total).coerceIn(0f, 1f)
    val onFrac = (summary.online / total).coerceIn(0f, 1f - libFrac)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(DesignTokens.Layout.sheetHandleHeightDp)
            .clip(CircleShape)
            .background(palette.ink.copy(alpha = 0.10f)),
    ) {
        if (libFrac > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .weight(libFrac)
                    .background(palette.stone),
            )
        }
        if (onFrac > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .weight(onFrac)
                    .background(palette.ink.copy(alpha = 0.38f)),
            )
        }
        val rest = (1f - libFrac - onFrac).coerceAtLeast(0f)
        if (rest > 0f) {
            Spacer(Modifier.weight(rest))
        }
    }
}

@Composable
private fun SyncedEntryRow(
    entry: SyncedPlaylistEntry,
    isCurrent: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val stateLabel = when {
        entry.why != null -> "放不了"
        entry.state == "library" -> "曲库"
        entry.state == "online" -> entry.sourcePlatform ?: "在线"
        else -> "没找到"
    }
    val stateColor = when {
        entry.why != null || entry.state == "missing" -> palette.ink3
        entry.state == "library" -> palette.stone
        else -> palette.ink2
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DesignTokens.Layout.dockHeightDp)
                .alpha(if (entry.state == "missing") 0.62f else 1f)
                .clickable(onClick = onClick)
                .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
        ) {
            CoverArtwork(
                artwork = entry.track?.artwork ?: ArtworkPalette(palette.elevated, palette.bg, palette.stone),
                size = DesignTokens.Layout.chipHeightDp,
                cornerRadius = DesignTokens.Layout.dockCapsulePaddingDp,
                coverUrl = entry.track?.coverUrl,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    color = if (isCurrent) palette.stone else palette.inkBright,
                    fontSize = DesignTokens.TypeSize.body,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.artist,
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.widthIn(max = DesignTokens.Layout.updateGateRingInnerDp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
            ) {
                if (entry.why == null && entry.state == "online" && entry.sourceKey.isNotBlank()) {
                    SourceBadgeIcon(
                        source = entry.sourceKey,
                        origin = entry.origin.ifBlank { null },
                        size = DesignTokens.Layout.dockBottomMarginDp,
                    )
                }
                Text(
                    text = stateLabel,
                    color = stateColor,
                    fontSize = DesignTokens.TypeSize.micro,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (entry.durationMs > 0L) {
                Text(
                    text = formatDuration(entry.durationMs),
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.micro,
                )
            }
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DesignTokens.Glass.borderWidth * 0.5f)
                    .background(palette.lineSoft),
            )
        }
    }
}

private fun formatAgo(ms: Long): String {
    if (ms <= 0L) return "还没"
    val mins = ((System.currentTimeMillis() - ms) / 60_000L).coerceAtLeast(0L)
    return when {
        mins < 1L -> "刚刚"
        mins < 60L -> "$mins 分钟前"
        mins < 24 * 60L -> "${mins / 60L} 小时前"
        else -> "${mins / (24 * 60L)} 天前"
    }
}

/**
 * 1:1 移植 `web/src/pages/Library.tsx:569-670` + `library-catalog.css` 的 `Catalog`（全部专辑 / 全部歌手统一目录页）：
 * - 顶行：纯文字 `< 曲库` + 输出设备胶囊；
 * - `.catalog-head`：`全部专辑` / `全部歌手` + `N 张专辑` / `N 位歌手`；
 * - `.catalog-bar`（底部细线）：左 `.catalog-switch` 下划线 Tab（`歌手` | `专辑` 互相直切）+ 右 `.catalog-sort` 排序文字按钮（点击弹出底部排序 `Sheet`）；
 * - 网格：专辑 3 列（封面 6dp 圆角 + 标题最多 2 行 + 歌手），歌手 4 列（圆形头像 + 居中歌手名 + `N 首`）。
 */
@Composable
internal fun LibraryCatalogScreen(
    isArtists: Boolean,
    albums: List<Album>,
    artists: List<Artist>,
    activeOutput: OutputTarget,
    onOpenOutputSheet: () -> Unit,
    onSwitchKind: (Boolean) -> Unit,
    onBack: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    repository: NetworkRepository? = null,
    catalogRevision: Long = 0,
    total: Int? = null,
) {
    val palette = LocalPalette.current
    var albumSort by remember { mutableStateOf(CatalogSort.Added) }
    var artistSort by remember { mutableStateOf(CatalogSort.Tracks) }
    var sortSheetOpen by remember { mutableStateOf(false) }

    val activeSort = if (isArtists) artistSort else albumSort
    val order = when (activeSort) {
        CatalogSort.Added -> "default"
        CatalogSort.Tracks -> "count"
        CatalogSort.Name -> "name"
    }
    var pagedAlbums by remember(repository, isArtists, activeSort, catalogRevision) { mutableStateOf<List<Album>?>(null) }
    var pagedArtists by remember(repository, isArtists, activeSort, catalogRevision) { mutableStateOf<List<Artist>?>(null) }
    var next by remember(repository, isArtists, activeSort, catalogRevision) { mutableStateOf<JSONObject?>(null) }

    suspend fun readPage(after: JSONObject?) {
        val source = repository ?: return
        if (isArtists) {
            val result = withContext(Dispatchers.IO) {
                source.artistPage(after, order = order)?.let { first ->
                    if (first.reset) source.artistPage(null, order = order)?.let { it to true }
                    else first to false
                }
            } ?: return
            val (page, reset) = result
            pagedArtists = if (after == null || reset) page.rows else (pagedArtists.orEmpty() + page.rows).distinctBy { it.id }
            next = page.next
        } else {
            val result = withContext(Dispatchers.IO) {
                source.albumPage(after, order = order)?.let { first ->
                    if (first.reset) source.albumPage(null, order = order)?.let { it to true }
                    else first to false
                }
            } ?: return
            val (page, reset) = result
            pagedAlbums = if (after == null || reset) page.rows else (pagedAlbums.orEmpty() + page.rows).distinctBy { it.id }
            next = page.next
        }
    }

    LaunchedEffect(repository, isArtists, activeSort, catalogRevision) { readPage(null) }
    val sortLabel: (CatalogSort) -> String = { s ->
        when (s) {
            CatalogSort.Added -> "最近收录"
            CatalogSort.Tracks -> "歌曲数最多"
            CatalogSort.Name -> "名称顺序"
        }
    }
    val sortedAlbums = pagedAlbums ?: remember(albums, albumSort) {
        when (albumSort) {
            CatalogSort.Added -> albums.sortedByDescending { if (it.addedMs > 0L) it.addedMs else it.year.toLong() }
            CatalogSort.Tracks -> albums.sortedByDescending { maxOf(it.songCount, it.trackIds.size) }
            CatalogSort.Name -> albums.sortedBy { it.title }
        }
    }
    val sortedArtists = pagedArtists ?: remember(artists, artistSort) {
        when (artistSort) {
            CatalogSort.Tracks, CatalogSort.Added -> artists.sortedByDescending { it.trackCount }
            CatalogSort.Name -> artists.sortedBy { it.name }
        }
    }
    val title = if (isArtists) "歌手" else "专辑"
    val bottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp + navBarBottom()
    val artistCols = adaptiveGridColumns(phone = 4, tablet = 6, largeTablet = 7)
    val albumCols = adaptiveGridColumns(phone = 3, tablet = 5, largeTablet = 5)

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            flingBehavior = rememberIosFlingBehavior(),
            contentPadding = PaddingValues(
                start = DesignTokens.Layout.gutterDp,
                end = DesignTokens.Layout.gutterDp,
                top = DesignTokens.Layout.trackCoverRadiusDp,
                bottom = bottomClearance,
            ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            item(key = "cat_top") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    LibraryBackLink(label = "曲库", onClick = onBack)
                    OutputPillBadge(activeOutput = activeOutput, onClick = onOpenOutputSheet)
                }
            }
            item(key = "cat_head") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                ) {
                    Text(
                        text = "全部$title",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.displayLarge,
                        lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                        fontWeight = FontWeight(520),
                    )
                    Text(
                        text = if (isArtists) "${total ?: sortedArtists.size} 位歌手" else "${total ?: sortedAlbums.size} 张专辑",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        modifier = Modifier.padding(bottom = DesignTokens.Layout.sheetHandleHeightDp),
                    )
                }
            }
            item(key = "cat_bar") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.controlSecondaryIconDp)) {
                            listOf(true to "歌手", false to "专辑").forEach { (tabIsArtists, tabLabel) ->
                                val selected = isArtists == tabIsArtists
                                Column(
                                    modifier = Modifier
                                        .heightIn(min = DesignTokens.Layout.chipHeightDp)
                                        .clickable { if (!selected) onSwitchKind(tabIsArtists) }
                                        .padding(horizontal = DesignTokens.Layout.sheetHandleHeightDp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                                    Text(
                                        text = tabLabel,
                                        color = if (selected) palette.stone else palette.ink2,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = if (selected) FontWeight(520) else FontWeight.Normal,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .width(DesignTokens.Layout.nowBarCoverSizeDp)
                                            .height(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                            .background(if (selected) palette.stone else Color.Transparent),
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .heightIn(min = DesignTokens.Layout.chipHeightDp)
                                .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2))
                                .clickable { sortSheetOpen = true }
                                .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                        ) {
                            TfVectorIcon(icon = TfIcon.Queue, tint = palette.ink2, size = DesignTokens.Layout.gutterDp)
                            Text(
                                text = sortLabel(activeSort),
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(DesignTokens.Glass.borderWidth)
                            .background(palette.line),
                    )
                }
            }

            if (isArtists) {
                if (sortedArtists.isEmpty()) {
                    item(key = "cat_art_empty") {
                        Text("曲库里还没有歌手。", color = palette.ink3, fontSize = DesignTokens.TypeSize.body)
                    }
                } else {
                    val rows = sortedArtists.chunked(artistCols)
                    keyedItems(
                        items = rows,
                        key = { row -> "cat_art_" + row.joinToString("|") { it.id } },
                        contentType = { "cat_artist_row" },
                    ) { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                        ) {
                            row.forEach { artist ->
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                        .clickable { onOpenArtist(artist.id) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    CoverArtwork(
                                        artwork = artist.artwork,
                                        size = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.gutterDp,
                                        cornerRadius = DesignTokens.Layout.trackCoverSizeDp,
                                        coverUrl = artist.coverUrl,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f),
                                    )
                                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                    Text(
                                        text = artist.name,
                                        color = palette.inkBright,
                                        fontSize = DesignTokens.TypeSize.caption,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${artist.trackCount} 首",
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                    )
                                }
                            }
                            repeat(artistCols - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            } else {
                if (sortedAlbums.isEmpty()) {
                    item(key = "cat_alb_empty") {
                        Text("曲库里还没有专辑。", color = palette.ink3, fontSize = DesignTokens.TypeSize.body)
                    }
                } else {
                    val rows = sortedAlbums.chunked(albumCols)
                    keyedItems(
                        items = rows,
                        key = { row -> "cat_alb_" + row.joinToString("|") { it.id } },
                        contentType = { "cat_album_row" },
                    ) { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                        ) {
                            row.forEach { album ->
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                        .clickable { onOpenAlbum(album.id) },
                                ) {
                                    CoverArtwork(
                                        artwork = album.artwork,
                                        size = DesignTokens.Layout.playerCoverDp,
                                        cornerRadius = DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2,
                                        coverUrl = album.coverUrl,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f),
                                    )
                                    Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                    Text(
                                        text = album.title,
                                        color = palette.inkBright,
                                        fontSize = DesignTokens.TypeSize.caption,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = album.artist,
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            repeat(albumCols - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            next?.let { cursor ->
                item(key = "catalog_next_page") {
                    LaunchedEffect(cursor) { readPage(cursor) }
                }
            }
        }

        if (sortSheetOpen) {
            val options = if (isArtists) listOf(CatalogSort.Tracks, CatalogSort.Name)
            else listOf(CatalogSort.Added, CatalogSort.Tracks, CatalogSort.Name)
            Dialog(
                onDismissRequest = { sortSheetOpen = false },
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                GlassBottomSheet(
                    visible = true,
                    title = "${title}排序",
                    onDismiss = { sortSheetOpen = false },
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        options.forEachIndexed { idx, opt ->
                            val selected = opt == activeSort
                            if (idx > 0) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(DesignTokens.Glass.borderWidth * 0.6f)
                                        .background(palette.line),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = DesignTokens.Layout.trackCoverSizeDp)
                                    .clickable {
                                        if (isArtists) artistSort = opt else albumSort = opt
                                        sortSheetOpen = false
                                    }
                                    .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = sortLabel(opt),
                                    color = if (selected) palette.stone else palette.inkBright,
                                    fontSize = DesignTokens.TypeSize.body,
                                    fontWeight = if (selected) FontWeight(520) else FontWeight.Normal,
                                )
                                if (selected) {
                                    TfVectorIcon(icon = TfIcon.Check, tint = palette.stone, size = DesignTokens.Layout.gutterDp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 1:1 移植 `web/src/pages/Library.tsx:344-420` 的 `PlaylistPage`（歌单详情页）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaylistDetailScreen(
    playlist: Playlist,
    tracks: List<Track>?,
    currentTrackId: String?,
    activeOutput: OutputTarget,
    onOpenOutputSheet: () -> Unit,
    onBack: () -> Unit,
    onPlayFromIndex: (List<Track>, Int) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenTrackMenu: (Track) -> Unit,
    onRenamePlaylist: suspend (String) -> Unit = {},
    onDeletePlaylist: suspend () -> Unit = {},
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val scope = rememberCoroutineScope()
    val bottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp + navBarBottom()
    var query by remember(playlist.id) { mutableStateOf("") }
    var displayName by remember(playlist.id, playlist.name) { mutableStateOf(playlist.name) }
    var editingMode by remember { mutableStateOf<String?>(null) }
    var draftName by remember { mutableStateOf(playlist.name) }
    var sortByTitle by remember(playlist.id) { mutableStateOf(false) }
    var randomExcluded by remember(playlist.id) { mutableStateOf(false) }
    var orderedOnce by remember(playlist.id) { mutableStateOf(false) }
    var rememberProgress by remember(playlist.id) { mutableStateOf(false) }
    var remoteTracks by remember(playlist.id) { mutableStateOf<List<Track>?>(null) }
    var resumeIdx by remember(playlist.id) { mutableStateOf(playlist.lastPlayedIndex) }
    var resumePosMs by remember(playlist.id) { mutableStateOf(playlist.lastPlayedPositionMs) }
    var resumeTrackId by remember(playlist.id) { mutableStateOf("") }
    // remoteTracks 到手时服务端是否已按标题排好：排好的直接用，进度里的序号才对得上
    var remoteByTitle by remember(playlist.id) { mutableStateOf(false) }

    val listGuid = playlist.guid.ifBlank { playlist.id }
    val actions = LocalTrackFerryActions.current
    val isLive = AdminApiHelper.rememberIsLive(app)
    val tabActive = LocalTabActive.current

    suspend fun refreshPlaylist() {
        if (!isLive || app == null) return
        val encId = URLEncoder.encode(listGuid, "UTF-8").replace("+", "%20")
        AdminApiHelper.requestJson(app, "GET", "/api/library/playlists/$encId").onSuccess { root ->
            val listName = root.optJSONObject("list")?.optString("name").orEmpty().ifBlank { root.optString("name") }
            listName.takeIf { it.isNotBlank() }?.let { displayName = it }
            randomExcluded = root.optBoolean("random_excluded", false)
            root.optJSONObject("listening")?.let { l ->
                orderedOnce = l.optBoolean("ordered", false)
                rememberProgress = l.optBoolean("remember", false)
                sortByTitle = l.optBoolean("by_title", false)
            }
            val r = root.optJSONObject("resume")
            if (r != null) {
                resumeIdx = r.optInt("index", 0)
                resumePosMs = r.optLong("position_ms", 0L)
                resumeTrackId = r.optLong("track_id", 0L).takeIf { it > 0L }?.toString().orEmpty()
            } else {
                resumeIdx = 0
                resumeTrackId = ""
                resumePosMs = 0L
            }
            val baseUrl = app.activeBaseUrl()
            val qualityKey = app.playbackStore.state.value.qualityTier.key
            val entries = ClientApiService.parsePlaylistEntriesJson(root.toString(), baseUrl = baseUrl, qualityKey = qualityKey)
            entries.forEach { (track, ref) ->
                if (ref.isNotBlank()) app.networkRepository.rememberPlaylistEntryRef(listGuid, track.id, ref)
            }
            val parsedTracks = entries.map { it.first }
            if (parsedTracks.isNotEmpty() || root.optInt("total", -1) == 0) {
                remoteTracks = parsedTracks
                remoteByTitle = sortByTitle
                app.networkRepository.cachePlaylistTracks(listGuid, parsedTracks, root.optInt("total", parsedTracks.size))
            }
        }
    }

    // 标签页一直保活：切回来时重新读一次，别处听过的进度才是新的
    LaunchedEffect(listGuid, isLive, playlist.trackIds, tabActive) {
        if (tabActive) refreshPlaylist()
    }

    val loadingTracks = remoteTracks == null && tracks == null
    val effectiveTracks = (remoteTracks ?: tracks).orEmpty()
    val sortedTracks = remember(effectiveTracks, sortByTitle, remoteByTitle) {
        if (!sortByTitle || remoteTracks != null && remoteByTitle) effectiveTracks else TitleOrder.sorted(effectiveTracks) { it.title }
    }
    val filteredTracks = remember(sortedTracks, query) {
        val k = query.trim().lowercase()
        if (k.isEmpty()) sortedTracks
        else sortedTracks.filter {
            it.title.lowercase().contains(k) ||
                it.artist.lowercase().contains(k) ||
                it.album.lowercase().contains(k) ||
                PinyinSearch.matches(it.title, k)
        }
    }
    val resumeAt = remember(sortedTracks, resumeIdx, resumeTrackId) {
        when {
            resumeTrackId.isBlank() || sortedTracks.getOrNull(resumeIdx)?.id == resumeTrackId -> resumeIdx
            else -> sortedTracks.indexOfFirst { it.id == resumeTrackId }.takeIf { it >= 0 } ?: resumeIdx
        }
    }
    val hasResume = (resumeAt > 0 || resumePosMs > 0L) && resumeAt in sortedTracks.indices
    val resumeTrack = if (hasResume) sortedTracks[resumeAt] else null
    val playableSorted = remember(sortedTracks) { sortedTracks.filterNot { it.sourceKey == "missing" } }

    // 连着点几个开关时一个一个存，只有最后一次存完才读回，旧回答不会盖掉新选择
    val listeningLock = remember(listGuid) { Mutex() }
    val listeningTurn = remember(listGuid) { intArrayOf(0) }

    fun syncListening(ordered: Boolean = orderedOnce, rememberProg: Boolean = rememberProgress, byTitle: Boolean = sortByTitle) {
        if (!isLive || app == null) return
        val turn = ++listeningTurn[0]
        scope.launch {
            listeningLock.withLock {
                if (turn != listeningTurn[0]) return@withLock // 后面还有更新的，带着全部开关
                val encId = URLEncoder.encode(listGuid, "UTF-8").replace("+", "%20")
                val body = JSONObject()
                    .put("ordered", ordered)
                    .put("remember", rememberProg)
                    .put("by_title", byTitle)
                AdminApiHelper.requestJson(app, "PUT", "/api/lists/$encId/listening", body)
                    .onFailure { app.playbackStore.setErrorMessage(it.message ?: "顺序与进度没有保存") }
                // 没存上时也读回服务端的设置，不留着假的开关
                if (turn == listeningTurn[0]) refreshPlaylist()
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            flingBehavior = rememberIosFlingBehavior(),
            contentPadding = PaddingValues(
                start = DesignTokens.Layout.gutterDp,
                end = DesignTokens.Layout.gutterDp,
                top = DesignTokens.Layout.trackCoverRadiusDp,
                bottom = bottomClearance,
            ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            item(key = "pl_nav") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    LibraryBackLink(label = "曲库", onClick = onBack)
                    OutputPillBadge(activeOutput = activeOutput, onClick = onOpenOutputSheet)
                }
            }

            item(key = "pl_head") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                ) {
                    CoverArtwork(
                        artwork = playlist.artwork,
                        size = DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.dockHeightDp,
                        cornerRadius = DesignTokens.Layout.dockBottomMarginDp,
                        coverUrl = playlist.coverUrl ?: effectiveTracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl,
                    )
                    Text(
                        text = if (playlist.isLocal) "TrackFerry 本地歌单" else playlist.fromLabel.ifBlank { "曲库歌单" },
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = displayName,
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.displayLarge,
                            lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                            fontWeight = FontWeight(520),
                        )
                        if (!loadingTracks) {
                            Text(
                                text = "${effectiveTracks.size} 首",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.body,
                            )
                        }
                        if (playableSorted.isNotEmpty()) {
                            PwaButton(
                                text = if (hasResume) "继续播放" else "播放歌单",
                                kind = PwaBtnKind.Default,
                                icon = TfIcon.Play,
                                onClick = {
                                    if (hasResume) {
                                        val startIdx = sortedTracks.take(resumeAt).count { it.sourceKey != "missing" }.coerceAtMost(playableSorted.lastIndex)
                                        app?.playbackController?.playQueue(playableSorted, startIdx, startFromMs = resumePosMs, playlistId = listGuid, ordered = orderedOnce)
                                            ?: onPlayFromIndex(playableSorted, startIdx)
                                    } else {
                                        app?.playbackController?.playQueue(playableSorted, 0, playlistId = listGuid, ordered = orderedOnce)
                                            ?: onPlayFromIndex(playableSorted, 0)
                                    }
                                },
                            )
                        }
                    }
                    if (resumeTrack != null) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "上次听到第 ${resumeAt + 1} 首 · ${resumeTrack.title} · ${formatDuration(resumePosMs)}",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.caption,
                            )
                            PwaButton(
                                text = "从头播放",
                                kind = PwaBtnKind.Quiet,
                                small = true,
                                onClick = {
                                    if (playableSorted.isNotEmpty()) {
                                        app?.playbackController?.playQueue(playableSorted, 0, playlistId = listGuid, ordered = orderedOnce)
                                            ?: onPlayFromIndex(playableSorted, 0)
                                    }
                                },
                            )
                        }
                    }
                    if (playlist.managersLabel.isNotBlank()) {
                        Text(
                            text = "由 ${playlist.managersLabel} 管理",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.caption,
                        )
                    }
                    if (playlist.isLocal && playlist.canManage) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PwaButton(
                                text = "重命名",
                                kind = PwaBtnKind.Quiet,
                                small = true,
                                onClick = {
                                    draftName = displayName
                                    editingMode = "rename"
                                },
                            )
                            PwaButton(
                                text = "删除歌单",
                                kind = PwaBtnKind.Quiet,
                                small = true,
                                onClick = { editingMode = "delete" },
                            )
                        }
                    }
                }
            }

            item(key = "pl_random_rule") {
                LibraryRandomRuleSection(
                    noun = "歌单",
                    listeningEnabled = true,
                    sortByTitle = sortByTitle,
                    onSortByTitleChange = {
                        sortByTitle = it
                        syncListening(byTitle = it)
                    },
                    randomExcluded = randomExcluded,
                    onRandomExcludedChange = { ex ->
                        randomExcluded = ex
                        if (isLive && app != null) {
                            scope.launch {
                                val encId = URLEncoder.encode(listGuid, "UTF-8").replace("+", "%20")
                                AdminApiHelper.requestJson(app, "PUT", "/api/lists/$encId/random-exclusion", JSONObject().put("exclude", ex))
                            }
                        }
                    },
                    orderedOnce = orderedOnce,
                    onOrderedOnceChange = {
                        orderedOnce = it
                        syncListening(ordered = it)
                    },
                    rememberProgress = rememberProgress,
                    onRememberProgressChange = {
                        rememberProgress = it
                        syncListening(rememberProg = it)
                    },
                )
            }

            if (effectiveTracks.size > 30) {
                item(key = "pl_filter") {
                    CatalogFilterBar(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = "在这个歌单里找",
                    )
                }
            }

            if (loadingTracks) {
                item(key = "pl_loading") {
                    LoadingState(title = "正在读取歌单…")
                }
            } else if (effectiveTracks.isEmpty()) {
                item(key = "pl_empty") {
                    Text(
                        text = "这个歌单还是空的。",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.body,
                        modifier = Modifier.padding(vertical = DesignTokens.Layout.controlSecondaryIconDp),
                    )
                }
            } else if (filteredTracks.isEmpty()) {
                item(key = "pl_no_match") {
                    Text(
                        text = "这个歌单里没有找到。",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.body,
                        modifier = Modifier.padding(vertical = DesignTokens.Layout.controlSecondaryIconDp),
                    )
                }
            } else {
                keyedItemsIndexed(
                    items = filteredTracks,
                    key = { idx, t -> "pl_${playlist.id}_${t.id}_$idx" },
                    contentType = { _, _ -> "detail_track" },
                ) { idx, track ->
                    val isMissing = track.sourceKey == "missing"
                    Box(modifier = Modifier.alpha(if (isMissing) 0.48f else 1f)) {
                        DetailTrackRow(
                            track = track,
                            indexNumber = null,
                            showAlbum = true,
                            isCurrent = track.id == currentTrackId,
                            showDivider = idx < filteredTracks.lastIndex,
                            onClick = {
                                if (!isMissing) {
                                    val playable = filteredTracks.filterNot { it.sourceKey == "missing" }
                                    val targetIdx = filteredTracks.take(idx).count { it.sourceKey != "missing" }
                                    if (playable.isNotEmpty()) {
                                        app?.playbackController?.playQueue(playable, targetIdx, playlistId = listGuid, ordered = orderedOnce)
                                            ?: onPlayFromIndex(playable, targetIdx)
                                    }
                                } else {
                                    actions?.searchFor(listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" "))
                                }
                            },
                            onToggleFavorite = { if (!isMissing) onToggleFavorite(track.id) },
                            onOpenMenu = {
                                val act = actions
                                if (act != null && playlist.isLocal) {
                                    act.openPlaylistTrackMenu(track, listGuid, displayName)
                                } else {
                                    onOpenTrackMenu(track)
                                }
                            },
                        )
                    }
                }
            }
        }

        if (editingMode != null) {
            val isDelete = editingMode == "delete"
            Dialog(
                onDismissRequest = { editingMode = null },
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                GlassBottomSheet(
                    visible = true,
                    title = if (isDelete) "删除歌单" else "重命名歌单",
                    onDismiss = { editingMode = null },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp)) {
                        if (isDelete) {
                            Text(
                                text = "删除「$displayName」？里面的歌曲会留在曲库和收藏中。",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.body,
                            )
                        } else {
                            Text(
                                text = "歌单名称",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                            )
                            OutlinedTextField(
                                value = draftName,
                                onValueChange = { if (it.length <= 40) draftName = it },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = palette.stone,
                                    unfocusedBorderColor = palette.line,
                                    focusedTextColor = palette.inkBright,
                                    unfocusedTextColor = palette.inkBright,
                                    cursorColor = palette.stone,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PwaButton(text = "取消", kind = PwaBtnKind.Quiet, small = true, onClick = { editingMode = null })
                            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                            val canSubmit = isDelete || draftName.trim().isNotEmpty()
                            PwaButton(
                                text = if (isDelete) "确认删除" else "保存名称",
                                kind = if (isDelete) PwaBtnKind.Danger else PwaBtnKind.Primary,
                                small = true,
                                enabled = canSubmit,
                                onClick = {
                                    scope.launch {
                                        val next = draftName.trim()
                                        runCatching {
                                            if (isDelete) onDeletePlaylist() else onRenamePlaylist(next)
                                        }.onSuccess {
                                            editingMode = null
                                            if (isDelete) onBack() else displayName = next
                                        }.onFailure { app?.playbackStore?.setErrorMessage(it.message ?: "歌单修改失败") }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 1:1 移植 `web/src/pages/Library.tsx:251-299` 的 `FavoritesPage`（收藏页）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FavoritesDetailScreen(
    tracks: List<Track>,
    status: String?,
    fallbackArtwork: ArtworkPalette,
    currentTrackId: String?,
    activeOutput: OutputTarget,
    onOpenOutputSheet: () -> Unit,
    onBack: () -> Unit,
    onPlayFromIndex: (List<Track>, Int) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenTrackMenu: (Track) -> Unit,
) {
    val palette = LocalPalette.current
    val playable = remember(tracks) { tracks.filterNot { it.sourceKey == "missing" } }
    val bottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp + navBarBottom()

    LazyColumn(
        flingBehavior = rememberIosFlingBehavior(),
        contentPadding = PaddingValues(
            start = DesignTokens.Layout.gutterDp,
            end = DesignTokens.Layout.gutterDp,
            top = DesignTokens.Layout.trackCoverRadiusDp,
            bottom = bottomClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        item(key = "fav_nav") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                LibraryBackLink(label = "曲库", onClick = onBack)
                OutputPillBadge(activeOutput = activeOutput, onClick = onOpenOutputSheet)
            }
        }
        item(key = "fav_head") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                CoverArtwork(
                    artwork = tracks.firstOrNull()?.artwork ?: fallbackArtwork,
                    size = DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.dockHeightDp,
                    cornerRadius = DesignTokens.Layout.dockBottomMarginDp,
                    coverUrl = tracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "收藏的",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.displayLarge,
                        lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                        fontWeight = FontWeight(520),
                    )
                    Text(
                        text = "${tracks.size} 首",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.body,
                    )
                    if (playable.isNotEmpty()) {
                        PwaButton(
                            text = "播放收藏",
                            kind = PwaBtnKind.Default,
                            icon = TfIcon.Play,
                            onClick = { onPlayFromIndex(playable, 0) },
                        )
                    }
                }
            }
        }
        if (status != null) {
            item(key = "fav_status") { Text(status, color = palette.ink2, fontSize = DesignTokens.TypeSize.body) }
        }
        if (tracks.isEmpty() && status == null) {
            item(key = "fav_empty") {
                Text(
                    text = "还没有收藏。",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.body,
                    modifier = Modifier.padding(vertical = DesignTokens.Layout.controlSecondaryIconDp),
                )
            }
        } else {
            keyedItemsIndexed(
                items = tracks,
                key = { index, track -> "fav_${track.id}_$index" },
                contentType = { _, _ -> "detail_track" },
            ) { idx, track ->
                DetailTrackRow(
                    track = track,
                    indexNumber = null,
                    showAlbum = true,
                    isCurrent = track.id == currentTrackId,
                    showDivider = idx < tracks.lastIndex,
                    onClick = {
                        if (track.sourceKey != "missing")
                            onPlayFromIndex(playable, tracks.take(idx).count { it.sourceKey != "missing" })
                    },
                    onToggleFavorite = { onToggleFavorite(track.id) },
                    onOpenMenu = { onOpenTrackMenu(track) },
                )
            }
        }
    }
}

/**
 * 1:1 移植 `web/src/pages/Library.tsx:677-728` + `app.css:509-511, 593` 的 `AlbumPage`（专辑详情页）：
 * - 移动端单列纵向：全宽大正方形封面在上方独立一行；
 * - 下方大标题 `<h1>` + `.album-by`（歌手链接 + `N 首，M 分钟` + 标准 `.btn`「播放专辑」+ 右侧无底「专辑顺序 / 按标题」）；
 * - 简洁「顺序与进度」折叠行 + 编号曲目列表。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AlbumDetailScreen(
    album: Album,
    tracks: List<Track>,
    currentTrackId: String?,
    activeOutput: OutputTarget,
    onOpenOutputSheet: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onBack: () -> Unit,
    onPlayFromIndex: (List<Track>, Int) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenTrackMenu: (Track) -> Unit,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val isLive = AdminApiHelper.rememberIsLive(app)
    val scope = rememberCoroutineScope()
    val bottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp + navBarBottom()
    var sortByTitle by remember(album.id) { mutableStateOf(false) }
    var randomExcluded by remember(album.id) { mutableStateOf(false) }
    var orderedOnce by remember(album.id) { mutableStateOf(false) }
    var rememberProgress by remember(album.id) { mutableStateOf(false) }
    var resumeTrackId by remember(album.id) { mutableStateOf("") }
    var resumeIdx by remember(album.id) { mutableStateOf(-1) }
    var resumePosMs by remember(album.id) { mutableStateOf(0L) }
    val albumListId = remember(album.id) { "libalbum:${album.id}" }

    suspend fun refreshAlbumMeta() {
        if (!isLive || app == null) return
        val encAlbId = URLEncoder.encode(album.id, "UTF-8").replace("+", "%20")
        AdminApiHelper.requestJson(app, "GET", "/api/library/albums/$encAlbId").onSuccess { root ->
            randomExcluded = root.optBoolean("random_excluded", false)
            root.optJSONObject("listening")?.let { l ->
                orderedOnce = l.optBoolean("ordered", false)
                rememberProgress = l.optBoolean("remember", false)
                sortByTitle = l.optBoolean("by_title", false)
            }
            val r = root.optJSONObject("resume")
            if (r != null) {
                val tid = r.optLong("track_id", 0L)
                resumeTrackId = if (tid > 0L) tid.toString() else ""
                resumeIdx = r.optInt("index", -1)
                resumePosMs = r.optLong("position_ms", 0L)
            } else {
                resumeTrackId = ""
                resumeIdx = -1
                resumePosMs = 0L
            }
        }
    }

    // 标签页一直保活：切回来时重新读一次，别处听过的进度才是新的
    val tabActive = LocalTabActive.current
    LaunchedEffect(album.id, isLive, tabActive) {
        if (tabActive) refreshAlbumMeta()
    }

    // 连着点几个开关时一个一个存，只有最后一次存完才读回，旧回答不会盖掉新选择
    val listeningLock = remember(albumListId) { Mutex() }
    val listeningTurn = remember(albumListId) { intArrayOf(0) }

    fun syncAlbumListening(ordered: Boolean = orderedOnce, rememberProg: Boolean = rememberProgress, byTitle: Boolean = sortByTitle) {
        if (!isLive || app == null) return
        val turn = ++listeningTurn[0]
        scope.launch {
            listeningLock.withLock {
                if (turn != listeningTurn[0]) return@withLock // 后面还有更新的，带着全部开关
                val encId = URLEncoder.encode(albumListId, "UTF-8").replace("+", "%20")
                val body = JSONObject()
                    .put("ordered", ordered)
                    .put("remember", rememberProg)
                    .put("by_title", byTitle)
                AdminApiHelper.requestJson(app, "PUT", "/api/lists/$encId/listening", body)
                    .onFailure { app.playbackStore.setErrorMessage(it.message ?: "顺序与进度没有保存") }
                // 没存上时也读回服务端的设置，不留着假的开关
                if (turn == listeningTurn[0]) refreshAlbumMeta()
            }
        }
    }

    val orderedTracks = remember(tracks, sortByTitle) {
        if (!sortByTitle) tracks else TitleOrder.sorted(tracks) { it.title }
    }
    val resolvedResumeIdx = remember(orderedTracks, rememberProgress, resumeTrackId, resumeIdx) {
        if (!rememberProgress) -1
        else {
            val byId = if (resumeTrackId.isNotBlank()) orderedTracks.indexOfFirst { it.id == resumeTrackId } else -1
            when {
                orderedTracks.getOrNull(resumeIdx)?.id == resumeTrackId -> resumeIdx // 同一首重复出现时认服务端给的那一处
                byId >= 0 -> byId
                resumeIdx in orderedTracks.indices -> resumeIdx
                else -> -1
            }
        }
    }
    val hasResume = resolvedResumeIdx >= 0 && (resolvedResumeIdx > 0 || resumePosMs > 0L)
    val resumeTrack = if (hasResume) orderedTracks[resolvedResumeIdx] else null
    val activeAlbumListId = if (rememberProgress) albumListId else null
    val totalMinutes = remember(tracks) {
        (tracks.sumOf { it.durationMs } / 60_000L).coerceAtLeast(1L)
    }

    val albumCoverUrl = album.coverUrl ?: tracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
    val tabletAlbum = isTabletWidth()

    @Composable
    fun AlbumMetaBlock(modifier: Modifier = Modifier) {
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
        ) {
            Text(
                text = album.title,
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.displayLarge,
                lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                fontWeight = FontWeight(520),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = album.artist,
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.body,
                    modifier = Modifier.clickable { onOpenArtist(album.artistId) },
                )
                Text(
                    text = "${tracks.size} 首，${totalMinutes} 分钟",
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.body,
                )
                if (orderedTracks.isNotEmpty()) {
                    PwaButton(
                        text = if (hasResume) "继续播放" else "播放专辑",
                        kind = PwaBtnKind.Default,
                        icon = TfIcon.Play,
                        onClick = {
                            app?.haptics?.mediumClick()
                            if (hasResume) {
                                app?.playbackController?.playQueue(
                                    orderedTracks,
                                    resolvedResumeIdx,
                                    startFromMs = resumePosMs,
                                    playlistId = activeAlbumListId,
                                    ordered = orderedOnce,
                                ) ?: onPlayFromIndex(orderedTracks, resolvedResumeIdx)
                            } else {
                                app?.playbackController?.playQueue(
                                    orderedTracks,
                                    0,
                                    playlistId = activeAlbumListId,
                                    ordered = orderedOnce,
                                ) ?: onPlayFromIndex(orderedTracks, 0)
                            }
                        },
                    )
                }
                if (orderedTracks.size > 1) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = DesignTokens.Layout.chipHeightDp)
                            .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2))
                            .clickable {
                                val next = !sortByTitle
                                sortByTitle = next
                                syncAlbumListening(byTitle = next)
                            }
                            .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                    ) {
                        TfVectorIcon(icon = TfIcon.Queue, tint = palette.ink2, size = DesignTokens.Layout.gutterDp)
                        Text(
                            text = if (sortByTitle) "按标题" else "专辑顺序",
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                        )
                    }
                }
            }
            if (resumeTrack != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "上次听到第 ${resolvedResumeIdx + 1} 首 · ${resumeTrack.title} · ${formatDuration(resumePosMs)}",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                    PwaButton(
                        text = "从头播放",
                        kind = PwaBtnKind.Quiet,
                        small = true,
                        onClick = {
                            if (orderedTracks.isNotEmpty()) {
                                app?.playbackController?.playQueue(
                                    orderedTracks,
                                    0,
                                    playlistId = activeAlbumListId,
                                    ordered = orderedOnce,
                                ) ?: onPlayFromIndex(orderedTracks, 0)
                            }
                        },
                    )
                }
            }
        }
    }

    LazyColumn(
        flingBehavior = rememberIosFlingBehavior(),
        contentPadding = PaddingValues(
            start = DesignTokens.Layout.gutterDp,
            end = DesignTokens.Layout.gutterDp,
            top = DesignTokens.Layout.trackCoverRadiusDp,
            bottom = bottomClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        item(key = "alb_nav") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                LibraryBackLink(label = "曲库", onClick = onBack)
                OutputPillBadge(activeOutput = activeOutput, onClick = onOpenOutputSheet)
            }
        }
        if (tabletAlbum) {
            // 平板宽屏双栏专辑头：左 210dp 精致方封面 + 右大标题与播放操作，彻底消除 1000dp 巨屏封面
            item(key = "alb_tablet_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = DesignTokens.Layout.spaceMdDp),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space5xlDp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CoverArtwork(
                        artwork = album.artwork,
                        size = DesignTokens.Layout.updateGateRingDp + DesignTokens.Layout.dockHeightDp,
                        cornerRadius = DesignTokens.Layout.space2xlDp,
                        coverUrl = albumCoverUrl,
                    )
                    AlbumMetaBlock(modifier = Modifier.weight(1f))
                }
            }
        } else {
            item(key = "alb_hero") {
                CoverArtwork(
                    artwork = album.artwork,
                    size = DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.playerCoverDp,
                    cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                    coverUrl = albumCoverUrl,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f),
                )
            }
            item(key = "alb_meta") {
                AlbumMetaBlock(modifier = Modifier.fillMaxWidth())
            }
        }
        item(key = "alb_random_rule") {
            LibraryRandomRuleSection(
                noun = "专辑",
                listeningEnabled = true,
                sortByTitle = sortByTitle,
                onSortByTitleChange = {
                    sortByTitle = it
                    syncAlbumListening(byTitle = it)
                },
                randomExcluded = randomExcluded,
                onRandomExcludedChange = { ex ->
                    randomExcluded = ex
                    if (isLive && app != null) {
                        scope.launch {
                            val encId = URLEncoder.encode(albumListId, "UTF-8").replace("+", "%20")
                            AdminApiHelper.requestJson(app, "PUT", "/api/lists/$encId/random-exclusion", JSONObject().put("exclude", ex))
                        }
                    }
                },
                orderedOnce = orderedOnce,
                onOrderedOnceChange = {
                    orderedOnce = it
                    syncAlbumListening(ordered = it)
                },
                rememberProgress = rememberProgress,
                onRememberProgressChange = {
                    rememberProgress = it
                    syncAlbumListening(rememberProg = it)
                },
            )
        }
        keyedItemsIndexed(
            items = orderedTracks,
            key = { _, t -> "alb_${album.id}_${t.id}" },
            contentType = { _, _ -> "detail_track" },
        ) { idx, track ->
            DetailTrackRow(
                track = track,
                indexNumber = idx + 1,
                showAlbum = false,
                isCurrent = track.id == currentTrackId,
                showDivider = idx < orderedTracks.lastIndex,
                onClick = {
                    app?.haptics?.mediumClick()
                    app?.playbackController?.playQueue(orderedTracks, idx, playlistId = activeAlbumListId, ordered = orderedOnce)
                        ?: onPlayFromIndex(orderedTracks, idx)
                },
                onToggleFavorite = { onToggleFavorite(track.id) },
                onOpenMenu = { onOpenTrackMenu(track) },
            )
        }
    }
}

/**
 * 1:1 移植 `web/src/pages/Library.tsx:730-771` + `app.css:512` 的 `ArtistPage`（歌手详情页）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArtistDetailScreen(
    artist: Artist,
    albums: List<Album>,
    tracks: List<Track>,
    currentTrackId: String?,
    activeOutput: OutputTarget,
    onOpenOutputSheet: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onBack: () -> Unit,
    onPlayFromIndex: (List<Track>, Int) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenTrackMenu: (Track) -> Unit,
) {
    val palette = LocalPalette.current
    val bottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp + navBarBottom()
    var query by remember(artist.id) { mutableStateOf("") }
    val filteredTracks = remember(tracks, query) {
        val k = query.trim().lowercase()
        if (k.isEmpty()) tracks
        else tracks.filter {
            it.title.lowercase().contains(k) ||
                it.album.lowercase().contains(k) ||
                PinyinSearch.matches(it.title, k)
        }
    }

    LazyColumn(
        flingBehavior = rememberIosFlingBehavior(),
        contentPadding = PaddingValues(
            top = DesignTokens.Layout.trackCoverRadiusDp,
            bottom = bottomClearance,
        ),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        item(key = "art_nav") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DesignTokens.Layout.gutterDp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                LibraryBackLink(label = "曲库", onClick = onBack)
                OutputPillBadge(activeOutput = activeOutput, onClick = onOpenOutputSheet)
            }
        }
        item(key = "art_head") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DesignTokens.Layout.gutterDp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.controlSecondaryIconDp),
            ) {
                CoverArtwork(
                    artwork = artist.artwork,
                    size = DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.controlSecondaryIconDp,
                    cornerRadius = DesignTokens.Layout.trackCoverSizeDp,
                    coverUrl = artist.coverUrl ?: tracks.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                ) {
                    Text(
                        text = artist.name,
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.displayLarge,
                        lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                        fontWeight = FontWeight(520),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${tracks.size} 首，${albums.size} 张专辑",
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.body,
                        )
                        if (tracks.isNotEmpty()) {
                            PwaButton(
                                text = "播放这位歌手",
                                kind = PwaBtnKind.Default,
                                icon = TfIcon.Play,
                                onClick = { onPlayFromIndex(tracks, 0) },
                            )
                        }
                    }
                }
            }
        }

        if (albums.isNotEmpty()) {
            item(key = "art_albums") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "专辑",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.titleHero,
                        fontWeight = FontWeight(520),
                        modifier = Modifier.padding(horizontal = DesignTokens.Layout.gutterDp),
                    )
                    Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = DesignTokens.Layout.gutterDp),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                    ) {
                        keyedItems(albums, key = { it.id }, contentType = { "art_album" }) { alb ->
                            Column(
                                modifier = Modifier
                                    .width(DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.nowBarHeightDp)
                                    .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                    .clickable { onOpenAlbum(alb.id) },
                            ) {
                                CoverArtwork(
                                    artwork = alb.artwork,
                                    size = DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.nowBarHeightDp,
                                    cornerRadius = DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2,
                                    coverUrl = alb.coverUrl,
                                )
                                Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
                                Text(
                                    text = alb.title,
                                    color = palette.inkBright,
                                    fontSize = DesignTokens.TypeSize.caption,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = alb.artist,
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

        item(key = "art_songs_title") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DesignTokens.Layout.gutterDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
            ) {
                Text(
                    text = "歌曲",
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.titleHero,
                    fontWeight = FontWeight(520),
                )
                if (tracks.size > 30) {
                    CatalogFilterBar(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = "在${artist.name}的歌里找",
                    )
                }
            }
        }

        if (tracks.isEmpty()) {
            item(key = "art_empty") {
                Text(
                    text = "曲库里没有这位歌手的歌。",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.body,
                    modifier = Modifier.padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.gutterDp),
                )
            }
        } else if (filteredTracks.isEmpty()) {
            item(key = "art_no_match") {
                Text(
                    text = "没有找到。",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.body,
                    modifier = Modifier.padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.gutterDp),
                )
            }
        } else {
            keyedItemsIndexed(
                items = filteredTracks,
                key = { _, t -> "art_${artist.id}_${t.id}" },
                contentType = { _, _ -> "detail_track" },
            ) { idx, track ->
                Box(modifier = Modifier.padding(horizontal = DesignTokens.Layout.gutterDp)) {
                    DetailTrackRow(
                        track = track,
                        indexNumber = null,
                        showAlbum = true,
                        isCurrent = track.id == currentTrackId,
                        showDivider = idx < filteredTracks.lastIndex,
                        onClick = { onPlayFromIndex(filteredTracks, idx) },
                        onToggleFavorite = { onToggleFavorite(track.id) },
                        onOpenMenu = { onOpenTrackMenu(track) },
                    )
                }
            }
        }
    }
}

/**
 * 1:1 复刻 PWA `<details className="st-more playlist-listening">`（`Library.tsx:302-342`）：
 * 简洁无厚重卡片壳，点击展开/收起。
 */
@Composable
private fun LibraryRandomRuleSection(
    noun: String,
    listeningEnabled: Boolean,
    sortByTitle: Boolean,
    onSortByTitleChange: (Boolean) -> Unit,
    randomExcluded: Boolean? = null,
    onRandomExcludedChange: ((Boolean) -> Unit)? = null,
    orderedOnce: Boolean? = null,
    onOrderedOnceChange: ((Boolean) -> Unit)? = null,
    rememberProgress: Boolean? = null,
    onRememberProgressChange: ((Boolean) -> Unit)? = null,
) {
    val palette = LocalPalette.current
    var expanded by remember { mutableStateOf(false) }
    var localRandomExcluded by remember { mutableStateOf(false) }
    var localOrderedOnce by remember { mutableStateOf(false) }
    var localRememberProgress by remember { mutableStateOf(false) }
    val curRandomExcluded = randomExcluded ?: localRandomExcluded
    val curOrderedOnce = orderedOnce ?: localOrderedOnce
    val curRememberProgress = rememberProgress ?: localRememberProgress

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
        ) {
            Text(
                text = if (expanded) "▾" else "▸",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
            )
            Text(
                text = if (listeningEnabled) "顺序与进度" else "随机播放设置",
                color = palette.ink2,
                fontSize = DesignTokens.TypeSize.caption,
                fontWeight = FontWeight.Medium,
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(spring(dampingRatio = 0.86f, stiffness = 420f)) + fadeIn(tween(180)),
            exit = shrinkVertically(spring(dampingRatio = 0.90f, stiffness = 460f)) + fadeOut(tween(140)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
            ) {
                RuleSwitchItem(
                    title = "其中的曲目不参与音乐随机",
                    subtitle = "适合故事、有声书等${noun}。主动播放这张${noun}照常。",
                    checked = curRandomExcluded,
                    onCheckedChange = {
                        localRandomExcluded = it
                        onRandomExcludedChange?.invoke(it)
                    },
                )
                if (listeningEnabled) {
                    RuleSwitchItem(
                        title = "按顺序播放一次",
                        subtitle = "播放到这张${noun}的最后一首就停。",
                        checked = curOrderedOnce,
                        onCheckedChange = {
                            localOrderedOnce = it
                            onOrderedOnceChange?.invoke(it)
                        },
                    )
                    RuleSwitchItem(
                        title = "跨设备记住播放进度",
                        subtitle = "记住上次的曲目和位置，听完一集就从下一集继续。",
                        checked = curRememberProgress,
                        onCheckedChange = {
                            localRememberProgress = it
                            onRememberProgressChange?.invoke(it)
                        },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "曲目排序",
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = FontWeight.Medium,
                        )
                        PwaKindChips(
                            options = listOf("${noun}原顺序", "按名称和集数"),
                            selected = if (sortByTitle) "按名称和集数" else "${noun}原顺序",
                            onSelect = { onSortByTitleChange(it == "按名称和集数") },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleSwitchItem(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.caption,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.micro,
            )
        }
        Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
        TfSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun DetailTrackRow(
    track: Track,
    indexNumber: Int?,
    showAlbum: Boolean,
    isCurrent: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    val palette = LocalPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = DesignTokens.Layout.dockHeightDp)
                .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                .clickable(onClick = onClick)
                .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (indexNumber != null) {
                Box(
                    modifier = Modifier.width(DesignTokens.Layout.chipHeightDp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isCurrent) {
                        PlayingEqBars(color = palette.stone)
                    } else {
                        // 1:1 对齐 PWA app.css:687 `.play-btn { background: var(--ink); color: var(--ink-inv); }`
                        Box(
                            modifier = Modifier
                                .size(DesignTokens.Layout.dockLensRadiusDp)
                                .clip(CircleShape)
                                .background(palette.ink)
                                .clickable(onClick = onClick),
                            contentAlignment = Alignment.Center,
                        ) {
                            TfVectorIcon(
                                icon = TfIcon.Play,
                                tint = palette.inkInv,
                                size = DesignTokens.Layout.dockBottomMarginDp,
                                modifier = Modifier.offset(x = DesignTokens.Glass.borderWidth),
                            )
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.size(DesignTokens.Layout.trackCoverSizeDp)) {
                    CoverArtwork(
                        artwork = track.artwork,
                        size = DesignTokens.Layout.trackCoverSizeDp,
                        cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                        coverUrl = track.coverUrl,
                    )
                    if (isCurrent) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                .background(palette.bg.copy(alpha = 0.55f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            PlayingEqBars(color = palette.stone)
                        }
                    }
                    // 1:1 对齐 PWA app.css:687 `.play-btn { background: var(--ink); color: var(--ink-inv); }`
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(
                                x = DesignTokens.Layout.dockCapsulePaddingDp,
                                y = DesignTokens.Layout.dockCapsulePaddingDp,
                            )
                            .size(DesignTokens.Layout.dockLensRadiusDp - DesignTokens.Layout.sheetHandleHeightDp)
                            .clip(CircleShape)
                            .background(palette.ink)
                            .clickable(onClick = onClick),
                        contentAlignment = Alignment.Center,
                    ) {
                        TfVectorIcon(
                            icon = TfIcon.Play,
                            tint = palette.inkInv,
                            size = DesignTokens.Layout.playerCoverRadiusDp,
                            modifier = Modifier.offset(x = DesignTokens.Glass.borderWidth),
                        )
                    }
                }
            }
            Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = if (isCurrent) palette.stone else palette.inkBright,
                    fontSize = DesignTokens.TypeSize.body,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp / 2))
                val meta = buildString {
                    append(track.artist)
                    if (showAlbum && track.album.isNotBlank()) append(" · ${track.album}")
                    append(" · ${formatDuration(track.durationMs)}")
                }
                Text(
                    text = meta,
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .size(DesignTokens.Layout.sheetHandleWidthDp)
                    .clip(CircleShape)
                    .clickable(onClick = onToggleFavorite),
                contentAlignment = Alignment.Center,
            ) {
                TfVectorIcon(
                    icon = if (track.isFavorite) TfIcon.HeartFilled else TfIcon.HeartOutline,
                    tint = if (track.isFavorite) palette.heart else palette.ink3,
                    size = DesignTokens.Layout.gutterDp,
                )
            }
            Box(
                modifier = Modifier
                    .size(DesignTokens.Layout.sheetHandleWidthDp)
                    .clip(CircleShape)
                    .clickable(onClick = onOpenMenu),
                contentAlignment = Alignment.Center,
            ) {
                TfVectorIcon(icon = TfIcon.MoreDots, tint = palette.ink3, size = DesignTokens.Layout.gutterDp)
            }
        }
        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DesignTokens.Glass.borderWidth * 0.5f)
                    .background(palette.lineSoft),
            )
        }
    }
}
