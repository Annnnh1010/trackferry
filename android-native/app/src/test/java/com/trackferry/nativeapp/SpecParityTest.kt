package com.trackferry.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.trackferry.nativeapp.data.SandboxRepository
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LocalGlassBlurEnabled
import com.trackferry.nativeapp.design.SpecFont
import com.trackferry.nativeapp.design.SpecLineHeight
import com.trackferry.nativeapp.design.SpecPadLeft
import com.trackferry.nativeapp.design.SpecPadRight
import com.trackferry.nativeapp.design.SpecRadius
import com.trackferry.nativeapp.design.ThemePreset
import com.trackferry.nativeapp.design.TrackFerryTheme
import com.trackferry.nativeapp.model.OutputKind
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.PerformanceTier
import com.trackferry.nativeapp.model.PlaybackSnapshot
import com.trackferry.nativeapp.model.LyricLine
import com.trackferry.nativeapp.model.SandboxSimulationState
import com.trackferry.nativeapp.ui.FloatingLiquidDock
import com.trackferry.nativeapp.ui.FamilyDialog
import com.trackferry.nativeapp.ui.HomeScreen
import com.trackferry.nativeapp.ui.LibraryScreen
import com.trackferry.nativeapp.ui.MoreHomeContent
import com.trackferry.nativeapp.ui.LocalListening
import com.trackferry.nativeapp.ui.SheetRoute
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import com.trackferry.nativeapp.ui.RootTab
import com.trackferry.nativeapp.ui.SearchScreen
import com.trackferry.nativeapp.ui.UpdateDialog
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs

