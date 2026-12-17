package com.trackferry.nativeapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.SvgPathIcon
import com.trackferry.nativeapp.design.rememberIosFlingBehavior
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.stage.CoverArtwork
import com.trackferry.nativeapp.network.AdminApiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class MissingTrackItem(
    val title: String,
    val artist: String,
    val plays: Int,
    val lastMs: Long,
    val lists: List<String> = emptyList(),
)

internal fun sandboxMissingTracks(): List<MissingTrackItem> = listOf(
    MissingTrackItem(
        title = "雾港电台",
        artist = "林间风",
        plays = 5,
        lastMs = System.currentTimeMillis() - 86_400_000L,
        lists = listOf("深夜开车慢摇"),
    ),
    MissingTrackItem(
        title = "秋夜渡口",
        artist = "远山乐队",
        plays = 3,
        lastMs = System.currentTimeMillis() - 3 * 86_400_000L,
        lists = listOf("通勤民谣精选"),
    ),
    MissingTrackItem(
        title = "玻璃海与风",
        artist = "青苔",
        plays = 2,
        lastMs = System.currentTimeMillis() - 5 * 86_400_000L,
    ),
    MissingTrackItem(
        title = "长街雨落时",
        artist = "白露",
        plays = 1,
        lastMs = System.currentTimeMillis() - 9 * 86_400_000L,
    ),
)

internal suspend fun loadMissingTracks(app: TrackFerryApp?): Pair<List<MissingTrackItem>, String?> = withContext(Dispatchers.IO) {
    if (!AdminApiHelper.isLive(app)) {
        return@withContext sandboxMissingTracks() to null
    }
    val res = AdminApiHelper.requestJson(app, "GET", "/api/library/missing")
    res.fold(
        onSuccess = { root ->
            val arr = root.optJSONArray("songs") ?: JSONArray()
            val out = ArrayList<MissingTrackItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val listsArr = o.optJSONArray("lists")
                val lists = buildList {
                    if (listsArr != null) {
                        for (j in 0 until listsArr.length()) {
                            val name = listsArr.optString(j)
                            if (name.isNotBlank()) add(name)
                        }
                    }
                }
                out.add(
                    MissingTrackItem(
                        title = o.optString("title"),
                        artist = o.optString("artist"),
                        plays = o.optInt("plays", 0),
                        lastMs = o.optLong("last_ms", 0L),
                        lists = lists,
                    ),
                )
            }
            out to null
        },
        onFailure = { err ->
            emptyList<MissingTrackItem>() to (err.message ?: "读取缺歌清单失败")
        },
    )
}

private suspend fun postMissingJson(app: TrackFerryApp?, path: String, payload: JSONObject): Result<JSONObject> {
    if (!AdminApiHelper.isLive(app)) return Result.success(JSONObject())
    return AdminApiHelper.requestJson(app, "POST", path, payload)
}

private fun formatMissingDay(ms: Long): String {
    if (ms <= 0L) return ""
    return runCatching {
        SimpleDateFormat("yyyy.MM.dd", Locale.CHINA).format(Date(ms))
    }.getOrDefault("")
}

private fun missingArtworkFor(seed: Int): ArtworkPalette {
    val h = (Math.floorMod(seed * 67, 360)).toFloat()
    return ArtworkPalette(
        primary = Color.hsv(h, 0.36f, 0.56f),
        secondary = Color.hsv((h + 24f) % 360f, 0.42f, 0.34f),
        accent = Color.hsv((h + 140f) % 360f, 0.28f, 0.85f),
    )
}

/**
 * 曲库 `.redraw` 栏「缺歌 N」胶囊图标与按钮（1:1 对齐 web/src/pages/Library.tsx:487 + app.css:1018 `.pill`）。
 */
