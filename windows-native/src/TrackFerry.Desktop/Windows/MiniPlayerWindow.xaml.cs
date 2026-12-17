using Microsoft.UI;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using TrackFerry.Desktop.SystemIntegration;
using Windows.Foundation;
using Windows.Graphics;
using Windows.UI;
using WinRT.Interop;

namespace TrackFerry.Desktop.Windows;

public sealed partial class MiniPlayerWindow : Window
{
    private readonly AppServices _services = AppServices.Instance;
    private readonly DispatcherTimer _syncTimer;
    private readonly global::Windows.UI.ViewManagement.UISettings _ui = new();
    private string? _lastTrackId;
    private bool _isPinned = true;
    private DateTimeOffset _volumeToastUntilUtc = DateTimeOffset.MinValue;

    public MiniPlayerWindow()
    {
        InitializeComponent();
        ConfigureChrome();

        MiniProgressBar.ScrubStarted += (_, sec) => _services.PlaybackStore.BeginScrub(sec);
        MiniProgressBar.ScrubChanged += (_, sec) => _services.PlaybackStore.UpdateScrub(sec);
        MiniProgressBar.ScrubCanceled += (_, _) => _services.PlaybackStore.CancelScrub();
        MiniProgressBar.SeekCommitted += async (_, sec) =>
            await _services.PlaybackStore.CommitSeekAsync(TimeSpan.FromSeconds(sec));

        _syncTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(60) };
        _syncTimer.Tick += (_, _) => RefreshUi();
        _syncTimer.Start();

