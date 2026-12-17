using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace TrackFerry.Desktop.Pages;

/// <summary>
/// 在线专辑、在线歌手的曲目页，同网页 FixedListPage：读 /api/lists/{album|artist:来源:id}，
/// 曲库有的放曲库的，放不了的换一家在线音源；歌手页另有「专辑」横排和「热门歌曲」。
/// </summary>
public sealed partial class OnlineShelfPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private OnlineShelfItem? _shelf;
    private FixedListDetail? _detail;
    private bool _onlyLibrary;
    private OnlineShelfResult? _albums;
    private List<OnlineShelfItem> _albumItems = new();
    private int _albumsPage = 1;
    private bool _albumsMore;
    private bool _albumsBusy;
    private CancellationTokenSource? _load;

    public OnlineShelfPage()
    {
        InitializeComponent();
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        _shelf = e.Parameter as OnlineShelfItem;
        if (_shelf is null) return;
        var artist = _shelf.Kind == "artist";
        CoverFrame.CornerRadius = new CornerRadius(artist ? 84 : 16);
        NameText.Text = _shelf.Name;
        KindText.Text = KindLabel(_shelf.Artist);
        CoverImage.Source = BrandAssets.CoverFor(_shelf.CoverUri, _shelf.Name);
        HotSongsTitle.Visibility = artist ? Visibility.Visible : Visibility.Collapsed;
        await LoadAsync();
        if (artist) await LoadAlbumsAsync(1);
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e)
    {
        _load?.Cancel();
        base.OnNavigatedFrom(e);
    }

    private string KindLabel(string from) => _shelf?.Kind == "artist"
        ? "在线歌手 · 最热的在前"
        : "在线专辑" + (string.IsNullOrWhiteSpace(from) ? "" : $" · {from}");

    private async Task LoadAsync()
    {
        if (_shelf is null) return;
        _load?.Cancel();
        var request = new CancellationTokenSource();
        _load = request;
        LoadingRing.IsActive = true;
        ErrorBar.IsOpen = false;
        try
        {
            var detail = await _services.CoreRepository.GetFixedListAsync(_shelf.ListId, request.Token);
            if (request.IsCancellationRequested) return;
            if (detail is null)
            {
                ErrorBar.Title = _services.IsSandboxMode ? "演示模式下没有在线专辑和歌手" : "没读到这张专辑或这位歌手，稍后再试";
                ErrorBar.IsOpen = true;
                return;
            }
            _detail = detail;
            Render();
        }
        catch (OperationCanceledException) { }
        finally
        {
            if (ReferenceEquals(_load, request)) LoadingRing.IsActive = false;
        }
    }

    private void Render()
    {
        var d = _detail;
        if (d is null || _shelf is null) return;
        if (!string.IsNullOrWhiteSpace(d.Name)) NameText.Text = d.Name;
        KindText.Text = KindLabel(string.IsNullOrWhiteSpace(d.From) ? _shelf.Artist : d.From);
        if (!string.IsNullOrWhiteSpace(d.CoverUri)) CoverImage.Source = BrandAssets.CoverFor(d.CoverUri, d.Name);

        var parts = new List<string> { $"共 {d.Total:N0} 首", $"曲库有 {d.Library:N0}" };
        if (d.Online - d.ByName > 0) parts.Add($"平台有 {d.Online - d.ByName:N0}");
        if (d.ByName > 0) parts.Add($"按歌名找 {d.ByName:N0}");
        if (d.Missing > 0) parts.Add($"暂时放不了 {d.Missing:N0}");
        SumText.Text = string.Join("　", parts);
        var total = Math.Max(1, d.Total);
        MeterLibCol.Width = new GridLength(d.Library, GridUnitType.Star);
        MeterOnCol.Width = new GridLength(d.Online, GridUnitType.Star);
        MeterRestCol.Width = new GridLength(Math.Max(0, total - d.Library - d.Online), GridUnitType.Star);

        var src = string.IsNullOrWhiteSpace(d.SourceName) ? _shelf.SourceName : d.SourceName;
        WhenText.Text = $"曲目来自{(string.IsNullOrWhiteSpace(src) ? "在线平台" : src)}；曲库有的放曲库的，放不了的换一家在线音源";

        var playable = _onlyLibrary ? d.Library : d.Library + d.Online;
        PlayAllLabel.Text = _onlyLibrary ? $"播放这 {d.Library} 首" : $"播放全部 {playable} 首";
        PlayAllBtn.Visibility = playable > 0 ? Visibility.Visible : Visibility.Collapsed;
        PushBtn.Visibility = _services.CanUseHomeControl && playable > 0 ? Visibility.Visible : Visibility.Collapsed;
        OnlyLibraryBtn.Visibility = d.Library > 0 && d.Library < d.Library + d.Online ? Visibility.Visible : Visibility.Collapsed;
        OnlyLibraryLabel.Text = _onlyLibrary ? "看全部" : "只看曲库有的";
        ExportMissingBtn.Visibility = _services.CanUseHomeControl && d.Library < d.Total ? Visibility.Visible : Visibility.Collapsed;

        var dead = d.Entries.Count(x => x.Why is not null);
        DeadBar.Title = $"有 {dead} 首刚试过放不了，放的时候会自动跳过";
        DeadBar.IsOpen = dead > 0;
        FilterBox.Visibility = d.Total > 30 ? Visibility.Visible : Visibility.Collapsed;

        EntriesTable.BindTracks(PlayableTracks());
        RenderMissing();
    }

    // 刚试过放不了的留在原位（放的时候跳过）；在线哪里都没有的收到最后
    private IReadOnlyList<TrackItem> PlayableTracks() =>
        _detail?.Entries
            .Where(x => (!_onlyLibrary || x.State == "library") && (x.State != "missing" || x.Why is not null))
            .Select(x => x.Track)
            .ToList() ?? new List<TrackItem>();

    private void RenderMissing()
    {
        var p = _services.ThemeManager.CurrentPalette;
        var cannot = _detail?.Entries.Where(x => x.State == "missing" && x.Why is null && !_onlyLibrary).ToList() ?? new();
        MissingPanel.Children.Clear();
        MissingExpander.Visibility = cannot.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        MissingHeader.Text = $"暂时放不了的 {cannot.Count} 首";
        foreach (var x in cannot)
        {
            var row = new StackPanel { Spacing = 1 };
            row.Children.Add(new TextBlock { Text = x.Track.Title, FontSize = 13, Foreground = new SolidColorBrush(p.Ink) });
            row.Children.Add(new TextBlock { Text = string.IsNullOrWhiteSpace(x.Track.ArtistName) ? "没有歌手信息" : x.Track.ArtistName, FontSize = 12, Foreground = new SolidColorBrush(p.Ink3) });
            var btn = new Button
            {
                Content = row,
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Left,
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                BorderThickness = new Thickness(0),
                Padding = new Thickness(8, 6, 8, 6),
            };
            var query = $"{x.Track.Title} {x.Track.ArtistName}".Trim();
            ToolTipService.SetToolTip(btn, $"去搜《{x.Track.Title}》");
            btn.Click += (_, _) => Frame.Navigate(typeof(SearchPage), query);
            MissingPanel.Children.Add(btn);
        }
    }

    private async Task LoadAlbumsAsync(int page)
    {
        if (_shelf is null || _albumsBusy) return;
        _albumsBusy = true;
        RenderAlbums();
        try
        {
            var got = await _services.CoreRepository.GetOnlineArtistAlbumsAsync(_shelf.Source, _shelf.Id, page);
            if (page > 1)
            {
                _albumItems.AddRange(got.Items.Where(x => _albumItems.All(y => y.Id != x.Id)));
            }
            else
            {
                _albumItems = got.Items.ToList();
            }
            _albums = got;
            _albumsPage = got.Page;
            _albumsMore = got.More;
        }
        catch
        {
            if (page == 1) _albumItems = new();
        }
        finally
        {
            _albumsBusy = false;
            RenderAlbums();
        }
    }

    private void RenderAlbums()
    {
        var p = _services.ThemeManager.CurrentPalette;
        AlbumsSection.Visibility = _albumItems.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        AlbumsCountText.Text = _albums is { Total: > 0 } a ? a.Total.ToString() : "";
        AlbumsRail.Children.Clear();
        for (var i = 0; i < _albumItems.Count; i++)
        {
            var alb = _albumItems[i];
            var tile = new StackPanel { Width = 132, Spacing = 4 };
            tile.Children.Add(new Border
            {
                Width = 132,
                Height = 132,
                CornerRadius = new CornerRadius(12),
                Background = new SolidColorBrush(p.Elevated),
                Child = new Image { Source = BrandAssets.CoverFor(alb.CoverUri, alb.Name, i), Stretch = Stretch.UniformToFill },
            });
            tile.Children.Add(new TextBlock { Text = alb.Name, FontSize = 13, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink), TextWrapping = TextWrapping.Wrap, MaxLines = 2, TextTrimming = TextTrimming.CharacterEllipsis });
            var sub = string.Join(" · ", new[] { alb.Year > 0 ? alb.Year.ToString() : "", alb.Songs > 0 ? $"{alb.Songs} 首" : "" }.Where(s => s.Length > 0));
            if (sub.Length > 0) tile.Children.Add(new TextBlock { Text = sub, FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink3) });
            var btn = new Button
            {
                Content = tile,
                Padding = new Thickness(0),
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                BorderThickness = new Thickness(0),
                VerticalAlignment = VerticalAlignment.Top,
            };
            btn.Click += (_, _) => Frame.Navigate(typeof(OnlineShelfPage), alb);
            AlbumsRail.Children.Add(btn);
        }
        if (_albumsMore)
        {
            var more = new Button
            {
                Width = 132,
                Height = 132,
                CornerRadius = new CornerRadius(12),
                VerticalAlignment = VerticalAlignment.Top,
                IsEnabled = !_albumsBusy,
                Background = new SolidColorBrush(p.Elevated),
                BorderBrush = new SolidColorBrush(p.Line),
                BorderThickness = new Thickness(1),
                Content = _albumsBusy
                    ? new ProgressRing { IsActive = true, Width = 18, Height = 18 }
                    : new TextBlock { Text = "加载更多", FontSize = 13, Foreground = new SolidColorBrush(p.Ink2) },
            };
            more.Click += async (_, _) => await LoadAlbumsAsync(_albumsPage + 1);
            AlbumsRail.Children.Add(more);
        }
    }

    private async void OnPlayAllClick(object sender, RoutedEventArgs e)
    {
        var tracks = PlayableTracks();
        if (tracks.Count > 0) await _services.PlaybackStore.PlayQueueAsync(tracks, 0);
    }

    private async void OnPushClick(object sender, RoutedEventArgs e)
    {
        var tracks = PlayableTracks();
        var targets = await _services.ActiveRepository.GetOutputTargetsAsync();
        var flyout = new MenuFlyout();
        foreach (var target in targets.Where(t => t.Kind != OutputTargetKind.LocalDesktop))
        {
            var t = target;
            var item = new MenuFlyoutItem { Text = $"推送到 {t.Name}" };
            item.Click += async (_, _) =>
            {
                if (tracks.Count == 0) return;
                var ok = await _services.PlaybackStore.PushQueueToTargetAsync(t, tracks, 0, NameText.Text);
                _services.MainWindow?.ShowToast(ok ? $"已将《{NameText.Text}》（{tracks.Count} 首）推送至 {t.Name}" : $"推送至 {t.Name} 失败");
            };
            flyout.Items.Add(item);
        }
        if (flyout.Items.Count == 0) flyout.Items.Add(new MenuFlyoutItem { Text = "没有可用的音箱", IsEnabled = false });
        flyout.ShowAt(PushBtn);
    }

    private void OnOnlyLibraryClick(object sender, RoutedEventArgs e)
    {
        _onlyLibrary = !_onlyLibrary;
        Render();
    }

    private void OnFilterChanged(object sender, TextChangedEventArgs e) => EntriesTable.SetFilter(FilterBox.Text);

    private async void OnExportMissingClick(object sender, RoutedEventArgs e)
    {
        if (_shelf is null) return;
        var csv = await _services.CoreRepository.GetFixedListMissingCsvAsync(_shelf.ListId);
        if (csv is null)
        {
            _services.MainWindow?.ShowToast("导出失败，稍后再试");
            return;
        }
        var hwnd = _services.MainWindow is not null ? WindowNative.GetWindowHandle(_services.MainWindow) : IntPtr.Zero;
        if (hwnd == IntPtr.Zero) return;
        var picker = new FileSavePicker { SuggestedFileName = $"{NameText.Text} 曲库没有的" };
        InitializeWithWindow.Initialize(picker, hwnd);
        picker.FileTypeChoices.Add("CSV", new List<string> { ".csv" });
        var file = await picker.PickSaveFileAsync();
        if (file is null) return;
        await File.WriteAllTextAsync(file.Path, csv);
        _services.MainWindow?.ShowToast($"已导出到 {file.Path}");
    }

    private void OnBackClick(object sender, RoutedEventArgs e)
    {
        if (Frame.CanGoBack) Frame.GoBack();
    }

    private void OnAlbumsRailStep(object sender, RoutedEventArgs e) => RailScroll.Step(AlbumsScroll, sender);
}
