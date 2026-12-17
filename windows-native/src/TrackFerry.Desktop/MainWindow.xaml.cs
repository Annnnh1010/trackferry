using Microsoft.UI;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.State;
using TrackFerry.Desktop.Controls;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Pages;
using TrackFerry.Desktop.Services;
using TrackFerry.Desktop.ViewModels;
using Windows.Graphics;
using Windows.System;
using Windows.UI;
using WinRT.Interop;

namespace TrackFerry.Desktop;

public sealed partial class MainWindow : Window
{
    private readonly AppServices _services = AppServices.Instance;
    private readonly MainViewModel _vm = new();
    private readonly DispatcherTimer _clockSyncTimer;
    private readonly AppWindow _appWindow;
    private readonly IntPtr _hwnd;
    private readonly Dictionary<string, Button> _navButtons = new(StringComparer.OrdinalIgnoreCase);

    private NowPlayingImmersivePage? _immersiveOverlayPage;
    private readonly List<Window> _lyricDisplays = new();
    internal bool IsStageFullScreen => _vm.IsImmersiveFullScreen;
    private bool _isSyncingVolume;
    private bool _isUserSeekingBar;
    private double _barScrubSeconds;
    private string? _seekTrackId;
    private DateTimeOffset? _sleepTimerEndUtc;
    private bool _isSidebarCollapsed;
    private readonly GridLength _sidebarWidth;
    private string? _lastTrackId;
    private string _currentSection = "home";
    internal double PlayerBarInset => FloatingPlayerCapsule.Height + FloatingPlayerCapsule.Margin.Bottom;

