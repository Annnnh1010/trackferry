using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.State;

namespace TrackFerry.CoreBridge.Data;

/// <summary>
/// TrackFerry 全站管理与实时流转客户端接口（100% 覆盖 Web 端功能：音箱、流转、闹钟、AI 问答、电视/DLNA、缺歌清单、全套服务端设置）。
/// </summary>
public interface ITrackFerryApiClient : IDisposable
{
    bool IsSandbox { get; }
    string BaseUrl { get; }

    /// <summary>
    /// 实时流转事件推送（真实模式来自 SSE /api/live，沙盒模式支持手动模拟与自动心跳）。
    /// </summary>
    event EventHandler<CommandFlowRecord>? LiveFlowReceived;

    // 1. 会话与认证
    Task<ServerSessionInfo> GetSessionAsync(CancellationToken ct = default);
    Task<ApiActionResult> LoginAsync(string password, CancellationToken ct = default);
    Task<ApiActionResult> LogoutAsync(CancellationToken ct = default);

    // 2. 小爱音箱与控制
    Task<IReadOnlyList<SpeakerDevice>> GetSpeakersAsync(CancellationToken ct = default);
    Task<ApiActionResult> SyncSpeakersFromXiaomiAsync(CancellationToken ct = default);
    Task<ApiActionResult> UpdateSpeakerModeAsync(string deviceId, string mode, CancellationToken ct = default);
    Task<ApiActionResult> UpdateSpeakerOptionsAsync(string deviceId, string hushMode, bool losslessToMp3, CancellationToken ct = default);
    Task<ApiActionResult> UpdateSpeakerCoverAudioIdAsync(string deviceId, string coverAudioId, CancellationToken ct = default);
    Task<ApiActionResult> TestSpeakerTakeoverAsync(string deviceId, CancellationToken ct = default);
    Task<StereoPairsOverview> GetStereoPairsAsync(CancellationToken ct = default);
    Task<(bool Ok, StereoPairModel? Pair, string Message)> SaveStereoPairAsync(StereoPairDraftModel draft, CancellationToken ct = default);
    Task<ApiActionResult> DeleteStereoPairAsync(string pairId, CancellationToken ct = default);
    Task<(bool Ok, StereoTestRunModel? Run, string Message)> TestStereoPairAsync(string deviceId, string? peerDeviceId, string playApi, string source = "stereo_tone", CancellationToken ct = default);
    Task<(IReadOnlyList<StereoTestRunModel> Runs, bool StreamReady)> GetTakeoverRunsAsync(int limit = 30, CancellationToken ct = default);
    Task<ApiActionResult> SendSpeakerControlAsync(string deviceId, string action, int? volume = null, CancellationToken ct = default, long? positionMs = null);
    Task<ApiActionResult> PlayTrackOnSpeakerAsync(string deviceId, TrackItem track, CancellationToken ct = default);

    // 3. 音乐闹钟
    Task<IReadOnlyList<SpeakerAlarm>> GetAlarmsAsync(CancellationToken ct = default);
    Task<ApiActionResult> ToggleAlarmAsync(long alarmId, bool enabled, CancellationToken ct = default);
    Task<ApiActionResult> CreateAlarmAsync(string name, string deviceId, int hour, int minute, string repeatKind, string sourceLabel, int volume, CancellationToken ct = default, int weekdaysMask = 0b0111110, string sourceKind = "favorites", bool shuffle = true, string endMode = "duration", int endValue = 30, bool restoreVolume = true, bool fallbackTone = true, string conflictMode = "interrupt", string sourceRef = "");
    Task<ApiActionResult> UpdateAlarmAsync(long alarmId, AlarmDraftModel draft, CancellationToken ct = default);
    Task<ApiActionResult> DeleteAlarmAsync(long alarmId, CancellationToken ct = default);
    Task<ApiActionResult> TestAlarmAsync(long alarmId, CancellationToken ct = default);
    Task<ApiActionResult> StopAlarmAsync(long alarmId, CancellationToken ct = default);
    Task<ApiActionResult> SnoozeAlarmAsync(long alarmId, CancellationToken ct = default);
    Task<ApiActionResult> RefreshAlarmCalendarAsync(CancellationToken ct = default);

