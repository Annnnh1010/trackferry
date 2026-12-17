using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.State;

namespace TrackFerry.CoreBridge.Data;

/// <summary>
/// 全功能高保真沙盒客户端：仅在用户主动选择免登录沙盒演示模式时启用，绝不混入真实连服模式。
/// </summary>
public sealed class SandboxTrackFerryApiClient : ITrackFerryApiClient
{
    private readonly List<SpeakerDevice> _speakers;
    private readonly List<StereoPairModel> _stereoPairs = new();
    private long _nextStereoTestId = 100;
    private readonly List<SpeakerAlarm> _alarms;
    private readonly List<AiHistoryItem> _aiHistory;
    private readonly List<CommandFlowRecord> _flows;
    private readonly List<TvPairedDevice> _tvs;
    private readonly List<CastOutputDevice> _casts;
    private readonly List<MissingTrackItem> _missing;
    private readonly List<LibrarySourceItem> _libSources;
    private readonly List<OnlineSourceItem> _onlineSources;
    private readonly List<WebhookTargetItem> _webhooks;
    private readonly List<SubsonicServerItem> _subsonics;
    private readonly List<MediaServerStatus> _mediaServers;

    private AiModeConfig _aiConfig;
    private XiaomiAccountStatus _xiaomi;
    private FeiniuServerStatus _feiniu;
    private ListeningSettings _listening;
    private PlayingSettings _playing;
    private AcquireSettingsModel _acquireSettings;
    private CommentsSettingsModel _commentsSettings;
    private string _publicBaseUrl = "http://192.168.1.18:18561";
    private int _cacheLimitMb = 4096;
    private bool _autoCacheOnline = true;
    private bool _haEnabled = true;
    private readonly bool _haHasToken = false;
    private string _listsHome = "local";
    private string _onlineQuality = "high";
    private bool _castMp3;
    private bool _fillMetaOn = true;
    private int _everyMinutes = 360;
    private bool _folderEnabled = true;
    private bool _feiniuEnabled = true;
    private string _deviceName = "Windows 渡口主控端";
    private string _updateProxy = "";
    private bool _neteaseLinked = true;
    private string? _neteaseName = "渡口云音乐（演示）";
    private long _nextAlarmId = 103;
    private long _nextAiId = 203;
    private int _nextFlowSeq = 505;

    public bool IsSandbox => true;
    public string BaseUrl => "sandbox://trackferry-local";

    public event EventHandler<CommandFlowRecord>? LiveFlowReceived;

    public SandboxTrackFerryApiClient()
    {
        _xiaomi = new XiaomiAccountStatus(
            Linked: true,
            RelinkRequired: false,
            UserId: "8842****19",
            Nickname: "渡口体验账号（演示）",
            LastSyncTime: DateTimeOffset.Now.AddMinutes(-3).ToString("HH:mm:ss"),
            LastSyncOutcome: "ok",
            DeviceCount: 3,
            LinkedAt: "2026-11-01",
            TokenObtainedAt: "2026-12-10 08:00");

        _feiniu = new FeiniuServerStatus(true, false, "http://192.168.1.18:5666", "demo", "NAS 飞牛音乐", "1.4.2", false, null, "http://192.168.1.18:5666");

        _mediaServers = new List<MediaServerStatus>
        {
            new("navidrome", "Navidrome", true, true, "http://192.168.1.18:4533", "demo", false, "Navidrome 无损库", "0.53.3", null),
            new("jellyfin", "Jellyfin", false, false, "", "", false, "", "", null),
            new("emby", "Emby", false, false, "", "", false, "", "", null)
        };

        _speakers = new List<SpeakerDevice>
        {
            new("spk-living", "客厅 Sound Pro", "客厅主音箱", "oh2p", "OH2P", "online", "takeover", true, true, true, true, "normal", false, true, "夜渡青溪", "林渡", true, 52, true, "", true, new[] { "该型号支持连续唤醒与完整接管" }, "listening", 18),
            new("spk-study", "书房小爱 Play", "书房音箱", "l05c", "L05C", "online", "observe", true, true, true, false, "wait", true, true, "晚风起时", "江寒", false, 38, true, "", false, new[] { "该固件不支持加强压制，已默认采用等待小爱说完" }, "listening", 6),
            new("spk-bedroom", "卧室触屏音箱 8", "卧室小屏", "lx04", "LX04", "online", "off", true, true, true, true, "strong", false, true, null, null, false, 30, true, "", true, new[] { "支持带屏默认封面（audio_id）" }, "paused", 0)
        };

        _alarms = new List<SpeakerAlarm>
        {
            new(101, "工作日轻音乐唤醒", true, "spk-bedroom", "卧室触屏音箱 8", 7, 30, "cn_workday", "favorites", "我的收藏", 35, true, true, "明天 07:30 · 工作日", null, 0b0111110, "duration", 30, "interrupt", true, ""),
            new(102, "周末午后爵士", false, "spk-living", "客厅 Sound Pro", 14, 0, "cn_restday", "list", "黑胶试音精选", 48, true, false, "周六 14:00 · 休息日", null, 0b1000001, "duration", 60, "skip", true, "")
        };

        _aiConfig = new AiModeConfig(
            Enabled: true,
            Provider: "chat",
            BaseUrl: "https://api.deepseek.com/v1",
            Model: "deepseek-chat",
            TriggerPhrase: "问一下",
            SystemPrompt: "先给结论，再用一两句自然口语解释。用用户提问时的语言，避免每轮都打招呼。",
            HasApiKey: true,
            Identity: "你是 TrackFerry 的家庭语音助手。",
            WaitCue: true,
            MusicSkill: true,
            SpeechKind: "xiaoai",
            SpeechUrl: "",
            SpeechModel: "",
            SpeechVoice: "",
            SpeechStyle: "",
            SpeechHasKey: false,
            Fallback: "xiaoai",
            Devices: new[] { new AiTargetDevice("spk-living", true) },
            StreamReady: true);

        _aiHistory = new List<AiHistoryItem>
        {
            new(201, "客厅 Sound Pro", "问一下，为什么无损音频听起来更耐听？", "无损音频保留了原始母带的完整动态与泛音细节，高频毛刺更少，在大声压和好音箱上长时间聆听更不易疲劳。", "deepseek-chat", 680, DateTimeOffset.Now.AddMinutes(-18)),
            new(202, "书房小爱 Play", "问一下，明天适合去海边散步吗？", "如果明天风力在三级以下且无降水，傍晚日落前后去海边温度最舒适，记得带一件防风薄外套。", "deepseek-chat", 540, DateTimeOffset.Now.AddHours(-2))
        };

        _flows = new List<CommandFlowRecord>
        {
            new("f-504", "spk-living", "客厅 Sound Pro", "播放林渡的夜渡青溪", "点歌：夜渡青溪 · 林渡", "takeover", "library", "夜渡青溪", "林渡", "已确认播放", 842, DateTimeOffset.Now.AddMinutes(-2),
                new[]
                {
                    new FlowStageNode("hear", "听到口令", "done", 95, "小爱识别：播放林渡的夜渡青溪"),
                    new FlowStageNode("library", "检索曲库", "arrived", 42, "命中飞牛音乐 FLAC 96kHz/24bit"),
                    new FlowStageNode("online", "线上兜底", "skipped", 0, "曲库已命中，跳过线上源"),
                    new FlowStageNode("hush", "静音压制", "done", 310, "普通静音 + 停止小爱原答复"),
                    new FlowStageNode("stream", "推送取流", "done", 240, "音箱已拉取短期流令牌"),
                    new FlowStageNode("confirm", "回读确认", "done", 155, "状态回读确认正在播放")
                })
        };

        _tvs = new List<TvPairedDevice>
        {
            new("tv-living-oled", "客厅 OLED 电视", true, "2026-12-01", "playing", "夜渡青溪", "林渡", 42, "loop"),
            new("tv-bedroom-proj", "卧室投影仪", false, "2026-11-18", "idle", null, null, 35, "shuffle")
        };

        _casts = new List<CastOutputDevice>
        {
            new("dlna-hifi-01", "书房数播功放 (DLNA)", "dlna", "WiiM Ultra", true, true, true),
            new("cast-home-02", "餐厅 Chromecast Audio", "chromecast", "Chromecast Audio", false, true, true)
        };

        _missing = new List<MissingTrackItem>
        {
            new("m-1", "青石巷雨夜 (Live)", "林渡", "客厅 Sound Pro", 4, DateTimeOffset.Now.AddHours(-3), "线上播过，曲库尚缺"),
            new("m-2", "山海间 · 器乐版", "沉舟乐队", "书房小爱 Play", 2, DateTimeOffset.Now.AddDays(-1), "线上播过，曲库尚缺")
        };

        _libSources = new List<LibrarySourceItem>
        {
            new("feiniu", "feiniu", "飞牛音乐", "http://192.168.1.18:5666", true, 1, 1842, "已连接"),
            new("navidrome", "navidrome", "Navidrome", "http://192.168.1.18:4533", true, 2, 920, "已连接"),
            new("files", "folder", "音乐文件夹", "/music", true, 3, 416, "已开启")
        };

        _onlineSources = new List<OnlineSourceItem>
        {
            new("kuwo", "酷我音乐", true, 1, false, "正常 · 成功 48 次 · 140ms", 48, 0, 140),
            new("kugou", "酷狗音乐", true, 2, false, "正常 · 成功 29 次 · 185ms", 29, 1, 185),
            new("migu", "咪咕音乐", true, 3, false, "正常 · 成功 15 次 · 210ms", 15, 0, 210),
            new("netease", "网易云音乐", true, 4, true, "已扫码登录 · 正常", 64, 0, 118)
        };

        _subsonics = new List<SubsonicServerItem>
        {
            new("sub-1", "subsonic-sub-1", "书房镜像站", "http://192.168.1.20:4533", "demo", "navidrome", true, false, false, true, "在线")
        };

        _webhooks = new List<WebhookTargetItem>
        {
            new("hk-1", "家庭飞书群播报", "feishu", "https://open.feishu.cn/open-apis/bot/v2/hook/demo", true, new[] { "song.started", "song.missing" }, "最近推送成功 (200)"),
            new("hk-2", "通用 Webhook 归档", "generic", "https://hooks.example.local/trackferry", false, new[] { "command", "song.failed" }, "已暂停")
        };

        _listening = new ListeningSettings(true, 1000, true, 5000, 5, true, "00:00", "07:00", true, "Asia/Shanghai", 480);
        _playing = new PlayingSettings(false, "library", 3);
        _acquireSettings = new AcquireSettingsModel(true, true, true, "download", "", "artist_dir", "lossless", "skip", true, true, false, true, false);
        _commentsSettings = new CommentsSettingsModel(true, true);
    }

