package com.trackferry.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.core.PinyinSearch
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.GlassBottomSheet
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfSwitch
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.rememberIosFlingBehavior
import com.trackferry.nativeapp.network.AdminApiHelper
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

internal data class SpeakerDeviceState(
    val id: String,
    val name: String,
    val hardware: String,
    val modelSubtitle: String,
    val isOnline: Boolean,
    val mode: String, // "off" | "observe" | "takeover"
    val hush: String, // "normal" | "strong" | "wait"
    val mp3: Boolean,
    val usesMusicApi: Boolean,
    val coverAudioId: String,
    val watchState: String, // "listening" | "starting" | "paused"
    val playingSong: String? = null,
    val recordedCount: Int = 0,
    val inAccount: Boolean = true,
    val takeoverAllowed: Boolean = true,
    val canHush: Boolean = true,
    val canWake: Boolean = true,
    val canMp3: Boolean = true,
    val notes: String = "",
)

private data class AlarmActiveState(
    val status: String, // "ringing" | "snoozed"
    val currentLabel: String = "",
    val round: Int = 1,
    val snoozeLabel: String = "",
)

private data class MusicAlarmRecord(
    val id: Long,
    val name: String,
    val enabled: Boolean,
    val deviceId: String,
    val deviceName: String,
    val hour: Int,
    val minute: Int,
    val repeatKind: String, // "cn_workday" | "cn_restday" | "cn_holiday" | "weekdays" | "once"
    val weekdaysMask: Int, // bit 1..6 = Mon..Sat, bit 0 = Sun
    val sourceKind: String, // "favorites" | "list" | "chart" | "track" | "online"
    val sourceRef: String,
    val sourceLabel: String,
    val shuffle: Boolean,
    val endMode: String, // "once" | "repeat_count" | "duration"
    val endValue: Int,
    val volume: Int,
    val restoreVolume: Boolean,
    val conflictMode: String, // "interrupt" | "skip"
    val fallbackTone: Boolean,
    val active: AlarmActiveState? = null,
    val lastStatus: String = "",
    val lastError: String = "",
    val calendarWarning: String = "",
    val nextItems: List<AlarmPreviewEntry> = emptyList(),
    val canEdit: Boolean = true,
    val createdByName: String = "",
)

private data class AlarmPreviewEntry(
    val dateLabel: String,
    val weekday: String,
    val time: String,
    val note: String? = null,
)

private val ALARM_REPEAT_OPTIONS = listOf(
    "cn_workday" to "法定工作日（含调休）",
    "cn_restday" to "法定休息日",
    "cn_holiday" to "仅法定节假日",
    "weekdays" to "自定义星期",
    "once" to "仅响一次",
)

private val ALARM_WEEKDAYS = listOf(
    (1 shl 1) to "一",
    (1 shl 2) to "二",
    (1 shl 3) to "三",
    (1 shl 4) to "四",
    (1 shl 5) to "五",
    (1 shl 6) to "六",
    (1 shl 0) to "日",
)

private val ALARM_SOURCE_TABS = listOf(
    "favorites" to "我的收藏",
    "list" to "歌单",
    "chart" to "平台榜单",
    "single" to "指定单曲",
)

private val ALARM_END_OPTIONS = listOf(
    "once" to "整首播完即停",
    "repeat_count" to "循环指定次数",
    "duration" to "按时长播放",
)

private val ALARM_CHART_CHOICES = listOf(
    "netease:hot" to "网易云 · 热歌榜",
    "netease:soar" to "网易云 · 飙升榜",
    "netease:new" to "网易云 · 新歌榜",
    "qq:hot" to "QQ 音乐 · 热歌榜",
    "kuwo:hot" to "酷我 · 热歌榜",
    "kugou:top500" to "酷狗 · TOP500",
)

private val ALARM_SAMPLE_TRACKS = listOf(
    Triple("tf-01", "树洞", "林间信号 · 夜渡来信"),
    Triple("tf-02", "雨后蘑菇", "林间信号 · 夜渡来信"),
    Triple("tf-04", "青灯港", "白露舟 · 潮汐回声"),
    Triple("tf-09", "潮汐时钟", "海岸线旅人 · 海屿来客"),
    Triple("tf-11", "青石渡口", "南岸留声机 · 微蓝夏至"),
)

private val ALARM_SAMPLE_PLAYLISTS = listOf(
    "pl-1" to "夜渡听海 · 深夜常驻（6 首）",
    "pl-2" to "晨雾清茶 · 无损精选（5 首）",
    "pl-3" to "代码与雨声（4 首）",
    "pl-4" to "海滨公路 · 车载巡航（4 首）",
)

private fun pad2(v: Int): String = v.toString().padStart(2, '0')

private fun alarmRepeatSummary(a: MusicAlarmRecord): String = when (a.repeatKind) {
    "cn_workday" -> "法定工作日 · 含调休"
    "cn_restday" -> "法定休息日"
    "cn_holiday" -> "法定节假日"
    "once" -> "仅响一次"
    else -> {
        val names = ALARM_WEEKDAYS.filter { (a.weekdaysMask and it.first) != 0 }.map { it.second }
        when {
            names.size == 7 -> "每天"
            names.isEmpty() -> "未选日期"
            else -> "周${names.joinToString("、")}"
        }
    }
}

private fun alarmEndSummary(a: MusicAlarmRecord): String = when (a.endMode) {
    "repeat_count" -> "循环 ${a.endValue} 次"
    "duration" -> "最多 ${a.endValue} 分钟"
    else -> "播完即停"
}

private fun computeAlarmPreviews(
    hour: Int,
    minute: Int,
    repeatKind: String,
    weekdaysMask: Int,
    limit: Int = 3,
): List<AlarmPreviewEntry> {
    val result = mutableListOf<AlarmPreviewEntry>()
    val now = Calendar.getInstance()
    val probe = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
    }
    val wdNames = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")
    var guard = 0
    while (result.size < limit && guard < 45) {
        guard++
        val dow = probe.get(Calendar.DAY_OF_WEEK) - 1 // 0=Sun..6=Sat
        val isWeekend = dow == 0 || dow == 6
        val match = when (repeatKind) {
            "once" -> true
            "cn_workday" -> !isWeekend
            "cn_restday" -> isWeekend
            "cn_holiday" -> probe.get(Calendar.MONTH) == Calendar.JANUARY && probe.get(Calendar.DAY_OF_MONTH) <= 3
            "weekdays" -> (weekdaysMask and (1 shl dow)) != 0
            else -> true
        }
        if (match) {
            val month = pad2(probe.get(Calendar.MONTH) + 1)
            val day = pad2(probe.get(Calendar.DAY_OF_MONTH))
            result.add(
                AlarmPreviewEntry(
                    dateLabel = "$month-$day",
                    weekday = wdNames[dow],
                    time = "${pad2(hour)}:${pad2(minute)}",
                    note = if (repeatKind == "cn_holiday") "节假日" else null,
                )
            )
            if (repeatKind == "once") break
        }
        probe.add(Calendar.DAY_OF_YEAR, 1)
    }
    return result
}

