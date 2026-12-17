package com.trackferry.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.trackferry.nativeapp.core.SourceCatalog
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.GlassBottomSheet
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfVectorIcon
import org.json.JSONObject

/** 转存任务单条数据（1:1 对齐 web/src/api.ts AcquireTask）。 */
internal data class AcquireTaskItem(
    val id: String,
    val key: String = "",
    val source: String = "",
    val origin: String = "",
    val title: String,
    val artist: String = "",
    val album: String = "",
    val status: String = "queued",
    val message: String = "",
    val savedPath: String = "",
    val format: String = "",
    val bytes: Long = 0L,
    val trackId: Long = 0L,
    val wantFavorites: Int = 0,
    val wantPlaylists: Int = 0,
    val createdMs: Long = 0L,
    val updatedMs: Long = 0L,
) {
    val isActive: Boolean
        get() = status == "queued" || status == "downloading" || status == "tagging" || status == "scanning"
    val isDone: Boolean
        get() = status == "done" || status == "existed"
    val isFailed: Boolean
        get() = status == "failed"
}

internal fun acquireStatusLabel(status: String): String = when (status) {
    "queued" -> "排队中"
    "downloading" -> "转存中"
    "tagging" -> "写标签"
    "scanning" -> "同步曲库"
    "done" -> "已入库"
    "existed" -> "曲库已有"
    "failed" -> "没下成"
    else -> status
}

internal fun sortAcquireTasks(tasks: List<AcquireTaskItem>): List<AcquireTaskItem> =
    tasks.sortedWith(compareByDescending<AcquireTaskItem> { it.isActive }.thenByDescending { it.updatedMs })

internal fun parseAcquireTasksJson(obj: JSONObject): List<AcquireTaskItem>? {
    val tArr = obj.optJSONArray("tasks") ?: return null
    val parsed = buildList {
        for (i in 0 until tArr.length()) {
            val t = tArr.optJSONObject(i) ?: continue
            val id = t.optString("id").ifBlank { "$i" }
            val title = t.optString("title").ifBlank { "未知曲目" }
            add(
                AcquireTaskItem(
                    id = id,
                    key = t.optString("key"),
                    source = t.optString("source"),
                    origin = t.optString("origin"),
                    title = title,
                    artist = t.optString("artist"),
                    album = t.optString("album"),
                    status = t.optString("status", "queued"),
                    message = t.optString("message").ifBlank { t.optString("error") },
                    savedPath = t.optString("saved_path"),
                    format = t.optString("format"),
                    bytes = t.optLong("bytes", 0L),
                    trackId = t.optLong("track_id", 0L),
                    wantFavorites = t.optJSONArray("want_favorites")?.length() ?: 0,
                    wantPlaylists = t.optJSONArray("want_playlists")?.length() ?: 0,
                    createdMs = t.optLong("created_ms", 0L),
                    updatedMs = t.optLong("updated_ms", 0L),
                ),
            )
        }
    }
    return sortAcquireTasks(parsed)
}

internal fun acquireSourceDisplay(task: AcquireTaskItem): String =
    task.origin.ifBlank {
        if (task.source.isNotBlank()) SourceCatalog.stopLabel(task.source) else ""
    }

internal fun formatAcquireTime(ms: Long): String {
    if (ms <= 0L) return ""
    return runCatching {
        val zdt = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())
        "%d/%d %02d:%02d".format(zdt.monthValue, zdt.dayOfMonth, zdt.hour, zdt.minute)
    }.getOrDefault("")
}

