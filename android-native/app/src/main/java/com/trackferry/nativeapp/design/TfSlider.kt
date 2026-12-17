package com.trackferry.nativeapp.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp

/**
 * 1:1 复刻 PWA `app.css:973` 的精致纤细滑块：
 * 4dp 圆角细轨 + 16dp 精致纯圆滑块带柔和阴影，彻底取代厚重丑陋的 Material 3 默认大粗块 Slider。
 */
@Composable
fun TfSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    activeColor: Color? = null,
    trackColor: Color? = null,
    thumbColor: Color? = null,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val resolvedActive = activeColor ?: p.ink.copy(alpha = 0.85f)
    val resolvedTrack = trackColor ?: p.ink.copy(alpha = 0.20f)
    val resolvedThumb = thumbColor ?: p.inkBright
    var widthPx by remember { mutableFloatStateOf(1f) }

    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    fun dispatchAt(xPx: Float) {
        val ratio = (xPx / widthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
        onValueChange(valueRange.start + ratio * span)
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(valueRange) {
                detectTapGestures { offset ->
                    dispatchAt(offset.x)
                    onValueChangeFinished?.invoke()
                }
            }
            .pointerInput(valueRange) {
                detectHorizontalDragGestures(
                    onDragEnd = { onValueChangeFinished?.invoke() },
                    onDragCancel = { onValueChangeFinished?.invoke() },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dispatchAt(change.position.x)
                    },
                )
            },
    ) {
        val thumbRadius = 8.dp.toPx()
        val trackHeight = 4.dp.toPx()
        val trackY = size.height / 2f - trackHeight / 2f
        val startX = thumbRadius
        val endX = (size.width - thumbRadius).coerceAtLeast(startX + 1f)
        val usableWidth = endX - startX
        val thumbX = startX + usableWidth * fraction
        val centerY = size.height / 2f
        val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)

        // 底轨
        drawRoundRect(
            color = resolvedTrack,
            topLeft = Offset(startX, trackY),
            size = Size(usableWidth, trackHeight),
            cornerRadius = corner,
        )
        // 已选轨道
        if (fraction > 0.001f) {
            drawRoundRect(
                color = resolvedActive,
                topLeft = Offset(startX, trackY),
                size = Size(usableWidth * fraction, trackHeight),
                cornerRadius = corner,
            )
        }
        // 滑块柔和投影
        drawCircle(
            color = Color.Black.copy(alpha = if (p.isDark) 0.36f else 0.18f),
            radius = thumbRadius + 2.dp.toPx(),
            center = Offset(thumbX, centerY + 1.dp.toPx()),
        )
        // 16dp 纯圆精致滑块
        drawCircle(
            color = resolvedThumb,
            radius = thumbRadius,
            center = Offset(thumbX, centerY),
        )
    }
}
