package com.trackferry.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.GlassBottomSheet
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.network.AdminApiHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** 立体声组合数据（1:1 对齐后端 /api/stereo 与 Web 端 StereoPair）。 */
internal data class StereoPairRecord(
    val id: String,
    val name: String,
    val leadDeviceId: String,
    val peerDeviceId: String,
    val playApi: String, // "" | "url" | "music_type" | "music"
    val playApiMethod: String = "",
    val verified: Boolean = false,
    val leadName: String = "",
    val peerName: String = "",
    val leadHardware: String = "",
    val peerHardware: String = "",
    val leadMode: String = "",
    val peerMode: String = "",
    val leadOnline: Boolean = false,
    val peerOnline: Boolean = false,
)

internal data class StereoRouteOption(
    val value: String,
    val title: String,
    val method: String,
    val hint: String,
    val badge: String? = null,
)

internal data class StereoTestRunState(
    val id: Long,
    val outcome: String, // "running" | "confirmed" | "fetched" | "dispatched" | "failed" | "cancelled"
    val detail: String = "",
    val steps: List<String> = emptyList(),
)

internal val STEREO_ROUTE_OPTIONS = listOf(
    StereoRouteOption(
        value = "url",
        title = "直推地址",
        method = "player_play_url",
        badge = "推荐先试",
        hint = "小爱 Pro（LX06）、Sound / Sound Pro 等立体声常用",
    ),
    StereoRouteOption(
        value = "music_type",
        title = "音乐模式",
        method = "player_play_music · MUSIC",
        hint = "带正式音乐标识，部分固件可启用灯效与更稳播控",
    ),
    StereoRouteOption(
        value = "music",
        title = "标准模式",
        method = "player_play_music",
        hint = "默认单机接管接口，适合作为对照排查",
    ),
)

internal fun stereoRouteTitle(playApi: String): String =
    STEREO_ROUTE_OPTIONS.firstOrNull { it.value == playApi }?.let { "${it.title}（${it.method}）" } ?: "未实测"

internal fun stereoRoleBadgeOf(deviceId: String, pairs: List<StereoPairRecord>): Pair<String, Boolean>? {
    for (p in pairs) {
        if (p.leadDeviceId == deviceId) {
            return (if (p.verified) "立体声 · 主推（${p.name}）" else "立体声 · 待确认（${p.name}）") to p.verified
        }
        if (p.peerDeviceId == deviceId) {
            return (if (p.verified) "立体声 · 跟随「${p.leadName}」" else "立体声 · 待确认（${p.name}）") to p.verified
        }
    }
    return null
}

internal fun parseStereoPairsJson(root: JSONObject): Pair<List<StereoPairRecord>, Boolean> {
    val arr = root.optJSONArray("pairs") ?: JSONArray()
    val list = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            add(
                StereoPairRecord(
                    id = id,
                    name = o.optString("name").ifBlank { "立体声组合" },
                    leadDeviceId = o.optString("lead_device_id"),
                    peerDeviceId = o.optString("peer_device_id"),
                    playApi = o.optString("play_api"),
                    playApiMethod = o.optString("play_api_method"),
                    verified = o.optBoolean("verified", false),
                    leadName = o.optString("lead_name").ifBlank { o.optString("lead_device_id") },
                    peerName = o.optString("peer_name").ifBlank { o.optString("peer_device_id") },
                    leadHardware = o.optString("lead_hardware"),
                    peerHardware = o.optString("peer_hardware"),
                    leadMode = o.optString("lead_mode"),
                    peerMode = o.optString("peer_mode"),
                    leadOnline = o.optBoolean("lead_online", false),
                    peerOnline = o.optBoolean("peer_online", false),
                )
            )
        }
    }
    val streamReady = root.optBoolean("stream_ready", true)
    return list to streamReady
}

internal fun parseStereoTestRunJson(o: JSONObject): StereoTestRunState {
    val stepsArr = o.optJSONArray("steps") ?: JSONArray()
    val steps = buildList {
        for (i in 0 until stepsArr.length()) {
            val st = stepsArr.optJSONObject(i) ?: continue
            val name = stereoStepLabel(st.optString("step"))
            val detail = st.optString("detail")
            val ok = st.optBoolean("ok", true)
            val prefix = if (ok) "✓" else "✕"
            add(if (detail.isNotBlank()) "$prefix $name：$detail" else "$prefix $name")
        }
    }
    return StereoTestRunState(
        id = o.optLong("id", 0L),
        outcome = o.optString("outcome", "running"),
        detail = o.optString("detail"),
        steps = steps,
    )
}

private fun stereoStepLabel(step: String): String = when (step) {
    "status" -> "读取状态"
    "mute" -> "静音"
    "stop1" -> "停止小爱"
    "stop2" -> "再停一次"
    "wait" -> "等小爱说完"
    "play" -> "推送音频"
    "fetched" -> "音箱取流"
    "foreign" -> "小爱抢回，再停"
    "replay" -> "重新推送"
    "confirmed" -> "确认在播"
    "restore" -> "恢复音量"
    "cancelled" -> "被新口令取代"
    "ended" -> "放完"
    else -> step
}

