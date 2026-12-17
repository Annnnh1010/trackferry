package com.trackferry.nativeapp.stage

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.trackferry.nativeapp.R
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.player.PlaybackClock
import com.trackferry.nativeapp.ui.LocalTabActive
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private object FishAtlasCache {
    @Volatile
    private var cached: ImageBitmap? = null

    fun get(context: Context): ImageBitmap? {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: runCatching {
                // inScaled = false 确保按原始 1024×1024 解码，绝不因高分屏缩放暴涨为 64MB 巨型纹理
                val opts = BitmapFactory.Options().apply { inScaled = false }
                BitmapFactory.decodeResource(context.applicationContext.resources, R.drawable.fish_atlas, opts)
                    ?.asImageBitmap()
            }.getOrNull()?.also { cached = it }
        }
    }
}

/**
 * 小鱼进度条：
 * - 左右 36dp 等宽数字时间（13sp, tnum），左侧时间仅整秒变化时独立更新，不触发外层重组；
 * - 中间 3dp 细轨道 + 青→蜜桃渐变已播条；
 * - 进度点上是正版 `fish_atlas.webp` 精灵图，复刻 `Fish.tsx` 的竖向切片水纱摆尾算法；
 * - 进度与游动全部在 Canvas 绘制阶段按帧计算，静止或后台 Tab 彻底停帧（0 耗电 0 重组）。
 */
@Composable
fun FishProgressBar(
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    isScrubbing: Boolean,
    onBeginScrub: (Long) -> Unit,
    onUpdateScrub: (Long) -> Unit,
    onCommitScrub: (Long) -> Unit,
    modifier: Modifier = Modifier,
    clockAnchor: PlaybackClock? = null,
    overridePositionMs: Long? = null,
    estimated: Boolean = false,
    isWaiting: Boolean = false,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val tabActive = LocalTabActive.current

    val fishAtlas = remember(context) { FishAtlasCache.get(context) }

    var phase by remember { mutableFloatStateOf(0f) }
    var shimmerFrac by remember { mutableFloatStateOf(0f) }
    var trackWidthPx by remember { mutableIntStateOf(1) }

    // 仅在前台可见且正在播放/拖动/取流缓冲时驱动 60/120fps 绘制阶段插值；暂停/后台 Tab 立即停帧
    LaunchedEffect(tabActive, isPlaying, isScrubbing, isWaiting, clockAnchor) {
        if (!tabActive || (!isPlaying && !isScrubbing && !isWaiting)) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    val speed = if (isScrubbing) 4.2f else 2.1f
                    phase = (phase + dt * speed) % (2f * PI.toFloat())
                    if (isWaiting) {
                        shimmerFrac = (shimmerFrac + dt / 1.75f) % 1f
                    }
                }
                lastNanos = now
            }
        }
    }

    val safeDuration = durationMs.coerceAtLeast(1L)

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FishElapsedTimeText(
            fallbackPositionMs = positionMs,
            clockAnchor = clockAnchor,
            overridePositionMs = overridePositionMs,
            tabActive = tabActive,
            isPlaying = isPlaying,
            estimated = estimated,
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .height(36.dp)
                .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
                .pointerInput(safeDuration) {
                    detectTapGestures { offset ->
                        val ratio = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        onCommitScrub((ratio * safeDuration).toLong())
                    }
                }
                .pointerInput(safeDuration) {
                    var dragX = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragX = offset.x
                            val ratio = (dragX / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            onBeginScrub((ratio * safeDuration).toLong())
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            dragX = (dragX + dragAmount).coerceIn(0f, trackWidthPx.toFloat())
                            val ratio = (dragX / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            onUpdateScrub((ratio * safeDuration).toLong())
                        },
                        onDragEnd = {
                            val ratio = (dragX / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            onCommitScrub((ratio * safeDuration).toLong())
                        },
                        onDragCancel = {
                            val ratio = (dragX / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            onCommitScrub((ratio * safeDuration).toLong())
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(36.dp)) {
                val curPhase = phase
                val livePosMs = overridePositionMs
                    ?: clockAnchor?.positionAt(System.currentTimeMillis())
                    ?: positionMs
                val fraction = (livePosMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                val trackH = 3.dp.toPx()
                val cy = size.height / 2f
                val corner = CornerRadius(trackH / 2f, trackH / 2f)

                // 未播底轨
                drawRoundRect(
                    color = palette.line,
                    topLeft = Offset(0f, cy - trackH / 2f),
                    size = Size(size.width, trackH),
                    cornerRadius = corner,
                )

                // 已播渐变条（青 → 蜜桃）
                val activeW = (size.width * fraction).coerceIn(0f, size.width)
                if (activeW > 1f) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(palette.teal, palette.peach),
                            startX = 0f,
                            endX = size.width.coerceAtLeast(1f),
                        ),
                        topLeft = Offset(0f, cy - trackH / 2f),
                        size = Size(activeW, trackH),
                        cornerRadius = corner,
                    )
                }

                // 取流等待态：水下微光柔和掠过整条轨道（1:1 复刻 ferry.css:186-206 .swim-shimmer）
                if (isWaiting && size.width > 1f) {
                    val bandW = size.width * 0.38f
                    val startX = -bandW + (size.width + bandW * 2f) * shimmerFrac
                    val clampedLeft = startX.coerceIn(0f, size.width)
                    val clampedRight = (startX + bandW).coerceIn(0f, size.width)
                    if (clampedRight > clampedLeft) {
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                0.00f to Color.Transparent,
                                0.45f to palette.teal.copy(alpha = 0.42f),
                                0.72f to palette.stone.copy(alpha = 0.52f),
                                1.00f to Color.Transparent,
                                startX = startX,
                                endX = startX + bandW,
                            ),
                            topLeft = Offset(clampedLeft, cy - trackH / 2f),
                            size = Size(clampedRight - clampedLeft, trackH),
                            cornerRadius = corner,
                        )
                    }
                }

                // 进度点游动小鱼（精确移植 Fish.tsx 切片摆尾算法）
                val atlas = fishAtlas
                if (atlas != null) {
                    val fishSizePx = 30.dp.toPx()
                    val cellW = atlas.width / 2
                    val cellH = atlas.height / 2
                    // 拖动时切换到 dart 帧（左下），播放用 idle（左上）
                    val cellCol = 0
                    val cellRow = if (isScrubbing) 1 else 0
                    val srcBaseX = cellCol * cellW
                    val srcBaseY = cellRow * cellH

                    val fishLeft = (activeW - fishSizePx * 0.62f).coerceIn(-fishSizePx * 0.25f, (size.width - fishSizePx * 0.75f).coerceAtLeast(-fishSizePx * 0.25f))
                    val fishTop = cy - fishSizePx * 0.52f
                    val strips = 22
                    val amp = if (isScrubbing) 0.045f else if (isPlaying) 0.032f else 0.015f

                    for (i in 0 until strips) {
                        val a = (i * fishSizePx / strips).roundToInt()
                        val b = ((i + 1) * fishSizePx / strips).roundToInt()
                        val back = 1f - i.toFloat() / (strips - 1).toFloat()
                        val yWave = amp * fishSizePx * back.pow(1.7f) * sin(curPhase - back * 3.6f)
                        val srcX = srcBaseX + (i * cellW / strips)
                        val srcW = ((i + 1) * cellW / strips - (i * cellW / strips)).coerceAtLeast(1)

                        drawImage(
                            image = atlas,
                            srcOffset = IntOffset(srcX, srcBaseY),
                            srcSize = IntSize(srcW, cellH),
                            dstOffset = IntOffset((fishLeft + a).roundToInt(), (fishTop + yWave).roundToInt()),
                            dstSize = IntSize((b - a).coerceAtLeast(1), fishSizePx.roundToInt()),
                        )
                    }
                } else {
                    drawCircle(
                        color = palette.peach,
                        radius = 5.dp.toPx(),
                        center = Offset(activeW, cy),
                    )
                }
            }
        }

        Text(
            text = formatDuration(safeDuration),
            color = palette.ink2,
            style = TextStyle(
                fontSize = DesignTokens.TypeSize.caption,
                lineHeight = DesignTokens.TypeSize.captionLineHeight,
                fontFeatureSettings = "tnum",
            ),
            textAlign = TextAlign.End,
            modifier = Modifier.width(38.dp),
        )
    }
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}

