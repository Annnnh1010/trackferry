namespace TrackFerry.CoreBridge.Models;

/// <summary>
/// 播放循环与随机模式。
/// </summary>
public enum PlaybackMode
{
    Sequential = 0,
    Shuffle = 1,
    RepeatOne = 2,
    RepeatAll = 3,
}

/// <summary>
/// 音频流品质档位。
/// </summary>
public enum AudioQuality
{
    Original,
    High320,
    Standard192,
    Low128,
}

/// <summary>
/// 网络选路类型。
/// </summary>
public enum NetworkRouteKind
{
    LanDirect,
    WanHttps,
    SandboxOffline,
    Disconnected,
}

/// <summary>
/// WASAPI 输出模式。
/// </summary>
public enum WasapiOutputMode
{
    Shared,
    ExclusiveBitPerfect,
}

/// <summary>
/// ReplayGain 增益模式。
/// </summary>
public enum ReplayGainMode
{
    Off,
    Track,
    Album,
}

/// <summary>
/// 输出目标类型（本机、小爱音箱、电视端统一抽象）。
/// </summary>
public enum OutputTargetKind
{
    LocalDesktop,
    XiaoAiSpeaker,
    AndroidTv,
    DlnaRenderer,
}

/// <summary>
/// 播放输出目标（规划 §4：本机与远程设备统一抽象）。
/// </summary>
public sealed record OutputTarget(
    string Id,
    string Name,
    OutputTargetKind Kind,
    string ModelLabel,
    bool IsOnline,
    bool SupportsLossless,
    string? CurrentTrackTitle = null
);

