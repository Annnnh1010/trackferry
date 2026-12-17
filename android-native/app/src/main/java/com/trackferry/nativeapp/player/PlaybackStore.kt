package com.trackferry.nativeapp.player

import com.trackferry.nativeapp.core.TfCoreBridge
import androidx.compose.runtime.Immutable
import com.trackferry.nativeapp.model.PlayMode
import com.trackferry.nativeapp.model.PlaybackSnapshot
import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * 低频播放时钟锚点（performance-plan 第 2 步）：
 * 只在播放、暂停、切歌、拖动、或偏差超过阈值校准时变化；
 * UI 进度条与歌词按屏幕刷新率自行插值，播放中静置时 MainApp 零重组。
 */
@Immutable
data class PlaybackClock(
    val anchorPosMs: Long = 0L,
    val anchorWallMs: Long = 0L,
    val isPlaying: Boolean = false,
    val durationMs: Long = 0L,
) {
    fun positionAt(nowWallMs: Long): Long {
        val raw = if (isPlaying && anchorWallMs > 0L) {
            anchorPosMs + (nowWallMs - anchorWallMs).coerceAtLeast(0L)
        } else {
            anchorPosMs
        }
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
    }
}

/**
 * §4 单一播放状态源：
 * - 界面只订阅 `state` 与 `spectrum`，不自持副本；
 * - 点击播控后立即乐观更新，底层确认后平滑校正；
 * - 拖动进度条时只改预览点，松手后进入 `pendingSeekTargetMs` 锁定态，
 *   底层确认落点（误差 ≤ 600ms）或超过 300ms 未确认则按底层真实位置回退，杜绝"弹回再跳走"。
 */