@Composable
fun LibraryMissingPill(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    if (count <= 0) return
    Row(
        modifier = modifier
            .height(DesignTokens.Layout.chipHeightDp)
            .clip(CircleShape)
            .background(palette.ink.copy(alpha = 0.10f))
            .border(DesignTokens.Glass.borderWidth * 0.65f, palette.ink.copy(alpha = 0.16f), CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.gutterDp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
    ) {
        Canvas(modifier = Modifier.size(DesignTokens.Layout.gutterDp - DesignTokens.Layout.dockCapsulePaddingDp / 2)) {
            val r = size.minDimension * 0.40f
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(
                color = palette.ink2,
                radius = r,
                center = c,
                style = Stroke(
                    width = size.minDimension * 0.09f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(size.minDimension * 0.19f, size.minDimension * 0.125f), 0f),
                ),
            )
            drawCircle(
                color = palette.ink2,
                radius = size.minDimension * 0.10f,
                center = c,
            )
        }
        Text("缺歌", color = palette.ink, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight(520))
        Text(count.toString(), color = palette.stone, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight(520))
    }
}

/**
 * 曲库「缺歌清单」页（1:1 复刻 web/src/pages/Library.tsx:773-890 MissingPage）。
 */
@Composable
fun MissingTracksScreen(
    onBack: () -> Unit,
    onSearchTrack: (String) -> Unit,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = context.applicationContext as? TrackFerryApp
    val scope = rememberCoroutineScope()
    val fling = rememberIosFlingBehavior()
    val bottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp + navBarBottom()

    var songs by remember { mutableStateOf<List<MissingTrackItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var gone by remember { mutableStateOf<MissingTrackItem?>(null) }
    var busyKey by remember { mutableStateOf("") }
    var batchBusy by remember { mutableStateOf(false) }
    var toastMsg by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val acquireTasks = remember { mutableStateListOf<AcquireTaskItem>() }
    var showAcquireQueueDialog by remember { mutableStateOf(false) }
    var selectedAcquireTaskId by remember { mutableStateOf<String?>(null) }
    var acquireQueueBusy by remember { mutableStateOf(false) }
    var acquireQueueMsg by remember { mutableStateOf<String?>(null) }
    val isLive = AdminApiHelper.rememberIsLive(app)

    fun applyAcquireTasks(root: JSONObject) {
        val overview = root.optJSONObject("overview") ?: root
        parseAcquireTasksJson(overview)?.let { parsed ->
            acquireTasks.clear()
            acquireTasks.addAll(parsed)
        }
    }

    suspend fun refreshAcquireQueue(): String? {
        if (!isLive || app == null) return null
        var errMsg: String? = null
        AdminApiHelper.requestJson(app, "GET", "/api/acquire")
            .onSuccess(::applyAcquireTasks)
            .onFailure { errMsg = it.message ?: "刷新转存队列失败" }
        return errMsg
    }

    fun retryAcquireTasks(taskId: String = "", closeDetailOnSuccess: Boolean = false) {
        if (acquireQueueBusy || !isLive || app == null) return
        acquireQueueBusy = true
        acquireQueueMsg = null
        scope.launch {
            val body = JSONObject().apply {
                if (taskId.isNotBlank()) put("id", taskId)
            }
            AdminApiHelper.requestJson(app, "POST", "/api/acquire/tasks/retry", body)
                .onSuccess { res ->
                    applyAcquireTasks(res)
                    val msg = if (taskId.isBlank()) "已重新排队失败任务" else "已重新排队这首歌"
                    acquireQueueMsg = msg
                    toastMsg = true to msg
                    if (closeDetailOnSuccess) selectedAcquireTaskId = null
                }
                .onFailure { err ->
                    val msg = err.message ?: "重试失败"
                    acquireQueueMsg = msg
                    toastMsg = false to msg
                }
            acquireQueueBusy = false
        }
    }

    fun clearFinishedAcquireTasks() {
        if (acquireQueueBusy) return
        if (!isLive || app == null) {
            val kept = acquireTasks.filter { it.isActive }
            acquireTasks.clear()
            acquireTasks.addAll(kept)
            acquireQueueMsg = "已清理已完成记录"
            return
        }
        acquireQueueBusy = true
        acquireQueueMsg = null
        scope.launch {
            AdminApiHelper.requestJson(app, "DELETE", "/api/acquire/tasks")
                .onSuccess { res ->
                    applyAcquireTasks(res)
                    val removed = res.optInt("removed", 0)
                    val msg = if (removed > 0) "已清理 $removed 条已完成记录" else "没有可清理的已完成记录"
                    acquireQueueMsg = msg
                    toastMsg = true to msg
                    if (selectedAcquireTaskId != null && acquireTasks.none { it.id == selectedAcquireTaskId }) {
                        selectedAcquireTaskId = null
                    }
                }
                .onFailure { err ->
                    val msg = err.message ?: "清理失败"
                    acquireQueueMsg = msg
                    toastMsg = false to msg
                }
            acquireQueueBusy = false
        }
    }

    val acquireActiveCount = acquireTasks.count { it.isActive }
    LaunchedEffect(isLive, acquireActiveCount, showAcquireQueueDialog) {
        if (!isLive || app == null) return@LaunchedEffect
        if (showAcquireQueueDialog) refreshAcquireQueue()
        while (acquireTasks.any { it.isActive }) {
            delay(2_400L)
            val prevActive = acquireTasks.count { it.isActive }
            refreshAcquireQueue()
            if (acquireTasks.count { it.isActive } < prevActive) {
                val (reloaded, reloadErr) = loadMissingTracks(app)
                if (reloadErr == null) songs = reloaded
            }
        }
    }

    LaunchedEffect(isLive) {
        val (loaded, err) = loadMissingTracks(app)
        songs = loaded
        error = err
        refreshAcquireQueue()
    }

    LaunchedEffect(gone) {
        if (gone != null) {
            delay(8_000)
            gone = null
        }
    }

    LaunchedEffect(toastMsg) {
        if (toastMsg != null) {
            delay(3_200)
            toastMsg = null
        }
    }

    fun dismissOrRestore(item: MissingTrackItem, restore: Boolean) {
        error = null
        val cur = songs.orEmpty()
        songs = if (restore) {
            (cur + item).distinctBy { "${it.title}\n${it.artist}" }
        } else {
            cur.filterNot { it.title == item.title && it.artist == item.artist }
        }
        gone = if (restore) null else item
        scope.launch {
            val payload = JSONObject()
                .put("title", item.title)
                .put("artist", item.artist)
                .put("back", restore)
            val res = postMissingJson(app, "/api/library/missing/dismiss", payload)
            if (res.isFailure) {
                error = res.exceptionOrNull()?.message ?: "操作失败"
                val (reloaded, _) = loadMissingTracks(app)
                songs = reloaded
            }
        }
    }

    fun fillOne(item: MissingTrackItem) {
        val k = "${item.title}\n${item.artist}"
        if (busyKey.isNotEmpty()) return
        busyKey = k
        scope.launch {
            val payload = JSONObject().put(
                "songs",
                JSONArray().put(JSONObject().put("title", item.title).put("artist", item.artist)),
            )
            val res = postMissingJson(app, "/api/acquire/tasks", payload)
            busyKey = ""
            if (res.isSuccess) {
                res.getOrNull()?.let(::applyAcquireTasks)
                val firstStatus = res.getOrNull()?.optJSONArray("tasks")?.optJSONObject(0)?.optString("status").orEmpty()
                toastMsg = true to if (firstStatus == "existed") "《${item.title}》曲库里已经有了" else "《${item.title}》已加入转存队列"
                refreshAcquireQueue()
            } else {
                toastMsg = false to (res.exceptionOrNull()?.message ?: "加入转存失败")
            }
        }
    }

    fun fillAll() {
        if (batchBusy) return
        val total = songs?.size ?: 0
        if (total == 0) return
        batchBusy = true
        scope.launch {
            val payload = JSONObject().put("limit", 50)
            val res = postMissingJson(app, "/api/acquire/missing", payload)
            batchBusy = false
            if (res.isSuccess) {
                res.getOrNull()?.let(::applyAcquireTasks)
                val q = res.getOrNull()?.optInt("queued", total) ?: total
                toastMsg = true to if (q > 0) "$q 首缺歌已加入转存队列" else "没有要补的缺歌"
                refreshAcquireQueue()
            } else {
                toastMsg = false to (res.exceptionOrNull()?.message ?: "批量补齐失败")
            }
        }
    }

    fun exportCsv() {
        if (AdminApiHelper.isLive(app)) {
            scope.launch {
                AdminApiHelper.requestBytes(app, "GET", "/api/library/missing.csv")
                    .onSuccess { bytes ->
                        val csvText = bytes.decodeToString()
                        val file = java.io.File(context.cacheDir, "trackferry-missing.csv")
                        runCatching { file.writeBytes(bytes) }
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("TrackFerry 缺歌清单", csvText))
                        toastMsg = true to "已导出缺歌 CSV（已保存到缓存并复制到剪贴板）"
                    }
                    .onFailure { err ->
                        toastMsg = false to (err.message ?: "导出缺歌表格失败")
                    }
            }
            return
        }
        val csv = buildString {
            appendLine("歌名,歌手,播放次数,最近播放,所属歌单")
            songs.orEmpty().forEach { s ->
                appendLine("\"${s.title}\",\"${s.artist}\",${s.plays},\"${formatMissingDay(s.lastMs)}\",\"${s.lists.joinToString("/")}\"")
            }
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("TrackFerry 缺歌清单", csv))
        toastMsg = true to "已复制缺歌表格（CSV）到剪贴板"
    }

    val sortedSongs = remember(songs) {
        songs.orEmpty().sortedWith(compareByDescending<MissingTrackItem> { it.plays }.thenByDescending { it.lastMs })
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            flingBehavior = fling,
            contentPadding = PaddingValues(
                start = DesignTokens.Layout.gutterDp,
                end = DesignTokens.Layout.gutterDp,
                top = DesignTokens.Layout.dockBottomMarginDp,
                bottom = bottomClearance,
            ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            item(key = "missing_head") {
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp)) {
                    LibraryBackLink(label = "曲库", onClick = onBack)
                    Text(
                        text = "缺歌清单",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.displayLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "最近在线放过、曲库还没有的歌。补进曲库后自动消失。",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                    )
                    if (sortedSongs.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = DesignTokens.Layout.dockCapsulePaddingDp),
                        ) {
                            PwaButton(
                                text = if (batchBusy) "正在排队…" else "经曲库服务器全部补齐",
                                kind = PwaBtnKind.Primary,
                                enabled = !batchBusy,
                                onClick = ::fillAll,
                            )
                            PwaButton(
                                text = "导出表格",
                                kind = PwaBtnKind.Default,
                                onClick = ::exportCsv,
                            )
                        }
                    }
                    if (acquireTasks.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                                .background(palette.elevated.copy(alpha = 0.48f))
                                .border(
                                    DesignTokens.Glass.borderWidth,
                                    palette.lineSoft,
                                    RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp),
                                )
                                .padding(DesignTokens.Layout.spaceXlDp),
                        ) {
                            AcquireQueueSummarySection(
                                tasks = acquireTasks.toList(),
                                busy = acquireQueueBusy,
                                showFailedBanner = true,
                                onRetryAllFailed = { retryAcquireTasks() },
                                onOpenAll = {
                                    selectedAcquireTaskId = null
                                    acquireQueueMsg = null
                                    showAcquireQueueDialog = true
                                },
                                onOpenTask = { taskId ->
                                    selectedAcquireTaskId = taskId
                                    acquireQueueMsg = null
                                    showAcquireQueueDialog = true
                                },
                            )
                        }
                    }
                    if (!error.isNullOrBlank()) {
                        Text(error.orEmpty(), color = palette.bad, fontSize = DesignTokens.TypeSize.caption)
                    }
                }
            }

            if (songs != null && sortedSongs.isEmpty()) {
                item(key = "missing_empty") {
                    Text(
                        text = "点过的歌，曲库里都有。",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.body,
                        modifier = Modifier.padding(vertical = DesignTokens.Layout.controlSecondaryIconDp),
                    )
                }
            }

            keyedItems(
                items = sortedSongs,
                key = { "${it.title}|${it.artist}|${it.lastMs}" },
                contentType = { "missing_row" },
            ) { s ->
                val rowKey = "${s.title}\n${s.artist}"
                val metaParts = buildList {
                    add(s.artist.ifBlank { "没有歌手信息" })
                    if (s.plays > 0) add("放过 ${s.plays} 次")
                    val d = formatMissingDay(s.lastMs)
                    if (d.isNotBlank()) add(d)
                    if (s.lists.isNotEmpty()) add("在网易云歌单${s.lists.joinToString("") { "“$it”" }}里")
                }.joinToString("　")

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                        .clickable { onSearchTrack("${s.title} ${s.artist}".trim()) }
                        .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    CoverArtwork(
                        artwork = missingArtworkFor(s.title.hashCode()),
                        size = DesignTokens.Layout.trackCoverSizeDp,
                        cornerRadius = DesignTokens.Layout.trackCoverRadiusDp,
                        hideArtwork = false,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2),
                    ) {
                        Text(
                            text = s.title,
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.body,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = metaParts,
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.micro,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // 单首转存到曲库
                    Box(
                        modifier = Modifier
                            .size(DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.dockBottomMarginDp)
                            .clip(CircleShape)
                            .clickable(enabled = busyKey.isEmpty()) { fillOne(s) },
                        contentAlignment = Alignment.Center,
                    ) {
                        SvgPathIcon(
                            pathData = "M12 4v10m0 0-4-4m4 4 4-4M5 18h14",
                            tint = if (busyKey == rowKey) palette.stone else palette.ink2,
                            size = DesignTokens.Layout.gutterDp,
                        )
                    }
                    // 移除
                    Box(
                        modifier = Modifier
                            .size(DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.dockBottomMarginDp)
                            .clip(CircleShape)
                            .clickable { dismissOrRestore(s, restore = false) },
                        contentAlignment = Alignment.Center,
                    ) {
                        SvgPathIcon(
                            pathData = "M6 6l12 12M18 6 6 18",
                            tint = palette.ink3,
                            size = DesignTokens.Layout.dockBottomMarginDp + DesignTokens.Layout.dockCapsulePaddingDp,
                        )
                    }
                }
            }
        }

        // 移除撤销条（对齐 Library.tsx:886）与操作提示
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomClearance, start = DesignTokens.Layout.gutterDp, end = DesignTokens.Layout.gutterDp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
        ) {
            AnimatedVisibility(visible = gone != null, enter = fadeIn(), exit = fadeOut()) {
                gone?.let { removed ->
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(palette.ok)
                            .clickable { dismissOrRestore(removed, restore = true) }
                            .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                    ) {
                        Text(
                            text = "已移除《${removed.title}》，点这里撤销",
                            color = palette.inkOnStone,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            AnimatedVisibility(visible = toastMsg != null, enter = fadeIn(), exit = fadeOut()) {
                toastMsg?.let { (ok, msg) ->
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (ok) palette.stone else palette.bad)
                            .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                    ) {
                        Text(msg, color = palette.inkOnStone, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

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
                    scope.launch {
                        val err = refreshAcquireQueue()
                        acquireQueueMsg = err ?: "已刷新转存队列"
                    }
                },
                onDismiss = {
                    showAcquireQueueDialog = false
                    selectedAcquireTaskId = null
                },
            )
        }
    }
}
