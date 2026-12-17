using System.Text.Json;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Data;

/// <summary>
/// 探活结果。
/// </summary>
public sealed record PingProbeResult(
    bool Reachable,
    string? ServerId,
    string? Version,
    int LatencyMs,
    int MinClientProtocol = 1
);

/// <summary>
/// 探活委托（便于单元测试注入本地模拟探针，严禁测试访问外部真实网络）。
/// </summary>
public delegate Task<PingProbeResult> EndpointPingDelegate(string baseUrl, TimeSpan timeout, CancellationToken ct);

/// <summary>
/// 内外网双地址 400ms 选路管理器（规划 §3.2）。
/// - 启动或切网时优先以 400ms 短超时探测局域网明文 HTTP `/api/client/v1/ping`
/// - 校验返回的 `server_id` 与已绑定服务器一致，防止连错局域网中其他实例（串服）
/// - 局域网可达自动切回原音无损，公网 HTTPS 自动联动至公网音质档位（可手动覆盖）
/// - 切网不打断正在播放的缓冲曲目，从下一首或 Range 续传生效
/// </summary>
public sealed class NetworkRouteManager
{
    public static readonly TimeSpan DefaultLanProbeTimeout = TimeSpan.FromMilliseconds(400);
    public static readonly TimeSpan DefaultWanProbeTimeout = TimeSpan.FromMilliseconds(1800);

    private readonly EndpointPingDelegate _pingProbe;
    private ServerEndpointConfig? _config;

    public NetworkRouteKind CurrentRoute { get; private set; } = NetworkRouteKind.SandboxOffline;
    public string ActiveBaseUrl { get; private set; } = string.Empty;
    public int LastLatencyMs { get; private set; }
    public int MinClientProtocol { get; private set; } = 1;
    public string StatusSummary { get; private set; } = "免登录演示模式";
    public bool IsWeakNetworkSimulated { get; set; }

    public event EventHandler<NetworkRouteKind>? RouteChanged;

    public NetworkRouteManager(EndpointPingDelegate? customProbe = null)
    {
        _pingProbe = customProbe ?? DefaultHttpPingAsync;
    }

    public ServerEndpointConfig? CurrentConfig => _config;

    public void Configure(ServerEndpointConfig config)
    {
        _config = config;
    }

    public void EnterSandboxOfflineMode()
    {
        CurrentRoute = NetworkRouteKind.SandboxOffline;
        ActiveBaseUrl = string.Empty;
        LastLatencyMs = 0;
        MinClientProtocol = 1;
        StatusSummary = "免登录演示模式 (离线同源)";
        RouteChanged?.Invoke(this, CurrentRoute);
    }

    /// <summary>这个地址现在连得上，而且就是同一台服务端。</summary>
    public async Task<bool> ReachesAsync(string url, string serverId, CancellationToken ct = default)
    {
        var result = await SafeProbeAsync(url, DefaultWanProbeTimeout, ct).ConfigureAwait(false);
        return result.Reachable && ClientPolicy.MatchesServer(serverId, result.ServerId);
    }

    /// <summary>
    /// 执行内外网双地址选路。
    /// </summary>
    public async Task<NetworkRouteKind> EvaluateRouteAsync(bool forceWan = false, CancellationToken ct = default)
    {
        var config = _config;
        if (config is null)
        {
            EnterSandboxOfflineMode();
            return CurrentRoute;
        }

        var plan = ClientPolicy.Route(!string.IsNullOrWhiteSpace(config.LanUrl), !string.IsNullOrWhiteSpace(config.WanUrl), forceWan);
        if (plan.Lan && config.LanUrl is { } lan)
        {
            var lanResult = await SafeProbeAsync(lan, DefaultLanProbeTimeout, ct).ConfigureAwait(false);
            if (!ReferenceEquals(_config, config)) return CurrentRoute;
            if (lanResult.Reachable && ClientPolicy.MatchesServer(config.ServerId, lanResult.ServerId))
            {
                MinClientProtocol = lanResult.MinClientProtocol;
                SetRoute(NetworkRouteKind.LanDirect, lan, lanResult.LatencyMs,
                    $"在家 · {lanResult.LatencyMs}ms");
                return CurrentRoute;
            }
        }

        if (plan.Wan && config.WanUrl is { } wan)
        {
            var wanResult = await SafeProbeAsync(wan, DefaultWanProbeTimeout, ct).ConfigureAwait(false);
            if (!ReferenceEquals(_config, config)) return CurrentRoute;
            if (wanResult.Reachable && ClientPolicy.MatchesServer(config.ServerId, wanResult.ServerId))
            {
                MinClientProtocol = wanResult.MinClientProtocol;
                SetRoute(NetworkRouteKind.WanHttps, wan, wanResult.LatencyMs,
                    $"在外 · {wanResult.LatencyMs}ms");
                return CurrentRoute;
            }
        }

        SetRoute(NetworkRouteKind.Disconnected, string.Empty, 0, "服务器暂不可达");
        return CurrentRoute;
    }

