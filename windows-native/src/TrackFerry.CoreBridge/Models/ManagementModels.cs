namespace TrackFerry.CoreBridge.Models;

/// <summary>
/// 管理员会话状态（对应 GET /api/session）。
/// </summary>
public sealed record ServerSessionInfo(
    bool Authenticated,
    bool SetupRequired,
    string BuildVersion,
    string ServerUrl);

/// <summary>
/// 小米账号联动状态（对应 GET /api/xiaomi）。
/// </summary>
public sealed record XiaomiAccountStatus(
    bool Linked,
    bool RelinkRequired,
    string UserId,
    string Nickname,
    string LastSyncTime,
    string LastSyncOutcome,
    int DeviceCount,
    string? ErrorMessage = null,
    string? LinkedAt = null,
    string? TokenObtainedAt = null);

/// <summary>
/// 扫码登录会话（对应小米 /api/xiaomi/qr 或网易云 /api/sources/netease/qr）。
/// </summary>
public sealed record QrLoginSession(
    string Id,
    string State,
    string ImageUrl,
    string? ExpiresAt = null,
    string? Error = null);

/// <summary>
/// 小米账号密码登录状态（对应 /api/xiaomi/password）。
/// </summary>
public sealed record XiaomiPasswordLoginStatus(
    string Id,
    string State,
    string Account,
    string? Message = null,
    string? CaptchaImageUrl = null,
    string? VerifyType = null,
    string? VerifyUrl = null);

/// <summary>
/// 小爱音箱设备模型（对应 GET /api/devices）。
/// </summary>
public sealed record SpeakerDevice(
    string DeviceId,
    string Name,
    string Alias,
    string Model,
    string Hardware,
    string Presence,
    string Mode,
    bool InAccount,
    bool TakeoverAllowed,
    bool CanWake,
    bool CanHush,
    string HushMode,
    bool LosslessToMp3,
    bool CanMp3,
    string? CurrentTrackTitle = null,
    string? CurrentTrackArtist = null,
    bool IsPlaying = false,
    int Volume = 45,
    bool ServerMp3 = false,
    string? CoverAudioId = null,
    bool UsesMusicApi = false,
    IReadOnlyList<string>? Notes = null,
    string? WatchState = null,
    int WatchRecorded = 0);

/// <summary>
/// 立体声组合模型（实验性，对应 GET /api/stereo）。
/// </summary>
public sealed record StereoPairModel(
    string Id,
    string Name,
    string LeadDeviceId,
    string PeerDeviceId,
    string PlayApi,
    string PlayApiMethod,
    bool Verified,
    string LeadName,
    string PeerName,
    string LeadHardware,
    string PeerHardware,
    string LeadMode,
    string PeerMode,
    bool LeadOnline,
    bool PeerOnline);

/// <summary>
/// 立体声组合列表返回（含取歌地址是否就绪）。
/// </summary>
public sealed record StereoPairsOverview(
    IReadOnlyList<StereoPairModel> Pairs,
    bool StreamReady);

/// <summary>
/// 保存立体声组合的草稿（对应 POST /api/stereo）。
/// </summary>
public sealed record StereoPairDraftModel(
    string? Id,
    string Name,
    string LeadDeviceId,
    string PeerDeviceId,
    string PlayApi,
    bool Verified);

/// <summary>
/// 立体声专项测试记录（对应 POST /api/stereo/test 与 GET /api/takeover/runs）。
/// </summary>
public sealed record StereoTestRunModel(
    long Id,
    string DeviceId,
    string DeviceName,
    string Outcome,
    string Detail,
    IReadOnlyList<string> Steps);

/// <summary>
/// 音乐闹钟模型（对应 GET /api/alarms）。
/// </summary>
public sealed record SpeakerAlarm(
    long Id,
    string Name,
    bool Enabled,
    string DeviceId,
    string DeviceName,
    int Hour,
    int Minute,
    string RepeatKind,
    string SourceKind,
    string SourceLabel,
    int Volume,
    bool RestoreVolume,
    bool Shuffle,
    string? NextRunSummary = null,
    string? ActiveStatus = null,
    int WeekdaysMask = 0b0111110,
    string EndMode = "duration",
    int EndValue = 30,
    string ConflictMode = "interrupt",
    bool FallbackTone = true,
    string SourceRef = "",
    bool CanEdit = true,
    string CreatedByName = "");

