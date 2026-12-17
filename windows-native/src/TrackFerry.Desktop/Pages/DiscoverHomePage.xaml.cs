using System.Numerics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Microsoft.UI.Xaml.Shapes;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.State;
using TrackFerry.Desktop.Controls;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Services;
using global::Windows.UI;

namespace TrackFerry.Desktop.Pages;

public sealed partial class DiscoverHomePage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private IReadOnlyList<TrackItem> _allTracks = Array.Empty<TrackItem>();
    private List<TrackItem> _quickPicks = new();
    private readonly Dictionary<string, Action<bool>> _pickHearts = new();
    private readonly HashSet<string> _pendingFavorites = new();
    private string? _highlightedTrackId;
    private const int PicksShown = 6;
    private const int PicksQueueSize = 12;
    private IReadOnlyList<AlbumItem> _albums = Array.Empty<AlbumItem>();
    private IReadOnlyList<PlaylistItem> _playlists = Array.Empty<PlaylistItem>();
    private int _trackCount;
    private int _albumCount;
    private bool _showRecent;

    private readonly global::Windows.UI.ViewManagement.UISettings _ui = new();
    private (string Id, string? Uri)? _heroArt;
    private Storyboard? _heroBars;

    public DiscoverHomePage()
    {
        InitializeComponent();
        if (!_services.CanUseHomeControl)
        {
            DevicesTitle.Text = "接下来";
            DevicesAction.Text = "查看完整队列";
        }
        ApplyPaletteBrushes();
        Loaded += async (_, _) =>
        {
            _services.Recent.Changed += OnHistoryChanged;
            _ui.AnimationsEnabledChanged += OnMotionPreferenceChanged;
            await LoadAsync();
        };
        Unloaded += (_, _) =>
        {
            _services.Recent.Changed -= OnHistoryChanged;
            _picksRequest++;
            _picksPending = false;
            _pickHearts.Clear();
            _ui.AnimationsEnabledChanged -= OnMotionPreferenceChanged;
            _heroBars?.Stop();
            _services.PlaybackStore.PropertyChanged -= OnPlaybackChanged;
            _services.ThemeManager.ThemeChanged -= OnThemeChanged;
            _services.CoreRepository.LibraryChanged -= OnLibraryChanged;
        };
    }

    private void OnMotionPreferenceChanged(global::Windows.UI.ViewManagement.UISettings sender, object args)
        => DispatcherQueue.TryEnqueue(() => { if (IsLoaded) SyncHeroCard(); });

    private void OnViewportChanged(object sender, SizeChangedEventArgs args)
    {
        if (sender is not ScrollViewer viewport) return;
        var height = Math.Max(0, args.NewSize.Height - (_services.MainWindow?.PlayerBarInset ?? 0));
        viewport.Clip = new RectangleGeometry
        {
            Rect = new global::Windows.Foundation.Rect(0, 0, args.NewSize.Width, height)
        };
    }

    private static Color A(Color c, byte alpha) => Color.FromArgb(alpha, c.R, c.G, c.B);
    private static SolidColorBrush B(Color c) => new(c);

    private void ApplyPaletteBrushes()
    {
        var p = _services.ThemeManager.CurrentPalette;
        HeroStageButton.Background = HeroCommentsButton.Background = B(A(p.Ink, p.IsDark ? (byte)24 : (byte)14));
        HeroSpecChip.Background = B(A(p.Ink, 0x12));
        PlayPicksButton.Background = B(A(p.Stone, 0x12));
        DevicesSummaryChip.Background = B(A(p.Ok, 0x22));
    }

    /// <summary>后台同步拿到新曲目或歌单：原地重画三条货架，不盖加载层。</summary>
    private void OnLibraryChanged(object? sender, EventArgs e)
    {
        DispatcherQueue.TryEnqueue(async () =>
        {
            try
            {
                await LoadLibraryTilesAsync();
                _playlists = await _services.ActiveRepository.GetPlaylistsAsync();
                if (!IsLoaded) return;
                var latest = _allTracks.ToDictionary(track => track.Id);
                for (var index = 0; index < _quickPicks.Count; index++)
                {
                    var id = _quickPicks[index].Id;
                    if (!_pendingFavorites.Contains(id) && latest.TryGetValue(id, out var track))
                        _quickPicks[index] = track;
                }
                UpdateLibraryPulse();
                SyncHeroCard();
                RenderQuickPicks(reshuffle: false);
                RenderAlbumsRail();
                RenderPlaylistsRail();
            }
            catch { }
        });
    }

    private void OnThemeChanged(object? sender, ThemePreset preset)
    {
        DispatcherQueue.TryEnqueue(async () =>
        {
            ApplyPaletteBrushes();
            UpdateLibraryPulse();
            SyncHeroCard();
            await RenderHomeDevicesAsync();
            RenderQuickPicks(reshuffle: false);
            RenderAlbumsRail();
            RenderPlaylistsRail();
        });
    }

    private async Task LoadAsync()
    {
        var now = DateTime.Now;
        var days = new[] { "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六" };
        DateTagText.Text = $"{now.Month} 月 {now.Day} 日 · {days[(int)now.DayOfWeek]}";

        using (_services.MainWindow?.BeginLoading("正在读取曲库…", _services.MainWindow?.FirstSyncHint()))
        {
            await LoadLibraryTilesAsync();
        }

        if (!IsLoaded) return;
        UpdateLibraryPulse();

        _services.PlaybackStore.PropertyChanged -= OnPlaybackChanged;
        _services.PlaybackStore.PropertyChanged += OnPlaybackChanged;
        _services.ThemeManager.ThemeChanged -= OnThemeChanged;
        _services.ThemeManager.ThemeChanged += OnThemeChanged;
        _services.CoreRepository.LibraryChanged -= OnLibraryChanged;
        _services.CoreRepository.LibraryChanged += OnLibraryChanged;

        ApplyPaletteBrushes();
        SyncHeroCard();
        RenderQuickPicks();
        RenderAlbumsRail();
        _playlists = await _services.ActiveRepository.GetPlaylistsAsync();
        UpdateLibraryPulse();
        RenderPlaylistsRail();
        await RenderHomeDevicesAsync();
    }

    private async Task LoadLibraryTilesAsync()
    {
        if (_services.ActiveRepository is CoreMusicRepository core)
        {
            var preview = await core.GetLibraryPreviewAsync();
            (_allTracks, _trackCount, _albums, _albumCount) = (preview.Tracks, preview.TrackCount, preview.Albums, preview.AlbumCount);
        }
        else
        {
            _allTracks = await _services.ActiveRepository.GetLibraryTracksAsync();
            _albums = await _services.ActiveRepository.GetAlbumsAsync();
            (_trackCount, _albumCount) = (_allTracks.Count, _albums.Count);
        }
    }

    /// <summary>刊头右侧的三组大数字：曲目 / 唱片 / 歌单，中间细线隔开。</summary>
    private void UpdateLibraryPulse()
    {
        var p = _services.ThemeManager.CurrentPalette;
        LibraryPulsePanel.Children.Clear();
        (int n, string label)[] stats = { (_trackCount, "首曲目"), (_albumCount, "张唱片"), (_playlists.Count, "个歌单") };
        for (var i = 0; i < stats.Length; i++)
        {
            if (i > 0)
            {
                LibraryPulsePanel.Children.Add(new Rectangle { Width = 1, Height = 30, Fill = B(p.Line), VerticalAlignment = VerticalAlignment.Center });
            }
            var col = new StackPanel { Spacing = 0 };
            col.Children.Add(new TextBlock
            {
                Text = stats[i].n.ToString("N0"),
                FontSize = 22,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                CharacterSpacing = -10,
                Foreground = B(p.Ink),
            });
            col.Children.Add(new TextBlock { Text = stats[i].label, FontSize = 12, Foreground = B(p.Ink3) });
            LibraryPulsePanel.Children.Add(col);
        }
        QuickPickNote.Text = _trackCount > 0 ? $"从 {_trackCount:N0} 首里随手抽的" : "";
    }

    private void OnPlaybackChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs e)
    {
        if (_services.IsLocalPlayer && e.PropertyName is nameof(PlaybackStore.QueueRevision) or nameof(PlaybackStore.PlaybackMode))
            DispatcherQueue.TryEnqueue(() => { if (IsLoaded && _services.IsLocalPlayer) RenderUpcoming(); });
        if (e.PropertyName is nameof(PlaybackStore.CurrentTrack) or nameof(PlaybackStore.IsPlaying) or nameof(PlaybackStore.ActiveOutputTarget))
        {
            DispatcherQueue.TryEnqueue(() =>
            {
                if (!IsLoaded) return;
                SyncHeroCard();
                if (e.PropertyName != nameof(PlaybackStore.CurrentTrack)) return;
                var current = _services.PlaybackStore.CurrentTrack;
                if (_highlightedTrackId != current?.Id) RenderQuickPicks(reshuffle: false);
                else if (current != null) UpdatePickFavorite(current.Id, current.IsFavorite);
            });
        }
    }

    /// <summary>歌手、专辑缺哪个就省哪个，不留孤零零的「 · 」。</summary>
    private static string Byline(params string?[] parts) =>
        string.Join(" · ", parts.Where(x => !string.IsNullOrWhiteSpace(x)).Select(x => x!.Trim()));

    private void SyncHeroCard()
    {
        var store = _services.PlaybackStore;
        if (_services.IsLocalPlayer && store.CurrentTrack is null)
        {
            HeroTrackTitle.Text = "今天听点什么？";
            HeroTrackMeta.Text = "从曲库或搜索里选一首";
            HeroTrackMeta.Visibility = Visibility.Visible;
            HeroStateLabel.Text = "此刻";
            HeroSpecChip.Visibility = Visibility.Collapsed;
            HeroPlayText.Text = _trackCount > 0 ? "随机播放" : "去搜索";
            HeroPlayIcon.SetActive(false);
            HeroCoverImage.Source = BrandAssets.FishMark();
            _heroArt = null;
            return;
        }
        var track = store.CurrentTrack ?? _allTracks.FirstOrDefault();
        if (track is null) return;

        if (_heroArt != (track.Id, track.CoverUri))
        {
            _heroArt = (track.Id, track.CoverUri);
            HeroCoverImage.Source = BrandAssets.CoverFor(track.CoverUri, track.AlbumTitle ?? track.Title);
            var rgb = track.PrimaryColorRgb;
            HeroBackdrop.Background = rgb == 0 ? null : B(Color.FromArgb(15, (byte)(rgb >> 16), (byte)(rgb >> 8), (byte)rgb));
        }
        HeroTrackTitle.Text = track.Title;
        var byline = Byline(track.ArtistName, track.AlbumTitle);
        HeroTrackMeta.Text = byline;
        HeroTrackMeta.Visibility = byline.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
        var spec = track.AudioSpecLabel;
        HeroSpecText.Text = spec;
        HeroSpecChip.Visibility = string.IsNullOrWhiteSpace(spec) ? Visibility.Collapsed : Visibility.Visible;
        var output = store.ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop ? "本机" : store.ActiveOutputTarget.Name;
        var state = store.IsPlaying ? "正在播放" : store.DisplayedPositionSeconds > 0 ? "已暂停" : "待播放";
        HeroStateLabel.Text = _services.IsLocalPlayer ? state : $"{state} · {output}";
        HeroPlayIcon.SetActive(store.IsPlaying);
        HeroPlayText.Text = store.IsPlaying ? "暂停" : store.DisplayedPositionSeconds > 0 ? "继续播放" : "播放";

        var p = _services.ThemeManager.CurrentPalette;
        _heroBars?.Stop();
        _heroBars = LiveBars(HeroLiveBars, p.Stone, store.IsPlaying && _ui.AnimationsEnabled);
    }

    /// <summary>三根会跳的小音柱：在放时跟着节奏起伏，停下来就矮矮地趴着。</summary>
    private static Storyboard? LiveBars(Grid host, Color color, bool playing)
    {
        host.Children.Clear();
        host.ColumnSpacing = 2;
        host.ColumnDefinitions.Clear();
        var board = playing ? new Storyboard() : null;
        double[] periods = { 0.46, 0.62, 0.38 };
        double[] rest = { 0.45, 0.8, 0.6 };
        for (var i = 0; i < 3; i++)
        {
            host.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            var scale = new ScaleTransform { ScaleY = playing ? 0.3 : rest[i] * 0.5 };
            var bar = new Rectangle
            {
                Fill = new SolidColorBrush(color),
                RadiusX = 1.2,
                RadiusY = 1.2,
                RenderTransformOrigin = new global::Windows.Foundation.Point(0.5, 1),
                RenderTransform = scale,
            };
            Grid.SetColumn(bar, i);
            host.Children.Add(bar);
            if (board is null) continue;
            var anim = new DoubleAnimation
            {
                From = 0.25,
                To = 1,
                Duration = TimeSpan.FromSeconds(periods[i]),
                AutoReverse = true,
                RepeatBehavior = RepeatBehavior.Forever,
                BeginTime = TimeSpan.FromMilliseconds(i * 90),
                EasingFunction = new SineEase { EasingMode = EasingMode.EaseInOut },
            };
            Storyboard.SetTarget(anim, scale);
            Storyboard.SetTargetProperty(anim, "ScaleY");
            board.Children.Add(anim);
        }
        board?.Begin();
        return board;
    }

    private Button PillButton(string text, Color ink, Color? fill, bool bold)
    {
        return new Button
        {
            Content = text,
            FontSize = 12,
            Padding = new Thickness(11, 5, 11, 5),
            CornerRadius = new CornerRadius(9),
            Background = fill is { } f ? B(f) : B(Microsoft.UI.Colors.Transparent),
            BorderThickness = new Thickness(0),
            Foreground = B(ink),
            FontWeight = bold ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal,
        };
    }

    private void RenderUpcoming()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        var store = _services.PlaybackStore;
        HomeDevicesStack.Children.Clear();
        RecentLink.Visibility = Visibility.Visible;
        RecentLabel.Text = _showRecent ? "接下来" : "最近播放";
        DevicesTitle.Text = _showRecent ? "最近播放" : "接下来";
        DevicesAction.Text = _showRecent ? "清空记录" : "查看完整队列";
        DevicesLink.Visibility = _showRecent && _services.Recent.Items.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        DevicesSummaryText.Text = _showRecent ? $"{_services.Recent.Items.Count} 条" : $"{store.QueueTotalCount} 首";
        DevicesSummaryDot.Fill = B(palette.Stone);
        DevicesSummaryChip.Background = B(A(palette.Stone, 0x1E));
        if (_showRecent)
        {
            RenderRecent(palette);
            return;
        }
        foreach (var entry in store.PeekUpcoming())
        {
            var track = entry.Track;
            var row = new Grid { ColumnSpacing = 12 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.Children.Add(new Image { Width = 40, Height = 40, Source = BrandAssets.CoverFor(track.CoverUri, track.Title) });
            var label = new StackPanel { Spacing = 2 };
            label.Children.Add(new TextBlock { Text = track.Title, Foreground = B(palette.Ink), TextTrimming = TextTrimming.CharacterEllipsis });
            label.Children.Add(new TextBlock { Text = track.ArtistName, Foreground = B(palette.Ink2), FontSize = 12, TextTrimming = TextTrimming.CharacterEllipsis });
            Grid.SetColumn(label, 1);
            row.Children.Add(label);
            var button = new Button { Style = (Style)Resources["GhostButton"], Content = row, MinHeight = 58,
                HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch };
            button.Click += async (_, _) => { if (_services.IsLocalPlayer) await store.PlayUpcomingAsync(entry); };
            HomeDevicesStack.Children.Add(button);
        }
        if (HomeDevicesStack.Children.Count != 0) return;
        RenderEmpty(palette);
    }

    private void RenderEmpty(TrackFerryPalette palette)
    {
        var empty = new StackPanel { Spacing = 6, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 6, 0, 0) };
        empty.Children.Add(new Image { Source = BrandAssets.FishFull(), Width = 80, Height = 66, Stretch = Stretch.Uniform });
        empty.Children.Add(new TextBlock { Text = _showRecent ? "还没有播放记录" : "接下来想听什么？",
            FontSize = 15, Foreground = B(palette.Ink), TextAlignment = TextAlignment.Center });
        empty.Children.Add(new TextBlock { Text = _showRecent ? "在这台设备上听过的歌会留在这里" : "从曲库选一首，加入播放列表",
            FontSize = 12, Foreground = B(palette.Ink2), TextAlignment = TextAlignment.Center, TextWrapping = TextWrapping.Wrap });
        var pick = PillButton("去曲库选歌", palette.Stone, A(palette.Stone, 20), true);
        pick.HorizontalAlignment = HorizontalAlignment.Center;
        pick.Click += (_, _) => _services.MainWindow?.NavigateToSection("library");
        empty.Children.Add(pick);
        HomeDevicesStack.Children.Add(empty);
    }

    private void OnRecentClick(object sender, RoutedEventArgs args)
    {
        if (!_services.IsLocalPlayer) return;
        _showRecent = !_showRecent;
        HomeDeviceScroll.ChangeView(null, 0, null, true);
        RenderUpcoming();
    }

    private void OnHistoryChanged()
    {
        if (IsLoaded && _services.IsLocalPlayer && _showRecent) RenderUpcoming();
    }

    private void RenderRecent(TrackFerryPalette palette)
    {
        var history = _services.Recent.Items;
        if (history.Count == 0) { RenderEmpty(palette); return; }
        var identity = _services.CurrentMe;
        DateTime? previous = null;
        var current = _services.PlaybackStore.CurrentTrack?.Id;
        foreach (var entry in history)
        {
            var time = entry.Time.LocalDateTime;
            if (previous != time.Date)
            {
                previous = time.Date;
                HomeDevicesStack.Children.Add(new TextBlock
                {
                    Text = time.Date == DateTime.Today ? "今天" : time.Date == DateTime.Today.AddDays(-1) ? "昨天" : time.ToString("M月d日"),
                    FontSize = 12, Foreground = B(palette.Ink2), Margin = new Thickness(10, 8, 0, 4)
                });
            }
            var song = entry.Track(_services.RouteManager.ActiveBaseUrl);
            var row = new Grid { ColumnSpacing = 12 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.Children.Add(new Border { Width = 40, Height = 40, CornerRadius = new CornerRadius(8),
                Background = new ImageBrush { ImageSource = BrandAssets.CoverFor(song.CoverUri, song.Title), Stretch = Stretch.UniformToFill } });
            var label = new StackPanel { Spacing = 2, VerticalAlignment = VerticalAlignment.Center };
            label.Children.Add(new TextBlock { Text = entry.Title, Foreground = B(current == entry.Id ? palette.Stone : palette.Ink),
                TextTrimming = TextTrimming.CharacterEllipsis, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
            if (current == entry.Id) current = null;
            label.Children.Add(new TextBlock { Text = string.Join(" · ", new[] { entry.Artist, entry.Album }.Where(value => !string.IsNullOrWhiteSpace(value))),
                FontSize = 12, Foreground = B(palette.Ink2), TextTrimming = TextTrimming.CharacterEllipsis });
            Grid.SetColumn(label, 1);
            row.Children.Add(label);
            var clock = new TextBlock { Text = time.ToString("HH:mm"), Foreground = B(palette.Ink2), FontSize = 12, VerticalAlignment = VerticalAlignment.Center };
            Grid.SetColumn(clock, 2);
            row.Children.Add(clock);
            var button = new Button { Style = (Style)Resources["GhostButton"], Content = row,
                HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch };
            button.Click += async (_, _) =>
            {
                if (!_services.IsLocalPlayer || identity.ServerId != _services.CurrentMe.ServerId || identity.User.Id != _services.CurrentMe.User.Id) return;
                try { await _services.PlaybackStore.PlayQueueAsync([song]); }
                catch (Exception) { _services.MainWindow?.ShowToast("暂时无法播放这首歌"); }
            };
            HomeDevicesStack.Children.Add(button);
        }
    }

    private async Task RenderHomeDevicesAsync()
    {
        if (!_services.CanUseHomeControl)
        {
            if (_services.IsLocalPlayer) RenderUpcoming();
            return;
        }
        var p = _services.ThemeManager.CurrentPalette;
        var speakers = await _services.ApiClient.GetSpeakersAsync();
        if (!_services.CanUseHomeControl || !IsLoaded) return;
        var targets = await _services.ActiveRepository.GetOutputTargetsAsync();
        if (!_services.CanUseHomeControl || !IsLoaded) return;
        var onlineCount = speakers.Count(s => s.Presence == "online");
        DevicesSummaryText.Text = speakers.Count == 0 ? "暂无音箱" : $"{onlineCount}/{speakers.Count} 在线";
        DevicesSummaryDot.Fill = B(onlineCount > 0 ? p.Ok : p.Ink3);
        DevicesSummaryChip.Background = B(A(onlineCount > 0 ? p.Ok : p.Ink, 0x1E));

        HomeDevicesStack.Children.Clear();
        if (speakers.Count == 0)
        {
            HomeDevicesStack.Children.Add(new TextBlock
            {
                Text = "还没有接入音箱。去「音箱管理」登录小米账号，家里的小爱就会出现在这里。",
                TextWrapping = TextWrapping.Wrap,
                FontSize = 13,
                LineHeight = 20,
                Margin = new Thickness(0, 10, 0, 0),
                Foreground = B(p.Ink3),
            });
            return;
        }

        foreach (var spk in speakers.Take(3))
        {
            var s = spk;
            var target = targets.FirstOrDefault(t => t.Id == s.DeviceId)
                ?? targets.FirstOrDefault(t => string.Equals(t.Name, s.Name, StringComparison.OrdinalIgnoreCase))
                ?? new OutputTarget(s.DeviceId, s.Name, OutputTargetKind.XiaoAiSpeaker, s.Model, s.Presence == "online", true, s.CurrentTrackTitle);
            var isOnline = s.Presence == "online";
            var playing = isOnline && s.IsPlaying && !string.IsNullOrWhiteSpace(s.CurrentTrackTitle);

            var row = new Grid { ColumnSpacing = 12, Padding = new Thickness(8, 9, 8, 9), MinHeight = 58 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var tile = new Grid { Width = 40, Height = 40 };
            // 没在放歌时显示一只中性的音箱图标，不用小米品牌图（看着像跳到了小米的应用）
            tile.Children.Add(new Border
            {
                CornerRadius = new CornerRadius(11),
                Opacity = isOnline ? 1 : 0.45,
                Background = B(Color.FromArgb(p.IsDark ? (byte)0x1F : (byte)0x14, p.Ink.R, p.Ink.G, p.Ink.B)),
                Child = new Image { Source = BrandAssets.Speaker(), Stretch = Stretch.Uniform, Margin = new Thickness(2) },
            });
            // 右下角的在线圆点，描一圈面板底色，像贴在头像上
            tile.Children.Add(new Ellipse
            {
                Width = 11,
                Height = 11,
                HorizontalAlignment = HorizontalAlignment.Right,
                VerticalAlignment = VerticalAlignment.Bottom,
                Margin = new Thickness(0, 0, -2, -2),
                Fill = B(isOnline ? p.Ok : p.Ink3),
                Stroke = B(p.Elevated),
                StrokeThickness = 2,
            });
            row.Children.Add(tile);

            var meta = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 3 };
            meta.Children.Add(new TextBlock
            {
                Text = s.Name,
                FontSize = 14,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = B(p.Ink),
                TextTrimming = TextTrimming.CharacterEllipsis,
            });
            var status = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
            if (playing)
            {
                var bars = new Grid { Width = 10, Height = 9, VerticalAlignment = VerticalAlignment.Center };
                LiveBars(bars, p.Stone, true);
                status.Children.Add(bars);
            }
            status.Children.Add(new TextBlock
            {
                Text = !string.IsNullOrWhiteSpace(s.CurrentTrackTitle)
                    ? $"{(s.IsPlaying ? "在放" : "暂停")} · {s.CurrentTrackTitle}"
                    : (isOnline ? $"空闲 · 音量 {s.Volume}%" : "离线"),
                FontSize = 12,
                Foreground = B(playing ? p.Ink2 : p.Ink3),
                TextTrimming = TextTrimming.CharacterEllipsis,
            });
            meta.Children.Add(status);
            Grid.SetColumn(meta, 1);
            row.Children.Add(meta);

            var btns = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4, VerticalAlignment = VerticalAlignment.Center };
            var viewBtn = PillButton("查看", p.Ink2, null, false);
            async Task ViewDeviceAsync()
            {
                await _services.PlaybackStore.SelectOutputTargetAsync(target);
                _services.MainWindow?.ShowToast($"已切换到查看：{target.Name}（未推歌）");
            }
            viewBtn.Click += async (_, _) => await ViewDeviceAsync();
            btns.Children.Add(viewBtn);

            var pushBtn = PillButton("推歌", p.Stone, A(p.Stone, 0x1C), true);
            pushBtn.IsEnabled = isOnline;
            pushBtn.Click += async (_, _) =>
            {
                var cur = _services.PlaybackStore.CurrentTrack ?? _allTracks.FirstOrDefault();
                if (cur is not null)
                {
                    var ok = await _services.PlaybackStore.PushQueueToTargetAsync(target, new[] { cur }, 0);
                    _services.MainWindow?.ShowToast(ok ? $"已把《{cur.Title}》推至 {target.Name}" : $"推送至 {target.Name} 失败");
                    await RenderHomeDevicesAsync();
                }
            };
            btns.Children.Add(pushBtn);
            Grid.SetColumn(btns, 2);
            row.Children.Add(btns);

            var shell = new Border { CornerRadius = new CornerRadius(14), Background = B(Microsoft.UI.Colors.Transparent), Child = row };
            shell.PointerEntered += (_, _) => shell.Background = B(A(p.Ink, 0x0E));
            shell.PointerExited += (_, _) => shell.Background = B(Microsoft.UI.Colors.Transparent);
            shell.Tapped += async (_, args) =>
            {
                for (var node = args.OriginalSource as DependencyObject; node is not null && node != shell;
                     node = VisualTreeHelper.GetParent(node))
                {
                    if (node is Button) return;
                }
                await ViewDeviceAsync();
            };
            HomeDevicesStack.Children.Add(shell);
        }
    }

    private int _picksRequest;
    private bool _picksPending;
    private bool _picksDrawn;

    private void UpdatePickFavorite(string trackId, bool favorite)
    {
        var index = _quickPicks.FindIndex(track => track.Id == trackId);
        if (index < 0) return;
        _quickPicks[index] = _quickPicks[index] with { IsFavorite = favorite };
        if (_pickHearts.TryGetValue(trackId, out var update)) update(favorite);
    }

    private async Task SetPickFavoriteAsync(TrackItem track, bool favorite)
    {
        if (!_pendingFavorites.Add(track.Id)) return;
        var batch = _quickPicks;
        var repository = _services.ActiveRepository;
        try
        {
            var store = _services.PlaybackStore;
            var current = store.CurrentTrack;
            if (current?.Id == track.Id && current.IsFavorite == favorite)
            {
                UpdatePickFavorite(track.Id, favorite);
                return;
            }
            var error = current?.Id == track.Id ? await store.ToggleCurrentFavoriteAsync()
                : await repository.SetFavoriteAsync(track, favorite);
            if (!IsLoaded || !ReferenceEquals(repository, _services.ActiveRepository)) return;
            if (error != null) _services.MainWindow?.ShowToast(error, MainWindow.ToastKind.Error);
            else if (ReferenceEquals(batch, _quickPicks)) UpdatePickFavorite(track.Id, favorite);
        }
        catch (Exception)
        {
            if (IsLoaded) _services.MainWindow?.ShowToast("收藏没改成，再试一次", MainWindow.ToastKind.Error);
        }
        finally
        {
            _pendingFavorites.Remove(track.Id);
        }
    }

    /// <summary>
    /// 从整个曲库抽 6 首：先问服务端（和网页、安卓同一套抽法），连不上才从本机已同步的歌里抽。
    /// 本机预览只有最新收录的几十首，只在离线时兜底。新的一批到之前旧的一批留着，不闪空。
    /// </summary>
    private async Task DrawQuickPicksAsync()
    {
        var request = ++_picksRequest;
        IReadOnlyList<TrackItem>? drawn = null;
        if (_services.ActiveRepository is CoreMusicRepository core)
        {
            try
            {
                var shelf = await core.GetLibraryShelfAsync();
                if (request != _picksRequest) return;
                drawn = shelf?.Picks;
                OnShelfDrawn(shelf);
            }
            catch (Exception ex) when (ex is not OperationCanceledException) { TrackFerry.CoreBridge.Diagnostics.DiagLog.W("首页", $"随手翻到的取不到：{ex.Message}"); }
        }
        if (request != _picksRequest) return;
        _picksPending = false;
        _picksDrawn = true;
        // 显示 6 首，播放时整组（服务端给的 12 首）都进队列，和网页一致
        _quickPicks = drawn is { Count: > 0 }
            ? drawn.ToList()
            : _allTracks.OrderBy(_ => Random.Shared.Next()).Take(PicksQueueSize).ToList();
        RenderQuickPicks(reshuffle: false);
    }

    private void RenderQuickPicks(bool reshuffle = true)
    {
        var p = _services.ThemeManager.CurrentPalette;
        if (reshuffle || (_quickPicks.Count == 0 && !_picksDrawn))
        {
            if (!_picksPending || reshuffle)
            {
                _picksPending = true;
                _ = DrawQuickPicksAsync();
            }
            return;
        }
        QuickPickLeftCol.Children.Clear();
        QuickPickRightCol.Children.Clear();
        _pickHearts.Clear();
        var current = _services.PlaybackStore.CurrentTrack;
        _highlightedTrackId = current?.Id;
        if (current != null) UpdatePickFavorite(current.Id, current.IsFavorite);
        for (var i = 0; i < Math.Min(PicksShown, _quickPicks.Count); i++)
        {
            var t = _quickPicks[i];
            var idx = i;
            var isCurrent = t.Id == _highlightedTrackId;

            var grid = new Grid { ColumnSpacing = 14, Padding = new Thickness(10, 8, 8, 8) };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(18) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            // 序号：悬停时换成播放三角
            var number = new TextBlock
            {
                Text = (i + 1).ToString(),
                FontSize = 13,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = B(isCurrent ? p.StoneHi : p.Ink3),
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
            };
            var playGlyph = new MorphIcon
            {
                Kind = IconKind.Play,
                Size = 12,
                Foreground = B(p.Stone),
                Opacity = 0,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
            };
            var lead = new Grid();
            lead.Children.Add(number);
            lead.Children.Add(playGlyph);
            grid.Children.Add(lead);

            var cover = new Border
            {
                Width = 48,
                Height = 48,
                CornerRadius = new CornerRadius(10),
                Child = new Image { Source = BrandAssets.CoverFor(t.CoverUri, t.AlbumTitle ?? t.Title, idx), Stretch = Stretch.UniformToFill },
            };
            Grid.SetColumn(cover, 1);
            grid.Children.Add(cover);

            var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 3 };
            info.Children.Add(new TextBlock
            {
                Text = t.Title,
                FontSize = 14,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = B(isCurrent ? p.StoneHi : p.Ink),
                TextTrimming = TextTrimming.CharacterEllipsis,
            });
            var byline = Byline(t.ArtistName, t.AlbumTitle);
            if (byline.Length > 0)
            {
                info.Children.Add(new TextBlock { Text = byline, FontSize = 12, Foreground = B(p.Ink3), TextTrimming = TextTrimming.CharacterEllipsis });
            }
            Grid.SetColumn(info, 2);
            grid.Children.Add(info);

            var dur = new TextBlock
            {
                Text = TrackItem.FormatTime(t.Duration),
                FontSize = 12,
                FontFamily = (FontFamily)Application.Current.Resources["TfMonoFont"],
                Foreground = B(p.Ink3),
                VerticalAlignment = VerticalAlignment.Center,
            };
            Grid.SetColumn(dur, 3);
            grid.Children.Add(dur);

            var favoriteIcon = new MorphIcon { Kind = IconKind.Favorite, Active = t.IsFavorite, ActionSubject = $"《{t.Title}》", Size = 13 };
            var hovered = false;
            var favBtn = new Button
            {
                Background = B(Microsoft.UI.Colors.Transparent),
                BorderThickness = new Thickness(0),
                Padding = new Thickness(8, 6, 8, 6),
                CornerRadius = new CornerRadius(9),
                VerticalAlignment = VerticalAlignment.Center,
                Content = favoriteIcon
            };
            void ShowHeart() => favBtn.Opacity = favoriteIcon.Active || hovered || favBtn.FocusState == FocusState.Keyboard ? 1 : 0;
            void UpdateHeart(bool active)
            {
                favoriteIcon.SetActive(active);
                favoriteIcon.Foreground = B(active ? p.Heart : p.Ink2);
                ShowHeart();
            }
            _pickHearts[t.Id] = UpdateHeart;
            UpdateHeart(t.IsFavorite);
            favBtn.GotFocus += (_, _) => ShowHeart();
            favBtn.LostFocus += (_, _) => ShowHeart();
            favBtn.Click += async (_, _) => await SetPickFavoriteAsync(t, !favoriteIcon.Active);
            Grid.SetColumn(favBtn, 4);
            grid.Children.Add(favBtn);

            var row = new Border
            {
                CornerRadius = new CornerRadius(14),
                Background = B(isCurrent ? A(p.Stone, 0x10) : Microsoft.UI.Colors.Transparent),
                Child = grid,
            };
            var rest = row.Background;
            row.PointerEntered += (_, _) =>
            {
                row.Background = B(A(p.Ink, 0x10));
                number.Opacity = 0;
                playGlyph.SetActive(true);
                playGlyph.Opacity = 1;
                hovered = true;
                ShowHeart();
            };
            row.PointerExited += (_, _) =>
            {
                row.Background = rest;
                number.Opacity = 1;
                playGlyph.SetActive(false);
                playGlyph.Opacity = 0;
                hovered = false;
                ShowHeart();
            };
            row.Tapped += async (_, args) =>
            {
                for (var node = args.OriginalSource as DependencyObject; node is not null && node != row;
                     node = VisualTreeHelper.GetParent(node))
                {
                    if (node is Button) return;
                }
                await _services.PlaybackStore.PlayQueueAsync(_quickPicks, idx);
            };

            if (i < 3) QuickPickLeftCol.Children.Add(row);
            else QuickPickRightCol.Children.Add(row);
        }
    }

    private void OnShuffleQuickPicksClick(object sender, RoutedEventArgs e)
    {
        RenderQuickPicks(reshuffle: true);
    }

    private void OnOpenStageTapped(object sender, Microsoft.UI.Xaml.Input.TappedRoutedEventArgs e) => _services.MainWindow?.OpenImmersiveOverlay("split");

    private FrameworkElement CoverTile(ImageSource? source, string title, string subtitle, Action open)
    {
        var p = _services.ThemeManager.CurrentPalette;
        var art = new Border
        {
            Width = 176,
            Height = 176,
            CornerRadius = new CornerRadius(10),
            Background = B(A(p.Ink, 0x0C)),
            Child = new Image { Source = source, Stretch = Stretch.UniformToFill },
        };
        var stack = new StackPanel { Width = 176, Spacing = 4 };
        stack.Children.Add(art);
        stack.Children.Add(new TextBlock
        {
            Text = title,
            Margin = new Thickness(2, 8, 2, 0),
            FontSize = 14,
            FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
            Foreground = B(p.Ink),
            TextTrimming = TextTrimming.CharacterEllipsis,
        });
        if (!string.IsNullOrWhiteSpace(subtitle))
        {
            stack.Children.Add(new TextBlock
            {
                Text = subtitle,
                Margin = new Thickness(2, 0, 2, 0),
                FontSize = 12.5,
                Foreground = B(p.Ink3),
                TextTrimming = TextTrimming.CharacterEllipsis,
            });
        }
        var hit = new Grid { Background = B(Microsoft.UI.Colors.Transparent), Children = { stack } };
        if (_ui.AnimationsEnabled)
        {
            art.TranslationTransition = new Vector3Transition { Duration = TimeSpan.FromMilliseconds(150) };
            hit.PointerEntered += (_, _) => { if (_ui.AnimationsEnabled) art.Translation = new Vector3(0, -2, 0); };
            hit.PointerExited += (_, _) => art.Translation = Vector3.Zero;
        }
        hit.Tapped += (_, _) => open();
        return hit;
    }

    /// <summary>服务端从全部有封面的专辑里抽的一批；拿到之前（或离线）用本机最新的那批。</summary>
    private IReadOnlyList<AlbumItem> _wallAlbums = Array.Empty<AlbumItem>();

    private void OnShelfDrawn((IReadOnlyList<TrackItem> Picks, IReadOnlyList<AlbumItem> Wall)? shelf)
    {
        if (shelf is not { Wall.Count: > 0 } got) return;
        _wallAlbums = got.Wall.Take(16).ToList();
        RenderAlbumsRail();
    }

    private void RenderAlbumsRail()
    {
        AlbumsRail.Children.Clear();
        var albums = _wallAlbums.Count > 0 ? _wallAlbums : _albums;
        for (var i = 0; i < albums.Count; i++)
        {
            var album = albums[i];
            AlbumsRail.Children.Add(CoverTile(
                BrandAssets.CoverFor(album.CoverUri, album.Title, i),
                album.Title,
                album.ArtistName,
                () => Frame.Navigate(typeof(AlbumDetailPage), album)));
        }
    }

    private void RenderPlaylistsRail()
    {
        PlaylistsRail.Children.Clear();
        for (var i = 0; i < _playlists.Count; i++)
        {
            var pl = _playlists[i];
            PlaylistsRail.Children.Add(CoverTile(
                BrandAssets.PlaylistCover(pl.CoverUri),
                pl.Name,
                $"{pl.TrackIds.Count} 首",
                () => Frame.Navigate(typeof(PlaylistDetailPage), pl)));
        }
    }

    private void OnAlbumsRailStep(object sender, RoutedEventArgs e) => RailScroll.Step(AlbumsScroll, sender);
    private void OnPlaylistsRailStep(object sender, RoutedEventArgs e) => RailScroll.Step(PlaylistsScroll, sender);

    private async void OnPlayPicksDirectClick(object sender, RoutedEventArgs e)
    {
        if (_quickPicks.Count == 0) RenderQuickPicks(reshuffle: true);
        if (_quickPicks.Count > 0)
        {
            await _services.PlaybackStore.PlayQueueAsync(_quickPicks, 0);
            _services.MainWindow?.ShowToast($"正在播放随手翻到的 {_quickPicks.Count} 首");
        }
    }

    private void OnQuickFavoritesClick(object sender, RoutedEventArgs e) => Frame.Navigate(typeof(LibraryPage), "favorites");
    private void OnQuickChartsClick(object sender, RoutedEventArgs e) => _services.MainWindow?.NavigateToSection("charts");
    private void OnQuickWallClick(object sender, RoutedEventArgs e) => _services.MainWindow?.NavigateToSection("library");
    private void OnQuickFlowClick(object sender, RoutedEventArgs e) => _services.MainWindow?.NavigateToSection("flow");
    private void OnQuickSayClick(object sender, RoutedEventArgs e) => _services.MainWindow?.NavigateToSection("say");
    private void OnQuickEqClick(object sender, RoutedEventArgs e) => _services.MainWindow?.OpenEqualizerPanel();

    private async void OnHeroPlayToggleClick(object sender, RoutedEventArgs e)
    {
        if (_services.IsLocalPlayer && _services.PlaybackStore.CurrentTrack is null)
        {
            if (_trackCount == 0) { _services.MainWindow?.NavigateToSection("search"); return; }
            var random = await _services.CoreRepository.GetRandomLibraryTracksAsync();
            if (!IsLoaded || !_services.IsLocalPlayer) return;
            if (random.Count > 0) await _services.PlaybackStore.PlayQueueAsync(random);
            else _services.MainWindow?.ShowToast("暂时无法读取随机歌曲");
            return;
        }
        if (_services.PlaybackStore.CurrentTrack is null && _allTracks.Count > 0)
        {
            await _services.PlaybackStore.PlayQueueAsync(_allTracks, 0);
            return;
        }
        await _services.PlaybackStore.TogglePlayPauseAsync();
    }

    private void OnOpenStageClick(object sender, RoutedEventArgs e) => _services.MainWindow?.OpenImmersiveOverlay("split");

    private async void OnOpenHeroCommentsClick(object sender, RoutedEventArgs e)
    {
        var track = _services.PlaybackStore.CurrentTrack ?? _allTracks.FirstOrDefault();
        if (track is not null && _services.MainWindow is not null)
        {
            await _services.MainWindow.OpenCommentsDrawerAsync(track);
        }
    }

    private async void OnOpenSpeakersClick(object sender, RoutedEventArgs e)
    {
        if (_services.IsLocalPlayer && _showRecent)
        {
            var identity = _services.CurrentMe;
            var dialog = new ContentDialog { XamlRoot = XamlRoot, Title = "清空最近播放？", Content = "只清空这台电脑上的记录，当前播放列表会保留。",
                PrimaryButtonText = "确认清空", CloseButtonText = "取消", DefaultButton = ContentDialogButton.Close };
            if (await dialog.ShowAsync() == ContentDialogResult.Primary && _services.IsLocalPlayer &&
                _services.CurrentMe.ServerId == identity.ServerId && _services.CurrentMe.User.Id == identity.User.Id)
                await _services.Recent.ClearAsync();
            return;
        }
        if (_services.IsLocalPlayer) _services.MainWindow?.ToggleQueueDrawer();
        else if (_services.CanUseHomeControl) _services.MainWindow?.NavigateToSection("speakers");
    }
    private void OnViewAllTracksClick(object sender, RoutedEventArgs e) => Frame.Navigate(typeof(LibraryPage), "tracks");
    private void OnViewAllAlbumsClick(object sender, RoutedEventArgs e) => Frame.Navigate(typeof(LibraryPage), "albums");
    private void OnViewAllPlaylistsClick(object sender, RoutedEventArgs e) => Frame.Navigate(typeof(LibraryPage), "playlists");
}
