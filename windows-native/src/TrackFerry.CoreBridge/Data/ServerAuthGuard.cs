using System.Net;
using System.Net.Http.Headers;

namespace TrackFerry.CoreBridge.Data;

/// <summary>
/// 统一服务器同源鉴权与设备令牌失效判定，与安卓 ServerGate.kt 保持一致：
/// - 严禁将 Bearer 令牌写入 HttpClient.DefaultRequestHeaders，仅对当前绑定服务器的同源请求逐条附带；
/// - 只有 401 且带 WWW-Authenticate: Bearer realm="trackferry..."，且本次请求确实向当前服务器附带了当前令牌时，
///   才判定为设备被移除/令牌失效（避免把登录密码输错的 401 误判为令牌吊销）。
/// </summary>
public static class ServerAuthGuard
{
    public static Uri? TryParseOrigin(string? url)
    {
        if (string.IsNullOrWhiteSpace(url)) return null;
        return Uri.TryCreate(url.Trim(), UriKind.Absolute, out var uri) &&
               (uri.Scheme.Equals("http", StringComparison.OrdinalIgnoreCase) ||
                uri.Scheme.Equals("https", StringComparison.OrdinalIgnoreCase))
            ? uri
            : null;
    }

    public static bool IsSameOrigin(Uri? target, Uri? serverOrigin)
    {
        if (target is null || serverOrigin is null) return false;
        return target.Scheme.Equals(serverOrigin.Scheme, StringComparison.OrdinalIgnoreCase) &&
               target.Host.Equals(serverOrigin.Host, StringComparison.OrdinalIgnoreCase) &&
               target.Port == serverOrigin.Port;
    }

    public static bool IsSameOriginOfAny(Uri? target, IReadOnlyList<Uri> allowedOrigins)
    {
        if (target is null || allowedOrigins.Count == 0) return false;
        for (var i = 0; i < allowedOrigins.Count; i++)
        {
            if (IsSameOrigin(target, allowedOrigins[i])) return true;
        }
        return false;
    }

    /// <summary>
    /// 若目标 URL 与允许的服务器 Origin 匹配且存在有效令牌，则仅在当前请求上附带 Bearer 令牌并返回该令牌；
    /// 否则不附带并返回 null，彻底防止令牌泄露给第三方外链封面或重定向主机。
    /// </summary>
    public static string? AttachBearerIfSameOrigin(
        HttpRequestMessage req,
        string? currentToken,
        IReadOnlyList<Uri> allowedOrigins)
    {
        var trimmed = currentToken?.Trim();
        if (string.IsNullOrEmpty(trimmed) || req.RequestUri is null) return null;
        if (!IsSameOriginOfAny(req.RequestUri, allowedOrigins)) return null;
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", trimmed);
        return trimmed;
    }

    public static string? AttachBearerIfSameOrigin(
        HttpRequestMessage req,
        string? currentToken,
        Uri? serverOrigin)
    {
        var trimmed = currentToken?.Trim();
        if (string.IsNullOrEmpty(trimmed) || req.RequestUri is null || serverOrigin is null) return null;
        if (!IsSameOrigin(req.RequestUri, serverOrigin)) return null;
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", trimmed);
        return trimmed;
    }

    /// <summary>
    /// 判断响应是否明确表示当前设备令牌已被服务端吊销或移除。
    /// </summary>
    public static bool IsTokenRejection(
        HttpResponseMessage resp,
        string? sentToken,
        string? currentToken,
        IReadOnlyList<Uri> allowedOrigins)
    {
        if (resp.StatusCode != HttpStatusCode.Unauthorized) return false;
        var sent = sentToken?.Trim();
        var current = currentToken?.Trim();
        if (string.IsNullOrEmpty(sent) || string.IsNullOrEmpty(current)) return false;
        if (!string.Equals(sent, current, StringComparison.Ordinal)) return false;

        var reqUri = resp.RequestMessage?.RequestUri;
        if (reqUri is not null && allowedOrigins.Count > 0 && !IsSameOriginOfAny(reqUri, allowedOrigins))
        {
            return false;
        }

        return HasTrackFerryBearerChallenge(resp.Headers.WwwAuthenticate);
    }

    public static bool HasTrackFerryBearerChallenge(HttpHeaderValueCollection<AuthenticationHeaderValue> challenges)
    {
        if (challenges is null || challenges.Count == 0) return false;
        foreach (var header in challenges)
        {
            if (!string.Equals(header.Scheme, "Bearer", StringComparison.OrdinalIgnoreCase)) continue;
            var param = header.Parameter ?? string.Empty;
            if (param.Contains("realm=\"trackferry", StringComparison.OrdinalIgnoreCase) ||
                param.Contains("realm=trackferry", StringComparison.OrdinalIgnoreCase))
            {
                return true;
            }
        }
        return false;
    }
}