/// <summary>
/// 音乐闹钟创建/更新草稿（1:1 对齐 Go AlarmDraft）。
/// </summary>
public sealed record AlarmDraftModel(
    string Name,
    bool Enabled,
    string DeviceId,
    int Hour,
    int Minute,
    string RepeatKind,
    int WeekdaysMask,
    string SourceKind,
    string SourceRef,
    string SourceLabel,
    bool Shuffle,
    string EndMode,
    int EndValue,
    int Volume,
    bool RestoreVolume,
    string ConflictMode,
    bool FallbackTone);

/// <summary>
/// AI 问答启用的目标音箱条目（对应 config.devices[]）。
/// </summary>
public sealed record AiTargetDevice(
    string Id,
    bool Continuous);

/// <summary>
/// AI 问答完整配置与状态（1:1 对齐 GET/PUT /api/ai-mode 的 { config, stream_ready }）。
/// </summary>
public sealed record AiModeConfig(
    bool Enabled,
    string Provider,
    string BaseUrl,
    string Model,
    string TriggerPhrase,
    string SystemPrompt,
    bool HasApiKey,
    string Identity = "你是 TrackFerry 的家庭语音助手。",
    bool WaitCue = true,
    bool MusicSkill = true,
    string SpeechKind = "xiaoai",
    string SpeechUrl = "",
    string SpeechModel = "",
    string SpeechVoice = "",
    string SpeechStyle = "",
    bool SpeechHasKey = false,
    string Fallback = "",
    IReadOnlyList<AiTargetDevice>? Devices = null,
    bool StreamReady = false);

/// <summary>
/// AI 问答历史记录条目（对应 GET /api/ai-mode/history）。
/// </summary>
public sealed record AiHistoryItem(
    long Id,
    string DeviceName,
    string Question,
    string Answer,
    string Model,
    int LatencyMs,
    DateTimeOffset CreatedAt);

/// <summary>
/// 实时流转节点（对应流转页每一步：听到 → 查曲库 → 查线上 → 静音接管 → 音箱取流 → 确认出声）。
/// </summary>
public sealed record FlowStageNode(
    string Key,
    string Label,
    string State,
    int DurationMs,
    string Detail);

/// <summary>
/// 一条完整的点歌流转记录（对应 /api/commands + /api/takeover/runs + SSE /api/live）。
/// </summary>
public sealed record CommandFlowRecord(
    string Id,
    string DeviceId,
    string DeviceName,
    string SpokenText,
    string IntentSummary,
    string Decision,
    string MatchedSource,
    string MatchedTitle,
    string MatchedArtist,
    string Outcome,
    int TotalMs,
    DateTimeOffset Timestamp,
    IReadOnlyList<FlowStageNode> Stages,
    string MatchedOrigin = "");

public sealed class FlowHistory
{
    private readonly List<CommandFlowRecord> _items = new();
    public IReadOnlyList<CommandFlowRecord> Items => _items;

    public bool Merge(CommandFlowRecord record, bool historical = false)
    {
        var index = _items.FindIndex(item => item.Id == record.Id);
        if (index >= 0)
        {
            var previous = _items[index];
            if (historical || (previous with { Stages = record.Stages }) == record && previous.Stages.SequenceEqual(record.Stages))
                return false;
            _items[index] = record;
            return true;
        }
        var before = _items.FindIndex(item => item.Timestamp <= record.Timestamp);
        _items.Insert(before < 0 ? _items.Count : before, record);
        if (_items.Count > 100) _items.RemoveAt(100);
        return true;
    }
}

