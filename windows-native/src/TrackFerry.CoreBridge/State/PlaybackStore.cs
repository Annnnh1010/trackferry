using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using TrackFerry.CoreBridge.Audio;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Lyrics;
using TrackFerry.CoreBridge.Models;

namespace TrackFerry.CoreBridge.State;

/// <summary>
/// TrackFerry 单一播放状态源（严格遵循规划 §4）。
/// - 全部窗口（主窗、全屏沉浸页、迷你窗、桌面歌词、独立队列副窗、SMTC、托盘）只订阅此仓库
/// - 乐观更新 + 校正：播放/暂停/切歌立即反馈；拖动进度条只改 PreviewPosition；
///   松手提交 Seek 后锁定预览位并等待底层确认，超过 300ms 未确认则按底层真实时钟回退，彻底防弹回
/// - 进度始终由底层播放时钟快照推算，绝不靠 UI 定时器累加漂移
/// - 本机、小爱音箱、电视统一抽象为 <see cref="OutputTarget"/>
/// </summary>
public sealed partial class PlaybackStore : ObservableObject, IDisposable
{
    public const int SeekConfirmationTimeoutMs = 300;

    private readonly IAudioEngine _audioEngine;
    private readonly Func<DateTimeOffset> _utcNowProvider;
    private readonly ObservableCollection<TrackItem> _queue = [];
    private readonly ClientPlaybackQueue? _clientQueue = ClientPlaybackQueue.Open();

    private IMusicRepository _repository;
    private NetworkRouteManager _routeManager;
    private ITrackFerryApiClient? _apiClient;

    private bool _isUserScrubbing;
    private double _scrubPreviewSeconds;
    private bool _hasPendingSeek;
    private double _pendingSeekTargetSeconds;
    private ulong _expectedSeekGeneration;
    private DateTimeOffset _pendingSeekStartedUtc;
    private Action<Action>? _uiDispatcher;
    private float _volumeBeforeMute = 0.85f;
    private bool _disposed;

    // 切换查看远端设备时保存本机视角状态，切回本机时无损恢复
    private TrackItem? _savedLocalTrack;
    private List<TrackItem>? _savedLocalQueue;
    private int _savedLocalQueueIndex = -1;
    private bool _savedLocalPlaying;
    private double _savedLocalDuration;
    private DateTimeOffset _remoteSnapshotSyncedUtc;
    private DateTimeOffset _remoteRefreshAskedUtc;
    // 刚让远端换歌（推歌、点队列里某首）：等它真换过来之前，读到的旧状态不往界面上放，免得先闪一下别的歌
    private string? _remoteExpectTitle;
    // 让远端切了上一首/下一首：歌名还是这首就说明还没换过来
    private string? _remoteLeavingTitle;
    // 与 _queue 一一对应的音箱队列格子（远端音箱时才有）：点列表里某首就让音箱跳过去，不重推整张列表
    private IReadOnlyList<RemoteQueuePick?>? _remotePicks;
    private DateTimeOffset _remoteExpectUntilUtc;
    private string? _lastRemoteError;
    private string? _remoteUnseekableTrackId;
    private const string UnseekableHint = "这首歌在音箱上不能拖进度：服务端拿到的音频格式不支持从中间开始放（MP3、FLAC、WAV 才能拖）";
    private double _remoteSnapshotBaseSeconds;
    private int _remoteRefreshBusy;
    private long _playRequestGeneration;
    private long _pendingHistory = -1;
    private bool _engineStopped;

    [ObservableProperty] private TrackItem? _currentTrack;
    [ObservableProperty] private bool _isPlaying;
    [ObservableProperty] private bool _isBuffering;
    /// <summary>正在换歌（本机装新歌、远端切歌或推歌还没响）：界面放过场动画。</summary>
    [ObservableProperty] private bool _isSwitchingTrack;
    [ObservableProperty] private double _positionSeconds;
    [ObservableProperty] private double _durationSeconds;
    [ObservableProperty] private double _bufferedSeconds;
    [ObservableProperty] private float _volume = 0.85f;
    [ObservableProperty] private bool _isMuted;
    [ObservableProperty] private PlaybackMode _playbackMode = PlaybackMode.Sequential;
    [ObservableProperty] private int _currentQueueIndex = -1;
    [ObservableProperty] private OutputTarget _activeOutputTarget;
    [ObservableProperty] private LyricDocument? _currentLyrics;
    [ObservableProperty] private int _activeLyricLineIndex = -1;
    [ObservableProperty] private double _activeLyricLineProgress;
    [ObservableProperty] private string _statusBanner = string.Empty;

    private volatile bool _homeAllowed = true;
    private CancellationTokenSource _remoteOperations = new();
    private PlaybackMode _savedMode;
    private float _savedVolume;
    private string? _savedPlaylistId;
    private double _savedPosition;
    private bool _savedEngineStopped;

    public async Task ResetAccountAsync()
    {
        SourceNames.Clear(); // 换了账号或服务器：上一家的服务器名称和角标不能留着
        SetHomeControlAllowed(false);
        Interlocked.Increment(ref _queueRequest);
        Interlocked.Increment(ref _playRequestGeneration);
        Interlocked.Increment(ref _lyricsLoadGeneration);
        var stop = _audioEngine.StopAsync();
        await RunOnUiAsync(() =>
        {
            _engineStopped = true;
            _savedLocalTrack = null;
            _savedLocalQueue = null;
            _savedPlaylistId = null;
            _savedLibraryQueue?.Dispose();
            _savedLibraryQueue = null;
            _savedLocalPlaying = false;
            _hasPendingSeek = _isUserScrubbing = false;
            CloseLibraryQueue();
            ApplyExplicitQueue([], -1);
            ActiveOutputTarget = new OutputTarget("local", "本机高解析输出 (WASAPI)", OutputTargetKind.LocalDesktop,
                "Windows 桌面端", true, true);
            ActiveRemoteSnapshot = null;
            ActivePlaylistId = null;
            CurrentTrack = null;
            CurrentLyrics = null;
            ActiveLyricLineIndex = -1;
            IsPlaying = IsBuffering = IsSwitchingTrack = false;
            PositionSeconds = BufferedSeconds = DurationSeconds = 0;
            StatusBanner = "";
            CurrentTrackChanged?.Invoke(this, null);
            PlaybackStateChanged?.Invoke(this, false);
            NotifyQueueChanged();
        });
        await stop;
    }

    public void SetHomeControlAllowed(bool allowed)
    {
        if (_homeAllowed == allowed) return;
        if (allowed)
        {
            _remoteOperations = new CancellationTokenSource();
            _homeAllowed = true;
            return;
        }
        _homeAllowed = false;
        _remoteOperations.Cancel();
    }

    public void ForceLocalExperience()
    {
        SetHomeControlAllowed(false);
        if (ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop) return;
        Interlocked.Increment(ref _queueRequest);
        Interlocked.Increment(ref _playRequestGeneration);
        Interlocked.Increment(ref _lyricsLoadGeneration);
        EndRemoteSwitch();
        _isUserScrubbing = _hasPendingSeek = IsBuffering = false;
        CurrentLyrics = null;
        ActiveLyricLineIndex = -1;
        ActiveLyricLineProgress = 0;
        _remotePicks = null;
        _savedLocalQueue ??= [];
        PlaybackMode = _savedMode;
        ActivePlaylistId = _savedPlaylistId;
        Volume = _savedVolume;
        _engineStopped = _savedEngineStopped || _savedLocalTrack is null;
        PositionSeconds = _savedPosition;
        _savedLocalPlaying = !_engineStopped && _audioEngine.ReadClockSnapshot().IsPlaying != 0;
        _ = SelectOutputTargetAsync(new OutputTarget("local", "本机高解析输出 (WASAPI)",
            OutputTargetKind.LocalDesktop, "Windows 桌面端", true, true));
        if (CurrentTrack is { } localTrack) ReloadLyricsFor(localTrack);
        StatusBanner = "";
    }

    partial void OnStatusBannerChanged(string value)
    {
        if (!string.IsNullOrEmpty(value) && value.Contains("失败"))
            TrackFerry.CoreBridge.Diagnostics.DiagLog.W("提示", value);
    }
    [ObservableProperty] private string? _activePlaylistId;
    private long _playlistSessionMs;
    private long _lastProgressMs;

    public ReadOnlyObservableCollection<TrackItem> Queue { get; }
    public IAudioEngine AudioEngine => _audioEngine;
    public IMusicRepository Repository => _repository;
    public NetworkRouteManager RouteManager => _routeManager;

    public bool IsUserScrubbing => _isUserScrubbing;
    public bool HasPendingSeek => _hasPendingSeek;
    public double DisplayedPositionSeconds =>
        _isUserScrubbing ? _scrubPreviewSeconds :
        _hasPendingSeek ? _pendingSeekTargetSeconds :
        PositionSeconds;

    public event EventHandler<TrackItem?>? CurrentTrackChanged;
    public event Action<TrackItem>? LocalPlaybackStarted;
    public event EventHandler<bool>? PlaybackStateChanged;

    public PlaybackStore(
        IAudioEngine audioEngine,
        IMusicRepository repository,
        NetworkRouteManager routeManager,
        ITrackFerryApiClient? apiClient = null,
        Func<DateTimeOffset>? utcNowProvider = null)
    {
        _audioEngine = audioEngine;
        _repository = repository;
        _routeManager = routeManager;
        _apiClient = apiClient;
        _utcNowProvider = utcNowProvider ?? (() => DateTimeOffset.UtcNow);

        Queue = new ReadOnlyObservableCollection<TrackItem>(_queue);
        _activeOutputTarget = new OutputTarget(
            "local-desktop", "本机桌面 (WASAPI)", OutputTargetKind.LocalDesktop,
            "Windows 11 高解析音频引擎", true, true);

        _audioEngine.SetVolume(_volume);
        _audioEngine.TrackEnded += OnAudioEngineTrackEnded;
        if (_apiClient is not null) _apiClient.LiveFlowReceived += OnLiveFlowReceived;
        CurrentTrackChanged += (_, track) => RefreshQuality(track);
    }

    public PlaybackStore(
        IAudioEngine audioEngine,
        IMusicRepository repository,
        NetworkRouteManager routeManager,
        Func<DateTimeOffset>? utcNowProvider)
        : this(audioEngine, repository, routeManager, null, utcNowProvider)
    {
    }

