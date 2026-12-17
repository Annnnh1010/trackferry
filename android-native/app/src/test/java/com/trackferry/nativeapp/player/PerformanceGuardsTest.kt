package com.trackferry.nativeapp.player

import androidx.compose.ui.graphics.Color
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 性能防倒退测试（performance-plan 第 7 步）：
 * 验证播放推进期间，低频 PlaybackSnapshot 零变动（杜绝 MainApp 根树高频重组），
 * 且 PlaybackClock 锚点插值随时间平滑线性递增。
 */
class PerformanceGuardsTest {

    @Test
    fun advancingClockDuringPlaybackDoesNotMutateLowFreqSnapshot() {
        var nowMs = 10_000L
        val track = Track(
            id = "t1",
            title = "树洞",
            artist = "林间信号",
            artistId = "ar1",
            album = "夜渡来信",
            albumId = "al1",
            durationMs = 180_000L,
            artwork = ArtworkPalette(Color(0xFF17323A), Color(0xFF0E2127), Color(0xFF56C2C9)),
        )
        val store = PlaybackStore(
            initialQueue = listOf(track),
            clockMs = { nowMs },
        )
        store.setOptimisticPlaying(true)
        val snapshotBefore = store.state.value

        // 模拟连续播放 10 秒（每 100ms 校准一次），PlaybackSnapshot 必须保持完全同一引用
        repeat(100) {
            nowMs += 100L
            val expected = (it + 1) * 100L
            store.advanceClock(actualPositionMs = expected, actualDurationMs = track.durationMs)
        }

        assertSame(snapshotBefore, store.state.value)
        assertEquals(10_000L, store.currentPositionMs())
        assertEquals(10_000L, store.clock.value.positionAt(nowMs))
    }
}
