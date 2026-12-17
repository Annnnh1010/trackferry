using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.System;

namespace TrackFerry.Desktop.Pages;

public sealed partial class SearchPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private CancellationTokenSource? _search;
    private string _shelfQuery = "";
    private readonly Dictionary<string, ShelfState> _shelves = new()
    {
        ["album"] = new ShelfState(),
        ["artist"] = new ShelfState(),
    };

    private sealed class ShelfState
    {
        public List<OnlineShelfItem> Items { get; set; } = new();
        public int Total { get; set; }
        public bool More { get; set; }
        public int Page { get; set; } = 1;
        public bool Busy { get; set; }
        public bool Searched { get; set; }
    }

    public SearchPage()
    {
        InitializeComponent();
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        var query = e.Parameter as string ?? string.Empty;
        SearchInputBox.Text = query;
        await ExecuteSearchAsync(query);
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e)
    {
        _search?.Cancel();
        base.OnNavigatedFrom(e);
    }

    private async Task ExecuteSearchAsync(string query)
    {
        _search?.Cancel();
        using var request = new CancellationTokenSource();
        _search = request;
        var repository = _services.ActiveRepository;
        bool IsCurrent() => !request.IsCancellationRequested && ReferenceEquals(repository, _services.ActiveRepository);
        var normalized = query.Trim();
        BindLocal([]);
        BindRemaining([], [], []);
        _shelfQuery = normalized;
        foreach (var kind in _shelves.Keys) ResetShelf(kind);
        try
        {
            if (normalized.Length == 0) return;
            if (repository is CoreMusicRepository { IsSandboxMode: false } core)
            {
                _ = LoadShelvesAsync(core, "album", normalized, 1, request.Token);
                _ = LoadShelvesAsync(core, "artist", normalized, 1, request.Token);
                var remote = core.SearchServerAsync(normalized, request.Token);
                var local = await core.SearchLocalLibraryAsync(normalized, request.Token);
                if (IsCurrent()) BindLocal(local);
                var result = await remote;
                if (!IsCurrent()) return;
                var merged = CoreMusicRepository.MergeSearchTracks(local, result.LocalTracks);
                if (!local.SequenceEqual(merged)) BindLocal(merged);
                BindRemaining(result.OnlineTracks, result.Albums, result.Artists);
            }
            else
            {
                var result = await repository.SearchAsync(normalized, request.Token);
                if (!IsCurrent()) return;
                BindLocal(result.LocalTracks);
                BindRemaining(result.OnlineTracks, result.Albums, result.Artists);
            }
        }
        catch (OperationCanceledException) when (request.IsCancellationRequested) { }
        finally
        {
            if (ReferenceEquals(_search, request)) _search = null;
        }
    }

    private void ResetShelf(string kind)
    {
        _shelves[kind] = new ShelfState();
        RenderShelves(kind);
    }

    private async Task LoadShelvesAsync(CoreMusicRepository core, string kind, string query, int page, CancellationToken ct)
    {
        var state = _shelves[kind];
        if (state.Busy) return;
        state.Busy = true;
        RenderShelves(kind);
        try
        {
            var got = await core.SearchOnlineShelvesAsync(kind, query, page, ct);
            if (ct.IsCancellationRequested || query != _shelfQuery || !ReferenceEquals(state, _shelves[kind])) return;
            state.Items = page > 1
                ? state.Items.Concat(got.Items.Where(x => state.Items.All(y => y.ListId != x.ListId))).ToList()
                : got.Items.ToList();
            state.Total = got.Total;
            state.More = got.More;
            state.Page = got.Page;
        }
        catch (OperationCanceledException) { return; }
        catch { }
        finally
        {
            state.Busy = false;
            state.Searched = true;
            if (ReferenceEquals(state, _shelves[kind])) RenderShelves(kind);
        }
    }

    private void RenderShelves(string kind)
    {
        var p = _services.ThemeManager.CurrentPalette;
        var state = _shelves[kind];
        var artist = kind == "artist";
        var panel = artist ? OnlineArtistResultsPanel : OnlineAlbumResultsPanel;
        var count = Math.Max(state.Total, state.Items.Count);
        var label = count > state.Items.Count || state.More ? $"{count}+" : count.ToString();
        if (artist) OnlineArtistsPivotItem.Header = $"在线歌手 ({label})";
        else OnlineAlbumsPivotItem.Header = $"在线专辑 ({label})";
        panel.Children.Clear();
        if (state.Items.Count == 0)
        {
            var text = state.Busy ? "正在到在线音源上找…" : state.Searched ? (artist ? "在线音源里没找到这位歌手。" : "在线音源里没找到这张专辑。") : "";
            if (text.Length > 0) panel.Children.Add(new TextBlock { Text = text, FontSize = 13, Foreground = new SolidColorBrush(p.Ink3), Margin = new Thickness(4, 12, 0, 0) });
            return;
        }
        for (var i = 0; i < state.Items.Count; i++)
        {
            panel.Children.Add(ShelfRow(state.Items[i], i));
        }
        if (state.More)
        {
            var more = new Button
            {
                HorizontalAlignment = HorizontalAlignment.Center,
                CornerRadius = new CornerRadius(14),
                Padding = new Thickness(18, 6, 18, 6),
                IsEnabled = !state.Busy,
                Content = state.Busy ? new ProgressRing { IsActive = true, Width = 16, Height = 16 } : "加载更多",
            };
            more.Click += async (_, _) =>
            {
                if (_services.ActiveRepository is CoreMusicRepository core)
                    await LoadShelvesAsync(core, kind, _shelfQuery, state.Page + 1, CancellationToken.None);
            };
            panel.Children.Add(more);
        }
    }

    // 一行：封面（歌手是圆的）、名字、「专辑　歌手　来源　N 首　年份」，右边一个播放全部，同网页搜索页的 Group 行
    private UIElement ShelfRow(OnlineShelfItem x, int index)
    {
        var p = _services.ThemeManager.CurrentPalette;
        var artist = x.Kind == "artist";
        var row = new Grid { ColumnSpacing = 12 };
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row.Children.Add(new Border
        {
            Width = 48,
            Height = 48,
            CornerRadius = new CornerRadius(artist ? 24 : 10),
            Child = new Image { Source = BrandAssets.CoverFor(x.CoverUri, x.Name, index), Stretch = Stretch.UniformToFill }
        });
        var parts = artist
            ? new[] { "歌手", x.SourceName, x.Songs > 0 ? $"{x.Songs} 首" : "", x.Albums > 0 ? $"{x.Albums} 张专辑" : "" }
            : new[] { "专辑", x.Artist, x.SourceName, x.Songs > 0 ? $"{x.Songs} 首" : "", x.Year > 0 ? x.Year.ToString() : "" };
        var meta = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
        meta.Children.Add(new TextBlock { Text = x.Name, FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink), TextTrimming = TextTrimming.CharacterEllipsis });
        var subRow = new Grid { VerticalAlignment = VerticalAlignment.Center };
        subRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        subRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        if (!string.IsNullOrWhiteSpace(x.Source))
        {
            subRow.Children.Add(new Controls.SourceBadgeControl(x.Source, x.Origin, size: 13) { Margin = new Thickness(0, 0, 5, 0) });
        }
        var subText = new TextBlock { Text = string.Join("　", parts.Where(s => !string.IsNullOrWhiteSpace(s))), FontSize = 12, Foreground = new SolidColorBrush(p.Ink3), TextTrimming = TextTrimming.CharacterEllipsis, VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(subText, 1);
        subRow.Children.Add(subText);
        meta.Children.Add(subRow);
        Grid.SetColumn(meta, 1);
        row.Children.Add(meta);
        var open = new Button
        {
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            CornerRadius = new CornerRadius(12, 0, 0, 12),
            Padding = new Thickness(12, 8, 12, 8),
            Background = new SolidColorBrush(p.Elevated),
            BorderBrush = new SolidColorBrush(p.Line),
            BorderThickness = new Thickness(1, 1, 0, 1),
            Content = row
        };
        open.Click += (_, _) => Frame.Navigate(typeof(OnlineShelfPage), x);
        var play = new Button
        {
            VerticalAlignment = VerticalAlignment.Stretch,
            CornerRadius = new CornerRadius(0, 12, 12, 0),
            Padding = new Thickness(16, 0, 16, 0),
            Background = new SolidColorBrush(p.Elevated),
            BorderBrush = new SolidColorBrush(p.Line),
            BorderThickness = new Thickness(0, 1, 1, 1),
            Content = new Controls.MorphIcon { Kind = Controls.IconKind.Play, Size = 11, Foreground = new SolidColorBrush(p.Stone) }
        };
        ToolTipService.SetToolTip(play, artist ? $"播放{x.Name}的歌" : $"播放专辑“{x.Name}”");
        play.Click += async (_, _) => await PlayShelfAsync(x, play);
        var wrap = new Grid();
        wrap.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        wrap.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        wrap.Children.Add(open);
        Grid.SetColumn(play, 1);
        wrap.Children.Add(play);
        return wrap;
    }

    private async Task PlayShelfAsync(OnlineShelfItem x, Button sender)
    {
        if (_services.ActiveRepository is not CoreMusicRepository core) return;
        sender.IsEnabled = false;
        try
        {
            var detail = await core.GetFixedListAsync(x.ListId);
            var tracks = detail?.Entries.Where(e => e.State != "missing" || e.Why is not null).Select(e => e.Track).ToList() ?? new();
            if (tracks.Count == 0)
            {
                _services.MainWindow?.ShowToast(detail is null ? "没读到曲目，稍后再试" : $"《{x.Name}》里暂时没有能放的歌");
                return;
            }
            await _services.PlaybackStore.PlayQueueAsync(tracks, 0);
        }
        finally
        {
            sender.IsEnabled = true;
        }
    }

    private void BindLocal(IReadOnlyList<TrackItem> tracks)
    {
        LocalPivotItem.Header = $"本地曲库 ({tracks.Count})";
        LocalResultsTable.BindTracks(tracks);
    }

    private void BindRemaining(IReadOnlyList<TrackItem> tracks, IReadOnlyList<AlbumItem> albums, IReadOnlyList<ArtistItem> artists)
    {
        OnlinePivotItem.Header = $"在线聚合 ({tracks.Count})";
        AlbumsPivotItem.Header = $"专辑 ({albums.Count})";
        ArtistsPivotItem.Header = $"歌手 ({artists.Count})";
        OnlineResultsTable.BindTracks(tracks);
        RenderAlbums(albums);
        RenderArtists(artists);
    }

    private void RenderAlbums(IReadOnlyList<TrackFerry.CoreBridge.Models.AlbumItem> albums)
    {
        var p = _services.ThemeManager.CurrentPalette;
        AlbumResultsPanel.Children.Clear();
        if (albums.Count == 0)
        {
            AlbumResultsPanel.Children.Add(new TextBlock { Text = "未找到匹配的专辑。", FontSize = 13, Foreground = new SolidColorBrush(p.Ink3), Margin = new Thickness(4, 12, 0, 0) });
            return;
        }
        for (var i = 0; i < albums.Count; i++)
        {
            var alb = albums[i];
            var row = new Grid { ColumnSpacing = 12 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.Children.Add(new Border
            {
                Width = 48,
                Height = 48,
                CornerRadius = new CornerRadius(10),
                Child = new Image { Source = BrandAssets.CoverFor(alb.CoverUri, alb.Title, i), Stretch = Stretch.UniformToFill }
            });
            var meta = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
            meta.Children.Add(new TextBlock { Text = alb.Title, FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink) });
            meta.Children.Add(new TextBlock { Text = $"{alb.ArtistName} · {alb.TrackIds.Count} 首", FontSize = 12, Foreground = new SolidColorBrush(p.Ink3) });
            Grid.SetColumn(meta, 1);
            row.Children.Add(meta);
            var btn = new Button
            {
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(12, 8, 12, 8),
                Background = new SolidColorBrush(p.Elevated),
                BorderBrush = new SolidColorBrush(p.Line),
                BorderThickness = new Thickness(1),
                Content = row
            };
            btn.Click += (_, _) => Frame.Navigate(typeof(AlbumDetailPage), alb);
            AlbumResultsPanel.Children.Add(btn);
        }
    }

    private void RenderArtists(IReadOnlyList<TrackFerry.CoreBridge.Models.ArtistItem> artists)
    {
        var p = _services.ThemeManager.CurrentPalette;
        ArtistResultsPanel.Children.Clear();
        if (artists.Count == 0)
        {
            ArtistResultsPanel.Children.Add(new TextBlock { Text = "未找到匹配的歌手。", FontSize = 13, Foreground = new SolidColorBrush(p.Ink3), Margin = new Thickness(4, 12, 0, 0) });
            return;
        }
        for (var i = 0; i < artists.Count; i++)
        {
            var art = artists[i];
            var row = new Grid { ColumnSpacing = 12 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.Children.Add(new Border
            {
                Width = 44,
                Height = 44,
                CornerRadius = new CornerRadius(22),
                Child = new Image { Source = BrandAssets.CoverFor(art.AvatarUri, art.Name, i), Stretch = Stretch.UniformToFill }
            });
            var meta = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
            meta.Children.Add(new TextBlock { Text = art.Name, FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink) });
            meta.Children.Add(new TextBlock { Text = $"{art.AlbumIds.Count} 张专辑 · {art.TopTrackIds.Count} 首曲目", FontSize = 12, Foreground = new SolidColorBrush(p.Ink3) });
            Grid.SetColumn(meta, 1);
            row.Children.Add(meta);
            var btn = new Button
            {
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(12, 8, 12, 8),
                Background = new SolidColorBrush(p.Elevated),
                BorderBrush = new SolidColorBrush(p.Line),
                BorderThickness = new Thickness(1),
                Content = row
            };
            btn.Click += (_, _) => Frame.Navigate(typeof(ArtistDetailPage), art);
            ArtistResultsPanel.Children.Add(btn);
        }
    }

    private async void OnSearchClick(object sender, RoutedEventArgs e)
    {
        await ExecuteSearchAsync(SearchInputBox.Text);
    }

    private async void OnSearchKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter)
        {
            await ExecuteSearchAsync(SearchInputBox.Text);
        }
    }
}