    public void SetUiDispatcher(Action<Action>? dispatcher)
    {
        _uiDispatcher = dispatcher;
    }

    private void RunOnUi(Action action)
    {
        var disp = _uiDispatcher;
        if (disp is null)
        {
            action();
            return;
        }
        disp(action);
    }

    public void SwitchRepository(IMusicRepository repository, NetworkRouteManager routeManager, ITrackFerryApiClient? apiClient = null)
    {
        if (!ReferenceEquals(_repository, repository))
        {
            Interlocked.Increment(ref _queueRequest);
            RunOnUi(() =>
            {
                if (_libraryQueue is not null) RetainCurrentQueueTrack();
                _savedLibraryQueue?.Dispose();
                _savedLibraryQueue = null;
            });
        }
        _repository = repository;
        _routeManager = routeManager;
        if (apiClient is not null && !ReferenceEquals(_apiClient, apiClient))
        {
            if (_apiClient is not null) _apiClient.LiveFlowReceived -= OnLiveFlowReceived;
            _apiClient = apiClient;
            _apiClient.LiveFlowReceived += OnLiveFlowReceived;
        }
    }

    private void OnLiveFlowReceived(object? sender, CommandFlowRecord rec)
    {
        if (ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop) return;
        if (!string.IsNullOrWhiteSpace(rec.DeviceId) &&
            !string.Equals(rec.DeviceId, ActiveOutputTarget.Id, StringComparison.OrdinalIgnoreCase))
        {
            return;
        }
        _ = RefreshActiveRemoteSnapshotAsync(CancellationToken.None);
    }

    /// <summary>
    /// 使用指定曲目列表替换播放队列并从指定索引开始播放。
    /// </summary>
    public async Task PlayQueueAsync(
        IReadOnlyList<TrackItem> tracks,
        int startIndex = 0,
        string? sourcePlaylistId = null,
        TimeSpan? startPosition = null,
        CancellationToken ct = default,
        bool ordered = false)
    {
        if (tracks.Count == 0) return;

        var requested = QueueRules.Start(tracks.Count, startIndex);
        var copy = tracks.Where(track => !track.IsMissing).ToList();
        if (copy.Count == 0)
        {
            StatusBanner = "列表中没有可播放的歌曲";
            return;
        }
        var safeIndex = tracks.Take(requested).Count(track => !track.IsMissing);
        if (safeIndex == copy.Count) safeIndex = 0;
        if (tracks[requested].IsMissing) startPosition = null;
        Interlocked.Increment(ref _queueRequest);
        await RunOnUiAsync(() =>
        {
            CloseLibraryQueue();
            ApplyExplicitQueue(copy, safeIndex);
            ActivePlaylistId = sourcePlaylistId;
            _playlistSessionMs = Math.Max(_lastProgressMs + 1, _utcNowProvider().ToUnixTimeMilliseconds());
            // 列表设了按顺序放一次：和网页、音箱一样换成顺序播放，放完就停
            if (ordered) PlaybackMode = PlaybackMode.Sequential;
            // 随机模式下开一张列表：点的这首先放，其余真打乱
            if (PlaybackMode == PlaybackMode.Shuffle && ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop) ArrangeLocal(shuffle: true);
            NotifyQueueChanged();
        }).ConfigureAwait(false);

        await PlayQueueIndexAsync(CurrentQueueIndex >= 0 ? CurrentQueueIndex : safeIndex, startPosition, ct).ConfigureAwait(false);
        if (copy.Count == 1 && sourcePlaylistId is null && ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop && _apiClient is { } api)
            _ = FollowSingleAsync(api, copy[0].Id, Volatile.Read(ref _queueRequest));
    }

    /// <summary>
    /// 同网页、手机、电视：单曲在本机开播后，一次跟上 ListRules.Follow 首服务端抽的随机歌，只跟这一次；之后按播放模式往下放。
    /// </summary>
    private async Task FollowSingleAsync(ITrackFerryApiClient api, string firstId, long request)
    {
        IReadOnlyList<TrackItem> more;
        try { more = await api.GetFollowTracksAsync().ConfigureAwait(false); }
        catch { return; }
        if (more.Count == 0) return;
        await RunOnUiAsync(() =>
        {
            if (Volatile.Read(ref _queueRequest) != request || _libraryQueue is not null || _queue.Count != 1 || _queue[0].Id != firstId) return;
            var seen = new HashSet<string> { firstId };
            foreach (var track in more.Take(ListRules.Follow))
            {
                if (!seen.Add(track.Id)) continue;
                _queue.Insert(_clientQueue?.Insert(track, next: false) ?? _queue.Count, track);
            }
            NotifyQueueChanged();
        }).ConfigureAwait(false);
    }

    /// <summary>
    /// 仅预载队列、首曲元数据与歌词，保持暂停就绪（不自动发声，用户点击播放或按空格时再起播）。
    /// </summary>
    public async Task PrepareQueueAsync(
        IReadOnlyList<TrackItem> tracks,
        int startIndex = 0,
        string? sourcePlaylistId = null,
        CancellationToken ct = default)
    {
        if (tracks.Count == 0) return;

        var copy = tracks.ToList();
        var safeIndex = QueueRules.Start(copy.Count, startIndex);
        var track = copy[safeIndex];
        var myGen = Interlocked.Increment(ref _playRequestGeneration);
        Interlocked.Increment(ref _queueRequest);

        await RunOnUiAsync(() =>
        {
            CloseLibraryQueue();
            ApplyExplicitQueue(copy, safeIndex);
            ActivePlaylistId = sourcePlaylistId;
            _playlistSessionMs = Math.Max(_lastProgressMs + 1, _utcNowProvider().ToUnixTimeMilliseconds());
            CurrentTrack = track;
            DurationSeconds = Math.Max(1.0, track.Duration.TotalSeconds);
            PositionSeconds = 0.0;
            BufferedSeconds = 0.0;
            IsBuffering = false;
            IsPlaying = false;
            _engineStopped = true;
            _hasPendingSeek = false;
            CurrentLyrics = null;
            ActiveLyricLineIndex = -1;
            ActiveLyricLineProgress = 0;

            CurrentTrackChanged?.Invoke(this, track);
            PlaybackStateChanged?.Invoke(this, false);
            NotifyQueueChanged();
        }).ConfigureAwait(false);

        LyricDocument? lyrics = null;
        try
        {
            lyrics = await _repository.GetLyricsAsync(track.Id, ct).ConfigureAwait(false);
        }
        catch { }

        if (myGen != Volatile.Read(ref _playRequestGeneration)) return;

        RunOnUi(() =>
        {
            if (myGen != Volatile.Read(ref _playRequestGeneration)) return;
            CurrentLyrics = lyrics;
            UpdateLyricTracking(TimeSpan.Zero);
        });
    }

    /// <summary>
    /// 将曲目插入当前播放项的下一位。
    /// </summary>
    public async Task<ApiActionResult> InsertAsync(TrackItem track, bool next, CancellationToken ct = default)
    {
        var target = ActiveOutputTarget;
        if (track.IsMissing) return new(false, "这首歌暂不可播");
        if (target.Kind == OutputTargetKind.LocalDesktop)
        {
            if (next) EnqueueNext(track);
            else EnqueueEnd(track);
            return new(true, next ? "已加入下一首" : "已放到队尾");
        }
        if (_apiClient is null) return new(false, "无法连接到播放设备");
        var result = await _apiClient.InsertRemoteAsync(target, track, next, ct).ConfigureAwait(false);
        if (result.Ok && target.Id == ActiveOutputTarget.Id) RefreshRemoteSoon(250);
        return result;
    }

    public async Task<ApiActionResult> RemoveAsync(int index, CancellationToken ct = default)
    {
        if (index < 0 || index >= _queue.Count) return new(false, "队列已更新");
        var target = ActiveOutputTarget;
        if (target.Kind == OutputTargetKind.LocalDesktop)
        {
            RemoveQueueItem(index);
            return new(true, "已移除");
        }
        if (_apiClient is null) return new(false, "无法连接到播放设备");
        ApiActionResult result;
        if (IsTvOrCast(target.Kind))
        {
            if (ActiveRemoteSnapshot is not { Revision.Length: > 0 } snapshot || index >= snapshot.Queue.Count)
                return new(false, "未取得电视队列，请刷新");
            result = await _apiClient.TvQueueCommandAsync(target.Id, "remove", index, snapshot.Revision, snapshot.Entry, ct);
        }
        else
        {
            if (_remotePicks is not { } picks || index >= picks.Count || picks[index] == null && index != CurrentQueueIndex)
                return new(false, "未取得音箱队列，请刷新");
            result = await _apiClient.RemoveSpeakerItemAsync(target.Id, picks[index], ct);
        }
        if (target.Id == ActiveOutputTarget.Id) await RefreshActiveRemoteSnapshotAsync(ct);
        return result;
    }

    public void EnqueueNext(TrackItem track)
    {
        if (_libraryQueue is not null)
        {
            var index = QueueRules.InsertAfter(_libraryCount, _libraryIndex);
            EditLibraryQueue(queue => queue.Insert(index, track), _libraryIndex);
            return;
        }
        var insertAt = _clientQueue?.Insert(track, next: true) ?? QueueRules.InsertAfter(_queue.Count, CurrentQueueIndex);
        _queue.Insert(insertAt, track);
        NotifyQueueChanged();
    }

    /// <summary>
    /// 追加到队列末尾。
    /// </summary>
    public void EnqueueEnd(TrackItem track)
    {
        if (_libraryQueue is not null)
        {
            EditLibraryQueue(queue => queue.Insert(_libraryCount, track), _libraryIndex);
            return;
        }
        _queue.Insert(_clientQueue?.Insert(track, next: false) ?? _queue.Count, track);
        NotifyQueueChanged();
    }

