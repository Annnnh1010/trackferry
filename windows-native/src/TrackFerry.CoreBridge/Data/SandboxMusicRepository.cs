using TrackFerry.CoreBridge.Lyrics;
using TrackFerry.CoreBridge.Models;

namespace TrackFerry.CoreBridge.Data;

/// <summary>
/// 超级完整免登录测试模式仓储（规划 §8.4）。
/// 内置 10 首不同色调封面的虚构曲目、4 张专辑、4 位歌手、3 个带进度记忆的歌单、收藏、3 个榜单、
/// 在线聚合搜索样例、逐字双语 LRC 歌词、多页热评、3 台模拟音箱/电视，以及全套可控故障注入。
/// 所有内容均为虚构数据，零真实隐私或外网请求。
/// </summary>
public sealed class SandboxMusicRepository : IMusicRepository
{
    private readonly object _sync = new();
    private readonly List<TrackItem> _tracks;
    private readonly List<TrackItem> _onlineCatalog;
    private readonly List<AlbumItem> _albums;
    private readonly List<ArtistItem> _artists;
    private readonly List<PlaylistItem> _playlists;
    private readonly List<ChartItem> _charts;
    private readonly List<OutputTarget> _outputTargets;
    private readonly List<DownloadTaskItem> _downloads;
    private readonly Dictionary<string, (string RawLrc, string? TransLrc, int OffsetMs)> _lyricsByTrack;
    private readonly Dictionary<string, List<TrackComment>> _commentsByTrack;

    private long _cacheLimitBytes = 8L * 1024 * 1024 * 1024; // 默认 8 GB
    private long _cacheUsedBytes = 1_420_000_000L;           // 已用 1.42 GB
    private bool _wifiOnlyLossless = true;

    public bool IsSandboxMode => true;
    public FaultInjectionConfig FaultConfig { get; private set; } = new();

