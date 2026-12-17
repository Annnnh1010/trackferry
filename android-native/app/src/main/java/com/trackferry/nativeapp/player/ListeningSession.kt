package com.trackferry.nativeapp.player

import com.trackferry.nativeapp.core.ListRules
import com.trackferry.nativeapp.model.ClientMeInfo
import com.trackferry.nativeapp.model.PlayMode
import com.trackferry.nativeapp.model.PlaybackSnapshot
import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.network.ClientApiService
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class HeardTrack(val track: Track, val time: Long)

internal class ListeningArchive(root: File, server: String, user: Long) {
    private val directory = File(root, "listen/" + MessageDigest.getInstance("SHA-256")
        .digest("$server:$user".toByteArray()).joinToString("") { "%02x".format(it) })
    private val position = File(directory, "position.json")
    private val history = File(directory, "history.json")
    private var lastQueue: List<Track>? = null
    private var revision = ""
    private var lastHistory: List<HeardTrack>? = null

    data class Snapshot(val queue: List<Track>, val index: Int, val positionMs: Long, val mode: PlayMode,
        val quality: QualityTier, val playlist: String?, val recent: List<HeardTrack>)

    private fun encode(track: Track): JSONObject {
        require(track.id.isNotBlank() && !track.id.contains("://") && !track.id.startsWith("remote-"))
        val cover = track.coverUrl?.substringAfter("/api/client/v1/cover/", "")?.substringBefore('?')
            ?.takeUnless { it.isBlank() || it.contains("://") || it.contains("..") }
        return JSONObject().put("id", track.id).put("title", track.title).put("artist", track.artist)
            .put("album", track.album).put("album_id", track.albumId).put("duration_ms", track.durationMs)
            .put("source", track.sourceKey).put("origin", track.origin).put("cover", cover)
    }

    private fun write(target: File, content: String) {
        directory.mkdirs()
        val temporary = File(directory, "${target.name}.new")
        temporary.writeText(content)
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun save(state: PlaybackSnapshot, positionMs: Long, playlist: String?, recent: List<HeardTrack>) {
        if (lastHistory !== recent) {
            val items = JSONArray()
            recent.forEach { items.put(encode(it.track).put("time", it.time)) }
            write(history, items.toString())
            lastHistory = recent
        }
        val current = state.currentTrack
        if (current == null) {
            position.delete()
            if (revision.isNotEmpty()) File(directory, "$revision.json").delete()
            lastQueue = null
            revision = ""
            return
        }
        require(state.queue.size <= ListRules.MAX_QUEUE)
        val next = if (state.queue === lastQueue) revision else UUID.randomUUID().toString()
        if (next != revision) {
            val tracks = JSONArray()
            state.queue.forEach { tracks.put(encode(it)) }
            write(File(directory, "$next.json"), tracks.toString())
        }
        write(position, JSONObject().put("schema_version", 1).put("revision", next)
            .put("id", current.id).put("index", state.currentIndex).put("position_ms", positionMs)
            .put("mode", state.playMode.name).put("quality", state.qualityTier.name).put("playlist", playlist).toString())
        if (revision.isNotEmpty() && next != revision) File(directory, "$revision.json").delete()
        lastQueue = state.queue
        revision = next
    }

    fun read(base: String): Snapshot {
        fun decode(value: JSONObject): Track {
            val id = value.getString("id")
            require(id.isNotBlank() && !id.contains("://") && !id.startsWith("remote-"))
            return ClientApiService.parseTrackObject(value, base, "", "original").copy(id = id, streamUrl = null)
        }
        val recent = if (history.isFile) {
            val items = JSONArray(history.readText())
            List(minOf(items.length(), 200)) { index ->
                val item = items.getJSONObject(index)
                HeardTrack(decode(item), item.getLong("time"))
            }
        } else emptyList()
        lastHistory = recent
        val empty = Snapshot(emptyList(), 0, 0, PlayMode.Sequential, QualityTier.Original, null, recent)
        if (!position.isFile) return empty
        val saved = JSONObject(position.readText())
        if (saved.optInt("schema_version") != 1) return empty
        val key = UUID.fromString(saved.getString("revision")).toString()
        val tracks = JSONArray(File(directory, "$key.json").readText())
        require(tracks.length() in 1..ListRules.MAX_QUEUE)
        val queue = List(tracks.length()) { decode(tracks.getJSONObject(it)) }
        val index = saved.getInt("index")
        require(queue.getOrNull(index)?.id == saved.getString("id"))
        revision = key
        lastQueue = queue
        return Snapshot(queue, index, saved.getLong("position_ms").coerceIn(0, queue[index].durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE),
            PlayMode.valueOf(saved.getString("mode")), QualityTier.valueOf(saved.getString("quality")),
            saved.optString("playlist").ifBlank { null }, recent)
    }
}

internal class ListeningSession(private val root: File, private val controller: PlaybackController, private val scope: CoroutineScope) {
    private val store = controller.store
    private val io = Mutex()
    private var owner = ""
    private var archive: ListeningArchive? = null
    private val _recent = MutableStateFlow<List<HeardTrack>>(emptyList())
    val recent = _recent.asStateFlow()
    private val _until = MutableStateFlow(0L)
    val until = _until.asStateFlow()
    private var timer: Job? = null
    private var observer: Job? = null
    private var warned = false
    private var lastSave = 0L
    private var lastPlayed = -1L
    val active get() = archive != null
    val partition get() = owner

