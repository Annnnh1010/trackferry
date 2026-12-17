using Microsoft.UI;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.Graphics;
using WinRT.Interop;

namespace TrackFerry.Desktop.Windows;

public sealed partial class DetachedQueueWindow : Window
{
    private readonly AppServices _services = AppServices.Instance;
    private readonly DispatcherTimer _syncTimer;
    private readonly global::Windows.UI.ViewManagement.UISettings _ui = new();
    private int _lastLyricIndex = -1;
    private string? _lastTrackId;
    private int _lastQueueCount = -1;
    private bool _showQueue = true;

    public DetachedQueueWindow()
    {
        InitializeComponent();
        Controls.LyricScroll.KeepCentered(LyricListView, () => _lastLyricIndex);
        ConfigureWindow();

        _syncTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(180) };
        _syncTimer.Tick += (_, _) => SyncState();
        _syncTimer.Start();
        _services.ThemeManager.ThemeChanged += OnThemeOrBackdropChanged;
        _services.ThemeManager.BackdropChanged += OnBackdropChanged;
        Closed += (_, _) =>
        {
            _syncTimer.Stop();
            _services.ThemeManager.ThemeChanged -= OnThemeOrBackdropChanged;
            _services.ThemeManager.BackdropChanged -= OnBackdropChanged;
        };

