package com.trackferry.nativeapp.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.trackferry.nativeapp.model.PlayMode

/**
 * 将 `DesignTokens.Icons` 中的 24x24 SVG Path 字符串直接渲染为清晰矢量图标。
 */
@Composable
fun SvgPathIcon(
    pathData: String,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    strokeWidthDp: Dp = 1.75.dp,
    filled: Boolean = false,
) {
    val parsedPath = remember(pathData) {
        PathParser().parsePathString(pathData).toPath()
    }
    Canvas(modifier = modifier.size(size)) {
        val sx = this.size.width / 24f
        val sy = this.size.height / 24f
        scale(scaleX = sx, scaleY = sy, pivot = Offset.Zero) {
            if (filled) {
                drawPath(path = parsedPath, color = tint, style = Fill)
            } else {
                drawPath(
                    path = parsedPath,
                    color = tint,
                    style = Stroke(
                        width = strokeWidthDp.toPx() / sx,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }
    }
}

enum class TfIcon {
    Play, Pause, Prev, Next, Queue,
    HeartOutline, HeartFilled, AddToPlaylist,
    Volume, Equalizer, Cast, Comment, LyricOffset,
    Back, ChevronDown, ChevronRight, Close, Check,
    Spectrum, Sliders, Download, Trash, DragHandle, Plus,
    Wifi, Refresh, Search, MoreDots, Shuffle, Repeat, RepeatOne,
    Wake, FlowRoute, Mute,
}

@Composable
fun TfVectorIcon(
    icon: TfIcon,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    strokeWidthDp: Dp = 1.8.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension / 24f
        val sw = strokeWidthDp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (icon) {
            TfIcon.Play -> {
                val p = Path().apply {
                    moveTo(7.2f * s, 4.6f * s)
                    lineTo(19.6f * s, 12f * s)
                    lineTo(7.2f * s, 19.4f * s)
                    close()
                }
                drawPath(p, color = tint, style = Fill)
            }
            TfIcon.Pause -> {
                val w = 3.6f * s
                val h = 14.4f * s
                val y = 4.8f * s
                drawRoundRect(tint, Offset(6.2f * s, y), Size(w, h), CornerRadius(1.4f * s))
                drawRoundRect(tint, Offset(14.2f * s, y), Size(w, h), CornerRadius(1.4f * s))
            }
            TfIcon.Prev -> {
                drawLine(tint, Offset(5.5f * s, 6f * s), Offset(5.5f * s, 18f * s), sw * 1.15f, StrokeCap.Round)
                val p = Path().apply {
                    moveTo(18.2f * s, 6.2f * s)
                    lineTo(8.8f * s, 12f * s)
                    lineTo(18.2f * s, 17.8f * s)
                    close()
                }
                drawPath(p, tint, style = Fill)
            }
            TfIcon.Next -> {
                drawLine(tint, Offset(18.5f * s, 6f * s), Offset(18.5f * s, 18f * s), sw * 1.15f, StrokeCap.Round)
                val p = Path().apply {
                    moveTo(5.8f * s, 6.2f * s)
                    lineTo(15.2f * s, 12f * s)
                    lineTo(5.8f * s, 17.8f * s)
                    close()
                }
                drawPath(p, tint, style = Fill)
            }
            TfIcon.Queue -> {
                drawLine(tint, Offset(4f * s, 6.5f * s), Offset(15f * s, 6.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(4f * s, 12f * s), Offset(13f * s, 12f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(4f * s, 17.5f * s), Offset(10f * s, 17.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(17.5f * s, 10f * s), Offset(17.5f * s, 17.5f * s), sw, StrokeCap.Round)
                drawCircle(tint, 2.1f * s, Offset(15.6f * s, 17.5f * s))
            }
            TfIcon.HeartOutline, TfIcon.HeartFilled -> {
                val p = Path().apply {
                    moveTo(12f * s, 19.8f * s)
                    cubicTo(5.2f * s, 14.8f * s, 3.2f * s, 11.2f * s, 3.2f * s, 8.2f * s)
                    cubicTo(3.2f * s, 5.4f * s, 5.4f * s, 3.6f * s, 8.0f * s, 3.6f * s)
                    cubicTo(9.8f * s, 3.6f * s, 11.2f * s, 4.5f * s, 12f * s, 5.9f * s)
                    cubicTo(12.8f * s, 4.5f * s, 14.2f * s, 3.6f * s, 16.0f * s, 3.6f * s)
                    cubicTo(18.6f * s, 3.6f * s, 20.8f * s, 5.4f * s, 20.8f * s, 8.2f * s)
                    cubicTo(20.8f * s, 11.2f * s, 18.8f * s, 14.8f * s, 12f * s, 19.8f * s)
                    close()
                }
                drawPath(p, tint, style = if (icon == TfIcon.HeartFilled) Fill else stroke)
            }
            TfIcon.AddToPlaylist -> {
                drawLine(tint, Offset(4f * s, 6.5f * s), Offset(16f * s, 6.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(4f * s, 11.5f * s), Offset(16f * s, 11.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(4f * s, 16.5f * s), Offset(11.5f * s, 16.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(17.5f * s, 13.5f * s), Offset(17.5f * s, 19.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(14.5f * s, 16.5f * s), Offset(20.5f * s, 16.5f * s), sw, StrokeCap.Round)
            }
            TfIcon.Volume -> {
                val p = Path().apply {
                    moveTo(4f * s, 9.5f * s)
                    lineTo(8.2f * s, 9.5f * s)
                    lineTo(13f * s, 5.5f * s)
                    lineTo(13f * s, 18.5f * s)
                    lineTo(8.2f * s, 14.5f * s)
                    lineTo(4f * s, 14.5f * s)
                    close()
                }
                drawPath(p, tint, style = stroke)
                drawArc(tint, -42f, 84f, false, Offset(13.5f * s, 8.5f * s), Size(4.5f * s, 7f * s), style = stroke)
                drawArc(tint, -45f, 90f, false, Offset(15.2f * s, 5.8f * s), Size(6f * s, 12.4f * s), style = stroke)
            }
            TfIcon.Equalizer -> {
                drawLine(tint, Offset(6f * s, 4.5f * s), Offset(6f * s, 19.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(12f * s, 4.5f * s), Offset(12f * s, 19.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(18f * s, 4.5f * s), Offset(18f * s, 19.5f * s), sw, StrokeCap.Round)
                drawCircle(tint, 2.2f * s, Offset(6f * s, 15f * s))
                drawCircle(tint, 2.2f * s, Offset(12f * s, 9f * s))
                drawCircle(tint, 2.2f * s, Offset(18f * s, 13.5f * s))
            }
            TfIcon.Cast -> {
                // 严格对齐 web/src/components/SwitchOutput.tsx:16 switchIcon SVG 路径
                val p = Path().apply {
                    moveTo(3f * s, 9.5f * s)
                    lineTo(3f * s, 6.5f * s)
                    quadraticTo(3f * s, 4.5f * s, 5f * s, 4.5f * s)
                    lineTo(19f * s, 4.5f * s)
                    quadraticTo(21f * s, 4.5f * s, 21f * s, 6.5f * s)
                    lineTo(21f * s, 17.5f * s)
                    quadraticTo(21f * s, 19.5f * s, 19f * s, 19.5f * s)
                    lineTo(13.5f * s, 19.5f * s)
                }
                drawPath(p, tint, style = stroke)
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(-3f * s, 13.5f * s),
                    size = Size(12f * s, 12f * s),
                    style = stroke,
                )
                drawArc(
                    color = tint,
                    startAngle = -90f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(0.5f * s, 17f * s),
                    size = Size(5f * s, 5f * s),
                    style = stroke,
                )
            }
            TfIcon.Comment -> {
                drawRoundRect(
                    tint,
                    Offset(3.5f * s, 4.5f * s),
                    Size(17f * s, 12.5f * s),
                    CornerRadius(4f * s),
                    style = stroke,
                )
                drawLine(tint, Offset(7.5f * s, 9.2f * s), Offset(16.5f * s, 9.2f * s), sw * 0.9f, StrokeCap.Round)
                drawLine(tint, Offset(7.5f * s, 12.6f * s), Offset(13.5f * s, 12.6f * s), sw * 0.9f, StrokeCap.Round)
                drawLine(tint, Offset(8f * s, 17f * s), Offset(6f * s, 20f * s), sw, StrokeCap.Round)
            }
            TfIcon.LyricOffset, TfIcon.Sliders -> {
                drawLine(tint, Offset(4f * s, 8f * s), Offset(20f * s, 8f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(4f * s, 16f * s), Offset(20f * s, 16f * s), sw, StrokeCap.Round)
                drawCircle(tint, 2.3f * s, Offset(15.5f * s, 8f * s))
                drawCircle(tint, 2.3f * s, Offset(8.5f * s, 16f * s))
            }
            TfIcon.Back -> {
                val p = Path().apply {
                    moveTo(15f * s, 5.5f * s)
                    lineTo(8.5f * s, 12f * s)
                    lineTo(15f * s, 18.5f * s)
                }
                drawPath(p, tint, style = stroke)
            }
            TfIcon.ChevronDown -> {
                val p = Path().apply {
                    moveTo(6.5f * s, 9.5f * s)
                    lineTo(12f * s, 15f * s)
                    lineTo(17.5f * s, 9.5f * s)
                }
                drawPath(p, tint, style = stroke)
            }
            TfIcon.ChevronRight -> {
                val p = Path().apply {
                    moveTo(9.5f * s, 6.5f * s)
                    lineTo(15f * s, 12f * s)
                    lineTo(9.5f * s, 17.5f * s)
                }
                drawPath(p, tint, style = stroke)
            }
            TfIcon.Close -> {
                drawLine(tint, Offset(6f * s, 6f * s), Offset(18f * s, 18f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(18f * s, 6f * s), Offset(6f * s, 18f * s), sw, StrokeCap.Round)
            }
            TfIcon.Check -> {
                val p = Path().apply {
                    moveTo(5.2f * s, 12.5f * s)
                    lineTo(10f * s, 17.2f * s)
                    lineTo(19f * s, 7.2f * s)
                }
                drawPath(p, tint, style = stroke)
            }
            TfIcon.Spectrum -> {
                drawLine(tint, Offset(5f * s, 15f * s), Offset(5f * s, 19f * s), sw * 1.15f, StrokeCap.Round)
                drawLine(tint, Offset(9.5f * s, 9f * s), Offset(9.5f * s, 19f * s), sw * 1.15f, StrokeCap.Round)
                drawLine(tint, Offset(14.5f * s, 5.5f * s), Offset(14.5f * s, 19f * s), sw * 1.15f, StrokeCap.Round)
                drawLine(tint, Offset(19f * s, 11.5f * s), Offset(19f * s, 19f * s), sw * 1.15f, StrokeCap.Round)
            }
            TfIcon.Download -> {
                drawLine(tint, Offset(12f * s, 4.5f * s), Offset(12f * s, 15f * s), sw, StrokeCap.Round)
                val p = Path().apply {
                    moveTo(7.5f * s, 11f * s)
                    lineTo(12f * s, 15.5f * s)
                    lineTo(16.5f * s, 11f * s)
                }
                drawPath(p, tint, style = stroke)
                drawLine(tint, Offset(5f * s, 19.5f * s), Offset(19f * s, 19.5f * s), sw, StrokeCap.Round)
            }
            TfIcon.Trash -> {
                drawLine(tint, Offset(4.5f * s, 7f * s), Offset(19.5f * s, 7f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(9.5f * s, 4.5f * s), Offset(14.5f * s, 4.5f * s), sw, StrokeCap.Round)
                drawRoundRect(tint, Offset(6.5f * s, 7f * s), Size(11f * s, 12.5f * s), CornerRadius(2f * s), style = stroke)
            }
            TfIcon.DragHandle -> {
                drawLine(tint, Offset(5f * s, 9f * s), Offset(19f * s, 9f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(5f * s, 15f * s), Offset(19f * s, 15f * s), sw, StrokeCap.Round)
            }
            TfIcon.Wifi -> {
                drawArc(tint, -135f, 90f, false, Offset(3f * s, 6f * s), Size(18f * s, 18f * s), style = stroke)
                drawArc(tint, -135f, 90f, false, Offset(6.5f * s, 9.5f * s), Size(11f * s, 11f * s), style = stroke)
                drawCircle(tint, 1.5f * s, Offset(12f * s, 18f * s))
            }
            TfIcon.Refresh -> {
                drawArc(tint, -45f, 290f, false, Offset(5f * s, 5f * s), Size(14f * s, 14f * s), style = stroke)
                val p = Path().apply {
                    moveTo(16.5f * s, 4.5f * s)
                    lineTo(19.5f * s, 7.5f * s)
                    lineTo(15.5f * s, 9.5f * s)
                }
                drawPath(p, tint, style = stroke)
            }
            TfIcon.Search -> {
                drawCircle(tint, 6.5f * s, Offset(10.8f * s, 10.8f * s), style = stroke)
                drawLine(tint, Offset(15.7f * s, 15.7f * s), Offset(20.3f * s, 20.3f * s), sw, StrokeCap.Round)
            }
            TfIcon.MoreDots -> {
                drawCircle(tint, 1.5f * s, Offset(6f * s, 12f * s))
                drawCircle(tint, 1.5f * s, Offset(12f * s, 12f * s))
                drawCircle(tint, 1.5f * s, Offset(18f * s, 12f * s))
            }
            TfIcon.Repeat, TfIcon.RepeatOne -> {
                drawRepeatIcon(s, tint, stroke, single = icon == TfIcon.RepeatOne)
            }
            TfIcon.Shuffle -> {
                val p1 = Path().apply {
                    moveTo(4f * s, 7.5f * s)
                    lineTo(8.5f * s, 7.5f * s)
                    lineTo(15.5f * s, 16.5f * s)
                    lineTo(19.5f * s, 16.5f * s)
                }
                val p2 = Path().apply {
                    moveTo(4f * s, 16.5f * s)
                    lineTo(8.5f * s, 16.5f * s)
                    lineTo(15.5f * s, 7.5f * s)
                    lineTo(19.5f * s, 7.5f * s)
                }
                drawPath(p1, tint, style = stroke)
                drawPath(p2, tint, style = stroke)
                drawLine(tint, Offset(17.5f * s, 5.5f * s), Offset(19.5f * s, 7.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(17.5f * s, 18.5f * s), Offset(19.5f * s, 16.5f * s), sw, StrokeCap.Round)
            }
            TfIcon.Wake -> {
                // 严格对齐 Deck.tsx:8 icons.wake 麦克风路径
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(9.4f * s, 4f * s),
                    size = Size(5.2f * s, 10f * s),
                    cornerRadius = CornerRadius(2.6f * s),
                    style = stroke,
                )
                drawArc(
                    color = tint,
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(6f * s, 5.5f * s),
                    size = Size(12f * s, 12f * s),
                    style = stroke,
                )
                drawLine(tint, Offset(12f * s, 17.5f * s), Offset(12f * s, 21f * s), sw, StrokeCap.Round)
            }
            TfIcon.FlowRoute -> {
                // 严格对齐 Home.tsx:421 流转分支箭头路径
                val upper = Path().apply {
                    moveTo(4f * s, 7f * s)
                    lineTo(11f * s, 7f * s)
                    cubicTo(14f * s, 7f * s, 14f * s, 17f * s, 17f * s, 17f * s)
                    lineTo(20f * s, 17f * s)
                }
                drawPath(upper, tint, style = stroke)
                drawLine(tint, Offset(4f * s, 17f * s), Offset(9f * s, 17f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(16f * s, 7f * s), Offset(20f * s, 7f * s), sw, StrokeCap.Round)
                val arrowTop = Path().apply {
                    moveTo(17.5f * s, 4.5f * s)
                    lineTo(20f * s, 7f * s)
                    lineTo(17.5f * s, 9.5f * s)
                }
                val arrowBot = Path().apply {
                    moveTo(17.5f * s, 14.5f * s)
                    lineTo(20f * s, 17f * s)
                    lineTo(17.5f * s, 19.5f * s)
                }
                drawPath(arrowTop, tint, style = stroke)
                drawPath(arrowBot, tint, style = stroke)
            }
            TfIcon.Mute -> {
                // 严格对齐 Deck.tsx:10 icons.mute 静音喇叭路径
                val body = Path().apply {
                    moveTo(4f * s, 9.5f * s)
                    lineTo(4f * s, 14.5f * s)
                    lineTo(7.5f * s, 14.5f * s)
                    lineTo(12f * s, 18.5f * s)
                    lineTo(12f * s, 5.5f * s)
                    lineTo(7.5f * s, 9.5f * s)
                    close()
                }
                drawPath(body, tint, style = stroke)
                drawLine(tint, Offset(16f * s, 9.5f * s), Offset(21f * s, 14.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(21f * s, 9.5f * s), Offset(16f * s, 14.5f * s), sw, StrokeCap.Round)
            }
            TfIcon.Plus -> {
                drawLine(tint, Offset(12f * s, 4.5f * s), Offset(12f * s, 19.5f * s), sw, StrokeCap.Round)
                drawLine(tint, Offset(4.5f * s, 12f * s), Offset(19.5f * s, 12f * s), sw, StrokeCap.Round)
            }
        }
    }
}

private fun DrawScope.drawRepeatIcon(s: Float, tint: Color, stroke: Stroke, single: Boolean) {
    val p1 = Path().apply {
        moveTo(17f * s, 4.8f * s)
        lineTo(19.8f * s, 7.5f * s)
        lineTo(17f * s, 10.2f * s)
    }
    val top = Path().apply {
        moveTo(5f * s, 11f * s)
        lineTo(5f * s, 9.2f * s)
        quadraticTo(5f * s, 7.5f * s, 7.2f * s, 7.5f * s)
        lineTo(19.2f * s, 7.5f * s)
    }
    val p2 = Path().apply {
        moveTo(7f * s, 13.8f * s)
        lineTo(4.2f * s, 16.5f * s)
        lineTo(7f * s, 19.2f * s)
    }
    val bot = Path().apply {
        moveTo(19f * s, 13f * s)
        lineTo(19f * s, 14.8f * s)
        quadraticTo(19f * s, 16.5f * s, 16.8f * s, 16.5f * s)
        lineTo(4.8f * s, 16.5f * s)
    }
    drawPath(top, tint, style = stroke)
    drawPath(p1, tint, style = stroke)
    drawPath(bot, tint, style = stroke)
    drawPath(p2, tint, style = stroke)
    if (single) {
        drawLine(tint, Offset(12f * s, 10f * s), Offset(12f * s, 14.2f * s), stroke.width, StrokeCap.Round)
    }
}

fun PlayMode.toIcon(): TfIcon = when (this) {
    PlayMode.Sequential -> TfIcon.Queue
    PlayMode.Loop -> TfIcon.Repeat
    PlayMode.Shuffle -> TfIcon.Shuffle
    PlayMode.RepeatOne -> TfIcon.RepeatOne
}
