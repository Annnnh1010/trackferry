package com.trackferry.nativeapp.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.trackferry.nativeapp.data.AudioCacheManager
import com.trackferry.nativeapp.data.NetworkRepository
import com.trackferry.nativeapp.data.SandboxAudioGenerator
import com.trackferry.nativeapp.data.SwitchingRepository
import com.trackferry.nativeapp.data.TrackFerryRepository
import com.trackferry.nativeapp.model.OutputKind
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.PlayMode
import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.Track
import com.trackferry.nativeapp.widget.TrackFerryWidgetUpdater
import com.trackferry.nativeapp.widget.WidgetPlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import kotlin.math.abs

/** 音箱进度和本机推算差多少以内算「同一处」，不跟着服务端的估算来回拉。 */
private const val REMOTE_SWITCH_WAIT_MS = 15_000L
private const val REMOTE_PUSH_WAIT_MS = 25_000L
private const val REMOTE_DRIFT_TOLERANCE_MS = 3_000L

/**
 * 统一播放控制器：
 * - 首帧 0ms 零阻塞：命中 `AudioCacheManager` 本地缓存秒开，未命中走带 Bearer Token 的流媒体；
 * - 自动将实时播放态与当前歌词同步至 Glance 桌面小组件。
 */
@OptIn(UnstableApi::class)
class PlaybackController(
    private val context: Context,
    val store: PlaybackStore,
    val dsp: AudioDspController,
    private val repository: TrackFerryRepository,
    private val audioGenerator: SandboxAudioGenerator,
    private val audioCacheManager: AudioCacheManager? = null,
    private val okHttpClient: OkHttpClient? = null,
    private val tokenProvider: (() -> String)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val listening by lazy { ListeningSession(context.filesDir, this, scope) }
    internal val playlist get() = activePlaylistId
    private var playRequest = 0L
    internal fun restorePlaylist(id: String?) {
        activePlaylistId = id
        activePlaylistSessionMs = System.currentTimeMillis()
        lastProgressReportWallMs = 0L
    }

    private var player: ExoPlayer? = null
    private var loadJob: Job? = null
    private var driftJob: Job? = null
    private var clockJob: Job? = null
    private var remoteSyncJob: Job? = null
    private var tvSnapshot: NetworkRepository.TvSnapshot? = null
    private var activeTrackId: String? = null
    private var activeQualityKey: String = QualityTier.Original.key
    /** 放到一半线路断了：记下请求序号、位置和音质，选好新线路后从这里接着放。 */
    internal data class Interrupted(
        val trackId: String,
        val positionMs: Long,
        val qualityKey: String,
        val atMs: Long,
        val requestId: Long,
    )
    private var interrupted: Interrupted? = null
    private var recoveredTrackId: String? = null
    private var recoveries = 0

    private fun cancelPendingRecovery() {
        interrupted = null
    }
    internal var onConnectionLost: (() -> Unit)? = null
    private var activePlaylistId: String? = null
    private var activePlaylistSessionMs: Long = 0L
    private var lastProgressReportWallMs: Long = 0L
    private var isUsingSandboxSynth: Boolean = false
    private var isForeground: Boolean = true
    private var serviceStarted: Boolean = false
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var lastWidgetPushMs: Long = 0L
    private var localModeBeforeRemote = PlayMode.Sequential
    private var localPlaylistBeforeRemote: String? = null
    private var handoffEpoch = 0L
    private fun homeAllowed() = activeNetworkRepository()?.canUseHomeControl != false

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (store.state.value.outputTargetId != "local") return
            if (listening.active && isPlaying) {
                if (listening.checkDeadline()) return
                val track = store.state.value.currentTrack ?: return
                if (player?.currentMediaItem?.mediaId != track.id || activeTrackId != track.id) return
                listening.heard(track, playRequest)
            }
            // 真正开始出声即刻结束取流等待态（1:1 对齐 Web here.ts playing 事件）
            if (isPlaying) {
                store.setBuffering(false)
            }
            // 仅校准时钟锚点与真实起播态；缓冲/切歌瞬态的 isPlaying=false 不覆盖播放意图，真实暂停由 onPlayWhenReadyChanged 驱动
            store.reconcileClock(
                actualPositionMs = currentScaledPositionMs(),
                isPlaying = if (isPlaying) true else null,
            )
            pushWidgetState(force = true)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (store.state.value.outputTargetId != "local") return
            // 耳机拔出、音频焦点丢失或锁屏/通知栏切播控时，同步取消待恢复任务与加载并校正 UI 播放态
            if (!playWhenReady) {
                cancelPendingRecovery()
                playRequest++
                loadJob?.cancel()
                store.setBuffering(false)
            }
            store.reconcileClock(
                actualPositionMs = currentScaledPositionMs(),
                isPlaying = playWhenReady,
            )
            pushWidgetState(force = true)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (store.state.value.outputTargetId != "local") return
            when (playbackState) {
                Player.STATE_BUFFERING -> store.setBuffering(true)
                Player.STATE_READY -> {
                    if (player?.isPlaying == true || player?.playWhenReady == false) {
                        store.setBuffering(false)
                    }
                }
                Player.STATE_IDLE, Player.STATE_ENDED -> store.setBuffering(false)
            }
            if (playbackState == Player.STATE_ENDED) {
                handleTrackEnded()
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            com.trackferry.nativeapp.core.DiagLog.e(
                "播放",
                "${error.errorCodeName}（输出 ${store.state.value.outputTargetId}）：${store.state.value.currentTrack?.title.orEmpty()}",
                error,
            )
            if (store.state.value.outputTargetId != "local") return
            rememberInterruption(error)
            store.setBuffering(interrupted != null)
            store.reconcileClock(currentScaledPositionMs(), isPlaying = false)
            if (interrupted == null) store.setErrorMessage(if (!listening.active) "播放失败：${error.localizedMessage ?: error.errorCodeName}" else when (error.errorCode) {
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "暂时连不上服务器"
                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "这台设备暂时无法播放这个版本"
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "这首歌暂时放不了"
                else -> "播放中断了"
            })
            pushWidgetState(force = true)
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId > 0) {
                dsp.attachToSession(audioSessionId)
            }
        }
    }

    init {
        scope.launch {
            repository.library.collect { lib ->
                store.syncTrackMetadata(lib.tracks)
            }
        }
        scope.launch {
            store.state
                .map { it.qualityApplyNonce to it.qualityTier }
                .distinctUntilChanged { a, b -> a.first == b.first }
                .drop(1)
                .collect { (_, tier) ->
                    onQualityTierChanged(tier)
                }
        }
        scope.launch {
            store.state
                .map { it.outputTargetId }
                .distinctUntilChanged()
                .collect { targetId ->
                    restartRemoteObserver(targetId)
                }
        }
        startClockLoop()
        pushWidgetState(force = true)
    }

    private fun restartRemoteObserver(targetId: String) {
        remoteSyncJob?.cancel()
        remoteSyncJob = null
        tvSnapshot = null
        if (targetId == "local") {
            store.clearRemotePlaybackMeta()
            return
        }
        val netRepo = activeNetworkRepository() ?: return
        if (!netRepo.canUseHomeControl) return
        netRepo.liveClient.ensureRunning()
        remoteSyncJob = scope.launch {
            // 1. 监听 /api/live SSE 实时推送：跟随远程音箱播放/暂停、估算进度与切歌
            launch {
                netRepo.liveState.collect { snap ->
                    if (store.state.value.outputTargetId != targetId) return@collect
                    if (activeRemoteTarget()?.kind != OutputKind.XiaoAi) return@collect
                    val flow = snap.onDeck(targetId)
                    if (flow == null) {
                        // 换歌的空档里旧的一轮已结束、新的还没起来：不当成停了
                        if (!remoteSwitchPending() && store.state.value.currentTrack != null) store.showRemoteIdle()
                        return@collect
                    }
                    applyRemoteLiveFlow(netRepo, snap, flow)
                }
            }
            // 2. 定期拉取 /api/devices/{id}/control，同步音箱真实音量、播放方式与服务器队列总数（如 501 首）
            while (true) {
                if (store.state.value.outputTargetId != targetId) break
                if (!remoteSwitchPending() && (remoteLeavingTitle != null || remoteExpectTitle != null)) {
                    endRemoteSwitch() // 等太久没换过来：撤掉过场，按实际状态显示
                    store.setBuffering(false)
                }
                val target = repository.outputTargets.value.firstOrNull { it.id == targetId }
                if (target?.kind == OutputKind.Tv || target?.kind == OutputKind.Cast) {
                    refreshTv(netRepo, targetId)
                    delay(2500L)
                    continue
                }
                if (target?.kind == OutputKind.XiaoAi) {
                    netRepo.fetchSpeakerControlState(targetId).onSuccess { ctl ->
                        if (store.state.value.outputTargetId != targetId) return@onSuccess
                        ctl.volume?.let { v -> store.setVolume((v.coerceIn(0, 100) / 100f)) }
                        when (ctl.mode) {
                            "order" -> store.setPlayMode(PlayMode.Sequential)
                            "loop" -> store.setPlayMode(PlayMode.Loop)
                            "one" -> store.setPlayMode(PlayMode.RepeatOne)
                            "shuffle" -> store.setPlayMode(PlayMode.Shuffle)
                        }
                        store.updateRemotePlaybackMeta(
                            queueCount = ctl.queueCount,
                            listName = ctl.queueListName,
                        )
                        if (ctl.state == "playing" && !store.state.value.isPlaying) {
                            store.reconcileClock(store.currentPositionMs(), isPlaying = true)
                            store.setBuffering(false)
                        } else if ((ctl.state == "paused" || ctl.state == "idle" && store.state.value.currentTrack == null) && store.state.value.isPlaying) {
                            store.reconcileClock(store.currentPositionMs(), isPlaying = false)
                            store.setBuffering(false)
                        }
                    }
                }
                delay(6_000L)
            }
        }
    }

    private var tvRead = 0L

    private suspend fun refreshTv(network: NetworkRepository, device: String) {
        val request = ++tvRead
        val result = network.tvSnapshot(device)
        if (request != tvRead || store.state.value.outputTargetId != device) return
        val snapshot = result.getOrElse {
            if (tvSnapshot == null) store.setErrorMessage(it.message ?: "读取电视队列失败")
            return
        }
        if (remoteSwitchPending() && remoteExpectTitle != null &&
            snapshot.tracks.getOrNull(snapshot.index)?.title != remoteExpectTitle) return
        endRemoteSwitch()
        val old = tvSnapshot
        tvSnapshot = snapshot
        if (snapshot.index !in snapshot.tracks.indices || snapshot.phase == "idle" && snapshot.tracks.isEmpty()) {
            store.showRemoteIdle()
            return
        }
        val playing = snapshot.phase == "playing"
        if (old?.revision != snapshot.revision || old.index != snapshot.index ||
            store.state.value.queue != snapshot.tracks) {
            store.setQueue(snapshot.tracks, snapshot.index, playing)
        }
        store.updateRemotePlaybackMeta(snapshot.tracks.size, snapshot.list, snapshot.phase)
        store.reconcileClock(snapshot.position, snapshot.tracks[snapshot.index].durationMs, playing)
        store.setBuffering(snapshot.phase == "buffering")
        snapshot.volume?.let { store.setVolume(it / 100f) }
        store.setPlayMode(when (snapshot.mode) {
            "loop" -> PlayMode.Loop
            "shuffle" -> PlayMode.Shuffle
            "one" -> PlayMode.RepeatOne
            else -> PlayMode.Sequential
        })
    }

    private fun editTvQueue(action: String, index: Int) {
        val network = activeNetworkRepository() ?: return
        val snapshot = tvSnapshot
        if (snapshot == null || store.state.value.outputTargetId != snapshot.device) {
            store.setErrorMessage("正在等待电视同步队列")
            return
        }
        scope.launch {
            network.tvQueueCommand(snapshot, action, index)
                .onFailure { store.setErrorMessage(it.message ?: "电视队列修改失败") }
            refreshTv(network, snapshot.device)
        }
    }

    fun removeQueueItem(index: Int) {
        if (store.state.value.outputTargetId == "local" || isSandboxMode()) store.removeFromQueue(index)
        else editTvQueue("remove", index)
    }

    private suspend fun applyRemoteLiveFlow(
        netRepo: NetworkRepository,
        snap: com.trackferry.nativeapp.network.LiveSnapshot,
        flow: com.trackferry.nativeapp.network.LiveFlow,
    ) {
        val phase = flow.phase
        val remotePlaying = phase == "playing"
        val remoteBuffering = phase == "resuming" || (phase.isBlank() && flow.outcome == "running")
        flow.volume?.let { v -> store.setVolume(v.coerceIn(0, 100) / 100f) }
        // 刚让它切上一首/下一首：还是原来那首就说明没换过来，旧状态不往界面上放，过场接着放
        if (remoteSwitchPending()) {
            val leaving = remoteLeavingTitle
            val expect = remoteExpectTitle
            if (leaving != null && (flow.title.isBlank() || flow.title == leaving)) return
            if (expect != null && !flow.title.equals(expect, ignoreCase = true)) return
            endRemoteSwitch()
        }
        store.updateRemotePlaybackMeta(phase = phase)
        store.setBuffering(remoteBuffering)

        // 若音箱已切到另一首歌，自动把当前展示曲目同步为音箱正在放的歌
        val cur = store.state.value.currentTrack
        val remoteId = when {
            flow.trackId > 0L -> flow.trackId.toString()
            flow.onlineKey.isNotBlank() -> flow.onlineKey.removePrefix("online:")
            else -> ""
        }
        val curCleanId = cur?.id?.removePrefix("online:").orEmpty()
        if (flow.title.isNotBlank() && ((remoteId.isNotBlank() && remoteId != curCleanId) || cur == null || cur.title != flow.title)) {
            val libMatch = if (flow.trackId > 0L) {
                kotlinx.coroutines.withContext(Dispatchers.IO) { netRepo.getTrack(flow.trackId.toString()) }
            } else null
            val resolvedTrack = libMatch ?: run {
                val srcKey = flow.source.ifBlank {
                    if (flow.onlineKey.contains(':')) flow.onlineKey.substringBefore(':') else "library"
                }
                val coverUrl = netRepo.resolveCoverUrlForLive(flow.cover)
                val draftTrack = Track(
                    id = remoteId.ifBlank { "remote-${flow.id}" },
                    title = flow.title,
                    artist = flow.artist,
                    artistId = "",
                    album = flow.album,
                    albumId = "",
                    durationMs = flow.durationMs.coerceAtLeast(0L),
                    coverUrl = coverUrl,
                    artwork = com.trackferry.nativeapp.network.ClientApiService.paletteForSeed("${flow.title}-${flow.artist}"),
                    sourcePlatform = com.trackferry.nativeapp.core.SourceCatalog.sourceDisplayName(srcKey, flow.origin).ifBlank { "曲库" },
                    sourceKey = srcKey,
                    origin = flow.origin,
                )
                netRepo.ensurePlayableTrack(draftTrack, store.state.value.qualityTier.key)
            }
            if (!homeAllowed() || store.state.value.outputTargetId != flow.deviceId) return
            store.setQueue(listOf(resolvedTrack), 0, autoPlay = remotePlaying)
        }

        if (phase.isNotBlank()) {
            val estPos = snap.estimatedPositionMs(flow)
            val dur = flow.durationMs.takeIf { it > 0L }
            val now = store.state.value
            val ours = store.currentPositionMs()
            // 同一首、两边都在放、只差一点：沿用本机推算的位置。服务端每次推来的估算前后差几百毫秒，
            // 照单全收会让进度和歌词来回跳（歌词「反复横跳」）
            val steady = remotePlaying && now.isPlaying && now.pendingSeekTargetMs == null &&
                now.currentTrack?.title == flow.title && abs(ours - estPos) < REMOTE_DRIFT_TOLERANCE_MS
            store.reconcileClock(
                actualPositionMs = if (steady) ours else estPos,
                actualDurationMs = dur,
                isPlaying = remotePlaying,
            )
        }
    }

    // 让远端切上一首/下一首后，等它真换过来前的那首歌名与期限
    @Volatile private var remoteLeavingTitle: String? = null
    @Volatile private var remoteExpectTitle: String? = null
    @Volatile private var remoteSwitchUntilMs = 0L

    private fun remoteSwitchPending(): Boolean = System.currentTimeMillis() < remoteSwitchUntilMs

    private fun beginRemoteSkip() {
        remoteLeavingTitle = store.state.value.currentTrack?.title
        remoteSwitchUntilMs = System.currentTimeMillis() + REMOTE_SWITCH_WAIT_MS
        store.setBuffering(true)
    }

    private fun endRemoteSwitch() {
        remoteExpectTitle = null
        remoteLeavingTitle = null
        remoteSwitchUntilMs = 0L
    }

    fun wakeRemoteSpeaker() {
        val target = activeRemoteTarget() ?: return
        if (target.kind != OutputKind.XiaoAi) return
        val netRepo = activeNetworkRepository() ?: return
        scope.launch {
            netRepo.sendRemoteControl(target, "wake").onSuccess {
                store.setErrorMessage("已唤醒，直接说话就行")
            }.onFailure { err ->
                store.setErrorMessage(err.message ?: "唤醒 ${target.name} 失败")
            }
        }
    }

    fun stopRemoteSpeaker() {
        val target = activeRemoteTarget() ?: return
        val netRepo = activeNetworkRepository() ?: return
        scope.launch {
            netRepo.sendRemoteControl(target, "stop").onSuccess {
                store.reconcileClock(0L, isPlaying = false)
                store.setBuffering(false)
                store.clearRemotePlaybackMeta()
            }.onFailure { err ->
                store.setErrorMessage(err.message ?: "停止 ${target.name} 失败")
            }
        }
    }

    fun forceLocalExperience() {
        handoffEpoch++
        remoteSyncJob?.cancel()
        remoteSyncJob = null
        tvRead++
        tvSnapshot = null
        if (store.state.value.outputTargetId == "local") {
            if (remoteSwitchPending()) {
                endRemoteSwitch()
                store.setBuffering(player?.playbackState == Player.STATE_BUFFERING)
            }
            return
        }
        if (!store.restoreLocalSession()) store.clearQueue()
        store.setPlayMode(localModeBeforeRemote)
        store.setVolume(1f)
        activePlaylistId = localPlaylistBeforeRemote
        selectOutputForControl("local")
    }

    private fun saveBeforeRemote() {
        val current = store.state.value
        localModeBeforeRemote = current.playMode
        localPlaylistBeforeRemote = activePlaylistId
        store.saveLocalSession()
    }

    private fun rememberInterruption(error: androidx.media3.common.PlaybackException) {
        val s = store.state.value
        val track = s.currentTrack ?: return
        val network = error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        if (!network || !s.isPlaying || activeTrackId != track.id) return
        if (recoveredTrackId != track.id) recoveries = 0
        if (recoveries >= MAX_RECOVERIES) return
        interrupted = Interrupted(
            trackId = track.id,
            positionMs = currentScaledPositionMs(),
            qualityKey = activeQualityKey,
            atMs = android.os.SystemClock.elapsedRealtime(),
            requestId = playRequest,
        )
        onConnectionLost?.invoke()
    }

    /** 线路重新选好后，在主线程串行校验最新播放意图：未暂停、未切歌、未切输出且在窗口内才从断点续播。 */
    internal fun resumeAfterRoute() {
        scope.launch {
            val cut = interrupted ?: return@launch
            interrupted = null
            store.setBuffering(false)
            val s = store.state.value
            val nowMs = android.os.SystemClock.elapsedRealtime()
            if (!shouldResumeAfterRoute(cut, playRequest, s.currentTrack?.id, s.outputTargetId, s.isPlaying, nowMs)) {
                return@launch
            }
            val track = s.currentTrack ?: return@launch
            recoveredTrackId = cut.trackId
            recoveries++
            store.setErrorMessage(null)
            store.setOptimisticPlaying(true)
            prepareAndPlay(track, startFromMs = cut.positionMs, keepQualityKey = cut.qualityKey)
        }
    }

    /** 两条线路都不通：在主线程串行更新提示，停在原位置。 */
    internal fun routeStillLost() {
        scope.launch {
            if (interrupted == null) return@launch
            store.setBuffering(false)
            store.setErrorMessage("暂时连不上服务器")
        }
    }

    private fun onQualityTierChanged(tier: QualityTier) {
        val s = store.state.value
        val track = s.currentTrack ?: return
        if (tier.key == activeQualityKey) return
        activeQualityKey = tier.key
        // 正式模式存在流地址且正在本机播放时，按新档位立即重建流 URL 并在当前位置无缝续播
        if (!track.streamUrl.isNullOrBlank() && s.outputTargetId == "local" && (s.isPlaying || activeTrackId == track.id)) {
            val pos = store.currentPositionMs()
            val shouldPlay = s.isPlaying
            prepareAndPlay(track, startFromMs = pos, autoPlay = shouldPlay)
        }
    }

    private fun resolveStreamUrlForQuality(rawUrl: String, qualityKey: String): String {
        val cleanQuality = qualityKey.ifBlank { "original" }
        return if (rawUrl.contains("quality=")) {
            rawUrl.replace(Regex("([?&])quality=[^&]*"), "$1quality=$cleanQuality")
        } else if (rawUrl.contains("/api/client/v1/stream/")) {
            val sep = if (rawUrl.contains("?")) "&" else "?"
            "$rawUrl${sep}quality=$cleanQuality"
        } else {
            rawUrl
        }
    }

    /**
     * 供 `TrackFerryPlaybackService` 复用全进程唯一的 `ExoPlayer` 实例，
     * 彻底避免 Controller 与 Service 各自建实例导致的幽灵声道无法暂停问题。
     */
    internal fun getOrCreatePlayer(): ExoPlayer = ensurePlayer()

    internal fun onServiceDestroyed() {
        serviceStarted = false
        controllerFuture = null
    }

    /** 供锁屏 / 通知栏 / 蓝牙耳机通过 MediaSession 直接触发恢复播放（与 App 内按钮同源）。 */
    internal fun playFromSession() {
        val s = store.state.value
        store.remotePlayAction(true, isSandboxMode())?.let { action ->
            dispatchRemoteControl(action)
            pushWidgetState(force = true)
            return
        }
        val track = s.currentTrack ?: return
        store.setOptimisticPlaying(true)
        val curExo = player
        if (activeTrackId != track.id || curExo == null || curExo.mediaItemCount == 0) {
            prepareAndPlay(track, startFromMs = store.currentPositionMs())
        } else {
            applyEffectiveVolume()
            curExo.play()
        }
        pushWidgetState(force = true)
    }

    /** 供锁屏 / 通知栏 / 蓝牙耳机通过 MediaSession 直接触发暂停（与 App 内按钮同源）。 */
    internal fun pauseFromSession() {
        cancelPendingRecovery()
        playRequest++
        store.setOptimisticPlaying(false)
        if (store.state.value.outputTargetId != "local" && !isSandboxMode()) {
            dispatchRemoteControl("pause")
            pushWidgetState(force = true)
            return
        }
        loadJob?.cancel()
        player?.let {
            it.playWhenReady = false
            it.pause()
        }
        reportPlaylistProgressIfActive(finished = false, force = true)
        pushWidgetState(force = true)
    }

    fun attachExternalPlayer(exoPlayer: ExoPlayer) {
        if (player === exoPlayer) return
        val oldPlayer = player
        oldPlayer?.let {
            it.removeListener(playerListener)
            runCatching {
                it.playWhenReady = false
                it.pause()
                it.stop()
                it.release()
            }
        }
        oldPlayer?.removeAnalyticsListener(AudioDiag.analytics)
        player = exoPlayer
        exoPlayer.addListener(playerListener)
        exoPlayer.addAnalyticsListener(AudioDiag.analytics)
        applyEffectiveVolume()
        dsp.attachToSession(exoPlayer.audioSessionId)
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParameters: Boolean) =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
                    .setAudioProcessors(arrayOf(TrackFerryPcmProcessor(dsp)))
                    .build()
        }
        val builder = ExoPlayer.Builder(context, renderers)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)

        val client = okHttpClient
        if (client != null) {
            val dsFactory = CacheAwareDataSourceFactory(
                context = context,
                okHttpClient = client,
                audioCacheManager = audioCacheManager,
                tokenProvider = tokenProvider,
            )
            builder.setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
        }

        val exo = builder.build()
        exo.addListener(playerListener)
        exo.addAnalyticsListener(AudioDiag.analytics)
        player = exo
        applyEffectiveVolume()
        dsp.attachToSession(exo.audioSessionId)
        return exo
    }

    /** 诊断用：音频链路完整快照（输出设备、AudioTrack、均衡器真实参数、系统音效）。 */
    fun audioDebugReport(): String = AudioDiag.report(context, player, dsp)

    fun setForeground(foreground: Boolean) {
        isForeground = foreground
        if (foreground) listening.checkDeadline() else listening.save()
    }

    fun togglePlayPause() {
        val s = store.state.value
        val nextPlaying = !s.isPlaying
        store.remotePlayAction(nextPlaying, isSandboxMode())?.let { action ->
            dispatchRemoteControl(action)
            pushWidgetState(force = true)
            return
        }
        val track = s.currentTrack ?: return
        store.setOptimisticPlaying(nextPlaying)

        if (nextPlaying) {
            ensureServiceStarted()
            val curExo = player
            if (activeTrackId != track.id || curExo == null || curExo.mediaItemCount == 0) {
                prepareAndPlay(track, startFromMs = store.currentPositionMs())
            } else {
                applyEffectiveVolume()
                curExo.play()
            }
        } else {
            cancelPendingRecovery()
            playRequest++
            loadJob?.cancel()
            player?.let {
                it.playWhenReady = false
                it.pause()
            }
            reportPlaylistProgressIfActive(finished = false, force = true)
        }
        pushWidgetState(force = true)
    }

    private fun isSandboxMode(): Boolean = when (repository) {
        is SwitchingRepository -> repository.isSandboxMode()
        is NetworkRepository -> false
        else -> true
    }

    private fun activeNetworkRepository(): NetworkRepository? = when (repository) {
        is NetworkRepository -> repository
        is SwitchingRepository -> if (!repository.isSandboxMode()) repository.network else null
        else -> null
    }

    private fun reportPlaylistProgressIfActive(finished: Boolean, force: Boolean = false) {
        if (store.state.value.outputTargetId != "local") return
        val plId = activePlaylistId ?: return
        val track = store.state.value.currentTrack ?: return
        val netRepo = activeNetworkRepository() ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastProgressReportWallMs < 10_000L) return
        lastProgressReportWallMs = now
        val posMs = store.currentPositionMs()
        val sessMs = activePlaylistSessionMs.takeIf { it > 0L } ?: now
        scope.launch {
            netRepo.reportPlaylistProgress(
                playlistId = plId,
                track = track,
                positionMs = posMs,
                finished = finished,
                sessionMs = sessMs,
            )
        }
    }

    private fun activeRemoteTarget(): OutputTarget? {
        if (!homeAllowed()) return null
        val id = store.state.value.outputTargetId
        if (id == "local") return null
        return repository.outputTargets.value.firstOrNull { it.id == id }
    }

    private fun dispatchRemoteControl(
        action: String,
        volume: Int? = null,
        mode: String? = null,
        positionMs: Long? = null,
    ) {
        val target = activeRemoteTarget() ?: run {
            com.trackferry.nativeapp.core.DiagLog.w("控制", "$action 没发出去：找不到当前输出 ${store.state.value.outputTargetId}")
            store.setErrorMessage("找不到当前播放设备，请重新选择")
            store.setBuffering(false)
            endRemoteSwitch()
            return
        }
        val netRepo = activeNetworkRepository() ?: return
        val shown = store.state.value
        val started = android.os.SystemClock.elapsedRealtime()
        scope.launch {
            netRepo.sendRemoteControl(
                target = target,
                action = action,
                volume = volume,
                mode = mode,
                positionMs = positionMs,
            ).onSuccess {
                // 「暂停不了」时看这一行：发的是不是 pause、按下时界面以为它在不在放
                com.trackferry.nativeapp.core.DiagLog.i(
                    "控制",
                    "$action → ${target.name} 成功 ${android.os.SystemClock.elapsedRealtime() - started}ms（按下时界面显示${if (shown.isPlaying) "在放" else "停着"} · ${shown.currentTrack?.title ?: "无歌"}）",
                )
            }.onFailure { err ->
                if (!homeAllowed() || store.state.value.outputTargetId != target.id) return@onFailure
                if (action == "play" || action == "pause") {
                    if (store.state.value.isPlaying == shown.isPlaying) store.setOptimisticPlaying(action == "pause")
                }
                com.trackferry.nativeapp.core.DiagLog.e("控制", "$action → ${target.name}（按下时界面显示${if (shown.isPlaying) "在放" else "停着"}）", err)
                if (action == "next" || action == "previous") {
                    endRemoteSwitch()
                    store.setBuffering(false)
                }
                store.setErrorMessage(err.message ?: "控制 ${target.name} 失败")
            }
        }
    }

    fun selectOutputForControl(targetId: String) {
        if (targetId != "local" && !homeAllowed()) return
        val prevTargetId = store.state.value.outputTargetId
        cancelPendingRecovery()
        playRequest++
        store.setOutputTarget(targetId)
        store.setErrorMessage(null)
        store.setBuffering(false)
        endRemoteSwitch()
        if (targetId == "local") {
            // 切回本机观看时，彻底清除远端音箱元数据，并严格以本机真实 ExoPlayer 状态校准（推走暂停后必显示「停着」而非「仍在播放」）
            store.clearRemotePlaybackMeta()
            store.setVolume(1f)
            // 放回切走前的本机列表，不留远端那台的歌
            if (prevTargetId != "local") store.restoreLocalSession()
            val localPlaying = player?.let { it.isPlaying || it.playWhenReady } == true
            val localPosMs = if (player != null && activeTrackId != null) {
                currentScaledPositionMs()
            } else {
                store.currentPositionMs()
            }
            store.reconcileClock(
                actualPositionMs = localPosMs,
                isPlaying = localPlaying,
            )
            pushWidgetState(force = true)
            return
        }
        if (prevTargetId == "local") {
            saveBeforeRemote()
            loadJob?.cancel()
            player?.let {
                it.playWhenReady = false
                it.pause()
            }
        }
        store.clearRemotePlaybackMeta()
        // 若目标音箱正在播放，立刻从实时流同步它的曲目与进度；若空闲则立即置为未播放，绝不把上台设备的播放态串过来
        val netRepo = activeNetworkRepository()
        val snap = netRepo?.liveState?.value
        val flow = snap?.onDeck(targetId)
        if (netRepo != null && snap != null && flow != null) {
            scope.launch { applyRemoteLiveFlow(netRepo, snap, flow) }
        } else {
            // 这台没在放：页面清成「没在放」，不留上一台的歌和进度
            store.showRemoteIdle()
        }
        pushWidgetState(force = true)
    }

    fun cyclePlayMode(): PlayMode {
        val next = store.cyclePlayMode()
        if (store.state.value.outputTargetId != "local" && !isSandboxMode()) {
            val wire = next.wire
            dispatchRemoteControl("mode", mode = wire)
        } else if (next != PlayMode.RepeatOne) {
            // 同网页：换到单曲循环不动顺序；换到随机真打乱，换回顺序或循环排回原样
            store.arrange(next == PlayMode.Shuffle)
            pushWidgetState(force = true)
        }
        return next
    }

    fun playTrack(track: Track, startFromMs: Long = 0L) {
        playRequest++
        activePlaylistId = null
        driftJob?.cancel()
        store.setQueue(listOf(track), startIndex = 0, autoPlay = true)
        if (startFromMs > 0L) {
            store.commitScrub(startFromMs)
        }
        val targetId = store.state.value.outputTargetId
        if (targetId != "local" && !isSandboxMode()) {
            handoffToOutput(targetId)
            pushWidgetState(force = true)
            return
        }
        ensureServiceStarted()
        prepareAndPlay(track, startFromMs = startFromMs)
        pushWidgetState(force = true)
        requestServerDriftList(track.id)
    }

    /** 同 web/src/here.ts drift()：单曲在本机开播后，一次跟上 ListRules.FOLLOW 首服务端抽的随机歌，只跟这一次。 */
    private fun requestServerDriftList(anchorTrackId: String) {
        if (isSandboxMode()) return
        val netRepo = activeNetworkRepository() ?: return
        driftJob?.cancel()
        driftJob = scope.launch(Dispatchers.IO) {
            val qualityKey = store.state.value.qualityTier.key
            netRepo.fetchHereRandomList(qualityKey).onSuccess { (listName, songs) ->
                val cur = store.state.value
                if (isActive && cur.outputTargetId == "local" && cur.currentTrack?.id == anchorTrackId &&
                    (cur.queue.size == 1 || listening.active)) {
                    store.appendDriftTracks(songs, listName)
                }
            }
        }
    }

    fun playQueue(tracks: List<Track>, startIndex: Int = 0, startFromMs: Long = 0L, playlistId: String? = null, ordered: Boolean = false) {
        if (tracks.isEmpty()) return
        if (listening.active) driftJob?.cancel()
        playRequest++
        activePlaylistId = playlistId?.takeIf { it.isNotBlank() }
        activePlaylistSessionMs = System.currentTimeMillis()
        lastProgressReportWallMs = 0L
        store.setQueue(tracks, startIndex, autoPlay = true)
        // 列表设了“始终按顺序”：和音箱、网页一样换成顺序播放，放完就停，推到音箱和电视也带着这个模式
        if (ordered) {
            store.setPlayMode(PlayMode.Sequential)
        } else if (store.state.value.playMode == PlayMode.Shuffle && (store.state.value.outputTargetId == "local" || isSandboxMode())) {
            store.arrange(true) // 随机模式下开一张列表：点的这首先放，其余真打乱
        }
        if (startFromMs > 0L) {
            store.commitScrub(startFromMs)
        }
        val targetId = store.state.value.outputTargetId
        if (targetId != "local" && !isSandboxMode()) {
            handoffToOutput(targetId)
            pushWidgetState(force = true)
            return
        }
        ensureServiceStarted()
        prepareAndPlay(tracks[startIndex.coerceIn(0, tracks.lastIndex)], startFromMs = startFromMs)
        reportPlaylistProgressIfActive(finished = false, force = true)
        pushWidgetState(force = true)
    }

    fun enqueue(track: Track, next: Boolean) {
        if (store.state.value.outputTargetId == "local") {
            if (listening.active) {
                val state = store.state.value
                if (state.currentTrack == null) { playTrack(track); return }
                if (state.currentTrack?.id == track.id) return
                val position = state.queue.indexOfFirst { it.id == track.id }
                if (position > state.currentIndex) {
                    store.moveQueueItem(position, if (next) state.currentIndex + 1 else state.queue.lastIndex)
                    return
                }
                if (state.queue.size >= com.trackferry.nativeapp.core.ListRules.MAX_QUEUE) {
                    store.setErrorMessage("播放列表已满")
                    return
                }
            }
            store.enqueue(track, next)
            return
        }
        val target = activeRemoteTarget()
        val network = activeNetworkRepository()
        if (target == null || network == null) {
            store.setErrorMessage("无法连接到播放设备")
            return
        }
        scope.launch {
            val result = network.queueRemote(target, track, next)
            if (store.state.value.outputTargetId == target.id)
                store.setErrorMessage(result.getOrElse { it.message ?: "队列操作失败" })
        }
    }

    fun selectQueueIndex(index: Int) {
        playRequest++
        val kind = activeRemoteTarget()?.kind
        if (!isSandboxMode() && (kind == OutputKind.Tv || kind == OutputKind.Cast)) {
            editTvQueue("jump", index)
            return
        }
        store.selectTrackAt(index, autoPlay = true)
        val track = store.state.value.currentTrack ?: return
        val targetId = store.state.value.outputTargetId
        if (targetId != "local" && !isSandboxMode()) {
            handoffToOutput(targetId)
            pushWidgetState(force = true)
            return
        }
        ensureServiceStarted()
        prepareAndPlay(track, startFromMs = 0L)
        reportPlaylistProgressIfActive(finished = false, force = true)
        pushWidgetState(force = true)
    }

    fun nextTrack() {
        if (store.state.value.outputTargetId != "local" && !isSandboxMode()) {
            // 下一首是哪首由音箱那边的队列定（随机、点歌都在那边），不在本机猜一首先显示，等它换过来
            beginRemoteSkip()
            dispatchRemoteControl("next")
            return
        }
        val nextIdx = store.computeNextIndex()
        if (nextIdx < 0) {
            player?.pause()
            store.setOptimisticPlaying(false)
            reportPlaylistProgressIfActive(finished = false, force = true)
            return
        }
        selectQueueIndex(nextIdx)
    }

    fun prevTrack() {
        if (store.state.value.outputTargetId != "local" && !isSandboxMode()) {
            if (store.currentPositionMs() > 4_000L) {
                seekTo(0L)
                return
            }
            beginRemoteSkip()
            dispatchRemoteControl("previous")
            return
        }
        if (store.currentPositionMs() > 4_000L) {
            seekTo(0L)
            return
        }
        val prevIdx = store.computePrevIndex()
        selectQueueIndex(prevIdx)
    }

    fun seekTo(targetMs: Long) {
        store.commitScrub(targetMs)
        if (store.state.value.outputTargetId != "local" && !isSandboxMode()) {
            dispatchRemoteControl("seek", positionMs = targetMs)
            return
        }
        val exo = player ?: return
        val track = store.state.value.currentTrack ?: return
        val exoDur = exo.duration.takeIf { it > 0L && it != C.TIME_UNSET }
        val mappedMs = if (isUsingSandboxSynth) {
            val synthDur = exoDur ?: 12_000L
            (targetMs % synthDur).coerceIn(0L, (synthDur - 50L).coerceAtLeast(0L))
        } else {
            val maxDur = (exoDur ?: track.durationMs).coerceAtLeast(100L)
            targetMs.coerceIn(0L, (maxDur - 50L).coerceAtLeast(0L))
        }
        exo.seekTo(mappedMs)
    }

    fun setVolume(volume: Float) {
        if (store.state.value.outputTargetId == "local") {
            store.setVolume(1f)
            applyEffectiveVolume()
            return
        }
        store.setVolume(volume)
        if (!isSandboxMode()) {
            dispatchRemoteControl("volume", volume = (volume.coerceIn(0f, 1f) * 100f).toInt())
        }
    }

    /**
     * 无缝切换输出（1:1 对齐 `web/src/components/SwitchOutput.tsx` + `web/src/handoff.ts`）：
     * - 推往音箱/电视时先发接力请求并等待服务端确认目标已响起来，成功后再暂停本机并切目标；
     * - 失败时本机保持继续播放，不打断听歌，并把明确错误原因返回给界面；
     * - 从小爱音箱切回本机或切往另一台设备时，先读音箱实时快照，接上后再暂停源音箱。
     */
    suspend fun switchOutputTo(
        targetId: String,
        onStage: (String) -> Unit = {},
    ): Result<String> {
        val epoch = handoffEpoch
        fun stale() = epoch != handoffEpoch || !homeAllowed()
        fun expired() = Result.failure<String>(IllegalStateException("播放权限已变化"))
        if (stale()) return expired()
        val s = store.state.value
        val prevTargetId = s.outputTargetId
        val targets = repository.outputTargets.value
        val target = targets.firstOrNull { it.id == targetId }
            ?: if (targetId == "local") OutputTarget("local", "本机", "", OutputKind.Local, true, volume = 1f) else null
            ?: return Result.failure(IllegalStateException("找不到目标输出设备"))
        val netRepo = activeNetworkRepository()

        // 沙盒模式或未联网：本地切换显示目标
        if (netRepo == null) {
            store.setOutputTarget(targetId)
            store.setErrorMessage(null)
            if (targetId == "local") {
                if (s.isPlaying) {
                    s.currentTrack?.let { prepareAndPlay(it, store.currentPositionMs()) }
                }
            } else {
                loadJob?.cancel()
                player?.let {
                    it.playWhenReady = false
                    it.pause()
                }
            }
            return Result.success(target.name)
        }

        val prevTarget = targets.firstOrNull { it.id == prevTargetId }
        val moving = prevTargetId != targetId && prevTargetId != "local"
        if (moving && prevTarget == null) return Result.failure(IllegalStateException("原设备已不在线"))
        onStage("正在读取进度…")
        val asked = android.os.SystemClock.elapsedRealtime()
        val sourceSnap = if (moving && prevTarget?.kind == OutputKind.XiaoAi)
            netRepo.takeSpeakerSnapshot(prevTargetId, s.qualityTier.key).getOrElse { return Result.failure(it) }
            else null
        val sourceTv = if (moving && sourceSnap == null)
            netRepo.tvSnapshot(prevTargetId).getOrElse { return Result.failure(it) }
            else null
        if (stale()) return expired()
        val sourceTracks = sourceSnap?.tracks ?: sourceTv?.tracks ?: s.queue
        val sourceIndex = sourceSnap?.index ?: sourceTv?.index ?: s.currentIndex
        val sourcePosition = sourceSnap?.positionMs ?: sourceTv?.position ?: store.currentPositionMs()
        val sourcePlaylist = if (moving) sourceSnap?.playlistId ?: sourceTv?.playlistId else activePlaylistId
        if (sourceIndex !in sourceTracks.indices || store.state.value.outputTargetId != prevTargetId)
            return Result.failure(IllegalStateException("当前没有可接续的歌曲"))
        suspend fun pauseSource(): Boolean = when {
            stale() -> false
            sourceSnap != null -> sourceSnap.runId > 0 && netRepo.pauseSpeakerHandoff(prevTargetId, sourceSnap.runId).isSuccess
            sourceTv != null -> netRepo.tvQueueCommand(sourceTv, "pause", sourceIndex).isSuccess
            else -> true
        }
        if (targetId == "local") {
            if (!moving) return Result.success(target.name)
            onStage("正在切回本机…")
            val track = netRepo.ensurePlayableTrack(sourceTracks[sourceIndex], s.qualityTier.key)
            if (stale()) return expired()
            val position = sourcePosition + if (sourceSnap != null) (android.os.SystemClock.elapsedRealtime() - asked) / 2 else 0L
            store.setOutputTarget("local")
            store.setVolume(1f)
            store.setQueue(sourceTracks.toMutableList().apply { this[sourceIndex] = track }, sourceIndex)
            store.commitScrub(position)
            ensureServiceStarted()
            prepareAndPlay(track, position)
            val loading = loadJob
            var started = false
            try {
                started = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                    loading?.join()
                    while (loadJob === loading && store.state.value.outputTargetId == "local") {
                        val local = player ?: break
                        if (local.currentMediaItem?.mediaId != track.id || local.playerError != null || !local.playWhenReady) break
                        if (local.isPlaying) return@withTimeoutOrNull true
                        delay(40L)
                    }
                    false
                } == true
            } finally {
                if (!stale() && !started && loadJob === loading && store.state.value.outputTargetId == "local") {
                    loading?.cancel()
                    player?.pause()
                    store.setOutputTarget(prevTargetId)
                    store.setQueue(sourceTracks, sourceIndex, s.isPlaying)
                    store.reconcileClock(sourcePosition, isPlaying = s.isPlaying)
                    store.setBuffering(false)
                }
            }
            if (stale()) return expired()
            if (!started) return Result.failure(IllegalStateException("本机未能起播，保留原设备播放"))
            store.dropLocalSession()
            activePlaylistId = sourcePlaylist
            activePlaylistSessionMs = System.currentTimeMillis()
            if (!pauseSource()) store.setErrorMessage("本机已接上，原设备未确认暂停")
            pushWidgetState(force = true)
            return Result.success(target.name)
        }

        // 场景 2：推往远程音箱或电视
        val modeWire = sourceTv?.mode ?: s.playMode.wire
        onStage("正在等它接上…")
        store.setBuffering(true)
        val res = netRepo.handoffToRemote(
            target = target, queue = sourceTracks, index = sourceIndex, positionMs = sourcePosition,
            mode = sourceSnap?.mode ?: modeWire, playlistId = sourcePlaylist,
            listName = sourceSnap?.listName ?: sourceTv?.list,
            drift = sourceSnap?.drift ?: sourceTv?.drift ?: (sourceTracks.size == 1 && sourcePlaylist == null),
            sessionMs = if (sourcePlaylist == null) 0L else System.currentTimeMillis(),
            explicitItems = sourceSnap?.items?.takeIf { it.isNotEmpty() },
        )
        if (stale()) return expired()
        if (store.state.value.outputTargetId != prevTargetId)
            return Result.failure(IllegalStateException("播放设备已切换"))
        return res.fold(
            onSuccess = {
                // 先切 outputTargetId 再暂停本地 ExoPlayer，避免 playerListener 把远程播放态覆盖成「停着」
                if (prevTargetId == "local") saveBeforeRemote()
                store.setOutputTarget(targetId)
                store.setBuffering(false)
                store.reconcileClock(actualPositionMs = sourcePosition, isPlaying = true)
                if (prevTargetId == "local") {
                    loadJob?.cancel()
                    player?.let {
                        it.playWhenReady = false
                        it.pause()
                    }
                }
                store.setErrorMessage(if (pauseSource()) null else "已接力，原设备未确认暂停")
                pushWidgetState(force = true)
                Result.success(target.name)
            },
            onFailure = { err ->
                store.setBuffering(false)
                Result.failure(err)
            },
        )
    }

    fun handoffToOutput(targetId: String) {
        if (!homeAllowed()) return
        val epoch = handoffEpoch
        // 推过去的这首真响起来之前，实时流里还是原来那首：不往界面上放
        remoteExpectTitle = store.state.value.currentTrack?.title
        remoteLeavingTitle = null
        remoteSwitchUntilMs = System.currentTimeMillis() + REMOTE_PUSH_WAIT_MS
        store.setBuffering(true)
        scope.launch {
            switchOutputTo(targetId).onSuccess {
                if (epoch != handoffEpoch || !homeAllowed()) return@onSuccess
                // 服务端已确认响了：再给几秒让实时流赶上，歌名写法不同也不一直挡着
                if (remoteSwitchPending()) remoteSwitchUntilMs = System.currentTimeMillis() + 6_000L
            }.onFailure { err ->
                if (epoch != handoffEpoch || !homeAllowed()) return@onFailure
                endRemoteSwitch()
                store.setBuffering(false)
                val targetName = repository.outputTargets.value.firstOrNull { it.id == targetId }?.name ?: "目标设备"
                store.setErrorMessage(err.message ?: "推送到 $targetName 失败")
            }
        }
    }

    // 本机播放音量完全交给系统实体音量键控制（对齐 Web 端 here.ts），ExoPlayer 始终满幅直出
    private fun effectiveTargetVolume(): Float = 1f

    private fun applyEffectiveVolume() {
        player?.volume = effectiveTargetVolume()
    }

    private fun prepareAndPlay(track: Track, startFromMs: Long, autoPlay: Boolean = true, keepQualityKey: String? = null) {
        interrupted = null
        loadJob?.cancel()
        if (autoPlay && store.state.value.outputTargetId == "local") {
            // 点播/切歌瞬间立即进入取流等待态（1:1 对齐 Web here.ts:359），直至 ExoPlayer 真正出声再熄灭
            store.setBuffering(true)
        }
        loadJob = scope.launch {
            val sim = repository.simulation.value
            if (sim.slowNetworkMs > 0L) {
                store.setBuffering(true)
                delay(sim.slowNetworkMs)
            }
            val exo = ensurePlayer()
            val qualityKey = keepQualityKey ?: store.state.value.qualityTier.key
            activeQualityKey = qualityKey
            val cachedLocal = audioCacheManager?.getCompleteFile(track.id, qualityKey)
            val resolvedStreamUrl = track.streamUrl?.takeIf { it.isNotBlank() }
                ?: activeNetworkRepository()?.resolveStreamUrlForTrack(track, qualityKey)
            val mediaUri: Uri
            val synthMode: Boolean
            when {
                cachedLocal != null -> {
                    mediaUri = Uri.fromFile(cachedLocal)
                    synthMode = false
                }
                !resolvedStreamUrl.isNullOrBlank() -> {
                    mediaUri = Uri.parse(resolveStreamUrlForQuality(resolvedStreamUrl, qualityKey))
                    synthMode = false
                }
                isSandboxMode() -> {
                    val asset = audioGenerator.getOrCreateAudio(track.id, track.chordProfile)
                    mediaUri = Uri.fromFile(asset.file)
                    synthMode = true
                }
                else -> {
                    // 正式模式下无本地缓存且无流地址，绝不静默播放 12s 沙盒合成音
                    isUsingSandboxSynth = false
                    exo.pause()
                    store.setBuffering(false)
                    store.setOptimisticPlaying(false)
                    store.setErrorMessage("《${track.title}》暂无可用播放地址")
                    pushWidgetState(force = true)
                    return@launch
                }
            }
            store.setErrorMessage(null)
            isUsingSandboxSynth = synthMode

            val artworkUri = if (!track.coverUrl.isNullOrBlank()) {
                Uri.parse(track.coverUrl)
            } else {
                Uri.parse("trackferry://artwork/${Uri.encode(track.id)}")
            }
            val mediaItem = MediaItem.Builder()
                .setMediaId(track.id)
                .setCustomCacheKey("${track.id}@@$qualityKey")
                .setUri(mediaUri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(track.title)
                        .setDisplayTitle(track.title)
                        .setArtist(track.artist)
                        .setSubtitle(track.artist)
                        .setAlbumTitle(track.album)
                        .setArtworkUri(artworkUri)
                        .build()
                )
                .build()

            val isNewTrack = activeTrackId != track.id
            activeTrackId = track.id
            if (isNewTrack && !listening.active) {
                val targetId = store.state.value.outputTargetId
                val outputName = repository.outputTargets.value
                    .firstOrNull { it.id == targetId }?.name ?: "本机"
                repository.recordPlayHistory(track, outputName)
            }
            exo.setMediaItem(mediaItem)
            // 仅沙盒 12s 合成演示音频使用单曲循环填充整首歌时长；正式真实音频严格不循环，自然播完由 STATE_ENDED 驱动切歌
            exo.repeatMode = if (synthMode) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            exo.prepare()
            if (startFromMs > 0L) {
                exo.seekTo(if (synthMode) startFromMs % 12_000L else startFromMs)
            }
            if (autoPlay && store.state.value.isPlaying && store.state.value.outputTargetId == "local") {
                applyEffectiveVolume()
                exo.play()
                // 网络流等待 ExoPlayer 真实进入 STATE_READY / onIsPlayingChanged(true) 再关闭取流光弧；本地合成音或已就绪缓存直接结束等待
                if (synthMode || (cachedLocal != null && exo.playbackState == Player.STATE_READY)) {
                    store.setBuffering(false)
                }
            } else {
                exo.playWhenReady = false
                exo.pause()
                store.setBuffering(false)
            }
            dsp.attachToSession(exo.audioSessionId)
            pushWidgetState(force = true)
        }
    }

    private fun handleTrackEnded() {
        if (listening.checkDeadline()) return
        val mode = store.state.value.playMode
        if (mode == PlayMode.RepeatOne) {
            seekTo(0L)
            player?.play()
        } else {
            val nextIdx = store.computeNextIndex(autoAdvance = true)
            if (nextIdx < 0) {
                reportPlaylistProgressIfActive(finished = true, force = true)
                store.setOptimisticPlaying(false)
                player?.pause()
                pushWidgetState(force = true)
            } else {
                selectQueueIndex(nextIdx)
            }
        }
    }

    private fun ensureServiceStarted() {
        if (serviceStarted && controllerFuture != null) return
        serviceStarted = true
        runCatching {
            // 规范通过 MediaController + SessionToken 绑定 MediaLibraryService：
            // 无论前台点播还是锁屏/小组件/耳机后台恢复，Media3 都会自动拉起服务并展示通知栏与锁屏播控卡片，
            // 彻底规避 Android 8+ 后台 startService 限制与 ForegroundServiceDidNotStartInTimeException。
            val token = SessionToken(context, ComponentName(context, TrackFerryPlaybackService::class.java))
            controllerFuture = MediaController.Builder(context, token).buildAsync()
        }
        if (isForeground) {
            runCatching {
                context.startService(Intent(context, TrackFerryPlaybackService::class.java))
            }
        }
    }

    private var lastTickWallMs = System.currentTimeMillis()
    private var lastWidgetKey = ""

    private fun startClockLoop() {
        clockJob?.cancel()
        clockJob = scope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                listening.checkDeadline()
                if (store.state.value.isPlaying) listening.save(periodic = true)
                val dt = (now - lastTickWallMs).coerceIn(16L, 250L)
                lastTickWallMs = now

                val s = store.state.value
                val track = s.currentTrack

                if (s.isPlaying && track != null && s.outputTargetId == "local") {
                    val exo = player
                    val nextPos: Long
                    val actualDur: Long
                    if (!isUsingSandboxSynth && exo != null) {
                        actualDur = exo.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: track.durationMs
                        nextPos = exo.currentPosition.coerceAtLeast(0L)
                        store.advanceClock(actualPositionMs = nextPos, actualDurationMs = actualDur)
                    } else if (isUsingSandboxSynth) {
                        actualDur = track.durationMs
                        nextPos = (store.currentPositionMs() + dt)
                        if (nextPos >= actualDur) {
                            handleTrackEnded()
                        } else {
                            store.advanceClock(actualPositionMs = nextPos, actualDurationMs = actualDur)
                        }
                    }
                    reportPlaylistProgressIfActive(finished = false, force = false)
                    if (now - lastWidgetPushMs >= 1_500L) {
                        lastWidgetPushMs = now
                        pushWidgetState(force = false)
                    }
                }
                delay(500L)
            }
        }
    }

    private fun pushWidgetState(force: Boolean) {
        val s = store.state.value
        val track = s.currentTrack
        val pos = store.currentPositionMs() + s.lyricOffsetMs
        scope.launch(Dispatchers.IO) {
            val lyrics = track?.let { repository.getLyrics(it.id) }.orEmpty()
            val lyricText = lyrics.lastOrNull { it.startMs <= pos }?.text
                ?: lyrics.firstOrNull()?.text
                ?: if (track?.isInstrumental == true) "纯音乐，请静心聆听" else ""
            val key = "${track?.id}|${s.isPlaying}|$lyricText"
            if (!force && key == lastWidgetKey) return@launch
            lastWidgetKey = key

            val widgetState = WidgetPlaybackState(
                title = track?.title ?: "未播放",
                artist = track?.artist ?: "TrackFerry",
                lyric = lyricText,
                isPlaying = s.isPlaying,
                qualityLabel = s.qualityTier.shortLabel.substringBefore(" · "),
            )
            TrackFerryWidgetUpdater.syncAndRefresh(context, widgetState, force = force)
        }
    }

    private fun currentScaledPositionMs(): Long {
        val cur = store.currentPositionMs()
        val exo = player ?: return cur
        return if (isUsingSandboxSynth) cur else exo.currentPosition.coerceAtLeast(0L)
    }

    /** 停掉本机播放并清空队列；正在音箱或电视上放的不受影响。可在任意线程调用。 */
    fun stopAndClear() {
        listening.sleep(0)
        handoffEpoch++
        driftJob?.cancel()
        remoteSyncJob?.cancel()
        store.dropLocalSession()
        store.clearQueue()
        listening.save()
        scope.launch {
            cancelPendingRecovery()
            playRequest++
            loadJob?.cancel()
            activeTrackId = null
            activePlaylistId = null
            isUsingSandboxSynth = false
            player?.run {
                stop()
                clearMediaItems()
            }
            pushWidgetState(force = true)
        }
    }

    fun release() {
        loadJob?.cancel()
        clockJob?.cancel()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        dsp.release()
        player?.removeListener(playerListener)
        player?.release()
        player = null
    }
}

internal fun shouldResumeAfterRoute(
    cut: PlaybackController.Interrupted,
    currentRequestId: Long,
    currentTrackId: String?,
    outputTargetId: String,
    isPlayingIntent: Boolean,
    nowMs: Long,
): Boolean =
    cut.requestId == currentRequestId &&
        currentTrackId == cut.trackId &&
        outputTargetId == "local" &&
        isPlayingIntent &&
        nowMs - cut.atMs in 0..RECOVERY_WINDOW_MS

private const val MAX_RECOVERIES = 3
private const val RECOVERY_WINDOW_MS = 60_000L
