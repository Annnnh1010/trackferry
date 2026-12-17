package com.trackferry.nativeapp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.core.ListRules
import com.trackferry.nativeapp.core.SourceCatalog
import com.trackferry.nativeapp.design.TfSwitch
import com.trackferry.nativeapp.network.AdminApiHelper
import com.trackferry.nativeapp.network.LiveSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.trackferry.nativeapp.core.EqPresets
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.GlassBottomSheet
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfSlider
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.ThemePreset
import com.trackferry.nativeapp.model.CommentItem
import com.trackferry.nativeapp.model.OutputKind
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.PlayHistoryEntry
import com.trackferry.nativeapp.model.PlaybackSnapshot
import com.trackferry.nativeapp.model.Playlist
import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.player.EqState
import com.trackferry.nativeapp.stage.CoverArtwork
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 全局多级弹窗路由栈节点：
 * 栈顶决定当前唯一渲染的 `GlassBottomSheet`，栈深度 > 1 时自动展示左上角返回按钮。
 */
sealed interface SheetRoute {
    data object Experience : SheetRoute
    data object PlaybackMembers : SheetRoute
    data object PlayerSettings : SheetRoute
    data object Sound : SheetRoute
    data object Sleep : SheetRoute
    data object Account : SheetRoute
    data object Downloads : SheetRoute
    data object Queue : SheetRoute
    data object Eq : SheetRoute
    data class Quality(val track: Track? = null) : SheetRoute
    data object Comments : SheetRoute
    data object Output : SheetRoute
    data object SwitchOutput : SheetRoute
    data object Theme : SheetRoute
    data object History : SheetRoute
    data class TrackMenu(
        val track: Track,
        val fromPlaylistId: String? = null,
        val fromPlaylistName: String? = null,
    ) : SheetRoute
    data class AddToPlaylist(val track: Track) : SheetRoute
    data class CreatePlaylist(val pendingTrack: Track? = null) : SheetRoute
    data class RecordDetail(val entry: PlayHistoryEntry) : SheetRoute
}

enum class ThemeModeOption(val label: String) {
    System("跟随系统"),
    Light("浅色"),
    Dark("深色"),
}

private data class ThemePresetCardMeta(
    val preset: ThemePreset,
    val note: String,
    val swatches: List<Color>,
)

private val LIGHT_THEME_CARDS = listOf(
    ThemePresetCardMeta(
        preset = ThemePreset.Mist,
        note = "清冷微青与琉璃海青",
        swatches = listOf(Color(0xFFEFF4F3), Color(0xFF152328), Color(0xFF3C7C86)),
    ),
    ThemePresetCardMeta(
        preset = ThemePreset.Paper,
        note = "温润纸色与朱砂锦鲤橘",
        swatches = listOf(Color(0xFFF7F3EB), Color(0xFF26211C), Color(0xFFA8613A)),
    ),
)

private val DARK_THEME_CARDS = listOf(
    ThemePresetCardMeta(
        preset = ThemePreset.Night,
        note = "深青夜水与琥珀灯火",
        swatches = listOf(Color(0xFF0D1417), Color(0xFFF6F3EC), Color(0xFFF4C95D)),
    ),
    ThemePresetCardMeta(
        preset = ThemePreset.Obsidian,
        note = "暗室 OLED 极净黑底",
        swatches = listOf(Color(0xFF040506), Color(0xFFF2F0EA), Color(0xFFF0C050)),
    ),
)

internal fun formatTrackDurationText(ms: Long): String {
    if (ms <= 0L) return ""
    val totalSec = (ms / 1000L).toInt()
    val min = totalSec / 60
    val sec = totalSec % 60
    return String.format(Locale.US, "%d:%02d", min, sec)
}

internal fun formatHistoryMoment(playedAtMs: Long): String {
    val nowCal = Calendar.getInstance()
    val cal = Calendar.getInstance().apply { timeInMillis = playedAtMs }
    val sameYear = cal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)
    val dayDiff = nowCal.get(Calendar.DAY_OF_YEAR) - cal.get(Calendar.DAY_OF_YEAR)
    val dayLabel = when {
        sameYear && dayDiff == 0 -> "今天"
        sameYear && dayDiff == 1 -> "昨天"
        else -> SimpleDateFormat("M月d日", Locale.CHINA).format(Date(playedAtMs))
    }
    val clockLabel = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(playedAtMs))
    return "$dayLabel $clockLabel"
}

/**
 * 统一弹窗选项行规范（1:1 对齐 `web/src/app.css:957-961` `.picks button`）：
 * - 未选中：完全透明无卡片背景、无边框；
 * - 选中态：圆角 24dp 柔亮悬浮胶囊底 + 极淡描边 + 文字保持主色 + 右侧 `stone` 色对勾。
 */
@Composable
internal fun SheetOptionRow(
    selected: Boolean = false,
    showCheckWhenSelected: Boolean = true,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.chipRadiusDp)
    val bgColor = if (selected) {
        if (palette.isDark) palette.ink.copy(alpha = 0.11f) else palette.sheetSolid.copy(alpha = 0.88f)
    } else {
        Color.Transparent
    }
    val borderMod = if (selected) {
        Modifier.border(
            width = DesignTokens.Glass.borderWidth,
            color = palette.ink.copy(alpha = if (palette.isDark) 0.12f else 0.08f),
            shape = shape,
        )
    } else {
        Modifier
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = DesignTokens.Layout.dockHeightDp)
            .clip(shape)
            .background(bgColor)
            .then(borderMod)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        if (selected && showCheckWhenSelected) {
            Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
            TfVectorIcon(icon = TfIcon.Check, tint = palette.stone, size = DesignTokens.Layout.gutterDp)
        }
    }
}

/**
 * 1. 播放列表抽屉（严格对齐 `Queue.tsx`）
 */
@Composable
fun QueueBottomSheet(
    visible: Boolean,
    playback: PlaybackSnapshot,
    outputName: String = "本机",
    playlistName: String = "",
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onSelectIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (Int) -> Unit,
    onKeepCurrentOnly: () -> Unit,
    onStopPlayback: () -> Unit,
) {
    GlassBottomSheet(
        visible = visible,
        title = "播放列表",
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        QueueSheetContent(
            resetKey = visible,
            playback = playback,
            outputName = outputName,
            playlistName = playlistName,
            onDismiss = onDismiss,
            onSelectIndex = onSelectIndex,
            onMoveItem = onMoveItem,
            onRemoveItem = onRemoveItem,
            onKeepCurrentOnly = onKeepCurrentOnly,
            onStopPlayback = onStopPlayback,
        )
    }
}

private data class RemoteQueueRow(
    val key: String,
    val title: String,
    val artist: String,
    val coverUrl: String?,
    val durationMs: Long,
    val source: String,
    val origin: String,
    val online: String,
    val automatic: Boolean,
    val wish: Long,
    val slotAt: Int,
    val slotId: Long,
)