    // 4. AI 问答
    Task<AiModeConfig> GetAiConfigAsync(CancellationToken ct = default);
    Task<ApiActionResult> SaveAiConfigAsync(AiModeConfig config, string? apiKey = null, string? speechApiKey = null, CancellationToken ct = default);
    Task<IReadOnlyList<string>> FetchAiModelsAsync(string kind, string url, string? apiKey = null, bool hasKey = false, CancellationToken ct = default);
    Task<IReadOnlyList<AiHistoryItem>> GetAiHistoryAsync(CancellationToken ct = default);
    Task<string?> GetAiTurnDetailAsync(long turnId, CancellationToken ct = default);
    Task<ApiActionResult> AskAiDemoAsync(string question, string deviceName, AiModeConfig? draft = null, string? apiKey = null, CancellationToken ct = default);
    Task<ApiActionResult> PreviewAiMusicAsync(string clue, string deviceId, AiModeConfig? draft = null, string? apiKey = null, CancellationToken ct = default);
    Task<ApiActionResult> PreviewAiVoiceAsync(AiModeConfig draft, string text, string deviceId, string? speechApiKey = null, CancellationToken ct = default);
    Task<(bool Ok, string Message, byte[]? AudioBytes, string? ContentType)> PreviewAiVoiceWithAudioAsync(AiModeConfig draft, string text, string deviceId, string? speechApiKey = null, CancellationToken ct = default);
    Task<RemotePlaybackSnapshotModel?> GetRemotePlaybackSnapshotAsync(OutputTargetKind targetKind, string targetId, int want = ListRules.Page, CancellationToken ct = default);

