// 自动生成自 design/tokens.json，请勿手改；修改请运行 python3 design/generate.py
package com.trackferry.nativeapp.design

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ThemePreset(val key: String, val label: String, val isDark: Boolean) {
    Night("night", "夜渡深青", true),
    Obsidian("obsidian", "玄墨纯黑", true),
    Mist("mist", "晨雾青", false),
    Paper("paper", "暖宣纸", false),
}

@Immutable
data class TrackFerryPalette(
    val preset: ThemePreset,
    val isDark: Boolean,
    val bg: Color,
    val waterTop: Color,
    val waterBot: Color,
    val ink: Color,
    val inkBright: Color,
    val ink2: Color,
    val ink3: Color,
    val inkInv: Color,
    val inkOnStone: Color,
    val stone: Color,
    val stoneHi: Color,
    val stoneSoft: Color,
    val stoneDeep: Color,
    val ok: Color,
    val bad: Color,
    val danger: Color,
    val heart: Color,
    val teal: Color,
    val peach: Color,
    val line: Color,
    val lineSoft: Color,
    val panel: Color,
    val elevated: Color,
    val elevated2: Color,
    val sheetSolid: Color,
    val glassFill: Color,
    val glassTopHighlight: Color,
    val glassRimStart: Color,
    val glassRimMid: Color,
    val glassRimEnd: Color,
    val lensRest: Color,
    val lensMove: Color,
    val scrimPlayer: Color,
)

object DesignTokens {
    val NightPalette = TrackFerryPalette(
        preset = ThemePreset.Night,
        isDark = true,
        bg = Color(0xFF0D1417),
        waterTop = Color(0xFF17323A),
        waterBot = Color(0xFF0D1417),
        ink = Color(0xFFF6F3EC),
        inkBright = Color(0xFFFFFFFF),
        ink2 = Color(0xBDF6F3EC),
        ink3 = Color(0x80F6F3EC),
        inkInv = Color(0xFF10181B),
        inkOnStone = Color(0xFF241503),
        stone = Color(0xFFF4C95D),
        stoneHi = Color(0xFFF8D781),
        stoneSoft = Color(0xFFFFE7A6),
        stoneDeep = Color(0xFFB99342),
        ok = Color(0xFF9FE0B4),
        bad = Color(0xFFFF8D78),
        danger = Color(0xFFB7402C),
        heart = Color(0xFFEC6A5C),
        teal = Color(0xFF8FD3D6),
        peach = Color(0xFFFFC2A4),
        line = Color(0x29F6F3EC),
        lineSoft = Color(0x14F6F3EC),
        panel = Color(0xDB0D1316),
        elevated = Color(0xFF182226),
        elevated2 = Color(0xFF1B2A30),
        sheetSolid = Color(0xFF1A262A),
        glassFill = Color(0x380C1418),
        glassTopHighlight = Color(0x21FFFFFF),
        glassRimStart = Color(0x94FFFFFF),
        glassRimMid = Color(0x1AFFFFFF),
        glassRimEnd = Color(0x5CFFFFFF),
        lensRest = Color(0x2EFFFFFF),
        lensMove = Color(0x40FFFFFF),
        scrimPlayer = Color(0x4205090B),
    )

    val ObsidianPalette = TrackFerryPalette(
        preset = ThemePreset.Obsidian,
        isDark = true,
        bg = Color(0xFF040506),
        waterTop = Color(0xFF090C0F),
        waterBot = Color(0xFF040506),
        ink = Color(0xFFF2F0EA),
        inkBright = Color(0xFFFFFFFF),
        ink2 = Color(0xBDF2F0EA),
        ink3 = Color(0x80F2F0EA),
        inkInv = Color(0xFF06080A),
        inkOnStone = Color(0xFF241503),
        stone = Color(0xFFF0C050),
        stoneHi = Color(0xFFF6D178),
        stoneSoft = Color(0xFFFFE7A6),
        stoneDeep = Color(0xFFB99342),
        ok = Color(0xFF9FE0B4),
        bad = Color(0xFFFF8D78),
        danger = Color(0xFFB7402C),
        heart = Color(0xFFEC6A5C),
        teal = Color(0xFF8FD3D6),
        peach = Color(0xFFFFC2A4),
        line = Color(0x29F2F0EA),
        lineSoft = Color(0x14F2F0EA),
        panel = Color(0xE60A0C0F),
        elevated = Color(0xFF14171B),
        elevated2 = Color(0xFF181C21),
        sheetSolid = Color(0xFF13161A),
        glassFill = Color(0x400A0C0F),
        glassTopHighlight = Color(0x1FFFFFFF),
        glassRimStart = Color(0x8CFFFFFF),
        glassRimMid = Color(0x14FFFFFF),
        glassRimEnd = Color(0x52FFFFFF),
        lensRest = Color(0x29FFFFFF),
        lensMove = Color(0x3BFFFFFF),
        scrimPlayer = Color(0x4D040608),
    )