/**
 * 1:1 移植 PWA `web/src/pages/Speakers.tsx` + `web/src/components/Speaker.tsx` + `web/src/components/Alarms.tsx`：
 * - 顶栏：纯文字 `< 更多` + `音箱` + 右侧操作按钮（设备 Tab：`刚刚同步` + `从小米同步`；音乐闹钟 Tab：`新建闹钟`）；
 * - `.spk-tabs` 二段浮雕切换：`设备 N` / `音乐闹钟 N`；
 * - 设备列表 + 完整音箱设置抽屉（模式切换、压住小爱、无损转 MP3、带屏默认封面、AI 问答配置、测试接管）；
 * - 音乐闹钟完整卡片（响铃/延后状态条、大号时间、重复规则、音源/结束/音量元信息、下次响铃日期预览、试听/编辑/开关）+ 法定调休日历状态栏；
 * - 完整新建/编辑闹钟抽屉（名称、小时/分钟下拉、目标音箱、5 种重复规则 + 7 天圆形星期选择 + 实时预览、4 种响铃音源 + 单曲搜索、结束方式/次数/时长、音量、4 个高级开关、删除/取消/保存）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeakersAlarmsPage(onBack: () -> Unit) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    val scope = rememberCoroutineScope()
    val currentMe by (app?.currentMe?.collectAsState() ?: remember { mutableStateOf(com.trackferry.nativeapp.model.ClientMeInfo()) })
    var activeTab by remember(currentMe.canSettings) { mutableStateOf(if (currentMe.canSettings) "speakers" else "alarms") } // "speakers" | "alarms"
    var syncNotice by remember { mutableStateOf<String?>(null) }
    var lastSyncLabel by remember { mutableStateOf("刚刚同步") }
    var calYearsLabel by remember { mutableStateOf("2025 / 2026") }
    var calCheckedLabel by remember { mutableStateOf("尚未检查") }
    var calToast by remember { mutableStateOf<String?>(null) }
    var aiSheetOpen by remember { mutableStateOf(false) }
    var aiEnabled by remember { mutableStateOf(false) }
    var aiEnabledCount by remember { mutableStateOf(0) }
    var aiPhrase by remember { mutableStateOf("超级变化形态") }
    var speakerPatchBusy by remember { mutableStateOf(false) }
    var speakerDialogError by remember { mutableStateOf<String?>(null) }
    val stereoPairs = remember { mutableStateListOf<StereoPairRecord>() }
    var stereoStreamReady by remember { mutableStateOf(true) }
    var stereoLabOpen by remember { mutableStateOf(false) }
    var stereoEditingPair by remember { mutableStateOf<StereoPairRecord?>(null) }
    var stereoDeletingId by remember { mutableStateOf<String?>(null) }

    val speakers = remember {
        demoSeed(app) { listOf(
            SpeakerDeviceState(
                id = "spk-living",
                name = "客厅小爱",
                hardware = "LX06",
                modelSubtitle = "小爱音箱 Pro · LX06",
                isOnline = true,
                mode = "takeover",
                hush = "normal",
                mp3 = false,
                usesMusicApi = false,
                coverAudioId = "",
                watchState = "listening",
                playingSong = "树洞",
                recordedCount = 18,
            ),
            SpeakerDeviceState(
                id = "spk-bedroom",
                name = "卧室小爱",
                hardware = "L09A",
                modelSubtitle = "小爱触屏音箱 Pro 8 · L09A",
                isOnline = true,
                mode = "takeover",
                hush = "strong",
                mp3 = true,
                usesMusicApi = true,
                coverAudioId = "",
                watchState = "listening",
                recordedCount = 9,
            ),
            SpeakerDeviceState(
                id = "spk-study",
                name = "书房音箱",
                hardware = "L06A",
                modelSubtitle = "小爱音箱 Play · L06A",
                isOnline = true,
                mode = "observe",
                hush = "normal",
                mp3 = false,
                usesMusicApi = false,
                coverAudioId = "",
                watchState = "listening",
                recordedCount = 4,
            ),
        ) }
    }

    val alarms = remember {
        demoSeed(app) { listOf(
            MusicAlarmRecord(
                id = 1L,
                name = "早安音乐",
                enabled = true,
                deviceId = "spk-bedroom",
                deviceName = "卧室小爱",
                hour = 7,
                minute = 30,
                repeatKind = "cn_workday",
                weekdaysMask = 0b0111110,
                sourceKind = "favorites",
                sourceRef = "{}",
                sourceLabel = "我的收藏",
                shuffle = true,
                endMode = "once",
                endValue = 1,
                volume = 35,
                restoreVolume = true,
                conflictMode = "interrupt",
                fallbackTone = true,
            ),
            MusicAlarmRecord(
                id = 2L,
                name = "周末咖啡时光",
                enabled = false,
                deviceId = "spk-living",
                deviceName = "客厅小爱",
                hour = 9,
                minute = 15,
                repeatKind = "cn_restday",
                weekdaysMask = 0b1000001,
                sourceKind = "list",
                sourceRef = """{"list_id":"pl-2"}""",
                sourceLabel = "歌单：晨雾清茶 · 无损精选",
                shuffle = true,
                endMode = "duration",
                endValue = 15,
                volume = 40,
                restoreVolume = true,
                conflictMode = "skip",
                fallbackTone = true,
            ),
        ) }
    }

    var editingSpeakerId by remember { mutableStateOf<String?>(null) }
    var editingAlarm by remember { mutableStateOf<MusicAlarmRecord?>(null) }
    var creatingAlarm by remember { mutableStateOf(false) }
    var aiSpeakerId by remember { mutableStateOf<String?>(null) }

    fun formatSnoozeUntil(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching {
            val instant = java.time.Instant.parse(raw)
            val diffMin = ((instant.toEpochMilli() - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0L)
            val localTime = instant.atZone(java.time.ZoneId.systemDefault()).toLocalTime()
            val hm = "${pad2(localTime.hour)}:${pad2(localTime.minute)}"
            if (diffMin in 1..60) "${diffMin} 分钟后（$hm）" else hm
        }.getOrElse { raw.take(16) }
    }

    fun applyDevicesJson(root: JSONObject) {
        val arr = root.optJSONArray("devices") ?: return
        val existingById = speakers.associateBy { it.id }
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("device_id").ifBlank { obj.optString("id") }
                if (id.isBlank()) continue
                val prev = existingById[id]
                val hw = obj.optString("hardware").ifBlank { "LX06" }
                val alias = obj.optString("alias").ifBlank { obj.optString("name", id) }
                val model = obj.optString("model").ifBlank { hw }
                val presence = obj.optString("presence")
                val online = presence.equals("online", ignoreCase = true)
                add(
                    SpeakerDeviceState(
                        id = id,
                        name = alias,
                        hardware = hw,
                        modelSubtitle = if (model.contains(hw)) model else "$model · $hw",
                        isOnline = online,
                        mode = obj.optString("mode", "off"),
                        hush = obj.optString("hush").ifBlank { "normal" },
                        mp3 = obj.optBoolean("mp3", false),
                        usesMusicApi = obj.optBoolean("uses_music_api", false),
                        coverAudioId = obj.optString("cover_audio_id", ""),
                        watchState = prev?.watchState ?: if (obj.optString("mode", "off") == "off") "paused" else "starting",
                        playingSong = prev?.playingSong,
                        recordedCount = prev?.recordedCount ?: 0,
                        inAccount = obj.optBoolean("in_account", true),
                        takeoverAllowed = obj.optBoolean("takeover_allowed", root.optBoolean("takeover_supported", true)),
                        canHush = obj.optBoolean("can_hush", true),
                        canWake = obj.optBoolean("can_wake", false),
                        canMp3 = obj.optBoolean("can_mp3", true),
                        notes = run {
                            val arr = obj.optJSONArray("notes")
                            if (arr != null) {
                                buildList {
                                    for (j in 0 until arr.length()) {
                                        val noteObj = arr.optJSONObject(j)
                                        val txt = noteObj?.optString("text").orEmpty().ifBlank { arr.optString(j) }
                                        if (txt.isNotBlank() && !txt.startsWith("{")) add(txt)
                                    }
                                }.joinToString("\n")
                            } else {
                                obj.optString("notes", "").takeUnless { it == "[]" } ?: ""
                            }
                        },
                    ),
                )
            }
        }
        speakers.clear()
        speakers.addAll(parsed.sortedByDescending { it.inAccount })
    }

    fun applyObserverJson(root: JSONObject) {
        val arr = root.optJSONArray("devices") ?: return
        val map = mutableMapOf<String, Pair<String, Int>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("device_id")
            if (id.isNotBlank()) {
                map[id] = o.optString("state", "listening") to o.optInt("recorded", 0)
            }
        }
        for (i in speakers.indices) {
            val spk = speakers[i]
            val st = map[spk.id] ?: continue
            speakers[i] = spk.copy(watchState = st.first, recordedCount = st.second)
        }
        val paused = root.optString("paused")
        if (paused == "relink_required") {
            syncNotice = "小米账号登录已失效，请到设置 → 小爱音箱重新登录"
        }
    }

    fun applyAlarmsJson(root: JSONObject) {
        val arr = root.optJSONArray("alarms") ?: return
        val parsed = buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val activeObj = obj.optJSONObject("active")
                val active = activeObj?.let {
                    AlarmActiveState(
                        status = it.optString("status", "ringing"),
                        currentLabel = it.optString("current_label", ""),
                        round = it.optInt("round", 1),
                        snoozeLabel = formatSnoozeUntil(it.optString("snooze_until")),
                    )
                }
                val nextArr = obj.optJSONArray("next")
                val nextItems = buildList {
                    if (nextArr != null) {
                        for (j in 0 until nextArr.length()) {
                            val p = nextArr.optJSONObject(j) ?: continue
                            val dateStr = p.optString("date")
                            if (dateStr.isBlank()) continue
                            val shortDate = if (dateStr.length >= 10) dateStr.substring(5, 10) else dateStr
                            add(
                                AlarmPreviewEntry(
                                    dateLabel = shortDate,
                                    weekday = p.optString("weekday"),
                                    time = p.optString("time"),
                                    note = p.optString("day_note").ifBlank { p.optString("note") }.ifBlank { null },
                                ),
                            )
                        }
                    }
                }
                add(
                    MusicAlarmRecord(
                        id = obj.optLong("id"),
                        name = obj.optString("name", "音乐闹钟"),
                        enabled = obj.optBoolean("enabled", true),
                        deviceId = obj.optString("device_id"),
                        deviceName = obj.optString("device_name").ifBlank { obj.optString("device_id") },
                        hour = obj.optInt("hour", 7),
                        minute = obj.optInt("minute", 30),
                        repeatKind = obj.optString("repeat_kind", "cn_workday"),
                        weekdaysMask = obj.optInt("weekdays_mask", 0b0111110),
                        sourceKind = obj.optString("source_kind", "favorites"),
                        sourceRef = obj.optString("source_ref", "{}"),
                        sourceLabel = obj.optString("source_label", "我的收藏"),
                        shuffle = obj.optBoolean("shuffle", true),
                        endMode = obj.optString("end_mode", "once"),
                        endValue = obj.optInt("end_value", 1),
                        volume = obj.optInt("volume", 35),
                        restoreVolume = obj.optBoolean("restore_volume", true),
                        conflictMode = obj.optString("conflict_mode", "interrupt"),
                        fallbackTone = obj.optBoolean("fallback_tone", true),
                        active = active,
                        lastStatus = obj.optString("last_status", ""),
                        lastError = obj.optString("last_error", ""),
                        calendarWarning = obj.optString("calendar_warning", ""),
                        nextItems = nextItems,
                        canEdit = obj.optBoolean("can_edit", true),
                        createdByName = obj.optString("created_by_name", ""),
                    ),
                )
            }
        }
        alarms.clear()
        alarms.addAll(parsed)
        val yearsArr = root.optJSONArray("years") ?: root.optJSONObject("calendar")?.optJSONArray("years")
        if (yearsArr != null && yearsArr.length() > 0) {
            calYearsLabel = (0 until yearsArr.length()).map { yearsArr.optInt(it) }.filter { it > 0 }.joinToString(" / ")
        }
        root.optJSONObject("calendar")?.optString("checked_at")?.takeIf { it.length >= 16 }?.let {
            calCheckedLabel = it.substring(5, 16).replace('-', '/').replace('T', ' ')
        }
    }

    fun alarmPayload(record: MusicAlarmRecord): JSONObject = JSONObject()
        .put("name", record.name)
        .put("enabled", record.enabled)
        .put("device_id", record.deviceId)
        .put("hour", record.hour)
        .put("minute", record.minute)
        .put("repeat_kind", record.repeatKind)
        .put("weekdays_mask", record.weekdaysMask)
        .put("source_kind", record.sourceKind)
        .put("source_ref", record.sourceRef)
        .put("source_label", record.sourceLabel)
        .put("shuffle", record.shuffle)
        .put("end_mode", record.endMode)
        .put("end_value", record.endValue)
        .put("volume", record.volume)
        .put("restore_volume", record.restoreVolume)
        .put("conflict_mode", record.conflictMode)
        .put("fallback_tone", record.fallbackTone)

    fun applyStereoJson(root: JSONObject) {
        val (parsed, ready) = parseStereoPairsJson(root)
        stereoPairs.clear()
        stereoPairs.addAll(parsed)
        stereoStreamReady = ready
    }

    // 非沙盒模式并发拉取真实 NAS 音箱、监听状态、立体声组合、音乐闹钟与 AI 问答配置
    LaunchedEffect(app) {
        if (!AdminApiHelper.isLive(app)) return@LaunchedEffect
        coroutineScope {
            val devicesDeferred = async { AdminApiHelper.requestJson(app, "GET", "/api/devices") }
            val observerDeferred = async { AdminApiHelper.requestJson(app, "GET", "/api/observer") }
            launch {
                devicesDeferred.await().onSuccess { applyDevicesJson(it) }
                observerDeferred.await().onSuccess { applyObserverJson(it) }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/stereo").onSuccess { applyStereoJson(it) }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/alarms").onSuccess { applyAlarmsJson(it) }
            }
            launch {
                AdminApiHelper.requestJson(app, "GET", "/api/ai-mode").onSuccess { root ->
                    val cfg = root.optJSONObject("config") ?: root
                    aiEnabled = cfg.optBoolean("enabled", false)
                    cfg.optString("phrase").takeIf { it.isNotBlank() }?.let { aiPhrase = it }
                    val devs = cfg.optJSONArray("devices") ?: JSONArray()
                    aiEnabledCount = devs.length()
                }
            }
        }
    }

    // 音乐闹钟页每 4 秒轮询刷新活跃响铃状态（对齐 Alarms.tsx）
    LaunchedEffect(activeTab, app) {
        if (activeTab != "alarms" || !AdminApiHelper.isLive(app)) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(4000L)
            AdminApiHelper.requestJson(app, "GET", "/api/alarms").onSuccess { applyAlarmsJson(it) }
        }
    }

    val bottomClearance = DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp + navBarBottom()
    val tabLabels = listOf(
        "设备 ${speakers.size}",
        "音乐闹钟 ${alarms.size}",
    )
    val selectedTabLabel = if (activeTab == "speakers") tabLabels[0] else tabLabels[1]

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
            item(key = "spk_back") {
                LibraryBackLink(label = "更多", onClick = onBack)
            }

            item(key = "spk_head") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "音箱",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.displayLarge,
                        lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                        fontWeight = FontWeight(520),
                    )
                    if (activeTab == "speakers") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            Text(
                                text = lastSyncLabel,
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.micro,
                            )
                            SpeakerSquareBtn(
                                text = "从小米同步",
                                primary = false,
                                small = true,
                                onClick = {
                                    if (!AdminApiHelper.isLive(app)) {
                                        lastSyncLabel = "刚刚同步"
                                        syncNotice = "已同步 ${speakers.size} 台小米音箱"
                                    } else {
                                        syncNotice = "正在从小米同步音箱…"
                                        scope.launch {
                                            AdminApiHelper.requestJson(app, "POST", "/api/devices/sync")
                                                .onSuccess {
                                                    applyDevicesJson(it)
                                                    lastSyncLabel = "刚刚同步"
                                                    syncNotice = "已同步 ${speakers.size} 台小米音箱"
                                                }
                                                .onFailure { err ->
                                                    syncNotice = err.message ?: "同步失败"
                                                }
                                        }
                                    }
                                },
                            )
                        }
                    } else if (currentMe.canManageAnyAlarm) {
                        SpeakerSquareBtn(
                            text = "新建闹钟",
                            primary = true,
                            small = true,
                            onClick = { creatingAlarm = true },
                        )
                    }
                }
            }

            if (currentMe.canSettings) {
                item(key = "spk_tabs") {
                    SegmentedRow(
                        options = tabLabels,
                        selected = selectedTabLabel,
                        onSelect = { picked ->
                            activeTab = if (picked.startsWith("设备")) "speakers" else "alarms"
                        },
                    )
                }
            }

            if (activeTab == "speakers" && currentMe.canSettings) {
                if (!syncNotice.isNullOrBlank()) {
                    item(key = "spk_sync_notice") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2))
                                .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.055f))
                                .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                        ) {
                            Text(syncNotice!!, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption)
                        }
                    }
                }

                keyedItems(speakers, key = { it.id }) { spk ->
                    SpeakerDeviceRow(
                        speaker = spk,
                        stereoBadge = stereoRoleBadgeOf(spk.id, stereoPairs),
                        onClick = { editingSpeakerId = spk.id },
                    )
                }

                item(key = "spk_stereo_pairs") {
                    StereoPairsSectionCard(
                        speakers = speakers,
                        pairs = stereoPairs,
                        deletingId = stereoDeletingId,
                        onCreate = {
                            stereoEditingPair = null
                            stereoLabOpen = true
                        },
                        onEdit = { pair ->
                            stereoEditingPair = pair
                            stereoLabOpen = true
                        },
                        onDelete = { pair ->
                            if (!AdminApiHelper.isLive(app)) {
                                stereoPairs.removeAll { it.id == pair.id }
                                syncNotice = "已解散「${pair.name}」，两台音箱恢复独立接管"
                            } else {
                                stereoDeletingId = pair.id
                                scope.launch {
                                    AdminApiHelper.requestJson(app, "DELETE", "/api/stereo/${pair.id}")
                                        .onSuccess {
                                            stereoPairs.removeAll { it.id == pair.id }
                                            syncNotice = "已解散「${pair.name}」，两台音箱恢复独立接管"
                                            AdminApiHelper.requestJson(app, "GET", "/api/stereo").onSuccess { applyStereoJson(it) }
                                        }
                                        .onFailure { err ->
                                            syncNotice = err.message ?: "解散组合失败"
                                        }
                                    stereoDeletingId = null
                                }
                            }
                        },
                    )
                }

                item(key = "spk_foot") {
                    Text(
                        text = "多久读一次音箱、没人说话时放慢、夜里睡眠时段，在设置 → 听歌识别。常被小米限流时调长间隔。",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                        modifier = Modifier.padding(top = DesignTokens.Layout.trackCoverRadiusDp),
                    )
                }

                item(key = "spk_ai_mode") {
                    AiModeEntryCard(
                        enabled = aiEnabled,
                        enabledCount = aiEnabledCount,
                        phrase = aiPhrase,
                        onConfigure = {
                            aiSpeakerId = null
                            aiSheetOpen = true
                        },
                    )
                }
            } else {
                if (!calToast.isNullOrBlank()) {
                    item(key = "alarm_toast") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2))
                                .background(palette.stone.copy(alpha = 0.14f))
                                .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                        ) {
                            Text(calToast!!, color = palette.stone, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                if (alarms.isEmpty()) {
                    item(key = "alarm_empty") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = DesignTokens.Layout.controlSecondaryIconDp),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                        ) {
                            Text(
                                text = "还没有音乐闹钟。可按中国法定工作日自动叫醒，直接选用收藏、歌单、榜单或 Subsonic 单曲。",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.body,
                            )
                            SpeakerSquareBtn(
                                text = "新建闹钟",
                                primary = true,
                                small = false,
                                onClick = { creatingAlarm = true },
                            )
                        }
                    }
                } else {
                    keyedItems(alarms, key = { "alarm_${it.id}" }) { alarm ->
                        val canEditThis = alarm.canEdit && currentMe.canManageSpeakerAlarm(alarm.deviceId)
                        AlarmFullCard(
                            alarm = alarm,
                            canEdit = canEditThis,
                            onToggle = { nextEnabled ->
                                val idx = alarms.indexOfFirst { it.id == alarm.id }
                                val updated = alarm.copy(enabled = nextEnabled, active = if (nextEnabled) alarm.active else null)
                                if (idx >= 0) alarms[idx] = updated
                                if (AdminApiHelper.isLive(app)) {
                                    scope.launch {
                                        AdminApiHelper.requestJson(app, "PUT", "/api/alarms/${alarm.id}", alarmPayload(updated))
                                            .onFailure { err ->
                                                val rIdx = alarms.indexOfFirst { it.id == alarm.id }
                                                if (rIdx >= 0) alarms[rIdx] = alarm
                                                calToast = err.message ?: "更新闹钟开关失败"
                                            }
                                    }
                                }
                            },
                            onTest = {
                                val idx = alarms.indexOfFirst { it.id == alarm.id }
                                if (idx >= 0) {
                                    alarms[idx] = alarm.copy(
                                        active = AlarmActiveState(status = "ringing", currentLabel = alarm.sourceLabel, round = 1),
                                    )
                                }
                                calToast = "正在向「${alarm.deviceName}」推送试听…"
                                if (AdminApiHelper.isLive(app)) {
                                    scope.launch {
                                        AdminApiHelper.requestJson(app, "POST", "/api/alarms/${alarm.id}/test")
                                            .onFailure { err -> calToast = err.message ?: "试听推送失败" }
                                    }
                                }
                            },
                            onSnooze = {
                                val idx = alarms.indexOfFirst { it.id == alarm.id }
                                if (idx >= 0) {
                                    alarms[idx] = alarm.copy(
                                        active = AlarmActiveState(status = "snoozed", currentLabel = alarm.sourceLabel, snoozeLabel = "5 分钟后"),
                                    )
                                }
                                calToast = "已延后 5 分钟再次响铃"
                                if (AdminApiHelper.isLive(app)) {
                                    scope.launch {
                                        AdminApiHelper.requestJson(app, "POST", "/api/alarms/${alarm.id}/snooze")
                                            .onFailure { err -> calToast = err.message ?: "延后失败" }
                                    }
                                }
                            },
                            onStop = {
                                val idx = alarms.indexOfFirst { it.id == alarm.id }
                                if (idx >= 0) alarms[idx] = alarm.copy(active = null)
                                calToast = "已停止闹钟"
                                if (AdminApiHelper.isLive(app)) {
                                    scope.launch {
                                        AdminApiHelper.requestJson(app, "POST", "/api/alarms/${alarm.id}/stop")
                                            .onFailure { err -> calToast = err.message ?: "停止闹钟失败" }
                                    }
                                }
                            },
                            onEdit = { editingAlarm = alarm },
                        )
                    }
                }

                item(key = "alarm_foot_1") {
                    Text(
                        text = "独立于小爱自带闹钟，需 NAS 与音箱在线；响铃时说「停止播放」或「关闭闹钟」即可停播，不触发随机连播。",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                }

                item(key = "alarm_foot_cal") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                    ) {
                        Text(
                            text = "法定调休日历：已有 $calYearsLabel 年，${calCheckedLabel} 查过。数据来自开源项目 holiday-cn，跟着国务院放假通知自动更新。",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.caption,
                            modifier = Modifier.weight(1f),
                        )
                        if (currentMe.canSettings) {
                            SpeakerSquareBtn(
                                text = "立即更新",
                                primary = false,
                                small = true,
                                onClick = {
                                    if (!AdminApiHelper.isLive(app)) {
                                        calCheckedLabel = "刚刚"
                                        calToast = "法定调休日历已是最新"
                                    } else {
                                        calToast = "正在刷新法定调休日历…"
                                        scope.launch {
                                            AdminApiHelper.requestJson(app, "POST", "/api/alarms/calendar/refresh")
                                                .onSuccess { obj ->
                                                    val yearsArr = obj.optJSONArray("years")
                                                    if (yearsArr != null && yearsArr.length() > 0) {
                                                        calYearsLabel = (0 until yearsArr.length()).map { yearsArr.optInt(it) }.filter { it > 0 }.joinToString(" / ")
                                                    }
                                                    val checked = obj.optString("checked_at")
                                                    calCheckedLabel = if (checked.length >= 16) {
                                                        checked.substring(5, 16).replace('-', '/').replace('T', ' ')
                                                    } else "刚刚"
                                                    val errText = obj.optString("error")
                                                    calToast = if (errText.isNotBlank()) "日历刷新失败：$errText" else "法定调休日历已更新"
                                                }
                                                .onFailure { err -> calToast = err.message ?: "日历刷新失败" }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        // 1:1 音箱设置抽屉（Speaker.tsx:200-218）
        val activeSpeaker = speakers.firstOrNull { it.id == editingSpeakerId }
        if (activeSpeaker != null) {
            SpeakerSettingsDialog(
                speaker = activeSpeaker,
                busy = speakerPatchBusy,
                errorText = speakerDialogError,
                onDismiss = {
                    editingSpeakerId = null
                    speakerDialogError = null
                },
                onPatchField = { field, value, optimistic ->
                    val idx = speakers.indexOfFirst { it.id == activeSpeaker.id }
                    if (idx < 0 || speakerPatchBusy) return@SpeakerSettingsDialog
                    val prev = speakers[idx]
                    speakers[idx] = optimistic
                    speakerDialogError = null
                    if (AdminApiHelper.isLive(app)) {
                        speakerPatchBusy = true
                        scope.launch {
                            val body = JSONObject().put(field, value)
                            AdminApiHelper.requestJson(app, "PATCH", "/api/devices/${activeSpeaker.id}", body)
                                .onFailure { err ->
                                    val ri = speakers.indexOfFirst { it.id == activeSpeaker.id }
                                    if (ri >= 0) speakers[ri] = prev
                                    speakerDialogError = err.message ?: "保存音箱设置失败"
                                }
                            speakerPatchBusy = false
                        }
                    }
                },
                onTakeoverTest = { speakerId, source, onDone ->
                    if (!AdminApiHelper.isLive(app)) {
                        onDone(true to "已向「${activeSpeaker.name}」发送接管测试（$source）")
                    } else {
                        scope.launch {
                            AdminApiHelper.requestJson(
                                app,
                                "POST",
                                "/api/devices/$speakerId/takeover-test",
                                JSONObject().put("source", source),
                            )
                                .onSuccess { onDone(true to "已向「${activeSpeaker.name}」发送接管测试指令") }
                                .onFailure { err -> onDone(false to (err.message ?: "测试接管失败")) }
                        }
                    }
                },
                onOpenAI = {
                    editingSpeakerId = null
                    speakerDialogError = null
                    aiSpeakerId = activeSpeaker.id
                    aiSheetOpen = true
                },
            )
        }

        // 1:1 完整 AI 问答配置 + 运行记录抽屉（AIMode.tsx + AIHistory.tsx）
        if (aiSheetOpen) {
            AiModeConfigSheet(
                speakers = speakers,
                initialSpeakerId = aiSpeakerId.orEmpty(),
                onDismiss = {
                    aiSheetOpen = false
                    aiSpeakerId = null
                },
                onSaved = { enabled, count, phrase ->
                    aiEnabled = enabled
                    aiEnabledCount = count
                    aiPhrase = phrase
                },
            )
        }

        // 1:1 音乐闹钟新建/编辑抽屉（Alarms.tsx:344-818）
        if (creatingAlarm || editingAlarm != null) {
            val isNew = creatingAlarm && editingAlarm == null
            val firstSpeaker = speakers.firstOrNull { it.inAccount && it.mode != "off" } ?: speakers.firstOrNull()
            if (isNew && firstSpeaker == null) {
                creatingAlarm = false
                calToast = "当前还没有可用音箱，请先到「设备」页从小米同步音箱"
            } else {
                val initial = editingAlarm ?: MusicAlarmRecord(
                    id = 0L,
                    name = "早安音乐",
                    enabled = true,
                    deviceId = firstSpeaker!!.id,
                    deviceName = firstSpeaker.name,
                    hour = 7,
                    minute = 30,
                    repeatKind = "cn_workday",
                    weekdaysMask = 0b0111110,
                    sourceKind = "favorites",
                    sourceRef = "{}",
                    sourceLabel = "我的收藏",
                    shuffle = true,
                    endMode = "once",
                    endValue = 1,
                    volume = 35,
                    restoreVolume = true,
                    conflictMode = "interrupt",
                    fallbackTone = true,
                )
                AlarmEditorDialog(
                    initial = initial,
                    isNew = isNew,
                    speakers = speakers,
                    onDismiss = {
                        creatingAlarm = false
                        editingAlarm = null
                    },
                    onSave = { saved ->
                        if (!AdminApiHelper.isLive(app)) {
                            if (isNew) {
                                val nextId = (alarms.maxOfOrNull { it.id } ?: 0L) + 1L
                                alarms.add(0, saved.copy(id = nextId))
                                calToast = "已创建音乐闹钟"
                            } else {
                                val idx = alarms.indexOfFirst { it.id == saved.id }
                                if (idx >= 0) alarms[idx] = saved
                                calToast = "已保存闹钟修改"
                            }
                            creatingAlarm = false
                            editingAlarm = null
                        } else {
                            scope.launch {
                                val res = if (isNew) {
                                    AdminApiHelper.requestJson(app, "POST", "/api/alarms", alarmPayload(saved))
                                } else {
                                    AdminApiHelper.requestJson(app, "PUT", "/api/alarms/${saved.id}", alarmPayload(saved))
                                }
                                res.onSuccess {
                                    AdminApiHelper.requestJson(app, "GET", "/api/alarms").onSuccess { applyAlarmsJson(it) }
                                    calToast = if (isNew) "已创建音乐闹钟" else "已保存闹钟修改"
                                    creatingAlarm = false
                                    editingAlarm = null
                                }.onFailure { err ->
                                    calToast = err.message ?: "保存闹钟失败"
                                }
                            }
                        }
                    },
                    onDelete = { id ->
                        if (!AdminApiHelper.isLive(app)) {
                            alarms.removeAll { it.id == id }
                            creatingAlarm = false
                            editingAlarm = null
                            calToast = "已删除闹钟"
                        } else {
                            scope.launch {
                                AdminApiHelper.requestJson(app, "DELETE", "/api/alarms/$id")
                                    .onSuccess {
                                        alarms.removeAll { it.id == id }
                                        creatingAlarm = false
                                        editingAlarm = null
                                        calToast = "已删除闹钟"
                                    }
                                    .onFailure { err -> calToast = err.message ?: "删除闹钟失败" }
                            }
                        }
                    },
                )
            }
        }

        if (stereoLabOpen) {
            StereoLabDialog(
                app = app,
                speakers = speakers,
                pairs = stereoPairs,
                initial = stereoEditingPair,
                streamReady = stereoStreamReady,
                onDismiss = { stereoLabOpen = false },
                onSaved = { saved, msg ->
                    stereoLabOpen = false
                    syncNotice = msg
                    if (saved != null) {
                        val idx = stereoPairs.indexOfFirst { it.id == saved.id }
                        if (idx >= 0) stereoPairs[idx] = saved else stereoPairs.add(saved)
                    }
                    if (AdminApiHelper.isLive(app)) {
                        scope.launch {
                            AdminApiHelper.requestJson(app, "GET", "/api/stereo").onSuccess { applyStereoJson(it) }
                        }
                    }
                },
                onDeleted = { deletedId, msg ->
                    stereoLabOpen = false
                    syncNotice = msg
                    stereoPairs.removeAll { it.id == deletedId }
                    if (AdminApiHelper.isLive(app)) {
                        scope.launch {
                            AdminApiHelper.requestJson(app, "GET", "/api/stereo").onSuccess { applyStereoJson(it) }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun SpeakerSquareBtn(
    text: String,
    primary: Boolean,
    small: Boolean,
    quiet: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2)
    val bg = when {
        danger -> palette.heart
        primary -> palette.stone
        quiet -> Color.Transparent
        else -> palette.ink.copy(alpha = if (palette.isDark) 0.11f else 0.08f)
    }
    val fg = when {
        danger -> Color.White
        primary -> palette.inkOnStone
        quiet -> palette.ink2
        else -> palette.inkBright
    }
    Box(
        modifier = Modifier
            .heightIn(min = if (small) DesignTokens.Layout.sheetHandleWidthDp else DesignTokens.Layout.chipHeightDp)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(shape)
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (quiet) DesignTokens.Layout.playerCoverRadiusDp else DesignTokens.Layout.gutterDp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = if (small) DesignTokens.TypeSize.caption else DesignTokens.TypeSize.body,
            fontWeight = FontWeight(520),
            maxLines = 1,
        )
    }
}

@Composable
private fun SpeakerDeviceRow(
    speaker: SpeakerDeviceState,
    stereoBadge: Pair<String, Boolean>? = null,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val modeLabel = when (speaker.mode) {
        "takeover" -> "接管"
        "observe" -> "观察"
        else -> "不接入"
    }
    val modeColor = when (speaker.mode) {
        "takeover" -> palette.stone
        "observe" -> palette.teal
        else -> palette.ink3
    }
    val statusText = when {
        speaker.mode == "off" -> null
        !speaker.playingSong.isNullOrBlank() -> "在放 ${speaker.playingSong}"
        speaker.watchState == "listening" -> "正在听"
        else -> "正在连接"
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = DesignTokens.Layout.dockBottomMarginDp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
        ) {
            SpeakerBodyIcon(
                mode = speaker.mode,
                listening = speaker.watchState == "listening",
                modifier = Modifier.size(width = DesignTokens.Layout.sheetHandleWidthDp, height = DesignTokens.Layout.trackCoverSizeDp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.spaceSmDp),
                ) {
                    Text(
                        text = speaker.name,
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.body,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (stereoBadge != null) {
                        val badgeShape = RoundedCornerShape(DesignTokens.Layout.chipRadiusDp)
                        val badgeColor = if (stereoBadge.second) palette.stone else palette.ink2
                        Box(
                            modifier = Modifier
                                .clip(badgeShape)
                                .background(badgeColor.copy(alpha = if (stereoBadge.second) 0.14f else 0.08f))
                                .border(DesignTokens.Layout.hairlineDp, badgeColor.copy(alpha = if (stereoBadge.second) 0.35f else 0.2f), badgeShape)
                                .padding(horizontal = DesignTokens.Layout.spaceSmDp, vertical = DesignTokens.Layout.space2xsDp),
                        ) {
                            Text(
                                text = stereoBadge.first,
                                color = badgeColor,
                                fontSize = DesignTokens.TypeSize.tag,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(DesignTokens.Layout.trackCoverRadiusDp)
                            .clip(CircleShape)
                            .background(if (speaker.isOnline) palette.ok else palette.ink3),
                    )
                    Text(
                        text = if (speaker.isOnline) "在线" else "离线",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.micro,
                    )
                    Text(
                        text = speaker.modelSubtitle,
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.micro,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!statusText.isNullOrBlank()) {
                    Text(
                        text = statusText,
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.micro,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = modeLabel,
                color = modeColor,
                fontSize = DesignTokens.TypeSize.caption,
                fontWeight = FontWeight.Medium,
            )
            TfVectorIcon(icon = TfIcon.ChevronRight, tint = palette.ink3, size = DesignTokens.Layout.dockBottomMarginDp)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(DesignTokens.Glass.borderWidth * 0.6f)
                .background(palette.lineSoft),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmFullCard(
    alarm: MusicAlarmRecord,
    canEdit: Boolean = true,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
    onSnooze: () -> Unit,
    onStop: () -> Unit,
    onEdit: () -> Unit,
) {
    val palette = LocalPalette.current
    val isRinging = alarm.active?.status == "ringing"
    val isSnoozed = alarm.active?.status == "snoozed"
    val cardShape = RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp)
    val previews = remember(alarm.nextItems, alarm.hour, alarm.minute, alarm.repeatKind, alarm.weekdaysMask) {
        alarm.nextItems.ifEmpty {
            computeAlarmPreviews(alarm.hour, alarm.minute, alarm.repeatKind, alarm.weekdaysMask, limit = 3)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (alarm.enabled || alarm.active != null) 1f else 0.62f)
            .clip(cardShape)
            .background(palette.ink.copy(alpha = if (palette.isDark) 0.065f else 0.05f))
            .border(
                width = if (isRinging) DesignTokens.Glass.borderWidth * 1.5f else DesignTokens.Glass.borderWidth * 0.8f,
                color = if (isRinging) palette.stone.copy(alpha = 0.55f) else palette.lineSoft,
                shape = cardShape,
            )
            .padding(DesignTokens.Layout.gutterDp),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
    ) {
        // 响铃中 / 延后中状态条（Alarms.tsx:234-248）
        if (alarm.active != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                    .background(palette.stone.copy(alpha = 0.12f))
                    .border(DesignTokens.Glass.borderWidth, palette.stone.copy(alpha = 0.28f), RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                    .padding(DesignTokens.Layout.playerCoverRadiusDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
            ) {
                Text(
                    text = if (isRinging) {
                        val roundText = if (alarm.active.round > 1) "（第 ${alarm.active.round} 轮）" else ""
                        "正在响铃$roundText · ${alarm.active.currentLabel}"
                    } else {
                        "已延后，将在 ${alarm.active.snoozeLabel} 再次响铃"
                    },
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.caption,
                    fontWeight = FontWeight.Medium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    if (isRinging) {
                        SpeakerSquareBtn(text = "延后 5 分钟", primary = false, small = true, onClick = onSnooze)
                    }
                    SpeakerSquareBtn(text = "立即停止", primary = true, small = true, onClick = onStop)
                }
            }
        }

        // 时间 + 重复规则行（alarms.css:167 移动端横向 baseline）
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
        ) {
            Text(
                text = "${pad2(alarm.hour)}:${pad2(alarm.minute)}",
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.displayLarge,
                fontWeight = FontWeight.Light,
            )
            Text(
                text = alarmRepeatSummary(alarm),
                color = if (alarm.enabled) palette.stone else palette.ink3,
                fontSize = DesignTokens.TypeSize.caption,
                modifier = Modifier.padding(bottom = DesignTokens.Layout.sheetHandleHeightDp),
            )
        }

        // 名称 + 音箱胶囊 + 状态胶囊
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = alarm.name,
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.body,
                fontWeight = FontWeight.Medium,
            )
            AlarmPillBadge(text = alarm.deviceName, tone = "normal")
            if (alarm.createdByName.isNotBlank()) AlarmPillBadge(text = "${alarm.createdByName}建的", tone = "normal")
            if (isRinging) AlarmPillBadge(text = "响铃中", tone = "ring")
            if (isSnoozed) AlarmPillBadge(text = "延后中", tone = "ring")
            if (!isRinging && !isSnoozed && alarm.lastStatus == "failed") AlarmPillBadge(text = "上次失败", tone = "warn")
            if (!isRinging && !isSnoozed && alarm.lastStatus == "skipped") AlarmPillBadge(text = "上次已跳过", tone = "normal")
        }
        if (alarm.lastError.isNotBlank()) {
            Text(
                text = "上次异常：${alarm.lastError}",
                color = palette.bad,
                fontSize = DesignTokens.TypeSize.micro,
            )
        }
        if (alarm.calendarWarning.isNotBlank()) {
            Text(
                text = alarm.calendarWarning,
                color = palette.stone,
                fontSize = DesignTokens.TypeSize.micro,
            )
        }

        // 音源 / 结束方式 / 音量元信息行（Alarms.tsx:264-268）
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
        ) {
            Text("音源：${alarm.sourceLabel}", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
            Text(alarmEndSummary(alarm), color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
            Text(
                text = if (alarm.volume > 0) "音量 ${alarm.volume}%${if (alarm.restoreVolume) "（结束后恢复）" else ""}" else "沿用当前音量",
                color = palette.ink2,
                fontSize = DesignTokens.TypeSize.caption,
            )
        }

        // 下次响铃日期 chips（Alarms.tsx:273-282）
        if (alarm.enabled && previews.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
            ) {
                previews.forEach { p ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp))
                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.06f))
                            .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp / 2),
                    ) {
                        Text(
                            text = "${p.dateLabel} ${p.weekday}${if (p.note != null) " ${p.note}" else ""}",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.micro,
                        )
                    }
                }
            }
        }

        // 底部操作行：试听 + 编辑 + 开关（Alarms.tsx:285-299）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(DesignTokens.Glass.borderWidth * 0.6f)
                .background(palette.lineSoft),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            if (canEdit) {
                SpeakerSquareBtn(text = "试听", primary = false, small = true, quiet = true, onClick = onTest)
                Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
                SpeakerSquareBtn(text = "编辑", primary = false, small = true, onClick = onEdit)
                Spacer(Modifier.width(DesignTokens.Layout.playerCoverRadiusDp))
                TfSwitch(
                    checked = alarm.enabled,
                    onCheckedChange = onToggle,
                )
            } else {
                Text(
                    text = if (alarm.enabled) "已开启 · 只读" else "已关闭 · 只读",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.caption,
                )
            }
        }
    }
}

@Composable
private fun AlarmPillBadge(text: String, tone: String) {
    val palette = LocalPalette.current
    val bg = when (tone) {
        "ring" -> palette.stone.copy(alpha = 0.18f)
        "ok" -> palette.ok.copy(alpha = 0.15f)
        "warn" -> palette.bad.copy(alpha = 0.16f)
        else -> palette.ink.copy(alpha = 0.09f)
    }
    val fg = when (tone) {
        "ring" -> palette.stone
        "ok" -> palette.ok
        "warn" -> palette.bad
        else -> palette.ink2
    }
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp / 2),
    ) {
        Text(text = text, color = fg, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.Medium)
    }
}

/**
 * 1:1 复刻 `web/src/components/Alarms.tsx:344-818` 的完整闹钟新建/编辑抽屉。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmEditorDialog(
    initial: MusicAlarmRecord,
    isNew: Boolean,
    speakers: List<SpeakerDeviceState>,
    onDismiss: () -> Unit,
    onSave: (MusicAlarmRecord) -> Unit,
    onDelete: (Long) -> Unit,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as? TrackFerryApp }
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var hour by remember(initial.id) { mutableIntStateOf(initial.hour) }
    var minute by remember(initial.id) { mutableIntStateOf(initial.minute) }
    var deviceId by remember(initial.id) { mutableStateOf(initial.deviceId) }
    var repeatKind by remember(initial.id) { mutableStateOf(initial.repeatKind) }
    var weekdaysMask by remember(initial.id) { mutableIntStateOf(initial.weekdaysMask) }
    var sourceKind by remember(initial.id) { mutableStateOf(initial.sourceKind) }
    var sourceRef by remember(initial.id) { mutableStateOf(initial.sourceRef) }
    var sourceLabel by remember(initial.id) { mutableStateOf(initial.sourceLabel) }
    var shuffle by remember(initial.id) { mutableStateOf(initial.shuffle) }
    var endMode by remember(initial.id) { mutableStateOf(initial.endMode) }
    var endValueText by remember(initial.id) { mutableStateOf(initial.endValue.toString()) }
    var volumeText by remember(initial.id) { mutableStateOf(initial.volume.toString()) }
    var restoreVolume by remember(initial.id) { mutableStateOf(initial.restoreVolume) }
    var fallbackTone by remember(initial.id) { mutableStateOf(initial.fallbackTone) }
    var skipIfPlaying by remember(initial.id) { mutableStateOf(initial.conflictMode == "skip") }

    var searchQuery by remember { mutableStateOf("") }
    val editorScope = rememberCoroutineScope()
    var searchedOnce by remember { mutableStateOf(false) }
    val remotePlaylists = remember { mutableStateListOf<Pair<String, String>>() }
    val remoteCharts = remember { mutableStateListOf<Pair<String, String>>() }
    val remoteSearchTracks = remember { mutableStateListOf<Triple<String, String, String>>() }
    var prepareBusy by remember { mutableStateOf(false) }
    var prepareNote by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    LaunchedEffect(app) {
        if (!AdminApiHelper.isLive(app)) return@LaunchedEffect
        AdminApiHelper.requestJson(app, "GET", "/api/library/playlists?source=all").onSuccess { root ->
            val arr = root.optJSONArray("playlists") ?: return@onSuccess
            remotePlaylists.clear()
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                val id = p.optString("id").ifBlank { p.optString("guid") }
                val name = p.optString("name")
                val cnt = p.optInt("tracks", p.optInt("count", 0))
                if (id.isNotBlank() && name.isNotBlank()) {
                    remotePlaylists.add(id to "$name（$cnt 首）")
                }
            }
        }
        AdminApiHelper.requestJson(app, "GET", "/api/charts").onSuccess { root ->
            val plats = root.optJSONArray("platforms") ?: return@onSuccess
            remoteCharts.clear()
            for (i in 0 until plats.length()) {
                val p = plats.optJSONObject(i) ?: continue
                val pk = p.optString("platform").ifBlank { p.optString("key") }
                val pLabel = p.optString("label").ifBlank { pk }
                val charts = p.optJSONArray("charts") ?: continue
                for (j in 0 until charts.length()) {
                    val c = charts.optJSONObject(j) ?: continue
                    val ck = c.optString("key")
                    val cName = c.optString("name").ifBlank { ck }
                    if (pk.isNotBlank() && ck.isNotBlank()) {
                        remoteCharts.add("$pk:$ck" to "$pLabel · $cName")
                    }
                }
            }
        }
    }
    var formError by remember { mutableStateOf<String?>(null) }

    val sourceTab = if (sourceKind == "track" || sourceKind == "online") "single" else sourceKind
    val hourChoices = remember { (0..23).map { pad2(it) } }
    val minuteChoices = remember { (0..59).map { pad2(it) } }
    val speakerChoices = speakers.map { "${it.name}（${it.hardware}）" }
    val selectedSpeakerText = run {
        val found = speakers.firstOrNull { it.id == deviceId } ?: speakers.firstOrNull()
        found?.let { "${it.name}（${it.hardware}）" } ?: ""
    }
    var previews by remember(hour, minute, repeatKind, weekdaysMask) {
        mutableStateOf(computeAlarmPreviews(hour, minute, repeatKind, weekdaysMask, limit = 3))
    }
    // 非沙盒模式实调 POST /api/alarms/preview 获取精准中国法定节假日/调休预览（最多 3 条）
    LaunchedEffect(hour, minute, repeatKind, weekdaysMask, app) {
        if (!AdminApiHelper.isLive(app)) return@LaunchedEffect
        val req = JSONObject()
            .put("hour", hour)
            .put("minute", minute)
            .put("repeat_kind", repeatKind)
            .put("weekdays_mask", weekdaysMask)
        AdminApiHelper.requestJson(app, "POST", "/api/alarms/preview", req).onSuccess { obj ->
            val arr = obj.optJSONArray("next") ?: obj.optJSONArray("items") ?: return@onSuccess
            val remote = buildList {
                for (i in 0 until minOf(arr.length(), 3)) {
                    val item = arr.optJSONObject(i) ?: continue
                    val at = item.optString("at")
                    val date = item.optString("date").ifBlank { if (at.length >= 10) at.substring(5, 10) else at }
                    val wk = item.optString("weekday")
                    val tm = item.optString("time").ifBlank { "${pad2(hour)}:${pad2(minute)}" }
                    val note = item.optString("note").takeIf { it.isNotBlank() }
                    add(AlarmPreviewEntry(dateLabel = date, weekday = wk, time = tm, note = note))
                }
            }
            if (remote.isNotEmpty()) previews = remote
        }
    }
    val inputShape = RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        GlassBottomSheet(
            visible = true,
            title = if (isNew) "新建音乐闹钟" else "编辑音乐闹钟",
            onDismiss = onDismiss,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
            ) {
                // 1. 闹钟名称
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                    Text("闹钟名称", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = DesignTokens.Layout.chipHeightDp)
                            .clip(inputShape)
                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.055f))
                            .border(DesignTokens.Glass.borderWidth, palette.line, inputShape)
                            .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BasicTextField(
                            value = name,
                            onValueChange = { if (it.length <= 32) name = it },
                            singleLine = true,
                            textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                            cursorBrush = SolidColor(palette.stone),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                // 2. 响铃时间（小时 : 分钟 双液态玻璃下拉）
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                    Text("响铃时间", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        SettingPickButton(
                            selected = pad2(hour),
                            options = hourChoices,
                            onSelect = { picked -> hour = picked.toIntOrNull() ?: hour },
                            modifier = Modifier.width(DesignTokens.Layout.playerCoverDp),
                        )
                        Text(":", color = palette.ink3, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight.SemiBold)
                        SettingPickButton(
                            selected = pad2(minute),
                            options = minuteChoices,
                            onSelect = { picked -> minute = picked.toIntOrNull() ?: minute },
                            modifier = Modifier.width(DesignTokens.Layout.playerCoverDp),
                        )
                    }
                }

                // 3. 目标音箱
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                    Text("目标音箱", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    SettingPickButton(
                        selected = selectedSpeakerText,
                        options = speakerChoices,
                        onSelect = { picked ->
                            val idx = speakerChoices.indexOf(picked)
                            if (idx in speakers.indices) deviceId = speakers[idx].id
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // 4. 重复规则（5 个胶囊 + 自定义星期 7 个圆钮 + 接下来预计响铃日期预览）
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    Text("重复规则", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        ALARM_REPEAT_OPTIONS.forEach { (key, label) ->
                            val on = repeatKind == key
                            Box(
                                modifier = Modifier
                                    .heightIn(min = DesignTokens.Layout.sheetHandleWidthDp)
                                    .clip(CircleShape)
                                    .background(if (on) palette.stone else palette.ink.copy(alpha = 0.055f))
                                    .border(DesignTokens.Glass.borderWidth, if (on) palette.stone else palette.line, CircleShape)
                                    .clickable { repeatKind = key }
                                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    color = if (on) palette.inkOnStone else palette.ink2,
                                    fontSize = DesignTokens.TypeSize.caption,
                                    fontWeight = if (on) FontWeight(520) else FontWeight.Normal,
                                )
                            }
                        }
                    }

                    if (repeatKind == "weekdays") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                        ) {
                            ALARM_WEEKDAYS.forEach { (bit, label) ->
                                val on = (weekdaysMask and bit) != 0
                                Box(
                                    modifier = Modifier
                                        .size(DesignTokens.Layout.nowBarCoverSizeDp)
                                        .clip(CircleShape)
                                        .background(if (on) palette.stone else palette.ink.copy(alpha = 0.055f))
                                        .border(DesignTokens.Glass.borderWidth, if (on) palette.stone else palette.line, CircleShape)
                                        .clickable { weekdaysMask = weekdaysMask xor bit },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        color = if (on) palette.inkOnStone else palette.ink2,
                                        fontSize = DesignTokens.TypeSize.caption,
                                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }

                    // 接下来预计响铃日期预览（Alarms.tsx:601-616）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.06f else 0.045f))
                            .border(DesignTokens.Glass.borderWidth * 0.7f, palette.lineSoft, RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                            .padding(DesignTokens.Layout.playerCoverRadiusDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Text("接下来预计响铃日期", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                        if (previews.isEmpty()) {
                            Text("当前规则下暂无匹配的响铃日期", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                            ) {
                                previews.forEach { p ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2))
                                            .background(palette.ink.copy(alpha = 0.075f))
                                            .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp),
                                    ) {
                                        Text(
                                            text = "${p.dateLabel} ${p.weekday} ${p.time}${if (p.note != null) " ${p.note}" else ""}",
                                            color = palette.inkBright,
                                            fontSize = DesignTokens.TypeSize.micro,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. 响铃音源（我的收藏 / 歌单 / 平台榜单 / 指定单曲）
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    Text("响铃音源", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        ALARM_SOURCE_TABS.forEach { (tabKey, label) ->
                            val on = sourceTab == tabKey
                            Box(
                                modifier = Modifier
                                    .heightIn(min = DesignTokens.Layout.sheetHandleWidthDp)
                                    .clip(CircleShape)
                                    .background(if (on) palette.stone else palette.ink.copy(alpha = 0.055f))
                                    .border(DesignTokens.Glass.borderWidth, if (on) palette.stone else palette.line, CircleShape)
                                    .clickable {
                                        formError = null
                                        when (tabKey) {
                                            "favorites" -> {
                                                sourceKind = "favorites"
                                                sourceRef = "{}"
                                                sourceLabel = "我的收藏"
                                            }
                                            "list" -> {
                                                sourceKind = "list"
                                                val firstPl = if (AdminApiHelper.isLive(app)) {
                                                    remotePlaylists.firstOrNull()
                                                } else {
                                                    remotePlaylists.firstOrNull() ?: ALARM_SAMPLE_PLAYLISTS.firstOrNull()
                                                }
                                                if (firstPl != null) {
                                                    sourceRef = JSONObject().put("list_id", firstPl.first).toString()
                                                    sourceLabel = "歌单：${firstPl.second.substringBefore('（')}"
                                                } else {
                                                    sourceRef = ""
                                                    sourceLabel = ""
                                                }
                                            }
                                            "chart" -> {
                                                sourceKind = "chart"
                                                val chartChoices = if (remoteCharts.isNotEmpty()) remoteCharts.toList() else ALARM_CHART_CHOICES
                                                val raw = chartChoices.first().first
                                                val parts = raw.split(":", limit = 2)
                                                sourceRef = JSONObject()
                                                    .put("platform", parts.getOrElse(0) { "netease" })
                                                    .put("chart_key", parts.getOrElse(1) { raw })
                                                    .toString()
                                                sourceLabel = chartChoices.first().second
                                            }
                                            else -> {
                                                sourceKind = "track"
                                                sourceRef = ""
                                                sourceLabel = ""
                                            }
                                        }
                                    }
                                    .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    color = if (on) palette.inkOnStone else palette.ink2,
                                    fontSize = DesignTokens.TypeSize.caption,
                                    fontWeight = if (on) FontWeight(520) else FontWeight.Normal,
                                )
                            }
                        }
                    }

                    if (sourceKind == "list") {
                        val effectivePlaylists = if (AdminApiHelper.isLive(app)) {
                            remotePlaylists.toList()
                        } else {
                            if (remotePlaylists.isNotEmpty()) remotePlaylists.toList() else ALARM_SAMPLE_PLAYLISTS
                        }
                        if (effectivePlaylists.isEmpty()) {
                            Text(
                                text = "当前曲库暂无可选歌单，请先在曲库页新建歌单或同步网易云歌单。",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.caption,
                            )
                        } else {
                            val labels = effectivePlaylists.map { it.second }
                            val currentListId = runCatching { JSONObject(sourceRef).optString("list_id") }.getOrDefault(sourceRef)
                            val currentLabel = effectivePlaylists.firstOrNull { it.first == currentListId }?.second ?: labels.first()
                            SettingPickButton(
                                selected = currentLabel,
                                options = labels,
                                onSelect = { picked ->
                                    val item = effectivePlaylists.firstOrNull { it.second == picked }
                                    if (item != null) {
                                        sourceRef = JSONObject().put("list_id", item.first).toString()
                                        sourceLabel = "歌单：${item.second.substringBefore('（')}"
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else if (sourceKind == "chart") {
                        val chartChoices = if (remoteCharts.isNotEmpty()) remoteCharts.toList() else ALARM_CHART_CHOICES
                        val labels = chartChoices.map { it.second }
                        val currentKey = runCatching {
                            val o = JSONObject(sourceRef)
                            "${o.optString("platform")}:${o.optString("chart_key")}"
                        }.getOrDefault(sourceRef)
                        val currentLabel = chartChoices.firstOrNull { it.first == currentKey }?.second ?: labels.first()
                        SettingPickButton(
                            selected = currentLabel,
                            options = labels,
                            onSelect = { picked ->
                                val item = chartChoices.firstOrNull { it.second == picked }
                                if (item != null) {
                                    val parts = item.first.split(":", limit = 2)
                                    sourceRef = JSONObject()
                                        .put("platform", parts.getOrElse(0) { "netease" })
                                        .put("chart_key", parts.getOrElse(1) { item.first })
                                        .toString()
                                    sourceLabel = item.second
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else if (sourceTab == "single") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = DesignTokens.Layout.chipHeightDp)
                                    .clip(inputShape)
                                    .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.055f))
                                    .border(DesignTokens.Glass.borderWidth, palette.line, inputShape)
                                    .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "同时搜索曲库、Subsonic 与在线单曲…",
                                        color = palette.ink3,
                                        fontSize = DesignTokens.TypeSize.caption,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                                    cursorBrush = SolidColor(palette.stone),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            SpeakerSquareBtn(
                                text = "搜索",
                                primary = false,
                                small = true,
                                onClick = {
                                    searchedOnce = true
                                    if (AdminApiHelper.isLive(app) && searchQuery.trim().isNotEmpty()) {
                                        editorScope.launch {
                                            val qEnc = java.net.URLEncoder.encode(searchQuery.trim(), "UTF-8")
                                            AdminApiHelper.requestJson(app, "GET", "/api/library/search?q=$qEnc").onSuccess { root ->
                                                val arr = root.optJSONArray("tracks") ?: return@onSuccess
                                                remoteSearchTracks.clear()
                                                for (i in 0 until minOf(arr.length(), 15)) {
                                                    val t = arr.optJSONObject(i) ?: continue
                                                    val id = t.opt("id")?.toString().orEmpty()
                                                    val title = t.optString("title")
                                                    val artist = t.optString("artist")
                                                    val album = t.optString("album")
                                                    if (id.isNotBlank() && title.isNotBlank()) {
                                                        val meta = if (album.isNotBlank()) "$artist · $album" else artist
                                                        remoteSearchTracks.add(Triple(id, title, meta))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                },
                            )
                        }
                        if (sourceLabel.isNotBlank()) {
                            Text(
                                text = "已选：$sourceLabel · 曲库曲目已就绪，可直接保存",
                                color = palette.ok,
                                fontSize = DesignTokens.TypeSize.micro,
                            )
                        }
                        if (searchedOnce || searchQuery.isNotBlank()) {
                            val q = searchQuery.trim().lowercase()
                            val hits = if (AdminApiHelper.isLive(app)) {
                                remoteSearchTracks.toList()
                            } else {
                                ALARM_SAMPLE_TRACKS.filter { (_, title, meta) ->
                                    q.isEmpty() || title.lowercase().contains(q) || meta.lowercase().contains(q) || PinyinSearch.matches(title, q)
                                }
                            }
                            if (hits.isEmpty() && AdminApiHelper.isLive(app) && searchedOnce) {
                                Text("未搜到匹配的曲库曲目，请换个关键词再试", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                                hits.forEach { (tid, title, meta) ->
                                    val numericId = tid.filter(Char::isDigit).toLongOrNull() ?: 1L
                                    val currentTrackId = runCatching { JSONObject(sourceRef).optLong("track_id", -1L) }.getOrDefault(-1L)
                                    val picked = sourceKind == "track" && (currentTrackId == numericId || sourceRef == tid)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(inputShape)
                                            .background(if (picked) palette.stone.copy(alpha = 0.14f) else palette.ink.copy(alpha = 0.04f))
                                            .border(DesignTokens.Glass.borderWidth, if (picked) palette.stone else palette.lineSoft, inputShape)
                                            .clickable {
                                                val numericId = tid.filter(Char::isDigit).toLongOrNull() ?: 1L
                                                sourceKind = "track"
                                                sourceRef = JSONObject().put("track_id", numericId).toString()
                                                sourceLabel = "$title - ${meta.substringBefore(" · ")}"
                                                formError = null
                                            }
                                            .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                                            Text(meta, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                                        }
                                        AlarmPillBadge(text = "曲库", tone = "ok")
                                    }
                                }
                            }
                        }
                    }
                }

                // 6. 结束方式 + 次数/时长 + 响铃音量
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                    Text("结束方式", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    val endLabels = ALARM_END_OPTIONS.map { it.second }
                    val curEndLabel = ALARM_END_OPTIONS.firstOrNull { it.first == endMode }?.second ?: endLabels.first()
                    SettingPickButton(
                        selected = curEndLabel,
                        options = endLabels,
                        onSelect = { picked ->
                            val key = ALARM_END_OPTIONS.firstOrNull { it.second == picked }?.first ?: "once"
                            endMode = key
                            endValueText = when (key) {
                                "duration" -> "10"
                                "repeat_count" -> "3"
                                else -> "1"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (endMode != "once") {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                        Text(
                            text = if (endMode == "repeat_count") "循环次数（1–20）" else "最长分钟数（1–60）",
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = DesignTokens.Layout.chipHeightDp)
                                .clip(inputShape)
                                .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.055f))
                                .border(DesignTokens.Glass.borderWidth, palette.line, inputShape)
                                .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            BasicTextField(
                                value = endValueText,
                                onValueChange = { endValueText = it.filter(Char::isDigit).take(2) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                                cursorBrush = SolidColor(palette.stone),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                    Text("响铃音量（0 表示沿用音箱当前音量）", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = DesignTokens.Layout.chipHeightDp)
                            .clip(inputShape)
                            .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.055f))
                            .border(DesignTokens.Glass.borderWidth, palette.line, inputShape)
                            .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BasicTextField(
                            value = volumeText,
                            onValueChange = { volumeText = it.filter(Char::isDigit).take(3) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                            cursorBrush = SolidColor(palette.stone),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                // 7. 4 个高级开关卡片（Alarms.tsx:781-800）
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    AlarmSwitchCard(
                        title = "响铃后恢复原音量",
                        subtitle = "停止后还回原来的音量",
                        checked = restoreVolume,
                        onCheckedChange = { restoreVolume = it },
                    )
                    AlarmSwitchCard(
                        title = "拉取失败时兜底",
                        subtitle = "回退曲库随机或提示音",
                        checked = fallbackTone,
                        onCheckedChange = { fallbackTone = it },
                    )
                    AlarmSwitchCard(
                        title = "正在播放时跳过",
                        subtitle = "音箱在播歌时不打断",
                        checked = skipIfPlaying,
                        onCheckedChange = { skipIfPlaying = it },
                    )
                    if (sourceKind == "favorites" || sourceKind == "list" || sourceKind == "chart") {
                        AlarmSwitchCard(
                            title = "随机挑一首",
                            subtitle = "每次响铃换不同的歌",
                            checked = shuffle,
                            onCheckedChange = { shuffle = it },
                        )
                    }
                }

                if (!formError.isNullOrBlank()) {
                    Text(formError!!, color = palette.heart, fontSize = DesignTokens.TypeSize.caption)
                }
                if (AdminApiHelper.isLive(app) && sourceRef.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        SpeakerSquareBtn(
                            text = if (prepareBusy) "检查中…" else "检查音源可用性",
                            primary = false,
                            small = true,
                            onClick = {
                                if (!prepareBusy) {
                                    prepareBusy = true
                                    prepareNote = null
                                    editorScope.launch {
                                        val req = JSONObject()
                                            .put("source_kind", sourceKind)
                                            .put("source_ref", sourceRef)
                                        AdminApiHelper.requestJson(app, "POST", "/api/alarms/prepare", req)
                                            .onSuccess { obj ->
                                                val ok = obj.optBoolean("ok", true)
                                                val detail = obj.optString("detail").ifBlank { if (ok) "音源就绪，可直接保存" else "音源暂不可用" }
                                                prepareNote = ok to detail
                                            }
                                            .onFailure { err ->
                                                prepareNote = false to (err.message ?: "音源预检失败")
                                            }
                                        prepareBusy = false
                                    }
                                }
                            },
                        )
                        prepareNote?.let { (ok, msg) ->
                            Text(
                                text = msg,
                                color = if (ok) palette.ok else palette.bad,
                                fontSize = DesignTokens.TypeSize.micro,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // 8. 底部操作栏（删除 / 取消 / 创建闹钟）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Glass.borderWidth * 0.7f)
                        .background(palette.line),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = DesignTokens.Layout.trackCoverRadiusDp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (!isNew) {
                        SpeakerSquareBtn(
                            text = "删除",
                            primary = false,
                            small = true,
                            danger = true,
                            onClick = { onDelete(initial.id) },
                        )
                    } else {
                        Spacer(Modifier.width(DesignTokens.Layout.dockCapsulePaddingDp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                        SpeakerSquareBtn(text = "取消", primary = false, small = true, quiet = true, onClick = onDismiss)
                        SpeakerSquareBtn(
                            text = if (isNew) "创建闹钟" else "保存修改",
                            primary = true,
                            small = true,
                            onClick = {
                                val cleanName = name.trim()
                                if (cleanName.isEmpty()) {
                                    formError = "请填写闹钟名称"
                                    return@SpeakerSquareBtn
                                }
                                if (repeatKind == "weekdays" && weekdaysMask <= 0) {
                                    formError = "请至少选择一个响铃星期"
                                    return@SpeakerSquareBtn
                                }
                                if (sourceTab == "single" && sourceRef.isBlank()) {
                                    formError = "请先搜索并选定一首单曲"
                                    return@SpeakerSquareBtn
                                }
                                val targetSpk = speakers.firstOrNull { it.id == deviceId } ?: speakers.firstOrNull()
                                if (targetSpk == null) {
                                    formError = "请选择目标音箱"
                                    return@SpeakerSquareBtn
                                }
                                val maxEnd = if (endMode == "repeat_count") 20 else 60
                                val parsedEnd = (endValueText.toIntOrNull() ?: 1).coerceIn(1, maxEnd)
                                val parsedVol = (volumeText.toIntOrNull() ?: 0).coerceIn(0, 100)
                                val normalizedRef = if (sourceRef.trim().startsWith("{")) sourceRef else "{}"
                                onSave(
                                    initial.copy(
                                        name = cleanName.take(32),
                                        deviceId = targetSpk.id,
                                        deviceName = targetSpk.name,
                                        hour = hour,
                                        minute = minute,
                                        repeatKind = repeatKind,
                                        weekdaysMask = weekdaysMask,
                                        sourceKind = sourceKind,
                                        sourceRef = normalizedRef,
                                        sourceLabel = sourceLabel.ifBlank { "我的收藏" },
                                        shuffle = shuffle,
                                        endMode = endMode,
                                        endValue = parsedEnd,
                                        volume = parsedVol,
                                        restoreVolume = restoreVolume,
                                        conflictMode = if (skipIfPlaying) "skip" else "interrupt",
                                        fallbackTone = fallbackTone,
                                    )
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AlarmSwitchCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.ink.copy(alpha = if (palette.isDark) 0.06f else 0.045f))
            .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp, vertical = DesignTokens.Layout.trackCoverRadiusDp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
            Text(subtitle, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
        }
        Spacer(Modifier.width(DesignTokens.Layout.trackCoverRadiusDp))
        TfSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

/**
 * 1:1 复刻 `web/src/components/Speaker.tsx:200-218` 的音箱设置抽屉。
 */
