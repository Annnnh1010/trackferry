package com.trackferry.nativeapp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.trackferry.nativeapp.R
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.GlassBottomSheet
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.SvgPathIcon
import com.trackferry.nativeapp.design.TfSwitch
import kotlinx.coroutines.Dispatchers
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

private data class AiPreset(
    val id: String,
    val title: String,
    val kind: String,
    val url: String,
    val model: String = "",
    val voice: String = "",
    val note: String = "",
)

private data class AiPromptPreset(
    val name: String,
    val note: String,
    val identity: String,
    val text: String,
)

private data class AiDeviceTarget(
    val id: String,
    val continuous: Boolean = false,
)

private data class AiChatCfg(
    val kind: String = "responses",
    val url: String = "https://api.openai.com/v1",
    val model: String = "",
    val key: String = "",
    val hasKey: Boolean = false,
)

private data class AiSpeechCfg(
    val kind: String = "xiaoai",
    val url: String = "",
    val model: String = "",
    val voice: String = "",
    val style: String = "",
    val key: String = "",
    val hasKey: Boolean = false,
)

private data class AiModeConfigState(
    val enabled: Boolean = false,
    val phrase: String = "超级变化形态",
    val identity: String = "你是 TrackFerry 的家庭语音助手。",
    val prompt: String = "先给结论，再用一两句自然口语解释。用用户提问时的语言，避免每轮都打招呼。",
    val waitCue: Boolean = true,
    val musicSkill: Boolean = true,
    val chat: AiChatCfg = AiChatCfg(),
    val speech: AiSpeechCfg = AiSpeechCfg(),
    val fallback: String = "",
    val devices: List<AiDeviceTarget> = emptyList(),
)

private data class AiTurnSummary(
    val id: Int,
    val turn: Int,
    val atMs: Long,
    val title: String,
    val stage: String,
    val elapsedMs: Int,
    val question: String = "",
    val answer: String = "",
    val modelLabel: String = "",
    val speechText: String = "",
    val events: List<Triple<Int, String, String>> = emptyList(),
)

private data class AiSessionGroup(
    val id: Int,
    val atMs: Long,
    val deviceId: String,
    val title: String,
    val active: Boolean,
    val turns: List<AiTurnSummary>,
)

private val AI_MODEL_PRESETS = listOf(
    AiPreset("openai", "OpenAI", "responses", "https://api.openai.com/v1"),
    AiPreset("claude", "Claude", "claude", "https://api.anthropic.com/v1"),
    AiPreset("gemini", "Gemini", "gemini", "https://generativelanguage.googleapis.com/v1beta"),
    AiPreset("mimo", "小米 MiMo", "mimo-chat", "https://api.xiaomimimo.com/v1"),
    AiPreset("deepseek", "DeepSeek", "chat", "https://api.deepseek.com/v1"),
    AiPreset("qwen", "通义千问", "chat", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
    AiPreset("doubao", "豆包", "chat", "https://ark.cn-beijing.volces.com/api/v3"),
    AiPreset("kimi", "Kimi", "chat", "https://api.moonshot.cn/v1"),
    AiPreset("zhipu", "智谱", "chat", "https://open.bigmodel.cn/api/paas/v4"),
    AiPreset("minimax", "MiniMax", "chat", "https://api.minimaxi.com/v1"),
    AiPreset("openrouter", "OpenRouter", "chat", "https://openrouter.ai/api/v1"),
    AiPreset("ollama", "Ollama", "ollama", "http://127.0.0.1:11434"),
    AiPreset("lmstudio", "LM Studio", "chat", "http://127.0.0.1:1234/v1"),
    AiPreset("vllm", "vLLM", "chat", "http://127.0.0.1:8000/v1"),
    AiPreset("custom", "自定义", "chat", ""),
)

private val AI_VOICE_PRESETS = listOf(
    AiPreset("xiaoai", "小爱原声", "xiaoai", "", note = "沿用音箱的声音"),
    AiPreset("mimo", "小米 MiMo", "mimo", "https://api.xiaomimimo.com/v1", model = "mimo-v2.5-tts", voice = "mimo_default", note = "预置音色与语气控制"),
    AiPreset("openai", "OpenAI", "speech", "https://api.openai.com/v1", model = "gpt-4o-mini-tts", voice = "alloy"),
    AiPreset("azure", "Azure Speech", "azure", "", voice = "zh-CN-XiaoxiaoNeural"),
    AiPreset("doubao", "豆包语音", "volc", "https://voice.cn-beijing.volces.com/api/v3", model = "doubao-seed-tts-3.0", voice = "multi_female_tuanzi_v3_uranus_bigtts"),
    AiPreset("minimax", "MiniMax", "minimax", "https://api.minimaxi.com/v1", model = "speech-2.8-turbo", voice = "Chinese (Mandarin)_Warm_Girl"),
    AiPreset("custom", "兼容语音服务", "speech", "", note = "OpenAI Audio 兼容接口"),
)

private val AI_PROTOCOLS = listOf(
    "chat" to "Chat Completions",
    "responses" to "Responses",
    "claude" to "Anthropic Messages",
    "gemini" to "Gemini API",
    "ollama" to "Ollama API",
    "mimo-chat" to "MiMo API",
)

private val AI_PROMPTS = listOf(
    AiPromptPreset("自然简洁", "日常问答", "你是 TrackFerry 的家庭语音助手。", "先给结论，再用一两句自然口语解释。用用户提问时的语言，避免每轮都打招呼。"),
    AiPromptPreset("音乐向导", "歌曲与唱片", "你是一位亲切、懂唱片的音乐向导。", "聊音乐时优先给出值得听的线索，解释术语时用简单的听感举例。人名和歌名不确定时直接说明。"),
    AiPromptPreset("耐心讲解", "复杂问题", "你是一位愿意把复杂事情讲清楚的老师。", "用日常语言解释问题，先给一条主线，再举一个小例子。保留关键细节，每次回答三到五句。"),
    AiPromptPreset("一句就好", "快速答复", "你是说话直接、干净利落的语音助手。", "先用一句中文给出最直接的答案。只有提问者明确要求展开时，再多解释两三句。"),
)

private val AI_MIMO_VOICES = listOf(
    "mimo_default" to "MiMo 默认",
    "冰糖" to "冰糖 · 中文女声",
    "茉莉" to "茉莉 · 中文女声",
    "苏打" to "苏打 · 中文男声",
    "白桦" to "白桦 · 中文男声",
    "Mia" to "Mia · 英文女声",
    "Chloe" to "Chloe · 英文女声",
    "Milo" to "Milo · 英文男声",
    "Dean" to "Dean · 英文男声",
)

private val AI_SECTIONS = listOf(
    "model" to "回答模型",
    "prompt" to "说话方式",
    "voice" to "播报声音",
    "music" to "找歌与点歌",
    "devices" to "启用音箱",
    "history" to "运行记录",
)

private suspend fun aiRequestJson(
    app: TrackFerryApp?,
    method: String,
    subPath: String,
    body: JSONObject? = null,
): Result<JSONObject> = com.trackferry.nativeapp.network.AdminApiHelper.requestJson(
    app = app,
    method = method,
    path = "/api/ai-mode$subPath",
    body = body,
)

private fun sandboxAiSessions(devices: List<SpeakerDeviceState>): List<AiSessionGroup> {
    val now = System.currentTimeMillis()
    val spkId = devices.firstOrNull()?.id ?: "spk-1"
    return listOf(
        AiSessionGroup(
            id = 101,
            atMs = now - 18 * 60_000L,
            deviceId = spkId,
            title = "为什么黑胶唱片会有底噪？",
            active = false,
            turns = listOf(
                AiTurnSummary(
                    id = 1001,
                    turn = 0,
                    atMs = now - 18 * 60_000L,
                    title = "进入 AI 模式",
                    stage = "已进入",
                    elapsedMs = 310,
                    events = listOf(Triple(0, "识别口令", "进入 AI 模式"), Triple(310, "音箱播报", "我在听，请说")),
                ),
                AiTurnSummary(
                    id = 1002,
                    turn = 1,
                    atMs = now - 17 * 60_000L,
                    title = "为什么黑胶唱片会有底噪？",
                    stage = "已播报",
                    elapsedMs = 1840,
                    question = "为什么黑胶唱片会有底噪？",
                    answer = "黑胶靠唱针摩擦沟槽发声，灰尘、静电和微小的物理磨损都会被放大成温和的沙沙声。",
                    modelLabel = "gpt-4o-mini · Responses · 1.24 秒",
                    speechText = "黑胶靠唱针摩擦沟槽发声，灰尘、静电和微小的物理磨损都会被放大成温和的沙沙声。",
                    events = listOf(
                        Triple(0, "语音识别", "收到提问"),
                        Triple(1240, "模型回复", "完成生成（42 字）"),
                        Triple(1840, "音箱播报", "小爱原声播报完成"),
                    ),
                ),
            ),
        ),
        AiSessionGroup(
            id = 102,
            atMs = now - 3 * 3600_000L,
            deviceId = devices.getOrNull(1)?.id ?: spkId,
            title = "放一首适合雨天听的民谣",
            active = false,
            turns = listOf(
                AiTurnSummary(
                    id = 1003,
                    turn = 1,
                    atMs = now - 3 * 3600_000L,
                    title = "放一首适合雨天听的民谣",
                    stage = "已点歌",
                    elapsedMs = 2150,
                    question = "放一首适合雨天听的民谣",
                    answer = "为你找到《渡口晴夜》，已在客厅小爱开始播放。",
                    modelLabel = "deepseek-chat · Chat Completions · 1.52 秒 · 调用了找歌工具",
                    speechText = "为你找到《渡口晴夜》，已在客厅小爱开始播放。",
                    events = listOf(
                        Triple(0, "语音识别", "收到点歌线索"),
                        Triple(1520, "曲库查询", "命中曲库《渡口晴夜》"),
                        Triple(2150, "推送播放", "已送达目标音箱"),
                    ),
                ),
            ),
        ),
    )
}

private fun formatAiTime(ms: Long): String = runCatching {
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date(ms))
}.getOrDefault("")