@Composable
internal fun QueueSheetContent(
    resetKey: Any?,
    playback: PlaybackSnapshot,
    outputName: String = "本机",
    playlistName: String = "",
    outputTarget: OutputTarget? = null,
    onDismiss: () -> Unit,
    onSelectIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (Int) -> Unit,
    onKeepCurrentOnly: () -> Unit,
    onStopPlayback: () -> Unit,
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val isLive = AdminApiHelper.rememberIsLive(app)
    if (outputTarget != null && outputTarget.kind == OutputKind.XiaoAi && isLive && app != null) {
        SpeakerQueueSheetContent(
            app = app,
            deviceId = outputTarget.id,
            deviceName = outputTarget.name,
            playback = playback,
            onDismiss = onDismiss,
            onStopPlayback = onStopPlayback,
        )
        return
    }
    val palette = LocalPalette.current
    var editingOrder by remember(resetKey) { mutableStateOf(false) }

    val currentTrack = playback.currentTrack
    // 「接下来」按 ListRules 排（各端同一份规则），一次显示 ListRules.PAGE 首，滑到底再加；调整顺序时只列当前之后的
    var shown by remember(resetKey) { mutableIntStateOf(ListRules.PAGE) }
    val comingAll = remember(playback.queue, playback.currentIndex, playback.playMode, editingOrder) {
        val order = if (editingOrder) ((playback.currentIndex + 1)..playback.queue.lastIndex).toList()
        else ListRules.upcoming(playback.queue.size, playback.currentIndex, playback.playMode.wire)
        order.map { it to playback.queue[it] }
    }
    val upcomingEntries = comingAll.take(shown)

    Column(modifier = Modifier.fillMaxWidth()) {
        // 顶行：左侧 `本机　歌单名`，右侧 `顺序播放　N 首`
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = listOf(outputName, playlistName).filter { it.isNotBlank() }.joinToString("　"),
                color = palette.ink2,
                fontSize = DesignTokens.TypeSize.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "${playback.playMode.label}　${playback.queue.size} 首",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
            )
        }

        // 工具栏（1:1 复刻 app.css:1115-1119 .q-tools：7dp 微圆角浅底无边框按钮，不用垃圾药丸胶囊）
        if (playback.queue.size > 1 && playback.outputTargetId == "local") {
            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                if (upcomingEntries.size > 1) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                            .background(palette.ink.copy(alpha = if (editingOrder) 0.15f else 0.07f))
                            .clickable { editingOrder = !editingOrder }
                            .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.sheetHandleHeightDp),
                    ) {
                        Text(
                            text = if (editingOrder) "完成排序" else "调整顺序",
                            color = palette.ink,
                            fontSize = DesignTokens.TypeSize.caption,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                        .background(palette.ink.copy(alpha = 0.07f))
                        .clickable {
                            editingOrder = false
                            onKeepCurrentOnly()
                        }
                        .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.sheetHandleHeightDp),
                ) {
                    Text(
                        text = "仅保留当前曲目",
                        color = palette.ink,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 310.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (currentTrack != null) {
                item(key = "section-now") {
                    Text(
                        text = "正在播放",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.micro,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                item(key = "current-${currentTrack.id}") {
                    SheetOptionRow(
                        selected = true,
                        showCheckWhenSelected = false,
                    ) {
                        CoverArtwork(artwork = currentTrack.artwork, size = 40.dp, cornerRadius = 10.dp, coverUrl = currentTrack.coverUrl)
                        Spacer(Modifier.width(12.dp))
                        if (playback.isPlaying) {
                            QueueEqBars(tint = palette.stone)
                            Spacer(Modifier.width(8.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = currentTrack.title,
                                color = palette.stone,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val curSrc = currentTrack.sourceKey.trim()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                            ) {
                                if (curSrc.isNotBlank() && curSrc != "library" && curSrc != "missing") {
                                    SourceBadgeIcon(
                                        source = curSrc,
                                        origin = currentTrack.origin.ifBlank { null },
                                        size = DesignTokens.Layout.dockBottomMarginDp,
                                    )
                                }
                                Text(
                                    text = currentTrack.artist,
                                    color = palette.ink2,
                                    fontSize = DesignTokens.TypeSize.micro,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }
                        }
                        if (playback.queue.size > 1) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .clickable { onRemoveItem(playback.currentIndex) },
                                contentAlignment = Alignment.Center,
                            ) {
                                TfVectorIcon(icon = TfIcon.Close, tint = palette.ink3, size = 15.dp)
                            }
                        }
                    }
                }
            }

            if (upcomingEntries.isNotEmpty()) {
                item(key = "section-next") {
                    Text(
                        text = "接下来",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.micro,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                    )
                }
                keyedItemsIndexed(upcomingEntries, key = { pos, (origIdx, t) -> "${t.id}_${origIdx}_$pos" }) { pos, (origIdx, track) ->
                    SheetOptionRow(
                        selected = false,
                        onClick = { onSelectIndex(origIdx) },
                    ) {
                        CoverArtwork(artwork = track.artwork, size = 40.dp, cornerRadius = 10.dp, coverUrl = track.coverUrl)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                color = palette.ink,
                                fontSize = DesignTokens.TypeSize.body,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val dur = formatTrackDurationText(track.durationMs)
                            val rowSrc = track.sourceKey.trim()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                            ) {
                                if (rowSrc.isNotBlank() && rowSrc != "library" && rowSrc != "missing") {
                                    SourceBadgeIcon(
                                        source = rowSrc,
                                        origin = track.origin.ifBlank { null },
                                        size = DesignTokens.Layout.dockBottomMarginDp,
                                    )
                                }
                                Text(
                                    text = listOf(track.artist, dur).filter { it.isNotBlank() }.joinToString("　"),
                                    color = palette.ink2,
                                    fontSize = DesignTokens.TypeSize.micro,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }
                        }
                        if (editingOrder) {
                            val canUp = pos > 0
                            val canDown = pos < upcomingEntries.lastIndex
                            Text(
                                text = "↑",
                                color = if (canUp) palette.ink else palette.ink3.copy(alpha = 0.35f),
                                fontSize = 15.sp,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable(enabled = canUp) {
                                        val targetOrig = upcomingEntries[pos - 1].first
                                        onMoveItem(origIdx, targetOrig)
                                    }
                                    .padding(horizontal = 7.dp, vertical = 4.dp),
                            )
                            Text(
                                text = "↓",
                                color = if (canDown) palette.ink else palette.ink3.copy(alpha = 0.35f),
                                fontSize = 15.sp,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable(enabled = canDown) {
                                        val targetOrig = upcomingEntries[pos + 1].first
                                        onMoveItem(origIdx, targetOrig)
                                    }
                                    .padding(horizontal = 7.dp, vertical = 4.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .clickable { onRemoveItem(origIdx) },
                            contentAlignment = Alignment.Center,
                        ) {
                            TfVectorIcon(icon = TfIcon.Close, tint = palette.ink3, size = 15.dp)
                        }
                    }
                }
                if (comingAll.size > shown) item(key = "more-$shown") {
                    LaunchedEffect(Unit) { shown += ListRules.PAGE }
                }
            } else if (currentTrack != null) {
                item(key = "no-more") {
                    Text(
                        text = "后面没有歌了",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            } else {
                item(key = "empty-queue") {
                    Text(
                        text = "没有在放的歌",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            }
        }

        if (playback.queue.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(palette.danger.copy(alpha = 0.14f))
                    .border(1.dp, palette.danger.copy(alpha = 0.32f), RoundedCornerShape(20.dp))
                    .clickable {
                        onStopPlayback()
                        onDismiss()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "停止播放",
                    color = palette.bad,
                    fontSize = DesignTokens.TypeSize.body,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "移出只影响这次播放，不会动歌单和曲库。",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.micro,
            )
        }
    }
}

@Composable
private fun QueueEqBars(tint: Color) {
    val transition = rememberInfiniteTransition(label = "QueueEq")
    val b1 by transition.animateFloat(0.25f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "q1")
    val b2 by transition.animateFloat(0.9f, 0.25f, infiniteRepeatable(tween(540), RepeatMode.Reverse), label = "q2")
    val b3 by transition.animateFloat(0.4f, 0.95f, infiniteRepeatable(tween(480), RepeatMode.Reverse), label = "q3")
    Canvas(modifier = Modifier.size(width = 12.dp, height = 13.dp)) {
        val bw = 2.dp.toPx()
        val gap = 2.dp.toPx()
        listOf(b1, b2, b3).forEachIndexed { idx, frac ->
            val x = idx * (bw + gap) + bw / 2f
            drawLine(
                color = tint,
                start = Offset(x, size.height),
                end = Offset(x, size.height * (1f - frac)),
                strokeWidth = bw,
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * 2. 曲目更多操作抽屉（严格对齐 `TrackMenu.tsx` & `app.css:1041-1045`）：
 * - 输出选择行「播放到 本机 ▾」可压入二级 `Output` 弹窗；
 * - 双并排大按钮高度 52dp、圆角 20dp（左：反色 `ink` 底 + `inkInv` 字，右：液态玻璃高亮底）；
 * - 下方列表项统一最小高度 58dp、圆角 20dp、内边距 14dp/10dp。
 */
@Composable
fun TrackMenuBottomSheet(
    visible: Boolean,
    track: Track?,
    activeOutputName: String,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onOpenOutputSheet: () -> Unit,
    onPlayNow: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToTail: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onViewAlbum: (Track) -> Unit,
    onViewArtist: (Track) -> Unit,
) {
    val subtitle = remember(track) {
        if (track == null) ""
        else listOf(track.artist, formatTrackDurationText(track.durationMs)).filter { it.isNotBlank() }.joinToString("　")
    }

    GlassBottomSheet(
        visible = visible && track != null,
        title = track?.title.orEmpty(),
        subtitle = subtitle,
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        if (track == null) return@GlassBottomSheet
        TrackMenuSheetContent(
            track = track,
            activeOutputName = activeOutputName,
            onDismiss = onDismiss,
            onOpenOutputSheet = onOpenOutputSheet,
            onPlayNow = onPlayNow,
            onPlayNext = onPlayNext,
            onAddToTail = onAddToTail,
            onAddToPlaylist = onAddToPlaylist,
            onViewAlbum = onViewAlbum,
            onViewArtist = onViewArtist,
        )
    }
}

@Composable
internal fun TrackMenuSheetContent(
    track: Track,
    activeOutputName: String,
    onDismiss: () -> Unit,
    onOpenOutputSheet: () -> Unit,
    onPlayNow: (Track) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToTail: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onToggleFavorite: ((Track) -> Unit)? = null,
    onOpenVersions: (() -> Unit)? = null,
    fromPlaylistName: String? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onSearchTrack: ((Track) -> Unit)? = null,
    onViewAlbum: (Track) -> Unit,
    onViewArtist: (Track) -> Unit,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val scope = rememberCoroutineScope()
    var acquireNote by remember(track.id) { mutableStateOf<String?>(null) }
    var acquireBusy by remember(track.id) { mutableStateOf(false) }
    val isOnlineTrack = track.sourceKey != "library" && track.sourceKey.isNotBlank()
    val artists = remember(track.artist) {
        track.artist.split("/", "、", "&", " feat. ", " ft. ", " Feat. ")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }
    val glassHiBg = if (palette.isDark) Color.White.copy(alpha = 0.13f) else Color.White.copy(alpha = 0.80f)
    val glassHiRim = if (palette.isDark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.95f)

    Column(modifier = Modifier.fillMaxWidth()) {
        // 输出选择行：点击压入二级 Output 弹窗
        if (!LocalListening.current) SheetOptionRow(
            selected = false,
            onClick = onOpenOutputSheet,
        ) {
            Text(
                text = "播放到",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = activeOutputName,
                color = palette.ink,
                fontSize = DesignTokens.TypeSize.body,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TfVectorIcon(icon = TfIcon.ChevronDown, tint = palette.ink3, size = 16.dp)
        }

        Spacer(Modifier.height(12.dp))

        // 并排双大按钮（严格对齐 app.css:1042：高 52dp，圆角 20dp）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 左按钮：高对比反色 palette.ink 底 + palette.inkInv 字
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(palette.ink)
                    .clickable {
                        onPlayNow(track)
                        onDismiss()
                    },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TfVectorIcon(icon = TfIcon.Play, tint = palette.inkInv, size = 17.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "从这首开始",
                    color = palette.inkInv,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            // 右按钮：液态玻璃高亮底
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(glassHiBg)
                    .border(1.dp, glassHiRim, RoundedCornerShape(20.dp))
                    .clickable {
                        onPlayNext(track)
                        onDismiss()
                    },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TfVectorIcon(icon = TfIcon.Queue, tint = palette.ink, size = 17.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "下一首放",
                    color = palette.ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // 下方列表：「放到队尾」「加入歌单」「看专辑」「看歌手」
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TrackMenuActionRow(
                icon = TfIcon.Queue,
                label = "放到队尾",
                onClick = {
                    onAddToTail(track)
                    onDismiss()
                },
            )
            TrackMenuActionRow(
                icon = TfIcon.AddToPlaylist,
                label = "加入歌单",
                onClick = { onAddToPlaylist(track) },
            )
            if (onToggleFavorite != null) {
                TrackMenuActionRow(
                    icon = if (track.isFavorite) TfIcon.HeartFilled else TfIcon.HeartOutline,
                    label = if (track.isFavorite) "取消收藏" else "加入我的收藏",
                    onClick = {
                        onToggleFavorite(track)
                        onDismiss()
                    },
                )
            }
            if (onOpenVersions != null) {
                TrackMenuActionRow(
                    icon = TfIcon.Sliders,
                    label = "换个版本",
                    detail = track.sourcePlatform,
                    onClick = { onOpenVersions() },
                )
            }
            if (isOnlineTrack && !LocalListening.current) {
                TrackMenuActionRow(
                    icon = TfIcon.Download,
                    label = acquireNote ?: "转存到曲库",
                    onClick = {
                        if (acquireBusy) return@TrackMenuActionRow
                        if (!AdminApiHelper.isLive(app)) {
                            acquireNote = "已加入转存队列（演示）"
                        } else {
                            acquireBusy = true
                            acquireNote = "正在提交转存…"
                            scope.launch {
                                val cleanKey = track.id.removePrefix("online:").let { raw ->
                                    if (raw.contains(':')) raw else "${track.sourceKey}:$raw"
                                }
                                val songObj = JSONObject()
                                    .put("key", cleanKey)
                                    .put("title", track.title)
                                    .put("artist", track.artist)
                                    .put("album", track.album)
                                val body = JSONObject().put("songs", JSONArray().put(songObj))
                                AdminApiHelper.requestJson(app, "POST", "/api/acquire/tasks", body)
                                    .onSuccess { res ->
                                        val firstStatus = res.optJSONArray("tasks")?.optJSONObject(0)?.optString("status").orEmpty()
                                        acquireNote = if (firstStatus == "existed") "曲库里已经有了" else "已加入转存队列"
                                    }
                                    .onFailure { acquireNote = it.message ?: "转存提交失败" }
                                acquireBusy = false
                            }
                        }
                    },
                )
            }
            if (track.album.isNotBlank()) {
                TrackMenuActionRow(
                    icon = TfIcon.ChevronRight,
                    label = "看专辑",
                    detail = track.album,
                    onClick = {
                        onDismiss()
                        onViewAlbum(track)
                    },
                )
            }
            if (artists.size > 1) {
                artists.forEach { singer ->
                    TrackMenuActionRow(
                        icon = TfIcon.ChevronRight,
                        label = "看歌手",
                        detail = singer,
                        onClick = {
                            onDismiss()
                            onViewArtist(track.copy(artist = singer))
                        },
                    )
                }
            } else if (track.artist.isNotBlank()) {
                TrackMenuActionRow(
                    icon = TfIcon.ChevronRight,
                    label = "看歌手",
                    detail = track.artist,
                    onClick = {
                        onDismiss()
                        onViewArtist(track)
                    },
                )
            }
            if (onSearchTrack != null && (isOnlineTrack || track.sourceKey == "missing")) {
                TrackMenuActionRow(
                    icon = TfIcon.Search,
                    label = "去搜一下",
                    detail = if (track.sourceKey == "missing") "在线的平台都没找到能放的" else "换个版本",
                    onClick = {
                        onDismiss()
                        onSearchTrack(track)
                    },
                )
            }
            if (LocalListening.current && app != null && track.id.toLongOrNull() != null) {
                val downloaded = app.repository.library.collectAsState().value.downloadedTrackIds.contains(track.id)
                TrackMenuActionRow(icon = TfIcon.Download, label = if (downloaded) "移除下载" else "下载",
                    onClick = { app.repository.toggleDownload(track.id); onDismiss() })
            }
            if (fromPlaylistName != null && onRemoveFromPlaylist != null) {
                TrackMenuActionRow(
                    icon = TfIcon.Close,
                    label = "从这个歌单移除",
                    detail = fromPlaylistName,
                    danger = true,
                    onClick = {
                        onRemoveFromPlaylist()
                        onDismiss()
                    },
                )
            }
        }
    }
}

@Composable
private fun TrackMenuActionRow(
    icon: TfIcon,
    label: String,
    detail: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    SheetOptionRow(
        selected = false,
        onClick = onClick,
    ) {
        TfVectorIcon(icon = icon, tint = if (danger) palette.bad else palette.ink2, size = 19.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            color = if (danger) palette.bad else palette.ink,
            fontSize = DesignTokens.TypeSize.body,
            fontWeight = FontWeight.Medium,
        )
        if (!detail.isNullOrBlank()) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = detail,
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 3. 外观主题抽屉（严格对齐 `ThemeButton.tsx`）
 */
@Composable
fun ThemeBottomSheet(
    visible: Boolean,
    currentPreset: ThemePreset,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onSelectPreset: (ThemePreset) -> Unit,
) {
    GlassBottomSheet(
        visible = visible,
        title = "外观",
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        ThemeSheetContent(
            resetKey = visible,
            currentPreset = currentPreset,
            onSelectPreset = onSelectPreset,
        )
    }
}

@Composable
internal fun ThemeSheetContent(
    resetKey: Any?,
    themeMode: String = "system",
    lightPreset: ThemePreset = ThemePreset.Mist,
    darkPreset: ThemePreset = ThemePreset.Night,
    currentPreset: ThemePreset,
    onSelectMode: ((String) -> Unit)? = null,
    onSelectPreset: (ThemePreset) -> Unit,
) {
    val palette = LocalPalette.current
    val systemDark = isSystemInDarkTheme()
    val mode = when (themeMode) {
        "light" -> ThemeModeOption.Light
        "dark" -> ThemeModeOption.Dark
        else -> ThemeModeOption.System
    }

    val hintText = when (mode) {
        ThemeModeOption.System -> "跟随系统 · 当前「${currentPreset.label}」"
        ThemeModeOption.Light -> "固定浅色 · 当前「${currentPreset.label}」"
        ThemeModeOption.Dark -> "固定深色 · 当前「${currentPreset.label}」"
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 分段控制：「跟随系统 / 浅色 / 深色」
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(palette.elevated.copy(alpha = 0.72f))
                .border(1.dp, palette.lineSoft, RoundedCornerShape(20.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ThemeModeOption.entries.forEach { option ->
                val selected = mode == option
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (selected) palette.stone else Color.Transparent)
                        .clickable {
                            val key = when (option) {
                                ThemeModeOption.System -> "system"
                                ThemeModeOption.Light -> "light"
                                ThemeModeOption.Dark -> "dark"
                            }
                            if (onSelectMode != null) {
                                onSelectMode(key)
                            } else {
                                val next = when (option) {
                                    ThemeModeOption.System -> if (systemDark) darkPreset else lightPreset
                                    ThemeModeOption.Light -> lightPreset
                                    ThemeModeOption.Dark -> darkPreset
                                }
                                onSelectPreset(next)
                            }
                        }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = option.label,
                        color = if (selected) palette.inkOnStone else palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = hintText,
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.micro,
        )

        Spacer(Modifier.height(14.dp))
        Text(
            text = "日间主题",
            color = palette.ink2,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LIGHT_THEME_CARDS.forEach { meta ->
                ThemePresetCard(
                    meta = meta,
                    selected = lightPreset == meta.preset && (currentPreset == meta.preset || mode == ThemeModeOption.System),
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectPreset(meta.preset) },
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "夜间主题",
            color = palette.ink2,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DARK_THEME_CARDS.forEach { meta ->
                ThemePresetCard(
                    meta = meta,
                    selected = darkPreset == meta.preset && (currentPreset == meta.preset || mode == ThemeModeOption.System),
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectPreset(meta.preset) },
                )
            }
        }
    }
}

@Composable
private fun ThemePresetCard(
    meta: ThemePresetCardMeta,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) palette.stone.copy(alpha = 0.14f) else palette.elevated.copy(alpha = 0.55f))
            .border(
                width = 1.dp,
                color = if (selected) palette.stone.copy(alpha = 0.55f) else palette.lineSoft,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                meta.swatches.forEach { color ->
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(color)
                            .border(0.8.dp, palette.line, CircleShape),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (selected) {
                TfVectorIcon(icon = TfIcon.Check, tint = palette.stone, size = 15.dp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = meta.preset.label,
            color = if (selected) palette.stone else palette.ink,
            fontSize = DesignTokens.TypeSize.body,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = meta.note,
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.micro,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 4. 乐评抽屉（严格对齐 `Comments.tsx` `TalkSheet`）
 */
@Composable
fun CommentsBottomSheet(
    visible: Boolean,
    trackTitle: String,
    trackArtist: String = "",
    comments: List<CommentItem>,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onToggleLike: (String) -> Unit,
) {
    GlassBottomSheet(
        visible = visible,
        title = "热评",
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        CommentsSheetContent(
            resetKey = visible,
            trackTitle = trackTitle,
            trackArtist = trackArtist,
            comments = comments,
            onToggleLike = onToggleLike,
        )
    }
}

@Composable
internal fun CommentsSheetContent(
    resetKey: Any?,
    trackTitle: String,
    trackArtist: String = "",
    trackOnlineKey: String? = null,
    comments: List<CommentItem>,
    @Suppress("UNUSED_PARAMETER") onToggleLike: (String) -> Unit = {},
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val scope = rememberCoroutineScope()
    var activeTab by remember(resetKey) { mutableStateOf("hot") }
    var expandedIds by remember(resetKey) { mutableStateOf(emptySet<String>()) }
    var foldableIds by remember(resetKey) { mutableStateOf(emptySet<String>()) }
    val listState = rememberLazyListState()

    val isLive = AdminApiHelper.rememberIsLive(app)
    var remoteItems by remember(resetKey, trackTitle, trackArtist, trackOnlineKey) { mutableStateOf<List<CommentItem>?>(null) }
    var remoteTotal by remember(resetKey, trackTitle, trackArtist, trackOnlineKey) { mutableStateOf(0L) }
    var remoteMore by remember(resetKey, trackTitle, trackArtist, trackOnlineKey) { mutableStateOf(false) }
    var remoteNext by remember(resetKey, trackTitle, trackArtist, trackOnlineKey) { mutableStateOf(0) }
    var loadingPage by remember(resetKey, trackTitle, trackArtist, trackOnlineKey) { mutableStateOf(false) }

    LaunchedEffect(activeTab, trackTitle, trackArtist, trackOnlineKey, isLive) {
        listState.scrollToItem(0)
        remoteItems = null
        remoteTotal = 0L
        remoteMore = false
        remoteNext = 0
        if (!isLive || (trackTitle.isBlank() && trackOnlineKey.isNullOrBlank())) return@LaunchedEffect
        loadingPage = true
        val baseUrl = app?.activeBaseUrl().orEmpty()
        val token = app?.serverConfig?.value?.deviceToken.orEmpty()
        if (baseUrl.isNotBlank() && token.isNotBlank()) {
            app?.apiService?.getCommentsPage(
                baseUrl = baseUrl,
                token = token,
                title = trackTitle,
                artist = trackArtist,
                onlineKey = trackOnlineKey,
                tab = activeTab,
                offset = 0,
            )?.onSuccess { page ->
                remoteItems = page.items
                remoteTotal = page.total
                remoteMore = page.more
                remoteNext = page.nextOffset
            }
        }
        loadingPage = false
    }

    val displayed = remember(comments, remoteItems, activeTab, isLive) {
        if (isLive && remoteItems != null) {
            remoteItems.orEmpty()
        } else if (activeTab == "hot") {
            comments.sortedByDescending { it.likeCount }
        } else {
            comments.withIndex()
                .sortedWith(
                    compareByDescending<IndexedValue<CommentItem>> {
                        it.value.timestampMs.takeIf { ts -> ts > 0L }
                            ?: (extractCommentYear(it.value.timeLabel).toLongOrNull() ?: Long.MIN_VALUE)
                    }.thenByDescending { it.index }
                )
                .map { it.value }
        }
    }

    val effectiveTotal = if (isLive && remoteTotal > 0L) remoteTotal else displayed.size.toLong()
    val totalText = remember(effectiveTotal) {
        if (effectiveTotal > 0L) {
            "网易云 · 共 ${String.format(Locale.US, "%,d", effectiveTotal)} 条"
        } else {
            "网易云"
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 顶部曲目行：歌名（16sp SemiBold）+ 歌手（14sp ink2）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = trackTitle,
                color = palette.inkBright,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .alignByBaseline()
                    .weight(1f, fill = false),
            )
            if (trackArtist.isNotBlank()) {
                Text(
                    text = trackArtist,
                    color = palette.ink2,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = totalText,
            color = palette.ink3,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(14.dp))

        // 「热评 / 最新」分段切换（对齐 Comments.tsx:203）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(palette.elevated.copy(alpha = 0.72f))
                .border(1.dp, palette.lineSoft, RoundedCornerShape(18.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("hot" to "热评", "new" to "最新").forEach { (key, label) ->
                val selected = activeTab == key
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(15.dp))
                        .background(if (selected) palette.stone else Color.Transparent)
                        .clickable { activeTab = key }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (selected) palette.inkOnStone else palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        if (displayed.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "还没有评论",
                    color = palette.ink3,
                    fontSize = 12.5.sp,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
            ) {
                keyedItemsIndexed(displayed, key = { _, it -> "${activeTab}_${it.id}" }) { index, item ->
                    val isExpanded = item.id in expandedIds
                    val canFold = item.id in foldableIds || isExpanded
                    val yearText = remember(item.timeLabel) { extractCommentYear(item.timeLabel) }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                    ) {
                        // 顶行：用户名（12.5sp Medium ink2）+ 年份（12sp ink3）+ 右对齐红心与格式化点赞数
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = item.author.ifBlank { "网易云用户" },
                                color = palette.ink2,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (yearText.isNotBlank()) {
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = yearText,
                                    color = palette.ink3,
                                    fontSize = 12.sp,
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            if (item.likeCount > 0) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TfVectorIcon(
                                        icon = TfIcon.HeartFilled,
                                        tint = palette.heart,
                                        size = 11.dp,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = formatLikesCount(item.likeCount),
                                        color = palette.ink3,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(7.dp))

                        // 正文：15sp，行高 26sp，默认最多 6 行，超长显示 展开 / 收起
                        Text(
                            text = item.content,
                            color = palette.ink,
                            fontSize = 15.sp,
                            lineHeight = 26.sp,
                            maxLines = if (isExpanded) Int.MAX_VALUE else 6,
                            overflow = TextOverflow.Ellipsis,
                            onTextLayout = { layoutResult ->
                                if (!isExpanded && (layoutResult.hasVisualOverflow || layoutResult.lineCount > 6)) {
                                    if (item.id !in foldableIds) {
                                        foldableIds = foldableIds + item.id
                                    }
                                }
                            },
                        )

                        if (canFold) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (isExpanded) "收起" else "展开",
                                color = palette.ink2,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        expandedIds = if (isExpanded) expandedIds - item.id else expandedIds + item.id
                                    }
                                    .padding(vertical = 4.dp),
                            )
                        }
                    }

                    if (index < displayed.lastIndex) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(0.5.dp)
                                .background(palette.ink.copy(alpha = 0.08f)),
                        )
                    }
                }

                item(key = "talk-end") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isLive && remoteMore && !loadingPage) {
                            Text(
                                text = "加载更多评论",
                                color = palette.stone,
                                fontSize = DesignTokens.TypeSize.caption,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                    .clickable {
                                        loadingPage = true
                                        scope.launch {
                                            val baseUrl = app?.activeBaseUrl().orEmpty()
                                            val token = app?.serverConfig?.value?.deviceToken.orEmpty()
                                            if (baseUrl.isNotBlank() && token.isNotBlank()) {
                                                app?.apiService?.getCommentsPage(
                                                    baseUrl = baseUrl,
                                                    token = token,
                                                    title = trackTitle,
                                                    artist = trackArtist,
                                                    onlineKey = trackOnlineKey,
                                                    tab = activeTab,
                                                    offset = remoteNext,
                                                )?.onSuccess { page ->
                                                    remoteItems = (remoteItems.orEmpty() + page.items).distinctBy { it.id }
                                                    remoteMore = page.more
                                                    remoteNext = page.nextOffset
                                                }
                                            }
                                            loadingPage = false
                                        }
                                    }
                                    .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
                            )
                        } else if (loadingPage) {
                            Text(
                                text = "正在加载…",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.micro,
                            )
                        } else {
                            Text(
                                text = "没有更多了",
                                color = palette.ink3,
                                fontSize = 12.5.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 5. 点歌记录抽屉（对齐 `Home.tsx:538`）：
 * 按日期分组显示 `playHistory`，点击某条压栈进入二级 `RecordDetailBottomSheet`。
 */
@Composable
fun HistoryBottomSheet(
    visible: Boolean,
    history: List<PlayHistoryEntry>,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onSelectEntry: (PlayHistoryEntry) -> Unit,
) {
    GlassBottomSheet(
        visible = visible,
        title = "点歌记录",
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        HistorySheetContent(
            history = history,
            onSelectEntry = onSelectEntry,
        )
    }
}

@Composable
private fun SpeakerQueueSheetContent(
    app: TrackFerryApp,
    deviceId: String,
    deviceName: String,
    playback: PlaybackSnapshot,
    onDismiss: () -> Unit,
    onStopPlayback: () -> Unit,
) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var loading by remember(deviceId) { mutableStateOf(true) }
    var loadingMore by remember(deviceId) { mutableStateOf(false) }
    var errorMsg by remember(deviceId) { mutableStateOf<String?>(null) }
    var listName by remember(deviceId) { mutableStateOf(playback.remoteQueueListName) }
    var modeLabel by remember(deviceId) { mutableStateOf(playback.playMode.label) }
    var total by remember(deviceId) { mutableIntStateOf(playback.remoteQueueCount) }
    var left by remember(deviceId) { mutableIntStateOf(0) }
    var busyKey by remember(deviceId) { mutableStateOf("") }
    val wishes = remember(deviceId) { mutableStateListOf<RemoteQueueRow>() }
    val songs = remember(deviceId) { mutableStateListOf<RemoteQueueRow>() }

    fun parseRows(arr: JSONArray?, baseUrl: String): List<RemoteQueueRow> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val wish = o.optLong("wish", 0L)
                val slotAt = o.optInt("at", 0)
                val slotId = o.optLong("id", 0L)
                val key = if (wish > 0L) "w$wish" else "$slotAt/$slotId/$i"
                val cov = o.optString("cover")
                add(
                    RemoteQueueRow(
                        key = key,
                        title = o.optString("title", "未命名曲目"),
                        artist = o.optString("artist"),
                        coverUrl = if (cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                        durationMs = o.optLong("duration_ms", 0L),
                        source = o.optString("source"),
                        origin = o.optString("origin"),
                        online = o.optString("online"),
                        automatic = o.optBoolean("automatic", false),
                        wish = wish,
                        slotAt = slotAt,
                        slotId = slotId,
                    ),
                )
            }
        }
    }

    suspend fun loadPage(from: Int, append: Boolean) {
        val baseUrl = app.activeBaseUrl()
        val encId = URLEncoder.encode(deviceId, "UTF-8").replace("+", "%20")
        AdminApiHelper.requestJson(app, "GET", "/api/devices/$encId/queue?from=$from")
            .onSuccess { root ->
                errorMsg = null
                val aside = root.optBoolean("aside", false)
                listName = if (aside) "" else root.optString("list")
                total = root.optInt("total", 0)
                left = root.optInt("left", 0)
                modeLabel = when (root.optString("mode")) {
                    "order" -> "顺序播放"
                    "loop" -> "顺序循环"
                    "one" -> "单曲循环"
                    "shuffle" -> "随机播放"
                    else -> playback.playMode.label
                }
                if (!append) {
                    wishes.clear()
                    wishes.addAll(parseRows(root.optJSONArray("wishes"), baseUrl))
                    songs.clear()
                    songs.addAll(parseRows(root.optJSONArray("songs"), baseUrl))
                } else {
                    songs.addAll(parseRows(root.optJSONArray("songs"), baseUrl))
                }
            }
            .onFailure { err ->
                errorMsg = err.message ?: "读取播放列表失败"
            }
    }

    LaunchedEffect(deviceId, playback.currentTrack?.id) {
        loading = true
        loadPage(0, append = false)
        loading = false
    }

    fun sendQueueAction(rowKey: String, body: JSONObject) {
        if (busyKey.isNotEmpty()) return
        busyKey = rowKey
        errorMsg = null
        scope.launch {
            val encId = URLEncoder.encode(deviceId, "UTF-8").replace("+", "%20")
            AdminApiHelper.requestJson(app, "POST", "/api/devices/$encId/queue", body)
                .onFailure { err -> errorMsg = err.message ?: "操作失败" }
            loadPage(0, append = false)
            busyKey = ""
        }
    }

    val currentTrack = playback.currentTrack
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = listOf(deviceName, listName).filter { it.isNotBlank() }.joinToString("　"),
                color = palette.ink2,
                fontSize = DesignTokens.TypeSize.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
            Text(
                text = listOf(modeLabel, if (total > 0) "$total 首" else "").filter { it.isNotBlank() }.joinToString("　"),
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
            )
        }
        if (!errorMsg.isNullOrBlank()) {
            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
            Text(text = errorMsg.orEmpty(), color = palette.bad, fontSize = DesignTokens.TypeSize.caption)
        }
        Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = DesignTokens.Layout.controlPlayMaxWidthDp + DesignTokens.Layout.chipHeightDp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
        ) {
            if (currentTrack != null) {
                item(key = "remote-now") {
                    SheetOptionRow(selected = true, showCheckWhenSelected = false, onClick = null) {
                        CoverArtwork(
                            artwork = currentTrack.artwork,
                            size = DesignTokens.Layout.nowBarCoverSizeDp,
                            cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                            coverUrl = currentTrack.coverUrl,
                        )
                        Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = currentTrack.title,
                                color = palette.stone,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val curSrc = currentTrack.sourceKey.trim()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                            ) {
                                if (curSrc.isNotBlank() && curSrc != "library" && curSrc != "missing") {
                                    SourceBadgeIcon(
                                        source = curSrc,
                                        origin = currentTrack.origin.ifBlank { null },
                                        size = DesignTokens.Layout.dockBottomMarginDp,
                                    )
                                }
                                Text(
                                    text = currentTrack.artist,
                                    color = palette.ink2,
                                    fontSize = DesignTokens.TypeSize.micro,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                            }
                        }
                        if (playback.isPlaying) {
                            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                            QueueEqBars(tint = palette.stone)
                        }
                        Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                        Box(
                            modifier = Modifier
                                .size(DesignTokens.Layout.sheetHandleWidthDp)
                                .clip(CircleShape)
                                .clickable(enabled = busyKey.isEmpty()) {
                                    sendQueueAction("now", JSONObject().put("action", "remove").put("now", true))
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            TfVectorIcon(icon = TfIcon.Close, tint = palette.ink3, size = DesignTokens.Layout.dockBottomMarginDp)
                        }
                    }
                }
            }
            if (wishes.isNotEmpty()) {
                item(key = "remote-wishes-title") {
                    Text(
                        text = "下一首放",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.micro,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = DesignTokens.Layout.trackCoverRadiusDp, bottom = DesignTokens.Layout.dockCapsulePaddingDp),
                    )
                }
                keyedItems(wishes, key = { "w-${it.key}" }) { row ->
                    RemoteQueueSongRow(
                        row = row,
                        busy = busyKey == row.key,
                        onPlay = {
                            sendQueueAction(row.key, JSONObject().put("action", "play").put("wish", row.wish).put("id", row.slotId))
                        },
                        onRemove = {
                            sendQueueAction(row.key, JSONObject().put("action", "remove").put("wish", row.wish).put("id", row.slotId))
                        },
                    )
                }
            }
            if (songs.isNotEmpty()) {
                item(key = "remote-next-title") {
                    Text(
                        text = "接下来",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.micro,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = DesignTokens.Layout.trackCoverRadiusDp, bottom = DesignTokens.Layout.dockCapsulePaddingDp),
                    )
                }
                keyedItems(songs, key = { "s-${it.key}" }) { row ->
                    RemoteQueueSongRow(
                        row = row,
                        busy = busyKey == row.key,
                        onPlay = {
                            sendQueueAction(row.key, JSONObject().put("action", "play").put("at", row.slotAt).put("id", row.slotId))
                        },
                        onRemove = {
                            sendQueueAction(row.key, JSONObject().put("action", "remove").put("at", row.slotAt).put("id", row.slotId))
                        },
                    )
                }
            }
            if (left > 0) {
                item(key = "remote-load-more") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (loadingMore) "正在加载…" else "加载更多（还剩 $left 首）",
                            color = palette.stone,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                .clickable(enabled = !loadingMore) {
                                    loadingMore = true
                                    scope.launch {
                                        loadPage(songs.size, append = true)
                                        loadingMore = false
                                    }
                                }
                                .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
                        )
                    }
                }
            }
            if (loading && songs.isEmpty() && wishes.isEmpty()) {
                item(key = "remote-loading") {
                    Text(
                        text = "正在读取音箱播放列表…",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                        modifier = Modifier.padding(vertical = DesignTokens.Layout.gutterDp),
                    )
                }
            } else if (!loading && songs.isEmpty() && wishes.isEmpty()) {
                item(key = "remote-empty") {
                    Text(
                        text = if (currentTrack != null) "后面没有歌了" else "没有在放的歌",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                        modifier = Modifier.padding(vertical = DesignTokens.Layout.gutterDp),
                    )
                }
            }
        }
        if (currentTrack != null || songs.isNotEmpty()) {
            Spacer(Modifier.height(DesignTokens.Layout.playerCoverRadiusDp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                    .background(palette.bad.copy(alpha = 0.12f))
                    .clickable {
                        onStopPlayback()
                        onDismiss()
                    }
                    .padding(vertical = DesignTokens.Layout.dockBottomMarginDp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "停止播放",
                    color = palette.bad,
                    fontSize = DesignTokens.TypeSize.body,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        if (songs.isNotEmpty() || wishes.isNotEmpty()) {
            Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))
            Text(
                text = "移出只影响这次播放，不会动歌单和曲库。",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.micro,
            )
        }
    }
}

@Composable
private fun RemoteQueueSongRow(
    row: RemoteQueueRow,
    busy: Boolean,
    onPlay: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = LocalPalette.current
    val art = remember(row.key) { com.trackferry.nativeapp.network.ClientApiService.paletteForSeed(row.key + row.title) }
    val subText = listOf(
        row.artist,
        formatTrackDurationText(row.durationMs),
        if (row.automatic) "随机接上" else "",
    ).filter { it.isNotBlank() }.joinToString("　")
    SheetOptionRow(selected = false, showCheckWhenSelected = false, onClick = if (busy) null else onPlay) {
        CoverArtwork(
            artwork = art,
            size = DesignTokens.Layout.nowBarCoverSizeDp,
            cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
            coverUrl = row.coverUrl,
        )
        Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.title,
                color = palette.ink,
                fontSize = DesignTokens.TypeSize.body,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
            ) {
                if (row.source.isNotBlank()) {
                    SourceBadgeIcon(
                        source = row.source,
                        origin = row.origin.ifBlank { null },
                        size = DesignTokens.Layout.dockBottomMarginDp,
                    )
                }
                Text(
                    text = subText,
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.micro,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
        Box(
            modifier = Modifier
                .size(DesignTokens.Layout.sheetHandleWidthDp)
                .clip(CircleShape)
                .clickable(enabled = !busy, onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            TfVectorIcon(icon = TfIcon.Close, tint = palette.ink3, size = DesignTokens.Layout.dockBottomMarginDp)
        }
    }
}

@Composable
internal fun HistorySheetContent(
    history: List<PlayHistoryEntry>,
    liveSnapshot: LiveSnapshot = LiveSnapshot(),
    onSelectEntry: (PlayHistoryEntry) -> Unit,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val isLive = AdminApiHelper.rememberIsLive(app)
    val sourceCatalog by SourceCatalog.state.collectAsState()
    var remoteEntries by remember { mutableStateOf<List<PlayHistoryEntry>>(emptyList()) }
    var selectedKind by remember { mutableStateOf("") }      // "" = 全部
    var selectedDevice by remember { mutableStateOf("") }    // "" = 全部音箱

    LaunchedEffect(isLive) {
        if (!isLive || app == null) {
            remoteEntries = emptyList()
            return@LaunchedEffect
        }
        val baseUrl = app.activeBaseUrl()
        val parsed = mutableListOf<PlayHistoryEntry>()
        val cmdRunByCmdId = mutableMapOf<Long, JSONObject>()

        AdminApiHelper.requestJson(app, "GET", "/api/takeover/runs?limit=50").onSuccess { root ->
            val runs = root.optJSONArray("runs") ?: return@onSuccess
            for (i in 0 until runs.length()) {
                val r = runs.optJSONObject(i) ?: continue
                val kind = r.optString("kind")
                val cmdId = r.optLong("command_id", 0L)
                if (kind == "command" && cmdId > 0L) {
                    cmdRunByCmdId[cmdId] = r
                    continue
                }
                val song = r.optJSONObject("song")
                val title = song?.optString("title").orEmpty().ifBlank { continue }
                val artist = song?.optString("artist").orEmpty()
                val album = song?.optString("album").orEmpty()
                val onlineRaw = song?.optString("online").orEmpty()
                val trackId = song?.optLong("track_id", 0L)?.takeIf { it > 0L }?.toString()
                    ?: onlineRaw.takeIf { it.isNotBlank() }?.let { "online:${it.removePrefix("online:")}" }
                    ?: ""
                val cov = song?.optString("cover").orEmpty()
                val srcKey = song?.optString("source").orEmpty()
                    .ifBlank { if (onlineRaw.contains(':')) onlineRaw.substringBefore(':') else "library" }
                val origin = song?.optString("origin").orEmpty()
                val sourceLabel = SourceCatalog.sourceDisplayName(srcKey, origin, sourceCatalog).ifBlank { "曲库" }
                val outcomeRaw = r.optString("outcome")
                val outcomeLabel = r.optString("detail").ifBlank {
                    when (outcomeRaw) {
                        "confirmed" -> "已播放"
                        "running" -> "正在接管"
                        "fetched" -> "已取流，未确认"
                        "dispatched" -> "已下发，未确认"
                        "failed", "error" -> "接管失败"
                        "cancelled" -> "被新口令取代"
                        else -> outcomeRaw
                    }
                }
                val runId = r.optLong("id", i.toLong())
                val listName = song?.optString("list").orEmpty()
                parsed.add(
                    PlayHistoryEntry(
                        id = "run-$runId",
                        trackId = trackId,
                        title = title,
                        artist = artist,
                        album = album,
                        sourceLabel = sourceLabel,
                        outputName = r.optString("device_name").ifBlank { "音箱" },
                        playedAtMs = r.optLong("started_ms", System.currentTimeMillis()),
                        artwork = com.trackferry.nativeapp.network.ClientApiService.paletteForSeed("run-$runId-$title-$artist"),
                        coverUrl = if (cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                        outcomeLabel = outcomeLabel,
                        queryText = if (listName.isNotBlank()) "连播$listName" else "从曲库推送",
                        onlineKey = onlineRaw,
                        sourceKey = srcKey,
                        origin = origin,
                        deviceId = r.optString("device_id"),
                        isNative = false,
                        runId = runId,
                    ),
                )
            }
        }
        AdminApiHelper.requestJson(app, "GET", "/api/commands?limit=50").onSuccess { root ->
            val cmds = root.optJSONArray("commands") ?: return@onSuccess
            for (i in 0 until cmds.length()) {
                val c = cmds.optJSONObject(i) ?: continue
                val cmdId = c.optLong("id", i.toLong())
                val route = c.optJSONObject("route")
                val run = cmdRunByCmdId[cmdId]
                val intentKind = c.optString("intent_kind")
                val isFav = intentKind == "favorite"
                val decision = route?.optString("decision").orEmpty()
                val isNative = route == null || decision == "native"
                val query = c.optString("query")
                val title = if (isNative) {
                    query.ifBlank { c.optString("intent_title") }
                } else {
                    route?.optString("title").orEmpty().ifBlank { c.optString("intent_title") }.ifBlank { query }
                }
                if (title.isBlank()) continue
                val artist = if (isNative) "" else route?.optString("artist").orEmpty().ifBlank { c.optString("intent_artist") }
                val album = route?.optString("album").orEmpty()
                val cov = route?.optString("cover").orEmpty()
                val onlineRaw = run?.optJSONObject("song")?.optString("online").orEmpty().ifBlank { route?.optString("online").orEmpty() }
                val trackId = route?.optLong("track_id", 0L)?.takeIf { it > 0L }?.toString()
                    ?: onlineRaw.takeIf { it.isNotBlank() }?.let { "online:${it.removePrefix("online:")}" }
                    ?: ""
                val srcKey = when {
                    isFav -> "favorite"
                    isNative -> "xiaomi"
                    else -> route?.optString("source").orEmpty().ifBlank { "library" }
                }
                val origin = if (isNative) "" else route?.optString("origin").orEmpty()
                val srcLabel = when {
                    isFav -> "收藏"
                    isNative -> "小爱"
                    else -> SourceCatalog.sourceDisplayName(srcKey, origin, sourceCatalog).ifBlank { "曲库" }
                }
                val atMs = c.optLong("upstream_ms", 0L).takeIf { it > 0L }
                    ?: c.optLong("seen_ms", System.currentTimeMillis())
                val runOutcome = run?.optString("outcome").orEmpty()
                val outcomeLabel = route?.optString("reason").orEmpty().ifBlank {
                    when (runOutcome) {
                        "confirmed" -> "已播放"
                        "failed" -> "接管失败"
                        "running" -> "正在接管"
                        else -> ""
                    }
                }
                parsed.add(
                    PlayHistoryEntry(
                        id = "cmd-$cmdId",
                        trackId = trackId,
                        title = title,
                        artist = artist,
                        album = album,
                        sourceLabel = srcLabel,
                        outputName = c.optString("device_name").ifBlank { "音箱" },
                        playedAtMs = atMs,
                        artwork = com.trackferry.nativeapp.network.ClientApiService.paletteForSeed("cmd-$cmdId-$title"),
                        coverUrl = if (!isNative && cov.isNotBlank() && baseUrl.isNotBlank()) app.apiService.coverUrl(baseUrl, cov) else null,
                        outcomeLabel = outcomeLabel,
                        queryText = query,
                        onlineKey = onlineRaw,
                        sourceKey = srcKey,
                        origin = origin,
                        deviceId = c.optString("device_id"),
                        isNative = isNative,
                        isFavoriteCmd = isFav,
                        runId = run?.optLong("id", 0L) ?: 0L,
                    ),
                )
            }
        }
        remoteEntries = parsed.sortedByDescending { it.playedAtMs }
    }

    val effectiveHistory = remember(history, remoteEntries) {
        if (remoteEntries.isEmpty()) history else remoteEntries
    }

    // 顶部筛选选项（对齐 Home.tsx:433-442）
    val kindChoices = remember(effectiveHistory) {
        val base = listOf("library", "kuwo", "kugou", "migu", "netease", "xiaomi", "favorite")
        val found = effectiveHistory.map { it.sourceKey.ifBlank { "library" } }
        (base + found).distinct().filter { k -> k == selectedKind || found.contains(k) }
    }
    val deviceChoices = remember(effectiveHistory) {
        effectiveHistory.map { it.outputName }.filter { it.isNotBlank() }.distinct()
    }
    val filteredHistory = remember(effectiveHistory, selectedKind, selectedDevice) {
        effectiveHistory.filter { e ->
            (selectedKind.isEmpty() || (e.sourceKey.ifBlank { "library" }) == selectedKind) &&
                (selectedDevice.isEmpty() || e.outputName == selectedDevice)
        }
    }

    // 今日各来源统计（对齐 Home.tsx:386, 445）
    val todaySummary = remember(effectiveHistory, sourceCatalog) {
        val nowCal = Calendar.getInstance()
        val counts = linkedMapOf<String, Int>()
        effectiveHistory.forEach { e ->
            val cal = Calendar.getInstance().apply { timeInMillis = e.playedAtMs }
            if (cal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
                cal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR) &&
                !e.isFavoriteCmd
            ) {
                val k = e.sourceKey.ifBlank { "library" }
                counts[k] = (counts[k] ?: 0) + 1
            }
        }
        counts.entries.joinToString("　") { (k, v) ->
            val lbl = if (k == "xiaomi") "小爱" else SourceCatalog.stopLabel(k, sourceCatalog).ifBlank { k }
            "$lbl $v"
        }
    }

    val grouped = remember(filteredHistory) {
        val nowCal = Calendar.getInstance()
        val timeFmt = SimpleDateFormat("HH:mm", Locale.CHINA)
        val dateFmt = SimpleDateFormat("M月d日", Locale.CHINA)
        filteredHistory.groupBy { entry ->
            val cal = Calendar.getInstance().apply { timeInMillis = entry.playedAtMs }
            val sameYear = cal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)
            val dayDiff = nowCal.get(Calendar.DAY_OF_YEAR) - cal.get(Calendar.DAY_OF_YEAR)
            when {
                sameYear && dayDiff == 0 -> "今天"
                sameYear && dayDiff == 1 -> "昨天"
                else -> dateFmt.format(Date(entry.playedAtMs))
            }
        }.mapValues { (_, list) ->
            list.map { it to timeFmt.format(Date(it.playedAtMs)) }
        }
    }
    val pageSize = 20
    var page by remember(selectedKind, selectedDevice) { mutableIntStateOf(0) }
    val totalPages = ((filteredHistory.size + pageSize - 1) / pageSize).coerceAtLeast(1)
    val safePage = page.coerceIn(0, totalPages - 1)
    val pagedGrouped = remember(filteredHistory, safePage) {
        val slice = filteredHistory.drop(safePage * pageSize).take(pageSize)
        val nowCal = Calendar.getInstance()
        val dateFmt = SimpleDateFormat("M月d日", Locale.CHINA)
        slice.groupBy { entry ->
            val cal = Calendar.getInstance().apply { timeInMillis = entry.playedAtMs }
            val sameYear = cal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)
            val dayDiff = nowCal.get(Calendar.DAY_OF_YEAR) - cal.get(Calendar.DAY_OF_YEAR)
            when {
                sameYear && dayDiff == 0 -> "今天"
                sameYear && dayDiff == 1 -> "昨天"
                else -> dateFmt.format(Date(entry.playedAtMs))
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 1:1 复刻 .sheet .log-bar：纯文字 + 图标底部 2dp 下划线 Tab，无药丸胶囊底色
        if (kindChoices.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                item(key = "kind-all") {
                    val on = selectedKind.isEmpty()
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clickable {
                                selectedKind = ""
                                page = 0
                            }
                            .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Text(
                            text = "全部",
                            color = if (on) palette.ink else palette.ink3,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                        )
                        Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                        Box(
                            modifier = Modifier
                                .width(DesignTokens.Layout.controlSecondaryIconDp)
                                .height(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                .background(if (on) palette.ink else Color.Transparent),
                        )
                    }
                }
                keyedItems(kindChoices, key = { "kind-$it" }) { k ->
                    val on = selectedKind == k
                    val lbl = when (k) {
                        "favorite" -> "收藏"
                        "xiaomi" -> "小爱"
                        else -> SourceCatalog.stopLabel(k, sourceCatalog).ifBlank { k }
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clickable {
                                selectedKind = if (on) "" else k
                                page = 0
                            }
                            .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                        ) {
                            if (k == "favorite") {
                                TfVectorIcon(
                                    icon = TfIcon.HeartFilled,
                                    tint = palette.heart,
                                    size = DesignTokens.Layout.gutterDp - DesignTokens.Layout.dockCapsulePaddingDp / 2,
                                )
                            } else {
                                SourceBadgeIcon(
                                    source = k,
                                    size = DesignTokens.Layout.gutterDp - DesignTokens.Layout.dockCapsulePaddingDp / 2,
                                )
                            }
                            Text(
                                text = lbl,
                                color = if (on) palette.ink else palette.ink3,
                                fontSize = DesignTokens.TypeSize.caption,
                                fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                            )
                        }
                        Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                        Box(
                            modifier = Modifier
                                .width(DesignTokens.Layout.nowBarCoverSizeDp)
                                .height(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                .background(if (on) palette.ink else Color.Transparent),
                        )
                    }
                }
            }
        }
        // 多音箱筛选行（纯文字下划线 Tab，对齐 .log-bar > div）
        if (deviceChoices.size > 1) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                keyedItems(deviceChoices, key = { "dev-$it" }) { devName ->
                    val on = selectedDevice == devName
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clickable {
                                selectedDevice = if (on) "" else devName
                                page = 0
                            }
                            .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Text(
                            text = devName,
                            color = if (on) palette.ink else palette.ink3,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                        )
                        Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                        Box(
                            modifier = Modifier
                                .width(DesignTokens.Layout.nowBarCoverSizeDp)
                                .height(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                .background(if (on) palette.ink else Color.Transparent),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(DesignTokens.Layout.trackCoverRadiusDp))

        if (filteredHistory.isEmpty()) {
            Text(
                text = if (selectedKind.isNotEmpty() || selectedDevice.isNotEmpty()) "没有这样的记录" else "还没有记录",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = DesignTokens.Layout.nowBarRadiusDp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = DesignTokens.Layout.controlPlayMaxWidthDp + DesignTokens.Layout.nowBarHeightDp),
            ) {
                pagedGrouped.forEach { (dateLabel, entries) ->
                    item(key = "day-$dateLabel") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = DesignTokens.Layout.dockBottomMarginDp, bottom = DesignTokens.Layout.dockCapsulePaddingDp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = dateLabel,
                                color = palette.ink,
                                fontSize = DesignTokens.TypeSize.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (dateLabel == "今天" && todaySummary.isNotBlank()) {
                                Text(
                                    text = todaySummary,
                                    color = palette.ink2,
                                    fontSize = DesignTokens.TypeSize.micro,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    keyedItems(entries, key = { e -> e.id }) { entry ->
                        val liveFlow = if (entry.runId > 0L) {
                            liveSnapshot.flows.firstOrNull { !it.done && it.runId == entry.runId && it.phase.isNotBlank() }
                        } else null
                        val subLine = if (entry.isNative) {
                            entry.outcomeLabel.ifBlank { "由小爱处理" }
                        } else {
                            val tailNote = when {
                                entry.queryText.startsWith("连播") || entry.queryText == "从曲库推送" -> entry.queryText
                                entry.queryText.isNotBlank() -> "“${entry.queryText}”"
                                else -> "从曲库推送"
                            }
                            listOf(entry.artist, tailNote).filter { it.isNotBlank() }.joinToString("　")
                        }
                        // 1:1 复刻 .sheet .log-day li > button：透明扁平列表行 + 底部极淡 1dp 分隔线（手机端隐藏时间列）
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectEntry(entry) }
                                    .padding(vertical = DesignTokens.Layout.playerCoverRadiusDp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (entry.isNative) {
                                    Box(
                                        modifier = Modifier
                                            .size(DesignTokens.Layout.chipHeightDp)
                                            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                            .background(palette.ink.copy(alpha = 0.08f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (entry.isFavoriteCmd) {
                                            TfVectorIcon(icon = TfIcon.HeartFilled, tint = palette.heart, size = DesignTokens.Layout.gutterDp)
                                        } else {
                                            SourceBadgeIcon(source = "xiaomi", size = DesignTokens.Layout.controlSecondaryIconDp)
                                        }
                                    }
                                } else {
                                    CoverArtwork(
                                        artwork = entry.artwork,
                                        size = DesignTokens.Layout.chipHeightDp,
                                        cornerRadius = DesignTokens.Layout.playerCoverRadiusDp,
                                        coverUrl = entry.coverUrl,
                                    )
                                }
                                Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.title,
                                        color = palette.ink,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = subLine,
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                                Column(horizontalAlignment = Alignment.End) {
                                    if (liveFlow != null) {
                                        val ph = when (liveFlow.phase) {
                                            "playing" -> "正在播放"
                                            "paused" -> "停着"
                                            "talking" -> "小爱在说话"
                                            else -> "正在接着放"
                                        }
                                        Text(
                                            text = ph,
                                            color = palette.ok,
                                            fontSize = DesignTokens.TypeSize.dockLabel,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    } else if (entry.outputName.isNotBlank()) {
                                        Text(
                                            text = entry.outputName,
                                            color = palette.ink2,
                                            fontSize = DesignTokens.TypeSize.micro,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                                    ) {
                                        if (!entry.isFavoriteCmd) {
                                            SourceBadgeIcon(
                                                source = if (entry.isNative) "xiaomi" else entry.sourceKey.ifBlank { "library" },
                                                origin = if (entry.isNative) null else entry.origin.ifBlank { null },
                                                size = DesignTokens.Layout.dockBottomMarginDp,
                                            )
                                        }
                                        Text(
                                            text = entry.sourceLabel,
                                            color = palette.ink2,
                                            fontSize = DesignTokens.TypeSize.micro,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(DesignTokens.Glass.borderWidth)
                                    .background(palette.ink.copy(alpha = 0.07f)),
                            )
                        }
                    }
                }
                if (totalPages > 1) {
                    item(key = "pager") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = DesignTokens.Layout.dockBottomMarginDp, bottom = DesignTokens.Layout.dockCapsulePaddingDp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "较新",
                                color = if (safePage > 0) palette.ink else palette.ink3.copy(alpha = 0.6f),
                                fontSize = DesignTokens.TypeSize.caption,
                                modifier = Modifier
                                    .clickable(enabled = safePage > 0) { page = (safePage - 1).coerceAtLeast(0) }
                                    .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                            )
                            Text(
                                text = "${safePage + 1} / $totalPages",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                            )
                            Text(
                                text = "更早",
                                color = if (safePage < totalPages - 1) palette.ink else palette.ink3.copy(alpha = 0.6f),
                                fontSize = DesignTokens.TypeSize.caption,
                                modifier = Modifier
                                    .clickable(enabled = safePage < totalPages - 1) { page = (safePage + 1).coerceAtMost(totalPages - 1) }
                                    .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 5b. 单条点歌记录详情抽屉（完整复刻 `Home.tsx:563` `RecordCard`）：
 * 标题「这条点歌」、封面与曲目信息、时间/来源/结果事实卡片、
 * 主按钮「在<当前设备>再放一次」、次操作「换地方」（可继续压栈 `Output`）。
 */
@Composable
fun RecordDetailBottomSheet(
    visible: Boolean,
    entry: PlayHistoryEntry?,
    activeOutputName: String,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onReplay: (PlayHistoryEntry) -> Unit,
    onChangeOutput: () -> Unit,
) {
    GlassBottomSheet(
        visible = visible && entry != null,
        title = "这条点歌",
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        if (entry == null) return@GlassBottomSheet
        RecordDetailSheetContent(
            entry = entry,
            activeOutputName = activeOutputName,
            onReplay = onReplay,
            onChangeOutput = onChangeOutput,
        )
    }
}

@Composable
internal fun RecordDetailSheetContent(
    entry: PlayHistoryEntry,
    activeOutputName: String,
    onReplay: (PlayHistoryEntry) -> Unit,
    onChangeOutput: () -> Unit,
    onSearchEntry: ((PlayHistoryEntry) -> Unit)? = null,
) {
    val palette = LocalPalette.current
    val glassHiBg = if (palette.isDark) Color.White.copy(alpha = 0.13f) else Color.White.copy(alpha = 0.80f)
    val glassHiRim = if (palette.isDark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.95f)
    val momentText = remember(entry.playedAtMs) { formatHistoryMoment(entry.playedAtMs) }
    val canReplay = entry.trackId.isNotBlank() || entry.onlineKey.isNotBlank()

    Column(modifier = Modifier.fillMaxWidth()) {
        // 顶部曲目行（对齐 .rc-song）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverArtwork(artwork = entry.artwork, size = 56.dp, cornerRadius = 14.dp, coverUrl = entry.coverUrl)
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    color = palette.inkBright,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                val byLine = listOf(entry.artist, entry.album).filter { it.isNotBlank() }.joinToString(" · ")
                if (byLine.isNotBlank()) {
                    Text(
                        text = byLine,
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // 事实卡片（对齐 .rc-facts：什么时候 / 来源 / 结果）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(palette.elevated.copy(alpha = 0.52f))
                .border(1.dp, palette.lineSoft, RoundedCornerShape(20.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (entry.queryText.isNotBlank()) {
                RecordFactRow(
                    label = "口令",
                    value = entry.queryText,
                )
            }
            RecordFactRow(
                label = "什么时候",
                value = "$momentText，${entry.outputName}",
            )
            RecordFactRow(
                label = "来源",
                value = entry.sourceLabel.ifBlank { "曲库" },
            )
            RecordFactRow(
                label = "结果",
                value = entry.outcomeLabel.ifBlank { "${entry.sourceLabel.ifBlank { "曲库" }}找到，已在「${entry.outputName}」开始播放" },
            )
        }

        Spacer(Modifier.height(16.dp))

        // 主按钮：可重放时「在<设备>再放一次」，否则「去搜这首」
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(palette.ink)
                .clickable {
                    if (canReplay) onReplay(entry)
                    else onSearchEntry?.invoke(entry)
                },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TfVectorIcon(icon = if (canReplay) TfIcon.Play else TfIcon.Search, tint = palette.inkInv, size = 16.dp)
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (canReplay) "在${activeOutputName}再放一次" else "去搜这首",
                color = palette.inkInv,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        Spacer(Modifier.height(10.dp))

        // 底部操作行：「换地方」（压入二级 Output 弹窗）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier
                    .height(42.dp)
                    .clip(RoundedCornerShape(21.dp))
                    .background(glassHiBg)
                    .border(1.dp, glassHiRim, RoundedCornerShape(21.dp))
                    .clickable(onClick = onChangeOutput)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TfVectorIcon(icon = TfIcon.Cast, tint = palette.ink, size = 16.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "换地方",
                    color = palette.ink,
                    fontSize = DesignTokens.TypeSize.caption,
                    fontWeight = FontWeight.Medium,
                )
            }
            Text(
                text = "当前目标：$activeOutputName",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.micro,
            )
        }
    }
}

@Composable
private fun RecordFactRow(
    label: String,
    value: String,
) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.caption,
            modifier = Modifier.width(68.dp),
        )
        Text(
            text = value,
            color = palette.ink,
            fontSize = DesignTokens.TypeSize.caption,
            lineHeight = DesignTokens.TypeSize.bodyLineHeight,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 6. 新建本地歌单抽屉（严格对齐 `AddTo.tsx` `NewList`）
 */
@Composable
fun CreatePlaylistBottomSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onCancel: () -> Unit = onDismiss,
    onCreate: (name: String, description: String) -> Unit,
) {
    GlassBottomSheet(
        visible = visible,
        title = "新建本地歌单",
        subtitle = "保存在 TrackFerry 本地。",
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        CreatePlaylistSheetContent(
            resetKey = visible,
            onCancel = onCancel,
            onCreate = onCreate,
        )
    }
}

@Composable
internal fun CreatePlaylistSheetContent(
    resetKey: Any?,
    onCancel: () -> Unit,
    onCreate: (name: String, description: String) -> Unit,
) {
    val palette = LocalPalette.current
    var name by remember(resetKey) { mutableStateOf("") }
    val canSubmit = name.trim().isNotEmpty()
    val glassHiBg = if (palette.isDark) Color.White.copy(alpha = 0.13f) else Color.White.copy(alpha = 0.80f)
    val glassHiRim = if (palette.isDark) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.95f)

    Column(modifier = Modifier.fillMaxWidth()) {
        val fieldColors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = palette.inkBright,
            unfocusedTextColor = palette.ink,
            focusedBorderColor = palette.stone,
            unfocusedBorderColor = palette.line,
            focusedLabelColor = palette.stone,
            unfocusedLabelColor = palette.ink3,
            cursorColor = palette.stone,
        )

        OutlinedTextField(
            value = name,
            onValueChange = { if (it.length <= 32) name = it },
            label = { Text("歌单名称") },
            placeholder = { Text("输入歌单名称（最多 32 字）", color = palette.ink3) },
            singleLine = true,
            colors = fieldColors,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(glassHiBg)
                    .border(1.dp, glassHiRim, RoundedCornerShape(20.dp))
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "取消",
                    color = palette.ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (canSubmit) palette.ink else palette.elevated)
                    .clickable(enabled = canSubmit) {
                        onCreate(name.trim(), "")
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "创建歌单",
                    color = if (canSubmit) palette.inkInv else palette.ink3,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * 7. 10 段参量均衡器抽屉
 */
@Composable
fun EqBottomSheet(
    visible: Boolean,
    eqState: EqState,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectPreset: (String) -> Unit,
    onBandChange: (Int, Float) -> Unit,
    onResetFlat: () -> Unit,
) {
    GlassBottomSheet(
        visible = visible,
        title = "均衡器",
        onDismiss = onDismiss,
        headerAction = {
            EqSheetHeaderAction(
                enabled = eqState.enabled,
                onResetFlat = onResetFlat,
                onToggleEnabled = onToggleEnabled,
            )
        },
        showBack = showBack,
        onBack = onBack,
    ) {
        EqSheetContent(
            eqState = eqState,
            onSelectPreset = onSelectPreset,
            onBandChange = onBandChange,
        )
    }
}

@Composable
internal fun EqSheetHeaderAction(
    enabled: Boolean,
    bypassed: Boolean = false,
    onToggleBypass: () -> Unit = {},
    onResetFlat: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
) {
    val palette = LocalPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
    ) {
        if (enabled) {
            val abBg by animateColorAsState(
                targetValue = if (bypassed) palette.stone.copy(alpha = 0.22f) else palette.ink.copy(alpha = 0.08f),
                animationSpec = tween(180),
                label = "EqAbBg",
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(abBg)
                    .border(
                        DesignTokens.Glass.borderWidth * 0.7f,
                        if (bypassed) palette.stone.copy(alpha = 0.6f) else palette.lineSoft,
                        CircleShape,
                    )
                    .clickable(onClick = onToggleBypass)
                    .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
            ) {
                Text(
                    text = if (bypassed) "原声对比" else "A/B",
                    color = if (bypassed) palette.stone else palette.ink2,
                    fontSize = DesignTokens.TypeSize.micro,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        Text(
            text = "重置",
            color = palette.ink2,
            fontSize = DesignTokens.TypeSize.caption,
            modifier = Modifier
                .clip(RoundedCornerShape(DesignTokens.Layout.nowBarCoverRadiusDp))
                .clickable(onClick = onResetFlat)
                .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.sheetHandleHeightDp),
        )
        TfSwitch(
            checked = enabled,
            onCheckedChange = onToggleEnabled,
        )
    }
}

@Composable
internal fun EqSheetContent(
    eqState: EqState,
    onSelectPreset: (String) -> Unit,
    onBandChange: (Int, Float) -> Unit,
    onPreampChange: (Float) -> Unit = {},
    onAutoPreampChange: (Boolean) -> Unit = {},
    onBassBoostChange: (Float) -> Unit = {},
    onStereoWidthChange: (Float) -> Unit = {},
    onBalanceChange: (Float) -> Unit = {},
) {
    val palette = LocalPalette.current
    val active = eqState.enabled && !eqState.bypassed
    var draggingBandIdx by remember { mutableIntStateOf(-1) }
    var advancedOpen by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
    ) {
        // 1. 硬件音频引擎状态条（实时展示 32-bit 浮点参量引擎 / 自动防削波衰减量）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                .background(palette.ink.copy(alpha = if (palette.isDark) 0.06f else 0.05f))
                .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                Box(
                    modifier = Modifier
                        .size(DesignTokens.Layout.trackCoverRadiusDp)
                        .clip(CircleShape)
                        .background(
                            when {
                                !eqState.enabled -> palette.ink3
                                eqState.bypassed -> palette.stone
                                eqState.hardwareAttached -> palette.ok
                                else -> palette.teal
                            },
                        ),
                )
                Text(
                    text = when {
                        !eqState.enabled -> "均衡器已关闭（纯直通）"
                        eqState.bypassed -> "A/B 对比中：当前为未调音原声"
                        else -> eqState.engineLabel
                    },
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.micro,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val effPre = if (eqState.active) eqState.effectivePreampDb else 0f
            Text(
                text = if (eqState.autoPreamp && eqState.active && effPre < eqState.preampDb) "目标前级 %+.1fdB".format(effPre) else "前级 %+.1fdB".format(effPre),
                color = if (active) palette.stone else palette.ink3,
                fontSize = DesignTokens.TypeSize.micro,
                fontWeight = FontWeight.Medium,
            )
        }

        // 2. 12 套专业预设胶囊（含原版 8 套官方预设 + 4 套发烧场景 + 自定义状态）
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
        ) {
            if (eqState.presetId == "custom") {
                item(key = "eq_preset_custom") {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(palette.stone)
                            .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.sheetHandleHeightDp + 2.dp),
                    ) {
                        Text(
                            text = "自定义",
                            color = palette.inkOnStone,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            keyedItems(EqPresets.presets, key = { it.id }, contentType = { "eq_preset" }) { preset ->
                val selected = eqState.presetId == preset.id
                val bgColor by animateColorAsState(
                    targetValue = if (selected) palette.stone else palette.elevated2,
                    animationSpec = tween(180),
                    label = "EqPresetBg",
                )
                val txtColor by animateColorAsState(
                    targetValue = if (selected) palette.inkOnStone else palette.ink,
                    animationSpec = tween(180),
                    label = "EqPresetTxt",
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(bgColor)
                        .clickable { onSelectPreset(preset.id) }
                        .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.sheetHandleHeightDp + 2.dp),
                ) {
                    Text(
                        text = preset.name,
                        color = txtColor,
                        fontSize = DesignTokens.TypeSize.caption,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }

        // 3. 可交互手绘 10 段频率响应贝塞尔曲线画布（手指直接点击/横滑雕刻曲线）
        val curveAccent = if (active) palette.stone else palette.ink3
        val curveTeal = if (active) palette.teal else palette.ink3
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.sheetHandleWidthDp)
                .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                .background(palette.ink.copy(alpha = if (palette.isDark) 0.055f else 0.045f))
                .border(DesignTokens.Glass.borderWidth * 0.7f, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.gutterDp))
                .pointerInput(eqState.enabled, eqState.bands.size) {
                    fun updateAt(pos: Offset) {
                        if (!eqState.enabled || eqState.bands.isEmpty()) return
                        val padLeft = size.width * 0.11f
                        val padRight = size.width * 0.05f
                        val usableW = (size.width - padLeft - padRight).coerceAtLeast(1f)
                        val padY = size.height * 0.15f
                        val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                        val ratioX = ((pos.x - padLeft) / usableW).coerceIn(0f, 1f)
                        val idx = (ratioX * eqState.bands.lastIndex).roundToInt().coerceIn(0, eqState.bands.lastIndex)
                        val ratioY = ((pos.y - padY) / usableH).coerceIn(0f, 1f)
                        val db = 12f - ratioY * 24f
                        draggingBandIdx = idx
                        onBandChange(idx, db)
                    }
                    detectDragGestures(
                        onDragStart = { updateAt(it) },
                        onDragEnd = { draggingBandIdx = -1 },
                        onDragCancel = { draggingBandIdx = -1 },
                        onDrag = { change, _ ->
                            change.consume()
                            updateAt(change.position)
                        },
                    )
                }
                .pointerInput(eqState.enabled, eqState.bands.size) {
                    detectTapGestures { pos ->
                        if (!eqState.enabled || eqState.bands.isEmpty()) return@detectTapGestures
                        val padLeft = size.width * 0.11f
                        val padRight = size.width * 0.05f
                        val usableW = (size.width - padLeft - padRight).coerceAtLeast(1f)
                        val padY = size.height * 0.15f
                        val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                        val ratioX = ((pos.x - padLeft) / usableW).coerceIn(0f, 1f)
                        val idx = (ratioX * eqState.bands.lastIndex).roundToInt().coerceIn(0, eqState.bands.lastIndex)
                        val ratioY = ((pos.y - padY) / usableH).coerceIn(0f, 1f)
                        onBandChange(idx, 12f - ratioY * 24f)
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val padLeft = size.width * 0.11f
                val padRight = size.width * 0.05f
                val usableW = (size.width - padLeft - padRight).coerceAtLeast(1f)
                val padY = size.height * 0.15f
                val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                val zeroY = padY + usableH * 0.5f

                // 参考网格线（+12 / +6 / 0 / -6 / -12 dB）
                val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                listOf(0f, 0.25f, 0.5f, 0.75f, 1f).forEachIndexed { i, frac ->
                    val y = padY + usableH * frac
                    drawLine(
                        color = palette.lineSoft.copy(alpha = if (i == 2) 0.55f else 0.28f),
                        start = Offset(padLeft, y),
                        end = Offset(size.width - padRight, y),
                        strokeWidth = if (i == 2) 1.4f else 0.9f,
                        pathEffect = if (i == 2) null else dash,
                    )
                }

                val bands = eqState.bands
                if (bands.size >= 2) {
                    val pts = bands.mapIndexed { idx, band ->
                        val x = padLeft + usableW * (idx.toFloat() / bands.lastIndex)
                        val normY = (12f - band.gainDb.coerceIn(-12f, 12f)) / 24f
                        Offset(x, padY + usableH * normY)
                    }

                    val curvePath = Path().apply {
                        moveTo(pts.first().x, pts.first().y)
                        for (i in 0 until pts.lastIndex) {
                            val p0 = pts[i]
                            val p1 = pts[i + 1]
                            val midX = (p0.x + p1.x) * 0.5f
                            cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                        }
                    }

                    // 曲线与 0 dB 基线之间的柔光渐变填充
                    val fillPath = Path().apply {
                        addPath(curvePath)
                        lineTo(pts.last().x, zeroY)
                        lineTo(pts.first().x, zeroY)
                        close()
                    }
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            0.0f to curveAccent.copy(alpha = 0.28f),
                            0.5f to curveTeal.copy(alpha = 0.08f),
                            1.0f to curveTeal.copy(alpha = 0.22f),
                            startY = padY,
                            endY = padY + usableH,
                        ),
                    )

                    // 平滑发光频响曲线
                    drawPath(
                        path = curvePath,
                        brush = Brush.horizontalGradient(listOf(curveAccent, curveTeal, curveAccent)),
                        style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )

                    // 10 个频点控制圆点
                    pts.forEachIndexed { idx, pt ->
                        val focused = idx == draggingBandIdx
                        if (focused) {
                            drawCircle(
                                color = curveAccent.copy(alpha = 0.24f),
                                radius = 10.dp.toPx(),
                                center = pt,
                            )
                        }
                        drawCircle(
                            color = if (focused) palette.inkBright else curveAccent,
                            radius = if (focused) 4.5.dp.toPx() else 3.2.dp.toPx(),
                            center = pt,
                        )
                    }
                }
            }
            Text(
                text = "+12",
                color = palette.ink3,
                fontSize = 9.sp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = DesignTokens.Layout.trackCoverRadiusDp, top = DesignTokens.Layout.dockCapsulePaddingDp),
            )
            Text(
                text = "0 dB",
                color = palette.ink3,
                fontSize = 9.sp,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = DesignTokens.Layout.trackCoverRadiusDp),
            )
            Text(
                text = "-12",
                color = palette.ink3,
                fontSize = 9.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = DesignTokens.Layout.trackCoverRadiusDp, bottom = DesignTokens.Layout.dockCapsulePaddingDp),
            )
        }

        // 4. 专业 10 段竖向推子阵列（一屏全览，支持单指直接竖向微调）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.trackCoverSizeDp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            eqState.bands.forEachIndexed { idx, band ->
                VerticalEqFader(
                    label = band.label,
                    gainDb = band.gainDb,
                    enabled = active,
                    highlighted = idx == draggingBandIdx,
                    onChange = { next -> onBandChange(idx, next) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }

        // 5. 专业音频调校折叠区（防削波保护 / 前级增益 / 低音增强 / 立体声场 / 声道平衡）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                .background(palette.ink.copy(alpha = if (palette.isDark) 0.05f else 0.04f))
                .border(DesignTokens.Glass.borderWidth * 0.7f, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.gutterDp)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { advancedOpen = !advancedOpen }
                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "专业音频调校（前级 · 防削波 · 声场 · 平衡）",
                    color = palette.ink,
                    fontSize = DesignTokens.TypeSize.caption,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = if (advancedOpen) "收起" else "展开",
                    color = palette.stone,
                    fontSize = DesignTokens.TypeSize.micro,
                    fontWeight = FontWeight.Medium,
                )
            }
            AnimatedVisibility(
                visible = advancedOpen,
                enter = expandVertically(spring(dampingRatio = 0.86f, stiffness = 420f)) + fadeIn(tween(180)),
                exit = shrinkVertically(spring(dampingRatio = 0.90f, stiffness = 460f)) + fadeOut(tween(140)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = DesignTokens.Layout.dockBottomMarginDp,
                            end = DesignTokens.Layout.dockBottomMarginDp,
                            bottom = DesignTokens.Layout.dockBottomMarginDp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "自动补偿前级",
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.caption,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "按调音后的整体频响预留余量。峰值快过线时会先把音量轻轻压低，不削波形。",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.micro,
                            )
                        }
                        Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                        TfSwitch(
                            checked = eqState.autoPreamp,
                            onCheckedChange = onAutoPreampChange,
                        )
                    }

                    EqProSliderRow(
                        label = "前级增益",
                        valueText = "%+.1f dB".format(eqState.preampDb),
                        value = eqState.preampDb,
                        range = -12f..6f,
                        enabled = active,
                        onValueChange = onPreampChange,
                        onReset = { onPreampChange(0f) },
                    )
                    EqProSliderRow(
                        label = "低音增强",
                        valueText = "${(eqState.bassBoost * 100f).roundToInt()}%",
                        value = eqState.bassBoost,
                        range = 0f..1f,
                        enabled = active,
                        onValueChange = onBassBoostChange,
                        onReset = { onBassBoostChange(0f) },
                    )
                    EqProSliderRow(
                        label = "立体声场",
                        valueText = "${(eqState.stereoWidth * 100f).roundToInt()}%",
                        value = eqState.stereoWidth,
                        range = 0f..1f,
                        enabled = active,
                        onValueChange = onStereoWidthChange,
                        onReset = { onStereoWidthChange(0f) },
                    )
                    val balText = when {
                        eqState.balance < -0.02f -> "左 ${(-eqState.balance * 100f).roundToInt()}%"
                        eqState.balance > 0.02f -> "右 ${(eqState.balance * 100f).roundToInt()}%"
                        else -> "居中"
                    }
                    EqProSliderRow(
                        label = "声道平衡",
                        valueText = balText,
                        value = eqState.balance,
                        range = -1f..1f,
                        enabled = active,
                        onValueChange = onBalanceChange,
                        onReset = { onBalanceChange(0f) },
                    )
                }
            }
        }
    }
}

@Composable
private fun VerticalEqFader(
    label: String,
    gainDb: Float,
    enabled: Boolean,
    highlighted: Boolean,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val activeColor = if (enabled) palette.stone else palette.ink3
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = if (gainDb > 0.05f) "+${gainDb.roundToInt()}" else "${gainDb.roundToInt()}",
            color = if (highlighted) palette.stone else if (enabled && gainDb != 0f) palette.inkBright else palette.ink3,
            fontSize = 9.sp,
            fontWeight = if (highlighted || gainDb != 0f) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(enabled) {
                    fun updateY(y: Float) {
                        if (!enabled) return
                        val pad = size.height * 0.08f
                        val usable = (size.height - pad * 2f).coerceAtLeast(1f)
                        val frac = ((y - pad) / usable).coerceIn(0f, 1f)
                        onChange(12f - frac * 24f)
                    }
                    detectDragGestures(
                        onDragStart = { updateY(it.y) },
                        onDrag = { change, _ ->
                            change.consume()
                            updateY(change.position.y)
                        },
                    )
                }
                .pointerInput(enabled) {
                    detectTapGestures(
                        onDoubleTap = { if (enabled) onChange(0f) },
                        onTap = { pos ->
                            if (!enabled) return@detectTapGestures
                            val pad = size.height * 0.08f
                            val usable = (size.height - pad * 2f).coerceAtLeast(1f)
                            val frac = ((pos.y - pad) / usable).coerceIn(0f, 1f)
                            onChange(12f - frac * 24f)
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width * 0.5f
                val pad = size.height * 0.08f
                val usable = (size.height - pad * 2f).coerceAtLeast(1f)
                val zeroY = pad + usable * 0.5f
                val normY = (12f - gainDb.coerceIn(-12f, 12f)) / 24f
                val thumbY = pad + usable * normY

                // 背景轨
                drawLine(
                    color = palette.lineSoft,
                    start = Offset(cx, pad),
                    end = Offset(cx, pad + usable),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                // 从 0 dB 中线向当前增益延伸的激活条
                drawLine(
                    color = activeColor,
                    start = Offset(cx, zeroY),
                    end = Offset(cx, thumbY),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                // 0 dB 中线刻度
                drawLine(
                    color = palette.ink3.copy(alpha = 0.5f),
                    start = Offset(cx - 5.dp.toPx(), zeroY),
                    end = Offset(cx + 5.dp.toPx(), zeroY),
                    strokeWidth = 1.dp.toPx(),
                )
                // 推子圆点
                drawCircle(
                    color = if (enabled) palette.inkBright else palette.ink3,
                    radius = if (highlighted) 6.dp.toPx() else 4.8.dp.toPx(),
                    center = Offset(cx, thumbY),
                )
            }
        }
        Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
        Text(
            text = label,
            color = palette.ink3,
            fontSize = 9.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun EqProSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onReset: () -> Unit,
) {
    val palette = LocalPalette.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                color = palette.ink2,
                fontSize = DesignTokens.TypeSize.micro,
            )
            Text(
                text = valueText,
                color = if (enabled) palette.stone else palette.ink3,
                fontSize = DesignTokens.TypeSize.micro,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(enabled = enabled, onClick = onReset)
                    .padding(horizontal = DesignTokens.Layout.sheetHandleHeightDp),
            )
        }
        TfSlider(
            value = value,
            onValueChange = { if (enabled) onValueChange(it) },
            valueRange = range,
            activeColor = if (enabled) palette.stone else palette.ink3,
            trackColor = palette.line,
            thumbColor = if (enabled) palette.inkBright else palette.ink3,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 8. 音质与码率切换抽屉
 */
@Composable
fun QualityBottomSheet(
    visible: Boolean,
    currentTier: QualityTier,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onSelectTier: (QualityTier) -> Unit,
) {
    GlassBottomSheet(
        visible = visible,
        title = "换个版本",
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        QualitySheetContent(
            currentTier = currentTier,
            onSelectTier = {
                onSelectTier(it)
                onDismiss()
            },
        )
    }
}

internal data class SongVersionRow(
    val source: String,
    val label: String,
    val tech: String,
    val active: Boolean,
    val trackId: Long = 0L,
    val onlineKey: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val error: String = "",
    val origin: String = "",
)

@Composable
internal fun QualitySheetContent(
    currentTier: QualityTier,
    currentTrack: Track? = null,
    onSelectTier: (QualityTier) -> Unit,
    onSelectVersion: ((SongVersionRow) -> Unit)? = null,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val isLive = AdminApiHelper.rememberIsLive(app)
    val codecLabel = remember(app) { (app?.preferences?.loadWebCodec() ?: "aac").uppercase() }
    var probing by remember(currentTrack?.id) { mutableStateOf(false) }
    var refreshNonce by remember(currentTrack?.id) { mutableIntStateOf(0) }
    var techSummary by remember(currentTrack?.id) { mutableStateOf<String?>(null) }
    val versions = remember(currentTrack?.id) { mutableStateListOf<SongVersionRow>() }

    LaunchedEffect(currentTrack?.id, isLive, refreshNonce) {
        if (currentTrack == null || !isLive || app == null) return@LaunchedEffect
        probing = true
        val qTitle = URLEncoder.encode(currentTrack.title, "UTF-8")
        val qArtist = URLEncoder.encode(currentTrack.artist, "UTF-8")
        val trackIdNum = currentTrack.id.toLongOrNull()
        val techPath = if (trackIdNum != null) {
            "/api/tech?track=$trackIdNum"
        } else {
            val stripped = currentTrack.id.removePrefix("online:")
            val cleanKey = if (stripped.contains(':')) stripped else "${currentTrack.sourceKey}:$stripped"
            "/api/tech?online=${URLEncoder.encode(cleanKey, "UTF-8")}"
        }
        AdminApiHelper.requestJson(app, "GET", techPath).onSuccess { obj ->
            val fmt = obj.optString("format").uppercase()
            val kbps = obj.optInt("kbps", 0)
            val sr = obj.optInt("sample_rate", 0)
            val bits = obj.optInt("bits", 0)
            val label = obj.optString("label")
            val parts = buildList {
                if (fmt.isNotBlank()) add(fmt)
                if (bits > 0 && sr > 0) add("${bits}bit/${sr / 1000}kHz")
                if (kbps > 0) add("${kbps}kbps")
            }
            techSummary = parts.joinToString(" · ").ifBlank { label.takeIf { it.isNotBlank() } }
        }
        val freshParam = if (refreshNonce > 0) "&fresh=1" else ""
        AdminApiHelper.requestJson(app, "GET", "/api/versions?title=$qTitle&artist=$qArtist$freshParam").onSuccess { obj ->
            val arr = obj.optJSONArray("versions") ?: obj.optJSONArray("items")
            if (arr != null) {
                versions.clear()
                for (i in 0 until arr.length()) {
                    val v = arr.optJSONObject(i) ?: continue
                    val src = v.optString("source").ifBlank { v.optString("platform", "library") }
                    val tid = v.optLong("track_id", 0L)
                    val onlineKey = v.optString("online")
                    // 后端 api.version 将规格嵌套在 tech 对象里
                    val techObj = v.optJSONObject("tech")
                    val fmt = techObj?.optString("format").orEmpty().ifBlank { v.optString("format") }.uppercase()
                    val kbps = techObj?.optInt("kbps", 0)?.takeIf { it > 0 } ?: v.optInt("kbps", 0)
                    val sr = techObj?.optInt("sample_rate", 0) ?: 0
                    val bits = techObj?.optInt("bits", 0) ?: 0
                    val techLabel = techObj?.optString("label").orEmpty()
                    val err = v.optString("error")
                    val tech = when {
                        err.isNotBlank() -> err
                        techLabel.isNotBlank() -> techLabel
                        else -> listOfNotNull(
                            fmt.takeIf { it.isNotBlank() },
                            if (bits > 0 && sr > 0) "${bits}bit/${sr / 1000}kHz" else null,
                            kbps.takeIf { it > 0 }?.let { "${it}kbps" },
                        ).joinToString(" · ").ifBlank { "可用版本" }
                    }
                    val origin = v.optString("origin").ifBlank { techObj?.optString("upstream").orEmpty() }.trim()
                    val resolvedOrigin = SourceCatalog.resolveOrigin(origin)
                    val displayLabel = when {
                        src == "library" -> "曲库"
                        resolvedOrigin != null && SourceCatalog.isServer(src) ->
                            "${SourceCatalog.sourceDisplayName(src, resolvedOrigin)}（${SourceCatalog.stopLabel(src)}）"
                        else -> SourceCatalog.sourceDisplayName(src, resolvedOrigin).ifBlank { src }
                    }
                    val isCurrent = (tid > 0L && currentTrack.id == tid.toString()) ||
                        (onlineKey.isNotBlank() && (currentTrack.id == onlineKey || currentTrack.id == "online:$onlineKey")) ||
                        (tid == 0L && onlineKey.isBlank() && src == currentTrack.sourceKey)
                    versions.add(
                        SongVersionRow(
                            source = src,
                            label = displayLabel,
                            tech = tech,
                            active = isCurrent,
                            trackId = tid,
                            onlineKey = onlineKey,
                            title = v.optString("title").ifBlank { currentTrack.title },
                            artist = v.optString("artist").ifBlank { currentTrack.artist },
                            album = v.optString("album").ifBlank { currentTrack.album },
                            durationMs = v.optLong("duration_ms", currentTrack.durationMs),
                            error = err,
                            origin = resolvedOrigin.orEmpty(),
                        ),
                    )
                }
            }
        }
        probing = false
    }

    val rateOptions = remember {
        QualityTier.entries.map { tier ->
            tier to if (tier == QualityTier.Original || tier.bitrateKbps <= 0) "原文件" else "${tier.bitrateKbps}k"
        }
    }
    val selectedRateLabel = rateOptions.firstOrNull { it.first == currentTier }?.second ?: "原文件"

    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp)) {
        // 1:1 复刻 web/src/components/Quality.tsx:165-180 .rate-pick
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                .background(palette.ink.copy(alpha = if (palette.isDark) 0.06f else 0.05f))
                .padding(DesignTokens.Layout.dockBottomMarginDp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
            ) {
                Text(
                    text = "本机音质",
                    color = palette.ink,
                    fontSize = DesignTokens.TypeSize.caption,
                    fontWeight = FontWeight.SemiBold,
                )
                val hasBothRoutes = app?.hasBothRoutes() == true
                val awayNow = app?.isAwayQualityContext() == true
                val routeHint = when {
                    hasBothRoutes && awayNow -> "出门时用这个音质，回家会换回来"
                    hasBothRoutes -> "在家时用这个音质"
                    else -> "只管这台设备上的本机播放器"
                }
                Text(
                    text = routeHint,
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.micro,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SegmentedRow(
                options = rateOptions.map { it.second },
                selected = selectedRateLabel,
                onSelect = { label ->
                    rateOptions.firstOrNull { it.second == label }?.first?.let(onSelectTier)
                },
            )
            Text(
                text = if (currentTier == QualityTier.Original) {
                    "照原文件放，无损就是无损。在外网、流量或网速不够时，选个小一点的码率，同一首歌接着放不断。"
                } else {
                    "曲库里比 ${currentTier.bitrateKbps}k 大的歌，转成 ${currentTier.bitrateKbps}k $codecLabel 再放，第一次要等几秒；在线的歌照原样放。"
                },
                color = palette.ink2,
                fontSize = DesignTokens.TypeSize.micro,
                lineHeight = DesignTokens.TypeSize.bodyLineHeight,
            )
        }

        // 1:1 复刻 Quality.tsx:132-159
        Text(
            text = "每个版本都实际取过一次，标的是真实格式和码率。点一下从当前进度接着放，后面排着的歌不变。",
            color = palette.ink2,
            fontSize = DesignTokens.TypeSize.micro,
            lineHeight = DesignTokens.TypeSize.bodyLineHeight,
        )

        if (probing) {
            Text("正在问曲库和各个平台…", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
        } else if (isLive || versions.isNotEmpty()) {
            if (versions.isEmpty()) {
                Text(
                    text = "曲库和平台都没有同名同歌手的版本",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.micro,
                )
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    versions.forEachIndexed { idx, ver ->
                        val titleLine = listOf(ver.title, ver.artist).filter { it.isNotBlank() }.joinToString(" · ")
                        val durStr = formatTrackDurationText(ver.durationMs)
                        val metaLine = listOf(ver.label, ver.album, durStr, ver.error)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        val isDisabled = ver.active || ver.error.isNotBlank() || onSelectVersion == null
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .alpha(if (ver.active || ver.error.isNotBlank()) 0.56f else 1f)
                                .clickable(enabled = !isDisabled) {
                                    onSelectVersion?.invoke(ver)
                                }
                                .padding(vertical = DesignTokens.Layout.playerCoverRadiusDp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SourceBadgeIcon(
                                source = ver.source,
                                origin = ver.origin.ifBlank { null },
                                size = DesignTokens.Layout.controlSecondaryIconDp,
                            )
                            Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = titleLine.ifBlank { ver.label },
                                    color = palette.ink,
                                    fontSize = DesignTokens.TypeSize.body,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (metaLine.isNotBlank()) {
                                    Text(
                                        text = metaLine,
                                        color = if (ver.error.isNotBlank()) palette.bad else palette.ink2,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                            Text(
                                text = if (ver.error.isNotBlank()) "放不了" else ver.tech.ifBlank { "—" },
                                color = if (ver.error.isNotBlank()) palette.bad else palette.ink2,
                                fontSize = DesignTokens.TypeSize.dockLabel,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(palette.ink.copy(alpha = if (palette.isDark) 0.10f else 0.08f))
                                    .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                            )
                            if (ver.active) {
                                Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                                Text(
                                    text = "在放",
                                    color = palette.stone,
                                    fontSize = DesignTokens.TypeSize.micro,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        if (idx < versions.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(DesignTokens.Glass.borderWidth)
                                    .background(palette.ink.copy(alpha = 0.07f)),
                            )
                        }
                    }
                }
            }
            if (isLive) {
                Text(
                    text = "重新查一遍",
                    color = palette.ink,
                    fontSize = DesignTokens.TypeSize.caption,
                    textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                    modifier = Modifier
                        .clickable { refreshNonce += 1 }
                        .padding(vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                )
            }
        }
    }
}

/**
 * 9. 切换输出抽屉（严格对齐 `SpeakerChip.tsx`）
 */
@Composable
fun OutputBottomSheet(
    visible: Boolean,
    targets: List<OutputTarget>,
    activeTargetId: String,
    volume: Float,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onSelectTarget: (String) -> Unit,
    onVolumeChange: (Float) -> Unit,
    currentTrack: Track? = null,
    isPlaying: Boolean = false,
) {
    GlassBottomSheet(
        visible = visible,
        title = "切换输出",
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        OutputSheetContent(
            targets = targets,
            activeTargetId = activeTargetId,
            volume = volume,
            onSelectTarget = onSelectTarget,
            onVolumeChange = onVolumeChange,
            currentTrack = currentTrack,
            isPlaying = isPlaying,
        )
    }
}

@Composable
internal fun OutputSheetContent(
    targets: List<OutputTarget>,
    activeTargetId: String,
    @Suppress("UNUSED_PARAMETER") volume: Float,
    onSelectTarget: (String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onVolumeChange: (Float) -> Unit,
    currentTrack: Track? = null,
    isPlaying: Boolean = false,
    @Suppress("UNUSED_PARAMETER") onHandoffTarget: ((String) -> Unit)? = null,
    liveSnapshot: LiveSnapshot = LiveSnapshot(),
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val baseUrl = remember(app) { app?.activeBaseUrl().orEmpty() }
    // 1:1 对齐 SpeakerChip.tsx:26-29：只列出本机与在线设备，不列离线设备，不画底部音量条
    val visibleTargets = remember(targets) {
        targets.filter { it.kind == OutputKind.Local || it.isOnline }
    }
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2)) {
        visibleTargets.forEach { target ->
            val selected = target.id == activeTargetId
            val flow = if (target.kind == OutputKind.XiaoAi) liveSnapshot.onDeck(target.id) else null
            val pulse = if (target.kind == OutputKind.XiaoAi) liveSnapshot.pulses[target.id] else null
            val targetPlaying = when (target.kind) {
                OutputKind.Local -> selected && isPlaying
                OutputKind.XiaoAi -> (flow?.phase == "playing") || (selected && isPlaying)
                OutputKind.Tv, OutputKind.Cast -> selected && isPlaying
            }
            val liveSongTitle = flow?.title?.takeIf { it.isNotBlank() }
            val liveCoverUrl = flow?.cover?.takeIf { it.isNotBlank() && baseUrl.isNotBlank() }?.let {
                app?.apiService?.coverUrl(baseUrl, it)
            }
            val statusText = when (target.kind) {
                OutputKind.Local -> when {
                    selected && currentTrack != null && isPlaying -> currentTrack.title
                    selected && currentTrack != null -> "停着　${currentTrack.title}"
                    else -> ""
                }
                OutputKind.XiaoAi -> when {
                    liveSongTitle != null -> {
                        val phasePrefix = when (flow?.phase) {
                            "paused" -> "停着　"
                            "talking" -> "小爱在说话　"
                            "resuming" -> "正在接着放　"
                            else -> ""
                        }
                        "$phasePrefix$liveSongTitle"
                    }
                    selected && currentTrack != null -> if (isPlaying) currentTrack.title else "停着　${currentTrack.title}"
                    pulse != null -> when (pulse.state) {
                        "listening" -> "正在听"
                        "sleep" -> "睡眠时段"
                        "error" -> "暂时读不到"
                        else -> "没有在听"
                    }
                    else -> target.subtitle.ifBlank { "没有在听" }
                }
                OutputKind.Tv, OutputKind.Cast -> when {
                    selected && currentTrack != null -> if (isPlaying) currentTrack.title else "停着　${currentTrack.title}"
                    else -> target.subtitle.ifBlank { "空闲" }
                }
            }

            SheetOptionRow(
                selected = selected,
                showCheckWhenSelected = false,
                onClick = { onSelectTarget(target.id) },
            ) {
                // 左侧 44dp 封面或设备图标（严格对齐 SpeakerChip.tsx + app.css:958 .picks i）
                when {
                    liveSongTitle != null -> {
                        CoverArtwork(
                            artwork = com.trackferry.nativeapp.network.ClientApiService.paletteForSeed("${target.id}-$liveSongTitle"),
                            size = DesignTokens.Layout.chipHeightDp,
                            cornerRadius = DesignTokens.Layout.dockBottomMarginDp,
                            coverUrl = liveCoverUrl,
                        )
                    }
                    selected && currentTrack != null -> {
                        CoverArtwork(
                            artwork = currentTrack.artwork,
                            size = DesignTokens.Layout.chipHeightDp,
                            cornerRadius = DesignTokens.Layout.dockBottomMarginDp,
                            coverUrl = currentTrack.coverUrl,
                        )
                    }
                    else -> {
                        Box(
                            modifier = Modifier
                                .size(DesignTokens.Layout.chipHeightDp)
                                .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                .background(palette.ink.copy(alpha = 0.09f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            OutputDeviceGlyph(
                                kind = target.kind,
                                tint = palette.ink,
                            )
                        }
                    }
                }
                Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = target.name,
                        color = palette.ink,
                        fontSize = DesignTokens.TypeSize.body,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (statusText.isNotBlank()) {
                        Text(
                            text = statusText,
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.micro,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (targetPlaying) {
                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                    QueueEqBars(tint = palette.stone)
                } else if (selected) {
                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                    TfVectorIcon(
                        icon = TfIcon.Check,
                        tint = palette.stone,
                        size = DesignTokens.Layout.gutterDp,
                    )
                }
            }
        }
    }
}

/**
 * 9b. 切换输出 / 推送接力抽屉（1:1 复刻 `web/src/components/SwitchOutput.tsx`）：
 * - 只列出除当前正在播放设备之外的其他在线输出（本机 / 小爱音箱 / 电视 / 投屏）；
 * - 平时每行只显示设备图标与设备名，无多余副标题；
 * - 点击任意设备整行立即发起接力推送，原地显示「正在读取进度… → 正在等它接上… → 已接上 ✓」。
 */
@Composable
internal fun SwitchOutputSheetContent(
    targets: List<OutputTarget>,
    activeTargetId: String,
    onSwitchTo: suspend (targetId: String, onStage: (String) -> Unit) -> Result<String>,
    onCompleted: (targetName: String) -> Unit,
    onFailed: (errorMessage: String) -> Unit,
) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    val choices = remember(targets, activeTargetId) {
        targets.filter { it.id != activeTargetId && (it.kind == OutputKind.Local || it.isOnline) }
    }
    var busyTargetId by remember { mutableStateOf("") }
    var stageText by remember { mutableStateOf("") }
    var doneTargetId by remember { mutableStateOf("") }
    var inlineError by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
        if (choices.isEmpty()) {
            Text(
                text = "当前没有其他在线的音箱或电视可切换。",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
                modifier = Modifier.padding(vertical = DesignTokens.Layout.dockBottomMarginDp),
            )
        } else {
            choices.forEach { target ->
                val isBusyRow = busyTargetId == target.id
                val isDoneRow = doneTargetId == target.id
                val isClickable = busyTargetId.isEmpty() && doneTargetId.isEmpty()
                val activeSub = when {
                    isDoneRow -> stageText.ifBlank { "已接上" }
                    isBusyRow -> stageText.ifBlank { "正在等它接上…" }
                    else -> ""
                }
                Box(modifier = Modifier.alpha(if (busyTargetId.isEmpty() || isBusyRow || isDoneRow) 1f else 0.48f)) {
                    SheetOptionRow(
                        selected = isBusyRow || isDoneRow,
                        showCheckWhenSelected = false,
                        onClick = if (isClickable) {
                            {
                                inlineError = null
                                busyTargetId = target.id
                                stageText = if (target.kind == OutputKind.Local) "正在切回本机…" else "正在读取进度…"
                                scope.launch {
                                    val res = onSwitchTo(target.id) { stage -> stageText = stage }
                                    res.onSuccess { targetName ->
                                        busyTargetId = ""
                                        doneTargetId = target.id
                                        stageText = "已接上"
                                        delay(280L)
                                        onCompleted(targetName)
                                    }.onFailure { err ->
                                        val msg = err.message?.takeIf { it.isNotBlank() } ?: "切换到 ${target.name} 失败"
                                        busyTargetId = ""
                                        doneTargetId = ""
                                        stageText = ""
                                        inlineError = msg
                                        onFailed(msg)
                                    }
                                }
                            }
                        } else null,
                    ) {
                        Box(
                            modifier = Modifier.size(DesignTokens.Layout.sheetHandleWidthDp),
                            contentAlignment = Alignment.Center,
                        ) {
                            OutputDeviceGlyph(
                                kind = target.kind,
                                tint = when {
                                    isDoneRow -> palette.ok
                                    isBusyRow -> palette.stone
                                    else -> palette.ink2
                                },
                            )
                        }
                        Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = target.name,
                                color = if (isBusyRow || isDoneRow) palette.stone else palette.ink,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (activeSub.isNotBlank()) {
                                Text(
                                    text = activeSub,
                                    color = if (isDoneRow) palette.ok else palette.ink2,
                                    fontSize = DesignTokens.TypeSize.micro,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (isDoneRow) {
                            Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                            TfVectorIcon(
                                icon = TfIcon.Check,
                                tint = palette.ok,
                                size = DesignTokens.Layout.gutterDp,
                            )
                        }
                    }
                }
            }
        }
        if (!inlineError.isNullOrBlank()) {
            Text(
                text = inlineError.orEmpty(),
                color = palette.bad,
                fontSize = DesignTokens.TypeSize.caption,
                modifier = Modifier.padding(top = DesignTokens.Layout.dockCapsulePaddingDp),
            )
        }
    }
}

/**
 * 严格对照 `SpeakerChip.tsx:12-16` SVG 路径绘制本机/音箱/电视图标。
 */
@Composable
internal fun OutputDeviceGlyph(
    kind: OutputKind,
    tint: Color,
    iconSize: androidx.compose.ui.unit.Dp = DesignTokens.Layout.gutterDp,
) {
    Canvas(modifier = Modifier.size(iconSize)) {
        val s = size.minDimension / 24f
        val sw = 1.6.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (kind) {
            OutputKind.Local -> {
                // hereIcon (handheld): <rect x="6.5" y="2.5" width="11" height="19" rx="2.8" /><path d="M10.5 18.6h3" />
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(6.5f * s, 2.5f * s),
                    size = Size(11f * s, 19f * s),
                    cornerRadius = CornerRadius(2.8f * s),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(10.5f * s, 18.6f * s),
                    end = Offset(13.5f * s, 18.6f * s),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            OutputKind.XiaoAi -> {
                // speakerIcon: <rect x="6" y="2.5" width="12" height="19" rx="5" /><path d="M9.4 6.5h5.2" /><circle cx="12" cy="14.5" r="2.6" />
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(6f * s, 2.5f * s),
                    size = Size(12f * s, 19f * s),
                    cornerRadius = CornerRadius(5f * s),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(9.4f * s, 6.5f * s),
                    end = Offset(14.6f * s, 6.5f * s),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawCircle(
                    color = tint,
                    radius = 2.6f * s,
                    center = Offset(12f * s, 14.5f * s),
                    style = stroke,
                )
            }
            OutputKind.Tv -> {
                // tvIcon: <rect x="3" y="4" width="18" height="13" rx="2" /><path d="M8 21h8m-4-4v4" />
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3f * s, 4f * s),
                    size = Size(18f * s, 13f * s),
                    cornerRadius = CornerRadius(2f * s),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(8f * s, 21f * s),
                    end = Offset(16f * s, 21f * s),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(12f * s, 17f * s),
                    end = Offset(12f * s, 21f * s),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            OutputKind.Cast -> {
                // castIcon: 屏幕框 + 左下角双层信号弧
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(3f * s, 4.5f * s),
                    size = Size(18f * s, 15f * s),
                    cornerRadius = CornerRadius(2.4f * s),
                    style = stroke,
                )
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(-2f * s, 14.5f * s),
                    size = Size(10f * s, 10f * s),
                    style = stroke,
                )
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(-5f * s, 11.5f * s),
                    size = Size(16f * s, 16f * s),
                    style = stroke,
                )
            }
        }
    }
}

/**
 * 10. 加入歌单抽屉
 */
@Composable
fun AddToPlaylistBottomSheet(
    visible: Boolean,
    playlists: List<Playlist>,
    trackTitle: String,
    onDismiss: () -> Unit,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    onPickPlaylist: (String) -> Unit,
    onOpenCreatePlaylist: (() -> Unit)? = null,
) {
    GlassBottomSheet(
        visible = visible,
        title = "把《$trackTitle》加入",
        onDismiss = onDismiss,
        showBack = showBack,
        onBack = onBack,
    ) {
        AddToPlaylistSheetContent(
            playlists = playlists,
            onPickPlaylist = {
                onPickPlaylist(it)
                onDismiss()
            },
            onOpenCreatePlaylist = onOpenCreatePlaylist,
        )
    }
}

private data class RemoteAddPlaylistSource(
    val id: String,
    val name: String,
    val canCreate: Boolean,
)

private data class RemoteAddPlaylistItem(
    val guid: String,
    val name: String,
    val trackCount: Int,
    val local: Boolean,
    val from: String,
    val readOnly: Boolean,
)

@Composable
internal fun AddToPlaylistSheetContent(
    playlists: List<Playlist>,
    track: Track? = null,
    onPickPlaylist: (String) -> Unit,
    onOpenCreatePlaylist: (() -> Unit)? = null,
    onCompleted: ((String) -> Unit)? = null,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val isLive = AdminApiHelper.rememberIsLive(app)
    val scope = rememberCoroutineScope()

    val isOnlineTrack = remember(track?.id) {
        track != null && (track.id.contains(':') || track.id.toLongOrNull() == null)
    }
    var loading by remember(track?.id, isLive) { mutableStateOf(isLive) }
    var busy by remember(track?.id) { mutableStateOf(false) }
    var errorMsg by remember(track?.id) { mutableStateOf<String?>(null) }
    var canRemoteAcquire by remember(track?.id) { mutableStateOf(false) }
    var selectedSource by remember(track?.id) { mutableStateOf("all") }
    var makingNew by remember(track?.id) { mutableStateOf(false) }
    var newListName by remember(track?.id) { mutableStateOf("") }
    var newListDest by remember(track?.id) { mutableStateOf("local") }
    var remoteSources by remember(track?.id) { mutableStateOf<List<RemoteAddPlaylistSource>>(emptyList()) }
    var remotePlaylists by remember(track?.id) { mutableStateOf<List<RemoteAddPlaylistItem>>(emptyList()) }
    var unavailableNames by remember(track?.id) { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(track?.id, isLive) {
        if (!isLive || app == null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        errorMsg = null
        var remoteOk = false
        if (isOnlineTrack && !app.currentMe.value.isLocalPlayer) {
            AdminApiHelper.requestJson(app, "GET", "/api/acquire").onSuccess { acq ->
                val ready = acq.optJSONObject("status")?.optBoolean("ready", false) ?: false
                val autoPl = acq.optJSONObject("settings")?.optBoolean("auto_playlist", false) ?: false
                remoteOk = ready && autoPl
            }
        }
        canRemoteAcquire = remoteOk
        val plRes = AdminApiHelper.requestJson(app, "GET", "/api/library/playlists?source=all")
        plRes.onSuccess { root ->
            val srcArr = root.optJSONArray("sources")
            val parsedSrc = buildList {
                if (srcArr != null) {
                    for (i in 0 until srcArr.length()) {
                        val o = srcArr.optJSONObject(i) ?: continue
                        val sid = o.optString("id").ifBlank { continue }
                        add(
                            RemoteAddPlaylistSource(
                                id = sid,
                                name = o.optString("name").ifBlank { sid },
                                canCreate = o.optBoolean("can_create", sid == "local"),
                            ),
                        )
                    }
                }
            }.ifEmpty { listOf(RemoteAddPlaylistSource("local", "TrackFerry 本地", true)) }

            val plArr = root.optJSONArray("playlists")
            val parsedPl = buildList {
                if (plArr != null) {
                    for (i in 0 until plArr.length()) {
                        val o = plArr.optJSONObject(i) ?: continue
                        val guid = o.optString("guid").ifBlank { o.optString("id") }.ifBlank { continue }
                        val isLocal = o.optBoolean("local", guid.startsWith("local~") || !guid.contains('~'))
                        add(
                            RemoteAddPlaylistItem(
                                guid = guid,
                                name = o.optString("name", "未命名歌单"),
                                trackCount = o.optInt("trackCount", o.optInt("count", 0)),
                                local = isLocal,
                                from = o.optString("from").ifBlank { if (isLocal) "TrackFerry 本地" else "" },
                                readOnly = o.optBoolean("read_only", false),
                            ),
                        )
                    }
                }
            }
            val unavailArr = root.optJSONArray("unavailable")
            unavailableNames = buildList {
                if (unavailArr != null) {
                    for (i in 0 until unavailArr.length()) {
                        val n = unavailArr.optJSONObject(i)?.optString("name").orEmpty()
                        if (n.isNotBlank()) add(n)
                    }
                }
            }
            if (isOnlineTrack && !remoteOk) {
                remotePlaylists = parsedPl.filter { it.local }
                remoteSources = parsedSrc.filter { it.id == "local" }
            } else {
                remotePlaylists = parsedPl
                remoteSources = parsedSrc
            }
        }.onFailure { err ->
            errorMsg = err.message ?: "读取歌单列表失败"
        }
        loading = false
    }

    fun submitWrite(name: String, ids: List<String>) {
        if (busy || app == null || track == null) return
        busy = true
        errorMsg = null
        scope.launch {
            val songObj = JSONObject().apply {
                val tid = track.id.toLongOrNull()
                if (tid != null && tid > 0L) {
                    put("track_id", tid)
                } else {
                    val raw = track.id.removePrefix("online:")
                    val cleanKey = if (raw.contains(':')) raw else "${track.sourceKey}:$raw"
                    put("key", cleanKey)
                }
            }
            val body = JSONObject().apply {
                put("ids", JSONArray(ids))
                put("song", songObj)
            }
            if (app.currentMe.value.isLocalPlayer) {
                val results = ids.map { id ->
                    val encoded = URLEncoder.encode(id, "UTF-8").replace("+", "%20")
                    AdminApiHelper.requestJson(app, "POST", "/api/library/playlists/$encoded/tracks", songObj)
                }
                val failed = results.count { it.isFailure }
                val changed = results.count { it.getOrNull()?.optBoolean("changed") == true }
                val queued = results.count { it.getOrNull()?.optBoolean("queued") == true }
                busy = false
                if (failed > 0) errorMsg = "已加入 $changed 张，排队 $queued 张，失败 $failed 张"
                else onCompleted?.invoke(if (changed + queued == 0) "「$name」里已经有这首歌" else "已加入 $changed 张，排队 $queued 张")
                    ?: onPickPlaylist(ids.first())
                return@launch
            }
            AdminApiHelper.requestJson(app, "POST", "/api/lists/playlist-writes", body)
                .onSuccess { root ->
                    val result = com.trackferry.nativeapp.core.TfCoreBridge.writeOutcome(root, ids)
                    val changed = result?.optInt("changed") ?: 0
                    val queued = result?.optInt("queued") ?: 0
                    val failedMsg = result?.optString("error") ?: "未收到完整写入结果"
                    if (failedMsg.isNotBlank()) {
                        errorMsg = "已加入 $changed 张，排队 $queued 张。$failedMsg"
                    } else {
                        val toast = when {
                            queued > 0 && changed > 0 -> "已加入本地歌单，正在转存，入库后同步到「$name」"
                            queued > 0 -> "正在转存《${track.title}》到曲库，入库后自动加入「$name」"
                            changed > 0 -> "已加入${if (ids.size > 1) "${ids.size} 张" else ""}「$name」歌单"
                            else -> "「$name」里已经有这首歌"
                        }
                        onCompleted?.invoke(toast) ?: onPickPlaylist(ids.first())
                    }
                }
                .onFailure { err ->
                    errorMsg = err.message ?: "加入歌单失败"
                }
            busy = false
        }
    }

    // 离线/沙盒模式回退原有本地歌单列表
    if (!isLive || app == null || track == null) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = DesignTokens.Layout.controlPlayMaxWidthDp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2),
        ) {
            if (onOpenCreatePlaylist != null) {
                item(key = "create-new-playlist") {
                    SheetOptionRow(selected = false, showCheckWhenSelected = false, onClick = onOpenCreatePlaylist) {
                        Box(
                            modifier = Modifier
                                .size(DesignTokens.Layout.chipHeightDp)
                                .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                .background(palette.ink.copy(alpha = 0.09f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            TfVectorIcon(icon = TfIcon.Plus, tint = palette.ink, size = DesignTokens.Layout.gutterDp)
                        }
                        Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("新建本地歌单", color = palette.ink, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
                            Text("建好就把这首放进去", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                        }
                    }
                }
            }
            val writablePlaylists = playlists.filterNot { it.readOnly }
            keyedItems(writablePlaylists, key = { it.id }) { pl ->
                SheetOptionRow(selected = false, onClick = { onPickPlaylist(pl.id) }) {
                    Box(
                        modifier = Modifier
                            .size(DesignTokens.Layout.chipHeightDp)
                            .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                            .background(palette.ink.copy(alpha = 0.09f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        TfVectorIcon(icon = TfIcon.AddToPlaylist, tint = palette.ink, size = DesignTokens.Layout.gutterDp)
                    }
                    Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(pl.name, color = palette.ink, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${maxOf(pl.trackCount, pl.trackIds.size)} 首", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                    }
                }
            }
        }
        return
    }

    val locations = remoteSources.ifEmpty { listOf(RemoteAddPlaylistSource("local", "TrackFerry 本地", true)) }
    val filtered = remember(remotePlaylists, selectedSource) {
        remotePlaylists.filter { item ->
            !item.readOnly && (selectedSource == "all" || selectedSource == (if (item.local) "local" else item.guid.substringBefore('~')))
        }
    }
    val groupedByName = remember(filtered) {
        val map = linkedMapOf<String, MutableList<RemoteAddPlaylistItem>>()
        filtered.distinctBy { it.guid }.forEach { item ->
            val k = item.name.trim().replace(Regex("\\s+"), " ").lowercase()
            map.getOrPut(k) { mutableListOf() }.add(item)
        }
        map.values.toList()
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
    ) {
        if (!errorMsg.isNullOrBlank()) {
            Text(text = errorMsg.orEmpty(), color = palette.bad, fontSize = DesignTokens.TypeSize.caption)
        }
        if (isOnlineTrack) {
            Text(
                text = if (canRemoteAcquire) "选曲库服务器的歌单时，先自动转存再加入。" else "在线歌曲可加入 TrackFerry 本地歌单。",
                color = palette.ink2,
                fontSize = DesignTokens.TypeSize.micro,
            )
        }
        if (unavailableNames.isNotEmpty()) {
            Text(
                text = "${unavailableNames.joinToString("、")}的歌单暂时读不到。",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.micro,
            )
        }
        // 多来源歌单筛选胶囊（对齐 AddTo.tsx:149 ListSourcePicker）
        if ((!isOnlineTrack || canRemoteAcquire) && locations.size > 1 && !makingNew) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val chips = listOf(RemoteAddPlaylistSource("all", "全部歌单", false)) + locations
                keyedItems(chips, key = { it.id }) { src ->
                    val on = selectedSource == src.id
                    Text(
                        text = src.name,
                        color = if (on) palette.inkBright else palette.ink2,
                        fontSize = DesignTokens.TypeSize.micro,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (on) palette.ink.copy(alpha = 0.14f) else palette.ink.copy(alpha = 0.06f))
                            .clickable(enabled = !busy) { selectedSource = src.id }
                            .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.sheetHandleHeightDp),
                    )
                }
            }
        }

        if (loading) {
            Text(
                text = "正在读取歌单…",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
                modifier = Modifier.padding(vertical = DesignTokens.Layout.gutterDp),
            )
        } else if (makingNew) {
            val creatable = locations.filter { it.canCreate }.ifEmpty { listOf(RemoteAddPlaylistSource("local", "TrackFerry 本地", true)) }
            val activeDest = creatable.firstOrNull { it.id == newListDest } ?: creatable.first()
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp)) {
                OutlinedTextField(
                    value = newListName,
                    onValueChange = { newListName = it.take(if (activeDest.id == "feiniu") 32 else 40) },
                    label = { Text("歌单名称") },
                    placeholder = { Text("输入歌单名称") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (creatable.size > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                        creatable.forEach { d ->
                            val on = d.id == activeDest.id
                            Text(
                                text = d.name,
                                color = if (on) palette.inkBright else palette.ink2,
                                fontSize = DesignTokens.TypeSize.micro,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (on) palette.ink.copy(alpha = 0.14f) else palette.ink.copy(alpha = 0.06f))
                                    .clickable(enabled = !busy) { newListDest = d.id }
                                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.sheetHandleHeightDp),
                            )
                        }
                    }
                } else {
                    Text(text = "保存在 ${activeDest.name}。", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PwaButton(text = "取消", kind = PwaBtnKind.Quiet, enabled = !busy, onClick = { makingNew = false })
                    Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                    PwaButton(
                        text = if (busy) "正在新建并加入…" else "创建歌单",
                        kind = PwaBtnKind.Primary,
                        enabled = !busy && newListName.trim().isNotEmpty(),
                        onClick = {
                            val title = newListName.trim()
                            if (title.isEmpty()) return@PwaButton
                            busy = true
                            errorMsg = null
                            scope.launch {
                                val createBody = JSONObject().put("name", title).put("source", activeDest.id)
                                AdminApiHelper.requestJson(app, "POST", "/api/lists", createBody)
                                    .onSuccess { created ->
                                        val guid = created.optString("guid").ifBlank { created.optString("id") }
                                        val createdName = created.optString("name").ifBlank { title }
                                        busy = false
                                        if (guid.isNotBlank()) {
                                            submitWrite(createdName, listOf(guid))
                                        } else {
                                            errorMsg = "新建歌单返回缺少标识"
                                        }
                                    }
                                    .onFailure { err ->
                                        busy = false
                                        errorMsg = err.message ?: "新建歌单失败"
                                    }
                            }
                        },
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = DesignTokens.Layout.controlPlayMaxWidthDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2),
            ) {
                item(key = "create-new-playlist") {
                    SheetOptionRow(
                        selected = false,
                        showCheckWhenSelected = false,
                        onClick = {
                            if (!busy) {
                                newListDest = if (selectedSource == "all") "local" else selectedSource
                                newListName = ""
                                makingNew = true
                            }
                        },
                    ) {
                        Box(
                            modifier = Modifier
                                .size(DesignTokens.Layout.chipHeightDp)
                                .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                .background(palette.ink.copy(alpha = 0.09f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            TfVectorIcon(icon = TfIcon.Plus, tint = palette.ink, size = DesignTokens.Layout.gutterDp)
                        }
                        Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if ((isOnlineTrack && !canRemoteAcquire) || locations.size < 2) "新建本地歌单" else "新建歌单",
                                color = palette.ink,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "建好就把这首放进去",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.micro,
                            )
                        }
                    }
                }
                groupedByName.forEach { items ->
                    items.forEach { item ->
                        item(key = "pl-${item.guid}") {
                            SheetOptionRow(
                                selected = false,
                                showCheckWhenSelected = false,
                                onClick = { submitWrite(item.name, listOf(item.guid)) },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(DesignTokens.Layout.chipHeightDp)
                                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                        .background(palette.ink.copy(alpha = 0.09f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TfVectorIcon(icon = TfIcon.AddToPlaylist, tint = palette.ink, size = DesignTokens.Layout.gutterDp)
                                }
                                Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        color = palette.ink,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val prefix = if (locations.size > 1) "${item.from.ifBlank { "TrackFerry 本地" }} · " else ""
                                    Text(
                                        text = "$prefix${item.trackCount} 首",
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    if (items.size > 1) {
                        val first = items.first()
                        item(key = "pl-all-${first.guid}") {
                            SheetOptionRow(
                                selected = false,
                                showCheckWhenSelected = false,
                                onClick = { submitWrite(first.name, items.map { it.guid }) },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(DesignTokens.Layout.chipHeightDp)
                                        .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                        .background(palette.ink.copy(alpha = 0.09f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TfVectorIcon(icon = TfIcon.AddToPlaylist, tint = palette.ink, size = DesignTokens.Layout.gutterDp)
                                }
                                Spacer(Modifier.width(DesignTokens.Layout.dockBottomMarginDp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${first.name}（全部 ${items.size} 张）",
                                        color = palette.ink,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${items.joinToString("、") { it.from.ifBlank { "TrackFerry 本地" } }}都加一份",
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
        }
    }
}
