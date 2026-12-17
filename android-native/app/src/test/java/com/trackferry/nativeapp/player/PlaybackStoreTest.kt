package com.trackferry.nativeapp.player

import androidx.compose.ui.graphics.Color
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.model.PlayMode
import com.trackferry.nativeapp.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStoreTest {

    private fun sampleTracks(): List<Track> = listOf(
        Track("t1", "树洞", "林间信号", "a1", "夜渡来信", "al1", 60_000L, artwork = ArtworkPalette(Color.Cyan, Color.Black, Color.White)),
        Track("t2", "雨后蘑菇", "林间信号", "a1", "夜渡来信", "al1", 53_000L, artwork = ArtworkPalette(Color.Green, Color.Black, Color.White)),
        Track("t3", "青灯港", "白露舟", "a2", "潮汐回声", "al2", 72_000L, artwork = ArtworkPalette(Color.Blue, Color.Black, Color.White)),
    )

    @Test
    fun seekLocksDisplayPositionWithin300msAndReconcilesOnMatchOrTimeout() {
        var now = 1_000L
        val store = PlaybackStore(initialQueue = sampleTracks(), clockMs = { now }, seekConfirmationTimeoutMs = 300L)

        store.beginScrub(25_000L)
        assertTrue(store.state.value.isScrubbing)
        assertEquals(25_000L, store.state.value.displayPositionMs)

        store.commitScrub(30_000L)
        assertFalse(store.state.value.isScrubbing)
        assertEquals(30_000L, store.state.value.pendingSeekTargetMs)
        assertEquals(30_000L, store.state.value.displayPositionMs)

        // 100ms 后底层仍上报旧位置 2_000ms，界面必须保持 30_000ms 防弹回
        now = 1_100L
        store.reconcileClock(actualPositionMs = 2_000L)
        assertEquals(30_000L, store.state.value.pendingSeekTargetMs)
        assertEquals(30_000L, store.state.value.displayPositionMs)

        // 超过 300ms 仍未确认，应自动按底层实际位置回退
        now = 1_350L
        store.reconcileClock(actualPositionMs = 2_500L)
        assertNull(store.state.value.pendingSeekTargetMs)
        assertEquals(2_500L, store.state.value.displayPositionMs)

        // 再次 Seek，若底层在 120ms 内到达误差 ≤ 600ms 的位置则立即解锁
        now = 2_000L
        store.commitScrub(40_000L)
        now = 2_120L
        store.reconcileClock(actualPositionMs = 40_300L)
        assertNull(store.state.value.pendingSeekTargetMs)
        assertEquals(40_300L, store.state.value.displayPositionMs)
    }

    @Test
    fun queueReorderAndRemovePreservesCurrentTrack() {
        val store = PlaybackStore(initialQueue = sampleTracks())
        store.selectTrackAt(1) // 雨后蘑菇
        assertEquals("t2", store.state.value.currentTrack?.id)

        store.moveQueueItem(fromIndex = 1, toIndex = 0)
        assertEquals(0, store.state.value.currentIndex)
        assertEquals("t2", store.state.value.currentTrack?.id)

        store.removeFromQueue(2)
        assertEquals(2, store.state.value.queue.size)
        assertEquals("t2", store.state.value.currentTrack?.id)
    }

    @Test
    fun unknownDurationKeepsPositionUntilThePlayerReportsDuration() {
        val store = PlaybackStore(initialQueue = listOf(sampleTracks().first().copy(durationMs = 0L)), clockMs = { 500L })
        store.reconcileClock(25000L, isPlaying = true)
        assertEquals(25000L, store.currentPositionMs())
        assertEquals(0L, store.state.value.durationMs)
        store.advanceClock(26000L, 54000L)
        assertEquals(54000L, store.state.value.durationMs)
        assertEquals(26000L, store.state.value.displayPositionMs)
    }

    @Test
    fun appendDoesNotResetPlaybackClockOrSelection() {
        val tracks = sampleTracks()
        val store = PlaybackStore(initialQueue = tracks.take(2), clockMs = { 1000L })
        store.selectTrackAt(1)
        store.reconcileClock(24000L, isPlaying = true)
        store.enqueue(tracks.last(), next = false)
        assertEquals(tracks, store.state.value.queue)
        assertEquals(1, store.state.value.currentIndex)
        assertEquals(24000L, store.currentPositionMs())
        assertTrue(store.state.value.isPlaying)
    }

    @Test
    fun cyclePlayModeTransitionsCorrectly() {
        val store = PlaybackStore(initialQueue = sampleTracks())
        assertEquals(PlayMode.Sequential, store.state.value.playMode)
        assertEquals(PlayMode.Loop, store.cyclePlayMode())
        assertEquals(PlayMode.Shuffle, store.cyclePlayMode())
        assertEquals(PlayMode.RepeatOne, store.cyclePlayMode())
        assertEquals(PlayMode.Sequential, store.cyclePlayMode())
    }

    @Test
    fun playOrAddTrackResetsClockAnchorImmediately() {
        var now = 1_000L
        val tracks = sampleTracks()
        val store = PlaybackStore(initialQueue = tracks, clockMs = { now })
        store.commitScrub(45_000L)
        assertEquals(45_000L, store.currentPositionMs())
        now = 2_000L
        store.playOrAddTrack(tracks[1])
        assertEquals("t2", store.state.value.currentTrack?.id)
        assertEquals(0L, store.currentPositionMs())
    }

    @Test
    fun localPlaybackDefaultsToFullVolume() {
        val store = PlaybackStore(initialQueue = sampleTracks())
        assertEquals("local", store.state.value.outputTargetId)
        assertEquals(1f, store.state.value.volume, 0.0001f)
    }

    @Test
    fun `断线恢复必须校验播放请求序号、暂停意图与输出目标`() {
        val cut = PlaybackController.Interrupted(
            trackId = "t-1",
            positionMs = 12_000L,
            qualityKey = "320",
            atMs = 10_000L,
            requestId = 5L,
        )
        // 原曲、原请求、仍在播放意图且 60 秒内 → 允许续播
        assertTrue(shouldResumeAfterRoute(cut, 5L, "t-1", "local", isPlayingIntent = true, nowMs = 25_000L))
        // 用户刚按暂停 → 拒绝自动出声
        assertFalse(shouldResumeAfterRoute(cut, 5L, "t-1", "local", isPlayingIntent = false, nowMs = 25_000L))
        // 期间操作使请求序号推进 → 拒绝
        assertFalse(shouldResumeAfterRoute(cut, 6L, "t-1", "local", isPlayingIntent = true, nowMs = 25_000L))
        // 切歌或切输出 → 拒绝
        assertFalse(shouldResumeAfterRoute(cut, 5L, "t-2", "local", isPlayingIntent = true, nowMs = 25_000L))
        assertFalse(shouldResumeAfterRoute(cut, 5L, "t-1", "spk-1", isPlayingIntent = true, nowMs = 25_000L))
        // 超过 60 秒恢复窗口 → 拒绝
        assertFalse(shouldResumeAfterRoute(cut, 5L, "t-1", "local", isPlayingIntent = true, nowMs = 71_000L))
    }

}
