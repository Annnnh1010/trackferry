package com.trackferry.nativeapp.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveEventClientTest {

    @Test
    fun parsesHelloFlowAndPulseEvents() {
        val client = LiveEventClient(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            connectionProvider = { null },
        )
        val now = System.currentTimeMillis()
        client.handleEvent(
            "hello",
            """
            {
              "now_ms": $now,
              "flows": [
                {
                  "id": 10,
                  "kind": "push",
                  "device_id": "sp-study",
                  "device": "书房小爱音箱Pro",
                  "done": false,
                  "route": {
                    "decision": "takeover",
                    "title": "晴天",
                    "artist": "周杰伦",
                    "album": "叶惠美",
                    "cover": "cov-qt",
                    "duration_ms": 269000,
                    "online": "subsonic-1:qt",
                    "source": "subsonic-1",
                    "origin": "kw"
                  },
                  "run": { "id": 77, "outcome": "running" },
                  "player": {
                    "phase": "playing",
                    "elapsed": 120000,
                    "at_ms": ${now - 3000},
                    "volume": 55,
                    "ours": true
                  }
                }
              ],
              "pulses": {
                "sp-study": { "device_id": "sp-study", "name": "书房小爱音箱Pro", "state": "listening" }
              }
            }
            """.trimIndent(),
        )

        val snap = client.state.value
        assertTrue(snap.connected)
        assertEquals("listening", snap.pulses["sp-study"]?.state)
        val deck = snap.onDeck("sp-study")
        assertNotNull(deck)
        assertEquals("晴天", deck!!.title)
        assertEquals("周杰伦", deck.artist)
        assertEquals("叶惠美", deck.album)
        assertEquals("subsonic-1:qt", deck.onlineKey)
        assertEquals("kw", deck.origin)
        assertEquals(55, deck.volume)

        val pos = snap.estimatedPositionMs(deck)
        assertTrue("expected estimated pos around 123000, got $pos", pos in 122_000L..126_000L)

        // 推送暂停事件更新同一条 flow
        client.handleEvent(
            "flow",
            """
            {
              "id": 10,
              "kind": "push",
              "device_id": "sp-study",
              "done": false,
              "route": { "decision": "takeover", "title": "晴天", "duration_ms": 269000 },
              "player": { "phase": "paused", "elapsed": 135000, "at_ms": $now, "volume": 40, "ours": true }
            }
            """.trimIndent(),
        )
        val pausedSnap = client.state.value
        val pausedFlow = pausedSnap.onSpeaker("sp-study")
        assertNotNull(pausedFlow)
        assertEquals("paused", pausedFlow!!.phase)
        assertEquals(135_000L, pausedSnap.estimatedPositionMs(pausedFlow))
        assertEquals(40, pausedFlow.volume)

        // pulse 更新
        client.handleEvent(
            "pulse",
            """{"device_id":"sp-living","name":"客厅小爱","state":"sleep"}""",
        )
        assertEquals("sleep", client.state.value.pulses["sp-living"]?.state)
        assertNull(client.state.value.onDeck("sp-living"))
    }
}