/// <summary>
/// 已配对的 Android TV 设备（合并 GET /api/tv/devices 与 GET /api/tv/outputs）。
/// </summary>
public sealed record TvPairedDevice(
    string Id,
    string Name,
    bool Online,
    string PairedAt,
    string Phase,
    string? CurrentTitle,
    string? CurrentArtist,
    int Volume,
    string PlayMode);

/// <summary>
/// 局域网 DLNA / Chromecast 投放设备（对应 GET /api/cast）。
/// </summary>
public sealed record CastOutputDevice(
    string Id,
    string Name,
    string Kind,
    string Model,
    bool Enabled,
    bool Present,
    bool Online);

/// <summary>
/// 缺歌清单条目（对应 GET /api/library/missing 的 songs[]）。
/// </summary>
public sealed record MissingTrackItem(
    string Id,
    string Title,
    string Artist,
    string RequestedBy,
    int RequestCount,
    DateTimeOffset LastRequestedAt,
    string Reason);

/// <summary>
/// 曲库来源配置项（飞牛 / Navidrome / Jellyfin / Emby / 音乐文件夹）。
/// </summary>
public sealed record LibrarySourceItem(
    string Id,
    string Kind,
    string Name,
    string Endpoint,
    bool Enabled,
    int Order,
    int TrackCount,
    string StatusText);

/// <summary>
/// 线上找歌源配置项（酷我 / 酷狗 / 咪咕 / 网易云 / Subsonic）。
/// </summary>
public sealed record OnlineSourceItem(
    string Id,
    string Name,
    bool Enabled,
    int Order,
    bool AccountLinked,
    string StatusText,
    int OkCount = 0,
    int FailedCount = 0,
    int LastMs = 0,
    string? LastError = null);

/// <summary>
/// 事件推送目标（Webhook / 钉钉 / 飞书 / 企业微信 / Slack / Discord / Telegram）。
/// </summary>
public sealed record WebhookTargetItem(
    string Id,
    string Name,
    string Provider,
    string TargetUrl,
    bool Enabled,
    IReadOnlyList<string> Events,
    string? LastResult = null,
    string? Keyword = null,
    bool HasSigningSecret = false,
    string? ChatId = null,
    int? ThreadId = null,
    string? Secret = null,
    IReadOnlyList<string>? RecentHistory = null,
    string? RawUrl = null,
    IReadOnlyDictionary<string, string>? Templates = null);

/// <summary>
/// 听歌识别设置（1:1 对齐 GET/PUT /api/listening）。
/// </summary>
public sealed record ListeningSettings(
    bool Listen,
    int IntervalMs,
    bool Idle,
    int IdleMs,
    int QuietMin,
    bool Sleep,
    string SleepFrom,
    string SleepTo,
    bool Together,
    string? ClockZone = null,
    int? ClockOffsetMin = null);

/// <summary>
/// 连续播放设置（1:1 对齐 GET/PUT /api/playing）。
/// </summary>
public sealed record PlayingSettings(
    bool Single,
    string Pool,
    int Hours);

/// <summary>
/// 转存设置（1:1 对齐 GET/PUT /api/acquire/settings 的 13 字段）。
/// </summary>
public sealed record AcquireSettingsModel(
    bool AutoFavorite,
    bool AutoPlaylist,
    bool AutoScan,
    string Place,
    string Subdir,
    string Layout,
    string PreferQuality,
    string DuplicatePolicy,
    bool EmbedTags,
    bool EmbedCover,
    bool EmbedLyrics,
    bool Lrc,
    bool SaveAlbumCover);

public sealed record AcquirePlaceItem(
    string Id,
    string Label,
    string Root,
    string Says,
    bool Mounted,
    bool Writable,
    long? FreeBytes);

public sealed record AcquireOverviewModel(
    AcquireSettingsModel Settings,
    bool Ready,
    bool Mounted,
    bool Writable,
    string EffectiveDir,
    string CurrentPlace,
    IReadOnlyList<AcquirePlaceItem> Places,
    int DownloadedFiles,
    long DownloadedBytes,
    bool Scanning,
    string? Error);

