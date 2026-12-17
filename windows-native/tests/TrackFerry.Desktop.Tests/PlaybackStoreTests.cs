using TrackFerry.CoreBridge.Audio;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.State;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class PlaybackStoreTests
{
    [Fact]
    public async Task RecentHistoryOnlyIncludesAudibleLocalStartsAndSeparatesAccounts()
    {
        using var audio = new SynthFallbackAudioEngine();
        var repository = new SandboxMusicRepository();
        using var store = new PlaybackStore(audio, repository, new NetworkRouteManager());
        var tracks = (await repository.GetLibraryTracksAsync()).Take(3).ToArray();
        var started = new List<TrackItem>();
        store.LocalPlaybackStarted += started.Add;
        await store.PrepareQueueAsync(tracks);
        store.SyncFromClock();
        Assert.Empty(started);
        await store.PlayQueueAsync(tracks);
        store.SyncFromClock();
        store.SyncFromClock();
        await store.TogglePlayPauseAsync();
        await store.TogglePlayPauseAsync();
        store.SyncFromClock();
        Assert.Single(started);
        var root = Directory.CreateTempSubdirectory("tf-history-");
        try
        {
            var history = new ListeningHistory(root.FullName);
            var identity = ClientMeInfo.DefaultAdmin with { ServerId = "demo", ExperienceMode = "local_player" };
            history.Bind(identity);
            var heard = started[0] with { CoverUri = "https://demo.invalid/api/client/v1/cover/mock?token=unused" };
            await history.AddAsync(heard, DateTimeOffset.UtcNow);
            await history.AddAsync(heard, DateTimeOffset.UtcNow);
            Assert.Single(history.Items);
            Assert.DoesNotContain("demo.invalid", File.ReadAllText(root.GetFiles("*.json").Single().FullName));
            Assert.Equal("https://new.invalid/api/client/v1/cover/mock", history.Items[0].Track("https://new.invalid").CoverUri);
            history.Bind(identity with { User = identity.User with { Id = 2 } });
            Assert.Empty(history.Items);
            history.Bind(identity with { ServerId = "other" });
            Assert.Empty(history.Items);
            history.Bind(identity);
            Assert.Single(history.Items);
            await history.ClearAsync();
            Assert.Empty(history.Items);
            store.SyncFromClock();
            Assert.Single(started);
            Assert.Equal(tracks, store.Queue);
        }
        finally { root.Delete(true); }
    }

    [Fact]
    public async Task EnteringLocalPlayerRestoresOnlyTheEngineAndRejectsStaleRemoteActions()
    {
        using var audio = new SynthFallbackAudioEngine();
        var repository = new SandboxMusicRepository();
        using var store = new PlaybackStore(audio, repository, new NetworkRouteManager());
        var speaker = (await repository.GetOutputTargetsAsync()).First(target => target.Kind == OutputTargetKind.XiaoAiSpeaker);
        var tracks = (await repository.GetLibraryTracksAsync()).Take(3).ToArray();
        await store.PlayQueueAsync(tracks, 1, "fictional", TimeSpan.FromSeconds(12));
        await store.SelectOutputTargetAsync(speaker);
        store.ForceLocalExperience();
        Assert.Equal(OutputTargetKind.LocalDesktop, store.ActiveOutputTarget.Kind);
        Assert.True(store.IsPlaying);
        Assert.True(store.PositionSeconds >= 12);
        Assert.Equal(tracks[1], store.CurrentTrack);
        Assert.Equal(tracks, store.Queue);
        Assert.Equal("fictional", store.ActivePlaylistId);
        await store.SelectOutputTargetAsync(speaker);
        Assert.False(await store.HandoffCurrentToTargetAsync(speaker));
        Assert.False(await store.PushQueueToTargetAsync(speaker, tracks));
        Assert.Equal(OutputTargetKind.LocalDesktop, store.ActiveOutputTarget.Kind);
        Assert.NotEqual(0, audio.ReadClockSnapshot().IsPlaying);
        store.SetHomeControlAllowed(true);
        await store.SelectOutputTargetAsync(speaker);
        Assert.Equal(speaker, store.ActiveOutputTarget);
    }

    [Fact]
    public async Task OrderedListPlaysOnceInItsOrderAndScrubCanBeCanceled()
    {
        using var audio = new SynthFallbackAudioEngine();
        var repository = new SandboxMusicRepository();
        using var store = new PlaybackStore(audio, repository, new NetworkRouteManager());
        var tracks = (await repository.GetLibraryTracksAsync()).Take(3).ToArray();
        while (store.PlaybackMode != PlaybackMode.Shuffle) store.CyclePlaybackMode();
        await store.PlayQueueAsync(tracks, 1, ordered: true);
        Assert.Equal(PlaybackMode.Sequential, store.PlaybackMode);
        Assert.Equal(tracks, store.Queue);
        Assert.Equal(tracks[1], store.CurrentTrack);
        store.BeginScrub(30);
        Assert.Equal(30, store.DisplayedPositionSeconds);
        store.CancelScrub();
        Assert.NotEqual(30, store.DisplayedPositionSeconds);
    }

    [Fact]
    public void SourceCatalogIsClearedForAnotherAccount()
    {
        SourceNames.LearnSource("subsonic-fictional", "虚构服务器", "navidrome", "data:image/png;base64,AA==");
        SourceNames.Clear();
        Assert.Null(SourceNames.LabelOf("subsonic-fictional"));
        Assert.Null(SourceNames.BadgeOf("subsonic-fictional"));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task FavoriteChangeKeepsCurrentTrackAndQueueInSync(bool missing)
    {
        using var engine = new SynthFallbackAudioEngine();
        var repository = new SandboxMusicRepository();
        using var store = new PlaybackStore(engine, repository, new NetworkRouteManager());
        var tracks = await repository.GetLibraryTracksAsync();
        var track = missing ? tracks[0] with { Id = "missing-pick", IsFavorite = false } : tracks[0];
        await store.PrepareQueueAsync([track, tracks[1], track]);
        var changes = new List<bool>();
        store.PropertyChanged += (_, args) =>
        {
            if (args.PropertyName == nameof(PlaybackStore.CurrentTrack))
                changes.Add(store.CurrentTrack!.IsFavorite);
        };

        var error = await store.ToggleCurrentFavoriteAsync();
        var expected = missing ? track.IsFavorite : !track.IsFavorite;
        Assert.Equal(missing, error != null);
        Assert.Equal(expected, store.CurrentTrack!.IsFavorite);
        Assert.Equal(expected, store.Queue[0].IsFavorite);
        Assert.Equal(expected, store.Queue[2].IsFavorite);
        Assert.Equal(tracks[1].IsFavorite, store.Queue[1].IsFavorite);
        Assert.Equal(!track.IsFavorite, changes[0]);
        Assert.Equal(expected, changes[^1]);
        Assert.False(store.IsPlaying);
    }

    [Fact]
    public async Task PlayQueue_OptimisticUpdates_AndTracksClock()
    {
        using var engine = new SynthFallbackAudioEngine();
        var repo = new SandboxMusicRepository();
        var router = new NetworkRouteManager();
        using var store = new PlaybackStore(engine, repo, router);

        var tracks = await repo.GetLibraryTracksAsync();
        await store.PlayQueueAsync(tracks, 0);

        Assert.Equal(tracks[0].Id, store.CurrentTrack?.Id);
        Assert.True(store.IsPlaying);
        Assert.Equal(tracks.Count, store.Queue.Count);

        await store.TogglePlayPauseAsync();
        Assert.False(store.IsPlaying);
    }

    [Fact]
    public async Task Seek_HoldsPreviewDuring300msWindow_AndRevertsOnTimeout()
    {
        var fakeNow = new DateTimeOffset(2026, 12, 9, 12, 0, 0, TimeSpan.Zero);
        using var engine = new SynthFallbackAudioEngine
        {
            // 故意延迟底层 Seek 确认，测试 300ms 超时校正
            SimulatedSeekDelayMs = 600,
        };
        var repo = new SandboxMusicRepository();
        var router = new NetworkRouteManager();
        using var store = new PlaybackStore(engine, repo, router, () => fakeNow);

        var tracks = await repo.GetLibraryTracksAsync();
        await store.PlayQueueAsync(tracks, 0);
        await store.TogglePlayPauseAsync(); // 暂停在 0s 附近便于断言

        store.BeginScrub(95.0);
        Assert.True(store.IsUserScrubbing);
        Assert.Equal(95.0, store.DisplayedPositionSeconds, 1);

        var seekTask = store.CommitSeekAsync(TimeSpan.FromSeconds(95.0));

        // 150ms 内未超时：应保持乐观目标 95s，绝不弹回 0s
        fakeNow = fakeNow.AddMilliseconds(150);
        store.SyncFromClock();
        Assert.True(store.HasPendingSeek);
        Assert.Equal(95.0, store.DisplayedPositionSeconds, 1);

        // 超过 300ms 底层仍未确认：按底层实际时钟回退
        fakeNow = fakeNow.AddMilliseconds(200);
        store.SyncFromClock();
        Assert.False(store.HasPendingSeek);
        Assert.True(store.DisplayedPositionSeconds < 5.0);

        await seekTask;
    }

    [Fact]
    public async Task MoveQueueItem_KeepsCurrentQueueIndexAligned()
    {
        using var engine = new SynthFallbackAudioEngine();
        var repo = new SandboxMusicRepository();
        var router = new NetworkRouteManager();
        using var store = new PlaybackStore(engine, repo, router);

        var tracks = await repo.GetLibraryTracksAsync();
        await store.PlayQueueAsync(tracks, 2);
        var currentId = store.CurrentTrack!.Id;

        store.MoveQueueItem(0, 4);
        Assert.Equal(1, store.CurrentQueueIndex);
        Assert.Equal(currentId, store.Queue[store.CurrentQueueIndex].Id);
    }

    [Fact]
    public async Task SwitchOutputTarget_SupportsRemoteSpeakerHandoff()
    {
        using var engine = new SynthFallbackAudioEngine();
        var repo = new SandboxMusicRepository();
        var router = new NetworkRouteManager();
        using var store = new PlaybackStore(engine, repo, router);

        var tracks = await repo.GetLibraryTracksAsync();
        await store.PlayQueueAsync(tracks, 0);

        var targets = await repo.GetOutputTargetsAsync();
        var speaker = targets.First(t => t.Kind == OutputTargetKind.XiaoAiSpeaker);
        // 仅切换查看：绝不暂停本机
        await store.SelectOutputTargetAsync(speaker);
        Assert.Equal(speaker.Id, store.ActiveOutputTarget.Id);
        Assert.True(engine.ReadClockSnapshot().IsPlaying != 0);
        Assert.Contains("未推歌", store.StatusBanner);

        // 显式接力推歌：暂停本机并推送
        var ok = await store.HandoffCurrentToTargetAsync(speaker);
        Assert.True(ok);
        Assert.True(engine.ReadClockSnapshot().IsPlaying == 0);
        Assert.Contains(speaker.Name, store.StatusBanner);
    }

    [Fact]
    public async Task SequentialMode_StopsAtQueueEnd_AndLyricOffsetAllows60Seconds()
    {
        using var engine = new SynthFallbackAudioEngine();
        var repo = new SandboxMusicRepository();
        var router = new NetworkRouteManager();
        using var store = new PlaybackStore(engine, repo, router);

        var tracks = (await repo.GetLibraryTracksAsync()).Take(2).ToList();
        await store.PlayQueueAsync(tracks, 1);
        Assert.Equal(PlaybackMode.Sequential, store.PlaybackMode);

        await store.NextAsync();
        Assert.False(store.IsPlaying);

        await store.AdjustLyricOffsetAsync(12500);
        Assert.Equal(12500, store.CurrentLyrics?.OffsetMs);
        await store.AdjustLyricOffsetAsync(90000);
        Assert.Equal(60000, store.CurrentLyrics?.OffsetMs);
    }

    [Fact]
    public async Task RepeatOne_ManualNextAdvances_NaturalEndRepeats()
    {
        var route = new NetworkRouteManager();
        var repo = new SandboxMusicRepository();
        using var audio = new SynthFallbackAudioEngine();
        using var store = new PlaybackStore(audio, repo, route);
        var tracks = (await repo.GetLibraryTracksAsync()).Take(2).ToList();

        await store.PlayQueueAsync(tracks, 0);
        store.PlaybackMode = PlaybackMode.RepeatOne;

        // 自然播完重复当前
        await store.NextAsync(isManual: false);
        Assert.Equal(tracks[0].Id, store.CurrentTrack?.Id);

        // 用户手动点「下一首」应跳出单曲循环切到下一首
        await store.NextAsync(isManual: true);
        Assert.Equal(tracks[1].Id, store.CurrentTrack?.Id);

        // R9：RepeatOne 在队列最后一首手动点「下一首」应回绕到第一首而不是停止
        await store.NextAsync(isManual: true);
        Assert.Equal(tracks[0].Id, store.CurrentTrack?.Id);
        Assert.True(store.IsPlaying);
    }

    [Fact]
    public async Task RemoteSpeakerPerspective_SeekMovesProgress_AndRestoresLocalOnReturn()
    {
        var route = new NetworkRouteManager();
        var repo = new SandboxMusicRepository();
        using var api = new SandboxTrackFerryApiClient();
        using var audio = new SynthFallbackAudioEngine();
        using var store = new PlaybackStore(audio, repo, route, api);
        var tracks = (await repo.GetLibraryTracksAsync()).Take(2).ToList();
        await store.PlayQueueAsync(tracks, 0);
        var localId = store.CurrentTrack!.Id;

        var speaker = new OutputTarget("spk-living", "客厅 Sound Pro", OutputTargetKind.XiaoAiSpeaker, "L09A", true, false);
        await store.SelectOutputTargetAsync(speaker);

        // 音箱能拖进度：服务端照做后，进度停在拖到的位置
        await store.CommitSeekAsync(TimeSpan.FromSeconds(60));
        Assert.False(store.HasPendingSeek);
        Assert.True(Math.Abs(store.DisplayedPositionSeconds - 60) < 2.0);

        // 切回本机桌面视角后恢复原本机曲目
        var local = new OutputTarget("local-desktop", "本机桌面 (WASAPI)", OutputTargetKind.LocalDesktop, "WASAPI", true, true);
        await store.SelectOutputTargetAsync(local);
        Assert.Equal(localId, store.CurrentTrack?.Id);
    }

    [Fact]
    public async Task NativeAudioEngine_RoutesFallbackAndConfigureOutputDoesNotDeadlock()
    {
        using var fallback = new SynthFallbackAudioEngine();
        using var native = new NativeAudioEngine(fallback);
        var repo = new SandboxMusicRepository();
        var track = (await repo.GetLibraryTracksAsync())[0];

        await native.LoadTrackAsync(track, "sandbox://demo-track-1", false);
        await native.PlayAsync();
        var snap = native.ReadClockSnapshot();
        Assert.Equal((byte)1, snap.IsPlaying);

        Assert.True(NativeAudioEngine.IsSandboxUri("sandbox://demo-track-1"));
        Assert.True(NativeAudioEngine.IsSandboxUri("sandbox-cache://tf-trk-01?quality=Original"));
        Assert.True(NativeAudioEngine.IsSandboxUri("sandbox-stream://tf-trk-03?quality=Original"));
        Assert.False(NativeAudioEngine.IsSandboxUri("http://127.0.0.1:18561/api/client/v1/stream/1"));

        var ok = await native.ConfigureOutputAsync("default", WasapiOutputMode.Shared, true);
        Assert.True(ok);
        await native.PauseAsync();
        Assert.Equal((byte)0, native.ReadClockSnapshot().IsPlaying);
    }

    [Fact]
    public void TrackItem_IsOnlineSource_RecognizesEnglishPlatformsAndNonNumericIds()
    {
        var baseTrack = new TrackItem("1001", "晴天", "a", "周杰伦", "alb", "叶惠美",
            TimeSpan.FromMinutes(4), "flac", 44100, 16, 0, null, 0, 0, false, false, false, "曲库", "qt");
        Assert.False(baseTrack.IsOnlineSource);

        foreach (var tag in new[] { "netease", "kuwo", "kugou", "qq", "migu" })
        {
            var online = baseTrack with { Id = $"{tag}:12345", SourceTag = tag };
            Assert.True(online.IsOnlineSource, $"平台 {tag} 应识别为在线曲目");
        }
    }

    [Fact]
    public async Task RemotePerspective_UsesUiDispatcher_AndLocalTrackEndAdvancesBackground()
    {
        var route = new NetworkRouteManager();
        var repo = new SandboxMusicRepository();
        using var api = new SandboxTrackFerryApiClient();
        using var audio = new SynthFallbackAudioEngine();
        using var store = new PlaybackStore(audio, repo, route, api);

        var dispatchCount = 0;
        store.SetUiDispatcher(action =>
        {
            dispatchCount++;
            action();
        });

        var tracks = (await repo.GetLibraryTracksAsync()).Take(2).ToList();
        await store.PlayQueueAsync(tracks, 0);

        var speaker = new OutputTarget("sp-1", "客厅 Sound Pro", OutputTargetKind.XiaoAiSpeaker, "L09A", true, false);
        await store.SelectOutputTargetAsync(speaker);
        Assert.True(dispatchCount > 0);

        // S2：远端视角下触发后台本机曲终推进，切回本机后应已静默推进至第二首且未向远端发 next
        var advanceMethod = typeof(PlaybackStore).GetMethod(
            "AdvanceBackgroundLocalTrackAsync",
            System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic);
        Assert.NotNull(advanceMethod);
        await (Task)advanceMethod!.Invoke(store, new object[] { CancellationToken.None })!;

        var local = new OutputTarget("local-desktop", "本机桌面 (WASAPI)", OutputTargetKind.LocalDesktop, "WASAPI", true, true);
        await store.SelectOutputTargetAsync(local);
        Assert.Equal(tracks[1].Id, store.CurrentTrack?.Id);
    }

    [Fact]
    public async Task PlayQueue_DispatchesUpdatesToUi_LoadsLyrics_AndResumesAfterStop()
    {
        var route = new NetworkRouteManager();
        var repo = new SandboxMusicRepository();
        using var audio = new SynthFallbackAudioEngine();
        using var store = new PlaybackStore(audio, repo, route);

        var inUiDispatch = false;
        store.SetUiDispatcher(action =>
        {
            inUiDispatch = true;
            try { action(); }
            finally { inUiDispatch = false; }
        });

        var offThreadEvent = false;
        store.PropertyChanged += (_, _) =>
        {
            if (!inUiDispatch) offThreadEvent = true;
        };

        var tracks = (await repo.GetLibraryTracksAsync()).Take(2).ToList();
        await store.PlayQueueAsync(tracks, 0);

        Assert.False(offThreadEvent, "PlayQueue/PlayQueueIndex 的全部 PropertyChanged 必须经由 UI 派发器触发");
        Assert.NotNull(store.CurrentLyrics);
        Assert.True(store.CurrentLyrics!.Lines.Count > 0, "切歌后必须正确加载当前曲目歌词");

        // 停止后再次点击播放应自动重载曲目并恢复播放，而不是卡在静音 00:00
        await store.StopAsync();
        Assert.False(store.IsPlaying);
        await store.TogglePlayPauseAsync();
        Assert.True(store.IsPlaying);
        Assert.Equal((byte)1, audio.ReadClockSnapshot().IsPlaying);

        // PrepareQueueAsync 应仅就绪曲目与歌词、不自动发声，且后续点播放立即起播
        await store.StopAsync();
        await store.PrepareQueueAsync(tracks, 1);
        Assert.False(store.IsPlaying);
        Assert.Equal(tracks[1].Id, store.CurrentTrack?.Id);
        Assert.Equal((byte)0, audio.ReadClockSnapshot().IsPlaying);
        await store.TogglePlayPauseAsync();
        Assert.True(store.IsPlaying);
        Assert.Equal((byte)1, audio.ReadClockSnapshot().IsPlaying);
    }
}
