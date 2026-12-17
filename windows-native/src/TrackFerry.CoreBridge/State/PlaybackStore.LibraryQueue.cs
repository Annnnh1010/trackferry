using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;

namespace TrackFerry.CoreBridge.State;

public sealed partial class PlaybackStore
{
    private const int QueuePageSize = ListRules.Page;
    private const int HandoffPageSize = 300;
    private static readonly TrackItem UnavailableTrack = new(
        "", "曲目已移出曲库", "", "", "", "", TimeSpan.Zero, "", 0, 0, 0,
        null, 0, 0, false, false, false, "曲库", "");

    private LibraryPlaybackQueue? _libraryQueue;
    private LibraryPlaybackQueue? _savedLibraryQueue;
    private int _libraryCount;
    private int _libraryOffset;
    private int _libraryIndex = -1;
    private int _savedLibraryCount;
    private int _savedLibraryOffset;
    private int _savedLibraryIndex;
    private long _queueRequest;
    private int _queueRevision;
    private ulong _shuffleSeed = NewShuffleSeed();
    private ulong _savedShuffleSeed;

    public int QueueTotalCount => _libraryQueue is not null ? _libraryCount
        : ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop && ActiveRemoteSnapshot is { Total: >= 0 } remote ? remote.Total : _queue.Count;

    /// <summary>遥控音箱时「接下来」想看多少首：先一页，滑到底再加一页，和网页、手机一样。</summary>
    public int RemoteQueueWanted { get; private set; } = ListRules.Page;

    /// <summary>音箱「接下来」还有没读回来的。</summary>
    public bool HasMoreRemoteQueue => ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop && ActiveRemoteSnapshot is { Left: > 0 };

    /// <summary>再读一页音箱的「接下来」。</summary>
    public Task ShowMoreRemoteQueueAsync(CancellationToken ct = default)
    {
        RemoteQueueWanted += ListRules.Page;
        return RefreshActiveRemoteSnapshotAsync(ct);
    }
    public int QueuePageOffset => _libraryQueue is null ? 0 : _libraryOffset;
    public bool HasPreviousQueuePage => _libraryQueue is not null && _libraryOffset > 0;
    public bool HasNextQueuePage => _libraryQueue is not null && _libraryOffset + _queue.Count < _libraryCount;
    public int QueueRevision => _queueRevision;

    public sealed record UpcomingEntry(int Revision, int Index, TrackItem Track);

    public IReadOnlyList<UpcomingEntry> PeekUpcoming(int limit = 3)
    {
        var result = new List<UpcomingEntry>();
        if (limit <= 0 || CurrentTrack is null || ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop) return result;
        var current = _libraryQueue is null ? CurrentQueueIndex : _libraryIndex;
        foreach (var index in ListRules.Upcoming(QueueTotalCount, current, PlaybackModeWire))
        {
            var track = _libraryQueue is null ? _queue[index] : _libraryQueue.Read(index, 1).Rows.FirstOrDefault();
            if (track is null || track.IsMissing || string.IsNullOrWhiteSpace(track.Id)) continue;
            result.Add(new(QueueRevision, index, track));
            if (result.Count >= limit) break;
        }
        return result;
    }

    public Task PlayUpcomingAsync(UpcomingEntry entry)
    {
        if (entry.Revision != QueueRevision || ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop) return Task.CompletedTask;
        return _libraryQueue is null ? PlayQueueIndexAsync(entry.Index)
            : PlayLibraryIndexAsync(entry.Index, null, CancellationToken.None);
    }

    private static ulong NewShuffleSeed() => unchecked((ulong)Random.Shared.NextInt64());

    private Task RunOnUiAsync(Action action)
    {
        var completed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        RunOnUi(() =>
        {
            try { action(); completed.SetResult(); }
            catch (Exception error) { completed.SetException(error); }
        });
        return completed.Task;
    }