    /// <summary>
    /// 拖拽重排队列曲目，并保持 CurrentQueueIndex 精准指向当前曲目。
    /// </summary>
    public void MoveQueueItem(int oldIndex, int newIndex)
    {
        if (oldIndex < 0 || oldIndex >= _queue.Count || newIndex < 0 || newIndex >= _queue.Count || oldIndex == newIndex)
        {
            return;
        }

        if (_libraryQueue is not null)
        {
            var from = _libraryOffset + oldIndex;
            var to = _libraryOffset + newIndex;
            EditLibraryQueue(queue => queue.Move(from, to), QueueRules.Move(_libraryIndex, from, to));
            return;
        }
        var change = _clientQueue?.Move(oldIndex, newIndex);
        _queue.Move(oldIndex, change?.Position ?? newIndex);
        CurrentQueueIndex = change?.Current ?? QueueRules.Move(CurrentQueueIndex, oldIndex, newIndex);
        NotifyQueueChanged();
    }

    public void RemoveQueueItem(int index)
    {
        if (index < 0 || index >= _queue.Count) return;
        if (_libraryQueue is not null)
        {
            var absolute = _libraryOffset + index;
            EditLibraryQueue(queue => queue.Remove(absolute), QueueRules.Remove(_libraryCount, _libraryIndex, absolute));
            return;
        }
        CurrentQueueIndex = _clientQueue?.Remove(index).Current ?? QueueRules.Remove(_queue.Count, CurrentQueueIndex, index);
        _queue.RemoveAt(index);
        NotifyQueueChanged();
    }

    public async Task PlayQueueIndexAsync(int index, TimeSpan? startPosition = null, CancellationToken ct = default)
    {
        if (_libraryQueue is not null)
        {
            if (index >= 0 && index < _queue.Count)
                await PlayLibraryIndexAsync(_libraryOffset + index, startPosition, ct).ConfigureAwait(false);
            return;
        }

        // 音箱自己的队列：让它跳到那一格（随机、点歌、续播都还在），不把剩下的歌重推一遍
        var target = ActiveOutputTarget;
        if (IsTvOrCast(target.Kind) && _apiClient != null && ActiveRemoteSnapshot is { Revision.Length: > 0 } snapshot &&
            index >= 0 && index < snapshot.Queue.Count && index < _queue.Count && snapshot.Queue[index].Id == _queue[index].Id)
        {
            var result = await _apiClient.TvQueueCommandAsync(target.Id, "jump", index, snapshot.Revision, snapshot.Entry, ct);
            if (!result.Ok) RunOnUi(() => StatusBanner = result.Message);
            RefreshRemoteSoon(250);
            return;
        }
        if (target.Kind != OutputTargetKind.LocalDesktop && !IsTvOrCast(target.Kind) && _apiClient is not null &&
            _remotePicks is { } picks && index >= 0 && index < picks.Count && index < _queue.Count && picks[index] is { } pick)
        {
            ExpectRemoteTitle(_queue[index].Title);
            ApiActionResult jumped;
            try { jumped = await _apiClient.JumpSpeakerQueueAsync(target.Id, pick, ct).ConfigureAwait(false); }
            catch (Exception ex) when (ex is not OperationCanceledException) { jumped = new ApiActionResult(false, ex.Message); }
            if (!jumped.Ok)
            {
                EndRemoteSwitch();
                TrackFerry.CoreBridge.Diagnostics.DiagLog.W("控制", $"跳到队列里的歌 → {target.Name} 没照做：{jumped.Message}");
                RunOnUi(() => StatusBanner = $"「{target.Name}」没照做：{jumped.Message}");
            }
            RefreshRemoteSoon(800);
            return;
        }

        TrackItem? track = null;
        IReadOnlyList<TrackItem>? queueSnapshot = null;
        await RunOnUiAsync(() =>
        {
            var selected = _clientQueue?.Select(index) ?? QueueRules.Select(_queue.Count, index);
            if (selected < 0) return;
            track = _queue[selected];
            if (ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop) queueSnapshot = _queue.ToList();
            CurrentQueueIndex = selected;
            NotifyQueueChanged();
        }).ConfigureAwait(false);
        if (track is not null) await PlayResolvedTrackAsync(track, queueSnapshot, index, startPosition, ct).ConfigureAwait(false);
    }

    private async Task PlayResolvedTrackAsync(
        TrackItem track, IReadOnlyList<TrackItem>? queueSnapshot, int index,
        TimeSpan? startPosition, CancellationToken ct)
    {
        var myGen = Interlocked.Increment(ref _playRequestGeneration);
        await RunOnUiAsync(() =>
        {
            if (myGen != Volatile.Read(ref _playRequestGeneration)) return;
            // 乐观更新界面状态（全部在 UI 线程安全执行）
            CurrentTrack = track;
            DurationSeconds = Math.Max(1.0, track.Duration.TotalSeconds);
            PositionSeconds = startPosition?.TotalSeconds ?? 0.0;
            BufferedSeconds = 0.0;
            IsBuffering = true;
            IsSwitchingTrack = true;
            IsPlaying = true;
            _engineStopped = false;
            _hasPendingSeek = false;
            CurrentLyrics = null;
            ActiveLyricLineIndex = -1;
            ActiveLyricLineProgress = 0;

            CurrentTrackChanged?.Invoke(this, track);
            PlaybackStateChanged?.Invoke(this, true);
        }).ConfigureAwait(false);
        if (myGen != Volatile.Read(ref _playRequestGeneration)) return;

        // 并发拉取流地址与逐字歌词
        var quality = _routeManager.ResolveEffectiveQuality();
        var streamTask = _repository.ResolveStreamUriAsync(track, quality, ct);
        var lyricsTask = _repository.GetLyricsAsync(track.Id, ct);

        string streamUri;
        try
        {
            streamUri = await streamTask.ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is not OperationCanceledException)
        {
            TrackFerry.CoreBridge.Diagnostics.DiagLog.E("播放", $"「{track.Title}」取播放地址失败", ex);
            RunOnUi(() => IsSwitchingTrack = false);
            throw;
        }
        if (myGen != Volatile.Read(ref _playRequestGeneration)) return;

        var target = ActiveOutputTarget;
        TrackFerry.CoreBridge.Diagnostics.DiagLog.I("播放", $"「{track.Title}」→ {target.Name}");
        if (target.Kind == OutputTargetKind.LocalDesktop)
        {
            try
            {
                await _audioEngine.LoadTrackAsync(track, streamUri, gaplessPreload: false, ct).ConfigureAwait(false);
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                TrackFerry.CoreBridge.Diagnostics.DiagLog.E("播放", $"「{track.Title}」加载音频失败", ex);
                RunOnUi(() => IsSwitchingTrack = false);
                throw;
            }
            if (myGen != Volatile.Read(ref _playRequestGeneration)) return;
            if (startPosition is { TotalSeconds: > 0.1 } pos)
            {
                await _audioEngine.SeekAsync(pos, ct).ConfigureAwait(false);
                if (myGen != Volatile.Read(ref _playRequestGeneration)) return;
            }
            await _audioEngine.PlayAsync(ct).ConfigureAwait(false);
            if (myGen != Volatile.Read(ref _playRequestGeneration)) return;
            Interlocked.Exchange(ref _pendingHistory, myGen);
        }
        else
        {
            ExpectRemoteTitle(track.Title);
            var pushed = await _repository.HandoffToRemoteAsync(
                target.Kind,
                target.Id,
                queueSnapshot ?? new[] { track },
                queueSnapshot is null ? 0 : index,
                startPosition ?? TimeSpan.Zero,
                MapModeToApi(PlaybackMode),
                null,
                ActivePlaylistId,
                ct).ConfigureAwait(false);
            if (myGen != Volatile.Read(ref _playRequestGeneration)) return;
            AfterRemotePush(target, pushed, track.Title, startPosition?.TotalSeconds ?? 0);
        }

        LyricDocument? lyrics = null;
        try
        {
            lyrics = await lyricsTask.ConfigureAwait(false);
        }
        catch (Exception ex)
        {
            TrackFerry.CoreBridge.Diagnostics.DiagLog.W("歌词", $"「{track.Title}」歌词加载失败", ex);
            lyrics = new LyricDocument(track.Id, true, false, 0, Array.Empty<LyricLine>());
        }

        if (myGen != Volatile.Read(ref _playRequestGeneration)) return;

        RunOnUi(() =>
        {
            if (myGen != Volatile.Read(ref _playRequestGeneration)) return;
            IsBuffering = false;
            if (ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop || _remoteExpectTitle is null) IsSwitchingTrack = false;
            CurrentLyrics = lyrics;
            UpdateLyricTracking(TimeSpan.FromSeconds(DisplayedPositionSeconds));
        });

        _ = ReportProgressAsync(force: true);
    }

    private async Task ReportProgressAsync(bool force = false, bool finished = false)
    {
        if (_disposed || ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop ||
            string.IsNullOrWhiteSpace(ActivePlaylistId) || CurrentTrack is null || _playlistSessionMs <= 0) return;
        var now = _utcNowProvider().ToUnixTimeMilliseconds();
        if (!force && (!IsPlaying || now - _lastProgressMs < 10000)) return;
        var sampled = Math.Max(Math.Max(_lastProgressMs + 1, _playlistSessionMs), now);
        _lastProgressMs = sampled;
        try
        {
            await _repository.ReportPlaylistProgressAsync(ActivePlaylistId, CurrentTrack.Id,
                TimeSpan.FromSeconds(Math.Max(0, PositionSeconds)), _playlistSessionMs, sampled, finished).ConfigureAwait(false);
        }
        catch (Exception error)
        {
            TrackFerry.CoreBridge.Diagnostics.DiagLog.W("进度", "歌单进度上报失败", error);
        }
    }

    /// <summary>
    /// 乐观切换播放/暂停，底层异常时自动回滚校正。
    /// </summary>
    private static bool IsTvOrCast(OutputTargetKind kind) =>
        kind is OutputTargetKind.AndroidTv or OutputTargetKind.DlnaRenderer;

    public RemotePlaybackSnapshotModel? ActiveRemoteSnapshot { get; private set; }

    public async Task StopAsync(CancellationToken ct = default)
    {
        _ = ReportProgressAsync(force: true);
        Interlocked.Increment(ref _queueRequest);
        Interlocked.Increment(ref _playRequestGeneration);
        _engineStopped = true;
        RunOnUi(() =>
        {
            IsPlaying = false;
            PositionSeconds = 0;
            OnPropertyChanged(nameof(DisplayedPositionSeconds));
            PlaybackStateChanged?.Invoke(this, false);
        });
        try
        {
            if (ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop)
            {
                await _audioEngine.StopAsync(ct).ConfigureAwait(false);
            }
            else if (_apiClient is not null)
            {
                if (IsTvOrCast(ActiveOutputTarget.Kind))
                    await _apiClient.SendTvCommandAsync(ActiveOutputTarget.Id, "stop", null, null, ct).ConfigureAwait(false);
                else
                    await _apiClient.SendSpeakerControlAsync(ActiveOutputTarget.Id, "stop", null, ct).ConfigureAwait(false);
            }
        }
        catch { }
    }

