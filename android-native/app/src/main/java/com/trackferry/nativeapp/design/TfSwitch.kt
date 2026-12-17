package com.trackferry.nativeapp.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState

private val SwitchOutEasing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/**
 * 1:1 复刻 Web `app.css:528` / `1401-1407` 的 `.switch`：
 * 52×30dp 全圆角轨道（关闭 `--switch-track`，开启 `--stone`）+ 24dp 纯圆滑块（3dp 内边距，平滑位移动效）。
 * 彻底替代深色下呈现惨白灰底粗边框的 Material 3 默认 `Switch`。
 */
@Composable
fun TfSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val p = LocalPalette.current
    val trackOff = p.ink.copy(alpha = if (p.isDark) 0.20f else 0.18f)
    val trackColor by animateColorAsState(
        targetValue = if (checked) p.stone else trackOff,
        animationSpec = tween(durationMillis = 250),
        label = "tfSwitchTrack",
    )
    val thumbProgress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = tween(durationMillis = DesignTokens.Motion.easeOutMs, easing = SwitchOutEasing),
        label = "tfSwitchThumb",
    )
    val knobColor = if (p.isDark) p.ink else p.inkBright
    val interactionSource = remember { MutableInteractionSource() }

    val width = DesignTokens.Layout.searchBoxHeightDp // 52dp
    val height = DesignTokens.Layout.controlSecondaryIconDp + DesignTokens.Layout.dockCapsulePaddingDp // 30dp

    Canvas(
        modifier = modifier
            .size(width = width, height = height)
            .alpha(if (enabled) 1f else 0.55f)
            .semantics {
                toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onClick = { onCheckedChange(!checked) },
            ),
    ) {
        val radius = size.height / 2f
        drawRoundRect(
            color = trackColor,
            cornerRadius = CornerRadius(radius, radius),
        )
        val inset = (DesignTokens.Layout.dockCapsulePaddingDp / 2).toPx()
        val knobDiameter = DesignTokens.Layout.controlSecondaryIconDp.toPx()
        val knobRadius = knobDiameter / 2f
        val travel = (size.width - knobDiameter - inset * 2f).coerceAtLeast(0f)
        val cx = inset + knobRadius + travel * thumbProgress
        val cy = size.height / 2f

        if (!p.isDark) {
            drawCircle(
                color = p.inkInv.copy(alpha = 0.14f),
                radius = knobRadius + 1f,
                center = Offset(cx, cy + 1.5f),
            )
        }
        drawCircle(
            color = knobColor,
            radius = knobRadius,
            center = Offset(cx, cy),
        )
    }
}