    val MistPalette = TrackFerryPalette(
        preset = ThemePreset.Mist,
        isDark = false,
        bg = Color(0xFFEFF4F3),
        waterTop = Color(0xFFE1ECEA),
        waterBot = Color(0xFFEFF4F3),
        ink = Color(0xFF152328),
        inkBright = Color(0xFF0C171B),
        ink2 = Color(0xB8152328),
        ink3 = Color(0x85152328),
        inkInv = Color(0xFFF6F9F8),
        inkOnStone = Color(0xFFFFFDF8),
        stone = Color(0xFF3C7C86),
        stoneHi = Color(0xFF336E77),
        stoneSoft = Color(0xFF336E77),
        stoneDeep = Color(0xFF2F6770),
        ok = Color(0xFF18754B),
        bad = Color(0xFFC8442E),
        danger = Color(0xFFC8442E),
        heart = Color(0xFFD94C3E),
        teal = Color(0xFF1B7A85),
        peach = Color(0xFFC46A44),
        line = Color(0x30152328),
        lineSoft = Color(0x21152328),
        panel = Color(0xC7FFFFFF),
        elevated = Color(0xFFFFFFFF),
        elevated2 = Color(0xFFF1F6F5),
        sheetSolid = Color(0xFFF4F8F7),
        glassFill = Color(0x59FFFFFF),
        glassTopHighlight = Color(0x99FFFFFF),
        glassRimStart = Color(0xFFFFFFFF),
        glassRimMid = Color(0x24152C34),
        glassRimEnd = Color(0xF2FFFFFF),
        lensRest = Color(0x99FFFFFF),
        lensMove = Color(0xCCFFFFFF),
        scrimPlayer = Color(0x61ECF2F1),
    )

    val PaperPalette = TrackFerryPalette(
        preset = ThemePreset.Paper,
        isDark = false,
        bg = Color(0xFFF7F3EB),
        waterTop = Color(0xFFEDE6D9),
        waterBot = Color(0xFFF7F3EB),
        ink = Color(0xFF26211C),
        inkBright = Color(0xFF181410),
        ink2 = Color(0xB826211C),
        ink3 = Color(0x8526211C),
        inkInv = Color(0xFFFAF7F1),
        inkOnStone = Color(0xFFFFFDF8),
        stone = Color(0xFFA8613A),
        stoneHi = Color(0xFF965430),
        stoneSoft = Color(0xFF965430),
        stoneDeep = Color(0xFF8B4D2B),
        ok = Color(0xFF2B7347),
        bad = Color(0xFFC8442E),
        danger = Color(0xFFC8442E),
        heart = Color(0xFFD94C3E),
        teal = Color(0xFF2A7672),
        peach = Color(0xFFC46A44),
        line = Color(0x3026211C),
        lineSoft = Color(0x2126211C),
        panel = Color(0xCCFFFDF8),
        elevated = Color(0xFFFFFDF8),
        elevated2 = Color(0xFFF4EFE4),
        sheetSolid = Color(0xFFF8F4EC),
        glassFill = Color(0x61FFFDF8),
        glassTopHighlight = Color(0xA6FFFDF8),
        glassRimStart = Color(0xFFFFFDF8),
        glassRimMid = Color(0x24382816),
        glassRimEnd = Color(0xF2FFFDF8),
        lensRest = Color(0x9EFFFDF8),
        lensMove = Color(0xCCFFFDF8),
        scrimPlayer = Color(0x61F6F2EA),
    )

    fun paletteFor(preset: ThemePreset): TrackFerryPalette = when (preset) {
        ThemePreset.Night -> NightPalette
        ThemePreset.Obsidian -> ObsidianPalette
        ThemePreset.Mist -> MistPalette
        ThemePreset.Paper -> PaperPalette
    }