    public async Task TogglePlayPauseAsync(CancellationToken ct = default)
    {
        if (CurrentTrack is null)
        {
            if (_libraryQueue is not null && _libraryCount > 0)
                await PlayLibraryIndexAsync(0, null, ct).ConfigureAwait(false);
            else if (_queue.Count > 0)
            {
                await PlayQueueIndexAsync(0, null, ct).ConfigureAwait(false);
            }
            return;
        }

        var targetState = !IsPlaying;
        var resumePos = PositionSeconds;
        var needReload = targetState && ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop &&
                         (_engineStopped || _audioEngine.ReadClockSnapshot().DurationSeconds <= 0.1);
        if (needReload && QueueTotalCount > 0)
        {
            await ReloadCurrentAsync(resumePos, ct).ConfigureAwait(false);
            return;
        }

        RunOnUi(() =>
        {
            IsPlaying = targetState;
            PlaybackStateChanged?.Invoke(this, targetState);
        });

        try
        {
            if (ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop)
            {
                if (targetState)
                {
                    await _audioEngine.PlayAsync(ct).ConfigureAwait(false);
                    var afterSnap = _audioEngine.ReadClockSnapshot();
                    if (afterSnap.IsPlaying == 0 && QueueTotalCount > 0)
                    {
                        await ReloadCurrentAsync(resumePos, ct).ConfigureAwait(false);
                    }
                }
                else
                {
                    await _audioEngine.PauseAsync(ct).ConfigureAwait(false);
                    _ = ReportProgressAsync(force: true);
                }
            }
            else if (_apiClient is not null)
            {
                if (!await SendRemoteAsync(targetState ? "play" : "pause", null, ct).ConfigureAwait(false))
                {
                    RunOnUi(() =>
                    {
                        IsPlaying = !targetState;
                        PlaybackStateChanged?.Invoke(this, IsPlaying);
                    });
                }
                else if (targetState)
                {
                    // 从暂停处接着走，进度不要把暂停那段也算进去
                    _remoteSnapshotBaseSeconds = PositionSeconds;
                    _remoteSnapshotSyncedUtc = _utcNowProvider();
                }
            }
        }
        catch (Exception ex)
        {
            TrackFerry.CoreBridge.Diagnostics.DiagLog.E("控制", $"{(targetState ? "播放" : "暂停")} → {ActiveOutputTarget.Name}", ex);
            if (ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop)
            {
                var snap = _audioEngine.ReadClockSnapshot();
                RunOnUi(() =>
                {
                    IsPlaying = snap.IsPlaying != 0;
                    PlaybackStateChanged?.Invoke(this, IsPlaying);
                });
            }
        }
    }

    private Task ReloadCurrentAsync(double resumePos, CancellationToken ct)
    {
        TimeSpan? position = resumePos > 0.2 && resumePos < DurationSeconds - 1.0 ? TimeSpan.FromSeconds(resumePos) : null;
        return _libraryQueue is null
            ? PlayQueueIndexAsync(Math.Clamp(CurrentQueueIndex, 0, _queue.Count - 1), position, ct)
            : PlayLibraryIndexAsync(Math.Clamp(_libraryIndex, 0, _libraryCount - 1), position, ct);
    }

    public async Task NextAsync(CancellationToken ct = default, bool isManual = true)
    {
        if (ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop && _apiClient is not null)
        {
            BeginRemoteSkip();
            if (!await SendRemoteAsync("next", null, ct).ConfigureAwait(false)) EndRemoteSwitch();
            return;
        }

        if (QueueTotalCount == 0) return;
        int nextIndex;
        if (_libraryQueue is null && _clientQueue is not null)
        {
            var change = _clientQueue.Navigate(PlaybackMode, previous: false, isManual);
            ApplyOrder(change);
            nextIndex = change.Position;
        }
        else if (_libraryQueue is not null && PlaybackMode == PlaybackMode.Shuffle && _libraryIndex >= _libraryCount - 1 && _libraryCount > 2)
        {
            // 随机放到底：整张再打乱一遍，当前这首排第一，接着放第二首（同网页、音箱）
            ArrangeLocal(shuffle: true);
            nextIndex = 1;
        }
        else nextIndex = QueueRules.Next(QueueTotalCount, _libraryQueue is null ? CurrentQueueIndex : _libraryIndex,
                PlaybackMode, isManual, _shuffleSeed);
        if (nextIndex < 0)
        {
            if (!isManual)
            {
                _ = ReportProgressAsync(force: true, finished: true);
                _playlistSessionMs = 0;
            }
            await StopAsync(ct).ConfigureAwait(false);
        }
        else if (_libraryQueue is not null)
            await PlayLibraryIndexAsync(nextIndex, null, ct, 1,
                PlaybackMode is PlaybackMode.RepeatAll or PlaybackMode.Shuffle).ConfigureAwait(false);
        else await PlayQueueIndexAsync(nextIndex, null, ct).ConfigureAwait(false);
    }

    public async Task PreviousAsync(CancellationToken ct = default)
    {
        if (ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop && _apiClient is not null)
        {
            BeginRemoteSkip();
            if (!await SendRemoteAsync("previous", null, ct).ConfigureAwait(false)) EndRemoteSwitch();
            return;
        }

        if (QueueTotalCount == 0) return;

        if (DisplayedPositionSeconds > (_homeAllowed ? 5.0 : 4.0))
        {
            await CommitSeekAsync(TimeSpan.Zero, ct).ConfigureAwait(false);
            return;
        }

        var prevIndex = _libraryQueue is null && _clientQueue is not null
            ? _clientQueue.Navigate(PlaybackMode, previous: true, isManual: true).Position
            : QueueRules.Previous(QueueTotalCount, _libraryQueue is null ? CurrentQueueIndex : _libraryIndex);
        if (_libraryQueue is not null) await PlayLibraryIndexAsync(prevIndex, null, ct, -1, true).ConfigureAwait(false);
        else await PlayQueueIndexAsync(prevIndex, null, ct).ConfigureAwait(false);
    }

    /// <summary>
    /// 给当前远端输出（音箱 / 电视）发一个操作；没照做就记诊断日志、提示原因，并很快重读一次真实状态。
    /// </summary>
    private async Task<bool> SendRemoteAsync(string action, long? positionMs, CancellationToken ct)
    {
        var target = ActiveOutputTarget;
        if (_apiClient is null || target.Kind == OutputTargetKind.LocalDesktop) return false;
        ApiActionResult result;
        try
        {
            result = IsTvOrCast(target.Kind)
                ? await _apiClient.SendTvCommandAsync(target.Id, action, null, positionMs, ct).ConfigureAwait(false)
                : await _apiClient.SendSpeakerControlAsync(target.Id, action, null, ct, positionMs).ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is not OperationCanceledException)
        {
            result = new ApiActionResult(false, ex.Message);
        }
        _lastRemoteError = result.Ok ? null : result.Message;
        if (!result.Ok)
        {
            TrackFerry.CoreBridge.Diagnostics.DiagLog.W("控制", $"{action} → {target.Name} 没照做：{result.Message}");
            var why = string.IsNullOrWhiteSpace(result.Message) ? "没有响应" : result.Message;
            RunOnUi(() => StatusBanner = $"「{target.Name}」没照做：{why}");
        }
        RefreshRemoteSoon();
        return result.Ok;
    }

    /// <summary>远端刚收到操作：稍等它动起来再读一次状态，进度、歌名、播放状态跟上。</summary>
    private void RefreshRemoteSoon(int delayMs = 1500)
    {
        _ = Task.Run(async () =>
        {
            await Task.Delay(delayMs).ConfigureAwait(false);
            await RefreshActiveRemoteSnapshotAsync(CancellationToken.None).ConfigureAwait(false);
        });
    }

    public void CyclePlaybackMode()
    {
        PlaybackMode = QueueRules.Cycle(PlaybackMode);
        // 同网页：换到单曲循环不动顺序；换到随机把列表真打乱，换回顺序或循环排回原样
        if (ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop && PlaybackMode != PlaybackMode.RepeatOne)
            ArrangeLocal(PlaybackMode == PlaybackMode.Shuffle);
    }

    /// <summary>把本机队列按随机打乱或排回原顺序，「接下来」看到的就是真正要放的顺序。</summary>
    private void ArrangeLocal(bool shuffle)
    {
        if (_libraryQueue is { } library)
        {
            try
            {
                Interlocked.Increment(ref _queueRequest);
                _libraryIndex = library.Arrange(_libraryIndex, shuffle);
                ApplyLibraryPage(library.Read(Math.Max(0, _libraryIndex) / QueuePageSize * QueuePageSize, QueuePageSize));
            }
            catch (IOException) { StatusBanner = "曲库播放队列更新失败。"; }
            catch (InvalidDataException) { StatusBanner = "曲库播放队列更新失败。"; }
        }
        else if (_clientQueue is not null) ApplyOrder(_clientQueue.Arrange(shuffle));
    }

    private void ApplyOrder(ClientPlaybackQueue.Change change)
    {
        if (change.Order.Length == 0 || change.Order.Length != _queue.Count) return;
        var moved = change.Order.Select(at => _queue[at]).ToList();
        _queue.Clear();
        foreach (var track in moved) _queue.Add(track);
        CurrentQueueIndex = change.Current;
        NotifyQueueChanged();
    }

    /// <summary>
    /// 用户按下进度条开始拖动：仅更新预览位置，不影响底层时钟。
    /// </summary>
    public void BeginScrub(double previewSeconds)
    {
        _isUserScrubbing = true;
        _scrubPreviewSeconds = Math.Clamp(previewSeconds, 0, Math.Max(0, DurationSeconds));
        OnPropertyChanged(nameof(DisplayedPositionSeconds));
    }

