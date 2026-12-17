using System.Text.Json;
using TrackFerry.CoreBridge.Audio;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;
using TrackFerry.CoreBridge.State;
using TrackFerry.Desktop.SystemIntegration;
using TrackFerry.Desktop.Windows;

namespace TrackFerry.Desktop.Services;

/// <summary>
/// 应用级服务容器：统一装配单一状态源、同源仓储、双鉴权客户端、音频引擎、频谱读取器、主题管理与持久化偏好。
/// </summary>
public sealed class AppServices : IDisposable
{
    private sealed class LocalPrefsDto
    {
        public bool MinimizeToTrayOnClose { get; set; } = true;
        /// <summary>关闭主窗口时：ask 每次询问、tray 收到托盘、exit 退出。为空是旧版配置，按每次询问处理。</summary>
        public string? CloseAction { get; set; }
        public bool TrayHintShown { get; set; }
        public bool GlobalHotkeysEnabled { get; set; } = true;
        public Dictionary<string, Shortcut>? Shortcuts { get; set; }
        public bool WaterStageEnabled { get; set; } = true;
        public string[]? LibraryKinds { get; set; }
        public string? LibraryServer { get; set; }
        // 以下四项是旧版 5 段配置，只在 Eq 为空时用来迁移
        public bool EqEnabled { get; set; } = true;
        public string? EqPresetId { get; set; }
        [System.Text.Json.Serialization.JsonIgnore(Condition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull)]
        public float[]? EqGains { get; set; }
        public float EqStereoWidth { get; set; } = 1.0f;
        /// <summary>10 段起的整套音效设置；为空说明是旧版 5 段配置，读取时按预设名迁移。</summary>
        public EqSettings? Eq { get; set; }
        public string LyricsColorPresetId { get; set; } = "tidal";
        public float LyricsFontSize { get; set; } = 30f;
        public bool LyricsSingleLine { get; set; } = false;
        public bool LyricsShowTranslation { get; set; } = true;
        public bool LyricsEnableOutline { get; set; } = true;
        public string? StageCoverStyle { get; set; }
        /// <summary>播放页底部音波：bars / blocks / mirror / flow / dots / off。</summary>
        public string? StageWaveStyle { get; set; }
        public string? LyricsStyle { get; set; }
        public string? StageScene { get; set; }
    }

    private sealed class SavedConnectionDto
    {
        public string? ServerId { get; set; }
        public string? LanUrl { get; set; }
        public string? WanUrl { get; set; }
        public string? DeviceToken { get; set; }
        public string? LanQuality { get; set; }
        public string? WanQuality { get; set; }
    }

