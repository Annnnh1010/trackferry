package com.trackferry.nativeapp.data

import com.trackferry.nativeapp.network.ClientApiService
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RustEnvelopeAndManagersTest {
    @Test
    fun readsTracksFromTfCoreEnvelopeData() {
        val search = JSONObject("""{"ok":true,"data":[{"track":{"id":"42","title":"夜渡潮声"},"score":90,"match_reason":"title"}]}""")
        val arr = rustTrackArray(search)
        assertEquals(1, arr?.length())
        assertEquals("42", arr!!.getJSONObject(0).getJSONObject("track").getString("id"))

        val byArtist = JSONObject("""{"ok":true,"data":[{"id":"7","title":"港湾"}]}""")
        assertEquals("7", rustTrackArray(byArtist)!!.getJSONObject(0).getString("id"))
    }

    @Test
    fun failedOrLegacyEnvelopeFallsBack() {
        assertNull(rustTrackArray(JSONObject("""{"ok":false,"error":"曲库锁异常"}""")))
        assertNull(rustTrackArray(null))
    }

    @Test
    fun playlistCarriesManagePermissionAndManagers() {
        val body = """{"playlists":[
            {"id":"3","name":"跑步","count":2,"can_manage":false,"managers":[{"id":2,"name":"妈妈"},{"id":3,"name":"小明"}]},
            {"id":"4","name":"睡前","count":1}
        ]}"""
        val lists = ClientApiService.parsePlaylistsJson(body)
        val locked = lists.first { it.id == "3" }
        assertFalse(locked.canManage)
        assertEquals("妈妈、小明", locked.managersLabel)
        val open = lists.first { it.id == "4" }
        assertTrue(open.canManage)
        assertEquals("", open.managersLabel)
    }
}
