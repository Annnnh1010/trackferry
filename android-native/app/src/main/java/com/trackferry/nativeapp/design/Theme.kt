package com.trackferry.nativeapp.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.launch

val LocalPalette = staticCompositionLocalOf { DesignTokens.NightPalette }

/**
 * 全局零方块按压反馈（彻底替代 Compose 默认画黑方块的 DefaultDebugIndication）：
 * - 按下时不绘制任何矩形/色块遮罩，从根源杜绝圆形、胶囊与玻璃按钮出现灰色方块；
 * - 按元素尺寸自适应克制弹性微缩放，贴合 iOS / 液态玻璃原生按压手感，松手弹簧回弹。
 */
private object TrackFerryPressIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        TrackFerryPressNode(interactionSource)

    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = System.identityHashCode(this)
}

private class TrackFerryPressNode(
    private val interactionSource: InteractionSource,
) : Modifier.Node(), DrawModifierNode {
    private val pressAmount = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        launch {
                            pressAmount.animateTo(1f, animationSpec = tween(durationMillis = 80))
                        }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        launch {
                            pressAmount.animateTo(
                                targetValue = 0f,
                                animationSpec = spring(dampingRatio = 0.72f, stiffness = 560f),
                            )
                        }
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val p = pressAmount.value
        if (p <= 0.001f) {
            drawContent()
            return
        }
        val maxDim = size.maxDimension
        val targetScale = when {
            maxDim <= 200f -> 0.94f
            maxDim <= 480f -> 0.972f
            else -> 0.988f
        }
        val s = 1f - (1f - targetScale) * p
        scale(scaleX = s, scaleY = s, pivot = center) {
            this@draw.drawContent()
        }
        if (pressAmount.isRunning) {
            invalidateDraw()
        }
    }
}

@Composable
fun TrackFerryTheme(
    preset: ThemePreset,
    content: @Composable () -> Unit,
) {
    val palette = DesignTokens.paletteFor(preset)
    CompositionLocalProvider(
        LocalPalette provides palette,
        LocalIndication provides TrackFerryPressIndication,
    ) {
        content()
    }
}
