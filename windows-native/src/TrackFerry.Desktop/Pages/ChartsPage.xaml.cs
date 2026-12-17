using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Pages;

public sealed partial class ChartsPage : Page
{
    private sealed record PlatformSpec(string Key, string Name, string IconKey, bool PlaysDirect, (string Key, string Title)[] Boards);

    private static readonly PlatformSpec[] Platforms =
    {
        new("netease", "网易云", "netease", true, new[] { ("hot", "热歌榜"), ("new", "新歌榜"), ("soaring", "飙升榜"), ("original", "原创榜") }),
        new("kuwo", "酷我", "kuwo", true, new[] { ("hot", "热歌榜"), ("new", "新歌榜"), ("soaring", "飙升榜"), ("sales", "畅销榜") }),
        new("kugou", "酷狗", "kugou", true, new[] { ("hot", "TOP500"), ("new", "新歌榜"), ("soaring", "飙升榜"), ("viral", "网络红歌榜") }),
        new("qq", "QQ 音乐", "qq", false, new[] { ("hot", "热歌榜"), ("new", "新歌榜"), ("soaring", "飙升榜"), ("pop", "流行指数榜") })
    };

    private sealed class ChartEntryVm
    {
        public required int Rank { get; init; }
        public required TrackItem Track { get; init; }
        public required string State { get; init; } // "library" | "online" | "missing"
        public required string PlatformKey { get; init; }
        public required string PlatformName { get; init; }
        public string Origin { get; init; } = "";
    }

    private readonly AppServices _services = AppServices.Instance;
    private List<ChartEntryVm> _currentEntries = new();
    private string _platformKey = "netease";
    private string _boardKey = "hot";
    private bool _onlyLibrary;
    private int _focusedIndex;

    public ChartsPage()
    {
        InitializeComponent();
        Loaded += async (_, _) =>
        {
            _services.ThemeManager.ThemeChanged -= OnThemeChanged;
            _services.ThemeManager.ThemeChanged += OnThemeChanged;
            using (_services.MainWindow?.BeginLoading("正在读取榜单…"))
            {
                await LoadAsync();
            }
        };
        Unloaded += (_, _) => _services.ThemeManager.ThemeChanged -= OnThemeChanged;
    }

    private void OnThemeChanged(object? sender, Design.ThemePreset preset)
        => DispatcherQueue.TryEnqueue(RebuildHeadersAndBoard);

    private List<PlatformSpec> _platforms = Platforms.ToList();

    private async Task LoadAsync()
    {
        var remotePlats = await _services.ApiClient.GetChartPlatformsAsync();
        if (remotePlats.Count > 0)
        {
            _platforms = remotePlats.Select(p => new PlatformSpec(
                p.Key,
                p.Name,
                p.Key,
                p.Plays,
                p.Charts.Select(c => (c.Key, c.Title)).ToArray())).Where(p => p.Boards.Length > 0).ToList();
        }
        if (_platforms.Count == 0) _platforms = Platforms.ToList();
        if (!_platforms.Any(p => p.Key == _platformKey)) _platformKey = _platforms[0].Key;

        await RebuildHeadersAndBoardAsync();
    }

    private PlatformSpec CurrentPlatform => _platforms.FirstOrDefault(p => p.Key == _platformKey) ?? _platforms[0];

    private void RebuildHeadersAndBoard() => _ = RebuildHeadersAndBoardAsync();