@Composable
private fun SpeakerSettingsDialog(
    speaker: SpeakerDeviceState,
    busy: Boolean = false,
    errorText: String? = null,
    onDismiss: () -> Unit,
    onPatchField: (field: String, value: Any, optimistic: SpeakerDeviceState) -> Unit,
    onOpenAI: () -> Unit,
    onTakeoverTest: (speakerId: String, source: String, onDone: (Pair<Boolean, String>) -> Unit) -> Unit = { _, _, done -> done(true to "已发送接管测试指令") },
) {
    val palette = LocalPalette.current
    var coverDraft by remember(speaker.id, speaker.coverAudioId) { mutableStateOf(speaker.coverAudioId) }
    var coverMsg by remember { mutableStateOf<String?>(null) }
    var testNotice by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testSource by remember { mutableStateOf("tone") } // "tone" | "library"

    val modeLabelMap = mapOf("off" to "不接入", "observe" to "观察", "takeover" to "接管")
    val modeHintMap = mapOf(
        "off" to "不读对话记录，也不插手这台音箱。",
        "observe" to "只记下听到的点歌，不替小爱放歌。",
        "takeover" to "听到点歌后压住小爱，改从你的曲库和音源放歌。",
    )
    val hushOptions = buildList {
        add("normal" to "普通")
        if (speaker.canHush) add("strong" to "加强")
        add("wait" to "等小爱说完")
    }
    val hushSays = mapOf(
        "normal" to "音量调到零并打断，出歌最快",
        "strong" to "再加一道米家静音和暂停，适合压不住的型号",
        "wait" to "一直静音，估计小爱说完了再放歌，出歌慢一些",
    )
    val inputShape = RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp + DesignTokens.Layout.dockCapsulePaddingDp / 2)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        GlassBottomSheet(
            visible = true,
            title = speaker.name,
            subtitle = "${speaker.modelSubtitle}${if (speaker.mode != "off") " · 正在听，启动后听到 ${speaker.recordedCount} 次点歌" else ""}",
            onDismiss = onDismiss,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
            ) {
                if (!errorText.isNullOrBlank()) {
                    Text(errorText, color = palette.bad, fontSize = DesignTokens.TypeSize.caption)
                }
                if (speaker.notes.isNotBlank()) {
                    Text(speaker.notes, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                }

                // 模式切换（对齐 Speaker.tsx: 不接入 / 观察 / 接管）
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    val modeOptions = if (speaker.takeoverAllowed) listOf("不接入", "观察", "接管") else listOf("不接入", "观察")
                    SegmentedRow(
                        options = modeOptions,
                        selected = modeLabelMap[speaker.mode] ?: "不接入",
                        onSelect = { picked ->
                            if (busy) return@SegmentedRow
                            val key = modeLabelMap.entries.firstOrNull { it.value == picked }?.key ?: "off"
                            onPatchField("mode", key, speaker.copy(mode = key))
                        },
                    )
                    Text(
                        text = modeHintMap[speaker.mode].orEmpty() + if (!speaker.takeoverAllowed) "（这台音箱尚未开放接管，需在 config.yaml 的 takeover_speakers 中放行）" else "",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                }

                // 压住小爱的回答
                if (speaker.mode == "takeover") {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                        Text("压住小爱的回答", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                        SettingPickButton(
                            selected = hushOptions.firstOrNull { it.first == speaker.hush }?.second ?: "普通",
                            options = hushOptions.map { it.second },
                            onSelect = { picked ->
                                if (busy) return@SettingPickButton
                                val key = hushOptions.firstOrNull { it.second == picked }?.first ?: "normal"
                                onPatchField("hush", key, speaker.copy(hush = key))
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(hushSays[speaker.hush].orEmpty(), color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                    }
                }

                // 无损转 MP3
                if (speaker.mode != "off" && speaker.canMp3) {
                    AlarmSwitchCard(
                        title = "无损转 MP3",
                        subtitle = if (speaker.mp3) {
                            "无损歌先转成 320k MP3 再放（曲库服务器的歌由服务器自己转），转不成就放原文件"
                        } else {
                            "音箱放无损不出声时打开"
                        },
                        checked = speaker.mp3,
                        onCheckedChange = { next ->
                            if (!busy) onPatchField("mp3", next, speaker.copy(mp3 = next))
                        },
                    )
                }

                // 带屏默认封面（可选）（Speaker.tsx:104-145）
                if (speaker.mode != "off" && speaker.usesMusicApi) {
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                        Text("带屏默认封面（可选）", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = DesignTokens.Layout.sheetHandleWidthDp)
                                    .clip(inputShape)
                                    .background(palette.ink.copy(alpha = if (palette.isDark) 0.08f else 0.055f))
                                    .border(DesignTokens.Glass.borderWidth, palette.line, inputShape)
                                    .padding(horizontal = DesignTokens.Layout.playerCoverRadiusDp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (coverDraft.isEmpty()) {
                                    Text("留空使用默认编号", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                                }
                                BasicTextField(
                                    value = coverDraft,
                                    onValueChange = { coverDraft = it.filter(Char::isDigit).take(32) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.body),
                                    cursorBrush = SolidColor(palette.stone),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            SpeakerSquareBtn(
                                text = "保存",
                                primary = false,
                                small = true,
                                enabled = !busy && coverDraft != speaker.coverAudioId,
                                onClick = {
                                    onPatchField("cover_audio_id", coverDraft, speaker.copy(coverAudioId = coverDraft))
                                    coverMsg = if (coverDraft.isNotBlank()) "已保存，下一首生效" else "已恢复默认封面"
                                },
                            )
                            if (speaker.coverAudioId.isNotBlank()) {
                                SpeakerSquareBtn(
                                    text = "恢复默认",
                                    primary = false,
                                    small = true,
                                    quiet = true,
                                    enabled = !busy,
                                    onClick = {
                                        coverDraft = ""
                                        onPatchField("cover_audio_id", "", speaker.copy(coverAudioId = ""))
                                        coverMsg = "已恢复默认封面"
                                    },
                                )
                            }
                        }
                        Text(
                            text = "填一个不常用的纯数字小米曲库 audio_id 可更换带屏默认背景，不影响接管判定。",
                            color = palette.ink3,
                            fontSize = DesignTokens.TypeSize.micro,
                        )
                        if (!coverMsg.isNullOrBlank()) {
                            Text(coverMsg!!, color = palette.ok, fontSize = DesignTokens.TypeSize.micro)
                        }
                    }
                }

                // 测试接管音源选择（tone 提示音 / library 曲库随机）+ AI 问答入口
                if (speaker.mode != "off") {
                    SegmentedRow(
                        options = listOf("提示音", "曲库随机"),
                        selected = if (testSource == "tone") "提示音" else "曲库随机",
                        onSelect = { testSource = if (it == "提示音") "tone" else "library" },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    SpeakerSquareBtn(
                        text = "配置这台音箱的 AI 问答",
                        primary = false,
                        small = true,
                        onClick = onOpenAI,
                    )
                    if (speaker.mode != "off") {
                        SpeakerSquareBtn(
                            text = "测试接管",
                            primary = false,
                            small = true,
                            enabled = !busy,
                            onClick = { onTakeoverTest(speaker.id, testSource) { res -> testNotice = res } },
                        )
                    }
                }
                testNotice?.let { (ok, msg) ->
                    Text(msg, color = if (ok) palette.ok else palette.bad, fontSize = DesignTokens.TypeSize.caption)
                }
            }
        }
    }
}