/// <summary>
/// 歌曲热评设置（1:1 对齐 GET/PUT /api/comments/settings）。
/// </summary>
public sealed record CommentsSettingsModel(
    bool On,
    bool Covers);

/// <summary>
/// 存储占用分项（1:1 对齐 GET /api/storage）。
/// </summary>
public sealed record StoragePartItem(
    string Kind,
    string Path,
    long Bytes,
    int Files,
    bool Clearable,
    string Place,
    bool Movable);

public sealed record StorageOverviewModel(
    string DataDir,
    long? DataFreeBytes,
    string? CacheDir,
    string? CacheBy,
    long? CacheFreeBytes,
    bool Packaged,
    int LimitMb,
    long UsedBytes,
    bool SongsOn,
    long SongsBytes,
    int SongsCount,
    string TranscodePlace,
    bool TranscodeCanCache,
    string SongsPlace,
    bool SongsCanCache,
    IReadOnlyList<StoragePartItem> Parts,
    long? DataDiskBytes = null,
    long? CacheDiskBytes = null,
    IReadOnlyDictionary<string, (int Songs, long Bytes)>? SongsBySource = null,
    string? SongsLastPruneSummary = null);

/// <summary>
/// 飞牛音乐连接状态（对应 GET /api/feiniu）。
/// </summary>
public sealed record FeiniuServerStatus(
    bool Linked,
    bool NeedsCode,
    string BaseUrl,
    string User,
    string ServerName,
    string Version,
    bool Expired,
    string? Error,
    string SuggestedUrl);

/// <summary>
/// 局域网发现到的飞牛服务器（对应 GET /api/feiniu/discover）。
/// </summary>
public sealed record FeiniuDiscoveredServer(
    string BaseUrl,
    string Name,
    string Version,
    bool Gate);

/// <summary>
/// 媒体曲库服务器状态（Navidrome / Jellyfin / Emby，对应 GET /api/library/servers）。
/// </summary>
public sealed record MediaServerStatus(
    string Kind,
    string Name,
    bool Linked,
    bool Ready,
    string Url,
    string User,
    bool UsesKey,
    string ServerName,
    string ServerVersion,
    string? Error,
    bool Enabled = false);

/// <summary>
/// 外接 Subsonic 音乐服务器（对应 GET /api/sources/subsonic）。
/// </summary>
public sealed record SubsonicServerItem(
    string Id,
    string Source,
    string Name,
    string Url,
    string User,
    string Type,
    bool Keep,
    bool KeepMp3,
    bool CastMp3,
    bool Enabled,
    string StatusText,
    string? BadgeDataUrl = null,
    int SongCount = 0);

public sealed record SubsonicProbeStep(
    string Step,
    bool Ok,
    string Detail);

public sealed record SubsonicProbeReport(
    bool Ok,
    string? Error,
    IReadOnlyList<SubsonicProbeStep> Steps);

public sealed record ConfigBackupSubUrlRef(
    string Id,
    string Name,
    string Url);

public sealed record UpdatePollStatusModel(
    string CurrentVersion,
    string LatestVersion,
    bool Newer,
    bool Installing,
    string? Phase,
    long DoneBytes,
    long TotalBytes,
    string? InstallError,
    string? FailedVersion);

/// <summary>
/// 服务端运行日志条目（对应 GET /api/logs 与 SSE /api/logs/stream）。
/// </summary>
public sealed record LogEntryItem(
    long Seq,
    string Time,
    string Level,
    string Topic,
    string Message,
    string? AttrsSummary = null);

public sealed record LogQueryResultModel(
    IReadOnlyList<LogEntryItem> Items,
    IReadOnlyList<string> Topics);

public sealed record ConfigExportOptionsModel(
    bool Settings = true,
    bool Devices = true,
    bool Subsonic = true,
    bool Alarms = true,
    bool Credentials = false);

