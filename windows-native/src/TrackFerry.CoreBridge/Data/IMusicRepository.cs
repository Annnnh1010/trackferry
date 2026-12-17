using TrackFerry.CoreBridge.Models;

namespace TrackFerry.CoreBridge.Data;

/// <summary>
/// TrackFerry 同源音乐仓储接口。
/// 正式连接 (`CoreMusicRepository`) 与免登录测试模式 (`SandboxMusicRepository`) 实现完全一致的契约，
/// 确保 UI 与播放器 100% 走真实代码路径。
/// </summary>
public interface IMusicRepository
{
    bool IsSandboxMode { get; }
    FaultInjectionConfig FaultConfig { get; }

    void UpdateFaultConfig(FaultInjectionConfig config);

    Task<IReadOnlyList<TrackItem>> GetLibraryTracksAsync(CancellationToken ct = default);
    Task<IReadOnlyList<TrackItem>> GetFavoriteTracksAsync(CancellationToken ct = default);
    Task<IReadOnlyList<AlbumItem>> GetAlbumsAsync(CancellationToken ct = default);
    Task<AlbumItem?> GetAlbumAsync(string albumId, CancellationToken ct = default);
    Task<IReadOnlyList<TrackItem>> GetAlbumTracksAsync(string albumId, CancellationToken ct = default);
    Task<IReadOnlyList<ArtistItem>> GetArtistsAsync(CancellationToken ct = default);
    Task<ArtistItem?> GetArtistAsync(string artistId, CancellationToken ct = default);
    Task<IReadOnlyList<PlaylistItem>> GetPlaylistsAsync(CancellationToken ct = default);
    Task<PlaylistItem?> GetPlaylistAsync(string playlistId, CancellationToken ct = default);
    Task<IReadOnlyList<TrackItem>> GetPlaylistTracksAsync(string playlistId, CancellationToken ct = default);

    Task<PlaylistItem> CreatePlaylistAsync(string name, string description, CancellationToken ct = default);
    Task AddTrackToPlaylistAsync(string playlistId, string trackId, CancellationToken ct = default);
    Task ReorderPlaylistTrackAsync(string playlistId, int oldIndex, int newIndex, CancellationToken ct = default);
    Task SavePlaylistProgressAsync(string playlistId, string trackId, TimeSpan position, CancellationToken ct = default);
    Task ReportPlaylistProgressAsync(string playlistId, string trackId, TimeSpan position, long sessionMs, long sampledMs, bool finished, CancellationToken ct = default)
        => SavePlaylistProgressAsync(playlistId, trackId, position, ct);

    Task<bool> ToggleFavoriteAsync(string trackId, CancellationToken ct = default);

    /// <summary>把这首歌的收藏设成指定状态。成功返回 null，失败返回能直接给人看的原因。</summary>
    async Task<string?> SetFavoriteAsync(TrackItem track, bool favorite, CancellationToken ct = default)
    {
        var now = await ToggleFavoriteAsync(track.Id, ct).ConfigureAwait(false);
        return now == favorite ? null : "收藏没改成，再试一次";
    }

    Task<IReadOnlyList<ChartItem>> GetChartsAsync(CancellationToken ct = default);
    Task<SearchResultBundle> SearchAsync(string query, CancellationToken ct = default);

    Task<LyricDocument> GetLyricsAsync(string trackId, CancellationToken ct = default);
    Task SaveLyricOffsetAsync(string trackId, int offsetMs, CancellationToken ct = default);

    Task<CommentPage> GetCommentsAsync(string trackId, int page = 1, int pageSize = 10, CancellationToken ct = default);
    Task<CommentPage> GetCommentsAsync(string trackId, string? title, string? artist, string tab = "hot", int offset = 0, CancellationToken ct = default)
        => GetCommentsAsync(trackId, offset / 20 + 1, 20, ct);

    Task<IReadOnlyList<OutputTarget>> GetOutputTargetsAsync(CancellationToken ct = default);
    Task PushTrackToRemoteTargetAsync(string targetId, TrackItem track, TimeSpan position, CancellationToken ct = default);
    Task<bool> HandoffToRemoteAsync(OutputTargetKind targetKind, string targetId, IReadOnlyList<TrackItem> queue, int index, TimeSpan position, string? mode = null, string? listName = null, string? playlistId = null, CancellationToken ct = default)
        => PushTrackToRemoteTargetAsync(targetId, queue[Math.Clamp(index, 0, Math.Max(0, queue.Count - 1))], position, ct).ContinueWith(_ => true, ct);

    Task<byte[]?> FetchAuthenticatedBytesAsync(string url, CancellationToken ct = default)
        => Task.FromResult<byte[]?>(null);

    Task<string> ResolveStreamUriAsync(TrackItem track, AudioQuality quality, CancellationToken ct = default);

    Task<IReadOnlyList<DownloadTaskItem>> GetDownloadTasksAsync(CancellationToken ct = default);
    Task<DownloadTaskItem> EnqueueDownloadAsync(TrackItem track, AudioQuality quality, CancellationToken ct = default);

    async Task<string> DownloadSelectionAsync(IReadOnlyList<TrackItem> tracks, CancellationToken ct = default)
    {
        var completed = 0;
        var pending = 0;
        foreach (var track in tracks)
        {
            ct.ThrowIfCancellationRequested();
            if (track.IsMissing) continue;
            var task = await EnqueueDownloadAsync(track, AudioQuality.Original, ct).ConfigureAwait(false);
            if (task.Status == "Completed") completed++;
            else if (!task.Status.StartsWith("Failed", StringComparison.OrdinalIgnoreCase)) pending++;
        }
        var failed = tracks.Count - completed - pending;
        return $"已缓存 {completed} 首" + (pending > 0 ? $"，等待下载 {pending} 首" : "") +
            (failed > 0 ? $"，失败或不可用 {failed} 首" : "");
    }
    Task<CachePoolStatus> GetCachePoolStatusAsync(CancellationToken ct = default);
    Task UpdateCachePolicyAsync(long limitBytes, bool wifiOnlyLossless, CancellationToken ct = default);
    Task ClearCachePoolAsync(CancellationToken ct = default);

    Task<IReadOnlyList<DiscoveredServer>> DiscoverLanServersAsync(CancellationToken ct = default);
}
