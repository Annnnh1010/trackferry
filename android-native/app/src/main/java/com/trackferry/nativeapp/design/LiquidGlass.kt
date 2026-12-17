package com.trackferry.nativeapp.design

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import kotlin.math.roundToInt

/** 全局实时背景模糊采样源状态，由根容器通过 `Modifier.hazeSource` 挂载并提供。 */
val LocalHazeState = staticCompositionLocalOf<HazeState?> { null }

/** 弹窗专用整屏模糊采样源（包含底部 Dock 与迷你播放条，仅弹窗打开时生效，平时零开销）。 */
val LocalSheetHazeState = staticCompositionLocalOf<HazeState?> { null }
val LocalDialogDepth = staticCompositionLocalOf<androidx.compose.runtime.MutableIntState?> { null }

@Composable
internal fun dialogBackdrop(visible: Boolean): Boolean {
    val depth = LocalDialogDepth.current
    val dialog = (LocalView.current.parent as? DialogWindowProvider)?.window
    if (!visible || dialog == null || depth == null) return false
    DisposableEffect(dialog, depth) {
        depth.intValue++
        onDispose { depth.intValue-- }
    }
    return true
}

/** 是否启用实时液态玻璃背景模糊（中/高画质档开启，省电档或低版本自动降级）。 */
val LocalGlassBlurEnabled = staticCompositionLocalOf { true }

