using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Data;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Pages;

public sealed partial class PlaylistDetailPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private PlaylistItem? _playlist;
    private bool _ordered;
    private IReadOnlyList<TrackItem> _tracks = Array.Empty<TrackItem>();

    public PlaylistDetailPage()
    {
        InitializeComponent();
        if (!_services.CanUseHomeControl) PushPlaylistBtn.Visibility = Visibility.Collapsed;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        var playlistId = e.Parameter switch
        {
            PlaylistItem p => p.Id,
            string s when !string.IsNullOrWhiteSpace(s) => s,
            _ => "tf-pl-01"
        };
        using (_services.MainWindow?.BeginLoading("正在读取歌单…"))
        {
            _playlist = e.Parameter as PlaylistItem ?? await _services.ActiveRepository.GetPlaylistAsync(playlistId);
            try
            {
                if (_services.ActiveRepository is CoreMusicRepository repository)
                {
                    var detail = await repository.GetPlaylistDetailAsync(playlistId);
                    _tracks = detail.Tracks;
                    _ordered = detail.Ordered;
                    if (_playlist is not null && detail.Index >= 0)
                        _playlist = _playlist with { LastPlayedTrackId = _tracks[detail.Index].Id,
                            LastPlayedPosition = detail.Position, LastPlayedIndex = detail.Index };
                }
                else _tracks = await _services.ActiveRepository.GetPlaylistTracksAsync(playlistId);
            }
            catch (InvalidOperationException error)
            {
                _services.MainWindow?.ShowToast(error.Message);
                return;
            }
        }

        if (_playlist is not null)
        {
            var mgrSuffix = !string.IsNullOrWhiteSpace(_playlist.ManagersLabel)
                ? $" · 由 {_playlist.ManagersLabel} 管理"
                : string.Empty;
            PlaylistMetaTag.Text = $"精选歌单 · {_tracks.Count} 首{mgrSuffix}";
            PlaylistTitleText.Text = _playlist.Name;
            PlaylistDescText.Text = _playlist.Description;
            PlaylistCoverImage.Source = BrandAssets.PlaylistCover(_playlist.CoverUri);

            if (!string.IsNullOrEmpty(_playlist.LastPlayedTrackId))
            {
                var idx = _playlist.LastPlayedIndex;
                var lastTrack = idx >= 0 && idx < _tracks.Count ? _tracks[idx] : _tracks.FirstOrDefault(t => t.Id == _playlist.LastPlayedTrackId);
                if (lastTrack is not null)
                {
                    var showIndex = idx >= 0 && idx < _tracks.Count ? idx : _tracks.ToList().FindIndex(t => t.Id == lastTrack.Id);
                    ResumeBannerText.Text = $"跨端进度记忆 · 上次听到第 {showIndex + 1} 首《{lastTrack.Title}》({TrackItem.FormatTime(_playlist.LastPlayedPosition)})";
                    ResumeBanner.Visibility = Visibility.Visible;
                    PlayPlaylistText.Text = "继续播放";
                }
            }
        }

        PlaylistTrackTable.BindTracks(_tracks, _playlist?.Id, _ordered);
    }

    // 有进度时主按钮接着听，和专辑页、网页、安卓一致；要重听点横条里的「从头播放」
    private void OnPlayPlaylistClick(object sender, RoutedEventArgs e)
    {
        if (ResumeBanner.Visibility == Visibility.Visible) OnResumeProgressClick(sender, e);
        else OnPlayFromStartClick(sender, e);
    }

    private async void OnPlayFromStartClick(object sender, RoutedEventArgs e)
    {
        if (_tracks.Count > 0) await _services.PlaybackStore.PlayQueueAsync(_tracks, 0, _playlist?.Id, ordered: _ordered);
    }

    private async void OnPushPlaylistClick(object sender, RoutedEventArgs e)
    {
        var targets = await _services.ActiveRepository.GetOutputTargetsAsync();
        var flyout = new MenuFlyout();
        foreach (var target in targets.Where(t => t.Kind != OutputTargetKind.LocalDesktop))
        {
            var t = target;
            var item = new MenuFlyoutItem { Text = $"推送歌单到 {t.Name}" };
            item.Click += async (_, _) =>
            {
                if (_tracks.Count > 0)
                {
                    // 位置只属于上次那首：序号对不上时从头放，不带旧位置
                    var hasResume = _playlist is not null && !string.IsNullOrEmpty(_playlist.LastPlayedTrackId)
                        && _playlist.LastPlayedIndex >= 0 && _playlist.LastPlayedIndex < _tracks.Count;
                    var startIndex = hasResume ? _playlist!.LastPlayedIndex : 0;
                    TimeSpan? startPos = hasResume ? _playlist!.LastPlayedPosition : null;
                    var ok = await _services.PlaybackStore.PushQueueToTargetAsync(t, _tracks, startIndex, _playlist?.Name, _playlist?.Id, startPos, ordered: _ordered);
                    _services.MainWindow?.ShowToast(ok ? $"已将整张歌单「{_playlist?.Name}」（{_tracks.Count} 首）推送至 {t.Name}" : $"推送至 {t.Name} 失败");
                }
            };
            flyout.Items.Add(item);
        }
        flyout.ShowAt(PushPlaylistBtn);
    }

    private async void OnResumeProgressClick(object sender, RoutedEventArgs e)
    {
        if (_playlist is null || _tracks.Count == 0) return;
        var idx = _playlist.LastPlayedIndex;
        if (idx < 0 || idx >= _tracks.Count)
            idx = _tracks.ToList().FindIndex(track => track.Id == _playlist.LastPlayedTrackId);
        // 上次那首已经不在歌单里：从头放，不把它的位置套到第一首上
        await _services.PlaybackStore.PlayQueueAsync(_tracks, Math.Max(0, idx), _playlist.Id, idx < 0 ? null : _playlist.LastPlayedPosition, ordered: _ordered);
    }

    private async void OnDownloadAllClick(object sender, RoutedEventArgs e)
    {
        var result = await _services.ActiveRepository.DownloadSelectionAsync(_tracks);
        _services.MainWindow?.ShowToast(result);
    }

    private void OnBackClick(object sender, RoutedEventArgs e)
    {
        if (Frame.CanGoBack) Frame.GoBack();
    }
}
