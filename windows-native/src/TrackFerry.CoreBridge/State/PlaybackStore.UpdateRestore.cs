using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;

namespace TrackFerry.CoreBridge.State;

public sealed record PlaybackUpdateState(
    IReadOnlyList<TrackItem> Tracks,
    int Index,
    string? PlaylistId,
    bool AllLibrary,
    string? TrackId,
    bool Playing,
    double Position,
    PlaybackMode Mode,
    ulong ShuffleSeed);

public sealed partial class PlaybackStore
{
    public async Task<PlaybackUpdateState> CaptureForUpdateAsync(string orderPath)
    {
        var showRemote = ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop && _savedLocalQueue is not null;
        var library = showRemote ? _savedLibraryQueue : _libraryQueue;
        var index = showRemote
            ? (library is null ? _savedLocalQueueIndex : _savedLibraryIndex)
            : (library is null ? CurrentQueueIndex : _libraryIndex);
        IReadOnlyList<TrackItem> tracks = library is null ? (showRemote ? _savedLocalQueue! : _queue.ToList()) : [];
        var state = new PlaybackUpdateState(tracks, index, ActivePlaylistId, library is not null,
            (showRemote ? _savedLocalTrack : CurrentTrack)?.Id, showRemote ? _savedLocalPlaying : IsPlaying,
            showRemote ? _audioEngine.ReadClockSnapshot().PositionSeconds : DisplayedPositionSeconds,
            PlaybackMode, showRemote ? _savedShuffleSeed : _shuffleSeed);
        if (library is not null)
        {
            await Task.Run(() =>
            {
                Directory.CreateDirectory(Path.GetDirectoryName(orderPath)!);
                var temp = orderPath + ".new";
                File.Delete(temp);
                library.SaveOrder(temp);
                File.Move(temp, orderPath, overwrite: true);
            });
        }
        return state;
    }

    public async Task RestoreAfterUpdateAsync(PlaybackUpdateState state, string? savedOrder = null, CancellationToken ct = default)
    {
        PlaybackMode = state.Mode;
        var position = TimeSpan.FromSeconds(Math.Max(0, state.Position));
        if (!state.AllLibrary)
        {
            if (state.Tracks.Count == 0) return;
            if (state.Playing)
                await PlayQueueAsync(state.Tracks, state.Index, state.PlaylistId, position, ct).ConfigureAwait(false);
            else
            {
                await PrepareQueueAsync(state.Tracks, state.Index, state.PlaylistId, ct).ConfigureAwait(false);
                await RunOnUiAsync(() => PositionSeconds = Math.Min(position.TotalSeconds, DurationSeconds));
            }
            return;
        }
        if (_repository is not CoreMusicRepository repository) return;
        var library = await repository.OpenLibraryPlaybackQueueAsync(ct, savedOrder).ConfigureAwait(false);
        if (library is null) return;
        var applied = false;
        try
        {
            var selected = await Task.Run(() => library.Select(Math.Max(0, state.Index), QueuePageSize, 1, true, null), ct).ConfigureAwait(false);
            if (selected is null) return;
            if (state.TrackId != selected.Track.Id) position = TimeSpan.Zero;
            var request = Interlocked.Increment(ref _queueRequest);
            await RunOnUiAsync(() =>
            {
                if (_disposed || request != Volatile.Read(ref _queueRequest)) return;
                CloseLibraryQueue();
                _libraryQueue = library;
                _libraryIndex = selected.Index;
                _shuffleSeed = state.ShuffleSeed;
                ActivePlaylistId = state.PlaylistId;
                ApplyLibraryPage(selected.Page);
                CurrentTrack = selected.Track;
                DurationSeconds = Math.Max(1, selected.Track.Duration.TotalSeconds);
                PositionSeconds = Math.Min(position.TotalSeconds, DurationSeconds);
                _engineStopped = true;
                CurrentTrackChanged?.Invoke(this, CurrentTrack);
                applied = true;
            }).ConfigureAwait(false);
            if (applied && state.Playing)
                await PlayLibrarySelectionAsync(library, selected, request, position, ct).ConfigureAwait(false);
        }
        finally
        {
            if (!applied) library.Dispose();
        }
    }
}