    public MainWindow()
    {
        InitializeComponent();
        _sidebarWidth = SidebarCol.Width;

        _hwnd = WindowNative.GetWindowHandle(this);
        var windowId = Microsoft.UI.Win32Interop.GetWindowIdFromWindow(_hwnd);
        _appWindow = AppWindow.GetFromWindowId(windowId);

        ConfigureWindowChrome();
        _services.AttachMainWindow(this, _hwnd);
        ApplyShortcuts();
        _services.NativeUpdates.Changed += OnNativeUpdaterChanged;
        Closed += (_, _) => _services.NativeUpdates.Changed -= OnNativeUpdaterChanged;
        // 启动时多半还没连上服务端：连上、换服务端或曲库与歌单有变化时，侧边栏歌单跟着重读
        _services.RepositoryModeChanged += OnSidebarSourceChanged;
        _services.CoreRepository.LibraryChanged += OnSidebarSourceChanged;
        Closed += (_, _) =>
        {
            _services.RepositoryModeChanged -= OnSidebarSourceChanged;
            _services.CoreRepository.LibraryChanged -= OnSidebarSourceChanged;
        };

        BrandFishImage.Source = BrandAssets.AppTile();

        _navButtons["home"] = NavHomeBtn;
        _navButtons["library"] = NavLibraryBtn;
        _navButtons["charts"] = NavChartsBtn;

        _services.PlaybackStore.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName is "CurrentTrack" or "QueueRevision" or "PlaybackMode")
            {
                DispatcherQueue.TryEnqueue(() =>
                {
                    if (RightDrawerBorder.Visibility == Visibility.Visible)
                    {
                        RenderQueueDrawer();
                    }
                });
            }
        };

        BarFishProgress.ScrubStarted += OnBarFishScrubStarted;
        BarFishProgress.ScrubChanged += OnBarFishScrub;
        BarFishProgress.ScrubCanceled += (_, _) => ResetBarSeek();
        BarFishProgress.SeekCommitted += OnBarFishSeekCommitted;
        _appWindow.Closing += OnAppWindowClosing;
        _appWindow.Changed += OnAppWindowChanged;

        _clockSyncTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(80) };
        _clockSyncTimer.Tick += OnClockSyncTick;
        _clockSyncTimer.Start();

        ApplyThemePreset(_services.ThemeManager.CurrentPreset);
        SidebarCard.Visibility = Visibility.Collapsed;
        FloatingPlayerCapsule.Visibility = Visibility.Collapsed;
        Activated += async (_, args) =>
        {
            if (args.WindowActivationState != WindowActivationState.Deactivated && _services.IsLocalPlayer && !_experienceOpen)
                await _services.RefreshIdentityAsync();
        };
    }

    private CancellationTokenSource? _toastCts;

    public enum ToastKind { Info, Success, Error }

    /// <summary>顶部提示。没指明类型时按文字猜：带「失败」之类的算出错，「已…」开头算成功。</summary>
    public void ShowToast(string message) => ShowToast(message, GuessToastKind(message));

    public void ShowToast(string message, ToastKind kind)
    {
        if (string.IsNullOrWhiteSpace(message)) return;
        _toastCts?.Cancel();
        _toastCts = new CancellationTokenSource();
        var token = _toastCts.Token;

        var p = _services.ThemeManager.CurrentPalette;
        (FloatingToastIcon.Glyph, FloatingToastIcon.Foreground) = kind switch
        {
            ToastKind.Success => ("\uE73E", new SolidColorBrush(p.Ok)),
            ToastKind.Error => ("\uE7BA", new SolidColorBrush(p.Bad)),
            _ => ("\uE946", new SolidColorBrush(p.Stone)),
        };
        FloatingToastText.Text = message;

        var wasHidden = FloatingToastBanner.Visibility != Visibility.Visible || FloatingToastBanner.Opacity < 0.5;
        if (wasHidden)
        {
            // 先放到上方一点再滑下来
            FloatingToastBanner.OpacityTransition = null;
            FloatingToastBanner.TranslationTransition = null;
            FloatingToastBanner.Opacity = 0;
            FloatingToastBanner.Translation = new System.Numerics.Vector3(0, -10, 0);
            FloatingToastBanner.Visibility = Visibility.Visible;
            FloatingToastBanner.OpacityTransition = new ScalarTransition { Duration = TimeSpan.FromMilliseconds(180) };
            FloatingToastBanner.TranslationTransition = new Vector3Transition { Duration = TimeSpan.FromMilliseconds(240) };
            DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
            {
                if (token.IsCancellationRequested) return;
                FloatingToastBanner.Opacity = 1;
                FloatingToastBanner.Translation = System.Numerics.Vector3.Zero;
            });
        }

        var stay = kind == ToastKind.Error ? 4200 : 2600;
        _ = Task.Delay(stay, token).ContinueWith(t =>
        {
            if (t.IsCanceled) return;
            DispatcherQueue.TryEnqueue(() =>
            {
                if (token.IsCancellationRequested) return;
                FloatingToastBanner.Opacity = 0;
                FloatingToastBanner.Translation = new System.Numerics.Vector3(0, -8, 0);
                _ = Task.Delay(260, token).ContinueWith(t2 =>
                {
                    if (t2.IsCanceled) return;
                    DispatcherQueue.TryEnqueue(() =>
                    {
                        if (!token.IsCancellationRequested) FloatingToastBanner.Visibility = Visibility.Collapsed;
                    });
                });
            });
        });
    }

    private static ToastKind GuessToastKind(string message)
    {
        if (message.Contains("失败") || message.Contains("没照做") || message.Contains("不了") || message.Contains("不可达") || message.Contains("没改成"))
            return ToastKind.Error;
        return message.StartsWith("已") ? ToastKind.Success : ToastKind.Info;
    }

    private void ConfigureWindowChrome()
    {
        Title = "TrackFerry";
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(TitleBarDragRegion);
        if (AppWindowTitleBar.IsCustomizationSupported())
        {
            WindowHeader.Loaded += (_, _) =>
            {
                AlignCaptionButtons();
                WindowHeader.XamlRoot.Changed += (_, _) => AlignCaptionButtons();
            };
            WindowHeader.SizeChanged += (_, _) => AlignCaptionButtons();
        }
        var scale = Math.Max(1, SystemIntegration.Win32Interop.GetDpiForWindow(_hwnd) / 96.0);
        var work = DisplayArea.GetFromWindowId(_appWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        _appWindow.Resize(new SizeInt32(Math.Min(work.Width, (int)Math.Round(1320 * scale)),
            Math.Min(work.Height, (int)Math.Round(840 * scale))));
        BrandAssets.ApplyWindowIcon(_appWindow, _hwnd);
    }

    private void AlignCaptionButtons()
    {
        if (WindowHeader.XamlRoot is not { } root) return;
        var titleBar = _appWindow.TitleBar;
        var height = Math.Max(38, titleBar.Height > 0 ? titleBar.Height / root.RasterizationScale : 38);
        var inset = titleBar.RightInset > 0 ? titleBar.RightInset / root.RasterizationScale : 138;
        if (WindowHeader.Height != height) WindowHeader.Height = height;
        if (CaptionInset.Width.Value != inset) CaptionInset.Width = new GridLength(inset);
    }

    private void OnToggleMiniPlayerClick(object sender, RoutedEventArgs e) => _services.ToggleMiniPlayer();

    private void OnSidebarSourceChanged(object? sender, EventArgs e)
        => DispatcherQueue.TryEnqueue(() => _ = LoadSidebarPlaylistsAsync());

    private int _sidebarPlaylistsRequest;

    private async Task LoadSidebarPlaylistsAsync()
    {
        var request = ++_sidebarPlaylistsRequest;
        IReadOnlyList<PlaylistItem> playlists;
        try
        {
            playlists = await _services.ActiveRepository.GetPlaylistsAsync();
        }
        catch
        {
            return;
        }
        // 连着来了几次刷新时只画最后一次，避免列表被画两遍
        if (request != _sidebarPlaylistsRequest) return;
        _sourceLists = playlists;
        SidebarPlaylistsStack.Children.Clear();
        var palette = _services.ThemeManager.CurrentPalette;

        foreach (var pl in playlists)
        {
            var btn = new Button
            {
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Left,
                Background = new SolidColorBrush(Colors.Transparent),
                BorderThickness = new Thickness(0),
                Padding = new Thickness(10, 7, 10, 7),
                CornerRadius = new CornerRadius(10),
                Content = new Grid
                {
                    ColumnSpacing = 10,
                    ColumnDefinitions =
                    {
                        new ColumnDefinition { Width = GridLength.Auto },
                        new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) }
                    },
                    Children =
                    {
                        new Border
                        {
                            Width = 28,
                            Height = 28,
                            CornerRadius = new CornerRadius(7),
                            Background = new SolidColorBrush(palette.Bg),
                            BorderBrush = new SolidColorBrush(palette.Line),
                            BorderThickness = new Thickness(1),
                            Child = new Image
                            {
                                Source = BrandAssets.PlaylistCover(pl.CoverUri),
                                Stretch = Stretch.UniformToFill
                            }
                        }
                    }
                }
            };
            var title = new TextBlock
            {
                Text = pl.Name,
                FontSize = 12.5,
                VerticalAlignment = VerticalAlignment.Center,
                TextTrimming = TextTrimming.CharacterEllipsis,
                Foreground = new SolidColorBrush(palette.Ink2)
            };
            Grid.SetColumn(title, 1);
            ((Grid)btn.Content).Children.Add(title);

            btn.Click += (_, _) => ContentFrame.Navigate(typeof(PlaylistDetailPage), pl);
            SidebarPlaylistsStack.Children.Add(btn);
        }
    }

    public void ApplyThemePreset(ThemePreset preset)
        => ApplyWindowTheme(() => _services.ThemeManager.ApplyPreset(preset, RootShell, _appWindow, persistPreset: false));

    private void ApplyWindowTheme(Action change)
    {
        _immersiveOverlayPage?.SetRenderPaused(true);
        try
        {
            change();
            ApplyWindowBackdrop();
            BarFishProgress.ThemePreset = _services.ThemeManager.CurrentPreset;
            _immersiveOverlayPage?.ApplyThemePreset(_services.ThemeManager.CurrentPreset);
            GlobalCommentsDrawer.RefreshTheme();
            GlobalEqualizerPanel.RefreshTheme();
            if (GlobalThemePanel.IsOpen) GlobalThemePanel.RefreshVisuals();
            GlobalPlaylistSheet.RefreshTheme();
            UpdateNavSelectionVisual();
            _ = LoadSidebarPlaylistsAsync();
        }
        finally
        {
            UpdateRenderState();
        }
    }

    public void SetWindowBackdrop(WindowBackdropPreference backdrop)
    {
        _services.ThemeManager.SetBackdrop(backdrop);
        ApplyWindowBackdrop();
    }

    private void ApplyWindowBackdrop()
    {
        var tm = _services.ThemeManager;
        try
        {
            SystemBackdrop = ThemeManager.CreateSystemBackdrop(tm.Backdrop);
        }
        catch
        {
            SystemBackdrop = null;
        }

        RootShell.Background = new SolidColorBrush(SystemBackdrop is null ? tm.CurrentPalette.Bg : tm.GetShellSurfaceColor());
    }

    private int _loadingSeq;
    private int _loadingActive;

    /// <summary>
    /// 页面开始读数据时调用，读完 Dispose。超过 200ms 才显示加载卡，避免一闪而过；
    /// 换页时由 NavigateToSection 收起，旧页面读完也不会把新页面的加载卡收掉。
    /// </summary>
    public IDisposable BeginLoading(string title, string? hint = null)
    {
        var id = ++_loadingSeq;
        _loadingActive = id;
        var timer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromMilliseconds(200);
        timer.IsRepeating = false;
        timer.Tick += (_, _) =>
        {
            if (_loadingActive != id) return;
            LoadingVeilTitle.Text = title;
            LoadingVeilHint.Text = hint ?? string.Empty;
            LoadingVeilHint.Visibility = string.IsNullOrWhiteSpace(hint) ? Visibility.Collapsed : Visibility.Visible;
            LoadingVeilRing.IsActive = true;
            LoadingVeil.Visibility = Visibility.Visible;
        };
        timer.Start();
        return new LoadingHandle(() =>
        {
            timer.Stop();
            if (_loadingActive == id) EndLoading();
        });
    }

    /// <summary>曲库还没同步过时的说明，给首次同步用。</summary>
    public string? FirstSyncHint() => AppServices.Instance.CoreRepository.SyncVersion == 0
        ? "第一次打开要把曲库同步到这台电脑，歌多的话需要一会儿"
        : null;

    private void EndLoading()
    {
        _loadingActive = 0;
        LoadingVeilRing.IsActive = false;
        LoadingVeil.Visibility = Visibility.Collapsed;
    }

    private sealed class LoadingHandle(Action onDispose) : IDisposable
    {
        private Action? _onDispose = onDispose;
        public void Dispose()
        {
            _onDispose?.Invoke();
            _onDispose = null;
        }
    }

    /// <summary>没登录（首次、设备被移除、令牌失效）时整窗显示登录界面。</summary>
    public void ShowLoginGate()
    {
        SidebarCard.Visibility = FloatingPlayerCapsule.Visibility = Visibility.Collapsed;
        DeviceSwitchDrawer.Visibility = RightDrawerBorder.Visibility = Visibility.Collapsed;
        GlobalPlaylistSheet.Close();
        GlobalCommentsDrawer.Close();
        ContentFrame.Content = null;
        ContentFrame.BackStack.Clear();
        SidebarPlaylistsStack.Children.Clear();
        _sidebarPlaylistsRequest++;
        _sleepTimerEndUtc = null;
        CloseImmersiveOverlay();
        NativeUpdateGate.Visibility = Visibility.Collapsed;
        NativeUpdateReminder.Visibility = Visibility.Collapsed;
        if (LoginGateHost.Visibility == Visibility.Visible) return;
        LoginGateFrame.Navigate(typeof(ConnectionPage), "gate");
        LoginGateHost.Visibility = Visibility.Visible;
    }

    /// <summary>登录成功：收起登录界面，进首页。</summary>
    public void HideLoginGate()
    {
        SidebarCard.Visibility = _isSidebarCollapsed ? Visibility.Collapsed : Visibility.Visible;
        FloatingPlayerCapsule.Visibility = Visibility.Visible;
        LoginGateHost.Visibility = Visibility.Collapsed;
        LoginGateFrame.Content = null;
        NavigateToSection("home");
        ContentFrame.BackStack.Clear();
        RefreshNativeUpdateSurfaces();
        if (OpenExperienceAfterLogin) _ = OpenExperienceDialogAsync();
    }

    public void NavigateToSection(string tag, object? parameter = null)
    {
        if (NativeUpdateGate.Visibility == Visibility.Visible) return;
        if (!_services.CanUseHomeControl && tag is "speakers" or "tv" or "flow" or "say" or "connection" or "diagnostics")
            tag = "home";
        _currentSection = tag;
        TrackFerry.CoreBridge.Diagnostics.DiagLog.I("页面", parameter is string p && p != tag ? $"{tag} / {p}" : tag);
        RefreshNativeUpdateSurfaces();
        EndLoading();
        CloseImmersiveOverlay();

        switch (tag)
        {
            case "home":
                ContentFrame.Navigate(typeof(DiscoverHomePage));
                break;
            case "search":
                ContentFrame.Navigate(typeof(SearchPage), parameter);
                break;
            case "library":
                ContentFrame.Navigate(typeof(LibraryPage), parameter ?? "library");
                break;
            case "charts":
                ContentFrame.Navigate(typeof(ChartsPage));
                break;
            case "more":
                ContentFrame.Navigate(typeof(ConsoleHubPage), "more");
                break;
            case "console":
                ContentFrame.Navigate(typeof(ConsoleHubPage), parameter as string ?? "more");
                break;
            case "partners":
            case "speakers":
            case "tv":
            case "flow":
            case "say":
            case "downloads":
            case "connection":
            case "settings":
                ContentFrame.Navigate(typeof(ConsoleHubPage), tag);
                break;
            default:
                ContentFrame.Navigate(typeof(DiscoverHomePage));
                break;
        }

        UpdateNavSelectionVisual();
    }

    public void OpenImmersiveOverlay(string initialTab = "split")
    {
        if (_immersiveOverlayPage is null)
        {
            _immersiveOverlayPage = new NowPlayingImmersivePage();
            _immersiveOverlayPage.CollapseRequested += (_, _) => CloseImmersiveOverlay();
            ImmersiveOverlayHost.Children.Clear();
            ImmersiveOverlayHost.Children.Add(_immersiveOverlayPage);
        }

        _immersiveOverlayPage.ApplyThemePreset(_services.ThemeManager.CurrentPreset);
        _immersiveOverlayPage.SelectViewMode(initialTab);
        ImmersiveOverlayHost.Visibility = Visibility.Visible;
        _immersiveOverlayPage.SetRenderPaused(false);
    }

    public void CloseImmersiveOverlay()
    {
        if (IsStageFullScreen) ToggleImmersiveFullScreen();
        ImmersiveOverlayHost.Visibility = Visibility.Collapsed;
        if (_immersiveOverlayPage is not null)
        {
            _immersiveOverlayPage.SetRenderPaused(true);
            ImmersiveOverlayHost.Children.Clear();
            _immersiveOverlayPage = null;
        }
    }

    public void ToggleImmersiveFullScreen(bool allDisplays = false)
    {
        if (!IsStageFullScreen)
        {
            if (LoginGateHost.Visibility == Visibility.Visible || NativeUpdateGate.Visibility == Visibility.Visible) return;
            if (_immersiveOverlayPage == null) OpenImmersiveOverlay();
            _appWindow.SetPresenter(AppWindowPresenterKind.FullScreen);
            _vm.IsImmersiveFullScreen = true;
            _immersiveOverlayPage?.SetFullScreen(true);
            if (!allDisplays) return;
            var current = DisplayArea.GetFromWindowId(_appWindow.Id, DisplayAreaFallback.Nearest);
            try
            {
                foreach (var area in DisplayArea.FindAll().Where(display => display.DisplayId.Value != current.DisplayId.Value))
                {
                    var lyrics = new NowPlayingImmersivePage
                    {
                        RequestedTheme = _services.ThemeManager.CurrentPalette.IsDark ? ElementTheme.Dark : ElementTheme.Light
                    };
                    lyrics.SetFullScreen(true, secondary: true);
                    var display = new Window { Title = "TrackFerry · 歌词", Content = lyrics };
                    var exit = new KeyboardAccelerator { Key = VirtualKey.Escape };
                    exit.Invoked += (_, args) => { args.Handled = true; if (IsStageFullScreen) ToggleImmersiveFullScreen(); };
                    lyrics.KeyboardAccelerators.Add(exit);
                    _lyricDisplays.Add(display);
                    display.Closed += (_, _) => _lyricDisplays.Remove(display);
                    display.AppWindow.MoveAndResize(new RectInt32(0, 0, area.WorkArea.Width, area.WorkArea.Height), area);
                    display.AppWindow.SetPresenter(AppWindowPresenterKind.FullScreen);
                    display.Activate();
                }
                Activate();
            }
            catch (Exception)
            {
                CloseLyricDisplays();
                ShowToast("副屏暂时无法全屏，已保留当前屏幕播放");
            }
        }
        else
        {
            CloseLyricDisplays();
            _appWindow.SetPresenter(AppWindowPresenterKind.Default);
            _vm.IsImmersiveFullScreen = false;
            _immersiveOverlayPage?.SetFullScreen(false);
        }
    }

    private void CloseLyricDisplays()
    {
        foreach (var display in _lyricDisplays.ToArray()) display.Close();
        _lyricDisplays.Clear();
    }

    private void UpdateNavSelectionVisual()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        var activeBg = new SolidColorBrush(Color.FromArgb(30, palette.Stone.R, palette.Stone.G, palette.Stone.B));
        var activeFg = new SolidColorBrush(palette.IsDark ? palette.Stone : palette.StoneHi);
        var normalFg = new SolidColorBrush(palette.Ink2);
        HomeIcon.SetActive(_currentSection == "home");
        LibraryIcon.SetActive(_currentSection == "library");
        ChartsIcon.SetActive(_currentSection == "charts");

        foreach (var (key, btn) in _navButtons)
        {
            var isSelected = string.Equals(key, _currentSection, StringComparison.OrdinalIgnoreCase);
            btn.Background = isSelected ? activeBg : new SolidColorBrush(Colors.Transparent);
            btn.Foreground = isSelected ? activeFg : normalFg;
        }
    }

    private void OnClockSyncTick(object? sender, object e)
    {
        if (_services.IsExiting)
        {
            _clockSyncTimer.Stop(); // 正在退出，音频引擎随时会释放
            return;
        }
        var store = _services.PlaybackStore;
        store.SyncFromClock();
        _services.Smtc?.SyncTimeline();
        _services.DesktopLyricsWindow?.RenderFrame();

        var track = store.CurrentTrack;
        if (track is not null)
        {
            // 在线歌的真实音质与曲库真实存放来源开播后才读到，所以每帧轻量化对一下（内部去重零开销）
            var quality = store.QualityFor(track);
            if (BarQualityBadge.Text != quality) BarQualityBadge.Text = quality;
            var src = store.ResolveTrackSource(track);
            BarSourceIcon.SetSource(src.Source, src.Origin, src.Brand, 13, src.Tooltip);
            var tip = string.IsNullOrWhiteSpace(src.Tooltip) ? quality : $"{src.Tooltip} · {quality}";
            if (!Equals(ToolTipService.GetToolTip(BarQualityBox), tip)) ToolTipService.SetToolTip(BarQualityBox, tip);
        }
        if (track is not null && track.Id != _lastTrackId)
        {
            _lastTrackId = track.Id;
            BarTrackTitle.Text = track.Title;
            BarTrackSubtitle.Text = track.ArtistName;
            BarQualityBox.Visibility = Visibility.Visible;
            BarCoverImage.Source = BrandAssets.CoverFor(track.CoverUri, track.AlbumTitle ?? track.Title);
            _services.TrayIcon?.UpdateTooltip($"TrackFerry · {track.Title} — {track.ArtistName}");
        }
        else if (track is null && _lastTrackId != null)
        {
            _lastTrackId = null;
            BarTrackTitle.Text = "未在播放";
            BarTrackSubtitle.Text = "选一首歌播放";
            BarCoverImage.Source = null;
            BarQualityBox.Visibility = Visibility.Collapsed;
        }

        BarFavIcon.SetActive(track?.IsFavorite == true);
        BarPlayPauseIcon.SetActive(store.IsPlaying);
        PlayModeIcon.SetPlaybackMode(store.PlaybackMode);
        if (_isUserSeekingBar && (_seekTrackId != track?.Id || store.IsSwitchingTrack)) ResetBarSeek();
        var position = _isUserSeekingBar ? _barScrubSeconds : store.DisplayedPositionSeconds;
        var cur = TrackItem.FormatTime(TimeSpan.FromSeconds(position));
        var dur = TrackItem.FormatTime(TimeSpan.FromSeconds(store.DurationSeconds));
        BarTimeText.Text = store.IsSwitchingTrack ? "换歌中…" : $"{cur} / {dur}";
        BarFishProgress.SongKey = track?.Id;
        BarFishProgress.IsWaiting = store.IsSwitchingTrack;
        BarFishProgress.UpdateProgress(
            store.DisplayedPositionSeconds,
            store.BufferedSeconds,
            store.DurationSeconds,
            store.IsPlaying);

        var lyricsOn = _services.DesktopLyricsWindow?.IsVisible == true;
        var p = _services.ThemeManager.CurrentPalette;
        var lyricColor = lyricsOn ? p.StoneHi : p.Ink2;
        if (BarLyricsText.Foreground is not SolidColorBrush current || current.Color != lyricColor)
            BarLyricsText.Foreground = new SolidColorBrush(lyricColor);

        if (_sleepTimerEndUtc.HasValue)
        {
            var left = _sleepTimerEndUtc.Value - DateTimeOffset.UtcNow;
            if (left <= TimeSpan.Zero)
            {
                _sleepTimerEndUtc = null;
                BarTimerLabel.Visibility = Visibility.Collapsed;
                if (store.IsPlaying) _ = store.TogglePlayPauseAsync();
            }
            else
            {
                BarTimerLabel.Text = $"{(int)Math.Ceiling(left.TotalMinutes)}m";
                BarTimerLabel.Visibility = Visibility.Visible;
            }
        }

        if (_services.IsLocalPlayer)
        {
            var (icon, label, tip) = DescribeLocalSource(store);
            OutputTargetChipIcon.Kind = icon;
            if (OutputTargetChipLabel.Text != label) OutputTargetChipLabel.Text = label;
            if (ToolTipService.GetToolTip(OutputTargetChip) as string != tip)
                ToolTipService.SetToolTip(OutputTargetChip, tip);
        }
        else
        {
            OutputTargetChipIcon.Kind = MorphIcon.Output(store.ActiveOutputTarget.Kind);
            OutputTargetChipLabel.Text = store.ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop
                ? "本机"
                : store.ActiveOutputTarget.Name;
        }

        VolumeIcon.SetActive(IconAction.ShowMuted(store.IsMuted, store.Volume));
        if (!_isSyncingVolume && Math.Abs(VolumeSlider.Value - store.Volume * 100.0) > 0.5)
        {
            _isSyncingVolume = true;
            VolumeSlider.Value = store.Volume * 100.0;
            _isSyncingVolume = false;
        }

        var routeColor = _services.RouteManager.CurrentRoute switch
        {
            NetworkRouteKind.LanDirect => p.Ok,
            NetworkRouteKind.WanHttps => p.Teal,
            NetworkRouteKind.SandboxOffline => p.Stone,
            _ => p.Bad,
        };
        if (RouteDot.Fill is not SolidColorBrush dot || dot.Color != routeColor)
            RouteDot.Fill = new SolidColorBrush(routeColor);
    }

    private void OnAppWindowChanged(AppWindow sender, AppWindowChangedEventArgs args) => UpdateRenderState();

    private void UpdateRenderState()
    {
        var minimized = _appWindow.Presenter is OverlappedPresenter op && op.State == OverlappedPresenterState.Minimized;
        var paused = minimized || !_appWindow.IsVisible || ImmersiveOverlayHost.Visibility != Visibility.Visible;
        _immersiveOverlayPage?.SetRenderPaused(paused);
    }

    public void OpenSettings() => NavigateToSection("settings");

    public async Task OpenExperienceDialogAsync(bool members = false)
    {
        if (_experienceOpen) return;
        if (LoginGateHost.Visibility == Visibility.Visible)
        {
            OpenExperienceAfterLogin = true;
            if (LoginGateFrame.Content is ConnectionPage login) login.ShowModeIntent();
            return;
        }
        OpenExperienceAfterLogin = false;
        _experienceOpen = true;
        try
        {
            await _services.RefreshIdentityAsync();
            if (!members) await ShowExperienceChoicesAsync();
            else if (_services.LiveApiClient is { } client) await ShowPlaybackMembersAsync(client, returnToMode: false);
        }
        finally { _experienceOpen = false; }
    }

    private async Task ShowExperienceChoicesAsync()
    {
        var me = _services.CurrentMe;
        if (me.User.Id <= 0 || me.ExperienceMode is "unconfirmed")
        {
            ShowToast("暂时无法确认播放权限");
            return;
        }

        if (me.ExperienceMode == "legacy") { ShowToast("请先更新服务端"); return; }
        if (!me.CanChangeMode) { NavigateToSection("home"); return; }
        var client = _services.LiveApiClient;
        if (client is null) return;
        var local = new RadioButton
        {
            Content = new StackPanel
            {
                Spacing = 2,
                Children =
                {
                    new TextBlock { Text = "纯听模式", FontSize = 14 },
                    new TextBlock { Text = "只在这台设备上听歌", FontSize = 12, Opacity = 0.72 },
                }
            },
            Tag = "local_player",
            IsChecked = me.IsLocalPlayer,
            GroupName = "experience",
            IsEnabled = me.CanChangeMode,
            Margin = new Thickness(0, 0, 0, 10),
        };
        var home = new RadioButton
        {
            Content = new StackPanel
            {
                Spacing = 2,
                Children =
                {
                    new TextBlock { Text = "全功能模式", FontSize = 14 },
                    new TextBlock { Text = "使用账号已获授权的全部功能", FontSize = 12, Opacity = 0.72 },
                }
            },
            Tag = "home_control",
            IsChecked = !me.IsLocalPlayer,
            GroupName = "experience",
            IsEnabled = me.CanChangeMode,
        };
        var panel = new StackPanel { Spacing = 8, MinWidth = 360 };
        panel.Children.Add(new TextBlock
        {
            Text = "选择这台电脑的使用方式。正在播放的本机音乐会继续。",
            TextWrapping = TextWrapping.Wrap,
            Opacity = 0.78,
            Margin = new Thickness(0, 0, 0, 8),
        });
        panel.Children.Add(local);
        panel.Children.Add(home);

        var dialog = new ContentDialog
        {
            Title = "使用模式",
            Content = panel,
            CloseButtonText = "取消",
            PrimaryButtonText = me.CanChangeMode ? "保存" : "",
            DefaultButton = me.CanChangeMode ? ContentDialogButton.Primary : ContentDialogButton.Close,
            XamlRoot = RootShell.XamlRoot,
        };
        var status = new TextBlock { TextWrapping = TextWrapping.Wrap };
        panel.Children.Add(status);
        var busy = false;
        var members = false;
        dialog.IsPrimaryButtonEnabled = false;
        local.Checked += (_, _) => dialog.IsPrimaryButtonEnabled = !me.IsLocalPlayer;
        home.Checked += (_, _) => dialog.IsPrimaryButtonEnabled = me.IsLocalPlayer;
        if (_services.CanSettings && me.User.IsAdmin)
        {
            var open = new Button { Content = "成员播放权限", HorizontalAlignment = HorizontalAlignment.Stretch };
            open.Click += (_, _) => { if (!busy) { members = true; dialog.Hide(); } };
            panel.Children.Add(open);
        }
        dialog.Closing += (_, args) => args.Cancel = busy;
        dialog.PrimaryButtonClick += async (_, args) =>
        {
            args.Cancel = true;
            if (busy || !ReferenceEquals(client, _services.LiveApiClient)) return;
            busy = true;
            panel.IsHitTestVisible = dialog.IsPrimaryButtonEnabled = false;
            var deferral = args.GetDeferral();
            try
            {
                status.Text = "正在保存…";
                var result = await _services.SetExperienceAsync(local.IsChecked == true ? "local_player" : "home_control");
                args.Cancel = !result.Ok && _services.CurrentMe.CanChangeMode;
                status.Text = result.Message;
                if (!args.Cancel && !result.Ok) ShowToast(result.Message);
            }
            finally
            {
                busy = false;
                panel.IsHitTestVisible = dialog.IsPrimaryButtonEnabled = true;
                deferral.Complete();
            }
        };
        await dialog.ShowAsync();
        if (members && _services.CanSettings && ReferenceEquals(client, _services.LiveApiClient))
            await ShowPlaybackMembersAsync(client);
    }

    private bool _closePromptOpen;

    private void OnAppWindowClosing(AppWindow sender, AppWindowClosingEventArgs args)
    {
        CloseLyricDisplays();
        if (_services.IsExiting) return;
        switch (_services.CloseAction)
        {
            case "exit":
                _services.ExitApplication();
                return;
            case "tray":
                args.Cancel = true;
                HideToTray();
                return;
            default:
                args.Cancel = true;
                if (!_closePromptOpen) _ = AskCloseActionAsync();
                return;
        }
    }

    private void HideToTray()
    {
        if (IsStageFullScreen) ToggleImmersiveFullScreen();
        _services.TrayIcon?.MinimizeToTray();
        if (_services.ConsumeTrayHint())
            _services.TrayIcon?.ShowBalloon("TrackFerry 还在后台", "音乐会接着放。点托盘图标打开窗口，右键可以切歌或退出。");
    }

    /// <summary>第一次关窗口时问一句：收到托盘还是退出，可以记住选择（设置里能再改）。</summary>
    private async Task AskCloseActionAsync()
    {
        if (Content?.XamlRoot is null)
        {
            HideToTray();
            return;
        }
        _closePromptOpen = true;
        try
        {
            var p = _services.ThemeManager.CurrentPalette;
            var remember = new CheckBox { Content = "记住我的选择，不再询问", IsChecked = true, Margin = new Thickness(0, 6, 0, 0) };
            var body = new StackPanel { Spacing = 8, MaxWidth = 380 };
            body.Children.Add(new TextBlock
            {
                Text = "收到托盘后音乐继续放，可以用托盘图标或全局快捷键控制；退出会停止播放。",
                TextWrapping = TextWrapping.Wrap,
                FontSize = 13,
                Foreground = new SolidColorBrush(p.Ink2)
            });
            body.Children.Add(remember);
            body.Children.Add(new TextBlock
            {
                Text = "之后可在 设置 › 这台设备 里修改",
                FontSize = 11.5,
                Foreground = new SolidColorBrush(p.Ink3)
            });
            var dialog = new ContentDialog
            {
                XamlRoot = Content.XamlRoot,
                RequestedTheme = p.IsDark ? ElementTheme.Dark : ElementTheme.Light,
                Title = "关闭主窗口",
                Content = body,
                PrimaryButtonText = "收到托盘",
                SecondaryButtonText = "退出 TrackFerry",
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Primary
            };
            var result = await dialog.ShowAsync();
            if (result == ContentDialogResult.None) return;
            var choice = result == ContentDialogResult.Primary ? "tray" : "exit";
            if (remember.IsChecked == true) _services.CloseAction = choice;
            if (choice == "tray") HideToTray();
            else _services.ExitApplication();
        }
        catch (Exception ex)
        {
            TrackFerry.CoreBridge.Diagnostics.DiagLog.E("窗口", "关闭询问出错，收到托盘", ex);
            HideToTray();
        }
        finally
        {
            _closePromptOpen = false;
        }
    }

    private void OnToggleSidebarClick(object sender, RoutedEventArgs e)
    {
        _isSidebarCollapsed = !_isSidebarCollapsed;
        SidebarCol.Width = _isSidebarCollapsed ? new GridLength(0) : _sidebarWidth;
        SidebarCard.Visibility = _isSidebarCollapsed ? Visibility.Collapsed : Visibility.Visible;
        ExpandSidebarBtn.Visibility = _isSidebarCollapsed ? Visibility.Visible : Visibility.Collapsed;
    }

    private void OnSearchBoxKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter)
        {
            NavigateToSection("search", SidebarSearchBox.Text.Trim());
        }
    }

    private void OnNavClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button btn && btn.Tag is string tag)
        {
            NavigateToSection(tag);
        }
    }

    private void OnOpenConsoleHubClick(object sender, RoutedEventArgs e) => NavigateToSection("more");
    private void OnOpenSettingsClick(object sender, RoutedEventArgs e) => NavigateToSection("settings");
    private void OnOpenImmersiveClick(object sender, RoutedEventArgs e) => OpenImmersiveOverlay("split");
    private async void OnOpenImmersiveCommentsClick(object sender, RoutedEventArgs e)
    {
        if (_services.PlaybackStore.CurrentTrack is { } track)
        {
            await OpenCommentsDrawerAsync(track);
        }
    }

    public async Task OpenCommentsDrawerAsync(TrackItem track, string? highlightCommentId = null)
    {
        RightDrawerBorder.Visibility = Visibility.Collapsed;
        DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
        await GlobalCommentsDrawer.OpenForTrackAsync(track, highlightCommentId);
    }
    private void OnToggleDesktopLyricsClick(object sender, RoutedEventArgs e) => _services.ToggleDesktopLyrics();

    private void OnDesktopLyricsRightTapped(object sender, Microsoft.UI.Xaml.Input.RightTappedRoutedEventArgs e)
    {
        var win = _services.DesktopLyricsWindow;
        if (win is null) return;

        var flyout = new MenuFlyout();
        var visItem = new MenuFlyoutItem { Text = win.IsVisible ? "隐藏桌面歌词" : "显示桌面歌词" };
        visItem.Click += (_, _) => win.SetVisible(!win.IsVisible);
        flyout.Items.Add(visItem);

        var lockItem = new MenuFlyoutItem { Text = win.IsLocked ? "解锁桌面歌词（可拖动与控制）" : "锁定桌面歌词（鼠标穿透）" };
        lockItem.Click += (_, _) =>
        {
            if (!win.IsVisible) win.SetVisible(true);
            win.SetLocked(!win.IsLocked);
            ShowToast(win.IsLocked ? "桌面歌词已锁定穿透（再点「词」或右键即可解锁）" : "桌面歌词已解锁");
        };
        flyout.Items.Add(lockItem);

        flyout.ShowAt(BarLyricsBtn);
    }

    // 按下时记住是哪首歌，之后移动不再改：拖到一半自动切歌时不会绑到新歌上
    private void OnBarFishScrubStarted(object? sender, double seconds)
    {
        _seekTrackId = _services.PlaybackStore.CurrentTrack?.Id;
        OnBarFishScrub(sender, seconds);
    }

    private void OnBarFishScrub(object? sender, double seconds)
    {
        var store = _services.PlaybackStore;
        if (store.CurrentTrack == null || store.DurationSeconds <= 0.1 || store.IsSwitchingTrack || _seekTrackId != store.CurrentTrack.Id) return;
        _isUserSeekingBar = true;
        _barScrubSeconds = Math.Clamp(seconds, 0, store.DurationSeconds);
        BarTimeText.Text = $"{TrackItem.FormatTime(TimeSpan.FromSeconds(_barScrubSeconds))} / {TrackItem.FormatTime(TimeSpan.FromSeconds(store.DurationSeconds))}";
    }

    private async void OnBarFishSeekCommitted(object? sender, double seconds)
    {
        var store = _services.PlaybackStore;
        var commit = _seekTrackId == store.CurrentTrack?.Id && !store.IsSwitchingTrack && store.DurationSeconds > 0.1;
        ResetBarSeek();
        if (commit) await store.CommitSeekAsync(TimeSpan.FromSeconds(Math.Clamp(seconds, 0, store.DurationSeconds)));
    }

    private void ResetBarSeek()
    {
        _seekTrackId = null;
        _isUserSeekingBar = false;
    }

    public async Task OpenAddToPlaylistSheetAsync(TrackItem track)
    {
        RightDrawerBorder.Visibility = Visibility.Collapsed;
        DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
        GlobalCommentsDrawer.Close();
        GlobalEqualizerPanel.Close();
        GlobalThemePanel.Close();
        GlobalPlaylistSheet.PlaylistsMutated -= OnPlaylistsMutatedFromSheet;
        GlobalPlaylistSheet.PlaylistsMutated += OnPlaylistsMutatedFromSheet;
        await GlobalPlaylistSheet.OpenAddToAsync(track);
    }

    public async void OpenNewPlaylistSheet(string initialDestId = "local")
    {
        RightDrawerBorder.Visibility = Visibility.Collapsed;
        DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
        GlobalCommentsDrawer.Close();
        GlobalEqualizerPanel.Close();
        GlobalThemePanel.Close();
        GlobalPlaylistSheet.PlaylistsMutated -= OnPlaylistsMutatedFromSheet;
        GlobalPlaylistSheet.PlaylistsMutated += OnPlaylistsMutatedFromSheet;
        await GlobalPlaylistSheet.OpenNewPlaylistAsync(initialDestId);
    }

    private void OnPlaylistsMutatedFromSheet(object? sender, EventArgs e)
    {
        if (_services.IsSandboxMode) _ = LoadSidebarPlaylistsAsync();
        else _services.CoreRepository.NotifyPlaylistsChanged();
    }

    private void OnOpenNewPlaylistClick(object sender, RoutedEventArgs e) => OpenNewPlaylistSheet("local");

    private async void OnOpenAddToPlaylistClick(object sender, RoutedEventArgs e)
    {
        var track = _services.PlaybackStore.CurrentTrack;
        if (track is null) return;
        await OpenAddToPlaylistSheetAsync(track);
    }

    /// <summary>
    /// 对齐 Web 端 AddTo.tsx：在线曲目加入歌单前先执行下载/转存入库，完成后自动写入目标歌单并给出明确状态提示。
    /// </summary>
    public async Task AddTrackToPlaylistWithDownloadAsync(TrackItem track, PlaylistItem playlist)
    {
        var isServerPlaylist = (!string.IsNullOrWhiteSpace(playlist.SourceKind) &&
                                !string.Equals(playlist.SourceKind, "local", StringComparison.OrdinalIgnoreCase))
                               || playlist.Id.Contains('~');

        if (!_services.IsLocalPlayer && track.IsOnlineSource && isServerPlaylist && !track.IsCachedOffline)
        {
            ShowToast($"正在提交转存《{track.Title}》，入库后将自动写入「{playlist.Name}」…");
            var res = await _services.ApiClient.AcquireTrackForPlaylistsAsync(track, new[] { playlist.Id });
            ShowToast(res.Message);
        }
        else
        {
            var res = await _services.ApiClient.AddTrackToServerPlaylistsAsync(new[] { playlist.Id }, track);
            if (_services.IsSandboxMode)
            {
                await _services.ActiveRepository.AddTrackToPlaylistAsync(playlist.Id, track.Id);
            }
            ShowToast(res.Message);
        }
        await LoadSidebarPlaylistsAsync();
    }

    public void OpenEqualizerPanel()
    {
        RightDrawerBorder.Visibility = Visibility.Collapsed;
        DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
        GlobalCommentsDrawer.Close();
        GlobalEqualizerPanel.Open();
    }

    private void OnOpenEqQuickMenuClick(object sender, RoutedEventArgs e)
    {
        if (GlobalEqualizerPanel.IsOpen) GlobalEqualizerPanel.Close();
        else OpenEqualizerPanel();
    }

    private void OnOpenSleepTimerMenuClick(object sender, RoutedEventArgs e)
    {
        var flyout = new MenuFlyout();
        foreach (var mins in new[] { 15, 30, 45, 60 })
        {
            var m = mins;
            var item = new MenuFlyoutItem { Text = $"{m} 分钟后暂停" };
            item.Click += (_, _) =>
            {
                _sleepTimerEndUtc = DateTimeOffset.UtcNow.AddMinutes(m);
                BarTimerLabel.Text = $"{m}m";
                BarTimerLabel.Visibility = Visibility.Visible;
            };
            flyout.Items.Add(item);
        }
        if (_sleepTimerEndUtc.HasValue)
        {
            flyout.Items.Add(new MenuFlyoutSeparator());
            var cancel = new MenuFlyoutItem { Text = "取消睡眠定时" };
            cancel.Click += (_, _) =>
            {
                _sleepTimerEndUtc = null;
                BarTimerLabel.Visibility = Visibility.Collapsed;
            };
            flyout.Items.Add(cancel);
        }
        flyout.ShowAt(BarTimerBtn);
    }

    public void SetThemeMode(ThemeModePreference mode)
        => ApplyWindowTheme(() => _services.ThemeManager.SetMode(mode, RootShell, _appWindow));

    public void SetThemePreferences(ThemeModePreference mode, ThemePreset light, ThemePreset dark)
        => ApplyWindowTheme(() => _services.ThemeManager.SetPreferences(mode, light, dark, RootShell, _appWindow));

    public void PickThemePreset(ThemePreset preset)
        => ApplyWindowTheme(() => _services.ThemeManager.PickPreset(preset, RootShell, _appWindow));

    private void OnCycleThemeClick(object sender, RoutedEventArgs e)
    {
        if (GlobalThemePanel.IsOpen) GlobalThemePanel.Close();
        else GlobalThemePanel.Open();
    }

    private async void OnPlayPauseClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.TogglePlayPauseAsync();
    private async void OnPrevClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.PreviousAsync();
    private async void OnNextClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.NextAsync();
    private async void OnToggleFavoriteClick(object sender, RoutedEventArgs e) => await ToggleFavoriteWithToastAsync();

    /// <summary>收藏 / 取消收藏当前这首，并提示结果；播放条、全屏页、迷你播放器共用。</summary>
    public async Task ToggleFavoriteWithToastAsync()
    {
        var track = _services.PlaybackStore.CurrentTrack;
        if (track is null) return;
        var want = !track.IsFavorite;
        var error = await _services.PlaybackStore.ToggleCurrentFavoriteAsync();
        ShowToast(error ?? (want ? $"已收藏《{track.Title}》" : $"已取消收藏《{track.Title}》"), error is null ? ToastKind.Success : ToastKind.Error);
    }
    private void OnPlayerCapsuleSizeChanged(object sender, SizeChangedEventArgs e)
    {
        var w = e.NewSize.Width;
        var compact = w < 840;
        var tight = w < 680;
        BarEqBtn.Visibility = compact ? Visibility.Collapsed : Visibility.Visible;
        BarTimerBtn.Visibility = compact && _sleepTimerEndUtc is null ? Visibility.Collapsed : Visibility.Visible;
        BarAddToPlaylistBtn.Visibility = tight ? Visibility.Collapsed : Visibility.Visible;
        VolumeSlider.Visibility = tight ? Visibility.Collapsed : Visibility.Visible;
        VolumeSlider.Width = compact ? 62 : 84;
    }

    private void OnToggleMuteClick(object sender, RoutedEventArgs e) => _services.PlaybackStore.ToggleMute();

    private void OnCyclePlayModeClick(object sender, RoutedEventArgs e)
    {
        _services.PlaybackStore.CyclePlaybackMode();
        var mode = _services.PlaybackStore.PlaybackMode;
        PlayModeIcon.SetPlaybackMode(mode);
        var modeName = mode switch
        {
            PlaybackMode.RepeatOne => "单曲循环",
            PlaybackMode.Shuffle => "随机播放",
            PlaybackMode.RepeatAll => "列表循环",
            _ => "顺序播放（播完停止）"
        };
        ShowToast($"播放模式：{modeName}");
    }

    private void OnVolumeSliderChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        // XAML 里的初始值会在加载前触发一次 ValueChanged，不能当成用户拖动，否则一打开就把音量改成 80
        if (_isSyncingVolume || sender is not FrameworkElement { IsLoaded: true }) return;
        _services.PlaybackStore.SetVolume((float)(e.NewValue / 100.0));
    }

    private bool _queueReorderMode;
    private int _queueShown = ListRules.Page;

    private async void OnOpenOutputTargetMenuClick(object sender, RoutedEventArgs e)
    {
        if (_services.IsLocalPlayer) { OpenLocalSource(); return; }
        if (!_services.CanUseHomeControl) return;
        if (DeviceSwitchDrawer.Visibility == Visibility.Visible)
        {
            DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
            return;
        }
        RightDrawerBorder.Visibility = Visibility.Collapsed;
        DeviceSwitchDrawer.Visibility = Visibility.Visible;
        await RenderDeviceSwitchDrawerAsync();
    }

    private void OnCloseDeviceDrawerClick(object sender, RoutedEventArgs e) => DeviceSwitchDrawer.Visibility = Visibility.Collapsed;

    private void OnDismissDrawers(object sender, TappedRoutedEventArgs e)
    {
        RightDrawerBorder.Visibility = Visibility.Collapsed;
        DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
        e.Handled = true;
    }

    private void OnGoSpeakersFromDrawerClick(object sender, RoutedEventArgs e)
    {
        DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
        NavigateToSection("speakers");
    }

    private void OnGoFlowFromDrawerClick(object sender, RoutedEventArgs e)
    {
        DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
        NavigateToSection("flow");
    }

    private async Task RenderDeviceSwitchDrawerAsync()
    {
        if (!_services.CanUseHomeControl) return;
        var palette = _services.ThemeManager.CurrentPalette;
        var store = _services.PlaybackStore;
        var targets = await _services.ActiveRepository.GetOutputTargetsAsync();
        if (!_services.CanUseHomeControl) return;
        var speakers = await _services.ApiClient.GetSpeakersAsync();
        if (!_services.CanUseHomeControl) return;

        DeviceCardsPanel.Children.Clear();
        // 分两组：正在输出的设备单独一组，其余设备一组；每台设备一行，不再是一张张大卡
        var currentGroup = DeviceGroup(palette);
        var otherGroup = DeviceGroup(palette);
        foreach (var target in targets)
        {
            var t = target;
            var isCurrent = t.Id == store.ActiveOutputTarget.Id;
            var spk = speakers.FirstOrDefault(s => s.DeviceId == t.Id);

            string? playingTitle;
            string? playingArtist;
            string? coverKey;
            bool isPlayingNow;

            if (t.Kind == OutputTargetKind.LocalDesktop)
            {
                playingTitle = store.CurrentTrack?.Title;
                playingArtist = store.CurrentTrack?.ArtistName;
                coverKey = store.CurrentTrack?.AlbumTitle ?? store.CurrentTrack?.Title;
                isPlayingNow = store.IsPlaying;
            }
            else if (isCurrent && store.CurrentTrack is { } remoteNow)
            {
                // 当前查看的远端：用播放器里同步来的状态，音箱列表那边常常还没更新
                playingTitle = remoteNow.Title;
                playingArtist = remoteNow.ArtistName;
                coverKey = remoteNow.AlbumTitle ?? remoteNow.Title;
                isPlayingNow = store.IsPlaying;
            }
            else if (spk is not null && !string.IsNullOrWhiteSpace(spk.CurrentTrackTitle))
            {
                playingTitle = spk.CurrentTrackTitle;
                playingArtist = spk.CurrentTrackArtist;
                coverKey = spk.CurrentTrackTitle;
                isPlayingNow = spk.IsPlaying;
            }
            else
            {
                playingTitle = string.IsNullOrWhiteSpace(t.CurrentTrackTitle) ? null : t.CurrentTrackTitle;
                playingArtist = null;
                coverKey = t.CurrentTrackTitle;
                isPlayingNow = false;
            }

            // 第二行：在放什么；没在放就写状态，音量放最后
            var detail = playingTitle is null
                ? (t.IsOnline || t.Kind == OutputTargetKind.LocalDesktop ? "空闲" : "离线")
                : string.IsNullOrWhiteSpace(playingArtist) ? playingTitle : $"{playingTitle} — {playingArtist}";
            if (spk is not null) detail += $" · 音量 {spk.Volume}%";

            var row = new Grid { ColumnSpacing = 12, Padding = new Thickness(12, 10, 10, 10), Background = new SolidColorBrush(Colors.Transparent) };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            // 左：封面；空闲时是设备图标。正在放时右下角一个小亮点
            var art = new Grid { Width = 40, Height = 40 };
            if (playingTitle is not null)
            {
                art.Children.Add(new Border
                {
                    CornerRadius = new CornerRadius(8),
                    Child = new Image { Source = BrandAssets.CoverFor(null, coverKey), Stretch = Stretch.UniformToFill }
                });
            }
            else
            {
                art.Children.Add(new Border
                {
                    CornerRadius = new CornerRadius(8),
                    Background = new SolidColorBrush(WithAlpha(palette.Ink, 0.06)),
                    Child = t.Kind == OutputTargetKind.XiaoAiSpeaker ? new Image { Source = BrandAssets.Speaker(), Stretch = Stretch.Uniform }
                        : new MorphIcon { Kind = MorphIcon.Output(t.Kind), Size = 17, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, Foreground = new SolidColorBrush(t.IsOnline || t.Kind == OutputTargetKind.LocalDesktop ? palette.Ink2 : palette.Ink3) }
                });
            }
            if (isPlayingNow)
            {
                art.Children.Add(new Microsoft.UI.Xaml.Shapes.Ellipse
                {
                    Width = 10, Height = 10, Margin = new Thickness(0, 0, -3, -3),
                    HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Bottom,
                    Fill = new SolidColorBrush(palette.Stone), Stroke = new SolidColorBrush(palette.SheetSolid), StrokeThickness = 2
                });
            }
            row.Children.Add(art);

            var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
            text.Children.Add(new TextBlock { Text = t.Name, FontSize = 13.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(isCurrent ? palette.Stone : palette.Ink), TextTrimming = TextTrimming.CharacterEllipsis });
            text.Children.Add(new TextBlock { Text = detail, FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink3), TextTrimming = TextTrimming.CharacterEllipsis });
            Grid.SetColumn(text, 1);
            row.Children.Add(text);

            var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 2, VerticalAlignment = VerticalAlignment.Center };
            if (t.Kind == OutputTargetKind.XiaoAiSpeaker && spk is not null)
            {
                var ctrlBtn = new Button
                {
                    Style = (Style)Application.Current.Resources["TfIconButtonStyle"],
                    Padding = new Thickness(8),
                    CornerRadius = new CornerRadius(999),
                    Content = new MorphIcon { Kind = IconKind.Playback, Active = isPlayingNow, ActionSubject = t.Name, Size = 13, Foreground = new SolidColorBrush(palette.Ink2) }
                };
                ctrlBtn.Click += async (_, _) =>
                {
                    var r = isCurrent
                        ? new ApiActionResult(await TogglePlayFromDrawerAsync(), "")
                        : await _services.ApiClient.SendSpeakerControlAsync(spk.DeviceId, isPlayingNow ? "pause" : "play");
                    ShowToast(!r.Ok ? $"{t.Name} 没照做{(string.IsNullOrWhiteSpace(r.Message) ? "" : "：" + r.Message)}" : isPlayingNow ? $"已暂停 {t.Name}" : $"已恢复 {t.Name} 播放");
                    await RenderDeviceSwitchDrawerAsync();
                };
                actions.Children.Add(ctrlBtn);
            }
            if (!isCurrent)
            {
                // 把当前这首接力过去：小号文字钮，石黄字、浅底，不再是整排大色块
                var handoffBtn = new Button
                {
                    Padding = new Thickness(11, 5, 11, 5),
                    CornerRadius = new CornerRadius(999),
                    Background = new SolidColorBrush(WithAlpha(palette.Stone, 0.14)),
                    Foreground = new SolidColorBrush(palette.Stone),
                    FontSize = 12,
                    FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                    Content = t.Kind == OutputTargetKind.LocalDesktop ? "切回" : "接力"
                };
                ToolTipService.SetToolTip(handoffBtn, t.Kind == OutputTargetKind.LocalDesktop ? "切回本机播放" : $"把这首歌连同进度推到 {t.Name}");
                handoffBtn.Click += async (_, _) =>
                {
                    ShowToast($"正在将当前队列与进度推至 {t.Name}…");
                    var ok = await _services.PlaybackStore.HandoffCurrentToTargetAsync(t);
                    ShowToast(ok ? $"已接力推送至 {t.Name}" : $"推送至 {t.Name} 失败");
                    await RenderDeviceSwitchDrawerAsync();
                };
                actions.Children.Add(handoffBtn);
            }
            Grid.SetColumn(actions, 2);
            row.Children.Add(actions);

            if (!isCurrent)
            {
                // 点这一行：切过去查看、遥控，不推歌
                ToolTipService.SetToolTip(text, $"查看并遥控 {t.Name}（不推歌）");
                var hover = new SolidColorBrush(WithAlpha(palette.Ink, 0.05));
                row.PointerEntered += (_, _) => row.Background = hover;
                row.PointerExited += (_, _) => row.Background = new SolidColorBrush(Colors.Transparent);
                row.Tapped += async (_, e) =>
                {
                    if (InsideButton(e.OriginalSource as DependencyObject, row)) return;
                    await _services.PlaybackStore.SelectOutputTargetAsync(t);
                    ShowToast($"已切换到查看：{t.Name}（未推歌）");
                    await RenderDeviceSwitchDrawerAsync();
                };
            }

            var group = isCurrent ? currentGroup : otherGroup;
            var rows = (StackPanel)group.Child;
            if (rows.Children.Count > 0)
                rows.Children.Add(new Border { Height = 1, Margin = new Thickness(64, 0, 0, 0), Background = new SolidColorBrush(palette.Line) });
            rows.Children.Add(row);
        }

        AddDeviceSection("正在输出", currentGroup, palette);
        AddDeviceSection("其他设备", otherGroup, palette);
    }

    private static Border DeviceGroup(TrackFerryPalette palette) => new()
    {
        CornerRadius = new CornerRadius(12),
        Background = new SolidColorBrush(palette.Elevated),
        BorderBrush = new SolidColorBrush(palette.Line),
        BorderThickness = new Thickness(1),
        Child = new StackPanel()
    };

    private void AddDeviceSection(string title, Border group, TrackFerryPalette palette)
    {
        if (((StackPanel)group.Child).Children.Count == 0) return;
        var section = new StackPanel { Spacing = 6 };
        section.Children.Add(new TextBlock { Text = title, FontSize = 11.5, Margin = new Thickness(4, 0, 0, 0), Foreground = new SolidColorBrush(palette.Ink3) });
        section.Children.Add(group);
        DeviceCardsPanel.Children.Add(section);
    }

    private static bool InsideButton(DependencyObject? source, DependencyObject stop)
    {
        for (var node = source; node != null && node != stop; node = VisualTreeHelper.GetParent(node))
            if (node is Microsoft.UI.Xaml.Controls.Primitives.ButtonBase) return true;
        return false;
    }

    private static Color WithAlpha(Color c, double alpha) => Color.FromArgb((byte)(255 * alpha), c.R, c.G, c.B);

    /// <summary>当前输出那张卡上的播放键：走播放器，状态、进度、歌词一起更新。</summary>
    private async Task<bool> TogglePlayFromDrawerAsync()
    {
        var store = _services.PlaybackStore;
        var want = !store.IsPlaying;
        await store.TogglePlayPauseAsync();
        return store.IsPlaying == want;
    }

    private void OnToggleQueueDrawerClick(object sender, RoutedEventArgs e)
    {
        if (RightDrawerBorder.Visibility == Visibility.Visible)
        {
            RightDrawerBorder.Visibility = Visibility.Collapsed;
            return;
        }
        DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
        RightDrawerBorder.Visibility = Visibility.Visible;
        _queueShown = ListRules.Page;
        RenderQueueDrawer();
    }

    private void OnToggleQueueReorderClick(object sender, RoutedEventArgs e)
    {
        if (_services.PlaybackStore.ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop)
        {
            ShowToast("远端设备暂不支持调整顺序");
            return;
        }
        _queueReorderMode = !_queueReorderMode;
        QueueReorderBtn.Content = _queueReorderMode ? "完成排序" : "调整顺序";
        RenderQueueDrawer();
    }

    private void OnClearUpcomingQueueClick(object sender, RoutedEventArgs e)
    {
        var store = _services.PlaybackStore;
        if (store.CurrentTrack is null) return;
        if (store.ActiveOutputTarget.Kind != OutputTargetKind.LocalDesktop)
        {
            ShowToast("远端设备暂不支持一键清空队列");
            return;
        }
        store.RetainCurrentQueueTrack();
        _queueReorderMode = false;
        QueueReorderBtn.Content = "调整顺序";
        RenderQueueDrawer();
        ShowToast("已仅保留当前正在播放的曲目");
    }

    private async void OnStopPlaybackFromQueueClick(object sender, RoutedEventArgs e)
    {
        if (_services.PlaybackStore.IsPlaying)
            await _services.PlaybackStore.TogglePlayPauseAsync();
        RightDrawerBorder.Visibility = Visibility.Collapsed;
        ShowToast("已停止播放");
    }

    private void RenderQueueDrawer()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        var store = _services.PlaybackStore;
        var modeName = store.PlaybackMode switch
        {
            PlaybackMode.Sequential => "顺序播放",
            PlaybackMode.RepeatAll => "列表循环",
            PlaybackMode.RepeatOne => "单曲循环",
            PlaybackMode.Shuffle => "随机播放",
            _ => "列表循环"
        };
        var where = store.ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop ? "本机" : store.ActiveOutputTarget.Name;
        QueueCountText.Text = $"{where} · {modeName} · {store.QueueTotalCount} 首";

        QueueItemsPanel.Children.Clear();
        var cur = store.CurrentTrack;
        var curIdx = store.CurrentQueueIndex;
        if (store.HasPreviousQueuePage || store.HasNextQueuePage)
        {
            var paging = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            var previous = new Button { Content = "上一页", IsEnabled = store.HasPreviousQueuePage };
            var next = new Button { Content = "下一页", IsEnabled = store.HasNextQueuePage };
            previous.Click += async (_, _) => await store.BrowseQueuePageAsync(-1);
            next.Click += async (_, _) => await store.BrowseQueuePageAsync(1);
            paging.Children.Add(previous);
            paging.Children.Add(next);
            paging.Children.Add(new TextBlock
            {
                Text = $"{store.QueuePageOffset + 1}–{store.QueuePageOffset + store.Queue.Count}",
                Foreground = new SolidColorBrush(palette.Ink2),
                VerticalAlignment = VerticalAlignment.Center
            });
            QueueItemsPanel.Children.Add(paging);
        }

        if (cur is not null)
        {
            QueueItemsPanel.Children.Add(new TextBlock { Text = "正在播放", FontSize = 11.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Stone), Margin = new Thickness(4, 2, 0, 4) });
            QueueItemsPanel.Children.Add(BuildQueueRow(cur, curIdx, isCurrent: true));
        }

        if (store.Queue.Count > (curIdx >= 0 ? 1 : 0))
        {
            QueueItemsPanel.Children.Add(new TextBlock { Text = "接下来", FontSize = 11.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink3), Margin = new Thickness(4, 12, 0, 4) });
            // 按 ListRules 排（各端同一份规则）：当前之后的先列，只有列表循环才把前面的接上；整曲库分段时段内不绕回
            var paged = store.HasPreviousQueuePage || store.HasNextQueuePage;
            var coming = ListRules.Upcoming(store.Queue.Count, curIdx, paged || _queueReorderMode ? "order" : store.PlaybackModeWire);
            var shown = Math.Min(coming.Count, _queueShown);
            for (var k = 0; k < shown; k++)
                QueueItemsPanel.Children.Add(BuildQueueRow(store.Queue[coming[k]], coming[k], isCurrent: false));
            if (coming.Count > shown || store.HasMoreRemoteQueue)
            {
                var more = new Button { Content = "再显示一些", HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 8, 0, 8) };
                more.Click += async (_, _) =>
                {
                    _queueShown += ListRules.Page;
                    if (coming.Count <= shown) await store.ShowMoreRemoteQueueAsync();
                    RenderQueueDrawer();
                };
                QueueItemsPanel.Children.Add(more);
            }
        }
        else if (cur is null)
        {
            QueueItemsPanel.Children.Add(new TextBlock { Text = "没有在放的歌", FontSize = 13, Foreground = new SolidColorBrush(palette.Ink3), HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 32, 0, 0) });
        }
    }

    private UIElement BuildQueueRow(TrackItem track, int index, bool isCurrent)
    {
        var palette = _services.ThemeManager.CurrentPalette;
        var grid = new Grid { ColumnSpacing = 10, Padding = new Thickness(6, 6, 4, 6) };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var cover = new Border
        {
            Width = 40,
            Height = 40,
            CornerRadius = new CornerRadius(8),
            BorderBrush = new SolidColorBrush(isCurrent ? palette.Stone : palette.Line),
            BorderThickness = new Thickness(1),
            Child = new Image { Source = BrandAssets.CoverFor(track.CoverUri, track.AlbumTitle ?? track.Title, index), Stretch = Stretch.UniformToFill }
        };
        grid.Children.Add(cover);

        var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
        info.Children.Add(new TextBlock
        {
            Text = track.Title,
            FontSize = 13,
            FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
            Foreground = new SolidColorBrush(isCurrent ? palette.Stone : palette.Ink),
            TextTrimming = TextTrimming.CharacterEllipsis
        });
        info.Children.Add(new TextBlock
        {
            Text = $"{track.ArtistName} · {track.DurationLabel}",
            FontSize = 11.5,
            Foreground = new SolidColorBrush(palette.Ink2),
            TextTrimming = TextTrimming.CharacterEllipsis
        });
        Grid.SetColumn(info, 1);
        grid.Children.Add(info);

        var acts = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 2, VerticalAlignment = VerticalAlignment.Center };
        if (_queueReorderMode && !isCurrent && _services.PlaybackStore.ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop)
        {
            var up = new Button { Content = new MorphIcon { Kind = IconKind.MoveUp, Size = 11 }, IsEnabled = index > 0, Padding = new Thickness(6, 2, 6, 2), Background = new SolidColorBrush(Colors.Transparent), BorderThickness = new Thickness(0) };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(up, $"上移《{track.Title}》");
            ToolTipService.SetToolTip(up, "上移");
            up.Click += (_, _) =>
            {
                if (index > 0) { _services.PlaybackStore.MoveQueueItem(index, index - 1); RenderQueueDrawer(); }
            };
            var down = new Button { Content = new MorphIcon { Kind = IconKind.MoveDown, Size = 11 }, IsEnabled = index + 1 < _services.PlaybackStore.Queue.Count, Padding = new Thickness(6, 2, 6, 2), Background = new SolidColorBrush(Colors.Transparent), BorderThickness = new Thickness(0) };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(down, $"下移《{track.Title}》");
            ToolTipService.SetToolTip(down, "下移");
            down.Click += (_, _) =>
            {
                if (index < _services.PlaybackStore.Queue.Count - 1) { _services.PlaybackStore.MoveQueueItem(index, index + 1); RenderQueueDrawer(); }
            };
            acts.Children.Add(up);
            acts.Children.Add(down);
        }

        var rm = new Button
        {
            Background = new SolidColorBrush(Colors.Transparent),
            BorderThickness = new Thickness(0),
            Padding = new Thickness(6, 4, 6, 4),
            CornerRadius = new CornerRadius(7),
            Content = new MorphIcon { Kind = IconKind.Close, Size = 11, Foreground = new SolidColorBrush(palette.Ink3) }
        };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(rm, $"从队列移出《{track.Title}》");
        ToolTipService.SetToolTip(rm, "移出队列");
        rm.Click += async (_, _) =>
        {
            if (index >= 0 && index < _services.PlaybackStore.Queue.Count)
            {
                var result = await _services.PlaybackStore.RemoveAsync(index);
                if (!result.Ok) ShowToast(result.Message);
                RenderQueueDrawer();
            }
        };
        acts.Children.Add(rm);
        Grid.SetColumn(acts, 2);
        grid.Children.Add(acts);

        var rowBtn = new Button
        {
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            Padding = new Thickness(4, 2, 4, 2),
            CornerRadius = new CornerRadius(11),
            Background = isCurrent ? new SolidColorBrush(palette.Bg) : new SolidColorBrush(Colors.Transparent),
            BorderThickness = new Thickness(0),
            Content = grid
        };
        rowBtn.Click += async (_, _) =>
        {
            var idx = _services.PlaybackStore.Queue.IndexOf(track);
            if (idx >= 0)
            {
                await _services.PlaybackStore.PlayQueueIndexAsync(idx);
                RenderQueueDrawer();
            }
        };
        return rowBtn;
    }

    private void OnDetachDrawerClick(object sender, RoutedEventArgs e) => _services.OpenDetachedQueueWindow();
    private void OnCloseDrawerClick(object sender, RoutedEventArgs e) => RightDrawerBorder.Visibility = Visibility.Collapsed;

    public void ApplyShortcuts(bool enabled = true)
    {
        var keys = RootShell.KeyboardAccelerators;
        while (keys.Count > 1) keys.RemoveAt(keys.Count - 1);
        if (!enabled) return;
        foreach (var binding in Shortcut.Window)
        {
            var shortcut = _services.BindingFor(binding.Id);
            var accelerator = new KeyboardAccelerator { Key = shortcut.Key, Modifiers = shortcut.Modifiers };
            accelerator.Invoked += binding.Id switch
            {
                "search" => OnFocusSearchAccelerator,
                "stage" => OnToggleImmersiveAccelerator,
                "queue" => OnToggleQueueDrawerAccelerator,
                "mute" => OnToggleMuteAccelerator,
                "lyrics" => OnToggleDesktopLyricsAccelerator,
                "prev" => OnPrevTrackAccelerator,
                "next" => OnNextTrackAccelerator,
                "up" => OnVolumeUpAccelerator,
                "down" => OnVolumeDownAccelerator,
                "play" => OnPlayPauseAccelerator,
                "full" => OnToggleFullScreenAccelerator,
                _ => throw new InvalidOperationException(binding.Id)
            };
            keys.Add(accelerator);
        }
    }

    private void OnFocusSearchAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        if (NativeUpdateGate.Visibility == Visibility.Visible || LoginGateHost.Visibility == Visibility.Visible) return;
        if (_isSidebarCollapsed) OnToggleSidebarClick(sender, new RoutedEventArgs());
        DispatcherQueue.TryEnqueue(() =>
        {
            if (SidebarSearchBox.Focus(FocusState.Keyboard)) SidebarSearchBox.SelectAll();
        });
        args.Handled = true;
    }

    private void OnToggleImmersiveAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        if (ImmersiveOverlayHost.Visibility == Visibility.Visible) CloseImmersiveOverlay();
        else OpenImmersiveOverlay();
        args.Handled = true;
    }

    public void ToggleQueueDrawer() => OnToggleQueueDrawerClick(this, new RoutedEventArgs());

    private void OnToggleQueueDrawerAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        OnToggleQueueDrawerClick(this, new RoutedEventArgs());
        args.Handled = true;
    }

    private void OnToggleMuteAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        _services.PlaybackStore.ToggleMute();
        args.Handled = true;
    }

    private void OnToggleDesktopLyricsAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        _services.ToggleDesktopLyrics();
        args.Handled = true;
    }

    private async void OnPrevTrackAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        args.Handled = true;
        await _services.PlaybackStore.PreviousAsync();
    }

    private async void OnNextTrackAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        args.Handled = true;
        await _services.PlaybackStore.NextAsync();
    }

    private void OnVolumeUpAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        args.Handled = true;
        _services.PlaybackStore.SetVolume(_services.PlaybackStore.Volume + 0.05f);
        ShowToast($"音量 {Math.Round(_services.PlaybackStore.Volume * 100)}%");
    }

    private void OnVolumeDownAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        args.Handled = true;
        _services.PlaybackStore.SetVolume(_services.PlaybackStore.Volume - 0.05f);
        ShowToast($"音量 {Math.Round(_services.PlaybackStore.Volume * 100)}%");
    }

    private bool FocusOwnsPlaybackKey() =>
        FocusManager.GetFocusedElement(RootShell.XamlRoot) is TextBox or PasswordBox or AutoSuggestBox or RichEditBox
            or Microsoft.UI.Xaml.Controls.Primitives.ButtonBase or ComboBox or ListViewItem or Slider or ToggleSwitch;

    private async void OnPlayPauseAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        if (sender.Key == VirtualKey.Space && sender.Modifiers == VirtualKeyModifiers.None && FocusOwnsPlaybackKey()) return;
        args.Handled = true;
        await _services.PlaybackStore.TogglePlayPauseAsync();
    }

    private void OnToggleFullScreenAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        ToggleImmersiveFullScreen();
        args.Handled = true;
    }

    private void OnEscapeAccelerator(KeyboardAccelerator sender, KeyboardAcceleratorInvokedEventArgs args)
    {
        if (_immersiveOverlayPage?.CloseStagePanel() == true)
        {
            args.Handled = true;
        }
        else if (GlobalPlaylistSheet.IsOpen)
        {
            GlobalPlaylistSheet.Close();
            args.Handled = true;
        }
        else if (GlobalThemePanel.IsOpen)
        {
            GlobalThemePanel.Close();
            args.Handled = true;
        }
        else if (GlobalEqualizerPanel.IsOpen)
        {
            GlobalEqualizerPanel.Close();
            args.Handled = true;
        }
        else if (GlobalCommentsDrawer.IsOpen)
        {
            GlobalCommentsDrawer.Close();
            args.Handled = true;
        }
        else if (DeviceSwitchDrawer.Visibility == Visibility.Visible)
        {
            DeviceSwitchDrawer.Visibility = Visibility.Collapsed;
            args.Handled = true;
        }
        else if (RightDrawerBorder.Visibility == Visibility.Visible)
        {
            RightDrawerBorder.Visibility = Visibility.Collapsed;
            args.Handled = true;
        }
        else if (_vm.IsImmersiveFullScreen)
        {
            ToggleImmersiveFullScreen();
            args.Handled = true;
        }
        else if (ImmersiveOverlayHost.Visibility == Visibility.Visible)
        {
            CloseImmersiveOverlay();
            args.Handled = true;
        }
    }

}
