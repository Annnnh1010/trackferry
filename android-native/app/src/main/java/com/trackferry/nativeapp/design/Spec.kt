package com.trackferry.nativeapp.design

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp

/**
 * 机器布局比对语义属性（对齐 `design/parity/README.md`）。
 * Compose 语义树默认不暴露圆角、字号、字重、行高与左右内边距，通过此属性带给 `SpecParityTest`。
 */
val SpecRadius = SemanticsPropertyKey<Float>("SpecRadius")
val SpecFont = SemanticsPropertyKey<Pair<Float, Int>>("SpecFont") // sp, weight
val SpecLineHeight = SemanticsPropertyKey<Float>("SpecLineHeight")
val SpecPadLeft = SemanticsPropertyKey<Float>("SpecPadLeft")
val SpecPadRight = SemanticsPropertyKey<Float>("SpecPadRight")

fun Modifier.spec(
    id: String,
    radius: Dp? = null,
    font: TextStyle? = null,
    padLeft: Dp? = null,
    padRight: Dp? = null,
): Modifier = this
    .testTag(id)
    .semantics {
        radius?.let { this[SpecRadius] = it.value }
        font?.let { style ->
            if (style.fontSize.value.isFinite() && style.fontSize.value > 0f) {
                this[SpecFont] = style.fontSize.value to (style.fontWeight?.weight ?: 400)
            }
            if (style.lineHeight.value.isFinite() && style.lineHeight.value > 0f) {
                this[SpecLineHeight] = style.lineHeight.value
            }
        }
        padLeft?.let { this[SpecPadLeft] = it.value }
        padRight?.let { this[SpecPadRight] = it.value }
    }