/**
 * 液态玻璃容器：
 * - `refraction = true`（API 33+）：启用原生 AGSL 柔光玻璃凸透镜折射着色器（背景独立层：低雾高透 + 球面边缘折射 + RGB 色散 + 1.48x 饱和度 + 费涅尔柔和内光带，前景文字图标 100% 锐利不变形）；
 * - `refraction = false`：轻量柔雾玻璃，兼顾大列表与折叠卡 120Hz 满帧流畅度。
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(DesignTokens.Layout.dockCapsuleRadiusDp),
    elevation: Dp = 10.dp,
    fillOverride: Color? = null,
    blurRadius: Dp = DesignTokens.Glass.blurRadius,
    refraction: Boolean = false,
    refractionRadius: Dp = DesignTokens.Layout.dockCapsuleRadiusDp,
    refractionTintAlpha: Float? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val p = LocalPalette.current
    val fill = fillOverride ?: p.glassFill
    val hazeState = LocalHazeState.current
    val blurEnabled = LocalGlassBlurEnabled.current
    val useRealBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        hazeState != null &&
        blurEnabled &&
        blurRadius > 0.dp
    val useRefraction = refraction && useRealBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    val shadowModifier = if (elevation > 0.dp) {
        Modifier.shadow(
            elevation = elevation,
            shape = shape,
            ambientColor = Color.Black.copy(alpha = if (p.isDark) 0.24f else 0.08f),
            spotColor = Color.Black.copy(alpha = if (p.isDark) 0.30f else 0.10f),
        )
    } else {
        Modifier
    }

    if (useRefraction) {
        val density = LocalDensity.current
        var boxSize by remember { mutableStateOf(IntSize.Zero) }
        val cornerPx = with(density) { refractionRadius.toPx() }
        val surfaceColor = fill.copy(alpha = 1f)
        val resolvedTintAlpha = refractionTintAlpha ?: if (p.isDark) 0.14f else 0.20f
        val lensBlur = if (blurRadius > 12.dp) 9.dp else 3.5.dp
        val lensHazeStyle = remember(lensBlur) {
            HazeStyle(
                backgroundColor = Color.Transparent,
                blurRadius = lensBlur,
                tint = HazeTint(Color.Transparent),
                noiseFactor = 0f,
            )
        }
        @Suppress("NewApi")
        val lensRenderEffect = remember(boxSize, cornerPx, p.isDark, resolvedTintAlpha, surfaceColor) {
            LiquidGlassRefraction.createEffect(
                widthPx = boxSize.width.toFloat(),
                heightPx = boxSize.height.toFloat(),
                cornerRadiusPx = cornerPx,
                isDark = p.isDark,
                tintAlpha = resolvedTintAlpha,
                surfaceColor = surfaceColor,
            )
        }

        Box(
            modifier = modifier
                .then(shadowModifier)
                .clip(shape)
                .background(surfaceColor)
                .onSizeChanged { boxSize = it },
        ) {
            // 纯背景光学折射层：仅作用于实时采样的背景纹理，绝不影响前景文字与图标清晰度
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        renderEffect = lensRenderEffect
                    }
                    .hazeEffect(state = hazeState!!, style = lensHazeStyle),
            )
            // 前景内容层
            content()
        }
        return
    }

    val surfaceBackdropModifier = if (useRealBlur) {
        val hazeStyle = remember(p.isDark, blurRadius, fill) {
            HazeStyle(
                backgroundColor = Color.Transparent,
                blurRadius = blurRadius,
                tint = HazeTint(fill),
                noiseFactor = 0f,
            )
        }
        Modifier.hazeEffect(state = hazeState!!, style = hazeStyle)
    } else {
        Modifier.background(fill)
    }

    Box(
        modifier = modifier
            .then(shadowModifier)
            .clip(shape)
            .then(surfaceBackdropModifier)
            .drawWithContent {
                // 内部顶部微弱镜面反光层：柔和温润，杜绝硬切横线与塑料亮带
                val sheenHeight = minOf(size.height * 0.42f, DesignTokens.Layout.playerCoverDp.toPx())
                if (sheenHeight > 1f) {
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to p.glassTopHighlight.copy(alpha = if (p.isDark) 0.065f else 0.26f),
                            0.45f to p.glassTopHighlight.copy(alpha = if (p.isDark) 0.018f else 0.07f),
                            1.0f to Color.Transparent,
                            startY = 0f,
                            endY = sheenHeight,
                        ),
                        size = size.copy(height = sheenHeight),
                    )
                }
                drawContent()

                // 温润极细发丝玻璃边（对角微光，贴合边缘不生硬、无锯齿毛刺）
                val strokePx = (DesignTokens.Glass.borderWidth.toPx() * 0.85f).coerceAtLeast(1f)
                val insetPx = strokePx * 0.5f
                val rimStops = if (p.isDark) {
                    arrayOf(
                        0.00f to Color.White.copy(alpha = 0.22f),
                        0.16f to Color.White.copy(alpha = 0.10f),
                        0.36f to Color.White.copy(alpha = 0.04f),
                        0.56f to Color.White.copy(alpha = 0.025f),
                        0.76f to Color.White.copy(alpha = 0.055f),
                        1.00f to Color.White.copy(alpha = 0.14f),
                    )
                } else {
                    arrayOf(
                        0.00f to Color.White.copy(alpha = 0.72f),
                        0.18f to Color.White.copy(alpha = 0.38f),
                        0.40f to Color.White.copy(alpha = 0.08f),
                        0.60f to Color.White.copy(alpha = 0.05f),
                        0.82f to Color.White.copy(alpha = 0.30f),
                        1.00f to Color.White.copy(alpha = 0.60f),
                    )
                }
                val rimBrush = Brush.linearGradient(
                    colorStops = rimStops,
                    start = Offset(size.width * 0.12f, 0f),
                    end = Offset(size.width * 0.88f, size.height),
                )
                val innerSize = Size(
                    width = (size.width - insetPx * 2f).coerceAtLeast(1f),
                    height = (size.height - insetPx * 2f).coerceAtLeast(1f),
                )
                inset(horizontal = insetPx, vertical = insetPx) {
                    val innerOutline = shape.createOutline(innerSize, layoutDirection, this)
                    when (innerOutline) {
                        is Outline.Rounded -> {
                            val rr = innerOutline.roundRect
                            if (!p.isDark) {
                                drawRoundRect(
                                    color = p.line.copy(alpha = 0.20f),
                                    topLeft = Offset(rr.left, rr.top),
                                    size = Size(rr.width, rr.height),
                                    cornerRadius = CornerRadius(rr.topLeftCornerRadius.x, rr.topLeftCornerRadius.y),
                                    style = Stroke(width = strokePx),
                                )
                            }
                            drawRoundRect(
                                brush = rimBrush,
                                topLeft = Offset(rr.left, rr.top),
                                size = Size(rr.width, rr.height),
                                cornerRadius = CornerRadius(rr.topLeftCornerRadius.x, rr.topLeftCornerRadius.y),
                                style = Stroke(width = strokePx),
                            )
                        }
                        else -> {
                            if (!p.isDark) {
                                drawOutline(
                                    outline = innerOutline,
                                    color = p.line.copy(alpha = 0.20f),
                                    style = Stroke(width = strokePx),
                                )
                            }
                            drawOutline(
                                outline = innerOutline,
                                brush = rimBrush,
                                style = Stroke(width = strokePx),
                            )
                        }
                    }
                }
            },
        content = content,
    )
}

/**
 * 非首页滚动列表底部柔和渐变承托：
 * 让悬浮在列表之上的液态玻璃 MiniNowBar 与 Dock 保持通透光学质感，同时不被底下滚过的文字干扰阅读。
 */
