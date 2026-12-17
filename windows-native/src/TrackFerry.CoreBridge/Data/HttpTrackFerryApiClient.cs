using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;
using TrackFerry.CoreBridge.State;

namespace TrackFerry.CoreBridge.Data;

/// <summary>
/// 真实 TrackFerry Go 后端管理与 SSE 客户端。
/// 1:1 对齐 internal/api 与 web/src/api.ts：Cookie 会话、写操作统一携带 X-Requested-With: trackferry、支持 Bearer Token，并监听 /api/live 实时 SSE。
/// 绝不混用沙盒假数据。
/// </summary>
public sealed partial class HttpTrackFerryApiClient : ITrackFerryApiClient
{
    private readonly CookieContainer _cookies = new();
    private readonly HttpClient _http;
    private readonly HttpClient _sseHttp;
    private readonly SandboxTrackFerryApiClient _guideProvider;
    private CancellationTokenSource? _sseCts;
    private string? _bearerToken;
    private Uri? _serverOrigin;
    private int _revocationNotified;

    public bool IsSandbox => false;
    public string BaseUrl { get; private set; }

    public event EventHandler<CommandFlowRecord>? LiveFlowReceived;
    public event EventHandler<string>? TokenRevoked;
    public event EventHandler? ExperienceChanged;
    public event EventHandler<ServerAddresses>? NetworkChanged;
    public bool HomeControlAllowed { get; set; } = true;

    private void CheckMode(HttpResponseMessage response, string body)
    {
        if (response.StatusCode != HttpStatusCode.Forbidden || !HomeControlAllowed) return;
        try
        {
            using var document = JsonDocument.Parse(body);
            if (document.RootElement.ValueKind == JsonValueKind.Object && GetString(document.RootElement, "error") == "local_only")
                ExperienceChanged?.Invoke(this, EventArgs.Empty);
        }
        catch (JsonException) { }
    }

    private bool AllowsRequest(string path)
    {
        if (HomeControlAllowed) return true;
        var route = path.Split('?')[0];
        return route is "/api/client/v1/me" or "/api/client/v1/me/experience" or "/api/client/v1/network/ack" or "/api/client/v1/logout"
            or "/api/client/v1/update" or "/api/client/v1/update/app" or "/api/client/v1/update/app/file"
            or "/api/me" or "/api/me/password" or "/api/me/devices" or "/api/tech" or "/api/versions"
            or "/api/here" or "/api/comments" or "/api/charts" or "/api/about/funding" or "/api/lists"
            || route.StartsWith("/api/me/devices/", StringComparison.Ordinal)
            || route.StartsWith("/api/charts/", StringComparison.Ordinal)
            || route.StartsWith("/api/library/playlists/", StringComparison.Ordinal)
            || route.StartsWith("/api/lists/", StringComparison.Ordinal) && route != "/api/lists/playlist-writes" &&
               !route.EndsWith("/managers", StringComparison.Ordinal) && !route.EndsWith("/sync", StringComparison.Ordinal)
            || route.StartsWith("/api/client/v1/", StringComparison.Ordinal) && route.Split('/').ElementAtOrDefault(4)
                is "playlists" or "favorites" or "lyrics" or "tracks" or "comments" or "charts" or "search";
    }

    public HttpTrackFerryApiClient(string baseUrl, string? bearerToken = null, SandboxTrackFerryApiClient? fallback = null)
    {
        BaseUrl = baseUrl.TrimEnd('/');
        _serverOrigin = ServerAuthGuard.TryParseOrigin(BaseUrl);
        _bearerToken = string.IsNullOrWhiteSpace(bearerToken) ? null : bearerToken.Trim();
        _guideProvider = fallback ?? new SandboxTrackFerryApiClient();
        var handler = new HttpClientHandler
        {
            CookieContainer = _cookies,
            UseCookies = true,
            AutomaticDecompression = DecompressionMethods.All
        };
        _http = new HttpClient(new TrackFerry.CoreBridge.Diagnostics.DiagHttpHandler(handler))
        {
            Timeout = TimeSpan.FromSeconds(18)
        };
        _http.DefaultRequestHeaders.Add("X-Requested-With", "trackferry");

        // 专用长连接 SSE HttpClient：共享同一个 CookieContainer，Timeout = InfiniteTimeSpan，避免 18 秒被掐断
        var sseHandler = new HttpClientHandler
        {
            CookieContainer = _cookies,
            UseCookies = true,
            AutomaticDecompression = DecompressionMethods.None
        };
        _sseHttp = new HttpClient(sseHandler)
        {
            Timeout = Timeout.InfiniteTimeSpan
        };
        _sseHttp.DefaultRequestHeaders.Add("X-Requested-With", "trackferry");
    }

    public void UpdateEndpoint(string baseUrl, string? bearerToken = null)
    {
        BaseUrl = baseUrl.TrimEnd('/');
        _serverOrigin = ServerAuthGuard.TryParseOrigin(BaseUrl);
        _bearerToken = string.IsNullOrWhiteSpace(bearerToken) ? null : bearerToken.Trim();
        Interlocked.Exchange(ref _revocationNotified, 0);
    }

    /// <summary>
    /// 在家/在外线路切换时仅更新生效地址并保留当前设备令牌，返回地址是否实际发生变化。
    /// </summary>
    public bool UpdateBaseUrl(string baseUrl)
    {
        var normalized = (baseUrl ?? string.Empty).Trim().TrimEnd('/');
        if (string.IsNullOrWhiteSpace(normalized) || string.Equals(BaseUrl, normalized, StringComparison.OrdinalIgnoreCase))
        {
            return false;
        }
        BaseUrl = normalized;
        _serverOrigin = ServerAuthGuard.TryParseOrigin(BaseUrl);
        Interlocked.Exchange(ref _revocationNotified, 0);
        return true;
    }

    private string Url(string path) => $"{BaseUrl}{path}";

    private (HttpRequestMessage Req, string? SentToken) CreateRequest(HttpMethod method, string fullUrl)
    {
        var req = new HttpRequestMessage(method, fullUrl);
        var sent = ServerAuthGuard.AttachBearerIfSameOrigin(req, _bearerToken, _serverOrigin);
        return (req, sent);
    }

    private void CheckTokenRejection(HttpResponseMessage resp, string? sentToken)
    {
        var origins = _serverOrigin is null ? Array.Empty<Uri>() : new[] { _serverOrigin };
        if (ServerAuthGuard.IsTokenRejection(resp, sentToken, _bearerToken, origins))
        {
            if (Interlocked.Exchange(ref _revocationNotified, 1) == 0)
            {
                TokenRevoked?.Invoke(this, "此设备已被移除或登录已失效，请重新登录。");
            }
        }
    }

    private async Task<JsonDocument?> GetJsonAsync(string path, CancellationToken ct, bool experience = false)
    {
        if (!AllowsRequest(path)) return null;
        try
        {
            var (req, sentToken) = CreateRequest(HttpMethod.Get, Url(path));
            if (experience) req.Headers.Add("X-TrackFerry-Experience", "1");
            using (req)
            using (var resp = await _http.SendAsync(req, ct))
            {
                CheckTokenRejection(resp, sentToken);
                if (!resp.IsSuccessStatusCode)
                {
                    if (resp.StatusCode == HttpStatusCode.Forbidden) CheckMode(resp, await resp.Content.ReadAsStringAsync(ct));
                    return null;
                }
                var text = await resp.Content.ReadAsStringAsync(ct);
                return string.IsNullOrWhiteSpace(text) ? null : JsonDocument.Parse(text);
            }
        }
        catch
        {
            return null;
        }
    }

    private async Task<(bool Ok, JsonDocument? Doc, string Error)> SendJsonWithBodyAsync(
        HttpMethod method,
        string path,
        object? payload,
        CancellationToken ct,
        TimeSpan? timeoutOverride = null,
        bool experience = false)
    {
        if (!AllowsRequest(path)) return (false, null, "当前使用纯听模式");
        try
        {
            var (req, sentToken) = CreateRequest(method, Url(path));
            if (experience) req.Headers.Add("X-TrackFerry-Experience", "1");
            using (req)
            {
                if (payload is not null)
                {
                    var json = payload is string raw ? raw : JsonSerializer.Serialize(payload);
                    req.Content = new StringContent(json, Encoding.UTF8, "application/json");
                }
                HttpResponseMessage resp;
                if (timeoutOverride.HasValue)
                {
                    // T8：对长耗时的 AI 测试/找歌/语音试听使用 _sseHttp + 独立长超时令牌，避免被 18s 默认超时提前掐断
                    using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                    timeoutCts.CancelAfter(timeoutOverride.Value);
                    resp = await _sseHttp.SendAsync(req, timeoutCts.Token);
                }
                else
                {
                    resp = await _http.SendAsync(req, ct);
                }
                using (resp)
                {
                    CheckTokenRejection(resp, sentToken);
                    var text = await resp.Content.ReadAsStringAsync(ct);
                    CheckMode(resp, text);
                    JsonDocument? doc = null;
                    if (!string.IsNullOrWhiteSpace(text))
                    {
                        try { doc = JsonDocument.Parse(text); } catch { }
                    }
                    if (resp.IsSuccessStatusCode)
                    {
                        return (true, doc, string.Empty);
                    }
                    var serverMsg = doc is not null ? (GetString(doc.RootElement, "message") ?? GetString(doc.RootElement, "error")) : null;
                    doc?.Dispose();
                    return (false, null, string.IsNullOrWhiteSpace(serverMsg)
                        ? $"服务器返回 {(int)resp.StatusCode}：{(string.IsNullOrWhiteSpace(text) ? resp.ReasonPhrase : text)}"
                        : serverMsg);
                }
            }
        }
        catch (Exception ex)
        {
            return (false, null, $"请求失败：{ex.Message}");
        }
    }