    /// <summary>
    /// 拖动过程中更新预览位置。
    /// </summary>
    public void UpdateScrub(double previewSeconds)
    {
        if (!_isUserScrubbing) return;
        _scrubPreviewSeconds = Math.Clamp(previewSeconds, 0, Math.Max(0, DurationSeconds));
        OnPropertyChanged(nameof(DisplayedPositionSeconds));
    }

    /// <summary>
    /// 放弃这次拖动（拖到一半换了歌），显示回到真实进度。
    /// </summary>
    public void CancelScrub()
    {
        if (!_isUserScrubbing) return;
        _isUserScrubbing = false;
        OnPropertyChanged(nameof(DisplayedPositionSeconds));
    }

    /// <summary>
    /// 松手提交 Seek：立即乐观锁定目标位置并记录 300ms 确认窗口，防止进度条弹回再跳走。
    /// </summary>
    public async Task CommitSeekAsync(TimeSpan target, CancellationToken ct = default)
    {
        var clampedSec = Math.Clamp(target.TotalSeconds, 0, Math.Max(0, DurationSeconds));
        _isUserScrubbing = false;
        _hasPendingSeek = true;
        _pendingSeekTargetSeconds = clampedSec;
        _pendingSeekStartedUtc = _utcNowProvider();
        _expectedSeekGeneration = _audioEngine.ReadClockSnapshot().SeekGeneration + 1;

        PositionSeconds = clampedSec;
        OnPropertyChanged(nameof(DisplayedPositionSeconds));
        UpdateLyricTracking(TimeSpan.FromSeconds(clampedSec));

        try
        {
            if (ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop && _apiClient is not null)
            {
                // 音箱和电视都能拖：服务端从那个位置重新放（小爱是重推这首）；做不到时回到它真实的位置
                var before = _remoteSnapshotBaseSeconds + Math.Max(0, (_utcNowProvider() - _remoteSnapshotSyncedUtc).TotalSeconds);
                var seekTrack = CurrentTrack?.Id;
                bool sought;
                if (seekTrack is not null && seekTrack == _remoteUnseekableTrackId)
                {
                    // 已经知道这首拖不了：不再白发请求，直接说明
                    sought = false;
                    RunOnUi(() => StatusBanner = UnseekableHint);
                }
                else
                {
                    sought = await SendRemoteAsync("seek", (long)(clampedSec * 1000), ct).ConfigureAwait(false);
                    if (!sought && _lastRemoteError?.Contains("不能拖动") == true)
                    {
                        _remoteUnseekableTrackId = seekTrack;
                        RunOnUi(() => StatusBanner = UnseekableHint);
                    }
                }
                if (sought)
                {
                    _remoteSnapshotBaseSeconds = clampedSec;
                    _remoteSnapshotSyncedUtc = _utcNowProvider();
                }
                else
                {
                    var back = Math.Clamp(before, 0, Math.Max(0, DurationSeconds));
                    RunOnUi(() =>
                    {
                        PositionSeconds = back;
                        UpdateLyricTracking(TimeSpan.FromSeconds(back));
                    });
                }
                _hasPendingSeek = false;
                RunOnUi(() => OnPropertyChanged(nameof(DisplayedPositionSeconds)));
                return;
            }

            var confirmedGen = await _audioEngine.SeekAsync(TimeSpan.FromSeconds(clampedSec), ct).ConfigureAwait(false);
            if (_hasPendingSeek && confirmedGen >= _expectedSeekGeneration)
            {
                RunOnUi(() =>
                {
                    _hasPendingSeek = false;
                    PositionSeconds = clampedSec;
                    OnPropertyChanged(nameof(DisplayedPositionSeconds));
                });
            }
        }
        catch
        {
            // 若底层拒绝 Seek，由下一次时钟同步或立即校正回退
            RunOnUi(SyncFromClock);
        }
    }

    public void SetVolume(float linearVolume)
    {
        var clamped = Math.Clamp(linearVolume, 0f, 1f);
        Volume = clamped;
        IsMuted = clamped <= 0.0001f;
        if (!IsMuted) _volumeBeforeMute = clamped;
        if (ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop)
        {
            _audioEngine.SetVolume(clamped);
        }
        else if (_apiClient is not null)
        {
            var volPct = (int)Math.Round(clamped * 100);
            if (IsTvOrCast(ActiveOutputTarget.Kind))
                _ = _apiClient.SendTvCommandAsync(ActiveOutputTarget.Id, "volume", volPct);
            else
                _ = _apiClient.SendSpeakerControlAsync(ActiveOutputTarget.Id, "volume", volPct);
        }
    }

    public void ToggleMute()
    {
        if (IsMuted)
        {
            SetVolume(Math.Max(0.15f, _volumeBeforeMute));
        }
        else
        {
            _volumeBeforeMute = Volume > 0.01f ? Volume : 0.5f;
            SetVolume(0f);
        }
    }

    /// <summary>
    /// 仅切换当前查看/操控的设备视角，严禁擅自暂停本机或推送歌曲。
    /// </summary>
    public Task SwitchOutputTargetAsync(OutputTarget target, CancellationToken ct = default)
        => SelectOutputTargetAsync(target, ct);

    public async Task SelectOutputTargetAsync(OutputTarget target, CancellationToken ct = default)
    {
        if (!_homeAllowed && target.Kind != OutputTargetKind.LocalDesktop) return;
        var wasLocal = ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop;
        if (wasLocal && target.Kind != OutputTargetKind.LocalDesktop)
        {
            _savedMode = PlaybackMode;
            _savedVolume = Volume;
            _savedPlaylistId = ActivePlaylistId;
            _savedPosition = DisplayedPositionSeconds;
            _savedEngineStopped = _engineStopped;
            _savedLocalTrack = CurrentTrack;
            _savedLocalQueue = _queue.ToList();
            _savedLocalQueueIndex = CurrentQueueIndex;
            _savedLocalPlaying = IsPlaying;
            _savedLocalDuration = DurationSeconds;
            _savedLibraryQueue?.Dispose();
            _savedLibraryQueue = _libraryQueue;
            _savedLibraryOffset = _libraryOffset;
            _savedLibraryIndex = _libraryIndex;
            _savedLibraryCount = _libraryCount;
            _savedShuffleSeed = _shuffleSeed;
            _libraryQueue = null;
            CloseLibraryQueue();
            Interlocked.Increment(ref _queueRequest);
        }

        ActiveOutputTarget = target;
        if (target.Kind == OutputTargetKind.LocalDesktop)
        {
            ActiveRemoteSnapshot = null;
            RemoteQueueWanted = ListRules.Page;
            if (!wasLocal && _savedLocalQueue is not null)
            {
                CloseLibraryQueue();
                _libraryQueue = _savedLibraryQueue;
                _savedLibraryQueue = null;
                _libraryCount = _savedLibraryCount;
                _libraryOffset = _savedLibraryOffset;
                _libraryIndex = _savedLibraryIndex;
                _shuffleSeed = _savedShuffleSeed;
                if (!_homeAllowed && _savedLocalQueue.Count == 0) _savedLocalQueueIndex = -1;
                if (_libraryQueue is null) ApplyExplicitQueue(_savedLocalQueue, _savedLocalQueueIndex);
                else ApplyLibraryPage(new(_libraryCount, _libraryOffset, _savedLocalQueue));
                CurrentTrack = _savedLocalTrack;
                IsPlaying = _savedLocalPlaying;
                DurationSeconds = _savedLocalDuration;
                CurrentTrackChanged?.Invoke(this, CurrentTrack);
                PlaybackStateChanged?.Invoke(this, IsPlaying);
                NotifyQueueChanged();
            }
            StatusBanner = "已切回本机桌面视角";
            SyncFromClock();
            return;
        }

        StatusBanner = $"正在查看「{target.Name}」（未推歌）";
        // 先清掉上一台设备的歌、进度和列表，读到这台的真实状态再显示；不然页面一直停在上一台
        EndRemoteSwitch();
        ShowRemoteIdle(target);
        await RefreshActiveRemoteSnapshotAsync(ct).ConfigureAwait(false);
    }

    private int _lyricsLoadGeneration;

    /// <summary>在 UI 线程调用：清掉旧歌词，后台拉这首的歌词，拉回来时还是这首才用。</summary>
    private void ReloadLyricsFor(TrackItem track)
    {
        var gen = Interlocked.Increment(ref _lyricsLoadGeneration);
        CurrentLyrics = null;
        ActiveLyricLineIndex = -1;
        ActiveLyricLineProgress = 0;
        if (track.Id.StartsWith("remote:", StringComparison.Ordinal)) return;
        _ = Task.Run(async () =>
        {
            LyricDocument? lyrics = null;
            try { lyrics = await _repository.GetLyricsAsync(track.Id, CancellationToken.None).ConfigureAwait(false); }
            catch { }
            RunOnUi(() =>
            {
                if (gen != Volatile.Read(ref _lyricsLoadGeneration) || CurrentTrack?.Id != track.Id) return;
                CurrentLyrics = lyrics;
                UpdateLyricTracking(TimeSpan.FromSeconds(DisplayedPositionSeconds));
            });
        });
    }

    /// <summary>在 UI 线程调用：远端设备没在放。歌、进度、歌词、列表都清掉，显示成「没在放」。</summary>
    private void ShowRemoteIdle(OutputTarget target)
    {
        _remotePicks = null;
        var idleId = $"remote:{target.Id}:idle";
        IsPlaying = false;
        PlaybackStateChanged?.Invoke(this, false);
        PositionSeconds = 0;
        BufferedSeconds = 0;
        IsBuffering = false;
        _hasPendingSeek = false;
        _remoteSnapshotBaseSeconds = 0;
        _remoteSnapshotSyncedUtc = _utcNowProvider();
        OnPropertyChanged(nameof(DisplayedPositionSeconds));
        if (_queue.Count > 0 || _libraryQueue is not null)
        {
            CloseLibraryQueue();
            ApplyExplicitQueue(Array.Empty<TrackItem>(), -1);
            NotifyQueueChanged();
        }
        if (CurrentTrack?.Id == idleId) return;
        Interlocked.Increment(ref _lyricsLoadGeneration);
        CurrentLyrics = null;
        ActiveLyricLineIndex = -1;
        ActiveLyricLineProgress = 0;
        DurationSeconds = 1;
        CurrentTrack = new TrackItem(idleId, "没在放", "remote", target.Name, "remote", target.Name,
            TimeSpan.Zero, "", 0, 0, 0, null, 0, 0, false, false, false, "远端", "");
        CurrentTrackChanged?.Invoke(this, CurrentTrack);
    }