/// <summary>
/// 单首曲目完整元数据。
/// </summary>
public sealed record TrackItem(
    string Id,
    string Title,
    string ArtistId,
    string ArtistName,
    string AlbumId,
    string AlbumTitle,
    TimeSpan Duration,
    string Format,
    int SampleRateHz,
    int BitDepth,
    int BitrateKbps,
    string? CoverUri,
    uint PrimaryColorRgb,
    uint SecondaryColorRgb,
    bool IsFavorite,
    bool IsCachedOffline,
    bool IsInstrumental,
    string SourceTag,
    string PinyinInitials,
    int TrackNumber = 1,
    int Year = 2025,
    double ReplayGainDb = 0.0,
    string MediaRevision = "",
    bool IsMissing = false,
    string EntryRef = "",
    string SourceKey = "",
    string Origin = ""
)
{
    /// <summary>
    /// 用于渲染来源图标的标准音源键（优先 SourceKey；否则从在线 ID 前缀推导；纯数字曲库 ID 为 library）。
    /// </summary>
    public string EffectiveSourceKey
    {
        get
        {
            if (IsMissing) return "";
            if (!string.IsNullOrWhiteSpace(SourceKey)) return SourceKey.Trim().ToLowerInvariant();
            if (long.TryParse(Id, out var numId) && numId > 0) return "library";
            var raw = Id.StartsWith("online:", StringComparison.OrdinalIgnoreCase) ? Id[7..] : Id;
            var colon = raw.IndexOf(':');
            if (colon > 0)
            {
                var prefix = raw[..colon].Trim().ToLowerInvariant();
                if (prefix.Length > 0 && prefix != "name" && prefix != "missing") return prefix;
            }
            return IsOnlineSource ? SourceTag.Trim().ToLowerInvariant() : "library";
        }
    }
    /// <summary>
    /// 格式化后的发烧音频规格标签，如 "FLAC · 96kHz/24bit"。
    /// </summary>
    public string QualityBadge => IsMissing ? "暂不可播" : string.IsNullOrWhiteSpace(Format) ? "音质未知" :
        SampleRateHz > 0 ? $"{Format.ToUpperInvariant()} {SampleRateHz / 1000.0:0.#}k" : Format.ToUpperInvariant();

    public string AudioSpecLabel => IsMissing ? "暂不可播" :
        BitDepth > 0 && SampleRateHz > 0 && Format.Length > 0
            ? $"{Format.ToUpperInvariant()} · {SampleRateHz / 1000.0:0.#}kHz/{BitDepth}bit"
            : BitrateKbps > 0 ? $"{QualityBadge} · {BitrateKbps}kbps" : QualityBadge;

    /// <summary>
    /// 格式化时长文本 "mm:ss"。
    /// </summary>
    public string DurationLabel => Duration > TimeSpan.Zero ? FormatTime(Duration) : "—";

    /// <summary>
    /// 判断是否为在线曲目（覆盖英文平台键、中文来源标签、online: 前缀及非数字在线 Key）。
    /// </summary>
    public bool IsOnlineSource =>
        SourceTag.Contains("在线", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("online", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("网易", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("netease", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("酷", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("kuwo", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("kugou", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("qq", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("咪咕", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("migu", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("bili", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("qishui", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("ytm", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("deezer", StringComparison.OrdinalIgnoreCase)
        || SourceTag.Contains("qianqian", StringComparison.OrdinalIgnoreCase)
        || Id.StartsWith("online:", StringComparison.OrdinalIgnoreCase)
        || (!long.TryParse(Id, out _) && !Id.StartsWith("trk-", StringComparison.OrdinalIgnoreCase));

    public static string FormatTime(TimeSpan ts)
    {
        if (ts < TimeSpan.Zero) ts = TimeSpan.Zero;
        return ts.TotalHours >= 1
            ? $"{(int)ts.TotalHours}:{ts.Minutes:D2}:{ts.Seconds:D2}"
            : $"{(int)ts.TotalMinutes:D2}:{ts.Seconds:D2}";
    }
}

/// <summary>
/// 专辑实体。
/// </summary>
public sealed record AlbumItem(
    string Id,
    string Title,
    string ArtistId,
    string ArtistName,
    int Year,
    string Genre,
    string Description,
    string? CoverUri,
    uint PrimaryColorRgb,
    uint SecondaryColorRgb,
    IReadOnlyList<string> TrackIds
);

/// <summary>
/// 歌手实体。
/// </summary>
public sealed record ArtistItem(
    string Id,
    string Name,
    string Bio,
    string? AvatarUri,
    uint AccentColorRgb,
    IReadOnlyList<string> AlbumIds,
    IReadOnlyList<string> TopTrackIds
);

/// <summary>
/// 歌单实体（含跨端播放进度记忆）。
/// </summary>
public sealed record PlaylistItem(
    string Id,
    string Name,
    string Description,
    string? CoverUri,
    uint AccentColorRgb,
    IReadOnlyList<string> TrackIds,
    string? LastPlayedTrackId = null,
    TimeSpan LastPlayedPosition = default,
    DateTimeOffset? LastPlayedAt = null,
    int TrackCount = -1,
    string SourceKind = "local",
    bool IsReadOnly = false,
    bool CanManage = true,
    string ManagersLabel = "",
    int LastPlayedIndex = -1
)
{
    public int DisplayTrackCount => TrackCount >= 0 ? TrackCount : TrackIds.Count;
}

/// <summary>
/// 榜单条目。
/// </summary>
public sealed record ChartEntry(
    int Rank,
    int RankDelta,
    TrackItem Track,
    string HighlightBadge
);

/// <summary>
/// 榜单实体。
/// </summary>
public sealed record ChartItem(
    string Id,
    string Name,
    string Subtitle,
    DateTimeOffset UpdatedAt,
    IReadOnlyList<ChartEntry> Entries
);

/// <summary>
/// 曲目热评。
/// </summary>
public sealed record TrackComment(
    string Id,
    string AuthorName,
    string AuthorBadge,
    string Content,
    int Likes,
    DateTimeOffset CreatedAt,
    bool IsHot
)
{
    public string LikesLabel => $"{Likes} 赞";
}

/// <summary>
/// 分页热评响应。
/// </summary>
public sealed record CommentPage(
    string TrackId,
    int Page,
    int PageSize,
    int TotalCount,
    bool HasMore,
    IReadOnlyList<TrackComment> Items,
    int? NextOffset = null
);

/// <summary>
/// 逐字歌词单字时间片。
/// </summary>
public sealed record LyricWord(
    TimeSpan StartTime,
    TimeSpan EndTime,
    string Text
);

/// <summary>
/// 单行歌词（支持逐字与双语译文）。
/// </summary>
public sealed record LyricLine(
    TimeSpan StartTime,
    TimeSpan EndTime,
    string Text,
    string? Translation,
    IReadOnlyList<LyricWord> Words
);

/// <summary>
/// 完整歌词文档（含用户微调偏移量）。
/// </summary>
public sealed record LyricDocument(
    string TrackId,
    bool IsInstrumental,
    bool HasWordTiming,
    int OffsetMs,
    IReadOnlyList<LyricLine> Lines
);

/// <summary>
/// 聚合搜索结果（区分本地镜像与在线平台聚合）。
/// </summary>
public sealed record SearchResultBundle(
    string Query,
    IReadOnlyList<TrackItem> LocalTracks,
    IReadOnlyList<TrackItem> OnlineTracks,
    IReadOnlyList<AlbumItem> Albums,
    IReadOnlyList<ArtistItem> Artists,
    IReadOnlyList<PlaylistItem> Playlists
);

/// <summary>
/// 离线下载任务。
/// </summary>
public sealed record DownloadTaskItem(
    string Id,
    string TrackId,
    string Title,
    string ArtistName,
    AudioQuality Quality,
    long TotalBytes,
    long DownloadedBytes,
    string Status,
    DateTimeOffset EnqueuedAt
)
{
    public double Progress => TotalBytes <= 0 ? 0 : Math.Clamp((double)DownloadedBytes / TotalBytes, 0, 1);
    public string StatusLabel => Status switch
    {
        "Completed" => "已下载", "Downloading" => "下载中", "Queued" => "等待下载",
        "Paused" => "已暂停", _ when Status.StartsWith("Failed") => "下载失败", _ => "等待更新"
    };
}

/// <summary>
/// 音频缓存池状态。
/// </summary>
public sealed record CachePoolStatus(
    long UsedBytes,
    long LimitBytes,
    int CachedTrackCount,
    bool WifiOnlyLossless
);

/// <summary>
/// 音频输出设备信息。
/// </summary>
public sealed record AudioDeviceInfo(
    string DeviceId,
    string FriendlyName,
    bool IsDefault,
    bool SupportsExclusive,
    int MaxSampleRateHz,
    int MaxBitDepth
);

/// <summary>
/// 局域网 mDNS 发现的 TrackFerry 服务器节点。
/// </summary>
public sealed record DiscoveredServer(
    string ServerId,
    string InstanceName,
    string LanUrl,
    string Version,
    string ProtocolVersion,
    int LatencyMs
);

/// <summary>
/// 服务器双地址连接配置。
/// </summary>
public sealed record ServerEndpointConfig(
    string ServerId,
    string InstanceName,
    string LanUrl,
    string WanUrl,
    string? DeviceToken,
    AudioQuality LanQuality = AudioQuality.Original,
    AudioQuality WanQuality = AudioQuality.High320,
    AudioQuality? ManualQualityOverride = null
);

/// <summary>
/// 测试模式故障注入配置（规划 §8.4）。
/// </summary>
public sealed record FaultInjectionConfig(
    bool SimulateSlowNetwork = false,
    int ArtificialLatencyMs = 850,
    bool ForceWanRoute = false,
    bool StripCoverArt = false,
    bool ForceInstrumentalMode = false,
    bool SimulateWeakNetworkDowngrade = false,
    bool PreferOfflineCacheHit = false
);

/// <summary>
/// 在线专辑或在线歌手（搜索、歌手页里的），同网页 OnlineShelf；ListId 形如 album:来源:平台 id，按歌单接口取曲目。
/// </summary>
public sealed record OnlineShelfItem(
    string Kind,
    string Source,
    string Origin,
    string Id,
    string Name,
    string Artist,
    string? CoverUri,
    int Songs,
    int Albums,
    long ReleasedMs,
    string SourceName)
{
    public string ListId => $"{Kind}:{Source}:{Id}";
    public int Year => ReleasedMs > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(ReleasedMs).ToLocalTime().Year : 0;
}

/// <summary>一页在线专辑或歌手，以及后面还有没有。</summary>
public sealed record OnlineShelfResult(IReadOnlyList<OnlineShelfItem> Items, int Total, bool More, int Page)
{
    public static readonly OnlineShelfResult Empty = new(Array.Empty<OnlineShelfItem>(), 0, false, 1);
}

/// <summary>只读列表（在线专辑、歌手、榜单）里的一首：State 为 library / online / missing，Why 是刚试过放不了的原因。</summary>
public sealed record FixedListEntry(string Ref, TrackItem Track, string State, string? Why);

/// <summary>只读列表的详情，同网页 FixedListPage 读到的 list、summary、entries。</summary>
public sealed record FixedListDetail(
    string Name,
    string From,
    string? CoverUri,
    string Source,
    string SourceName,
    int Total,
    int Library,
    int Online,
    int ByName,
    int Missing,
    IReadOnlyList<FixedListEntry> Entries);

/// <summary>
/// 服务端 GET /api/tech 读到的真实音质（与网页 Quality.tsx、安卓 SongTech 同一份）。
/// 在线歌开播前不知道格式，要等服务端取到音频后才有。
/// </summary>
public sealed record SongTech(
    string Format,
    int Kbps,
    int SampleRate,
    int Bits,
    string Tier,
    string Label,
    bool Known,
    string Origin = "",
    string OriginName = "",
    string Brand = "",
    string Upstream = "",
    string Source = "")
{
    /// <summary>窄处显示的简写：无损写成 FLAC 24/96，其余用服务端给的标签，如 MP3 320k。</summary>
    public string ShortLabel
    {
        get
        {
            if (Tier is "hires" or "lossless" && Bits > 0 && SampleRate > 0 && Format.Length > 0)
            {
                var khz = SampleRate % 1000 == 0
                    ? (SampleRate / 1000).ToString(System.Globalization.CultureInfo.InvariantCulture)
                    : (SampleRate / 1000.0).ToString("0.#", System.Globalization.CultureInfo.InvariantCulture);
                return $"{Format.ToUpperInvariant()} {Bits}/{khz}";
            }
            return Label;
        }
    }
}
