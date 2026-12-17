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
import com.trackferry.nativeapp.model.Track
import kotlinx.coroutines.flow.StateFlow

/**
 * 统一数据源接口：正式远程服务与免登录测试模式实现同一契约，UI 与播放器不感知差异。
 */
interface TrackFerryRepository {
    val library: StateFlow<LibrarySnapshot>
    val outputTargets: StateFlow<List<OutputTarget>>
    val simulation: StateFlow<SandboxSimulationState>
    val playHistory: StateFlow<List<PlayHistoryEntry>>

    fun getTrack(trackId: String): Track?
    fun getLyrics(trackId: String): List<LyricLine>
    fun getComments(trackId: String): List<CommentItem>
    fun getCharts(platform: String): List<ChartBoard>
    fun getOnlineSearchResults(query: String): List<Track>

    fun toggleFavorite(trackId: String)
    /** 按界面上看到的状态收藏/取消：播放中的歌可能不在已加载的曲库里，不能靠曲库里的副本去猜下一步。 */
    fun setFavorite(track: Track, enabled: Boolean)
    suspend fun addTrackToPlaylist(playlistId: String, trackId: String)
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String)
    suspend fun createPlaylist(name: String, description: String = ""): Playlist
    suspend fun renamePlaylist(playlistId: String, name: String)
    suspend fun deletePlaylist(playlistId: String)
    suspend fun followNeteasePlaylist(linkOrId: String? = null, liked: Boolean = false): Result<NeteasePlaylist>
    suspend fun syncNeteasePlaylist(id: String): Result<Unit>
    suspend fun unfollowNeteasePlaylist(id: String): Result<Unit>
    suspend fun saveChartAsPlaylist(platform: String, chartKey: String): Playlist?
    fun recordPlayHistory(track: Track, outputName: String)
    fun toggleDownload(trackId: String)
    fun updateSimulation(transform: (SandboxSimulationState) -> SandboxSimulationState)

    suspend fun syncLibrary(): Result<Int>
    suspend fun loginWithPassword(baseUrl: String, password: String, deviceName: String, username: String? = null): AuthResult
    suspend fun startPairing(baseUrl: String, deviceName: String): PairingSession
    suspend fun pollPairing(baseUrl: String, pairId: String): PairingSession
}
