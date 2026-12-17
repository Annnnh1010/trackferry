package com.trackferry.nativeapp.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.trackferry.nativeapp.design.DesignTokens

/** 平板/折叠屏展开/桌面宽屏判定（手机竖屏 360~440dp 返回 false，不受影响）。 */
@Composable
fun isTabletWidth(): Boolean = LocalConfiguration.current.screenWidthDp >= 700

/** 平板/大屏页面黄金最大内容宽度（约 902dp），左右自然留白、内容居中舒展不拉散。 */
fun tabletMaxContentWidth(): Dp =
    DesignTokens.Layout.updateGateMaxWidthDp * 2 + DesignTokens.Layout.dockHeightDp

/** 响应式网格列数：手机保原列数，平板自动扩列避免卡片被拉成巨型海报。 */
@Composable
fun adaptiveGridColumns(phone: Int, tablet: Int, largeTablet: Int = tablet + 1): Int {
    val w = LocalConfiguration.current.screenWidthDp
    return when {
        w >= 960 -> largeTablet
        w >= 600 -> tablet
        else -> phone
    }
}

/**
 * 系统导航栏实际占的高度：手势导航只有一条细线，三键导航要高出一截。
 * 底部浮动标签栏会被它抬高，所以页面底部留白也要加上这一截，不然内容会被标签栏压住。
 */
@Composable
fun navBarBottom(): Dp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** 软键盘弹起时的底部高度，用于搜索列表等可滚动输入页避让输入法。 */
@Composable
fun imeBottom(): Dp = WindowInsets.ime.asPaddingValues().calculateBottomPadding()

/** 横屏时三键导航栏或刘海/挖孔可能位于屏幕左右侧，自动留出水平安全区（竖屏为 0）。 */
@Composable
fun Modifier.safeHorizontalBarsPadding(): Modifier = this.windowInsetsPadding(
    WindowInsets.navigationBars
        .union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Horizontal),
)

/**
 * 统一的底部内容留白：跟随系统底部导航栏高度与是否存在悬浮迷你播放条动态计算。
 */
@Composable
fun contentBottomClearance(hasNowBar: Boolean = true, extra: Dp = 0.dp): Dp {
    val barAllowance = if (hasNowBar) {
        DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.nowBarHeightDp + DesignTokens.Layout.sheetHandleWidthDp
    } else {
        DesignTokens.Layout.dockHeightDp + DesignTokens.Layout.dockBottomMarginDp + DesignTokens.Layout.gutterDp
    }
    return barAllowance + navBarBottom() + extra
}
