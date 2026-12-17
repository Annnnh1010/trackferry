package com.trackferry.nativeapp.stage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import com.trackferry.nativeapp.design.LocalPalette

/**
 * 32 段出声对齐实时频谱叠层：清透青→蜜桃竖条，不喧宾夺主。
 */
@Composable
fun SpectrumOverlay(
    bands: FloatArray,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp),
    ) {
        val count = bands.size.coerceAtLeast(1)
        val gap = 3.dp.toPx()
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
        val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
        val brush = Brush.verticalGradient(
            colors = listOf(palette.peach.copy(alpha = 0.72f), palette.teal.copy(alpha = 0.42f)),
        )
        for (i in 0 until count) {
            val v = bands[i].coerceIn(0.05f, 1f)
            val h = size.height * v
            val x = i * (barWidth + gap)
            drawRoundRect(
                brush = brush,
                topLeft = Offset(x, size.height - h),
                size = Size(barWidth, h),
                cornerRadius = radius,
            )
        }
    }
}