    /// <summary>让远端换成这首了：读到它真的换过来（或等太久）之前，旧状态不往界面上放。</summary>
    private void ExpectRemoteTitle(string title)
    {
        _remoteLeavingTitle = null;
        _remoteExpectTitle = string.IsNullOrWhiteSpace(title) ? null : title;
        _remoteExpectUntilUtc = _utcNowProvider().AddSeconds(25);
        RunOnUi(() => IsSwitchingTrack = true);
    }

    /// <summary>让远端切上一首/下一首：歌名变了才算换过来，这之前放过场。</summary>
    private void BeginRemoteSkip()
    {
        _remoteExpectTitle = null;
        _remoteLeavingTitle = CurrentTrack?.Title;
        _remoteExpectUntilUtc = _utcNowProvider().AddSeconds(15);
        RunOnUi(() => IsSwitchingTrack = true);
    }

    private void EndRemoteSwitch()
    {
        _remoteExpectTitle = null;
        _remoteLeavingTitle = null;
        RunOnUi(() => IsSwitchingTrack = false);
    }

    public async Task RefreshActiveRemoteSnapshotAsync(CancellationToken ct = default)
    {
        var target = ActiveOutputTarget;
        if (!_homeAllowed || target.Kind == OutputTargetKind.LocalDesktop || _apiClient is null) return;
        using var operation = CancellationTokenSource.CreateLinkedTokenSource(ct, _remoteOperations.Token);
        ct = operation.Token;
        if (Interlocked.Exchange(ref _remoteRefreshBusy, 1) == 1) return;
        try
        {
            var snap = await _apiClient.GetRemotePlaybackSnapshotAsync(target.Kind, target.Id, RemoteQueueWanted, ct).ConfigureAwait(false);
            if (ActiveOutputTarget.Id != target.Id || ActiveOutputTarget.Kind != target.Kind) return;

            // S1：通过 UI 线程派发器统一更新 ObservableCollection 与 ObservableProperty，杜绝 WinUI 3 RPC_E_WRONG_THREAD 崩溃
            RunOnUi(() =>
            {
                if (ct.IsCancellationRequested || ActiveOutputTarget.Id != target.Id || ActiveOutputTarget.Kind != target.Kind) return;
                if (snap is null) return; // 读失败：保留现在显示的，下一轮再读
                var waitingFor = _utcNowProvider() < _remoteExpectUntilUtc && (
                    _remoteExpectTitle is { } expect && !string.Equals(snap.Title, expect, StringComparison.OrdinalIgnoreCase) ||
                    _remoteLeavingTitle is { } leaving && (string.IsNullOrWhiteSpace(snap.Title) || string.Equals(snap.Title, leaving, StringComparison.OrdinalIgnoreCase)));
                if (waitingFor)
                {
                    // 还没换过来：旧状态不往界面上放，过场动画接着放，很快再读
                    Volume = Math.Clamp(snap.Volume / 100f, 0f, 1f);
                    RefreshRemoteSoon(800);
                    return;
                }
                EndRemoteSwitch();
                ActiveRemoteSnapshot = snap;
                if (!snap.Active)
                {
                    Volume = Math.Clamp(snap.Volume / 100f, 0f, 1f);
                    ShowRemoteIdle(target);
                    StatusBanner = $"正在查看「{target.Name}」· 当前空闲";
                    return;
                }
                var prevTrackId = CurrentTrack?.Id;
                // 读状态前一直在按本地时钟往前推的位置；读回来的位置是服务端几秒前算的，比它落后一点是正常的
                var wasRunning = IsPlaying && _remoteSnapshotSyncedUtc != default;
                var ours = _remoteSnapshotBaseSeconds + Math.Max(0, (_utcNowProvider() - _remoteSnapshotSyncedUtc).TotalSeconds);
                var sameSong = !string.IsNullOrWhiteSpace(snap.Title) && CurrentTrack is { } was
                    && string.Equals(was.Title, snap.Title, StringComparison.OrdinalIgnoreCase);

                Volume = Math.Clamp(snap.Volume / 100f, 0f, 1f);
                IsPlaying = snap.IsPlaying;
                PlaybackStateChanged?.Invoke(this, snap.IsPlaying);

                var durSec = snap.DurationMs > 0 ? snap.DurationMs / 1000.0 : 0;
                if (durSec > 0) DurationSeconds = durSec;
                if (snap.PositionMs >= 0)
                {
                    var posSec = snap.PositionMs / 1000.0;
                    // 同一首、一直在放、只差几秒：沿用本地推算的位置，不往回拉——往回拉一次进度条就像停住几秒
                    if (wasRunning && snap.IsPlaying && sameSong && !_hasPendingSeek && Math.Abs(ours - posSec) < 8)
                        posSec = ours;
                    PositionSeconds = posSec;
                    _remoteSnapshotBaseSeconds = posSec;
                }
                else
                {
                    // 这次读不到进度：从刚才算出来的位置接着走，不跳回 0
                    _remoteSnapshotBaseSeconds = PositionSeconds;
                }
                _remoteSnapshotSyncedUtc = _utcNowProvider();
                OnPropertyChanged(nameof(DisplayedPositionSeconds));

                var matchIdx = snap.CurrentIndex >= 0 && snap.CurrentIndex < snap.Queue.Count
                    ? snap.CurrentIndex
                    : snap.Queue.ToList().FindIndex(t =>
                        !string.IsNullOrWhiteSpace(snap.Title) &&
                        string.Equals(t.Title, snap.Title, StringComparison.OrdinalIgnoreCase));
                // 队列里找不到正在放的歌（/queue 只给接下来的歌）：不拿第一首冒充，下面按歌名显示
                if (snap.Queue.Count > 0 && (matchIdx >= 0 || string.IsNullOrWhiteSpace(snap.Title)))
                {
                    CloseLibraryQueue();
                    ApplyExplicitQueue(snap.Queue, matchIdx >= 0 ? matchIdx : 0);
                    _remotePicks = snap.Picks is { } pk && pk.Count == _queue.Count ? pk : null;
                    CurrentTrack = _queue[CurrentQueueIndex];
                    CurrentTrackChanged?.Invoke(this, CurrentTrack);
                    NotifyQueueChanged();
                }
                else if (!string.IsNullOrWhiteSpace(snap.Title))
                {
                    var remoteTrack = new TrackItem(
                        $"remote:{target.Id}:{snap.Title}",
                        snap.Title,
                        "remote",
                        string.IsNullOrWhiteSpace(snap.Artist) ? target.Name : snap.Artist,
                        "remote",
                        target.Name,
                        TimeSpan.FromMilliseconds(Math.Max(0, snap.DurationMs)),
                        "STREAM",
                        0, 0, 0, null, 0, 0, false, false, false, "远端", "");
                    if (snap.Queue.Count == 0 && _queue.Count > 0)
                    {
                        CloseLibraryQueue();
                        ApplyExplicitQueue(Array.Empty<TrackItem>(), -1);
                        NotifyQueueChanged();
                    }
                    if (CurrentTrack?.Id != remoteTrack.Id)
                    {
                        CurrentTrack = remoteTrack;
                        CurrentTrackChanged?.Invoke(this, CurrentTrack);
                    }
                }

                // 音箱自己切了歌（下一首、放完、语音点歌）：歌词跟着换，不然一直停在上一首
                if (CurrentTrack is { } nowTrack && nowTrack.Id != prevTrackId) ReloadLyricsFor(nowTrack);
                UpdateLyricTracking(TimeSpan.FromSeconds(DisplayedPositionSeconds));

                if (snap.Active)
                {
                    var songDesc = string.IsNullOrWhiteSpace(snap.Title) ? "远端队列" : $"{snap.Title} - {snap.Artist}";
                    StatusBanner = $"正在查看「{target.Name}」· {(snap.IsPlaying ? "播放中" : "暂停")}：{songDesc}";
                }
                else
                {
                    StatusBanner = $"正在查看「{target.Name}」· 当前空闲";
                }
            });
        }
        catch { }
        finally
        {
            Interlocked.Exchange(ref _remoteRefreshBusy, 0);
        }
    }

    /// <summary>
    /// 显式将当前曲目与队列接力推送到指定输出目标（本机 / 小爱音箱 / Android TV / DLNA）。
    /// </summary>
    public async Task<bool> HandoffCurrentToTargetAsync(OutputTarget target, CancellationToken ct = default)
    {
        if (!_homeAllowed) return false;
        using var operation = CancellationTokenSource.CreateLinkedTokenSource(ct, _remoteOperations.Token);
        ct = operation.Token;
        try { return await HandoffIfCurrentAsync(target, ct).ConfigureAwait(false); }
        catch (OperationCanceledException) when (ct.IsCancellationRequested) { return false; }
    }