@Composable
fun BottomGlassScrim(
    modifier: Modifier = Modifier,
    height: Dp = 186.dp,
) {
    val p = LocalPalette.current
    val base = if (p.isDark) p.bg else p.waterBot
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height + navBottom)
            .background(
                Brush.verticalGradient(
                    0.00f to Color.Transparent,
                    0.45f to base.copy(alpha = if (p.isDark) 0.18f else 0.22f),
                    0.80f to base.copy(alpha = if (p.isDark) 0.42f else 0.48f),
                    1.00f to base.copy(alpha = if (p.isDark) 0.62f else 0.66f),
                )
            ),
    )
}

/**
 * 液态玻璃底部抽屉：四周 8dp 悬空、圆角 34dp、顶部 38dp×5dp 拖拽条、
 * 支持多级导航返回按钮与下拉手势关闭，内容区限制最大高度为 76% 屏幕高度（上限 580dp）。
 */
@Composable
fun GlassBottomSheet(
    visible: Boolean,
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    headerAction: (@Composable () -> Unit)? = null,
    showBack: Boolean = false,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalPalette.current
    val configuration = LocalConfiguration.current
    val maxSheetHeight = remember(configuration.screenHeightDp) {
        (configuration.screenHeightDp * 0.86f).dp.coerceAtMost(740.dp)
    }
    val dragOffsetY = remember { Animatable(0f) }
    val dragScope = rememberCoroutineScope()
    LaunchedEffect(visible) {
        if (!visible) dragOffsetY.snapTo(0f)
    }

    // 若位于 Dialog 窗口内，关闭 Android 系统默认深黑 dim，仅保留下方轻柔玻璃遮罩
    (LocalView.current.parent as? DialogWindowProvider)?.window?.setDimAmount(0f)

    val external = dialogBackdrop(visible)
    val hazeState = if (external) null else LocalSheetHazeState.current
    val hasRealBlur = external && LocalDialogDepth.current?.intValue == 1 ||
        hazeState != null && LocalGlassBlurEnabled.current
    val sheetTint = p.sheetSolid.copy(alpha = if (!hasRealBlur) 1f else if (p.isDark) 0.72f else 0.66f)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(220, easing = FastOutSlowInEasing)),
        exit = fadeOut(tween(180, easing = FastOutSlowInEasing)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (p.isDark) 0.36f else 0.18f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val sheetShape = RoundedCornerShape(DesignTokens.Layout.sheetHandleWidthDp)
            androidx.compose.runtime.CompositionLocalProvider(LocalHazeState provides hazeState) {
                LiquidGlassSurface(
                    shape = sheetShape,
                    elevation = 0.dp,
                    fillOverride = sheetTint,
                    blurRadius = DesignTokens.Glass.sheetBlurRadius,
                    modifier = Modifier
                        .animateEnterExit(
                            enter = slideInVertically(
                                animationSpec = spring(
                                    dampingRatio = 0.84f,
                                    stiffness = Spring.StiffnessMediumLow,
                                ),
                                initialOffsetY = { (it * 0.45f).roundToInt() },
                            ) + fadeIn(tween(180)),
                            exit = slideOutVertically(
                                animationSpec = tween(200, easing = FastOutSlowInEasing),
                                targetOffsetY = { (it * 0.5f).roundToInt() },
                            ) + fadeOut(tween(150)),
                        )
                        .widthIn(max = DesignTokens.Layout.updateGateMaxWidthDp + DesignTokens.Layout.updateGateRingDp)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                        .padding(horizontal = DesignTokens.Layout.trackCoverRadiusDp, vertical = DesignTokens.Layout.trackCoverRadiusDp)
                        .heightIn(max = maxSheetHeight)
                        .offset { IntOffset(0, dragOffsetY.value.roundToInt().coerceAtLeast(0)) }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onDragEnd = {
                                    if (dragOffsetY.value > 140f) {
                                        onDismiss()
                                    } else {
                                        dragScope.launch {
                                            dragOffsetY.animateTo(
                                                targetValue = 0f,
                                                animationSpec = spring(dampingRatio = 0.76f, stiffness = 460f),
                                            )
                                        }
                                    }
                                },
                                onDragCancel = {
                                    dragScope.launch {
                                        dragOffsetY.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(dampingRatio = 0.76f, stiffness = 460f),
                                        )
                                    }
                                },
                                onVerticalDrag = { _, dragAmount ->
                                    val next = (dragOffsetY.value + dragAmount).coerceAtLeast(0f)
                                    dragScope.launch { dragOffsetY.snapTo(next) }
                                },
                            )
                        },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize(animationSpec = TfMotion.sheetSpring())
                            .padding(horizontal = DesignTokens.Layout.gutterDp, vertical = 12.dp),
                    ) {
                        // 顶部手势条
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(DesignTokens.Layout.sheetHandleWidthDp)
                                    .height(DesignTokens.Layout.sheetHandleHeightDp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(p.ink3.copy(alpha = 0.45f)),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (showBack) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(p.ink.copy(alpha = 0.11f))
                                        .clickable { (onBack ?: onDismiss).invoke() },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    TfVectorIcon(icon = TfIcon.Back, tint = p.ink, size = 16.dp)
                                }
                                Spacer(Modifier.width(10.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = title,
                                    color = p.ink,
                                    fontSize = DesignTokens.TypeSize.sheetTitle,
                                    lineHeight = DesignTokens.TypeSize.sheetTitleLineHeight,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!subtitle.isNullOrBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = subtitle,
                                        color = p.ink2,
                                        fontSize = DesignTokens.TypeSize.caption,
                                        lineHeight = DesignTokens.TypeSize.captionLineHeight,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (headerAction != null) {
                                Spacer(Modifier.width(8.dp))
                                headerAction()
                            }
                            Spacer(Modifier.width(8.dp))
                            // 右侧 34dp 圆形关闭按钮（关闭整个弹窗栈）
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(p.ink.copy(alpha = 0.11f))
                                    .clickable(onClick = onDismiss),
                                contentAlignment = Alignment.Center,
                            ) {
                                TfVectorIcon(icon = TfIcon.Close, tint = p.ink2, size = 15.dp)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                        ) {
                            content()
                        }
                    }
                }
            }
        }
    }
}

/** 轻量物理按压微缩放反馈（纯 graphicsLayer 零重组）：用于按钮、卡片入口、播控键。 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    scaleDown: Float = 0.965f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) scaleDown else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 560f),
        label = "PressScale",
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