    private async Task RebuildHeadersAndBoardAsync()
    {
        var p = _services.ThemeManager.CurrentPalette;
        var plat = CurrentPlatform;
        if (!plat.Boards.Any(b => b.Key == _boardKey))
        {
            _boardKey = plat.Boards[0].Key;
        }

        // 两行 Tab 只建一次：换榜时只改选中样式，不重建（重建会让平台图标重新加载、闪一下）
        if (!ReferenceEquals(_platformTabsFor, _platforms)) BuildPlatformTabs();
        if (_boardTabsFor != plat.Key) BuildBoardTabs(plat);
        foreach (var tab in _platformTabs)
        {
            var active = tab.Key == plat.Key;
            tab.Logo.Opacity = active ? 1.0 : 0.72;
            tab.Label.FontWeight = active ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.Medium;
            tab.Label.Foreground = new SolidColorBrush(active ? p.Ink : p.Ink2);
            tab.Line.Background = new SolidColorBrush(active ? p.Stone : Microsoft.UI.Colors.Transparent);
        }
        foreach (var tab in _boardTabs)
        {
            var active = tab.Key == _boardKey;
            tab.Label.FontWeight = active ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal;
            tab.Label.Foreground = new SolidColorBrush(active ? p.Ink : p.Ink3);
            tab.Line.Background = new SolidColorBrush(active ? p.Stone : Microsoft.UI.Colors.Transparent);
        }

        // 换榜后右侧从第一名看起（左侧焦点栏是固定的）
        ChartRowsScroller.ChangeView(null, 0, null, true);
        // 优先拉取服务端真实榜单曲目；仅沙盒演示模式下使用内置演示曲库
        var remoteTracks = await _services.ApiClient.GetChartTracksAsync(plat.Key, _boardKey);
        IReadOnlyList<TrackItem> sourceTracks = remoteTracks.Count > 0
            ? remoteTracks
            : (_services.IsSandboxMode ? await _services.SandboxRepository.GetLibraryTracksAsync() : Array.Empty<TrackItem>());

        _currentEntries = sourceTracks
            .Select((tr, rankIdx) =>
            {
                var effSrc = tr.EffectiveSourceKey;
                var rowKey = string.IsNullOrWhiteSpace(effSrc) || effSrc == "library" ? plat.IconKey : effSrc;
                var rowOrigin = tr.Origin;
                var rowName = !string.IsNullOrWhiteSpace(effSrc) && effSrc != "library"
                    ? SourceNames.DisplayName(effSrc, rowOrigin)
                    : plat.Name;
                if (string.IsNullOrWhiteSpace(rowName)) rowName = plat.Name;
                return new ChartEntryVm
                {
                    Rank = rankIdx + 1,
                    Track = tr,
                    State = tr.SourceTag == "缺失" ? "missing" : (IsOnlineTrack(tr) ? "online" : "library"),
                    PlatformKey = rowKey,
                    PlatformName = rowName,
                    Origin = rowOrigin
                };
            })
            .ToList();

        _focusedIndex = Math.Clamp(_focusedIndex, 0, Math.Max(0, _currentEntries.Count - 1));
        RenderStatsAndFocus();
        RenderRows();
    }

    private readonly List<(string Key, Border Logo, TextBlock Label, Border Line)> _platformTabs = new();
    private readonly List<(string Key, TextBlock Label, Border Line)> _boardTabs = new();
    private string? _boardTabsFor;
    private List<PlatformSpec>? _platformTabsFor;

