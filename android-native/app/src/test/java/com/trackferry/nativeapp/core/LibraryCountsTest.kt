package com.trackferry.nativeapp.core

import com.trackferry.nativeapp.model.Artist
import com.trackferry.nativeapp.model.LibrarySnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryCountsTest {
    @Test
    fun totalsComeFromTheServerNotTheFirstPage() {
        // 第一页是空的或只有一部分，总数都以服务端报的为准
        val live = LibrarySnapshot(trackCount = 65, artistCount = 30)
        assertEquals(65, live.totalTracks())
        assertEquals(30, live.totalArtists())
        assertEquals(0, LibrarySnapshot().totalTracks())
        assertEquals(0, LibrarySnapshot(artists = emptyList<Artist>()).totalArtists())
    }

    @Test
    fun oneSourceIsTheWholeLibrary() {
        assertNull(sourceTracks(null, "files"))
        assertNull(sourceTracks(JSONObject("""{"source":"files","roots":[{"tracks":65}]}"""), "files"))
        assertNull(sourceTracks(JSONObject("""{"source":"feiniu","total":70,"roots":[{"tracks":65}]}"""), "feiniu"))
    }

    @Test
    fun severalSourcesCountTheirOwn() {
        val last = JSONObject(
            """{"source":"many","total":12,"roots":[{"tracks":40},{"tracks":25}],
               "parts":[{"source":"navidrome","roots":[{"tracks":3}]},{"source":"feiniu","total":12,"roots":[{"tracks":9}]}]}""",
        )
        assertEquals(65, sourceTracks(last, "files"))
        assertEquals(9, sourceTracks(last, "feiniu"))
        assertNull(sourceTracks(last, "emby"))
    }
}