    private data class Write(val archive: ListeningArchive, val state: PlaybackSnapshot, val position: Long,
        val playlist: String?, val history: List<HeardTrack>)
    private val pending = Channel<Write>(Channel.UNLIMITED)

    init {
        scope.launch(Dispatchers.IO) {
            for (write in pending) {
                try {
                    io.withLock { write.archive.save(write.state, write.position, write.playlist, write.history) }
                } catch (error: Exception) {
                    withContext(Dispatchers.Main.immediate) { if (archive === write.archive) warn() }
                }
            }
        }
    }

    private fun warn() {
        if (!warned) store.setErrorMessage("本次播放进度可能无法保存")
        warned = true
    }

    suspend fun bind(me: ClientMeInfo, base: String, valid: () -> Boolean) {
        val key = if (me.isLocalPlayer) "${me.serverId}:${me.userId}" else ""
        if (owner == key) return
        detach()
        if (key.isBlank()) return
        owner = key
        val file = ListeningArchive(root, me.serverId, me.userId)
        val restored = runCatching { withContext(Dispatchers.IO) { io.withLock { file.read(base) } } }
        if (!valid() || owner != key) return
        warned = false
        restored.onSuccess { saved ->
            _recent.value = saved.recent
            if (store.state.value.currentTrack == null && saved.queue.isNotEmpty()) {
                store.setQueue(saved.queue, saved.index, false)
                store.setPlayMode(saved.mode)
                store.setQualityTier(saved.quality)
                store.reconcileClock(saved.positionMs, isPlaying = false)
                controller.restorePlaylist(saved.playlist)
            }
        }.onFailure { warn() }
        archive = file
        observer = scope.launch {
            var previous: PlaybackSnapshot? = null
            store.state.collect { state ->
                if (state.outputTargetId != "local") return@collect
                if (previous?.queue !== state.queue || previous?.currentIndex != state.currentIndex ||
                    previous?.isPlaying != state.isPlaying || previous?.playMode != state.playMode ||
                    previous?.qualityTier != state.qualityTier || previous?.pendingSeekTargetMs != state.pendingSeekTargetMs) save()
                previous = state
            }
        }
    }

    fun save(periodic: Boolean = false) {
        val file = archive ?: return
        val state = store.state.value
        if (state.outputTargetId != "local" || state.isScrubbing) return
        val now = System.currentTimeMillis()
        if (periodic && now - lastSave < 5_000L) return
        lastSave = now
        pending.trySend(Write(file, state, store.currentPositionMs(), controller.playlist, _recent.value))
    }

    fun detach() {
        save()
        observer?.cancel()
        sleep(0)
        owner = ""
        archive = null
        _recent.value = emptyList()
        lastPlayed = -1
    }

    fun heard(track: Track, request: Long) {
        if (!active || request == lastPlayed || store.state.value.currentTrack?.id != track.id) return
        lastPlayed = request
        val previous = _recent.value
        _recent.value = (listOf(HeardTrack(track, System.currentTimeMillis())) +
            if (previous.firstOrNull()?.track?.id == track.id) previous.drop(1) else previous).take(200)
        save()
    }

    fun clearHistory() {
        _recent.value = emptyList()
        save()
    }

    fun sleep(minutes: Int) {
        timer?.cancel()
        _until.value = 0L
        if (!active || minutes !in listOf(15, 30, 45, 60)) return
        val end = System.currentTimeMillis() + minutes * 60_000L
        _until.value = end
        timer = scope.launch {
            delay((end - System.currentTimeMillis()).coerceAtLeast(0L))
            checkDeadline()
        }
    }

    fun checkDeadline(): Boolean {
        if (_until.value <= 0L || System.currentTimeMillis() < _until.value) return false
        _until.value = 0L
        if (active && store.state.value.let { it.outputTargetId == "local" && it.isPlaying }) controller.pauseFromSession()
        return true
    }
}
