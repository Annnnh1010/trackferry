package com.trackferry.nativeapp.core

import com.trackferry.nativeapp.data.SandboxRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinSearchTest {

    @Test
    fun searchesByChineseFullPinyinAndInitials() {
        val repo = SandboxRepository()
        val tracks = repo.library.value.tracks

        assertTrue(PinyinSearch.searchTracks(tracks, "树洞").any { it.id == "tf-01" })
        assertTrue(PinyinSearch.searchTracks(tracks, "shudong").any { it.id == "tf-01" })
        assertTrue(PinyinSearch.searchTracks(tracks, "sd").any { it.id == "tf-01" })
        assertEquals(3, PinyinSearch.searchTracks(tracks, "ljxh").size)
        assertTrue(PinyinSearch.searchTracks(tracks, "qdg").any { it.id == "tf-04" })
    }
}