    /// <summary>让音箱跳到它队列里的某一首（对齐 Web：POST /api/devices/{id}/queue action=play）。</summary>
    Task<ApiActionResult> JumpSpeakerQueueAsync(string deviceId, RemoteQueuePick pick, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "这里不支持"));

    Task<ApiActionResult> InsertRemoteAsync(OutputTarget target, TrackItem track, bool next, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "此设备不支持远端插队"));

    Task<ApiActionResult> RemoveSpeakerItemAsync(string deviceId, RemoteQueuePick? pick, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "此设备不支持移除"));

    Task<ApiActionResult> TvQueueCommandAsync(string deviceId, string action, int index, string revision, string? entry, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "此设备不支持调整电视队列"));

    Task<ApiActionResult> PauseSourceAsync(OutputTarget target, RemotePlaybackSnapshotModel snapshot, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "未取得源设备的播放记录"));

    // 5. 实时流转与点歌记录
    Task<IReadOnlyList<CommandFlowRecord>> GetRecentFlowsAsync(CancellationToken ct = default);

    /// <summary>读一首歌的真实音质；曲库歌传数字编号，在线歌传在线键。读不到返回 null。</summary>
    Task<SongTech?> GetSongTechAsync(string trackId, CancellationToken ct = default);
    /// <summary>同步服务端在线音源与 Subsonic 服务器名称/品牌/自定义角标目录。</summary>
    Task RefreshSourceCatalogAsync(CancellationToken ct = default) => Task.CompletedTask;
    Task<CommandFlowRecord> SimulateVoiceCommandAsync(string deviceId, string spokenText, CancellationToken ct = default);
    Task StartLiveStreamAsync(CancellationToken ct = default);
    void StopLiveStream();

    // 6. 电视与 DLNA / Chromecast 投放
    Task<IReadOnlyList<TvPairedDevice>> GetTvDevicesAsync(CancellationToken ct = default);
    Task<ApiActionResult> PairTvByCodeAsync(string pairCode, string alias, CancellationToken ct = default);
    Task<ApiActionResult> RenameTvDeviceAsync(string tvId, string newName, CancellationToken ct = default);
    Task<ApiActionResult> RevokeTvDeviceAsync(string tvId, CancellationToken ct = default);
    Task<ApiActionResult> SendTvCommandAsync(string tvId, string action, int? volume = null, long? positionMs = null, CancellationToken ct = default);
    Task<IReadOnlyList<CastOutputDevice>> GetCastDevicesAsync(bool rescan = false, CancellationToken ct = default);
    Task<ApiActionResult> ToggleCastDeviceAsync(string castId, bool enabled, CancellationToken ct = default);

    // 7. 缺歌清单、转存到曲库、歌单写入与榜单
    Task<IReadOnlyList<MissingTrackItem>> GetMissingTracksAsync(CancellationToken ct = default);
    Task<ApiActionResult> AcquireTrackToLibraryAsync(string title, string artist, string? onlineKey = null, CancellationToken ct = default);
    Task<ApiActionResult> AcquireTrackForPlaylistsAsync(TrackItem track, IReadOnlyList<string> playlistIds, CancellationToken ct = default);
    Task<(bool Ok, PlaylistItem? Created, string Message)> CreateServerPlaylistAsync(string name, string source = "local", CancellationToken ct = default);
    Task<ApiActionResult> AddTrackToServerPlaylistsAsync(IReadOnlyList<string> playlistIds, TrackItem track, CancellationToken ct = default);
    Task<IReadOnlyList<ChartPlatformInfo>> GetChartPlatformsAsync(CancellationToken ct = default);
    Task<IReadOnlyList<ChartDetailInfo>> GetChartsOfPlatformAsync(string platform, CancellationToken ct = default);
    Task<IReadOnlyList<TrackItem>> GetChartTracksAsync(string platform, string chartKey, CancellationToken ct = default);
    /// <summary>单曲开播后跟上的随机歌（GET /api/here?source=random，ListRules.Follow 首），各端同一个来源。</summary>
    Task<IReadOnlyList<TrackItem>> GetFollowTracksAsync(CancellationToken ct = default);
    Task<ApiActionResult> SaveChartAsPlaylistAsync(string platform, string chartKey, string name = "", CancellationToken ct = default);
    Task<ApiActionResult> SetCommandNativeNoteAsync(long commandId, string note, CancellationToken ct = default);
    Task<(bool Ok, string Summary, string Detail)> ExplainVoiceIntentAsync(string spokenText, CancellationToken ct = default);
    Task<IReadOnlyList<VoiceCommandGuide>> GetRemoteVoiceGuidesAsync(CancellationToken ct = default);

    // 8. 服务端全量设置（所有项目严格拆分对应真实后端端点）
    Task<ServerSettingsSnapshot> GetServerSettingsAsync(CancellationToken ct = default);

    // 8.1 曲库接入与来源顺序
    Task<ApiActionResult> ToggleLibrarySourceAsync(string sourceId, bool enabled, CancellationToken ct = default);
    Task<ApiActionResult> SaveLibraryOrderAsync(IReadOnlyList<string> order, CancellationToken ct = default);
    Task<ApiActionResult> SaveLibraryEveryMinutesAsync(int minutes, CancellationToken ct = default);
    Task<ApiActionResult> TriggerLibrarySyncAsync(CancellationToken ct = default);
    Task<ApiActionResult> ForgetEmptyFolderAsync(CancellationToken ct = default);
    Task<IReadOnlyList<FeiniuDiscoveredServer>> DiscoverFeiniuAsync(CancellationToken ct = default);
    Task<ApiActionResult> LinkFeiniuAsync(string baseUrl, string user, string password, string code, CancellationToken ct = default);
    Task<ApiActionResult> UnlinkFeiniuAsync(CancellationToken ct = default);
    Task<ApiActionResult> LinkMediaServerAsync(string kind, string url, string user, string? password = null, string? apiKey = null, CancellationToken ct = default);
    Task<ApiActionResult> UnlinkMediaServerAsync(string kind, CancellationToken ct = default);
    Task<ApiActionResult> SetListsHomeAsync(string home, CancellationToken ct = default);
    Task<ApiActionResult> CopyListsFromServerAsync(CancellationToken ct = default);

    // 8.2 音质 / 听歌识别 / 连续播放
    Task<ApiActionResult> SetOnlineQualityAsync(string quality, CancellationToken ct = default);
    Task<ApiActionResult> SetCastMp3Async(bool mp3, CancellationToken ct = default);
    Task<ApiActionResult> SetFillMetaAsync(bool on, CancellationToken ct = default);
    Task<ApiActionResult> SaveListeningSettingsAsync(ListeningSettings settings, CancellationToken ct = default);
    Task<ApiActionResult> SavePlayingSettingsAsync(PlayingSettings settings, CancellationToken ct = default);

    // 8.3 小米账号 & 取歌地址
    Task<ApiActionResult> TriggerXiaomiQrLoginAsync(CancellationToken ct = default);
    Task<QrLoginSession?> StartXiaomiQrAsync(CancellationToken ct = default);
    Task<QrLoginSession?> PollXiaomiQrAsync(CancellationToken ct = default);
    Task<ApiActionResult> CancelXiaomiQrAsync(CancellationToken ct = default);
    Task<XiaomiPasswordLoginStatus?> StartXiaomiPasswordLoginAsync(string account, string password, CancellationToken ct = default);
    Task<XiaomiPasswordLoginStatus?> SubmitXiaomiCaptchaAsync(string code, CancellationToken ct = default);
    Task<XiaomiPasswordLoginStatus?> RefreshXiaomiCaptchaAsync(CancellationToken ct = default);
    Task<XiaomiPasswordLoginStatus?> SubmitXiaomiVerifyAsync(string code, CancellationToken ct = default);
    Task<ApiActionResult> UnlinkXiaomiAsync(CancellationToken ct = default);
    Task<ApiActionResult> SavePublicUrlAsync(string url, CancellationToken ct = default);
    Task<ApiActionResult> ClearPublicUrlAsync(CancellationToken ct = default);
    Task<PublicUrlCheckResult> CheckPublicUrlAsync(string url, CancellationToken ct = default);

    // 8.4 在线音源 / 网易云 / Subsonic / 转存 / 热评
    Task<ApiActionResult> ToggleOnlineSourceAsync(string sourceId, bool enabled, CancellationToken ct = default);
    Task<ApiActionResult> TriggerNeteaseQrLoginAsync(CancellationToken ct = default);
    Task<QrLoginSession?> StartNeteaseQrAsync(CancellationToken ct = default);
    Task<QrLoginSession?> PollNeteaseQrAsync(CancellationToken ct = default);
    Task<ApiActionResult> SignInNeteaseCookieAsync(string cookie, CancellationToken ct = default);
    Task<ApiActionResult> LogoutNeteaseAsync(CancellationToken ct = default);
    Task<ApiActionResult> SaveSubsonicServerAsync(string name, string url, string user, string password, string? id = null, CancellationToken ct = default);
    Task<SubsonicProbeReport> TrySubsonicServerAsync(string name, string url, string user, string password, string? id = null, CancellationToken ct = default);
    Task<ApiActionResult> SetSubsonicBadgeAsync(string id, string badgeDataUrl, CancellationToken ct = default);
    Task<ApiActionResult> DeleteSubsonicServerAsync(string id, CancellationToken ct = default);
    Task<ApiActionResult> UpdateSubsonicKeepAsync(string id, bool? keep = null, bool? keepMp3 = null, bool? castMp3 = null, CancellationToken ct = default);
    Task<ApiActionResult> SaveAcquireSettingsAsync(AcquireSettingsModel settings, CancellationToken ct = default);
    Task<ApiActionResult> TriggerAcquireScanAsync(CancellationToken ct = default);
    Task<IReadOnlyList<AcquireTaskItemModel>> GetAcquireTasksAsync(CancellationToken ct = default);
    Task<ApiActionResult> RetryAcquireTasksAsync(string? taskId = null, CancellationToken ct = default);
    Task<ApiActionResult> ClearAcquireTasksAsync(CancellationToken ct = default);
    Task<ApiActionResult> SaveCommentsSettingsAsync(CommentsSettingsModel settings, CancellationToken ct = default);

    // 8.5 缓存空间 / 设备名 / Home Assistant / Webhook / 日志与诊断 / 备份 / 密码 / 更新 / 同路人
    Task<ApiActionResult> SaveCacheLimitMbAsync(int limitMb, CancellationToken ct = default);
    Task<ApiActionResult> SaveCacheSongsAsync(bool on, CancellationToken ct = default);
    Task<ApiActionResult> ClearStoragePartAsync(string kind, CancellationToken ct = default);
    Task<ApiActionResult> SetStoragePlaceAsync(string kind, string place, CancellationToken ct = default);
    Task<ApiActionResult> SaveDeviceNameAsync(string name, CancellationToken ct = default);
    Task<ApiActionResult> SaveHomeAssistantEnabledAsync(bool enabled, CancellationToken ct = default);
    Task<(bool Ok, string? Token, string Message)> GenerateHomeAssistantTokenAsync(CancellationToken ct = default);
    Task<ApiActionResult> SaveWebhookAsync(string provider, string name, string url, string? keyword, string? signingSecret, string? botToken, string? chatId, int? threadId, IReadOnlyList<string> events, bool on = true, string? id = null, IReadOnlyDictionary<string, string>? templates = null, CancellationToken ct = default);
    Task<ApiActionResult> DeleteWebhookAsync(string webhookId, CancellationToken ct = default);
    Task<ApiActionResult> TestWebhookAsync(string webhookId, CancellationToken ct = default);
    Task<(bool Ok, string? NewSecret, string Message)> RotateWebhookSecretAsync(string webhookId, CancellationToken ct = default);
    Task<(bool Ok, string Rendered, string Message)> PreviewWebhookTemplateAsync(string provider, string eventName, string template, string? keyword = null, CancellationToken ct = default);
    Task<IReadOnlyList<LogEntryItem>> GetLogsAsync(string? level = null, string? topic = null, string? query = null, int limit = 200, CancellationToken ct = default);
    Task<LogQueryResultModel> GetLogsDetailedAsync(string? level = null, string? topic = null, string? query = null, int limit = 200, CancellationToken ct = default);
    Task StreamLogsAsync(Action<LogEntryItem> onEntry, Action<string>? onStateChanged = null, CancellationToken ct = default);
    Task<(bool Ok, string Content, string Message)> DownloadDiagnosticsAsync(CancellationToken ct = default);
    Task<(bool Ok, string Json, string Message)> ExportConfigBackupAsync(ConfigExportOptionsModel? options = null, CancellationToken ct = default);
    Task<(bool Ok, ConfigImportReportModel? Report, string Message)> ImportConfigBackupAsync(string backupJson, bool dryRun, bool restoreCredentials = false, IReadOnlyDictionary<string, string>? subsonicUrlMap = null, CancellationToken ct = default);
    Task<ApiActionResult> CheckUpdateAsync(CancellationToken ct = default);
    Task<UpdatePollStatusModel?> PollUpdateStatusAsync(CancellationToken ct = default);
    Task<ApiActionResult> InstallServerUpdateAsync(CancellationToken ct = default);
    Task<ApiActionResult> SetEarlyUpdateChannelAsync(bool on, CancellationToken ct = default);
    Task<ApiActionResult> SaveUpdateProxyAsync(string proxyUrl, CancellationToken ct = default);
    Task<ApiActionResult> ChangeAdminPasswordAsync(string currentPassword, string newPassword, CancellationToken ct = default);
    Task<FundingInfo?> GetFundingAsync(CancellationToken ct = default);

    // 多用户身份、我的设备与家庭成员。
    Task<ClientMeInfo> GetClientMeAsync(CancellationToken ct = default);
    Task<bool> AckNetworkSyncAsync(string awayUrl, CancellationToken ct = default) => Task.FromResult(true);
    Task<(bool CanSave, string Url, bool ClientOk, bool StreamOk, bool InsecureHttp, string Status, string Message)> CheckNetworkAsync(string url, CancellationToken ct = default)
        => Task.FromResult((true, url, true, true, false, "both_ok", "可以用"));
    Task<ApiActionResult> SaveAwayUrlAsync(string url, bool clientOk, bool streamOk, bool verified, bool allowHttp, bool forceUnverified = false, string? verifyId = null, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "设好了"));
    Task<NetworkState?> GetNetworkStateAsync(CancellationToken ct = default) => Task.FromResult<NetworkState?>(null);
    Task<NetworkVerification?> StartNetworkVerifyAsync(string url, CancellationToken ct = default) => Task.FromResult<NetworkVerification?>(null);
    Task<(bool Verified, bool Expired)> PollNetworkVerifyAsync(string id, CancellationToken ct = default) => Task.FromResult((false, true));
    Task<ApiActionResult> DeleteAwayUrlAsync(CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(true, "已删除在外地址"));
    Task<IReadOnlyList<UserDeviceEntry>> GetMyDevicesAsync(CancellationToken ct = default);
    Task<ApiActionResult> KickMyDeviceAsync(string kind, string deviceId, CancellationToken ct = default);
    Task<IReadOnlyList<UserAccountSummary>> GetUsersAsync(CancellationToken ct = default);
    Task<ApiActionResult> SaveAccountAsync(long userId, string login, string displayName, string? initialPassword, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "当前连接不支持账号管理"));
    Task<ApiActionResult> SetMemberDisabledAsync(long userId, bool disabled, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "当前连接不支持账号管理"));
    Task<ApiActionResult> ResetMemberPasswordAsync(long userId, string password, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "当前连接不支持账号管理"));
    Task<ApiActionResult> DeleteMemberAsync(long userId, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "当前连接不支持账号管理"));
    Task<ApiActionResult> SetMemberAlarmsAsync(long userId, IEnumerable<string> ids, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "当前连接不支持闹钟授权"));
    Task<ApiActionResult> SetListManagersAsync(string id, IEnumerable<long> userIds, CancellationToken ct = default)
        => Task.FromResult(new ApiActionResult(false, "当前连接不支持歌单授权"));
    Task<IReadOnlyList<(string Id, string Name)>> GetAssignablePlaylistsAsync(CancellationToken ct = default)
        => Task.FromResult<IReadOnlyList<(string, string)>>(Array.Empty<(string, string)>());
    Task<IReadOnlyList<UserDeviceEntry>> GetUserDevicesAsync(long userId, CancellationToken ct = default);
    Task<ApiActionResult> KickUserDeviceAsync(long userId, string kind, string deviceId, CancellationToken ct = default);

    // 保留旧组合方法兼容（内部仅转发独立端点）
    Task<ApiActionResult> SaveGeneralSettingsAsync(string publicBaseUrl, int cacheLimitGb, bool autoCacheOnline, bool homeAssistantEnabled, CancellationToken ct = default);

    // 9. 「怎么说」口令百科
    IReadOnlyList<VoiceCommandGuide> GetVoiceCommandGuides();
}