    /// <summary>
    /// 根据当前链路、手动覆盖与弱网模拟状态解析最终生效音质档位。
    /// </summary>
    public AudioQuality ResolveEffectiveQuality(AudioQuality? requestOverride = null)
    {
        var route = CurrentRoute switch
        {
            NetworkRouteKind.LanDirect => "lan",
            NetworkRouteKind.WanHttps => "wan",
            NetworkRouteKind.SandboxOffline => "sandbox",
            _ => "offline",
        };
        if (ClientPolicy.Quality(IsWeakNetworkSimulated, QualityKey(requestOverride), QualityKey(_config?.ManualQualityOverride),
            route, QualityKey(_config?.LanQuality ?? AudioQuality.Original)!,
            QualityKey(_config?.WanQuality ?? AudioQuality.High320)!) is { } quality)
            return quality switch
            {
                "original" => AudioQuality.Original,
                "320" => AudioQuality.High320,
                "128" => AudioQuality.Low128,
                _ => AudioQuality.Standard192,
            };
        if (IsWeakNetworkSimulated)
        {
            return AudioQuality.Low128;
        }

        if (requestOverride.HasValue)
        {
            return requestOverride.Value;
        }

        if (_config?.ManualQualityOverride is { } manual)
        {
            return manual;
        }

        return CurrentRoute switch
        {
            NetworkRouteKind.LanDirect => _config?.LanQuality ?? AudioQuality.Original,
            NetworkRouteKind.WanHttps => _config?.WanQuality ?? AudioQuality.High320,
            NetworkRouteKind.SandboxOffline => AudioQuality.Original,
            _ => AudioQuality.High320,
        };
    }

    private static string? QualityKey(AudioQuality? quality) => quality switch
    {
        AudioQuality.Original => "original",
        AudioQuality.High320 => "320",
        AudioQuality.Standard192 => "192",
        AudioQuality.Low128 => "128",
        _ => null,
    };

    private void SetRoute(NetworkRouteKind route, string baseUrl, int latencyMs, string summary)
    {
        var changed = CurrentRoute != route || ActiveBaseUrl != baseUrl;
        CurrentRoute = route;
        ActiveBaseUrl = baseUrl;
        LastLatencyMs = latencyMs;
        StatusSummary = summary;
        if (changed)
        {
            RouteChanged?.Invoke(this, route);
        }
    }

    private async Task<PingProbeResult> SafeProbeAsync(string url, TimeSpan timeout, CancellationToken ct)
    {
        try
        {
            using var linked = CancellationTokenSource.CreateLinkedTokenSource(ct);
            linked.CancelAfter(timeout);
            return await _pingProbe(url, timeout, linked.Token).ConfigureAwait(false);
        }
        catch
        {
            return new PingProbeResult(false, null, null, 0);
        }
    }

    private static async Task<PingProbeResult> DefaultHttpPingAsync(string baseUrl, TimeSpan timeout, CancellationToken ct)
    {
        using var client = new HttpClient { Timeout = timeout };
        var sw = System.Diagnostics.Stopwatch.StartNew();
        var pingUrl = $"{baseUrl.TrimEnd('/')}/api/client/v1/ping";
        using var resp = await client.GetAsync(pingUrl, ct).ConfigureAwait(false);
        sw.Stop();

        if (!resp.IsSuccessStatusCode)
        {
            return new PingProbeResult(false, null, null, (int)sw.ElapsedMilliseconds);
        }

        var json = await resp.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        using var doc = JsonDocument.Parse(json);
        var root = doc.RootElement;
        var serverId = root.TryGetProperty("server_id", out var idEl) ? idEl.GetString() : null;
        var version = root.TryGetProperty("version", out var verEl) ? verEl.GetString() : null;
        var minimum = root.TryGetProperty("min_client_protocol", out var minEl) && minEl.TryGetInt32(out var protocol) ? protocol : 1;
        return new PingProbeResult(true, serverId, version, (int)sw.ElapsedMilliseconds, minimum);
    }
}