    private async Task<bool> HandoffIfCurrentAsync(OutputTarget target, CancellationToken ct)
    {
        var previous = ActiveOutputTarget;
        if (target.Kind == OutputTargetKind.LocalDesktop && previous.Kind != OutputTargetKind.LocalDesktop)
            return await HandoffBackToLocalAsync(previous, target, ct).ConfigureAwait(false);
        if (CurrentTrack is null) return false;

        if (target.Kind == OutputTargetKind.LocalDesktop)
        {
            ActiveOutputTarget = target;
            StatusBanner = "已切回本机高解析输出";
            return true;
        }

        var generation = Volatile.Read(ref _playRequestGeneration);
        var fromLocal = previous.Kind == OutputTargetKind.LocalDesktop || previous.Id == target.Id;
        var sourceSnapshot = fromLocal ? null : ActiveRemoteSnapshot;
        if (!fromLocal && sourceSnapshot is null) return false;
        var selected = previous.Kind != OutputTargetKind.LocalDesktop && fromLocal ? _savedLocalTrack : CurrentTrack;
        if (selected is null || selected.Id.StartsWith("remote:", StringComparison.Ordinal)) return false;
        var title = selected.Title;
        var saved = fromLocal && previous.Kind != OutputTargetKind.LocalDesktop;
        IReadOnlyList<TrackItem> queue = saved ? _savedLocalQueue ?? new List<TrackItem> { selected } :
            _queue.Count > 0 ? _queue.ToList() : new[] { selected };
        var idx = queue.Count > 0 ? Math.Clamp(saved ? _savedLocalQueueIndex : CurrentQueueIndex, 0, queue.Count - 1) : 0;
        var current = saved ? _savedLibraryIndex : _libraryIndex;
        if ((saved ? _savedLibraryQueue : _libraryQueue) is { } library && current >= 0)
        {
            var page = await Task.Run(() => library.Read(current, HandoffPageSize), ct).ConfigureAwait(false);
            queue = page.Rows.OfType<TrackItem>().ToArray();
            idx = 0;
        }
        ct.ThrowIfCancellationRequested();
        var from = saved ? _audioEngine.ReadClockSnapshot().PositionSeconds : DisplayedPositionSeconds;
        StatusBanner = $"正在等待「{target.Name}」确认播放";
        var ok = await _repository.HandoffToRemoteAsync(
            target.Kind, target.Id, queue, idx, TimeSpan.FromSeconds(from),
            MapModeToApi(PlaybackMode), null, fromLocal ? ActivePlaylistId : sourceSnapshot?.PlaylistId, ct).ConfigureAwait(false);
        if (ct.IsCancellationRequested || generation != Volatile.Read(ref _playRequestGeneration) || ActiveOutputTarget.Id != previous.Id) return false;
        if (!ok)
        {
            RunOnUi(() => StatusBanner = $"「{target.Name}」未确认接力，保留原播放设备");
            return false;
        }
        var releaseFailed = false;
        if (fromLocal)
            await _audioEngine.PauseAsync(ct).ConfigureAwait(false);
        else if (previous.Id != target.Id && _apiClient is not null)
        {
            var stopped = await _apiClient.PauseSourceAsync(previous, sourceSnapshot!, ct).ConfigureAwait(false);
            releaseFailed = !stopped.Ok;
        }
        await RunOnUiAsync(() =>
        {
            ct.ThrowIfCancellationRequested();
            if (previous.Kind == OutputTargetKind.LocalDesktop)
            {
                _savedMode = PlaybackMode;
                _savedVolume = Volume;
                _savedPlaylistId = ActivePlaylistId;
                _savedPosition = from;
                _savedEngineStopped = _engineStopped;
                _savedLocalTrack = selected;
                _savedLocalQueue = _queue.ToList();
                _savedLocalQueueIndex = CurrentQueueIndex;
                _savedLocalDuration = DurationSeconds;
                _savedLocalPlaying = false;
            }
            ActiveOutputTarget = target;
            ActiveRemoteSnapshot = null;
            RemoteQueueWanted = ListRules.Page;
            if (saved) _savedLocalPlaying = false;
            ExpectRemoteTitle(title);
        }).ConfigureAwait(false);
        if (ct.IsCancellationRequested) return false;
        AfterRemotePush(target, true, title, from);
        if (releaseFailed) RunOnUi(() => StatusBanner = "目标已接力，原设备暂停失败");
        return true;
    }

    /// <summary>
    /// 显式推送单曲或整张歌单/专辑队列到任意远端设备（音箱 / 电视 / DLNA）。
    /// </summary>
    public async Task<bool> PushQueueToTargetAsync(OutputTarget target, IReadOnlyList<TrackItem> tracks, int startIndex = 0, string? listName = null, string? playlistId = null, TimeSpan? startPosition = null, CancellationToken ct = default, bool ordered = false)
    {
        if (tracks.Any(track => track.IsMissing))
        {
            var requested = Math.Clamp(startIndex, 0, tracks.Count - 1);
            if (tracks[requested].IsMissing) startPosition = null;
            startIndex = tracks.Take(requested).Count(track => !track.IsMissing);
            tracks = tracks.Where(track => !track.IsMissing).ToArray();
            if (startIndex >= tracks.Count) startIndex = 0;
        }
        if (tracks.Count == 0) return false;
        if (target.Kind == OutputTargetKind.LocalDesktop)
        {
            ActiveOutputTarget = target;
            await PlayQueueAsync(tracks, startIndex, playlistId, startPosition, ct, ordered).ConfigureAwait(false);
            return true;
        }
        if (!_homeAllowed) return false;
        using var operation = CancellationTokenSource.CreateLinkedTokenSource(ct, _remoteOperations.Token);
        ct = operation.Token;
        if (ActiveOutputTarget.Id == target.Id && ActiveOutputTarget.Kind == target.Kind)
            ExpectRemoteTitle(tracks[Math.Clamp(startIndex, 0, tracks.Count - 1)].Title);
        var pos = startPosition is { TotalMilliseconds: > 0 } p ? p : TimeSpan.Zero;
        var ok = await _repository.HandoffToRemoteAsync(
            target.Kind, target.Id, tracks, Math.Clamp(startIndex, 0, tracks.Count - 1),
            pos, MapModeToApi(ordered ? PlaybackMode.Sequential : PlaybackMode), listName, playlistId, ct).ConfigureAwait(false);
        if (ct.IsCancellationRequested) return false;
        if (ActiveOutputTarget.Id == target.Id && ActiveOutputTarget.Kind == target.Kind)
            AfterRemotePush(target, ok, tracks[Math.Clamp(startIndex, 0, tracks.Count - 1)].Title, pos.TotalSeconds);
        else
            StatusBanner = ok ? $"已推送到「{target.Name}」" : $"推送到「{target.Name}」失败";
        return ok;
    }

    /// <summary>
    /// 从音箱 / 电视切回本机：从远端放到的那首、那个位置接着放。
    /// 先在本机装好、跳到位置、开始放，最后才把输出切成本机——中间界面仍按远端进度走，
    /// 不会读到本机播放器停着的旧位置（原来就是这样被当成从 0 开始）。
    /// </summary>
    private async Task<bool> HandoffBackToLocalAsync(OutputTarget previous, OutputTarget local, CancellationToken ct)
    {
        var track = CurrentTrack;
        var snapshot = ActiveRemoteSnapshot;
        if (track == null || track.Id.StartsWith("remote:", StringComparison.Ordinal) || track.IsMissing) return false;
        var from = DisplayedPositionSeconds;
        var resume = IsPlaying;
        var generation = Interlocked.Increment(ref _playRequestGeneration);
        var at = TimeSpan.FromSeconds(Math.Max(0, from));
        try
        {
            var uri = await _repository.ResolveStreamUriAsync(track, _routeManager.ResolveEffectiveQuality(), ct).ConfigureAwait(false);
            ct.ThrowIfCancellationRequested();
            await _audioEngine.LoadTrackAsync(track, uri, false, ct).ConfigureAwait(false);
            ct.ThrowIfCancellationRequested();
            if (at.TotalSeconds > 0.1) await _audioEngine.SeekAsync(at, ct).ConfigureAwait(false);
            if (resume)
            {
                await _audioEngine.PlayAsync(ct).ConfigureAwait(false);
                var deadline = Environment.TickCount64 + 12000;
                while (_audioEngine.ReadClockSnapshot().IsPlaying == 0)
                {
                    if (generation != Volatile.Read(ref _playRequestGeneration)) return false;
                    if (Environment.TickCount64 >= deadline)
                    {
                        await _audioEngine.PauseAsync(ct).ConfigureAwait(false);
                        throw new TimeoutException("本机未确认起播");
                    }
                    await Task.Delay(40, ct).ConfigureAwait(false);
                }
            }
            else await _audioEngine.PauseAsync(ct).ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is not OperationCanceledException)
        {
            TrackFerry.CoreBridge.Diagnostics.DiagLog.E("播放", $"切回本机加载「{track.Title}」失败", ex);
            RunOnUi(() => StatusBanner = "切回本机失败");
            return false;
        }
        if (ct.IsCancellationRequested || generation != Volatile.Read(ref _playRequestGeneration)) return false;
        if (ActiveOutputTarget.Id != previous.Id || CurrentTrack?.Id != track.Id)
        {
            await _audioEngine.PauseAsync(ct).ConfigureAwait(false);
            return false;
        }
        var pauseFailed = resume && _apiClient != null && (snapshot == null ||
            !(await _apiClient.PauseSourceAsync(previous, snapshot, ct).ConfigureAwait(false)).Ok);
        TrackFerry.CoreBridge.Diagnostics.DiagLog.I("播放", $"从 {previous.Name} 切回本机：「{track.Title}」{at:m\\:ss} 起");
        await RunOnUiAsync(() =>
        {
            // 切回后就是本机在放这首：不再恢复切出去之前的本机队列
            ct.ThrowIfCancellationRequested();
            _savedLocalQueue = null;
            _savedLocalTrack = null;
            ActiveOutputTarget = local;
            ActivePlaylistId = snapshot?.PlaylistId;
            _playlistSessionMs = _utcNowProvider().ToUnixTimeMilliseconds();
            ActiveRemoteSnapshot = null;
            RemoteQueueWanted = ListRules.Page;
            PositionSeconds = at.TotalSeconds;
            IsPlaying = resume;
            PlaybackStateChanged?.Invoke(this, resume);
            StatusBanner = pauseFailed ? "已切回本机，原设备暂停失败" : "已切回本机";
            OnPropertyChanged(nameof(DisplayedPositionSeconds));
        });
        return true;
    }

    /// <summary>
    /// 推到当前查看的远端之后：进度从推的位置起算、标成在放，几秒后按远端真实状态校正；失败记日志并提示。
    /// </summary>
    private void AfterRemotePush(OutputTarget target, bool ok, string title, double fromSeconds)
    {
        if (ok)
        {
            TrackFerry.CoreBridge.Diagnostics.DiagLog.I("播放", $"「{title}」推到 {target.Name}，从 {TimeSpan.FromSeconds(fromSeconds):m\\:ss} 起");
            _remoteSnapshotBaseSeconds = fromSeconds;
            _remoteSnapshotSyncedUtc = _utcNowProvider();
            // 服务端已确认响起来了：再给几秒让状态赶上，歌名对不上（各平台写法不同）也不一直挡着
            if (_remoteExpectTitle is not null)
                _remoteExpectUntilUtc = _utcNowProvider().AddSeconds(6);
            RunOnUi(() =>
            {
                StatusBanner = $"已推到「{target.Name}」";
                IsPlaying = true;
                PlaybackStateChanged?.Invoke(this, true);
                PositionSeconds = fromSeconds;
                OnPropertyChanged(nameof(DisplayedPositionSeconds));
                UpdateLyricTracking(TimeSpan.FromSeconds(fromSeconds));
            });
            RefreshRemoteSoon(2500);
        }
        else
        {
            EndRemoteSwitch();
            TrackFerry.CoreBridge.Diagnostics.DiagLog.W("播放", $"「{title}」推到 {target.Name} 失败");
            RunOnUi(() => StatusBanner = $"推到「{target.Name}」失败");
        }
    }