/// <summary>
/// 远端设备（小爱音箱 / Android TV / DLNA）实时播放快照与队列。
/// </summary>
public sealed record RemotePlaybackSnapshotModel(
    bool Active,
    string? Title,
    string? Artist,
    bool IsPlaying,
    long PositionMs,
    long DurationMs,
    int Volume,
    IReadOnlyList<TrackItem> Queue,
    /// <summary>Queue 里正在放的那首；-1 表示不知道，按歌名找。</summary>
    int CurrentIndex = -1,
    /// <summary>与 Queue 一一对应：音箱队列里那一格（点它就让音箱跳过去）；正在放的那首为 null。</summary>
    IReadOnlyList<RemoteQueuePick?>? Picks = null,
    string? Revision = null,
    string? Entry = null,
    long RunId = 0,
    string? PlaylistId = null,
    /// <summary>音箱整个列表多少首（/queue 的 total）；-1 表示就是 Queue 的长度。</summary>
    int Total = -1,
    /// <summary>音箱「接下来」里还没读回来的首数（/queue 的 left）。</summary>
    int Left = 0);

/// <summary>音箱队列里的一格（GET /api/devices/{id}/queue 的 wish / at / id）。</summary>
public sealed record RemoteQueuePick(long Wish, int At, long Id);

/// <summary>
/// 转存任务队列条目（对应 GET /api/acquire/tasks）。
/// </summary>
public sealed record AcquireTaskItemModel(
    string Id,
    string Title,
    string Artist,
    string State,
    string? Error = null);

/// <summary>
/// 音箱取歌地址回连测试结果（对应 POST /api/public-url/check）。
/// </summary>
public sealed record PublicUrlCheckResult(
    bool Ok,
    string Url,
    string? Why,
    int? Status,
    string? Detail,
    int Ms);

/// <summary>
/// 配置备份导入预览/结果（对应 POST /api/config/import）。
/// </summary>
public sealed record ConfigImportReportModel(
    bool DryRun,
    int AppliedSettings,
    IReadOnlyList<string> AppliedDevices,
    IReadOnlyList<string> SkippedDevices,
    IReadOnlyList<string> ImportedAlarms,
    bool HasCredentials,
    IReadOnlyList<string> CredentialItems,
    bool RestartRecommended,
    IReadOnlyList<string>? AppliedSubsonic = null,
    IReadOnlyList<string>? PendingSubsonic = null,
    IReadOnlyList<string>? SkippedSettings = null,
    IReadOnlyList<string>? SkippedAlarms = null,
    IReadOnlyList<string>? RestoredCreds = null,
    IReadOnlyDictionary<string, string>? SubsonicUrls = null,
    IReadOnlyList<ConfigBackupSubUrlRef>? SubsonicUrlRefs = null);

/// <summary>
/// 服务端全量管理概览快照（用于设置页统一呈现与保存，所有字段均来自服务端真实端点）。
/// </summary>
public sealed record ServerSettingsSnapshot(
    XiaomiAccountStatus Xiaomi,
    IReadOnlyList<LibrarySourceItem> LibrarySources,
    IReadOnlyList<OnlineSourceItem> OnlineSources,
    IReadOnlyList<WebhookTargetItem> Webhooks,
    string PublicBaseUrl,
    int CacheLimitGb,
    double CacheUsedGb,
    bool AutoCacheOnline,
    bool HomeAssistantEnabled,
    int HomeAssistantConnected,
    string CurrentVersion,
    string LatestVersion,
    bool HasUpdate,
    int CacheLimitMb = 4096,
    bool HomeAssistantHasToken = false,
    string ListsHome = "local",
    bool ListsHasServer = false,
    string OnlineQuality = "high",
    bool CastMp3 = false,
    bool FfmpegAvailable = true,
    bool FillMetaOn = false,
    int EveryMinutes = 360,
    bool FolderEnabled = false,
    bool FolderAllowed = true,
    string? FolderWhy = null,
    string? FolderPath = null,
    bool FolderReadOnly = false,
    bool FeiniuEnabled = false,
    FeiniuServerStatus? Feiniu = null,
    IReadOnlyList<MediaServerStatus>? MediaServers = null,
    IReadOnlyList<SubsonicServerItem>? SubsonicServers = null,
    ListeningSettings? Listening = null,
    PlayingSettings? Playing = null,
    AcquireOverviewModel? Acquire = null,
    CommentsSettingsModel? Comments = null,
    StorageOverviewModel? Storage = null,
    string DeviceName = "",
    string UpdateProxy = "",
    string? UpdateNotes = null,
    bool NeteaseLinked = false,
    string? NeteaseName = null,
    bool NeteaseVip = false,
    bool UpdatePackaged = false,
    bool UpdateEarly = false,
    bool UpdateInstallable = false,
    string UpdateImage = "",
    string? UpdatePublishedAt = null,
    string? UpdateReleaseUrl = null,
    string? UpdateFailedVersion = null,
    string? UpdateInstallStage = null,
    int UpdateInstallPercent = 0,
    string? UpdateInstallError = null,
    bool FolderEmpty = false,
    string? FolderEmptySince = null,
    int LibrarySkippedCount = 0,
    IReadOnlyList<string>? WebhookAllResults = null,
    IReadOnlyList<string>? WebhookAvailableEvents = null,
    /// <summary>取歌地址从哪来：page 在设置里填的、config 安装时写的、空串还没有。</summary>
    string PublicUrlFrom = "",
    /// <summary>安装时写的地址（TRACKFERRY_URL），「恢复安装地址」会回到它。</summary>
    string PublicUrlConfig = "",
    bool LibraryReported = false);