class PlaybackStore(
    initialQueue: List<Track> = emptyList(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    val seekConfirmationTimeoutMs: Long = 300L,
    initialLyricOffsetMs: Long = 0L,
    initialShowTranslation: Boolean = true,
) {
    private val queueLock = Any()
    private var queueHandle = TfCoreBridge.openClientQueue()
    private val _state = MutableStateFlow(
        PlaybackSnapshot(
            queue = initialQueue,
            currentIndex = 0,
            isPlaying = false,
            positionMs = 0L,
            durationMs = initialQueue.firstOrNull()?.durationMs ?: 0L,
            lyricOffsetMs = initialLyricOffsetMs,
            showTranslation = initialShowTranslation,
        )
    )
    val state: StateFlow<PlaybackSnapshot> = _state.asStateFlow()

    init {
        resetNativeQueue(initialQueue, 0)
    }

    private fun queueCommand(op: String, args: JSONObject.() -> Unit = {}): TfCoreBridge.QueueChange? =
        if (queueHandle == 0L) null else TfCoreBridge.clientQueueCall(queueHandle, op, args)

    private fun resetNativeQueue(tracks: List<Track>, index: Int): Int =
        queueCommand("reset") {
            put("ids", JSONArray(tracks.map(Track::id)))
            put("index", index)
            put("seed", kotlin.random.Random.nextLong())
        }?.current ?: index

    internal fun closeQueue() = synchronized(queueLock) {
        TfCoreBridge.closeClientQueue(queueHandle)
        queueHandle = 0
    }

    private val _spectrum = MutableStateFlow(FloatArray(32) { 0.08f })
    val spectrum: StateFlow<FloatArray> = _spectrum.asStateFlow()

    private val _clock = MutableStateFlow(
        PlaybackClock(
            anchorPosMs = 0L,
            anchorWallMs = clockMs(),
            isPlaying = false,
            durationMs = initialQueue.firstOrNull()?.durationMs ?: 0L,
        )
    )
    val clock: StateFlow<PlaybackClock> = _clock.asStateFlow()

    fun currentPositionMs(): Long {
        val s = _state.value
        if (s.isScrubbing) return s.scrubPreviewMs
        s.pendingSeekTargetMs?.let { return it }
        return _clock.value.positionAt(clockMs())
    }

    private fun syncClockAnchor(posMs: Long, durMs: Long, playing: Boolean) {
        val safeDur = durMs.coerceAtLeast(0L)
        _clock.value = PlaybackClock(
            anchorPosMs = posMs.coerceIn(0L, safeDur.takeIf { it > 0L } ?: Long.MAX_VALUE),
            anchorWallMs = clockMs(),
            isPlaying = playing,
            durationMs = safeDur,
        )
    }

    fun setQueue(tracks: List<Track>, startIndex: Int = 0, autoPlay: Boolean = true) = synchronized(queueLock) {
        if (tracks.isEmpty()) return@synchronized
        val safeIdx = resetNativeQueue(tracks, startIndex.coerceAtLeast(0)).coerceAtMost(tracks.lastIndex)
        _state.update { s ->
            s.copy(
                queue = tracks,
                currentIndex = safeIdx,
                isPlaying = autoPlay,
                positionMs = 0L,
                durationMs = tracks[safeIdx].durationMs,
                pendingSeekTargetMs = null,
                isScrubbing = false,
                errorMessage = null,
            )
        }
        syncClockAnchor(0L, tracks[safeIdx].durationMs, autoPlay)
    }

    /** 换服务端或退出登录：队列里的歌已经不属于当前曲库，连同进度一起清空。 */
    fun clearQueue() = synchronized(queueLock) {
        resetNativeQueue(emptyList(), -1)
        _state.update { s ->
            s.copy(
                queue = emptyList(),
                currentIndex = 0,
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
                durationMs = 0L,
                outputTargetId = "local",
                pendingSeekTargetMs = null,
                isScrubbing = false,
                errorMessage = null,
            )
        }
        syncClockAnchor(0L, 0L, false)
    }

    private var savedLocal: Pair<List<Track>, Int>? = null

    /** 从本机切去查看音箱/电视前记下本机的列表，切回来时放回去，不被远端的歌顶掉。 */
    fun saveLocalSession() = synchronized(queueLock) {
        val s = _state.value
        savedLocal = if (s.queue.isEmpty()) null else s.queue to s.currentIndex
    }

    /** 切回本机查看：放回切走前的本机列表。返回是否放回了。 */
    fun restoreLocalSession(): Boolean = synchronized(queueLock) {
        val (tracks, idx) = savedLocal ?: return@synchronized false
        savedLocal = null
        val safeIdx = resetNativeQueue(tracks, idx.coerceAtLeast(0)).coerceIn(0, tracks.lastIndex)
        _state.update { it.copy(queue = tracks, currentIndex = safeIdx, durationMs = tracks[safeIdx].durationMs, pendingSeekTargetMs = null, isScrubbing = false) }
        true
    }

    /** 已经从远端接回本机在放：不再放回旧的本机列表。 */
    fun dropLocalSession() = synchronized(queueLock) { savedLocal = null }

    /** 查看的音箱/电视没在放：歌、进度、列表都清掉，显示「没在放」，不留上一台的残影。 */
    fun showRemoteIdle() = synchronized(queueLock) {
        resetNativeQueue(emptyList(), -1)
        _state.update { s ->
            s.copy(
                queue = emptyList(),
                currentIndex = 0,
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
                durationMs = 0L,
                pendingSeekTargetMs = null,
                isScrubbing = false,
            )
        }
        syncClockAnchor(0L, 0L, false)
    }

    fun selectTrackAt(index: Int, autoPlay: Boolean = true) = synchronized(queueLock) {
        val selected = queueCommand("select") { put("index", index) }?.position
            ?: index.takeIf { it in _state.value.queue.indices } ?: -1
        if (selected < 0) return@synchronized
        _state.update { s ->
            s.copy(
                currentIndex = selected,
                isPlaying = autoPlay,
                positionMs = 0L,
                durationMs = s.queue[selected].durationMs,
                pendingSeekTargetMs = null,
                isScrubbing = false,
                errorMessage = null,
            )
        }
        syncClockAnchor(0L, _state.value.queue[selected].durationMs, autoPlay)
    }

    /** 1:1 对齐 here.ts:385-391：把服务端下发的续接歌曲追加到当前队列后面，不动当前播放曲目。 */
    fun appendDriftTracks(more: List<Track>, listName: String) = synchronized(queueLock) {
        if (more.isEmpty() || _state.value.currentTrack == null) return@synchronized
        val change = queueCommand("append_unique") { put("additions", JSONArray(more.map(Track::id))) }
        _state.update { s ->
            val fresh = if (change != null) change.appended.map(more::get) else {
                val seen = s.queue.map(Track::id).toHashSet()
                more.filter { seen.add(it.id) }
            }
            if (fresh.isEmpty()) return@update s
            s.copy(
                queue = s.queue + fresh,
                remoteQueueListName = listName.ifBlank { s.remoteQueueListName },
            )
        }
    }

    fun playOrAddTrack(track: Track) = synchronized(queueLock) {
        val change = queueCommand("play_or_append") { put("id", track.id) }
        _state.update { s ->
            val selected = change?.current ?: s.queue.indexOfFirst { it.id == track.id }.takeIf { it >= 0 } ?: s.queue.size
            val updatedQueue = s.queue.toMutableList().apply {
                if (selected == size) add(track) else set(selected, track)
            }
            s.copy(
                queue = updatedQueue,
                currentIndex = selected,
                isPlaying = true,
                positionMs = 0L,
                durationMs = track.durationMs,
                pendingSeekTargetMs = null,
                errorMessage = null,
            )
        }
        syncClockAnchor(0L, track.durationMs, true)
    }

    fun enqueueNext(track: Track) = enqueue(track, true)

    fun enqueue(track: Track, next: Boolean) = synchronized(queueLock) {
        val change = queueCommand("insert") {
            put("id", track.id)
            put("next", next)
            put("unique", true)
        }
        _state.update { s ->
            val insertAt = if (change != null) {
                if (change.position < 0) return@update s
                change.position
            } else {
                if (s.queue.any { it.id == track.id }) return@update s
                if (next) (s.currentIndex + 1).coerceIn(0, s.queue.size) else s.queue.size
            }
            val mutable = s.queue.toMutableList().apply { add(insertAt, track) }
            s.copy(queue = mutable)
        }
    }

    fun removeFromQueue(index: Int) = synchronized(queueLock) {
        val change = queueCommand("remove") {
            put("index", index)
            put("keep_one", true)
        }
        _state.update { s ->
            if (change != null && change.position < 0) return@update s
            if (index !in s.queue.indices || s.queue.size <= 1) return@update s
            val mutable = s.queue.toMutableList().apply { removeAt(index) }
            val nextIdx = change?.current ?: when {
                index < s.currentIndex -> s.currentIndex - 1
                index == s.currentIndex -> s.currentIndex.coerceAtMost(mutable.lastIndex)
                else -> s.currentIndex
            }
            s.copy(
                queue = mutable,
                currentIndex = nextIdx,
                durationMs = mutable[nextIdx].durationMs,
            )
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) = synchronized(queueLock) {
        val change = queueCommand("move") {
            put("from", fromIndex)
            put("to", toIndex)
        }
        _state.update { s ->
            if (change != null && change.position < 0) return@update s
            if (fromIndex !in s.queue.indices || toIndex !in s.queue.indices || fromIndex == toIndex) return@update s
            val mutable = s.queue.toMutableList()
            val item = mutable.removeAt(fromIndex)
            mutable.add(toIndex, item)
            val nextCurrent = change?.current ?: when {
                s.currentIndex == fromIndex -> toIndex
                fromIndex < s.currentIndex && toIndex >= s.currentIndex -> s.currentIndex - 1
                fromIndex > s.currentIndex && toIndex <= s.currentIndex -> s.currentIndex + 1
                else -> s.currentIndex
            }
            s.copy(queue = mutable, currentIndex = nextCurrent)
        }
    }

    fun setOptimisticPlaying(playing: Boolean) {
        val curPos = currentPositionMs()
        _state.update { it.copy(isPlaying = playing, positionMs = curPos) }
        syncClockAnchor(curPos, _state.value.durationMs, playing)
    }

    internal fun remotePlayAction(playing: Boolean, sandbox: Boolean): String? {
        if (sandbox || _state.value.outputTargetId == "local") return null
        setOptimisticPlaying(playing)
        return if (playing) "play" else "pause"
    }

    fun setBuffering(buffering: Boolean) {
        _state.update { it.copy(isBuffering = buffering) }
    }

    fun beginScrub(previewMs: Long) {
        _state.update { s ->
            s.copy(
                isScrubbing = true,
                scrubPreviewMs = previewMs.coerceIn(0L, s.durationMs.coerceAtLeast(1L)),
            )
        }
    }

    fun updateScrub(previewMs: Long) {
        _state.update { s ->
            s.copy(
                isScrubbing = true,
                scrubPreviewMs = previewMs.coerceIn(0L, s.durationMs.coerceAtLeast(1L)),
            )
        }
    }

    /**
     * 松手提交 Seek：记录目标点与时间戳，300ms 内锁定界面不弹回。
     */
    fun commitScrub(targetMs: Long) {
        val now = clockMs()
        var clamped = targetMs
        _state.update { s ->
            clamped = targetMs.coerceIn(0L, s.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE)
            s.copy(
                isScrubbing = false,
                scrubPreviewMs = clamped,
                pendingSeekTargetMs = clamped,
                pendingSeekStartedAtMs = now,
            )
        }
        syncClockAnchor(clamped, _state.value.durationMs, _state.value.isPlaying)
    }

    /**
     * 播放中低频时钟校准：绝不重写 `_state` 触发 MainApp 全树重组，
     * 仅在 pendingSeek 待解锁或与锚点插值偏差超过 180ms 时校准锚点。
     */
    fun advanceClock(actualPositionMs: Long, actualDurationMs: Long? = null) {
        val s = _state.value
        if (s.pendingSeekTargetMs != null || actualDurationMs != null && actualDurationMs > 0L && actualDurationMs != s.durationMs) {
            reconcileClock(actualPositionMs = actualPositionMs, actualDurationMs = actualDurationMs)
            return
        }
        val dur = (actualDurationMs?.takeIf { it > 0L } ?: s.durationMs).coerceAtLeast(0L)
        val clampedPos = actualPositionMs.coerceIn(0L, dur.takeIf { it > 0L } ?: Long.MAX_VALUE)
        val now = clockMs()
        val predicted = _clock.value.positionAt(now)
        if (abs(clampedPos - predicted) > 180L || _clock.value.durationMs != dur || _clock.value.isPlaying != s.isPlaying) {
            syncClockAnchor(clampedPos, dur, s.isPlaying)
        }
    }

    /**
     * 底层时钟上报真实进度：若处于 Seek 待确认期，在 300ms 内忽略旧位置，
     * 确认接近目标点或超 300ms 后解锁并校正为底层真实位置。
     */
    fun reconcileClock(actualPositionMs: Long, actualDurationMs: Long? = null, isPlaying: Boolean? = null) {
        val now = clockMs()
        _state.update { s ->
            val dur = (actualDurationMs?.takeIf { it > 0L } ?: s.durationMs).coerceAtLeast(0L)
            val clampedPos = actualPositionMs.coerceIn(0L, dur.takeIf { it > 0L } ?: Long.MAX_VALUE)
            val pending = s.pendingSeekTargetMs
            val resolvedPending: Long? = if (pending != null) {
                val matched = abs(clampedPos - pending) <= 600L
                val timedOut = (now - s.pendingSeekStartedAtMs) >= seekConfirmationTimeoutMs
                if (matched || timedOut) null else pending
            } else null

            s.copy(
                positionMs = clampedPos,
                durationMs = dur,
                isPlaying = isPlaying ?: s.isPlaying,
                pendingSeekTargetMs = resolvedPending,
            )
        }
        val cur = _state.value
        syncClockAnchor(cur.positionMs, cur.durationMs, cur.isPlaying)
    }

    fun setPlayMode(mode: PlayMode) {
        _state.update { it.copy(playMode = mode) }
    }

    fun updateRemotePlaybackMeta(
        queueCount: Int? = null,
        listName: String? = null,
        phase: String? = null,
    ) {
        _state.update { s ->
            s.copy(
                remoteQueueCount = queueCount ?: s.remoteQueueCount,
                remoteQueueListName = listName ?: s.remoteQueueListName,
                remotePhase = phase ?: s.remotePhase,
            )
        }
    }

    fun clearRemotePlaybackMeta() {
        _state.update { s ->
            s.copy(remoteQueueCount = 0, remoteQueueListName = "", remotePhase = "")
        }
    }

    fun cyclePlayMode(): PlayMode {
        var next = PlayMode.Sequential
        _state.update { s ->
            next = TfCoreBridge.queueRule(5, 0, 0, s.playMode.coreValue)?.let { value ->
                PlayMode.entries.first { it.coreValue == value }
            } ?: when (s.playMode) {
                PlayMode.Sequential -> PlayMode.Loop
                PlayMode.Loop -> PlayMode.Shuffle
                PlayMode.Shuffle -> PlayMode.RepeatOne
                PlayMode.RepeatOne -> PlayMode.Sequential
            }
            s.copy(playMode = next)
        }
        return next
    }

    /**
     * 同网页、音箱：随机是把列表真打乱。打开时当前这首排第一、其余随机，关掉时回到打乱前的顺序；
     * 「接下来」看到的就是真正要放的顺序。
     */
    fun arrange(shuffle: Boolean) = synchronized(queueLock) {
        queueCommand("arrange") { put("shuffle", shuffle) }?.let(::applyOrder)
    }

    private fun applyOrder(change: TfCoreBridge.QueueChange) {
        if (change.order.isEmpty()) return
        _state.update { s ->
            if (change.order.size != s.queue.size) return@update s
            s.copy(queue = change.order.map(s.queue::get), currentIndex = change.current.coerceIn(0, s.queue.lastIndex))
        }
    }

    fun computeNextIndex(autoAdvance: Boolean = false): Int = synchronized(queueLock) {
        val s = _state.value
        if (s.queue.isEmpty()) return@synchronized -1
        val policy = if (autoAdvance) 0 else 1
        queueCommand("navigate") {
            put("previous", false)
            put("mode", s.playMode.coreValue)
            put("flags", policy)
        }?.let { applyOrder(it); return@synchronized it.position }
        when (s.playMode) {
            PlayMode.RepeatOne -> if (autoAdvance) s.currentIndex else (s.currentIndex + 1) % s.queue.size
            PlayMode.Shuffle -> (s.currentIndex + 1) % s.queue.size // 列表已真打乱，按列表往下
            PlayMode.Loop -> (s.currentIndex + 1) % s.queue.size
            PlayMode.Sequential -> {
                if (s.currentIndex + 1 < s.queue.size) s.currentIndex + 1
                else -1
            }
        }
    }

    fun computePrevIndex(): Int = synchronized(queueLock) {
        val s = _state.value
        if (s.queue.isEmpty()) return@synchronized 0
        queueCommand("navigate") {
            put("previous", true)
            put("mode", s.playMode.coreValue)
            put("flags", 0)
        }?.position ?: if (s.currentIndex > 0) s.currentIndex - 1 else s.queue.lastIndex
    }

    fun setQualityTier(tier: QualityTier, applyImmediately: Boolean = true) {
        _state.update { s ->
            s.copy(
                qualityTier = tier,
                qualityApplyNonce = if (applyImmediately) s.qualityApplyNonce + 1L else s.qualityApplyNonce,
            )
        }
    }

    fun setOutputTarget(targetId: String) {
        _state.update { it.copy(outputTargetId = targetId) }
    }

    fun setVolume(volume: Float) {
        _state.update { it.copy(volume = volume.coerceIn(0f, 1f)) }
    }

    fun adjustLyricOffset(deltaMs: Long) {
        _state.update { it.copy(lyricOffsetMs = (it.lyricOffsetMs + deltaMs).coerceIn(-60_000L, 60_000L)) }
    }

    fun setLyricOffset(offsetMs: Long) {
        _state.update { it.copy(lyricOffsetMs = offsetMs.coerceIn(-60_000L, 60_000L)) }
    }

    fun resetLyricOffset() {
        _state.update { it.copy(lyricOffsetMs = 0L) }
    }

    fun setErrorMessage(message: String?) {
        // 所有弹给用户的报错都进诊断日志
        if (!message.isNullOrBlank() && message != _state.value.errorMessage) {
            com.trackferry.nativeapp.core.DiagLog.w("提示", message)
        }
        _state.update { it.copy(errorMessage = message) }
    }

    fun replaceCurrentTrack(track: Track) = synchronized(queueLock) {
        val current = _state.value.currentIndex
        queueCommand("refresh_id") {
            put("index", current)
            put("id", track.id)
        }
        _state.update { s ->
            if (s.currentIndex !in s.queue.indices) return@update s
            val updated = s.queue.toMutableList().apply { set(s.currentIndex, track) }
            s.copy(queue = updated, durationMs = track.durationMs)
        }
    }

    fun toggleTranslation() {
        _state.update { it.copy(showTranslation = !it.showTranslation) }
    }

    fun toggleCommentBubbles() {
        _state.update { it.copy(showCommentBubbles = !it.showCommentBubbles) }
    }

    /** 收藏状态立刻反映到播放页和队列里，不等曲库刷新。 */
    fun setFavorite(trackId: String, favorite: Boolean) = synchronized(queueLock) {
        _state.update { s ->
            s.copy(queue = s.queue.map { q -> if (q.id == trackId) q.copy(isFavorite = favorite) else q })
        }
    }

    fun syncTrackMetadata(updatedTracks: List<Track>) = synchronized(queueLock) {
        val byId = updatedTracks.associateBy { it.id }
        _state.update { s ->
            s.copy(queue = s.queue.map { q -> byId[q.id] ?: q })
        }
    }

    fun updateSpectrum(frame: FloatArray) {
        _spectrum.value = frame
    }

    private val PlayMode.coreValue: Int
        get() = when (this) {
            PlayMode.Sequential -> 0
            PlayMode.Shuffle -> 1
            PlayMode.RepeatOne -> 2
            PlayMode.Loop -> 3
        }
}