    public async Task PlayLibraryAsync(CoreMusicRepository repository, CancellationToken ct = default)
    {
        var request = Interlocked.Increment(ref _queueRequest);
        LibraryPlaybackQueue? queue = null;
        try
        {
            queue = await repository.OpenLibraryPlaybackQueueAsync(ct).ConfigureAwait(false);
            if (request != Volatile.Read(ref _queueRequest)) return;
            if (queue is null)
            {
                var preview = await repository.GetLibraryPageAsync(null, QueuePageSize, ct).ConfigureAwait(false);
                if (preview.Next is not null)
                {
                    await RunOnUiAsync(() => StatusBanner = "曲库播放队列暂不可用，请重新安装当前客户端。").ConfigureAwait(false);
                    return;
                }
                if (request == Volatile.Read(ref _queueRequest))
                    await PlayQueueAsync(preview.Rows, ct: ct).ConfigureAwait(false);
                return;
            }

            var candidate = queue;
            // 随机模式下放整个曲库：整张真打乱，从打乱后的第一首放起（同网页）
            var shuffle = PlaybackMode == PlaybackMode.Shuffle && ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop;
            var selection = await Task.Run(() =>
            {
                if (shuffle) candidate.Arrange(-1, true);
                return candidate.Select(0, QueuePageSize, 1, shuffle, null);
            }, ct).ConfigureAwait(false);
            if (selection is null) return;
            await RunOnUiAsync(() =>
            {
                if (request != Volatile.Read(ref _queueRequest) || _disposed) return;
                _libraryQueue?.Dispose();
                _libraryQueue = candidate;
                queue = null;
                _libraryIndex = selection.Index;
                _shuffleSeed = NewShuffleSeed();
                ActivePlaylistId = null;
                ApplyLibraryPage(selection.Page);
            }).ConfigureAwait(false);
            if (request == Volatile.Read(ref _queueRequest) && ReferenceEquals(candidate, _libraryQueue))
                await PlayLibrarySelectionAsync(candidate, selection, request, null, ct).ConfigureAwait(false);
        }
        catch (Exception error) when (error is IOException or ObjectDisposedException)
        {
            if (request == Volatile.Read(ref _queueRequest))
                await RunOnUiAsync(() => StatusBanner = "读取曲库播放队列失败。").ConfigureAwait(false);
        }
        finally { queue?.Dispose(); }
    }

    public async Task BrowseQueuePageAsync(int direction, CancellationToken ct = default)
    {
        var library = _libraryQueue;
        if (library is null || direction == 0) return;
        var offset = Math.Clamp(_libraryOffset + direction * QueuePageSize, 0, (_libraryCount - 1) / QueuePageSize * QueuePageSize);
        var revision = QueueRevision;
        try
        {
            var page = await Task.Run(() => library.Read(offset, QueuePageSize), ct).ConfigureAwait(false);
            await RunOnUiAsync(() =>
            {
                if (ReferenceEquals(library, _libraryQueue) && revision == QueueRevision) ApplyLibraryPage(page);
            }).ConfigureAwait(false);
        }
        catch (ObjectDisposedException) { }
        catch (IOException) { }
    }

    private void ApplyLibraryPage(LibraryPlaybackQueue.Page page)
    {
        _libraryCount = page.Count;
        _libraryOffset = page.Offset;
        _queue.Clear();
        foreach (var track in page.Rows) _queue.Add(track ?? UnavailableTrack);
        UpdateVisibleQueuePosition();
        NotifyQueueChanged();
    }

    private void UpdateVisibleQueuePosition()
    {
        var relative = _libraryIndex - _libraryOffset;
        CurrentQueueIndex = relative >= 0 && relative < _queue.Count ? relative : -1;
    }

    private void ApplyExplicitQueue(IReadOnlyList<TrackItem> tracks, int current)
    {
        _remotePicks = null; // 换了列表，旧的音箱格子对不上了；读远端状态时再按新列表配
        var selected = _clientQueue?.Reset(tracks, current, _shuffleSeed) ?? current;
        _queue.Clear();
        foreach (var track in tracks) _queue.Add(track);
        CurrentQueueIndex = selected;
    }