    /// <summary>播放模式在各端共用的名字（loop / shuffle / one / order）。</summary>
    public string PlaybackModeWire => MapModeToApi(PlaybackMode);

    private static string MapModeToApi(PlaybackMode mode) => mode switch
    {
        PlaybackMode.RepeatAll => "loop",
        PlaybackMode.Shuffle => "shuffle",
        PlaybackMode.RepeatOne => "one",
        _ => "order"
    };

    /// <summary>
    /// 收藏 / 取消收藏当前这首：按界面上看到的状态翻转，心形立刻变，失败了再变回来。
    /// 成功返回 null，失败返回原因。
    /// </summary>
    public async Task<string?> ToggleCurrentFavoriteAsync(CancellationToken ct = default)
    {
        var track = CurrentTrack;
        if (track is null) return "现在没有在放的歌";
        if (track.Id.StartsWith("remote:", StringComparison.Ordinal)) return "这首是音箱自己在放的，不在曲库里，收藏不了";
        var want = !track.IsFavorite;
        RunOnUi(() => ApplyFavorite(track.Id, want));
        string? error;
        try
        {
            error = await _repository.SetFavoriteAsync(track, want, ct).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            error = "收藏没改成，再试一次";
        }
        catch
        {
            error = "连不上服务器，收藏没改成";
        }
        if (error is not null) RunOnUi(() => ApplyFavorite(track.Id, !want));
        return error;
    }

    private void ApplyFavorite(string trackId, bool favorite)
    {
        if (CurrentTrack is { } cur && cur.Id == trackId && cur.IsFavorite != favorite)
        {
            CurrentTrack = cur with { IsFavorite = favorite };
        }
        for (var i = 0; i < _queue.Count; i++)
        {
            if (_queue[i].Id == trackId) _queue[i] = _queue[i] with { IsFavorite = favorite };
        }
    }

    public async Task AdjustLyricOffsetAsync(int deltaMs, CancellationToken ct = default)
    {
        var lyrics = CurrentLyrics;
        var track = CurrentTrack;
        if (lyrics is null || track is null) return;
        var nextOffset = Math.Clamp(lyrics.OffsetMs + deltaMs, -60000, 60000);
        RunOnUi(() =>
        {
            if (CurrentLyrics is not null)
            {
                CurrentLyrics = CurrentLyrics with { OffsetMs = nextOffset };
                UpdateLyricTracking(TimeSpan.FromSeconds(DisplayedPositionSeconds));
            }
        });
        await _repository.SaveLyricOffsetAsync(track.Id, nextOffset, ct).ConfigureAwait(false);
    }

    /// <summary>
    /// 从底层音频时钟拉取快照并同步进度、Seek 300ms 确认/回退以及逐字歌词进度。
    /// 由 UI 帧周期或轻量调度器调用，不自行累加时间，杜绝漂移。
    /// </summary>
    public void SyncFromClock()
    {
        if (!_homeAllowed && (_engineStopped || ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop)) return;
        if (ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop)
        {
            var elapsed = (_utcNowProvider() - _remoteSnapshotSyncedUtc).TotalSeconds;
            if (IsPlaying && !_isUserScrubbing && !_hasPendingSeek && elapsed >= 0 && elapsed < 3600)
            {
                var nextPos = _remoteSnapshotBaseSeconds + elapsed;
                if (DurationSeconds > 0.5) nextPos = Math.Min(nextPos, DurationSeconds);
                PositionSeconds = nextPos;
                OnPropertyChanged(nameof(DisplayedPositionSeconds));
            }
            // 还没读到过远端状态（刚推过去）也要去读，不然进度、歌词一直停着
            if (elapsed >= 6.0 && (_utcNowProvider() - _remoteRefreshAskedUtc).TotalSeconds >= 3.0)
            {
                _remoteRefreshAskedUtc = _utcNowProvider();
                _ = RefreshActiveRemoteSnapshotAsync(CancellationToken.None);
            }
            UpdateLyricTracking(TimeSpan.FromSeconds(DisplayedPositionSeconds));
            return;
        }

        var snap = _audioEngine.ReadClockSnapshot();
        if (snap.IsPlaying != 0 && !_engineStopped && CurrentTrack is { } heard &&
            Interlocked.Exchange(ref _pendingHistory, -1) == Volatile.Read(ref _playRequestGeneration))
            LocalPlaybackStarted?.Invoke(heard);
        BufferedSeconds = snap.BufferedSeconds;
        if (snap.DurationSeconds > 0.5)
        {
            DurationSeconds = snap.DurationSeconds;
        }

        if (_hasPendingSeek)
        {
            var elapsedMs = (_utcNowProvider() - _pendingSeekStartedUtc).TotalMilliseconds;
            var confirmedByGen = snap.SeekGeneration >= _expectedSeekGeneration;
            var confirmedByPos = Math.Abs(snap.PositionSeconds - _pendingSeekTargetSeconds) <= 0.35;

            if (confirmedByGen || confirmedByPos)
            {
                _hasPendingSeek = false;
                PositionSeconds = snap.PositionSeconds;
            }
            else if (elapsedMs >= SeekConfirmationTimeoutMs)
            {
                // 超过 300ms 底层仍未确认，按底层真实位置回退，不出现先跳回再跳走的鬼畜感
                _hasPendingSeek = false;
                PositionSeconds = snap.PositionSeconds;
            }
        }
        else if (!_isUserScrubbing)
        {
            PositionSeconds = snap.PositionSeconds;
            _ = ReportProgressAsync();
        }

        OnPropertyChanged(nameof(DisplayedPositionSeconds));
        UpdateLyricTracking(TimeSpan.FromSeconds(DisplayedPositionSeconds));
    }

    private void UpdateLyricTracking(TimeSpan position)
    {
        if (CurrentLyrics is null || CurrentLyrics.Lines.Count == 0)
        {
            ActiveLyricLineIndex = -1;
            ActiveLyricLineProgress = 0;
            return;
        }

        var idx = LrcParser.FindActiveLineIndex(CurrentLyrics, position);
        ActiveLyricLineIndex = idx;
        if (idx >= 0 && idx < CurrentLyrics.Lines.Count)
        {
            ActiveLyricLineProgress = LrcParser.ComputeLineProgress(
                CurrentLyrics.Lines[idx], position, CurrentLyrics.OffsetMs);
        }
        else
        {
            ActiveLyricLineProgress = 0;
        }
    }

    private async void OnAudioEngineTrackEnded(object? sender, EventArgs e)
    {
        try
        {
            if (ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop)
            {
                await NextAsync(CancellationToken.None, isManual: false).ConfigureAwait(false);
            }
            else
            {
                // S2：当前仅在查看远端设备视角，本机曲终只能静默推进本机队列，严禁向远端音箱/电视发 next 指令
                await AdvanceBackgroundLocalTrackAsync(CancellationToken.None).ConfigureAwait(false);
            }
        }
        catch
        {
            // 忽略后台自动切歌异常
        }
    }

    private async Task AdvanceBackgroundLocalTrackAsync(CancellationToken ct)
    {
        var localQueue = _savedLocalQueue;
        var library = _savedLibraryQueue;
        var count = library is null ? localQueue?.Count ?? 0 : _savedLibraryCount;
        var current = library is null ? _savedLocalQueueIndex : _savedLibraryIndex;
        var nextIdx = QueueRules.Next(count, current, PlaybackMode, false, _savedShuffleSeed); // 随机的列表已真打乱，按列表往下
        if (nextIdx < 0)
        {
            await _audioEngine.StopAsync(ct).ConfigureAwait(false);
            _savedLocalPlaying = false;
            return;
        }

        TrackItem? nextTrack = null;
        if (library is not null)
        {
            var mode = PlaybackMode;
            var selection = await Task.Run(() => library.Select(nextIdx, QueuePageSize, 1,
                mode is PlaybackMode.RepeatAll or PlaybackMode.Shuffle, null), ct).ConfigureAwait(false);
            if (!ReferenceEquals(library, _savedLibraryQueue)) return;
            if (selection is not null)
            {
                nextTrack = selection.Track;
                _savedLocalQueue = selection.Page.Rows.Select(track => track ?? UnavailableTrack).ToList();
                _savedLibraryOffset = selection.Page.Offset;
                _savedLibraryIndex = selection.Index;
                _savedLocalQueueIndex = selection.Index - selection.Page.Offset;
            }
        }
        else if (localQueue is not null)
        {
            nextTrack = localQueue[nextIdx];
            _savedLocalQueueIndex = nextIdx;
        }
        if (nextTrack is null)
        {
            await _audioEngine.StopAsync(ct).ConfigureAwait(false);
            _savedLocalPlaying = false;
            return;
        }

        _savedLocalTrack = nextTrack;
        _savedLocalDuration = nextTrack.Duration.TotalSeconds;
        _savedLocalPlaying = true;

        var streamUri = await _repository.ResolveStreamUriAsync(nextTrack, _routeManager.ResolveEffectiveQuality(), ct).ConfigureAwait(false);
        await _audioEngine.LoadTrackAsync(nextTrack, streamUri, gaplessPreload: false, ct).ConfigureAwait(false);
        await _audioEngine.PlayAsync(ct).ConfigureAwait(false);
    }

    public void Dispose()
    {
        if (_disposed) return;
        if (!_engineStopped) _ = ReportProgressAsync(force: true);
        _disposed = true;
        _remoteOperations.Cancel();
        _remoteOperations.Dispose();
        _clientQueue?.Dispose();
        CloseLibraryQueue();
        _savedLibraryQueue?.Dispose();
        _savedLibraryQueue = null;
        _audioEngine.TrackEnded -= OnAudioEngineTrackEnded;
        if (_apiClient is not null) _apiClient.LiveFlowReceived -= OnLiveFlowReceived;
    }
}