    private async Task<ApiActionResult> SendJsonAsync(HttpMethod method, string path, object? payload, string okMsg, CancellationToken ct)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(method, path, payload, ct);
        doc?.Dispose();
        return ok ? new ApiActionResult(true, okMsg) : new ApiActionResult(false, err);
    }

    // ==================== 1. 会话与认证 ====================

    public async Task<ServerSessionInfo> GetSessionAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/session", ct);
            if (doc is null) return new ServerSessionInfo(false, false, "unknown", BaseUrl);
            var root = doc.RootElement;
            var buildVer = "TrackFerry";
            if (root.TryGetProperty("build", out var buildEl))
            {
                if (buildEl.ValueKind == JsonValueKind.Object)
                {
                    var v = GetString(buildEl, "version");
                    var c = GetString(buildEl, "commit");
                    buildVer = !string.IsNullOrWhiteSpace(v)
                        ? (string.IsNullOrWhiteSpace(c) ? v : $"{v} ({c})")
                        : buildVer;
                }
                else if (buildEl.ValueKind == JsonValueKind.String)
                {
                    buildVer = buildEl.GetString() ?? buildVer;
                }
            }
            return new ServerSessionInfo(
                GetBool(root, "authenticated"),
                GetBool(root, "setup_required"),
                buildVer,
                BaseUrl);
        }
        catch
        {
            return new ServerSessionInfo(false, false, "unreachable", BaseUrl);
        }
    }

    public Task<ApiActionResult> LoginAsync(string password, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/login", new { password, remember = true }, "管理员登录成功。", ct);

    public Task<ApiActionResult> LogoutAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/logout", new { }, "已退出管理员登录。", ct);

    public Task<ApiActionResult> LogoutDeviceAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/client/v1/logout", new { }, "已退出登录", ct);

    // ==================== 2. 小爱音箱与控制 ====================

    public async Task<IReadOnlyList<SpeakerDevice>> GetSpeakersAsync(CancellationToken ct = default)
    {
        try
        {
            var devTask = GetJsonAsync("/api/devices", ct);
            var obsTask = GetJsonAsync("/api/observer", ct);
            await Task.WhenAll(devTask, obsTask);
            using var doc = devTask.Result;
            using var obsDoc = obsTask.Result;
            if (doc is null || !doc.RootElement.TryGetProperty("devices", out var arr)) return Array.Empty<SpeakerDevice>();

            var watchMap = new Dictionary<string, (string State, int Recorded)>(StringComparer.OrdinalIgnoreCase);
            if (obsDoc is not null && obsDoc.RootElement.TryGetProperty("devices", out var obsArr) && obsArr.ValueKind == JsonValueKind.Array)
            {
                foreach (var o in obsArr.EnumerateArray())
                {
                    var oid = GetString(o, "device_id");
                    if (!string.IsNullOrEmpty(oid))
                    {
                        watchMap[oid] = (GetString(o, "state") ?? "", GetInt(o, "recorded"));
                    }
                }
            }

            var list = new List<SpeakerDevice>();
            foreach (var d in arr.EnumerateArray())
            {
                var id = GetString(d, "device_id") ?? "";
                var notes = new List<string>();
                if (d.TryGetProperty("notes", out var nArr) && nArr.ValueKind == JsonValueKind.Array)
                {
                    foreach (var n in nArr.EnumerateArray())
                    {
                        var txt = GetString(n, "text");
                        if (!string.IsNullOrWhiteSpace(txt)) notes.Add(txt);
                    }
                }
                watchMap.TryGetValue(id, out var w);

                // 从设备本体或嵌套 playing/state 读取实时状态（N6）
                var vol = GetInt(d, "volume", 45);
                var isPlaying = GetBool(d, "playing") || GetBool(d, "is_playing") ||
                                string.Equals(GetString(d, "phase"), "playing", StringComparison.OrdinalIgnoreCase);
                var curTitle = GetString(d, "current_title") ?? GetString(d, "title");
                var curArtist = GetString(d, "current_artist") ?? GetString(d, "artist");
                if (d.TryGetProperty("current", out var curObj) && curObj.ValueKind == JsonValueKind.Object)
                {
                    curTitle ??= GetString(curObj, "title");
                    curArtist ??= GetString(curObj, "artist");
                }

                list.Add(new SpeakerDevice(
                    id,
                    GetString(d, "name") ?? "未命名音箱",
                    GetString(d, "alias") ?? "",
                    GetString(d, "model") ?? "",
                    GetString(d, "hardware") ?? "",
                    GetString(d, "presence") ?? "offline",
                    GetString(d, "mode") ?? "off",
                    GetBool(d, "in_account"),
                    GetBool(d, "takeover_allowed"),
                    GetBool(d, "can_wake"),
                    GetBool(d, "can_hush"),
                    GetString(d, "hush") ?? "normal",
                    GetBool(d, "mp3"),
                    GetBool(d, "can_mp3"),
                    CurrentTrackTitle: curTitle,
                    CurrentTrackArtist: curArtist,
                    IsPlaying: isPlaying,
                    Volume: vol,
                    ServerMp3: GetBool(d, "server_mp3"),
                    CoverAudioId: GetString(d, "cover_audio_id"),
                    UsesMusicApi: GetBool(d, "uses_music_api"),
                    Notes: notes,
                    WatchState: string.IsNullOrEmpty(w.State) ? null : w.State,
                    WatchRecorded: w.Recorded));
            }

            // 并发补充在线且已接入音箱的实时播放态/音量（GET /api/devices/{id}/control）
            var activeTargets = list
                .Select((sp, idx) => (sp, idx))
                .Where(x => x.sp.InAccount && !string.Equals(x.sp.Mode, "off", StringComparison.OrdinalIgnoreCase) &&
                            string.Equals(x.sp.Presence, "online", StringComparison.OrdinalIgnoreCase))
                .Take(8)
                .ToList();
            if (activeTargets.Count > 0)
            {
                var ctrlTasks = activeTargets.Select(async item =>
                {
                    try
                    {
                        using var cdoc = await GetJsonAsync($"/api/devices/{Uri.EscapeDataString(item.sp.DeviceId)}/control", ct);
                        if (cdoc is null) return (item.idx, (SpeakerDevice?)null);
                        var cr = cdoc.RootElement;
                        var v = cr.TryGetProperty("volume", out var ve) && ve.TryGetInt32(out var vv) ? vv : item.sp.Volume;
                        var phase = GetString(cr, "phase") ?? GetString(cr, "state") ?? "";
                        var playing = string.Equals(phase, "playing", StringComparison.OrdinalIgnoreCase) || GetBool(cr, "playing");
                        var title = GetString(cr, "title") ?? item.sp.CurrentTrackTitle;
                        var artist = GetString(cr, "artist") ?? item.sp.CurrentTrackArtist;
                        if (cr.TryGetProperty("song", out var sObj) && sObj.ValueKind == JsonValueKind.Object)
                        {
                            title = GetString(sObj, "title") ?? title;
                            artist = GetString(sObj, "artist") ?? artist;
                        }
                        return (item.idx, (SpeakerDevice?)(item.sp with
                        {
                            Volume = Math.Clamp(v, 0, 100),
                            IsPlaying = playing,
                            CurrentTrackTitle = title,
                            CurrentTrackArtist = artist
                        }));
                    }
                    catch
                    {
                        return (item.idx, (SpeakerDevice?)null);
                    }
                }).ToList();

                var updates = await Task.WhenAll(ctrlTasks);
                foreach (var (idx, updated) in updates)
                {
                    if (updated is not null) list[idx] = updated;
                }
            }
            return list;
        }
        catch
        {
            return Array.Empty<SpeakerDevice>();
        }
    }

    public Task<ApiActionResult> SyncSpeakersFromXiaomiAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/devices/sync", new { }, "已从小米账号同步音箱列表。", ct);

    public Task<ApiActionResult> UpdateSpeakerModeAsync(string deviceId, string mode, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Patch, $"/api/devices/{Uri.EscapeDataString(deviceId)}", new { mode }, "音箱接入模式已更新。", ct);

    public async Task<ApiActionResult> UpdateSpeakerOptionsAsync(string deviceId, string hushMode, bool losslessToMp3, CancellationToken ct = default)
    {
        // Go 服务端 PATCH /api/devices/{id} 收到 hush 会立即 return，需分两次提交以保证 hush 与 mp3 均落盘
        var path = $"/api/devices/{Uri.EscapeDataString(deviceId)}";
        var r1 = await SendJsonAsync(HttpMethod.Patch, path, new { hush = hushMode }, "音箱静音策略已保存。", ct);
        if (!r1.Ok) return r1;
        return await SendJsonAsync(HttpMethod.Patch, path, new { mp3 = losslessToMp3 }, "音箱策略已保存。", ct);
    }

    public Task<ApiActionResult> UpdateSpeakerCoverAudioIdAsync(string deviceId, string coverAudioId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Patch, $"/api/devices/{Uri.EscapeDataString(deviceId)}", new { cover_audio_id = coverAudioId.Trim() }, "带屏默认封面已保存。", ct);

    public Task<ApiActionResult> TestSpeakerTakeoverAsync(string deviceId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, $"/api/devices/{Uri.EscapeDataString(deviceId)}/takeover-test", new { source = "tone" }, "已发起接管测试。", ct);

    public async Task<StereoPairsOverview> GetStereoPairsAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/stereo", ct);
            if (doc is null) return new StereoPairsOverview(Array.Empty<StereoPairModel>(), true);
            var root = doc.RootElement;
            var list = new List<StereoPairModel>();
            if (root.TryGetProperty("pairs", out var arr) && arr.ValueKind == JsonValueKind.Array)
            {
                foreach (var item in arr.EnumerateArray())
                {
                    var parsed = ParseStereoPair(item);
                    if (parsed is not null) list.Add(parsed);
                }
            }
            var ready = !root.TryGetProperty("stream_ready", out var readyEl) || readyEl.ValueKind != JsonValueKind.False;
            return new StereoPairsOverview(list, ready);
        }
        catch
        {
            return new StereoPairsOverview(Array.Empty<StereoPairModel>(), true);
        }
    }

    public async Task<(bool Ok, StereoPairModel? Pair, string Message)> SaveStereoPairAsync(StereoPairDraftModel draft, CancellationToken ct = default)
    {
        var payload = new Dictionary<string, object>
        {
            ["name"] = draft.Name,
            ["lead_device_id"] = draft.LeadDeviceId,
            ["peer_device_id"] = draft.PeerDeviceId,
            ["play_api"] = draft.PlayApi,
            ["verified"] = draft.Verified,
        };
        if (!string.IsNullOrWhiteSpace(draft.Id))
        {
            payload["id"] = draft.Id;
        }
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/stereo", payload, ct);
        using (doc)
        {
            if (!ok) return (false, null, err);
            StereoPairModel? saved = null;
            if (doc is not null && doc.RootElement.TryGetProperty("pair", out var pairEl) && pairEl.ValueKind == JsonValueKind.Object)
            {
                saved = ParseStereoPair(pairEl);
            }
            return (true, saved, $"已保存立体声组合「{saved?.Name ?? draft.Name}」。");
        }
    }

    public Task<ApiActionResult> DeleteStereoPairAsync(string pairId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, $"/api/stereo/{Uri.EscapeDataString(pairId)}", null, "已解散立体声组合，两台音箱恢复独立接管。", ct);

    public async Task<(bool Ok, StereoTestRunModel? Run, string Message)> TestStereoPairAsync(
        string deviceId,
        string? peerDeviceId,
        string playApi,
        string source = "stereo_tone",
        CancellationToken ct = default)
    {
        var payload = new Dictionary<string, object>
        {
            ["device_id"] = deviceId,
            ["play_api"] = playApi,
            ["source"] = string.IsNullOrWhiteSpace(source) ? "stereo_tone" : source,
        };
        if (!string.IsNullOrWhiteSpace(peerDeviceId))
        {
            payload["peer_device_id"] = peerDeviceId;
        }
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/stereo/test", payload, ct);
        using (doc)
        {
            if (!ok) return (false, null, err);
            var run = doc is not null ? ParseStereoTestRun(doc.RootElement) : null;
            return (true, run, "已发送立体声专项测试音。");
        }
    }

    public async Task<(IReadOnlyList<StereoTestRunModel> Runs, bool StreamReady)> GetTakeoverRunsAsync(int limit = 30, CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync($"/api/takeover/runs?limit={Math.Clamp(limit, 1, 100)}", ct);
            if (doc is null) return (Array.Empty<StereoTestRunModel>(), true);
            var root = doc.RootElement;
            var list = new List<StereoTestRunModel>();
            if (root.TryGetProperty("runs", out var arr) && arr.ValueKind == JsonValueKind.Array)
            {
                foreach (var item in arr.EnumerateArray())
                {
                    list.Add(ParseStereoTestRun(item));
                }
            }
            var ready = !root.TryGetProperty("stream_ready", out var readyEl) || readyEl.ValueKind != JsonValueKind.False;
            return (list, ready);
        }
        catch
        {
            return (Array.Empty<StereoTestRunModel>(), true);
        }
    }

    private static StereoPairModel? ParseStereoPair(JsonElement item)
    {
        var id = GetString(item, "id");
        if (string.IsNullOrWhiteSpace(id)) return null;
        var leadId = GetString(item, "lead_device_id") ?? "";
        var peerId = GetString(item, "peer_device_id") ?? "";
        return new StereoPairModel(
            Id: id,
            Name: GetString(item, "name") ?? "立体声组合",
            LeadDeviceId: leadId,
            PeerDeviceId: peerId,
            PlayApi: GetString(item, "play_api") ?? "",
            PlayApiMethod: GetString(item, "play_api_method") ?? "",
            Verified: GetBool(item, "verified"),
            LeadName: GetString(item, "lead_name") ?? leadId,
            PeerName: GetString(item, "peer_name") ?? peerId,
            LeadHardware: GetString(item, "lead_hardware") ?? "",
            PeerHardware: GetString(item, "peer_hardware") ?? "",
            LeadMode: GetString(item, "lead_mode") ?? "",
            PeerMode: GetString(item, "peer_mode") ?? "",
            LeadOnline: GetBool(item, "lead_online"),
            PeerOnline: GetBool(item, "peer_online"));
    }

    private static StereoTestRunModel ParseStereoTestRun(JsonElement item)
    {
        var steps = new List<string>();
        if (item.TryGetProperty("steps", out var arr) && arr.ValueKind == JsonValueKind.Array)
        {
            foreach (var st in arr.EnumerateArray())
            {
                var stepCode = GetString(st, "step") ?? "";
                var stepLabel = stepCode switch
                {
                    "status" => "读取状态",
                    "mute" => "静音",
                    "stop1" => "停止小爱",
                    "stop2" => "再停一次",
                    "wait" => "等小爱说完",
                    "play" => "推送音频",
                    "fetched" => "音箱取流",
                    "foreign" => "小爱抢回，再停",
                    "replay" => "重新推送",
                    "confirmed" => "确认在播",
                    "restore" => "恢复音量",
                    "cancelled" => "被新口令取代",
                    "ended" => "放完",
                    _ => stepCode
                };
                var detail = GetString(st, "detail") ?? "";
                var ok = !st.TryGetProperty("ok", out var okEl) || okEl.ValueKind != JsonValueKind.False;
                var prefix = ok ? "✓" : "✕";
                steps.Add(string.IsNullOrWhiteSpace(detail) ? $"{prefix} {stepLabel}" : $"{prefix} {stepLabel}：{detail}");
            }
        }
        return new StereoTestRunModel(
            Id: GetLong(item, "id"),
            DeviceId: GetString(item, "device_id") ?? "",
            DeviceName: GetString(item, "device_name") ?? "",
            Outcome: GetString(item, "outcome") ?? "running",
            Detail: GetString(item, "detail") ?? "",
            Steps: steps);
    }

    public Task<ApiActionResult> SendSpeakerControlAsync(string deviceId, string action, int? volume = null, CancellationToken ct = default, long? positionMs = null)
    {
        var normalized = action == "prev" ? "previous" : action;
        var body = new Dictionary<string, object> { ["action"] = normalized };
        if (volume.HasValue) body["volume"] = volume.Value;
        if (positionMs.HasValue) body["position"] = Math.Max(0, positionMs.Value);
        return SendJsonAsync(
            HttpMethod.Post,
            $"/api/devices/{Uri.EscapeDataString(deviceId)}/control",
            body,
            $"已发送 {normalized} 指令。",
            ct);
    }

    public Task<ApiActionResult> PlayTrackOnSpeakerAsync(string deviceId, TrackItem track, CancellationToken ct = default)
    {
        object body = long.TryParse(track.Id, out var numericId)
            ? new { source = "track", track_id = numericId }
            : new { source = "online", id = track.Id, title = track.Title, artist = track.ArtistName };
        return SendJsonAsync(HttpMethod.Post, $"/api/devices/{Uri.EscapeDataString(deviceId)}/play", body, $"已推送《{track.Title}》到音箱。", ct);
    }

    // ==================== 3. 音乐闹钟 ====================

    public async Task<IReadOnlyList<SpeakerAlarm>> GetAlarmsAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/alarms", ct);
            if (doc is null || !doc.RootElement.TryGetProperty("alarms", out var arr)) return Array.Empty<SpeakerAlarm>();
            var list = new List<SpeakerAlarm>();
            foreach (var a in arr.EnumerateArray())
            {
                string? nextSummary = null;
                if (a.TryGetProperty("next", out var nextArr) && nextArr.ValueKind == JsonValueKind.Array && nextArr.GetArrayLength() > 0)
                {
                    var n0 = nextArr[0];
                    nextSummary = $"{GetString(n0, "date")} {GetString(n0, "time")} {GetString(n0, "weekday")}".Trim();
                }
                string? activeStatus = null;
                if (a.TryGetProperty("active", out var actEl) && actEl.ValueKind == JsonValueKind.Object)
                {
                    activeStatus = GetString(actEl, "status");
                }
                list.Add(new SpeakerAlarm(
                    GetLong(a, "id"),
                    GetString(a, "name") ?? "音乐闹钟",
                    GetBool(a, "enabled"),
                    GetString(a, "device_id") ?? "",
                    GetString(a, "device_name") ?? "",
                    GetInt(a, "hour"),
                    GetInt(a, "minute"),
                    GetString(a, "repeat_kind") ?? "once",
                    GetString(a, "source_kind") ?? "favorites",
                    GetString(a, "source_label") ?? "我的收藏",
                    GetInt(a, "volume", 40),
                    GetBool(a, "restore_volume"),
                    GetBool(a, "shuffle"),
                    nextSummary,
                    activeStatus,
                    GetInt(a, "weekdays_mask", 0b0111110),
                    GetString(a, "end_mode") ?? "duration",
                    GetInt(a, "end_value", 30),
                    GetString(a, "conflict_mode") ?? "interrupt",
                    GetBool(a, "fallback_tone"),
                    GetString(a, "source_ref") ?? "",
                    !a.TryGetProperty("can_edit", out var ceEl) || ceEl.ValueKind != JsonValueKind.False,
                    GetString(a, "created_by_name") ?? ""));
            }
            return list;
        }
        catch
        {
            return Array.Empty<SpeakerAlarm>();
        }
    }

    public async Task<ApiActionResult> ToggleAlarmAsync(long alarmId, bool enabled, CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/alarms", ct);
        if (doc is null || !doc.RootElement.TryGetProperty("alarms", out var arr))
        {
            return new ApiActionResult(false, "未能读取闹钟列表，请检查服务端连接。");
        }

        JsonElement? target = null;
        foreach (var item in arr.EnumerateArray())
        {
            if (GetLong(item, "id") == alarmId)
            {
                target = item;
                break;
            }
        }
        if (target is null) return new ApiActionResult(false, $"未找到编号为 {alarmId} 的闹钟。");

        var a = target.Value;
        var draft = new AlarmDraftModel(
            GetString(a, "name") ?? "音乐闹钟",
            enabled,
            GetString(a, "device_id") ?? "",
            GetInt(a, "hour"),
            GetInt(a, "minute"),
            GetString(a, "repeat_kind") ?? "once",
            GetInt(a, "weekdays_mask", 0b0111110),
            GetString(a, "source_kind") ?? "favorites",
            GetString(a, "source_ref") ?? "",
            GetString(a, "source_label") ?? "我的收藏",
            GetBool(a, "shuffle"),
            GetString(a, "end_mode") ?? "duration",
            GetInt(a, "end_value", 30),
            GetInt(a, "volume", 40),
            GetBool(a, "restore_volume"),
            GetString(a, "conflict_mode") ?? "interrupt",
            GetBool(a, "fallback_tone"));

        var res = await UpdateAlarmAsync(alarmId, draft, ct);
        return res.Ok ? new ApiActionResult(true, enabled ? "闹钟已开启。" : "闹钟已关闭。") : res;
    }

    public Task<ApiActionResult> CreateAlarmAsync(string name, string deviceId, int hour, int minute, string repeatKind, string sourceLabel, int volume, CancellationToken ct = default, int weekdaysMask = 0b0111110, string sourceKind = "favorites", bool shuffle = true, string endMode = "duration", int endValue = 30, bool restoreVolume = true, bool fallbackTone = true, string conflictMode = "interrupt", string sourceRef = "")
        => SendJsonAsync(HttpMethod.Post, "/api/alarms", new
        {
            name,
            enabled = true,
            device_id = deviceId,
            hour,
            minute,
            repeat_kind = repeatKind,
            weekdays_mask = weekdaysMask,
            source_kind = sourceKind,
            source_ref = sourceRef,
            source_label = sourceLabel,
            shuffle,
            end_mode = endMode,
            end_value = endValue,
            volume,
            restore_volume = restoreVolume,
            conflict_mode = conflictMode,
            fallback_tone = fallbackTone
        }, "已创建音乐闹钟。", ct);

    public Task<ApiActionResult> UpdateAlarmAsync(long alarmId, AlarmDraftModel draft, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, $"/api/alarms/{alarmId}", new
        {
            name = draft.Name,
            enabled = draft.Enabled,
            device_id = draft.DeviceId,
            hour = draft.Hour,
            minute = draft.Minute,
            repeat_kind = draft.RepeatKind,
            weekdays_mask = draft.WeekdaysMask,
            source_kind = draft.SourceKind,
            source_ref = draft.SourceRef,
            source_label = draft.SourceLabel,
            shuffle = draft.Shuffle,
            end_mode = draft.EndMode,
            end_value = draft.EndValue,
            volume = draft.Volume,
            restore_volume = draft.RestoreVolume,
            conflict_mode = draft.ConflictMode,
            fallback_tone = draft.FallbackTone
        }, "已更新音乐闹钟。", ct);

    public Task<ApiActionResult> DeleteAlarmAsync(long alarmId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, $"/api/alarms/{alarmId}", null, "已删除闹钟。", ct);

    public Task<ApiActionResult> TestAlarmAsync(long alarmId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, $"/api/alarms/{alarmId}/test", new { }, "已触发闹钟试响。", ct);

    public Task<ApiActionResult> StopAlarmAsync(long alarmId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, $"/api/alarms/{alarmId}/stop", new { }, "已停止当前响铃。", ct);

    public Task<ApiActionResult> SnoozeAlarmAsync(long alarmId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, $"/api/alarms/{alarmId}/snooze", new { }, "已延后 5 分钟再次响铃。", ct);

    public Task<ApiActionResult> RefreshAlarmCalendarAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/alarms/calendar/refresh", new { }, "已刷新中国法定节假日调休日历。", ct);

    // ==================== 4. AI 问答（严格对齐 /api/ai-mode 的 { config, stream_ready }） ====================

    public async Task<AiModeConfig> GetAiConfigAsync(CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/ai-mode", ct);
        if (doc is null)
        {
            return new AiModeConfig(false, "chat", "", "", "进入 AI 模式", "", false);
        }
        var root = doc.RootElement;
        var streamReady = GetBool(root, "stream_ready");
        var cfg = root.TryGetProperty("config", out var cfgObj) && cfgObj.ValueKind == JsonValueKind.Object ? cfgObj : root;
        var chat = cfg.TryGetProperty("chat", out var chatObj) && chatObj.ValueKind == JsonValueKind.Object ? chatObj : cfg;
        var speech = cfg.TryGetProperty("speech", out var speechObj) && speechObj.ValueKind == JsonValueKind.Object ? speechObj : default;

        var devices = new List<AiTargetDevice>();
        if (cfg.TryGetProperty("devices", out var devArr) && devArr.ValueKind == JsonValueKind.Array)
        {
            foreach (var d in devArr.EnumerateArray())
            {
                var did = GetString(d, "id");
                if (!string.IsNullOrEmpty(did))
                {
                    devices.Add(new AiTargetDevice(did, GetBool(d, "continuous")));
                }
            }
        }

        return new AiModeConfig(
            Enabled: GetBool(cfg, "enabled"),
            Provider: GetString(chat, "kind") ?? "chat",
            BaseUrl: GetString(chat, "url") ?? "",
            Model: GetString(chat, "model") ?? "",
            TriggerPhrase: GetString(cfg, "phrase") ?? "进入 AI 模式",
            SystemPrompt: GetString(cfg, "prompt") ?? "",
            HasApiKey: GetBool(chat, "has_key"),
            Identity: GetString(cfg, "identity") ?? "你是 TrackFerry 的家庭语音助手。",
            WaitCue: !cfg.TryGetProperty("wait_cue", out _) || GetBool(cfg, "wait_cue"),
            MusicSkill: !cfg.TryGetProperty("music_skill", out _) || GetBool(cfg, "music_skill"),
            SpeechKind: speech.ValueKind == JsonValueKind.Object ? (GetString(speech, "kind") ?? "xiaoai") : "xiaoai",
            SpeechUrl: speech.ValueKind == JsonValueKind.Object ? (GetString(speech, "url") ?? "") : "",
            SpeechModel: speech.ValueKind == JsonValueKind.Object ? (GetString(speech, "model") ?? "") : "",
            SpeechVoice: speech.ValueKind == JsonValueKind.Object ? (GetString(speech, "voice") ?? "") : "",
            SpeechStyle: speech.ValueKind == JsonValueKind.Object ? (GetString(speech, "style") ?? "") : "",
            SpeechHasKey: speech.ValueKind == JsonValueKind.Object && GetBool(speech, "has_key"),
            Fallback: GetString(cfg, "fallback") ?? "",
            Devices: devices,
            StreamReady: streamReady);
    }

    public Task<ApiActionResult> SaveAiConfigAsync(AiModeConfig config, string? apiKey = null, string? speechApiKey = null, CancellationToken ct = default)
    {
        var payload = new
        {
            enabled = config.Enabled,
            phrase = config.TriggerPhrase,
            identity = config.Identity,
            prompt = config.SystemPrompt,
            wait_cue = config.WaitCue,
            music_skill = config.MusicSkill,
            chat = new
            {
                kind = config.Provider,
                url = config.BaseUrl,
                model = config.Model,
                key = string.IsNullOrEmpty(apiKey) ? "" : apiKey,
                has_key = config.HasApiKey || !string.IsNullOrEmpty(apiKey)
            },
            speech = new
            {
                kind = config.SpeechKind,
                url = config.SpeechUrl,
                model = config.SpeechModel,
                voice = config.SpeechVoice,
                style = config.SpeechStyle,
                key = string.IsNullOrEmpty(speechApiKey) ? "" : speechApiKey,
                has_key = config.SpeechHasKey || !string.IsNullOrEmpty(speechApiKey)
            },
            fallback = config.Fallback,
            devices = (config.Devices ?? Array.Empty<AiTargetDevice>()).Select(d => new { id = d.Id, continuous = d.Continuous }).ToArray()
        };
        return SendJsonAsync(HttpMethod.Put, "/api/ai-mode", payload, "AI 问答配置已保存。", ct);
    }

    public async Task<IReadOnlyList<string>> FetchAiModelsAsync(string kind, string url, string? apiKey = null, bool hasKey = false, CancellationToken ct = default)
    {
        var (ok, doc, _) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/ai-mode/models", new
        {
            kind,
            url,
            model = "",
            key = apiKey ?? "",
            has_key = hasKey || !string.IsNullOrEmpty(apiKey)
        }, ct);
        if (!ok || doc is null) return Array.Empty<string>();
        using (doc)
        {
            if (!doc.RootElement.TryGetProperty("models", out var arr) || arr.ValueKind != JsonValueKind.Array)
                return Array.Empty<string>();
            return arr.EnumerateArray().Where(x => x.ValueKind == JsonValueKind.String).Select(x => x.GetString() ?? "").Where(x => !string.IsNullOrWhiteSpace(x)).ToList();
        }
    }

    public async Task<IReadOnlyList<AiHistoryItem>> GetAiHistoryAsync(CancellationToken ct = default)
    {
        try
        {
            // T2：严格对齐 internal/aimode/history.go 的 HistoryPage -> items[] (SessionSummary) -> turns[] (TurnSummary)
            using var doc = await GetJsonAsync("/api/ai-mode/history", ct);
            if (doc is null) return Array.Empty<AiHistoryItem>();
            JsonElement arr;
            if (!doc.RootElement.TryGetProperty("items", out arr) &&
                !doc.RootElement.TryGetProperty("turns", out arr) &&
                !doc.RootElement.TryGetProperty("sessions", out arr))
            {
                return Array.Empty<AiHistoryItem>();
            }
            var list = new List<AiHistoryItem>();
            foreach (var session in arr.EnumerateArray())
            {
                var sessionDevice = GetString(session, "device") ?? GetString(session, "device_name") ?? "音箱";
                var sessionTitle = GetString(session, "title") ?? "";
                var sessionAtMs = GetLong(session, "at");

                if (session.TryGetProperty("turns", out var turnsArr) &&
                    turnsArr.ValueKind == JsonValueKind.Array &&
                    turnsArr.GetArrayLength() > 0)
                {
                    foreach (var turn in turnsArr.EnumerateArray())
                    {
                        var turnAtMs = GetLong(turn, "at", sessionAtMs);
                        var atTime = turnAtMs > 0
                            ? DateTimeOffset.FromUnixTimeMilliseconds(turnAtMs).ToLocalTime()
                            : DateTimeOffset.Now;
                        var q = GetString(turn, "title") ?? sessionTitle;
                        var note = GetString(turn, "note");
                        var stage = GetString(turn, "stage") ?? "";
                        var ans = !string.IsNullOrWhiteSpace(note) ? note : (string.IsNullOrWhiteSpace(stage) ? "（点击查看详细对话）" : $"[{stage}]");
                        list.Add(new AiHistoryItem(
                            GetLong(turn, "id", GetLong(session, "id")),
                            GetString(turn, "device") ?? sessionDevice,
                            q,
                            ans,
                            stage,
                            GetInt(turn, "elapsed_ms"),
                            atTime));
                    }
                }
                else
                {
                    var atTime = sessionAtMs > 0
                        ? DateTimeOffset.FromUnixTimeMilliseconds(sessionAtMs).ToLocalTime()
                        : DateTimeOffset.Now;
                    var q = GetString(session, "title") ?? GetString(session, "question") ?? "";
                    var note = GetString(session, "note") ?? GetString(session, "answer") ?? GetString(session, "stage") ?? "";
                    list.Add(new AiHistoryItem(
                        GetLong(session, "id"),
                        sessionDevice,
                        q,
                        note,
                        GetString(session, "stage") ?? GetString(session, "model") ?? "",
                        GetInt(session, "elapsed_ms", GetInt(session, "ms")),
                        atTime));
                }
            }
            return list;
        }
        catch
        {
            return Array.Empty<AiHistoryItem>();
        }
    }

    public async Task<string?> GetAiTurnDetailAsync(long turnId, CancellationToken ct = default)
    {
        if (turnId <= 0) return null;
        try
        {
            using var doc = await GetJsonAsync($"/api/ai-mode/history/{turnId}", ct);
            if (doc is null) return null;
            var r = doc.RootElement;
            var lines = new List<string>();
            var q = GetString(r, "question") ?? GetString(r, "title") ?? "";
            if (!string.IsNullOrWhiteSpace(q)) lines.Add($"完整提问：{q}");
            var note = GetString(r, "note");
            if (!string.IsNullOrWhiteSpace(note)) lines.Add($"结果摘要：{note}");
            if (r.TryGetProperty("models", out var mArr) && mArr.ValueKind == JsonValueKind.Array && mArr.GetArrayLength() > 0)
            {
                lines.Add("\n模型推理链路：");
                foreach (var m in mArr.EnumerateArray())
                {
                    var model = GetString(m, "model") ?? "模型";
                    var ms = GetLong(m, "ms");
                    var txt = GetString(m, "text");
                    var err = GetString(m, "error");
                    var body = !string.IsNullOrWhiteSpace(err) ? $"失败：{err}" : (txt ?? "");
                    lines.Add($"• {model} ({ms} ms)：{body}");
                }
            }
            if (r.TryGetProperty("speech", out var spArr) && spArr.ValueKind == JsonValueKind.Array && spArr.GetArrayLength() > 0)
            {
                lines.Add("\n播报语音：");
                foreach (var sp in spArr.EnumerateArray())
                {
                    var voice = GetString(sp, "voice") ?? GetString(sp, "kind") ?? "语音";
                    lines.Add($"• [{voice}] {GetString(sp, "text")}");
                }
            }
            return string.Join("\n", lines);
        }
        catch
        {
            return null;
        }
    }

    public async Task<ApiActionResult> AskAiDemoAsync(string question, string deviceName, AiModeConfig? draft = null, string? apiKey = null, CancellationToken ct = default)
    {
        var cfg = draft ?? await GetAiConfigAsync(ct);
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/ai-mode/test", new
        {
            chat = new
            {
                kind = cfg.Provider,
                url = cfg.BaseUrl,
                model = cfg.Model,
                key = apiKey ?? "",
                has_key = cfg.HasApiKey || !string.IsNullOrEmpty(apiKey)
            },
            identity = cfg.Identity,
            prompt = cfg.SystemPrompt,
            text = question
        }, ct, timeoutOverride: TimeSpan.FromSeconds(35));
        if (!ok) return new ApiActionResult(false, err);
        if (doc is null) return new ApiActionResult(true, "AI 测试问答已完成。");
        using (doc)
        {
            var reply = GetString(doc.RootElement, "text") ?? "（无回复内容）";
            var ms = GetInt(doc.RootElement, "ms");
            return new ApiActionResult(true, ms > 0 ? $"[{ms / 1000.0:0.00}s] {reply}" : reply);
        }
    }

    public async Task<ApiActionResult> PreviewAiMusicAsync(string clue, string deviceId, AiModeConfig? draft = null, string? apiKey = null, CancellationToken ct = default)
    {
        var cfg = draft ?? await GetAiConfigAsync(ct);
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/ai-mode/music/preview", new
        {
            chat = new
            {
                kind = cfg.Provider,
                url = cfg.BaseUrl,
                model = cfg.Model,
                key = apiKey ?? "",
                has_key = cfg.HasApiKey || !string.IsNullOrEmpty(apiKey)
            },
            text = clue,
            device = deviceId
        }, ct, timeoutOverride: TimeSpan.FromSeconds(35));
        if (!ok) return new ApiActionResult(false, err);
        if (doc is null) return new ApiActionResult(true, "AI 找歌线索测试完成。");
        using (doc)
        {
            var r = doc.RootElement;
            var parts = new List<string>();
            if (r.TryGetProperty("candidates", out var cands) && cands.ValueKind == JsonValueKind.Array && cands.GetArrayLength() > 0)
            {
                foreach (var c in cands.EnumerateArray().Take(3))
                {
                    parts.Add($"《{GetString(c, "title")}》- {GetString(c, "artist")} ({GetString(c, "source")})");
                }
            }
            var reply = GetString(r, "text") ?? "";
            var dest = GetString(r, "destination");
            var head = parts.Count > 0 ? $"命中候选：{string.Join("；", parts)}。" : "";
            var destTxt = !string.IsNullOrWhiteSpace(dest) ? $"[目标：{dest}] " : "";
            return new ApiActionResult(true, $"{destTxt}{head}{reply}".Trim());
        }
    }

    public async Task<ApiActionResult> PreviewAiVoiceAsync(AiModeConfig draft, string text, string deviceId, string? speechApiKey = null, CancellationToken ct = default)
    {
        var (ok, msg, _, _) = await PreviewAiVoiceWithAudioAsync(draft, text, deviceId, speechApiKey, ct);
        return new ApiActionResult(ok, msg);
    }

    public async Task<(bool Ok, string Message, byte[]? AudioBytes, string? ContentType)> PreviewAiVoiceWithAudioAsync(
        AiModeConfig draft,
        string text,
        string deviceId,
        string? speechApiKey = null,
        CancellationToken ct = default)
    {
        try
        {
            var payload = new
            {
                voice = new
                {
                    kind = draft.SpeechKind,
                    url = draft.SpeechUrl,
                    model = draft.SpeechModel,
                    voice = draft.SpeechVoice,
                    style = draft.SpeechStyle,
                    key = speechApiKey ?? "",
                    has_key = draft.SpeechHasKey || !string.IsNullOrEmpty(speechApiKey)
                },
                text,
                device = deviceId
            };
            var (req, sentToken) = CreateRequest(HttpMethod.Post, Url("/api/ai-mode/preview"));
            using var _req = req;
            req.Content = new StringContent(JsonSerializer.Serialize(payload), Encoding.UTF8, "application/json");
            // T8：语音试听后端允许 22s，客户端放宽至 35s 避免长句 TTS 被提前超时掐断
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeoutCts.CancelAfter(TimeSpan.FromSeconds(35));
            using var resp = await _sseHttp.SendAsync(req, timeoutCts.Token);
            CheckTokenRejection(resp, sentToken);
            var ctHeader = resp.Content.Headers.ContentType?.MediaType ?? "";
            if (!resp.IsSuccessStatusCode)
            {
                var errTxt = await resp.Content.ReadAsStringAsync(ct);
                var parsedErr = $"语音试听失败 ({(int)resp.StatusCode})";
                try
                {
                    using var ed = JsonDocument.Parse(errTxt);
                    parsedErr = GetString(ed.RootElement, "message") ?? GetString(ed.RootElement, "error") ?? parsedErr;
                }
                catch { }
                return (false, parsedErr, null, null);
            }
            if (ctHeader.StartsWith("audio/", StringComparison.OrdinalIgnoreCase) ||
                ctHeader.Equals("application/octet-stream", StringComparison.OrdinalIgnoreCase))
            {
                var audio = await resp.Content.ReadAsByteArrayAsync(ct);
                return (true, "已在电脑本机播放 AI 语音试听。", audio, ctHeader);
            }
            return (true, string.IsNullOrWhiteSpace(deviceId) ? "语音试听完成。" : "已送到音箱试听，请到音箱旁听听声音。", null, ctHeader);
        }
        catch (Exception ex)
        {
            return (false, $"语音试听失败：{ex.Message}", null, null);
        }
    }

    public Task<ApiActionResult> JumpSpeakerQueueAsync(string deviceId, RemoteQueuePick pick, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, $"/api/devices/{Uri.EscapeDataString(deviceId)}/queue",
            new { action = "play", wish = pick.Wish, at = pick.At, id = pick.Id }, "已切过去", ct);

    public Task<ApiActionResult> RemoveSpeakerItemAsync(string deviceId, RemoteQueuePick? pick, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, $"/api/devices/{Uri.EscapeDataString(deviceId)}/queue",
            pick is null ? new { action = "remove", now = true } : new { action = "remove", wish = pick.Wish, at = pick.At, id = pick.Id }, "已移除", ct);

    public Task<ApiActionResult> TvQueueCommandAsync(string deviceId, string action, int index, string revision, string? entry, CancellationToken ct = default)
        => ConfirmTvCommandAsync(deviceId, new { action, index, revision, entry, wait_for_confirmation = true }, ct);

    public Task<ApiActionResult> PauseSourceAsync(OutputTarget target, RemotePlaybackSnapshotModel snapshot, CancellationToken ct = default)
    {
        if (target.Kind is OutputTargetKind.AndroidTv or OutputTargetKind.DlnaRenderer && snapshot.Revision is { Length: > 0 })
            return TvQueueCommandAsync(target.Id, "pause", snapshot.CurrentIndex, snapshot.Revision, snapshot.Entry, ct);
        if (snapshot.RunId > 0)
            return SendJsonAsync(HttpMethod.Post, $"/api/devices/{Uri.EscapeDataString(target.Id)}/handoff/pause",
                new { run_id = snapshot.RunId }, "已暂停原设备", ct);
        return Task.FromResult(new ApiActionResult(false, "播放记录已过期"));
    }

    public async Task<ApiActionResult> InsertRemoteAsync(OutputTarget target, TrackItem track, bool next, CancellationToken ct = default)
    {
        var tv = target.Kind is OutputTargetKind.AndroidTv or OutputTargetKind.DlnaRenderer;
        var body = ClientPolicy.QueueInsert(tv, next, track.Id, track.Title, track.ArtistName);
        if (body is not { } command) return new(false, "无法生成队列操作");
        if (command.TryGetProperty("error", out var message)) return new(false, message.GetString() ?? "无法加入队列");
        if (tv) return await ConfirmTvCommandAsync(target.Id, command, ct);
        var (ok, doc, error) = await SendJsonWithBodyAsync(HttpMethod.Post, $"/api/devices/{Uri.EscapeDataString(target.Id)}/play", command, ct);
        using var response = doc;
        if (!ok) return new(false, error);
        return new(true, response != null && GetBool(response.RootElement, "queued") ? "已加入音箱队列" : "已向音箱发送播放请求");
    }

    private static List<RemoteQueuePick?> ParseQueuePicks(JsonElement root, string key)
    {
        var list = new List<RemoteQueuePick?>();
        if (!root.TryGetProperty(key, out var arr) || arr.ValueKind != JsonValueKind.Array) return list;
        foreach (var el in arr.EnumerateArray())
        {
            if (el.ValueKind != JsonValueKind.Object) continue;
            list.Add(new RemoteQueuePick(GetLong(el, "wish", 0), GetInt(el, "at", 0), GetLong(el, "id", 0)));
        }
        return list;
    }

    public async Task<RemotePlaybackSnapshotModel?> GetRemotePlaybackSnapshotAsync(OutputTargetKind targetKind, string targetId, int want = ListRules.Page, CancellationToken ct = default)
    {
        try
        {
            if (targetKind is OutputTargetKind.AndroidTv or OutputTargetKind.DlnaRenderer)
            {
                // T3：Go tvSnapshot 返回 {"playback": {phase, current, position_ms, duration_ms, volume, index}, "items": [...]}
                using var doc = await GetJsonAsync($"/api/client/v1/outputs/{Uri.EscapeDataString(targetId)}/snapshot", ct);
                if (doc is null) return null;
                var r = doc.RootElement;
                var pb = r.TryGetProperty("playback", out var pbObj) && pbObj.ValueKind == JsonValueKind.Object ? pbObj : r;
                var phase = GetString(pb, "phase") ?? "";
                var isPlaying = string.Equals(phase, "playing", StringComparison.OrdinalIgnoreCase);
                var title = GetString(pb, "title");
                var artist = GetString(pb, "artist");
                if (pb.TryGetProperty("current", out var cur) && cur.ValueKind == JsonValueKind.Object)
                {
                    title ??= GetString(cur, "title");
                    artist ??= GetString(cur, "artist");
                }
                var queue = ParseRemoteQueueItems(r);
                if (string.IsNullOrWhiteSpace(title) && queue.Count > 0)
                {
                    var curIdx = GetInt(pb, "index", 0);
                    if (curIdx >= 0 && curIdx < queue.Count)
                    {
                        title = queue[curIdx].Title;
                        artist = queue[curIdx].ArtistName;
                    }
                }
                return new RemotePlaybackSnapshotModel(
                    !string.IsNullOrWhiteSpace(title) || queue.Count > 0,
                    title,
                    artist,
                    isPlaying,
                    GetLong(pb, "position_ms"),
                    GetLong(pb, "duration_ms"),
                    GetInt(pb, "volume", 50),
                    queue, GetInt(pb, "index", -1), Revision: GetString(pb, "revision"), Entry: GetString(pb, "entry"),
                    PlaylistId: GetString(pb, "playlist_id"));
            }
            else
            {
                var tHandoff = GetJsonAsync($"/api/devices/{Uri.EscapeDataString(targetId)}/handoff", ct);
                var tQueue = GetJsonAsync($"/api/devices/{Uri.EscapeDataString(targetId)}/queue", ct);
                var tCtrl = GetJsonAsync($"/api/devices/{Uri.EscapeDataString(targetId)}/control", ct);
                await Task.WhenAll(tHandoff, tQueue, tCtrl);

                string? title = null;
                string? artist = null;
                bool isPlaying = false;
                long posMs = -1; // -1：音箱这会儿给不出进度（没在放我们推的歌、时钟过期），调用方沿用自己的
                long durMs = 0;
                int vol = 45;
                var queue = new List<TrackItem>();
                var currentIndex = -1;
                List<RemoteQueuePick?>? picks = null;
                var total = -1;
                var left = 0;
                long runId = 0;
                string? playlistId = null;

                // T3：优先从 /handoff 的 tracks[] + index 还原带完整元数据的队列与当前曲目
                using (var doc = tHandoff.Result)
                {
                    if (doc is not null)
                    {
                        var r = doc.RootElement;
                        posMs = GetLong(r, "position_ms");
                        runId = GetLong(r, "run_id");
                        playlistId = GetString(r, "playlist_id");
                        var tracks = ParseRemoteQueueItems(r, "tracks", "items", "queue");
                        queue.AddRange(tracks);
                        var hIdx = GetInt(r, "index", 0);
                        if (hIdx >= 0 && hIdx < tracks.Count)
                        {
                            currentIndex = hIdx;
                            title = tracks[hIdx].Title;
                            artist = tracks[hIdx].ArtistName;
                            durMs = (long)tracks[hIdx].Duration.TotalMilliseconds;
                        }
                        if (string.IsNullOrWhiteSpace(title) && r.TryGetProperty("current", out var cur) && cur.ValueKind == JsonValueKind.Object)
                        {
                            title = GetString(cur, "title");
                            artist = GetString(cur, "artist");
                            durMs = GetLong(cur, "duration_ms", durMs);
                        }
                    }
                }
                // 音箱自己报的状态：/handoff 没给出当前这首时，歌名以它为准
                using (var doc = tCtrl.Result)
                {
                    if (doc is not null)
                    {
                        var r = doc.RootElement;
                        vol = GetInt(r, "volume", vol);
                        var phase = GetString(r, "phase") ?? GetString(r, "state") ?? "";
                        isPlaying = string.Equals(phase, "playing", StringComparison.OrdinalIgnoreCase) || GetBool(r, "playing");
                        if (string.IsNullOrWhiteSpace(title))
                        {
                            title = GetString(r, "title");
                            artist = GetString(r, "artist");
                        }
                    }
                }
                // 列表和网页一样以音箱自己的队列为准：正在放的 + 「下一首放」+ 接下来（随机、点歌、移出都跟着变）。
                // /queue 只有接下来的歌，正在放的那首取 /handoff 里的（带封面时长），没有就按音箱报的歌名补一行。
                using (var doc = tQueue.Result)
                {
                    if (doc is not null)
                    {
                        var r = doc.RootElement;
                        var upcoming = new List<TrackItem>();
                        var wishRows = ParseRemoteQueueItems(r, "wishes");
                        var songRows = ParseRemoteQueueItems(r, "songs");
                        var wishPicks = ParseQueuePicks(r, "wishes");
                        var songPicks = ParseQueuePicks(r, "songs");
                        total = GetInt(r, "total", -1);
                        left = GetInt(r, "left", 0);
                        // 和网页、手机一样按服务端分页往后读，读到想看的条数为止（每页 ListRules.Page 首）
                        while (left > 0 && songRows.Count < want)
                        {
                            using var more = await GetJsonAsync($"/api/devices/{Uri.EscapeDataString(targetId)}/queue?from={songRows.Count}", ct);
                            if (more is null) break;
                            var rows = ParseRemoteQueueItems(more.RootElement, "songs");
                            var rowPicks = ParseQueuePicks(more.RootElement, "songs");
                            if (rows.Count == 0) break;
                            songRows.AddRange(rows);
                            songPicks.AddRange(rowPicks);
                            left = GetInt(more.RootElement, "left", 0);
                        }
                        upcoming.AddRange(wishRows);
                        upcoming.AddRange(songRows);
                        var upPicks = wishPicks.Count == wishRows.Count && songPicks.Count == songRows.Count
                            ? wishPicks.Concat(songPicks).ToList() : null;
                        TrackItem? now = currentIndex >= 0 && currentIndex < queue.Count ? queue[currentIndex] : null;
                        if (now is null && !string.IsNullOrWhiteSpace(title))
                        {
                            now = new TrackItem($"remote:{targetId}:{title}", title!, "remote",
                                string.IsNullOrWhiteSpace(artist) ? "未知歌手" : artist!, "remote", "",
                                TimeSpan.FromMilliseconds(Math.Max(0, durMs)), "STREAM",
                                0, 0, 0, null, 0, 0, false, false, false, "远端", "");
                        }
                        if (now is not null || upcoming.Count > 0)
                        {
                            queue.Clear();
                            if (now is not null) queue.Add(now);
                            queue.AddRange(upcoming);
                            currentIndex = now is null ? -1 : 0;
                            if (upPicks is not null)
                            {
                                picks = new List<RemoteQueuePick?>();
                                if (now is not null) picks.Add(null);
                                picks.AddRange(upPicks);
                            }
                        }
                    }
                }
                return new RemotePlaybackSnapshotModel(!string.IsNullOrWhiteSpace(title) || queue.Count > 0, title, artist, isPlaying, posMs, durMs, vol, queue, currentIndex, picks,
                    RunId: runId, PlaylistId: playlistId, Total: total, Left: left);
            }
        }
        catch
        {
            return null;
        }
    }

    private List<TrackItem> ParseRemoteQueueItems(JsonElement root, params string[] preferredKeys)
    {
        var list = new List<TrackItem>();
        var keys = preferredKeys.Length > 0 ? preferredKeys : new[] { "tracks", "items", "songs", "queue" };
        JsonElement arr = default;
        var found = false;
        foreach (var k in keys)
        {
            if (root.TryGetProperty(k, out var candidate) && candidate.ValueKind == JsonValueKind.Array && candidate.GetArrayLength() > 0)
            {
                arr = candidate;
                found = true;
                break;
            }
        }
        if (!found) return list;
        var idx = 1;
        foreach (var el in arr.EnumerateArray())
        {
            if (el.ValueKind != JsonValueKind.Object) continue;
            var id = el.TryGetProperty("id", out var idEl) && idEl.ValueKind != JsonValueKind.Null && idEl.ToString() != "0"
                ? idEl.ToString()
                : (GetString(el, "online") ?? GetString(el, "key") ?? $"remote-{idx}");
            var title = GetString(el, "title") ?? GetString(el, "name") ?? "未知曲目";
            var artist = GetString(el, "artist") ?? "未知歌手";
            var album = GetString(el, "album") ?? "";
            var durMs = GetLong(el, "duration_ms");
            if (durMs <= 0)
            {
                var durRaw = GetLong(el, "duration");
                durMs = durRaw > 10000 ? durRaw : (durRaw > 0 ? durRaw * 1000 : 0);
            }
            list.Add(new TrackItem(
                id, title, artist, artist, album, album,
                TimeSpan.FromMilliseconds(durMs),
                GetString(el, "format") ?? "", GetInt(el, "sample_rate"), GetInt(el, "bits"), GetInt(el, "bitrate_kbps"),
                ResolveAbsoluteCoverUrl(GetString(el, "cover")),
                0x1A4E5E, 0xF4C95D, false, false, false,
                long.TryParse(id, out _) ? "曲库" : "在线", title, idx++));
        }
        return list;
    }

    private string? ResolveAbsoluteCoverUrl(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return null;
        if (raw.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
            raw.StartsWith("https://", StringComparison.OrdinalIgnoreCase) ||
            raw.StartsWith("data:", StringComparison.OrdinalIgnoreCase))
            return raw;
        if (raw.StartsWith("/api/", StringComparison.OrdinalIgnoreCase))
            return $"{BaseUrl}{raw}";
        var encoded = string.Join("/", raw.TrimStart('/').Split('/').Select(Uri.EscapeDataString));
        return $"{BaseUrl}/api/cover/{encoded}";
    }

    // ==================== 5. 实时流转与点歌记录 ====================

    public async Task<SongTech?> GetSongTechAsync(string trackId, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(trackId)) return null;
        var query = long.TryParse(trackId, out var id) && id > 0
            ? $"track={id}"
            : $"online={Uri.EscapeDataString(trackId.StartsWith("online:", StringComparison.OrdinalIgnoreCase) ? trackId[7..] : trackId)}";
        using var doc = await GetJsonAsync($"/api/tech?{query}", ct).ConfigureAwait(false);
        if (doc is null || doc.RootElement.ValueKind != JsonValueKind.Object) return null;
        var r = doc.RootElement;
        string Str(string name) => r.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? "" : "";
        int Int(string name) => r.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Number && v.TryGetInt32(out var n) ? n : 0;
        var known = r.TryGetProperty("known", out var k) && k.ValueKind == JsonValueKind.True;
        var tech = new SongTech(
            Str("format"), Int("kbps"), Int("sample_rate"), Int("bits"), Str("tier"), Str("label"), known,
            Origin: Str("origin"),
            OriginName: Str("origin_name"),
            Brand: Str("brand"),
            Upstream: Str("upstream"),
            Source: Str("source"));
        return tech.Label.Length == 0 && tech.Format.Length == 0 && tech.Origin.Length == 0 && tech.Source.Length == 0 && tech.Upstream.Length == 0
            ? null
            : tech;
    }

    public async Task RefreshSourceCatalogAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/library", ct).ConfigureAwait(false); // /api/sources 只给管理员，这里家庭成员也读得到
            if (doc is null || !doc.RootElement.TryGetProperty("sources", out var arr) || arr.ValueKind != JsonValueKind.Array)
                return;
            foreach (var s in arr.EnumerateArray())
            {
                var key = GetString(s, "source") ?? GetString(s, "id");
                if (string.IsNullOrWhiteSpace(key)) continue;
                var name = GetString(s, "label") ?? GetString(s, "name");
                var brand = GetString(s, "brand") ?? GetString(s, "type");
                var badge = s.TryGetProperty("badge", out var bEl) && bEl.ValueKind == JsonValueKind.String ? bEl.GetString() : null;
                SourceNames.LearnSource(key, name, brand, badge);
            }
        }
        catch { }
    }

    public async Task<IReadOnlyList<CommandFlowRecord>> GetRecentFlowsAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/commands?limit=30", ct);
            if (doc is null || !doc.RootElement.TryGetProperty("commands", out var arr)) return Array.Empty<CommandFlowRecord>();
            var list = new List<CommandFlowRecord>();
            foreach (var c in arr.EnumerateArray())
            {
                var hasRoute = c.TryGetProperty("route", out var rt) && rt.ValueKind == JsonValueKind.Object;
                var decision = hasRoute ? GetString(rt, "decision") ?? "native" : "native";
                var source = hasRoute ? GetString(rt, "source") ?? "xiaomi" : "xiaomi";
                var origin = hasRoute ? GetString(rt, "origin") ?? "" : "";
                var title = hasRoute ? GetString(rt, "title") ?? GetString(c, "query") ?? "" : GetString(c, "query") ?? "";
                var artist = hasRoute ? GetString(rt, "artist") ?? "" : "";
                var ts = GetLong(c, "upstream_ms");
                var ms = hasRoute ? GetInt(rt, "ms") : 0;
                var stages = new List<FlowStageNode>
                {
                    new("hear", "听到口令", "done", 0, GetString(c, "query") ?? "")
                };
                if (hasRoute && rt.TryGetProperty("layers", out var layersArr) && layersArr.ValueKind == JsonValueKind.Array && layersArr.GetArrayLength() > 0)
                {
                    foreach (var l in layersArr.EnumerateArray())
                    {
                        var lName = GetString(l, "name") ?? "source";
                        var lState = GetString(l, "state") ?? "miss";
                        var lMs = GetInt(l, "ms");
                        var lDetail = GetString(l, "detail") is { Length: > 0 } d ? d : SourceNames.State(lState);
                        stages.Add(new FlowStageNode(lName, SourceNames.Of(lName), lState == "hit" ? "arrived" : (lState is "skipped" or "disabled" ? "skipped" : "done"), lMs, lDetail));
                    }
                }
                else
                {
                    stages.Add(new FlowStageNode("route", "路由决策", decision == "native" ? "skipped" : "arrived", ms, $"{SourceNames.Of(source)} · {title}"));
                }
                list.Add(new CommandFlowRecord(
                    GetLong(c, "id").ToString(),
                    GetString(c, "device_id") ?? "",
                    GetString(c, "device_name") ?? "小爱音箱",
                    GetString(c, "query") ?? "",
                    GetString(c, "intent_title") ?? GetString(c, "query") ?? "",
                    decision,
                    source,
                    title,
                    artist,
                    decision == "native" ? "交回小爱" : "已接管",
                    ms,
                    ts > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(ts) : DateTimeOffset.Now,
                    stages,
                    MatchedOrigin: origin));
            }
            return list;
        }
        catch
        {
            return Array.Empty<CommandFlowRecord>();
        }
    }

    public async Task<CommandFlowRecord> SimulateVoiceCommandAsync(string deviceId, string spokenText, CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/route/try", new { text = spokenText }, ct);
        if (ok && doc is not null)
        {
            using (doc)
            {
                var root = doc.RootElement;
                var hasRoute = root.TryGetProperty("route", out var rt) && rt.ValueKind == JsonValueKind.Object;
                var decision = hasRoute ? GetString(rt, "decision") ?? "native" : "native";
                var source = hasRoute ? GetString(rt, "source") ?? "xiaomi" : "xiaomi";
                var origin = hasRoute ? GetString(rt, "origin") ?? "" : "";
                var title = hasRoute ? GetString(rt, "title") ?? spokenText : spokenText;
                var artist = hasRoute ? GetString(rt, "artist") ?? "" : "";
                var ms = hasRoute ? GetInt(rt, "ms") : 0;
                return new CommandFlowRecord(
                    $"try-{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}",
                    deviceId,
                    "口令试跑",
                    spokenText,
                    decision == "native" ? "交给小爱" : $"命中{SourceNames.DisplayName(source, origin)}",
                    decision,
                    source,
                    title,
                    artist,
                    decision == "native" ? "交回小爱" : "命中可接管",
                    ms,
                    DateTimeOffset.Now,
                    new[] { new FlowStageNode("route", "试走结果", "arrived", ms, $"{SourceNames.DisplayName(source, origin)} · {title} {artist}".Trim()) },
                    MatchedOrigin: origin);
            }
        }
        return new CommandFlowRecord(
            $"try-err-{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}",
            deviceId,
            "口令试跑",
            spokenText,
            "请求失败",
            "native",
            "error",
            spokenText,
            "",
            err,
            0,
            DateTimeOffset.Now,
            Array.Empty<FlowStageNode>());
    }

    public Task StartLiveStreamAsync(CancellationToken ct = default)
    {
        StopLiveStream();
        if (!HomeControlAllowed) return Task.CompletedTask;
        _sseCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        var token = _sseCts.Token;
        _ = Task.Run(async () =>
        {
            while (!token.IsCancellationRequested)
            {
                try
                {
                    var (req, sentToken) = CreateRequest(HttpMethod.Get, Url($"/api/client/v1/live?{NativeUpdateTarget}"));
                    using var _req = req;
                    req.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("text/event-stream"));
                    using var resp = await _sseHttp.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, token);
                    CheckTokenRejection(resp, sentToken);
                    if (!resp.IsSuccessStatusCode)
                    {
                        if (resp.StatusCode == HttpStatusCode.Forbidden && ExperienceChanged is not null)
                        {
                            CheckMode(resp, await resp.Content.ReadAsStringAsync(token));
                            if (!HomeControlAllowed) return;
                        }
                        if (resp.StatusCode == HttpStatusCode.Unauthorized && Volatile.Read(ref _revocationNotified) == 1)
                        {
                            break;
                        }
                        await Task.Delay(3000, token);
                        continue;
                    }
                    await using var stream = await resp.Content.ReadAsStreamAsync(token);
                    using var reader = new StreamReader(stream);
                    var currentEvent = "";
                    while (!token.IsCancellationRequested)
                    {
                        var line = await reader.ReadLineAsync(token);
                        if (line is null) break;
                        if (line.Length == 0)
                        {
                            currentEvent = "";
                            continue;
                        }
                        if (line.StartsWith("event:", StringComparison.Ordinal))
                        {
                            currentEvent = line["event:".Length..].Trim();
                            continue;
                        }
                        if (!line.StartsWith("data:", StringComparison.Ordinal)) continue;
                        var json = line["data:".Length..].Trim();
                        if (string.IsNullOrWhiteSpace(json)) continue;
                        if (token.IsCancellationRequested || !HomeControlAllowed) return;
                        if (currentEvent == "experience_changed")
                        {
                            ExperienceChanged?.Invoke(this, EventArgs.Empty);
                            return;
                        }
                        TryDispatchSseEvent(currentEvent, json);
                    }
                }
                catch when (!token.IsCancellationRequested)
                {
                    if (ExperienceChanged is not null)
                    {
                        ExperienceChanged.Invoke(this, EventArgs.Empty);
                        return;
                    }
                    await Task.Delay(3000, token);
                }
                catch
                {
                    break;
                }
            }
        }, token);
        return Task.CompletedTask;
    }

    private void TryDispatchSseEvent(string eventName, string json)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (eventName == "network_changed")
            {
                if (root.ValueKind == JsonValueKind.Object) NetworkChanged?.Invoke(this, ServerAddresses.Parse(root));
                return;
            }
            if (eventName == "update")
            {
                if (root.Deserialize<NativeUpdateStatus>() is { } status) NativeUpdateReceived?.Invoke(this, status);
                return;
            }
            // T4：完整对齐 /api/live 的 hello / flow / pulse 事件格式，去掉不存在的 device_name 门禁
            if (string.Equals(eventName, "pulse", StringComparison.OrdinalIgnoreCase))
            {
                return;
            }
            if (string.Equals(eventName, "hello", StringComparison.OrdinalIgnoreCase) ||
                (root.TryGetProperty("flows", out var flowsArr) && flowsArr.ValueKind == JsonValueKind.Array))
            {
                if (root.TryGetProperty("flows", out var arr) && arr.ValueKind == JsonValueKind.Array)
                {
                    foreach (var flowEl in arr.EnumerateArray())
                    {
                        if (flowEl.ValueKind == JsonValueKind.Object)
                        {
                            DispatchSingleFlow(flowEl);
                        }
                    }
                }
                return;
            }
            DispatchSingleFlow(root);
        }
        catch { }
    }

    private void DispatchSingleFlow(JsonElement root)
    {
        var devName = GetString(root, "device") ?? GetString(root, "device_name") ?? "音箱";
        var devId = GetString(root, "device_id") ?? "";
        var said = GetString(root, "said") ?? GetString(root, "query") ?? "";
        if (string.IsNullOrWhiteSpace(said) && string.IsNullOrWhiteSpace(devId) && !root.TryGetProperty("route", out _))
        {
            return;
        }

        var commandId = GetLong(root, "command_id");
        var liveId = GetLong(root, "id");
        if (commandId <= 0 && liveId <= 0) return;
        var idVal = commandId > 0 ? commandId.ToString() : $"live-{liveId}";
        var seen = GetLong(root, "seen_ms");
        var started = GetLong(root, "upstream_ms", seen);
        var totalMs = 0;

        var decision = "takeover";
        var source = "";
        var title = "";
        var artist = "";
        if (root.TryGetProperty("route", out var rt) && rt.ValueKind == JsonValueKind.Object)
        {
            decision = GetString(rt, "decision") ?? decision;
            source = GetString(rt, "source") ?? source;
            title = GetString(rt, "title") ?? title;
            artist = GetString(rt, "artist") ?? artist;
            totalMs = GetInt(rt, "ms");
        }
        var origin = root.TryGetProperty("route", out var rtOrigin) && rtOrigin.ValueKind == JsonValueKind.Object
            ? GetString(rtOrigin, "origin") ?? "" : "";

        var done = GetBool(root, "done");
        var outcome = SourceNames.Outcome(null, done);
        if (root.TryGetProperty("run", out var runEl) && runEl.ValueKind == JsonValueKind.Object)
        {
            outcome = SourceNames.Outcome(GetString(runEl, "outcome"), done);
            var finished = GetLong(runEl, "finished_ms");
            var began = seen > 0 ? seen : GetLong(runEl, "started_ms");
            if (began > 0 && finished > began) totalMs = (int)Math.Min(int.MaxValue, finished - began);
            if (runEl.TryGetProperty("song", out var sEl) && sEl.ValueKind == JsonValueKind.Object)
            {
                title = GetString(sEl, "title") ?? title;
                artist = GetString(sEl, "artist") ?? artist;
                var online = GetString(sEl, "online");
                source = GetLong(sEl, "track_id") > 0 ? "library" : GetString(sEl, "source") ?? source;
                if (GetLong(sEl, "track_id") <= 0 && !string.IsNullOrWhiteSpace(GetString(sEl, "origin")))
                    origin = GetString(sEl, "origin") ?? origin;
                if (source.Length == 0 && online?.IndexOf(':') is > 0) source = online[..online.IndexOf(':')];
            }
        }
        if (decision == "native") { source = "xiaomi"; origin = ""; }

        var stage = GetString(root, "note") ?? outcome;
        if (root.TryGetProperty("player", out var plEl) && plEl.ValueKind == JsonValueKind.Object)
        {
            var phase = GetString(plEl, "phase");
            if (!string.IsNullOrWhiteSpace(phase))
            {
                stage = phase switch
                {
                    "playing" => "正在播放",
                    "paused" => "已暂停",
                    "talking" => "小爱在说话",
                    "resuming" => "正在接着放",
                    _ => outcome
                };
            }
        }

        var nodes = new List<FlowStageNode>();
        if (root.TryGetProperty("layers", out var layObj) && layObj.ValueKind == JsonValueKind.Object)
        {
            foreach (var prop in layObj.EnumerateObject())
            {
                if (prop.Value.ValueKind != JsonValueKind.Object) continue;
                var lState = GetString(prop.Value, "state") ?? (GetBool(prop.Value, "hit") ? "arrived" : "done");
                var lMs = GetInt(prop.Value, "ms");
                var lNote = GetString(prop.Value, "note") ?? GetString(prop.Value, "detail") ?? SourceNames.State(lState);
                nodes.Add(new FlowStageNode(prop.Name, SourceNames.Of(prop.Name), lState, lMs, lNote));
            }
        }
        if (nodes.Count == 0)
        {
            nodes.Add(new FlowStageNode("live", "实时流转", "arrived", totalMs, stage));
        }

        var ts = started > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(started) : DateTimeOffset.Now;

        var rec = new CommandFlowRecord(
            idVal,
            devId,
            devName,
            string.IsNullOrWhiteSpace(said) ? "实时流转事件" : said,
            stage,
            decision,
            source,
            title,
            artist,
            outcome,
            totalMs,
            ts,
            nodes,
            MatchedOrigin: origin);
        LiveFlowReceived?.Invoke(this, rec);
    }

    public void StopLiveStream()
    {
        _sseCts?.Cancel();
        _sseCts?.Dispose();
        _sseCts = null;
    }

    // ==================== 6. 电视与 DLNA / Chromecast 投放（修复 A9：合并 /api/tv/outputs 与 alias 改名） ====================

    public async Task<IReadOnlyList<TvPairedDevice>> GetTvDevicesAsync(CancellationToken ct = default)
    {
        try
        {
            using var clientDoc = await GetJsonAsync("/api/client/v1/outputs", ct);
            using var adminDoc = await GetJsonAsync("/api/tv/devices", ct);

            var outputMap = new Dictionary<string, (string Name, bool Online, string Phase, string? Title, string? Artist, int Volume, string Mode)>(StringComparer.OrdinalIgnoreCase);
            var pairedAtMap = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            if (clientDoc is not null && clientDoc.RootElement.TryGetProperty("tvs", out var clientArr) && clientArr.ValueKind == JsonValueKind.Array)
            {
                foreach (var o in clientArr.EnumerateArray())
                {
                    var oid = GetString(o, "id");
                    if (string.IsNullOrEmpty(oid)) continue;
                    var kind = GetString(o, "kind") ?? "";
                    if (!string.IsNullOrWhiteSpace(kind) &&
                        !string.Equals(kind, "tv", StringComparison.OrdinalIgnoreCase))
                        continue;
                    outputMap[oid] = (
                        GetString(o, "name") ?? "Android TV",
                        GetBool(o, "online"),
                        GetBool(o, "playing") ? "playing" : "idle",
                        GetString(o, "current_title"),
                        GetString(o, "current_artist"),
                        50,
                        GetString(o, "mode") ?? "loop");
                }
            }
            foreach (var id in outputMap.Keys.ToArray())
            {
                if (!outputMap[id].Item2) continue;
                using var snapshot = await GetJsonAsync($"/api/client/v1/outputs/{Uri.EscapeDataString(id)}/snapshot", ct);
                if (snapshot is null) continue;
                var root = snapshot.RootElement;
                var playback = root.TryGetProperty("playback", out var playbackElement) &&
                                playbackElement.ValueKind == JsonValueKind.Object
                    ? playbackElement
                    : root;
                var current = outputMap[id];
                string? title = current.Item4;
                string? artist = current.Item5;
                if (playback.TryGetProperty("current", out var currentElement) &&
                    currentElement.ValueKind == JsonValueKind.Object)
                {
                    title = GetString(currentElement, "title") ?? title;
                    artist = GetString(currentElement, "artist") ?? artist;
                }
                outputMap[id] = (
                    current.Item1,
                    current.Item2,
                    GetString(playback, "phase") ?? current.Item3,
                    title,
                    artist,
                    GetInt(playback, "volume", current.Item6),
                    GetString(playback, "mode") ?? current.Item7);
            }

            if (adminDoc is not null && adminDoc.RootElement.TryGetProperty("devices", out var adminArr) &&
                adminArr.ValueKind == JsonValueKind.Array)
            {
                foreach (var d in adminArr.EnumerateArray())
                {
                    var id = GetString(d, "id");
                    if (string.IsNullOrWhiteSpace(id)) continue;
                    pairedAtMap[id] = GetString(d, "paired_at") ?? "";
                    var current = outputMap.TryGetValue(id, out var known)
                        ? known
                        : (GetString(d, "name") ?? "Android TV", GetBool(d, "online"), "idle", (string?)null, (string?)null, 50, "loop");
                    outputMap[id] = (
                        GetString(d, "name") ?? current.Item1,
                        current.Item2,
                        current.Item3,
                        current.Item4,
                        current.Item5,
                        current.Item6,
                        current.Item7);
                }
            }

            var list = new List<TvPairedDevice>();
            foreach (var (id, st) in outputMap)
            {
                list.Add(new TvPairedDevice(
                    id,
                    st.Item1,
                    st.Item2,
                    pairedAtMap.TryGetValue(id, out var pairedAt) ? pairedAt : "",
                    st.Item3,
                    st.Item4,
                    st.Item5,
                    st.Item6,
                    st.Item7));
            }
            return list;
        }
        catch { return Array.Empty<TvPairedDevice>(); }
    }

    public async Task<ApiActionResult> PairTvByCodeAsync(string pairCode, string alias, CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/tv/devices", new { code = pairCode.Trim() }, ct);
        if (!ok) return new ApiActionResult(false, err);
        var newId = doc is not null ? GetString(doc.RootElement, "id") : null;
        doc?.Dispose();
        if (!string.IsNullOrWhiteSpace(alias) && !string.IsNullOrWhiteSpace(newId))
        {
            await RenameTvDeviceAsync(newId, alias.Trim(), ct);
        }
        return new ApiActionResult(true, "电视配对成功。");
    }

    public Task<ApiActionResult> RenameTvDeviceAsync(string tvId, string newName, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, $"/api/tv/devices/{Uri.EscapeDataString(tvId)}", new { name = newName.Trim() }, "已重命名电视设备。", ct);

    public Task<ApiActionResult> RevokeTvDeviceAsync(string tvId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, $"/api/tv/devices/{Uri.EscapeDataString(tvId)}", null, "已撤销该电视配对。", ct);

    public Task<ApiActionResult> SendTvCommandAsync(string tvId, string action, int? volume = null, long? positionMs = null, CancellationToken ct = default)
    {
        var normalized = action == "prev" ? "previous" : action;
        var body = new Dictionary<string, object?> { ["action"] = normalized };
        if (volume.HasValue) body["volume"] = volume.Value;
        if (positionMs.HasValue) body["position_ms"] = positionMs.Value;
        body["wait_for_confirmation"] = true;
        return ConfirmTvCommandAsync(tvId, body, ct);
    }

    private async Task<ApiActionResult> ConfirmTvCommandAsync(string tvId, object body, CancellationToken ct)
    {
        var (ok, doc, error) = await SendJsonWithBodyAsync(HttpMethod.Post,
            $"/api/client/v1/outputs/{Uri.EscapeDataString(tvId)}/commands", body, ct, TimeSpan.FromSeconds(32));
        using var response = doc;
        if (!ok) return new(false, error);
        return response != null && GetBool(response.RootElement, "confirmed")
            ? new(true, "电视已确认操作") : new(false, "电视未确认操作");
    }

    public async Task<IReadOnlyList<CastOutputDevice>> GetCastDevicesAsync(bool rescan = false, CancellationToken ct = default)
    {
        try
        {
            if (rescan)
            {
                await SendJsonAsync(HttpMethod.Post, "/api/cast/scan", new { }, "已发起局域网投放扫描。", ct);
            }
            using var doc = await GetJsonAsync("/api/cast", ct);
            if (doc is null || !doc.RootElement.TryGetProperty("devices", out var arr)) return Array.Empty<CastOutputDevice>();
            var list = new List<CastOutputDevice>();
            foreach (var d in arr.EnumerateArray())
            {
                list.Add(new CastOutputDevice(
                    GetString(d, "id") ?? "",
                    GetString(d, "name") ?? "投放设备",
                    GetString(d, "kind") ?? "dlna",
                    GetString(d, "model") ?? "",
                    GetBool(d, "on"),
                    GetBool(d, "present"),
                    GetBool(d, "online")));
            }
            return list;
        }
        catch { return Array.Empty<CastOutputDevice>(); }
    }

    public Task<ApiActionResult> ToggleCastDeviceAsync(string castId, bool enabled, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, $"/api/cast/{Uri.EscapeDataString(castId)}", new { on = enabled }, enabled ? "已开启投放设备。" : "已关闭投放设备。", ct);

    // ==================== 7. 缺歌清单（修复 A9：读取 songs[]） ====================

    public async Task<IReadOnlyList<MissingTrackItem>> GetMissingTracksAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/library/missing", ct);
            if (doc is null) return Array.Empty<MissingTrackItem>();
            JsonElement arr;
            if (!doc.RootElement.TryGetProperty("songs", out arr) &&
                !doc.RootElement.TryGetProperty("items", out arr))
            {
                return Array.Empty<MissingTrackItem>();
            }
            var list = new List<MissingTrackItem>();
            foreach (var m in arr.EnumerateArray())
            {
                var title = GetString(m, "title") ?? "";
                var artist = GetString(m, "artist") ?? "";
                var lastMs = GetLong(m, "last_ms");
                var owned = GetBool(m, "owned");
                var plays = GetInt(m, "plays", GetInt(m, "count", 1));
                list.Add(new MissingTrackItem(
                    GetString(m, "id") ?? $"{title}|{artist}",
                    title,
                    artist,
                    GetString(m, "device_name") ?? "点播统计",
                    plays,
                    lastMs > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(lastMs) : DateTimeOffset.Now,
                    GetString(m, "reason") ?? (owned ? "曲库已有同名" : "线上播过，曲库尚缺")));
            }
            return list;
        }
        catch { return Array.Empty<MissingTrackItem>(); }
    }

    public Task<ApiActionResult> AcquireTrackToLibraryAsync(string title, string artist, string? onlineKey = null, CancellationToken ct = default)
        => SendJsonAsync(
            HttpMethod.Post,
            "/api/acquire/tasks",
            new { songs = new[] { new { title, artist, key = onlineKey ?? "" } } },
            $"已提交《{title}》转存到曲库。",
            ct);

    public Task<ApiActionResult> AcquireTrackForPlaylistsAsync(TrackItem track, IReadOnlyList<string> playlistIds, CancellationToken ct = default)
        => SendJsonAsync(
            HttpMethod.Post,
            "/api/acquire/tasks",
            new
            {
                songs = new[] { new { key = track.Id, title = track.Title, artist = track.ArtistName, album = track.AlbumTitle } },
                playlists = playlistIds
            },
            $"已提交《{track.Title}》转存任务，入库后将自动写入所选歌单。",
            ct);

    public async Task<(bool Ok, PlaylistItem? Created, string Message)> CreateServerPlaylistAsync(string name, string source = "local", CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/lists", new { name = name.Trim(), source }, ct);
        if (!ok) return (false, null, err);
        if (doc is null) return (true, null, $"已创建歌单「{name.Trim()}」。");
        using (doc)
        {
            var r = doc.RootElement;
            var guid = GetString(r, "guid") ?? GetString(r, "id") ?? Guid.NewGuid().ToString("N");
            var created = new PlaylistItem(guid, GetString(r, "name") ?? name.Trim(), source == "local" ? "TrackFerry 本地歌单" : $"来自 {source}", null, 0x2F7F8A, Array.Empty<string>(), null, TimeSpan.Zero, null, 0, source, false);
            return (true, created, $"已创建歌单「{created.Name}」。");
        }
    }

    public async Task<ApiActionResult> AddTrackToServerPlaylistsAsync(IReadOnlyList<string> playlistIds, TrackItem track, CancellationToken ct = default)
    {
        if (!HomeControlAllowed)
        {
            object reference = long.TryParse(track.Id, out var trackId) ? new { track_id = trackId } : new { key = track.Id };
            var added = 0;
            var pending = 0;
            var failed = new List<string>();
            foreach (var id in playlistIds.Distinct())
            {
                var (written, result, reason) = await SendJsonWithBodyAsync(HttpMethod.Post,
                    $"/api/library/playlists/{Uri.EscapeDataString(id)}/tracks", reference, ct);
                using var reply = result;
                if (!written || reply is null || !reply.RootElement.TryGetProperty("changed", out _))
                    failed.Add(reason.Length > 0 ? reason : "未收到写入结果");
                else if (GetBool(reply.RootElement, "queued")) pending++;
                else if (GetBool(reply.RootElement, "changed")) added++;
            }
            var summary = $"已加入 {added} 张歌单，排队 {pending} 张";
            return failed.Count == 0 ? new(true, added + pending > 0 ? summary : "歌单中已有这首歌")
                : new(false, $"{summary}，失败 {failed.Count} 张。{failed[0]}");
        }
        object song = long.TryParse(track.Id, out var numId)
            ? new { track_id = numId }
            : new { key = track.Id, title = track.Title, artist = track.ArtistName, album = track.AlbumTitle };
        var (ok, document, error) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/lists/playlist-writes", new { ids = playlistIds, song }, ct);
        using var response = document;
        if (!ok) return new(false, error);
        var outcome = ClientPolicy.WriteOutcome(response?.RootElement ?? default, playlistIds);
        if (outcome.Error.Length > 0)
            return new(false, $"已加入 {outcome.Changed} 张，排队 {outcome.Queued} 张。{outcome.Error}");
        if (outcome.Queued > 0)
            return new(true, $"已加入 {outcome.Changed} 张，另有 {outcome.Queued} 张等待转存");
        return new(true, outcome.Changed > 0 ? $"已将《{track.Title}》加入 {outcome.Changed} 张歌单" : "歌单中已有这首歌");
    }

    public async Task<IReadOnlyList<ChartPlatformInfo>> GetChartPlatformsAsync(CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/charts", ct);
        if (doc is null || !doc.RootElement.TryGetProperty("platforms", out var arr) || arr.ValueKind != JsonValueKind.Array)
            return Array.Empty<ChartPlatformInfo>();
        var list = new List<ChartPlatformInfo>();
        foreach (var p in arr.EnumerateArray())
        {
            var pKey = GetString(p, "key") ?? "";
            var pName = GetString(p, "name") ?? pKey;
            var plays = GetBool(p, "plays");
            var charts = new List<ChartMetaInfo>();
            if (p.TryGetProperty("charts", out var cArr) && cArr.ValueKind == JsonValueKind.Array)
            {
                foreach (var c in cArr.EnumerateArray())
                {
                    charts.Add(new ChartMetaInfo(GetString(c, "platform") ?? pKey, GetString(c, "key") ?? "", GetString(c, "title") ?? ""));
                }
            }
            list.Add(new ChartPlatformInfo(pKey, pName, plays, charts));
        }
        return list;
    }

    public async Task<IReadOnlyList<ChartDetailInfo>> GetChartsOfPlatformAsync(string platform, CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync($"/api/charts/{Uri.EscapeDataString(platform)}", ct);
        if (doc is null || !doc.RootElement.TryGetProperty("charts", out var arr) || arr.ValueKind != JsonValueKind.Array)
            return Array.Empty<ChartDetailInfo>();
        var list = new List<ChartDetailInfo>();
        foreach (var c in arr.EnumerateArray())
        {
            int total = 0, lib = 0, onl = 0;
            if (c.TryGetProperty("summary", out var sm) && sm.ValueKind == JsonValueKind.Object)
            {
                total = GetInt(sm, "total");
                lib = GetInt(sm, "library");
                onl = GetInt(sm, "online");
            }
            list.Add(new ChartDetailInfo(
                platform,
                GetString(c, "key") ?? GetString(c, "guid") ?? "",
                GetString(c, "title") ?? GetString(c, "name") ?? "",
                GetString(c, "coverId"),
                total, lib, onl,
                GetString(c, "error")));
        }
        return list;
    }

    public async Task<IReadOnlyList<TrackItem>> GetFollowTracksAsync(CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/here?source=random", ct);
        return doc is null ? Array.Empty<TrackItem>() : ParseRemoteQueueItems(doc.RootElement, "songs");
    }

    public async Task<IReadOnlyList<TrackItem>> GetChartTracksAsync(string platform, string chartKey, CancellationToken ct = default)
    {
        var listId = $"chart:{platform}:{chartKey}";
        using var doc = await GetJsonAsync($"/api/lists/{Uri.EscapeDataString(listId)}", ct);
        if (doc is null) return Array.Empty<TrackItem>();
        var list = new List<TrackItem>();
        if (doc.RootElement.TryGetProperty("entries", out var entries) && entries.ValueKind == JsonValueKind.Array)
        {
            var idx = 1;
            foreach (var e in entries.EnumerateArray())
            {
                var state = GetString(e, "state") ?? "online";
                if (e.TryGetProperty("track", out var tr) && tr.ValueKind == JsonValueKind.Object)
                {
                    var tid = tr.TryGetProperty("id", out var idEl) ? idEl.ToString() : idx.ToString();
                    var title = GetString(tr, "title") ?? GetString(e, "title") ?? "";
                    var artist = GetString(tr, "artist") ?? GetString(e, "artist") ?? "";
                    var album = GetString(tr, "album") ?? GetString(e, "album") ?? "";
                    var cover = ResolveAbsoluteCoverUrl(GetString(tr, "cover") ?? GetString(e, "cover"));
                    list.Add(new TrackItem(tid, title, artist, artist, album, album,
                        TimeSpan.FromMilliseconds(GetLong(tr, "duration_ms", GetLong(e, "duration_ms"))),
                        GetStrOr(tr, "format", ""), GetInt(tr, "sample_rate"), GetInt(tr, "bits"), GetInt(tr, "bitrate_kbps"),
                        cover, 0x1A4E5E, 0xF4C95D, GetBool(tr, "favorite"), false, false, "曲库", title, idx++, SourceKey: "library"));
                }
                else
                {
                    var key = GetString(e, "key") ?? GetString(e, "ref") ?? $"chart-{idx}";
                    var title = GetString(e, "title") ?? "";
                    var artist = GetString(e, "artist") ?? "";
                    var album = GetString(e, "album") ?? "";
                    var rawSrc = GetString(e, "source") ?? platform;
                    var rawOrigin = GetString(e, "origin") ?? "";
                    var src = state == "missing" ? "缺失" : SourceNames.DisplayName(rawSrc, rawOrigin);
                    list.Add(new TrackItem(key, title, artist, artist, album, album,
                        TimeSpan.FromMilliseconds(GetLong(e, "duration_ms")),
                        "", 0, 0, 0, ResolveAbsoluteCoverUrl(GetString(e, "cover")),
                        0x1A4E5E, 0xF4C95D, false, false, false, src, title, idx++, IsMissing: state == "missing",
                        SourceKey: state == "missing" ? "" : rawSrc, Origin: rawOrigin));
                }
            }
        }
        return list;
    }

    private static string GetStrOr(JsonElement el, string name, string fallback) => GetString(el, name) ?? fallback;

    public async Task<ApiActionResult> SaveChartAsPlaylistAsync(string platform, string chartKey, string name = "", CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, $"/api/charts/{Uri.EscapeDataString(platform)}/{Uri.EscapeDataString(chartKey)}/save", new { name }, ct);
        if (!ok) return new ApiActionResult(false, err);
        var added = doc is not null ? GetInt(doc.RootElement, "added") : 0;
        doc?.Dispose();
        return new ApiActionResult(true, added > 0 ? $"已存成歌单（收录 {added} 首）。" : "已将榜单保存为歌单。");
    }

    public Task<ApiActionResult> SetCommandNativeNoteAsync(long commandId, string note, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Patch, $"/api/commands/{commandId}", new { native_note = note }, "已记录小爱实际反应。", ct);

    public async Task<(bool Ok, string Summary, string Detail)> ExplainVoiceIntentAsync(string spokenText, CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/intent", new { text = spokenText }, ct);
        if (!ok || doc is null) return (false, "解析失败", err);
        using (doc)
        {
            var r = doc.RootElement;
            var why = GetString(r, "why") ?? "";
            var kind = GetString(r, "kind") ?? "";
            var title = GetString(r, "title") ?? "";
            var artist = GetString(r, "artist") ?? "";
            var ctrl = GetString(r, "control") ?? "";
            var verb = GetString(r, "verb") ?? "";
            var summary = why switch
            {
                "song" => $"点歌：{title}" + (string.IsNullOrEmpty(artist) ? "" : $"（歌手：{artist}）"),
                "artist" => $"按歌手点播：{artist}",
                "favorite" => "播放我的收藏",
                "list" => $"播放歌单/榜单：{title}",
                "random" => "随机播放曲库",
                "version" => $"换版本：{artist} {title}".Trim(),
                "control" => $"播放控制：{ctrl}",
                "no_verb" => "未识别到点歌动词（交回小爱）",
                "not_music" => "非音乐对话（交回小爱）",
                _ => $"识别结果：{kind} / {why}"
            };
            var detail = $"动作词：{(string.IsNullOrEmpty(verb) ? "无" : verb)} · 类型：{kind} · 判定：{why}";
            return (true, summary, detail);
        }
    }

    public async Task<IReadOnlyList<VoiceCommandGuide>> GetRemoteVoiceGuidesAsync(CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/intent", ct);
        if (doc is null) return GetVoiceCommandGuides();
        var r = doc.RootElement;
        var list = new List<VoiceCommandGuide>();
        var verbs = GetStringArray(r, "verbs");
        if (verbs.Count > 0)
        {
            list.Add(new VoiceCommandGuide("支持的点歌触发词（服务端实时规则）", "开头说出以下任意动词即可触发 TrackFerry 接管。", new[] { string.Join(" / ", verbs) }));
        }
        if (r.TryGetProperty("yes", out var yesArr) && yesArr.ValueKind == JsonValueKind.Array && yesArr.GetArrayLength() > 0)
        {
            var exs = new List<string>();
            foreach (var x in yesArr.EnumerateArray())
            {
                exs.Add($"“{GetString(x, "say")}” → {GetString(x, "then")}");
            }
            list.Add(new VoiceCommandGuide("会接管的典型口令", "这些说法会被 TrackFerry 接管并走曲库/线上点播。", exs));
        }
        if (r.TryGetProperty("no", out var noArr) && noArr.ValueKind == JsonValueKind.Array && noArr.GetArrayLength() > 0)
        {
            var exs = new List<string>();
            foreach (var x in noArr.EnumerateArray())
            {
                exs.Add($"“{GetString(x, "say")}” → {GetString(x, "then")}");
            }
            list.Add(new VoiceCommandGuide("会放行给小爱原声的口令", "这些非音乐或忽略词会原样交回小爱，不打断正常智能家居对话。", exs));
        }
        return list.Count > 0 ? list : GetVoiceCommandGuides();
    }

    // ==================== 8. 全量服务端设置聚合（修复 A4：彻底脱离沙盒假数据） ====================

    public async Task<ServerSettingsSnapshot> GetServerSettingsAsync(CancellationToken ct = default)
    {
        var tXiaomi = GetJsonAsync("/api/xiaomi", ct);
        var tUpdate = GetJsonAsync("/api/update", ct);
        var tLib = GetJsonAsync("/api/library", ct);
        var tLibServers = GetJsonAsync("/api/library/servers", ct);
        var tFeiniu = GetJsonAsync("/api/feiniu", ct);
        var tStorage = GetJsonAsync("/api/storage", ct);
        var tPubUrl = GetJsonAsync("/api/public-url", ct);
        var tHome = GetJsonAsync("/api/home", ct);
        var tHooks = GetJsonAsync("/api/hooks", ct);
        var tListen = GetJsonAsync("/api/listening", ct);
        var tPlaying = GetJsonAsync("/api/playing", ct);
        var tAcquire = GetJsonAsync("/api/acquire", ct);
        var tComments = GetJsonAsync("/api/comments/settings", ct);
        var tLists = GetJsonAsync("/api/lists", ct);
        var tMe = GetJsonAsync("/api/me", ct);
        var tSubsonic = GetJsonAsync("/api/sources/subsonic", ct);
        var tNetease = GetJsonAsync("/api/sources/netease/account", ct);

        await Task.WhenAll(
            tXiaomi, tUpdate, tLib, tLibServers, tFeiniu, tStorage, tPubUrl,
            tHome, tHooks, tListen, tPlaying, tAcquire, tComments, tLists, tMe, tSubsonic, tNetease);

        // 1. 小米账号
        var xiaomi = new XiaomiAccountStatus(false, false, "", "未连接", "-", "unlinked", 0);
        using (var doc = tXiaomi.Result)
        {
            if (doc is not null && doc.RootElement.TryGetProperty("account", out var acc))
            {
                var lastSyncAt = "-";
                var lastOutcome = GetBool(acc, "linked") ? "ok" : "unlinked";
                var devCount = 0;
                string? syncErr = null;
                if (acc.TryGetProperty("last_sync", out var ls) && ls.ValueKind == JsonValueKind.Object)
                {
                    lastSyncAt = GetString(ls, "at") ?? lastSyncAt;
                    lastOutcome = GetString(ls, "outcome") ?? lastOutcome;
                    devCount = GetInt(ls, "count");
                    syncErr = GetString(ls, "error");
                }
                xiaomi = new XiaomiAccountStatus(
                    GetBool(acc, "linked"),
                    GetBool(acc, "relink_required"),
                    GetString(acc, "user_id") ?? "",
                    GetBool(acc, "linked") ? $"小米账号 {GetString(acc, "user_id")}" : "未连接",
                    lastSyncAt,
                    lastOutcome,
                    devCount,
                    syncErr,
                    GetString(acc, "linked_at"),
                    GetString(acc, "token_obtained_at"));
            }
        }

        // 2. 更新信息（含部署形态 packaged / installable / early / image，决定「抢先更新」等显隐）
        var curVer = "v1.20.0";
        var latestVer = "v1.20.0";
        var hasUpdate = false;
        var updateProxy = "";
        string? updateNotes = null;
        var updatePackaged = false;
        var updateEarly = false;
        var updateInstallable = false;
        var updateImage = "";
        string? updatePublishedAt = null;
        string? updateReleaseUrl = null;
        string? updateFailedVer = null;
        string? updateInstallStage = null;
        var updateInstallPercent = 0;
        string? updateInstallError = null;
        using (var doc = tUpdate.Result)
        {
            if (doc is not null)
            {
                var r = doc.RootElement;
                curVer = GetString(r, "current") ?? curVer;
                latestVer = GetString(r, "latest") ?? curVer;
                hasUpdate = GetBool(r, "newer");
                updateProxy = GetString(r, "proxy") ?? "";
                updateNotes = GetString(r, "notes");
                updatePackaged = GetBool(r, "packaged");
                updateEarly = GetBool(r, "early");
                updateInstallable = GetBool(r, "installable");
                updateImage = GetString(r, "image") ?? "";
                updatePublishedAt = GetString(r, "published");
                updateReleaseUrl = GetString(r, "url");
                updateFailedVer = GetString(r, "failed");
                if (r.TryGetProperty("install", out var instObj) && instObj.ValueKind == JsonValueKind.Object)
                {
                    updateInstallStage = GetString(instObj, "phase") ?? GetString(instObj, "stage");
                    updateInstallError = GetString(instObj, "error");
                    var doneB = GetLong(instObj, "done");
                    var totalB = GetLong(instObj, "total");
                    if (totalB > 0 && doneB > 0)
                    {
                        updateInstallPercent = (int)Math.Clamp(doneB * 100 / totalB, 0, 99);
                    }
                }
            }
        }

        // 3. 曲库 & 线上源健康状态 & 音质 & 补全元数据
        var libSources = new List<LibrarySourceItem>();
        var libraryReported = false;
        var onlineSources = new List<OnlineSourceItem>();
        var onlineQuality = "high";
        var castMp3 = false;
        var ffmpeg = true;
        var fillMetaOn = false;
        var everyMinutes = 360;
        var folderEnabled = false;
        var folderAllowed = true;
        string? folderWhy = null;
        string? folderPath = null;
        var folderReadOnly = false;
        var folderEmpty = false;
        string? folderEmptySince = null;
        var librarySkippedCount = 0;
        var feiniuEnabled = false;

        using (var doc = tLib.Result)
        {
            if (doc is not null)
            {
                var r = doc.RootElement;
                everyMinutes = GetInt(r, "every_minutes", 360);
                onlineQuality = GetString(r, "quality") ?? "high";
                castMp3 = GetBool(r, "cast_mp3");
                if (r.TryGetProperty("ffmpeg", out _)) ffmpeg = GetBool(r, "ffmpeg");
                if (r.TryGetProperty("fill", out var fillEl) && fillEl.ValueKind == JsonValueKind.Object)
                {
                    fillMetaOn = GetBool(fillEl, "on");
                }
                if (r.TryGetProperty("folder", out var fld) && fld.ValueKind == JsonValueKind.Object)
                {
                    folderPath = GetString(fld, "path");
                    folderReadOnly = GetBool(fld, "read_only");
                    var readable = GetBool(fld, "readable");
                    var topEntries = GetInt(fld, "top_level_entries", -1);
                    folderEmpty = readable && topEntries == 0;
                }
                var totalTracks = 0;
                if (r.TryGetProperty("library", out var lstat) && lstat.ValueKind == JsonValueKind.Object)
                {
                    totalTracks = GetInt(lstat, "tracks");
                    if (lstat.TryGetProperty("empty_since", out var esEl) && esEl.ValueKind != JsonValueKind.Null)
                    {
                        folderEmptySince = esEl.ValueKind == JsonValueKind.String ? esEl.GetString() : esEl.ToString();
                    }
                    if (lstat.TryGetProperty("last", out var lastObj) && lastObj.ValueKind == JsonValueKind.Object)
                    {
                        librarySkippedCount = GetInt(lastObj, "skipped") + GetInt(lastObj, "damaged") + GetInt(lastObj, "unreadable");
                        if (lastObj.TryGetProperty("roots", out var rootsArr) && rootsArr.ValueKind == JsonValueKind.Array)
                        {
                            foreach (var rt in rootsArr.EnumerateArray())
                            {
                                librarySkippedCount += GetInt(rt, "unreadable") + GetInt(rt, "damaged");
                            }
                        }
                    }
                }

                if (r.TryGetProperty("use", out var useEl) && useEl.ValueKind == JsonValueKind.Object)
                {
                    feiniuEnabled = GetBool(useEl, "feiniu");
                    folderEnabled = GetBool(useEl, "folder");
                    folderAllowed = !useEl.TryGetProperty("folder_allowed", out _) || GetBool(useEl, "folder_allowed");
                    folderWhy = GetString(useEl, "folder_why");

                    var serverMap = new Dictionary<string, (string Name, bool Linked, bool On)>(StringComparer.OrdinalIgnoreCase);
                    if (useEl.TryGetProperty("servers", out var srvArr) && srvArr.ValueKind == JsonValueKind.Array)
                    {
                        foreach (var s in srvArr.EnumerateArray())
                        {
                            var k = GetString(s, "kind") ?? "";
                            if (!string.IsNullOrEmpty(k))
                            {
                                serverMap[k] = (GetString(s, "name") ?? k, GetBool(s, "linked"), GetBool(s, "on"));
                            }
                        }
                    }

                    var orderIdx = 1;
                    if (useEl.TryGetProperty("order", out var ordArr) && ordArr.ValueKind == JsonValueKind.Array)
                    {
                        libraryReported = true;
                        foreach (var o in ordArr.EnumerateArray())
                        {
                            var kind = o.GetString() ?? "";
                            if (string.IsNullOrEmpty(kind)) continue;
                            if (kind == "files")
                            {
                                libSources.Add(new LibrarySourceItem("files", "folder", "音乐文件夹", folderPath ?? "", folderEnabled, orderIdx++, totalTracks, folderEnabled ? "已开启" : "已关闭"));
                            }
                            else if (serverMap.TryGetValue(kind, out var srv))
                            {
                                libSources.Add(new LibrarySourceItem(kind, kind, srv.Name, "", srv.On, orderIdx++, totalTracks, srv.Linked ? (srv.On ? "已连接" : "已停用") : "未连接"));
                            }
                        }
                    }
                }

                if (r.TryGetProperty("sources", out var srcArr) && srcArr.ValueKind == JsonValueKind.Array)
                {
                    var idx = 1;
                    foreach (var s in srcArr.EnumerateArray())
                    {
                        var id = GetString(s, "source") ?? "";
                        if (string.IsNullOrEmpty(id)) continue;
                        var okCnt = GetInt(s, "ok");
                        var failCnt = GetInt(s, "failed");
                        var lastMs = GetInt(s, "last_ms");
                        var lastErr = GetString(s, "last_error");
                        var enabled = GetBool(s, "enabled");
                        var name = GetString(s, "label") ?? id switch
                        {
                            "kuwo" => "酷我音乐",
                            "kugou" => "酷狗音乐",
                            "migu" => "咪咕音乐",
                            "netease" => "网易云音乐",
                            _ => id
                        };
                        var status = !enabled
                            ? "已停用"
                            : !string.IsNullOrWhiteSpace(lastErr)
                                ? $"异常：{lastErr}"
                                : okCnt > 0 ? $"正常 · 成功 {okCnt} 次 · {lastMs}ms" : "已开启";
                        onlineSources.Add(new OnlineSourceItem(id, name, enabled, idx++, false, status, okCnt, failCnt, lastMs, lastErr));
                    }
                }
            }
        }

        // 4. 飞牛音乐状态
        FeiniuServerStatus? feiniu = null;
        using (var doc = tFeiniu.Result)
        {
            if (doc is not null)
            {
                var r = doc.RootElement;
                var suggested = GetString(r, "suggested") ?? "";
                if (r.TryGetProperty("feiniu", out var fn) && fn.ValueKind == JsonValueKind.Object)
                {
                    feiniu = new FeiniuServerStatus(
                        GetBool(fn, "linked"),
                        GetBool(fn, "code"),
                        GetString(fn, "base") ?? suggested,
                        GetString(fn, "user") ?? "",
                        GetString(fn, "server") ?? "",
                        GetString(fn, "version") ?? "",
                        GetBool(fn, "expired"),
                        GetString(fn, "error"),
                        suggested);
                }
            }
        }

        // 5. 媒体服务器（Navidrome / Jellyfin / Emby）
        var mediaServers = new List<MediaServerStatus>();
        using (var doc = tLibServers.Result)
        {
            if (doc is not null)
            {
                var enabledMap = new Dictionary<string, bool>(StringComparer.OrdinalIgnoreCase);
                if (doc.RootElement.TryGetProperty("sources", out var srcObj) &&
                    srcObj.ValueKind == JsonValueKind.Object &&
                    srcObj.TryGetProperty("servers", out var srvStates) &&
                    srvStates.ValueKind == JsonValueKind.Array)
                {
                    foreach (var st in srvStates.EnumerateArray())
                    {
                        var sk = GetString(st, "kind") ?? "";
                        if (!string.IsNullOrEmpty(sk)) enabledMap[sk] = GetBool(st, "on");
                    }
                }
                if (doc.RootElement.TryGetProperty("libraries", out var arr) && arr.ValueKind == JsonValueKind.Array)
                {
                    foreach (var m in arr.EnumerateArray())
                    {
                        var kind = GetString(m, "kind") ?? "";
                        var linked = GetBool(m, "linked");
                        var ready = GetBool(m, "ready");
                        var enabled = enabledMap.TryGetValue(kind, out var on) ? on : (linked && ready);
                        mediaServers.Add(new MediaServerStatus(
                            kind,
                            GetString(m, "name") ?? "",
                            linked,
                            ready,
                            GetString(m, "url") ?? "",
                            GetString(m, "user") ?? "",
                            GetBool(m, "key"),
                            GetString(m, "server_name") ?? "",
                            GetString(m, "server_version") ?? "",
                            GetString(m, "error"),
                            enabled));
                    }
                }
            }
        }

        // 6. 缓存与存储
        var cacheLimitMb = 4096;
        var cacheUsedGb = 0.0;
        var autoCacheOnline = false;
        StorageOverviewModel? storage = null;
        using (var doc = tStorage.Result)
        {
            if (doc is not null)
            {
                var r = doc.RootElement;
                cacheLimitMb = GetInt(r, "limit_mb", 4096);
                var usedBytes = GetLong(r, "used_bytes");
                cacheUsedGb = usedBytes / (1024.0 * 1024.0 * 1024.0);
                var dataDir = r.TryGetProperty("data", out var dataEl) && dataEl.ValueKind == JsonValueKind.Object ? (GetString(dataEl, "dir") ?? "") : "";
                long? dataFree = r.TryGetProperty("data", out dataEl) && dataEl.TryGetProperty("free_bytes", out var df) && df.TryGetInt64(out var dfv) ? dfv : null;
                long? dataDisk = r.TryGetProperty("data", out dataEl) && dataEl.TryGetProperty("disk_bytes", out var dd) && dd.TryGetInt64(out var ddv) ? ddv : null;

                string? cacheDir = null;
                string? cacheBy = null;
                long? cacheFree = null;
                long? cacheDisk = null;
                if (r.TryGetProperty("cache_dir", out var cd) && cd.ValueKind == JsonValueKind.Object)
                {
                    cacheDir = GetString(cd, "dir");
                    cacheBy = GetString(cd, "by");
                    if (cd.TryGetProperty("free_bytes", out var cf) && cf.TryGetInt64(out var cfv)) cacheFree = cfv;
                    if (cd.TryGetProperty("disk_bytes", out var cdk) && cdk.TryGetInt64(out var cdkv)) cacheDisk = cdkv;
                }

                long songsBytes = 0;
                int songsCount = 0;
                Dictionary<string, (int Songs, long Bytes)>? songsBySource = null;
                string? songsLastPrune = null;
                if (r.TryGetProperty("songs", out var songsEl) && songsEl.ValueKind == JsonValueKind.Object)
                {
                    autoCacheOnline = GetBool(songsEl, "on");
                    songsBytes = GetLong(songsEl, "bytes");
                    songsCount = GetInt(songsEl, "songs");
                    if (songsEl.TryGetProperty("by", out var byObj) && byObj.ValueKind == JsonValueKind.Object)
                    {
                        songsBySource = new Dictionary<string, (int, long)>(StringComparer.OrdinalIgnoreCase);
                        foreach (var prop in byObj.EnumerateObject())
                        {
                            if (prop.Value.ValueKind == JsonValueKind.Object)
                            {
                                songsBySource[prop.Name] = (GetInt(prop.Value, "songs"), GetLong(prop.Value, "bytes"));
                            }
                        }
                    }
                    // Go internal/cache/cache.go: cache.Outcome { at_ms, ok, title, reason }
                    if (songsEl.TryGetProperty("last", out var lastOutcomeEl) && lastOutcomeEl.ValueKind == JsonValueKind.Object)
                    {
                        var okSave = GetBool(lastOutcomeEl, "ok");
                        var titleSave = GetString(lastOutcomeEl, "title") ?? "";
                        var reasonSave = GetString(lastOutcomeEl, "reason") ?? "";
                        var atMs = GetLong(lastOutcomeEl, "at_ms");
                        if (!string.IsNullOrWhiteSpace(titleSave) || atMs > 0)
                        {
                            var atStr = atMs > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(atMs).ToLocalTime().ToString("MM-dd HH:mm") : "最近";
                            var songLabel = string.IsNullOrWhiteSpace(titleSave) ? "线上歌曲" : $"《{titleSave}》";
                            songsLastPrune = okSave
                                ? $"{atStr} {songLabel} 已留存"
                                : $"{atStr} {songLabel} 未留存" + (string.IsNullOrWhiteSpace(reasonSave) ? "" : $"（{reasonSave}）");
                        }
                    }
                }

                var transPlace = "data";
                var transCan = false;
                if (r.TryGetProperty("transcode", out var tc) && tc.ValueKind == JsonValueKind.Object)
                {
                    transPlace = GetString(tc, "place") ?? "data";
                    transCan = GetBool(tc, "can_cache");
                }
                var songsPlace = "data";
                var songsCan = false;
                if (r.TryGetProperty("songs_place", out var sp) && sp.ValueKind == JsonValueKind.Object)
                {
                    songsPlace = GetString(sp, "place") ?? "data";
                    songsCan = GetBool(sp, "can_cache");
                }

                var parts = new List<StoragePartItem>();
                if (r.TryGetProperty("parts", out var pArr) && pArr.ValueKind == JsonValueKind.Array)
                {
                    foreach (var pt in pArr.EnumerateArray())
                    {
                        parts.Add(new StoragePartItem(
                            GetString(pt, "kind") ?? "",
                            GetString(pt, "path") ?? "",
                            GetLong(pt, "bytes"),
                            GetInt(pt, "files"),
                            GetBool(pt, "clearable"),
                            GetString(pt, "place") ?? "data",
                            GetBool(pt, "movable")));
                    }
                }

                storage = new StorageOverviewModel(
                    dataDir, dataFree, cacheDir, cacheBy, cacheFree,
                    GetBool(r, "packaged"), cacheLimitMb, usedBytes,
                    autoCacheOnline, songsBytes, songsCount,
                    transPlace, transCan, songsPlace, songsCan, parts,
                    dataDisk, cacheDisk, songsBySource, songsLastPrune);
            }
        }

        // 7. 公网取歌地址
        // url 是音箱现在真正用的地址（设置里填的优先，没填才用安装时的）；config 只是安装时写的那个
        var publicBaseUrl = "";
        var publicUrlFrom = "";
        var publicUrlConfig = "";
        using (var doc = tPubUrl.Result)
        {
            if (doc is not null)
            {
                publicBaseUrl = GetString(doc.RootElement, "url") ?? "";
                publicUrlFrom = GetString(doc.RootElement, "from") ?? "";
                publicUrlConfig = GetString(doc.RootElement, "config") ?? "";
            }
        }

        // 8. Home Assistant
        var haEnabled = false;
        var haHasToken = false;
        var haConnected = 0;
        using (var doc = tHome.Result)
        {
            if (doc is not null)
            {
                haEnabled = GetBool(doc.RootElement, "enabled");
                haHasToken = GetBool(doc.RootElement, "has_token");
                haConnected = GetInt(doc.RootElement, "connected");
            }
        }

        // 9. Webhook（Go hooksView 将发送记录放在顶层 results[] 并以 result.hook 关联 hook.id）
        var webhooks = new List<WebhookTargetItem>();
        var webhookAllResults = new List<string>();
        var webhookAvailableEvents = new List<string>();
        using (var doc = tHooks.Result)
        {
            if (doc is not null)
            {
                if (doc.RootElement.TryGetProperty("events", out var allEvArr) && allEvArr.ValueKind == JsonValueKind.Array)
                {
                    foreach (var ev in allEvArr.EnumerateArray())
                    {
                        if (ev.ValueKind == JsonValueKind.String && !string.IsNullOrWhiteSpace(ev.GetString()))
                        {
                            webhookAvailableEvents.Add(ev.GetString()!);
                        }
                    }
                }

                var historyByHook = new Dictionary<string, List<string>>(StringComparer.OrdinalIgnoreCase);
                if (doc.RootElement.TryGetProperty("results", out var resArr) && resArr.ValueKind == JsonValueKind.Array)
                {
                    foreach (var ri in resArr.EnumerateArray())
                    {
                        var hid = GetString(ri, "hook") ?? "";
                        var okH = GetBool(ri, "ok");
                        var stH = GetInt(ri, "status");
                        var evH = GetString(ri, "event") ?? "";
                        var errH = GetString(ri, "error");
                        var atMs = GetLong(ri, "at_ms");
                        var atH = atMs > 0
                            ? DateTimeOffset.FromUnixTimeMilliseconds(atMs).ToLocalTime().ToString("MM-dd HH:mm:ss")
                            : (GetString(ri, "at") ?? "");
                        var line = $"{atH} [{evH}] {(okH ? $"OK ({stH})" : $"失败：{errH ?? stH.ToString()}")}".Trim();
                        webhookAllResults.Add(string.IsNullOrWhiteSpace(hid) ? line : $"{line} · #{hid}");
                        if (!string.IsNullOrWhiteSpace(hid))
                        {
                            if (!historyByHook.TryGetValue(hid, out var list))
                            {
                                list = new List<string>();
                                historyByHook[hid] = list;
                            }
                            list.Add(line);
                        }
                    }
                }

                if (doc.RootElement.TryGetProperty("hooks", out var hArr) && hArr.ValueKind == JsonValueKind.Array)
                {
                    var lastMap = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                    if (doc.RootElement.TryGetProperty("last", out var lastObj) && lastObj.ValueKind == JsonValueKind.Object)
                    {
                        foreach (var prop in lastObj.EnumerateObject())
                        {
                            var ok = GetBool(prop.Value, "ok");
                            var status = GetInt(prop.Value, "status");
                            var err = GetString(prop.Value, "error");
                            lastMap[prop.Name] = ok ? $"推送成功 ({status})" : $"失败：{err ?? status.ToString()}";
                        }
                    }
                    foreach (var h in hArr.EnumerateArray())
                    {
                        var id = GetString(h, "id") ?? "";
                        var provider = GetString(h, "provider") ?? "generic";
                        var evs = new List<string>();
                        if (h.TryGetProperty("events", out var eArr) && eArr.ValueKind == JsonValueKind.Array)
                        {
                            foreach (var ev in eArr.EnumerateArray())
                            {
                                if (ev.ValueKind == JsonValueKind.String) evs.Add(ev.GetString() ?? "");
                            }
                        }
                        Dictionary<string, string>? templates = null;
                        if (h.TryGetProperty("templates", out var tplObj) && tplObj.ValueKind == JsonValueKind.Object)
                        {
                            templates = new Dictionary<string, string>(StringComparer.Ordinal);
                            foreach (var prop in tplObj.EnumerateObject())
                            {
                                if (prop.Value.ValueKind == JsonValueKind.String)
                                {
                                    templates[prop.Name] = prop.Value.GetString() ?? "";
                                }
                            }
                        }
                        historyByHook.TryGetValue(id, out var history);
                        lastMap.TryGetValue(id, out var lastRes);
                        var rawUrl = string.Equals(provider, "generic", StringComparison.OrdinalIgnoreCase)
                            ? GetString(h, "url")
                            : null;
                        var displayTarget = GetString(h, "target") ?? rawUrl ?? "";
                        webhooks.Add(new WebhookTargetItem(
                            id,
                            GetString(h, "name") ?? provider,
                            provider,
                            displayTarget,
                            GetBool(h, "on"),
                            evs,
                            lastRes,
                            GetString(h, "keyword"),
                            GetBool(h, "has_signing_secret"),
                            GetString(h, "chat_id"),
                            h.TryGetProperty("thread_id", out var tid) && tid.TryGetInt32(out var tv) ? tv : null,
                            GetString(h, "secret"),
                            history ?? new List<string>(),
                            rawUrl,
                            templates));
                    }
                }
            }
        }

        // 10. 听歌识别
        ListeningSettings? listening = null;
        using (var doc = tListen.Result)
        {
            if (doc is not null)
            {
                var r = doc.RootElement;
                string? clockZone = null;
                int? clockOffset = null;
                if (r.TryGetProperty("clock", out var ck) && ck.ValueKind == JsonValueKind.Object)
                {
                    clockZone = GetString(ck, "zone");
                    clockOffset = GetInt(ck, "offset_min");
                }
                listening = new ListeningSettings(
                    GetBool(r, "listen"),
                    GetInt(r, "interval_ms", 1000),
                    GetBool(r, "idle"),
                    GetInt(r, "idle_ms", 5000),
                    GetInt(r, "quiet_min", 5),
                    GetBool(r, "sleep"),
                    GetString(r, "sleep_from") ?? "00:00",
                    GetString(r, "sleep_to") ?? "07:00",
                    GetBool(r, "together"),
                    clockZone,
                    clockOffset);
            }
        }

        // 11. 连续播放
        PlayingSettings? playing = null;
        using (var doc = tPlaying.Result)
        {
            if (doc is not null)
            {
                var r = doc.RootElement;
                playing = new PlayingSettings(
                    GetBool(r, "single"),
                    GetString(r, "pool") ?? "library",
                    GetInt(r, "hours", 3));
            }
        }

        // 12. 转存
        AcquireOverviewModel? acquire = null;
        using (var doc = tAcquire.Result)
        {
            if (doc is not null)
            {
                var r = doc.RootElement;
                var sEl = r.TryGetProperty("settings", out var se) && se.ValueKind == JsonValueKind.Object ? se : default;
                var stEl = r.TryGetProperty("status", out var ste) && ste.ValueKind == JsonValueKind.Object ? ste : default;
                var setModel = new AcquireSettingsModel(
                    sEl.ValueKind == JsonValueKind.Object && GetBool(sEl, "auto_favorite"),
                    sEl.ValueKind == JsonValueKind.Object && GetBool(sEl, "auto_playlist"),
                    sEl.ValueKind == JsonValueKind.Object && GetBool(sEl, "auto_scan"),
                    sEl.ValueKind == JsonValueKind.Object ? (GetString(sEl, "place") ?? "") : "",
                    sEl.ValueKind == JsonValueKind.Object ? (GetString(sEl, "subdir") ?? "") : "",
                    sEl.ValueKind == JsonValueKind.Object ? (GetString(sEl, "layout") ?? "artist_dir") : "artist_dir",
                    sEl.ValueKind == JsonValueKind.Object ? (GetString(sEl, "prefer_quality") ?? "lossless") : "lossless",
                    sEl.ValueKind == JsonValueKind.Object ? (GetString(sEl, "duplicate_policy") ?? "skip") : "skip",
                    sEl.ValueKind != JsonValueKind.Object || GetBool(sEl, "embed_tags"),
                    sEl.ValueKind != JsonValueKind.Object || GetBool(sEl, "embed_cover"),
                    sEl.ValueKind == JsonValueKind.Object && GetBool(sEl, "embed_lyrics"),
                    sEl.ValueKind != JsonValueKind.Object || GetBool(sEl, "lrc"),
                    sEl.ValueKind == JsonValueKind.Object && GetBool(sEl, "save_album_cover"));

                var places = new List<AcquirePlaceItem>();
                if (stEl.ValueKind == JsonValueKind.Object && stEl.TryGetProperty("places", out var plArr) && plArr.ValueKind == JsonValueKind.Array)
                {
                    foreach (var pl in plArr.EnumerateArray())
                    {
                        long? fb = pl.TryGetProperty("free_bytes", out var fbe) && fbe.TryGetInt64(out var fbv) ? fbv : null;
                        places.Add(new AcquirePlaceItem(
                            GetString(pl, "id") ?? "",
                            GetString(pl, "label") ?? "",
                            GetString(pl, "root") ?? "",
                            GetString(pl, "says") ?? "",
                            GetBool(pl, "mounted"),
                            GetBool(pl, "writable"),
                            fb));
                    }
                }
                acquire = new AcquireOverviewModel(
                    setModel,
                    stEl.ValueKind == JsonValueKind.Object && GetBool(stEl, "ready"),
                    stEl.ValueKind == JsonValueKind.Object && GetBool(stEl, "mounted"),
                    stEl.ValueKind == JsonValueKind.Object && GetBool(stEl, "writable"),
                    stEl.ValueKind == JsonValueKind.Object ? (GetString(stEl, "effective_dir") ?? "") : "",
                    stEl.ValueKind == JsonValueKind.Object ? (GetString(stEl, "place") ?? "") : "",
                    places,
                    stEl.ValueKind == JsonValueKind.Object ? GetInt(stEl, "downloaded_files") : 0,
                    stEl.ValueKind == JsonValueKind.Object ? GetLong(stEl, "downloaded_bytes") : 0,
                    stEl.ValueKind == JsonValueKind.Object && GetBool(stEl, "scanning"),
                    stEl.ValueKind == JsonValueKind.Object ? GetString(stEl, "error") : null);
            }
        }

        // 13. 歌曲热评
        CommentsSettingsModel? comments = null;
        using (var doc = tComments.Result)
        {
            if (doc is not null)
            {
                comments = new CommentsSettingsModel(GetBool(doc.RootElement, "on"), GetBool(doc.RootElement, "covers"));
            }
        }

        // 14. 收藏与歌单归属
        var listsHome = "local";
        var listsHasServer = false;
        using (var doc = tLists.Result)
        {
            if (doc is not null)
            {
                listsHome = GetString(doc.RootElement, "home") ?? "local";
                listsHasServer = GetBool(doc.RootElement, "feiniu");
            }
        }

        // 15. 这台设备名
        var deviceName = "";
        using (var doc = tMe.Result)
        {
            if (doc is not null) deviceName = GetString(doc.RootElement, "name") ?? "";
        }

        // 16. Subsonic 音乐服务器
        var subsonics = new List<SubsonicServerItem>();
        using (var doc = tSubsonic.Result)
        {
            if (doc is not null && doc.RootElement.TryGetProperty("servers", out var arr) && arr.ValueKind == JsonValueKind.Array)
            {
                foreach (var s in arr.EnumerateArray())
                {
                    var enabled = true;
                    var statusText = "已连接";
                    if (s.TryGetProperty("health", out var hl) && hl.ValueKind == JsonValueKind.Object)
                    {
                        enabled = GetBool(hl, "enabled");
                        var err = GetString(hl, "last_error");
                        statusText = !enabled ? "已停用" : (!string.IsNullOrEmpty(err) ? $"异常：{err}" : "在线");
                    }
                    subsonics.Add(new SubsonicServerItem(
                        GetString(s, "id") ?? "",
                        GetString(s, "source") ?? "",
                        GetString(s, "name") ?? "Subsonic",
                        GetString(s, "url") ?? "",
                        GetString(s, "user") ?? "",
                        GetString(s, "type") ?? "subsonic",
                        GetBool(s, "keep"),
                        GetBool(s, "keep_mp3"),
                        GetBool(s, "cast_mp3"),
                        enabled,
                        statusText,
                        GetString(s, "badge"),
                        GetInt(s, "songs")));
                }
                SourceNames.LearnServers(subsonics); // 没读到时不动，免得把学到的名称和角标清掉
            }
        }

        // 17. 网易云账号
        var neteaseLinked = false;
        string? neteaseName = null;
        var neteaseVip = false;
        using (var doc = tNetease.Result)
        {
            if (doc is not null)
            {
                neteaseLinked = GetBool(doc.RootElement, "linked");
                neteaseName = GetString(doc.RootElement, "name");
                neteaseVip = GetBool(doc.RootElement, "vip");
            }
        }

        var cacheLimitGb = cacheLimitMb < 0 ? -1 : Math.Max(1, cacheLimitMb / 1024);

        return new ServerSettingsSnapshot(
            Xiaomi: xiaomi,
            LibrarySources: libSources,
            LibraryReported: libraryReported,
            OnlineSources: onlineSources,
            Webhooks: webhooks,
            PublicBaseUrl: publicBaseUrl,
            CacheLimitGb: cacheLimitGb,
            CacheUsedGb: cacheUsedGb,
            AutoCacheOnline: autoCacheOnline,
            HomeAssistantEnabled: haEnabled,
            HomeAssistantConnected: haConnected,
            CurrentVersion: curVer,
            LatestVersion: latestVer,
            HasUpdate: hasUpdate,
            CacheLimitMb: cacheLimitMb,
            HomeAssistantHasToken: haHasToken,
            ListsHome: listsHome,
            ListsHasServer: listsHasServer,
            OnlineQuality: onlineQuality,
            CastMp3: castMp3,
            FfmpegAvailable: ffmpeg,
            FillMetaOn: fillMetaOn,
            EveryMinutes: everyMinutes,
            FolderEnabled: folderEnabled,
            FolderAllowed: folderAllowed,
            FolderWhy: folderWhy,
            FolderPath: folderPath,
            FolderReadOnly: folderReadOnly,
            FeiniuEnabled: feiniuEnabled,
            Feiniu: feiniu,
            MediaServers: mediaServers,
            SubsonicServers: subsonics,
            Listening: listening,
            Playing: playing,
            Acquire: acquire,
            Comments: comments,
            Storage: storage,
            DeviceName: deviceName,
            UpdateProxy: updateProxy,
            UpdateNotes: updateNotes,
            NeteaseLinked: neteaseLinked,
            NeteaseName: neteaseName,
            NeteaseVip: neteaseVip,
            UpdatePackaged: updatePackaged,
            UpdateEarly: updateEarly,
            UpdateInstallable: updateInstallable,
            UpdateImage: updateImage,
            UpdatePublishedAt: updatePublishedAt,
            UpdateReleaseUrl: updateReleaseUrl,
            UpdateFailedVersion: updateFailedVer,
            UpdateInstallStage: updateInstallStage,
            UpdateInstallPercent: updateInstallPercent,
            UpdateInstallError: updateInstallError,
            FolderEmpty: folderEmpty,
            FolderEmptySince: folderEmptySince,
            LibrarySkippedCount: librarySkippedCount,
            WebhookAllResults: webhookAllResults,
            WebhookAvailableEvents: webhookAvailableEvents,
            PublicUrlFrom: publicUrlFrom,
            PublicUrlConfig: publicUrlConfig);
    }

    // ==================== 8.1 曲库接入与来源顺序 ====================

    public Task<ApiActionResult> ToggleLibrarySourceAsync(string sourceId, bool enabled, CancellationToken ct = default)
    {
        object body = sourceId.ToLowerInvariant() switch
        {
            "feiniu" => new { feiniu = enabled },
            "folder" or "local" or "files" => new { folder = enabled },
            _ => new { server = new { kind = sourceId, on = enabled } }
        };
        return SendJsonAsync(HttpMethod.Put, "/api/library/sources", body, "曲库来源状态已更新。", ct);
    }

    public Task<ApiActionResult> SaveLibraryOrderAsync(IReadOnlyList<string> order, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/library/sources", new { order }, "曲库来源顺序已保存。", ct);

    public Task<ApiActionResult> SaveLibraryEveryMinutesAsync(int minutes, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/library/every", new { minutes }, minutes <= 0 ? "已关闭定时扫描。" : $"已设置定时扫描间隔为 {minutes} 分钟。", ct);

    public Task<ApiActionResult> TriggerLibrarySyncAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/library/scan", new { }, "已触发服务器曲库增量同步。", ct);

    public Task<ApiActionResult> ForgetEmptyFolderAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/library/forget-empty", new { }, "已清掉音乐文件夹的曲目记录，重新扫描会再读进来。", ct);

    public async Task<IReadOnlyList<FeiniuDiscoveredServer>> DiscoverFeiniuAsync(CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/feiniu/discover", ct);
        if (doc is null || !doc.RootElement.TryGetProperty("servers", out var arr) || arr.ValueKind != JsonValueKind.Array)
            return Array.Empty<FeiniuDiscoveredServer>();
        var list = new List<FeiniuDiscoveredServer>();
        foreach (var s in arr.EnumerateArray())
        {
            list.Add(new FeiniuDiscoveredServer(
                GetString(s, "base") ?? "",
                GetString(s, "name") ?? "飞牛音乐",
                GetString(s, "version") ?? "",
                GetBool(s, "gate")));
        }
        return list;
    }

    public Task<ApiActionResult> LinkFeiniuAsync(string baseUrl, string user, string password, string code, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/feiniu", new { @base = baseUrl.Trim(), user = user.Trim(), password, code = code.Trim() }, "飞牛音乐已连接。", ct);

    public Task<ApiActionResult> UnlinkFeiniuAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, "/api/feiniu", null, "已断开飞牛音乐连接。", ct);

    public async Task<ApiActionResult> LinkMediaServerAsync(string kind, string url, string user, string? password = null, string? apiKey = null, CancellationToken ct = default)
    {
        object body = !string.IsNullOrWhiteSpace(apiKey)
            ? new { url = url.Trim(), user = user.Trim(), key = apiKey.Trim() }
            : new { url = url.Trim(), user = user.Trim(), password = password ?? "" };
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, $"/api/library/servers/{Uri.EscapeDataString(kind.ToLowerInvariant())}", body, ct);
        if (!ok) return new ApiActionResult(false, err);
        if (doc is not null)
        {
            using (doc)
            {
                if (doc.RootElement.TryGetProperty("report", out var rep) && rep.ValueKind == JsonValueKind.Object)
                {
                    if (!GetBool(rep, "ok"))
                    {
                        var repErr = GetString(rep, "error");
                        if (string.IsNullOrWhiteSpace(repErr) && rep.TryGetProperty("steps", out var steps) && steps.ValueKind == JsonValueKind.Array)
                        {
                            foreach (var st in steps.EnumerateArray())
                            {
                                if (!GetBool(st, "ok"))
                                {
                                    repErr = GetString(st, "detail");
                                    if (!string.IsNullOrWhiteSpace(repErr)) break;
                                }
                            }
                        }
                        return new ApiActionResult(false, string.IsNullOrWhiteSpace(repErr) ? $"连接 {kind} 未通过，请检查地址与账号。" : repErr);
                    }
                }
            }
        }
        return new ApiActionResult(true, $"已连接 {kind} 曲库服务器。");
    }

    public Task<ApiActionResult> UnlinkMediaServerAsync(string kind, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, $"/api/library/servers/{Uri.EscapeDataString(kind.ToLowerInvariant())}", null, $"已断开 {kind} 连接。", ct);

    public Task<ApiActionResult> SetListsHomeAsync(string home, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/lists/home", new { home }, home == "server" ? "新歌单默认位置已改为曲库服务器。" : "新歌单默认位置已改为 TrackFerry。", ct);

    public async Task<ApiActionResult> CopyListsFromServerAsync(CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/lists/copy-feiniu", new { }, ct);
        if (!ok) return new ApiActionResult(false, err);
        if (doc is null) return new ApiActionResult(true, "已从曲库服务器复制收藏与歌单。");
        using (doc)
        {
            var r = doc.RootElement;
            var fav = GetInt(r, "favorites");
            var lists = GetInt(r, "lists");
            var songs = GetInt(r, "songs");
            return new ApiActionResult(true, fav == 0 && lists == 0 && songs == 0
                ? "没有新的可复制，本地已经都有了。"
                : $"已复制 {fav} 首收藏、{lists} 个歌单（共 {songs} 首歌）。");
        }
    }

    // ==================== 8.2 音质 / 听歌识别 / 连续播放 ====================

    public Task<ApiActionResult> SetOnlineQualityAsync(string quality, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/sources/quality", new { quality }, quality == "standard" ? "线上音质已设为省流量（约 128k）。" : "线上音质已设为要最高（320k 优先）。", ct);

    public Task<ApiActionResult> SetCastMp3Async(bool mp3, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/library/cast", new { mp3 }, mp3 ? "电视/DLNA 投屏已设为转 MP3。" : "电视/DLNA 投屏已设为原文件直出。", ct);

    public Task<ApiActionResult> SetFillMetaAsync(bool on, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/library/fill", new { on }, on ? "已开启自动补全封面和歌词。" : "已关闭自动补全封面和歌词。", ct);

    public Task<ApiActionResult> SaveListeningSettingsAsync(ListeningSettings s, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/listening", new
        {
            listen = s.Listen,
            interval_ms = s.IntervalMs,
            idle = s.Idle,
            idle_ms = s.IdleMs,
            quiet_min = s.QuietMin,
            sleep = s.Sleep,
            sleep_from = s.SleepFrom,
            sleep_to = s.SleepTo,
            together = s.Together
        }, "听歌识别设置已保存。", ct);

    public Task<ApiActionResult> SavePlayingSettingsAsync(PlayingSettings s, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/playing", new
        {
            single = s.Single,
            pool = s.Pool,
            hours = s.Hours
        }, "连续播放设置已保存。", ct);

    // ==================== 8.3 小米账号 & 取歌地址 ====================

    public Task<ApiActionResult> TriggerXiaomiQrLoginAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/xiaomi/qr", new { }, "已向服务器申请米家登录二维码。", ct);

    public async Task<QrLoginSession?> StartXiaomiQrAsync(CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/xiaomi/qr", new { }, ct);
        if (!ok || doc is null) return new QrLoginSession("", "failed", "", null, err);
        using (doc)
        {
            var r = doc.RootElement;
            var id = GetString(r, "id") ?? "";
            return new QrLoginSession(
                id,
                GetString(r, "state") ?? "pending",
                string.IsNullOrEmpty(id) ? "" : Url($"/api/xiaomi/qr.png?id={Uri.EscapeDataString(id)}"),
                GetString(r, "expires_at"),
                GetString(r, "error"));
        }
    }

    public async Task<QrLoginSession?> PollXiaomiQrAsync(CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/xiaomi/qr", ct);
        if (doc is null) return null;
        var r = doc.RootElement;
        var id = GetString(r, "id") ?? "";
        return new QrLoginSession(
            id,
            GetString(r, "state") ?? "pending",
            string.IsNullOrEmpty(id) ? "" : Url($"/api/xiaomi/qr.png?id={Uri.EscapeDataString(id)}"),
            GetString(r, "expires_at"),
            GetString(r, "error"));
    }

    public Task<ApiActionResult> CancelXiaomiQrAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, "/api/xiaomi/qr", null, "已取消小米扫码登录。", ct);

    public Task<XiaomiPasswordLoginStatus?> StartXiaomiPasswordLoginAsync(string account, string password, CancellationToken ct = default)
        => SendXiaomiPasswordStepAsync("/api/xiaomi/password", new { account = account.Trim(), password }, ct);

    public Task<XiaomiPasswordLoginStatus?> SubmitXiaomiCaptchaAsync(string code, CancellationToken ct = default)
        => SendXiaomiPasswordStepAsync("/api/xiaomi/password/captcha", new { code = code.Trim() }, ct);

    public Task<XiaomiPasswordLoginStatus?> RefreshXiaomiCaptchaAsync(CancellationToken ct = default)
        => SendXiaomiPasswordStepAsync("/api/xiaomi/password/captcha/refresh", new { }, ct);

    public Task<XiaomiPasswordLoginStatus?> SubmitXiaomiVerifyAsync(string code, CancellationToken ct = default)
        => SendXiaomiPasswordStepAsync("/api/xiaomi/password/verify", new { code = code.Trim() }, ct);

    private async Task<XiaomiPasswordLoginStatus?> SendXiaomiPasswordStepAsync(string path, object body, CancellationToken ct)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, path, body, ct);
        if (!ok || doc is null) return new XiaomiPasswordLoginStatus("", "failed", "", err);
        using (doc)
        {
            var r = doc.RootElement;
            var rev = GetInt(r, "captcha_rev");
            return new XiaomiPasswordLoginStatus(
                GetString(r, "id") ?? "",
                GetString(r, "state") ?? "",
                GetString(r, "account") ?? "",
                GetString(r, "message"),
                rev > 0 ? Url($"/api/xiaomi/password/captcha.png?rev={rev}") : null,
                GetString(r, "verify_type"),
                GetString(r, "verify_url"));
        }
    }

    public Task<ApiActionResult> UnlinkXiaomiAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, "/api/xiaomi", null, "已解除小米账号关联。", ct);

    public Task<ApiActionResult> SavePublicUrlAsync(string url, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/public-url", new { url = url.Trim() }, "音箱取歌地址已保存。", ct);

    public Task<ApiActionResult> ClearPublicUrlAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/public-url", new { empty = true }, "已恢复成安装时的自动检测地址。", ct);

    public async Task<PublicUrlCheckResult> CheckPublicUrlAsync(string url, CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/public-url/check", new { url = url.Trim() }, ct);
        if (!ok || doc is null) return new PublicUrlCheckResult(false, url, "error", null, err, 0);
        using (doc)
        {
            var r = doc.RootElement;
            int? st = r.TryGetProperty("status", out var sEl) && sEl.TryGetInt32(out var sv) ? sv : null;
            return new PublicUrlCheckResult(
                GetBool(r, "ok"),
                GetString(r, "url") ?? url,
                GetString(r, "why"),
                st,
                GetString(r, "detail"),
                GetInt(r, "ms"));
        }
    }

    // ==================== 8.4 在线音源 / 网易云 / Subsonic / 转存 / 热评 ====================

    public Task<ApiActionResult> ToggleOnlineSourceAsync(string sourceId, bool enabled, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Patch, $"/api/sources/{Uri.EscapeDataString(sourceId)}", new { enabled }, "线上源状态已更新。", ct);

    public Task<ApiActionResult> TriggerNeteaseQrLoginAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/sources/netease/qr", new { }, "已向服务器申请网易云登录二维码。", ct);

    public async Task<QrLoginSession?> StartNeteaseQrAsync(CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/sources/netease/qr", new { }, ct);
        if (!ok || doc is null) return new QrLoginSession("", "failed", "", null, err);
        using (doc)
        {
            var qrUrl = GetString(doc.RootElement, "url") ?? "";
            return new QrLoginSession("netease", "waiting", qrUrl);
        }
    }

    public async Task<QrLoginSession?> PollNeteaseQrAsync(CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/sources/netease/qr", ct);
        if (doc is null) return null;
        return new QrLoginSession("netease", GetString(doc.RootElement, "state") ?? "waiting", "");
    }

    public Task<ApiActionResult> SignInNeteaseCookieAsync(string cookie, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/sources/netease/account", new { cookie = cookie.Trim() }, "网易云 Cookie 登录成功。", ct);

    public Task<ApiActionResult> LogoutNeteaseAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, "/api/sources/netease/account", null, "已退出网易云账号。", ct);

    public Task<ApiActionResult> SaveSubsonicServerAsync(string name, string url, string user, string password, string? id = null, CancellationToken ct = default)
    {
        var method = string.IsNullOrWhiteSpace(id) ? HttpMethod.Post : HttpMethod.Put;
        var path = string.IsNullOrWhiteSpace(id) ? "/api/sources/subsonic" : $"/api/sources/subsonic/{Uri.EscapeDataString(id)}";
        var body = new Dictionary<string, object?>
        {
            ["name"] = name.Trim(),
            ["url"] = url.Trim(),
            ["user"] = user.Trim()
        };
        if (!string.IsNullOrWhiteSpace(password)) body["password"] = password;
        return SendJsonAsync(method, path, body, "已保存 Subsonic 音乐服务器。", ct);
    }

    public async Task<SubsonicProbeReport> TrySubsonicServerAsync(string name, string url, string user, string password, string? id = null, CancellationToken ct = default)
    {
        var body = new Dictionary<string, object?>
        {
            ["name"] = name.Trim(),
            ["url"] = url.Trim(),
            ["user"] = user.Trim(),
            ["password"] = password ?? ""
        };
        if (!string.IsNullOrWhiteSpace(id)) body["id"] = id;
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/sources/subsonic/try", body, ct);
        if (doc is null)
        {
            return new SubsonicProbeReport(false, err, Array.Empty<SubsonicProbeStep>());
        }
        using (doc)
        {
            var r = doc.RootElement;
            var rep = r.TryGetProperty("report", out var repEl) && repEl.ValueKind == JsonValueKind.Object ? repEl : r;
            var steps = new List<SubsonicProbeStep>();
            if (rep.TryGetProperty("steps", out var stArr) && stArr.ValueKind == JsonValueKind.Array)
            {
                foreach (var st in stArr.EnumerateArray())
                {
                    steps.Add(new SubsonicProbeStep(
                        GetString(st, "step") ?? GetString(st, "name") ?? "",
                        GetBool(st, "ok"),
                        GetString(st, "detail") ?? GetString(st, "error") ?? (GetBool(st, "ok") ? "通过" : "失败")));
                }
            }
            var repOk = ok && (!rep.TryGetProperty("ok", out _) || GetBool(rep, "ok"));
            var repErr = GetString(rep, "error") ?? (repOk ? null : err);
            return new SubsonicProbeReport(repOk, repErr, steps);
        }
    }

    public Task<ApiActionResult> SetSubsonicBadgeAsync(string id, string badgeDataUrl, CancellationToken ct = default)
        => SendJsonAsync(
            HttpMethod.Put,
            $"/api/sources/subsonic/{Uri.EscapeDataString(id)}/badge",
            new { badge = badgeDataUrl ?? "" },
            string.IsNullOrWhiteSpace(badgeDataUrl) ? "已恢复默认服务器角标。" : "已更新自定义服务器角标。",
            ct);

    public Task<ApiActionResult> DeleteSubsonicServerAsync(string id, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, $"/api/sources/subsonic/{Uri.EscapeDataString(id)}", null, "已移除该 Subsonic 音乐服务器。", ct);

    public Task<ApiActionResult> UpdateSubsonicKeepAsync(string id, bool? keep = null, bool? keepMp3 = null, bool? castMp3 = null, CancellationToken ct = default)
    {
        var dict = new Dictionary<string, object>();
        if (keep.HasValue) dict["keep"] = keep.Value;
        if (keepMp3.HasValue) dict["mp3"] = keepMp3.Value;
        if (castMp3.HasValue) dict["cast_mp3"] = castMp3.Value;
        return SendJsonAsync(HttpMethod.Put, $"/api/sources/subsonic/{Uri.EscapeDataString(id)}/keep", dict, "已更新 Subsonic 音质与缓存设置。", ct);
    }

    public Task<ApiActionResult> SaveAcquireSettingsAsync(AcquireSettingsModel s, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/acquire/settings", new
        {
            auto_favorite = s.AutoFavorite,
            auto_playlist = s.AutoPlaylist,
            auto_scan = s.AutoScan,
            place = s.Place,
            subdir = s.Subdir,
            layout = s.Layout,
            prefer_quality = s.PreferQuality,
            duplicate_policy = s.DuplicatePolicy,
            embed_tags = s.EmbedTags,
            embed_cover = s.EmbedCover,
            embed_lyrics = s.EmbedLyrics,
            lrc = s.Lrc,
            save_album_cover = s.SaveAlbumCover
        }, "转存设置已保存。", ct);

    public Task<ApiActionResult> TriggerAcquireScanAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/acquire/scan", new { }, "已通知曲库服务器扫描新转存的歌曲。", ct);

    public async Task<IReadOnlyList<AcquireTaskItemModel>> GetAcquireTasksAsync(CancellationToken ct = default)
    {
        try
        {
            // Go 服务端将转存任务列表随 GET /api/acquire 返回（无 GET /api/acquire/tasks）
            using var doc = await GetJsonAsync("/api/acquire", ct);
            if (doc is null || !doc.RootElement.TryGetProperty("tasks", out var arr) || arr.ValueKind != JsonValueKind.Array)
                return Array.Empty<AcquireTaskItemModel>();
            var list = new List<AcquireTaskItemModel>();
            foreach (var t in arr.EnumerateArray())
            {
                list.Add(new AcquireTaskItemModel(
                    t.TryGetProperty("id", out var idEl) ? idEl.ToString() : Guid.NewGuid().ToString("N"),
                    GetString(t, "title") ?? "未知曲目",
                    GetString(t, "artist") ?? "",
                    // 服务端字段是 status / message（老写法 state / error 读不到，失败原因永远是空的）
                    GetString(t, "status") ?? GetString(t, "state") ?? "queued",
                    GetString(t, "message") ?? GetString(t, "error")));
            }
            return list;
        }
        catch { return Array.Empty<AcquireTaskItemModel>(); }
    }

    public Task<ApiActionResult> RetryAcquireTasksAsync(string? taskId = null, CancellationToken ct = default)
        => SendJsonAsync(
            HttpMethod.Post,
            "/api/acquire/tasks/retry",
            string.IsNullOrWhiteSpace(taskId) ? new { } : new { id = taskId },
            string.IsNullOrWhiteSpace(taskId) ? "已重试全部失败转存任务。" : "已重试该转存任务。",
            ct);

    public Task<ApiActionResult> ClearAcquireTasksAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, "/api/acquire/tasks", null, "已清空转存任务记录。", ct);

    public Task<ApiActionResult> SaveCommentsSettingsAsync(CommentsSettingsModel s, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/comments/settings", new { on = s.On, covers = s.Covers }, "歌曲热评设置已保存。", ct);

    // ==================== 8.5 缓存空间 / 设备名 / HA / Webhook / 日志与诊断 / 备份 / 密码 / 更新 / 同路人 ====================

    public Task<ApiActionResult> SaveCacheLimitMbAsync(int limitMb, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/cache", new { limit_mb = limitMb }, limitMb < 0 ? "缓存上限已设为不限。" : $"缓存上限已设为 {(limitMb >= 1024 ? $"{limitMb / 1024} GB" : $"{limitMb} MB")}。", ct);

    public Task<ApiActionResult> SaveCacheSongsAsync(bool on, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/cache", new { on }, on ? "已开启：音箱放满 20 秒的线上歌留一份。" : "已关闭：每次都从线上取。", ct);

    public Task<ApiActionResult> ClearStoragePartAsync(string kind, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, $"/api/storage/{Uri.EscapeDataString(kind)}", null, $"已清空「{kind}」缓存。", ct);

    public Task<ApiActionResult> SetStoragePlaceAsync(string kind, string place, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, $"/api/storage/{Uri.EscapeDataString(kind)}", new { place }, "缓存目录位置已更新。", ct);

    public Task<ApiActionResult> SaveDeviceNameAsync(string name, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/me", new { name = name.Trim() }, $"已将这台设备改名为「{name.Trim()}」。", ct);

    public Task<ApiActionResult> SaveHomeAssistantEnabledAsync(bool enabled, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/home", new { enabled }, enabled ? "Home Assistant 接入已开启。" : "Home Assistant 接入已关闭。", ct);

    public async Task<(bool Ok, string? Token, string Message)> GenerateHomeAssistantTokenAsync(CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/home/token", new { }, ct);
        if (!ok || doc is null) return (false, null, err);
        using (doc)
        {
            var token = GetString(doc.RootElement, "token");
            if (string.IsNullOrWhiteSpace(token)) return (false, null, "服务端未返回令牌。");
            return (true, token, "已从服务端生成并复制 Home Assistant 令牌（只显示这一次）。");
        }
    }

    public Task<ApiActionResult> SaveWebhookAsync(string provider, string name, string url, string? keyword, string? signingSecret, string? botToken, string? chatId, int? threadId, IReadOnlyList<string> events, bool on = true, string? id = null, IReadOnlyDictionary<string, string>? templates = null, CancellationToken ct = default)
    {
        var method = string.IsNullOrWhiteSpace(id) ? HttpMethod.Post : HttpMethod.Put;
        var path = string.IsNullOrWhiteSpace(id) ? "/api/hooks" : $"/api/hooks/{Uri.EscapeDataString(id)}";
        var dict = new Dictionary<string, object?>
        {
            ["provider"] = provider,
            ["name"] = string.IsNullOrWhiteSpace(name) ? provider : name.Trim(),
            ["events"] = events,
            ["on"] = on
        };
        if (templates is { Count: > 0 })
        {
            dict["templates"] = templates;
        }
        if (provider == "telegram")
        {
            if (!string.IsNullOrWhiteSpace(botToken)) dict["bot_token"] = botToken.Trim();
            if (!string.IsNullOrWhiteSpace(chatId)) dict["chat_id"] = chatId.Trim();
            if (threadId.HasValue) dict["thread_id"] = threadId.Value;
        }
        else
        {
            // 修改已有目标且未更换 URL 时传空字符串，由服务端保留原地址，严禁回传脱敏 target 残串
            dict["url"] = string.IsNullOrWhiteSpace(url) ? "" : url.Trim();
            if (!string.IsNullOrWhiteSpace(keyword)) dict["keyword"] = keyword.Trim();
            if (!string.IsNullOrWhiteSpace(signingSecret)) dict["signing_secret"] = signingSecret.Trim();
        }
        return SendJsonAsync(method, path, dict, "事件推送目标已保存。", ct);
    }

    public Task<ApiActionResult> DeleteWebhookAsync(string webhookId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, $"/api/hooks/{Uri.EscapeDataString(webhookId)}", null, "已删除事件推送目标。", ct);

    public Task<ApiActionResult> TestWebhookAsync(string webhookId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, $"/api/hooks/{Uri.EscapeDataString(webhookId)}/try", new { }, "已发送 Webhook 测试事件。", ct);

    public async Task<(bool Ok, string? NewSecret, string Message)> RotateWebhookSecretAsync(string webhookId, CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, $"/api/hooks/{Uri.EscapeDataString(webhookId)}/secret", new { }, ct);
        if (!ok || doc is null) return (false, null, err);
        using (doc)
        {
            var sec = GetString(doc.RootElement, "secret");
            return (true, sec, "已更换通用 Webhook 签名密钥。");
        }
    }

    public async Task<(bool Ok, string Rendered, string Message)> PreviewWebhookTemplateAsync(string provider, string eventName, string template, string? keyword = null, CancellationToken ct = default)
    {
        // Go hookPreview 使用 readJSONLimit(DisallowUnknownFields)，只接受 {event, keyword, template, json}，绝不可发 provider
        var payload = new
        {
            @event = eventName,
            keyword = keyword ?? "",
            template = template ?? "",
            json = string.Equals(provider, "generic", StringComparison.OrdinalIgnoreCase)
        };
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/hooks/preview", payload, ct);
        if (!ok || doc is null) return (false, "", err);
        using (doc)
        {
            var rendered = GetString(doc.RootElement, "text") ?? GetString(doc.RootElement, "rendered") ?? doc.RootElement.GetRawText();
            return (true, rendered, "预览渲染成功。");
        }
    }

    public async Task<IReadOnlyList<LogEntryItem>> GetLogsAsync(string? level = null, string? topic = null, string? query = null, int limit = 200, CancellationToken ct = default)
        => (await GetLogsDetailedAsync(level, topic, query, limit, ct)).Items;

    public async Task<LogQueryResultModel> GetLogsDetailedAsync(string? level = null, string? topic = null, string? query = null, int limit = 200, CancellationToken ct = default)
    {
        var qs = new List<string> { $"limit={Math.Clamp(limit, 20, 500)}" };
        if (!string.IsNullOrWhiteSpace(level)) qs.Add($"level={Uri.EscapeDataString(level)}");
        if (!string.IsNullOrWhiteSpace(topic)) qs.Add($"topic={Uri.EscapeDataString(topic)}");
        if (!string.IsNullOrWhiteSpace(query)) qs.Add($"q={Uri.EscapeDataString(query)}");
        using var doc = await GetJsonAsync($"/api/logs?{string.Join("&", qs)}", ct);
        if (doc is null) return new LogQueryResultModel(Array.Empty<LogEntryItem>(), Array.Empty<string>());
        var topics = GetStringArray(doc.RootElement, "topics");
        var list = new List<LogEntryItem>();
        if (doc.RootElement.TryGetProperty("entries", out var arr) && arr.ValueKind == JsonValueKind.Array)
        {
            foreach (var e in arr.EnumerateArray())
            {
                list.Add(ParseLogEntry(e));
            }
        }
        return new LogQueryResultModel(list, topics);
    }

    private static LogEntryItem ParseLogEntry(JsonElement e)
    {
        string? attrsSummary = null;
        if (e.TryGetProperty("attrs", out var aObj) && aObj.ValueKind == JsonValueKind.Object)
        {
            var pairs = new List<string>();
            foreach (var prop in aObj.EnumerateObject())
            {
                pairs.Add($"{prop.Name}={prop.Value}");
            }
            if (pairs.Count > 0) attrsSummary = string.Join("  ", pairs);
        }
        return new LogEntryItem(
            GetLong(e, "seq"),
            GetString(e, "time") ?? "",
            GetString(e, "level") ?? "info",
            GetString(e, "topic") ?? "",
            GetString(e, "message") ?? "",
            attrsSummary);
    }

    public async Task StreamLogsAsync(Action<LogEntryItem> onEntry, Action<string>? onStateChanged = null, CancellationToken ct = default)
    {
        var backoffMs = 1000;
        while (!ct.IsCancellationRequested)
        {
            try
            {
                onStateChanged?.Invoke("connecting");
                var (req, sentToken) = CreateRequest(HttpMethod.Get, Url("/api/logs/stream"));
                using var _req = req;
                req.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("text/event-stream"));
                using var resp = await _sseHttp.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
                CheckTokenRejection(resp, sentToken);
                if (!resp.IsSuccessStatusCode)
                {
                    if (resp.StatusCode == HttpStatusCode.Unauthorized && Volatile.Read(ref _revocationNotified) == 1)
                    {
                        onStateChanged?.Invoke("unauthorized");
                        break;
                    }
                    onStateChanged?.Invoke($"error:{(int)resp.StatusCode}");
                    await Task.Delay(backoffMs, ct);
                    backoffMs = Math.Min(backoffMs * 2, 8000);
                    continue;
                }
                backoffMs = 1000;
                onStateChanged?.Invoke("connected");
                await using var stream = await resp.Content.ReadAsStreamAsync(ct);
                using var reader = new StreamReader(stream);
                while (!ct.IsCancellationRequested)
                {
                    var line = await reader.ReadLineAsync(ct);
                    if (line is null) break;
                    if (!line.StartsWith("data:", StringComparison.Ordinal)) continue;
                    var json = line[5..].Trim();
                    if (string.IsNullOrWhiteSpace(json)) continue;
                    try
                    {
                        using var doc = JsonDocument.Parse(json);
                        onEntry(ParseLogEntry(doc.RootElement));
                    }
                    catch { }
                }
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                break;
            }
            catch
            {
                onStateChanged?.Invoke("reconnecting");
                try { await Task.Delay(backoffMs, ct); } catch { break; }
                backoffMs = Math.Min(backoffMs * 2, 8000);
            }
        }
        onStateChanged?.Invoke("stopped");
    }

    public async Task<(bool Ok, string Content, string Message)> DownloadDiagnosticsAsync(CancellationToken ct = default)
    {
        try
        {
            var (req, sentToken) = CreateRequest(HttpMethod.Get, Url("/api/diagnostics"));
            using var _req = req;
            using var resp = await _http.SendAsync(req, ct);
            CheckTokenRejection(resp, sentToken);
            var text = await resp.Content.ReadAsStringAsync(ct);
            if (!resp.IsSuccessStatusCode) return (false, "", $"获取诊断包失败：{(int)resp.StatusCode}");
            return (true, text, "已从服务端下载脱敏诊断包（JSON）。");
        }
        catch (Exception ex)
        {
            return (false, "", $"下载诊断包失败：{ex.Message}");
        }
    }

    public async Task<(bool Ok, string Json, string Message)> ExportConfigBackupAsync(ConfigExportOptionsModel? options = null, CancellationToken ct = default)
    {
        try
        {
            var path = "/api/config/export";
            if (options is not null)
            {
                var qs = $"settings={(options.Settings ? "1" : "0")}&devices={(options.Devices ? "1" : "0")}&subsonic={(options.Subsonic ? "1" : "0")}&alarms={(options.Alarms ? "1" : "0")}&credentials={(options.Credentials ? "1" : "0")}";
                path = $"{path}?{qs}";
            }
            var (req, sentToken) = CreateRequest(HttpMethod.Get, Url(path));
            using var _req = req;
            using var resp = await _http.SendAsync(req, ct);
            CheckTokenRejection(resp, sentToken);
            var text = await resp.Content.ReadAsStringAsync(ct);
            if (!resp.IsSuccessStatusCode) return (false, "", $"导出备份失败：{(int)resp.StatusCode}");
            return (true, text, "已从服务端导出配置备份 JSON。");
        }
        catch (Exception ex)
        {
            return (false, "", $"导出备份失败：{ex.Message}");
        }
    }

    public async Task<(bool Ok, ConfigImportReportModel? Report, string Message)> ImportConfigBackupAsync(
        string backupJson,
        bool dryRun,
        bool restoreCredentials = false,
        IReadOnlyDictionary<string, string>? subsonicUrlMap = null,
        CancellationToken ct = default)
    {
        try
        {
            using var backupDoc = JsonDocument.Parse(backupJson);
            var opts = new Dictionary<string, object?> { ["restore_credentials"] = restoreCredentials };
            if (subsonicUrlMap is { Count: > 0 })
            {
                opts["subsonic_url_map"] = subsonicUrlMap;
            }
            var payload = new
            {
                backup = backupDoc.RootElement,
                options = opts
            };
            var path = dryRun ? "/api/config/import?dry_run=1" : "/api/config/import";
            var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, path, payload, ct);
            if (!ok || doc is null) return (false, null, err);
            using (doc)
            {
                var r = doc.RootElement;
                Dictionary<string, string>? subUrls = null;
                List<ConfigBackupSubUrlRef>? subUrlRefs = null;
                if (r.TryGetProperty("subsonic_urls", out var suEl))
                {
                    // Go ops.go 返回数组 [{"id":"...","name":"...","url":"..."}]
                    if (suEl.ValueKind == JsonValueKind.Array)
                    {
                        subUrls = new Dictionary<string, string>(StringComparer.Ordinal);
                        subUrlRefs = new List<ConfigBackupSubUrlRef>();
                        foreach (var item in suEl.EnumerateArray())
                        {
                            if (item.ValueKind != JsonValueKind.Object) continue;
                            var sid = GetString(item, "id") ?? "";
                            var sname = GetString(item, "name") ?? sid;
                            var surl = GetString(item, "url") ?? "";
                            if (string.IsNullOrWhiteSpace(sid)) continue;
                            subUrls[sid] = surl;
                            subUrlRefs.Add(new ConfigBackupSubUrlRef(sid, sname, surl));
                        }
                    }
                    else if (suEl.ValueKind == JsonValueKind.Object)
                    {
                        subUrls = new Dictionary<string, string>(StringComparer.Ordinal);
                        subUrlRefs = new List<ConfigBackupSubUrlRef>();
                        foreach (var p in suEl.EnumerateObject())
                        {
                            if (p.Value.ValueKind == JsonValueKind.String)
                            {
                                var surl = p.Value.GetString() ?? "";
                                subUrls[p.Name] = surl;
                                subUrlRefs.Add(new ConfigBackupSubUrlRef(p.Name, p.Name, surl));
                            }
                        }
                    }
                }
                var report = new ConfigImportReportModel(
                    GetBool(r, "dry_run"),
                    GetInt(r, "applied_settings"),
                    GetStringArray(r, "applied_devices"),
                    GetStringArray(r, "skipped_devices"),
                    GetStringArray(r, "imported_alarms"),
                    GetBool(r, "has_credentials"),
                    GetStringArray(r, "credential_items"),
                    GetBool(r, "restart_recommended"),
                    GetStringArray(r, "applied_subsonic"),
                    GetStringArray(r, "pending_subsonic"),
                    GetStringArray(r, "skipped_settings"),
                    GetStringArray(r, "skipped_alarms"),
                    GetStringArray(r, "restored_creds"),
                    subUrls,
                    subUrlRefs);
                return (true, report, dryRun
                    ? $"预检通过：将导入 {report.AppliedSettings} 项设置、{report.AppliedDevices.Count} 台音箱、{report.AppliedSubsonic?.Count ?? 0} 台 Subsonic、{report.ImportedAlarms.Count} 个闹钟。"
                    : $"恢复完成：已应用 {report.AppliedSettings} 项设置、{report.AppliedDevices.Count} 台音箱。");
            }
        }
        catch (Exception ex)
        {
            return (false, null, $"解析或导入备份失败：{ex.Message}");
        }
    }

    public async Task<ApiActionResult> SaveGeneralSettingsAsync(string publicBaseUrl, int cacheLimitGb, bool autoCacheOnline, bool homeAssistantEnabled, CancellationToken ct = default)
    {
        if (!string.IsNullOrWhiteSpace(publicBaseUrl))
        {
            var rUrl = await SavePublicUrlAsync(publicBaseUrl, ct);
            if (!rUrl.Ok) return rUrl;
        }
        var limitMb = cacheLimitGb < 0 ? -1 : Math.Clamp(cacheLimitGb * 1024, 512, 102400);
        var rCache = await SaveCacheLimitMbAsync(limitMb, ct);
        if (!rCache.Ok) return rCache;
        var rSongs = await SaveCacheSongsAsync(autoCacheOnline, ct);
        if (!rSongs.Ok) return rSongs;
        return await SaveHomeAssistantEnabledAsync(homeAssistantEnabled, ct);
    }

    public Task<ApiActionResult> CheckUpdateAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/update", new { }, "已向服务器触发版本检查。", ct);

    public async Task<UpdatePollStatusModel?> PollUpdateStatusAsync(CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/update", ct);
        if (doc is null) return null;
        var r = doc.RootElement;
        string? phase = null;
        long done = 0;
        long total = 0;
        string? err = null;
        var installing = false;
        if (r.TryGetProperty("install", out var inst) && inst.ValueKind == JsonValueKind.Object)
        {
            phase = GetString(inst, "phase") ?? GetString(inst, "stage");
            done = GetLong(inst, "done");
            total = GetLong(inst, "total");
            err = GetString(inst, "error");
            installing = string.IsNullOrWhiteSpace(err);
        }
        return new UpdatePollStatusModel(
            GetString(r, "current") ?? "",
            GetString(r, "latest") ?? "",
            GetBool(r, "newer"),
            installing,
            phase,
            done,
            total,
            err,
            GetString(r, "failed"));
    }

    public Task<ApiActionResult> InstallServerUpdateAsync(CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Post, "/api/update/install", new { }, "已向服务端发起版本安装，正在下载并准备重启…", ct);

    public Task<ApiActionResult> SetEarlyUpdateChannelAsync(bool on, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/update/early", new { on }, on ? "已开启抢先更新通道。" : "已关闭抢先更新通道。", ct);

    public Task<ApiActionResult> SaveUpdateProxyAsync(string proxyUrl, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/update/proxy", new { proxy = proxyUrl.Trim() },
            string.IsNullOrWhiteSpace(proxyUrl) ? "已改为直连 GitHub 检查更新。" : $"已保存更新代理：{proxyUrl.Trim()}", ct);

    public Task<ApiActionResult> ChangeAdminPasswordAsync(string currentPassword, string newPassword, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, "/api/me/password", new { current = currentPassword, @new = newPassword }, "密码已修改，你的其他设备已退出登录。", ct);

    public async Task<FundingInfo?> GetFundingAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/about/funding", ct);
            if (doc is null) return null;
            var r = doc.RootElement;
            var partners = new List<PartnerRecord>();
            if (r.TryGetProperty("partners", out var arr) && arr.ValueKind == JsonValueKind.Array)
            {
                foreach (var p in arr.EnumerateArray())
                {
                    var avatarName = GetString(p, "avatar");
                    var avatarUrl = !string.IsNullOrWhiteSpace(avatarName)
                        ? $"{BaseUrl}/api/about/partners/avatar/{Uri.EscapeDataString(avatarName)}"
                        : null;
                    partners.Add(new PartnerRecord(
                        GetInt(p, "id"),
                        GetString(p, "name") ?? "同路人",
                        avatarUrl,
                        GetString(p, "message"),
                        GetInt(p, "amount"),
                        GetInt(p, "count", 1),
                        GetString(p, "first_at") ?? "",
                        GetString(p, "last_at") ?? ""));
                }
            }
            var goals = new List<FundingGoal>();
            if (r.TryGetProperty("goals", out var garr) && garr.ValueKind == JsonValueKind.Array)
            {
                foreach (var g in garr.EnumerateArray())
                {
                    var title = GetString(g, "title");
                    if (string.IsNullOrWhiteSpace(title)) continue;
                    goals.Add(new FundingGoal(
                        Yuan(g, "at"),
                        title,
                        GetString(g, "detail"),
                        Yuan(g, "was"),
                        GetString(g, "why")));
                }
            }
            // raised 是元（可能带角分），换成分存
            return new FundingInfo(
                (int)Math.Round(Yuan(r, "raised") * 100),
                GetInt(r, "backers", partners.Count),
                GetString(r, "updated") ?? "",
                GetString(r, "note"),
                GetString(r, "from") ?? "self",
                partners,
                goals);
        }
        catch
        {
            return null;
        }
    }

    private static double Yuan(JsonElement el, string name)
        => el.TryGetProperty(name, out var p) && p.ValueKind == JsonValueKind.Number && p.TryGetDouble(out var v) && double.IsFinite(v) && v > 0 ? v : 0;

    public async Task<byte[]?> DownloadBytesAsync(string url, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(url)) return null;
        try
        {
            var full = url.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? url : Url(url);
            var (req, sentToken) = CreateRequest(HttpMethod.Get, full);
            using var _req = req;
            using var resp = await _http.SendAsync(req, ct).ConfigureAwait(false);
            CheckTokenRejection(resp, sentToken);
            if (!resp.IsSuccessStatusCode) return null;
            return await resp.Content.ReadAsByteArrayAsync(ct).ConfigureAwait(false);
        }
        catch
        {
            return null;
        }
    }

    public bool ExperienceKnown { get; set; }
    public string ExpectedServerId { get; set; } = "";

    public sealed record PlaybackMember(long Id, string Name, string Policy, bool Disabled, bool Admin);

    public async Task<IReadOnlyList<PlaybackMember>> GetPlaybackMembersAsync(CancellationToken ct = default)
    {
        using var document = await GetJsonAsync("/api/users", ct, experience: true);
        if (document is null || !document.RootElement.TryGetProperty("users", out var users) || users.ValueKind != JsonValueKind.Array)
            throw new InvalidDataException("暂时无法读取成员");
        var members = new List<PlaybackMember>();
        foreach (var user in users.EnumerateArray())
        {
            var policy = GetString(user, "experience_policy");
            if (policy is not ("switchable" or "local_only")) throw new InvalidDataException("请先更新服务端");
            members.Add(new(GetLong(user, "id"), GetString(user, "display_name") ?? GetString(user, "username") ?? "",
                policy, GetBool(user, "disabled"), GetString(user, "role") == "admin"));
        }
        return members;
    }

    public async Task<ApiActionResult> SavePlaybackMemberAsync(long id, string policy, string login = "",
        string name = "", string password = "", CancellationToken ct = default)
    {
        if (policy is not ("switchable" or "local_only") || id < 0) return new(false, "请选择有效的播放权限");
        if (id == 0 && (login.Length is 0 or > 20 || login.Any(char.IsWhiteSpace) || name.Length > 20 || password.Length < 8))
            return new(false, "请检查用户名、显示名和初始密码");
        object data = id == 0
            ? new { username = login, display_name = name, password, experience_policy = policy }
            : new { experience_policy = policy };
        var (ok, document, error) = await SendJsonWithBodyAsync(id == 0 ? HttpMethod.Post : HttpMethod.Patch,
            id == 0 ? "/api/users" : $"/api/users/{id}", data, ct, experience: true);
        using var response = document;
        if (!ok) return new(false, error);
        if (response is null || GetString(response.RootElement, "experience_policy") != policy)
            return new(false, "暂时无法确认播放权限");
        return new(true, id == 0 ? "成员已添加" : policy == "local_only" ? "已设为仅纯听模式" : "已允许自由切换，各设备仍保持纯听模式");
    }

    public async Task<ApiActionResult> SetExperienceAsync(string mode, CancellationToken ct = default)
    {
        if (mode is not ("local_player" or "home_control")) return new(false, "请选择有效的使用模式");
        var (ok, response, error) = await SendJsonWithBodyAsync(HttpMethod.Put, "/api/client/v1/me/experience", new { mode }, ct);
        using var body = response;
        if (!ok) return new(false, error);
        if (body is null || body.RootElement.ValueKind != JsonValueKind.Object ||
            ClientPolicy.Experience(true, true, body.RootElement) is not { } current || GetString(current, "mode") != mode)
            return new(false, "暂时无法确认播放权限");
        return new(true, "使用模式已保存");
    }

    public async Task<ClientMeInfo> GetClientMeAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/client/v1/me", ct, experience: true).ConfigureAwait(false);
            if (doc is null) return ClientMeInfo.Unconfirmed;
            var root = doc.RootElement;
            if (!root.TryGetProperty("user", out var uEl) || uEl.ValueKind != JsonValueKind.Object)
                return ClientMeInfo.Unconfirmed;

            var user = new ClientUserInfo(
                GetLong(uEl, "id"),
                GetString(uEl, "username") ?? "",
                GetString(uEl, "name") ?? "身份待确认",
                GetString(uEl, "role") ?? "unknown");

            var settings = false;
            var allAlarms = false;
            var alarmDevs = new List<string>();
            var manageLists = "none";
            if (root.TryGetProperty("can", out var canEl) && canEl.ValueKind == JsonValueKind.Object)
            {
                settings = user.IsAdmin && GetBool(canEl, "settings");
                manageLists = GetString(canEl, "manage_lists") ?? manageLists;
                if (canEl.TryGetProperty("alarm_devices", out var adEl))
                {
                    if (adEl.ValueKind == JsonValueKind.String && adEl.GetString() == "*")
                    {
                        allAlarms = user.IsAdmin;
                    }
                    else if (adEl.ValueKind == JsonValueKind.Array)
                    {
                        allAlarms = false;
                        foreach (var item in adEl.EnumerateArray())
                        {
                            if (item.ValueKind == JsonValueKind.String)
                            {
                                var id = item.GetString();
                                if (!string.IsNullOrWhiteSpace(id)) alarmDevs.Add(id);
                            }
                        }
                    }
                }
            }
            var server = GetString(root, "server_id") ?? "";
            var confirmed = user.Id > 0 && user.Role is "admin" or "member" &&
                !string.IsNullOrWhiteSpace(GetString(uEl, "name")) && canEl.ValueKind == JsonValueKind.Object &&
                canEl.TryGetProperty("settings", out var flag) && flag.ValueKind is JsonValueKind.True or JsonValueKind.False &&
                (!root.TryGetProperty("experience", out _) || !string.IsNullOrWhiteSpace(server)) &&
                (server.Length == 0 || ExpectedServerId.Length == 0 || ExpectedServerId == server);
            var state = ClientPolicy.Experience(confirmed, ExperienceKnown, root);
            var mode = state is { } result ? GetString(result, "mode") : (!ExperienceKnown && !root.TryGetProperty("experience", out _) ? "legacy" : null);
            if (!confirmed || mode is null or "unconfirmed")
                return new ClientMeInfo(user, new ClientCanInfo(false, false, Array.Empty<string>(), "none"), "unconfirmed");
            ExperienceKnown |= mode != "legacy";
            if (mode == "local_player") { allAlarms = false; alarmDevs.Clear(); }
            var addresses = new ServerAddresses("", "", Array.Empty<string>());
            var netTranscode = true;
            if (root.TryGetProperty("network", out var netEl) && netEl.ValueKind == JsonValueKind.Object)
            {
                addresses = ServerAddresses.Parse(netEl);
                if (netEl.TryGetProperty("can_transcode", out var tcEl) && tcEl.ValueKind is JsonValueKind.True or JsonValueKind.False)
                    netTranscode = tcEl.GetBoolean();
            }
            return new ClientMeInfo(user, new ClientCanInfo(settings, allAlarms, alarmDevs, manageLists),
                mode, state is { } valid && GetBool(valid, "can_change_mode"), server.Length > 0 ? server : ExpectedServerId,
                addresses.Home, addresses.Away, netTranscode, addresses.AwayRemoved);
        }
        catch
        {
            return ClientMeInfo.Unconfirmed;
        }
    }

    public async Task<bool> AckNetworkSyncAsync(string awayUrl, CancellationToken ct = default)
    {
        try
        {
            var (ok, _, _) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/client/v1/network/ack",
                new { away_url = (awayUrl ?? "").Trim().TrimEnd('/') }, ct).ConfigureAwait(false);
            return ok;
        }
        catch
        {
            return false;
        }
    }

    public async Task<(bool CanSave, string Url, bool ClientOk, bool StreamOk, bool InsecureHttp, string Status, string Message)> CheckNetworkAsync(string url, CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/network/check", new { url }, ct).ConfigureAwait(false);
        if (!ok || doc is null)
        {
            return (false, url, false, false, false, "error", err ?? "检测失败");
        }
        using (doc)
        {
            var r = doc.RootElement;
            return (
                GetBool(r, "can_save"),
                GetString(r, "url") ?? url,
                GetBool(r, "client_ok"),
                GetBool(r, "stream_ok"),
                GetBool(r, "insecure_http"),
                GetString(r, "status") ?? "unreachable",
                GetString(r, "message") ?? "检测完成"
            );
        }
    }

    public async Task<ApiActionResult> SaveAwayUrlAsync(string url, bool clientOk, bool streamOk, bool verified, bool allowHttp, bool forceUnverified = false, string? verifyId = null, CancellationToken ct = default)
    {
        var (ok, doc, err) = await SendJsonWithBodyAsync(HttpMethod.Put, "/api/network/away", new
        {
            url,
            client_ok = clientOk,
            stream_ok = streamOk,
            verified,
            allow_http = allowHttp,
            force_unverified = forceUnverified,
            verify_id = verifyId ?? ""
        }, ct).ConfigureAwait(false);
        if (!ok) return new(false, string.IsNullOrWhiteSpace(err) ? "保存在外地址失败" : err);
        using (doc)
        {
            if (doc is not null)
            {
                var r = doc.RootElement;
                if (!string.IsNullOrEmpty(GetString(r, "away_in_use")))
                    return new(true, "新网址还没验证，各设备先继续用原来的。");
                if (!GetBool(r, "away_verified"))
                    return new(true, "已记下新网址（还没验证），从外网打开一次后会自动生效。");
                var resClient = GetBool(r, "away_client_ok");
                var resStream = GetBool(r, "away_stream_ok");
                if (!resClient && resStream)
                    return new(true, "已保存：这个网址只开放了取歌路径（可供外地音箱取流），手机和电脑暂不能直接连接。");
                var canTranscode = !r.TryGetProperty("can_transcode", out var can) || can.ValueKind != JsonValueKind.False;
                if (resClient && !resStream)
                    return new(true, canTranscode
                        ? "已保存：手机和电脑在外面可用，会自动切换；音箱取歌路径暂不可用。"
                        : "已保存：手机和电脑在外面可用（现在转不了码，在外放原文件）；音箱取歌路径暂不可用。");
                if (!canTranscode)
                    return new(true, "设好了，会自动切换。现在转不了码，在外也放原文件，比较费流量。");
            }
        }
        return new(true, "设好了：在家听原文件，在外最高 320k，会自动切换。");
    }

    public async Task<NetworkState?> GetNetworkStateAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/network", ct).ConfigureAwait(false);
            if (doc is null) return null;
            var r = doc.RootElement;
            var devices = new List<(string, string)>();
            if (r.TryGetProperty("devices", out var list) && list.ValueKind == JsonValueKind.Array)
                foreach (var d in list.EnumerateArray()) devices.Add((GetString(d, "name") ?? "", GetString(d, "status") ?? ""));
            return new NetworkState(GetString(r, "away_url") ?? "", GetBool(r, "away_verified"), GetString(r, "away_in_use") ?? "",
                !r.TryGetProperty("can_transcode", out var can) || can.ValueKind != JsonValueKind.False, devices);
        }
        catch when (!ct.IsCancellationRequested) { return null; }
    }

    public async Task<NetworkVerification?> StartNetworkVerifyAsync(string url, CancellationToken ct = default)
    {
        var (ok, doc, _) = await SendJsonWithBodyAsync(HttpMethod.Post, "/api/network/verify/start", new { url }, ct).ConfigureAwait(false);
        using (doc)
        {
            return ok && doc is not null && GetString(doc.RootElement, "id") is { Length: > 0 } id && GetString(doc.RootElement, "verify_url") is { Length: > 0 } link
                ? new NetworkVerification(id, link) : null;
        }
    }

    public async Task<(bool Verified, bool Expired)> PollNetworkVerifyAsync(string id, CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync($"/api/network/verify-status/{Uri.EscapeDataString(id)}", ct).ConfigureAwait(false);
            return doc is null ? (false, false) : (GetBool(doc.RootElement, "verified"), GetBool(doc.RootElement, "expired"));
        }
        catch when (!ct.IsCancellationRequested) { return (false, false); }
    }

    public async Task<ApiActionResult> DeleteAwayUrlAsync(CancellationToken ct = default)
    {
        var (ok, _, err) = await SendJsonWithBodyAsync(HttpMethod.Delete, "/api/network/away", null, ct).ConfigureAwait(false);
        return ok ? new(true, "已删除在外地址") : new(false, err ?? "删除在外地址失败");
    }

    public async Task<IReadOnlyList<UserDeviceEntry>> GetMyDevicesAsync(CancellationToken ct = default)
        => await ParseUserDevicesAsync("/api/me/devices", ct).ConfigureAwait(false);

    public async Task<ApiActionResult> KickMyDeviceAsync(string kind, string deviceId, CancellationToken ct = default)
        => await SendJsonAsync(HttpMethod.Delete, $"/api/me/devices/{Uri.EscapeDataString(kind)}/{Uri.EscapeDataString(deviceId)}", null, "已将设备踢下线", ct).ConfigureAwait(false);

    public Task<ApiActionResult> SaveAccountAsync(long userId, string login, string displayName, string? initialPassword, CancellationToken ct = default)
    {
        var username = login.Trim();
        var name = displayName.Trim();
        if (username.Length is 0 or > 20 || username.Any(char.IsWhiteSpace) || name.Length > 20)
            return Task.FromResult(new ApiActionResult(false, "用户名和显示名最多 20 个字，用户名不能留空或包含空格"));
        if (userId == 0)
        {
            if (initialPassword is not { Length: >= 8 }) return Task.FromResult(new ApiActionResult(false, "密码至少 8 位"));
            return SendJsonAsync(HttpMethod.Post, "/api/users", new { username, display_name = name, password = initialPassword }, "已添加成员", ct);
        }
        return SendJsonAsync(HttpMethod.Patch, $"/api/users/{userId}", new { username, display_name = name }, "资料已保存", ct);
    }

    public Task<ApiActionResult> SetMemberDisabledAsync(long userId, bool disabled, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Patch, $"/api/users/{userId}", new { disabled }, disabled ? "已停用，设备已退出登录" : "已启用", ct);

    public Task<ApiActionResult> ResetMemberPasswordAsync(long userId, string password, CancellationToken ct = default)
        => password.Length < 8 ? Task.FromResult(new ApiActionResult(false, "密码至少 8 位")) :
            SendJsonAsync(HttpMethod.Put, $"/api/users/{userId}/password", new { password }, "密码已重设，旧设备已退出登录", ct);

    public Task<ApiActionResult> DeleteMemberAsync(long userId, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Delete, $"/api/users/{userId}", null, "已删除成员", ct);

    public Task<ApiActionResult> SetMemberAlarmsAsync(long userId, IEnumerable<string> ids, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, $"/api/users/{userId}/alarm-devices",
            new { device_ids = ids.Distinct().ToArray() }, "闹钟权限已更新", ct);

    public Task<ApiActionResult> SetListManagersAsync(string id, IEnumerable<long> userIds, CancellationToken ct = default)
        => SendJsonAsync(HttpMethod.Put, $"/api/lists/{Uri.EscapeDataString(id)}/managers",
            new { user_ids = userIds.Distinct().ToArray() }, "歌单权限已更新", ct);

    public async Task<IReadOnlyList<(string Id, string Name)>> GetAssignablePlaylistsAsync(CancellationToken ct = default)
    {
        using var doc = await GetJsonAsync("/api/library/playlists?source=all", ct);
        if (doc == null || !doc.RootElement.TryGetProperty("playlists", out var items) || items.ValueKind != JsonValueKind.Array)
            throw new InvalidOperationException("无法读取歌单");
        return items.EnumerateArray().Where(row => !GetBool(row, "read_only"))
            .Select(row => (Id: GetString(row, "guid") ?? "", Name: GetString(row, "name") ?? ""))
            .Where(item => item.Id.Length > 0).ToList();
    }

    public async Task<IReadOnlyList<UserAccountSummary>> GetUsersAsync(CancellationToken ct = default)
    {
        try
        {
            using var doc = await GetJsonAsync("/api/users", ct).ConfigureAwait(false);
            if (doc is null || !doc.RootElement.TryGetProperty("users", out var arr) || arr.ValueKind != JsonValueKind.Array)
                return Array.Empty<UserAccountSummary>();
            var list = new List<UserAccountSummary>();
            foreach (var u in arr.EnumerateArray())
            {
                list.Add(new UserAccountSummary(
                    GetLong(u, "id"),
                    GetString(u, "username") ?? "",
                    GetString(u, "display_name") ?? "",
                    GetString(u, "role") ?? "member",
                    GetBool(u, "disabled"),
                    GetInt(u, "device_count"),
                    GetStringArray(u, "list_ids"),
                    GetStringArray(u, "alarm_devices")));
            }
            return list;
        }
        catch
        {
            return Array.Empty<UserAccountSummary>();
        }
    }

    public async Task<IReadOnlyList<UserDeviceEntry>> GetUserDevicesAsync(long userId, CancellationToken ct = default)
        => await ParseUserDevicesAsync($"/api/users/{userId}/devices", ct).ConfigureAwait(false);

    public async Task<ApiActionResult> KickUserDeviceAsync(long userId, string kind, string deviceId, CancellationToken ct = default)
        => await SendJsonAsync(HttpMethod.Delete, $"/api/users/{userId}/devices/{Uri.EscapeDataString(kind)}/{Uri.EscapeDataString(deviceId)}", null, "已将设备踢下线", ct).ConfigureAwait(false);

    private async Task<IReadOnlyList<UserDeviceEntry>> ParseUserDevicesAsync(string path, CancellationToken ct)
    {
        try
        {
            using var doc = await GetJsonAsync(path, ct).ConfigureAwait(false);
            if (doc is null || !doc.RootElement.TryGetProperty("devices", out var arr) || arr.ValueKind != JsonValueKind.Array)
                return Array.Empty<UserDeviceEntry>();
            var list = new List<UserDeviceEntry>();
            foreach (var d in arr.EnumerateArray())
            {
                list.Add(new UserDeviceEntry(
                    GetString(d, "kind") ?? "client",
                    GetString(d, "id") ?? "",
                    GetString(d, "name") ?? "设备",
                    GetString(d, "platform") ?? "",
                    GetString(d, "last_seen_at") ?? "",
                    GetString(d, "created_at") ?? "",
                    GetBool(d, "current")));
            }
            return list;
        }
        catch
        {
            return Array.Empty<UserDeviceEntry>();
        }
    }

    public IReadOnlyList<VoiceCommandGuide> GetVoiceCommandGuides() => _guideProvider.GetVoiceCommandGuides();

    private static string? GetString(JsonElement el, string name)
        => el.TryGetProperty(name, out var p) && p.ValueKind == JsonValueKind.String ? p.GetString() : null;

    private static bool GetBool(JsonElement el, string name)
        => el.TryGetProperty(name, out var p) && (p.ValueKind == JsonValueKind.True || p.ValueKind == JsonValueKind.False) && p.GetBoolean();

    private static int GetInt(JsonElement el, string name, int fallback = 0)
        => el.TryGetProperty(name, out var p) && p.TryGetInt32(out var v) ? v : fallback;

    private static long GetLong(JsonElement el, string name, long fallback = 0)
        => el.TryGetProperty(name, out var p) && p.TryGetInt64(out var v) ? v : fallback;

    private static IReadOnlyList<string> GetStringArray(JsonElement el, string name)
    {
        if (!el.TryGetProperty(name, out var arr) || arr.ValueKind != JsonValueKind.Array) return Array.Empty<string>();
        var list = new List<string>();
        foreach (var item in arr.EnumerateArray())
        {
            if (item.ValueKind == JsonValueKind.String) list.Add(item.GetString() ?? "");
        }
        return list;
    }

    public void Dispose()
    {
        StopLiveStream();
        _http.Dispose();
        _sseHttp.Dispose();
    }
}
