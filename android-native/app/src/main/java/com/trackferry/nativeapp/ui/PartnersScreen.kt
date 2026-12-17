package com.trackferry.nativeapp.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.net.URLEncoder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.trackferry.nativeapp.design.SvgPathIcon
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.trackferry.nativeapp.R
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LiquidGlassSurface
import com.trackferry.nativeapp.design.TfIcon
import com.trackferry.nativeapp.design.TfVectorIcon
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.network.AdminApiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 原版 QQ 交流群加群链接（web/src/copy.ts:54）。 */
const val QQ_GROUP_URL = "https://qm.qq.com/q/BiVvUNeUiA"
const val QQ_GROUP_NUMBER = "126231567"
const val PARTNERS_CLAIM_URL = "https://tfapi.iuio.de/claim"
const val GITHUB_AUTHOR_URL = "https://github.com/madrays"
const val GITHUB_RELEASES_URL = "https://github.com/madrays/trackferry/releases"

data class FundingGoalData(
    val at: Double,
    val title: String,
    val detail: String = "",
    /** 改过目标时原定的金额，界面上划掉显示；0 表示没改过。 */
    val was: Double = 0.0,
    /** 为什么改。 */
    val why: String = "",
)

data class FundingPartnerData(
    val id: Int,
    val name: String,
    val avatar: String = "",
    val message: String = "",
    val amountFen: Long,
    val count: Int = 1,
    val firstAt: String = "",
    val lastAt: String = "",
)

data class FundingViewData(
    val raised: Double,
    val backers: Int,
    val updated: String = "",
    val note: String = "",
    val from: String = "builtin",
    val fetchedMs: Long = 0L,
    val goals: List<FundingGoalData>,
    val partners: List<FundingPartnerData> = emptyList(),
)

/** 与 funding/funding.go Builtin() 严格一致的兜底默认值，不编造任何金额与人名。 */
fun builtinFundingData(): FundingViewData = FundingViewData(
    raised = 0.0,
    backers = 0,
    from = "builtin",
    goals = listOf(
        FundingGoalData(
            at = 500.0,
            title = "安卓 + Windows 原生端",
            detail = "原生播放、通知栏和锁屏控制、后台不掉线；Windows 桌面端同步开工",
        ),
        FundingGoalData(
            at = 3000.0,
            title = "iOS + Mac 原生端",
            detail = "原生播放、锁屏与灵动岛；Mac 桌面端同步开工",
            was = 1000.0,
            why = "原定 ¥1,000 是做安卓前拍脑袋定的。真做起来：苹果年费、测试真机、四端一起维护，咖啡和头发都在超支。只好厚着脸皮改一改，见谅～",
        ),
    ),
)

/** 免登录演示模式专用纯虚构同路人示例数据，确保免登录测试时可完整体验登船票与同路人全屏页。 */
fun sandboxFundingData(): FundingViewData = FundingViewData(
    raised = 368.0,
    backers = 18,
    updated = "2026-12-10",
    from = "self",
    fetchedMs = System.currentTimeMillis(),
    goals = builtinFundingData().goals,
    partners = listOf(
        FundingPartnerData(1, "渡口听众", message = "每天下班靠小爱点歌续命，加油！", amountFen = 10000L, count = 2, firstAt = "2026-10-02", lastAt = "2026-12-08"),
        FundingPartnerData(2, "晴空纸船", message = "晨雾青主题太舒服了，期待安卓与 Win 纯原生", amountFen = 6600L, count = 1, firstAt = "2026-10-15", lastAt = "2026-10-15"),
        FundingPartnerData(3, "松针与茶", message = "给家里客厅和卧室的小爱都接上了", amountFen = 5000L, count = 1, firstAt = "2026-11-01", lastAt = "2026-11-01"),
        FundingPartnerData(4, "夜航轮渡", message = "音乐闹钟配法定工作日太实用了", amountFen = 3800L, count = 1, firstAt = "2026-11-12", lastAt = "2026-11-12"),
        FundingPartnerData(5, "青灯观测员", message = "无损曲库直推，支持到底", amountFen = 3000L, count = 1, firstAt = "2026-11-24", lastAt = "2026-11-24"),
        FundingPartnerData(6, "海岸线旅人", message = "一路同渡", amountFen = 2000L, count = 1, firstAt = "2026-12-03", lastAt = "2026-12-03"),
    ),
)