    private void NotifyQueueChanged()
    {
        _queueRevision++;
        OnPropertyChanged(nameof(QueueRevision));
        OnPropertyChanged(nameof(QueueTotalCount));
        OnPropertyChanged(nameof(QueuePageOffset));
        OnPropertyChanged(nameof(HasNextQueuePage));
        OnPropertyChanged(nameof(HasPreviousQueuePage));
    }

    private void CloseLibraryQueue()
    {
        _libraryQueue?.Dispose();
        _libraryQueue = null;
        _libraryIndex = -1;
        _libraryOffset = 0;
        _libraryCount = 0;
        _shuffleSeed = NewShuffleSeed();
    }

    private async Task PlayLibraryIndexAsync(
        int index, TimeSpan? position, CancellationToken ct, int step = 0, bool wrap = false, ulong? shuffleSeed = null)
    {
        var request = Interlocked.Increment(ref _queueRequest);
        var library = _libraryQueue;
        if (library is null) return;
        try
        {
            var selection = await Task.Run(() => library.Select(index, QueuePageSize, step, wrap, shuffleSeed), ct).ConfigureAwait(false);
            if (request != Volatile.Read(ref _queueRequest)) return;
            if (selection is null)
            {
                if (step == 0 && shuffleSeed is null)
                    await RunOnUiAsync(() => StatusBanner = "这首歌已移出曲库。").ConfigureAwait(false);
                else
                    await StopAsync(ct).ConfigureAwait(false);
                return;
            }
            var accepted = false;
            await RunOnUiAsync(() =>
            {
                if (request != Volatile.Read(ref _queueRequest) || !ReferenceEquals(library, _libraryQueue)) return;
                _libraryIndex = selection.Index;
                ApplyLibraryPage(selection.Page);
                accepted = true;
            }).ConfigureAwait(false);
            if (accepted)
                await PlayLibrarySelectionAsync(library, selection, request, position, ct).ConfigureAwait(false);
        }
        catch (ObjectDisposedException) { }
        catch (IOException)
        {
            if (request == Volatile.Read(ref _queueRequest))
                await RunOnUiAsync(() => StatusBanner = "读取曲库播放队列失败。").ConfigureAwait(false);
        }
    }

    private async Task PlayLibrarySelectionAsync(
        LibraryPlaybackQueue library, LibraryPlaybackQueue.Selection selection, long request, TimeSpan? position, CancellationToken ct)
    {
        IReadOnlyList<TrackItem>? handoff = null;
        if (ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop)
        {
            var rows = await Task.Run(() => library.Read(selection.Index + 1, HandoffPageSize - 1), ct).ConfigureAwait(false);
            handoff = rows.Rows.OfType<TrackItem>().Prepend(selection.Track).ToArray();
        }
        if (request == Volatile.Read(ref _queueRequest))
            await PlayResolvedTrackAsync(selection.Track, handoff, 0, position, ct).ConfigureAwait(false);
    }

    private void EditLibraryQueue(Func<LibraryPlaybackQueue, int> edit, int current)
    {
        if (_libraryQueue is not { } library) return;
        Interlocked.Increment(ref _queueRequest);
        try
        {
            var count = edit(library);
            _libraryIndex = current;
            var offset = Math.Min(_libraryOffset, Math.Max(0, (count - 1) / QueuePageSize * QueuePageSize));
            ApplyLibraryPage(library.Read(offset, QueuePageSize));
        }
        catch (IOException) { StatusBanner = "曲库播放队列更新失败。"; }
    }

    public void RetainCurrentQueueTrack()
    {
        if (CurrentTrack is not { } track) return;
        Interlocked.Increment(ref _queueRequest);
        CloseLibraryQueue();
        ApplyExplicitQueue([track], 0);
        NotifyQueueChanged();
    }
}