    public SandboxMusicRepository()
    {
        _tracks =
        [
            new TrackItem(
                "tf-trk-01", "夜渡潮声", "tf-art-01", "林渡舟", "tf-alb-01", "潮汐手记",
                TimeSpan.FromSeconds(248), "FLAC", 96000, 24, 3120,
                "sandbox://cover/tidal-night", 0x1A4E5E, 0xF4C95D, true, true, false,
                "本地 NAS", "ydcs ldz cxsj", 1, 2025, -1.8),
            new TrackItem(
                "tf-trk-02", "琥珀色胶片", "tf-art-02", "苏晚晴", "tf-alb-02", "旧城慢递",
                TimeSpan.FromSeconds(214), "FLAC", 48000, 24, 1680,
                "sandbox://cover/amber-film", 0xB8622E, 0xF6D178, true, true, false,
                "本地 NAS", "hpsjp swq jcmd", 1, 2024, -2.4),
            new TrackItem(
                "tf-trk-03", "绯红电车穿过黄昏", "tf-art-02", "苏晚晴", "tf-alb-02", "旧城慢递",
                TimeSpan.FromSeconds(263), "ALAC", 44100, 16, 980,
                "sandbox://cover/crimson-tram", 0xA83244, 0xFF9F7A, false, false, false,
                "本地 NAS", "fhdccghh swq jcmd", 2, 2024, -0.9),
            new TrackItem(
                "tf-trk-04", "松针与晨雾 (弦乐版)", "tf-art-03", "青岚室内乐团", "tf-alb-03", "山岚四重奏",
                TimeSpan.FromSeconds(295), "FLAC", 192000, 24, 5420,
                "sandbox://cover/pine-mist", 0x266B5E, 0x9FE0B4, true, true, true,
                "本地 NAS", "szycw qlsnlt slscz", 1, 2025, 1.2),
            new TrackItem(
                "tf-trk-05", "霓虹码头 23:45", "tf-art-04", "脉冲灯塔", "tf-alb-04", "夜间航标",
                TimeSpan.FromSeconds(201), "FLAC", 96000, 24, 2890,
                "sandbox://cover/neon-pier", 0x4E328A, 0x8FD3D6, false, true, false,
                "本地 NAS", "nhmt mcdt yjhb", 1, 2025, -3.1),
            new TrackItem(
                "tf-trk-06", "雪落玻璃温室", "tf-art-01", "林渡舟", "tf-alb-01", "潮汐手记",
                TimeSpan.FromSeconds(232), "FLAC", 96000, 24, 2940,
                "sandbox://cover/snow-glass", 0x5B7B8C, 0xE6F1F5, true, false, false,
                "本地 NAS", "xlblws ldz cxsj", 2, 2025, -1.1),
            new TrackItem(
                "tf-trk-07", "铜铃与风帆 (母带直录)", "tf-art-03", "青岚室内乐团", "tf-alb-03", "山岚四重奏",
                TimeSpan.FromSeconds(318), "WAV", 192000, 24, 9216,
                "sandbox://cover/bronze-sail", 0x8C6B32, 0xFFE7A6, false, false, true,
                "本地 NAS", "tlyff qlsnlt slscz", 2, 2025, 0.4),
            new TrackItem(
                "tf-trk-08", "信号塔下的雨", "tf-art-04", "脉冲灯塔", "tf-alb-04", "夜间航标",
                TimeSpan.FromSeconds(189), "FLAC", 44100, 16, 910,
                "sandbox://cover/rain-tower", 0x223B54, 0x70A9C9, true, true, false,
                "本地 NAS", "xhtxdy mcdt yjhb", 2, 2025, -2.0),
            new TrackItem(
                "tf-trk-09", "无封面试音轨 · 蓝调吉他", "tf-art-01", "林渡舟", "tf-alb-01", "潮汐手记",
                TimeSpan.FromSeconds(176), "MP3", 44100, 0, 320,
                null, 0x2B3A42, 0xD4A857, false, false, false,
                "本地 NAS", "wfmsyg ldjt ldz", 3, 2025, -0.5),
            new TrackItem(
                "tf-trk-10", "凌晨三点的便利店广播", "tf-art-02", "苏晚晴", "tf-alb-02", "旧城慢递",
                TimeSpan.FromSeconds(226), "FLAC", 48000, 24, 1590,
                "sandbox://cover/midnight-shop", 0x1F5C66, 0xFFB88C, true, true, false,
                "本地 NAS", "lcsddbldgb swq jcmd", 3, 2024, -1.5),
        ];

        _onlineCatalog =
        [
            new TrackItem(
                "tf-onl-01", "星海浮标 (Online Studio Mix)", "tf-art-04", "脉冲灯塔", "tf-alb-04", "夜间航标",
                TimeSpan.FromSeconds(239), "FLAC", 96000, 24, 2980,
                "sandbox://cover/neon-pier", 0x3A2E7A, 0x7AD9E6, false, false, false,
                "在线聚合 · Hi-Res", "xhfb mcdt", 4, 2025, -1.6),
            new TrackItem(
                "tf-onl-02", "潮汐之外 (不插电现场)", "tf-art-01", "林渡舟", "tf-alb-01", "潮汐手记",
                TimeSpan.FromSeconds(271), "AAC", 48000, 0, 320,
                "sandbox://cover/tidal-night", 0x17424F, 0xF4C95D, false, false, false,
                "在线聚合 · 320k", "cxzw ldz", 5, 2025, -1.2),
            new TrackItem(
                "tf-onl-03", "暖风吹过宣纸巷", "tf-art-02", "苏晚晴", "tf-alb-02", "旧城慢递",
                TimeSpan.FromSeconds(205), "FLAC", 44100, 16, 940,
                "sandbox://cover/amber-film", 0xA8613A, 0xF5D598, false, false, false,
                "在线聚合 · SQ", "nfcgxzx swq", 6, 2025, -0.8),
        ];

        _albums =
        [
            new AlbumItem(
                "tf-alb-01", "潮汐手记", "tf-art-01", "林渡舟", 2025, "独立民谣 / 氛围电子",
                "记录冬末海港与渡轮之间的夜色声景，全程 96kHz/24bit 母带混音。",
                "sandbox://cover/tidal-night", 0x1A4E5E, 0xF4C95D, ["tf-trk-01", "tf-trk-06", "tf-trk-09"]),
            new AlbumItem(
                "tf-alb-02", "旧城慢递", "tf-art-02", "苏晚晴", 2024, "都市流行 / 胶片爵士",
                "用模拟磁带与电钢琴串联旧城黄昏的五封声音明信片。",
                "sandbox://cover/amber-film", 0xB8622E, 0xF6D178, ["tf-trk-02", "tf-trk-03", "tf-trk-10"]),
            new AlbumItem(
                "tf-alb-03", "山岚四重奏", "tf-art-03", "青岚室内乐团", 2025, "现代古典 / 室内乐",
                "192kHz/24bit 音乐厅双话筒原声直录，极高动态范围考验 DAC 解析力。",
                "sandbox://cover/pine-mist", 0x266B5E, 0x9FE0B4, ["tf-trk-04", "tf-trk-07"]),
            new AlbumItem(
                "tf-alb-04", "夜间航标", "tf-art-04", "脉冲灯塔", 2025, "合成器波 / 电子氛围",
                "深邃低频脉冲与湿润合成器铺底，为桌面夜间编码与沉浸聆听而生。",
                "sandbox://cover/neon-pier", 0x4E328A, 0x8FD3D6, ["tf-trk-05", "tf-trk-08"]),
        ];

        _artists =
        [
            new ArtistItem("tf-art-01", "林渡舟", "海港声音采集者与独立创作人，擅长将真实环境潮声融入温暖木吉他。",
                "sandbox://cover/tidal-night", 0x1A4E5E, ["tf-alb-01"], ["tf-trk-01", "tf-trk-06", "tf-trk-09"]),
            new ArtistItem("tf-art-02", "苏晚晴", "都市爵士唱作人，以低沉通透的近场人声质感著称。",
                "sandbox://cover/amber-film", 0xB8622E, ["tf-alb-02"], ["tf-trk-02", "tf-trk-03", "tf-trk-10"]),
            new ArtistItem("tf-art-03", "青岚室内乐团", "四人弦乐与原声打击乐组合，专注高解析发烧录音。",
                "sandbox://cover/pine-mist", 0x266B5E, ["tf-alb-03"], ["tf-trk-04", "tf-trk-07"]),
            new ArtistItem("tf-art-04", "脉冲灯塔", "双人电子乐队，融合模拟合成器与柔和节奏律动。",
                "sandbox://cover/neon-pier", 0x4E328A, ["tf-alb-04"], ["tf-trk-05", "tf-trk-08"]),
        ];

        _playlists =
        [
            new PlaylistItem(
                "tf-pl-01", "深夜编码与渡轮甲板", "适合专注工作与深夜发烧聆听的高解析无损精选，自动记忆跨端播放进度。",
                "sandbox://cover/tidal-night", 0x1A4E5E,
                ["tf-trk-01", "tf-trk-05", "tf-trk-06", "tf-trk-08", "tf-trk-10"],
                LastPlayedTrackId: "tf-trk-05",
                LastPlayedPosition: TimeSpan.FromSeconds(74),
                LastPlayedAt: DateTimeOffset.UtcNow.AddMinutes(-28)),
            new PlaylistItem(
                "tf-pl-02", "DAC 试音 · 192kHz 位完美参考", "检验 WASAPI 独占模式采样率切换与空间纵深感的发烧曲单。",
                "sandbox://cover/pine-mist", 0x266B5E,
                ["tf-trk-04", "tf-trk-07", "tf-trk-01", "tf-trk-02"],
                LastPlayedTrackId: "tf-trk-04",
                LastPlayedPosition: TimeSpan.FromSeconds(112),
                LastPlayedAt: DateTimeOffset.UtcNow.AddHours(-3)),
            new PlaylistItem(
                "tf-pl-03", "周末午后暖宣纸咖啡馆", "轻柔爵士、木吉他与模拟磁带底噪，搭配暖宣纸浅色主题极佳。",
                "sandbox://cover/amber-film", 0xA8613A,
                ["tf-trk-02", "tf-trk-03", "tf-trk-09", "tf-trk-10"]),
        ];

        _charts =
        [
            new ChartItem(
                "tf-chart-hot", "TrackFerry 热歌榜", "基于本周全端播放与收藏热度实时更新",
                DateTimeOffset.UtcNow.AddHours(-1),
                [
                    new ChartEntry(1, 2, _tracks[0], "Hi-Res 96k"),
                    new ChartEntry(2, 0, _tracks[1], "热评 999+"),
                    new ChartEntry(3, -1, _tracks[4], "新上榜"),
                    new ChartEntry(4, 3, _tracks[9], "深夜推荐"),
                    new ChartEntry(5, -2, _tracks[5], "无损"),
                ]),
            new ChartItem(
                "tf-chart-hires", "发烧无损试音榜", "96kHz / 192kHz 母带级曲目精选",
                DateTimeOffset.UtcNow.AddHours(-2),
                [
                    new ChartEntry(1, 0, _tracks[3], "192kHz/24bit"),
                    new ChartEntry(2, 1, _tracks[6], "WAV 母带"),
                    new ChartEntry(3, -1, _tracks[0], "96kHz/24bit"),
                    new ChartEntry(4, 0, _tracks[4], "96kHz/24bit"),
                ]),
            new ChartItem(
                "tf-chart-new", "本周新声榜", "近期入库的新发行专辑曲目",
                DateTimeOffset.UtcNow.AddHours(-4),
                [
                    new ChartEntry(1, 5, _tracks[7], "飙升 +5"),
                    new ChartEntry(2, 1, _tracks[2], "ALAC"),
                    new ChartEntry(3, 0, _tracks[8], "无封面样例"),
                ]),
        ];

        _outputTargets =
        [
            new OutputTarget("local-desktop", "本机桌面 (WASAPI)", OutputTargetKind.LocalDesktop, "Windows 11 高解析音频引擎", true, true, "夜渡潮声"),
            new OutputTarget("xiaoai-living", "客厅 · 小爱音箱 Pro", OutputTargetKind.XiaoAiSpeaker, "Xiaomi Sound Pro (局域网直推)", true, false, null),
            new OutputTarget("xiaoai-study", "书房 · 小爱音箱 Art", OutputTargetKind.XiaoAiSpeaker, "XiaoAi Art (DLNA / 接力)", true, false, null),
            new OutputTarget("tv-bedroom", "主卧 · 客厅电视 (TrackFerry TV)", OutputTargetKind.AndroidTv, "Android TV Media3 客户端", true, true, null),
        ];

        _downloads =
        [
            new DownloadTaskItem("dl-01", "tf-trk-01", "夜渡潮声", "林渡舟", AudioQuality.Original, 68_400_000, 68_400_000, "已缓存 (本地秒播)", DateTimeOffset.UtcNow.AddHours(-5)),
            new DownloadTaskItem("dl-02", "tf-trk-04", "松针与晨雾 (弦乐版)", "青岚室内乐团", AudioQuality.Original, 142_800_000, 142_800_000, "已缓存 (本地秒播)", DateTimeOffset.UtcNow.AddHours(-2)),
            new DownloadTaskItem("dl-03", "tf-trk-03", "绯红电车穿过黄昏", "苏晚晴", AudioQuality.Original, 34_200_000, 21_500_000, "下载中 · 63%", DateTimeOffset.UtcNow.AddMinutes(-3)),
        ];

        _lyricsByTrack = BuildSampleLyrics();
        _commentsByTrack = BuildSampleComments();
    }

