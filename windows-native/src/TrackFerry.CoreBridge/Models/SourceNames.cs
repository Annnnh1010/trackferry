using System.Collections.Concurrent;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Models;

/// <summary>找歌去向、上游来源分类和 Subsonic 服务器角标缓存，和网页 route.ts / 安卓 SourceCatalog 一致。</summary>
public static class SourceNames
{
    private static readonly ConcurrentDictionary<string, string> Labels = new(StringComparer.OrdinalIgnoreCase);
    private static readonly ConcurrentDictionary<string, string> Brands = new(StringComparer.OrdinalIgnoreCase);
    private static readonly ConcurrentDictionary<string, string> Badges = new(StringComparer.OrdinalIgnoreCase);

    private static readonly Dictionary<string, string> OriginLabels = new(StringComparer.OrdinalIgnoreCase)
    {
        ["qq"] = "QQ 音乐",
        ["qishui"] = "汽水音乐",
        ["netease"] = "网易云",
        ["kuwo"] = "酷我",
        ["kugou"] = "酷狗",
        ["migu"] = "咪咕",
        ["bili"] = "哔哩哔哩",
        ["ytm"] = "YouTube Music",
        ["apple"] = "Apple Music",
        ["deezer"] = "Deezer",
        ["qianqian"] = "千千音乐",
        ["xiami"] = "虾米",
    };

    public static event EventHandler? CatalogChanged;

    public static bool IsServer(string? source) =>
        !string.IsNullOrWhiteSpace(source) &&
        source.Trim().StartsWith("subsonic-", StringComparison.OrdinalIgnoreCase);

    public static string? ResolveOrigin(string? origin)
    {
        if (string.IsNullOrWhiteSpace(origin)) return null;
        var k = origin.Trim().ToLowerInvariant();
        if (OriginLabels.ContainsKey(k)) return k;
        return ClientPolicy.IsOrigin(k) ? k : null;
    }

    public static void LearnSource(string? source, string? label, string? brand, string? badge)
    {
        if (string.IsNullOrWhiteSpace(source)) return;
        var key = source.Trim().ToLowerInvariant();
        var changed = false;
        if (!string.IsNullOrWhiteSpace(label))
        {
            var v = label.Trim();
            if (!Labels.TryGetValue(key, out var old) || old != v) { Labels[key] = v; changed = true; }
        }
        if (!string.IsNullOrWhiteSpace(brand))
        {
            var v = brand.Trim().ToLowerInvariant();
            if (!Brands.TryGetValue(key, out var old) || old != v) { Brands[key] = v; changed = true; }
        }
        if (badge is not null)
        {
            var v = badge.Trim();
            if (v.Length == 0)
            {
                if (Badges.TryRemove(key, out _)) changed = true;
            }
            else if (!Badges.TryGetValue(key, out var old) || old != v)
            {
                Badges[key] = v;
                changed = true;
            }
        }
        if (changed) CatalogChanged?.Invoke(null, EventArgs.Empty);
    }

    public static void Clear()
    {
        if (Labels.IsEmpty && Brands.IsEmpty && Badges.IsEmpty) return;
        Labels.Clear();
        Brands.Clear();
        Badges.Clear();
        CatalogChanged?.Invoke(null, EventArgs.Empty);
    }

    public static void LearnServers(IEnumerable<SubsonicServerItem> servers)
    {
        var kept = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var changed = false;
        foreach (var s in servers)
        {
            var key = (string.IsNullOrWhiteSpace(s.Source) ? s.Id : s.Source).Trim().ToLowerInvariant();
            if (key.Length == 0) continue;
            kept.Add(key);
            if (!string.IsNullOrWhiteSpace(s.Name) && (!Labels.TryGetValue(key, out var ol) || ol != s.Name.Trim()))
            {
                Labels[key] = s.Name.Trim();
                changed = true;
            }
            if (!string.IsNullOrWhiteSpace(s.Type))
            {
                var b = s.Type.Trim().ToLowerInvariant();
                if (!Brands.TryGetValue(key, out var ob) || ob != b) { Brands[key] = b; changed = true; }
            }
            var badge = (s.BadgeDataUrl ?? "").Trim();
            if (badge.Length == 0)
            {
                if (Badges.TryRemove(key, out _)) changed = true;
            }
            else if (!Badges.TryGetValue(key, out var oldBadge) || oldBadge != badge)
            {
                Badges[key] = badge;
                changed = true;
            }
        }
        foreach (var k in Labels.Keys.Where(k => IsServer(k) && !kept.Contains(k)).ToArray())
        {
            Labels.TryRemove(k, out _);
            Brands.TryRemove(k, out _);
            Badges.TryRemove(k, out _);
            changed = true;
        }
        if (changed) CatalogChanged?.Invoke(null, EventArgs.Empty);
    }

    public static string? BrandOf(string? source) =>
        string.IsNullOrWhiteSpace(source) ? null : (Brands.TryGetValue(source.Trim(), out var b) ? b : null);

    public static string? BadgeOf(string? source) =>
        string.IsNullOrWhiteSpace(source) ? null : (Badges.TryGetValue(source.Trim(), out var b) ? b : null);

    public static string? LabelOf(string? source) =>
        string.IsNullOrWhiteSpace(source) ? null : (Labels.TryGetValue(source.Trim(), out var l) ? l : null);

    public static string Of(string? source)
    {
        if (string.IsNullOrWhiteSpace(source)) return "—";
        var trimmed = source.Trim();
        var customLabel = LabelOf(trimmed);
        if (!string.IsNullOrWhiteSpace(customLabel)) return customLabel;
        return ClientPolicy.SourceName(trimmed, ClientPolicy.IsOrigin(trimmed) ? trimmed : null, null);
    }

    public static string DisplayName(string? source, string? origin = null)
    {
        var up = ResolveOrigin(origin);
        if (up is not null && OriginLabels.TryGetValue(up, out var upLabel)) return upLabel;
        if (string.IsNullOrWhiteSpace(source)) return "";
        var trimmed = source.Trim();
        var lower = trimmed.ToLowerInvariant();
        if (OriginLabels.TryGetValue(lower, out var directOrigin)) return directOrigin;
        var customLabel = LabelOf(trimmed);
        if (!string.IsNullOrWhiteSpace(customLabel)) return customLabel;
        return ClientPolicy.SourceName(trimmed, null, null);
    }

    public static string Tooltip(string? source, string? origin = null)
    {
        var up = ResolveOrigin(origin);
        if (up is not null && OriginLabels.TryGetValue(up, out var upLabel) && IsServer(source))
        {
            return $"{upLabel}（经 {Of(source)}）";
        }
        var name = DisplayName(source, origin);
        return string.IsNullOrWhiteSpace(name) ? "" : $"来源：{name}";
    }

    public static string State(string? state) => state switch
    {
        "hit" => "找到了",
        "miss" => "没找到",
        "skipped" => "跳过",
        "disabled" => "没开",
        "error" => "出错",
        "timeout" => "超时",
        "restricted" => "需要会员",
        "open" => "暂时停用",
        "asking" => "正在查找",
        "arrived" => "已命中",
        "done" => "已完成",
        _ => "等待结果",
    };

    public static string Outcome(string? outcome, bool done) => outcome switch
    {
        "running" => "正在接管",
        "confirmed" => "已确认播放",
        "fetched" => "音箱已取流，待确认播放",
        "dispatched" => "已下发，待确认",
        "failed" => "播放失败",
        "cancelled" => "已被新指令取代",
        _ => done ? "已完成" : "进行中",
    };
}
