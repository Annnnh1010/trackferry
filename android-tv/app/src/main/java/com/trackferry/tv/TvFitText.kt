package com.trackferry.tv

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalTextStyle

/**
 * 一行放下：放不下时把字号往小调（最小到原来的 [shrink] 倍），不换行；
 * 只有缩到最小仍放不下的极长文字才在末尾省略。
 */
@Composable
internal fun FitText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    textAlign: TextAlign? = null,
    shrink: Float = .72f,
) {
    val base = LocalTextStyle.current
    val style = base.merge(TextStyle(color = color, fontWeight = fontWeight, fontFamily = fontFamily,
        letterSpacing = letterSpacing, lineHeight = lineHeight, textAlign = textAlign ?: TextAlign.Unspecified))
    val rawSize = if (fontSize.isSpecified) fontSize else if (base.fontSize.isSpecified) base.fontSize else 14.sp
    val size = if (rawSize.isSp && rawSize.value > 0f) rawSize else 14.sp
    val ratio = shrink.coerceIn(0.1f, 0.99f)
    BasicText(
        text, modifier, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        autoSize = TextAutoSize.StepBased(minFontSize = size * ratio, maxFontSize = size, stepSize = .5.sp),
    )
}