private fun formatAiMs(n: Int): String = if (n < 1000) "$n ms" else String.format(Locale.US, "%.2f 秒", n / 1000.0)

/**
 * 音箱页底部 AI 问答入口横幅卡片（1:1 复刻 AIMode.tsx:174-179 + ai-mode.css:10-17 & 107-110）。
 */
@Composable
internal fun AiModeEntryCard(
    enabled: Boolean,
    enabledCount: Int,
    phrase: String,
    onConfigure: () -> Unit,
) {
    val palette = LocalPalette.current
    val waveHeights = listOf(0.28f, 0.54f, 0.88f, 0.50f, 1.00f, 0.66f, 0.38f)
    val waveBrush = Brush.verticalGradient(
        0.0f to palette.teal,
        0.52f to palette.ink3,
        1.0f to palette.peach,
    )
    val waveBoxShape = RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp)
    val entryBtnShape = RoundedCornerShape(DesignTokens.Layout.chipRadiusDp)
    LiquidGlassSurface(
        shape = RoundedCornerShape(DesignTokens.Layout.controlSecondaryIconDp),
        elevation = DesignTokens.Layout.dockCapsulePaddingDp * 0,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DesignTokens.Layout.gutterDp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                // 42×42 圆角描边声波盒（.ai-wave）
                Row(
                    modifier = Modifier
                        .size(DesignTokens.Layout.chipHeightDp)
                        .clip(waveBoxShape)
                        .background(palette.ink.copy(alpha = 0.045f))
                        .border(DesignTokens.Glass.borderWidth, palette.teal.copy(alpha = 0.24f), waveBoxShape),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2, Alignment.CenterHorizontally),
                ) {
                    waveHeights.forEach { frac ->
                        Box(
                            modifier = Modifier
                                .width(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                .height(DesignTokens.Layout.controlSecondaryIconDp * frac)
                                .clip(CircleShape)
                                .background(waveBrush),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Text("AI 问答", color = palette.inkBright, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "实验性",
                            color = palette.stone,
                            fontSize = DesignTokens.TypeSize.micro,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(CircleShape)
                                .border(DesignTokens.Glass.borderWidth, palette.stone.copy(alpha = 0.40f), CircleShape)
                                .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp / 2),
                        )
                    }
                    Text(
                        text = if (enabled) "$enabledCount 台音箱已启用 · $phrase" else "在小爱音箱上问大模型，用选好的声音播报。",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DesignTokens.Layout.chipHeightDp)
                    .clip(entryBtnShape)
                    .background(palette.teal.copy(alpha = 0.10f))
                    .border(DesignTokens.Glass.borderWidth, palette.teal.copy(alpha = 0.24f), entryBtnShape)
                    .clickable(onClick = onConfigure),
                contentAlignment = Alignment.Center,
            ) {
                Text("配置 AI 问答", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
            }
        }
    }
}

/**
 * 15 家大模型与 7 家语音厂商的原版彩色 Logo（对齐 AIMode.tsx Logo + ai-mode.css:36-38）。
 */
