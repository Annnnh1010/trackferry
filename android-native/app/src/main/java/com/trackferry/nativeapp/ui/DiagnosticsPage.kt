package com.trackferry.nativeapp.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.core.DiagLog
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.rememberIosFlingBehavior
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「更多 → 诊断日志」：闪退、报错、播放失败、网络失败、页面切换都在这里。
 * 导出成文件或直接分享文件（含音频链路快照和本应用系统日志）发给开发者。
 */
@Composable
fun DiagnosticsSubPage(onBack: () -> Unit) {
    val palette = LocalPalette.current
    val ctx = LocalContext.current
    val app = ctx.applicationContext as? TrackFerryApp
    val scope = rememberCoroutineScope()
    val entries by DiagLog.entries.collectAsState()
    val lastCrash by DiagLog.lastCrash.collectAsState()
    var note by remember { mutableStateOf<String?>(null) }
    var crashOpen by remember { mutableStateOf(false) }

    /** 播放器只能在主线程读，先在这里拍好音频快照，再去后台拼文件。 */
    fun extra(): String = buildString {
        app?.let {
            val ps = it.playbackStore.state.value
            append("输出：").append(if (ps.outputTargetId == "local") "本机" else "远端")
            append(" · 播放中 ").append(ps.isPlaying).append('\n')
            append(runCatching { it.playbackController.audioDebugReport() }.getOrElse { e -> "音频快照失败：${e.message}" })
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val snapshot = extra()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = DiagLog.exportText(snapshot)
                    ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("打不开这个位置")
                    text.length
                }
            }
            note = result.fold({ "已导出 ${it / 1024 + 1} KB，发这个文件给开发者就行" }, { "导出失败：${it.message}" })
        }
    }

    fun shareFile() {
        val snapshot = extra()
        scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { DiagLog.exportToCacheFile(snapshot) }.getOrNull() }
            if (file == null) {
                note = "生成文件失败"
                return@launch
            }
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".diagfiles", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "TrackFerry 诊断日志")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(send, "发送诊断日志文件").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            note = "已生成 ${file.name}"
        }
    }

    LazyColumn(
        flingBehavior = rememberIosFlingBehavior(),
        contentPadding = PaddingValues(
            start = DesignTokens.Layout.gutterDp,
            end = DesignTokens.Layout.gutterDp,
            top = DesignTokens.Layout.trackCoverRadiusDp,
            bottom = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.space6xlDp + DesignTokens.Layout.spaceLgDp + navBarBottom(),
        ),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xlDp),
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
    ) {
        item { GlassBackPill(label = "更多", onClick = onBack) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp)) {
                Text("诊断日志", color = palette.inkBright, fontSize = DesignTokens.TypeSize.displayLarge, lineHeight = DesignTokens.TypeSize.displayLargeLineHeight, fontWeight = FontWeight.SemiBold)
                Text(
                    "本机日志包含播放、网络、调音参数、限幅前后峰值和系统报错，不记录音频。听到问题时先点「记录此刻」，再导出。分享前请检查曲名、设备信息和服务器地址。",
                    color = palette.ink2, fontSize = DesignTokens.TypeSize.dockLabelLineHeight, lineHeight = DesignTokens.TypeSize.versionNumber,
                )
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp)) {
                    DiagButton("导出文件", primary = true) { saveLauncher.launch(DiagLog.exportFileName()) }
                    DiagButton("分享文件") { shareFile() }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp)) {
                    DiagButton("记录此刻") {
                        // 听到炸音、失真的当下点一下，把那一刻的音频链路完整记进日志
                        val snap = extra()
                        DiagLog.w("此刻", "用户标记：这时候有问题\n$snap")
                        note = "已记下这一刻的音频状态"
                    }
                    DiagButton("清空") {
                        DiagLog.clear()
                        note = "已清空"
                    }
                }
            }
        }
        note?.let { item { Text(it, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro) } }

        lastCrash?.let { crash ->
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DesignTokens.Layout.space2xlDp))
                        .background(palette.bad.copy(alpha = 0.12f))
                        .clickable { crashOpen = !crashOpen }
                        .padding(DesignTokens.Layout.space2xlDp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp),
                ) {
                    Text("上次闪退", color = palette.bad, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (crashOpen) crash else crash.lines().take(5).joinToString("\n") + "\n…点开看完整",
                        color = palette.ink2, fontSize = DesignTokens.TypeSize.dockLabel, lineHeight = DesignTokens.TypeSize.body, fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        if (entries.isEmpty()) {
            item { Text("还没有记录。", color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabelLineHeight) }
        } else {
            item { Text("最近 ${entries.size} 条（新的在上）", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro) }
            items(entries.asReversed()) { e ->
                val color = when (e.level) {
                    DiagLog.Level.Crash, DiagLog.Level.Error -> palette.bad
                    DiagLog.Level.Warn -> palette.stone
                    DiagLog.Level.Info -> palette.ink3
                }
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xsDp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp), verticalAlignment = Alignment.CenterVertically) {
                        Text(DiagLog.timeOf(e), color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel, fontFamily = FontFamily.Monospace)
                        Text(e.tag, color = color, fontSize = DesignTokens.TypeSize.dockLabel, fontWeight = FontWeight.SemiBold)
                    }
                    Text(e.message, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro, lineHeight = DesignTokens.TypeSize.microLineHeight, maxLines = 14)
                    Box(Modifier.fillMaxWidth().padding(top = DesignTokens.Layout.spaceMdDp).height(DesignTokens.Glass.borderWidth).background(palette.lineSoft))
                }
            }
        }
    }
}

@Composable
private fun DiagButton(label: String, primary: Boolean = false, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(DesignTokens.Layout.spaceXlDp))
            .background(if (primary) palette.stone else palette.inkBright.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.space3xlDp, vertical = DesignTokens.Layout.spaceLgDp),
    ) {
        Text(
            label,
            color = if (primary) palette.inkOnStone else palette.inkBright,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
