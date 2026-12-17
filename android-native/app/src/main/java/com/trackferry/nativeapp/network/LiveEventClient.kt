package com.trackferry.nativeapp.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * 服务端 `GET /api/live` SSE 事件流的单条实时播放/点歌流（1:1 对齐 `web/src/live.ts`）。
 */
data class LiveFlow(
    val id: Long,
    val kind: String = "",
    val deviceId: String = "",
    val deviceName: String = "",
    val said: String = "",
    val by: String = "",
    val done: Boolean = false,
    val runId: Long = 0L,
    val outcome: String = "",
    val phase: String = "",       // playing | paused | talking | resuming | ""
    val elapsedMs: Long = 0L,
    val atMs: Long = 0L,
    val volume: Int? = null,
    val ours: Boolean = false,
    val trackId: Long = 0L,
    val onlineKey: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val cover: String = "",
    val durationMs: Long = 0L,
    val source: String = "",
    val origin: String = "",
)

data class LivePulse(
    val deviceId: String,
    val name: String = "",
    val state: String = "", // listening | off | sleep | unlinked | error
)

data class LiveSnapshot(
    val connected: Boolean = false,
    val flows: List<LiveFlow> = emptyList(),
    val pulses: Map<String, LivePulse> = emptyMap(),
    val clockSkewMs: Long = 0L,
) {
    fun serverNowMs(): Long = System.currentTimeMillis() + clockSkewMs

    /** 某台音箱当前真正在播/暂停的流（对齐 `live.ts:onSpeaker`）。 */
    fun onSpeaker(deviceId: String): LiveFlow? =
        flows.lastOrNull { it.deviceId == deviceId && !it.done && it.phase.isNotBlank() }

    /** 某台音箱当前正在放或刚发出的流（对齐 `live.ts:onDeck`）。 */
    fun onDeck(deviceId: String): LiveFlow? =
        flows.lastOrNull { f ->
            f.deviceId == deviceId && !f.done && f.title.isNotBlank() &&
                (f.phase.isNotBlank() || (f.kind != "try" && f.kind != "test" && f.outcome == "running"))
        }

    /** 根据服务端时间戳推算实时位置（对齐 `live.ts:position`）。 */
    fun estimatedPositionMs(flow: LiveFlow): Long {
        val base = flow.elapsedMs.coerceAtLeast(0L)
        val extra = if (flow.phase == "playing" && flow.atMs > 0L) {
            (serverNowMs() - flow.atMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val raw = base + extra
        return if (flow.durationMs > 0L) raw.coerceIn(0L, flow.durationMs) else raw
    }
}

/**
 * 持久化连接 `GET /api/live` SSE，为「此刻」页远程音箱同步、进度条/歌词走动与「看哪台音箱」提供实时数据。
 */
class LiveEventClient(
    private val scope: CoroutineScope,
    private val connectionProvider: suspend () -> Pair<String, String>?,
) {
    private val sseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // SSE 长连接无读超时
        .retryOnConnectionFailure(true)
        .build()

    private val _state = MutableStateFlow(LiveSnapshot())
    val state: StateFlow<LiveSnapshot> = _state.asStateFlow()

    private var streamJob: Job? = null
    private var streamCall: okhttp3.Call? = null
    private var generation = 0L
    internal var onUpdate: ((String, String) -> Unit)? = null
    internal var onExperienceChanged: ((String) -> Unit)? = null
    internal var onNetworkChanged: ((String, String, List<String>) -> Unit)? = null

    @Synchronized
    fun ensureRunning() {
        if (streamJob?.isActive == true) return
        val epoch = ++generation
        streamJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val conn = runCatching { connectionProvider() }.getOrNull()
                if (conn == null) {
                    _state.value = _state.value.copy(connected = false)
                    delay(3_000L)
                    continue
                }
                val (baseUrl, token) = conn
                runCatching {
                    val reqBuilder = Request.Builder()
                        .url("${baseUrl.trimEnd('/')}/api/client/v1/live?${NativeUpdates.TARGET}")
                        .header("Accept", "text/event-stream")
                    if (token.isNotBlank()) {
                        reqBuilder.header("Authorization", "Bearer $token")
                    }
                    val call = sseClient.newCall(reqBuilder.build())
                    synchronized(this@LiveEventClient) {
                        if (generation != epoch || !isActive) return@launch
                        streamCall = call
                    }
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) error("SSE HTTP ${resp.code}")
                        val body = resp.body ?: error("empty SSE body")
                        val reader = BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))
                        var eventName = ""
                        val dataBuf = StringBuilder()
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            when {
                                line.startsWith("event:") -> eventName = line.removePrefix("event:").trim()
                                line.startsWith("data:") -> {
                                    if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                                    dataBuf.append(line.removePrefix("data:").trim())
                                }
                                line.isBlank() -> {
                                    if (dataBuf.isNotEmpty()) {
                                        if (eventName == "experience_changed") {
                                            if (isActive) onExperienceChanged?.invoke(token)
                                            return@launch
                                        }
                                        synchronized(this@LiveEventClient) {
                                            if (generation != epoch || !isActive) return@launch
                                            if (eventName == "update") onUpdate?.invoke(token, dataBuf.toString())
                                            else handleEvent(eventName, dataBuf.toString())
                                        }
                                        dataBuf.setLength(0)
                                    }
                                    eventName = ""
                                }
                            }
                        }
                    }
                }.onFailure {
                    if (isActive && onExperienceChanged != null) {
                        delay(3_000L)
                        if (isActive) onExperienceChanged?.invoke(token)
                        return@launch
                    }
                }
                synchronized(this@LiveEventClient) {
                    if (generation != epoch || !isActive) return@launch
                    streamCall = null
                    _state.value = _state.value.copy(connected = false)
                }
                delay(3_000L)
            }
        }
    }

    @Synchronized
    fun stop() {
        generation++
        streamJob?.cancel()
        streamJob = null
        streamCall?.cancel()
        streamCall = null
        _state.value = LiveSnapshot()
    }

    internal fun handleEvent(eventName: String, payload: String) {
        when (eventName) {
            "hello" -> runCatching {
                val root = JSONObject(payload)
                val flowsArr = root.optJSONArray("flows") ?: JSONArray()
                val flows = buildList(flowsArr.length()) {
                    for (i in 0 until flowsArr.length()) {
                        flowsArr.optJSONObject(i)?.let { add(parseFlow(it)) }
                    }
                }
                val pulsesObj = root.optJSONObject("pulses")
                val pulses = mutableMapOf<String, LivePulse>()
                if (pulsesObj != null) {
                    val keys = pulsesObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        pulsesObj.optJSONObject(k)?.let { p ->
                            pulses[k] = LivePulse(
                                deviceId = p.optString("device_id").ifBlank { k },
                                name = p.optString("name"),
                                state = p.optString("state"),
                            )
                        }
                    }
                }
                val nowMs = root.optLong("now_ms", 0L)
                val skew = if (nowMs > 0L) nowMs - System.currentTimeMillis() else 0L
                _state.value = LiveSnapshot(
                    connected = true,
                    flows = flows,
                    pulses = pulses,
                    clockSkewMs = skew,
                )
            }
            "flow" -> runCatching {
                val f = parseFlow(JSONObject(payload))
                val cur = _state.value
                val merged = (cur.flows.filter { it.id != f.id } + f)
                    .sortedBy { it.id }
                    .let { list ->
                        list.filterIndexed { i, item -> i >= list.size - 12 || !item.done }
                    }
                _state.value = cur.copy(connected = true, flows = merged)
            }
            "network_changed" -> runCatching {
                val obj = JSONObject(payload)
                val home = obj.optString("home_url", "").trim().trimEnd('/')
                val away = obj.optString("away_url", "").trim().trimEnd('/')
                onNetworkChanged?.invoke(home, away, obj.removedAwayUrls())
            }
            "pulse" -> runCatching {
                val p = JSONObject(payload)
                val devId = p.optString("device_id").ifBlank { return }
                val pulse = LivePulse(
                    deviceId = devId,
                    name = p.optString("name"),
                    state = p.optString("state"),
                )
                val cur = _state.value
                _state.value = cur.copy(connected = true, pulses = cur.pulses + (devId to pulse))
            }
        }
    }

    companion object {
        internal fun parseFlow(obj: JSONObject): LiveFlow {
            val route = obj.optJSONObject("route")
            val run = obj.optJSONObject("run")
            val song = run?.optJSONObject("song")
            val player = obj.optJSONObject("player")
            val useRoute = route != null && route.optString("decision") != "native" && route.optString("title").isNotBlank()
            val title = if (useRoute) route!!.optString("title") else song?.optString("title").orEmpty()
            val artist = if (useRoute) route!!.optString("artist") else song?.optString("artist").orEmpty()
            val album = if (useRoute) route!!.optString("album") else song?.optString("album").orEmpty()
            val cover = if (useRoute) route!!.optString("cover") else song?.optString("cover").orEmpty()
            val durationMs = if (useRoute) route!!.optLong("duration_ms", 0L) else song?.optLong("duration_ms", 0L) ?: 0L
            val trackId = (if (useRoute) route!!.optLong("track_id", 0L) else 0L).takeIf { it > 0L }
                ?: song?.optLong("track_id", 0L) ?: 0L
            val onlineKey = (if (useRoute) route!!.optString("online") else "").ifBlank { song?.optString("online").orEmpty() }
            val source = (if (useRoute) route!!.optString("source") else "").ifBlank { song?.optString("source").orEmpty() }
            val origin = (if (useRoute) route!!.optString("origin") else "").ifBlank { song?.optString("origin").orEmpty() }
            val vol = if (player != null && player.has("volume") && !player.isNull("volume")) {
                player.optInt("volume", -1).takeIf { it >= 0 }
            } else null
            return LiveFlow(
                id = obj.optLong("id", 0L),
                kind = obj.optString("kind"),
                deviceId = obj.optString("device_id"),
                deviceName = obj.optString("device"),
                said = obj.optString("said"),
                by = obj.optString("by"),
                done = obj.optBoolean("done", false),
                runId = run?.optLong("id", 0L) ?: 0L,
                outcome = run?.optString("outcome").orEmpty(),
                phase = player?.optString("phase").orEmpty(),
                elapsedMs = player?.optLong("elapsed", 0L) ?: 0L,
                atMs = player?.optLong("at_ms", 0L) ?: 0L,
                volume = vol,
                ours = player?.optBoolean("ours", false) ?: false,
                trackId = trackId,
                onlineKey = onlineKey,
                title = title,
                artist = artist,
                album = album,
                cover = cover,
                durationMs = durationMs,
                source = source,
                origin = origin,
            )
        }
    }
}