    object Layout {
        val gutterDp = 18.dp
        val topbarBrandIconDp = 40.dp
        val playerCoverDp = 76.dp
        val playerCoverRadiusDp = 10.dp
        val playerTitleStartPaddingDp = 92.dp
        val dockHeightDp = 62.dp
        val dockBottomMarginDp = 12.dp
        val dockHorizontalMarginDp = 18.dp
        val dockCapsuleMaxWidthDp = 290.dp
        val dockCapsuleRadiusDp = 31.dp
        val dockCapsulePaddingDp = 4.dp
        val dockLensRadiusDp = 27.dp
        val dockOrbSizeDp = 62.dp
        val nowBarHeightDp = 56.dp
        val nowBarRadiusDp = 28.dp
        val nowBarBottomOffsetDp = 70.dp
        val nowBarCoverSizeDp = 40.dp
        val nowBarCoverRadiusDp = 11.dp
        val sheetRadiusDp = 34.dp
        val sheetHandleWidthDp = 38.dp
        val sheetHandleHeightDp = 5.dp
        val controlMainIconDp = 40.dp
        val controlSecondaryIconDp = 24.dp
        val controlPlayMaxWidthDp = 340.dp
        val chipHeightDp = 44.dp
        val chipRadiusDp = 22.dp
        val searchBoxHeightDp = 52.dp
        val searchBoxRadiusDp = 26.dp
        val trackRowMinHeightDp = 66.dp
        val listenSourceMinWidthDp = 86.dp
        val listenActionWidthDp = 123.dp
        val listenOptionHeightDp = 64.dp
        val trackCoverSizeDp = 48.dp
        val trackCoverRadiusDp = 8.dp
        val hairlineDp = 1.dp
        val space2xsDp = 2.dp
        val spaceXsDp = 4.dp
        val spaceSmDp = 6.dp
        val spaceMdDp = 8.dp
        val spaceLgDp = 10.dp
        val spaceXlDp = 12.dp
        val space2xlDp = 14.dp
        val space3xlDp = 16.dp
        val space4xlDp = 22.dp
        val space5xlDp = 26.dp
        val space6xlDp = 28.dp
        val space7xlDp = 30.dp
        val updateGateMaxWidthDp = 420.dp
        val updateGateRingDp = 148.dp
        val updateGateRingInnerDp = 108.dp
        val updateGateFishDp = 72.dp
        val updateBadgeDp = 56.dp
        val updateBadgeFishDp = 38.dp
    }

    object Glass {
        val blurRadius = 18.dp
        val sheetBlurRadius = 24.dp
        const val saturation = 1.85f
        val borderWidth = 0.8.dp
    }

    object Motion {
        const val springSnapStiffness = 341.51f
        const val springSnapDamping = 0.82f
        const val springJellyStiffness = 223.8f
        const val springJellyDamping = 0.68f
        const val springSheetStiffness = 223.8f
        const val springSheetDamping = 0.88f
        const val springExpandStiffness = 186.57f
        const val springExpandDamping = 0.84f
        const val easeOutMs = 320
    }

    object Icons {
        const val tabHome = "M3 14.5c2-1.6 4-1.6 6 0s4 1.6 6 0 4-1.6 6 0M3 18.5c2-1.6 4-1.6 6 0s4 1.6 6 0 4-1.6 6 0M9.5 10.8V4.2l6 1.6v2.6l-6-1.6"
        const val tabLibrary = "M4 4.5v15M8.5 4.5v15M13 5.2l3.4-.9 4 14.3-3.4 1z"
        const val tabCharts = "M4 20V13M9.5 20V8M15 20v-5M20.5 20V4M3 20.5h18"
        const val tabMore = "M5.5 5.5h4v4h-4zM14.5 5.5h4v4h-4zM5.5 14.5h4v4h-4zM14.5 14.5h4v4h-4z"
        const val orbSearch = "M10.8 4.2a6.6 6.6 0 1 1 0 13.2 6.6 6.6 0 0 1 0-13.2zM15.7 15.7l4.6 4.6"
    }

    object TypeSize {
        val displayLarge = 34.sp
        val displayLargeLineHeight = 40.sp
        val titleHero = 22.sp
        val titleHeroLineHeight = 29.sp
        val lyricActive = 24.sp
        val lyricActiveLineHeight = 32.sp
        val lyricIdle = 22.sp
        val lyricIdleLineHeight = 30.sp
        val sheetTitle = 19.sp
        val sheetTitleLineHeight = 24.sp
        val brandWordmark = 19.sp
        val brandWordmarkLineHeight = 22.sp
        val bodyLarge = 17.sp
        val bodyLargeLineHeight = 24.sp
        val body = 15.sp
        val bodyLineHeight = 22.sp
        val bodyMedium = 15.sp
        val bodyMediumLineHeight = 21.sp
        val caption = 13.sp
        val captionLineHeight = 18.sp
        val micro = 12.sp
        val microLineHeight = 16.sp
        val dockLabel = 11.sp
        val dockLabelLineHeight = 14.sp
        val updateHero = 28.sp
        val updateHeroLineHeight = 34.sp
        val versionNumber = 20.sp
        val versionNumberLineHeight = 26.sp
        val tag = 10.sp
        val tagLineHeight = 12.sp
    }
}
