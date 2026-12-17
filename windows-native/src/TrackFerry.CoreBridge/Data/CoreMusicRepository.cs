using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using TrackFerry.CoreBridge.Lyrics;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Data;

/// <summary>
/// 正式连接仓储（1:1 对齐 Go internal/api/client*.go）：
/// - 优先与 Rust tf_core.dll 通信，同时完整实现 /api/client/v1/* 分页同步、双鉴权配对、全量搜索、热评、榜单、输出与接力；
/// - 真实连服时不再混用沙盒假数据，仅在未连服时提供本地演示仓储兜底。
/// </summary>
public sealed partial class CoreMusicRepository : IMusicRepository, IDisposable
{
    private static readonly JsonSerializerOptions s_jsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
    };

    private readonly SafeTfCoreHandle? _coreHandle;
    private readonly SandboxMusicRepository _fallback;
    private readonly NetworkRouteManager _routeManager;
    private readonly string _dataDirectory;
    private string _mediaRoot;
    public string MediaRoot => _mediaRoot;
    public string StreamCacheDirectory => Path.Combine(_mediaRoot, "stream-cache");
    private string LocationFile => Path.Combine(_dataDirectory, "media-location.txt");
    private readonly string _deviceName;
    private readonly HttpClient _http;
    private readonly HttpClient _mediaHttp;
    private ITrackFerryApiClient? _apiClient;
    private ServerEndpointConfig? _serverConfig;
    private bool _disposed;

    // 增量分页同步状态与持久化快照（失败时完整保留原曲库，不留下残缺数据）
    private readonly SemaphoreSlim _syncGate = new(1, 1);
    private DateTimeOffset _lastSyncAt = DateTimeOffset.MinValue;
    private long _syncVersion;
    private string _catalogTag = string.Empty;
    private List<TrackItem> _cachedTracks = new();
    private List<AlbumItem> _cachedAlbums = new();
    private List<ArtistItem> _cachedArtists = new();
    private HashSet<string> _favoriteTrackIds = new(StringComparer.OrdinalIgnoreCase);
    private string? _deviceToken;
    private int _revocationNotified;
    private bool _snapshotLoaded;
    private volatile bool _homeControlAllowed = true;
    public bool HomeControlAllowed
    {
        get => _homeControlAllowed;
        set => _homeControlAllowed = value;
    }

    private sealed class LibrarySnapshotDto
    {
        public string ServerKey { get; set; } = string.Empty;
        public long Version { get; set; }
        public string CatalogTag { get; set; } = string.Empty;
        public List<TrackItem> Tracks { get; set; } = new();
        public List<AlbumItem> Albums { get; set; } = new();
        public List<ArtistItem> Artists { get; set; } = new();
    }

    public event EventHandler<string>? TokenRevoked;

    /// <summary>后台同步拿到了新曲目、专辑或歌单时触发（在线程池上），页面收到后自己重画。</summary>
    public event EventHandler? LibraryChanged;

    private Task _snapshotTask = Task.CompletedTask;
    private int _backgroundSyncing;
    private List<PlaylistItem>? _cachedPlaylists;
    private int _playlistsRefreshing;
    /// <summary>本机改了歌单（新建、加歌）后丢掉缓存，下次直接读新的。</summary>
    private void ForgetPlaylists() => _cachedPlaylists = null;

    public void NotifyPlaylistsChanged()
    {
        ForgetPlaylists();
        LibraryChanged?.Invoke(this, EventArgs.Empty);
    }

    public bool HasNativeCore => _coreHandle is not null && !_coreHandle.IsInvalid;
    // 正式连接仓储永不自动退回沙盒假数据；演示模式只能由用户主动切换到 SandboxMusicRepository。
    public bool IsSandboxMode => false;
    public long SyncVersion => _syncVersion;
    public string CatalogTag => _catalogTag;
    public FaultInjectionConfig FaultConfig => _fallback.FaultConfig;

    private string LibrarySnapshotPath => Path.Combine(_dataDirectory, "library-snapshot.json");

    public CoreMusicRepository(
        string dataDirectory,
        string deviceName,
        NetworkRouteManager routeManager,
        SandboxMusicRepository? fallback = null)
    {
        _dataDirectory = string.IsNullOrWhiteSpace(dataDirectory) ? AppContext.BaseDirectory : dataDirectory;
        _mediaRoot = _dataDirectory;
        try
        {
            if (File.Exists(LocationFile))
            {
                var saved = File.ReadAllText(LocationFile);
                if (Path.IsPathFullyQualified(saved) && Directory.Exists(saved)) _mediaRoot = saved;
            }
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
        _deviceName = string.IsNullOrWhiteSpace(deviceName) ? Environment.MachineName : deviceName;
        _routeManager = routeManager;
        _fallback = fallback ?? new SandboxMusicRepository();
        _http = new HttpClient { Timeout = TimeSpan.FromSeconds(15) };
        _mediaHttp = new HttpClient { Timeout = Timeout.InfiniteTimeSpan };

        if (TfCoreNative.IsAvailable)
        {
            var ptr = TfCoreNative.tf_core_create(dataDirectory);
            if (ptr != IntPtr.Zero)
            {
                _coreHandle = new SafeTfCoreHandle(ptr);
            }
        }
    }

    public bool ConfigureServer(ServerEndpointConfig config)
    {
        var prevServerKey = CurrentServerKey();
        _serverConfig = config;
        _deviceToken = string.IsNullOrWhiteSpace(config.DeviceToken) ? null : config.DeviceToken.Trim();
        Interlocked.Exchange(ref _revocationNotified, 0);
        _routeManager.Configure(config);

        var nextServerKey = CurrentServerKey();
        if (!string.Equals(prevServerKey, nextServerKey, StringComparison.OrdinalIgnoreCase))
        {
            _lastSyncAt = DateTimeOffset.MinValue;
            _syncVersion = 0;
            _mirrorTrackCount = 0;
            _catalogTag = string.Empty;
            // 换新列表而不是原地清空：后台读快照或同步的线程可能还拿着旧列表
            _cachedTracks = new List<TrackItem>();
            _cachedAlbums = new List<AlbumItem>();
            _cachedArtists = new List<ArtistItem>();
            _favoriteTrackIds.Clear();
            _cachedPlaylists = null;
            _snapshotLoaded = false;
            StartSnapshotLoad(nextServerKey);
        }
        else if (!_snapshotLoaded)
        {
            StartSnapshotLoad(nextServerKey);
        }

        // 严禁把令牌写入 HttpClient.DefaultRequestHeaders，改为每个请求按同源 Origin 动态附带。
        _http.DefaultRequestHeaders.Authorization = null;
        _mediaHttp.DefaultRequestHeaders.Authorization = null;

        if (!HasNativeCore) return true;

        var profileJson = JsonSerializer.Serialize(new
        {
            id = string.IsNullOrWhiteSpace(config.ServerId) ? "default" : config.ServerId,
            name = string.IsNullOrWhiteSpace(config.InstanceName) ? "TrackFerry" : config.InstanceName,
            lan_url = string.IsNullOrWhiteSpace(config.LanUrl) ? null : config.LanUrl.TrimEnd('/'),
            wan_url = string.IsNullOrWhiteSpace(config.WanUrl) ? null : config.WanUrl.TrimEnd('/'),
            server_id = string.IsNullOrWhiteSpace(config.ServerId) ? null : config.ServerId,
            token = string.IsNullOrWhiteSpace(config.DeviceToken) ? null : config.DeviceToken.Trim(),
            device_id = $"win-{_deviceName}",
            device_name = _deviceName,
            device_kind = "desktop",
            lan_quality = "original",
            wan_quality = config.WanQuality switch
            {
                AudioQuality.Original => "original",
                AudioQuality.High320 => "320",
                AudioQuality.Low128 => "128",
                _ => "192"
            },
            manual_quality_override = (string?)null
        });

        var resp = TfCoreNative.ConsumeJsonString(TfCoreNative.tf_core_configure_server(_coreHandle!, profileJson));
        return IsEnvelopeOk(resp);
    }

    // ==================== P1: 客户端认证与 6 位码配对（严格对齐 internal/api/client_auth.go） ====================

    public sealed record ServerProbeStatus(
        bool Reachable,
        bool SetupRequired,
        string ServerId,
        string InstanceName,
        string Version,
        string Error,
        bool MultiUser = false,
        bool SupportsUsers = false);

    /// <summary>
    /// 探测指定地址是否为 TrackFerry 服务端以及是否尚未初始化管理密码（setup_required）、是否启用多用户。
    /// </summary>
    public async Task<ServerProbeStatus> ProbeServerStatusAsync(string baseUrl, CancellationToken ct = default)
    {
        var clean = baseUrl.Trim().TrimEnd('/');
        if (string.IsNullOrWhiteSpace(clean))
        {
            return new ServerProbeStatus(false, false, "", "", "", "服务器地址不能为空");
        }
        try
        {
            using var pingReq = new HttpRequestMessage(HttpMethod.Get, $"{clean}/api/client/v1/ping");
            using var pingResp = await _http.SendAsync(pingReq, ct).ConfigureAwait(false);
            if (!pingResp.IsSuccessStatusCode)
            {
                return new ServerProbeStatus(false, false, "", "", "", $"服务器响应 {(int)pingResp.StatusCode}");
            }
            var pingText = await pingResp.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            using var pingDoc = JsonDocument.Parse(pingText);
            var pr = pingDoc.RootElement;
            var serverId = GetStr(pr, "server_id") ?? "";
            var name = GetStr(pr, "name") ?? "TrackFerry";
            var version = GetStr(pr, "version") ?? "";
            var multiUser = GetBool(pr, "multi_user");
            var supportsUsers = pr.TryGetProperty("capabilities", out var capsEl) &&
                                capsEl.ValueKind == JsonValueKind.Object &&
                                GetBool(capsEl, "users");

            var setupRequired = false;
            try
            {
                using var sessReq = new HttpRequestMessage(HttpMethod.Get, $"{clean}/api/session");
                using var sessResp = await _http.SendAsync(sessReq, ct).ConfigureAwait(false);
                if (sessResp.IsSuccessStatusCode)
                {
                    var sessText = await sessResp.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
                    using var sessDoc = JsonDocument.Parse(sessText);
                    setupRequired = GetBool(sessDoc.RootElement, "setup_required");
                    if (!multiUser) multiUser = GetBool(sessDoc.RootElement, "multi_user");
                }
            }
            catch { }

            return new ServerProbeStatus(true, setupRequired, serverId, name, version, "", multiUser, supportsUsers);
        }
        catch (Exception ex)
        {
            return new ServerProbeStatus(false, false, "", "", "", $"无法连接服务器：{ex.Message}");
        }
    }

    /// <summary>
    /// 首次初始化服务端管理密码（POST /api/setup，携带启动码与新密码）。
    /// </summary>
    public async Task<(bool Ok, string Error)> SetupAdminPasswordAsync(
        string baseUrl,
        string setupCode,
        string password,
        CancellationToken ct = default)
    {
        try
        {
            var url = $"{baseUrl.Trim().TrimEnd('/')}/api/setup";
            using var req = new HttpRequestMessage(HttpMethod.Post, url)
            {
                Content = new StringContent(
                    JsonSerializer.Serialize(new { setup_code = setupCode.Trim(), password }),
                    Encoding.UTF8,
                    "application/json")
            };
            req.Headers.Add("X-Requested-With", "trackferry");
            using var resp = await _http.SendAsync(req, ct).ConfigureAwait(false);
            var text = await resp.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            if (!resp.IsSuccessStatusCode)
            {
                return (false, ExtractServerError(text) ?? $"设置管理密码失败 ({(int)resp.StatusCode})");
            }
            return (true, string.Empty);
        }
        catch (Exception ex)
        {
            return (false, $"请求失败：{ex.Message}");
        }
    }

    public async Task<(bool Ok, string? Token, string? ServerId, string Error, bool SetupRequired)> AuthWithPasswordAsync(
        string baseUrl,
        string adminPassword,
        string deviceName,
        CancellationToken ct = default,
        string? username = null)
    {
        try
        {
            var url = $"{baseUrl.TrimEnd('/')}/api/client/v1/auth";
            var payload = new Dictionary<string, object?>
            {
                ["password"] = adminPassword,
                ["device_name"] = string.IsNullOrWhiteSpace(deviceName) ? _deviceName : deviceName.Trim(),
                ["platform"] = "desktop",
                ["os_version"] = Environment.OSVersion.VersionString,
                ["app_version"] = "1.20.0"
            };
            if (!string.IsNullOrWhiteSpace(username))
            {
                payload["username"] = username.Trim();
            }
            using var req = new HttpRequestMessage(HttpMethod.Post, url)
            {
                Content = new StringContent(JsonSerializer.Serialize(payload), Encoding.UTF8, "application/json")
            };
            using var resp = await _http.SendAsync(req, ct).ConfigureAwait(false);
            var text = await resp.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            if (!resp.IsSuccessStatusCode)
            {
                var setupReq = (int)resp.StatusCode == 409 &&
                               text.Contains("setup_required", StringComparison.OrdinalIgnoreCase);
                var err = ExtractServerError(text) ?? $"认证失败 ({(int)resp.StatusCode})";
                return (false, null, null, err, setupReq);
            }
            using var doc = JsonDocument.Parse(text);
            var r = doc.RootElement;
            return (true, GetStr(r, "token"), GetStr(r, "server_id"), string.Empty, false);
        }
        catch (Exception ex)
        {
            return (false, null, null, $"连接失败：{ex.Message}", false);
        }
    }

    public async Task<(bool Ok, string? PairId, string? Code, string Error)> StartSixDigitPairAsync(string baseUrl, string deviceName, CancellationToken ct = default)
    {
        try
        {
            var url = $"{baseUrl.TrimEnd('/')}/api/client/v1/pair";
            var payload = new
            {
                device_name = string.IsNullOrWhiteSpace(deviceName) ? _deviceName : deviceName.Trim(),
                platform = "desktop",
                os_version = Environment.OSVersion.VersionString,
                app_version = "1.20.0"
            };
            using var req = new HttpRequestMessage(HttpMethod.Post, url)
            {
                Content = new StringContent(JsonSerializer.Serialize(payload), Encoding.UTF8, "application/json")
            };
            using var resp = await _http.SendAsync(req, ct).ConfigureAwait(false);
            var text = await resp.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            if (!resp.IsSuccessStatusCode)
            {
                return (false, null, null, ExtractServerError(text) ?? $"发起配对失败 ({(int)resp.StatusCode})");
            }
            using var doc = JsonDocument.Parse(text);
            var r = doc.RootElement;
            return (true, GetStr(r, "id"), GetStr(r, "code"), string.Empty);
        }
        catch (Exception ex)
        {
            return (false, null, null, $"请求失败：{ex.Message}");
        }
    }

    public async Task<(string Status, string? Token, string? ServerId)> PollSixDigitPairAsync(string baseUrl, string pairId, CancellationToken ct = default)
    {
        try
        {
            var url = $"{baseUrl.TrimEnd('/')}/api/client/v1/pair/{Uri.EscapeDataString(pairId)}";
            using var resp = await _http.GetAsync(url, ct).ConfigureAwait(false);
            if (!resp.IsSuccessStatusCode) return ("failed", null, null);
            var text = await resp.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            using var doc = JsonDocument.Parse(text);
            var r = doc.RootElement;
            return (GetStr(r, "status") ?? "pending", GetStr(r, "token"), GetStr(r, "server_id"));
        }
        catch
        {
            return ("pending", null, null);
        }
    }

    public void UpdateFaultConfig(FaultInjectionConfig config) => _fallback.UpdateFaultConfig(config);

    private string? ActiveBaseUrl => _routeManager.ActiveBaseUrl?.TrimEnd('/');

    private List<Uri> AllowedServerOrigins()
    {
        var origins = new List<Uri>(3);
        void Add(string? raw)
        {
            var uri = ServerAuthGuard.TryParseOrigin(raw);
            if (uri is not null && !ServerAuthGuard.IsSameOriginOfAny(uri, origins))
            {
                origins.Add(uri);
            }
        }
        Add(ActiveBaseUrl);
        Add(_serverConfig?.LanUrl);
        Add(_serverConfig?.WanUrl);
        return origins;
    }

    private (HttpRequestMessage Req, string? SentToken) CreateAuthorizedRequest(HttpMethod method, string fullUrl)
    {
        var req = new HttpRequestMessage(method, fullUrl);
        var sent = ServerAuthGuard.AttachBearerIfSameOrigin(req, _deviceToken, AllowedServerOrigins());
        return (req, sent);
    }

    public string? GetStreamBearer(string url)
    {
        var (request, bearer) = CreateAuthorizedRequest(HttpMethod.Get, url);
        request.Dispose();
        return bearer;
    }

    public string StreamCacheNamespace => CurrentServerKey();

    private void CheckTokenRejection(HttpResponseMessage resp, string? sentToken)
    {
        if (ServerAuthGuard.IsTokenRejection(resp, sentToken, _deviceToken, AllowedServerOrigins()))
        {
            if (Interlocked.Exchange(ref _revocationNotified, 1) == 0)
            {
                TokenRevoked?.Invoke(this, "此设备已被移除或登录已失效，请重新登录。");
            }
        }
    }

    private async Task<JsonDocument?> GetClientV1Async(string path, CancellationToken ct)
    {
        var baseUrl = ActiveBaseUrl;
        if (string.IsNullOrWhiteSpace(baseUrl)) return null;
        try
        {
            var (req, sentToken) = CreateAuthorizedRequest(HttpMethod.Get, $"{baseUrl}{path}");
            using (req)
            using (var resp = await _http.SendAsync(req, ct).ConfigureAwait(false))
            {
                CheckTokenRejection(resp, sentToken);
                if (!resp.IsSuccessStatusCode) return null;
                var text = await resp.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
                return string.IsNullOrWhiteSpace(text) ? null : JsonDocument.Parse(text);
            }
        }
        catch
        {
            return null;
        }
    }

    private async Task<(bool Ok, string Body)> SendClientV1Async(HttpMethod method, string path, object? body, CancellationToken ct, bool waitForConfirmation = false)
    {
        var baseUrl = ActiveBaseUrl;
        if (string.IsNullOrWhiteSpace(baseUrl)) return (false, string.Empty);
        try
        {
            var (req, sentToken) = CreateAuthorizedRequest(method, $"{baseUrl}{path}");
            using (req)
            {
                if (body is not null)
                {
                    req.Content = new StringContent(JsonSerializer.Serialize(body), Encoding.UTF8, "application/json");
                }
                using var timeout = waitForConfirmation ? CancellationTokenSource.CreateLinkedTokenSource(ct) : null;
                timeout?.CancelAfter(TimeSpan.FromSeconds(35));
                using var resp = await (waitForConfirmation ? _mediaHttp : _http).SendAsync(req, timeout?.Token ?? ct).ConfigureAwait(false);
                CheckTokenRejection(resp, sentToken);
                var text = await resp.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
                return (waitForConfirmation ? resp.StatusCode == System.Net.HttpStatusCode.OK : resp.IsSuccessStatusCode, text);
            }
        }
        catch
        {
            return (false, string.Empty);
        }
    }

    // ==================== P9: 版本号增量同步 + catalog_tag + 失败保留原曲库 ====================

    private string CurrentServerKey()
    {
        if (!string.IsNullOrWhiteSpace(_serverConfig?.ServerId)) return _serverConfig.ServerId.Trim();
        if (!string.IsNullOrWhiteSpace(_serverConfig?.LanUrl)) return _serverConfig.LanUrl.Trim().TrimEnd('/');
        if (!string.IsNullOrWhiteSpace(_serverConfig?.WanUrl)) return _serverConfig.WanUrl.Trim().TrimEnd('/');
        return "default";
    }

    /// <summary>整份曲库快照可能有几十 MB，放到线程池上读，不卡界面；取数前会先等它读完。</summary>
    private void StartSnapshotLoad(string expectedServerKey)
    {
        _snapshotLoaded = true;
        _snapshotTask = Task.Run(() =>
        {
            var sqlite = OpenMirror(expectedServerKey);
            if (sqlite is null) TryLoadLibrarySnapshot(expectedServerKey);
            else LoadMirrorMetadata(sqlite, expectedServerKey);
            // 页面可能在快照读完前就取过一次空数据，读完通知它们重画
            if (CachedLibraryCount > 0) LibraryChanged?.Invoke(this, EventArgs.Empty);
        });
    }

    private void TryLoadLibrarySnapshot(string expectedServerKey)
    {
        _snapshotLoaded = true;
        try
        {
            if (!File.Exists(LibrarySnapshotPath)) return;
            var dto = JsonSerializer.Deserialize<LibrarySnapshotDto>(File.ReadAllText(LibrarySnapshotPath));
            if (dto is null || !string.Equals(dto.ServerKey, expectedServerKey, StringComparison.OrdinalIgnoreCase)) return;
            _syncVersion = dto.Version;
            _catalogTag = dto.CatalogTag ?? string.Empty;
            _cachedTracks = dto.Tracks ?? new List<TrackItem>();
            _cachedAlbums = dto.Albums ?? new List<AlbumItem>();
            _cachedArtists = dto.Artists ?? new List<ArtistItem>();
            _favoriteTrackIds = _cachedTracks.Where(t => t.IsFavorite).Select(t => t.Id).ToHashSet(StringComparer.OrdinalIgnoreCase);
        }
        catch { }
    }

    private void SaveLibrarySnapshot()
    {
        try
        {
            Directory.CreateDirectory(_dataDirectory);
            var dto = new LibrarySnapshotDto
            {
                ServerKey = CurrentServerKey(),
                Version = _syncVersion,
                CatalogTag = _catalogTag,
                Tracks = _cachedTracks,
                Albums = _cachedAlbums,
                Artists = _cachedArtists
            };
            var tmp = LibrarySnapshotPath + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(dto));
            File.Move(tmp, LibrarySnapshotPath, overwrite: true);
        }
        catch { }
    }

    public async Task<bool> SyncLibraryNowAsync(bool forceFull = false, CancellationToken ct = default)
    {
        if (forceFull)
        {
            await _syncGate.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                _lastSyncAt = DateTimeOffset.MinValue;
            }
            finally
            {
                _syncGate.Release();
            }
        }
        return await EnsureLibrarySyncedInternalAsync(forceFull, ct).ConfigureAwait(false);
    }

    private Task EnsureLibrarySyncedAsync(CancellationToken ct) =>
        EnsureLibrarySyncedInternalAsync(forceFull: false, ct, allowStale: true);

    /// <summary>
    /// 手里有曲库时先把它交出去、后台去同步（同步到新东西再发 LibraryChanged）；
    /// 只有一首都没有时才等网络。这样打开和切页都不用等同步。
    /// </summary>
    private async Task<bool> EnsureLibrarySyncedInternalAsync(bool forceFull, CancellationToken ct, bool allowStale = false)
    {
        if (!_snapshotLoaded)
        {
            StartSnapshotLoad(CurrentServerKey());
        }
        await _snapshotTask.ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(ActiveBaseUrl)) return false;
        var serverKey = CurrentServerKey();
        if (OpenMirror(serverKey) is { } mirror)
        {
            return await SyncMirrorAsync(mirror, serverKey, forceFull, allowStale, ct).ConfigureAwait(false);
        }
        if (!forceFull && _cachedTracks.Count > 0 && DateTimeOffset.UtcNow - _lastSyncAt < TimeSpan.FromSeconds(45))
        {
            return true;
        }
        if (allowStale && !forceFull && _cachedTracks.Count > 0)
        {
            StartBackgroundSync();
            return true;
        }

        await _syncGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            if (!forceFull && _cachedTracks.Count > 0 && DateTimeOffset.UtcNow - _lastSyncAt < TimeSpan.FromSeconds(45))
            {
                return true;
            }

            var startSince = forceFull ? 0L : _syncVersion;
            // 手里没有专辑或歌手（旧快照、上次被清空）时不报标记，让服务端把整份目录重发一次
            var sentCatalog = forceFull || _cachedAlbums.Count == 0 || _cachedArtists.Count == 0 ? string.Empty : _catalogTag;
            var isFullSync = startSince == 0L;

            // 在临时副本中完成整轮增量/全量同步；任何一页失败直接返回 false，绝不污染已有曲库。
            var stagingMap = isFullSync
                ? new Dictionary<string, TrackItem>(StringComparer.OrdinalIgnoreCase)
                : _cachedTracks.ToDictionary(t => t.Id, StringComparer.OrdinalIgnoreCase);
            var stagingOrder = isFullSync
                ? new List<string>()
                : _cachedTracks.Select(t => t.Id).ToList();
            List<AlbumItem>? nextAlbums = null;
            List<ArtistItem>? nextArtists = null;
            var nextCatalogTag = _catalogTag;
            var nextVersion = _syncVersion;

            long cursor = 0;
            const int maxPages = 120;
            var completed = false;

            for (var page = 0; page < maxPages; page++)
            {
                var qs = new StringBuilder($"/api/client/v1/library/sync?since={startSince}&limit=1000");
                if (cursor > 0) qs.Append("&cursor=").Append(cursor);
                if (!string.IsNullOrEmpty(sentCatalog)) qs.Append("&catalog=").Append(Uri.EscapeDataString(sentCatalog));

                JsonDocument? doc = null;
                for (var attempt = 0; attempt < 3 && doc is null; attempt++)
                {
                    if (attempt > 0) await Task.Delay(250 * attempt, ct).ConfigureAwait(false);
                    doc = await GetClientV1Async(qs.ToString(), ct).ConfigureAwait(false);
                    if (Volatile.Read(ref _revocationNotified) == 1) return false;
                }

                // 单页重试后仍失败：立即放弃本轮临时数据，完整保留原曲库！
                if (doc is null) return false;

                using (doc)
                {
                    var root = doc.RootElement;
                    var pageVersion = GetLong(root, "version", nextVersion);
                    if (pageVersion > nextVersion) nextVersion = pageVersion;

                    if (root.TryGetProperty("tracks", out var tArr) && tArr.ValueKind == JsonValueKind.Array)
                    {
                        var batch = ParseClientTracks(tArr);
                        foreach (var t in batch)
                        {
                            if (!stagingMap.ContainsKey(t.Id))
                            {
                                stagingOrder.Add(t.Id);
                            }
                            stagingMap[t.Id] = t;
                        }
                    }

                    if (root.TryGetProperty("deleted_track_ids", out var delArr) && delArr.ValueKind == JsonValueKind.Array)
                    {
                        foreach (var el in delArr.EnumerateArray())
                        {
                            var delId = el.ValueKind == JsonValueKind.Number
                                ? el.GetInt64().ToString()
                                : el.GetString();
                            if (!string.IsNullOrWhiteSpace(delId))
                            {
                                stagingMap.Remove(delId);
                            }
                        }
                    }

                    // 专辑和歌手只在带 catalog_tag 的那一页里：全量同步是第一页，增量同步是最后一页。
                    // 其余页、以及标记和手里一样时，服务端发的是空清单，不能拿来覆盖，否则曲库墙清零。
                    var tag = GetStr(root, "catalog_tag");
                    if (!string.IsNullOrWhiteSpace(tag))
                    {
                        if (tag != sentCatalog)
                        {
                            nextAlbums = root.TryGetProperty("albums", out var albArr) && albArr.ValueKind == JsonValueKind.Array
                                ? ParseClientAlbums(albArr) : new List<AlbumItem>();
                            nextArtists = root.TryGetProperty("artists", out var artArr) && artArr.ValueKind == JsonValueKind.Array
                                ? ParseClientArtists(artArr) : new List<ArtistItem>();
                        }
                        nextCatalogTag = tag;
                    }

                    var hasMore = GetBool(root, "has_more");
                    var nextCursor = GetLong(root, "next_cursor");
                    if (!hasMore || nextCursor <= cursor)
                    {
                        completed = true;
                        break;
                    }
                    cursor = nextCursor;
                }
            }

            if (!completed) return false;

            var mergedTracks = new List<TrackItem>(stagingMap.Count);
            var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var id in stagingOrder)
            {
                if (seen.Add(id) && stagingMap.TryGetValue(id, out var item))
                {
                    mergedTracks.Add(item);
                }
            }

            _cachedTracks = mergedTracks;
            if (nextAlbums is not null) _cachedAlbums = nextAlbums;
            if (nextArtists is not null) _cachedArtists = nextArtists;
            _favoriteTrackIds = mergedTracks.Where(t => t.IsFavorite).Select(t => t.Id).ToHashSet(StringComparer.OrdinalIgnoreCase);
            _syncVersion = nextVersion;
            _catalogTag = nextCatalogTag;
            _lastSyncAt = DateTimeOffset.UtcNow;
            SaveLibrarySnapshot();
            return true;
        }
        finally
        {
            _syncGate.Release();
        }
    }

    /// <summary>连上服务器后调一次：后台增量同步，有变化发 LibraryChanged，不阻塞调用方。</summary>
    public void RefreshInBackground() => StartBackgroundSync();

    private void StartBackgroundSync()
    {
        if (Interlocked.CompareExchange(ref _backgroundSyncing, 1, 0) != 0) return;
        _ = Task.Run(async () =>
        {
            try
            {
                var before = (_syncVersion, _catalogTag, CachedLibraryCount);
                var ok = await EnsureLibrarySyncedInternalAsync(forceFull: false, CancellationToken.None).ConfigureAwait(false);
                if (ok && before != (_syncVersion, _catalogTag, CachedLibraryCount))
                {
                    LibraryChanged?.Invoke(this, EventArgs.Empty);
                }
            }
            catch { }
            finally
            {
                Interlocked.Exchange(ref _backgroundSyncing, 0);
            }
        });
    }

    public async Task<IReadOnlyList<TrackItem>> GetLibraryTracksAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetLibraryTracksAsync(ct).ConfigureAwait(false);
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        if (await ReadMirrorListAsync("tracks", ParseClientTracks, ct).ConfigureAwait(false) is { } stored)
            return stored;
        return _cachedTracks.ToList();
    }

    public async Task<(IReadOnlyList<TrackItem> Tracks, int Total)> GetFavoritePageAsync(int offset, int limit, CancellationToken ct = default)
    {
        using var doc = await GetClientV1Async($"/api/client/v1/favorites?from={offset}&limit={limit}", ct).ConfigureAwait(false);
        ct.ThrowIfCancellationRequested();
        if (doc is null) throw new InvalidOperationException("收藏读取失败，请重新加载");
        var page = ParseCollection(doc.RootElement);
        return (page.Select(track => track with { IsFavorite = true }).ToArray(), GetInt(doc.RootElement, "total", offset + page.Count));
    }

    public async Task<IReadOnlyList<TrackItem>> GetFavoriteTracksAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetFavoriteTracksAsync(ct).ConfigureAwait(false);
        var list = new List<TrackItem>();
        var serverKey = CurrentServerKey();
        var offset = 0;
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            var (page, total) = await GetFavoritePageAsync(offset, 200, ct).ConfigureAwait(false);
            if (CurrentServerKey() != serverKey) throw new InvalidOperationException("已切换服务器，请重新加载");
            list.AddRange(page);
            offset += page.Count;
            if (offset >= total) break;
            if (page.Count == 0) throw new InvalidOperationException("收藏列表不完整，请刷新");
        }
        _favoriteTrackIds = list.Select(t => t.Id).ToHashSet(StringComparer.OrdinalIgnoreCase);
        return list;
    }

    public async Task<IReadOnlyList<AlbumItem>> GetAlbumsAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetAlbumsAsync(ct).ConfigureAwait(false);
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        if (await ReadMirrorListAsync("albums", ParseClientAlbums, ct).ConfigureAwait(false) is { } stored)
            return stored;
        return _cachedAlbums.ToList();
    }

    public async Task<AlbumItem?> GetAlbumAsync(string albumId, CancellationToken ct = default)
    {
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        if (await ReadMirrorAsync(new { op = "album", id = albumId }, ct).ConfigureAwait(false) is { } known)
            return known.ValueKind == JsonValueKind.Object ? ParseClientAlbum(known) : null;
        var albums = await GetAlbumsAsync(ct).ConfigureAwait(false);
        return albums.FirstOrDefault(a => a.Id == albumId);
    }

    public async Task<IReadOnlyList<TrackItem>> GetAlbumTracksAsync(string albumId, CancellationToken ct = default)
    {
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        if (await ReadMirrorAsync(new { op = "album_tracks", id = albumId }, ct).ConfigureAwait(false) is { } known)
            return ParseClientTracks(known);
        var tracks = IsSandboxMode ? await _fallback.GetLibraryTracksAsync(ct).ConfigureAwait(false) : _cachedTracks;
        return tracks.Where(t => t.AlbumId == albumId || string.Equals(t.AlbumTitle, albumId, StringComparison.OrdinalIgnoreCase)).ToList();
    }

    public async Task<IReadOnlyList<ArtistItem>> GetArtistsAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetArtistsAsync(ct).ConfigureAwait(false);
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        if (await ReadMirrorListAsync("artists", ParseClientArtists, ct).ConfigureAwait(false) is { } stored)
            return stored;
        return _cachedArtists.ToList();
    }

    public async Task<ArtistItem?> GetArtistAsync(string artistId, CancellationToken ct = default)
    {
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        if (await ReadMirrorAsync(new { op = "artist", id = artistId }, ct).ConfigureAwait(false) is { } known)
        {
            if (known.ValueKind == JsonValueKind.Object) return ParseClientArtist(known);
            var byName = await ReadMirrorAsync(new { op = "artist_by_name", name = artistId }, ct).ConfigureAwait(false);
            return byName is { ValueKind: JsonValueKind.Object } artist ? ParseClientArtist(artist) : null;
        }
        var artists = await GetArtistsAsync(ct).ConfigureAwait(false);
        return artists.FirstOrDefault(a => a.Id == artistId || a.Name == artistId);
    }

    // ==================== P7: 歌单读取 guid 主键、trackCount 与真实来源归属 ====================

    /// <summary>
    /// 歌单先交手里的，同时在后台重读一次，读到变化发 LibraryChanged。
    /// 别处（网页、别的设备、本机管理页）改了歌单，下一次取数后马上会被刷新出来。
    /// </summary>
    public async Task<IReadOnlyList<PlaylistItem>> GetPlaylistsAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetPlaylistsAsync(ct).ConfigureAwait(false);
        var cached = _cachedPlaylists;
        if (cached is not null)
        {
            if (Interlocked.CompareExchange(ref _playlistsRefreshing, 1, 0) == 0)
            {
                _ = Task.Run(async () =>
                {
                    try
                    {
                        var fresh = await FetchPlaylistsAsync(CancellationToken.None).ConfigureAwait(false);
                        if (fresh is not null && !fresh.Select(p => (p.Id, p.TrackCount, p.Name)).SequenceEqual(cached.Select(p => (p.Id, p.TrackCount, p.Name))))
                        {
                            LibraryChanged?.Invoke(this, EventArgs.Empty);
                        }
                    }
                    catch { }
                    finally { Interlocked.Exchange(ref _playlistsRefreshing, 0); }
                });
            }
            return cached.ToList();
        }
        return (IReadOnlyList<PlaylistItem>?)await FetchPlaylistsAsync(ct).ConfigureAwait(false) ?? Array.Empty<PlaylistItem>();
    }

    /// <summary>从服务端读歌单；读不到返回 null，不动缓存。</summary>
    private async Task<List<PlaylistItem>?> FetchPlaylistsAsync(CancellationToken ct)
    {
        using var doc = await GetClientV1Async("/api/client/v1/playlists?source=all", ct).ConfigureAwait(false);
        if (doc is not null && doc.RootElement.TryGetProperty("playlists", out var arr) && arr.ValueKind == JsonValueKind.Array)
        {
            var baseUrl = ActiveBaseUrl ?? "";
            var list = new List<PlaylistItem>();
            foreach (var el in arr.EnumerateArray())
            {
                var guid = GetStr(el, "guid") ?? GetStr(el, "id") ?? "";
                var trackCount = GetInt(el, "trackCount", GetInt(el, "track_count", 0));
                var isLocal = GetBool(el, "local");
                var from = GetStr(el, "from") ?? GetStr(el, "source") ?? (isLocal ? "local" : "server");
                var kind = GetStr(el, "kind") ?? "";
                var readOnly = GetBool(el, "read_only") || kind == "mirror" || kind == "chart";
                var coverId = GetStr(el, "coverId") ?? GetStr(el, "cover");
                string? coverUri = null;
                if (!string.IsNullOrWhiteSpace(coverId))
                {
                    coverUri = coverId.StartsWith("http", StringComparison.OrdinalIgnoreCase)
                        ? coverId
                        : (!string.IsNullOrEmpty(baseUrl) ? $"{baseUrl}/api/client/v1/cover/{Uri.EscapeDataString(coverId)}" : null);
                }
                var canManage = ClientPolicy.PlaylistAccess(el.TryGetProperty("can_manage", out var cmEl)
                    ? cmEl.ValueKind != JsonValueKind.False : null);
                var mgrNames = new List<string>();
                if (el.TryGetProperty("managers", out var mgrsEl) && mgrsEl.ValueKind == JsonValueKind.Array)
                {
                    foreach (var m in mgrsEl.EnumerateArray())
                    {
                        var mn = GetStr(m, "name");
                        if (!string.IsNullOrWhiteSpace(mn)) mgrNames.Add(mn);
                    }
                }
                list.Add(new PlaylistItem(
                    Id: guid,
                    Name: GetStr(el, "name") ?? "未命名歌单",
                    Description: from == "local" ? "TrackFerry 本地歌单" : $"来自 {from}",
                    CoverUri: coverUri,
                    AccentColorRgb: 0x2F7F8A,
                    TrackIds: Array.Empty<string>(),
                    LastPlayedTrackId: null,
                    LastPlayedPosition: TimeSpan.Zero,
                    LastPlayedAt: null,
                    TrackCount: trackCount,
                    SourceKind: isLocal ? "local" : guid.IndexOf('~') is var separator && separator > 0 ? guid[..separator] : from,
                    IsReadOnly: readOnly,
                    CanManage: canManage,
                    ManagersLabel: mgrNames.Count > 0 ? string.Join("、", mgrNames) : ""));
            }
            _cachedPlaylists = list;
            return list;
        }
        return null;
    }

    public async Task<IReadOnlyList<(string Id, string Name)>> GetPlaylistDestinationsAsync(CancellationToken ct = default)
    {
        using var doc = await GetClientV1Async("/api/client/v1/playlists?source=local", ct).ConfigureAwait(false);
        if (doc is null || !doc.RootElement.TryGetProperty("sources", out var sources) || sources.ValueKind != JsonValueKind.Array)
            return [];
        var destinations = new List<(string, string)>();
        foreach (var source in sources.EnumerateArray())
        {
            var id = GetStr(source, "id");
            if (string.IsNullOrWhiteSpace(id) || !GetBool(source, "can_create")) continue;
            destinations.Add((id, GetStr(source, "name") ?? SourceNames.Of(id)));
        }
        return destinations;
    }

    public async Task<PlaylistItem?> GetPlaylistAsync(string playlistId, CancellationToken ct = default)
    {
        var list = await GetPlaylistsAsync(ct).ConfigureAwait(false);
        return list.FirstOrDefault(p => p.Id == playlistId);
    }

    public async Task<IReadOnlyList<TrackItem>> GetPlaylistTracksAsync(string playlistId, CancellationToken ct = default)
    {
        return (await GetPlaylistDetailAsync(playlistId, ct).ConfigureAwait(false)).Tracks;
    }

    public async Task<(IReadOnlyList<TrackItem> Tracks, int Index, TimeSpan Position, bool Ordered)> GetPlaylistDetailAsync(string playlistId, CancellationToken ct = default)
    {
        if (IsSandboxMode) return (await _fallback.GetPlaylistTracksAsync(playlistId, ct).ConfigureAwait(false), -1, TimeSpan.Zero, false);
        using var doc = await GetClientV1Async($"/api/client/v1/playlists/{Uri.EscapeDataString(playlistId)}", ct).ConfigureAwait(false);
        if (doc is null) throw new InvalidOperationException("歌单读取失败，请重新加载");
        var tracks = ParseCollection(doc.RootElement);
        var (index, position) = ParseResume(doc.RootElement, tracks);
        return (tracks, index, position, ListeningRule(doc.RootElement, "ordered"));
    }

    public async Task<(IReadOnlyList<TrackItem> Tracks, int Index, TimeSpan Position, bool Remember, bool Ordered)> GetAlbumDetailAsync(string albumId, CancellationToken ct = default)
    {
        if (IsSandboxMode) return (await GetAlbumTracksAsync(albumId, ct).ConfigureAwait(false), -1, TimeSpan.Zero, false, false);
        try
        {
            using var doc = await GetClientV1Async($"/api/client/v1/playlists/{Uri.EscapeDataString($"libalbum:{albumId}")}", ct).ConfigureAwait(false);
            if (doc is not null)
            {
                var tracks = ParseCollection(doc.RootElement);
                var remember = ListeningRule(doc.RootElement, "remember");
                var (index, position) = remember ? ParseResume(doc.RootElement, tracks) : (-1, TimeSpan.Zero);
                return (tracks, index, position, remember, ListeningRule(doc.RootElement, "ordered"));
            }
        }
        catch (OperationCanceledException) { throw; }
        catch
        {
            // 服务端离线或专辑暂未同步时退回本地曲库缓存。
        }
        return (await GetAlbumTracksAsync(albumId, ct).ConfigureAwait(false), -1, TimeSpan.Zero, false, false);
    }

    /// <summary>列表自己的播放设置：ordered 按顺序放一次，remember 记住进度。</summary>
    private static bool ListeningRule(JsonElement root, string rule) =>
        root.TryGetProperty("listening", out var listening) && listening.ValueKind == JsonValueKind.Object && GetBool(listening, rule);

    private static (int Index, TimeSpan Position) ParseResume(JsonElement root, IReadOnlyList<TrackItem> tracks)
    {
        if (!root.TryGetProperty("resume", out var resume) || resume.ValueKind != JsonValueKind.Object)
            return (-1, TimeSpan.Zero);
        // 同一首在歌单里可能出现几次：先认服务端给的位置，对不上才按歌去找
        var index = GetInt(resume, "index", -1);
        var trackId = GetLong(resume, "track_id");
        var idText = trackId.ToString();
        if (trackId > 0 && (index < 0 || index >= tracks.Count || tracks[index].Id != idText))
        {
            for (var i = 0; i < tracks.Count; i++)
            {
                if (tracks[i].Id == idText) { index = i; break; }
            }
        }
        if (index >= 0 && index < tracks.Count && !tracks[index].IsMissing)
            return (index, TimeSpan.FromMilliseconds(Math.Clamp(GetLong(resume, "position_ms"), 0, 604800000)));
        return (-1, TimeSpan.Zero);
    }

    private List<TrackItem> ParseCollection(JsonElement root)
    {
        if (root.TryGetProperty("entries", out var entries) && entries.ValueKind == JsonValueKind.Array)
            return ParseListEntries(entries);
        if (root.TryGetProperty("tracks", out var tracks) && tracks.ValueKind == JsonValueKind.Array)
            return ParseClientTracks(tracks);
        throw new InvalidOperationException("服务器未返回曲目清单");
    }

    public void AttachApiClient(ITrackFerryApiClient? apiClient)
    {
        _apiClient = apiClient;
    }

    public async Task<PlaylistItem> CreatePlaylistAsync(string name, string description, CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.CreatePlaylistAsync(name, description, ct).ConfigureAwait(false);
        if (_apiClient is null)
        {
            throw new InvalidOperationException("尚未建立服务端管理会话，无法新建歌单；请在设置页点击「管理员登录」。");
        }
        var (ok, created, message) = await _apiClient.CreateServerPlaylistAsync(name, "local", ct).ConfigureAwait(false);
        if (!ok || created is null)
        {
            throw new InvalidOperationException(string.IsNullOrWhiteSpace(message) ? "服务端新建歌单失败。" : message);
        }
        ForgetPlaylists();
        return created;
    }

    public async Task AddTrackToPlaylistAsync(string playlistId, string trackId, CancellationToken ct = default)
    {
        if (IsSandboxMode)
        {
            await _fallback.AddTrackToPlaylistAsync(playlistId, trackId, ct).ConfigureAwait(false);
            return;
        }
        if (_apiClient is null)
        {
            throw new InvalidOperationException("尚未建立服务端管理会话，无法加入歌单；请在设置页点击「管理员登录」。");
        }
        var track = await GetLocalTrackAsync(trackId, ct).ConfigureAwait(false)
            ?? new TrackItem(trackId, trackId, "", "", "", "", TimeSpan.Zero, "", 0, 0, 0, null, 0, 0, false, false, false, "曲库", "");
        var res = await _apiClient.AddTrackToServerPlaylistsAsync(new[] { playlistId }, track, ct).ConfigureAwait(false);
        if (!res.Ok)
        {
            throw new InvalidOperationException(string.IsNullOrWhiteSpace(res.Message) ? "加入歌单失败。" : res.Message);
        }
        ForgetPlaylists();
    }

    public async Task ReorderPlaylistTrackAsync(string playlistId, int oldIndex, int newIndex, CancellationToken ct = default)
    {
        if (IsSandboxMode)
        {
            await _fallback.ReorderPlaylistTrackAsync(playlistId, oldIndex, newIndex, ct).ConfigureAwait(false);
            return;
        }
        // Go 服务端暂未提供歌单内曲目顺序拖拽重排接口，不向不存在的 /api/client/v1/playlists/{id}/order 发 404 请求
        await Task.CompletedTask;
    }

    // ==================== P8: 歌单进度（int64 track_id / online + session_ms + sampled_ms） ====================

    public Task SavePlaylistProgressAsync(string playlistId, string trackId, TimeSpan position, CancellationToken ct = default)
    {
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        return ReportPlaylistProgressAsync(playlistId, trackId, position, now, now, false, ct);
    }

    public async Task ReportPlaylistProgressAsync(string playlistId, string trackId, TimeSpan position, long sessionMs, long sampledMs, bool finished, CancellationToken ct = default)
    {
        if (IsSandboxMode)
        {
            await _fallback.SavePlaylistProgressAsync(playlistId, trackId, position, ct).ConfigureAwait(false);
            return;
        }
        var body = ClientPolicy.PlaylistProgress(trackId, position, sessionMs, sampledMs, finished)
            ?? throw new InvalidOperationException("无法生成歌单进度");
        var result = await SendClientV1Async(HttpMethod.Put, $"/api/client/v1/playlists/{Uri.EscapeDataString(playlistId)}/progress", body, ct).ConfigureAwait(false);
        if (!result.Ok) throw new InvalidOperationException("歌单播放进度未保存");
    }

    // ==================== P5: 收藏支持 POST 添加与 DELETE 取消 ====================

    public async Task<bool> ToggleFavoriteAsync(string trackId, CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.ToggleFavoriteAsync(trackId, ct).ConfigureAwait(false);

        var slot = await GetLocalTrackAsync(trackId, ct).ConfigureAwait(false);
        var currentlyFav = slot?.IsFavorite ?? _favoriteTrackIds.Contains(trackId);
        var error = await WriteFavoriteAsync(trackId, slot?.Title, slot?.ArtistName, !currentlyFav, ct).ConfigureAwait(false);
        return error == null ? !currentlyFav : currentlyFav;
    }

    public async Task<string?> SetFavoriteAsync(TrackItem track, bool favorite, CancellationToken ct = default)
    {
        if (IsSandboxMode) return await ((IMusicRepository)_fallback).SetFavoriteAsync(track, favorite, ct).ConfigureAwait(false);

        return await WriteFavoriteAsync(track.Id, track.Title, track.ArtistName, favorite, ct).ConfigureAwait(false);
    }

    private async Task<string?> WriteFavoriteAsync(string trackId, string? title, string? artist, bool favorite, CancellationToken ct)
    {
        var key = CurrentServerKey();
        object body = long.TryParse(trackId, out var numericId)
            ? new { track_id = numericId }
            : new { online = trackId, title, artist };
        var (ok, text) = await SendClientV1Async(favorite ? HttpMethod.Post : HttpMethod.Delete, "/api/client/v1/favorites", body, ct).ConfigureAwait(false);
        if (!ok)
        {
            try
            {
                using var doc = JsonDocument.Parse(text);
                if (doc.RootElement.TryGetProperty("message", out var m) && m.GetString() is { Length: > 0 } msg) return msg;
            }
            catch { }
            return string.IsNullOrEmpty(text) ? "连不上服务器，收藏没改成" : "收藏没改成，再试一次";
        }

        if (key != CurrentServerKey()) return "服务器已切换，请重新加载";
        try
        {
            using var doc = JsonDocument.Parse(text);
            var response = doc.RootElement;
            if (response.ValueKind != JsonValueKind.Object || !response.TryGetProperty("favorite", out var result) ||
                result.ValueKind != (favorite ? JsonValueKind.True : JsonValueKind.False)) return "服务端未确认收藏状态";
            if (response.TryGetProperty("targets", out _))
            {
                var outcome = ClientPolicy.WriteOutcome(response);
                if (outcome.Error.Length > 0) return $"收藏未完全同步。{outcome.Error}";
            }
        }
        catch (JsonException) { return "收藏结果无法读取"; }
        if (favorite) _favoriteTrackIds.Add(trackId);
        else _favoriteTrackIds.Remove(trackId);
        var idx = _cachedTracks.FindIndex(t => t.Id == trackId);
        if (idx >= 0) _cachedTracks[idx] = _cachedTracks[idx] with { IsFavorite = favorite };
        if (OpenMirror(key) is { } mirror)
        {
            await _syncGate.WaitAsync(ct).ConfigureAwait(false);
            try
            {
                if (key == CurrentServerKey()) MirrorCall(mirror, new { op = "set_favorite", id = trackId, enabled = favorite });
            }
            finally { _syncGate.Release(); }
        }
        return null;
    }

    // ==================== P11: 真实榜单 ====================

    public async Task<IReadOnlyList<ChartItem>> GetChartsAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetChartsAsync(ct).ConfigureAwait(false);
        using var doc = await GetClientV1Async("/api/client/v1/charts", ct).ConfigureAwait(false);
        if (doc is null || !doc.RootElement.TryGetProperty("platforms", out var plats) || plats.ValueKind != JsonValueKind.Array)
            return Array.Empty<ChartItem>();

        var result = new List<ChartItem>();
        foreach (var p in plats.EnumerateArray())
        {
            var pKey = GetStr(p, "key") ?? "";
            var pName = GetStr(p, "name") ?? pKey;
            if (!p.TryGetProperty("charts", out var chartsArr) || chartsArr.ValueKind != JsonValueKind.Array) continue;
            foreach (var c in chartsArr.EnumerateArray())
            {
                var cKey = GetStr(c, "key") ?? "";
                var cTitle = GetStr(c, "title") ?? cKey;
                result.Add(new ChartItem($"{pKey}:{cKey}", cTitle, pName, DateTimeOffset.Now, Array.Empty<ChartEntry>()));
            }
        }
        return result;
    }

    // ==================== P6: 聚合搜索完整解析 tracks + online + albums + artists ====================

    public async Task<SearchResultBundle> SearchAsync(string query, CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.SearchAsync(query, ct).ConfigureAwait(false);
        var localTask = SearchLocalLibraryAsync(query, ct);
        var remoteTask = SearchServerAsync(query, ct);
        await Task.WhenAll(localTask, remoteTask).ConfigureAwait(false);
        var remote = await remoteTask.ConfigureAwait(false);
        return remote with { LocalTracks = MergeSearchTracks(await localTask.ConfigureAwait(false), remote.LocalTracks) };
    }

    public static IReadOnlyList<TrackItem> MergeSearchTracks(IEnumerable<TrackItem> indexed, IEnumerable<TrackItem> server) =>
        indexed.Concat(server).DistinctBy(track => track.Id).Take(200).ToArray();

    // ==================== 在线专辑、在线歌手（同网页搜索页与 FixedListPage） ====================

    /// <summary>在线专辑或歌手搜索；kind 为 album 或 artist。</summary>
    public async Task<OnlineShelfResult> SearchOnlineShelvesAsync(string kind, string query, int page = 1, CancellationToken ct = default)
    {
        if (IsSandboxMode || string.IsNullOrWhiteSpace(query)) return OnlineShelfResult.Empty;
        using var doc = await GetClientV1Async(
            $"/api/library/online/{(kind == "artist" ? "artists" : "albums")}?q={Uri.EscapeDataString(query.Trim())}&page={Math.Max(1, page)}", ct).ConfigureAwait(false);
        return doc is null ? OnlineShelfResult.Empty : ParseShelfPage(doc.RootElement, page, kind);
    }

    /// <summary>在线歌手的专辑，一页页往后取。</summary>
    public async Task<OnlineShelfResult> GetOnlineArtistAlbumsAsync(string source, string artistId, int page = 1, CancellationToken ct = default)
    {
        if (IsSandboxMode) return OnlineShelfResult.Empty;
        using var doc = await GetClientV1Async(
            $"/api/library/online/artists/{Uri.EscapeDataString(source)}/{Uri.EscapeDataString(artistId)}/albums?page={Math.Max(1, page)}", ct).ConfigureAwait(false);
        return doc is null ? OnlineShelfResult.Empty : ParseShelfPage(doc.RootElement, page, "album");
    }

    /// <summary>「全部歌曲」的一页：服务端已排好序，每页 50 首，可直接跳页。</summary>
    public sealed record TrackCatalogPage(IReadOnlyList<TrackItem> Items, int Page, int Pages, int Total);

    /// <summary>
    /// 全部歌曲按页取：sort 为 name 按歌名，否则按收录时间从新到旧。
    /// 几万首歌时只传这一页；连不上服务器时退回本地已同步的曲库（只能按收录时间）。
    /// </summary>
    /// <summary>
    /// 曲库首页的随机抽取，与网页、安卓同一份：Picks 是「随手翻到的」（有封面、原版、一位歌手一首、
    /// 避开不参与随机的歌单），Wall 是从全部有封面的专辑里随机抽的一批。连不上服务器时返回 null，
    /// 由调用方退回本机已同步的那部分里抽。
    /// </summary>
    public async Task<IReadOnlyList<TrackItem>> GetRandomLibraryTracksAsync(CancellationToken ct = default)
    {
        using var doc = await GetClientV1Async("/api/here?source=library_random", ct).ConfigureAwait(false);
        return doc is not null && doc.RootElement.TryGetProperty("songs", out var songs) && songs.ValueKind == JsonValueKind.Array
            ? ParseClientTracks(songs) : [];
    }

    public async Task<(IReadOnlyList<TrackItem> Picks, IReadOnlyList<AlbumItem> Wall)?> GetLibraryShelfAsync(CancellationToken ct = default)
    {
        using var doc = await GetClientV1Async("/api/library/shelf", ct).ConfigureAwait(false);
        if (doc is null) return null;
        var root = doc.RootElement;
        IReadOnlyList<TrackItem> picks = root.TryGetProperty("picks", out var pk) && pk.ValueKind == JsonValueKind.Array ? ParseClientTracks(pk) : [];
        IReadOnlyList<AlbumItem> wall = root.TryGetProperty("wall", out var wl) && wl.ValueKind == JsonValueKind.Array ? ParseClientAlbums(wl) : [];
        return (picks, wall);
    }

    public async Task<TrackCatalogPage> GetAllTracksPageAsync(int page, string sort, CancellationToken ct = default)
    {
        page = Math.Max(1, page);
        using (var doc = await GetClientV1Async(
            $"/api/library/tracks?page={page}&sort={(sort == "name" ? "name" : "added")}", ct).ConfigureAwait(false))
        {
            if (doc is not null && doc.RootElement.TryGetProperty("items", out var items) && items.ValueKind == JsonValueKind.Array)
            {
                var root = doc.RootElement;
                return new TrackCatalogPage(ParseClientTracks(items), GetInt(root, "page", page),
                    Math.Max(1, GetInt(root, "pages", 1)), GetInt(root, "total"));
            }
        }
        const int size = 50;
        var total = CachedLibraryCount;
        var pages = Math.Max(1, (total + size - 1) / size);
        page = Math.Min(page, pages);
        // 本地镜像是游标分页：记下每页起点，跳页时从最近一个已知页往后走，不从头扫
        var known = _offlineTrackCursors.Keys.Where(k => k <= page).DefaultIfEmpty(1).Max();
        var after = known == 1 ? null : _offlineTrackCursors[known];
        var restarted = false;
        for (var at = known; ; at++)
        {
            var rows = await GetLibraryPageAsync(after, size, ct).ConfigureAwait(false);
            if (rows.Reset && !restarted)
            {
                // 曲库刚变过：旧游标作废，从第一页重新走
                _offlineTrackCursors.Clear();
                restarted = true;
                after = null;
                at = 0;
                continue;
            }
            if (at == page || rows.Next is null) return new TrackCatalogPage(rows.Rows, at, pages, total);
            after = rows.Next;
            _offlineTrackCursors[at + 1] = after;
        }
    }

    private readonly Dictionary<int, JsonElement?> _offlineTrackCursors = new();

    /// <summary>只读列表详情（album:… / artist:… / chart:…），曲库有的放曲库的。</summary>
    public async Task<FixedListDetail?> GetFixedListAsync(string listId, CancellationToken ct = default)
    {
        if (IsSandboxMode) return null;
        using var doc = await GetClientV1Async($"/api/lists/{Uri.EscapeDataString(listId)}", ct).ConfigureAwait(false);
        if (doc is null) return null;
        var root = doc.RootElement;
        var l = root.TryGetProperty("list", out var lo) && lo.ValueKind == JsonValueKind.Object ? lo : root;
        var source = GetStr(l, "source") ?? (listId.Split(':') is { Length: > 1 } parts ? parts[1] : "");
        var entries = new List<FixedListEntry>();
        if (root.TryGetProperty("entries", out var arr) && arr.ValueKind == JsonValueKind.Array)
        {
            var i = 0;
            foreach (var e in arr.EnumerateArray())
            {
                i++;
                var state = GetStr(e, "state") ?? "missing";
                var title = GetStr(e, "title") ?? "未知曲目";
                var artist = GetStr(e, "artist") ?? "";
                var album = GetStr(e, "album") ?? "";
                var why = GetStr(e, "why");
                TrackItem track;
                if (e.TryGetProperty("track", out var tr) && tr.ValueKind == JsonValueKind.Object)
                {
                    track = ParseClientTrack(tr);
                }
                else
                {
                    var key = GetStr(e, "key") ?? GetStr(e, "ref") ?? $"entry-{i}";
                    var rawSrc = GetStr(e, "source") ?? "online";
                    var rawOrigin = GetStr(e, "origin") ?? "";
                    var src = state == "missing" ? "没找到"
                        : ClientPolicy.SourceName(rawSrc, rawOrigin, SourceNames.LabelOf(rawSrc));
                    track = new TrackItem(key, title, artist, artist, album, album,
                        TimeSpan.FromMilliseconds(GetLong(e, "duration_ms")), "", 0, 0, 0,
                        NormalizeCover(GetStr(e, "cover")), 0x1A4E5E, 0xF4C95D, false, false, false, src, title, i,
                        SourceKey: state == "missing" ? "" : rawSrc, Origin: rawOrigin);
                }
                entries.Add(new FixedListEntry(GetStr(e, "ref") ?? $"entry-{i}", track, state, string.IsNullOrWhiteSpace(why) ? null : why));
            }
        }
        var sum = root.TryGetProperty("summary", out var so) && so.ValueKind == JsonValueKind.Object ? so : default;
        int SumOf(string name, Func<FixedListEntry, bool> count) =>
            sum.ValueKind == JsonValueKind.Object ? GetInt(sum, name) : entries.Count(count);
        return new FixedListDetail(
            GetStr(l, "name") ?? "",
            GetStr(l, "from") ?? "",
            NormalizeCover(GetStr(l, "coverId") ?? GetStr(l, "cover")),
            source,
            string.IsNullOrEmpty(source) ? "" : ClientPolicy.SourceName(source, null, null),
            SumOf("total", _ => true),
            SumOf("library", x => x.State == "library"),
            SumOf("online", x => x.State == "online"),
            sum.ValueKind == JsonValueKind.Object ? GetInt(sum, "by_name") : 0,
            SumOf("missing", x => x.State == "missing"),
            entries);
    }

    /// <summary>只读列表里曲库没有的歌，CSV 文本；取不到给 null。</summary>
    public async Task<string?> GetFixedListMissingCsvAsync(string listId, CancellationToken ct = default)
    {
        var baseUrl = ActiveBaseUrl;
        if (IsSandboxMode || string.IsNullOrWhiteSpace(baseUrl)) return null;
        try
        {
            var (req, sentToken) = CreateAuthorizedRequest(HttpMethod.Get, $"{baseUrl}/api/lists/{Uri.EscapeDataString(listId)}/missing.csv");
            using (req)
            using (var resp = await _http.SendAsync(req, ct).ConfigureAwait(false))
            {
                CheckTokenRejection(resp, sentToken);
                return resp.IsSuccessStatusCode ? await resp.Content.ReadAsStringAsync(ct).ConfigureAwait(false) : null;
            }
        }
        catch
        {
            return null;
        }
    }

    private OnlineShelfResult ParseShelfPage(JsonElement r, int page, string kind)
    {
        var items = new List<OnlineShelfItem>();
        if (r.TryGetProperty("items", out var arr) && arr.ValueKind == JsonValueKind.Array)
        {
            foreach (var x in arr.EnumerateArray())
            {
                var id = GetStr(x, "id");
                var name = GetStr(x, "name");
                var source = GetStr(x, "source");
                if (string.IsNullOrWhiteSpace(id) || string.IsNullOrWhiteSpace(name) || string.IsNullOrWhiteSpace(source)) continue;
                var origin = GetStr(x, "origin") ?? "";
                items.Add(new OnlineShelfItem(
                    GetStr(x, "kind") ?? kind, source, origin, id, name, GetStr(x, "artist") ?? "",
                    NormalizeCover(GetStr(x, "cover")), GetInt(x, "songs"), GetInt(x, "albums"), GetLong(x, "released_ms"),
                    ClientPolicy.SourceName(source, origin, null)));
            }
        }
        return new OnlineShelfResult(items, GetInt(r, "total", items.Count), GetBool(r, "more"), Math.Max(GetInt(r, "page", page), page));
    }

    public async Task<SearchResultBundle> SearchServerAsync(string query, CancellationToken ct = default)
    {
        using var doc = await GetClientV1Async(
            $"/api/client/v1/search?q={Uri.EscapeDataString(query)}&scope=all", ct).ConfigureAwait(false);
        if (doc is null)
        {
            return new SearchResultBundle(query, [], [], [], [], []);
        }
        var r = doc.RootElement;
        var localTracks = r.TryGetProperty("tracks", out var tArr) && tArr.ValueKind == JsonValueKind.Array ? ParseClientTracks(tArr) : new List<TrackItem>();
        var onlineTracks = r.TryGetProperty("online", out var oArr) && oArr.ValueKind == JsonValueKind.Array ? ParseOnlineSongs(oArr) : new List<TrackItem>();
        var albums = r.TryGetProperty("albums", out var albArr) && albArr.ValueKind == JsonValueKind.Array ? ParseClientAlbums(albArr) : new List<AlbumItem>();
        var artists = r.TryGetProperty("artists", out var artArr) && artArr.ValueKind == JsonValueKind.Array ? ParseClientArtists(artArr) : new List<ArtistItem>();
        return new SearchResultBundle(query, localTracks, onlineTracks, albums, artists, Array.Empty<PlaylistItem>());
    }

    // ==================== 歌词与偏移（±60s） ====================

    public async Task<LyricDocument> GetLyricsAsync(string trackId, CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetLyricsAsync(trackId, ct).ConfigureAwait(false);
        var path = long.TryParse(trackId, out _)
            ? $"/api/client/v1/tracks/{Uri.EscapeDataString(trackId)}/lyrics"
            : $"/api/client/v1/lyrics?online={Uri.EscapeDataString(trackId)}";
        using var doc = await GetClientV1Async(path, ct).ConfigureAwait(false);
        if (doc is not null)
        {
            var lrc = GetStr(doc.RootElement, "lyrics") ?? GetStr(doc.RootElement, "lrc");
            if (!string.IsNullOrWhiteSpace(lrc))
            {
                var trans = GetStr(doc.RootElement, "translation") ?? GetStr(doc.RootElement, "tlyric");
                var offset = GetInt(doc.RootElement, "offset_ms");
                return LrcParser.Parse(trackId, lrc, trans, offset, false);
            }
        }
        return new LyricDocument(trackId, true, false, 0, Array.Empty<LyricLine>());
    }

    public async Task SaveLyricOffsetAsync(string trackId, int offsetMs, CancellationToken ct = default)
    {
        if (IsSandboxMode)
        {
            await _fallback.SaveLyricOffsetAsync(trackId, offsetMs, ct).ConfigureAwait(false);
            return;
        }
        var clamped = Math.Clamp(offsetMs, -60000, 60000);
        await SendClientV1Async(HttpMethod.Put, $"/api/client/v1/tracks/{Uri.EscapeDataString(trackId)}/lyrics/offset", new { offset_ms = clamped }, ct).ConfigureAwait(false);
    }

    // ==================== P4: 热评（?title=&artist=&tab=hot|new&offset=，读 items[]） ====================

    public async Task<CommentPage> GetCommentsAsync(string trackId, int page = 1, int pageSize = 10, CancellationToken ct = default)
    {
        var track = await GetLocalTrackAsync(trackId, ct).ConfigureAwait(false);
        return await GetCommentsAsync(trackId, track?.Title, track?.ArtistName, "hot", Math.Max(0, (page - 1) * pageSize), ct).ConfigureAwait(false);
    }

    public async Task<CommentPage> GetCommentsAsync(string trackId, string? title, string? artist, string tab = "hot", int offset = 0, CancellationToken ct = default)
    {
        if (IsSandboxMode)
        {
            var sb = await _fallback.GetCommentsAsync(trackId, offset / 20 + 1, 20, ct).ConfigureAwait(false);
            if (tab == "new")
            {
                return sb with { Items = sb.Items.OrderByDescending(c => c.CreatedAt).ToList() };
            }
            return sb;
        }

        var t = title;
        var a = artist;
        if (string.IsNullOrWhiteSpace(t))
        {
            var found = await GetLocalTrackAsync(trackId, ct).ConfigureAwait(false);
            t = found?.Title ?? trackId;
            a ??= found?.ArtistName ?? "";
        }

        var qs = new StringBuilder($"/api/client/v1/comments?title={Uri.EscapeDataString(t ?? "")}&artist={Uri.EscapeDataString(a ?? "")}&tab={Uri.EscapeDataString(tab)}&offset={Math.Max(0, offset)}");
        if (!long.TryParse(trackId, out _))
        {
            var onlineKey = trackId.StartsWith("online:", StringComparison.OrdinalIgnoreCase)
                ? trackId[7..]
                : trackId;
            if (!string.IsNullOrWhiteSpace(onlineKey))
            {
                qs.Append("&online=").Append(Uri.EscapeDataString(onlineKey));
            }
        }

        using var doc = await GetClientV1Async(qs.ToString(), ct).ConfigureAwait(false);
        if (doc is null) return new CommentPage(trackId, offset / 20 + 1, 20, 0, false, Array.Empty<TrackComment>());

        var r = doc.RootElement;
        var items = new List<TrackComment>();
        if (r.TryGetProperty("items", out var arr) && arr.ValueKind == JsonValueKind.Array)
        {
            var matchedBy = GetStr(r, "by");
            var badge = string.IsNullOrWhiteSpace(matchedBy) ? "网易云" : $"翻唱 · {matchedBy}";
            foreach (var c in arr.EnumerateArray())
            {
                var atMs = GetLong(c, "at");
                items.Add(new TrackComment(
                    c.TryGetProperty("id", out var idEl) ? idEl.ToString() : Guid.NewGuid().ToString("N"),
                    GetStr(c, "user") ?? "渡客",
                    badge,
                    GetStr(c, "text") ?? "",
                    GetInt(c, "likes"),
                    atMs > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(atMs) : DateTimeOffset.Now,
                    tab == "hot"));
            }
        }
        var total = GetInt(r, "total", items.Count);
        int? nextOff = r.TryGetProperty("next", out var nextEl) && nextEl.ValueKind == JsonValueKind.Number
            ? nextEl.GetInt32()
            : null;
        var more = GetBool(r, "more") || (nextOff.HasValue && nextOff.Value > offset);
        return new CommentPage(trackId, offset / 20 + 1, 20, total, more, items, nextOff);
    }

    // ==================== P2: 输出设备（解析 { speakers, tvs }） ====================

    public async Task<IReadOnlyList<OutputTarget>> GetOutputTargetsAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetOutputTargetsAsync(ct).ConfigureAwait(false);
        var list = new List<OutputTarget>
        {
            new("local", "本机高解析输出 (WASAPI)", OutputTargetKind.LocalDesktop, "Windows 桌面端", true, true, null)
        };
        if (!HomeControlAllowed) return list;
        using var doc = await GetClientV1Async("/api/client/v1/outputs", ct).ConfigureAwait(false);
        if (!HomeControlAllowed) return list;
        if (doc is not null)
        {
            var r = doc.RootElement;
            if (r.TryGetProperty("speakers", out var spkArr) && spkArr.ValueKind == JsonValueKind.Array)
            {
                foreach (var s in spkArr.EnumerateArray())
                {
                    list.Add(new OutputTarget(
                        GetStr(s, "id") ?? "",
                        GetStr(s, "name") ?? "小爱音箱",
                        OutputTargetKind.XiaoAiSpeaker,
                        GetStr(s, "kind") ?? "speaker",
                        GetBool(s, "online"),
                        true,
                        GetStr(s, "current_title")));
                }
            }
            if (r.TryGetProperty("tvs", out var tvArr) && tvArr.ValueKind == JsonValueKind.Array)
            {
                foreach (var t in tvArr.EnumerateArray())
                {
                    var rawKind = GetStr(t, "kind") ?? "tv";
                    var targetKind = rawKind.Contains("dlna", StringComparison.OrdinalIgnoreCase) ||
                                     rawKind.Contains("cast", StringComparison.OrdinalIgnoreCase) ||
                                     rawKind.Contains("renderer", StringComparison.OrdinalIgnoreCase)
                        ? OutputTargetKind.DlnaRenderer
                        : OutputTargetKind.AndroidTv;
                    list.Add(new OutputTarget(
                        GetStr(t, "id") ?? "",
                        GetStr(t, "name") ?? "电视 / 投放",
                        targetKind,
                        rawKind,
                        GetBool(t, "online"),
                        true,
                        GetStr(t, "current_title")));
                }
            }
        }
        return list;
    }

    // ==================== P3: 播放接力（完整 target_type + items/track_ids + index + position_ms） ====================

    public Task PushTrackToRemoteTargetAsync(string targetId, TrackItem track, TimeSpan position, CancellationToken ct = default)
        => HandoffToRemoteAsync(OutputTargetKind.XiaoAiSpeaker, targetId, new[] { track }, 0, position, null, null, null, ct);

    public async Task<bool> HandoffToRemoteAsync(
        OutputTargetKind targetKind,
        string targetId,
        IReadOnlyList<TrackItem> queue,
        int index,
        TimeSpan position,
        string? mode = null,
        string? listName = null,
        string? playlistId = null,
        CancellationToken ct = default)
    {
        if (!HomeControlAllowed || queue.Count == 0) return false;
        if (IsSandboxMode)
        {
            await _fallback.PushTrackToRemoteTargetAsync(targetId, queue[Math.Clamp(index, 0, queue.Count - 1)], position, ct).ConfigureAwait(false);
            return true;
        }

        var targetType = targetKind is OutputTargetKind.AndroidTv or OutputTargetKind.DlnaRenderer ? "tv" : "speaker";
        var items = queue.Select(t => long.TryParse(t.Id, out var numId)
            ? (object)new { id = numId, title = t.Title, artist = t.ArtistName }
            : new { online = t.Id, title = t.Title, artist = t.ArtistName }).ToArray();

        var body = new Dictionary<string, object?>
        {
            ["target_type"] = targetType,
            ["target_id"] = targetId,
            ["wait_for_confirmation"] = true,
            ["drift"] = queue.Count == 1 && string.IsNullOrEmpty(playlistId),
            ["items"] = items,
            ["index"] = Math.Clamp(index, 0, queue.Count - 1),
            ["position_ms"] = Math.Max(0, (long)position.TotalMilliseconds)
        };
        if (!string.IsNullOrWhiteSpace(mode)) body["mode"] = mode;
        if (!string.IsNullOrWhiteSpace(listName)) body["list"] = listName;
        if (!string.IsNullOrWhiteSpace(playlistId))
        {
            body["playlist_id"] = playlistId;
            body["session_ms"] = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        }

        var (ok, text) = await SendClientV1Async(HttpMethod.Post, "/api/client/v1/handoff", body, ct, waitForConfirmation: true).ConfigureAwait(false);
        if (!ok || !HomeControlAllowed) return false;
        try
        {
            using var response = JsonDocument.Parse(text);
            return response.RootElement.ValueKind == JsonValueKind.Object && GetBool(response.RootElement, "confirmed");
        }
        catch (JsonException) { return false; }
    }

    // ==================== P12: 带 Bearer Token 拉取封面字节 ====================

    public async Task<byte[]?> FetchAuthenticatedBytesAsync(string url, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(url) || !url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            return null;
        try
        {
            var (req, sentToken) = CreateAuthorizedRequest(HttpMethod.Get, url);
            using (req)
            using (var resp = await _http.SendAsync(req, ct).ConfigureAwait(false))
            {
                CheckTokenRejection(resp, sentToken);
                if (!resp.IsSuccessStatusCode) return null;
                return await resp.Content.ReadAsByteArrayAsync(ct).ConfigureAwait(false);
            }
        }
        catch
        {
            return null;
        }
    }

    /// <summary>
    /// 长超时（InfiniteTimeSpan）流式下载受 Bearer 鉴权的音频文件到本地磁盘，
    /// 按响应首块魔数与 Content-Type 自动写入真实扩展名（.flac / .mp3 / .m4a / .wav / .ogg），
    /// 彻底避免 15s 超时与大无损 FLAC 内存峰值。
    /// </summary>
    public async Task<string?> DownloadAuthenticatedAudioToFileAsync(
        string url,
        string destinationWithoutExt,
        string? fallbackExt,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(url) || !url.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            return null;

        string? tmpPath = null;
        try
        {
            var (req, sentToken) = CreateAuthorizedRequest(HttpMethod.Get, url);
            using (req)
            using (var resp = await _mediaHttp.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false))
            {
                CheckTokenRejection(resp, sentToken);
                if (!resp.IsSuccessStatusCode) return null;

                var dir = Path.GetDirectoryName(destinationWithoutExt);
                if (!string.IsNullOrWhiteSpace(dir)) Directory.CreateDirectory(dir);

                var contentType = resp.Content.Headers.ContentType?.MediaType;
                await using var input = await resp.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
                var firstBuf = new byte[8192];
                var firstRead = await input.ReadAsync(firstBuf.AsMemory(0, firstBuf.Length), ct).ConfigureAwait(false);
                if (firstRead <= 0) return null;

                var ext = DetectAudioExtension(firstBuf.AsSpan(0, firstRead), contentType, fallbackExt);
                var finalPath = destinationWithoutExt + ext;
                tmpPath = finalPath + ".tmp";

                await using (var output = File.Create(tmpPath))
                {
                    await output.WriteAsync(firstBuf.AsMemory(0, firstRead), ct).ConfigureAwait(false);
                    await input.CopyToAsync(output, ct).ConfigureAwait(false);
                }

                File.Move(tmpPath, finalPath, overwrite: true);
                return finalPath;
            }
        }
        catch
        {
            if (!string.IsNullOrWhiteSpace(tmpPath))
            {
                try { if (File.Exists(tmpPath)) File.Delete(tmpPath); } catch { }
            }
            return null;
        }
    }

    private static string DetectAudioExtension(ReadOnlySpan<byte> head, string? contentType, string? fallbackExt)
    {
        if (head.Length >= 12)
        {
            if (head[0] == (byte)'f' && head[1] == (byte)'L' && head[2] == (byte)'a' && head[3] == (byte)'C') return ".flac";
            if (head[0] == (byte)'R' && head[1] == (byte)'I' && head[2] == (byte)'F' && head[3] == (byte)'F') return ".wav";
            if (head[0] == (byte)'O' && head[1] == (byte)'g' && head[2] == (byte)'g' && head[3] == (byte)'S') return ".ogg";
            if (head[4] == (byte)'f' && head[5] == (byte)'t' && head[6] == (byte)'y' && head[7] == (byte)'p') return ".m4a";
            if ((head[0] == (byte)'I' && head[1] == (byte)'D' && head[2] == (byte)'3') || (head[0] == 0xFF && (head[1] & 0xE0) == 0xE0)) return ".mp3";
        }
        var ct = (contentType ?? string.Empty).ToLowerInvariant();
        if (ct.Contains("flac")) return ".flac";
        if (ct.Contains("wav")) return ".wav";
        if (ct.Contains("ogg") || ct.Contains("opus")) return ".ogg";
        if (ct.Contains("mp4") || ct.Contains("aac") || ct.Contains("m4a")) return ".m4a";
        if (ct.Contains("mpeg") || ct.Contains("mp3")) return ".mp3";
        return string.IsNullOrWhiteSpace(fallbackExt) ? ".mp3" : fallbackExt;
    }

    public async Task<string> ResolveStreamUriAsync(TrackItem track, AudioQuality quality, CancellationToken ct = default)
    {
        var effectiveQuality = _routeManager.ResolveEffectiveQuality(quality);
        var baseUrl = ActiveBaseUrl;
        if (!string.IsNullOrWhiteSpace(baseUrl) && !IsSandboxMode)
        {
            // 若已下载离线文件，优先直接播放本地离线文件
            var localOffline = TryGetCompletedOfflineFile(track.Id);
            if (!string.IsNullOrWhiteSpace(localOffline))
            {
                return localOffline;
            }

            var q = effectiveQuality switch
            {
                AudioQuality.Original => "original",
                AudioQuality.High320 => "320",
                AudioQuality.Standard192 => "192",
                _ => "128",
            };

            if (long.TryParse(track.Id, out _))
            {
                return $"{baseUrl}/api/client/v1/stream/{Uri.EscapeDataString(track.Id)}?quality={q}";
            }

            // Go 后端 /api/client/v1/stream/{ref} 要求在线曲目 ref 以 online: 为前缀，并可附 title/artist
            var refVal = track.Id.StartsWith("online:", StringComparison.OrdinalIgnoreCase)
                ? track.Id
                : $"online:{track.Id}";
            return $"{baseUrl}/api/client/v1/stream/{Uri.EscapeDataString(refVal)}?quality={q}&title={Uri.EscapeDataString(track.Title)}&artist={Uri.EscapeDataString(track.ArtistName)}";
        }
        return await _fallback.ResolveStreamUriAsync(track, effectiveQuality, ct).ConfigureAwait(false);
    }

    // ==================== P11: 真实本地离线下载与缓存池管理 + 局域网探测 ====================

    private readonly List<DownloadTaskItem> _localDownloads = new();
    private long _cacheLimitBytes = 4L * 1024 * 1024 * 1024;
    private bool _wifiOnlyLossless = true;
    private bool _downloadsLoaded;

    private string DownloadsDir => Path.Combine(_mediaRoot, "downloads");
    private readonly Dictionary<string, string> _offlinePaths = new();

    public void SetMediaFolder(string? parent)
    {
        var root = parent is null ? _dataDirectory : Path.Combine(Path.GetFullPath(parent), "TrackFerry");
        EnsureDownloadsLoaded();
        foreach (var folder in new[] { "downloads", "stream-cache" })
        {
            var directory = Directory.CreateDirectory(Path.Combine(root, folder));
            using var probe = new FileStream(Path.Combine(directory.FullName, Path.GetRandomFileName()),
                FileMode.CreateNew, FileAccess.Write, FileShare.None, 1, FileOptions.DeleteOnClose);
        }
        File.WriteAllText(LocationFile + ".tmp", root);
        File.Move(LocationFile + ".tmp", LocationFile, overwrite: true);
        _mediaRoot = root;
    }
    private string DownloadsManifestPath => Path.Combine(_dataDirectory, "downloads-manifest.json");

    private void EnsureDownloadsLoaded()
    {
        if (_downloadsLoaded) return;
        _downloadsLoaded = true;
        Directory.CreateDirectory(DownloadsDir);
        try
        {
            if (!File.Exists(DownloadsManifestPath)) return;
            using var doc = JsonDocument.Parse(File.ReadAllText(DownloadsManifestPath));
            var r = doc.RootElement;
            if (r.TryGetProperty("limit_bytes", out var lim) && lim.ValueKind == JsonValueKind.Number)
                _cacheLimitBytes = Math.Max(256L * 1024 * 1024, lim.GetInt64());
            if (r.TryGetProperty("wifi_only_lossless", out var wf) && wf.ValueKind is JsonValueKind.True or JsonValueKind.False)
                _wifiOnlyLossless = wf.GetBoolean();
            var migratedAny = false;
            if (r.TryGetProperty("items", out var arr) && arr.ValueKind == JsonValueKind.Array)
            {
                foreach (var el in arr.EnumerateArray())
                {
                    var tid = GetStr(el, "track_id") ?? "";
                    var file = GetStr(el, "file_path");
                    if (string.IsNullOrWhiteSpace(file) || !File.Exists(file))
                    {
                        var found = TryFindOfflineFile(tid, persistIfMigrated: false);
                        if (!string.IsNullOrWhiteSpace(found))
                        {
                            file = found;
                            migratedAny = true;
                        }
                    }
                    else if (file.EndsWith(".audio", StringComparison.OrdinalIgnoreCase))
                    {
                        var migrated = TryFindOfflineFile(tid, persistIfMigrated: false);
                        if (!string.IsNullOrWhiteSpace(migrated) && !string.Equals(migrated, file, StringComparison.OrdinalIgnoreCase))
                        {
                            file = migrated;
                            migratedAny = true;
                        }
                    }
                    var exists = !string.IsNullOrWhiteSpace(file) && File.Exists(file);
                    if (exists) _offlinePaths[tid] = file!;
                    var bytes = exists ? new FileInfo(file!).Length : GetLong(el, "bytes");
                    _localDownloads.Add(new DownloadTaskItem(
                        GetStr(el, "task_id") ?? Guid.NewGuid().ToString("N"),
                        tid,
                        GetStr(el, "title") ?? "未知曲目",
                        GetStr(el, "artist") ?? "",
                        Enum.TryParse<AudioQuality>(GetStr(el, "quality"), out var aq) ? aq : AudioQuality.Original,
                        bytes > 0 ? bytes : 1,
                        exists ? bytes : 0,
                        exists ? "Completed" : "Failed",
                        DateTimeOffset.UtcNow));
                }
            }
            if (migratedAny)
            {
                SaveDownloadsManifest();
            }
        }
        catch { }
    }

    private void SaveDownloadsManifest()
    {
        try
        {
            Directory.CreateDirectory(_dataDirectory);
            var payload = new
            {
                limit_bytes = _cacheLimitBytes,
                wifi_only_lossless = _wifiOnlyLossless,
                items = _localDownloads.Select(d => new
                {
                    task_id = d.Id,
                    track_id = d.TrackId,
                    title = d.Title,
                    artist = d.ArtistName,
                    quality = d.Quality.ToString(),
                    bytes = d.DownloadedBytes,
                    file_path = TryFindOfflineFile(d.TrackId) ?? (GetOfflineFilePrefix(d.TrackId) + ".flac")
                })
            };
            File.WriteAllText(DownloadsManifestPath, JsonSerializer.Serialize(payload));
        }
        catch { }
    }

    private string GetOfflineFilePrefix(string trackId)
    {
        var safe = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(Encoding.UTF8.GetBytes(trackId))).ToLowerInvariant()[..20];
        return Path.Combine(DownloadsDir, safe);
    }

    private string? TryFindOfflineFile(string trackId, bool persistIfMigrated = true)
    {
        lock (_localDownloads)
        {
            if (_offlinePaths.TryGetValue(trackId, out var stored) && File.Exists(stored)) return stored;
        }
        if (!Directory.Exists(DownloadsDir)) return null;
        var safe = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(Encoding.UTF8.GetBytes(trackId))).ToLowerInvariant()[..20];
        foreach (var file in Directory.EnumerateFiles(DownloadsDir, $"{safe}.*"))
        {
            if (file.EndsWith(".part", StringComparison.OrdinalIgnoreCase) ||
                file.EndsWith(".tmp", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }
            if (new FileInfo(file).Length <= 1024) continue;
            if (file.EndsWith(".audio", StringComparison.OrdinalIgnoreCase))
            {
                try
                {
                    var head = new byte[16];
                    int read;
                    using (var fs = File.OpenRead(file))
                    {
                        read = fs.Read(head, 0, head.Length);
                    }
                    var realExt = DetectAudioExtension(head.AsSpan(0, read), null, ".mp3");
                    var renamed = Path.ChangeExtension(file, realExt);
                    File.Move(file, renamed, overwrite: true);
                    if (persistIfMigrated && _downloadsLoaded) SaveDownloadsManifest();
                    return renamed;
                }
                catch { }
            }
            return file;
        }
        return null;
    }

    private string? TryGetCompletedOfflineFile(string trackId)
    {
        EnsureDownloadsLoaded();
        return TryFindOfflineFile(trackId);
    }

    public async Task<IReadOnlyList<DownloadTaskItem>> GetDownloadTasksAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetDownloadTasksAsync(ct).ConfigureAwait(false);
        EnsureDownloadsLoaded();
        lock (_localDownloads) { return _localDownloads.ToList(); }
    }

    public async Task<DownloadTaskItem> EnqueueDownloadAsync(TrackItem track, AudioQuality quality, CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.EnqueueDownloadAsync(track, quality, ct).ConfigureAwait(false);
        EnsureDownloadsLoaded();
        var baseUrl = ActiveBaseUrl;
        if (string.IsNullOrWhiteSpace(baseUrl))
        {
            return new DownloadTaskItem(Guid.NewGuid().ToString("N"), track.Id, track.Title, track.ArtistName, quality, 0, 0, "Failed: 未连接服务器", DateTimeOffset.UtcNow);
        }

        var q = quality switch
        {
            AudioQuality.Original => "original",
            AudioQuality.High320 => "320",
            AudioQuality.Standard192 => "192",
            _ => "128"
        };
        var refVal = long.TryParse(track.Id, out _)
            ? track.Id
            : (track.Id.StartsWith("online:", StringComparison.OrdinalIgnoreCase) ? track.Id : $"online:{track.Id}");
        var url = $"{baseUrl}/api/client/v1/download/{Uri.EscapeDataString(refVal)}?quality={q}&title={Uri.EscapeDataString(track.Title)}&artist={Uri.EscapeDataString(track.ArtistName)}";
        var taskId = $"dl-{Guid.NewGuid():N}"[..12];
        var outPrefix = GetOfflineFilePrefix(track.Id);
        var downloadFolder = Path.GetDirectoryName(outPrefix)!;
        var fallbackExt = quality == AudioQuality.Original && track.Format.Contains("FLAC", StringComparison.OrdinalIgnoreCase)
            ? ".flac"
            : ".mp3";

        try
        {
            var (dlReq, sentToken) = CreateAuthorizedRequest(HttpMethod.Get, url);
            using var _dlReq = dlReq;
            using var resp = await _mediaHttp.SendAsync(dlReq, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
            CheckTokenRejection(resp, sentToken);
            if (!resp.IsSuccessStatusCode)
            {
                var failed = new DownloadTaskItem(taskId, track.Id, track.Title, track.ArtistName, quality, 0, 0, $"Failed ({(int)resp.StatusCode})", DateTimeOffset.UtcNow);
                lock (_localDownloads)
                {
                    _localDownloads.RemoveAll(x => x.TrackId == track.Id);
                    _localDownloads.Insert(0, failed);
                }
                return failed;
            }

            Directory.CreateDirectory(downloadFolder);
            var contentType = resp.Content.Headers.ContentType?.MediaType;
            var total = resp.Content.Headers.ContentLength ?? 0;
            await using var input = await resp.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
            var firstBuf = new byte[8192];
            var firstRead = await input.ReadAsync(firstBuf.AsMemory(0, firstBuf.Length), ct).ConfigureAwait(false);
            if (firstRead <= 0)
            {
                return new DownloadTaskItem(taskId, track.Id, track.Title, track.ArtistName, quality, 0, 0, "Failed: 空音频响应", DateTimeOffset.UtcNow);
            }

            var realExt = DetectAudioExtension(firstBuf.AsSpan(0, firstRead), contentType, fallbackExt);
            var outPath = outPrefix + realExt;
            var tmpPath = outPath + ".part";
            await using (var output = File.Create(tmpPath))
            {
                await output.WriteAsync(firstBuf.AsMemory(0, firstRead), ct).ConfigureAwait(false);
                await input.CopyToAsync(output, ct).ConfigureAwait(false);
            }
            // 删除同曲旧残留不同扩展名文件，避免重复占盘
            foreach (var old in Directory.EnumerateFiles(downloadFolder, $"{Path.GetFileName(outPrefix)}.*"))
            {
                if (!string.Equals(old, tmpPath, StringComparison.OrdinalIgnoreCase) &&
                    !string.Equals(old, outPath, StringComparison.OrdinalIgnoreCase))
                {
                    try { File.Delete(old); } catch { }
                }
            }
            File.Move(tmpPath, outPath, overwrite: true);
            var finalBytes = new FileInfo(outPath).Length;
            var done = new DownloadTaskItem(taskId, track.Id, track.Title, track.ArtistName, quality, Math.Max(finalBytes, total), finalBytes, "Completed", DateTimeOffset.UtcNow);
            lock (_localDownloads)
            {
                _offlinePaths[track.Id] = outPath;
                _localDownloads.RemoveAll(x => x.TrackId == track.Id);
                _localDownloads.Insert(0, done);
            }
            SaveDownloadsManifest();
            return done;
        }
        catch (Exception ex)
        {
            return new DownloadTaskItem(taskId, track.Id, track.Title, track.ArtistName, quality, 0, 0, $"Failed: {ex.Message}", DateTimeOffset.UtcNow);
        }
    }

    public async Task<CachePoolStatus> GetCachePoolStatusAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode) return await _fallback.GetCachePoolStatusAsync(ct).ConfigureAwait(false);
        EnsureDownloadsLoaded();
        long pinned = 0;
        int pinnedCount = 0;
        if (Directory.Exists(DownloadsDir))
        {
            foreach (var f in new DirectoryInfo(DownloadsDir).GetFiles())
            {
                if (f.Name.EndsWith(".part", StringComparison.OrdinalIgnoreCase) ||
                    f.Name.EndsWith(".tmp", StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }
                pinned += f.Length;
                pinnedCount++;
            }
        }
        var streamCacheDir = StreamCacheDirectory;
        long autoCache = 0;
        int autoCount = 0;
        if (Directory.Exists(streamCacheDir))
        {
            foreach (var f in new DirectoryInfo(streamCacheDir).GetFiles())
            {
                if (!IsStreamCacheFile(f.Name)) continue;
                autoCache += f.Length;
                autoCount++;
            }
        }
        return new CachePoolStatus(pinned + autoCache, _cacheLimitBytes, pinnedCount + autoCount, _wifiOnlyLossless);
    }

    public async Task UpdateCachePolicyAsync(long limitBytes, bool wifiOnlyLossless, CancellationToken ct = default)
    {
        if (IsSandboxMode)
        {
            await _fallback.UpdateCachePolicyAsync(limitBytes, wifiOnlyLossless, ct).ConfigureAwait(false);
            return;
        }
        EnsureDownloadsLoaded();
        _cacheLimitBytes = Math.Max(256L * 1024 * 1024, limitBytes);
        _wifiOnlyLossless = wifiOnlyLossless;
        SaveDownloadsManifest();
    }

    public static bool IsStreamCacheFile(string name)
    {
        var stem = Path.GetFileNameWithoutExtension(name);
        return stem.Length == 24 && stem.All(Uri.IsHexDigit) &&
            Path.GetExtension(name).ToLowerInvariant() is ".flac" or ".mp3" or ".wav" or ".ogg" or ".opus" or ".aac" or ".m4a" or ".mp4" or ".audio";
    }

    public async Task ClearCachePoolAsync(CancellationToken ct = default)
    {
        if (IsSandboxMode)
        {
            await _fallback.ClearCachePoolAsync(ct).ConfigureAwait(false);
            return;
        }
        var streamCacheDir = StreamCacheDirectory;
        if (Directory.Exists(streamCacheDir))
        {
            foreach (var f in new DirectoryInfo(streamCacheDir).GetFiles())
            {
                if (!IsStreamCacheFile(f.Name)) continue;
                try { f.Delete(); } catch { }
            }
        }
    }

    public async Task<IReadOnlyList<DiscoveredServer>> DiscoverLanServersAsync(CancellationToken ct = default)
    {
        var candidates = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        if (!string.IsNullOrWhiteSpace(_serverConfig?.LanUrl)) candidates.Add(_serverConfig.LanUrl.TrimEnd('/'));

        // 通过 RFC 6762 mDNS 查询 _trackferry._tcp.local.，优先采用 TXT 中的 port（SRV 端口为电视端端口）
        try
        {
            var mdnsRecords = await LanMdnsDiscovery.DiscoverAsync(TimeSpan.FromMilliseconds(1200), ct).ConfigureAwait(false);
            foreach (var rec in mdnsRecords)
            {
                if (!string.IsNullOrWhiteSpace(rec.LanUrl)) candidates.Add(rec.LanUrl.TrimEnd('/'));
            }
        }
        catch { }

        candidates.Add("http://127.0.0.1:18561");
        candidates.Add("http://localhost:18561");

        var probeTasks = candidates.Select(async cand =>
        {
            try
            {
                using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                cts.CancelAfter(TimeSpan.FromMilliseconds(900));
                var sw = System.Diagnostics.Stopwatch.StartNew();
                using var req = new HttpRequestMessage(HttpMethod.Get, $"{cand}/api/client/v1/ping");
                using var resp = await _http.SendAsync(req, cts.Token).ConfigureAwait(false);
                sw.Stop();
                if (!resp.IsSuccessStatusCode) return (DiscoveredServer?)null;
                var txt = await resp.Content.ReadAsStringAsync(cts.Token).ConfigureAwait(false);
                using var doc = JsonDocument.Parse(txt);
                var r = doc.RootElement;
                return new DiscoveredServer(
                    GetStr(r, "server_id") ?? cand,
                    GetStr(r, "name") ?? "TrackFerry 实例",
                    cand,
                    GetStr(r, "version") ?? "",
                    GetStr(r, "client_proto") ?? "1",
                    (int)sw.ElapsedMilliseconds);
            }
            catch
            {
                return null;
            }
        });

        var probed = await Task.WhenAll(probeTasks).ConfigureAwait(false);
        var byServerId = new Dictionary<string, DiscoveredServer>(StringComparer.OrdinalIgnoreCase);
        foreach (var item in probed)
        {
            if (item is null) continue;
            if (!byServerId.TryGetValue(item.ServerId, out var existing) || item.LatencyMs < existing.LatencyMs)
            {
                byServerId[item.ServerId] = item;
            }
        }
        return byServerId.Values.OrderBy(x => x.LatencyMs).ToList();
    }

    // ==================== 解析辅助 ====================

    private string? NormalizeCover(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return null;
        if (raw.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
            raw.StartsWith("https://", StringComparison.OrdinalIgnoreCase) ||
            raw.StartsWith("ms-appx:", StringComparison.OrdinalIgnoreCase) ||
            raw.StartsWith("data:", StringComparison.OrdinalIgnoreCase))
            return raw;
        var baseUrl = ActiveBaseUrl;
        if (string.IsNullOrWhiteSpace(baseUrl)) return null;
        if (raw.StartsWith("/api/", StringComparison.OrdinalIgnoreCase))
            return $"{baseUrl}{raw}";
        // 保留 / 分隔符（仅按段 URL 编码），匹配 Go /api/client/v1/cover/{id...} 路径路由
        var encoded = string.Join("/", raw.TrimStart('/').Split('/').Select(Uri.EscapeDataString));
        return $"{baseUrl}/api/client/v1/cover/{encoded}";
    }

    private List<TrackItem> ParseClientTracks(JsonElement arr)
    {
        var list = new List<TrackItem>();
        foreach (var el in arr.EnumerateArray())
        {
            list.Add(ParseClientTrack(el));
        }
        return list;
    }

    private TrackItem ParseClientTrack(JsonElement el)
    {
        var id = el.TryGetProperty("id", out var idEl) ? idEl.ToString() : "";
        var title = GetStr(el, "title") ?? "未知曲目";
        var artist = GetStr(el, "artist") ?? "未知歌手";
        var album = GetStr(el, "album") ?? "";
        return new TrackItem(
            id, title, artist, artist, GetStr(el, "album_id") ?? album, album,
            TimeSpan.FromMilliseconds(GetLong(el, "duration_ms")),
            GetStr(el, "format") ?? GetStr(el, "codec") ?? "",
            GetInt(el, "sample_rate"),
            GetInt(el, "bits", GetInt(el, "bit_depth")),
            GetInt(el, "bitrate_kbps"),
            NormalizeCover(GetStr(el, "cover") ?? GetStr(el, "cover_url")),
            0x1A4E5E, 0xF4C95D,
            GetBool(el, "favorite") || GetBool(el, "is_favorite"), false,
            GetBool(el, "is_instrumental"), "曲库", title,
            GetInt(el, "track_no", GetInt(el, "track_number", 1)),
            MediaRevision: GetStr(el, "media_version") is { Length: > 0 } version
                ? version : $"{GetLong(el, "added_ms")}:{GetLong(el, "size")}",
            SourceKey: "library");
    }

    private List<TrackItem> ParseOnlineSongs(JsonElement arr)
    {
        var list = new List<TrackItem>();
        foreach (var el in arr.EnumerateArray())
        {
            var key = GetStr(el, "key") ?? GetStr(el, "online") ?? GetStr(el, "id") ?? "";
            var title = GetStr(el, "title") ?? "未知曲目";
            var artist = GetStr(el, "artist") ?? "未知歌手";
            var album = GetStr(el, "album") ?? "";
            var rawSrc = GetStr(el, "source") ?? "online";
            var rawOrigin = GetStr(el, "origin") ?? "";
            var src = ClientPolicy.SourceName(rawSrc, rawOrigin,
                GetStr(el, "source_name") ?? SourceNames.LabelOf(rawSrc));
            list.Add(new TrackItem(
                key, title, artist, artist, album, album,
                TimeSpan.FromMilliseconds(GetLong(el, "duration_ms")),
                GetStr(el, "format") ?? GetStr(el, "codec") ?? "", GetInt(el, "sample_rate"), GetInt(el, "bits"), GetInt(el, "bitrate_kbps"),
                NormalizeCover(GetStr(el, "cover")),
                0x1A4E5E, 0xF4C95D,
                false, false, false, src, title,
                SourceKey: rawSrc, Origin: rawOrigin));
        }
        return list;
    }

    private List<TrackItem> ParseListEntries(JsonElement arr)
    {
        var list = new List<TrackItem>();
        foreach (var el in arr.EnumerateArray())
        {
            if (el.TryGetProperty("track", out var tr) && tr.ValueKind == JsonValueKind.Object)
            {
                list.Add(ParseClientTrack(tr) with { EntryRef = GetStr(el, "ref") ?? "" });
            }
            else
            {
                var entryRef = GetStr(el, "ref") ?? "";
                var key = GetStr(el, "key") ?? GetStr(el, "online") ?? (entryRef.StartsWith("on:") ? entryRef[3..] : "");
                var missing = GetStr(el, "state") == "missing" || key.Length == 0;
                var title = GetStr(el, "title") ?? "未知曲目";
                var artist = GetStr(el, "artist") ?? "未知歌手";
                var album = GetStr(el, "album") ?? "";
                var rawSrc = GetStr(el, "source") ?? GetStr(el, "state") ?? "online";
                var rawOrigin = GetStr(el, "origin") ?? "";
                var srcLabel = missing ? "暂不可播" : ClientPolicy.SourceName(rawSrc, rawOrigin, SourceNames.LabelOf(rawSrc));
                list.Add(new TrackItem(
                    missing ? $"missing:{list.Count}" : key, title, artist, artist, album, album,
                    TimeSpan.FromMilliseconds(GetLong(el, "duration_ms")),
                    "", 0, 0, 0,
                    NormalizeCover(GetStr(el, "cover")),
                    0x1A4E5E, 0xF4C95D, false, false, false, srcLabel, title, IsMissing: missing, EntryRef: entryRef,
                    SourceKey: missing ? "" : rawSrc, Origin: rawOrigin));
            }
        }
        return list;
    }

    private List<AlbumItem> ParseClientAlbums(JsonElement arr)
    {
        var list = new List<AlbumItem>();
        foreach (var el in arr.EnumerateArray())
        {
            list.Add(ParseClientAlbum(el));
        }
        return list;
    }

    private AlbumItem ParseClientAlbum(JsonElement el)
    {
        var artist = GetStr(el, "artist") ?? "未知歌手";
        return new AlbumItem(
            GetStr(el, "id") ?? "", GetStr(el, "name") ?? GetStr(el, "title") ?? "未知专辑",
            artist, artist, GetInt(el, "year"), "", "",
            NormalizeCover(GetStr(el, "cover") ?? GetStr(el, "cover_url")),
            0x1A4E5E, 0xF4C95D, Array.Empty<string>());
    }

    private List<ArtistItem> ParseClientArtists(JsonElement arr)
    {
        var list = new List<ArtistItem>();
        foreach (var el in arr.EnumerateArray())
        {
            list.Add(ParseClientArtist(el));
        }
        return list;
    }

    private ArtistItem ParseClientArtist(JsonElement el)
    {
        var name = GetStr(el, "name") ?? "未知歌手";
        return new ArtistItem(
            GetStr(el, "id") ?? name, name, GetStr(el, "bio") ?? "",
            NormalizeCover(GetStr(el, "cover") ?? GetStr(el, "avatar_url")),
            0x2F7F8A, Array.Empty<string>(), Array.Empty<string>());
    }

    private static string? ExtractServerError(string text)
    {
        if (string.IsNullOrWhiteSpace(text)) return null;
        try
        {
            using var doc = JsonDocument.Parse(text);
            return GetStr(doc.RootElement, "message") ?? GetStr(doc.RootElement, "error");
        }
        catch { return null; }
    }

    private static bool IsEnvelopeOk(string json)
    {
        if (string.IsNullOrWhiteSpace(json)) return false;
        try
        {
            using var doc = JsonDocument.Parse(json);
            return doc.RootElement.TryGetProperty("ok", out var okProp) && okProp.GetBoolean();
        }
        catch { return false; }
    }

    private static string? GetStr(JsonElement el, string prop)
        => el.TryGetProperty(prop, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;

    private static int GetInt(JsonElement el, string prop, int fallback = 0)
        => el.TryGetProperty(prop, out var v) && v.ValueKind == JsonValueKind.Number && v.TryGetInt32(out var i) ? i : fallback;

    private static long GetLong(JsonElement el, string prop, long fallback = 0)
        => el.TryGetProperty(prop, out var v) && v.ValueKind == JsonValueKind.Number && v.TryGetInt64(out var l) ? l : fallback;

    private static bool GetBool(JsonElement el, string prop)
        => el.TryGetProperty(prop, out var v) && (v.ValueKind == JsonValueKind.True || v.ValueKind == JsonValueKind.False) && v.GetBoolean();

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        CloseMirrors();
        _coreHandle?.Dispose();
        _http.Dispose();
        _mediaHttp.Dispose();
        _syncGate.Dispose();
    }
}
