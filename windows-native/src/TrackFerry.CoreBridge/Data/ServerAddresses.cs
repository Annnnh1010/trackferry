using System.Text.Json;
using TrackFerry.CoreBridge.Models;

namespace TrackFerry.CoreBridge.Data;

/// <summary>服务端下发的在家、在外地址，以及管理员删除过的在外地址。</summary>
public sealed record ServerAddresses(string Home, string Away, IReadOnlyList<string> AwayRemoved)
{
    internal static ServerAddresses Parse(JsonElement network)
    {
        string Text(string name) =>
            network.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String ? Clean(value.GetString()) : "";
        var removed = network.TryGetProperty("away_removed", out var list) && list.ValueKind == JsonValueKind.Array
            ? list.EnumerateArray().Where(i => i.ValueKind == JsonValueKind.String).Select(i => Clean(i.GetString())).Where(u => u.Length > 0).ToArray()
            : Array.Empty<string>();
        return new ServerAddresses(Text("home_url"), Text("away_url"), removed);
    }

    /// <summary>
    /// 本机该存成什么。服务端没有在外地址时保留用户自己填的，只有管理员删掉的那个才清；
    /// 在家地址已有时不在这里换，要先确认新的连得上。
    /// </summary>
    public ServerEndpointConfig MergeInto(ServerEndpointConfig saved)
    {
        var mine = Clean(saved.WanUrl);
        var kept = AwayRemoved.Contains(mine, StringComparer.OrdinalIgnoreCase) ? "" : saved.WanUrl;
        return saved with
        {
            LanUrl = string.IsNullOrWhiteSpace(saved.LanUrl) ? Home : saved.LanUrl,
            WanUrl = Away.Length > 0 ? Away : kept,
        };
    }

    public static string Clean(string? url) => (url ?? "").Trim().TrimEnd('/');
}

/// <summary>设置页「在外面也想听？」用到的服务端状态。</summary>
public sealed record NetworkState(string AwayUrl, bool AwayVerified, string AwayInUse, bool CanTranscode, IReadOnlyList<(string Name, string Status)> Devices);

/// <summary>一次手机流量验证：二维码打开的网址，和查询结果用的编号。</summary>
public sealed record NetworkVerification(string Id, string Url);