    // 第一行：平台 Tab（原厂图标 + 文字 + 2px 强调色底线）
    private void BuildPlatformTabs()
    {
        PlatformsBar.Children.Clear();
        _platformTabs.Clear();
        _platformTabsFor = _platforms;
        _boardTabsFor = null;
        foreach (var pl in _platforms)
        {
            var target = pl;
            var content = new StackPanel { Spacing = 6 };
            var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 7, VerticalAlignment = VerticalAlignment.Center };
            var logo = new Border
            {
                Width = 18,
                Height = 18,
                CornerRadius = new CornerRadius(5),
                Child = new Image { Source = BrandAssets.SourceIcon(target.IconKey), Stretch = Stretch.UniformToFill }
            };
            var label = new TextBlock { Text = target.Name, FontSize = 14.5 };
            var line = new Border { Height = 2, CornerRadius = new CornerRadius(1) };
            row.Children.Add(logo);
            row.Children.Add(label);
            content.Children.Add(row);
            content.Children.Add(line);
            var btn = new Button
            {
                Content = content,
                Padding = new Thickness(6, 4, 14, 2),
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                BorderThickness = new Thickness(0)
            };
            btn.Click += async (_, _) =>
            {
                if (_platformKey == target.Key) return;
                _platformKey = target.Key;
                _boardKey = target.Boards[0].Key;
                _onlyLibrary = false;
                _focusedIndex = 0;
                await RebuildHeadersAndBoardAsync();
            };
            PlatformsBar.Children.Add(btn);
            _platformTabs.Add((target.Key, logo, label, line));
        }
    }

    // 第二行：当前平台的榜单 Tab，纯文字
    private void BuildBoardTabs(PlatformSpec plat)
    {
        ChartsBar.Children.Clear();
        _boardTabs.Clear();
        _boardTabsFor = plat.Key;
        foreach (var b in plat.Boards)
        {
            var board = b;
            var key = board.Key;
            var wrap = new StackPanel { Spacing = 4 };
            var label = new TextBlock { Text = board.Title, FontSize = 13.5 };
            var line = new Border { Height = 2, CornerRadius = new CornerRadius(1) };
            wrap.Children.Add(label);
            wrap.Children.Add(line);
            var btn = new Button
            {
                Content = wrap,
                Padding = new Thickness(6, 4, 14, 2),
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                BorderThickness = new Thickness(0)
            };
            btn.Click += async (_, _) =>
            {
                if (_boardKey == key) return;
                _boardKey = key;
                _onlyLibrary = false;
                _focusedIndex = 0;
                await RebuildHeadersAndBoardAsync();
            };
            ChartsBar.Children.Add(btn);
            _boardTabs.Add((key, label, line));
        }
    }

    private static bool IsOnlineTrack(TrackItem t) => t.IsOnlineSource;

    private void RenderStatsAndFocus()
    {
        var plat = CurrentPlatform;
        var total = _currentEntries.Count;
        var inLib = _currentEntries.Count(e => e.State == "library");
        var online = _currentEntries.Count(e => e.State == "online");
        var missing = _currentEntries.Count(e => e.State == "missing");

        StatTotalText.Text = total.ToString();
        StatLibraryText.Text = inLib.ToString();
        StatOnlineText.Text = online.ToString();
        StatNoneText.Text = missing.ToString();

        var playable = _onlyLibrary ? inLib : (inLib + online);
        PlayAllChartLabel.Text = _onlyLibrary ? $"播放这 {inLib} 首" : $"播放全榜 {playable} 首";
        ChartWhenText.Text = $"{plat.Name} · 刚刚更新";
        if (!plat.PlaysDirect)
        {
            ChartNoteText.Text = "QQ 音乐的歌这里放不了：曲库没有的，按歌名到开着的平台上找。";
            ChartNoteText.Visibility = Visibility.Visible;
        }
        else
        {
            ChartNoteText.Visibility = Visibility.Collapsed;
        }

        UpdateFocusCard(_focusedIndex);
    }

    private void UpdateFocusCard(int index)
    {
        if (index < 0 || index >= _currentEntries.Count) return;
        _focusedIndex = index;
        var entry = _currentEntries[index];
        FocusCoverImage.Source = BrandAssets.CoverFor(entry.Track.CoverUri, entry.Track.AlbumTitle ?? entry.Track.Title, index);
        FocusRankText.Text = entry.Rank.ToString("00");
        FocusTitleText.Text = entry.Track.Title;
        FocusArtistText.Text = entry.Track.ArtistName;
    }

    private void RenderRows()
    {
        var p = _services.ThemeManager.CurrentPalette;

        FilterAllBtn.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        FilterAllBtn.Foreground = new SolidColorBrush(!_onlyLibrary ? p.Stone : p.Ink3);
        FilterAllBtn.FontWeight = !_onlyLibrary ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.Normal;
        FilterAllBtn.BorderBrush = new SolidColorBrush(!_onlyLibrary ? p.Stone : Microsoft.UI.Colors.Transparent);
        FilterAllBtn.BorderThickness = new Thickness(0, 0, 0, 2);
        FilterAllBtn.CornerRadius = new CornerRadius(0);

        FilterLibraryBtn.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        FilterLibraryBtn.Foreground = new SolidColorBrush(_onlyLibrary ? p.Stone : p.Ink3);
        FilterLibraryBtn.FontWeight = _onlyLibrary ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.Normal;
        FilterLibraryBtn.BorderBrush = new SolidColorBrush(_onlyLibrary ? p.Stone : Microsoft.UI.Colors.Transparent);
        FilterLibraryBtn.BorderThickness = new Thickness(0, 0, 0, 2);
        FilterLibraryBtn.CornerRadius = new CornerRadius(0);

        ChartRowsStack.Children.Clear();
        var visible = _onlyLibrary
            ? _currentEntries.Where(e => e.State == "library").ToList()
            : _currentEntries;

        if (visible.Count == 0)
        {
            ChartRowsStack.Children.Add(new TextBlock
            {
                Text = _onlyLibrary ? "这张榜上的歌，曲库里一首都还没有。" : "没有。",
                FontSize = 13.5,
                Foreground = new SolidColorBrush(p.Ink3),
                Margin = new Thickness(4, 24, 0, 0)
            });
            return;
        }

        foreach (var item in visible)
        {
            var entry = item;
            var entryIdx = _currentEntries.IndexOf(entry);

            var grid = new Grid { ColumnSpacing = 12, Padding = new Thickness(10, 8, 10, 8) };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(32) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(52) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            // 排名：前三名高亮
            grid.Children.Add(new TextBlock
            {
                Text = entry.Rank.ToString("00"),
                FontSize = entry.Rank <= 3 ? 15 : 13,
                FontWeight = entry.Rank <= 3 ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = new SolidColorBrush(entry.Rank <= 3 ? p.Stone : p.Ink3),
                VerticalAlignment = VerticalAlignment.Center
            });

            // 真实封面
            var cover = new Border
            {
                Width = 42,
                Height = 42,
                CornerRadius = new CornerRadius(9),
                BorderBrush = new SolidColorBrush(p.Line),
                BorderThickness = new Thickness(1),
                Child = new Image { Source = BrandAssets.CoverFor(entry.Track.CoverUri, entry.Track.AlbumTitle ?? entry.Track.Title, entry.Rank), Stretch = Stretch.UniformToFill }
            };
            Grid.SetColumn(cover, 1);
            grid.Children.Add(cover);

            // 歌名 + 歌手
            var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
            info.Children.Add(new TextBlock
            {
                Text = entry.Track.Title,
                FontSize = 14,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = new SolidColorBrush(p.Ink),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            info.Children.Add(new TextBlock
            {
                Text = entry.Track.ArtistName,
                FontSize = 12,
                Foreground = new SolidColorBrush(p.Ink2),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            Grid.SetColumn(info, 2);
            grid.Children.Add(info);

            // 来源/状态微标（1:1 Web bd-state：曲库 / 平台图标+平台名）
            FrameworkElement stateEl;
            if (entry.State == "library")
            {
                stateEl = new Border
                {
                    CornerRadius = new CornerRadius(7),
                    Padding = new Thickness(8, 2, 8, 2),
                    Background = new SolidColorBrush(p.Elevated),
                    BorderBrush = new SolidColorBrush(p.Line),
                    BorderThickness = new Thickness(1),
                    VerticalAlignment = VerticalAlignment.Center,
                    Child = new TextBlock { Text = "曲库", FontSize = 11, Foreground = new SolidColorBrush(p.Stone) }
                };
            }
            else
            {
                var srcRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 5, VerticalAlignment = VerticalAlignment.Center };
                srcRow.Children.Add(new Controls.SourceBadgeControl(entry.PlatformKey, entry.Origin, size: 15));
                srcRow.Children.Add(new TextBlock { Text = entry.PlatformName, MaxWidth = 104, TextTrimming = TextTrimming.CharacterEllipsis, FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink3), VerticalAlignment = VerticalAlignment.Center });
                stateEl = srcRow;
            }
            Grid.SetColumn(stateEl, 3);
            grid.Children.Add(stateEl);

            // 时长
            var lenTb = new TextBlock
            {
                Text = TrackItem.FormatTime(entry.Track.Duration),
                FontSize = 12,
                Foreground = new SolidColorBrush(p.Ink3),
                HorizontalAlignment = HorizontalAlignment.Right,
                VerticalAlignment = VerticalAlignment.Center
            };
            Grid.SetColumn(lenTb, 4);
            grid.Children.Add(lenTb);

            // 更多快捷按钮（加歌单先下载 / 看热评）
            var moreBtn = new Button
            {
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                BorderThickness = new Thickness(0),
                Padding = new Thickness(7, 5, 7, 5),
                CornerRadius = new CornerRadius(8),
                VerticalAlignment = VerticalAlignment.Center,
                Content = new Controls.MorphIcon { Kind = Controls.IconKind.More, Size = 13, Foreground = new SolidColorBrush(p.Ink2) }
            };
            ToolTipService.SetToolTip(moreBtn, $"《{entry.Track.Title}》的更多操作");
            moreBtn.Click += (_, _) =>
            {
                var flyout = new MenuFlyout();
                var playItem = new MenuFlyoutItem { Text = "从这首歌开始放" };
                playItem.Click += async (_, _) => await PlayFromEntryAsync(entry);
                flyout.Items.Add(playItem);

                var addItem = new MenuFlyoutItem { Text = "加入歌单…" };
                addItem.Click += async (_, _) =>
                {
                    if (_services.MainWindow is not null)
                    {
                        await _services.MainWindow.OpenAddToPlaylistSheetAsync(entry.Track);
                    }
                };
                flyout.Items.Add(addItem);

                var commentItem = new MenuFlyoutItem { Text = "查看网易云热评" };
                commentItem.Click += async (_, _) =>
                {
                    if (_services.MainWindow is not null)
                    {
                        await _services.MainWindow.OpenCommentsDrawerAsync(entry.Track);
                    }
                };
                flyout.Items.Add(commentItem);
                flyout.ShowAt(moreBtn);
            };
            Grid.SetColumn(moreBtn, 5);
            grid.Children.Add(moreBtn);

            var rowBtn = new Button
            {
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                Padding = new Thickness(0),
                CornerRadius = new CornerRadius(12),
                Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                BorderThickness = new Thickness(0),
                Content = grid
            };
            rowBtn.PointerEntered += (_, _) => UpdateFocusCard(entryIdx);
            rowBtn.Click += async (_, _) =>
            {
                UpdateFocusCard(entryIdx);
                await PlayFromEntryAsync(entry);
            };

            ChartRowsStack.Children.Add(rowBtn);
        }
    }

    private async Task PlayFromEntryAsync(ChartEntryVm entry)
    {
        var pool = (_onlyLibrary ? _currentEntries.Where(e => e.State == "library") : _currentEntries)
            .Select(e => e.Track)
            .ToList();
        var startIdx = pool.FindIndex(t => t.Id == entry.Track.Id);
        if (startIdx >= 0)
        {
            await _services.PlaybackStore.PlayQueueAsync(pool, startIdx);
        }
    }

    private async void OnPlayFocusedTrackClick(object sender, RoutedEventArgs e)
    {
        if (_focusedIndex >= 0 && _focusedIndex < _currentEntries.Count)
        {
            await PlayFromEntryAsync(_currentEntries[_focusedIndex]);
        }
    }

    private async void OnPlayAllChartClick(object sender, RoutedEventArgs e)
    {
        var pool = (_onlyLibrary ? _currentEntries.Where(x => x.State == "library") : _currentEntries)
            .Select(x => x.Track)
            .ToList();
        if (pool.Count > 0)
        {
            await _services.PlaybackStore.PlayQueueAsync(pool, 0);
        }
    }

    private async void OnSaveChartAsPlaylistClick(object sender, RoutedEventArgs e)
    {
        var plat = CurrentPlatform;
        var boardTitle = plat.Boards.FirstOrDefault(b => b.Key == _boardKey).Title ?? "榜单";
        var res = await _services.ApiClient.SaveChartAsPlaylistAsync(plat.Key, _boardKey, $"{plat.Name} {boardTitle}");
        _services.MainWindow?.ShowToast(res.Message);
    }

    private void OnFilterAllClick(object sender, RoutedEventArgs e)
    {
        _onlyLibrary = false;
        RenderStatsAndFocus();
        RenderRows();
    }

    private void OnFilterLibraryClick(object sender, RoutedEventArgs e)
    {
        _onlyLibrary = true;
        RenderStatsAndFocus();
        RenderRows();
    }
}