internal fun formatAcquireBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val gb = 1024.0 * 1024.0 * 1024.0
    val mb = 1024.0 * 1024.0
    val kb = 1024.0
    return when {
        bytes >= gb -> String.format(java.util.Locale.US, "%.1f GB", bytes / gb)
        bytes >= mb -> String.format(java.util.Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(java.util.Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

@Composable
internal fun AcquireStatusPill(status: String) {
    val palette = LocalPalette.current
    val (bg, fg) = when (status) {
        "downloading", "tagging", "scanning" -> palette.stone.copy(alpha = 0.18f) to palette.stone
        "done", "existed" -> palette.ok.copy(alpha = 0.16f) to palette.ok
        "failed" -> palette.bad.copy(alpha = 0.16f) to palette.bad
        else -> palette.elevated2 to palette.ink2
    }
    Text(
        text = acquireStatusLabel(status),
        color = fg,
        fontSize = DesignTokens.TypeSize.micro,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(DesignTokens.Layout.spaceMdDp))
            .background(bg)
            .padding(horizontal = DesignTokens.Layout.spaceMdDp, vertical = DesignTokens.Layout.spaceXsDp),
    )
}

@Composable
internal fun AcquireTaskRowView(
    task: AcquireTaskItem,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val titleLine = if (task.artist.isNotBlank()) "${task.title} · ${task.artist}" else task.title
    val metaLine = if (task.isFailed && task.message.isNotBlank()) {
        task.message
    } else {
        listOf(
            acquireSourceDisplay(task),
            task.format.uppercase(),
            if (task.bytes > 0L) formatAcquireBytes(task.bytes) else "",
        ).filter { it.isNotBlank() }.joinToString(" · ")
            .ifBlank { formatAcquireTime(task.updatedMs) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
            .background(palette.elevated.copy(alpha = 0.55f))
            .clickable(onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.spaceXlDp, vertical = DesignTokens.Layout.spaceLgDp),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xsDp),
        ) {
            Text(
                text = titleLine,
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.caption,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (metaLine.isNotBlank()) {
                Text(
                    text = metaLine,
                    color = if (task.isFailed) palette.bad else palette.ink3,
                    fontSize = DesignTokens.TypeSize.micro,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        AcquireStatusPill(status = task.status)
        TfVectorIcon(
            icon = TfIcon.ChevronRight,
            tint = palette.ink3,
            size = DesignTokens.Layout.spaceXlDp,
        )
    }
}

/** 转存队列卡片摘要（设置页与缺歌清单页共用，对齐 Acquire.tsx AcquireQueue）。 */
@Composable
internal fun AcquireQueueSummarySection(
    tasks: List<AcquireTaskItem>,
    busy: Boolean,
    showFailedBanner: Boolean = true,
    onRetryAllFailed: () -> Unit,
    onOpenAll: () -> Unit,
    onOpenTask: (String) -> Unit,
) {
    if (tasks.isEmpty()) return
    val palette = LocalPalette.current
    val activeCount = tasks.count { it.isActive }
    val failedCount = tasks.count { it.isFailed }
    val doneCount = tasks.count { it.isDone }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
    ) {
        if (showFailedBanner && failedCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                    .background(palette.bad.copy(alpha = 0.12f))
                    .padding(horizontal = DesignTokens.Layout.spaceXlDp, vertical = DesignTokens.Layout.spaceMdDp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$failedCount 首没下成", color = palette.bad, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                SubActionPill(if (busy) "重试中…" else "全部重试", enabled = !busy, onClick = onRetryAllFailed)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("转存队列", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp)) {
                if (activeCount > 0) Text("$activeCount 处理中", color = palette.stone, fontSize = DesignTokens.TypeSize.micro)
                if (failedCount > 0) Text("$failedCount 没下成", color = palette.bad, fontSize = DesignTokens.TypeSize.micro)
                if (doneCount > 0) Text("$doneCount 已入库", color = palette.ok, fontSize = DesignTokens.TypeSize.micro)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp)) {
            tasks.take(3).forEach { task ->
                AcquireTaskRowView(task = task, onClick = { onOpenTask(task.id) })
            }
        }
        SubActionPill(
            label = "查看全部 ${tasks.size} 首",
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenAll,
        )
    }
}

/** 顶层 Dialog 封装的转存队列与单首详情抽屉（盖过底部播放悬浮条和 Dock，对齐 Acquire.tsx QueueSheet + TaskSheet）。 */
@Composable
internal fun AcquireQueueDialog(
    tasks: List<AcquireTaskItem>,
    selectedTaskId: String?,
    busy: Boolean,
    message: String?,
    onSelectTask: (String?) -> Unit,
    onRetry: (taskId: String, closeDetailOnSuccess: Boolean) -> Unit,
    onClearFinished: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalPalette.current
    var filter by remember { mutableStateOf("all") } // all | active | failed | done
    var confirmClearFailed by remember { mutableStateOf(false) }
    val selectedTask = selectedTaskId?.let { id -> tasks.firstOrNull { it.id == id } }
    val activeCount = tasks.count { it.isActive }
    val failedCount = tasks.count { it.isFailed }
    val doneCount = tasks.count { it.isDone }
    val finishedCount = tasks.count { !it.isActive }
    val filteredTasks = when (filter) {
        "active" -> tasks.filter { it.isActive }
        "failed" -> tasks.filter { it.isFailed }
        "done" -> tasks.filter { it.isDone }
        else -> tasks
    }

    Dialog(
        onDismissRequest = {
            if (selectedTask != null) onSelectTask(null) else onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        GlassBottomSheet(
            visible = true,
            title = if (selectedTask != null) "转存详情" else "转存队列 · ${tasks.size} 首",
            subtitle = if (selectedTask == null && activeCount > 0) "$activeCount 首处理中，自动刷新进度" else null,
            showBack = selectedTask != null,
            onBack = { onSelectTask(null) },
            onDismiss = onDismiss,
        ) {
            if (selectedTask != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceXlDp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceXsDp)) {
                        Text(
                            text = selectedTask.title,
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val sub = listOf(selectedTask.artist, selectedTask.album).filter { it.isNotBlank() }.joinToString(" · ")
                        if (sub.isNotBlank()) {
                            Text(text = sub, color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                        }
                        Spacer(Modifier.height(DesignTokens.Layout.space2xsDp))
                        AcquireStatusPill(status = selectedTask.status)
                    }

                    if (!selectedTask.isFailed && selectedTask.status != "existed") {
                        val steps = listOf("queued", "downloading", "tagging", "scanning", "done")
                        val nowIdx = steps.indexOf(selectedTask.status)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            steps.forEachIndexed { idx, step ->
                                val reached = idx < nowIdx || selectedTask.status == "done"
                                val current = idx == nowIdx && selectedTask.status != "done"
                                val bg = when {
                                    reached -> palette.ok.copy(alpha = 0.16f)
                                    current -> palette.stone.copy(alpha = 0.20f)
                                    else -> palette.elevated.copy(alpha = 0.45f)
                                }
                                val fg = when {
                                    reached -> palette.ok
                                    current -> palette.stone
                                    else -> palette.ink3
                                }
                                Text(
                                    text = acquireStatusLabel(step),
                                    color = fg,
                                    fontSize = DesignTokens.TypeSize.micro,
                                    fontWeight = if (current || reached) FontWeight.Medium else FontWeight.Normal,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(DesignTokens.Layout.spaceMdDp))
                                        .background(bg)
                                        .padding(horizontal = DesignTokens.Layout.spaceMdDp, vertical = DesignTokens.Layout.spaceXsDp),
                                )
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp)) {
                        val sourceName = acquireSourceDisplay(selectedTask)
                        if (sourceName.isNotBlank()) AcquireFactRow("来源", sourceName)
                        val fileMeta = listOf(
                            selectedTask.format.uppercase(),
                            if (selectedTask.bytes > 0L) formatAcquireBytes(selectedTask.bytes) else "",
                        ).filter { it.isNotBlank() }.joinToString(" · ")
                        if (fileMeta.isNotBlank()) AcquireFactRow("文件", fileMeta)
                        if (selectedTask.savedPath.isNotBlank()) AcquireFactRow("存在", selectedTask.savedPath)
                        if (selectedTask.message.isNotBlank()) {
                            AcquireFactRow(if (selectedTask.isFailed) "原因" else "说明", selectedTask.message)
                        }
                        if (selectedTask.trackId > 0L) AcquireFactRow("曲库", "已经是曲库里的歌")
                        val afterNotes = listOfNotNull(
                            if (selectedTask.wantFavorites > 0) "点亮 ${selectedTask.wantFavorites} 处收藏" else null,
                            if (selectedTask.wantPlaylists > 0) "写进 ${selectedTask.wantPlaylists} 个歌单" else null,
                        ).joinToString("，")
                        if (afterNotes.isNotBlank()) AcquireFactRow("入库后", afterNotes)
                        if (selectedTask.createdMs > 0L) AcquireFactRow("加入", formatAcquireTime(selectedTask.createdMs))
                        if (selectedTask.updatedMs > 0L && selectedTask.updatedMs != selectedTask.createdMs) {
                            AcquireFactRow("最近变动", formatAcquireTime(selectedTask.updatedMs))
                        }
                    }
                }

                if (!message.isNullOrBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.spaceMdDp))
                    Text(message, color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                }
                if (selectedTask.isFailed) {
                    AcquireThinDivider()
                    SubActionPill(
                        label = if (busy) "重试中…" else "重试这首",
                        accent = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        onRetry(selectedTask.id, true)
                    }
                }
            } else {
                val filterSpecs = listOf(
                    Triple("all", "全部", tasks.size),
                    Triple("active", "处理中", activeCount),
                    Triple("failed", "没下成", failedCount),
                    Triple("done", "已入库", doneCount),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp),
                ) {
                    filterSpecs.forEach { (id, label, count) ->
                        val selected = filter == id
                        val enabled = id == "all" || count > 0
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(DesignTokens.Layout.chipRadiusDp))
                                .background(if (selected) palette.stone.copy(alpha = 0.22f) else palette.elevated.copy(alpha = 0.55f))
                                .border(
                                    DesignTokens.Glass.borderWidth,
                                    if (selected) palette.stone else palette.lineSoft,
                                    RoundedCornerShape(DesignTokens.Layout.chipRadiusDp),
                                )
                                .alpha(if (enabled || selected) 1f else 0.45f)
                                .clickable(enabled = enabled || selected) { filter = id }
                                .padding(horizontal = DesignTokens.Layout.spaceXlDp, vertical = DesignTokens.Layout.spaceMdDp),
                        ) {
                            Text(
                                text = "$label $count",
                                color = if (selected) palette.inkBright else palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(DesignTokens.Layout.spaceXlDp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
                ) {
                    if (filteredTasks.isEmpty()) {
                        Text(
                            text = if (tasks.isEmpty()) "当前没有转存任务。" else "这里没有歌",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.body,
                            modifier = Modifier.padding(vertical = DesignTokens.Layout.spaceXlDp),
                        )
                    } else {
                        filteredTasks.forEach { task ->
                            AcquireTaskRowView(
                                task = task,
                                onClick = { onSelectTask(task.id) },
                            )
                        }
                    }
                }

                if (!message.isNullOrBlank()) {
                    Spacer(Modifier.height(DesignTokens.Layout.spaceMdDp))
                    Text(message, color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                }

                AcquireThinDivider()
                if (confirmClearFailed && failedCount > 0) {
                    val warnShape = RoundedCornerShape(DesignTokens.Layout.spaceLgDp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(warnShape)
                            .background(palette.stone.copy(alpha = 0.12f))
                            .border(DesignTokens.Layout.hairlineDp, palette.stone.copy(alpha = 0.34f), warnShape)
                            .padding(DesignTokens.Layout.spaceLgDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
                    ) {
                        Text(
                            text = if (doneCount > 0) {
                                "将同时清理 $doneCount 条已完成和 $failedCount 条失败记录（不会删除已转存的曲库文件），确认清理？"
                            } else {
                                "将清理 $failedCount 条失败记录，清理后需重新点转存（不会删除曲库文件），确认清理？"
                            },
                            color = palette.stone,
                            fontSize = DesignTokens.TypeSize.micro,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
                        ) {
                            SubActionPill(
                                label = "确认清理",
                                accent = true,
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                confirmClearFailed = false
                                onClearFinished()
                            }
                            SubActionPill(
                                label = "取消",
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                confirmClearFailed = false
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
                ) {
                    if (failedCount > 0) {
                        SubActionPill(
                            label = if (busy) "重试中…" else "重试 $failedCount 首没下成的",
                            accent = true,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            confirmClearFailed = false
                            onRetry("", false)
                        }
                    }
                    if (finishedCount > 0) {
                        val clearLabel = when {
                            doneCount > 0 && failedCount > 0 -> "清理 $finishedCount 条（含失败）"
                            failedCount > 0 -> "清理 $failedCount 首失败"
                            else -> "清理已完成"
                        }
                        SubActionPill(
                            label = clearLabel,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            if (failedCount > 0) confirmClearFailed = true else onClearFinished()
                        }
                    }
                    SubActionPill(
                        label = "刷新",
                        enabled = !busy,
                        onClick = onRefresh,
                    )
                }
            }
        }
    }
}

@Composable
private fun AcquireThinDivider() {
    val palette = LocalPalette.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.Layout.spaceLgDp)
            .height(DesignTokens.Glass.borderWidth)
            .background(palette.lineSoft),
    )
}

@Composable
private fun AcquireFactRow(label: String, value: String) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.Layout.spaceXsDp),
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceXlDp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.caption,
        )
        Text(
            text = value,
            color = palette.ink,
            fontSize = DesignTokens.TypeSize.caption,
            modifier = Modifier.weight(1f),
        )
    }
}
