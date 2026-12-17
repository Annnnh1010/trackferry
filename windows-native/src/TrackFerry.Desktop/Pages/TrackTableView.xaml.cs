using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using System.Text.Json;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Controls;
using TrackFerry.Desktop.Services;
using TrackFerry.Desktop.ViewModels;

namespace TrackFerry.Desktop.Pages;

public sealed partial class TrackTableView : UserControl
{
    private readonly AppServices _services = AppServices.Instance;
    private CoreMusicRepository? _pagedRepository;
    private JsonElement? _nextPage;
    private int _pageGeneration;
    private int _loadingGeneration = -1;
    private string _query = "";
    public LibraryViewModel ViewModel { get; } = new();

    public string? SourcePlaylistId { get; set; }
    private bool _sourceOrdered;

    public event EventHandler<TrackItem>? CommentsRequested;

    public TrackTableView()
    {
        InitializeComponent();
        TracksListView.ItemsSource = ViewModel.DisplayedTracks;
        SizeChanged += OnViewSizeChanged;
    }

    public void BindTracks(IReadOnlyList<TrackItem> tracks, string? playlistId = null, bool ordered = false)
    {
        _pageGeneration++;
        _pagedRepository = null;
        _nextPage = null;
        ViewModel.SetFilter(_query);
        SourcePlaylistId = playlistId;
        _sourceOrdered = ordered;
        ViewModel.LoadExplicitTracks(tracks);
        UpdateSortHeaders();
    }

    public Task BindPagedTracksAsync(CoreMusicRepository repository)
    {
        SourcePlaylistId = null;
        _sourceOrdered = false;
        _pagedRepository = repository;
        return ResetPagesAsync();
    }

    public void SetFilter(string query)
    {
        _query = query.Trim();
        if (_pagedRepository is null) ViewModel.SetFilter(_query);
        else _ = ResetPagesAsync();
    }

    private async Task ResetPagesAsync()
    {
        var repository = _pagedRepository;
        if (repository is null) return;
        var generation = ++_pageGeneration;
        _nextPage = null;
        ViewModel.SetFilter("");
        if (_query.Length == 0)
        {
            await LoadPageAsync(generation, first: true);
            return;
        }
        try
        {
            var rows = await repository.SearchLocalLibraryAsync(_query);
            if (generation == _pageGeneration) ViewModel.LoadExplicitTracks(rows);
        }
        catch (IOException) { }
    }

    private async Task LoadPageAsync(int generation, bool first = false)
    {
        if (_pagedRepository is not { } repository || generation != _pageGeneration ||
            _loadingGeneration == generation || (!first && _nextPage is null)) return;
        _loadingGeneration = generation;
        try
        {
            var page = await repository.GetLibraryPageAsync(first ? null : _nextPage, 80);
            if (generation != _pageGeneration) return;
            if (page.Reset)
            {
                await ResetPagesAsync();
                return;
            }
            if (first) ViewModel.LoadExplicitTracks(page.Rows);
            else ViewModel.AppendTracks(page.Rows);
            _nextPage = page.Next;
            UpdateSortHeaders();
        }
        catch (IOException) { }
        finally
        {
            if (_loadingGeneration == generation) _loadingGeneration = -1;
        }
    }