private fun stereoRunStatusText(outcome: String): String = when (outcome) {
    "running" -> "试听测试中…"
    "confirmed", "fetched" -> "音箱已取流，请听双边是否同时出声"
    "dispatched" -> "已下发，未确认取流"
    "failed" -> "推送失败"
    "cancelled" -> "已被新测试取代"
    else -> outcome
}

/** 设备页内嵌的「立体声组合（实验性）」区块（1:1 对齐 Web 与 Windows 端）。 */
@Composable
internal fun StereoPairsSectionCard(
    speakers: List<SpeakerDeviceState>,
    pairs: List<StereoPairRecord>,
    deletingId: String?,
    onCreate: () -> Unit,
    onEdit: (StereoPairRecord) -> Unit,
    onDelete: (StereoPairRecord) -> Unit,
) {
    val palette = LocalPalette.current
    val present = speakers.filter { it.inAccount }
    val occupied = buildSet {
        pairs.forEach {
            add(it.leadDeviceId)
            add(it.peerDeviceId)
        }
    }
    val freeCount = present.count { it.id !in occupied }
    if (present.size < 2 && pairs.isEmpty()) return

    val cardShape = RoundedCornerShape(DesignTokens.Layout.space3xlDp)
    val pillShape = RoundedCornerShape(DesignTokens.Layout.chipRadiusDp)
    val innerShape = RoundedCornerShape(DesignTokens.Layout.spaceXlDp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(palette.ink.copy(alpha = if (palette.isDark) 0.045f else 0.035f))
            .border(DesignTokens.Layout.hairlineDp, palette.line, cardShape)
            .padding(DesignTokens.Layout.space3xlDp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceXlDp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "立体声组合",
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(palette.stone.copy(alpha = 0.16f))
                        .border(DesignTokens.Layout.hairlineDp, palette.stone.copy(alpha = 0.38f), pillShape)
                        .padding(horizontal = DesignTokens.Layout.spaceMdDp, vertical = DesignTokens.Layout.space2xsDp),
                ) {
                    Text(
                        text = "实验性",
                        color = palette.stone,
                        fontSize = DesignTokens.TypeSize.dockLabel,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (freeCount >= 2) {
                StereoActionPill(
                    text = "新建组合",
                    primary = true,
                    onClick = onCreate,
                )
            }
        }

        Text(
            text = "仅用于已在米家 / 小爱音箱 App 组成原生立体声的两台音箱（不做双推）。组合后逐条试听，只有亲耳确认满意的方案才会启用。",
            color = palette.ink2,
            fontSize = DesignTokens.TypeSize.caption,
            lineHeight = DesignTokens.TypeSize.captionLineHeight,
        )

        if (pairs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(innerShape)
                    .background(palette.ink.copy(alpha = if (palette.isDark) 0.03f else 0.025f))
                    .border(DesignTokens.Layout.hairlineDp, palette.lineSoft, innerShape)
                    .padding(DesignTokens.Layout.spaceXlDp),
            ) {
                Text(
                    text = "还没有立体声组合。若两台音箱已在小米端组成原生立体声，但点歌时只有应答那一只出声，可点右上角「新建组合」逐条实测。",
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.caption,
                    lineHeight = DesignTokens.TypeSize.captionLineHeight,
                )
            }
        } else {
            pairs.forEach { pair ->
                val needTakeover = pair.leadMode != "takeover" || pair.peerMode != "takeover"
                val pairBorder = if (pair.verified) palette.stone.copy(alpha = 0.34f) else palette.line
                val pairBg = if (pair.verified) {
                    palette.stone.copy(alpha = if (palette.isDark) 0.07f else 0.06f)
                } else {
                    palette.ink.copy(alpha = if (palette.isDark) 0.035f else 0.025f)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(innerShape)
                        .background(pairBg)
                        .border(DesignTokens.Layout.hairlineDp, pairBorder, innerShape)
                        .padding(DesignTokens.Layout.space2xlDp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceXsDp),
                        ) {
                            Text(
                                text = pair.name,
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.body,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val badgeColor = if (pair.verified) palette.ok else palette.stone
                            val routeShort = STEREO_ROUTE_OPTIONS.firstOrNull { it.value == pair.playApi }?.title ?: pair.playApi
                            Text(
                                text = if (pair.verified) "已启用 · $routeShort" else "待实测确认",
                                color = badgeColor,
                                fontSize = DesignTokens.TypeSize.micro,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp)) {
                            StereoActionPill(
                                text = "测试",
                                primary = false,
                                onClick = { onEdit(pair) },
                            )
                            StereoActionPill(
                                text = if (deletingId == pair.id) "解散中" else "解散",
                                primary = false,
                                quiet = true,
                                enabled = deletingId != pair.id,
                                onClick = { onDelete(pair) },
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
                    ) {
                        StereoNodeBox(
                            role = "主推音箱",
                            name = pair.leadName,
                            meta = "${pair.leadHardware.ifBlank { "未知型号" }} · ${if (pair.leadOnline) "在线" else "离线"}",
                            highlight = true,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "⇄",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.body,
                        )
                        StereoNodeBox(
                            role = "配对音箱",
                            name = pair.peerName,
                            meta = "${pair.peerHardware.ifBlank { "未知型号" }} · ${if (pair.peerOnline) "在线" else "离线"}",
                            highlight = false,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Text(
                        text = if (pair.verified) {
                            "推流已锁定为 ${stereoRouteTitle(pair.playApi)}；对「${pair.peerName}」说话点歌也会自动归并到「${pair.leadName}」出声。"
                        } else {
                            "尚未实测确认，当前仍按普通单机运行；点击「测试」逐条试听并确认满意方案。"
                        },
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.micro,
                        lineHeight = DesignTokens.TypeSize.microLineHeight,
                    )

                    if (needTakeover) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(DesignTokens.Layout.spaceLgDp))
                                .background(palette.stone.copy(alpha = 0.11f))
                                .border(DesignTokens.Layout.hairlineDp, palette.stone.copy(alpha = 0.28f), RoundedCornerShape(DesignTokens.Layout.spaceLgDp))
                                .padding(horizontal = DesignTokens.Layout.spaceLgDp, vertical = DesignTokens.Layout.spaceMdDp),
                        ) {
                            Text(
                                text = "提示：请将两台音箱都设为「接管」，保证喊任一只音箱都能接管并归并到主推音箱。",
                                color = palette.stone,
                                fontSize = DesignTokens.TypeSize.micro,
                                lineHeight = DesignTokens.TypeSize.microLineHeight,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StereoNodeBox(
    role: String,
    name: String,
    meta: String,
    highlight: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.spaceLgDp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (highlight) palette.stone.copy(alpha = 0.09f) else palette.ink.copy(alpha = 0.04f))
            .border(
                DesignTokens.Layout.hairlineDp,
                if (highlight) palette.stone.copy(alpha = 0.28f) else palette.lineSoft,
                shape,
            )
            .padding(horizontal = DesignTokens.Layout.spaceLgDp, vertical = DesignTokens.Layout.spaceMdDp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xsDp),
    ) {
        Text(
            text = role,
            color = if (highlight) palette.stone else palette.ink3,
            fontSize = DesignTokens.TypeSize.dockLabel,
        )
        Text(
            text = name,
            color = palette.inkBright,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = meta,
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.dockLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StereoActionPill(
    text: String,
    primary: Boolean,
    quiet: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.spaceLgDp)
    val bg = when {
        primary -> palette.stone
        quiet -> palette.ink.copy(alpha = 0.0f)
        else -> palette.ink.copy(alpha = if (palette.isDark) 0.12f else 0.08f)
    }
    val fg = when {
        primary -> palette.inkOnStone
        quiet -> palette.ink2
        else -> palette.inkBright
    }
    Box(
        modifier = Modifier
            .heightIn(min = DesignTokens.Layout.sheetHandleWidthDp)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(shape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.spaceXlDp, vertical = DesignTokens.Layout.spaceSmDp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/** 顶层立体声组合与专项测试抽屉（1:1 对齐 Web 与 Windows：双槽主副控制台 + 自研选择清单，零首帧抢焦点裁切）。 */
@Composable
internal fun StereoLabDialog(
    app: TrackFerryApp?,
    speakers: List<SpeakerDeviceState>,
    pairs: List<StereoPairRecord>,
    initial: StereoPairRecord?,
    streamReady: Boolean,
    onDismiss: () -> Unit,
    onSaved: (StereoPairRecord?, String) -> Unit,
    onDeleted: (String, String) -> Unit,
) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    val occupiedByOthers = buildSet {
        pairs.forEach { p ->
            if (initial == null || p.id != initial.id) {
                add(p.leadDeviceId)
                add(p.peerDeviceId)
            }
        }
    }
    val available = speakers.filter { it.inAccount && it.id !in occupiedByOthers }

    var name by remember(initial?.id) { mutableStateOf(initial?.name ?: "") }
    var editingName by remember(initial?.id) { mutableStateOf(false) }
    val nameFocusRequester = remember { FocusRequester() }
    var leadId by remember(initial?.id) { mutableStateOf(initial?.leadDeviceId ?: available.firstOrNull()?.id.orEmpty()) }
    var peerId by remember(initial?.id) {
        val defaultLead = initial?.leadDeviceId ?: available.firstOrNull()?.id.orEmpty()
        mutableStateOf(initial?.peerDeviceId ?: available.firstOrNull { it.id != defaultLead }?.id.orEmpty())
    }
    var pickingSlot by remember { mutableStateOf<String?>(null) } // "lead" | "peer" | null
    var source by remember { mutableStateOf("stereo_tone") } // "stereo_tone" | "library"
    var runsByApi by remember { mutableStateOf<Map<String, StereoTestRunState>>(emptyMap()) }
    var testingApi by remember { mutableStateOf<String?>(null) }
    var savingApi by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var ready by remember(streamReady) { mutableStateOf(streamReady) }
    var pairGen by remember { mutableStateOf(0) }

    LaunchedEffect(editingName) {
        if (editingName) {
            nameFocusRequester.requestFocus()
        }
    }

    val runningIds = remember(runsByApi) {
        runsByApi.values.filter { it.outcome == "running" && it.id > 0L }.map { it.id }
    }

    // #22：轮询限时 35 秒且连续 3 次查不到/失败后自动解除卡死，提供重试入口
    LaunchedEffect(runningIds, app) {
        if (runningIds.isEmpty() || !AdminApiHelper.isLive(app)) return@LaunchedEffect
        val startedAt = System.currentTimeMillis()
        var missStreak = 0
        while (true) {
            delay(700L)
            if (System.currentTimeMillis() - startedAt > 35_000L) {
                runsByApi = runsByApi.mapValues { (_, cur) ->
                    if (cur.outcome == "running") cur.copy(outcome = "dispatched", detail = "等待测试结果超时，请点击「再试」重新测试。") else cur
                }
                break
            }
            var foundAny = false
            val res = AdminApiHelper.requestJson(app, "GET", "/api/takeover/runs?limit=30")
            res.onSuccess { root ->
                ready = root.optBoolean("stream_ready", ready)
                val arr = root.optJSONArray("runs") ?: JSONArray()
                val byId = HashMap<Long, StereoTestRunState>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val parsed = parseStereoTestRunJson(o)
                    if (parsed.id > 0L) byId[parsed.id] = parsed
                }
                val updated = runsByApi.mapValues { (_, cur) ->
                    val fresh = byId[cur.id]
                    if (cur.outcome == "running" && fresh != null) foundAny = true
                    fresh ?: cur
                }
                if (updated != runsByApi) runsByApi = updated
            }
            missStreak = if (res.isSuccess && foundAny) 0 else missStreak + 1
            if (runsByApi.values.none { it.outcome == "running" }) break
            if (missStreak >= 3) {
                runsByApi = runsByApi.mapValues { (_, cur) ->
                    if (cur.outcome == "running") cur.copy(outcome = "dispatched", detail = "暂时读不到测试结果，请点击「再试」。") else cur
                }
                break
            }
        }
    }

    val leadSpeaker = available.firstOrNull { it.id == leadId } ?: speakers.firstOrNull { it.id == leadId }
    val peerSpeaker = available.firstOrNull { it.id == peerId } ?: speakers.firstOrNull { it.id == peerId }
    val anyRunning = runningIds.isNotEmpty() || testingApi != null
    val samePairAsInitial = initial != null && initial.leadDeviceId == leadId && initial.peerDeviceId == peerId

    fun selectForSlot(slot: String, id: String) {
        pairGen++
        if (slot == "lead") {
            if (id == peerId) peerId = leadId
            leadId = id
        } else {
            if (id == leadId) leadId = peerId
            peerId = id
        }
        pickingSlot = null
        runsByApi = emptyMap()
        testingApi = null
        errorMsg = null
    }

    fun triggerTest(playApi: String) {
        if (leadId.isBlank() || peerId.isBlank() || leadId == peerId) {
            errorMsg = "请先选择两台不同的音箱"
            return
        }
        val gen = pairGen
        pickingSlot = null
        errorMsg = null
        if (!AdminApiHelper.isLive(app)) {
            runsByApi = runsByApi + (
                playApi to StereoTestRunState(
                    id = 0L,
                    outcome = "confirmed",
                    detail = "演示模式：已按 ${stereoRouteTitle(playApi)} 推送测试音",
                    steps = listOf("✓ 推送音频：${stereoRouteTitle(playApi)}", "✓ 音箱取流：已拉取测试流"),
                )
            )
            return
        }
        testingApi = playApi
        scope.launch {
            val body = JSONObject()
                .put("device_id", leadId)
                .put("peer_device_id", peerId)
                .put("play_api", playApi)
                .put("source", source)
            AdminApiHelper.requestJson(app, "POST", "/api/stereo/test", body)
                .onSuccess { obj ->
                    if (pairGen == gen) {
                        runsByApi = runsByApi + (playApi to parseStereoTestRunJson(obj))
                    }
                }
                .onFailure { err ->
                    if (pairGen == gen) {
                        errorMsg = err.message ?: "启动立体声测试失败"
                    }
                }
            if (pairGen == gen) {
                testingApi = null
            }
        }
    }

    fun confirmAndSave(playApi: String) {
        if (leadId.isBlank() || peerId.isBlank() || leadId == peerId) {
            errorMsg = "请先选择两台不同的音箱"
            return
        }
        val finalName = name.trim().ifBlank { "${leadSpeaker?.name ?: "客厅"} 立体声" }
        errorMsg = null
        if (!AdminApiHelper.isLive(app)) {
            val localPair = StereoPairRecord(
                id = initial?.id ?: "stereo-local-${System.currentTimeMillis()}",
                name = finalName,
                leadDeviceId = leadId,
                peerDeviceId = peerId,
                playApi = playApi,
                verified = true,
                leadName = leadSpeaker?.name ?: leadId,
                peerName = peerSpeaker?.name ?: peerId,
                leadHardware = leadSpeaker?.hardware.orEmpty(),
                peerHardware = peerSpeaker?.hardware.orEmpty(),
                leadMode = leadSpeaker?.mode.orEmpty(),
                peerMode = peerSpeaker?.mode.orEmpty(),
                leadOnline = leadSpeaker?.isOnline ?: true,
                peerOnline = peerSpeaker?.isOnline ?: true,
            )
            onSaved(localPair, "已启用「$finalName」")
            return
        }
        savingApi = playApi
        scope.launch {
            val body = JSONObject()
                .put("name", finalName)
                .put("lead_device_id", leadId)
                .put("peer_device_id", peerId)
                .put("play_api", playApi)
                .put("verified", true)
            if (initial != null) body.put("id", initial.id)
            AdminApiHelper.requestJson(app, "POST", "/api/stereo", body)
                .onSuccess { root ->
                    val savedObj = root.optJSONObject("pair")
                    val saved = savedObj?.let { parseStereoPairsJson(JSONObject().put("pairs", JSONArray().put(it))).first.firstOrNull() }
                    val routeShort = STEREO_ROUTE_OPTIONS.firstOrNull { it.value == playApi }?.title ?: playApi
                    onSaved(saved, "已启用「$finalName」（$routeShort）")
                }
                .onFailure { err ->
                    errorMsg = err.message ?: "保存立体声组合失败"
                }
            savingApi = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        GlassBottomSheet(
            visible = true,
            title = if (initial != null) "立体声测试 · ${initial.name}" else "新建立体声组合",
            onDismiss = onDismiss,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xlDp),
            ) {
                // 顶部实验性前提横幅（不在 subtitle 重复，打开即完整可见）
                val bannerShape = RoundedCornerShape(DesignTokens.Layout.spaceXlDp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(bannerShape)
                        .background(palette.stone.copy(alpha = 0.1f))
                        .border(DesignTokens.Layout.hairlineDp, palette.stone.copy(alpha = 0.28f), bannerShape)
                        .padding(DesignTokens.Layout.spaceXlDp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
                ) {
                    val badgeShape = RoundedCornerShape(DesignTokens.Layout.chipRadiusDp)
                    Box(
                        modifier = Modifier
                            .clip(badgeShape)
                            .background(palette.stone.copy(alpha = 0.16f))
                            .border(DesignTokens.Layout.hairlineDp, palette.stone.copy(alpha = 0.38f), badgeShape)
                            .padding(horizontal = DesignTokens.Layout.spaceMdDp, vertical = DesignTokens.Layout.space2xsDp),
                    ) {
                        Text("实验性", color = palette.stone, fontSize = DesignTokens.TypeSize.dockLabel, fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        text = "仅用于已在米家 / 小爱音箱 App 组成原生立体声的两台音箱（不做双推）。请逐条试听，亲耳听到双边出声后再点「满意，启用这个方案」。",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        lineHeight = DesignTokens.TypeSize.captionLineHeight,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (!ready) {
                    val errShape = RoundedCornerShape(DesignTokens.Layout.spaceXlDp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(errShape)
                            .background(palette.bad.copy(alpha = 0.12f))
                            .border(DesignTokens.Layout.hairlineDp, palette.bad.copy(alpha = 0.35f), errShape)
                            .padding(DesignTokens.Layout.spaceXlDp),
                    ) {
                        Text(
                            text = "尚未配置取歌地址：请先在「设置 → 取歌地址」确认局域网地址后再试听。",
                            color = palette.bad,
                            fontSize = DesignTokens.TypeSize.caption,
                        )
                    }
                }

                if (!errorMsg.isNullOrBlank()) {
                    val errShape = RoundedCornerShape(DesignTokens.Layout.spaceXlDp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(errShape)
                            .background(palette.bad.copy(alpha = 0.12f))
                            .border(DesignTokens.Layout.hairlineDp, palette.bad.copy(alpha = 0.35f), errShape)
                            .padding(DesignTokens.Layout.spaceXlDp),
                    ) {
                        Text(text = errorMsg!!, color = palette.bad, fontSize = DesignTokens.TypeSize.caption)
                    }
                }

                // 步骤 1：双槽主副控制台 + 点槽展开自研音箱清单（与 Web / Windows 1:1 统一）
                StereoStepHeader(
                    number = "1",
                    title = "选择主副音箱",
                    subtitle = "点左侧或右侧卡片切换音箱；若 3 条路线都只响一只，点中间对调主副再试。",
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
                ) {
                    StereoSlotButton(
                        role = "主推 · 接收推流",
                        name = leadSpeaker?.name ?: "请选择音箱",
                        meta = leadSpeaker?.let { "${it.hardware.ifBlank { "未知型号" }} · ${if (it.isOnline) "在线" else "离线"}" } ?: "点击选择",
                        highlight = true,
                        open = pickingSlot == "lead",
                        enabled = !anyRunning,
                        onClick = { pickingSlot = if (pickingSlot == "lead") null else "lead" },
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(DesignTokens.Layout.sheetHandleWidthDp)
                            .alpha(if (!anyRunning && leadId.isNotBlank() && peerId.isNotBlank()) 1f else 0.4f)
                            .clip(CircleShape)
                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.1f else 0.07f))
                            .border(DesignTokens.Layout.hairlineDp, palette.line, CircleShape)
                            .clickable(enabled = !anyRunning && leadId.isNotBlank() && peerId.isNotBlank()) {
                                pairGen++
                                val oldLead = leadId
                                leadId = peerId
                                peerId = oldLead
                                pickingSlot = null
                                runsByApi = emptyMap()
                                testingApi = null
                                errorMsg = null
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("⇄", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body)
                    }
                    StereoSlotButton(
                        role = "配对 · 语音转主推",
                        name = peerSpeaker?.name ?: "请选择音箱",
                        meta = peerSpeaker?.let { "${it.hardware.ifBlank { "未知型号" }} · ${if (it.isOnline) "在线" else "离线"}" } ?: "点击选择",
                        highlight = false,
                        open = pickingSlot == "peer",
                        enabled = !anyRunning,
                        onClick = { pickingSlot = if (pickingSlot == "peer") null else "peer" },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (pickingSlot != null) {
                    val slot = pickingSlot!!
                    val drawerShape = RoundedCornerShape(DesignTokens.Layout.spaceXlDp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(drawerShape)
                            .background(palette.elevated)
                            .border(DesignTokens.Layout.hairlineDp, palette.line, drawerShape),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = DesignTokens.Layout.spaceXlDp, vertical = DesignTokens.Layout.spaceMdDp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (slot == "lead") "选择主推音箱（接收推流）" else "选择配对音箱（语音转主推）",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.micro,
                            )
                            Text(
                                text = "收起",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.micro,
                                modifier = Modifier
                                    .clickable { pickingSlot = null }
                                    .padding(horizontal = DesignTokens.Layout.spaceXsDp, vertical = DesignTokens.Layout.space2xsDp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(DesignTokens.Layout.hairlineDp)
                                .background(palette.lineSoft),
                        )
                        Column(
                            modifier = Modifier.padding(DesignTokens.Layout.spaceXsDp),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xsDp),
                        ) {
                            available.forEach { spk ->
                                val isSelected = if (slot == "lead") spk.id == leadId else spk.id == peerId
                                val isOther = if (slot == "lead") spk.id == peerId else spk.id == leadId
                                val rowShape = RoundedCornerShape(DesignTokens.Layout.spaceMdDp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(rowShape)
                                        .background(if (isSelected) palette.stone.copy(alpha = 0.14f) else palette.ink.copy(alpha = 0f))
                                        .clickable { selectForSlot(slot, spk.id) }
                                        .padding(horizontal = DesignTokens.Layout.spaceLgDp, vertical = DesignTokens.Layout.spaceMdDp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xsDp),
                                    ) {
                                        Text(
                                            text = spk.name,
                                            color = if (isSelected) palette.stone else palette.inkBright,
                                            fontSize = DesignTokens.TypeSize.caption,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${spk.hardware.ifBlank { "未知型号" }} · ${if (spk.isOnline) "在线" else "离线"}",
                                            color = palette.ink3,
                                            fontSize = DesignTokens.TypeSize.dockLabel,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceMdDp),
                                    ) {
                                        if (isOther) {
                                            Text(
                                                text = if (slot == "lead") "当前配对（选此对调）" else "当前主推（选此对调）",
                                                color = palette.ink3,
                                                fontSize = DesignTokens.TypeSize.dockLabel,
                                            )
                                        }
                                        if (isSelected) {
                                            Text("✓", color = palette.stone, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 组合名称（默认渲染非聚焦占位框，点击后再激活真 BasicTextField，彻底避免首帧抢焦点滚屏裁切）
                val inputShape = RoundedCornerShape(DesignTokens.Layout.spaceLgDp)
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp)) {
                    Text("组合名称（可选）", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = DesignTokens.Layout.chipHeightDp)
                            .clip(inputShape)
                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.05f))
                            .border(DesignTokens.Layout.hairlineDp, if (editingName) palette.stone.copy(alpha = 0.6f) else palette.line, inputShape)
                            .clickable(enabled = !editingName) { editingName = true }
                            .padding(horizontal = DesignTokens.Layout.spaceXlDp, vertical = DesignTokens.Layout.spaceLgDp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (!editingName) {
                            Text(
                                text = name.ifBlank { leadSpeaker?.let { "${it.name} 立体声" } ?: "例如：客厅立体声" },
                                color = if (name.isBlank()) palette.ink3 else palette.inkBright,
                                fontSize = DesignTokens.TypeSize.body,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            if (name.isEmpty()) {
                                Text(
                                    text = leadSpeaker?.let { "${it.name} 立体声" } ?: "例如：客厅立体声",
                                    color = palette.ink3,
                                    fontSize = DesignTokens.TypeSize.body,
                                )
                            }
                            BasicTextField(
                                value = name,
                                onValueChange = { if (it.length <= 32) name = it },
                                singleLine = true,
                                textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                                cursorBrush = SolidColor(palette.stone),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(nameFocusRequester),
                            )
                        }
                    }
                }

                // 步骤 2：试听音频分段（单行简短文案，绝不折行）
                StereoStepHeader(
                    number = "2",
                    title = "选择试听音频",
                    subtitle = "推荐测试音：先左 2 秒 → 再右 2 秒 → 双边合奏 2 秒（循环两轮）。",
                )
                val segShape = RoundedCornerShape(DesignTokens.Layout.spaceLgDp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(segShape)
                        .background(palette.ink.copy(alpha = if (palette.isDark) 0.07f else 0.05f))
                        .padding(DesignTokens.Layout.spaceXsDp),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceXsDp),
                ) {
                    StereoSegmentTab(
                        label = "左右声道测试音",
                        selected = source == "stereo_tone",
                        enabled = !anyRunning,
                        onClick = { source = "stereo_tone" },
                        modifier = Modifier.weight(1f),
                    )
                    StereoSegmentTab(
                        label = "曲库随机一首",
                        selected = source == "library",
                        enabled = !anyRunning,
                        onClick = { source = "library" },
                        modifier = Modifier.weight(1f),
                    )
                }

                // 步骤 3：逐条实测并确认
                StereoStepHeader(
                    number = "3",
                    title = "逐条试听并启用",
                    subtitle = "专项测试严格固定接口，不会自动切换，也不会改写单机记录。",
                )

                STEREO_ROUTE_OPTIONS.forEach { route ->
                    val run = runsByApi[route.value]
                    val isTesting = testingApi == route.value || run?.outcome == "running"
                    val isActiveSaved = samePairAsInitial && initial?.verified == true && initial.playApi == route.value
                    val runAudible = run != null && (run.outcome == "confirmed" || run.outcome == "fetched")
                    val canConfirm = leadId.isNotBlank() && peerId.isNotBlank() && leadId != peerId && runAudible && !isTesting

                    val routeShape = RoundedCornerShape(DesignTokens.Layout.space2xlDp)
                    val routeBorder = if (isActiveSaved) palette.ok.copy(alpha = 0.45f) else palette.line
                    val routeBg = if (isActiveSaved) palette.ok.copy(alpha = 0.06f) else palette.ink.copy(alpha = if (palette.isDark) 0.03f else 0.025f)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(routeShape)
                            .background(routeBg)
                            .border(DesignTokens.Layout.hairlineDp, routeBorder, routeShape)
                            .padding(DesignTokens.Layout.space2xlDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceXsDp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp),
                                ) {
                                    Text(
                                        text = route.title,
                                        color = palette.inkBright,
                                        fontSize = DesignTokens.TypeSize.body,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    if (route.badge != null) {
                                        val chipShape = RoundedCornerShape(DesignTokens.Layout.chipRadiusDp)
                                        Box(
                                            modifier = Modifier
                                                .clip(chipShape)
                                                .background(palette.stone.copy(alpha = 0.14f))
                                                .padding(horizontal = DesignTokens.Layout.spaceSmDp, vertical = DesignTokens.Layout.space2xsDp),
                                        ) {
                                            Text(
                                                text = route.badge,
                                                color = palette.stone,
                                                fontSize = DesignTokens.TypeSize.dockLabel,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                    if (isActiveSaved) {
                                        Text(
                                            text = "当前启用",
                                            color = palette.ok,
                                            fontSize = DesignTokens.TypeSize.dockLabel,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(DesignTokens.Layout.spaceSmDp))
                                        .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.06f))
                                        .padding(horizontal = DesignTokens.Layout.spaceSmDp, vertical = DesignTokens.Layout.space2xsDp),
                                ) {
                                    Text(
                                        text = route.method,
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.dockLabel,
                                    )
                                }
                                Text(
                                    text = route.hint,
                                    color = palette.ink2,
                                    fontSize = DesignTokens.TypeSize.micro,
                                    lineHeight = DesignTokens.TypeSize.microLineHeight,
                                )
                            }
                            Spacer(Modifier.size(DesignTokens.Layout.spaceMdDp))
                            StereoActionPill(
                                text = if (isTesting) "试听中…" else if (run != null) "再试" else "试听",
                                primary = false,
                                enabled = ready && !anyRunning && leadId.isNotBlank() && peerId.isNotBlank() && leadId != peerId,
                                onClick = { triggerTest(route.value) },
                            )
                        }

                        if (run != null) {
                            val statusColor = when (run.outcome) {
                                "confirmed", "fetched" -> palette.ok
                                "failed" -> palette.bad
                                "dispatched" -> palette.stone
                                else -> palette.ink2
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(DesignTokens.Layout.spaceLgDp))
                                    .background(palette.ink.copy(alpha = if (palette.isDark) 0.04f else 0.03f))
                                    .padding(DesignTokens.Layout.spaceLgDp),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp),
                            ) {
                                Text(
                                    text = stereoRunStatusText(run.outcome),
                                    color = statusColor,
                                    fontSize = DesignTokens.TypeSize.caption,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (run.detail.isNotBlank()) {
                                    Text(
                                        text = run.detail,
                                        color = palette.ink2,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        lineHeight = DesignTokens.TypeSize.microLineHeight,
                                    )
                                }
                                if (run.steps.isNotEmpty()) {
                                    run.steps.takeLast(5).forEach { st ->
                                        Text(
                                            text = st,
                                            color = palette.ink3,
                                            fontSize = DesignTokens.TypeSize.dockLabel,
                                        )
                                    }
                                }
                                if (canConfirm) {
                                    Spacer(Modifier.height(DesignTokens.Layout.space2xsDp))
                                    StereoActionPill(
                                        text = if (savingApi == route.value) "保存中…" else if (isActiveSaved) "更新名称" else "满意，启用这个方案",
                                        primary = true,
                                        enabled = savingApi == null,
                                        onClick = { confirmAndSave(route.value) },
                                    )
                                }
                            }
                        } else if (isActiveSaved) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("当前组合正在使用这条路线", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                                StereoActionPill(
                                    text = if (savingApi == route.value) "保存中…" else "保存名称",
                                    primary = false,
                                    enabled = savingApi == null,
                                    onClick = { confirmAndSave(route.value) },
                                )
                            }
                        }
                    }
                }

                // 底部操作
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (initial != null) {
                        StereoActionPill(
                            text = if (deleting) "解散中…" else "解散此组合",
                            primary = false,
                            quiet = true,
                            enabled = !deleting && savingApi == null,
                            onClick = {
                                if (!AdminApiHelper.isLive(app)) {
                                    onDeleted(initial.id, "已解散「${initial.name}」")
                                    return@StereoActionPill
                                }
                                deleting = true
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "DELETE", "/api/stereo/${initial.id}")
                                        .onSuccess { onDeleted(initial.id, "已解散「${initial.name}」") }
                                        .onFailure { err -> errorMsg = err.message ?: "解散失败" }
                                    deleting = false
                                }
                            },
                        )
                    } else {
                        Text(
                            text = "只有点击「满意，启用这个方案」才会正式生效",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.dockLabel,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    StereoActionPill(text = "关闭", primary = false, onClick = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun StereoSlotButton(
    role: String,
    name: String,
    meta: String,
    highlight: Boolean,
    open: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.spaceXlDp)
    val bg = when {
        highlight && open -> palette.stone.copy(alpha = 0.14f)
        highlight -> palette.stone.copy(alpha = 0.08f)
        open -> palette.ink.copy(alpha = if (palette.isDark) 0.1f else 0.08f)
        else -> palette.ink.copy(alpha = if (palette.isDark) 0.045f else 0.035f)
    }
    val border = when {
        highlight && open -> palette.stone.copy(alpha = 0.65f)
        highlight -> palette.stone.copy(alpha = 0.34f)
        open -> palette.ink2.copy(alpha = 0.5f)
        else -> palette.line
    }
    Column(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(bg)
            .border(DesignTokens.Layout.hairlineDp, border, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.spaceLgDp, vertical = DesignTokens.Layout.spaceLgDp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xsDp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = role,
                color = if (highlight) palette.stone else palette.ink3,
                fontSize = DesignTokens.TypeSize.dockLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (open) "▴" else "▾",
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.micro,
            )
        }
        Text(
            text = name,
            color = palette.inkBright,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = meta,
            color = palette.ink3,
            fontSize = DesignTokens.TypeSize.dockLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StereoSegmentTab(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.spaceMdDp)
    Box(
        modifier = modifier
            .heightIn(min = DesignTokens.Layout.sheetHandleWidthDp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(if (selected) palette.stone else palette.ink.copy(alpha = 0f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = DesignTokens.Layout.spaceMdDp, vertical = DesignTokens.Layout.spaceSmDp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) palette.inkOnStone else palette.ink2,
            fontSize = DesignTokens.TypeSize.caption,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StereoStepHeader(
    number: String,
    title: String,
    subtitle: String,
) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceLgDp),
    ) {
        Box(
            modifier = Modifier
                .size(DesignTokens.Layout.space4xlDp)
                .clip(CircleShape)
                .background(palette.stone),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number,
                color = palette.inkOnStone,
                fontSize = DesignTokens.TypeSize.micro,
                fontWeight = FontWeight.Bold,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.space2xsDp),
        ) {
            Text(
                text = title,
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.body,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = subtitle,
                color = palette.ink3,
                fontSize = DesignTokens.TypeSize.micro,
                lineHeight = DesignTokens.TypeSize.microLineHeight,
            )
        }
    }
}