@Composable
private fun AiVendorLogo(id: String) {
    val palette = LocalPalette.current
    val logoRes = when (id) {
        "openai" -> R.drawable.ai_openai
        "claude" -> R.drawable.ai_claude
        "gemini" -> R.drawable.ai_gemini
        "mimo" -> R.drawable.ai_mimo
        "deepseek" -> R.drawable.ai_deepseek
        "qwen" -> R.drawable.ai_qwen
        "doubao" -> R.drawable.ai_doubao
        "kimi" -> R.drawable.ai_kimi
        "zhipu" -> R.drawable.ai_zhipu
        "minimax" -> R.drawable.ai_minimax
        "openrouter" -> R.drawable.ai_openrouter
        "ollama" -> R.drawable.ai_ollama
        "lmstudio" -> R.drawable.ai_lmstudio
        "vllm" -> R.drawable.ai_vllm
        "azure" -> R.drawable.ai_azure
        "xiaoai" -> R.drawable.src_xiaoai
        else -> null
    }
    val needsLightPlate = id in setOf("openai", "ollama", "openrouter", "lmstudio", "mimo")
    val logoShape = RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp)
    Box(
        modifier = Modifier
            .size(DesignTokens.Layout.controlSecondaryIconDp)
            .clip(logoShape)
            .then(
                if (needsLightPlate) {
                    Modifier
                        .background(Color.White.copy(alpha = 0.88f))
                        .background(palette.teal.copy(alpha = 0.06f))
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (logoRes != null) {
            Image(
                painter = painterResource(id = logoRes),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(DesignTokens.Layout.gutterDp + DesignTokens.Layout.dockCapsulePaddingDp / 2)
                    .clip(logoShape),
            )
        } else {
            SvgPathIcon(
                pathData = "M7 6h10v12H7zM3 9h4m10 0h4M3 15h4m10 0h4M9 2v4m6-4v4M9 18v4m6-4v4",
                tint = palette.ink2,
                size = DesignTokens.Layout.gutterDp,
            )
        }
    }
}

/**
 * 2 列等宽带彩色 Logo 的厂商卡片网格（1:1 对齐 ai-mode.css:32-38 & 120-121）。
 */
@Composable
private fun AiVendorGrid(
    presets: List<AiPreset>,
    currentId: String,
    onSelect: (AiPreset) -> Unit,
) {
    val palette = LocalPalette.current
    val cardShape = RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp)
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
        presets.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
            ) {
                rowItems.forEach { p ->
                    val selected = currentId == p.id
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = DesignTokens.Layout.chipHeightDp)
                            .clip(cardShape)
                            .background(palette.teal.copy(alpha = if (selected) 0.13f else 0.05f))
                            .border(
                                DesignTokens.Glass.borderWidth,
                                palette.teal.copy(alpha = if (selected) 0.56f else 0.16f),
                                cardShape,
                            )
                            .clickable { onSelect(p) }
                            .padding(
                                horizontal = DesignTokens.Layout.playerCoverRadiusDp,
                                vertical = DesignTokens.Layout.trackCoverRadiusDp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                    ) {
                        AiVendorLogo(p.id)
                        Text(
                            text = p.title,
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (rowItems.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * 完整 AI 问答配置 + 运行记录抽屉（1:1 复刻 web/src/pages/AIMode.tsx + AIHistory.tsx + ai-mode.css）。
 */
@Composable
internal fun AiModeConfigSheet(
    speakers: List<SpeakerDeviceState>,
    initialSpeakerId: String = "",
    onDismiss: () -> Unit,
    onSaved: (enabled: Boolean, enabledCount: Int, phrase: String) -> Unit,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val app = context.applicationContext as? TrackFerryApp
    val scope = rememberCoroutineScope()

    var tab by remember(initialSpeakerId) { mutableStateOf(if (initialSpeakerId.isNotBlank()) "devices" else "model") }
    var draft by remember {
        mutableStateOf(
            AiModeConfigState(
                devices = speakers.firstOrNull { it.mode != "off" && it.inAccount }?.let { listOf(AiDeviceTarget(it.id, false)) } ?: emptyList(),
            ),
        )
    }
    var savedSnapshot by remember { mutableStateOf(draft) }
    val isDirty = draft != savedSnapshot
    var chatId by remember { mutableStateOf("openai") }
    var voiceId by remember { mutableStateOf("xiaoai") }
    var modelOptions by remember { mutableStateOf<List<String>>(emptyList()) }
    var testText by remember { mutableStateOf("为什么黑胶唱片会有底噪？") }
    var testAnswer by remember { mutableStateOf<Pair<Double, String>?>(null) }
    var sampleText by remember { mutableStateOf("晚上好。想听一张唱片，还是聊一聊今天听到的新歌？") }
    var previewDeviceId by remember(initialSpeakerId) {
        mutableStateOf(initialSpeakerId.ifBlank { speakers.firstOrNull { it.isOnline }?.id ?: speakers.firstOrNull()?.id.orEmpty() })
    }
    var musicText by remember { mutableStateOf("帮我找一首歌，孙燕姿唱的，歌名好像有个「见」字。") }
    var musicResult by remember { mutableStateOf<String?>(null) }
    var busyLabel by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var streamReady by remember { mutableStateOf(true) }
    val previewPlayer = remember { mutableStateOf<android.media.MediaPlayer?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            runCatching { previewPlayer.value?.stop() }
            runCatching { previewPlayer.value?.release() }
            previewPlayer.value = null
        }
    }

    // 运行记录状态（AIHistory.tsx，支持 anchor 分页）
    var sessions by remember { mutableStateOf(if (com.trackferry.nativeapp.network.AdminApiHelper.isLive(app)) emptyList() else sandboxAiSessions(speakers)) }
    var historyPage by remember { mutableStateOf(1) }
    var historyAnchor by remember { mutableStateOf(0L) }
    var historyHasMore by remember { mutableStateOf(false) }
    var historyPaging by remember { mutableStateOf(false) }
    var expandedSessionId by remember { mutableStateOf<Int?>(null) }
    var expandedTurnId by remember { mutableStateOf<Int?>(null) }
    val turnDetails = remember { androidx.compose.runtime.mutableStateMapOf<Int, AiTurnSummary>() }

    fun truncateUtf8Bytes(raw: String, maxBytes: Int): String {
        val bytes = raw.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return raw
        val sb = StringBuilder()
        var used = 0
        for (ch in raw) {
            val need = ch.toString().toByteArray(Charsets.UTF_8).size
            if (used + need > maxBytes) break
            sb.append(ch)
            used += need
        }
        return sb.toString()
    }

    fun chatJson(c: AiChatCfg): JSONObject = JSONObject()
        .put("kind", c.kind)
        .put("url", c.url.trim())
        .put("model", c.model.trim())
        .put("key", c.key)
        .put("has_key", c.hasKey)

    fun speechJson(s: AiSpeechCfg): JSONObject = JSONObject()
        .put("kind", s.kind)
        .put("url", s.url.trim())
        .put("model", s.model.trim())
        .put("voice", s.voice.trim())
        .put("style", s.style.trim())
        .put("key", s.key)
        .put("has_key", s.hasKey)

    fun parseAiHistory(arr: JSONArray): List<AiSessionGroup> = buildList {
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val tArr = g.optJSONArray("turns") ?: JSONArray()
            val turns = buildList {
                for (j in 0 until tArr.length()) {
                    val t = tArr.optJSONObject(j) ?: continue
                    add(
                        AiTurnSummary(
                            id = t.optInt("id"),
                            turn = t.optInt("turn"),
                            atMs = t.optLong("at"),
                            title = t.optString("title"),
                            stage = t.optString("stage"),
                            elapsedMs = t.optInt("elapsed_ms"),
                        ),
                    )
                }
            }
            add(
                AiSessionGroup(
                    id = g.optInt("id"),
                    atMs = g.optLong("at"),
                    deviceId = g.optString("device"),
                    title = g.optString("title"),
                    active = g.optBoolean("active"),
                    turns = turns,
                ),
            )
        }
    }

    LaunchedEffect(Unit) {
        val res = aiRequestJson(app, "GET", "")
        res.getOrNull()?.let { root ->
            if (root.has("stream_ready")) {
                streamReady = root.optBoolean("stream_ready", true)
            }
        }
        res.getOrNull()?.optJSONObject("config")?.let { c ->
            val chat = c.optJSONObject("chat")
            val speech = c.optJSONObject("speech")
            val devs = c.optJSONArray("devices")
            val targets = buildList {
                if (devs != null) {
                    for (i in 0 until devs.length()) {
                        val o = devs.optJSONObject(i) ?: continue
                        add(AiDeviceTarget(o.optString("id"), o.optBoolean("continuous", false)))
                    }
                }
            }
            val loaded = AiModeConfigState(
                enabled = c.optBoolean("enabled", false),
                phrase = c.optString("phrase", "超级变化形态").ifBlank { "超级变化形态" },
                identity = c.optString("identity", draft.identity),
                prompt = c.optString("prompt", draft.prompt),
                waitCue = c.optBoolean("wait_cue", true),
                musicSkill = c.optBoolean("music_skill", true),
                chat = AiChatCfg(
                    kind = chat?.optString("kind", "responses") ?: "responses",
                    url = chat?.optString("url", "") ?: "",
                    model = chat?.optString("model", "") ?: "",
                    hasKey = chat?.optBoolean("has_key", false) ?: false,
                ),
                speech = AiSpeechCfg(
                    kind = speech?.optString("kind", "xiaoai") ?: "xiaoai",
                    url = speech?.optString("url", "") ?: "",
                    model = speech?.optString("model", "") ?: "",
                    voice = speech?.optString("voice", "") ?: "",
                    style = speech?.optString("style", "") ?: "",
                    hasKey = speech?.optBoolean("has_key", false) ?: false,
                ),
                fallback = c.optString("fallback", ""),
                devices = targets,
            )
            draft = loaded
            savedSnapshot = loaded
            chatId = if (loaded.chat.kind == "mimo-chat") "mimo" else AI_MODEL_PRESETS.firstOrNull { it.url == loaded.chat.url && it.id != "custom" }?.id ?: "custom"
            voiceId = when {
                loaded.speech.kind == "xiaoai" -> "xiaoai"
                else -> AI_VOICE_PRESETS.firstOrNull { it.kind == loaded.speech.kind && (it.url.isEmpty() || it.url == loaded.speech.url) && it.id != "custom" }?.id ?: "custom"
            }
        }
    }

    // 切换到运行记录分页时自动加载并每 3.5 秒刷新第一页（保留已翻页更早会话）
    LaunchedEffect(tab, app) {
        if (tab != "history" || !com.trackferry.nativeapp.network.AdminApiHelper.isLive(app)) return@LaunchedEffect
        while (true) {
            val res = aiRequestJson(app, "GET", "/history?page=1&anchor=0")
            res.getOrNull()?.let { obj ->
                obj.optJSONArray("items")?.let { arr ->
                    val page1 = parseAiHistory(arr)
                    if (historyPage <= 1) {
                        sessions = page1
                    } else {
                        val page1Ids = page1.map { it.id }.toSet()
                        sessions = page1 + sessions.filterNot { it.id in page1Ids }
                    }
                }
                if (historyPage <= 1) {
                    val anc = obj.optLong("anchor", 0L)
                    if (anc > 0L) historyAnchor = anc
                    historyHasMore = obj.optBoolean("has_more", obj.optBoolean("more", false))
                }
            }
            kotlinx.coroutines.delay(3500L)
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = palette.stone,
        unfocusedBorderColor = palette.line,
        focusedTextColor = palette.inkBright,
        unfocusedTextColor = palette.inkBright,
        cursorColor = palette.stone,
    )

    Dialog(
        onDismissRequest = { if (busyLabel.isEmpty()) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        GlassBottomSheet(
            visible = true,
            title = "AI 问答配置 · 实验性",
            onDismiss = { if (busyLabel.isEmpty()) onDismiss() },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                // 中间整体可滚动区域（对齐 ai-mode.css:104-137：提示框 → 3×2 网格导航 → 口令摘要栏 → 当前分页内容）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    // 1. .ai-beta-note 独立圆角描边提示框
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                            .background(palette.stone.copy(alpha = 0.08f))
                            .border(
                                DesignTokens.Glass.borderWidth,
                                palette.stone.copy(alpha = 0.22f),
                                RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp),
                            )
                            .padding(horizontal = DesignTokens.Layout.dockBottomMarginDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                    ) {
                        Text(
                            text = "实验性功能，不同音箱表现不一。出问题时附上“运行记录”反馈。",
                            color = palette.ink2,
                            fontSize = DesignTokens.TypeSize.caption,
                            lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                        )
                    }

                    // 2. .ai-sidebar nav：3 列 × 2 行网格胶囊导航（选中柔和青底青边青字，未选中纯文字）
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp)) {
                        AI_SECTIONS.chunked(3).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                            ) {
                                rowItems.forEach { (id, title) ->
                                    val active = tab == id
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(DesignTokens.Layout.chipHeightDp)
                                            .clip(CircleShape)
                                            .then(
                                                if (active) {
                                                    Modifier
                                                        .background(palette.teal.copy(alpha = 0.14f))
                                                        .border(DesignTokens.Glass.borderWidth, palette.teal.copy(alpha = 0.28f), CircleShape)
                                                } else {
                                                    Modifier
                                                },
                                            )
                                            .clickable {
                                                tab = id
                                                feedback = null
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = title,
                                            color = if (active) palette.teal else palette.ink2,
                                            fontSize = DesignTokens.TypeSize.body,
                                            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 3. .ai-cue：细线 + 进入口令 / 退出口令摘要栏 + 细线
                    Box(modifier = Modifier.fillMaxWidth().height(DesignTokens.Glass.borderWidth).background(palette.line))
                    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                        ) {
                            Text("进入口令", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                            Text(
                                text = buildAnnotatedString {
                                    withStyle(SpanStyle(color = palette.ink2)) { append("小爱同学，") }
                                    withStyle(SpanStyle(color = palette.teal, fontWeight = FontWeight.Bold)) {
                                        append(draft.phrase.ifBlank { "…" })
                                    }
                                },
                                fontSize = DesignTokens.TypeSize.caption,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                        ) {
                            Text("退出口令", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                            Text("退出 AI 模式", color = palette.teal, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Bold)
                        }
                    }
                    Box(modifier = Modifier.fillMaxWidth().height(DesignTokens.Glass.borderWidth).background(palette.line))

                    // 4. 当前分页内容（.ai-panel）
                    when (tab) {
                        "model" -> {
                            AiSectionTitle("回答模型", "选一家服务，获取可用模型。自建服务也能直接接入。")
                            AiVendorGrid(
                                presets = AI_MODEL_PRESETS,
                                currentId = chatId,
                                onSelect = { p ->
                                    chatId = p.id
                                    modelOptions = emptyList()
                                    testAnswer = null
                                    draft = draft.copy(
                                        chat = draft.chat.copy(kind = p.kind, url = p.url, model = "", key = "", hasKey = false),
                                    )
                                },
                            )
                            if (chatId == "mimo") {
                                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                    listOf(
                                        "按量付费" to "https://api.xiaomimimo.com/v1",
                                        "Token Plan" to "https://token-plan-cn.xiaomimimo.com/v1",
                                    ).forEach { (label, addr) ->
                                        PwaButton(
                                            text = label,
                                            kind = if (draft.chat.url == addr) PwaBtnKind.Primary else PwaBtnKind.Default,
                                            small = true,
                                            onClick = { draft = draft.copy(chat = draft.chat.copy(url = addr)) },
                                        )
                                    }
                                }
                            }
                            AiLabeledTextField("服务地址", draft.chat.url, "https://example.com/v1", fieldColors) {
                                draft = draft.copy(chat = draft.chat.copy(url = it))
                            }
                            AiLabeledPick(
                                title = "接口协议",
                                options = AI_PROTOCOLS.map { it.second },
                                selected = AI_PROTOCOLS.firstOrNull { it.first == draft.chat.kind }?.second ?: "Chat Completions",
                                onSelect = { label ->
                                    val k = AI_PROTOCOLS.firstOrNull { it.second == label }?.first ?: "chat"
                                    draft = draft.copy(chat = draft.chat.copy(kind = k))
                                },
                            )
                            AiLabeledTextField(
                                label = if (draft.chat.hasKey && draft.chat.key.isEmpty()) "API 密钥（已保存）" else "API 密钥",
                                value = draft.chat.key,
                                placeholder = if (draft.chat.hasKey) "留空沿用已保存的密钥" else "输入服务商 API Key",
                                colors = fieldColors,
                                password = true,
                            ) { draft = draft.copy(chat = draft.chat.copy(key = it)) }
                            if (draft.chat.hasKey && draft.chat.key.isEmpty()) {
                                PwaButton(
                                    text = "清除已保存密钥",
                                    kind = PwaBtnKind.Default,
                                    small = true,
                                    onClick = { draft = draft.copy(chat = draft.chat.copy(hasKey = false, key = "")) },
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    AiLabeledTextField("模型", draft.chat.model, "选择或手填模型 ID", fieldColors) {
                                        draft = draft.copy(chat = draft.chat.copy(model = it.take(120)))
                                    }
                                }
                                PwaButton(
                                    text = if (busyLabel == "获取模型") "获取中…" else "获取模型",
                                    kind = PwaBtnKind.Default,
                                    small = true,
                                    enabled = draft.chat.url.isNotBlank() && busyLabel.isEmpty(),
                                    onClick = {
                                        busyLabel = "获取模型"
                                        scope.launch {
                                            if (!com.trackferry.nativeapp.network.AdminApiHelper.isLive(app)) {
                                                busyLabel = ""
                                                val fallbackList = listOf("gpt-4o-mini", "deepseek-chat", "qwen-plus", "mimo-v2")
                                                modelOptions = fallbackList
                                                if (draft.chat.model.isBlank()) draft = draft.copy(chat = draft.chat.copy(model = fallbackList.first()))
                                                feedback = true to "已加载演示模型列表，可直接选用或手填。"
                                                return@launch
                                            }
                                            val res = aiRequestJson(app, "POST", "/models", chatJson(draft.chat))
                                            busyLabel = ""
                                            res.onSuccess { obj ->
                                                val list = obj.optJSONArray("models")
                                                val loaded = buildList {
                                                    if (list != null) {
                                                        for (i in 0 until list.length()) {
                                                            list.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                                                        }
                                                    }
                                                }
                                                modelOptions = loaded
                                                if (loaded.isNotEmpty() && draft.chat.model.isBlank()) {
                                                    draft = draft.copy(chat = draft.chat.copy(model = loaded.first()))
                                                }
                                                feedback = true to if (loaded.isNotEmpty()) "已获取 ${loaded.size} 个模型。" else "服务返回了空模型列表，请手填模型 ID。"
                                            }.onFailure { err ->
                                                feedback = false to (err.message ?: "获取模型失败")
                                            }
                                        }
                                    },
                                )
                            }
                            if (modelOptions.isNotEmpty()) {
                                AiLabeledPick(
                                    title = "快速选用模型",
                                    options = modelOptions,
                                    selected = draft.chat.model.ifBlank { modelOptions.first() },
                                    onSelect = { draft = draft.copy(chat = draft.chat.copy(model = it)) },
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    AiLabeledTextField("连接测试", testText, "输入一句试问", fieldColors) { testText = it.take(400) }
                                }
                                PwaButton(
                                    text = "发送试问",
                                    kind = PwaBtnKind.Default,
                                    small = true,
                                    enabled = draft.chat.model.isNotBlank() && testText.isNotBlank() && busyLabel.isEmpty(),
                                    onClick = {
                                        busyLabel = "测试模型"
                                        scope.launch {
                                            if (!com.trackferry.nativeapp.network.AdminApiHelper.isLive(app)) {
                                                busyLabel = ""
                                                testAnswer = 0.92 to "演示回复：黑胶唱片靠唱针摩擦沟槽发声，微尘与静电会带来标志性的柔和底噪。"
                                                return@launch
                                            }
                                            val res = aiRequestJson(
                                                app,
                                                "POST",
                                                "/test",
                                                JSONObject()
                                                    .put("text", testText)
                                                    .put("identity", draft.identity)
                                                    .put("prompt", draft.prompt)
                                                    .put("chat", chatJson(draft.chat)),
                                            )
                                            busyLabel = ""
                                            res.onSuccess { obj ->
                                                testAnswer = (obj.optDouble("ms", 1200.0) / 1000.0) to obj.optString("text", "连接正常。")
                                                feedback = null
                                            }.onFailure { err ->
                                                feedback = false to (err.message ?: "连接测试失败")
                                            }
                                        }
                                    },
                                )
                            }
                            testAnswer?.let { (sec, text) ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                        .background(palette.teal.copy(alpha = 0.08f))
                                        .border(DesignTokens.Glass.borderWidth, palette.teal.copy(alpha = 0.25f), RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                        .padding(DesignTokens.Layout.dockBottomMarginDp),
                                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                                ) {
                                    Text("回答用时 ${String.format(Locale.US, "%.2f", sec)} 秒", color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                                    Text(text, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight)
                                }
                            }
                        }

                        "prompt" -> {
                            AiSectionTitle("说话方式", "选一个预设，再按家里的使用习惯调整。")
                            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                AI_PROMPTS.chunked(2).forEach { rowItems ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                    ) {
                                        rowItems.forEach { p ->
                                            val selected = draft.identity == p.identity && draft.prompt == p.text
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                                    .background(palette.teal.copy(alpha = if (selected) 0.13f else 0.05f))
                                                    .border(
                                                        DesignTokens.Glass.borderWidth,
                                                        if (selected) palette.teal.copy(alpha = 0.56f) else palette.line,
                                                        RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp),
                                                    )
                                                    .clickable { draft = draft.copy(identity = p.identity, prompt = p.text) }
                                                    .padding(DesignTokens.Layout.dockBottomMarginDp),
                                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                                            ) {
                                                Text(p.name, color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                                                Text(p.note, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                                            }
                                        }
                                    }
                                }
                            }
                            AiLabeledTextField("助手身份", draft.identity, "例如：你是 TrackFerry 的家庭语音助手。", fieldColors) {
                                draft = draft.copy(identity = it)
                            }
                            AiLabeledTextField("自定义要求", draft.prompt, "描述回答风格与长度", fieldColors, singleLine = false) {
                                draft = draft.copy(prompt = truncateUtf8Bytes(it, 6000))
                            }
                            val promptBytes = draft.prompt.toByteArray(Charsets.UTF_8).size
                            Text(
                                text = "UTF-8 字节：$promptBytes / 6000 B",
                                color = if (promptBytes > 5600) palette.stone else palette.ink3,
                                fontSize = DesignTokens.TypeSize.micro,
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                    .background(palette.ink.copy(alpha = 0.04f))
                                    .padding(DesignTokens.Layout.dockBottomMarginDp),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                            ) {
                                Text("固定播报规则", color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
                                Text("正文口语化，先回答重点。不会念出网址、Markdown、代码或表格。", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                            }
                            AiSwitchRow(
                                title = "回答较慢时给一句提示",
                                subtitle = "约 3 秒仍在等待才播报，一轮最多一句。",
                                checked = draft.waitCue,
                                onCheckedChange = { draft = draft.copy(waitCue = it) },
                            )
                        }

                        "voice" -> {
                            AiSectionTitle("播报声音", "声音可以和回答模型用不同的服务。先试听，再决定。")
                            AiVendorGrid(
                                presets = AI_VOICE_PRESETS,
                                currentId = voiceId,
                                onSelect = { p ->
                                    voiceId = p.id
                                    draft = draft.copy(
                                        speech = draft.speech.copy(kind = p.kind, url = p.url, key = "", model = p.model, voice = p.voice, style = "", hasKey = false),
                                    )
                                },
                            )
                            val voiceNote = AI_VOICE_PRESETS.firstOrNull { it.id == voiceId }?.note.orEmpty()
                            if (voiceNote.isNotBlank()) {
                                Text(voiceNote, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                            }
                            if (draft.speech.kind != "xiaoai") {
                                AiLabeledTextField("语音服务地址", draft.speech.url, "https://example.com/v1", fieldColors) {
                                    draft = draft.copy(speech = draft.speech.copy(url = it))
                                }
                                AiLabeledTextField("API 密钥", draft.speech.key, "输入语音服务 API Key", fieldColors, password = true) {
                                    draft = draft.copy(speech = draft.speech.copy(key = it))
                                }
                                if (draft.speech.kind != "azure") {
                                    AiLabeledTextField("语音模型", draft.speech.model, "模型名称", fieldColors) {
                                        draft = draft.copy(speech = draft.speech.copy(model = it))
                                    }
                                }
                                if (draft.speech.kind == "mimo") {
                                    AiLabeledPick(
                                        title = "音色",
                                        options = AI_MIMO_VOICES.map { it.second },
                                        selected = AI_MIMO_VOICES.firstOrNull { it.first == draft.speech.voice }?.second ?: "MiMo 默认",
                                        onSelect = { label ->
                                            val v = AI_MIMO_VOICES.firstOrNull { it.second == label }?.first ?: "mimo_default"
                                            draft = draft.copy(speech = draft.speech.copy(voice = v))
                                        },
                                    )
                                    AiLabeledTextField("播报语气（可选）", draft.speech.style, "例如：自然、温和，像在和朋友聊天", fieldColors) {
                                        draft = draft.copy(speech = draft.speech.copy(style = it))
                                    }
                                } else {
                                    AiLabeledTextField("音色", draft.speech.voice, "音色 ID", fieldColors) {
                                        draft = draft.copy(speech = draft.speech.copy(voice = it))
                                    }
                                }
                                AiLabeledPick(
                                    title = "主声音合成失败时",
                                    options = listOf("结束本轮播报", "改用小爱原声"),
                                    selected = if (draft.fallback == "xiaoai") "改用小爱原声" else "结束本轮播报",
                                    onSelect = { draft = draft.copy(fallback = if (it == "改用小爱原声") "xiaoai" else "") },
                                )
                            }
                            AiLabeledTextField("试听文本", sampleText, "输入试听句子", fieldColors) { sampleText = it.take(180) }
                            val spkNames = speakers.map { it.name }.ifEmpty { listOf("暂无音箱") }
                            val selectedSpkName = speakers.firstOrNull { it.id == previewDeviceId }?.name ?: spkNames.first()
                            AiLabeledPick(
                                title = "试听音箱",
                                options = spkNames,
                                selected = selectedSpkName,
                                onSelect = { name -> previewDeviceId = speakers.firstOrNull { it.name == name }?.id.orEmpty() },
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                                PwaButton(
                                    text = if (busyLabel == "本机试听") "合成中…" else "本机试听",
                                    kind = PwaBtnKind.Default,
                                    small = true,
                                    enabled = sampleText.isNotBlank() && draft.speech.kind != "xiaoai" && busyLabel.isEmpty(),
                                    onClick = {
                                        if (!com.trackferry.nativeapp.network.AdminApiHelper.isLive(app)) {
                                            feedback = true to "正在本机播放试听音频（演示）。"
                                            return@PwaButton
                                        }
                                        busyLabel = "本机试听"
                                        scope.launch {
                                            val payload = JSONObject()
                                                .put("voice", speechJson(draft.speech))
                                                .put("text", sampleText.trim())
                                                .put("device", "")
                                            val bytesRes = com.trackferry.nativeapp.network.AdminApiHelper.requestBytes(
                                                app,
                                                "POST",
                                                "/api/ai-mode/preview",
                                                payload,
                                            )
                                            busyLabel = ""
                                            bytesRes.onSuccess { bytes ->
                                                runCatching {
                                                    previewPlayer.value?.stop()
                                                    previewPlayer.value?.release()
                                                    val tmp = java.io.File(context.cacheDir, "ai_voice_preview.audio")
                                                    tmp.writeBytes(bytes)
                                                    val mp = android.media.MediaPlayer().apply {
                                                        setDataSource(tmp.absolutePath)
                                                        setOnCompletionListener { p ->
                                                            runCatching { p.release() }
                                                            if (previewPlayer.value === p) previewPlayer.value = null
                                                        }
                                                        prepare()
                                                        start()
                                                    }
                                                    previewPlayer.value = mp
                                                    feedback = true to "正在当前设备上播放试听。"
                                                }.onFailure { err ->
                                                    feedback = false to (err.message ?: "本机解码试听音频失败")
                                                }
                                            }.onFailure { err ->
                                                feedback = false to (err.message ?: "本机试听失败")
                                            }
                                        }
                                    },
                                )
                                PwaButton(
                                    text = if (busyLabel == "试听") "推送中…" else "在音箱试听",
                                    kind = PwaBtnKind.Default,
                                    small = true,
                                    enabled = sampleText.isNotBlank() && speakers.isNotEmpty() && (draft.speech.kind == "xiaoai" || streamReady) && busyLabel.isEmpty(),
                                    onClick = {
                                        if (!com.trackferry.nativeapp.network.AdminApiHelper.isLive(app)) {
                                            feedback = true to "已送到「$selectedSpkName」试听（演示）。"
                                            return@PwaButton
                                        }
                                        busyLabel = "试听"
                                        scope.launch {
                                            val res = aiRequestJson(
                                                app,
                                                "POST",
                                                "/preview",
                                                JSONObject()
                                                    .put("voice", speechJson(draft.speech))
                                                    .put("text", sampleText.trim())
                                                    .put("device", previewDeviceId),
                                            )
                                            busyLabel = ""
                                            feedback = if (res.isSuccess) {
                                                true to "已送到「$selectedSpkName」试听，到音箱旁听听声音。"
                                            } else {
                                                false to (res.exceptionOrNull()?.message ?: "试听失败")
                                            }
                                        }
                                    },
                                )
                            }
                            if (draft.speech.kind != "xiaoai" && !streamReady) {
                                Text(
                                    text = "尚未设置音箱可访问的 TrackFerry 地址，可先点「本机试听」。",
                                    color = palette.stone,
                                    fontSize = DesignTokens.TypeSize.micro,
                                )
                            }
                        }

                        "music" -> {
                            AiSectionTitle("找歌与点歌", "说一句歌词或描述。模型猜是哪首，TrackFerry 核对曲库和可播版本。")
                            AiSwitchRow(
                                title = "允许 AI 模式找歌与点歌",
                                subtitle = "默认在和你对话的音箱播放，也可以说出另一台音箱、电视或投放设备的名字。",
                                checked = draft.musicSkill,
                                onCheckedChange = { draft = draft.copy(musicSkill = it) },
                            )
                            AiLabeledTextField("试一段线索", musicText, "输入一句歌词或模糊描述", fieldColors, singleLine = false) {
                                musicText = it.take(400)
                                musicResult = null
                            }
                            PwaButton(
                                text = if (busyLabel == "试找歌曲") "试找中…" else "试找歌曲",
                                kind = PwaBtnKind.Default,
                                small = true,
                                enabled = musicText.isNotBlank() && busyLabel.isEmpty(),
                                onClick = {
                                    busyLabel = "试找歌曲"
                                    scope.launch {
                                        if (!com.trackferry.nativeapp.network.AdminApiHelper.isLive(app)) {
                                            busyLabel = ""
                                            musicResult = "演示结果：命中曲库《遇见》· 孙燕姿（本地 FLAC），将推送至当前音箱。"
                                            return@launch
                                        }
                                        val res = aiRequestJson(
                                            app,
                                            "POST",
                                            "/music/preview",
                                            JSONObject()
                                                .put("chat", chatJson(draft.chat))
                                                .put("text", musicText.trim())
                                                .put("device", previewDeviceId),
                                        )
                                        busyLabel = ""
                                        res.onSuccess { obj ->
                                            val say = obj.optString("say").ifBlank { obj.optString("text") }
                                            val cands = obj.optJSONArray("candidates")
                                            val candLines = buildList {
                                                if (cands != null) {
                                                    for (i in 0 until cands.length()) {
                                                        val c = cands.optJSONObject(i) ?: continue
                                                        val t = c.optString("title")
                                                        val a = c.optString("artist")
                                                        val src = c.optString("source")
                                                        if (t.isNotBlank()) add("${i + 1}. 《$t》${if (a.isNotBlank()) " · $a" else ""}${if (src.isNotBlank()) "（$src）" else ""}")
                                                    }
                                                }
                                            }
                                            musicResult = listOfNotNull(
                                                say.takeIf { it.isNotBlank() },
                                                candLines.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                                            ).joinToString("\n").ifBlank { "已完成找歌探测" }
                                            feedback = null
                                        }.onFailure { err ->
                                            feedback = false to (err.message ?: "试找歌曲失败")
                                        }
                                    }
                                },
                            )
                            Text("试找会查曲库和目标设备，无需启动播放。", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                            musicResult?.let { msg ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                        .background(palette.teal.copy(alpha = 0.08f))
                                        .padding(DesignTokens.Layout.dockBottomMarginDp),
                                ) {
                                    Text(msg, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption)
                                }
                            }
                        }

                        "devices" -> {
                            AiSectionTitle("启用音箱", "与当前小米账号的音箱共用接入和识别设置。")
                            AiLabeledTextField("进入口令", draft.phrase, "例如：超级变化形态", fieldColors) {
                                draft = draft.copy(phrase = it.take(30))
                            }
                            if (speakers.isEmpty()) {
                                Text("当前账号还没有音箱，先回音箱页点「从小米同步」。", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                            } else {
                                speakers.forEach { spk ->
                                    val target = draft.devices.firstOrNull { it.id == spk.id }
                                    val checked = target != null
                                    val eligible = spk.inAccount && spk.mode != "off"
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                            .background(palette.ink.copy(alpha = if (eligible) 0.04f else 0.02f))
                                            .border(
                                                DesignTokens.Glass.borderWidth,
                                                if (initialSpeakerId == spk.id) palette.stone else palette.line,
                                                RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp),
                                            )
                                            .padding(DesignTokens.Layout.dockBottomMarginDp),
                                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                    ) {
                                        AiSwitchRow(
                                            title = spk.name,
                                            subtitle = "${spk.hardware} · ${if (!spk.inAccount) "已不在当前账号" else if (spk.mode == "off") "需先设为观察或接管" else if (spk.isOnline) "在线" else "离线"}",
                                            checked = checked,
                                            onCheckedChange = { on ->
                                                if (!eligible && on) {
                                                    feedback = false to "请先在音箱页将「${spk.name}」设为观察或接管"
                                                    return@AiSwitchRow
                                                }
                                                val rest = draft.devices.filterNot { it.id == spk.id }
                                                draft = draft.copy(devices = if (on) rest + AiDeviceTarget(spk.id, false) else rest)
                                            },
                                        )
                                        if (target != null) {
                                            AiSwitchRow(
                                                title = "每次答完后继续收音（实验）",
                                                subtitle = if (spk.canWake) "自动开启下一轮对话收音" else "该机型不支持远端唤醒继续收音",
                                                checked = target.continuous && spk.canWake,
                                                onCheckedChange = { cont ->
                                                    if (!spk.canWake && cont) {
                                                        feedback = false to "「${spk.name}」不支持远端唤醒，无法自动继续收音"
                                                        return@AiSwitchRow
                                                    }
                                                    val rest = draft.devices.filterNot { it.id == spk.id }
                                                    draft = draft.copy(devices = rest + AiDeviceTarget(spk.id, cont))
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                    .background(palette.ink.copy(alpha = 0.04f))
                                    .padding(DesignTokens.Layout.dockBottomMarginDp),
                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                            ) {
                                Text("怎么退出", color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
                                Text("对音箱说「退出 AI 模式」。没有收到下一句时，音箱会播报超时退出。单轮问答答完后会自动退出。", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                            }
                            Text(
                                text = "先说「小爱同学，${draft.phrase}」。听到进入提示后，等收音灯亮再说第一句。没有自动开麦时，再喊「小爱同学」就能继续。",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.micro,
                            )
                        }

                        "history" -> {
                            AiSectionTitle("运行记录", "每次主动唤醒是一场会话。打开会话，再点一轮看完整回答和每一步。")
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("最近 ${sessions.size} 次 AI 会话", color = palette.ink2, fontSize = DesignTokens.TypeSize.caption)
                                PwaButton(
                                    text = "刷新最新",
                                    kind = PwaBtnKind.Default,
                                    small = true,
                                    onClick = {
                                        scope.launch {
                                            val res = aiRequestJson(app, "GET", "/history?page=1&anchor=0")
                                            val arr = res.getOrNull()?.optJSONArray("items")
                                            if (arr != null) {
                                                sessions = parseAiHistory(arr)
                                                historyPage = 1
                                                historyAnchor = res.getOrNull()?.optLong("anchor", 0L) ?: 0L
                                                historyHasMore = res.getOrNull()?.optBoolean("has_more", res.getOrNull()?.optBoolean("more", false) == true) == true
                                            }
                                            feedback = true to "运行记录已刷新"
                                        }
                                    },
                                )
                            }
                            if (historyHasMore) {
                                PwaButton(
                                    text = if (historyPaging) "正在加载更早会话…" else "加载更早会话",
                                    kind = PwaBtnKind.Quiet,
                                    small = true,
                                    enabled = !historyPaging,
                                    onClick = {
                                        historyPaging = true
                                        val nextPage = historyPage + 1
                                        scope.launch {
                                            val res = aiRequestJson(app, "GET", "/history?page=$nextPage&anchor=$historyAnchor")
                                            res.getOrNull()?.let { obj ->
                                                val arr = obj.optJSONArray("items")
                                                if (arr != null) {
                                                    val moreList = parseAiHistory(arr)
                                                    val existingIds = sessions.map { it.id }.toSet()
                                                    val fresh = moreList.filterNot { it.id in existingIds }
                                                    sessions = sessions + fresh
                                                    historyPage = nextPage
                                                    historyHasMore = obj.optBoolean("has_more", obj.optBoolean("more", false)) && fresh.isNotEmpty()
                                                } else {
                                                    historyHasMore = false
                                                }
                                            }
                                            historyPaging = false
                                        }
                                    },
                                )
                            }
                            if (sessions.isEmpty()) {
                                Text("还没有运行记录。对已启用的音箱说进入口令即可试用。", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                            } else {
                                sessions.forEach { group ->
                                    val devName = speakers.firstOrNull { it.id == group.deviceId }?.name ?: "音箱"
                                    val isOpen = expandedSessionId == group.id
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                            .background(palette.ink.copy(alpha = 0.04f))
                                            .border(DesignTokens.Glass.borderWidth, palette.line, RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp)),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    expandedSessionId = if (isOpen) null else group.id
                                                    expandedTurnId = null
                                                }
                                                .padding(DesignTokens.Layout.dockBottomMarginDp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(group.title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("$devName · ${formatAiTime(group.atMs)}", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                                            }
                                            if (group.active) {
                                                PwaButton(
                                                    text = "结束",
                                                    kind = PwaBtnKind.Default,
                                                    small = true,
                                                    onClick = {
                                                        scope.launch {
                                                            val devEnc = java.net.URLEncoder.encode(group.deviceId, "UTF-8").replace("+", "%20")
                                                            aiRequestJson(app, "DELETE", "/session/$devEnc?session=${group.id}")
                                                                .onSuccess {
                                                                    sessions = sessions.map { if (it.id == group.id) it.copy(active = false) else it }
                                                                    feedback = true to "已结束当前问答会话"
                                                                }
                                                                .onFailure { err -> feedback = false to (err.message ?: "结束会话失败") }
                                                        }
                                                    },
                                                )
                                            }
                                            Text("${group.turns.size} 条记录", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                                            SvgPathIcon(
                                                pathData = if (isOpen) "M6 15l6-6 6 6" else "M6 9l6 6 6-6",
                                                tint = palette.ink3,
                                                size = DesignTokens.Layout.gutterDp,
                                            )
                                        }
                                        AnimatedVisibility(visible = isOpen) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(start = DesignTokens.Layout.dockBottomMarginDp, end = DesignTokens.Layout.dockBottomMarginDp, bottom = DesignTokens.Layout.dockBottomMarginDp),
                                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                            ) {
                                                group.turns.forEach { rawTurn ->
                                                    val turn = turnDetails[rawTurn.id] ?: rawTurn
                                                    val turnOpen = expandedTurnId == turn.id
                                                    Column(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                                                            .background(palette.ink.copy(alpha = 0.035f))
                                                            .clickable {
                                                                val nextOpen = !turnOpen
                                                                expandedTurnId = if (nextOpen) turn.id else null
                                                                if (nextOpen && turn.answer.isBlank() && com.trackferry.nativeapp.network.AdminApiHelper.isLive(app)) {
                                                                    scope.launch {
                                                                        aiRequestJson(app, "GET", "/history/${turn.id}").onSuccess { d ->
                                                                            val evArr = d.optJSONArray("events")
                                                                            val baseAt = turn.atMs.takeIf { it > 0L }
                                                                                ?: evArr?.optJSONObject(0)?.optLong("at", 0L)
                                                                                ?: 0L
                                                                            val evs = buildList {
                                                                                if (evArr != null) {
                                                                                    for (k in 0 until evArr.length()) {
                                                                                        val e = evArr.optJSONObject(k) ?: continue
                                                                                        val at = e.optLong("at", 0L)
                                                                                        val delta = if (at > 0L && baseAt > 0L) (at - baseAt).coerceAtLeast(0L).toInt() else e.optInt("elapsed_ms", 0)
                                                                                        add(Triple(delta, e.optString("stage"), e.optString("note").ifBlank { e.optString("detail") }))
                                                                                    }
                                                                                }
                                                                            }
                                                                            val modelsArr = d.optJSONArray("models")
                                                                            var parsedModel = turn.modelLabel
                                                                            var parsedAnswer = turn.answer
                                                                            if (modelsArr != null && modelsArr.length() > 0) {
                                                                                val modelParts = mutableListOf<String>()
                                                                                val answerParts = mutableListOf<String>()
                                                                                for (mIdx in 0 until modelsArr.length()) {
                                                                                    val m = modelsArr.optJSONObject(mIdx) ?: continue
                                                                                    val mName = m.optString("model")
                                                                                    val mMs = m.optLong("ms", 0L)
                                                                                    if (mName.isNotBlank()) {
                                                                                        modelParts.add(if (mMs > 0L) "$mName（${mMs}ms）" else mName)
                                                                                    }
                                                                                    val mText = m.optString("text")
                                                                                    val mErr = m.optString("error")
                                                                                    if (mText.isNotBlank()) answerParts.add(mText)
                                                                                    else if (mErr.isNotBlank()) answerParts.add("错误：$mErr")
                                                                                }
                                                                                if (modelParts.isNotEmpty()) parsedModel = modelParts.joinToString(" → ")
                                                                                if (answerParts.isNotEmpty()) parsedAnswer = answerParts.joinToString("\n")
                                                                            }
                                                                            val speechArr = d.optJSONArray("speech")
                                                                            var parsedSpeech = turn.speechText
                                                                            if (speechArr != null && speechArr.length() > 0) {
                                                                                val spParts = mutableListOf<String>()
                                                                                for (sIdx in 0 until speechArr.length()) {
                                                                                    val sp = speechArr.optJSONObject(sIdx) ?: continue
                                                                                    val spText = sp.optString("text")
                                                                                    val spVoice = sp.optString("voice").ifBlank { sp.optString("kind") }
                                                                                    if (spText.isNotBlank()) {
                                                                                        spParts.add(if (spVoice.isNotBlank()) "[$spVoice] $spText" else spText)
                                                                                    }
                                                                                }
                                                                                if (spParts.isNotEmpty()) parsedSpeech = spParts.joinToString("\n")
                                                                            }
                                                                            turnDetails[turn.id] = turn.copy(
                                                                                question = d.optString("question", turn.question),
                                                                                answer = parsedAnswer,
                                                                                modelLabel = parsedModel,
                                                                                speechText = parsedSpeech,
                                                                                events = evs.ifEmpty { turn.events },
                                                                            )
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                            .padding(DesignTokens.Layout.playerCoverRadiusDp),
                                                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.SpaceBetween,
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            Column(modifier = Modifier.weight(1f)) {
                                                                Text(turn.title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.Medium)
                                                                Text(
                                                                    text = "${if (turn.title == "进入 AI 模式") "主动唤醒" else "会话记录 ${turn.turn}"} · ${formatAiTime(turn.atMs)}",
                                                                    color = palette.ink3,
                                                                    fontSize = DesignTokens.TypeSize.dockLabel,
                                                                )
                                                            }
                                                            Column(horizontalAlignment = Alignment.End) {
                                                                Text(turn.stage, color = if (turn.stage.contains("失败")) palette.bad else palette.teal, fontSize = DesignTokens.TypeSize.micro)
                                                                Text(formatAiMs(turn.elapsedMs), color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
                                                            }
                                                        }
                                                        AnimatedVisibility(visible = turnOpen) {
                                                            Column(
                                                                modifier = Modifier.padding(top = DesignTokens.Layout.trackCoverRadiusDp),
                                                                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                                                            ) {
                                                                if (turn.question.isNotBlank()) {
                                                                    Text("语音识别：${turn.question}", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro)
                                                                }
                                                                if (turn.modelLabel.isNotBlank()) {
                                                                    Text(turn.modelLabel, color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
                                                                }
                                                                if (turn.answer.isNotBlank()) {
                                                                    Text("模型回复：${turn.answer}", color = palette.inkBright, fontSize = DesignTokens.TypeSize.micro)
                                                                }
                                                                if (turn.speechText.isNotBlank()) {
                                                                    Text("音箱播报：${turn.speechText}", color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                                                                }
                                                                if (turn.events.isNotEmpty()) {
                                                                    turn.events.forEach { (dt, st, note) ->
                                                                        Text("+${formatAiMs(dt)}  $st · $note", color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 底部固定操作栏（对齐 AIMode.tsx:180-184 + ai-mode.css:92 & 134：左圆角勾选框 + 启用 AI 问答，右保存配置方块按钮）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Glass.borderWidth)
                        .background(palette.line),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                            .clickable { draft = draft.copy(enabled = !draft.enabled) }
                            .padding(vertical = DesignTokens.Layout.trackCoverRadiusDp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                    ) {
                        val cbShape = RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp)
                        Box(
                            modifier = Modifier
                                .size(DesignTokens.Layout.gutterDp + DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                .clip(cbShape)
                                .background(if (draft.enabled) palette.teal else palette.sheetSolid)
                                .border(
                                    DesignTokens.Glass.borderWidth * 1.4f,
                                    if (draft.enabled) palette.teal else palette.ink3,
                                    cbShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (draft.enabled) {
                                SvgPathIcon(
                                    pathData = "M5 12.5l4.5 4.5L19 7.5",
                                    tint = palette.inkInv,
                                    size = DesignTokens.Layout.dockBottomMarginDp,
                                )
                            }
                        }
                        Text("启用 AI 问答", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
                    }
                    PwaButton(
                        text = if (busyLabel == "保存") "正在保存…" else "保存配置",
                        kind = PwaBtnKind.Primary,
                        small = false,
                        enabled = busyLabel.isEmpty() && isDirty,
                        onClick = {
                            busyLabel = "保存"
                            scope.launch {
                                if (!com.trackferry.nativeapp.network.AdminApiHelper.isLive(app)) {
                                    busyLabel = ""
                                    savedSnapshot = draft
                                    feedback = true to "已保存（演示），新的问答会话将使用这组设置。"
                                    onSaved(draft.enabled, draft.devices.size, draft.phrase)
                                    return@launch
                                }
                                val payload = JSONObject()
                                    .put("enabled", draft.enabled)
                                    .put("phrase", draft.phrase.trim())
                                    .put("identity", draft.identity.take(200))
                                    .put("prompt", truncateUtf8Bytes(draft.prompt, 6000))
                                    .put("wait_cue", draft.waitCue)
                                    .put("music_skill", draft.musicSkill)
                                    .put("fallback", draft.fallback)
                                    .put("chat", chatJson(draft.chat))
                                    .put("speech", speechJson(draft.speech))
                                    .put("devices", JSONArray().apply { draft.devices.forEach { put(JSONObject().put("id", it.id).put("continuous", it.continuous)) } })
                                val res = aiRequestJson(app, "PUT", "", payload)
                                busyLabel = ""
                                res.onSuccess { obj ->
                                    val c = obj.optJSONObject("config")
                                    val nextDraft = draft.copy(
                                        chat = draft.chat.copy(
                                            key = "",
                                            hasKey = c?.optJSONObject("chat")?.optBoolean("has_key", draft.chat.hasKey || draft.chat.key.isNotBlank())
                                                ?: (draft.chat.hasKey || draft.chat.key.isNotBlank()),
                                        ),
                                        speech = draft.speech.copy(
                                            key = "",
                                            hasKey = c?.optJSONObject("speech")?.optBoolean("has_key", draft.speech.hasKey || draft.speech.key.isNotBlank())
                                                ?: (draft.speech.hasKey || draft.speech.key.isNotBlank()),
                                        ),
                                    )
                                    draft = nextDraft
                                    savedSnapshot = nextDraft
                                    feedback = true to "已保存，新的问答会话将使用这组设置。"
                                    onSaved(nextDraft.enabled, nextDraft.devices.size, nextDraft.phrase)
                                }.onFailure { err ->
                                    feedback = false to (err.message ?: "保存配置失败")
                                }
                            }
                        },
                    )
                }
                feedback?.let { (ok, msg) ->
                    Text(msg, color = if (ok) palette.ok else palette.bad, fontSize = DesignTokens.TypeSize.micro)
                }
            }
        }
    }
}

@Composable
private fun AiLabeledPick(
    title: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val palette = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp)) {
        Text(title, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.Medium)
        SettingPickButton(
            options = options,
            selected = selected,
            onSelect = onSelect,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AiSectionTitle(title: String, note: String) {
    val palette = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2)) {
        Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.bodyLarge, fontWeight = FontWeight.Bold)
        Text(note, color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
    }
}

@Composable
private fun AiLabeledTextField(
    label: String,
    value: String,
    placeholder: String,
    colors: androidx.compose.material3.TextFieldColors,
    singleLine: Boolean = true,
    password: Boolean = false,
    onValueChange: (String) -> Unit,
) {
    val palette = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp)) {
        Text(label, color = palette.ink2, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.Medium)
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            minLines = if (singleLine) 1 else 3,
            placeholder = { Text(placeholder, color = palette.ink3, fontSize = DesignTokens.TypeSize.caption) },
            visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            colors = colors,
            shape = RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AiSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
        }
        TfSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}