        _services.ThemeManager.ThemeChanged += OnThemeOrBackdropChanged;
        _services.ThemeManager.BackdropChanged += OnBackdropChanged;
        Closed += (_, _) =>
        {
            _syncTimer.Stop();
            _services.ThemeManager.ThemeChanged -= OnThemeOrBackdropChanged;
            _services.ThemeManager.BackdropChanged -= OnBackdropChanged;
        };
        RefreshUi();
    }

    private void OnThemeOrBackdropChanged(object? sender, Design.ThemePreset e) => ApplyWindowSurface();
    private void OnBackdropChanged(object? sender, WindowBackdropPreference e) => ApplyWindowSurface();

    private void ApplyWindowSurface()
    {
        var tm = _services.ThemeManager;
        var p = tm.CurrentPalette;
        var hwnd = WindowNative.GetWindowHandle(this);
        var appWindow = AppWindow.GetFromWindowId(Microsoft.UI.Win32Interop.GetWindowIdFromWindow(hwnd));
        var targetTheme = p.IsDark ? ElementTheme.Dark : ElementTheme.Light;
        if (RootGrid.RequestedTheme != targetTheme) RootGrid.RequestedTheme = targetTheme;
        ThemeManager.ApplyTitleBarButtonColors(appWindow, p);
        try { SystemBackdrop = ThemeManager.CreateSystemBackdrop(tm.Backdrop); } catch { SystemBackdrop = null; }
        RootGrid.Background = new SolidColorBrush(SystemBackdrop is null ? p.Bg : tm.GetShellSurfaceColor());
        UpdateAmbientGlow(_services.PlaybackStore.CurrentTrack);
        UpdatePinVisual();
    }

    private void UpdateAmbientGlow(TrackItem? track)
    {
        var p = _services.ThemeManager.CurrentPalette;
        var accent = p.Stone;
        if (track is not null && track.PrimaryColorRgb != 0)
        {
            var r = (byte)((track.PrimaryColorRgb >> 16) & 0xFF);
            var g = (byte)((track.PrimaryColorRgb >> 8) & 0xFF);
            var b = (byte)(track.PrimaryColorRgb & 0xFF);
            accent = Color.FromArgb(255, r, g, b);
        }

        var alpha = p.IsDark ? (byte)24 : (byte)15;
        AmbientGlowLayer.Background = new LinearGradientBrush
        {
            StartPoint = new Point(0, 0.2),
            EndPoint = new Point(0.85, 1.0),
            GradientStops =
            {
                new GradientStop { Color = Color.FromArgb(alpha, accent.R, accent.G, accent.B), Offset = 0.0 },
                new GradientStop { Color = Color.FromArgb((byte)(alpha / 3), accent.R, accent.G, accent.B), Offset = 0.45 },
                new GradientStop { Color = Color.FromArgb(0, accent.R, accent.G, accent.B), Offset = 1.0 }
            }
        };
    }

    private void UpdatePinVisual()
    {
        var p = _services.ThemeManager.CurrentPalette;
        PinIcon.SetActive(_isPinned);
        PinIcon.Foreground = new SolidColorBrush(_isPinned ? p.Stone : p.Ink3);
    }

    private void ConfigureChrome()
    {
        Title = "TrackFerry 迷你播放器";
        ExtendsContentIntoTitleBar = true;
        var hwnd = WindowNative.GetWindowHandle(this);
        var windowId = Microsoft.UI.Win32Interop.GetWindowIdFromWindow(hwnd);
        var appWindow = AppWindow.GetFromWindowId(windowId);

        appWindow.Resize(new SizeInt32(396, 114));
        BrandAssets.ApplyWindowIcon(appWindow, hwnd);
        if (appWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.IsResizable = false;
            presenter.IsMaximizable = false;
            presenter.IsMinimizable = false;
            presenter.IsAlwaysOnTop = _isPinned;
            presenter.SetBorderAndTitleBar(true, false);
        }

        ApplyWindowSurface();
    }

    private void RefreshUi()
    {
        static void SetInk(TextBlock text, Color color)
        {
            if (text.Foreground is not SolidColorBrush current || current.Color != color)
                text.Foreground = new SolidColorBrush(color);
        }

        var store = _services.PlaybackStore;
        var track = store.CurrentTrack;
        var p = _services.ThemeManager.CurrentPalette;

        if (track is not null)
        {
            if (track.Id != _lastTrackId)
            {
                _lastTrackId = track.Id;
                CoverImage.Source = BrandAssets.CoverFor(track.CoverUri, track.AlbumTitle ?? track.Title);
                UpdateAmbientGlow(track);
            }
            TitleText.Text = track.Title;
        }

        MiniFavIcon.SetActive(track?.IsFavorite == true);
        PlayPauseIcon.SetActive(store.IsPlaying);

        var doc = store.CurrentLyrics;
        if (doc is not null && store.ActiveLyricLineIndex >= 0 && store.ActiveLyricLineIndex < doc.Lines.Count)
        {
            SublineText.Text = doc.Lines[store.ActiveLyricLineIndex].Text;
            SetInk(SublineText, p.StoneHi);
        }
        else if (track is not null)
        {
            var spec = store.QualityFor(track);
            SublineText.Text = doc?.IsInstrumental == true
                ? $"{track.ArtistName} · 纯音乐 · {spec}"
                : $"{track.ArtistName} · {spec}";
            SetInk(SublineText, p.Ink2);
        }

        var lyricsOn = _services.DesktopLyricsWindow?.IsVisible == true;
        SetInk(LyricsBtnText, lyricsOn ? p.StoneHi : p.Ink2);

        if (DateTimeOffset.UtcNow < _volumeToastUntilUtc)
        {
            TimeOrVolText.Text = $"音量 {(int)Math.Round(store.Volume * 100)}%";
            SetInk(TimeOrVolText, p.StoneHi);
        }
        else
        {
            var cur = TrackItem.FormatTime(TimeSpan.FromSeconds(store.DisplayedPositionSeconds));
            var dur = TrackItem.FormatTime(TimeSpan.FromSeconds(store.DurationSeconds));
            TimeOrVolText.Text = store.IsSwitchingTrack ? "正在换歌…" : $"{cur} / {dur}";
            SetInk(TimeOrVolText, p.Ink3);
        }

        // 实时 FFT 4 柱微音浪（复用带阻尼平滑的 SpectrumReader）
        if (store.IsPlaying && _ui.AnimationsEnabled)
        {
            _services.SpectrumReader.SampleFrame(0.06f);
            var bands = _services.SpectrumReader.SmoothedBands;
            SetBarHeight(EqBar0, bands[2]);
            SetBarHeight(EqBar1, bands[7]);
            SetBarHeight(EqBar2, bands[13]);
            SetBarHeight(EqBar3, bands[20]);
        }
        else
        {
            EqBar0.Height = 3;
            EqBar1.Height = 3;
            EqBar2.Height = 3;
            EqBar3.Height = 3;
        }

        MiniProgressBar.ThemePreset = _services.ThemeManager.CurrentPreset;
        MiniProgressBar.SongKey = store.CurrentTrack?.Id;
        MiniProgressBar.IsWaiting = store.IsSwitchingTrack;
        MiniProgressBar.UpdateProgress(
            store.DisplayedPositionSeconds,
            store.BufferedSeconds,
            store.DurationSeconds,
            store.IsPlaying);
    }

    private static void SetBarHeight(Border bar, float mag)
    {
        bar.Height = 3.0 + Math.Clamp(mag, 0f, 1f) * 11.0;
    }

    /// <summary>
    /// 允许在迷你窗任意空白与文本区域直接按住左键拖拽窗口位置（排除按钮与进度条点击）。
    /// </summary>
    private void OnRootPointerPressed(object sender, PointerRoutedEventArgs e)
    {
        var pt = e.GetCurrentPoint(RootGrid);
        if (!pt.Properties.IsLeftButtonPressed) return;

        var src = e.OriginalSource as DependencyObject;
        while (src is not null)
        {
            if (src is Button or Controls.FishProgressBar) return;
            if (ReferenceEquals(src, CoverBorder)) return;
            src = VisualTreeHelper.GetParent(src);
        }

        var hwnd = WindowNative.GetWindowHandle(this);
        SystemIntegration.Win32Interop.ReleaseCapture();
        SystemIntegration.Win32Interop.SendMessageW(
            hwnd,
            SystemIntegration.Win32Interop.WM_NCLBUTTONDOWN,
            new IntPtr(SystemIntegration.Win32Interop.HTCAPTION),
            IntPtr.Zero);
    }

    private void OnRootPointerWheelChanged(object sender, PointerRoutedEventArgs e)
    {
        var delta = e.GetCurrentPoint(RootGrid).Properties.MouseWheelDelta;
        if (delta == 0) return;
        var step = delta > 0 ? 0.05f : -0.05f;
        _services.PlaybackStore.SetVolume(_services.PlaybackStore.Volume + step);
        _volumeToastUntilUtc = DateTimeOffset.UtcNow.AddMilliseconds(1200);
        e.Handled = true;
    }

    private async void OnPrevClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.PreviousAsync();
    private async void OnPlayPauseClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.TogglePlayPauseAsync();
    private async void OnNextClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.NextAsync();
    private async void OnFavClick(object sender, RoutedEventArgs e)
    {
        if (_services.MainWindow is { } main) await main.ToggleFavoriteWithToastAsync();
        else await _services.PlaybackStore.ToggleCurrentFavoriteAsync();
    }
    private void OnToggleLyricsClick(object sender, RoutedEventArgs e) => _services.ToggleDesktopLyrics();

    private void OnPinToggleClick(object sender, RoutedEventArgs e)
    {
        _isPinned = !_isPinned;
        var hwnd = WindowNative.GetWindowHandle(this);
        var appWindow = AppWindow.GetFromWindowId(Microsoft.UI.Win32Interop.GetWindowIdFromWindow(hwnd));
        if (appWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.IsAlwaysOnTop = _isPinned;
        }
        UpdatePinVisual();
    }

    private void OnCoverTapped(object sender, TappedRoutedEventArgs e)
    {
        _services.ShowMainWindow();
        _services.MainWindow?.OpenImmersiveOverlay("split");
        Close();
    }

    private void OnRestoreMainClick(object sender, RoutedEventArgs e)
    {
        _services.ShowMainWindow();
        Close();
    }

    private void OnCloseMiniClick(object sender, RoutedEventArgs e) => Close();

    private void OnDoubleTappedRestore(object sender, DoubleTappedRoutedEventArgs e)
    {
        var src = e.OriginalSource as DependencyObject;
        while (src is not null)
        {
            if (src is Button or Controls.FishProgressBar) return;
            src = VisualTreeHelper.GetParent(src);
        }
        _services.ShowMainWindow();
        Close();
    }
}
