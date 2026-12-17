using System.Collections.ObjectModel;
using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Pages;

public sealed partial class LibraryPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private string _mode = "wall";
    private IReadOnlyList<TrackItem> _wallFavTracks = Array.Empty<TrackItem>();
    private IReadOnlyList<TrackItem> _wallAllTracks = Array.Empty<TrackItem>();
    private IReadOnlyList<AlbumItem> _wallAlbums = Array.Empty<AlbumItem>();
    private List<TrackItem> _wallRandomPicks = new();
    private readonly ObservableCollection<AlbumItem> _pagedAlbums = new();
    private readonly ObservableCollection<ArtistItem> _pagedArtists = new();
    private JsonElement? _albumCursor;
    private JsonElement? _artistCursor;
    private int _albumRequest;
    private int _artistRequest;
    private bool _albumsLoading;
    private bool _artistsLoading;

    public LibraryPage()
    {
        InitializeComponent();
        LibraryFish.Source = BrandAssets.FishMark();
        TrackTable.CommentsRequested += OnCommentsRequested;
        FeaturedAlbumWall.AlbumClicked += (_, album) => Frame.Navigate(typeof(AlbumDetailPage), album);
        Loaded += (_, _) =>
        {
            _services.ThemeManager.ThemeChanged -= OnThemeChanged;
            _services.ThemeManager.ThemeChanged += OnThemeChanged;
            _services.CoreRepository.LibraryChanged -= OnLibraryChanged;
            _services.CoreRepository.LibraryChanged += OnLibraryChanged;
        };
        Unloaded += (_, _) =>
        {
            _services.ThemeManager.ThemeChanged -= OnThemeChanged;
            _services.CoreRepository.LibraryChanged -= OnLibraryChanged;
        };
    }

    /// <summary>后台同步拿到新东西：原地换数据，不再盖加载层，不打断正在看的人。</summary>
    private void OnLibraryChanged(object? sender, EventArgs e)
    {
        DispatcherQueue.TryEnqueue(async () =>
        {
            try
            {
                switch (_mode)
                {
                    case "wall": await RenderWallFrontAsync(); break;
                    case "albums": await LoadAlbumsPageAsync(reset: true); break;
                    case "artists": await LoadArtistsPageAsync(reset: true); break;
                    case "playlists": PlaylistsGridView.ItemsSource = await _services.ActiveRepository.GetPlaylistsAsync(); break;
                    case "tracks": await BindLibraryTracksAsync(); break;
                }
            }
            catch { }
        });
    }

    private void OnThemeChanged(object? sender, Design.ThemePreset preset)
    {
        DispatcherQueue.TryEnqueue(async () =>
        {
            SyncSubTabButtons(_mode);
            if (_mode == "wall") await RenderWallFrontAsync();
        });
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        var param = e.Parameter as string;
        _mode = string.IsNullOrWhiteSpace(param) || param == "library" ? "wall" : param;
        await LoadModeAsync(_mode);
    }

    private void SyncSubTabButtons(string mode)
    {
        var p = _services.ThemeManager.CurrentPalette;
        SubTabWell.Background = Segmented.WellBrush(p);
        void StyleTab(Button btn, bool active) => Segmented.StyleSegment(btn, active, p);

        StyleTab(TabWallBtn, mode == "wall");
        StyleTab(TabAllBtn, mode == "tracks");
        StyleTab(TabAlbumsBtn, mode == "albums");
        StyleTab(TabArtistsBtn, mode == "artists");
        StyleTab(TabPlaylistsBtn, mode == "playlists");
        StyleTab(TabFavoritesBtn, mode == "favorites");
        StyleTab(TabMissingBtn, mode == "missing");
    }

    private async Task LoadModeAsync(string mode)
    {
        if (!_services.CanUseHomeControl)
        {
            TabMissingBtn.Visibility = Visibility.Collapsed;
            if (mode == "missing") mode = "wall";
        }
        _mode = mode;
        LibraryEmblem.Visibility = mode == "wall" ? Visibility.Visible : Visibility.Collapsed;
        SyncSubTabButtons(mode);
        var listMode = mode is "tracks" or "favorites";
        LocalFilterBox.Visibility = listMode ? Visibility.Visible : Visibility.Collapsed;
        PlayAllButton.Visibility = listMode || mode == "wall" ? Visibility.Visible : Visibility.Collapsed;
        RandomAllButton.Visibility = mode == "tracks" ? Visibility.Visible : Visibility.Collapsed;

        LoadingRing.IsActive = true;
        LoadingPanel.Visibility = Visibility.Visible;
        var hint = _services.MainWindow?.FirstSyncHint();
        LoadingHintText.Text = hint ?? string.Empty;
        LoadingHintText.Visibility = hint is null ? Visibility.Collapsed : Visibility.Visible;

        WallFrontScroll.Visibility = Visibility.Collapsed;
        TrackTable.Visibility = Visibility.Collapsed;
        AlbumsGridView.Visibility = Visibility.Collapsed;
        ArtistsGridView.Visibility = Visibility.Collapsed;
        PlaylistsGridView.Visibility = Visibility.Collapsed;
        MissingScrollView.Visibility = Visibility.Collapsed;

        try
        {
            switch (mode)
            {
                case "wall":
                    PageHeading.Text = "曲库";
                    PageSubHeading.Text = "";
                    await RenderWallFrontAsync();
                    WallFrontScroll.Visibility = Visibility.Visible;
                    break;

                case "favorites":
                    PageHeading.Text = "我的收藏";
                    PageSubHeading.Text = "所有曲库里收藏的歌，同一首只出现一次";
                    var favs = await ReadFavoritesAsync();
                    TrackTable.BindTracks(favs);
                    TrackTable.Visibility = Visibility.Visible;
                    break;

                case "albums":
                    PageHeading.Text = "专辑";
                    PageSubHeading.Text = "";
                    await LoadAlbumsPageAsync(reset: true);
                    AlbumsGridView.Visibility = Visibility.Visible;
                    break;

                case "artists":
                    PageHeading.Text = "歌手";
                    PageSubHeading.Text = "";
                    await LoadArtistsPageAsync(reset: true);
                    ArtistsGridView.Visibility = Visibility.Visible;
                    break;

                case "playlists":
                    PageHeading.Text = "歌单";
                    PageSubHeading.Text = "";
                    PlaylistsGridView.ItemsSource = await _services.ActiveRepository.GetPlaylistsAsync();
                    PlaylistsGridView.Visibility = Visibility.Visible;
                    break;

                case "missing":
                    PageHeading.Text = "缺歌清单";
                    PageSubHeading.Text = "小爱点歌或搜索时没找到的歌，可以转存进曲库";
                    await RenderMissingTracksAsync();
                    MissingScrollView.Visibility = Visibility.Visible;
                    break;

                default:
                    PageHeading.Text = "全部歌曲";
                    PageSubHeading.Text = "点列头排序，右键看更多操作";
                    await BindLibraryTracksAsync();
                    TrackTable.Visibility = Visibility.Visible;
                    break;
            }
        }
        finally
        {
            LoadingRing.IsActive = false;
            LoadingPanel.Visibility = Visibility.Collapsed;
            PageSubHeading.Visibility = string.IsNullOrEmpty(PageSubHeading.Text) ? Visibility.Collapsed : Visibility.Visible;
        }
    }

    private async Task BindLibraryTracksAsync()
    {
        if (_services.ActiveRepository is CoreMusicRepository core)
            await TrackTable.BindPagedTracksAsync(core);
        else
            TrackTable.BindTracks(await _services.ActiveRepository.GetLibraryTracksAsync());
    }

    private async Task<IReadOnlyList<TrackItem>> ReadFavoritesAsync()
    {
        try { return await _services.ActiveRepository.GetFavoriteTracksAsync(); }
        catch (InvalidOperationException error)
        {
            _services.MainWindow?.ShowToast(error.Message);
            return Array.Empty<TrackItem>();
        }
    }

    private async Task RenderWallFrontAsync()
    {
        var p = _services.ThemeManager.CurrentPalette;
        var repository = _services.ActiveRepository;
        var preview = repository is CoreMusicRepository core ? await core.GetLibraryPreviewAsync() :
            (await repository.GetLibraryTracksAsync(), 0, await repository.GetAlbumsAsync(), 0, await repository.GetArtistsAsync());
        var (allTracks, _, albums, _, artists) = preview;
        IReadOnlyList<TrackItem> favs;
        int? total;
        if (repository is CoreMusicRepository network && !network.IsSandboxMode)
        {
            try { (favs, total) = await network.GetFavoritePageAsync(0, 6); }
            catch (InvalidOperationException) { favs = Array.Empty<TrackItem>(); total = null; }
        }
        else
        {
            favs = await ReadFavoritesAsync();
            total = favs.Count;
        }
        var playlists = await _services.ActiveRepository.GetPlaylistsAsync();

        _wallAlbums = albums;
        _wallAllTracks = allTracks;
        _wallFavTracks = favs;
        FeaturedAlbumWall.SetAlbums(albums, shuffle: false);
        _ = DrawWallRandomPicksAsync();
        _ = LoadAllSongsAsync(_allSongsPage);

        WallFavCountText.Text = total is int count ? $"{count:N0} 首" : "";
        WallFavPreviewLeft.Children.Clear();
        WallFavPreviewRight.Children.Clear();
        var previewTracks = favs.Where(track => !track.IsMissing).ToList();
        for (var i = 0; i < Math.Min(6, previewTracks.Count); i++)
        {
            var card = BuildDesktopTrackCard(previewTracks[i], previewTracks, i, i, favorites: true);
            if (i < 3) WallFavPreviewLeft.Children.Add(card);
            else WallFavPreviewRight.Children.Add(card);
        }

        WallPlaylistCountText.Text = $"{playlists.Count:N0} 张";
        WallPlaylistsRail.Children.Clear();
        for (var i = 0; i < playlists.Count; i++)
        {
            var pl = playlists[i];
            var card = new StackPanel { Width = 156, Spacing = 6 };
            card.Children.Add(new Border
            {
                Width = 156,
                Height = 156,
                CornerRadius = new CornerRadius(10),
                Background = new SolidColorBrush(p.Elevated),
                Child = new Image { Source = BrandAssets.PlaylistCover(pl.CoverUri), Stretch = Stretch.UniformToFill }
            });
            card.Children.Add(new TextBlock { Text = pl.Name, FontSize = 13.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink), TextTrimming = TextTrimming.CharacterEllipsis });
            card.Children.Add(new TextBlock { Text = $"{pl.DisplayTrackCount} 首", FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink3) });

            var btn = new Button
            {
                Padding = new Thickness(0),
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                BorderThickness = new Thickness(0),
                Content = card
            };
            btn.Click += (_, _) => Frame.Navigate(typeof(PlaylistDetailPage), pl);
            WallPlaylistsRail.Children.Add(btn);
        }

        WallArtistsRail.Children.Clear();
        for (var i = 0; i < artists.Count; i++)
        {
            var art = artists[i];
            var card = new StackPanel { Width = 116, Spacing = 7, HorizontalAlignment = HorizontalAlignment.Center };
            card.Children.Add(new Border
            {
                Width = 104,
                Height = 104,
                CornerRadius = new CornerRadius(52),
                Background = new SolidColorBrush(p.Elevated),
                HorizontalAlignment = HorizontalAlignment.Center,
                Child = new Image { Source = BrandAssets.CoverFor(art.AvatarUri, art.Name, i + 2), Stretch = Stretch.UniformToFill }
            });
            card.Children.Add(new TextBlock { Text = art.Name, FontSize = 13, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink), HorizontalAlignment = HorizontalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis });

            var btn = new Button
            {
                Padding = new Thickness(0),
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                BorderThickness = new Thickness(0),
                Content = card
            };
            btn.Click += (_, _) => Frame.Navigate(typeof(ArtistDetailPage), art);
            WallArtistsRail.Children.Add(btn);
        }
    }

    private int _picksRequest;

    /// <summary>
    /// 从整个曲库抽 6 首：先问服务端（和网页、安卓同一套抽法），连不上才从本机已同步的歌里抽。
    /// 本机预览只有最新收录的几十首，只在离线时兜底。
    /// </summary>
    private async Task DrawWallRandomPicksAsync()
    {
        var request = ++_picksRequest;
        IReadOnlyList<TrackItem>? drawn = null;
        if (_services.ActiveRepository is CoreMusicRepository core)
        {
            try { var shelf = await core.GetLibraryShelfAsync(); drawn = shelf?.Picks; OnShelfDrawn(shelf); }
            catch (Exception ex) when (ex is not OperationCanceledException) { TrackFerry.CoreBridge.Diagnostics.DiagLog.W("曲库", $"随手翻到的取不到：{ex.Message}"); }
        }
        if (request != _picksRequest) return;
        // 显示 6 首，播放时整组（服务端给的 12 首）都进队列，和网页一致
        _wallRandomPicks = drawn is { Count: > 0 }
            ? drawn.ToList()
            : _wallAllTracks.OrderBy(_ => Random.Shared.Next()).Take(12).ToList();
        RenderWallRandomPicks();
    }

    /// <summary>曲库页的倾斜墙沿用本机专辑，这里不用服务端抽的那批。</summary>
    private static void OnShelfDrawn((IReadOnlyList<TrackItem> Picks, IReadOnlyList<AlbumItem> Wall)? shelf) { }

    private void RenderWallRandomPicks()
    {
        WallRandomPicksLeft.Children.Clear();
        WallRandomPicksRight.Children.Clear();

        for (var i = 0; i < Math.Min(6, _wallRandomPicks.Count); i++)
        {
            var card = BuildDesktopTrackCard(_wallRandomPicks[i], _wallRandomPicks, i, i + 3);
            if (i < 3) WallRandomPicksLeft.Children.Add(card);
            else WallRandomPicksRight.Children.Add(card);
        }
    }

    private Border BuildDesktopTrackCard(TrackItem t, IReadOnlyList<TrackItem> list, int idx, int coverSeed, bool favorites = false)
    {
        var p = _services.ThemeManager.CurrentPalette;
        var grid = new Grid { ColumnSpacing = 12, Padding = new Thickness(12, 9, 12, 9) };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        grid.Children.Add(new Border
        {
            Width = 46,
            Height = 46,
            CornerRadius = new CornerRadius(8),
            Background = new SolidColorBrush(p.Bg),
            Child = new Image { Source = BrandAssets.CoverFor(t.CoverUri, t.AlbumTitle ?? t.Title, coverSeed), Stretch = Stretch.UniformToFill }
        });

        var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
        info.Children.Add(new TextBlock { Text = t.Title, FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink), TextTrimming = TextTrimming.CharacterEllipsis });
        info.Children.Add(new TextBlock { Text = $"{t.ArtistName} · {t.AlbumTitle}", FontSize = 12, Foreground = new SolidColorBrush(p.Ink2), TextTrimming = TextTrimming.CharacterEllipsis });
        Grid.SetColumn(info, 1);
        grid.Children.Add(info);

        var rightMeta = new StackPanel { VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Right, Spacing = 2 };
        rightMeta.Children.Add(new TextBlock { Text = TrackItem.FormatTime(t.Duration), FontSize = 12, Foreground = new SolidColorBrush(p.Ink2), HorizontalAlignment = HorizontalAlignment.Right });
        rightMeta.Children.Add(new TextBlock { Text = t.AudioSpecLabel, FontSize = 10.5, Foreground = new SolidColorBrush(p.Ink3), HorizontalAlignment = HorizontalAlignment.Right });
        Grid.SetColumn(rightMeta, 2);
        grid.Children.Add(rightMeta);

        // 不画 1px 描边：半透明细线压在圆角上会出锯齿，靠底色区分卡片，悬停时加深一层
        var hover = new SolidColorBrush(global::Windows.UI.Color.FromArgb(p.IsDark ? (byte)22 : (byte)12, p.Ink.R, p.Ink.G, p.Ink.B));
        var card = new Border
        {
            CornerRadius = new CornerRadius(12),
            Background = new SolidColorBrush(p.Elevated),
            Child = grid
        };
        card.PointerEntered += (_, _) => grid.Background = hover;
        card.PointerExited += (_, _) => grid.Background = null;
        card.Tapped += async (_, _) =>
        {
            if (!favorites) await _services.PlaybackStore.PlayQueueAsync(list, idx);
            else
            {
                var tracks = await ReadFavoritesAsync();
                var selected = tracks.ToList().FindIndex(track => track.Id == t.Id && track.EntryRef == t.EntryRef);
                if (selected >= 0) await _services.PlaybackStore.PlayQueueAsync(tracks, selected);
                else _services.MainWindow?.ShowToast("收藏已变化，请刷新");
            }
        };
        return card;
    }

    // ---------- 全部歌曲（曲库最下方）：服务端排序分页，一页 50 首 ----------

    private string _allSongsSort = "added";
    private int _allSongsPage = 1;
    private int _allSongsPages = 1;
    private int _allSongsRequest;
    private IReadOnlyList<TrackItem> _allSongsItems = Array.Empty<TrackItem>();

    private async Task LoadAllSongsAsync(int page, bool scrollToTop = false)
    {
        if (_services.ActiveRepository is not CoreMusicRepository core)
        {
            AllSongsSection.Visibility = Visibility.Collapsed;
            return;
        }
        var request = ++_allSongsRequest;
        AllSongsSection.Visibility = Visibility.Visible;
        SyncAllSongsSort();
        if (_allSongsItems.Count == 0) ShowAllSongsState("正在加载歌曲…", retry: false);
        else AllSongsList.Opacity = 0.55;

        CoreMusicRepository.TrackCatalogPage result;
        try
        {
            result = await core.GetAllTracksPageAsync(page, _allSongsSort);
        }
        catch
        {
            if (request != _allSongsRequest) return;
            AllSongsList.Opacity = 1;
            ShowAllSongsState("没取到歌曲列表，检查一下和服务器的连接。", retry: true);
            return;
        }
        if (request != _allSongsRequest) return;

        AllSongsList.Opacity = 1;
        _allSongsPage = result.Page;
        _allSongsPages = result.Pages;
        _allSongsItems = result.Items;
        if (result.Total == 0 || result.Items.Count == 0)
        {
            AllSongsSection.Visibility = Visibility.Collapsed;
            return;
        }
        AllSongsState.Visibility = Visibility.Collapsed;
        AllSongsCountText.Text = $"{result.Total:N0} 首";
        RenderAllSongsRows();

        AllSongsPager.Visibility = result.Pages > 1 ? Visibility.Visible : Visibility.Collapsed;
        AllSongsPrevBtn.IsEnabled = result.Page > 1;
        AllSongsNextBtn.IsEnabled = result.Page < result.Pages;
        AllSongsJumpBox.Text = result.Page.ToString();
        AllSongsPagesText.Text = $"/ {result.Pages:N0}";

        if (scrollToTop && WallFrontScroll.Content is UIElement content)
        {
            var y = AllSongsSection.TransformToVisual(content).TransformPoint(new global::Windows.Foundation.Point(0, 0)).Y;
            WallFrontScroll.ChangeView(null, Math.Max(0, y - 8), null);
        }
    }

    private void ShowAllSongsState(string text, bool retry)
    {
        AllSongsState.Visibility = Visibility.Visible;
        AllSongsStateText.Text = text;
        AllSongsRetryBtn.Visibility = retry ? Visibility.Visible : Visibility.Collapsed;
    }

    private void SyncAllSongsSort()
    {
        var p = _services.ThemeManager.CurrentPalette;
        AllSongsSortWell.Background = Segmented.WellBrush(p);
        Segmented.StyleSegment(AllSongsSortAddedBtn, _allSongsSort != "name", p, 12.5);
        Segmented.StyleSegment(AllSongsSortNameBtn, _allSongsSort == "name", p, 12.5);
        AllSongsSortAddedBtn.Padding = AllSongsSortNameBtn.Padding = new Thickness(12, 4, 12, 4);
        AllSongsSortAddedBtn.MinHeight = AllSongsSortNameBtn.MinHeight = 28;
    }

    /// <summary>紧凑行：序号、封面、歌名歌手、专辑、时长；只有这一页 50 行，不需要虚拟化。</summary>
    private void RenderAllSongsRows()
    {
        var p = _services.ThemeManager.CurrentPalette;
        var hover = new SolidColorBrush(global::Windows.UI.Color.FromArgb(p.IsDark ? (byte)22 : (byte)12, p.Ink.R, p.Ink.G, p.Ink.B));
        var list = _allSongsItems;
        var first = (_allSongsPage - 1) * 50;
        AllSongsList.Children.Clear();
        // 序号列按本页最大的号有几位来定宽：第 1 页不会左边空一大块，几万首时也放得下
        var digits = (first + Math.Max(1, list.Count)).ToString().Length;
        var indexWidth = 8 * digits + 4;
        for (var i = 0; i < list.Count; i++)
        {
            var t = list[i];
            var idx = i;
            var row = new Grid { ColumnSpacing = 12, Padding = new Thickness(6, 6, 12, 6), CornerRadius = new CornerRadius(8), Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent) };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(indexWidth) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(38) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(3, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(2, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(48) });

            row.Children.Add(new TextBlock { Text = (first + i + 1).ToString(), FontSize = 12, Foreground = new SolidColorBrush(p.Ink3), HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center });

            var cover = new Border
            {
                Width = 38,
                Height = 38,
                CornerRadius = new CornerRadius(6),
                Background = new SolidColorBrush(p.Elevated),
                Child = new Image { Source = BrandAssets.CoverFor(t.CoverUri, t.AlbumTitle ?? t.Title, first + i), Stretch = Stretch.UniformToFill }
            };
            Grid.SetColumn(cover, 1);
            row.Children.Add(cover);

            var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 1 };
            info.Children.Add(new TextBlock { Text = t.Title, FontSize = 13.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink), TextTrimming = TextTrimming.CharacterEllipsis });
            info.Children.Add(new TextBlock { Text = t.ArtistName, FontSize = 12, Foreground = new SolidColorBrush(p.Ink2), TextTrimming = TextTrimming.CharacterEllipsis });
            Grid.SetColumn(info, 2);
            row.Children.Add(info);

            var album = new TextBlock { Text = t.AlbumTitle ?? "", FontSize = 12, Foreground = new SolidColorBrush(p.Ink2), TextTrimming = TextTrimming.CharacterEllipsis, VerticalAlignment = VerticalAlignment.Center };
            Grid.SetColumn(album, 3);
            row.Children.Add(album);

            var dur = new TextBlock { Text = TrackItem.FormatTime(t.Duration), FontSize = 12, Foreground = new SolidColorBrush(p.Ink3), HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center };
            Grid.SetColumn(dur, 4);
            row.Children.Add(dur);

            row.PointerEntered += (_, _) => row.Background = hover;
            row.PointerExited += (_, _) => row.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
            row.Tapped += async (_, _) => await _services.PlaybackStore.PlayQueueAsync(list, idx);
            AllSongsList.Children.Add(row);
        }
    }

    private async void OnAllSongsSortClick(object sender, RoutedEventArgs e)
    {
        var sort = sender is FrameworkElement { Tag: string tag } && tag == "name" ? "name" : "added";
        if (sort == _allSongsSort) return;
        _allSongsSort = sort;
        await LoadAllSongsAsync(1);
    }

    private async void OnAllSongsPrevClick(object sender, RoutedEventArgs e) => await LoadAllSongsAsync(_allSongsPage - 1, scrollToTop: true);
    private async void OnAllSongsNextClick(object sender, RoutedEventArgs e) => await LoadAllSongsAsync(_allSongsPage + 1, scrollToTop: true);
    private async void OnAllSongsRetryClick(object sender, RoutedEventArgs e) => await LoadAllSongsAsync(_allSongsPage);
    private async void OnAllSongsJumpClick(object sender, RoutedEventArgs e) => await JumpAllSongsAsync();

    private async void OnAllSongsJumpKeyDown(object sender, Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e)
    {
        if (e.Key != global::Windows.System.VirtualKey.Enter) return;
        e.Handled = true;
        await JumpAllSongsAsync();
    }

    private async Task JumpAllSongsAsync()
    {
        if (!int.TryParse(AllSongsJumpBox.Text.Trim(), out var page) || page < 1 || page > _allSongsPages)
        {
            AllSongsJumpBox.Text = _allSongsPage.ToString();
            return;
        }
        if (page != _allSongsPage) await LoadAllSongsAsync(page, scrollToTop: true);
    }

    private async void OnRandomLibraryClick(object sender, RoutedEventArgs e)
    {
        if (sender is not Button button || !button.IsEnabled) return;
        button.IsEnabled = false;
        try
        {
            var tracks = await _services.CoreRepository.GetRandomLibraryTracksAsync();
            if (!IsLoaded) return;
            if (tracks.Count == 0) _services.MainWindow?.ShowToast("暂时没有可随机播放的歌曲");
            else await _services.PlaybackStore.PlayQueueAsync(tracks);
        }
        finally { button.IsEnabled = true; }
    }

    private async void OnAllSongsPlayClick(object sender, RoutedEventArgs e)
    {
        if (_allSongsItems.Count > 0) await _services.PlaybackStore.PlayQueueAsync(_allSongsItems, 0);
    }

    private void OnWallRedrawClick(object sender, RoutedEventArgs e)
    {
        FeaturedAlbumWall.SetAlbums(_wallAlbums, shuffle: true);
        _ = DrawWallRandomPicksAsync();
    }

    private void OnPlaylistsRailStep(object sender, RoutedEventArgs e) => StepRail(WallPlaylistsScroll, sender);
    private void OnArtistsRailStep(object sender, RoutedEventArgs e) => StepRail(WallArtistsScroll, sender);

    /// <summary>横向货架不显示滚动条，用标题行的左右按钮一次翻大半屏；触控板横滑照常可用。</summary>
    private static void StepRail(ScrollViewer rail, object sender)
    {
        var dir = sender is FrameworkElement { Tag: string t } && t == "-1" ? -1 : 1;
        var target = Math.Clamp(rail.HorizontalOffset + dir * Math.Max(160, rail.ViewportWidth * 0.8), 0, rail.ScrollableWidth);
        rail.ChangeView(target, null, null);
    }

    // ---------- 专辑 / 歌手 / 歌单网格：按宽度自适应列数，铺满整行 ----------

    private void OnTileGridSizeChanged(object sender, SizeChangedEventArgs e)
    {
        if (sender is GridView gv) ApplyTileSize(gv);
    }

    private static (int ItemWidth, int ItemHeight, int Art) TileMetrics(GridView gv, double width)
    {
        var round = gv.Name == "ArtistsGridView";
        var avail = Math.Max(0, width - gv.Padding.Right - 1);
        var minTile = round ? 150 : 176;
        var cols = Math.Max(2, (int)(avail / minTile));
        var itemW = (int)Math.Floor(avail / cols);
        // 封面边长取整，避免小数像素让圆角发虚
        var art = round ? Math.Min(itemW - 16 - 24, 150) : itemW - 16;
        var itemH = round ? art + 8 + 8 + 22 + 14 : art + 8 + 6 + 21 + 6 + 17 + 12;
        return (itemW, itemH, Math.Max(40, art));
    }

    private static void ApplyTileSize(GridView gv)
    {
        if (gv.ActualWidth < 100 || gv.ItemsPanelRoot is not ItemsWrapGrid wrap) return;
        var (w, h, art) = TileMetrics(gv, gv.ActualWidth);
        if ((int)wrap.ItemWidth == w && (int)wrap.ItemHeight == h) return;
        wrap.ItemWidth = w;
        wrap.ItemHeight = h;
        foreach (var child in wrap.Children)
        {
            if (child is SelectorItem { ContentTemplateRoot: DependencyObject root }) SizeTileArt(gv, root, art);
        }
    }

    private static void SizeTileArt(GridView gv, DependencyObject root, int art)
    {
        if (FindDescendant<Border>(root, "TileArt") is not { } b) return;
        b.Width = art;
        b.Height = art;
        if (gv.Name == "ArtistsGridView") b.CornerRadius = new CornerRadius(art / 2.0);
    }

    private static void SizeTileArt(GridView gv, ContainerContentChangingEventArgs args)
    {
        if (args.ItemContainer?.ContentTemplateRoot is not DependencyObject root) return;
        if (gv.ItemsPanelRoot is ItemsWrapGrid wrap && double.IsNaN(wrap.ItemWidth)) ApplyTileSize(gv);
        SizeTileArt(gv, root, TileMetrics(gv, gv.ActualWidth).Art);
    }

    private void OnWallRedrawPicksClick(object sender, RoutedEventArgs e) => _ = DrawWallRandomPicksAsync();

    private async void OnWallPlayRandomPicksClick(object sender, RoutedEventArgs e)
    {
        if (_wallRandomPicks.Count > 0)
        {
            await _services.PlaybackStore.PlayQueueAsync(_wallRandomPicks, 0);
        }
    }

    private void OnWallCreatePlaylistClick(object sender, RoutedEventArgs e)
        => _services.MainWindow?.OpenNewPlaylistSheet("local");

    private async void OnWallPlayFavsClick(object sender, RoutedEventArgs e)
    {
        if (_wallFavTracks.Count > 0)
        {
            await _services.PlaybackStore.PlayQueueAsync(await ReadFavoritesAsync(), 0);
        }
    }

    private async void OnWallJumpTabClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button btn && btn.Tag is string tag)
        {
            await LoadModeAsync(tag);
        }
    }

    private async Task RenderMissingTracksAsync()
    {
        var items = await _services.ApiClient.GetMissingTracksAsync();
        MissingListStack.Children.Clear();
        var palette = _services.ThemeManager.CurrentPalette;

        if (items.Count == 0)
        {
            MissingListStack.Children.Add(new Border
            {
                CornerRadius = new CornerRadius(18),
                Background = (Brush)Application.Current.Resources["TfPanelBrush"],
                BorderBrush = (Brush)Application.Current.Resources["TfLineBrush"],
                BorderThickness = new Thickness(1),
                Padding = new Thickness(20),
                Child = new TextBlock { Text = "当前没有缺歌记录，你的曲库非常完整。", Foreground = new SolidColorBrush(palette.Ink2) }
            });
            return;
        }

        foreach (var item in items)
        {
            var card = new Border
            {
                CornerRadius = new CornerRadius(18),
                Background = (Brush)Application.Current.Resources["TfPanelBrush"],
                BorderBrush = (Brush)Application.Current.Resources["TfLineBrush"],
                BorderThickness = new Thickness(1),
                Padding = new Thickness(18, 12, 18, 12)
            };

            var grid = new Grid { ColumnSpacing = 12 };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var info = new StackPanel { Spacing = 3 };
            info.Children.Add(new TextBlock { Text = $"{item.Title} — {item.Artist}", FontSize = 15, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
            info.Children.Add(new TextBlock { Text = $"由 {item.RequestedBy} 点过 {item.RequestCount} 次 · {item.Reason}", FontSize = 12, Foreground = new SolidColorBrush(palette.Ink2) });

            var acquireBtn = new Button
            {
                Content = "转存到曲库",
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(14, 6, 14, 6),
                VerticalAlignment = VerticalAlignment.Center
            };
            acquireBtn.Click += async (_, _) =>
            {
                var res = await _services.ApiClient.AcquireTrackToLibraryAsync(item.Title, item.Artist);
                PageSubHeading.Text = res.Message;
                await RenderMissingTracksAsync();
            };
            Grid.SetColumn(acquireBtn, 1);

            grid.Children.Add(info);
            grid.Children.Add(acquireBtn);
            card.Child = grid;
            MissingListStack.Children.Add(card);
        }
    }

    private async void OnSubTabClick(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement el && el.Tag is string tag)
        {
            await LoadModeAsync(tag);
        }
    }

    private void OnFilterTextChanged(object sender, TextChangedEventArgs e) => TrackTable.SetFilter(LocalFilterBox.Text);

    private async void OnPlayAllClick(object sender, RoutedEventArgs e)
    {
        if (_mode != "favorites" && _services.ActiveRepository is CoreMusicRepository core)
        {
            await _services.PlaybackStore.PlayLibraryAsync(core);
            return;
        }
        var tracks = _mode == "favorites"
            ? await ReadFavoritesAsync()
            : await _services.ActiveRepository.GetLibraryTracksAsync();
        if (tracks.Count > 0)
        {
            await _services.PlaybackStore.PlayQueueAsync(tracks, 0);
        }
    }

    private void OnAlbumGridContainerChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue || args.Item is not AlbumItem album) return;
        if (_mode == "albums" && _albumCursor is not null && args.ItemIndex >= _pagedAlbums.Count - 12)
            _ = LoadAlbumsPageAsync(reset: false);
        SizeTileArt(sender as GridView ?? AlbumsGridView, args);
        if (args.ItemContainer?.ContentTemplateRoot is DependencyObject root)
        {
            var img = FindDescendant<Image>(root, "LibAlbumCover");
            if (img is not null) img.Source = BrandAssets.CoverFor(album.CoverUri, album.Title, args.ItemIndex);
        }
    }

    private void OnArtistGridContainerChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue || args.Item is not ArtistItem artist) return;
        if (_mode == "artists" && _artistCursor is not null && args.ItemIndex >= _pagedArtists.Count - 12)
            _ = LoadArtistsPageAsync(reset: false);
        SizeTileArt(sender as GridView ?? AlbumsGridView, args);
        if (args.ItemContainer?.ContentTemplateRoot is DependencyObject root)
        {
            var img = FindDescendant<Image>(root, "LibArtistAvatar");
            if (img is not null) img.Source = BrandAssets.CoverFor(artist.AvatarUri, artist.Name, args.ItemIndex);
        }
    }

    private async Task LoadAlbumsPageAsync(bool reset)
    {
        if (_services.ActiveRepository is not CoreMusicRepository core)
        {
            _albumCursor = null;
            AlbumsGridView.ItemsSource = await _services.ActiveRepository.GetAlbumsAsync();
            return;
        }
        if (!reset && (_albumsLoading || _albumCursor is null)) return;
        var request = ++_albumRequest;
        _albumsLoading = true;
        try
        {
            var page = await core.GetAlbumsPageAsync(reset ? null : _albumCursor, 60);
            if (request != _albumRequest || _mode != "albums") return;
            if (page.Reset)
            {
                await LoadAlbumsPageAsync(reset: true);
                return;
            }
            if (reset) _pagedAlbums.Clear();
            _albumCursor = page.Next;
            AlbumsGridView.ItemsSource = _pagedAlbums;
            foreach (var row in page.Rows) _pagedAlbums.Add(row);
        }
        catch (IOException) { }
        finally { if (request == _albumRequest) _albumsLoading = false; }
    }

    private async Task LoadArtistsPageAsync(bool reset)
    {
        if (_services.ActiveRepository is not CoreMusicRepository core)
        {
            _artistCursor = null;
            ArtistsGridView.ItemsSource = await _services.ActiveRepository.GetArtistsAsync();
            return;
        }
        if (!reset && (_artistsLoading || _artistCursor is null)) return;
        var request = ++_artistRequest;
        _artistsLoading = true;
        try
        {
            var page = await core.GetArtistsPageAsync(reset ? null : _artistCursor, 60);
            if (request != _artistRequest || _mode != "artists") return;
            if (page.Reset)
            {
                await LoadArtistsPageAsync(reset: true);
                return;
            }
            if (reset) _pagedArtists.Clear();
            _artistCursor = page.Next;
            ArtistsGridView.ItemsSource = _pagedArtists;
            foreach (var row in page.Rows) _pagedArtists.Add(row);
        }
        catch (IOException) { }
        finally { if (request == _artistRequest) _artistsLoading = false; }
    }

    private void OnPlaylistGridContainerChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue || args.Item is not PlaylistItem pl) return;
        SizeTileArt(sender as GridView ?? AlbumsGridView, args);
        if (args.ItemContainer?.ContentTemplateRoot is DependencyObject root)
        {
            var img = FindDescendant<Image>(root, "LibPlaylistCover");
            if (img is not null) img.Source = BrandAssets.PlaylistCover(pl.CoverUri);
        }
    }

    private static T? FindDescendant<T>(DependencyObject parent, string name) where T : FrameworkElement
    {
        var count = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChildrenCount(parent);
        for (var i = 0; i < count; i++)
        {
            var child = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChild(parent, i);
            if (child is T fe && fe.Name == name) return fe;
            var found = FindDescendant<T>(child, name);
            if (found is not null) return found;
        }
        return null;
    }

    private void OnAlbumClicked(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is AlbumItem album) Frame.Navigate(typeof(AlbumDetailPage), album);
    }

    private void OnArtistClicked(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is ArtistItem artist) Frame.Navigate(typeof(ArtistDetailPage), artist);
    }

    private void OnPlaylistClicked(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is PlaylistItem playlist) Frame.Navigate(typeof(PlaylistDetailPage), playlist);
    }

    private async void OnCommentsRequested(object? sender, TrackItem track)
    {
        if (_services.MainWindow is not null)
        {
            await _services.MainWindow.OpenCommentsDrawerAsync(track);
        }
    }
}