/**
 * 机器布局比对测试：严格读取仓库根目录 `design/parity/spec.json`（412×915 视口实测基准），
 * 在 JVM Robolectric 环境下逐元素断言位置、宽高、圆角、字号、字重、行高与内边距。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi", sdk = [35])
class SpecParityTest {
    @get:Rule
    val rule = createComposeRule()

    private val spec: JSONObject by lazy {
        val candidates = listOf(
            File("../../design/parity/spec.json"),
            File("../design/parity/spec.json"),
            File("design/parity/spec.json"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("找不到 design/parity/spec.json（cwd=${File(".").absolutePath}）")
        JSONObject(file.readText())
    }

    // 与 design/parity/parity.mjs 的 TOL 一致
    private val tol = mapOf(
        "x" to 1f,
        "y" to 1f,
        "w" to 1f,
        "h" to 1f,
        "radius" to 0.5f,
        "fontSize" to 0.5f,
        "fontWeight" to 20f,
        "lineHeight" to 1f,
        "padLeft" to 1f,
        "padRight" to 1f,
    )

    @Test
    fun familyPanelUsesSharedSpacingAndRadius() {
        rule.setContent {
            TrackFerryTheme(preset = ThemePreset.Night) {
                FamilyDialog({}) { androidx.compose.material3.Text("家庭成员") }
            }
        }
        val panel = rule.onNodeWithTag("family.manager", useUnmergedTree = true).assertIsDisplayed()
        val attributes = panel.fetchSemanticsNode().config
        assertTrue(attributes.getOrNull(SpecRadius) == DesignTokens.Layout.nowBarRadiusDp.value)
        assertTrue(attributes.getOrNull(SpecPadLeft) == DesignTokens.Layout.gutterDp.value)
        assertTrue(attributes.getOrNull(SpecPadRight) == DesignTokens.Layout.gutterDp.value)
    }

    @Test
    fun updateDialogUsesTheSharedPanelRadius() {
        rule.setContent {
            TrackFerryTheme(preset = ThemePreset.Night) {
                UpdateDialog("更新这台设备", {}) {}
            }
        }
        val panel = rule.onNodeWithTag("appUpdate.dialog", useUnmergedTree = true)
        panel.assertIsDisplayed()
        val radius = panel.fetchSemanticsNode().config.getOrNull(SpecRadius)
        assertTrue("更新面板应沿用弹窗圆角", radius == DesignTokens.Layout.nowBarRadiusDp.value)
    }

    @Test
    fun homePageMatchesSpec() = renderHome(false)

    @Test
    fun listeningHomeMatchesSpec() = renderHome(true)

    @Test
    fun modeRowAndRecentSongsAreCompactAndActionable() {
        val track = SandboxRepository().library.value.tracks.first()
        var opened = false
        var played = false
        var library = false
        val entries = androidx.compose.runtime.mutableStateOf(listOf(com.trackferry.nativeapp.player.HeardTrack(track, 1L)))
        rule.setContent {
            TrackFerryTheme(preset = ThemePreset.Mist) {
                androidx.compose.foundation.layout.Column {
                    com.trackferry.nativeapp.ui.ModeRow(false) { opened = true }
                    com.trackferry.nativeapp.ui.RecentSongs(entries.value, track.id, false,
                        library = { library = true }, clear = { entries.value = emptyList() }) { played = it == track }
                }
            }
        }
        val row = rule.onNodeWithTag("listen.mode.row", useUnmergedTree = true)
        assertTrue(row.fetchSemanticsNode().boundsInRoot.height <= with(rule.density) { DesignTokens.Layout.nowBarHeightDp.toPx() + 1 })
        row.performClick()
        rule.onNodeWithText(track.title).performClick()
        rule.onNodeWithText("清空记录").performClick()
        rule.onNodeWithText("确认清空").performClick()
        rule.onNodeWithText("去曲库选歌").performClick()
        rule.runOnIdle { assertTrue(opened && played && library) }
        assertTrue(com.trackferry.nativeapp.ui.platformDrawableRes("library") == R.drawable.fish_mark)
    }

    @Test
    fun listeningAboutIncludesDownloadsAndCredits() {
        rule.setContent {
            TrackFerryTheme(preset = ThemePreset.Night) {
                com.trackferry.nativeapp.ui.ListeningAbout {}
            }
        }
        rule.onNodeWithTag("listen.about", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("下载应用").performClick()
        rule.onNodeWithText("安卓手机").assertExists()
        rule.onNodeWithText("madrays ↗").assertExists()
    }

    @Test
    fun activeLyricCentersAndControlsClearNavigation() {
        val lines = List(15) { index -> LyricLine(index * 3000L, (index + 1) * 3000L, "示例歌词 $index", "译文") }
        val current = androidx.compose.runtime.mutableIntStateOf(0)
        val track = SandboxRepository().library.value.tracks.first()
        rule.setContent {
            val playback = PlaybackSnapshot(queue = listOf(track), pendingSeekTargetMs = current.intValue * 3000L + 500)
            HomeFixture(false, playback, lines)
        }
        fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        for (index in listOf(0, 7, 14)) {
            rule.runOnIdle { current.intValue = index }
            rule.mainClock.advanceTimeBy(900)
            rule.onNodeWithText("示例歌词 $index").assertIsDisplayed()
            assertTrue("第 $index 行未居中", abs(bounds("home.lyrics.active").center.y - bounds("home.lyrics").center.y) <= 2f)
        }
        val clearance = with(rule.density) { (DesignTokens.Layout.dockBottomMarginDp + DesignTokens.Layout.dockHeightDp).toPx() }
        assertTrue(bounds("home.outputChip").bottom <= rule.onRoot().fetchSemanticsNode().boundsInRoot.bottom - clearance)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun shortWindow800x360KeepsControls() = controlsFit()

    @Test
    @Config(qualifiers = "w844dp-h390dp-land-xhdpi")
    fun shortWindow844x390KeepsControls() = controlsFit()

    @Test
    @Config(qualifiers = "w800dp-h480dp-land-xhdpi")
    fun shortWindow800x480KeepsControls() = controlsFit()

    @Test
    @Config(qualifiers = "w820dp-h520dp-land-xhdpi")
    fun shortWindow820x520KeepsControls() = controlsFit()

    @Test
    @Config(qualifiers = "w900dp-h600dp-land-xhdpi")
    fun shortWindow900x600KeepsControls() = controlsFit()

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun shortWindow1280x800KeepsControls() = controlsFit()

    /** 横屏和矮窗口：播放、输出切换完整可见，歌词至少放得下几行。 */
    private fun controlsFit() {
        val track = SandboxRepository().library.value.tracks.first().copy(title = "一首名字特别特别长的虚构歌曲".repeat(4))
        val lines = List(20) { LyricLine(it * 4_000L, it * 4_000L + 4_000L, "第 $it 句虚构的歌词，写得稍微长一点") }
        rule.setContent { HomeFixture(false, PlaybackSnapshot(queue = listOf(track), currentIndex = 0), lines) }
        fun height(tag: String) = with(rule.density) {
            rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.height.toDp().value
        }
        val chip = DesignTokens.Layout.chipHeightDp.value
        assertTrue("输出切换只剩 ${height("home.outputChip")}dp", height("home.outputChip") >= chip - 1)
        assertTrue("播放按钮只剩 ${height("home.play")}dp", height("home.play") >= chip)
        assertTrue("歌词只剩 ${height("home.lyricStage")}dp", height("home.lyricStage") >= chip * 2)
    }

    private fun renderHome(listen: Boolean) {
        check("home", listening = listen) { HomeFixture(listen, PlaybackSnapshot(), emptyList()) }
    }

    @Composable
    private fun HomeFixture(listen: Boolean, playback: PlaybackSnapshot, lyrics: List<LyricLine>) {
        val output = OutputTarget(
            id = "local",
            name = "本机",
            kind = OutputKind.Local,
            subtitle = "",
            isOnline = true,
        )
            TrackFerryTheme(preset = ThemePreset.Night) {
                CompositionLocalProvider(
                    LocalGlassBlurEnabled provides false,
                    LocalListening provides listen,
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        HomeScreen(
                            playback = playback,
                            lyrics = lyrics,
                            comments = emptyList(),
                            spectrum = FloatArray(32),
                            activeOutput = output,
                            simulation = SandboxSimulationState(),
                            performanceTier = PerformanceTier.High,
                            onToggleFavorite = {},
                            onOpenAddToPlaylist = {},
                            onOpenQualitySheet = {},
                            onAdjustLyricOffset = {},
                            onResetLyricOffset = {},
                            onOpenQueueSheet = {},
                            onOpenEqSheet = {},
                            onOpenOutputSheet = {},
                            onOpenCommentsSheet = {},
                            onToggleCommentBubbles = {},
                            onOpenHistorySheet = {},
                            onCyclePlayMode = {},
                            onPrev = {},
                            onTogglePlayPause = {},
                            onNext = {},
                            onBeginScrub = {},
                            onUpdateScrub = {},
                            onCommitScrub = {},
                            onSeekToLyric = {},
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(
                                    start = DesignTokens.Layout.dockHorizontalMarginDp,
                                    end = DesignTokens.Layout.dockHorizontalMarginDp,
                                    bottom = DesignTokens.Layout.dockBottomMarginDp,
                                ),
                        ) {
                            FloatingLiquidDock(
                                activeTab = RootTab.Home,
                                onHoverHaptic = {},
                                onSelectTab = {},
                            )
                        }
                    }
                }
            }
    }

    @Test
    fun listeningMoreMatchesSpec() {
        var chosen: SheetRoute? = null
        check("more", listening = true) {
            TrackFerryTheme(preset = ThemePreset.Night) {
                CompositionLocalProvider(LocalGlassBlurEnabled provides false, LocalListening provides true) {
                    MoreHomeContent(ThemePreset.Night, onOpenThemeSheet = {}, onOpenSubPage = { error("家庭路由") },
                        onListen = { chosen = it })
                }
            }
        }
        rule.onNodeWithText("音箱").assertDoesNotExist()
        rule.onNodeWithText("播放设置").performClick()
        rule.runOnIdle { assertTrue(chosen == SheetRoute.PlayerSettings) }
    }

    @Test
    fun morePageMatchesSpec() {
        // more.row 在 targets.json 中 selector 命中了 button.theme-pill，与 more.themePill 重合，此处跳过该重复项
        check("more", skipIds = setOf("more.row")) {
            TrackFerryTheme(preset = ThemePreset.Night) {
                CompositionLocalProvider(
                    LocalGlassBlurEnabled provides false,
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        MoreHomeContent(
                            themePreset = ThemePreset.Night,
                            onOpenThemeSheet = {},
                            onOpenSubPage = {},
                        )
                    }
                }
            }
        }
    }

    @Test
    fun searchPageMatchesSpec() = renderSearch(false)

    @Test
    fun listeningSearchMatchesSpec() = renderSearch(true)

    private fun renderSearch(listen: Boolean) {
        val repo = SandboxRepository()
        val library = repo.library.value
        val output = OutputTarget(
            id = "local",
            name = "本机",
            kind = OutputKind.Local,
            subtitle = "",
            isOnline = true,
        )
        check("search", listening = listen) {
            TrackFerryTheme(preset = ThemePreset.Night) {
                CompositionLocalProvider(
                    LocalGlassBlurEnabled provides false,
                    LocalListening provides listen,
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        SearchScreen(
                            library = library,
                            currentTrackId = null,
                            activeOutput = output,
                            onlineSearchProvider = { emptyList() },
                            onOpenOutputSheet = {},
                            onPlayTrack = {},
                            onEnqueueNext = {},
                        )
                    }
                }
            }
        }
    }

    @Test
    fun libraryPageMatchesSpec() = renderLibrary(false)

    @Test
    fun listeningLibraryMatchesSpec() = renderLibrary(true)

    private fun renderLibrary(listen: Boolean) {
        val repo = SandboxRepository()
        val raw = repo.library.value
        val library = raw.copy(
            tracks = raw.tracks.map { it.copy(isFavorite = false) },
        )
        val output = OutputTarget(
            id = "local",
            name = "本机",
            kind = OutputKind.Local,
            subtitle = "",
            isOnline = true,
        )
        check("library", listening = listen) {
            TrackFerryTheme(preset = ThemePreset.Night) {
                CompositionLocalProvider(
                    LocalGlassBlurEnabled provides false,
                    LocalListening provides listen,
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        LibraryScreen(
                            library = library,
                            currentTrackId = null,
                            activeOutput = output,
                            onOpenOutputSheet = {},
                            onOpenSearch = {},
                            onPlayTrack = {},
                            onPlayQueue = { _, _ -> },
                            onToggleFavorite = {},
                            onToggleDownload = {},
                        )
                    }
                }
            }
        }
    }

    private fun check(
        page: String,
        skipIds: Set<String> = emptySet(),
        listening: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        rule.setContent { content() }
        val wrong = mutableListOf<String>()
        val measured = if (!listening) spec else {
            val file = listOf("../../", "../", "").map { File("${it}design/parity/local-player/spec.json") }.first(File::exists)
            JSONObject(file.readText())
        }
        val els = measured.getJSONObject("elements")
        assertTrue(els.keys().asSequence().any { els.getJSONObject(it).getString("page") == page })
        val keys = els.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            if (id in skipIds) continue
            val want = els.getJSONObject(id)
            if (want.getString("page") != page) continue
            val node = runCatching {
                rule.onNodeWithTag(id, useUnmergedTree = true).fetchSemanticsNode()
            }.getOrElse {
                wrong += "$id：原生端没有这个 testTag"
                continue
            }
            val bounds = with(rule.density) {
                val r = node.boundsInRoot
                mapOf(
                    "x" to r.left.toDp().value,
                    "y" to r.top.toDp().value,
                    "w" to r.width.toDp().value,
                    "h" to r.height.toDp().value,
                )
            }
            val got = bounds + listOfNotNull(
                node.config.getOrNull(SpecRadius)?.let { "radius" to it },
                node.config.getOrNull(SpecFont)?.let { "fontSize" to it.first },
                node.config.getOrNull(SpecFont)?.let { "fontWeight" to it.second.toFloat() },
                node.config.getOrNull(SpecLineHeight)?.let { "lineHeight" to it },
                node.config.getOrNull(SpecPadLeft)?.let { "padLeft" to it },
                node.config.getOrNull(SpecPadRight)?.let { "padRight" to it },
            )
            val attrKeys = want.keys()
            while (attrKeys.hasNext()) {
                val k = attrKeys.next()
                if (k == "page" || want.isNull(k)) continue
                val v = got[k]
                if (v == null) {
                    wrong += "$id.$k：原生端没带出这个值"
                    continue
                }
                val w = want.getDouble(k).toFloat()
                val allow = tol[k] ?: 0f
                if (abs(v - w) > allow) {
                    wrong += "$id.$k：网页 $w，原生 $v（差 ${"%.1f".format(v - w)}，容差 ±$allow）"
                }
            }
        }
        assertTrue(
            "[$page] 和网页 spec.json 对不上（${wrong.size} 处）：\n" + wrong.joinToString("\n"),
            wrong.isEmpty(),
        )
    }
}