/**
 * 独立时间文字组件：仅在整秒数发生变化时重组这一个 38dp Text，彻底隔离高频时钟。
 */
@Composable
private fun FishElapsedTimeText(
    fallbackPositionMs: Long,
    clockAnchor: PlaybackClock?,
    overridePositionMs: Long?,
    tabActive: Boolean,
    isPlaying: Boolean,
    estimated: Boolean = false,
) {
    val palette = LocalPalette.current
    var displayedSec by remember {
        mutableLongStateOf(((overridePositionMs ?: clockAnchor?.positionAt(System.currentTimeMillis()) ?: fallbackPositionMs) / 1000L).coerceAtLeast(0L))
    }

    LaunchedEffect(overridePositionMs, clockAnchor, fallbackPositionMs, tabActive, isPlaying) {
        val current = overridePositionMs ?: clockAnchor?.positionAt(System.currentTimeMillis()) ?: fallbackPositionMs
        displayedSec = (current / 1000L).coerceAtLeast(0L)
        if (overridePositionMs != null || clockAnchor == null || !tabActive || !isPlaying) return@LaunchedEffect
        while (true) {
            delay(250L)
            val sec = (clockAnchor.positionAt(System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            if (sec != displayedSec) displayedSec = sec
        }
    }

    Text(
        text = if (estimated) "≈${formatDuration(displayedSec * 1000L)}" else formatDuration(displayedSec * 1000L),
        color = palette.ink2,
        style = TextStyle(
            fontSize = DesignTokens.TypeSize.caption,
            lineHeight = DesignTokens.TypeSize.captionLineHeight,
            fontFeatureSettings = "tnum",
        ),
        textAlign = TextAlign.Start,
        modifier = Modifier.width(if (estimated) DesignTokens.Layout.trackCoverSizeDp else DesignTokens.Layout.sheetHandleWidthDp),
    )
}
