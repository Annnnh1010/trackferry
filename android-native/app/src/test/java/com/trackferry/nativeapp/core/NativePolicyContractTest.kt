package com.trackferry.nativeapp.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlin.math.abs
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.trackferry.nativeapp.player.AudioDspController
import com.trackferry.nativeapp.player.PlaybackStore
import com.trackferry.nativeapp.model.PlayMode
import com.trackferry.nativeapp.model.ClientMeInfo
import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.RouteKind
import com.trackferry.nativeapp.model.ServerConfig
import com.trackferry.nativeapp.network.ClientApiService
import com.trackferry.nativeapp.network.RouteSelector
import com.trackferry.nativeapp.network.PingProbe
import com.trackferry.nativeapp.network.PingResult
import com.trackferry.nativeapp.player.TrackFerryPcmProcessor
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NativePolicyContractTest {
    private val fixtures get() = File(requireNotNull(System.getProperty("trackferry.policy.fixtures"))).parentFile!!

    private fun compare(expected: Any?, actual: Any?, subset: Boolean): Boolean = when {
        expected is JSONObject && actual is JSONObject ->
            (subset || expected.length() == actual.length()) && expected.keys().asSequence().all { field ->
                actual.has(field) && compare(expected.get(field), actual.get(field), subset)
            }
        expected is JSONArray && actual is JSONArray ->
            expected.length() == actual.length() && (0 until expected.length()).all { compare(expected.get(it), actual.get(it), subset) }
        expected is Number && actual is Number -> expected.toString() == actual.toString()
        else -> expected == actual
    }

    @Test
    fun productionAdaptersUseCoreResults() = kotlinx.coroutines.runBlocking {
        assumeTrue(System.getProperty("trackferry.test.nativeLibrary") != null)
        check(TfCoreBridge.hasCompatiblePolicyContract)
        val member = ClientMeInfo(role = "member", allAlarmDevices = false, canSettings = false, alarmDevices = setOf("room"))
        assertEquals(true, member.canManageSpeakerAlarm("room"))
        assertEquals(false, member.canManageSpeakerAlarm("other"))
        val config = ServerConfig(lanUrl = "http://127.0.0.1:1", wanUrl = "http://127.0.0.1:2", serverId = "test", wanQuality = QualityTier.Standard192)
        val selector = RouteSelector(PingProbe { url, _ -> PingResult(reachable = true, serverId = if (url == config.lanUrl) "" else "test") })
        val (route, quality) = selector.selectRoute(config, isOnWifi = true)
        assertEquals(RouteKind.Wan, route.kind)
        assertEquals(QualityTier.Standard192, quality)
        val response = JSONObject("""{"targets":[{"id":"a","status":"failed","message":"写入未完成"}]}""")
        assertEquals("写入未完成", TfCoreBridge.writeOutcome(response, listOf("a"))?.getString("error"))
        assertEquals(false, ClientApiService.parsePlaylistsJson("""{"playlists":[{"guid":"a","can_manage":false}]}""").single().canManage)
    }

    @Test
    fun shuffleReordersTheQueueForRealAndRestoresIt() {
        assumeTrue(System.getProperty("trackferry.test.nativeLibrary") != null)
        val tracks = (1..20).map { ClientApiService.parseTrackObject(JSONObject().put("id", "s$it"), "", "", "original") }
        val store = PlaybackStore(initialQueue = tracks)
        try {
        store.selectTrackAt(4)
        store.setPlayMode(PlayMode.Shuffle)
        store.arrange(true)
        val shuffled = store.state.value.queue
        assertEquals(0, store.state.value.currentIndex)
        assertEquals("s5", shuffled[0].id)
        assertEquals(tracks.map { it.id }.sorted(), shuffled.map { it.id }.sorted())
        assertTrue(shuffled != tracks)
        // 随机下一首就是列表里的下一首，「接下来」所见即所放
        assertEquals(1, store.computeNextIndex())
        store.arrange(false)
        assertEquals(tracks, store.state.value.queue)
        assertEquals(4, store.state.value.currentIndex)
        } finally {
            store.closeQueue()
        }
    }

    @Test
    fun nativePlaybackAndLyricsMatchSharedBehavior() {
        assumeTrue(System.getProperty("trackferry.test.nativeLibrary") != null)
        check(TfCoreBridge.hasCompatiblePolicyContract)
        File(fixtures, "lyrics.tsv").readLines().forEach { line ->
            val (source, time, text) = line.split('\t')
            val first = LyricsParser.parse(source.replace("\\n", "\n")).first()
            assertEquals(line, time.toLong(), first.startMs)
            assertEquals(line, text.replace("\\n", "\n"), listOfNotNull(first.text, first.translation).joinToString("\n"))
        }
        File(fixtures, "playback.tsv").readLines().forEach { line ->
            val (mode, count, index, event, next) = line.split('\t')
            val tracks = List(count.toInt()) { number ->
                ClientApiService.parseTrackObject(JSONObject().put("id", number + 1), "", "", "original")
            }
            val store = PlaybackStore()
            try {
                store.setQueue(tracks, index.toInt())
                store.setPlayMode(when (mode) {
                    "order" -> PlayMode.Sequential
                    "loop" -> PlayMode.Loop
                    "shuffle" -> PlayMode.Shuffle
                    "one" -> PlayMode.RepeatOne
                    else -> error(mode)
                })
                assertEquals(line, next.toInt(), store.computeNextIndex(autoAdvance = event == "ended"))
            } finally {
                store.closeQueue()
            }
        }
        assertEquals("酷我", SourceCatalog.sourceDisplayName("kuwo"))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun pcmThroughMedia3AndJniTracksPeaksAndReturnsToExactBypass() {
        assumeTrue(System.getProperty("trackferry.test.nativeLibrary") != null)
        val dsp = AudioDspController()
        val processor = TrackFerryPcmProcessor(dsp)
        for (channels in listOf(1, 2, 6)) {
            val format = AudioProcessor.AudioFormat(48000, channels, C.ENCODING_PCM_16BIT)
            assertEquals(format, processor.configure(format))
            processor.flush()
            // 每帧相同（偶数声道 31000、奇数声道 -31000），前视限幅器的固定延迟不影响逐帧比较
            val source = ByteBuffer.allocateDirect(4096 * channels).order(ByteOrder.nativeOrder())
            repeat(2048 * channels) { source.putShort(if (it % channels % 2 == 0) 31000 else -31000) }
            source.flip()
            // 限幅器前视 2 ms：48 kHz 下输出整体晚 95 帧，开头补静音
            val delayBytes = (48000 * 2 / 1000 - 1) * channels * 2
            dsp.selectPreset("flat")
            processor.queueInput(source.duplicate())
            val first = processor.output
            repeat(delayBytes) { assertEquals(0.toByte(), first.get(it)) }
            assertEquals(source.duplicate().limit(source.limit() - delayBytes), first.duplicate().position(delayBytes))
            dsp.setPreampDb(6f)
            processor.queueInput(source.duplicate())
            val boosted = processor.output
            assertEquals(false, source == boosted)
            repeat(boosted.remaining() / 2) { assertTrue(abs(boosted.getShort(it * 2).toInt()) <= 32767 * 0.978) }
            assertEquals(true, dsp.eqState.value.hardwareAttached)
            assertEquals(false, dsp.debugReport().contains("超限 0 "))
            // 关掉调音后限幅器慢慢放开，最后回到逐位直通
            dsp.toggleBypass()
            repeat(40) {
                processor.queueInput(source.duplicate())
                val output = processor.output
                if (it == 39) assertEquals(source, output)
            }
            processor.reset()
            assertEquals(false, dsp.eqState.value.hardwareAttached)
        }
    }

    @Test
    fun sharedVectorsCrossTheActualJniBridge() {
        assumeTrue(System.getProperty("trackferry.test.nativeLibrary") != null)
        assertEquals(true, TfCoreBridge.hasCompatiblePolicyContract)
        val directory = java.nio.file.Files.createTempDirectory("tf-bridge-").toFile()
        val queue = TfCoreBridge.openClientQueue()
        val mirror = TfCoreBridge.openMirror(File(directory, "曲库.sqlite3").absolutePath)
        try {
            check(queue != 0L && mirror != 0L)
            for (suite in listOf("policy_cases", "queue", "mirror")) {
                val vectors = JSONArray(File(fixtures, "$suite.json").readText())
                check(vectors.length() > 0)
                for (index in 0 until vectors.length()) {
                    val vector = vectors.getJSONObject(index)
                    val name = vector.getString("name")
                    val request = vector.getJSONObject("request")
                    val response = requireNotNull(when (suite) {
                        "queue" -> TfCoreBridge.queueEnvelope(queue, request)
                        "mirror" -> TfCoreBridge.mirrorCall(mirror, request.toString())
                        else -> TfCoreBridge.policyEnvelope(request)
                    }) { name }
                    val error = vector.optBoolean("error")
                    assertEquals(name, !error, response.getBoolean("ok"))
                    assertEquals(name, !error, response.has("data"))
                    if (error) check(response.getString("error").isNotBlank())
                    else assertEquals("$name · $response", true, compare(vector.get("expected"), response.get("data"), suite == "mirror"))
                }
            }
        } finally {
            TfCoreBridge.closeClientQueue(queue)
            TfCoreBridge.closeMirror(mirror)
            directory.deleteRecursively()
        }
    }
}
