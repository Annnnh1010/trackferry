using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.State;
using Windows.Media;
using Windows.Media.Playback;

namespace TrackFerry.Desktop.SystemIntegration;

/// <summary>
/// Windows 11 系统媒体传输控件 (SMTC) 控制器。
/// 同步歌曲元数据、播放状态与 Timeline 进度至任务栏缩略图、锁屏卡片与音量浮窗，
/// 并将硬件多媒体键与浮窗点击操作双向路由至 <see cref="PlaybackStore"/>。
/// </summary>
public sealed class SmtcController : IDisposable
{
    private readonly PlaybackStore _store;
    private readonly MediaPlayer _mediaPlayerAnchor;
    private readonly SystemMediaTransportControls _smtc;
    private bool _disposed;

    public SmtcController(PlaybackStore store)
    {
        _store = store;

        // WinUI 3 非打包桌面应用通过独立 MediaPlayer 实例安全获取 SMTC 句柄，不依赖旧版 HWND COM 互操作
        _mediaPlayerAnchor = new MediaPlayer();
        _mediaPlayerAnchor.CommandManager.IsEnabled = false;

        _smtc = _mediaPlayerAnchor.SystemMediaTransportControls;
        _smtc.IsEnabled = true;
        _smtc.IsPlayEnabled = true;
        _smtc.IsPauseEnabled = true;
        _smtc.IsNextEnabled = true;
        _smtc.IsPreviousEnabled = true;
        _smtc.IsStopEnabled = true;

        _smtc.ButtonPressed += OnSmtcButtonPressed;
        _smtc.PlaybackPositionChangeRequested += OnPlaybackPositionChangeRequested;

        _store.CurrentTrackChanged += OnCurrentTrackChanged;
        _store.PlaybackStateChanged += OnPlaybackStateChanged;
    }

    public void SyncTimeline()
    {
        if (_disposed || _store.CurrentTrack is null) return;

        var timeline = new SystemMediaTransportControlsTimelineProperties
        {
            StartTime = TimeSpan.Zero,
            MinSeekTime = TimeSpan.Zero,
            Position = TimeSpan.FromSeconds(_store.DisplayedPositionSeconds),
            MaxSeekTime = TimeSpan.FromSeconds(Math.Max(1.0, _store.DurationSeconds)),
            EndTime = TimeSpan.FromSeconds(Math.Max(1.0, _store.DurationSeconds)),
        };
        _smtc.UpdateTimelineProperties(timeline);
    }

    private void OnCurrentTrackChanged(object? sender, TrackItem? track)
    {
        if (_disposed) return;

        var updater = _smtc.DisplayUpdater;
        if (track is null)
        {
            updater.ClearAll();
            updater.Update();
            return;
        }

        updater.Type = MediaPlaybackType.Music;
        updater.MusicProperties.Title = track.Title;
        updater.MusicProperties.Artist = track.ArtistName;
        updater.MusicProperties.AlbumTitle = track.AlbumTitle;
        updater.MusicProperties.TrackNumber = (uint)Math.Max(1, track.TrackNumber);
        updater.Update();

        SyncTimeline();
    }

    private void OnPlaybackStateChanged(object? sender, bool isPlaying)
    {
        if (_disposed) return;
        _smtc.PlaybackStatus = isPlaying
            ? MediaPlaybackStatus.Playing
            : MediaPlaybackStatus.Paused;
        SyncTimeline();
    }

    private async void OnSmtcButtonPressed(
        SystemMediaTransportControls sender,
        SystemMediaTransportControlsButtonPressedEventArgs args)
    {
        try
        {
            switch (args.Button)
            {
                case SystemMediaTransportControlsButton.Play:
                    if (!_store.IsPlaying) await _store.TogglePlayPauseAsync();
                    break;
                case SystemMediaTransportControlsButton.Pause:
                    if (_store.IsPlaying) await _store.TogglePlayPauseAsync();
                    break;
                case SystemMediaTransportControlsButton.Next:
                    await _store.NextAsync();
                    break;
                case SystemMediaTransportControlsButton.Previous:
                    await _store.PreviousAsync();
                    break;
                case SystemMediaTransportControlsButton.Stop:
                    await _store.StopAsync();
                    break;
            }
        }
        catch
        {
            // 忽略异步媒体键异常
        }
    }

    private async void OnPlaybackPositionChangeRequested(
        SystemMediaTransportControls sender,
        PlaybackPositionChangeRequestedEventArgs args)
    {
        try
        {
            await _store.CommitSeekAsync(args.RequestedPlaybackPosition);
        }
        catch
        {
            // 忽略 Seek 异常
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _store.CurrentTrackChanged -= OnCurrentTrackChanged;
        _store.PlaybackStateChanged -= OnPlaybackStateChanged;
        _smtc.ButtonPressed -= OnSmtcButtonPressed;
        _smtc.PlaybackPositionChangeRequested -= OnPlaybackPositionChangeRequested;
        _mediaPlayerAnchor.Dispose();
    }
}