/** 联机时真实请求 /api/about/funding（携带设备 Bearer Token），免登录演示返回纯虚构示例，失败或离线回退 builtinFundingData()。 */
suspend fun fetchFundingData(app: TrackFerryApp): FundingViewData {
    if (app.serverConfig.value.isSandboxMode) return sandboxFundingData()
    return withContext(Dispatchers.IO) {
        try {
            val json = AdminApiHelper.requestJson(app, "GET", "/api/about/funding").getOrThrow()
            val goalsArr = json.optJSONArray("goals")
            val goals = buildList {
                if (goalsArr != null) {
                    for (i in 0 until goalsArr.length()) {
                        val g = goalsArr.optJSONObject(i) ?: continue
                        val title = g.optString("title")
                        if (title.isNotBlank()) {
                            add(
                                FundingGoalData(
                                    at = g.optDouble("at", 0.0),
                                    title = title,
                                    detail = g.optString("detail", ""),
                                    was = g.optDouble("was", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                                    why = g.optString("why", ""),
                                ),
                            )
                        }
                    }
                }
            }.ifEmpty { builtinFundingData().goals }

            val partnersArr = json.optJSONArray("partners")
            val partners = buildList {
                if (partnersArr != null) {
                    for (i in 0 until partnersArr.length()) {
                        val p = partnersArr.optJSONObject(i) ?: continue
                        val name = p.optString("name")
                        if (name.isNotBlank()) {
                            add(
                                FundingPartnerData(
                                    id = p.optInt("id", i + 1),
                                    name = name,
                                    avatar = p.optString("avatar", ""),
                                    message = p.optString("message", ""),
                                    amountFen = p.optLong("amount", 0L),
                                    count = p.optInt("count", 1).coerceAtLeast(1),
                                    firstAt = p.optString("first_at", ""),
                                    lastAt = p.optString("last_at", ""),
                                ),
                            )
                        }
                    }
                }
            }
            FundingViewData(
                raised = json.optDouble("raised", 0.0),
                backers = json.optInt("backers", 0),
                updated = json.optString("updated", ""),
                note = json.optString("note", ""),
                from = json.optString("from", "builtin"),
                fetchedMs = json.optLong("fetched_ms", 0L),
                goals = goals,
                partners = partners,
            )
        } catch (_: Throwable) {
            builtinFundingData()
        }
    }
}

private fun formatYuan(v: Double, forceCents: Boolean = ((v * 100.0).roundToInt() % 100 != 0)): String {
    val nf = NumberFormat.getNumberInstance(Locale.CHINA).apply {
        minimumFractionDigits = if (forceCents) 2 else 0
        maximumFractionDigits = if (forceCents) 2 else 0
    }
    return "¥${nf.format(if (forceCents) v else v.roundToInt().toDouble())}"
}

private fun formatFen(fen: Long): String {
    val cents = fen % 100L != 0L
    return formatYuan(fen / 100.0, forceCents = cents)
}

private fun fundingSourceLabel(f: FundingViewData): String {
    val whenText = if (f.fetchedMs > 0L) {
        SimpleDateFormat("M/d HH:mm", Locale.CHINA).format(Date(f.fetchedMs))
    } else {
        ""
    }
    return when (f.from) {
        "self" -> "实时"
        "github" -> "来自 GitHub"
        "mirror" -> "来自 GitHub 镜像"
        "saved" -> "网络不通，显示 $whenText 读到的"
        else -> "网络不通，显示这个版本自带的"
    }
}

/** 乐观预加载内存缓存：启动首帧后后台拉取，打开设置/关于页 0 等待直接渲染。 */
object FundingCache {
    @Volatile
    private var cached: FundingViewData? = null
    @Volatile
    private var lastKey: String = ""

    fun current(): FundingViewData = cached ?: builtinFundingData()

    suspend fun prefetch(app: TrackFerryApp): FundingViewData {
        val cfg = app.serverConfig.value
        val key = "${cfg.isSandboxMode}|${app.activeBaseUrl()}|${cfg.deviceToken.take(8)}"
        val existing = cached
        if (existing != null && key == lastKey && existing.from != "builtin") {
            return existing
        }
        val fresh = fetchFundingData(app)
        cached = fresh
        lastKey = key
        return fresh
    }
}

internal fun openExternalUrl(context: android.content.Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

/**
 * 下一程 · 原生客户端赞赏进度与加群聊聊（1:1 像素级复刻 Funding.tsx + funding.css 深浅双主题 + Account.tsx Crew + settings.css）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FundingAndCrewSection(
    funding: FundingViewData,
    onOpenPartners: () -> Unit,
) {
    val palette = LocalPalette.current
    val isDark = palette.isDark
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val crewRequester = remember { BringIntoViewRequester() }
    var crewFoldOpen by remember { mutableStateOf(false) }
    val crewFoldAngle by animateFloatAsState(
        targetValue = if (crewFoldOpen) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.84f, stiffness = 420f),
        label = "CrewFoldChev",
    )

    val goals = funding.goals
    val top = goals.lastOrNull()?.at?.coerceAtLeast(1.0) ?: 1.0
    val progress = (funding.raised / top).toFloat().coerceIn(0f, 1f)
    val nextGoal = goals.firstOrNull { it.at > funding.raised }
    val isLiveSource = funding.from == "self" || funding.from == "github" || funding.from == "mirror"

    // 独立微光容器 .fund（严格对齐 funding.css:1-8 深浅双主题）
    val fundCardBg = if (isDark) {
        Brush.linearGradient(
            0.0f to palette.teal.copy(alpha = 0.13f),
            0.5f to palette.glassFill.copy(alpha = 0.55f),
            1.0f to palette.stone.copy(alpha = 0.10f),
        )
    } else {
        Brush.linearGradient(
            0.0f to palette.teal.copy(alpha = 0.10f),
            0.5f to palette.sheetSolid.copy(alpha = 0.78f),
            1.0f to palette.stone.copy(alpha = 0.08f),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
            .background(fundCardBg)
            .border(
                DesignTokens.Glass.borderWidth,
                palette.line,
                RoundedCornerShape(DesignTokens.Layout.gutterDp),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = DesignTokens.Layout.gutterDp,
                    end = DesignTokens.Layout.gutterDp,
                    top = DesignTokens.Layout.chipRadiusDp,
                    bottom = DesignTokens.Layout.gutterDp,
                ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
        ) {
            // .fund-kicker（金色短横线 + 宽字距小标题）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
            ) {
                Box(
                    modifier = Modifier
                        .width(DesignTokens.Layout.gutterDp)
                        .height(DesignTokens.Glass.borderWidth * 1.5f)
                        .background(palette.stone),
                )
                Text(
                    text = "下一程 · 原生客户端",
                    color = palette.stone,
                    fontSize = DesignTokens.TypeSize.caption,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = DesignTokens.TypeSize.dockLabel * 0.14f,
                )
            }

            // .fund-head
            Text(
                text = "安卓和 Windows 已经上船，\n下一站：iOS 与 Mac。",
                color = palette.inkBright,
                fontSize = DesignTokens.TypeSize.displayLarge,
                lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "第一档攒满了，谢谢每一位同路人。安卓和 Windows 原生端已经做出来，正在公测；iOS 和 Mac 接着按赞赏开工，攒到就开。",
                color = palette.ink2,
                fontSize = DesignTokens.TypeSize.body,
                lineHeight = DesignTokens.TypeSize.bodyLarge,
            )

            // .fund-sum（手机端 2 列网格：深色 inkBright→stone，浅色 ink→stone，funding.css:9 & 34）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = DesignTokens.Layout.trackCoverRadiusDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = formatYuan(funding.raised),
                        style = TextStyle(
                            brush = Brush.verticalGradient(
                                0.15f to (if (isDark) palette.inkBright else palette.ink),
                                1.0f to palette.stone,
                            ),
                            fontSize = DesignTokens.TypeSize.displayLarge * 1.4f,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = DesignTokens.TypeSize.dockLabel * (-0.06f),
                        ),
                    )
                    if (nextGoal != null) {
                        Column(horizontalAlignment = Alignment.End) {
                            Text("这一程", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                            Text(
                                text = "${floor((funding.raised / nextGoal.at.coerceAtLeast(1.0)) * 100.0).toInt().coerceIn(0, 100)}%",
                                color = palette.stone,
                                fontSize = DesignTokens.TypeSize.titleHero,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2)) {
                    Text(
                        text = if (funding.backers > 0) "已经攒下，来自 ${funding.backers} 位朋友" else "已经攒下",
                        color = palette.ink3,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                    Text(
                        text = if (nextGoal != null) {
                            "离「${nextGoal.title}」还差 ${formatYuan((nextGoal.at - funding.raised).coerceAtLeast(0.0))}"
                        } else {
                            "全部解锁，开工！"
                        },
                        color = palette.stone,
                        fontSize = DesignTokens.TypeSize.body,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                // .fund-cta（深色 stoneSoft→stone，浅色 stone→stoneHi，funding.css:15 & 82）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DesignTokens.Layout.chipHeightDp)
                        .clip(CircleShape)
                        .background(
                            if (isDark) {
                                Brush.horizontalGradient(
                                    0.0f to palette.stoneSoft,
                                    0.55f to palette.stone,
                                    1.0f to palette.stone,
                                )
                            } else {
                                Brush.horizontalGradient(
                                    0.0f to palette.stone,
                                    1.0f to palette.stoneHi,
                                )
                            },
                        )
                        .clickable {
                            crewFoldOpen = true
                            scope.launch {
                                delay(140)
                                crewRequester.bringIntoView()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "♥  赞赏一程",
                        color = palette.inkOnStone,
                        fontSize = DesignTokens.TypeSize.body,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // .fund-river（深浅双主题清透水彩航道 + 流动双波浪 + 游动锦鲤与双涟漪 + 停靠港徽章）
            FundingRiverStage(
                raised = funding.raised,
                top = top,
                progress = progress,
                goals = goals,
                nextGoal = nextGoal,
            )

            // .fund-goals（深浅双主题卡片，funding.css:17-18 & 89-96）
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp)) {
                goals.forEachIndexed { idx, g ->
                    val reached = funding.raised >= g.at
                    val doing = !reached && g == nextGoal
                    val badgeLabel = when {
                        reached -> "已解锁"
                        doing -> "还差 ${formatYuan((g.at - funding.raised).coerceAtLeast(0.0))}"
                        else -> "${formatYuan(g.at)} 开启"
                    }
                    val goalBg = when {
                        doing && isDark -> Brush.linearGradient(
                            0f to palette.stone.copy(alpha = 0.10f),
                            1f to palette.teal.copy(alpha = 0.05f),
                        )
                        doing && !isDark -> Brush.linearGradient(
                            0f to palette.stone.copy(alpha = 0.10f),
                            0.5f to palette.sheetSolid.copy(alpha = 0.82f),
                            1f to palette.teal.copy(alpha = 0.06f),
                        )
                        isDark -> SolidColor(palette.ink.copy(alpha = 0.035f))
                        else -> SolidColor(palette.sheetSolid.copy(alpha = 0.76f))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(DesignTokens.Layout.gutterDp))
                            .background(goalBg)
                            .border(
                                DesignTokens.Glass.borderWidth,
                                if (doing) palette.stone.copy(alpha = 0.40f) else palette.line,
                                RoundedCornerShape(DesignTokens.Layout.gutterDp),
                            )
                            .padding(DesignTokens.Layout.gutterDp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                    ) {
                        Text(
                            text = String.format(Locale.US, "%02d", idx + 1),
                            color = if (reached || doing) palette.stone else palette.ink3,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                        ) {
                            Text(
                                text = g.title,
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (g.detail.isNotBlank()) {
                                Text(
                                    text = g.detail,
                                    color = palette.ink3,
                                    fontSize = DesignTokens.TypeSize.caption,
                                    lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                                )
                            }
                            if (g.was > 0.0) {
                                // 改过的目标：划掉的原金额打头，后面一句为什么（funding.css .fund-moved）
                                Text(
                                    text = buildAnnotatedString {
                                        withStyle(
                                            SpanStyle(
                                                color = palette.ink2,
                                                fontWeight = FontWeight.Bold,
                                                textDecoration = TextDecoration.LineThrough,
                                            ),
                                        ) { append(formatYuan(g.was)) }
                                        if (g.why.isNotBlank()) { append("  "); append(g.why) }
                                    },
                                    color = palette.ink3,
                                    fontSize = DesignTokens.TypeSize.caption,
                                    lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp))
                                        .background(palette.ink.copy(alpha = 0.04f))
                                        .padding(DesignTokens.Layout.playerCoverRadiusDp),
                                )
                            }
                            Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp / 2))
                            Text(
                                text = badgeLabel,
                                color = when {
                                    reached || doing -> palette.inkOnStone
                                    else -> palette.ink2
                                },
                                fontSize = DesignTokens.TypeSize.micro,
                                fontWeight = if (reached || doing) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            reached -> palette.ok
                                            doing -> palette.stone
                                            else -> palette.ink.copy(alpha = 0.07f)
                                        },
                                    )
                                    .padding(
                                        horizontal = DesignTokens.Layout.playerCoverRadiusDp,
                                        vertical = DesignTokens.Layout.dockCapsulePaddingDp,
                                    ),
                            )
                        }
                    }
                }
            }

            // .fund-door（同路人登船票：深浅双主题纸质船票 + 上下半圆撕口 + 打孔虚线 + 淡金存根与条形码）
            PartnersBoardingTicket(
                partners = funding.partners,
                backers = funding.backers,
                onClick = onOpenPartners,
            )

            // .fund-src 数据来源状态行
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                modifier = Modifier.padding(top = DesignTokens.Layout.dockCapsulePaddingDp),
            ) {
                Box(
                    modifier = Modifier
                        .size(DesignTokens.Layout.trackCoverRadiusDp)
                        .clip(CircleShape)
                        .background(if (isLiveSource) palette.ok else palette.ink3),
                )
                val updatedPart = if (funding.updated.isNotBlank()) {
                    if (funding.from == "self") " · 最近一笔 ${funding.updated}" else " · 作者 ${funding.updated} 更新"
                } else {
                    ""
                }
                val notePart = if (funding.note.isNotBlank()) " · ${funding.note}" else ""
                Text(
                    text = "${fundingSourceLabel(funding)}$updatedPart$notePart",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.micro,
                )
            }
        }

        // .fund-crew 顶部细线分隔 + 折叠开关 + Crew 融合海报与双二维码卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .bringIntoViewRequester(crewRequester),
        ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(DesignTokens.Glass.borderWidth)
                .background(palette.line),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { crewFoldOpen = !crewFoldOpen }
                .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.gutterDp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("加群聊聊", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                Text("QQ 交流群 · 微信老祖群", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
            }
            TfVectorIcon(
                icon = TfIcon.ChevronDown,
                tint = palette.ink3,
                size = DesignTokens.Layout.dockBottomMarginDp,
                modifier = Modifier.rotate(crewFoldAngle),
            )
        }
        AnimatedVisibility(
            visible = crewFoldOpen,
            enter = expandVertically(animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f)) + fadeIn(tween(180)),
            exit = shrinkVertically(animationSpec = spring(dampingRatio = 0.90f, stiffness = 480f)) + fadeOut(tween(140)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = DesignTokens.Layout.chipRadiusDp),
            ) {
                // 老祖群头部邀请区：左老祖鱼踏黑胶 + 右文案介绍 + 门槛标语（与 Web 端老祖群排版一致）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = DesignTokens.Layout.playerCoverRadiusDp),
                    verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(0.36f)
                                .aspectRatio(384f / 256f),
                            contentAlignment = Alignment.Center,
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        0f to palette.stone.copy(alpha = 0.22f),
                                        1f to Color.Transparent,
                                    ),
                                    radius = size.minDimension * 0.56f,
                                )
                            }
                            Image(
                                painter = painterResource(id = R.drawable.brand_laozu),
                                contentDescription = "戴着发髻、踩着黑胶唱片的老祖鱼",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(0.64f),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(DesignTokens.Layout.dockBottomMarginDp)
                                        .height(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                        .clip(CircleShape)
                                        .background(palette.peach.copy(alpha = 0.85f)),
                                )
                                Text("道友，来摸鱼啊！", color = palette.peach, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.SemiBold)
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                            ) {
                                Text("老祖群", color = palette.stoneSoft, fontSize = DesignTokens.TypeSize.sheetTitle, fontWeight = FontWeight.ExtraBold)
                                Text("微信交流群", color = palette.teal, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                text = "和同好深聊音箱玩法，群友需求优先考虑。",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.caption,
                                lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("微信赞赏 ", color = palette.ink, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
                        Text("满 20 元", color = palette.peach, fontSize = DesignTokens.TypeSize.bodyLarge, fontWeight = FontWeight.Bold)
                        Text("，即可凭单号自助入群", color = palette.ink, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.Medium)
                    }
                }

                // .crew-codes：两列等宽正方形二维码 + 彩色短线 + 标题/彩色说明 + 双拼一键加群按钮
                val qrShape = RoundedCornerShape(DesignTokens.Layout.gutterDp)
                val qrInnerShape = RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp)
                val joinShape = RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = DesignTokens.Layout.gutterDp,
                            end = DesignTokens.Layout.gutterDp,
                            top = DesignTokens.Layout.playerCoverRadiusDp,
                        ),
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    // QQ 交流群
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = DesignTokens.Layout.playerCoverDp * 2)
                                .aspectRatio(1f)
                                .clip(qrShape)
                                .background(palette.sheetSolid)
                                .background(palette.teal.copy(alpha = 0.11f))
                                .border(DesignTokens.Glass.borderWidth, palette.line, qrShape)
                                .padding(DesignTokens.Layout.playerCoverRadiusDp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.brand_qr_qq),
                                contentDescription = "QQ 交流群二维码",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(qrInnerShape),
                            )
                        }
                        Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                        Box(
                            modifier = Modifier
                                .width(DesignTokens.Layout.controlSecondaryIconDp)
                                .height(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                .clip(CircleShape)
                                .background(palette.teal.copy(alpha = 0.85f)),
                        )
                        Text("QQ 交流群", color = palette.ink, fontSize = DesignTokens.TypeSize.bodyLarge, fontWeight = FontWeight.SemiBold)
                        Text("群号 $QQ_GROUP_NUMBER", color = palette.teal, fontSize = DesignTokens.TypeSize.caption)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(joinShape)
                                .border(
                                    DesignTokens.Glass.borderWidth,
                                    palette.teal.copy(alpha = 0.38f),
                                    joinShape,
                                )
                                .clickable { openExternalUrl(context, QQ_GROUP_URL) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(palette.elevated2)
                                    .padding(
                                        horizontal = DesignTokens.Layout.trackCoverRadiusDp,
                                        vertical = DesignTokens.Layout.trackCoverRadiusDp,
                                    ),
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SvgPathIcon(
                                    pathData = "M21.395 15.035a39.548 39.548 0 0 0-.803-2.264l-1.079-2.695c.001-.032.014-.562.014-.836C19.526 4.632 17.351 0 12 0S4.474 4.632 4.474 9.241c0 .274.013.804.014.836l-1.08 2.695a38.97 38.97 0 0 0-.802 2.264c-1.021 3.283-.69 4.643-.438 4.673.54.065 2.103-2.472 2.103-2.472 0 1.469.756 3.387 2.394 4.771-.612.188-1.363.479-1.845.835-.434.32-.379.646-.301.778.343.578 5.883.369 7.482.189 1.6.18 7.14.389 7.483-.189.078-.132.132-.458-.3-.778-.483-.356-1.234-.646-1.846-.836 1.637-1.384 2.393-3.302 2.393-4.771 0 0 1.563 2.537 2.103 2.472.251-.03.581-1.39-.438-4.673z",
                                    tint = palette.teal,
                                    size = DesignTokens.Layout.dockBottomMarginDp,
                                    filled = true,
                                )
                                Text("QQ 群", color = palette.teal, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1.25f)
                                    .background(palette.teal)
                                    .padding(
                                        horizontal = DesignTokens.Layout.trackCoverRadiusDp,
                                        vertical = DesignTokens.Layout.trackCoverRadiusDp,
                                    ),
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("一键加群", color = palette.inkInv, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.Bold, maxLines = 1)
                                SvgPathIcon(
                                    pathData = "M9 5l6 7-6 7",
                                    tint = palette.inkInv,
                                    size = DesignTokens.Layout.dockBottomMarginDp,
                                )
                            }
                        }
                    }

                    // WX 支持码
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = DesignTokens.Layout.playerCoverDp * 2)
                                .aspectRatio(1f)
                                .clip(qrShape)
                                .background(palette.sheetSolid)
                                .background(palette.peach.copy(alpha = 0.14f))
                                .border(DesignTokens.Glass.borderWidth, palette.line, qrShape)
                                .padding(DesignTokens.Layout.playerCoverRadiusDp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.brand_qr_wx),
                                contentDescription = "微信赞赏二维码",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(qrInnerShape),
                            )
                        }
                        Spacer(Modifier.height(DesignTokens.Layout.sheetHandleHeightDp))
                        Box(
                            modifier = Modifier
                                .width(DesignTokens.Layout.controlSecondaryIconDp)
                                .height(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                .clip(CircleShape)
                                .background(palette.peach.copy(alpha = 0.85f)),
                        )
                        Text("微信赞赏码", color = palette.ink, fontSize = DesignTokens.TypeSize.bodyLarge, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "V50 随缘 · 满 ¥20 领群码",
                            color = palette.peach,
                            fontSize = DesignTokens.TypeSize.caption,
                            lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(joinShape)
                                .border(
                                    DesignTokens.Glass.borderWidth,
                                    palette.stone.copy(alpha = 0.42f),
                                    joinShape,
                                )
                                .clickable { openExternalUrl(context, PARTNERS_CLAIM_URL) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(palette.elevated2)
                                    .padding(
                                        horizontal = DesignTokens.Layout.trackCoverRadiusDp,
                                        vertical = DesignTokens.Layout.trackCoverRadiusDp,
                                    ),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("老祖群", color = palette.peach, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1.25f)
                                    .background(palette.stone)
                                    .padding(
                                        horizontal = DesignTokens.Layout.trackCoverRadiusDp,
                                        vertical = DesignTokens.Layout.trackCoverRadiusDp,
                                    ),
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("自助入群", color = palette.inkOnStone, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.Bold, maxLines = 1)
                                SvgPathIcon(
                                    pathData = "M9 5l6 7-6 7",
                                    tint = palette.inkOnStone,
                                    size = DesignTokens.Layout.dockBottomMarginDp,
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

/**
 * 像素级复刻 funding.css .fund-river（含深浅双主题清透水彩航道与夜间深海航道）：
 * 流动双层正弦海浪 + 上升星光粒子 + 虚线航线与发光进度条 + 游动锦鲤带双涟漪 + 停靠港设备图标徽章。
 */
@Composable
private fun FundingRiverStage(
    raised: Double,
    top: Double,
    progress: Float,
    goals: List<FundingGoalData>,
    nextGoal: FundingGoalData?,
) {
    val palette = LocalPalette.current
    val isDark = palette.isDark
    val tabActive = LocalTabActive.current
    val visualP = max(progress, 0.04f).coerceIn(0.04f, 1f)
    val wavePhaseState = if (tabActive) {
        rememberInfiniteTransition(label = "FundRiver").animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(9_000, easing = LinearEasing), RepeatMode.Restart),
            label = "WavePhase",
        )
    } else null
    val bobState = if (tabActive) {
        rememberInfiniteTransition(label = "FundRiverBob").animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(3_200, easing = LinearEasing), RepeatMode.Restart),
            label = "FishBob",
        )
    } else null
    val rippleState = if (tabActive) {
        rememberInfiniteTransition(label = "FundRiverRipple").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2_600, easing = LinearEasing), RepeatMode.Restart),
            label = "FishRipple",
        )
    } else null

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(DesignTokens.Layout.playerCoverDp * 2),
    ) {
        val totalW = maxWidth
        Canvas(modifier = Modifier.fillMaxSize()) {
            val wavePhase = wavePhaseState?.value ?: 0f
            val ripple = rippleState?.value ?: 0f
            val w = size.width
            val h = size.height
            val seaTop = h * 0.42f
            val routeY = h * 0.54f
            val pX = w * visualP

            // 1. 水底渐变 .fund-sea（浅色清透水彩青 funding.css:10，深色深海微青 funding.css:41）
            drawRect(
                brush = if (isDark) {
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.32f to palette.teal.copy(alpha = 0.06f),
                        0.88f to palette.bg.copy(alpha = 0.42f),
                        startY = seaTop,
                        endY = h,
                    )
                } else {
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.30f to palette.teal.copy(alpha = 0.10f),
                        0.88f to palette.teal.copy(alpha = 0.20f),
                        startY = seaTop,
                        endY = h,
                    )
                },
                topLeft = Offset(0f, seaTop),
                size = androidx.compose.ui.geometry.Size(w, h - seaTop),
            )

            // 2. 后浪填充 .fund-wave-back
            val backPath = Path().apply {
                moveTo(0f, h)
                lineTo(0f, seaTop + 8f)
                val steps = 40
                for (i in 0..steps) {
                    val x = w * i / steps
                    val y = seaTop + 8f + sin((i.toFloat() / steps) * 4f * PI.toFloat() + wavePhase) * 9f
                    lineTo(x, y)
                }
                lineTo(w, h)
                close()
            }
            drawPath(backPath, color = palette.teal.copy(alpha = if (isDark) 0.11f else 0.14f))

            // 3. 前浪高光线 .fund-wave-front（深色 ink 0.22，浅色 stone 0.30，funding.css:13 & 52）
            val frontPath = Path().apply {
                val steps = 40
                for (i in 0..steps) {
                    val x = w * i / steps
                    val y = seaTop + 14f + sin((i.toFloat() / steps) * 3f * PI.toFloat() - wavePhase * 1.4f) * 6f
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
            drawPath(
                frontPath,
                color = if (isDark) palette.ink.copy(alpha = 0.22f) else palette.stone.copy(alpha = 0.30f),
                style = Stroke(width = 2.2f, cap = StrokeCap.Round),
            )

            // 4. 虚线航线 .fund-route
            drawLine(
                color = palette.ink.copy(alpha = 0.28f),
                start = Offset(0f, routeY),
                end = Offset(w, routeY),
                strokeWidth = 4f,
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 12f), 0f),
            )

            // 5. 已行进度发光条 .fund-route i（浅色 teal→stone，深色 teal→stoneSoft→inkBright，funding.css:14 & 60）
            drawLine(
                brush = if (isDark) {
                    Brush.horizontalGradient(
                        0.0f to palette.teal,
                        0.72f to palette.stoneSoft,
                        1.0f to palette.inkBright,
                        startX = 0f,
                        endX = pX.coerceAtLeast(12f),
                    )
                } else {
                    Brush.horizontalGradient(
                        0.0f to palette.teal,
                        1.0f to palette.stone,
                        startX = 0f,
                        endX = pX.coerceAtLeast(12f),
                    )
                },
                start = Offset(0f, routeY),
                end = Offset(pX, routeY),
                strokeWidth = 6f,
                cap = StrokeCap.Round,
            )

            // 6. 水面星光粒子 .fund-sparks
            for (i in 0 until 8) {
                val frac = ((ripple + i * 0.13f) % 1f)
                val sx = (w * (0.06f + i * 0.08f)).coerceAtMost(pX + 24f)
                val sy = h - 12f - frac * (h - seaTop)
                val alpha = (1f - frac) * 0.75f
                drawCircle(
                    color = (if (isDark) palette.stoneSoft else palette.stone).copy(alpha = alpha),
                    radius = 3.2f,
                    center = Offset(sx, sy),
                )
            }

            // 7. 锦鲤下方双层扩散椭圆涟漪 .fund-ripple
            val fishCx = pX.coerceIn(46f, (w - 36f).coerceAtLeast(46f))
            listOf(ripple, (ripple + 0.5f) % 1f).forEach { r ->
                val rx = 14f + r * 36f
                val ry = 4f + r * 9f
                drawOval(
                    color = (if (isDark) palette.stoneSoft else palette.stone).copy(alpha = (1f - r) * 0.72f),
                    topLeft = Offset(fishCx - rx, routeY - ry),
                    size = androidx.compose.ui.geometry.Size(rx * 2f, ry * 2f),
                    style = Stroke(width = 2.2f),
                )
            }
        }

        // 游动锦鲤 .fund-swimmer（水平翻转朝右游动 + 绘制阶段读取轻浮动画，零重组）
        val fishX = (totalW * visualP - DesignTokens.Layout.trackCoverSizeDp * 0.7f)
            .coerceIn(DesignTokens.Layout.dockCapsulePaddingDp, (totalW - DesignTokens.Layout.trackCoverSizeDp).coerceAtLeast(DesignTokens.Layout.dockCapsulePaddingDp))
        Image(
            painter = painterResource(id = R.drawable.fish_mark),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .offset(x = fishX, y = DesignTokens.Layout.gutterDp)
                .size(DesignTokens.Layout.trackCoverSizeDp)
                .graphicsLayer {
                    scaleX = -1f
                    translationY = sin(bobState?.value ?: 0f) * 5f
                },
        )

        // 停靠港里程碑节点 .fund-dock（浅色 surface 0.88 白底徽章，深色 ink 0.05 玻璃徽章，funding.css:16 & 71）
        val edgePad = DesignTokens.Layout.dockCapsulePaddingDp
        val totalWPx = with(LocalDensity.current) { totalW.roundToPx() }
        val edgePadPx = with(LocalDensity.current) { edgePad.roundToPx() }
        goals.forEachIndexed { idx, g ->
            val ratio = (g.at / top).toFloat().coerceIn(0.15f, 1f)
            val reached = raised >= g.at
            val isNext = !reached && g == nextGoal
            val isLast = idx == goals.lastIndex
            val badgeSize = DesignTokens.Layout.nowBarCoverSizeDp
            Column(
                modifier = Modifier.layout { measurable, constraints ->
                    // 按实际内容测量宽度再钳制在航道边界内，避免带删除线的 ¥1,000 ¥3,000 被挤出屏幕
                    val placeable = measurable.measure(constraints.copy(minWidth = 0))
                    val maxX = (totalWPx - placeable.width - edgePadPx).coerceAtLeast(edgePadPx)
                    val x = if (isLast) {
                        maxX
                    } else {
                        ((totalWPx * ratio).roundToInt() - placeable.width / 2).coerceIn(edgePadPx, maxX)
                    }
                    layout(totalWPx, placeable.height) {
                        placeable.placeRelative(x = x, y = 0)
                    }
                },
                horizontalAlignment = if (isLast) Alignment.End else Alignment.CenterHorizontally,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(badgeSize)
                            .clip(RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp))
                            .background(
                                when {
                                    reached -> Brush.linearGradient(listOf(palette.stoneSoft, palette.stone))
                                    isDark -> SolidColor(palette.ink.copy(alpha = 0.06f))
                                    else -> SolidColor(palette.sheetSolid.copy(alpha = 0.90f))
                                },
                            )
                            .border(
                                DesignTokens.Glass.borderWidth,
                                when {
                                    reached -> palette.stone
                                    isNext -> palette.stone.copy(alpha = 0.65f)
                                    else -> palette.line
                                },
                                RoundedCornerShape(DesignTokens.Layout.dockBottomMarginDp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (reached) {
                            TfVectorIcon(icon = TfIcon.Check, tint = palette.inkOnStone, size = DesignTokens.Layout.gutterDp)
                        } else {
                            SvgPathIcon(
                                pathData = if (idx % 2 == 0) {
                                    "M2.5 4h13v9.5h-13zM6 17h6M15.5 8h6v12h-6z"
                                } else {
                                    "M7 2.5h10v19h-10zM10.5 5h3M11 18.5h2"
                                },
                                tint = if (isNext) palette.stone else palette.ink2,
                                size = DesignTokens.Layout.gutterDp,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .width(DesignTokens.Glass.borderWidth)
                            .height(DesignTokens.Layout.trackCoverSizeDp)
                            .background(
                                Brush.verticalGradient(
                                    0f to palette.ink.copy(alpha = 0.28f),
                                    1f to Color.Transparent,
                                ),
                            ),
                    )
                }
                Text(
                    text = buildAnnotatedString {
                        if (g.was > 0.0) {
                            withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = palette.ink3)) { append(formatYuan(g.was)) }
                            append(" ")
                        }
                        append(formatYuan(g.at))
                    },
                    color = if (reached) palette.stone else palette.ink2,
                    fontSize = DesignTokens.TypeSize.caption,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * 像素级复刻 funding.css .fund-door（深浅双主题：浅色通透纸质船票 + 深墨到金存根数字，funding.css:19-22 & 99-146）。
 */
@Composable
private fun PartnersBoardingTicket(
    partners: List<FundingPartnerData>,
    backers: Int,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    val isDark = palette.isDark
    val density = LocalDensity.current
    val total = max(backers, partners.size)
    val named = partners.take(2).joinToString("、") { it.name }
    val rest = total - min(2, partners.size)
    val subtitle = if (named.isNotBlank()) {
        "$named${if (rest > 0) "，和另外 $rest 位" else ""}，名字都留在船上"
    } else {
        "名字都留在船上"
    }
    val stubWidth = DesignTokens.Layout.playerTitleStartPaddingDp + DesignTokens.Layout.sheetHandleHeightDp
    val stubWidthPx = with(density) { stubWidth.toPx() }
    val notchPx = with(density) { DesignTokens.Layout.playerCoverRadiusDp.toPx() }
    val dashPadPx = with(density) { DesignTokens.Layout.trackCoverRadiusDp.toPx() }
    val seamStrokePx = with(density) { (DesignTokens.Layout.dockCapsulePaddingDp / 2).toPx() }
    val mainShape = RoundedCornerShape(
        topStart = DesignTokens.Layout.gutterDp,
        topEnd = DesignTokens.Layout.sheetHandleHeightDp,
        bottomEnd = DesignTokens.Layout.sheetHandleHeightDp,
        bottomStart = DesignTokens.Layout.gutterDp,
    )
    val stubShape = RoundedCornerShape(
        topStart = DesignTokens.Layout.sheetHandleHeightDp,
        topEnd = DesignTokens.Layout.gutterDp,
        bottomEnd = DesignTokens.Layout.gutterDp,
        bottomStart = DesignTokens.Layout.sheetHandleHeightDp,
    )

    // 严格对齐 funding.css:99-146：主票与右侧存根零缝隙紧贴，在接缝上下边缘用 BlendMode.Clear 挖掉真实透明半圆撕口，并沿接缝画打孔虚线
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clickable(onClick = onClick)
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                val seamX = (size.width - stubWidthPx).coerceAtLeast(0f)
                // 打孔虚线（funding.css:117）
                drawLine(
                    color = palette.ink.copy(alpha = 0.22f),
                    start = Offset(seamX, notchPx + dashPadPx),
                    end = Offset(seamX, (size.height - notchPx - dashPadPx).coerceAtLeast(notchPx + dashPadPx)),
                    strokeWidth = seamStrokePx,
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(seamStrokePx, seamStrokePx * 2.5f), 0f),
                )
                // 上下真实透明半圆缺口（funding.css:109 & 114）
                drawCircle(
                    color = Color.Transparent,
                    radius = notchPx,
                    center = Offset(seamX, 0f),
                    blendMode = BlendMode.Clear,
                )
                drawCircle(
                    color = Color.Transparent,
                    radius = notchPx,
                    center = Offset(seamX, size.height),
                    blendMode = BlendMode.Clear,
                )
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // .fund-door-main
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(mainShape)
                .background(if (isDark) palette.ink.copy(alpha = 0.045f) else palette.sheetSolid.copy(alpha = 0.88f))
                .background(
                    Brush.linearGradient(
                        0f to palette.teal.copy(alpha = if (isDark) 0.08f else 0.05f),
                        0.6f to Color.Transparent,
                    ),
                )
                .border(DesignTokens.Glass.borderWidth, palette.line.copy(alpha = 0.65f), mainShape)
                .padding(DesignTokens.Layout.gutterDp),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
        ) {
            // .fund-door-faces：最多 6 个 36dp 重叠头像，带 var(--solid) 外圈描边
            Row(horizontalArrangement = Arrangement.spacedBy(-DesignTokens.Layout.playerCoverRadiusDp)) {
                partners.take(6).forEachIndexed { i, p ->
                    PartnerAvatarFace(
                        id = p.id,
                        name = p.name,
                        avatar = p.avatar,
                        size = DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.dockBottomMarginDp,
                        borderColor = palette.sheetSolid,
                        borderWidth = DesignTokens.Layout.dockCapsulePaddingDp / 2,
                        modifier = Modifier.zIndex((10 - i).toFloat()),
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2)) {
                Text(
                    text = "TRACKFERRY · 登船名单",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.dockLabel,
                    letterSpacing = DesignTokens.TypeSize.dockLabel * 0.16f,
                )
                Text(
                    text = "同路人",
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.titleHero,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = subtitle,
                    color = palette.ink2,
                    fontSize = DesignTokens.TypeSize.caption,
                    lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // .fund-door-stub：宽 104dp 紧贴主票，淡金存根底 + 渐变大数字 + 18 根条形码 + 查看名单箭头
        Column(
            modifier = Modifier
                .width(stubWidth)
                .fillMaxHeight()
                .clip(stubShape)
                .background(if (isDark) palette.stone.copy(alpha = 0.085f) else palette.sheetSolid.copy(alpha = 0.88f))
                .background(palette.stone.copy(alpha = if (isDark) 0.04f else 0.09f))
                .border(DesignTokens.Glass.borderWidth, palette.stone.copy(alpha = 0.16f), stubShape)
                .padding(
                    horizontal = DesignTokens.Layout.dockBottomMarginDp,
                    vertical = DesignTokens.Layout.gutterDp,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp, Alignment.CenterVertically),
        ) {
            Text(
                text = "已登船",
                color = if (isDark) palette.stoneSoft.copy(alpha = 0.65f) else palette.ink2,
                fontSize = DesignTokens.TypeSize.dockLabel,
                letterSpacing = DesignTokens.TypeSize.dockLabel * 0.14f,
            )
            Text(
                text = total.toString(),
                style = TextStyle(
                    brush = Brush.verticalGradient(
                        0.15f to (if (isDark) palette.inkBright else palette.ink),
                        0.95f to palette.stone,
                    ),
                    fontSize = DesignTokens.TypeSize.displayLarge,
                    lineHeight = DesignTokens.TypeSize.displayLarge,
                    fontWeight = FontWeight.Bold,
                ),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.height(DesignTokens.Layout.dockBottomMarginDp),
            ) {
                repeat(18) { i ->
                    Box(
                        modifier = Modifier
                            .width(if ((i * 7) % 3 == 0) DesignTokens.Glass.borderWidth * 2 else DesignTokens.Glass.borderWidth)
                            .fillMaxHeight()
                            .background(palette.ink.copy(alpha = 0.40f)),
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2),
            ) {
                Text("查看名单", color = palette.ink2, fontSize = DesignTokens.TypeSize.micro, maxLines = 1)
                SvgPathIcon(
                    pathData = "M5 12h14M13 6l6 6-6 6",
                    tint = palette.ink2,
                    size = DesignTokens.Layout.dockBottomMarginDp,
                )
            }
        }
    }
}

/** 与 Web `PartnerFace.tsx:5` 完全一致的黄金角个人色相。 */
private fun partnerHueDeg(id: Int): Float {
    val raw = ((id * 137.508) % 360.0).toFloat()
    return if (raw < 0f) raw + 360f else raw
}

/** 将 HSL(0..360, 0..1, 0..1) 精确转为 Compose Color，1:1 复刻 CSS `hsl()`。 */
private fun hslColor(h: Float, s: Float, l: Float, alpha: Float = 1f): Color {
    val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
    val x = c * (1f - kotlin.math.abs(((h / 60f) % 2f) - 1f))
    val m = l - c / 2f
    val (r1, g1, b1) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(
        red = (r1 + m).coerceIn(0f, 1f),
        green = (g1 + m).coerceIn(0f, 1f),
        blue = (b1 + m).coerceIn(0f, 1f),
        alpha = alpha,
    )
}

/**
 * 1:1 复刻 Web `PartnerFace.tsx:11-31` `Faceless` SVG：
 * 暗色宇航头盔 + 肩甲轮廓 + 顶部微反光 + 按个人黄金角色相发光的护目镜。
 */
@Composable
private fun FacelessHelmetAvatar(
    seed: Int,
    modifier: Modifier = Modifier,
) {
    val h = remember(seed) { partnerHueDeg(seed) }
    val bgTop = remember(h) { hslColor(h, 0.58f, 0.34f) }
    val bgMid = remember(h) { hslColor(h, 0.50f, 0.11f) }
    val bgEnd = remember { hslColor(210f, 0.43f, 0.027f) }
    val shellTop = remember { hslColor(201f, 0.24f, 0.135f) }
    val shellBot = remember { hslColor(206f, 0.33f, 0.041f) }
    val shoulderStroke = remember(h) { hslColor(h, 0.80f, 0.70f, 0.28f) }
    val helmetStroke = remember(h) { hslColor(h, 0.80f, 0.72f, 0.40f) }
    val glowColor = remember(h) { hslColor(h, 1.00f, 0.70f) }
    val visorEdge = remember(h) { hslColor(h, 0.95f, 0.66f, 0.15f) }
    val visorCenter = remember(h) { hslColor(h, 1.00f, 0.82f, 1.0f) }

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val ht = size.height
        val sx = w / 64f
        val sy = ht / 64f

        // 1. 径向背景（cx=.28 cy=.16 r=1.05）
        drawRect(
            brush = Brush.radialGradient(
                0.00f to bgTop,
                0.62f to bgMid,
                1.00f to bgEnd,
                center = Offset(w * 0.28f, ht * 0.16f),
                radius = w * 1.05f,
            ),
        )

        val shellBrush = Brush.verticalGradient(listOf(shellTop, shellBot))

        // 2. 肩部路径 M5 64 c2.4-11.6 12-17.6 27-17.6 S56.6 52.4 59 64 z
        val shoulder = Path().apply {
            moveTo(5f * sx, 64f * sy)
            cubicTo(7.4f * sx, 52.4f * sy, 17f * sx, 46.4f * sy, 32f * sx, 46.4f * sy)
            cubicTo(47f * sx, 46.4f * sy, 56.6f * sx, 52.4f * sy, 59f * sx, 64f * sy)
            close()
        }
        drawPath(shoulder, brush = shellBrush)
        drawPath(shoulder, color = shoulderStroke, style = Stroke(width = 0.8f * sx))

        // 3. 头盔主体路径 M32 10.5 c-9.6 0-16 6.8-16 16.2 0 7.6 3.4 12.8 7.8 15.6 h16.4 c4.4-2.8 7.8-8 7.8-15.6 0-9.4-6.4-16.2-16-16.2 z
        val helmet = Path().apply {
            moveTo(32f * sx, 10.5f * sy)
            cubicTo(22.4f * sx, 10.5f * sy, 16f * sx, 17.3f * sy, 16f * sx, 26.7f * sy)
            cubicTo(16f * sx, 34.3f * sy, 19.4f * sx, 39.5f * sy, 23.8f * sx, 42.3f * sy)
            lineTo(40.2f * sx, 42.3f * sy)
            cubicTo(44.6f * sx, 39.5f * sy, 48f * sx, 34.3f * sy, 48f * sx, 26.7f * sy)
            cubicTo(48f * sx, 17.3f * sy, 41.6f * sx, 10.5f * sy, 32f * sx, 10.5f * sy)
            close()
        }
        drawPath(helmet, brush = shellBrush)
        drawPath(helmet, color = helmetStroke, style = Stroke(width = 0.8f * sx))

        // 4. 头盔高光弧 M21.5 17.5 c2.6-3 6.2-4.4 10.5-4.4
        val sheen = Path().apply {
            moveTo(21.5f * sx, 17.5f * sy)
            cubicTo(24.1f * sx, 14.5f * sy, 27.7f * sx, 13.1f * sy, 32f * sx, 13.1f * sy)
        }
        drawPath(
            sheen,
            color = Color.White.copy(alpha = 0.22f),
            style = Stroke(width = 1.4f * sx, cap = StrokeCap.Round),
        )

        // 5. 护目镜柔和发光层（模拟 feGaussianBlur stdDeviation=2.2）
        drawOval(
            brush = Brush.radialGradient(
                0.00f to glowColor.copy(alpha = 0.68f),
                0.55f to glowColor.copy(alpha = 0.24f),
                1.00f to Color.Transparent,
                center = Offset(32f * sx, 27.5f * sy),
                radius = 19f * sx,
            ),
            topLeft = Offset(13f * sx, 18.5f * sy),
            size = androidx.compose.ui.geometry.Size(38f * sx, 18f * sy),
        )

        // 6. 护目镜主体 (18.5, 25, 27, 5, rx=2.5)
        drawRoundRect(
            brush = Brush.horizontalGradient(
                0.00f to visorEdge,
                0.50f to visorCenter,
                1.00f to visorEdge,
                startX = 18.5f * sx,
                endX = 45.5f * sx,
            ),
            topLeft = Offset(18.5f * sx, 25f * sy),
            size = androidx.compose.ui.geometry.Size(27f * sx, 5f * sy),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.5f * sx, 2.5f * sy),
        )

        // 7. 护目镜白色反光细条 (22, 26.2, 8, 1.2, rx=0.6)
        drawRoundRect(
            color = Color.White.copy(alpha = 0.85f),
            topLeft = Offset(22f * sx, 26.2f * sy),
            size = androidx.compose.ui.geometry.Size(8f * sx, 1.2f * sy),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(0.6f * sx, 0.6f * sy),
        )
    }
}

private fun resolvePartnerAvatarUrl(avatar: String, baseUrl: String): String {
    val raw = avatar.trim()
    if (raw.isEmpty()) return ""
    if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
        return raw
    }
    val base = baseUrl.trimEnd('/')
    if (base.isEmpty()) return ""
    if (raw.startsWith("/")) return "$base$raw"
    val encoded = URLEncoder.encode(raw, "UTF-8").replace("+", "%20")
    return "$base/api/about/partners/avatar/$encoded"
}

@Composable
private fun PartnerAvatarFace(
    id: Int,
    name: String,
    avatar: String,
    size: Dp,
    borderColor: Color,
    borderWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val app = context.applicationContext as? TrackFerryApp
    val baseUrl = app?.activeBaseUrl().orEmpty()
    val token = app?.serverConfig?.value?.deviceToken.orEmpty()
    val resolvedUrl = remember(avatar, baseUrl) { resolvePartnerAvatarUrl(avatar, baseUrl) }
    var retryTick by remember(resolvedUrl) { mutableStateOf(0) }
    var loadFailed by remember(resolvedUrl) { mutableStateOf(false) }

    // 与 Web PartnerFace.tsx:52 对齐：服务端初次拉取头像落盘时偶发 404/延迟，静默退避重试最多 2 次
    LaunchedEffect(resolvedUrl, loadFailed) {
        if (loadFailed && resolvedUrl.isNotBlank() && retryTick < 2) {
            delay(5000L * (retryTick + 1))
            loadFailed = false
            retryTick += 1
        }
    }

    val imageRequest = remember(resolvedUrl, token, retryTick) {
        if (resolvedUrl.isBlank()) {
            null
        } else {
            ImageRequest.Builder(context)
                .data(resolvedUrl)
                .apply {
                    val ownHost = baseUrl.isNotBlank() && resolvedUrl.startsWith(baseUrl.trimEnd('/'))
                    if (ownHost && token.isNotBlank()) {
                        addHeader("Authorization", "Bearer $token")
                    }
                    if (retryTick > 0) {
                        setParameter("retry", retryTick)
                    }
                }
                .crossfade(220)
                .build()
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .then(
                if (borderWidth.value > 0f) {
                    Modifier.border(borderWidth, borderColor, CircleShape)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // 未加载完成或无头像/加载失败时始终显示 1:1 宇航头盔发光护目镜占位图
        FacelessHelmetAvatar(seed = id)
        if (imageRequest != null && !loadFailed) {
            AsyncImage(
                model = imageRequest,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                onError = { loadFailed = true },
                modifier = Modifier.fillMaxSize().clip(CircleShape),
            )
        }
    }
}

private data class PartnerTier(val atFen: Long, val key: String, val name: String)

private val PARTNER_TIERS = listOf(
    PartnerTier(20000L, "lead", "领航"),
    PartnerTier(8800L, "helm", "掌舵"),
    PartnerTier(3000L, "guard", "护航"),
    PartnerTier(0L, "crew", "同舟"),
)

private data class PartnerMate(
    val raw: FundingPartnerData,
    val rank: Int,
    val boarded: Int,
    val tier: PartnerTier,
)

private fun partnerNo(n: Int): String = "No.${n.toString().padStart(3, '0')}"

private fun partnerDay(s: String): String = if (s.length >= 10) s.substring(0, 10).replace('-', '.') else s

private fun partnerHue(id: Int): Color {
    return hslColor(partnerHueDeg(id), 0.70f, 0.72f)
}

private const val PARTNERS_PAGE_SIZE = 8

/**
 * 完整「同路人」全屏页（1:1 复刻 web/src/pages/Partners.tsx）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PartnersFullScreen(
    funding: FundingViewData,
    onBack: () -> Unit,
    backLabel: String = "设置",
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var sortBy by remember { mutableStateOf("amount") }
    var wallPage by remember { mutableStateOf(1) }
    var picked by remember { mutableStateOf<PartnerMate?>(null) }
    var joinOpen by remember { mutableStateOf(false) }

    LaunchedEffect(query, sortBy) {
        wallPage = 1
    }

    val mates = remember(funding.partners) {
        val list = funding.partners
        val byFirst = list.sortedWith(compareBy<FundingPartnerData> { it.firstAt }.thenBy { it.id })
        val boardedMap = byFirst.withIndex().associate { (i, p) -> p.id to (i + 1) }
        list.mapIndexed { idx, p ->
            PartnerMate(
                raw = p,
                rank = idx + 1,
                boarded = boardedMap[p.id] ?: (idx + 1),
                tier = PARTNER_TIERS.first { p.amountFen >= it.atFen },
            )
        }
    }
    val total = max(funding.backers, mates.size)
    val top = mates.take(3)
    val latest = remember(mates) {
        mates.sortedByDescending { it.raw.lastAt }.take(16)
    }
    val wall = remember(mates, query, sortBy) {
        val k = query.trim().lowercase(Locale.ROOT)
        val base = if (k.isNotEmpty()) {
            mates.filter {
                it.raw.name.lowercase(Locale.ROOT).contains(k) ||
                    it.raw.message.lowercase(Locale.ROOT).contains(k)
            }
        } else {
            mates.drop(top.size)
        }
        if (sortBy == "boarded") base.sortedBy { it.boarded } else base
    }
    val totalPages = ((wall.size + PARTNERS_PAGE_SIZE - 1) / PARTNERS_PAGE_SIZE).coerceAtLeast(1)
    val safePage = wallPage.coerceIn(1, totalPages)
    val pageWall = remember(wall, safePage) {
        val from = ((safePage - 1) * PARTNERS_PAGE_SIZE).coerceAtLeast(0)
        val to = min(from + PARTNERS_PAGE_SIZE, wall.size)
        if (from >= wall.size) emptyList() else wall.subList(from, to)
    }
    // 顶部固定 item 数：顶栏(1) + 轨道(1) + Hero(1) + 领奖台(0/1) + 跑马灯(0/1) = 光荣墙标题索引
    val wallHeaderIndex = 3 + (if (top.isNotEmpty()) 1 else 0) + (if (latest.size > 2) 1 else 0)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg),
    ) {
        // 顶部双色径向星光晕（对齐 partners.css .pt-sky）
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.stone.copy(alpha = if (palette.isDark) 0.18f else 0.12f), Color.Transparent),
                    center = Offset(size.width * 0.78f, size.height * 0.14f),
                    radius = size.width * 0.72f,
                ),
                center = Offset(size.width * 0.78f, size.height * 0.14f),
                radius = size.width * 0.72f,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(palette.teal.copy(alpha = if (palette.isDark) 0.14f else 0.10f), Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.28f),
                    radius = size.width * 0.62f,
                ),
                center = Offset(size.width * 0.12f, size.height * 0.28f),
                radius = size.width * 0.62f,
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(
                start = DesignTokens.Layout.gutterDp,
                end = DesignTokens.Layout.gutterDp,
                top = DesignTokens.Layout.dockBottomMarginDp,
                bottom = DesignTokens.Layout.nowBarBottomOffsetDp * 2 + navBarBottom(),
            ),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
        ) {
            // 顶栏：移动端单个玻璃返回按钮（对齐 partners.css:13）
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    GlassBackPill(label = backLabel, onClick = onBack)
                    Text(
                        text = "凭单号修改名片 ↗",
                        color = palette.stone,
                        fontSize = DesignTokens.TypeSize.caption,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(DesignTokens.Layout.trackCoverRadiusDp))
                            .clickable { openExternalUrl(context, PARTNERS_CLAIM_URL) }
                            .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.sheetHandleHeightDp),
                    )
                }
            }

            // 1. 三环光池轨道置顶（1:1 对齐 PWA 移动端 Partners.tsx:50-115 + partners.css:39-55）
            item {
                PartnersOrbitStage(
                    mates = mates,
                    onPick = { picked = it },
                )
            }

            // 2. Hero 文案（在轨道下方，对齐 PWA 移动端视觉）
            item {
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(DesignTokens.Layout.controlSecondaryIconDp)
                                .height(DesignTokens.Glass.borderWidth * 1.5f)
                                .background(palette.stone),
                        )
                        Text(
                            text = "HALL OF FERRY · 同路人",
                            color = palette.stone,
                            fontSize = DesignTokens.TypeSize.micro,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = DesignTokens.TypeSize.micro * 0.16f,
                        )
                    }
                    Text(
                        text = buildAnnotatedString {
                            append("是他们，\n把 TrackFerry\n渡向")
                            withStyle(SpanStyle(color = palette.stone)) {
                                append("下一程")
                            }
                            append("。")
                        },
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.displayLarge,
                        lineHeight = DesignTokens.TypeSize.displayLargeLineHeight,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Text(
                        text = "每一笔心意都记在船上。名字按心意从多到少排，上船的先后也一直留着。",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = DesignTokens.Layout.trackCoverRadiusDp),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.controlSecondaryIconDp),
                    ) {
                        Column {
                            Text(
                                text = formatYuan(funding.raised),
                                color = palette.stone,
                                fontSize = DesignTokens.TypeSize.displayLarge,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            Text("一起攒下", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                        }
                        Column {
                            Text(
                                text = total.toString(),
                                color = palette.inkBright,
                                fontSize = DesignTokens.TypeSize.displayLarge,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            Text("位同路人", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                        }
                        if (funding.updated.isNotBlank()) {
                            Column {
                                Text(
                                    text = partnerDay(funding.updated),
                                    color = palette.inkBright,
                                    fontSize = DesignTokens.TypeSize.titleHero,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text("最近一笔", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                            }
                        }
                    }
                }
            }

        // 3. 前三名领奖台（1:1 复刻 Partners.tsx Podium + partners.css:71-95 & 185-190）
        if (top.isNotEmpty()) {
            item {
                val podiumAnim = rememberInfiniteTransition(label = "PodiumHalo")
                val haloAngle by podiumAnim.animateFloat(
                    initialValue = 0f,
                    targetValue = 360f,
                    animationSpec = infiniteRepeatable(tween(4_000, easing = LinearEasing), RepeatMode.Restart),
                    label = "HaloSpin",
                )
                val crownBob by podiumAnim.animateFloat(
                    initialValue = 0f,
                    targetValue = (2.0 * PI).toFloat(),
                    animationSpec = infiniteRepeatable(tween(3_000, easing = LinearEasing), RepeatMode.Restart),
                    label = "CrownBob",
                )
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp)) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                    ) {
                        Text(
                            text = "心意榜",
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.titleHero,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        Text("最亮的三盏灯", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                    }
                    val ordered = if (top.size == 3) listOf(top[1], top[0], top[2]) else top
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        ordered.forEach { m ->
                            val placeLight = when (m.rank) {
                                1 -> palette.stoneSoft
                                2 -> palette.ink2
                                else -> palette.peach
                            }
                            val placeAccent = when (m.rank) {
                                1 -> palette.stone
                                2 -> palette.ink3
                                else -> palette.stone
                            }
                            // 移动端 partners.css:187-189：头像 96/76，台柱 84/56/40，隐藏留言气泡
                            val stepHeight = when (m.rank) {
                                1 -> DesignTokens.Layout.playerCoverDp
                                2 -> DesignTokens.Layout.nowBarHeightDp
                                else -> DesignTokens.Layout.chipHeightDp - DesignTokens.Layout.dockCapsulePaddingDp
                            }
                            val avatarSize = if (m.rank == 1) {
                                DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.dockBottomMarginDp
                            } else {
                                DesignTokens.Layout.playerCoverDp - DesignTokens.Layout.trackCoverRadiusDp
                            }
                            val haloSize = avatarSize + DesignTokens.Layout.playerCoverRadiusDp
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { picked = m },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                // 第 1 名漂浮 SVG 皇冠（partners.css:77 .pt-crown）
                                if (m.rank == 1) {
                                    val bobY = sin(crownBob) * 5f
                                    val bobRot = sin(crownBob) * -4f
                                    Canvas(
                                        modifier = Modifier
                                            .size(
                                                width = DesignTokens.Layout.trackCoverSizeDp,
                                                height = DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.dockCapsulePaddingDp,
                                            )
                                            .graphicsLayer {
                                                translationY = bobY
                                                rotationZ = bobRot
                                            },
                                    ) {
                                        val sx = size.width / 48f
                                        val sy = size.height / 28f
                                        val crownPath = Path().apply {
                                            moveTo(4f * sx, 24f * sy)
                                            lineTo(2f * sx, 6f * sy)
                                            lineTo(14f * sx, 15f * sy)
                                            lineTo(24f * sx, 2f * sy)
                                            lineTo(34f * sx, 15f * sy)
                                            lineTo(46f * sx, 6f * sy)
                                            lineTo(44f * sx, 24f * sy)
                                            close()
                                        }
                                        drawPath(crownPath, color = placeAccent)
                                        drawPath(
                                            crownPath,
                                            color = placeLight,
                                            style = Stroke(width = 2.2f, join = StrokeJoin.Round),
                                        )
                                        drawLine(
                                            color = placeLight,
                                            start = Offset(4f * sx, 26f * sy),
                                            end = Offset(44f * sx, 26f * sy),
                                            strokeWidth = 2.4f,
                                            cap = StrokeCap.Round,
                                        )
                                    }
                                    Spacer(Modifier.height(DesignTokens.Layout.dockCapsulePaddingDp))
                                } else {
                                    Spacer(Modifier.height(DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.trackCoverRadiusDp))
                                }

                                // 头像 + 旋转锥形追光环 + 外围柔光 + 渐变名次徽章（.pt-halo & .pt-medal）
                                Box(contentAlignment = Alignment.BottomCenter) {
                                    Box(
                                        modifier = Modifier.size(haloSize),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Canvas(modifier = Modifier.fillMaxSize()) {
                                            // 外围弥散光晕 .pt-halo::after
                                            drawCircle(
                                                brush = Brush.radialGradient(
                                                    colors = listOf(placeAccent.copy(alpha = 0.42f), Color.Transparent),
                                                    radius = size.minDimension * 0.72f,
                                                ),
                                                radius = size.minDimension * 0.72f,
                                            )
                                        }
                                        // 4 秒匀速旋转锥形追光环 .pt-halo::before
                                        Canvas(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .graphicsLayer { rotationZ = haloAngle },
                                        ) {
                                            drawCircle(
                                                brush = Brush.sweepGradient(
                                                    0.00f to placeLight,
                                                    0.30f to Color.Transparent,
                                                    0.50f to placeAccent,
                                                    0.80f to Color.Transparent,
                                                    1.00f to placeLight,
                                                ),
                                            )
                                        }
                                        PartnerAvatarFace(
                                            id = m.raw.id,
                                            name = m.raw.name,
                                            avatar = m.raw.avatar,
                                            size = avatarSize,
                                            borderColor = palette.bg,
                                            borderWidth = DesignTokens.Layout.sheetHandleHeightDp,
                                        )
                                    }
                                    // 圆形渐变名次徽章 .pt-medal
                                    Box(
                                        modifier = Modifier
                                            .offset(y = DesignTokens.Layout.playerCoverRadiusDp)
                                            .size(DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.trackCoverRadiusDp)
                                            .clip(CircleShape)
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(placeLight, placeAccent),
                                                ),
                                            )
                                            .border(DesignTokens.Glass.borderWidth, palette.bg.copy(alpha = 0.75f), CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = m.rank.toString(),
                                            color = palette.inkOnStone,
                                            fontSize = DesignTokens.TypeSize.caption,
                                            fontWeight = FontWeight.ExtraBold,
                                        )
                                    }
                                }

                                Spacer(Modifier.height(DesignTokens.Layout.gutterDp))
                                Text(
                                    text = m.raw.name,
                                    color = palette.inkBright,
                                    fontSize = DesignTokens.TypeSize.bodyLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = formatFen(m.raw.amountFen),
                                    style = TextStyle(
                                        brush = Brush.verticalGradient(
                                            0.0f to palette.inkBright,
                                            1.0f to placeAccent,
                                        ),
                                        fontSize = DesignTokens.TypeSize.titleHero,
                                        fontWeight = FontWeight.ExtraBold,
                                    ),
                                )
                                Spacer(Modifier.height(DesignTokens.Layout.dockBottomMarginDp))
                                // 阶梯领奖台柱（.pt-step）
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(stepHeight)
                                        .clip(
                                            RoundedCornerShape(
                                                topStart = DesignTokens.Layout.gutterDp,
                                                topEnd = DesignTokens.Layout.gutterDp,
                                                bottomStart = DesignTokens.Layout.sheetHandleHeightDp,
                                                bottomEnd = DesignTokens.Layout.sheetHandleHeightDp,
                                            ),
                                        )
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(placeAccent.copy(alpha = 0.22f), Color.Transparent),
                                            ),
                                        ),
                                    contentAlignment = Alignment.TopCenter,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(DesignTokens.Layout.dockCapsulePaddingDp / 2)
                                            .background(placeAccent),
                                    )
                                    Text(
                                        text = "${m.tier.name} · ${partnerNo(m.boarded)}",
                                        color = palette.ink3,
                                        fontSize = DesignTokens.TypeSize.dockLabel,
                                        maxLines = 1,
                                        modifier = Modifier.align(Alignment.Center),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. 最近上船横向无缝循环跑马灯（1:1 复刻 Partners.tsx:267-278 + partners.css:96-109 .pt-ticker）
        if (latest.size > 2) {
            item {
                val blinkAlpha by rememberInfiniteTransition(label = "TickerBlink").animateFloat(
                    initialValue = 1f,
                    targetValue = 0.30f,
                    animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
                    label = "TickerDot",
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(palette.ink.copy(alpha = 0.04f))
                        .border(DesignTokens.Glass.borderWidth, palette.line, CircleShape)
                        .padding(
                            start = DesignTokens.Layout.gutterDp,
                            top = DesignTokens.Layout.playerCoverRadiusDp,
                            bottom = DesignTokens.Layout.playerCoverRadiusDp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(DesignTokens.Layout.trackCoverRadiusDp)
                                .graphicsLayer { alpha = blinkAlpha }
                                .clip(CircleShape)
                                .background(palette.ok),
                        )
                        Text(
                            text = "最近上船",
                            color = palette.stone,
                            fontSize = DesignTokens.TypeSize.micro,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = DesignTokens.TypeSize.dockLabel * 0.14f,
                        )
                    }
                    // 左右 6% 透明羽化遮罩 + 无限无缝滚动胶囊跑马灯
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                            .drawWithContent {
                                drawContent()
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        0.00f to Color.Transparent,
                                        0.06f to Color.Black,
                                        0.94f to Color.Black,
                                        1.00f to Color.Transparent,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                velocity = DesignTokens.Layout.controlSecondaryIconDp * 1.4f,
                            ),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        latest.forEach { m ->
                            val shortDate = partnerDay(m.raw.lastAt).let { if (it.length > 5) it.substring(5) else it }
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(palette.ink.copy(alpha = 0.055f))
                                    .clickable { picked = m }
                                    .padding(
                                        start = DesignTokens.Layout.sheetHandleHeightDp,
                                        end = DesignTokens.Layout.dockBottomMarginDp,
                                        top = DesignTokens.Layout.sheetHandleHeightDp,
                                        bottom = DesignTokens.Layout.sheetHandleHeightDp,
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                            ) {
                                PartnerAvatarFace(
                                    id = m.raw.id,
                                    name = m.raw.name,
                                    avatar = m.raw.avatar,
                                    size = DesignTokens.Layout.controlSecondaryIconDp,
                                    borderColor = Color.Transparent,
                                    borderWidth = DesignTokens.Glass.borderWidth * 0f,
                                )
                                Text(
                                    text = m.raw.name,
                                    color = palette.inkBright,
                                    fontSize = DesignTokens.TypeSize.caption,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                                if (shortDate.isNotBlank()) {
                                    Text(
                                        text = shortDate,
                                        color = palette.ink3,
                                        fontSize = DesignTokens.TypeSize.micro,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. 光荣墙标题 + 搜索与排序（1:1 复刻 Partners.tsx:280-296 + partners.css:110-120）
        item {
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp)) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    Text(
                        text = "光荣墙",
                        color = palette.inkBright,
                        fontSize = DesignTokens.TypeSize.titleHero,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Text("$total 位，一个不落", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                }
                if (mates.size > 12) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(DesignTokens.Layout.sheetHandleWidthDp + DesignTokens.Layout.dockCapsulePaddingDp)
                            .clip(CircleShape)
                            .background(palette.ink.copy(alpha = 0.05f))
                            .border(DesignTokens.Glass.borderWidth, palette.line, CircleShape)
                            .padding(horizontal = DesignTokens.Layout.gutterDp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
                    ) {
                        TfVectorIcon(icon = TfIcon.Search, tint = palette.ink3, size = DesignTokens.Layout.gutterDp)
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = palette.inkBright, fontSize = DesignTokens.TypeSize.caption),
                            cursorBrush = SolidColor(palette.stone),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (query.isEmpty()) {
                                    Text("找找自己", color = palette.ink3, fontSize = DesignTokens.TypeSize.caption)
                                }
                                inner()
                            },
                        )
                    }
                }
                SegmentedRow(
                    options = listOf("按金额", "按上船时间"),
                    selected = if (sortBy == "boarded") "按上船时间" else "按金额",
                    onSelect = { sortBy = if (it == "按上船时间") "boarded" else "amount" },
                )
            }
        }

        // 6. 名片墙（分页渲染，避免人数增长后长列表卡顿；1:1 复刻 partners.css:120-141 .pt-card）
        keyedItems(pageWall, key = { it.raw.id }) { m ->
            val cardShape = RoundedCornerShape(DesignTokens.Layout.gutterDp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(palette.ink.copy(alpha = if (palette.isDark) 0.04f else 0.035f))
                    .border(DesignTokens.Glass.borderWidth, palette.line, cardShape)
                    .clickable { picked = m }
                    .padding(DesignTokens.Layout.gutterDp),
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                ) {
                    PartnerAvatarChip(mate = m)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp)) {
                        Text(
                            text = m.raw.name,
                            color = palette.inkBright,
                            fontSize = DesignTokens.TypeSize.body,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp))
                                    .background(palette.stone.copy(alpha = 0.18f))
                                    .padding(horizontal = DesignTokens.Layout.sheetHandleHeightDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp / 2),
                            ) {
                                Text(m.tier.name, color = palette.stone, fontSize = DesignTokens.TypeSize.dockLabel, fontWeight = FontWeight.SemiBold)
                            }
                            if (m.boarded <= 50) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp))
                                        .border(DesignTokens.Glass.borderWidth, palette.stone.copy(alpha = 0.5f), RoundedCornerShape(DesignTokens.Layout.sheetHandleHeightDp))
                                        .padding(horizontal = DesignTokens.Layout.sheetHandleHeightDp, vertical = DesignTokens.Layout.dockCapsulePaddingDp / 2),
                                ) {
                                    Text("元老", color = palette.stone, fontSize = DesignTokens.TypeSize.dockLabel)
                                }
                            }
                            Text(partnerNo(m.boarded), color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
                        }
                        if (m.raw.firstAt.isNotBlank()) {
                            val sub = if (m.raw.count > 1) "${partnerDay(m.raw.firstAt)} 上船 · 共 ${m.raw.count} 笔" else "${partnerDay(m.raw.firstAt)} 上船"
                            Text(sub, color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
                        }
                    }
                    Text(
                        text = formatFen(m.raw.amountFen),
                        color = partnerHue(m.raw.id),
                        fontSize = DesignTokens.TypeSize.body,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
                if (m.raw.message.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(DesignTokens.Glass.borderWidth * 0.6f)
                            .background(palette.line),
                    )
                    Text(
                        text = "「${m.raw.message}」",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 6.5 光荣墙分页器（人数增长后保持轻盈，切换页自动滚回光荣墙标题）
        if (query.isNotBlank() && wall.isEmpty()) {
            item(key = "partners_empty_search") {
                Text(
                    text = "没找到「$query」。名字可能打了码，试试留言里的字。",
                    color = palette.ink3,
                    fontSize = DesignTokens.TypeSize.caption,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = DesignTokens.Layout.gutterDp),
                )
            }
        }
        if (totalPages > 1) {
            item(key = "partners_pager") {
                val goPage: (Int) -> Unit = { next ->
                    val target = next.coerceIn(1, totalPages)
                    if (target != safePage) {
                        wallPage = target
                        scope.launch { listState.animateScrollToItem(wallHeaderIndex) }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = DesignTokens.Layout.trackCoverRadiusDp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val prevEnabled = safePage > 1
                    val nextEnabled = safePage < totalPages
                    Box(
                        modifier = Modifier
                            .height(DesignTokens.Layout.sheetHandleWidthDp)
                            .clip(CircleShape)
                            .background(palette.ink.copy(alpha = if (prevEnabled) 0.08f else 0.03f))
                            .border(DesignTokens.Glass.borderWidth, palette.line.copy(alpha = if (prevEnabled) 1f else 0.45f), CircleShape)
                            .clickable(enabled = prevEnabled) { goPage(safePage - 1) }
                            .padding(horizontal = DesignTokens.Layout.gutterDp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "上一页",
                            color = if (prevEnabled) palette.ink else palette.ink3,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Text(
                        text = "$safePage / $totalPages · 共 ${wall.size} 位",
                        color = palette.ink2,
                        fontSize = DesignTokens.TypeSize.caption,
                    )
                    Box(
                        modifier = Modifier
                            .height(DesignTokens.Layout.sheetHandleWidthDp)
                            .clip(CircleShape)
                            .background(palette.ink.copy(alpha = if (nextEnabled) 0.08f else 0.03f))
                            .border(DesignTokens.Glass.borderWidth, palette.line.copy(alpha = if (nextEnabled) 1f else 0.45f), CircleShape)
                            .clickable(enabled = nextEnabled) { goPage(safePage + 1) }
                            .padding(horizontal = DesignTokens.Layout.gutterDp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "下一页",
                            color = if (nextEnabled) palette.ink else palette.ink3,
                            fontSize = DesignTokens.TypeSize.caption,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }

        // 7. 底部「下一个名字，可以是你。」（1:1 复刻 Partners.tsx:306-344 + partners.css:145-151 & 202-220）
        item {
            val joinCardShape = RoundedCornerShape(DesignTokens.Layout.controlSecondaryIconDp)
            val qrOuterShape = RoundedCornerShape(DesignTokens.Layout.gutterDp)
            val joinBtnShape = RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = DesignTokens.Layout.controlSecondaryIconDp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
            ) {
                Text(
                    text = "下一个名字，可以是你。",
                    color = palette.inkBright,
                    fontSize = DesignTokens.TypeSize.titleHero,
                    fontWeight = FontWeight.ExtraBold,
                )
                Box(
                    modifier = Modifier
                        .height(DesignTokens.Layout.trackCoverSizeDp)
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                listOf(palette.stoneSoft, palette.stone),
                            ),
                        )
                        .clickable {
                            val nextOpen = !joinOpen
                            joinOpen = nextOpen
                            if (nextOpen) {
                                scope.launch {
                                    delay(180)
                                    val lastIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                    listState.animateScrollToItem(lastIdx)
                                }
                            }
                        }
                        .padding(horizontal = DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.trackCoverRadiusDp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (joinOpen) "♥  收起" else "♥  上船",
                        color = palette.inkOnStone,
                        fontSize = DesignTokens.TypeSize.bodyLarge,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
                AnimatedVisibility(
                    visible = joinOpen,
                    enter = expandVertically(animationSpec = spring(dampingRatio = 0.86f, stiffness = 400f)) + fadeIn(tween(220)),
                    exit = shrinkVertically(animationSpec = spring(dampingRatio = 0.90f, stiffness = 460f)) + fadeOut(tween(150)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(joinCardShape)
                            .background(
                                Brush.linearGradient(
                                    listOf(palette.stone.copy(alpha = 0.14f), palette.ink.copy(alpha = 0.03f)),
                                ),
                            )
                            .border(DesignTokens.Glass.borderWidth, palette.stone.copy(alpha = 0.32f), joinCardShape)
                            .padding(DesignTokens.Layout.gutterDp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.gutterDp),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.playerCoverRadiusDp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(DesignTokens.Layout.playerCoverDp * 2)
                                    .clip(qrOuterShape)
                                    .background(palette.sheetSolid)
                                    .background(palette.peach.copy(alpha = 0.14f))
                                    .border(DesignTokens.Glass.borderWidth, palette.line, qrOuterShape)
                                    .padding(DesignTokens.Layout.playerCoverRadiusDp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.brand_qr_wx),
                                    contentDescription = "微信赞赏二维码",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(DesignTokens.Layout.playerCoverRadiusDp)),
                                )
                            }
                            Text(
                                text = "微信扫一扫",
                                color = palette.ink3,
                                fontSize = DesignTokens.TypeSize.micro,
                                letterSpacing = DesignTokens.TypeSize.dockLabel * 0.2f,
                            )
                        }
                        // 3 步登船指南（.pt-steps）
                        val steps = listOf(
                            Triple("1", "扫码赞赏", "多少都是心意，不设门槛。赞赏满 ¥20 可凭单号自助进「微信老祖群」，和同好深聊音箱玩法、需求优先琢磨。"),
                            Triple("2", "留一句话", "想留在船上的名字和想说的话，写在赞赏留言里；忘了写也没关系，登船后随时能凭单号改。"),
                            Triple(
                                "3",
                                "登船与进群",
                                "记上之后你会出现在这面墙上，还有一张专属登船证；凭收款单号可免费改一次头像与留名，满 ¥20 直接领 7 天老祖群码，或先来 QQ 群（$QQ_GROUP_NUMBER）唠嗑。",
                            ),
                        )
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                        ) {
                            steps.forEachIndexed { idx, (num, title, desc) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.sheetHandleHeightDp)
                                            .clip(CircleShape)
                                            .background(palette.stone.copy(alpha = 0.14f))
                                            .border(DesignTokens.Glass.borderWidth, palette.stone.copy(alpha = 0.45f), CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(num, color = palette.stone, fontSize = DesignTokens.TypeSize.caption, fontWeight = FontWeight.ExtraBold)
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp),
                                    ) {
                                        Text(title, color = palette.inkBright, fontSize = DesignTokens.TypeSize.bodyLarge, fontWeight = FontWeight.Bold)
                                        Text(
                                            text = desc,
                                            color = palette.ink2,
                                            fontSize = DesignTokens.TypeSize.caption,
                                            lineHeight = DesignTokens.TypeSize.bodyMediumLineHeight,
                                        )
                                        if (idx == 2) {
                                            Text(
                                                text = "老祖群 · 自助入群 / 修改名片 ↗",
                                                color = palette.stone,
                                                fontSize = DesignTokens.TypeSize.caption,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.clickable { openExternalUrl(context, PARTNERS_CLAIM_URL) },
                                            )
                                            Row(
                                                modifier = Modifier
                                                    .clip(joinBtnShape)
                                                    .border(DesignTokens.Glass.borderWidth, palette.teal.copy(alpha = 0.38f), joinBtnShape)
                                                    .clickable { openExternalUrl(context, QQ_GROUP_URL) },
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .background(palette.elevated2)
                                                        .padding(
                                                            horizontal = DesignTokens.Layout.playerCoverRadiusDp,
                                                            vertical = DesignTokens.Layout.trackCoverRadiusDp,
                                                        ),
                                                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.sheetHandleHeightDp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    SvgPathIcon(
                                                        pathData = "M21.395 15.035a39.548 39.548 0 0 0-.803-2.264l-1.079-2.695c.001-.032.014-.562.014-.836C19.526 4.632 17.351 0 12 0S4.474 4.632 4.474 9.241c0 .274.013.804.014.836l-1.08 2.695a38.97 38.97 0 0 0-.802 2.264c-1.021 3.283-.69 4.643-.438 4.673.54.065 2.103-2.472 2.103-2.472 0 1.469.756 3.387 2.394 4.771-.612.188-1.363.479-1.845.835-.434.32-.379.646-.301.778.343.578 5.883.369 7.482.189 1.6.18 7.14.389 7.483-.189.078-.132.132-.458-.3-.778-.483-.356-1.234-.646-1.846-.836 1.637-1.384 2.393-3.302 2.393-4.771 0 0 1.563 2.537 2.103 2.472.251-.03.581-1.39-.438-4.673z",
                                                        tint = palette.teal,
                                                        size = DesignTokens.Layout.dockBottomMarginDp,
                                                        filled = true,
                                                    )
                                                    Text("QQ 交流群", color = palette.teal, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.SemiBold)
                                                }
                                                Row(
                                                    modifier = Modifier
                                                        .background(palette.teal)
                                                        .padding(
                                                            horizontal = DesignTokens.Layout.playerCoverRadiusDp,
                                                            vertical = DesignTokens.Layout.trackCoverRadiusDp,
                                                        ),
                                                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockCapsulePaddingDp / 2),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text("一键加群", color = palette.inkInv, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.Bold)
                                                    SvgPathIcon(
                                                        pathData = "M9 5l6 7-6 7",
                                                        tint = palette.inkInv,
                                                        size = DesignTokens.Layout.dockBottomMarginDp,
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
            }
        }
    }

    // 登船证对话框（1:1 复刻 Partners.tsx Pass）
    picked?.let { m ->
        Dialog(
            onDismissRequest = { picked = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            (LocalView.current.parent as? DialogWindowProvider)?.window?.setDimAmount(0f)
            val blurred = com.trackferry.nativeapp.design.dialogBackdrop(true)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = if (palette.isDark) 0.24f else 0.12f))
                    .clickable { picked = null }
                    .padding(DesignTokens.Layout.gutterDp),
                contentAlignment = Alignment.Center,
            ) {
                LiquidGlassSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = false) {},
                    fillOverride = palette.sheetSolid.copy(alpha = if (blurred) 0.72f else 1f),
                    elevation = DesignTokens.Layout.dockCapsulePaddingDp * 0,
                    shape = RoundedCornerShape(DesignTokens.Layout.dockCapsuleRadiusDp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(DesignTokens.Layout.gutterDp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.Layout.dockBottomMarginDp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("TRACKFERRY · 登船证", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                            Text(partnerNo(m.boarded), color = palette.stone, fontSize = DesignTokens.TypeSize.micro, fontWeight = FontWeight.SemiBold)
                        }
                        PartnerAvatarFace(
                            id = m.raw.id,
                            name = m.raw.name,
                            avatar = m.raw.avatar,
                            size = DesignTokens.Layout.playerCoverDp + DesignTokens.Layout.trackCoverSizeDp,
                            borderColor = partnerHue(m.raw.id).copy(alpha = 0.72f),
                            borderWidth = DesignTokens.Layout.dockCapsulePaddingDp * 0.75f,
                        )
                        Text(m.raw.name, color = palette.inkBright, fontSize = DesignTokens.TypeSize.titleHero, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Layout.trackCoverRadiusDp)) {
                            Text(m.tier.name, color = palette.stone, fontSize = DesignTokens.TypeSize.micro)
                            if (m.boarded <= 50) Text("元老", color = palette.peach, fontSize = DesignTokens.TypeSize.micro)
                            if (m.rank <= 3) Text("心意榜第 ${m.rank}", color = palette.teal, fontSize = DesignTokens.TypeSize.micro)
                        }
                        if (m.raw.message.isNotBlank()) {
                            Text(
                                text = "「${m.raw.message}」",
                                color = palette.ink2,
                                fontSize = DesignTokens.TypeSize.body,
                                textAlign = TextAlign.Center,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("累计心意", color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
                                Text(formatFen(m.raw.amountFen), color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("心意榜", color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
                                Text("${m.rank} / $total", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("上船", color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
                                Text(partnerDay(m.raw.firstAt), color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("次数", color = palette.ink3, fontSize = DesignTokens.TypeSize.dockLabel)
                                Text("${m.raw.count}", color = palette.inkBright, fontSize = DesignTokens.TypeSize.body, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("这一程有你", color = palette.ink3, fontSize = DesignTokens.TypeSize.micro)
                            SubActionPill("关上") { picked = null }
                        }
                    }
                }
            }
        }
    }
    }
}

/**
 * 1:1 复刻 PWA `Partners.tsx:50-115 Orbit` + `partners.css:39-55`：
 * - 光池 `.pt-pool` + 3 道椭圆轨道 + 追光扫动弧；
 * - 锦鲤居中悬停在轨道中心正上方（`zIndex = 100f`）并带上下漂浮呼吸与垂直光柱；
 * - 同路人头像按真实容器宽 `maxWidth` 精确分布在 3 圈轨道上，带近大远小 3D 透视缩放与 `zIndex = k * 200` 前后遮挡。
 */
@Composable
private fun PartnersOrbitStage(
    mates: List<PartnerMate>,
    onPick: (PartnerMate) -> Unit,
) {
    val palette = LocalPalette.current
    val inf = rememberInfiniteTransition(label = "PartnerOrbit3D")
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(42_000, easing = LinearEasing), RepeatMode.Restart),
        label = "OrbitPhase3D",
    )
    val bob by inf.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2_800, easing = LinearEasing), RepeatMode.Reverse),
        label = "FishBob",
    )

    // 3 道轨道半径与槽位（对齐 Partners.tsx RINGS）
    val ringSpecs = remember {
        listOf(
            Triple(0.24f, 1.0f, 3),
            Triple(0.36f, -0.72f, 6),
            Triple(0.46f, 0.52f, 9),
        )
    }
    val slots = remember(mates) {
        val out = mutableListOf<Triple<Int, Float, PartnerMate?>>()
        var cursor = 0
        ringSpecs.forEachIndexed { ringIdx, (_, _, cap) ->
            for (j in 0 until cap) {
                val baseAngle = (j.toFloat() / cap.toFloat()) + ringIdx * 0.11f
                val mate = if (cursor < mates.size) mates[cursor++] else null
                out.add(Triple(ringIdx, baseAngle, mate))
            }
        }
        out
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(DesignTokens.Layout.playerCoverDp * 2 + DesignTokens.Layout.controlSecondaryIconDp),
    ) {
        val stageW = maxWidth
        val stageH = maxHeight
        val centerX = stageW / 2f
        val centerY = stageH * 0.62f
        val flat = 0.34f

        // 底部光池 + 三环椭圆轨道 + 追光扫动弧
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.62f

            // 光池 .pt-pool
            val poolR = size.width * 0.42f
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(
                        palette.stone.copy(alpha = if (palette.isDark) 0.34f else 0.22f),
                        palette.stone.copy(alpha = if (palette.isDark) 0.10f else 0.06f),
                        Color.Transparent,
                    ),
                    center = Offset(cx, cy),
                    radius = poolR,
                ),
                topLeft = Offset(cx - poolR, cy - poolR * flat),
                size = androidx.compose.ui.geometry.Size(poolR * 2f, poolR * 2f * flat),
            )

            // 三环轨道线与追光弧
            ringSpecs.forEachIndexed { idx, (rFrac, speed, _) ->
                val rx = size.width * rFrac
                val ry = rx * flat
                drawOval(
                    color = if (idx == 0) palette.stone.copy(alpha = 0.32f) else palette.line.copy(alpha = if (idx == 1) 0.45f else 0.30f),
                    topLeft = Offset(cx - rx, cy - ry),
                    size = androidx.compose.ui.geometry.Size(rx * 2f, ry * 2f),
                    style = Stroke(width = 1.6f),
                )
                val sweepStart = (phase * 360f * speed + idx * 120f) % 360f
                drawArc(
                    color = if (idx == 1) palette.teal.copy(alpha = 0.72f) else palette.stone.copy(alpha = 0.78f),
                    startAngle = sweepStart,
                    sweepAngle = 56f,
                    useCenter = false,
                    topLeft = Offset(cx - rx, cy - ry),
                    size = androidx.compose.ui.geometry.Size(rx * 2f, ry * 2f),
                    style = Stroke(width = 2.6f, cap = StrokeCap.Round),
                )
            }

            // 锦鲤下方竖向光柱（.pt-core::after）
            val pillarTop = cy - size.height * 0.18f
            drawLine(
                brush = Brush.verticalGradient(
                    colors = listOf(palette.stone.copy(alpha = 0.85f), Color.Transparent),
                    startY = pillarTop,
                    endY = cy,
                ),
                start = Offset(cx, pillarTop),
                end = Offset(cx, cy),
                strokeWidth = 3f,
                cap = StrokeCap.Round,
            )
        }

        // 锦鲤居中悬停在光柱顶（zIndex = 100f，后半环头像自动藏在鱼后、前半环浮在鱼前）
        val fishSize = DesignTokens.Layout.playerCoverDp
        Image(
            painter = painterResource(id = R.drawable.fish_mark),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .zIndex(100f)
                .size(fishSize)
                .offset(
                    x = centerX - fishSize / 2f,
                    y = centerY - fishSize * 1.05f + DesignTokens.Layout.dockCapsulePaddingDp * bob,
                )
                .graphicsLayer { rotationZ = -3f * bob },
        )

        // 3 圈轨道上的同路人头像与空位点（精确近大远小 3D 透视 + zIndex）
        slots.forEach { (ringIdx, baseAngle, mate) ->
            val (rFrac, speed, _) = ringSpecs[ringIdx]
            val theta = ((baseAngle + phase * speed) * 2.0 * PI)
            val rx = stageW * rFrac
            val k = ((sin(theta).toFloat() + 1f) * 0.5f).coerceIn(0f, 1f) // 0=背面最远, 1=正面最近
            val scale = 0.70f + 0.30f * k
            val dx = rx * cos(theta).toFloat()
            val dy = rx * sin(theta).toFloat() * flat
            val depthZ = k * 200f

            if (mate != null) {
                val baseSize = when (ringIdx) {
                    0 -> DesignTokens.Layout.nowBarCoverSizeDp
                    1 -> DesignTokens.Layout.dockLensRadiusDp
                    else -> DesignTokens.Layout.controlSecondaryIconDp
                }
                PartnerAvatarFace(
                    id = mate.raw.id,
                    name = mate.raw.name,
                    avatar = mate.raw.avatar,
                    size = baseSize,
                    borderColor = palette.bg.copy(alpha = 0.85f),
                    borderWidth = DesignTokens.Glass.borderWidth * 1.5f,
                    modifier = Modifier
                        .zIndex(depthZ)
                        .offset(
                            x = centerX + dx - baseSize / 2f,
                            y = centerY + dy - baseSize / 2f,
                        )
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            alpha = 0.72f + 0.28f * k
                        }
                        .clickable { onPick(mate) },
                )
            } else {
                val dotSize = DesignTokens.Layout.trackCoverRadiusDp
                Box(
                    modifier = Modifier
                        .zIndex(depthZ)
                        .size(dotSize)
                        .offset(
                            x = centerX + dx - dotSize / 2f,
                            y = centerY + dy - dotSize / 2f,
                        )
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            alpha = 0.25f + 0.35f * k
                        }
                        .clip(CircleShape)
                        .background(palette.ink3.copy(alpha = 0.45f)),
                )
            }
        }
    }
}

@Composable
private fun PartnerAvatarChip(
    mate: PartnerMate,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    PartnerAvatarFace(
        id = mate.raw.id,
        name = mate.raw.name,
        avatar = mate.raw.avatar,
        size = DesignTokens.Layout.trackCoverSizeDp,
        borderColor = palette.line,
        borderWidth = DesignTokens.Glass.borderWidth,
        modifier = modifier,
    )
}
