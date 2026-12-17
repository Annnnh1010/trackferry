package com.trackferry.nativeapp

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.trackferry.nativeapp.data.SandboxRepository
import com.trackferry.nativeapp.design.DeviceTierDetector
import com.trackferry.nativeapp.design.LocalGlassBlurEnabled
import com.trackferry.nativeapp.design.LocalHazeState
import com.trackferry.nativeapp.design.TfHaptics
import com.trackferry.nativeapp.design.ThemePreset
import com.trackferry.nativeapp.design.TrackFerryTheme
import com.trackferry.nativeapp.model.OutputKind
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.PerformanceTier
import com.trackferry.nativeapp.model.PlaybackSnapshot
import com.trackferry.nativeapp.model.SandboxSimulationState
import com.trackferry.nativeapp.player.AudioDspController
import com.trackferry.nativeapp.stage.ReflectedPlayerCover
import com.trackferry.nativeapp.stage.WaterStageBackground
import com.trackferry.nativeapp.ui.HomeScreen
import com.trackferry.nativeapp.ui.LibraryMissingPill
import com.trackferry.nativeapp.ui.LibraryScreen
import com.trackferry.nativeapp.ui.LocalTabActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * Android 9（API 28）专项兼容性回归测试：
 * 1. 验证 Activity/Application 启动、`DeviceTierDetector`、`TfHaptics`、`AudioDspController` 在 API 28 下零异常；
 * 2. 验证 `WaterStageBackground`、`ReflectedPlayerCover`、`HomeScreen`、`LibraryScreen`、`LibraryMissingPill`
 *    在 API 28 下不触发高版本类验证/Haze 离屏层崩溃。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xxhdpi", sdk = [28])
class Android9CompatTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun android9DeviceTierHapticsAndDspDoNotCrash() {
        assertEquals(Build.VERSION_CODES.P, Build.VERSION.SDK_INT)
        val context = ApplicationProvider.getApplicationContext<TrackFerryApp>()
        assertEquals(PerformanceTier.Low, DeviceTierDetector.detect(context))

        val haptics = TfHaptics(context)
        haptics.lightTick()
        haptics.mediumClick()

        val dsp = AudioDspController()
        // 默认平直态懒挂载，不提前拉起硬件特效
        dsp.attachToSession(101)
        assertFalse(dsp.eqState.value.hardwareAttached)
        dsp.selectPreset("bass")
        dsp.release()
    }

    @Test
    fun android9MainActivityLaunchesCleanly() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertFalse(activity.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun android9CoreScreensAndMissingPillRenderCleanly() {
        val repo = SandboxRepository()
        val lib = repo.library.value
        val track = lib.tracks.first()
        val output = OutputTarget(
            id = "local",
            name = "本机",
            kind = OutputKind.Local,
            subtitle = "",
            isOnline = true,
        )

        rule.setContent {
            TrackFerryTheme(preset = ThemePreset.Night) {
                CompositionLocalProvider(
                    LocalHazeState provides null,
                    LocalGlassBlurEnabled provides false,
                    LocalTabActive provides true,
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        WaterStageBackground(
                            artwork = track.artwork,
                            isActive = true,
                            performanceTier = PerformanceTier.Low,
                        )
                        Column(modifier = Modifier.fillMaxSize()) {
                            LibraryMissingPill(count = 4, onClick = {})
                            ReflectedPlayerCover(
                                artwork = track.artwork,
                                coverSize = com.trackferry.nativeapp.design.DesignTokens.Layout.playerCoverDp,
                                cornerRadius = com.trackferry.nativeapp.design.DesignTokens.Layout.playerCoverRadiusDp,
                                hideArtwork = false,
                            )
                            HomeScreen(
                                playback = PlaybackSnapshot(
                                    queue = lib.tracks,
                                    currentIndex = 0,
                                    isPlaying = false,
                                    positionMs = 12_000L,
                                    durationMs = track.durationMs,
                                ),
                                lyrics = repo.getLyrics(track.id),
                                comments = repo.getComments(track.id),
                                spectrum = FloatArray(32) { 0.1f },
                                activeOutput = output,
                                simulation = SandboxSimulationState(),
                                performanceTier = PerformanceTier.Low,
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
                        }
                    }
                }
            }
        }

        rule.onNodeWithText("缺歌").assertIsDisplayed()
        rule.onNodeWithText("4").assertIsDisplayed()
    }

    @Test
    fun android9LibraryScreenCoverWallRendersWithoutOverflow() {
        val repo = SandboxRepository()
        val lib = repo.library.value
        val output = OutputTarget(
            id = "local",
            name = "本机",
            kind = OutputKind.Local,
            subtitle = "",
            isOnline = true,
        )
        rule.setContent {
            TrackFerryTheme(preset = ThemePreset.Mist) {
                CompositionLocalProvider(
                    LocalHazeState provides null,
                    LocalGlassBlurEnabled provides false,
                    LocalTabActive provides true,
                ) {
                    LibraryScreen(
                        library = lib,
                        currentTrackId = lib.tracks.first().id,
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
        rule.waitForIdle()
    }
}
