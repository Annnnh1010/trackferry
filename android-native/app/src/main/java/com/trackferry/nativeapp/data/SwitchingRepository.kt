package com.trackferry.nativeapp.data

import com.trackferry.nativeapp.model.AuthResult
import com.trackferry.nativeapp.model.ChartBoard
import com.trackferry.nativeapp.model.CommentItem
import com.trackferry.nativeapp.model.LibrarySnapshot
import com.trackferry.nativeapp.model.LyricLine
import com.trackferry.nativeapp.model.NeteasePlaylist
import com.trackferry.nativeapp.model.OutputTarget
import com.trackferry.nativeapp.model.PairingSession
import com.trackferry.nativeapp.model.PlayHistoryEntry
import com.trackferry.nativeapp.model.Playlist
import com.trackferry.nativeapp.model.SandboxSimulationState
import com.trackferry.nativeapp.model.ServerConfig
import com.trackferry.nativeapp.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 模式热切换仓库代理：
 * 根据 `serverConfig.isSandboxMode` 动态在 `SandboxRepository` 与 `NetworkRepository` 之间无缝切换，
 * 并将 `library`、`outputTargets`、`playHistory`、`simulation` 统一映射为单一稳定的 `StateFlow`。
 */
class SwitchingRepository(
    val sandbox: SandboxRepository,
    val network: NetworkRepository,
    private val serverConfig: StateFlow<ServerConfig>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
) : TrackFerryRepository {

    private val _library = MutableStateFlow(currentDelegate().library.value)
    override val library: StateFlow<LibrarySnapshot> = _library.asStateFlow()

    private val _outputTargets = MutableStateFlow(currentDelegate().outputTargets.value)
    override val outputTargets: StateFlow<List<OutputTarget>> = _outputTargets.asStateFlow()

    private val _simulation = MutableStateFlow(currentDelegate().simulation.value)
    override val simulation: StateFlow<SandboxSimulationState> = _simulation.asStateFlow()

    private val _playHistory = MutableStateFlow(currentDelegate().playHistory.value)
    override val playHistory: StateFlow<List<PlayHistoryEntry>> = _playHistory.asStateFlow()

    /** 便于调用方按语义名称读取当前模式的边缘状态模拟流。 */
    val sandboxFaults: StateFlow<SandboxSimulationState> = simulation

    private var activeBindJobs: List<Job> = emptyList()

    init {
        bindDelegate(currentDelegate())
        scope.launch {
            serverConfig
                .map { it.isSandboxMode }
                .distinctUntilChanged()
                .collect { isSandbox ->
                    val next = if (isSandbox) sandbox else network
                    bindDelegate(next)
                }
        }
    }

    fun isSandboxMode(): Boolean = serverConfig.value.isSandboxMode

    fun currentDelegate(): TrackFerryRepository {
        return if (serverConfig.value.isSandboxMode) sandbox else network
    }

    @Synchronized
    private fun bindDelegate(delegate: TrackFerryRepository) {
        activeBindJobs.forEach { it.cancel() }
        _library.value = delegate.library.value
        _outputTargets.value = delegate.outputTargets.value
        _simulation.value = delegate.simulation.value
        _playHistory.value = delegate.playHistory.value

        activeBindJobs = listOf(
            scope.launch { delegate.library.collect { _library.value = it } },
            scope.launch { delegate.outputTargets.collect { _outputTargets.value = it } },
            scope.launch { delegate.simulation.collect { _simulation.value = it } },
            scope.launch { delegate.playHistory.collect { _playHistory.value = it } },
        )
    }

    override fun getTrack(trackId: String): Track? = currentDelegate().getTrack(trackId)

    override fun getLyrics(trackId: String): List<LyricLine> = currentDelegate().getLyrics(trackId)

    override fun getComments(trackId: String): List<CommentItem> = currentDelegate().getComments(trackId)

    override fun getCharts(platform: String): List<ChartBoard> = currentDelegate().getCharts(platform)

    override fun getOnlineSearchResults(query: String): List<Track> = currentDelegate().getOnlineSearchResults(query)

    override fun toggleFavorite(trackId: String) = currentDelegate().toggleFavorite(trackId)
    override fun setFavorite(track: Track, enabled: Boolean) = currentDelegate().setFavorite(track, enabled)

    override suspend fun addTrackToPlaylist(playlistId: String, trackId: String) =
        currentDelegate().addTrackToPlaylist(playlistId, trackId)

    override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) =
        currentDelegate().removeTrackFromPlaylist(playlistId, trackId)

    override suspend fun createPlaylist(name: String, description: String): Playlist =
        currentDelegate().createPlaylist(name, description)

    override suspend fun renamePlaylist(playlistId: String, name: String) =
        currentDelegate().renamePlaylist(playlistId, name)

    override suspend fun deletePlaylist(playlistId: String) = currentDelegate().deletePlaylist(playlistId)

    override suspend fun followNeteasePlaylist(linkOrId: String?, liked: Boolean): Result<NeteasePlaylist> =
        currentDelegate().followNeteasePlaylist(linkOrId, liked)

    override suspend fun syncNeteasePlaylist(id: String): Result<Unit> =
        currentDelegate().syncNeteasePlaylist(id)

    override suspend fun unfollowNeteasePlaylist(id: String): Result<Unit> =
        currentDelegate().unfollowNeteasePlaylist(id)

    override suspend fun saveChartAsPlaylist(platform: String, chartKey: String): Playlist? =
        currentDelegate().saveChartAsPlaylist(platform, chartKey)

    override fun recordPlayHistory(track: Track, outputName: String) =
        currentDelegate().recordPlayHistory(track, outputName)

    override fun toggleDownload(trackId: String) = currentDelegate().toggleDownload(trackId)

    override fun updateSimulation(transform: (SandboxSimulationState) -> SandboxSimulationState) =
        currentDelegate().updateSimulation(transform)

    override suspend fun syncLibrary(): Result<Int> = currentDelegate().syncLibrary()

    override suspend fun loginWithPassword(
        baseUrl: String,
        password: String,
        deviceName: String,
        username: String?,
    ): AuthResult = network.loginWithPassword(baseUrl, password, deviceName, username)

    override suspend fun startPairing(baseUrl: String, deviceName: String): PairingSession =
        network.startPairing(baseUrl, deviceName)

    override suspend fun pollPairing(baseUrl: String, pairId: String): PairingSession =
        network.pollPairing(baseUrl, pairId)
}