    private void OnContainerContentChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue || args.Item is not TrackItem track) return;
        args.ItemContainer.IsEnabled = !track.IsMissing;
        if (_nextPage is not null && args.ItemIndex >= ViewModel.DisplayedTracks.Count - 16)
            _ = LoadPageAsync(_pageGeneration);
        if (args.ItemContainer?.ContentTemplateRoot is DependencyObject root)
        {
            if (!_services.CanUseHomeControl && FindDescendant<Button>(root, "RowPushButton") is { } push)
                push.Visibility = Visibility.Collapsed;
            var img = FindDescendant<Image>(root, "RowCoverImage");
            if (img is not null)
            {
                img.Source = BrandAssets.CoverFor(track.CoverUri, track.AlbumTitle ?? track.Title, args.ItemIndex);
            }
            var srcIcon = FindDescendant<SourceBadgeControl>(root, "RowSourceIcon");
            if (srcIcon is not null)
            {
                var srcKey = track.EffectiveSourceKey;
                srcIcon.SetSource(track.IsMissing ? null : srcKey, track.Origin, size: 13);
            }
        }
    }

    private static T? FindDescendant<T>(DependencyObject parent, string name) where T : FrameworkElement
    {
        var count = VisualTreeHelper.GetChildrenCount(parent);
        for (var i = 0; i < count; i++)
        {
            var child = VisualTreeHelper.GetChild(parent, i);
            if (child is T fe && fe.Name == name) return fe;
            var found = FindDescendant<T>(child, name);
            if (found is not null) return found;
        }
        return null;
    }

    private void OnViewSizeChanged(object sender, SizeChangedEventArgs e)
    {
        var compact = e.NewSize.Width < 760;
        AlbumHeaderCol.Width = compact ? new GridLength(0) : new GridLength(1.3, GridUnitType.Star);
        AlbumHeaderButton.Visibility = compact ? Visibility.Collapsed : Visibility.Visible;
    }

    private void OnSortTitleClick(object sender, RoutedEventArgs e) => ToggleSort(TrackSortColumn.Title);
    private void OnSortArtistClick(object sender, RoutedEventArgs e) => ToggleSort(TrackSortColumn.Artist);
    private void OnSortAlbumClick(object sender, RoutedEventArgs e) => ToggleSort(TrackSortColumn.Album);
    private void OnSortSpecClick(object sender, RoutedEventArgs e) => ToggleSort(TrackSortColumn.AudioSpec);
    private void OnSortDurationClick(object sender, RoutedEventArgs e) => ToggleSort(TrackSortColumn.Duration);

    private void ToggleSort(TrackSortColumn col)
    {
        ViewModel.ToggleSort(col);
        UpdateSortHeaders();
    }

    private void UpdateSortHeaders()
    {
        string Mark(TrackSortColumn col, string label)
        {
            if (ViewModel.SortColumn != col) return label;
            return ViewModel.SortDescending ? $"{label} ↓" : $"{label} ↑";
        }

        TitleHeaderText.Text = Mark(TrackSortColumn.Title, "曲名");
        ArtistHeaderText.Text = Mark(TrackSortColumn.Artist, "歌手");
        AlbumHeaderText.Text = Mark(TrackSortColumn.Album, "专辑");
        SpecHeaderText.Text = Mark(TrackSortColumn.AudioSpec, "音质");
        DurationHeaderText.Text = Mark(TrackSortColumn.Duration, "操作 / 时长");
    }

    private async void OnRowAddToPlaylistClick(object sender, RoutedEventArgs e)
    {
        if (sender is not FrameworkElement fe || fe.DataContext is not TrackItem track || _services.MainWindow is null) return;
        var playlists = await _services.ActiveRepository.GetPlaylistsAsync();
        var flyout = new MenuFlyout();
        foreach (var pl in playlists)
        {
            var target = pl;
            var item = new MenuFlyoutItem { Text = $"{target.Name}（{target.DisplayTrackCount} 首）" };
            item.Click += async (_, _) => await _services.MainWindow.AddTrackToPlaylistWithDownloadAsync(track, target);
            flyout.Items.Add(item);
        }
        flyout.ShowAt(fe);
    }

    private async void OnRowPushSpeakerClick(object sender, RoutedEventArgs e)
    {
        if (sender is not FrameworkElement fe || fe.DataContext is not TrackItem track) return;
        var targets = await _services.ActiveRepository.GetOutputTargetsAsync();
        var flyout = new MenuFlyout();
        foreach (var target in targets)
        {
            var t = target;
            var item = new MenuFlyoutItem { Text = t.Kind == OutputTargetKind.LocalDesktop ? $"在本机播放" : $"推送到 {t.Name}" };
            item.Click += async (_, _) =>
            {
                if (t.Kind == OutputTargetKind.LocalDesktop)
                {
                    await _services.PlaybackStore.SelectOutputTargetAsync(t);
                    var idx = ViewModel.DisplayedTracks.IndexOf(track);
                    await _services.PlaybackStore.PlayQueueAsync(ViewModel.DisplayedTracks.ToList(), Math.Max(0, idx), SourcePlaylistId, ordered: _sourceOrdered);
                }
                else
                {
                    // 和网页一样：从这首开始，把整个列表推过去，放完接着放下一首
                    var list = ViewModel.DisplayedTracks.ToList();
                    var at = list.IndexOf(track);
                    var ok = at >= 0
                        ? await _services.PlaybackStore.PushQueueToTargetAsync(t, list, at, null, SourcePlaylistId, ordered: _sourceOrdered)
                        : await _services.PlaybackStore.PushQueueToTargetAsync(t, new[] { track }, 0);
                    _services.MainWindow?.ShowToast(ok ? $"已将《{track.Title}》推送至 {t.Name}" : $"推送至 {t.Name} 失败");
                }
            };
            flyout.Items.Add(item);
        }
        flyout.ShowAt(fe);
    }

    private async void OnListDoubleTapped(object sender, DoubleTappedRoutedEventArgs e)
    {
        if (TracksListView.SelectedItem is TrackItem selected)
        {
            var idx = ViewModel.DisplayedTracks.IndexOf(selected);
            if (idx >= 0)
            {
                await _services.PlaybackStore.PlayQueueAsync(ViewModel.DisplayedTracks.ToList(), idx, SourcePlaylistId, ordered: _sourceOrdered);
            }
        }
    }

    private void OnDragItemsStarting(object sender, DragItemsStartingEventArgs e)
    {
        var ids = e.Items.OfType<TrackItem>().Select(t => t.Id).ToList();
        if (ids.Count > 0)
        {
            e.Data.SetText(string.Join(",", ids));
            e.Data.Properties["TrackIds"] = ids;
        }
    }

    private async void OnListRightTapped(object sender, RightTappedRoutedEventArgs e)
    {
        if (e.OriginalSource is FrameworkElement fe && fe.DataContext is TrackItem clicked)
        {
            if (!TracksListView.SelectedItems.Contains(clicked))
            {
                TracksListView.SelectedItem = clicked;
            }
        }

        var selected = TracksListView.SelectedItems.OfType<TrackItem>().ToList();
        if (selected.Count == 0) return;

        var primary = selected[0];
        var flyout = new MenuFlyout();

        var playNow = new MenuFlyoutItem { Text = selected.Count > 1 ? $"立即播放已选 {selected.Count} 首" : "立即播放" };
        playNow.Click += async (_, _) => await _services.PlaybackStore.PlayQueueAsync(selected, 0, SourcePlaylistId, ordered: _sourceOrdered);
        flyout.Items.Add(playNow);

        var playNext = new MenuFlyoutItem { Text = "下一首播放" };
        playNext.Click += async (_, _) =>
        {
            for (var i = selected.Count - 1; i >= 0; i--)
            {
                var result = await _services.PlaybackStore.InsertAsync(selected[i], true);
                if (!result.Ok || selected.Count == 1)
                {
                    _services.MainWindow?.ShowToast(result.Message);
                    return;
                }
            }
            _services.MainWindow?.ShowToast($"已将 {selected.Count} 首加入下一首播放");
        };
        flyout.Items.Add(playNext);
        var playLast = new MenuFlyoutItem { Text = "放到队尾" };
        playLast.Click += async (_, _) =>
        {
            foreach (var track in selected)
            {
                var result = await _services.PlaybackStore.InsertAsync(track, false);
                if (!result.Ok || selected.Count == 1)
                {
                    _services.MainWindow?.ShowToast(result.Message);
                    return;
                }
            }
            _services.MainWindow?.ShowToast($"已将 {selected.Count} 首放到队尾");
        };
        flyout.Items.Add(playLast);

        var playlists = await _services.ActiveRepository.GetPlaylistsAsync();
        if (playlists.Count > 0 && _services.MainWindow is not null)
        {
            var addSub = new MenuFlyoutSubItem
            {
                Text = selected.Count > 1
                    ? $"加入歌单（已选 {selected.Count} 首，在线自动先下载）"
                    : "加入歌单（在线自动先下载）"
            };
            foreach (var pl in playlists)
            {
                var target = pl;
                var plItem = new MenuFlyoutItem { Text = target.Name };
                plItem.Click += async (_, _) =>
                {
                    // T9：多选时依次提交全部选中曲目，而非只提交第一首
                    foreach (var track in selected)
                    {
                        await _services.MainWindow.AddTrackToPlaylistWithDownloadAsync(track, target);
                    }
                };
                addSub.Items.Add(plItem);
            }
            flyout.Items.Add(addSub);
        }

        var commentsItem = new MenuFlyoutItem { Text = "查看热评" };
        commentsItem.Click += async (_, _) =>
        {
            var idx = ViewModel.DisplayedTracks.IndexOf(primary);
            if (idx >= 0) await _services.PlaybackStore.PlayQueueAsync(ViewModel.DisplayedTracks.ToList(), idx, SourcePlaylistId, ordered: _sourceOrdered);
            _services.MainWindow?.OpenImmersiveOverlay("comments");
            CommentsRequested?.Invoke(this, primary);
        };
        flyout.Items.Add(commentsItem);

        var downloadItem = new MenuFlyoutItem { Text = "离线缓存无损音频" };
        downloadItem.Click += async (_, _) =>
        {
            var result = await _services.ActiveRepository.DownloadSelectionAsync(selected);
            _services.MainWindow?.ShowToast(result);
        };
        flyout.Items.Add(downloadItem);

        flyout.ShowAt(TracksListView, e.GetPosition(TracksListView));
    }
}