    private static readonly string PrefsPath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "TrackFerry",
        "prefs.json");

    private static readonly string ConnectionPath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "TrackFerry",
        "connection.json");

    public static AppServices Instance { get; } = new();

    public NetworkRouteManager RouteManager { get; }
    public SandboxMusicRepository SandboxRepository { get; }
    public CoreMusicRepository CoreRepository { get; }
    public IMusicRepository ActiveRepository { get; private set; }
    public SandboxTrackFerryApiClient SandboxApiClient { get; }
    public HttpTrackFerryApiClient? LiveApiClient { get; private set; }
    public ITrackFerryApiClient ApiClient { get; private set; }
    public IAudioEngine AudioEngine { get; }
    public WindowsMediaAudioEngine MediaAudioEngine { get; }
    public AudioSpectrumReader SpectrumReader { get; }
    public PlaybackStore PlaybackStore { get; }
    public ListeningHistory Recent { get; }
    public ThemeManager ThemeManager { get; }
    internal NativeAppUpdater NativeUpdates { get; } = new();

    public SmtcController? Smtc { get; private set; }
    public GlobalHotkeyManager? Hotkeys { get; private set; }
    public TrayIconManager? TrayIcon { get; private set; }

    public MainWindow? MainWindow { get; private set; }
    public MiniPlayerWindow? MiniPlayerWindow { get; private set; }
    public DetachedQueueWindow? DetachedQueueWindow { get; private set; }
    public DesktopLyricsWindow? DesktopLyricsWindow { get; private set; }

    public bool IsSandboxMode => ReferenceEquals(ActiveRepository, SandboxRepository) || ActiveRepository.IsSandboxMode;
    public ClientMeInfo CurrentMe { get; private set; } = ClientMeInfo.Unconfirmed;
    public bool CanUseHomeControl => IsSandboxMode || CurrentMe.CanUseHomeControl && CoreRepository.HomeControlAllowed;
    public bool CanSettings => IsSandboxMode || CanUseHomeControl && CurrentMe.Can.Settings;
    public bool CanManageAnyAlarm => IsSandboxMode || CanUseHomeControl && CurrentMe.Can.CanManageAnyAlarm;
    public bool CanManageSpeakerAlarm(string deviceId) => IsSandboxMode || CanUseHomeControl && CurrentMe.Can.CanManageSpeakerAlarm(deviceId);
    public bool IsLocalPlayer => !IsSandboxMode && CurrentMe.IsLocalPlayer;
    private readonly SemaphoreSlim _modeChange = new(1, 1);
    private int _rechecking;
    private long _connectionEpoch;

    private bool _minimizeToTrayOnClose = true;
    private string _closeAction = "ask";
    private bool _trayHintShown;
    private bool _globalHotkeysEnabled = true;
    private Dictionary<string, Shortcut> _shortcuts = new();
    public Shortcut BindingFor(string id) => _shortcuts.TryGetValue(id, out var value)
        ? value : Shortcut.Window.Concat(Shortcut.Global).First(item => item.Id == id).Default;

    public string SaveShortcut(string id, Shortcut value)
    {
        if (!value.Valid(id.StartsWith("global-"))) return "请选择其他组合键";
        foreach (var other in Shortcut.Window.Concat(Shortcut.Global))
            if (other.Id != id && BindingFor(other.Id) == value) return $"已用于「{other.Name}」，请选择其他按键";
        var old = BindingFor(id);
        _shortcuts[id] = value;
        if (id.StartsWith("global-") && GlobalHotkeysEnabled && Hotkeys is { } keys)
        {
            keys.Refresh();
            if (keys.Conflicts.Contains(value.Label))
            {
                _shortcuts[id] = old;
                keys.Refresh();
                return $"{value.Label} 已被占用，原快捷键已保留";
            }
        }
        SaveLocalPrefs();
        return "";
    }

    public void ResetShortcuts()
    {
        _shortcuts.Clear();
        Hotkeys?.Refresh();
        SaveLocalPrefs();
    }

    private string _stageCoverStyle = "cover";
    private string _stageWaveStyle = "flow";
    private string _lyricsStyle = "classic";
    private string _stageScene = "lake";
    public event EventHandler? StageChanged;
    private void SetStageOption(ref string field, (string Id, string Label)[] options, string value)
    {
        var next = StageStyles.Resolve(options, value);
        if (next == field) return;
        field = next;
        SaveLocalPrefs();
        StageChanged?.Invoke(this, EventArgs.Empty);
    }

    public string StageScene
    {
        get => _stageScene;
        set => SetStageOption(ref _stageScene, StageStyles.Scenes, value);
    }

    /// <summary>播放页封面显示方式。</summary>
    public string StageCoverStyle
    {
        get => _stageCoverStyle;
        set => SetStageOption(ref _stageCoverStyle, StageStyles.Covers, value);
    }

    /// <summary>播放页底部音波样式。</summary>
    public string StageWaveStyle
    {
        get => _stageWaveStyle;
        set => SetStageOption(ref _stageWaveStyle, StageStyles.Waves, value);
    }

    public string LyricsStyle
    {
        get => _lyricsStyle;
        set => SetStageOption(ref _lyricsStyle, StageStyles.Lyrics, value);
    }

    /// <summary>关闭主窗口时怎么做：ask / tray / exit。</summary>
    public string CloseAction
    {
        get => _closeAction;
        set
        {
            var v = value is "tray" or "exit" ? value : "ask";
            if (_closeAction == v) return;
            _closeAction = v;
            _minimizeToTrayOnClose = v != "exit";
            SaveLocalPrefs();
        }
    }

    public bool MinimizeToTrayOnClose
    {
        get => _minimizeToTrayOnClose;
        set => CloseAction = value ? "tray" : "exit";
    }

    /// <summary>是否已经告诉过用户「关掉后还在托盘里」；只提示一次。</summary>
    public bool ConsumeTrayHint()
    {
        if (_trayHintShown) return false;
        _trayHintShown = true;
        SaveLocalPrefs();
        return true;
    }

    /// <summary>全局快捷键（在别的程序里也能用的 Ctrl+Alt 组合）。</summary>
    public bool GlobalHotkeysEnabled
    {
        get => _globalHotkeysEnabled;
        set
        {
            if (_globalHotkeysEnabled == value) return;
            _globalHotkeysEnabled = value;
            Hotkeys?.SetEnabled(value);
            SaveLocalPrefs();
        }
    }

    private bool _waterStageEnabled = true;
    private string[]? _libraryKinds;
    private string? _libraryServer;
    public string[]? LastLibraryKinds => _libraryServer == CoreRepository.StreamCacheNamespace ? _libraryKinds : null;
    public void RememberLibraryKinds(string[] kinds)
    {
        if (LastLibraryKinds?.SequenceEqual(kinds) == true) return;
        _libraryServer = CoreRepository.StreamCacheNamespace;
        _libraryKinds = kinds;
        SaveLocalPrefs();
    }
    public bool WaterStageEnabled
    {
        get => _waterStageEnabled;
        set
        {
            if (_waterStageEnabled == value) return;
            _waterStageEnabled = value;
            SaveLocalPrefs();
        }
    }

    public event EventHandler? RepositoryModeChanged;
    public event EventHandler<bool>? WaterStageEnabledChanged;
    public event EventHandler? EqualizerChanged;
    public event EventHandler<string>? TokenRevoked;

    private CancellationTokenSource? _reconnectLoopCts;
    private int _handlingTokenRevoked;

    public enum StartupResolution
    {
        Connected,
        OfflineReconnectScheduled,
        NeedsConnection,
        Sandbox
    }

    /// <summary>当前整套音效设置（不可变，改动走 UpdateEqualizer）。</summary>
    public EqSettings Eq { get; private set; } = EqSettings.Flat;

    public string LyricsColorPresetId { get; private set; } = "tidal";
    public float LyricsFontSize { get; private set; } = 30f;
    public bool LyricsSingleLine { get; private set; }
    public bool LyricsShowTranslation { get; private set; } = true;
    public bool LyricsEnableOutline { get; private set; } = true;

    public void SaveDesktopLyricsPrefs(string colorPresetId, float fontSize, bool singleLine, bool showTranslation, bool enableOutline)
    {
        LyricsColorPresetId = string.IsNullOrWhiteSpace(colorPresetId) ? "tidal" : colorPresetId;
        LyricsFontSize = Math.Clamp(fontSize, 22f, 46f);
        LyricsSingleLine = singleLine;
        LyricsShowTranslation = showTranslation;
        LyricsEnableOutline = enableOutline;
        SaveLocalPrefs();
    }

    public void UpdateEqualizer(EqSettings settings)
    {
        Eq = settings.Sanitized();
        AudioEngine.ApplyDsp(Eq);
        // 「原声对比」只是临时听一下，不写进配置
        if (!settings.Bypassed) SaveLocalPrefs();
        EqualizerChanged?.Invoke(this, EventArgs.Empty);
    }

    public Task<bool> PlayPreviewAudioBytesAsync(byte[] audioBytes, string? contentType = null) =>
        MediaAudioEngine.PlayOneShotBytesAsync(audioBytes, contentType);

    public void SetWaterStageEnabled(bool enabled)
    {
        if (_waterStageEnabled == enabled) return;
        _waterStageEnabled = enabled;
        SaveLocalPrefs();
        WaterStageEnabledChanged?.Invoke(this, enabled);
    }

    private AppServices()
    {
        LoadLocalPrefs();
        RouteManager = new NetworkRouteManager();
        RouteManager.RouteChanged += (_, _) => SyncLiveApiClientRoute();
        SandboxRepository = new SandboxMusicRepository();
        SandboxApiClient = new SandboxTrackFerryApiClient();
        ApiClient = SandboxApiClient;

        var dataDir = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "TrackFerry");
        Directory.CreateDirectory(dataDir);

        CoreRepository = new CoreMusicRepository(dataDir, Environment.MachineName, RouteManager, SandboxRepository);
        CoreRepository.HomeControlAllowed = false;
        CoreRepository.TokenRevoked += (_, reason) => HandleTokenRevoked(reason);

        // 启动默认以真实仓储起步，不静默切进演示假数据；演示模式仅由用户主动触发
        ActiveRepository = CoreRepository;

        MediaAudioEngine = new WindowsMediaAudioEngine(DownloadAuthenticatedAudioToFileAsync, () => CoreRepository.StreamCacheNamespace, () => CoreRepository.StreamCacheDirectory);
        AudioEngine = new NativeAudioEngine(
            MediaAudioEngine,
            MediaAudioEngine.PrepareLocalPlayableFileAsync,
            (track, uri) =>
            {
                var cache = MediaAudioEngine.GetRangeCachePaths(track, uri);
                return (cache.CachedPath, cache.CachePath, CoreRepository.GetStreamBearer(uri));
            });
        AudioEngine.ApplyDsp(Eq);
        SpectrumReader = new AudioSpectrumReader(AudioEngine);
        PlaybackStore = new PlaybackStore(AudioEngine, ActiveRepository, RouteManager, ApiClient);
        Recent = new ListeningHistory(Path.Combine(dataDir, "listen"));
        PlaybackStore.LocalPlaybackStarted += track =>
        {
            if (IsLocalPlayer) _ = Recent.AddAsync(track, DateTimeOffset.UtcNow);
            // 当前走在外线路且配置了在家地址时，换歌顺便探一次在家地址，回家后自动切回。
            if (!IsSandboxMode && RouteManager.CurrentRoute == NetworkRouteKind.WanHttps &&
                !string.IsNullOrWhiteSpace(RouteManager.CurrentConfig?.LanUrl))
            {
                ScheduleRouteRecheck(delayMs: 0);
            }
        };
        PlaybackStore.SetHomeControlAllowed(false);
        ThemeManager = new ThemeManager();
        RegisterSystemNetworkAndPowerHooks();
    }

    private CancellationTokenSource? _routeRecheckCts;

    private void RegisterSystemNetworkAndPowerHooks()
    {
        try
        {
            System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged += OnSystemNetworkOrPowerChanged;
            System.Net.NetworkInformation.NetworkChange.NetworkAvailabilityChanged += OnSystemNetworkOrPowerChanged;
        }
        catch { }
        try
        {
            Microsoft.Win32.SystemEvents.PowerModeChanged += OnSystemPowerModeChanged;
        }
        catch { }
    }

    private void OnSystemNetworkOrPowerChanged(object? sender, EventArgs e)
    {
        ScheduleRouteRecheck(delayMs: 1000);
    }

    private void OnSystemPowerModeChanged(object? sender, Microsoft.Win32.PowerModeChangedEventArgs e)
    {
        if (e.Mode == Microsoft.Win32.PowerModes.Resume)
        {
            ScheduleRouteRecheck(delayMs: 1200);
        }
    }

    /// <summary>网络变化、睡眠唤醒或换歌顺便探测时重新评估在家/在外线路（去抖约 1 秒，不打断当前播放）。</summary>
    public void ScheduleRouteRecheck(int delayMs = 1000)
    {
        if (IsSandboxMode || RouteManager.CurrentConfig is null) return;
        var prev = Interlocked.Exchange(ref _routeRecheckCts, new CancellationTokenSource());
        try { prev?.Cancel(); prev?.Dispose(); } catch { }
        var cts = _routeRecheckCts;
        if (cts is null) return;
        _ = Task.Run(async () =>
        {
            try
            {
                if (delayMs > 0) await Task.Delay(delayMs, cts.Token).ConfigureAwait(false);
                if (cts.Token.IsCancellationRequested || IsSandboxMode) return;
                await RouteManager.EvaluateRouteAsync(forceWan: false, cts.Token).ConfigureAwait(false);
                SyncLiveApiClientRoute();
            }
            catch { }
        }, cts.Token);
    }

    /// <summary>
    /// 选路成功后同步管理客户端地址并重连 SSE 实时事件流，避免控制与设置继续打向失效旧地址（原曲播放不中断）。
    /// </summary>
    private void SyncLiveApiClientRoute()
    {
        if (IsSandboxMode) return;
        var client = LiveApiClient;
        var nextBase = RouteManager.ActiveBaseUrl;
        if (client is null || !ReferenceEquals(ApiClient, client) || string.IsNullOrWhiteSpace(nextBase)) return;
        if (!client.UpdateBaseUrl(nextBase)) return;
        try
        {
            client.StopLiveStream();
            if (CurrentMe.CanUseHomeControl && client.HomeControlAllowed)
            {
                _ = client.StartLiveStreamAsync();
            }
        }
        catch { }
    }

    public void AttachMainWindow(MainWindow mainWindow, IntPtr hwnd)
    {
        MainWindow = mainWindow;
        var dq = mainWindow.DispatcherQueue;
        PlaybackStore.SetUiDispatcher(action =>
        {
            if (dq.HasThreadAccess) action();
            else dq.TryEnqueue(() => action());
        });
        Smtc ??= new SmtcController(PlaybackStore);
        DesktopLyricsWindow ??= new DesktopLyricsWindow(PlaybackStore, ThemeManager, this);
        Hotkeys ??= new GlobalHotkeyManager(hwnd, PlaybackStore, ToggleDesktopLyrics, ToggleDesktopLyricsLock, BindingFor);
        Hotkeys.SetEnabled(_globalHotkeysEnabled);
        TrayIcon ??= new TrayIconManager(
            hwnd,
            PlaybackStore,
            ShowMainWindow,
            ToggleMiniPlayer,
            ToggleDesktopLyrics,
            ToggleDesktopLyricsLock,
            ExitApplication,
            () =>
            {
                ShowMainWindow();
                mainWindow.OpenSettings();
            });
        PlaybackStore.CurrentTrackChanged += (_, t) =>
            TrayIcon?.UpdateTooltip(t is null ? "TrackFerry" : $"{t.Title} - {t.ArtistName}");
    }

    public async Task EnterSandboxModeAsync()
    {
        StopReconnectLoop();
        LiveApiClient?.StopLiveStream();
        CoreRepository.AttachApiClient(null);
        ApiClient = SandboxApiClient;
        ActiveRepository = SandboxRepository;
        CurrentMe = ClientMeInfo.DefaultAdmin;
        Recent.Bind(CurrentMe);
        PlaybackStore.SetHomeControlAllowed(true);
        RouteManager.EnterSandboxOfflineMode();
        PlaybackStore.SwitchRepository(ActiveRepository, RouteManager, ApiClient);

        var tracks = await SandboxRepository.GetLibraryTracksAsync();
        if (PlaybackStore.CurrentTrack is null && tracks.Count > 0)
        {
            // 启动仅载入队列、封面与歌词保持暂停就绪，绝不未经用户点击自动发声
            await PlaybackStore.PrepareQueueAsync(tracks, 0);
        }
        RepositoryModeChanged?.Invoke(this, EventArgs.Empty);
    }

    /// <summary>
    /// 连接真实服务器：统一以客户端设备令牌（Bearer Token）同时驱动 /api/client/v1/* 与 /api/* 管理接口，
    /// 彻底修复重启后管理功能失效，不再执行多余的第二次 /api/login。
    /// </summary>
    public async Task<(NetworkRouteKind Route, string Message, bool SetupRequired)> ConnectServerAsync(ServerEndpointConfig config, string? adminPassword = null, string? username = null)
    {
        var epoch = Interlocked.Increment(ref _connectionEpoch);
        StopReconnectLoop();
        CoreRepository.ConfigureServer(config);
        var route = await RouteManager.EvaluateRouteAsync(forceWan: false);
        if (epoch != Volatile.Read(ref _connectionEpoch)) return (NetworkRouteKind.Disconnected, "连接已变化", false);
        var targetUrl = RouteManager.ActiveBaseUrl;

        if (string.IsNullOrWhiteSpace(targetUrl))
        {
            return (route, "局域网与公网地址均不可达，请检查服务器是否启动。", false);
        }

        var effectiveToken = config.DeviceToken;
        var effectiveServerId = config.ServerId;

        if (!string.IsNullOrWhiteSpace(adminPassword))
        {
            // 用用户名/密码换取客户端专属设备令牌（POST /api/client/v1/auth），后续所有 /api/* 均复用该设备令牌
            var authRes = await CoreRepository.AuthWithPasswordAsync(targetUrl, adminPassword, Environment.MachineName, username: username);
            if (!authRes.Ok || string.IsNullOrWhiteSpace(authRes.Token))
            {
                return (NetworkRouteKind.Disconnected,
                    authRes.SetupRequired ? "服务器尚未设置管理密码，请先输入启动码完成初始化。" : $"认证失败：{authRes.Error}",
                    authRes.SetupRequired);
            }
            effectiveToken = authRes.Token;
            if (!string.IsNullOrWhiteSpace(authRes.ServerId))
            {
                effectiveServerId = authRes.ServerId;
            }
        }

        var finalCfg = config with
        {
            ServerId = effectiveServerId,
            DeviceToken = effectiveToken
        };

        if (epoch != Volatile.Read(ref _connectionEpoch)) return (NetworkRouteKind.Disconnected, "连接已变化", false);
        var previous = CurrentMe;
        NativeUpdates.Attach(null);
        LiveApiClient?.Dispose();
        CoreRepository.HomeControlAllowed = false;
        PlaybackStore.SetHomeControlAllowed(false);
        LiveApiClient = new HttpTrackFerryApiClient(targetUrl, bearerToken: effectiveToken, fallback: SandboxApiClient)
        {
            HomeControlAllowed = false,
            ExpectedServerId = effectiveServerId,
            ExperienceKnown = File.Exists(ExperienceMarker(effectiveServerId))
        };
        LiveApiClient.TokenRevoked += (sender, reason) => { if (ReferenceEquals(sender, ApiClient)) HandleTokenRevoked(reason); };
        LiveApiClient.ExperienceChanged += OnExperienceChanged;
        LiveApiClient.NetworkChanged += OnNetworkChanged;

        Interlocked.Exchange(ref _handlingTokenRevoked, 0);
        CoreRepository.ConfigureServer(finalCfg);
        CoreRepository.AttachApiClient(LiveApiClient);
        SaveServerConfig(finalCfg);

        ActiveRepository = CoreRepository;
        ApiClient = LiveApiClient;
        CurrentMe = ClientMeInfo.Unconfirmed;
        var connectedClient = LiveApiClient;
        var permissions = await ReadIdentityAsync(connectedClient);
        if (epoch != Volatile.Read(ref _connectionEpoch) || !IsCurrent(connectedClient))
            return (NetworkRouteKind.Disconnected, "账号已变化，请重新连接", false);
        if (previous.User.Id > 0 && (previous.User.Id != permissions.User.Id || previous.ServerId != permissions.ServerId))
            await PlaybackStore.ResetAccountAsync();
        if (!IsCurrent(connectedClient)) return (NetworkRouteKind.Disconnected, "账号已变化，请重新连接", false);
        PlaybackStore.SwitchRepository(ActiveRepository, RouteManager, ApiClient);
        await ApplyIdentityAsync(connectedClient, permissions, previous);
        if (!IsCurrent(connectedClient) || permissions.ExperienceMode == "unconfirmed")
            return (NetworkRouteKind.Disconnected, "暂时无法确认播放权限", false);
        NativeUpdates.Attach(connectedClient);
        CoreRepository.RefreshInBackground();

        var routeText = route == NetworkRouteKind.LanDirect ? "局域网直连（原音无损）" : "公网 HTTPS";
        var authHint = !string.IsNullOrWhiteSpace(effectiveToken)
            ? "已完成设备令牌鉴权（曲库与管理功能同步生效）"
            : "已连接但未提供令牌";
        return (route, $"已通过{routeText}连接，{authHint}。", false);
    }

    private static string ExperienceMarker(string serverId) => Path.Combine(Path.GetDirectoryName(ConnectionPath)!,
        "experience-" + Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(serverId))));

    private bool IsCurrent(HttpTrackFerryApiClient client) =>
        ReferenceEquals(client, ApiClient) && Volatile.Read(ref _handlingTokenRevoked) == 0;

    private async Task<ClientMeInfo> ReadIdentityAsync(HttpTrackFerryApiClient client)
    {
        var identity = await client.GetClientMeAsync();
        if (identity.ExperienceMode == "unconfirmed" && IsCurrent(client)) identity = await client.GetClientMeAsync();
        if (identity.ExperienceMode is "home_control" or "local_player" && IsCurrent(client))
        {
            client.ExpectedServerId = identity.ServerId;
            try { File.WriteAllText(ExperienceMarker(identity.ServerId), "1"); }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        }
        return identity;
    }

    private void SuspendHome(HttpTrackFerryApiClient client)
    {
        client.HomeControlAllowed = false;
        CoreRepository.HomeControlAllowed = false;
        PlaybackStore.SetHomeControlAllowed(false);
        client.StopLiveStream();
    }

    private async Task ApplyIdentityAsync(HttpTrackFerryApiClient client, ClientMeInfo identity, ClientMeInfo previous)
    {
        if (!IsCurrent(client)) return;
        if (MainWindow is { } window && !window.DispatcherQueue.HasThreadAccess)
        {
            var completed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            if (window.DispatcherQueue.TryEnqueue(async () =>
                {
                    try { await ApplyIdentityAsync(client, identity, previous); completed.TrySetResult(); }
                    catch (Exception error) { completed.TrySetException(error); }
                })) await completed.Task;
            return;
        }
        var resume = !client.HomeControlAllowed;
        CurrentMe = identity;
        Recent.Bind(identity);
        if (identity.User.Id > 0) SyncServerNetworkUrls(client, AddressesOf(identity));
        if (!identity.CanUseHomeControl)
        {
            SuspendHome(client);
            PlaybackStore.ForceLocalExperience();
        }
        else
        {
            PlaybackStore.SetHomeControlAllowed(true);
            CoreRepository.HomeControlAllowed = client.HomeControlAllowed = true;
            if (resume) _ = client.StartLiveStreamAsync();
        }
        if (previous.IsLocalPlayer != identity.IsLocalPlayer && previous.User.Id > 0)
            NativeUpdates.Attach(null);
        NativeUpdates.Attach(identity.User.Id > 0 ? client : null);
        if (identity.User.Id > 0) _ = client.RefreshSourceCatalogAsync();
        MainWindow?.ApplyExperience(previous, identity);
        RepositoryModeChanged?.Invoke(this, EventArgs.Empty);
    }

    private void OnExperienceChanged(object? sender, EventArgs args)
    {
        if (sender is not HttpTrackFerryApiClient client || !IsCurrent(client)) return;
        SuspendHome(client);
        MainWindow?.DispatcherQueue.TryEnqueue(async () => { if (IsCurrent(client)) await RefreshIdentityAsync(); });
    }

    public async Task RefreshIdentityAsync()
    {
        if (LiveApiClient is not { } client || !IsCurrent(client) || Interlocked.Exchange(ref _rechecking, 1) != 0) return;
        await _modeChange.WaitAsync();
        try
        {
            if (!IsCurrent(client)) return;
            var next = await ReadIdentityAsync(client);
            if (!IsCurrent(client)) return;
            if (next.User.Id > 0 && CurrentMe.User.Id > 0 && next.User.Id != CurrentMe.User.Id)
            {
                HandleTokenRevoked("账号已变化，请重新登录");
                return;
            }
            if (next.ExperienceMode != CurrentMe.ExperienceMode || next.CanChangeMode != CurrentMe.CanChangeMode ||
                client.HomeControlAllowed != next.CanUseHomeControl)
                await ApplyIdentityAsync(client, next, CurrentMe);
        }
        finally
        {
            Interlocked.Exchange(ref _rechecking, 0);
            _modeChange.Release();
        }
    }

    public async Task<ApiActionResult> SetExperienceAsync(string mode, CancellationToken ct = default)
    {
        if (LiveApiClient is null || IsSandboxMode)
            return new ApiActionResult(false, "当前没有可切换的已登录服务端");
        if (mode is not ("home_control" or "local_player"))
            return new ApiActionResult(false, "使用模式无效");
        if (!CurrentMe.CanChangeMode)
            return new ApiActionResult(false, "当前账号不能切换使用模式");

        if (!await _modeChange.WaitAsync(0, ct)) return new(false, "正在核验播放权限，请稍后重试");
        try
        {
            var client = LiveApiClient;
            if (!IsCurrent(client)) return new(false, "账号已变化，请重新连接");
            var previous = CurrentMe;
            SuspendHome(client);
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeout.CancelAfter(TimeSpan.FromSeconds(12));
            var saved = await client.SetExperienceAsync(mode, timeout.Token);
            if (!IsCurrent(client)) return new(false, "账号已变化，请重新连接");
            var refreshed = await ReadIdentityAsync(client);
            if (!IsCurrent(client)) return new(false, "账号已变化，请重新连接");
            await ApplyIdentityAsync(client, refreshed, previous);
            if (refreshed.ExperienceMode == "unconfirmed") return new(false, "暂时无法确认，点此重试");
            if (refreshed.ExperienceMode != mode) return new(false, saved.Ok ? "播放权限已变化" : saved.Message);
            return new(true, refreshed.IsLocalPlayer ? "已切换到纯听模式" : "已切换到全功能模式");
        }
        finally { _modeChange.Release(); }
    }

    /// <summary>
    /// 服务器首次初始化：提交启动码设置管理密码并立即换取设备令牌完成连接。
    /// </summary>
    public async Task<(NetworkRouteKind Route, string Message)> SetupAndConnectServerAsync(
        ServerEndpointConfig config,
        string setupCode,
        string adminPassword)
    {
        CoreRepository.ConfigureServer(config);
        var route = await RouteManager.EvaluateRouteAsync(forceWan: false);
        var targetUrl = RouteManager.ActiveBaseUrl;
        if (string.IsNullOrWhiteSpace(targetUrl))
        {
            return (route, "局域网与公网地址均不可达，请检查服务器是否启动。");
        }

        var setupRes = await CoreRepository.SetupAdminPasswordAsync(targetUrl, setupCode, adminPassword);
        if (!setupRes.Ok)
        {
            return (NetworkRouteKind.Disconnected, setupRes.Error);
        }

        var (connRoute, msg, _) = await ConnectServerAsync(config, adminPassword);
        return (connRoute, msg);
    }

    /// <summary>
    /// 供纯 6 位码配对或重启回连后，在设置页按需补充管理员 Cookie 会话。
    /// </summary>
    public async Task<ApiActionResult> LoginAdminSessionAsync(string adminPassword, CancellationToken ct = default)
    {
        if (LiveApiClient is null)
        {
            return new ApiActionResult(false, "当前处于本地沙盒模式，请先连接服务器。");
        }
        var res = await LiveApiClient.LoginAsync(adminPassword, ct);
        if (res.Ok)
        {
            RepositoryModeChanged?.Invoke(this, EventArgs.Empty);
        }
        return res;
    }

    public ServerEndpointConfig? LoadSavedServerConfig()
    {
        try
        {
            if (!File.Exists(ConnectionPath)) return null;
            var dto = JsonSerializer.Deserialize<SavedConnectionDto>(File.ReadAllText(ConnectionPath));
            if (dto is null || (string.IsNullOrWhiteSpace(dto.LanUrl) && string.IsNullOrWhiteSpace(dto.WanUrl)))
            {
                return null;
            }
            var lanQ = Enum.TryParse<AudioQuality>(dto.LanQuality, true, out var parsedLanQ)
                ? parsedLanQ
                : AudioQuality.Original;
            // 已有旧配置里保存过的 WanQuality（含 192k）原样保留；未设过的新配置默认 320k。
            var wanQ = !string.IsNullOrWhiteSpace(dto.WanQuality) && Enum.TryParse<AudioQuality>(dto.WanQuality, true, out var parsedWanQ)
                ? parsedWanQ
                : AudioQuality.High320;
            return new ServerEndpointConfig(
                ServerId: dto.ServerId ?? string.Empty,
                InstanceName: "TrackFerry",
                LanUrl: dto.LanUrl ?? string.Empty,
                WanUrl: dto.WanUrl ?? string.Empty,
                DeviceToken: dto.DeviceToken,
                LanQuality: lanQ,
                WanQuality: wanQ);
        }
        catch
        {
            return null;
        }
    }

    public void SaveServerConfig(ServerEndpointConfig config)
    {
        try
        {
            var dir = Path.GetDirectoryName(ConnectionPath);
            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
            File.WriteAllText(ConnectionPath, JsonSerializer.Serialize(new SavedConnectionDto
            {
                ServerId = config.ServerId,
                LanUrl = config.LanUrl,
                WanUrl = config.WanUrl,
                DeviceToken = config.DeviceToken,
                LanQuality = config.LanQuality.ToString(),
                WanQuality = config.WanQuality.ToString()
            }));
        }
        catch { }
    }

    private void SyncServerNetworkUrls(HttpTrackFerryApiClient client, ServerAddresses addresses)
    {
        if (IsSandboxMode || (LoadSavedServerConfig() ?? RouteManager.CurrentConfig) is not { } saved) return;
        SaveServerAddresses(saved, addresses.MergeInto(saved));
        _ = Task.Run(async () =>
        {
            try
            {
                // 本机已有在家地址时，新的确实连得上才换，免得把能用的换成连不上的
                if (addresses.Home.Length > 0 && LoadSavedServerConfig() is { } before &&
                    !string.Equals(addresses.Home, ServerAddresses.Clean(before.LanUrl), StringComparison.OrdinalIgnoreCase) &&
                    await RouteManager.ReachesAsync(addresses.Home, before.ServerId).ConfigureAwait(false) &&
                    IsCurrent(client) && LoadSavedServerConfig() is { } now)
                    SaveServerAddresses(now, now with { LanUrl = addresses.Home });
                if (IsCurrent(client)) await client.AckNetworkSyncAsync(LoadSavedServerConfig()?.WanUrl ?? "").ConfigureAwait(false);
            }
            catch { }
        });
    }

    private void SaveServerAddresses(ServerEndpointConfig saved, ServerEndpointConfig updated)
    {
        if (saved == updated) return;
        SaveServerConfig(updated);
        RouteManager.Configure(updated);
        CoreRepository.ConfigureServer(updated);
        // 正在用的地址已经不在了，重新选路；还在的话不打断
        var active = ServerAddresses.Clean(RouteManager.ActiveBaseUrl);
        if (active != ServerAddresses.Clean(updated.LanUrl) && active != ServerAddresses.Clean(updated.WanUrl))
            ScheduleRouteRecheck(delayMs: 0);
    }

    /// <summary>管理员在这台电脑上改完地址后，按服务端的结果更新本机。</summary>
    public async Task SyncServerAddressesAsync()
    {
        if (LiveApiClient is not { } client || !IsCurrent(client)) return;
        var me = await client.GetClientMeAsync();
        if (me.User.Id > 0 && IsCurrent(client)) SyncServerNetworkUrls(client, AddressesOf(me));
    }

    private static ServerAddresses AddressesOf(ClientMeInfo me) =>
        new(me.NetworkHomeUrl, me.NetworkAwayUrl, me.NetworkAwayRemoved ?? Array.Empty<string>());

    private void OnNetworkChanged(object? sender, ServerAddresses addresses)
    {
        if (sender is not HttpTrackFerryApiClient client) return;
        MainWindow?.DispatcherQueue.TryEnqueue(() => { if (IsCurrent(client)) SyncServerNetworkUrls(client, addresses); });
    }

    public void ClearSavedServerConfig()
    {
        try { if (File.Exists(ConnectionPath)) File.Delete(ConnectionPath); } catch { }
    }

    /// <summary>
    /// 启动初始化流程：
    /// - 显式指定演示参数时进沙盒；
    /// - 未配置过服务器或无有效令牌时，进入连接页，绝不偷偷进假数据；
    /// - 已配置过但暂时连不上时，保持真实数据的离线状态并启动后台定时重连。
    /// </summary>
    public async Task<StartupResolution> InitOnLaunchAsync(bool forceSandbox = false)
    {
        if (forceSandbox)
        {
            await EnterSandboxModeAsync();
            return StartupResolution.Sandbox;
        }

        var saved = LoadSavedServerConfig();
        if (saved is null || string.IsNullOrWhiteSpace(saved.DeviceToken))
        {
            ActiveRepository = CoreRepository;
            RepositoryModeChanged?.Invoke(this, EventArgs.Empty);
            return StartupResolution.NeedsConnection;
        }

        CoreRepository.ConfigureServer(saved);
        ActiveRepository = CoreRepository;

        var connected = await TryAutoReconnectAsync();
        if (connected)
        {
            return StartupResolution.Connected;
        }

        // 暂时连不上：保持真实数据的离线状态，绝不回落沙盒假数据，并定时尝试重连
        PlaybackStore.SwitchRepository(CoreRepository, RouteManager, ApiClient);
        RepositoryModeChanged?.Invoke(this, EventArgs.Empty);
        StartReconnectLoop();
        return StartupResolution.OfflineReconnectScheduled;
    }

    /// <summary>
    /// 尝试自动回连上次保存的服务器（使用保存的设备令牌）。
    /// </summary>
    public async Task<bool> TryAutoReconnectAsync()
    {
        var saved = LoadSavedServerConfig();
        if (saved is null || string.IsNullOrWhiteSpace(saved.DeviceToken)) return false;
        try
        {
            var (route, _, _) = await ConnectServerAsync(saved, adminPassword: null);
            return route is NetworkRouteKind.LanDirect or NetworkRouteKind.WanHttps;
        }
        catch
        {
            return false;
        }
    }

    private void StartReconnectLoop()
    {
        StopReconnectLoop();
        _reconnectLoopCts = new CancellationTokenSource();
        var ct = _reconnectLoopCts.Token;
        _ = Task.Run(async () =>
        {
            while (!ct.IsCancellationRequested)
            {
                try { await Task.Delay(TimeSpan.FromSeconds(12), ct).ConfigureAwait(false); }
                catch { break; }
                if (ct.IsCancellationRequested) break;
                var ok = await TryAutoReconnectAsync().ConfigureAwait(false);
                if (ok)
                {
                    MainWindow?.DispatcherQueue.TryEnqueue(() =>
                    {
                        MainWindow?.ShowToast("已重新连接到 TrackFerry 服务器");
                    });
                    break;
                }
            }
        }, ct);
    }

    private void StopReconnectLoop()
    {
        _reconnectLoopCts?.Cancel();
        _reconnectLoopCts?.Dispose();
        _reconnectLoopCts = null;
    }

    internal void HandleTokenRevoked(string reason)
    {
        if (Interlocked.Exchange(ref _handlingTokenRevoked, 1) != 0) return;
        Interlocked.Increment(ref _connectionEpoch);
        if (LiveApiClient is { } client) SuspendHome(client);
        _ = PlaybackStore.ResetAccountAsync();
        CurrentMe = ClientMeInfo.Unconfirmed;
        MainWindow?.DispatcherQueue.TryEnqueue(() => Recent.Bind(CurrentMe));

        StopReconnectLoop();
        LiveApiClient?.StopLiveStream();
        NativeUpdates.Attach(null);

        // 清除失效令牌但完整保留已填的局域网/公网地址，方便用户直接重登
        var saved = LoadSavedServerConfig();
        if (saved is not null)
        {
            var stripped = saved with { DeviceToken = null };
            SaveServerConfig(stripped);
            CoreRepository.ConfigureServer(stripped);
        }

        TokenRevoked?.Invoke(this, reason);
        MainWindow?.DispatcherQueue.TryEnqueue(() =>
        {
            MainWindow?.ShowToast(reason);
            MainWindow?.ShowLoginGate();
        });
    }

    public async Task<byte[]?> FetchAuthenticatedImageBytesAsync(string url, CancellationToken ct = default)
    {
        if (url.Contains("/api/client/v1/", StringComparison.OrdinalIgnoreCase))
        {
            return await CoreRepository.FetchAuthenticatedBytesAsync(url, ct);
        }
        if (LiveApiClient is not null)
        {
            return await LiveApiClient.DownloadBytesAsync(url, ct);
        }
        return await CoreRepository.FetchAuthenticatedBytesAsync(url, ct);
    }

    public async Task<string?> DownloadAuthenticatedAudioToFileAsync(
        string url,
        string destinationWithoutExt,
        string? fallbackExt,
        CancellationToken ct = default)
    {
        // 所有音频流（含 /api/client/v1/stream 和外部直链）均通过 CoreRepository 的 InfiniteTimeSpan 流式下载器落盘，
        // 彻底避免 15s 超时与大文件全量读入内存。
        return await CoreRepository.DownloadAuthenticatedAudioToFileAsync(url, destinationWithoutExt, fallbackExt, ct).ConfigureAwait(false);
    }

    private void LoadLocalPrefs()
    {
        try
        {
            if (!File.Exists(PrefsPath)) return;
            var dto = JsonSerializer.Deserialize<LocalPrefsDto>(File.ReadAllText(PrefsPath));
            if (dto is null) return;
            _minimizeToTrayOnClose = dto.MinimizeToTrayOnClose;
            _closeAction = dto.CloseAction is "tray" or "exit" ? dto.CloseAction : "ask";
            _trayHintShown = dto.TrayHintShown;
            _globalHotkeysEnabled = dto.GlobalHotkeysEnabled;
            if (dto.Shortcuts != null)
                _shortcuts = dto.Shortcuts.Where(pair => pair.Value.Valid(pair.Key.StartsWith("global-")))
                    .ToDictionary(pair => pair.Key, pair => pair.Value);
            _libraryKinds = dto.LibraryKinds;
            _libraryServer = dto.LibraryServer;
            _waterStageEnabled = dto.WaterStageEnabled;
            Eq = dto.Eq is { } saved
                ? (saved with { Bypassed = false }).Sanitized()
                // 旧版 5 段配置：频点对不上，预设名还在就换成新版同名预设，手调的回到原声
                : EqSettings.Flat.WithPreset(EqPresets.FindById(dto.EqPresetId ?? "") ?? EqPresets.BuiltIn[0]) with { Enabled = dto.EqEnabled };
            LyricsColorPresetId = string.IsNullOrWhiteSpace(dto.LyricsColorPresetId) ? "tidal" : dto.LyricsColorPresetId;
            LyricsFontSize = dto.LyricsFontSize >= 22f && dto.LyricsFontSize <= 46f ? dto.LyricsFontSize : 30f;
            LyricsSingleLine = dto.LyricsSingleLine;
            LyricsShowTranslation = dto.LyricsShowTranslation;
            LyricsEnableOutline = dto.LyricsEnableOutline;
            _stageCoverStyle = StageStyles.Resolve(StageStyles.Covers, dto.StageCoverStyle);
            _stageWaveStyle = StageStyles.Resolve(StageStyles.Waves, dto.StageWaveStyle);
            _lyricsStyle = StageStyles.Resolve(StageStyles.Lyrics, dto.LyricsStyle);
            _stageScene = StageStyles.Resolve(StageStyles.Scenes, dto.StageScene);
        }
        catch { }
    }

    private void SaveLocalPrefs()
    {
        try
        {
            var dir = Path.GetDirectoryName(PrefsPath);
            if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
            File.WriteAllText(PrefsPath, JsonSerializer.Serialize(new LocalPrefsDto
            {
                MinimizeToTrayOnClose = _minimizeToTrayOnClose,
                CloseAction = _closeAction,
                TrayHintShown = _trayHintShown,
                GlobalHotkeysEnabled = _globalHotkeysEnabled,
                Shortcuts = _shortcuts,
                LibraryKinds = _libraryKinds,
                LibraryServer = _libraryServer,
                WaterStageEnabled = _waterStageEnabled,
                Eq = Eq with { Bypassed = false },
                LyricsColorPresetId = LyricsColorPresetId,
                LyricsFontSize = LyricsFontSize,
                LyricsSingleLine = LyricsSingleLine,
                LyricsShowTranslation = LyricsShowTranslation,
                LyricsEnableOutline = LyricsEnableOutline,
                StageCoverStyle = _stageCoverStyle,
                StageWaveStyle = _stageWaveStyle,
                LyricsStyle = _lyricsStyle,
                StageScene = _stageScene
            }));
        }
        catch { }
    }

    public void ShowMainWindow()
    {
        if (MainWindow is null) return;
        TrayIcon?.RestoreFromTray();
        MainWindow.Activate();
    }

    public void ToggleMiniPlayer()
    {
        if (MiniPlayerWindow is null)
        {
            MiniPlayerWindow = new MiniPlayerWindow();
            MiniPlayerWindow.Closed += (_, _) => MiniPlayerWindow = null;
            MiniPlayerWindow.Activate();
        }
        else
        {
            MiniPlayerWindow.Close();
            MiniPlayerWindow = null;
            ShowMainWindow();
        }
    }

    public void OpenDetachedQueueWindow()
    {
        if (DetachedQueueWindow is null)
        {
            DetachedQueueWindow = new DetachedQueueWindow();
            DetachedQueueWindow.Closed += (_, _) => DetachedQueueWindow = null;
        }
        DetachedQueueWindow.Activate();
    }

    public void ToggleDesktopLyrics()
    {
        if (DesktopLyricsWindow is null) return;
        if (DesktopLyricsWindow.IsVisible && DesktopLyricsWindow.IsLocked)
        {
            DesktopLyricsWindow.SetLocked(false);
            SyncTrayLyricsState();
            MainWindow?.ShowToast("桌面歌词已解锁，可拖动与换色");
            return;
        }
        DesktopLyricsWindow.ToggleVisible();
        if (DesktopLyricsWindow.IsVisible && DesktopLyricsWindow.IsLocked)
        {
            DesktopLyricsWindow.SetLocked(false);
        }
        SyncTrayLyricsState();
    }

    public void ToggleDesktopLyricsLock()
    {
        if (DesktopLyricsWindow is null) return;
        if (!DesktopLyricsWindow.IsVisible)
        {
            DesktopLyricsWindow.SetVisible(true);
            DesktopLyricsWindow.SetLocked(false);
            SyncTrayLyricsState();
            return;
        }
        var nextLock = !DesktopLyricsWindow.IsLocked;
        DesktopLyricsWindow.SetLocked(nextLock);
        SyncTrayLyricsState();
        MainWindow?.ShowToast(nextLock
            ? "桌面歌词已锁定，鼠标移到歌词顶部中央可解锁"
            : "桌面歌词已解锁");
    }

    public void SyncTrayLyricsState()
    {
        if (TrayIcon is null || DesktopLyricsWindow is null) return;
        TrayIcon.IsDesktopLyricsVisible = DesktopLyricsWindow.IsVisible;
        TrayIcon.IsDesktopLyricsLocked = DesktopLyricsWindow.IsLocked;
    }

    public bool IsExiting { get; private set; }

    public void ExitApplication()
    {
        if (IsExiting) return;
        IsExiting = true;
        _minimizeToTrayOnClose = false;
        Dispose();
        Microsoft.UI.Xaml.Application.Current.Exit();
    }

    public void Dispose()
    {
        StopReconnectLoop();
        DesktopLyricsWindow?.Dispose();
        MiniPlayerWindow?.Close();
        DetachedQueueWindow?.Close();
        TrayIcon?.Dispose();
        Hotkeys?.Dispose();
        Smtc?.Dispose();
        PlaybackStore.Dispose();
        AudioEngine.Dispose();
        CoreRepository.Dispose();
        NativeUpdates.Dispose();
        LiveApiClient?.Dispose();
    }
}