    public void UpdateFaultConfig(FaultInjectionConfig config)
    {
        lock (_sync)
        {
            FaultConfig = config;
        }
    }

    public async Task<IReadOnlyList<TrackItem>> GetLibraryTracksAsync(CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            return _tracks.Select(ApplyTrackFaults).ToList();
        }
    }

    public async Task<IReadOnlyList<TrackItem>> GetFavoriteTracksAsync(CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            return _tracks.Where(t => t.IsFavorite).Select(ApplyTrackFaults).ToList();
        }
    }

    public async Task<IReadOnlyList<AlbumItem>> GetAlbumsAsync(CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            return _albums.Select(a => FaultConfig.StripCoverArt ? a with { CoverUri = null } : a).ToList();
        }
    }

    public async Task<AlbumItem?> GetAlbumAsync(string albumId, CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            var alb = _albums.FirstOrDefault(a => a.Id == albumId);
            return alb is not null && FaultConfig.StripCoverArt ? alb with { CoverUri = null } : alb;
        }
    }

    public async Task<IReadOnlyList<TrackItem>> GetAlbumTracksAsync(string albumId, CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            return _tracks.Where(t => t.AlbumId == albumId).OrderBy(t => t.TrackNumber).Select(ApplyTrackFaults).ToList();
        }
    }

    public async Task<IReadOnlyList<ArtistItem>> GetArtistsAsync(CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            return _artists.ToList();
        }
    }

    public async Task<ArtistItem?> GetArtistAsync(string artistId, CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            return _artists.FirstOrDefault(a => a.Id == artistId);
        }
    }

    public async Task<IReadOnlyList<PlaylistItem>> GetPlaylistsAsync(CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            return _playlists.ToList();
        }
    }

    public async Task<PlaylistItem?> GetPlaylistAsync(string playlistId, CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            return _playlists.FirstOrDefault(p => p.Id == playlistId);
        }
    }

    public async Task<IReadOnlyList<TrackItem>> GetPlaylistTracksAsync(string playlistId, CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            var pl = _playlists.FirstOrDefault(p => p.Id == playlistId);
            if (pl is null) return Array.Empty<TrackItem>();
            var byId = _tracks.ToDictionary(t => t.Id);
            var list = new List<TrackItem>();
            foreach (var id in pl.TrackIds)
            {
                if (byId.TryGetValue(id, out var trk))
                {
                    list.Add(ApplyTrackFaults(trk));
                }
            }
            return list;
        }
    }

    public Task<PlaylistItem> CreatePlaylistAsync(string name, string description, CancellationToken ct = default)
    {
        lock (_sync)
        {
            var id = $"pl-local-{Guid.NewGuid():N}"[..16];
            var created = new PlaylistItem(
                id,
                name.Trim(),
                description,
                null,
                0x2F7F8Au,
                Array.Empty<string>());
            _playlists.Insert(0, created);
            return Task.FromResult(created);
        }
    }

    public Task AddTrackToPlaylistAsync(string playlistId, string trackId, CancellationToken ct = default)
    {
        lock (_sync)
        {
            var idx = _playlists.FindIndex(p => p.Id == playlistId);
            if (idx >= 0)
            {
                var pl = _playlists[idx];
                if (!pl.TrackIds.Contains(trackId))
                {
                    var nextIds = pl.TrackIds.Concat([trackId]).ToList();
                    _playlists[idx] = pl with { TrackIds = nextIds };
                }
            }
        }
        return Task.CompletedTask;
    }

    public Task ReorderPlaylistTrackAsync(string playlistId, int oldIndex, int newIndex, CancellationToken ct = default)
    {
        lock (_sync)
        {
            var idx = _playlists.FindIndex(p => p.Id == playlistId);
            if (idx < 0) return Task.CompletedTask;
            var ids = _playlists[idx].TrackIds.ToList();
            if (oldIndex < 0 || oldIndex >= ids.Count || newIndex < 0 || newIndex >= ids.Count || oldIndex == newIndex)
            {
                return Task.CompletedTask;
            }
            var item = ids[oldIndex];
            ids.RemoveAt(oldIndex);
            ids.Insert(newIndex, item);
            _playlists[idx] = _playlists[idx] with { TrackIds = ids };
        }
        return Task.CompletedTask;
    }

    public Task SavePlaylistProgressAsync(string playlistId, string trackId, TimeSpan position, CancellationToken ct = default)
    {
        lock (_sync)
        {
            var idx = _playlists.FindIndex(p => p.Id == playlistId);
            if (idx >= 0)
            {
                _playlists[idx] = _playlists[idx] with
                {
                    LastPlayedTrackId = trackId,
                    LastPlayedPosition = position,
                    LastPlayedAt = DateTimeOffset.UtcNow,
                };
            }
        }
        return Task.CompletedTask;
    }

    public Task<bool> ToggleFavoriteAsync(string trackId, CancellationToken ct = default)
    {
        lock (_sync)
        {
            var idx = _tracks.FindIndex(t => t.Id == trackId);
            if (idx < 0) return Task.FromResult(false);
            var next = !_tracks[idx].IsFavorite;
            _tracks[idx] = _tracks[idx] with { IsFavorite = next };
            return Task.FromResult(next);
        }
    }

    public async Task<IReadOnlyList<ChartItem>> GetChartsAsync(CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            return _charts.Select(c => c with
            {
                Entries = c.Entries.Select(e => e with { Track = ApplyTrackFaults(e.Track) }).ToList(),
            }).ToList();
        }
    }

    public async Task<SearchResultBundle> SearchAsync(string query, CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        var q = (query ?? string.Empty).Trim();
        lock (_sync)
        {
            if (string.IsNullOrEmpty(q))
            {
                return new SearchResultBundle(
                    q,
                    _tracks.Take(6).Select(ApplyTrackFaults).ToList(),
                    _onlineCatalog.Select(ApplyTrackFaults).ToList(),
                    _albums.ToList(),
                    _artists.ToList(),
                    _playlists.ToList());
            }

            bool Matches(string? text) => !string.IsNullOrEmpty(text) && text.Contains(q, StringComparison.OrdinalIgnoreCase);

            var local = _tracks
                .Where(t => Matches(t.Title) || Matches(t.ArtistName) || Matches(t.AlbumTitle) || Matches(t.PinyinInitials))
                .Select(ApplyTrackFaults)
                .ToList();
            var online = _onlineCatalog
                .Where(t => Matches(t.Title) || Matches(t.ArtistName) || Matches(t.AlbumTitle) || Matches(t.PinyinInitials))
                .Select(ApplyTrackFaults)
                .ToList();
            var albums = _albums.Where(a => Matches(a.Title) || Matches(a.ArtistName) || Matches(a.Genre)).ToList();
            var artists = _artists.Where(a => Matches(a.Name) || Matches(a.Bio)).ToList();
            var playlists = _playlists.Where(p => Matches(p.Name) || Matches(p.Description)).ToList();

            return new SearchResultBundle(q, local, online, albums, artists, playlists);
        }
    }

    public async Task<LyricDocument> GetLyricsAsync(string trackId, CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            var track = _tracks.FirstOrDefault(t => t.Id == trackId) ?? _onlineCatalog.FirstOrDefault(t => t.Id == trackId);
            if (FaultConfig.ForceInstrumentalMode || track?.IsInstrumental == true)
            {
                return new LyricDocument(trackId, true, false, 0, Array.Empty<LyricLine>());
            }

            if (_lyricsByTrack.TryGetValue(trackId, out var tuple))
            {
                return LrcParser.Parse(trackId, tuple.RawLrc, tuple.TransLrc, tuple.OffsetMs, false);
            }

            return LrcParser.Parse(trackId, _lyricsByTrack["tf-trk-01"].RawLrc, _lyricsByTrack["tf-trk-01"].TransLrc, 0, false);
        }
    }

    public Task SaveLyricOffsetAsync(string trackId, int offsetMs, CancellationToken ct = default)
    {
        lock (_sync)
        {
            if (_lyricsByTrack.TryGetValue(trackId, out var existing))
            {
                _lyricsByTrack[trackId] = (existing.RawLrc, existing.TransLrc, offsetMs);
            }
        }
        return Task.CompletedTask;
    }

    public async Task<CommentPage> GetCommentsAsync(string trackId, int page = 1, int pageSize = 10, CancellationToken ct = default)
    {
        await ApplyLatencyFaultAsync(ct).ConfigureAwait(false);
        lock (_sync)
        {
            var list = _commentsByTrack.TryGetValue(trackId, out var found)
                ? found
                : _commentsByTrack["tf-trk-01"];
            var safePage = Math.Max(1, page);
            var safeSize = Math.Clamp(pageSize, 1, 50);
            var skip = (safePage - 1) * safeSize;
            var items = list.Skip(skip).Take(safeSize).ToList();
            return new CommentPage(trackId, safePage, safeSize, list.Count, skip + items.Count < list.Count, items);
        }
    }

    public Task<IReadOnlyList<OutputTarget>> GetOutputTargetsAsync(CancellationToken ct = default)
    {
        lock (_sync)
        {
            return Task.FromResult<IReadOnlyList<OutputTarget>>(_outputTargets.ToList());
        }
    }

    public Task PushTrackToRemoteTargetAsync(string targetId, TrackItem track, TimeSpan position, CancellationToken ct = default)
    {
        lock (_sync)
        {
            var idx = _outputTargets.FindIndex(t => t.Id == targetId);
            if (idx >= 0)
            {
                _outputTargets[idx] = _outputTargets[idx] with { CurrentTrackTitle = track.Title };
            }
        }
        return Task.CompletedTask;
    }

    public Task<string> ResolveStreamUriAsync(TrackItem track, AudioQuality quality, CancellationToken ct = default)
    {
        lock (_sync)
        {
            var isCacheHit = FaultConfig.PreferOfflineCacheHit || track.IsCachedOffline;
            var scheme = isCacheHit ? "sandbox-cache://" : "sandbox-stream://";
            var effectiveQuality = FaultConfig.SimulateWeakNetworkDowngrade ? AudioQuality.Low128 : quality;
            return Task.FromResult($"{scheme}{track.Id}?quality={effectiveQuality}");
        }
    }

    public Task<IReadOnlyList<DownloadTaskItem>> GetDownloadTasksAsync(CancellationToken ct = default)
    {
        lock (_sync)
        {
            return Task.FromResult<IReadOnlyList<DownloadTaskItem>>(_downloads.ToList());
        }
    }

    public Task<DownloadTaskItem> EnqueueDownloadAsync(TrackItem track, AudioQuality quality, CancellationToken ct = default)
    {
        lock (_sync)
        {
            var bytes = quality == AudioQuality.Original ? 52_400_000L : 9_600_000L;
            var task = new DownloadTaskItem(
                $"dl-{Guid.NewGuid():N}"[..10],
                track.Id,
                track.Title,
                track.ArtistName,
                quality,
                bytes,
                bytes,
                "已缓存 (本地秒播)",
                DateTimeOffset.UtcNow);
            _downloads.Insert(0, task);
            _cacheUsedBytes = Math.Min(_cacheLimitBytes, _cacheUsedBytes + bytes);

            var idx = _tracks.FindIndex(t => t.Id == track.Id);
            if (idx >= 0)
            {
                _tracks[idx] = _tracks[idx] with { IsCachedOffline = true };
            }
            return Task.FromResult(task);
        }
    }

    public Task<CachePoolStatus> GetCachePoolStatusAsync(CancellationToken ct = default)
    {
        lock (_sync)
        {
            var cachedCount = _tracks.Count(t => t.IsCachedOffline);
            return Task.FromResult(new CachePoolStatus(_cacheUsedBytes, _cacheLimitBytes, cachedCount, _wifiOnlyLossless));
        }
    }

    public Task UpdateCachePolicyAsync(long limitBytes, bool wifiOnlyLossless, CancellationToken ct = default)
    {
        lock (_sync)
        {
            _cacheLimitBytes = Math.Max(512L * 1024 * 1024, limitBytes);
            _wifiOnlyLossless = wifiOnlyLossless;
        }
        return Task.CompletedTask;
    }

    public Task ClearCachePoolAsync(CancellationToken ct = default)
    {
        lock (_sync)
        {
            _cacheUsedBytes = 0;
            _downloads.Clear();
            for (var i = 0; i < _tracks.Count; i++)
            {
                _tracks[i] = _tracks[i] with { IsCachedOffline = false };
            }
        }
        return Task.CompletedTask;
    }

    public Task<IReadOnlyList<DiscoveredServer>> DiscoverLanServersAsync(CancellationToken ct = default)
    {
        IReadOnlyList<DiscoveredServer> mockServers =
        [
            new("srv-demo-home-01", "书房飞牛 NAS · TrackFerry", "http://192.168.50.10:18561", "1.20.0", "client-v1", 4),
            new("srv-demo-studio-02", "试听室 Hi-Fi 曲库", "http://192.168.50.28:18561", "1.20.0", "client-v1", 7),
        ];
        return Task.FromResult(mockServers);
    }

    private TrackItem ApplyTrackFaults(TrackItem track)
    {
        var t = track;
        if (FaultConfig.StripCoverArt)
        {
            t = t with { CoverUri = null };
        }
        if (FaultConfig.ForceInstrumentalMode)
        {
            t = t with { IsInstrumental = true };
        }
        if (FaultConfig.PreferOfflineCacheHit)
        {
            t = t with { IsCachedOffline = true };
        }
        return t;
    }

    private async Task ApplyLatencyFaultAsync(CancellationToken ct)
    {
        FaultInjectionConfig cfg;
        lock (_sync) cfg = FaultConfig;
        if (cfg.SimulateSlowNetwork && cfg.ArtificialLatencyMs > 0)
        {
            await Task.Delay(cfg.ArtificialLatencyMs, ct).ConfigureAwait(false);
        }
    }

    private static Dictionary<string, (string RawLrc, string? TransLrc, int OffsetMs)> BuildSampleLyrics()
    {
        const string nightFerryLrc = """
            [00:01.00]<00:01.00>潮<00:01.40>水<00:01.85>推<00:02.30>着<00:02.80>木<00:03.30>船<00:03.90>靠<00:04.50>近<00:05.10>渡<00:05.80>口
            [00:07.20]<00:07.20>灯<00:07.65>塔<00:08.15>在<00:08.60>雾<00:09.10>里<00:09.70>眨<00:10.30>了<00:10.90>一<00:11.60>下<00:12.20>眼
            [00:14.00]<00:14.00>你<00:14.55>把<00:15.10>耳<00:15.65>机<00:16.20>分<00:16.80>了<00:17.40>一<00:18.00>半<00:18.70>给<00:19.40>海<00:20.10>风
            [00:22.00]<00:22.00>整<00:22.60>片<00:23.20>深<00:23.80>青<00:24.50>便<00:25.20>开<00:25.90>始<00:26.60>发<00:27.40>光
            [00:30.00]<00:30.00>不<00:30.60>必<00:31.20>急<00:31.80>着<00:32.40>抵<00:33.10>达<00:33.80>对<00:34.60>岸
            [00:37.50]<00:37.50>这<00:38.10>一<00:38.70>段<00:39.40>波<00:40.10>纹<00:40.90>本<00:41.70>身<00:42.50>就<00:43.30>是<00:44.20>归<00:45.20>途
            [00:49.00]<00:49.00>月<00:49.70>色<00:50.40>落<00:51.10>在<00:51.80>弦<00:52.60>上<00:53.40>轻<00:54.20>轻<00:55.10>回<00:56.00>响
            [01:00.00]<01:00.00>陪<01:00.70>着<01:01.40>每<01:02.10>一<01:02.80>个<01:03.50>未<01:04.30>眠<01:05.10>的<01:06.00>夜<01:07.00>晚
            """;

        const string nightFerryTrans = """
            [00:01.00]The tide nudges the wooden ferry toward the quiet pier
            [00:07.20]A distant lighthouse blinks gently through the sea mist
            [00:14.00]You share one earbud with the midnight ocean breeze
            [00:22.00]And the entire deep teal water begins to softly glow
            [00:30.00]No need to hurry toward the opposite shore
            [00:37.50]These rippling waves are already the way home
            [00:49.00]Moonlight settles on the strings and hums along
            [01:00.00]Keeping every sleepless night warm and unhurried
            """;

        const string amberFilmLrc = """
            [00:02.00]<00:02.00>琥<00:02.50>珀<00:03.00>色<00:03.60>的<00:04.20>街<00:04.80>灯<00:05.50>拉<00:06.20>长<00:06.90>了<00:07.60>脚<00:08.40>步
            [00:10.50]<00:10.50>唱<00:11.10>针<00:11.70>轻<00:12.30>轻<00:12.90>落<00:13.60>在<00:14.30>旧<00:15.00>城<00:15.80>的<00:16.60>黄<00:17.50>昏
            [00:20.00]<00:20.00>风<00:20.60>把<00:21.20>慢<00:21.90>递<00:22.60>明<00:23.30>信<00:24.10>片<00:24.90>寄<00:25.70>往<00:26.60>秋<00:27.50>天
            [00:31.00]<00:31.00>茶<00:31.70>杯<00:32.40>里<00:33.10>晃<00:33.90>动<00:34.70>着<00:35.50>暖<00:36.40>宣<00:37.30>纸<00:38.20>的<00:39.20>光
            """;

        const string amberFilmTrans = """
            [00:02.00]Amber streetlamps stretch our footsteps down the lane
            [00:10.50]The needle drops softly onto the old town dusk
            [00:20.00]Wind carries slow postcards toward an autumn afternoon
            [00:31.00]Warm paper light ripples gently inside the teacup
            """;

        return new Dictionary<string, (string, string?, int)>
        {
            ["tf-trk-01"] = (nightFerryLrc, nightFerryTrans, 0),
            ["tf-trk-02"] = (amberFilmLrc, amberFilmTrans, 0),
            ["tf-trk-05"] = (nightFerryLrc, nightFerryTrans, 0),
            ["tf-trk-10"] = (amberFilmLrc, amberFilmTrans, 0),
        };
    }

    private static Dictionary<string, List<TrackComment>> BuildSampleComments()
    {
        var baseTime = DateTimeOffset.UtcNow;
        var comments = new List<TrackComment>
        {
            new("c-01", "海风听音室", "Hi-Res 发烧友", "切到 WASAPI 独占模式接 USB DAC 后，开头的潮声定位一下子拉宽了半米，低频潜得很稳。", 428, baseTime.AddHours(-3), true),
            new("c-02", "冬夜写代码", "夜渡深青主题", "F11 全屏把水面着色器和透明桌面歌词一起打开，副屏放队列抽屉，终于有 Windows 11 原生音乐器该有的样子了。", 319, baseTime.AddHours(-6), true),
            new("c-03", "胶片与茶", "暖宣纸", "第二段副歌的人声口型非常清晰，用「纯净人声」EQ 预设轻轻推一点 2kHz，就像在面前轻声清唱。", 205, baseTime.AddHours(-12), true),
            new("c-04", "渡口常客", "本地曲库", "手机和电脑在家里自动走局域网 96kHz 无损，出门切公网 HTTPS 也不卡断，体验太丝滑。", 164, baseTime.AddDays(-1), true),
            new("c-05", "松间明月", "弦乐控", "“这一段波纹本身就是归途”，凌晨两点听到这句直接循环了十遍。", 142, baseTime.AddDays(-2), false),
            new("c-06", "声卡折腾日记", "WASAPI 独占", "192kHz 切回 44.1kHz 完全没有爆音，切歌淡化做得很克制。", 98, baseTime.AddDays(-2), false),
            new("c-07", "北纬三十度", "迷你窗常驻", "把迷你播放器钉在屏幕右上角，悬停切歌 + 桌面歌词鼠标穿透，干活听歌两不误。", 87, baseTime.AddDays(-3), false),
            new("c-08", "旧城慢递员", "收藏家", "小鱼进度条拖动松手不会弹回，这个细节比好多商业客户端强太多。", 76, baseTime.AddDays(-4), false),
            new("c-09", "玄墨极客", "OLED 用户", "玄墨纯黑主题在 OLED 显示器上简直像艺术品，频谱柱跟着鼓点跳得刚刚好。", 64, baseTime.AddDays(-5), false),
            new("c-10", "青岚听客", "古典乐迷", "希望下一张专辑也能保持双话筒原声直录的动态范围。", 51, baseTime.AddDays(-6), false),
            new("c-11", "星海航标", "第二页热评", "翻到第二页热评依然干货满满，TrackFerry 社区氛围真不错。", 39, baseTime.AddDays(-7), false),
            new("c-12", "晚风微凉", "第二页热评", "一键推送到客厅小爱音箱接力播放，回到客厅正好接上副歌。", 28, baseTime.AddDays(-8), false),
        };

        return new Dictionary<string, List<TrackComment>>
        {
            ["tf-trk-01"] = comments,
        };
    }
}