    public Task<ServerSessionInfo> GetSessionAsync(CancellationToken ct = default)
        => Task.FromResult(new ServerSessionInfo(true, false, "v1.20.0-sandbox", BaseUrl));

    public Task<ApiActionResult> LoginAsync(string password, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "演示模式已免密登录。"));

    public Task<ApiActionResult> LogoutAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已退出演示会话。"));

    public Task<IReadOnlyList<SpeakerDevice>> GetSpeakersAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<SpeakerDevice>>(_speakers.ToList());

    public Task<ApiActionResult> SyncSpeakersFromXiaomiAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, $"已从小米账号同步 {_speakers.Count} 台音箱（演示模式）。"));

    public Task<ApiActionResult> UpdateSpeakerModeAsync(string deviceId, string mode, CancellationToken ct = default)
    {
        var idx = _speakers.FindIndex(s => s.DeviceId == deviceId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到该音箱。"));
        _speakers[idx] = _speakers[idx] with { Mode = mode };
        return Task.FromResult(new ApiActionResult(true, $"已将「{_speakers[idx].Name}」接入模式切换为 {mode}。"));
    }

    public Task<ApiActionResult> UpdateSpeakerOptionsAsync(string deviceId, string hushMode, bool losslessToMp3, CancellationToken ct = default)
    {
        var idx = _speakers.FindIndex(s => s.DeviceId == deviceId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到该音箱。"));
        _speakers[idx] = _speakers[idx] with { HushMode = hushMode, LosslessToMp3 = losslessToMp3 };
        return Task.FromResult(new ApiActionResult(true, $"已更新「{_speakers[idx].Name}」压制策略与转码选项。"));
    }

    public Task<ApiActionResult> UpdateSpeakerCoverAudioIdAsync(string deviceId, string coverAudioId, CancellationToken ct = default)
    {
        var idx = _speakers.FindIndex(s => s.DeviceId == deviceId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到该音箱。"));
        _speakers[idx] = _speakers[idx] with { CoverAudioId = coverAudioId.Trim() };
        return Task.FromResult(new ApiActionResult(true, "已更新带屏默认封面 audio_id（演示模式）。"));
    }

    public async Task<ApiActionResult> TestSpeakerTakeoverAsync(string deviceId, CancellationToken ct = default)
    {
        var spk = _speakers.FirstOrDefault(s => s.DeviceId == deviceId);
        if (spk is null) return new ApiActionResult(false, "未找到该音箱。");
        await SimulateVoiceCommandAsync(deviceId, "接管测试：播放夜渡青溪", ct);
        return new ApiActionResult(true, $"已向「{spk.Name}」下发接管测试流（演示模式）。");
    }

    public Task<StereoPairsOverview> GetStereoPairsAsync(CancellationToken ct = default)
        => Task.FromResult(new StereoPairsOverview(_stereoPairs.ToList(), true));

    public Task<(bool Ok, StereoPairModel? Pair, string Message)> SaveStereoPairAsync(StereoPairDraftModel draft, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(draft.LeadDeviceId) || string.IsNullOrWhiteSpace(draft.PeerDeviceId) || draft.LeadDeviceId == draft.PeerDeviceId)
            return Task.FromResult<(bool, StereoPairModel?, string)>((false, null, "请选择两台不同的音箱。"));
        var conflict = _stereoPairs.Any(p => p.Id != draft.Id && (p.LeadDeviceId == draft.LeadDeviceId || p.PeerDeviceId == draft.LeadDeviceId || p.LeadDeviceId == draft.PeerDeviceId || p.PeerDeviceId == draft.PeerDeviceId));
        if (conflict)
            return Task.FromResult<(bool, StereoPairModel?, string)>((false, null, "其中一台音箱已在其他立体声组合中。"));
        var lead = _speakers.FirstOrDefault(s => s.DeviceId == draft.LeadDeviceId);
        var peer = _speakers.FirstOrDefault(s => s.DeviceId == draft.PeerDeviceId);
        var id = string.IsNullOrWhiteSpace(draft.Id) ? $"stereo-{Guid.NewGuid():N}"[..15] : draft.Id!;
        var method = draft.PlayApi switch { "url" => "player_play_url", "music_type" => "player_play_music (MUSIC)", "music" => "player_play_music", _ => "" };
        var saved = new StereoPairModel(
            Id: id,
            Name: string.IsNullOrWhiteSpace(draft.Name) ? $"{lead?.Name ?? "客厅"} 立体声" : draft.Name.Trim(),
            LeadDeviceId: draft.LeadDeviceId,
            PeerDeviceId: draft.PeerDeviceId,
            PlayApi: draft.PlayApi,
            PlayApiMethod: method,
            Verified: draft.Verified,
            LeadName: lead?.Name ?? draft.LeadDeviceId,
            PeerName: peer?.Name ?? draft.PeerDeviceId,
            LeadHardware: lead?.Hardware ?? "",
            PeerHardware: peer?.Hardware ?? "",
            LeadMode: lead?.Mode ?? "takeover",
            PeerMode: peer?.Mode ?? "takeover",
            LeadOnline: lead?.Presence == "online",
            PeerOnline: peer?.Presence == "online");
        var idx = _stereoPairs.FindIndex(p => p.Id == id);
        if (idx >= 0) _stereoPairs[idx] = saved; else _stereoPairs.Add(saved);
        return Task.FromResult<(bool, StereoPairModel?, string)>((true, saved, $"已启用「{saved.Name}」（演示模式）。"));
    }

    public Task<ApiActionResult> DeleteStereoPairAsync(string pairId, CancellationToken ct = default)
    {
        var removed = _stereoPairs.RemoveAll(p => p.Id == pairId) > 0;
        return Task.FromResult(new ApiActionResult(removed, removed ? "已解散立体声组合（演示模式）。" : "找不到这个立体声组合。"));
    }

    public Task<(bool Ok, StereoTestRunModel? Run, string Message)> TestStereoPairAsync(
        string deviceId,
        string? peerDeviceId,
        string playApi,
        string source = "stereo_tone",
        CancellationToken ct = default)
    {
        var spk = _speakers.FirstOrDefault(s => s.DeviceId == deviceId);
        var id = Interlocked.Increment(ref _nextStereoTestId);
        var run = new StereoTestRunModel(
            Id: id,
            DeviceId: deviceId,
            DeviceName: spk?.Name ?? deviceId,
            Outcome: "confirmed",
            Detail: $"演示模式：已按 {playApi} 路线向「{spk?.Name ?? deviceId}」下发{(source == "library" ? "曲库随机歌曲" : "左右声道测试音")}。",
            Steps: new[] { $"✓ 推送音频：{playApi}", "✓ 音箱取流：已拉取测试流" });
        return Task.FromResult<(bool, StereoTestRunModel?, string)>((true, run, "已发送立体声专项测试（演示模式）。"));
    }

    public Task<(IReadOnlyList<StereoTestRunModel> Runs, bool StreamReady)> GetTakeoverRunsAsync(int limit = 30, CancellationToken ct = default)
        => Task.FromResult<(IReadOnlyList<StereoTestRunModel>, bool)>((Array.Empty<StereoTestRunModel>(), true));

    public Task<ApiActionResult> SendSpeakerControlAsync(string deviceId, string action, int? volume = null, CancellationToken ct = default, long? positionMs = null)
    {
        var idx = _speakers.FindIndex(s => s.DeviceId == deviceId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到该音箱。"));
        var cur = _speakers[idx];
        _speakers[idx] = action switch
        {
            "play" => cur with { IsPlaying = true },
            "pause" or "stop" => cur with { IsPlaying = false },
            "volume" when volume.HasValue => cur with { Volume = Math.Clamp(volume.Value, 0, 100) },
            _ => cur
        };
        return Task.FromResult(new ApiActionResult(true, $"已向「{cur.Name}」发送指令：{action}"));
    }

    public async Task<ApiActionResult> PlayTrackOnSpeakerAsync(string deviceId, TrackItem track, CancellationToken ct = default)
    {
        var idx = _speakers.FindIndex(s => s.DeviceId == deviceId);
        if (idx < 0) return new ApiActionResult(false, "未找到该音箱。");
        _speakers[idx] = _speakers[idx] with { CurrentTrackTitle = track.Title, CurrentTrackArtist = track.ArtistName, IsPlaying = true };
        await SimulateVoiceCommandAsync(deviceId, $"桌面端推送：{track.ArtistName} - {track.Title}", ct);
        return new ApiActionResult(true, $"已将《{track.Title}》渡往「{_speakers[idx].Name}」。");
    }

    public Task<IReadOnlyList<SpeakerAlarm>> GetAlarmsAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<SpeakerAlarm>>(_alarms.ToList());

    public Task<ApiActionResult> ToggleAlarmAsync(long alarmId, bool enabled, CancellationToken ct = default)
    {
        var idx = _alarms.FindIndex(a => a.Id == alarmId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到闹钟。"));
        _alarms[idx] = _alarms[idx] with { Enabled = enabled };
        return Task.FromResult(new ApiActionResult(true, enabled ? "闹钟已开启。" : "闹钟已关闭。"));
    }

    public Task<ApiActionResult> CreateAlarmAsync(string name, string deviceId, int hour, int minute, string repeatKind, string sourceLabel, int volume, CancellationToken ct = default, int weekdaysMask = 0b0111110, string sourceKind = "favorites", bool shuffle = true, string endMode = "duration", int endValue = 30, bool restoreVolume = true, bool fallbackTone = true, string conflictMode = "interrupt", string sourceRef = "")
    {
        var spk = _speakers.FirstOrDefault(s => s.DeviceId == deviceId);
        var alarm = new SpeakerAlarm(_nextAlarmId++, string.IsNullOrWhiteSpace(name) ? "新音乐闹钟" : name.Trim(), true, deviceId, spk?.Name ?? "客厅 Sound Pro", Math.Clamp(hour, 0, 23), Math.Clamp(minute, 0, 59), repeatKind, sourceKind, string.IsNullOrWhiteSpace(sourceLabel) ? "我的收藏" : sourceLabel, Math.Clamp(volume, 5, 100), restoreVolume, shuffle, $"下次响铃 {hour:00}:{minute:00}", null, weekdaysMask, endMode, endValue, conflictMode, fallbackTone, sourceRef);
        _alarms.Insert(0, alarm);
        return Task.FromResult(new ApiActionResult(true, $"已创建音乐闹钟「{alarm.Name}」。"));
    }

    public Task<ApiActionResult> UpdateAlarmAsync(long alarmId, AlarmDraftModel draft, CancellationToken ct = default)
    {
        var idx = _alarms.FindIndex(a => a.Id == alarmId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到闹钟。"));
        var spk = _speakers.FirstOrDefault(s => s.DeviceId == draft.DeviceId);
        _alarms[idx] = new SpeakerAlarm(alarmId, draft.Name, draft.Enabled, draft.DeviceId, spk?.Name ?? _alarms[idx].DeviceName, draft.Hour, draft.Minute, draft.RepeatKind, draft.SourceKind, draft.SourceLabel, draft.Volume, draft.RestoreVolume, draft.Shuffle, $"下次响铃 {draft.Hour:00}:{draft.Minute:00}", null, draft.WeekdaysMask, draft.EndMode, draft.EndValue, draft.ConflictMode, draft.FallbackTone, draft.SourceRef);
        return Task.FromResult(new ApiActionResult(true, $"已更新闹钟「{draft.Name}」。"));
    }

    public Task<ApiActionResult> DeleteAlarmAsync(long alarmId, CancellationToken ct = default)
    {
        _alarms.RemoveAll(a => a.Id == alarmId);
        return Task.FromResult(new ApiActionResult(true, "已删除闹钟。"));
    }

    public Task<ApiActionResult> TestAlarmAsync(long alarmId, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已向音箱发送闹钟试响（演示模式）。"));

    public Task<ApiActionResult> StopAlarmAsync(long alarmId, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已停止当前响铃（演示模式）。"));

    public Task<ApiActionResult> SnoozeAlarmAsync(long alarmId, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已延后 5 分钟再次响铃（演示模式）。"));

    public Task<ApiActionResult> RefreshAlarmCalendarAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已刷新 2026 年中国法定节假日调休日历（演示模式）。"));

    public Task<AiModeConfig> GetAiConfigAsync(CancellationToken ct = default) => Task.FromResult(_aiConfig);

    public Task<ApiActionResult> SaveAiConfigAsync(AiModeConfig config, string? apiKey = null, string? speechApiKey = null, CancellationToken ct = default)
    {
        _aiConfig = config with
        {
            HasApiKey = config.HasApiKey || !string.IsNullOrWhiteSpace(apiKey),
            SpeechHasKey = config.SpeechHasKey || !string.IsNullOrWhiteSpace(speechApiKey)
        };
        return Task.FromResult(new ApiActionResult(true, "AI 问答配置已保存（演示模式）。"));
    }

    public Task<IReadOnlyList<string>> FetchAiModelsAsync(string kind, string url, string? apiKey = null, bool hasKey = false, CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<string>>(new[] { "deepseek-chat", "deepseek-reasoner", "gpt-4o-mini", "claude-3-7-sonnet", "gemini-2.5-flash" });

    public Task<IReadOnlyList<AiHistoryItem>> GetAiHistoryAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<AiHistoryItem>>(_aiHistory.ToList());

    public Task<string?> GetAiTurnDetailAsync(long turnId, CancellationToken ct = default)
    {
        var item = _aiHistory.FirstOrDefault(h => h.Id == turnId);
        return Task.FromResult(item is null ? null : $"问：{item.Question}\n答：{item.Answer}\n模型：{item.Model} · {item.LatencyMs} ms");
    }

    public Task<ApiActionResult> AskAiDemoAsync(string question, string deviceName, AiModeConfig? draft = null, string? apiKey = null, CancellationToken ct = default)
    {
        var model = draft?.Model ?? _aiConfig.Model;
        var reply = $"（{model} 演示回复）黑胶底噪主要来自唱针与唱片纹路摩擦的机械热噪声、静电微粒和唱放前级增益底噪。";
        _aiHistory.Insert(0, new AiHistoryItem(_nextAiId++, string.IsNullOrWhiteSpace(deviceName) ? "客厅 Sound Pro" : deviceName, question, reply, model, 490, DateTimeOffset.Now));
        return Task.FromResult(new ApiActionResult(true, $"[0.49s] {reply}"));
    }

    public Task<ApiActionResult> PreviewAiMusicAsync(string clue, string deviceId, AiModeConfig? draft = null, string? apiKey = null, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, $"命中候选：《遇见》- 孙燕姿 (library)。根据线索「{clue}」已定位曲库版本（演示模式）。"));

    public Task<ApiActionResult> PreviewAiVoiceAsync(AiModeConfig draft, string text, string deviceId, string? speechApiKey = null, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, string.IsNullOrWhiteSpace(deviceId) ? "已在演示模式下生成试听语音。" : "已送到音箱试听（演示模式）。"));

    public Task<(bool Ok, string Message, byte[]? AudioBytes, string? ContentType)> PreviewAiVoiceWithAudioAsync(AiModeConfig draft, string text, string deviceId, string? speechApiKey = null, CancellationToken ct = default)
        => Task.FromResult<(bool, string, byte[]?, string?)>((true, string.IsNullOrWhiteSpace(deviceId) ? "演示模式无 TTS 音频流，连接真实服务器后可在本机直接出声试听。" : "已送到音箱试听（演示模式）。", null, null));

    public Task<RemotePlaybackSnapshotModel?> GetRemotePlaybackSnapshotAsync(OutputTargetKind targetKind, string targetId, int want = ListRules.Page, CancellationToken ct = default)
    {
        if (targetKind is OutputTargetKind.AndroidTv or OutputTargetKind.DlnaRenderer)
        {
            var tv = _tvs.FirstOrDefault(t => t.Id == targetId);
            if (tv is null) return Task.FromResult<RemotePlaybackSnapshotModel?>(null);
            return Task.FromResult<RemotePlaybackSnapshotModel?>(new RemotePlaybackSnapshotModel(
                !string.IsNullOrWhiteSpace(tv.CurrentTitle),
                tv.CurrentTitle,
                tv.CurrentArtist,
                tv.Phase == "playing",
                45000,
                240000,
                tv.Volume,
                Array.Empty<TrackItem>()));
        }
        var sp = _speakers.FirstOrDefault(s => s.DeviceId == targetId);
        if (sp is null) return Task.FromResult<RemotePlaybackSnapshotModel?>(null);
        return Task.FromResult<RemotePlaybackSnapshotModel?>(new RemotePlaybackSnapshotModel(
            !string.IsNullOrWhiteSpace(sp.CurrentTrackTitle),
            sp.CurrentTrackTitle,
            sp.CurrentTrackArtist,
            sp.IsPlaying,
            32000,
            248000,
            sp.Volume,
            Array.Empty<TrackItem>()));
    }

    public Task<SongTech?> GetSongTechAsync(string trackId, CancellationToken ct = default) => Task.FromResult<SongTech?>(null);

    public Task<IReadOnlyList<CommandFlowRecord>> GetRecentFlowsAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<CommandFlowRecord>>(_flows.ToList());

    public Task<CommandFlowRecord> SimulateVoiceCommandAsync(string deviceId, string spokenText, CancellationToken ct = default)
    {
        var spk = _speakers.FirstOrDefault(s => s.DeviceId == deviceId) ?? _speakers[0];
        var record = new CommandFlowRecord($"f-{_nextFlowSeq++}", spk.DeviceId, spk.Name, spokenText, $"点歌解析：{spokenText}", "takeover", "library", spokenText.Replace("播放", "").Trim(), "曲库命中", "已确认播放", 760, DateTimeOffset.Now,
            new[] { new FlowStageNode("hear", "听到口令", "done", 88, $"识别来源：{spk.Name}"), new FlowStageNode("library", "检索曲库", "arrived", 36, "曲库命中") });
        _flows.Insert(0, record);
        LiveFlowReceived?.Invoke(this, record);
        return Task.FromResult(record);
    }

    public Task StartLiveStreamAsync(CancellationToken ct = default) => Task.CompletedTask;
    public void StopLiveStream() { }

    public Task<IReadOnlyList<TvPairedDevice>> GetTvDevicesAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<TvPairedDevice>>(_tvs.ToList());

    public Task<ApiActionResult> PairTvByCodeAsync(string pairCode, string alias, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(pairCode)) return Task.FromResult(new ApiActionResult(false, "请输入 6 位配对码。"));
        var name = string.IsNullOrWhiteSpace(alias) ? $"Android TV ({pairCode.Trim()})" : alias.Trim();
        _tvs.Insert(0, new TvPairedDevice($"tv-{Guid.NewGuid():N}"[..10], name, true, DateTime.Now.ToString("yyyy-MM-dd"), "idle", null, null, 40, "loop"));
        return Task.FromResult(new ApiActionResult(true, $"已配对电视「{name}」（演示模式）。"));
    }

    public Task<ApiActionResult> RenameTvDeviceAsync(string tvId, string newName, CancellationToken ct = default)
    {
        var idx = _tvs.FindIndex(t => t.Id == tvId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到电视设备。"));
        _tvs[idx] = _tvs[idx] with { Name = newName.Trim() };
        return Task.FromResult(new ApiActionResult(true, $"已改名为「{newName.Trim()}」。"));
    }

    public Task<ApiActionResult> RevokeTvDeviceAsync(string tvId, CancellationToken ct = default)
    {
        _tvs.RemoveAll(t => t.Id == tvId);
        return Task.FromResult(new ApiActionResult(true, "已撤销该电视配对。"));
    }

    public Task<ApiActionResult> SendTvCommandAsync(string tvId, string action, int? volume = null, long? positionMs = null, CancellationToken ct = default)
    {
        var idx = _tvs.FindIndex(t => t.Id == tvId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到该电视设备。"));
        var cur = _tvs[idx];
        _tvs[idx] = action switch
        {
            "play" => cur with { Phase = "playing" },
            "pause" => cur with { Phase = "paused" },
            "stop" => cur with { Phase = "idle" },
            "volume" when volume.HasValue => cur with { Volume = Math.Clamp(volume.Value, 0, 100) },
            _ => cur
        };
        return Task.FromResult(new ApiActionResult(true, $"已遥控电视「{cur.Name}」执行 {action}。"));
    }

    public Task<IReadOnlyList<CastOutputDevice>> GetCastDevicesAsync(bool rescan = false, CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<CastOutputDevice>>(_casts.ToList());

    public Task<ApiActionResult> ToggleCastDeviceAsync(string castId, bool enabled, CancellationToken ct = default)
    {
        var idx = _casts.FindIndex(c => c.Id == castId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到投放设备。"));
        _casts[idx] = _casts[idx] with { Enabled = enabled };
        return Task.FromResult(new ApiActionResult(true, enabled ? $"已启用「{_casts[idx].Name}」。" : $"已停用「{_casts[idx].Name}」。"));
    }

    public Task<IReadOnlyList<MissingTrackItem>> GetMissingTracksAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<MissingTrackItem>>(_missing.ToList());

    public Task<ApiActionResult> AcquireTrackToLibraryAsync(string title, string artist, string? onlineKey = null, CancellationToken ct = default)
    {
        _missing.RemoveAll(m => string.Equals(m.Title, title, StringComparison.OrdinalIgnoreCase));
        return Task.FromResult(new ApiActionResult(true, $"已提交《{title} - {artist}》转存任务（演示模式）。"));
    }

    public Task<ApiActionResult> AcquireTrackForPlaylistsAsync(TrackItem track, IReadOnlyList<string> playlistIds, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, $"已提交《{track.Title}》转存并写入 {playlistIds.Count} 个歌单（演示模式）。"));

    public Task<(bool Ok, PlaylistItem? Created, string Message)> CreateServerPlaylistAsync(string name, string source = "local", CancellationToken ct = default)
    {
        var pl = new PlaylistItem($"pl-{Guid.NewGuid():N}"[..10], name.Trim(), source == "local" ? "TrackFerry 本地歌单" : $"来自 {source}", null, 0x2F7F8A, Array.Empty<string>(), null, TimeSpan.Zero, null, 0, source, false);
        return Task.FromResult<(bool, PlaylistItem?, string)>((true, pl, $"已创建歌单「{pl.Name}」（演示模式）。"));
    }

    public Task<ApiActionResult> AddTrackToServerPlaylistsAsync(IReadOnlyList<string> playlistIds, TrackItem track, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, $"已将《{track.Title}》加入所选歌单（演示模式）。"));

    public Task<IReadOnlyList<ChartPlatformInfo>> GetChartPlatformsAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<ChartPlatformInfo>>(new[]
        {
            new ChartPlatformInfo("netease", "网易云", true, new[] { new ChartMetaInfo("netease", "hot", "热歌榜"), new ChartMetaInfo("netease", "new", "新歌榜"), new ChartMetaInfo("netease", "soar", "飙升榜") }),
            new ChartPlatformInfo("qq", "QQ 音乐", true, new[] { new ChartMetaInfo("qq", "hot", "热歌榜"), new ChartMetaInfo("qq", "new", "新歌榜") }),
            new ChartPlatformInfo("kuwo", "酷我", true, new[] { new ChartMetaInfo("kuwo", "hot", "热歌榜") }),
            new ChartPlatformInfo("kugou", "酷狗", true, new[] { new ChartMetaInfo("kugou", "hot", "TOP500") })
        });

    public Task<IReadOnlyList<ChartDetailInfo>> GetChartsOfPlatformAsync(string platform, CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<ChartDetailInfo>>(new[]
        {
            new ChartDetailInfo(platform, "hot", "热歌榜", null, 10, 6, 4, null),
            new ChartDetailInfo(platform, "new", "新歌榜", null, 10, 5, 5, null)
        });

    public Task<IReadOnlyList<TrackItem>> GetFollowTracksAsync(CancellationToken ct = default) =>
        Task.FromResult<IReadOnlyList<TrackItem>>(Array.Empty<TrackItem>());

    public Task<IReadOnlyList<TrackItem>> GetChartTracksAsync(string platform, string chartKey, CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<TrackItem>>(Array.Empty<TrackItem>());

    public Task<ApiActionResult> SaveChartAsPlaylistAsync(string platform, string chartKey, string name = "", CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, $"已将榜单保存为歌单「{(string.IsNullOrWhiteSpace(name) ? $"{platform}-{chartKey}" : name)}」（演示模式）。"));

    public Task<ApiActionResult> SetCommandNativeNoteAsync(long commandId, string note, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, $"已标记该条口令的小爱反应为「{note}」（演示模式）。"));

    public Task<(bool Ok, string Summary, string Detail)> ExplainVoiceIntentAsync(string spokenText, CancellationToken ct = default)
        => Task.FromResult((true, $"点歌解析：{spokenText}", "演示模式 · 连接真实服务器后将调用 POST /api/intent 实时解析"));

    public Task<IReadOnlyList<VoiceCommandGuide>> GetRemoteVoiceGuidesAsync(CancellationToken ct = default)
        => Task.FromResult(GetVoiceCommandGuides());

    public Task<ServerSettingsSnapshot> GetServerSettingsAsync(CancellationToken ct = default)
    {
        var storage = new StorageOverviewModel(
            "/data", 128L * 1024 * 1024 * 1024, "/cache", "mount", 64L * 1024 * 1024 * 1024, false,
            _cacheLimitMb, 2534030704, _autoCacheOnline, 1980000000, 162, "cache", true, "cache", true,
            new[]
            {
                new StoragePartItem("mp3", "/cache/mp3", 380000000, 46, true, "cache", true),
                new StoragePartItem("covers", "/data/covers", 120000000, 610, true, "data", false),
                new StoragePartItem("thumbs", "/data/thumbs", 42000000, 610, true, "data", false),
                new StoragePartItem("db", "/data/trackferry.db", 12030704, 1, false, "data", false)
            });

        var acquire = new AcquireOverviewModel(
            _acquireSettings, true, true, true, "/downloads", "download",
            new[] { new AcquirePlaceItem("download", "默认下载目录 (/downloads)", "/downloads", "已挂载可写", true, true, 92L * 1024 * 1024 * 1024) },
            14, 480_000_000, false, null);

        return Task.FromResult(new ServerSettingsSnapshot(
            _xiaomi, _libSources.ToList(), _onlineSources.ToList(), _webhooks.ToList(),
            _publicBaseUrl, _cacheLimitMb < 0 ? -1 : Math.Max(1, _cacheLimitMb / 1024), 2.36, _autoCacheOnline,
            _haEnabled, _haEnabled ? 1 : 0, "v1.20.0", "v1.20.0", false,
            _cacheLimitMb, _haHasToken, _listsHome, true, _onlineQuality, _castMp3, true, _fillMetaOn,
            _everyMinutes, _folderEnabled, true, null, "/music", false, _feiniuEnabled,
            _feiniu, _mediaServers.ToList(), _subsonics.ToList(), _listening, _playing, acquire,
            _commentsSettings, storage, _deviceName, _updateProxy, null, _neteaseLinked, _neteaseName, true));
    }

    public Task<ApiActionResult> ToggleLibrarySourceAsync(string sourceId, bool enabled, CancellationToken ct = default)
    {
        if (sourceId is "folder" or "files") _folderEnabled = enabled;
        if (sourceId == "feiniu") _feiniuEnabled = enabled;
        var idx = _libSources.FindIndex(s => s.Id == sourceId || s.Kind == sourceId);
        if (idx >= 0) _libSources[idx] = _libSources[idx] with { Enabled = enabled, StatusText = enabled ? "已开启" : "已停用" };
        return Task.FromResult(new ApiActionResult(true, $"已{(enabled ? "开启" : "关闭")}曲库来源「{sourceId}」（演示模式）。"));
    }

    public Task<ApiActionResult> SaveLibraryOrderAsync(IReadOnlyList<string> order, CancellationToken ct = default)
    {
        var map = _libSources.ToDictionary(s => s.Id, StringComparer.OrdinalIgnoreCase);
        var next = new List<LibrarySourceItem>();
        var idx = 1;
        foreach (var id in order)
        {
            if (map.TryGetValue(id, out var item)) next.Add(item with { Order = idx++ });
        }
        foreach (var rest in _libSources.Where(s => !order.Contains(s.Id, StringComparer.OrdinalIgnoreCase)))
        {
            next.Add(rest with { Order = idx++ });
        }
        _libSources.Clear();
        _libSources.AddRange(next);
        return Task.FromResult(new ApiActionResult(true, "曲库来源优先顺序已保存（演示模式）。"));
    }

    public Task<ApiActionResult> SaveLibraryEveryMinutesAsync(int minutes, CancellationToken ct = default)
    {
        _everyMinutes = minutes;
        return Task.FromResult(new ApiActionResult(true, minutes <= 0 ? "已关闭定时扫描（演示模式）。" : $"定时扫描已设为每 {minutes} 分钟（演示模式）。"));
    }

    public Task<ApiActionResult> TriggerLibrarySyncAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已触发曲库增量同步（演示模式）。"));

    public Task<ApiActionResult> ForgetEmptyFolderAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已清掉来自音乐文件夹的曲目记录（演示模式）。"));

    public Task<IReadOnlyList<FeiniuDiscoveredServer>> DiscoverFeiniuAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<FeiniuDiscoveredServer>>(new[] { new FeiniuDiscoveredServer("http://192.168.1.18:5666", "NAS 飞牛音乐", "1.4.2", false) });

    public Task<ApiActionResult> LinkFeiniuAsync(string baseUrl, string user, string password, string code, CancellationToken ct = default)
    {
        _feiniu = _feiniu with { Linked = true, BaseUrl = baseUrl.Trim(), User = user.Trim() };
        return Task.FromResult(new ApiActionResult(true, $"已连接飞牛音乐：{baseUrl.Trim()}（演示模式）。"));
    }

    public Task<ApiActionResult> UnlinkFeiniuAsync(CancellationToken ct = default)
    {
        _feiniu = _feiniu with { Linked = false };
        return Task.FromResult(new ApiActionResult(true, "已断开飞牛音乐（演示模式）。"));
    }

    public Task<ApiActionResult> LinkMediaServerAsync(string kind, string url, string user, string? password = null, string? apiKey = null, CancellationToken ct = default)
    {
        var idx = _mediaServers.FindIndex(m => string.Equals(m.Kind, kind, StringComparison.OrdinalIgnoreCase));
        if (idx >= 0) _mediaServers[idx] = _mediaServers[idx] with { Linked = true, Ready = true, Url = url.Trim(), User = user.Trim(), UsesKey = !string.IsNullOrWhiteSpace(apiKey) };
        return Task.FromResult(new ApiActionResult(true, $"已连接 {kind} 曲库服务器（演示模式）。"));
    }

    public Task<ApiActionResult> UnlinkMediaServerAsync(string kind, CancellationToken ct = default)
    {
        var idx = _mediaServers.FindIndex(m => string.Equals(m.Kind, kind, StringComparison.OrdinalIgnoreCase));
        if (idx >= 0) _mediaServers[idx] = _mediaServers[idx] with { Linked = false, Ready = false };
        return Task.FromResult(new ApiActionResult(true, $"已断开 {kind} 连接（演示模式）。"));
    }

    public Task<ApiActionResult> SetListsHomeAsync(string home, CancellationToken ct = default)
    {
        _listsHome = home;
        return Task.FromResult(new ApiActionResult(true, home == "server" ? "新歌单默认位置已改为曲库服务器（演示模式）。" : "新歌单默认位置已改为 TrackFerry（演示模式）。"));
    }

    public Task<ApiActionResult> CopyListsFromServerAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "演示模式：本地收藏与歌单已同步。"));

    public Task<ApiActionResult> SetOnlineQualityAsync(string quality, CancellationToken ct = default)
    {
        _onlineQuality = quality;
        return Task.FromResult(new ApiActionResult(true, quality == "standard" ? "线上音质已设为省流量（演示模式）。" : "线上音质已设为要最高（演示模式）。"));
    }

    public Task<ApiActionResult> SetCastMp3Async(bool mp3, CancellationToken ct = default)
    {
        _castMp3 = mp3;
        return Task.FromResult(new ApiActionResult(true, mp3 ? "投屏已设为转 MP3（演示模式）。" : "投屏已设为原文件（演示模式）。"));
    }

    public Task<ApiActionResult> SetFillMetaAsync(bool on, CancellationToken ct = default)
    {
        _fillMetaOn = on;
        return Task.FromResult(new ApiActionResult(true, on ? "已开启补全封面和歌词（演示模式）。" : "已关闭补全封面和歌词（演示模式）。"));
    }

    public Task<ApiActionResult> SaveListeningSettingsAsync(ListeningSettings settings, CancellationToken ct = default)
    {
        _listening = settings;
        return Task.FromResult(new ApiActionResult(true, "听歌识别设置已保存（演示模式）。"));
    }

    public Task<ApiActionResult> SavePlayingSettingsAsync(PlayingSettings settings, CancellationToken ct = default)
    {
        _playing = settings;
        return Task.FromResult(new ApiActionResult(true, "连续播放设置已保存（演示模式）。"));
    }

    public Task<ApiActionResult> TriggerXiaomiQrLoginAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "演示模式：请连接真实服务器以使用米家实时二维码登录。"));

    public Task<QrLoginSession?> StartXiaomiQrAsync(CancellationToken ct = default)
        => Task.FromResult<QrLoginSession?>(new QrLoginSession("demo", "failed", "", null, "演示模式下无法生成真实小米登录二维码，请先连接真实 TrackFerry 服务器。"));

    public Task<QrLoginSession?> PollXiaomiQrAsync(CancellationToken ct = default) => Task.FromResult<QrLoginSession?>(null);

    public Task<ApiActionResult> CancelXiaomiQrAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已取消。"));

    public Task<XiaomiPasswordLoginStatus?> StartXiaomiPasswordLoginAsync(string account, string password, CancellationToken ct = default)
        => Task.FromResult<XiaomiPasswordLoginStatus?>(new XiaomiPasswordLoginStatus("demo", "linked", account, "演示模式已模拟关联成功。"));

    public Task<XiaomiPasswordLoginStatus?> SubmitXiaomiCaptchaAsync(string code, CancellationToken ct = default)
        => Task.FromResult<XiaomiPasswordLoginStatus?>(new XiaomiPasswordLoginStatus("demo", "linked", "", "验证通过（演示模式）。"));

    public Task<XiaomiPasswordLoginStatus?> RefreshXiaomiCaptchaAsync(CancellationToken ct = default)
        => Task.FromResult<XiaomiPasswordLoginStatus?>(new XiaomiPasswordLoginStatus("demo", "captcha", "", "已刷新验证码（演示模式）。"));

    public Task<XiaomiPasswordLoginStatus?> SubmitXiaomiVerifyAsync(string code, CancellationToken ct = default)
        => Task.FromResult<XiaomiPasswordLoginStatus?>(new XiaomiPasswordLoginStatus("demo", "linked", "", "二次验证通过（演示模式）。"));

    public Task<ApiActionResult> UnlinkXiaomiAsync(CancellationToken ct = default)
    {
        _xiaomi = _xiaomi with { Linked = false, Nickname = "未连接", DeviceCount = 0 };
        return Task.FromResult(new ApiActionResult(true, "已解除小米账号关联（演示模式）。"));
    }

    public Task<ApiActionResult> SavePublicUrlAsync(string url, CancellationToken ct = default)
    {
        _publicBaseUrl = url.Trim();
        return Task.FromResult(new ApiActionResult(true, $"音箱取歌地址已保存：{_publicBaseUrl}（演示模式）。"));
    }

    public Task<ApiActionResult> ClearPublicUrlAsync(CancellationToken ct = default)
    {
        _publicBaseUrl = "";
        return Task.FromResult(new ApiActionResult(true, "已恢复成安装时的自动检测地址（演示模式）。"));
    }

    public Task<PublicUrlCheckResult> CheckPublicUrlAsync(string url, CancellationToken ct = default)
        => Task.FromResult(new PublicUrlCheckResult(true, url, null, 200, "演示模式：回连正常", 18));

    public Task<ApiActionResult> ToggleOnlineSourceAsync(string sourceId, bool enabled, CancellationToken ct = default)
    {
        var idx = _onlineSources.FindIndex(s => s.Id == sourceId);
        if (idx >= 0) _onlineSources[idx] = _onlineSources[idx] with { Enabled = enabled, StatusText = enabled ? "已开启" : "已停用" };
        return Task.FromResult(new ApiActionResult(true, $"已{(enabled ? "开启" : "停用")}线上找歌源（演示模式）。"));
    }

    public Task<ApiActionResult> TriggerNeteaseQrLoginAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "演示模式：请连接真实服务器以使用网易云实时二维码登录。"));

    public Task<QrLoginSession?> StartNeteaseQrAsync(CancellationToken ct = default)
        => Task.FromResult<QrLoginSession?>(new QrLoginSession("demo", "failed", "", null, "演示模式下无法生成真实网易云登录二维码，请先连接真实 TrackFerry 服务器。"));

    public Task<QrLoginSession?> PollNeteaseQrAsync(CancellationToken ct = default) => Task.FromResult<QrLoginSession?>(null);

    public Task<ApiActionResult> SignInNeteaseCookieAsync(string cookie, CancellationToken ct = default)
    {
        _neteaseLinked = true;
        _neteaseName = "网易云 Cookie 账号（演示）";
        return Task.FromResult(new ApiActionResult(true, "网易云 Cookie 登录成功（演示模式）。"));
    }

    public Task<ApiActionResult> LogoutNeteaseAsync(CancellationToken ct = default)
    {
        _neteaseLinked = false;
        _neteaseName = null;
        return Task.FromResult(new ApiActionResult(true, "已退出网易云账号（演示模式）。"));
    }

    public Task<ApiActionResult> SaveSubsonicServerAsync(string name, string url, string user, string password, string? id = null, CancellationToken ct = default)
    {
        var newId = id ?? $"sub-{_subsonics.Count + 1}";
        _subsonics.RemoveAll(s => s.Id == newId);
        _subsonics.Add(new SubsonicServerItem(newId, $"subsonic-{newId}", string.IsNullOrWhiteSpace(name) ? "Subsonic" : name.Trim(), url.Trim(), user.Trim(), "subsonic", false, false, false, true, "在线"));
        return Task.FromResult(new ApiActionResult(true, $"已保存 Subsonic 服务器：{url.Trim()}（演示模式）。"));
    }

    public Task<SubsonicProbeReport> TrySubsonicServerAsync(string name, string url, string user, string password, string? id = null, CancellationToken ct = default)
        => Task.FromResult(new SubsonicProbeReport(true, null, new[]
        {
            new SubsonicProbeStep("address", true, url.Trim()),
            new SubsonicProbeStep("connect", true, "12ms（演示模式）"),
            new SubsonicProbeStep("signin", true, "登录成功"),
            new SubsonicProbeStep("library", true, "曲库可读"),
            new SubsonicProbeStep("search", true, "搜歌响应正常")
        }));

    public Task<ApiActionResult> SetSubsonicBadgeAsync(string id, string badgeDataUrl, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, string.IsNullOrWhiteSpace(badgeDataUrl) ? "已恢复默认角标（演示模式）。" : "自定义角标已保存（演示模式）。"));

    public Task<ApiActionResult> DeleteSubsonicServerAsync(string id, CancellationToken ct = default)
    {
        _subsonics.RemoveAll(s => s.Id == id);
        return Task.FromResult(new ApiActionResult(true, "已移除 Subsonic 服务器（演示模式）。"));
    }

    public Task<ApiActionResult> UpdateSubsonicKeepAsync(string id, bool? keep = null, bool? keepMp3 = null, bool? castMp3 = null, CancellationToken ct = default)
    {
        var idx = _subsonics.FindIndex(s => s.Id == id);
        if (idx >= 0)
        {
            var cur = _subsonics[idx];
            _subsonics[idx] = cur with { Keep = keep ?? cur.Keep, KeepMp3 = keepMp3 ?? cur.KeepMp3, CastMp3 = castMp3 ?? cur.CastMp3 };
        }
        return Task.FromResult(new ApiActionResult(true, "已更新 Subsonic 缓存与音质设置（演示模式）。"));
    }

    public Task<ApiActionResult> SaveAcquireSettingsAsync(AcquireSettingsModel settings, CancellationToken ct = default)
    {
        _acquireSettings = settings;
        return Task.FromResult(new ApiActionResult(true, "转存设置已保存（演示模式）。"));
    }

    public Task<ApiActionResult> TriggerAcquireScanAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已通知曲库服务器扫描（演示模式）。"));

    public Task<IReadOnlyList<AcquireTaskItemModel>> GetAcquireTasksAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<AcquireTaskItemModel>>(Array.Empty<AcquireTaskItemModel>());

    public Task<ApiActionResult> RetryAcquireTasksAsync(string? taskId = null, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已重试转存任务（演示模式）。"));

    public Task<ApiActionResult> ClearAcquireTasksAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已清空转存记录（演示模式）。"));

    public Task<ApiActionResult> SaveCommentsSettingsAsync(CommentsSettingsModel settings, CancellationToken ct = default)
    {
        _commentsSettings = settings;
        return Task.FromResult(new ApiActionResult(true, "歌曲热评设置已保存（演示模式）。"));
    }

    public Task<ApiActionResult> SaveCacheLimitMbAsync(int limitMb, CancellationToken ct = default)
    {
        _cacheLimitMb = limitMb;
        return Task.FromResult(new ApiActionResult(true, limitMb < 0 ? "缓存上限已设为不限（演示模式）。" : $"缓存上限已设为 {(limitMb >= 1024 ? $"{limitMb / 1024} GB" : $"{limitMb} MB")}（演示模式）。"));
    }

    public Task<ApiActionResult> SaveCacheSongsAsync(bool on, CancellationToken ct = default)
    {
        _autoCacheOnline = on;
        return Task.FromResult(new ApiActionResult(true, on ? "已开启：听过的歌留一份（演示模式）。" : "已关闭：每次都从线上取（演示模式）。"));
    }

    public Task<ApiActionResult> ClearStoragePartAsync(string kind, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, $"已清空「{kind}」缓存（演示模式）。"));

    public Task<ApiActionResult> SetStoragePlaceAsync(string kind, string place, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, $"已将 {kind} 缓存目录切换为 {place}（演示模式）。"));

    public Task<ApiActionResult> SaveDeviceNameAsync(string name, CancellationToken ct = default)
    {
        _deviceName = name.Trim();
        return Task.FromResult(new ApiActionResult(true, $"已改名为「{_deviceName}」（演示模式）。"));
    }

    public Task<ApiActionResult> SaveHomeAssistantEnabledAsync(bool enabled, CancellationToken ct = default)
    {
        _haEnabled = enabled;
        return Task.FromResult(new ApiActionResult(true, enabled ? "Home Assistant 接入已开启（演示模式）。" : "Home Assistant 接入已关闭（演示模式）。"));
    }

    public Task<(bool Ok, string? Token, string Message)> GenerateHomeAssistantTokenAsync(CancellationToken ct = default)
        => Task.FromResult<(bool, string?, string)>((false, null, "演示模式不签发伪造令牌：请连接真实 TrackFerry 服务器后由 /api/home/token 签发真实令牌。"));

    public Task<ApiActionResult> SaveWebhookAsync(string provider, string name, string url, string? keyword, string? signingSecret, string? botToken, string? chatId, int? threadId, IReadOnlyList<string> events, bool on = true, string? id = null, IReadOnlyDictionary<string, string>? templates = null, CancellationToken ct = default)
    {
        var newId = id ?? $"hk-{_webhooks.Count + 1}";
        var existing = _webhooks.FirstOrDefault(w => w.Id == newId);
        var effectiveUrl = string.IsNullOrWhiteSpace(url) ? (existing?.RawUrl ?? existing?.TargetUrl ?? "") : url.Trim();
        _webhooks.RemoveAll(w => w.Id == newId);
        _webhooks.Add(new WebhookTargetItem(newId, string.IsNullOrWhiteSpace(name) ? provider : name.Trim(), provider, provider == "telegram" ? $"telegram:{chatId}" : effectiveUrl, on, events, existing?.LastResult ?? "尚未测试", keyword, !string.IsNullOrWhiteSpace(signingSecret) || (existing?.HasSigningSecret ?? false), chatId, threadId, existing?.Secret, existing?.RecentHistory, provider == "generic" ? effectiveUrl : null, templates ?? existing?.Templates));
        return Task.FromResult(new ApiActionResult(true, "事件推送目标已保存（演示模式）。"));
    }

    public Task<ApiActionResult> DeleteWebhookAsync(string webhookId, CancellationToken ct = default)
    {
        _webhooks.RemoveAll(w => w.Id == webhookId);
        return Task.FromResult(new ApiActionResult(true, "已删除事件推送目标（演示模式）。"));
    }

    public Task<ApiActionResult> TestWebhookAsync(string webhookId, CancellationToken ct = default)
    {
        var idx = _webhooks.FindIndex(w => w.Id == webhookId);
        if (idx < 0) return Task.FromResult(new ApiActionResult(false, "未找到推送目标。"));
        _webhooks[idx] = _webhooks[idx] with { LastResult = $"测试推送成功 ({DateTime.Now:HH:mm:ss})" };
        return Task.FromResult(new ApiActionResult(true, $"已向「{_webhooks[idx].Name}」发送测试事件（演示模式）。"));
    }

    public Task<(bool Ok, string? NewSecret, string Message)> RotateWebhookSecretAsync(string webhookId, CancellationToken ct = default)
        => Task.FromResult<(bool, string?, string)>((false, null, "演示模式不支持轮换服务端 Webhook 密钥。"));

    public Task<(bool Ok, string Rendered, string Message)> PreviewWebhookTemplateAsync(string provider, string eventName, string template, string? keyword = null, CancellationToken ct = default)
        => Task.FromResult((true, string.IsNullOrWhiteSpace(template) ? $"[{eventName}] 夜渡潮声 - 林渡舟（演示预览）" : template.Replace("{{title}}", "夜渡潮声").Replace("{{artist}}", "林渡舟"), "预览完成（演示模式）。"));

    public Task<IReadOnlyList<LogEntryItem>> GetLogsAsync(string? level = null, string? topic = null, string? query = null, int limit = 200, CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<LogEntryItem>>(Array.Empty<LogEntryItem>());

    public Task<LogQueryResultModel> GetLogsDetailedAsync(string? level = null, string? topic = null, string? query = null, int limit = 200, CancellationToken ct = default)
        => Task.FromResult(new LogQueryResultModel(Array.Empty<LogEntryItem>(), Array.Empty<string>()));

    public Task StreamLogsAsync(Action<LogEntryItem> onEntry, Action<string>? onStateChanged = null, CancellationToken ct = default)
        => Task.CompletedTask;

    public Task<(bool Ok, string Content, string Message)> DownloadDiagnosticsAsync(CancellationToken ct = default)
        => Task.FromResult((false, "", "演示模式无服务端运行日志，请连接真实 TrackFerry 服务器后导出诊断包。"));

    public Task<(bool Ok, string Json, string Message)> ExportConfigBackupAsync(ConfigExportOptionsModel? options = null, CancellationToken ct = default)
        => Task.FromResult((false, "", "演示模式无服务端数据库，请连接真实 TrackFerry 服务器后导出配置备份。"));

    public Task<(bool Ok, ConfigImportReportModel? Report, string Message)> ImportConfigBackupAsync(string backupJson, bool dryRun, bool restoreCredentials = false, IReadOnlyDictionary<string, string>? subsonicUrlMap = null, CancellationToken ct = default)
        => Task.FromResult<(bool, ConfigImportReportModel?, string)>((false, null, "演示模式不支持导入服务端备份，请先连接真实 TrackFerry 服务器。"));

    public async Task<ApiActionResult> SaveGeneralSettingsAsync(string publicBaseUrl, int cacheLimitGb, bool autoCacheOnline, bool homeAssistantEnabled, CancellationToken ct = default)
    {
        await SavePublicUrlAsync(publicBaseUrl, ct);
        await SaveCacheLimitMbAsync(cacheLimitGb < 0 ? -1 : cacheLimitGb * 1024, ct);
        await SaveCacheSongsAsync(autoCacheOnline, ct);
        return await SaveHomeAssistantEnabledAsync(homeAssistantEnabled, ct);
    }

    public Task<ApiActionResult> CheckUpdateAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "当前已是最新版本 v1.20.0。"));

    public Task<UpdatePollStatusModel?> PollUpdateStatusAsync(CancellationToken ct = default)
        => Task.FromResult<UpdatePollStatusModel?>(new UpdatePollStatusModel("v1.20.0", "v1.20.0", false, false, null, 0, 0, null, null));

    public Task<ApiActionResult> InstallServerUpdateAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "演示模式不支持安装服务端更新。"));

    public Task<ApiActionResult> SetEarlyUpdateChannelAsync(bool on, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "演示模式无飞牛应用包部署环境。"));

    public Task<ApiActionResult> SaveUpdateProxyAsync(string proxyUrl, CancellationToken ct = default)
    {
        _updateProxy = proxyUrl.Trim();
        return Task.FromResult(new ApiActionResult(true, string.IsNullOrWhiteSpace(proxyUrl) ? "已改为直连 GitHub 检查更新（演示模式）。" : $"已保存更新代理：{proxyUrl.Trim()}（演示模式）。"));
    }

    public Task<ApiActionResult> ChangeAdminPasswordAsync(string currentPassword, string newPassword, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "管理密码已更新（演示模式）。"));

    public Task<FundingInfo?> GetFundingAsync(CancellationToken ct = default)
    {
        var demoPartners = new List<PartnerRecord>
        {
            new(1, "江上清风", null, "小爱终于能无损放 NAS 曲库了，这一程一起走。", 26800, 2, "2026.01.18", "2026.04.01"),
            new(2, "渡口听潮", null, "水面舞台和歌词太治愈了，祝越做越好！", 12800, 1, "2026.02.04", "2026.02.04"),
            new(3, "松间煮茶", null, "V50 随缘，音量随你，支持良心开源项目。", 8800, 1, "2026.02.19", "2026.02.19")
        };
        return Task.FromResult<FundingInfo?>(new FundingInfo(demoPartners.Sum(p => p.AmountFen), demoPartners.Count, "2026.05.01", "演示模式数据", "builtin", demoPartners, FundingGoals.Builtin));
    }

    public IReadOnlyList<VoiceCommandGuide> GetVoiceCommandGuides() => new[]
    {
        new VoiceCommandGuide("点歌与指定歌手", "曲库优先，未命中自动查酷我/酷狗/咪咕/网易云与 Subsonic。", new[]
        {
            "小爱同学，播放夜渡青溪",
            "小爱同学，放一首林渡的歌",
            "小爱同学，播放专辑《青溪夜泊》"
        }),
        new VoiceCommandGuide("接着说换版本（15 分钟内有效）", "点完一首歌想换翻唱或原唱，不必重说歌名。", new[]
        {
            "小爱同学，换个版本",
            "小爱同学，换成陈一鸣的版本"
        }),
        new VoiceCommandGuide("收藏、歌单与榜单连播", "自动创建音箱连播队列，支持顺序/随机/单曲循环。", new[]
        {
            "小爱同学，播放我的收藏",
            "小爱同学，播放网易云热歌榜"
        }),
        new VoiceCommandGuide("播放控制与收藏写入", "连播期间的上下曲、模式切换与红心收藏均由 TrackFerry 接管。", new[]
        {
            "小爱同学，下一首 / 上一首",
            "小爱同学，收藏这首歌"
        }),
        new VoiceCommandGuide("AI 问答（实验性）", "以触发词开头，交给自定义大模型并播报回音箱。", new[]
        {
            "小爱同学，问一下无损和 MP3 区别大吗"
        })
    };

    public Task<ClientMeInfo> GetClientMeAsync(CancellationToken ct = default)
        => Task.FromResult(ClientMeInfo.DefaultAdmin);

    public Task<IReadOnlyList<UserDeviceEntry>> GetMyDevicesAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<UserDeviceEntry>>(new[]
        {
            new UserDeviceEntry("client", "sandbox-win", "本机 Windows（体验模式）", "desktop", "", "", true)
        });

    public Task<ApiActionResult> KickMyDeviceAsync(string kind, string deviceId, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已踢下线（演示模式）。"));

    public Task<IReadOnlyList<UserAccountSummary>> GetUsersAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<UserAccountSummary>>(new[]
        {
            new UserAccountSummary(1, "admin", "管理员", "admin", false, 1, Array.Empty<string>(), Array.Empty<string>())
        });

    public Task<IReadOnlyList<UserDeviceEntry>> GetUserDevicesAsync(long userId, CancellationToken ct = default)
        => GetMyDevicesAsync(ct);

    public Task<ApiActionResult> KickUserDeviceAsync(long userId, string kind, string deviceId, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已踢下线（演示模式）。"));

    public void Dispose() { }
}
