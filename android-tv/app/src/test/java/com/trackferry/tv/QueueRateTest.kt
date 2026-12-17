package com.trackferry.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueRateTest {
    @Test fun replacesEverythingButTheSongPlaying() {
        assertEquals(listOf(0..1, 3..4), staleRanges(5, 2) { true })
        assertEquals(listOf(1..2), staleRanges(3, 0) { true })
        assertEquals(listOf(0..1), staleRanges(3, 2) { true })
    }

    @Test fun leavesTheQueueAloneWhenNothingChanged() {
        assertEquals(emptyList<IntRange>(), staleRanges(5, 2) { false })
        // 只有正在放的这首还是旧音质
        assertEquals(emptyList<IntRange>(), staleRanges(5, 2) { it == 2 })
        assertEquals(emptyList<IntRange>(), staleRanges(0, 0) { true })
        assertEquals(emptyList<IntRange>(), staleRanges(1, 0) { true })
    }
}