        SyncState();
    }

    private void OnThemeOrBackdropChanged(object? sender, Design.ThemePreset e) => ApplyWindowSurface();
    private void OnBackdropChanged(object? sender, WindowBackdropPreference e) => ApplyWindowSurface();

    private void ApplyWindowSurface(bool refreshQueue = true)
    {
        var palette = _services.ThemeManager.CurrentPalette;
        RootGrid.RequestedTheme = palette.IsDark ? ElementTheme.Dark : ElementTheme.Light;
        var hwnd = WindowNative.GetWindowHandle(this);
        var appWindow = AppWindow.GetFromWindowId(Win32Interop.GetWindowIdFromWindow(hwnd));
        if (appWindow?.TitleBar is not null)
        {
            appWindow.TitleBar.ButtonForegroundColor = palette.Ink;
            appWindow.TitleBar.ButtonHoverForegroundColor = palette.Ink;
            appWindow.TitleBar.ButtonHoverBackgroundColor = palette.Elevated;
        }
        try { SystemBackdrop = ThemeManager.CreateSystemBackdrop(_services.ThemeManager.Backdrop); } catch { SystemBackdrop = null; }
        RootGrid.Background = new SolidColorBrush(SystemBackdrop is null ? palette.Bg : _services.ThemeManager.GetShellSurfaceColor());
        UpdateTabVisual();
        if (refreshQueue) RenderQueueList();
    }

    private void ConfigureWindow()
    {
        Title = "TrackFerry 播放队列";
        ExtendsContentIntoTitleBar = true;
        var hwnd = WindowNative.GetWindowHandle(this);
        var appWindow = AppWindow.GetFromWindowId(Win32Interop.GetWindowIdFromWindow(hwnd));
        appWindow.Resize(new SizeInt32(396, 690));
        BrandAssets.ApplyWindowIcon(appWindow, hwnd);
        _services.ThemeManager.ApplyPreset(_services.ThemeManager.CurrentPreset, RootGrid, appWindow, persistPreset: false);
        ApplyWindowSurface(refreshQueue: false);
    }

    private void UpdateTabVisual()
    {
        var p = _services.ThemeManager.CurrentPalette;
        QueueTabBtn.Background = new SolidColorBrush(_showQueue ? p.Stone : Colors.Transparent);
        QueueTabBtn.Foreground = new SolidColorBrush(_showQueue ? p.Bg : p.Ink2);
        LyricTabBtn.Background = new SolidColorBrush(!_showQueue ? p.Stone : Colors.Transparent);
        LyricTabBtn.Foreground = new SolidColorBrush(!_showQueue ? p.Bg : p.Ink2);

        QueueScrollView.Visibility = _showQueue ? Visibility.Visible : Visibility.Collapsed;
        LyricListView.Visibility = _showQueue ? Visibility.Collapsed : Visibility.Visible;
        if (!_showQueue) Controls.LyricScroll.Center(LyricListView, false);
    }

    private void SyncState()
    {
        var store = _services.PlaybackStore;
        var track = store.CurrentTrack;
        var trackId = track?.Id;
        if (track is not null)
        {
            var artistLine = $"{track.ArtistName} · {store.CurrentQuality ?? track.AudioSpecLabel}";
            if (NowArtistText.Text != artistLine) NowArtistText.Text = artistLine;
        }

        if (track is not null && trackId != _lastTrackId)
        {
            _lastTrackId = trackId;
            NowCoverImage.Source = BrandAssets.CoverFor(track.CoverUri, track.AlbumTitle ?? track.Title);
            NowTitleText.Text = track.Title;
            _lastLyricIndex = -1;
            RenderQueueList();
        }
        else if (store.QueueRevision != _lastQueueCount)
        {
            RenderQueueList();
        }

        FooterPlayIcon.SetActive(store.IsPlaying);
        FooterTimeText.Text = $"{TrackItem.FormatTime(TimeSpan.FromSeconds(store.DisplayedPositionSeconds))} / {TrackItem.FormatTime(TimeSpan.FromSeconds(store.DurationSeconds))}";
        FooterCountText.Text = $"{store.QueueTotalCount} 首";

        if (!ReferenceEquals(LyricListView.ItemsSource, store.CurrentLyrics?.Lines))
        {
            LyricListView.ItemsSource = store.CurrentLyrics?.Lines;
            _lastLyricIndex = -1;
        }

        if (!_showQueue &&
            store.ActiveLyricLineIndex != _lastLyricIndex &&
            store.CurrentLyrics is { Lines.Count: > 0 } doc &&
            store.ActiveLyricLineIndex >= 0 &&
            store.ActiveLyricLineIndex < doc.Lines.Count)
        {
            var previous = _lastLyricIndex;
            _lastLyricIndex = store.ActiveLyricLineIndex;
            Controls.LyricScroll.Center(LyricListView, _ui.AnimationsEnabled && previous >= 0 && Math.Abs(previous - _lastLyricIndex) == 1);
        }
    }

    private void RenderQueueList()
    {
        var p = _services.ThemeManager.CurrentPalette;
        var store = _services.PlaybackStore;
        _lastQueueCount = store.QueueRevision;
        QueueItemsStack.Children.Clear();

        if (store.HasPreviousQueuePage || store.HasNextQueuePage)
        {
            var paging = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            var previous = new Button { Content = "上一页", IsEnabled = store.HasPreviousQueuePage };
            var next = new Button { Content = "下一页", IsEnabled = store.HasNextQueuePage };
            previous.Click += async (_, _) => { await store.BrowseQueuePageAsync(-1); RenderQueueList(); };
            next.Click += async (_, _) => { await store.BrowseQueuePageAsync(1); RenderQueueList(); };
            paging.Children.Add(previous);
            paging.Children.Add(next);
            paging.Children.Add(new TextBlock
            {
                Text = $"{store.QueuePageOffset + 1}–{store.QueuePageOffset + store.Queue.Count}",
                Foreground = new SolidColorBrush(p.Ink2),
                VerticalAlignment = VerticalAlignment.Center
            });
            QueueItemsStack.Children.Add(paging);
        }

        for (var i = 0; i < store.Queue.Count; i++)
        {
            var t = store.Queue[i];
            var idx = i;
            var isCurrent = store.CurrentQueueIndex == i;

            var grid = new Grid { ColumnSpacing = 10, Padding = new Thickness(10, 7, 8, 7) };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            grid.Children.Add(new Border
            {
                Width = 38,
                Height = 38,
                CornerRadius = new CornerRadius(8),
                BorderBrush = new SolidColorBrush(isCurrent ? p.Stone : p.Line),
                BorderThickness = new Thickness(1),
                Child = new Image { Source = BrandAssets.CoverFor(t.CoverUri, t.AlbumTitle ?? t.Title, idx), Stretch = Stretch.UniformToFill }
            });

            var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 1 };
            info.Children.Add(new TextBlock
            {
                Text = t.Title,
                FontSize = 13.5,
                FontWeight = isCurrent ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = new SolidColorBrush(isCurrent ? p.Stone : p.Ink),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            var subRow = new Grid { VerticalAlignment = VerticalAlignment.Center };
            subRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            subRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            var srcKey = t.EffectiveSourceKey;
            if (!t.IsMissing && !string.IsNullOrWhiteSpace(srcKey) && srcKey != "library")
            {
                subRow.Children.Add(new Controls.SourceBadgeControl(srcKey, t.Origin, size: 13) { Margin = new Thickness(0, 0, 5, 0) });
            }
            var subText = new TextBlock
            {
                Text = $"{t.ArtistName} · {TrackItem.FormatTime(t.Duration)}",
                FontSize = 11.5,
                Foreground = new SolidColorBrush(p.Ink3),
                TextTrimming = TextTrimming.CharacterEllipsis,
                VerticalAlignment = VerticalAlignment.Center
            };
            Grid.SetColumn(subText, 1);
            subRow.Children.Add(subText);
            info.Children.Add(subRow);
            Grid.SetColumn(info, 1);
            grid.Children.Add(info);

            if (!isCurrent)
            {
                var removeBtn = new Button
                {
                    Background = new SolidColorBrush(Colors.Transparent),
                    BorderThickness = new Thickness(0),
                    Padding = new Thickness(6),
                    CornerRadius = new CornerRadius(8),
                    VerticalAlignment = VerticalAlignment.Center,
                    Content = new Controls.MorphIcon { Kind = Controls.IconKind.Close, Size = 11, Foreground = new SolidColorBrush(p.Ink3) }
                };
                ToolTipService.SetToolTip(removeBtn, $"从队列移出《{t.Title}》");
                removeBtn.Click += async (_, _) =>
                {
                    var result = await store.RemoveAsync(idx);
                    if (!result.Ok) _services.MainWindow?.ShowToast(result.Message);
                    RenderQueueList();
                };
                Grid.SetColumn(removeBtn, 2);
                grid.Children.Add(removeBtn);
            }

            var rowCard = new Border
            {
                CornerRadius = new CornerRadius(11),
                Background = new SolidColorBrush(isCurrent ? p.Elevated : Colors.Transparent),
                BorderBrush = new SolidColorBrush(isCurrent ? p.Stone : Colors.Transparent),
                BorderThickness = new Thickness(1),
                Child = grid
            };
            rowCard.PointerEntered += (_, _) =>
            {
                if (!isCurrent) rowCard.Background = new SolidColorBrush(p.Elevated);
            };
            rowCard.PointerExited += (_, _) =>
            {
                if (!isCurrent) rowCard.Background = new SolidColorBrush(Colors.Transparent);
            };
            rowCard.Tapped += async (_, _) =>
            {
                await store.PlayQueueIndexAsync(idx);
                RenderQueueList();
            };

            QueueItemsStack.Children.Add(rowCard);
        }
    }

    private void OnSelectQueueTabClick(object sender, RoutedEventArgs e) { _showQueue = true; UpdateTabVisual(); }
    private void OnSelectLyricTabClick(object sender, RoutedEventArgs e) { _showQueue = false; UpdateTabVisual(); }

    private async void OnPrevClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.PreviousAsync();
    private async void OnPlayPauseClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.TogglePlayPauseAsync();
    private async void OnNextClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.NextAsync();

    private void OnAlwaysOnTopClick(object sender, RoutedEventArgs e)
    {
        var hwnd = WindowNative.GetWindowHandle(this);
        var appWindow = AppWindow.GetFromWindowId(Win32Interop.GetWindowIdFromWindow(hwnd));
        if (appWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.IsAlwaysOnTop = AlwaysOnTopToggle.IsChecked == true;
            QueuePinIcon.SetActive(presenter.IsAlwaysOnTop);
        }
    }
}