/// <summary>
/// 语音口令百科分类条目（「怎么说」页面）。
/// </summary>
public sealed record VoiceCommandGuide(
    string Category,
    string Description,
    IReadOnlyList<string> Examples);

/// <summary>
/// 同路人赞赏条目（1:1 对齐 Go GET /api/about/funding 的 Partner 结构，金额单位：分）。
/// </summary>
public sealed record PartnerRecord(
    int Id,
    string Name,
    string? AvatarUrl,
    string? Message,
    int AmountFen,
    int Count,
    string FirstAt,
    string LastAt);

/// <summary>
/// 赞赏进度与同路人清单（1:1 对齐 Go GET /api/about/funding）。
/// </summary>
public sealed record FundingInfo(
    int RaisedFen,
    int Backers,
    string Updated,
    string? Note,
    string From,
    IReadOnlyList<PartnerRecord> Partners,
    IReadOnlyList<FundingGoal>? Goals = null);

/// <summary>
/// 赞赏的一档目标（金额单位：元）。改过的目标带 Was（原定金额，划掉显示）和 Why（为什么改）。
/// </summary>
public sealed record FundingGoal(
    double At,
    string Title,
    string? Detail,
    double Was = 0,
    string? Why = null);

/// <summary>和 funding/funding.go 的 Builtin() 一致：服务端从没读到过进度时显示的档位。</summary>
public static class FundingGoals
{
    public static readonly IReadOnlyList<FundingGoal> Builtin = new[]
    {
        new FundingGoal(500, "安卓 + Windows 原生端", "原生播放、通知栏和锁屏控制、后台不掉线；Windows 桌面端同步开工"),
        new FundingGoal(3000, "iOS + Mac 原生端", "原生播放、锁屏与灵动岛；Mac 桌面端同步开工", 1000,
            "原定 ¥1,000 是做安卓前拍脑袋定的。真做起来：苹果年费、测试真机、四端一起维护，咖啡和头发都在超支。只好厚着脸皮改一改，见谅～"),
    };
}

/// <summary>
/// 统一操作结果反馈。
/// </summary>
public sealed record ApiActionResult(bool Ok, string Message);

/// <summary>
/// 榜单平台摘要（对应 GET /api/charts）。
/// </summary>
public sealed record ChartPlatformInfo(
    string Key,
    string Name,
    bool Plays,
    IReadOnlyList<ChartMetaInfo> Charts);

public sealed record ChartMetaInfo(
    string Platform,
    string Key,
    string Title);

public sealed record ChartDetailInfo(
    string Platform,
    string Key,
    string Title,
    string? CoverId,
    int TotalCount,
    int LibraryCount,
    int OnlineCount,
    string? Error);
