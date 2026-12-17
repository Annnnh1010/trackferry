using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Pages;

public sealed partial class AlbumDetailPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private AlbumItem? _album;
    private IReadOnlyList<TrackItem> _tracks = Array.Empty<TrackItem>();
    private string? _albumPlaylistId;
    private bool _rememberProgress;
    private bool _ordered;
    private int _resumeIndex = -1;
    private TimeSpan _resumePosition = TimeSpan.Zero;

    public AlbumDetailPage()
    {
        InitializeComponent();
        if (!_services.CanUseHomeControl) PushAlbumBtn.Visibility = Visibility.Collapsed;
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        var albumId = e.Parameter switch
        {
            AlbumItem a => a.Id,
            string s when !string.IsNullOrWhiteSpace(s) => s,
            _ => "tf-alb-01"
        };
        _albumPlaylistId = $"libalbum:{albumId}";
        _rememberProgress = false;
        _ordered = false;
        _resumeIndex = -1;
        _resumePosition = TimeSpan.Zero;
        ResumeBanner.Visibility = Visibility.Collapsed;
        PlayAlbumText.Text = "播放整张专辑";

        using (_services.MainWindow?.BeginLoading("正在读取专辑…"))
        {
            _album = e.Parameter as AlbumItem ?? await _services.ActiveRepository.GetAlbumAsync(albumId);
            if (_services.ActiveRepository is CoreMusicRepository repository)
            {
                var detail = await repository.GetAlbumDetailAsync(albumId);
                _tracks = detail.Tracks;
                _rememberProgress = detail.Remember;
                _ordered = detail.Ordered;
                _resumeIndex = detail.Index;
                _resumePosition = detail.Position;
            }
            else
            {
                _tracks = await _services.ActiveRepository.GetAlbumTracksAsync(albumId);
            }
        }

        if (_album is not null)
        {
            AlbumMetaTag.Text = $"{_album.Genre} · {_album.Year} · {_tracks.Count} 首";
            AlbumTitleText.Text = _album.Title;
            AlbumArtistText.Text = _album.ArtistName;
            AlbumDescText.Text = _album.Description;
            AlbumCoverImage.Source = BrandAssets.CoverFor(_album.CoverUri, _album.Title);
        }

        if (HasResume)
        {
            var lastTrack = _tracks[_resumeIndex];
            ResumeBannerText.Text = $"跨端进度记忆 · 上次听到第 {_resumeIndex + 1} 首《{lastTrack.Title}》({TrackItem.FormatTime(_resumePosition)})";
            ResumeBanner.Visibility = Visibility.Visible;
            PlayAlbumText.Text = "继续播放";
        }

        AlbumTrackTable.BindTracks(_tracks, _rememberProgress ? _albumPlaylistId : null, _ordered);
    }

    private bool HasResume => _rememberProgress && _resumeIndex >= 0 && _resumeIndex < _tracks.Count && (_resumeIndex > 0 || _resumePosition > TimeSpan.Zero);

    // 有进度时主按钮接着听，和网页、安卓一致；要重听点横条里的「从头播放」
    private async void OnPlayAlbumClick(object sender, RoutedEventArgs e)
    {
        if (HasResume)
            await _services.PlaybackStore.PlayQueueAsync(_tracks, _resumeIndex, _albumPlaylistId, _resumePosition, ordered: _ordered);
        else
            OnPlayFromStartClick(sender, e);
    }

    private async void OnPlayFromStartClick(object sender, RoutedEventArgs e)
    {
        if (_tracks.Count > 0)
            await _services.PlaybackStore.PlayQueueAsync(_tracks, 0, _rememberProgress ? _albumPlaylistId : null, ordered: _ordered);
    }

    private async void OnPushAlbumClick(object sender, RoutedEventArgs e)
    {
        var targets = await _services.ActiveRepository.GetOutputTargetsAsync();
        var flyout = new MenuFlyout();
        foreach (var target in targets.Where(t => t.Kind != OutputTargetKind.LocalDesktop))
        {
            var t = target;
            var item = new MenuFlyoutItem { Text = $"推送整张到 {t.Name}" };
            item.Click += async (_, _) =>
            {
                if (_tracks.Count > 0)
                {
                    var hasResume = HasResume;
                    var startIndex = hasResume ? _resumeIndex : 0;
                    TimeSpan? startPos = hasResume ? _resumePosition : null;
                    var ok = await _services.PlaybackStore.PushQueueToTargetAsync(
                        t, _tracks, startIndex, _album?.Title, _rememberProgress ? _albumPlaylistId : null, startPos, ordered: _ordered);
                    _services.MainWindow?.ShowToast(ok ? $"已将整张专辑《{_album?.Title}》（{_tracks.Count} 首）推送至 {t.Name}" : $"推送至 {t.Name} 失败");
                }
            };
            flyout.Items.Add(item);
        }
        flyout.ShowAt(PushAlbumBtn);
    }

    private async void OnDownloadAlbumClick(object sender, RoutedEventArgs e)
    {
        var result = await _services.ActiveRepository.DownloadSelectionAsync(_tracks);
        _services.MainWindow?.ShowToast(result);
    }

    private void OnBackClick(object sender, RoutedEventArgs e)
    {
        if (Frame.CanGoBack) Frame.GoBack();
    }
}
