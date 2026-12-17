using System.Diagnostics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Documents;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Controls;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Services;
using Windows.UI;
using Windows.Storage.Streams;

namespace TrackFerry.Desktop.Pages;

public sealed partial class NowPlayingImmersivePage : Page
{
    private sealed class FloatingBubble
    {
        public required TrackComment Comment { get; init; }
        public required Border Element { get; init; }
        public required TextBlock BodyText { get; init; }
        public required StackPanel FooterRow { get; init; }
        public required Button AllBtn { get; init; }
        public double XRatio { get; init; }
        public double Progress { get; set; } // 0 -> 1
        public double LifeSeconds { get; init; }
        public double Phase { get; init; }
        public bool IsLit { get; set; }
    }

    private readonly AppServices _services = AppServices.Instance;
    private readonly DispatcherTimer _syncTimer;
    private long _lastFrame;
    private FramePacer _pacer;
    private bool _rendering;
    private bool _wasPlaying;
    private double _settling;
    private Color? _dominant;
    private Color? _accent;
    private readonly global::Windows.UI.ViewManagement.UISettings _ui = new();
    private bool _hostPaused;
    private bool _animate;
    private readonly List<TrackComment> _comments = new();
    private readonly List<FloatingBubble> _activeBubbles = new();
    private static readonly double[] BubbleSpots = { 0.04, 0.36, 0.14, 0.44, 0.08, 0.28 };

    private string? _lastTrackId;
    private int _lastLyricIdx = -1;
    private bool _isSyncingVolume;
    private string _viewMode = "split"; // "split" (封面+歌词) | "pure" (纯词)
    private bool _showLyricTranslation = true;
    private double _lyricFontSize = 23;
    private TextBlock? _sungLine;
    private int[] _textBoundaries = [];
    private readonly TextHighlighter _sung = new() { Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent) };
    private readonly SolidColorBrush _lyricInkBrush = new();
    private readonly SolidColorBrush _lyricInk2Brush = new();
    private readonly StageSpectrum _spectrum = new();
    private readonly Func<float[], bool> _readSpectrum; // 每帧都用，建一次
    private bool _bubblesEnabled = true;
    private bool _bubblesHovered;
    private double _bubbleSpawnCooldown;
    private int _bubbleNextIdx;
    private int _bubbleMadeCount;
    private int _commentsLoadVersion;
    private CancellationTokenSource? _commentsCts;

    public event EventHandler? CollapseRequested;

    public NowPlayingImmersivePage()
    {
        InitializeComponent();
        _readSpectrum = buffer => _services.AudioEngine.TryCopySpectrum(buffer, out _, out _);
        SizeChanged += (_, _) => SizeStagePanel();
        if (!_services.CanUseHomeControl)
        {
            ImmersiveHandoffBtn.Visibility = AcquireBtn.Visibility = ImmersiveLookAtBtn.Visibility = Visibility.Collapsed;
            ToolTipService.SetToolTip(ImmersiveAddToBtn, "加入歌单");
        }

        StageProgressBar.ThemePreset = _services.ThemeManager.CurrentPreset;
        Landscape.Source = BrandAssets.Load("brand/lakeside.jpg");
        StageWave.Layer = StageLayer.Wave;
        CoverBackView.Layer = StageLayer.CoverBack;
        CoverFrontView.Layer = StageLayer.CoverFront;
        foreach (var v in new[] { StageWave, CoverBackView, CoverFrontView })
        {
            v.Source = _spectrum;
            v.Palette = _services.ThemeManager.CurrentPalette;
        }
        ApplyVisualStyles();
        ApplyScrimForBackdrop();

        var artShadow = new ThemeShadow();
        AlbumArtBorder.Shadow = artShadow;
        AlbumArtBorder.Translation = new System.Numerics.Vector3(0, 0, 12);

        StageProgressBar.ScrubStarted += (_, sec) => _services.PlaybackStore.BeginScrub(sec);
        StageProgressBar.ScrubChanged += (_, sec) => _services.PlaybackStore.UpdateScrub(sec);
        StageProgressBar.ScrubCanceled += (_, _) => _services.PlaybackStore.CancelScrub();
        StageProgressBar.SeekCommitted += async (_, sec) =>
            await _services.PlaybackStore.CommitSeekAsync(TimeSpan.FromSeconds(sec));

        _syncTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(80) };
        _syncTimer.Tick += (_, _) => SyncTrackAndProgress(force: false);

        Controls.LyricScroll.KeepCentered(LyricsList, () => _lastLyricIdx);

        Loaded += (_, _) =>
        {
            _ui.AnimationsEnabledChanged += OnMotionPreferenceChanged;
            _services.WaterStageEnabledChanged += OnWaterStageChanged;
            _services.ThemeManager.BackdropChanged += OnBackdropChanged;
            _services.StageChanged += OnStageChanged;
            ApplyScrimForBackdrop();
            SetRenderPaused(_hostPaused);
            SyncTrackAndProgress(force: true);
            SelectViewMode(_viewMode);
        };
        Unloaded += (_, _) =>
        {
            CloseStagePanel();
            _ui.AnimationsEnabledChanged -= OnMotionPreferenceChanged;
            _services.WaterStageEnabledChanged -= OnWaterStageChanged;
            _services.ThemeManager.BackdropChanged -= OnBackdropChanged;
            _syncTimer.Stop();
            _services.StageChanged -= OnStageChanged;
            SetFrameUpdates(false);
            _commentsCts?.Cancel();
            _commentsCts?.Dispose();
            _commentsCts = null;
            ClearAllBubbles();
        };
    }

    private void OnMotionPreferenceChanged(global::Windows.UI.ViewManagement.UISettings sender, object args)
        => DispatcherQueue.TryEnqueue(() =>
        {
            if (!IsLoaded) return;
            SetRenderPaused(_hostPaused);
            UpdateModeTabsVisual();
        });

    private void OnWaterStageChanged(object? sender, bool enabled) => SetRenderPaused(_hostPaused);

    private void OnBackdropChanged(object? sender, WindowBackdropPreference backdrop)
    {
        ApplyScrimForBackdrop();
    }

    private void OnStageChanged(object? sender, EventArgs args)
    {
        ApplyScrimForBackdrop();
        ApplyVisualStyles();
        ApplyLyricRowsStyle(Math.Max(0, _lastLyricIdx), LyricsList.Items.Count);
    }

    private static Color Mix(Color first, Color second, double ratio) =>
        Color.FromArgb(255, (byte)Math.Round(first.R + (second.R - first.R) * ratio),
            (byte)Math.Round(first.G + (second.G - first.G) * ratio),
            (byte)Math.Round(first.B + (second.B - first.B) * ratio));

    private async void OnAlbumArtOpened(object sender, RoutedEventArgs args)
    {
        var source = AlbumArtImage.Source;
        try
        {
            var sample = new RenderTargetBitmap();
            await sample.RenderAsync(AlbumArtImage, 32, 32);
            using var reader = DataReader.FromBuffer(await sample.GetPixelsAsync());
            if (!IsLoaded || source != AlbumArtImage.Source) return;
            var pixels = new List<Color>(1024);
            while (reader.UnconsumedBufferLength >= 4)
            {
                var blue = reader.ReadByte();
                var green = reader.ReadByte();
                var red = reader.ReadByte();
                if (reader.ReadByte() < 224 || red + green + blue is < 70 or > 716) continue;
                pixels.Add(Color.FromArgb(255, red, green, blue));
            }
            if (pixels.Count == 0) return;
            var swatches = pixels.GroupBy(color => (color.R >> 5, color.G >> 5, color.B >> 5))
                .OrderByDescending(group => group.Count()).Take(16)
                .Select(group => Color.FromArgb(255, (byte)group.Average(pixel => pixel.R),
                    (byte)group.Average(pixel => pixel.G), (byte)group.Average(pixel => pixel.B))).ToArray();
            var primary = swatches[0];
            _dominant = primary;
            _accent = swatches.MaxBy(color => Math.Abs(color.R - primary.R) + Math.Abs(color.G - primary.G)
                + Math.Abs(color.B - primary.B) + Math.Abs(color.R - color.B));
            ApplyScrimForBackdrop();
        }
        catch (Exception) { }
    }

    private void ApplyScrimForBackdrop()
    {
        var pal = _services.ThemeManager.CurrentPalette;
        var scene = _services.StageScene;
        Landscape.Visibility = scene == "lake" ? Visibility.Visible : Visibility.Collapsed;
        Landscape.Opacity = pal.IsDark ? 0.95 : 0.55;
        var coverColor = _dominant ?? pal.Teal;
        var coverAccent = _accent ?? pal.Stone;
        var tinted = pal with
        {
            Teal = Mix(pal.Teal, coverColor, 0.62),
            Stone = Mix(pal.Stone, coverAccent, 0.64),
            StoneHi = Mix(pal.StoneHi, coverAccent, 0.42)
        };
        StageWaterCanvas.Configure(tinted, scene, coverColor, coverAccent);
        foreach (var view in new[] { StageWave, CoverBackView, CoverFrontView })
        {
            view.Palette = tinted;
            view.Redraw();
        }
        var scrim = new LinearGradientBrush { StartPoint = new(0, 0), EndPoint = new(1, 0) };
        if (scene == "aurora")
        {
            // 流光模式保留鲜活流畅的光晕，只给右侧歌词区极轻微雾确保可读性
            scrim.GradientStops.Add(new GradientStop { Offset = 0, Color = pal.Bg with { A = 0 } });
            scrim.GradientStops.Add(new GradientStop { Offset = 0.45, Color = pal.Bg with { A = (byte)(pal.IsDark ? 18 : 22) } });
            scrim.GradientStops.Add(new GradientStop { Offset = 1, Color = pal.Bg with { A = (byte)(pal.IsDark ? 56 : 52) } });
        }
        else
        {
            scrim.GradientStops.Add(new GradientStop { Offset = 0, Color = pal.Bg with { A = 8 } });
            scrim.GradientStops.Add(new GradientStop { Offset = 0.18, Color = coverColor with { A = (byte)(pal.IsDark ? 56 : 34) } });
            scrim.GradientStops.Add(new GradientStop { Offset = 0.38, Color = pal.Bg with { A = (byte)(pal.IsDark ? 58 : 112) } });
            scrim.GradientStops.Add(new GradientStop { Offset = 0.65, Color = pal.Bg with { A = (byte)(pal.IsDark ? 132 : 162) } });
            scrim.GradientStops.Add(new GradientStop { Offset = 1, Color = pal.Bg with { A = (byte)(pal.IsDark ? 98 : 134) } });
        }
        ImmersiveScrim.Background = scrim;
        ImmersiveScrim.Visibility = scene == "paper" ? Visibility.Collapsed : Visibility.Visible;
        _sung.Foreground = new SolidColorBrush(Mix(coverAccent, pal.Ink, pal.IsDark ? 0.53 : 0.62));
        PrimarySwatch.Fill = new SolidColorBrush(coverColor);
        AccentSwatch.Fill = new SolidColorBrush(coverAccent);
        RefreshStagePanel();
    }

    public void ApplyThemePreset(ThemePreset preset)
    {
        StageProgressBar.ThemePreset = preset;
        ApplyVisualStyles();
        ApplyScrimForBackdrop();
        UpdateModeTabsVisual();
        RestyleActiveBubbles();
        ApplyLyricRowsStyle(Math.Max(0, _lastLyricIdx), LyricsList.Items.Count);
    }

    public void SetRenderPaused(bool paused)
    {
        _hostPaused = paused;
        _animate = _ui.AnimationsEnabled && _services.WaterStageEnabled;
        StageProgressBar.MotionEnabled = _animate;
        SetFrameUpdates(!paused && IsLoaded && _animate && _services.PlaybackStore.IsPlaying);
        if (paused || !IsLoaded)
        {
            CloseStagePanel();
            _syncTimer.Stop();
            return;
        }
        UpdateModeTabsVisual();
        ApplyVisualStyles();
        ApplyLyricRowsStyle(Math.Max(0, _lastLyricIdx), LyricsList.Items.Count);
        if (!_animate)
        {
            ClearAllBubbles();
            AlbumArtBorder.Rotation = 0;
            AlbumArtBorder.Scale = System.Numerics.Vector3.One;
        }
        _syncTimer.Start();
        RefreshStagePanel();
    }

    private void SetFrameUpdates(bool running)
    {
        if (_rendering == running) return;
        _rendering = running;
        if (!running) { CompositionTarget.Rendering -= OnFrame; return; }
        _lastFrame = Stopwatch.GetTimestamp();
        _pacer.Reset();
        CompositionTarget.Rendering += OnFrame;
    }

    private void OnFrame(object? sender, object args)
    {
        var stamp = Stopwatch.GetTimestamp();
        var due = _pacer.Step(Stopwatch.GetElapsedTime(_lastFrame, stamp).TotalSeconds, out var elapsed);
        _lastFrame = stamp;
        if (!due) return;
        TickSpectra(elapsed);
        if (_services.PlaybackStore.IsPlaying)
        {
            StageWaterCanvas.Advance(elapsed, _spectrum.Energy);
            TickFloatingBubbles(elapsed);
        }
        else if ((_settling -= elapsed) <= 0) SetFrameUpdates(false);
    }

    public void SelectViewMode(string mode)
    {
        var openComments = string.Equals(mode, "comments", StringComparison.OrdinalIgnoreCase);
        _viewMode = mode == "pure" ? "pure" : "split";
        var isPure = _viewMode == "pure";
        StageBody.ColumnSpacing = isPure ? 0 : 48;
        BubblesCanvas.Visibility = isPure ? Visibility.Collapsed : Visibility.Visible;

        LeftStageHost.Visibility = isPure ? Visibility.Collapsed : Visibility.Visible;
        LeftStageCol.Width = isPure ? new GridLength(0) : new GridLength(1, GridUnitType.Star);
        RightStageCol.Width = isPure ? new GridLength(1, GridUnitType.Star) : new GridLength(1.28, GridUnitType.Star);
        RightStageHost.MaxWidth = isPure ? 840 : double.PositiveInfinity;
        RightStageHost.HorizontalAlignment = isPure ? HorizontalAlignment.Center : HorizontalAlignment.Stretch;
        PureLyricsHeader.Visibility = isPure ? Visibility.Visible : Visibility.Collapsed;

        if (_services.PlaybackStore.CurrentLyrics is { Lines.Count: > 0 } doc)
        {
            ApplyLyricRowsStyle(Math.Max(0, _lastLyricIdx), doc.Lines.Count);
        }
        UpdateModeTabsVisual();

        if (openComments && _services.PlaybackStore.CurrentTrack is { } currentTrack)
        {
            _ = _services.MainWindow?.OpenCommentsDrawerAsync(currentTrack);
        }
    }

    private void UpdateModeTabsVisual()
    {
        var p = _services.ThemeManager.CurrentPalette;
        ModeTabWell.Background = Segmented.WellBrush(p);
        Segmented.StyleSegment(ModeSplitBtn, _viewMode == "split", p, 13);
        Segmented.StyleSegment(ModePureLyricsBtn, _viewMode == "pure", p, 13);

        var enabled = _animate;
        var bubbleBrush = new SolidColorBrush(enabled && _bubblesEnabled ? p.Stone : p.Ink3);
        BubbleToggleIcon.SetActive(enabled && _bubblesEnabled);
        BubbleToggleIcon.Foreground = bubbleBrush;
        BubbleToggleText.Foreground = bubbleBrush;
        var bubbleAction = !enabled ? "系统动画已关闭，点击查看热评" :
            _bubblesEnabled ? "关闭热评气泡" : "开启热评气泡";
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(BubbleToggleBtn, bubbleAction);
        ToolTipService.SetToolTip(BubbleToggleBtn, bubbleAction);
    }

    private void SyncTrackAndProgress(bool force)
    {
        var store = _services.PlaybackStore;
        if (force || store.IsPlaying != _wasPlaying)
        {
            _wasPlaying = store.IsPlaying;
            _settling = _wasPlaying ? 0 : 1.4;
            SetFrameUpdates(!_hostPaused && _animate && IsLoaded && (_wasPlaying || _rendering));
        }
        var track = store.CurrentTrack;
        if (track is not null)
        {
            var spec = store.CurrentQuality ?? track.AudioSpecLabel;
            if (AudioSpecBadge.Text != spec) AudioSpecBadge.Text = spec;
            var src = store.ResolveTrackSource(track);
            StageSourceIcon.SetSource(src.Source, src.Origin, src.Brand, 15, src.Tooltip);
            var hasSourceLabel = !string.IsNullOrWhiteSpace(src.Label);
            if (StageSourceText.Text != src.Label) StageSourceText.Text = src.Label;
            StageSourceText.Visibility = hasSourceLabel ? Visibility.Visible : Visibility.Collapsed;
            StageSpecSep.Visibility = hasSourceLabel && !string.IsNullOrWhiteSpace(spec) ? Visibility.Visible : Visibility.Collapsed;
            if (!string.IsNullOrWhiteSpace(src.Tooltip) && !Equals(ToolTipService.GetToolTip(StageSpecRow), src.Tooltip))
                ToolTipService.SetToolTip(StageSpecRow, src.Tooltip);
        }
        else
        {
            StageSourceIcon.SetSource(null);
            StageSourceText.Visibility = Visibility.Collapsed;
            StageSpecSep.Visibility = Visibility.Collapsed;
        }

        if (track is not null && (force || track.Id != _lastTrackId))
        {
            _lastTrackId = track.Id;
            TitleText.Text = track.Title;
            SubtitleText.Text = string.Join("  ·  ", new[] { track.ArtistName, track.AlbumTitle }.Where(text => !string.IsNullOrWhiteSpace(text)));
            PureTitleText.Text = track.Title;
            PureSubtitleText.Text = SubtitleText.Text;

            AlbumArtImage.Source = BrandAssets.CoverFor(track.CoverUri, track.AlbumTitle ?? track.Title);
            _dominant = _accent = null;
            ApplyScrimForBackdrop();

            _ = LoadCommentsAsync(track);
            _lastLyricIdx = -1;
        }

        FavIcon.SetActive(track?.IsFavorite == true);
        PlayPauseIcon.SetActive(store.IsPlaying);
        ModeIcon.SetPlaybackMode(store.PlaybackMode);
        StageOutputIcon.Kind = MorphIcon.Output(store.ActiveOutputTarget.Kind);
        StageVolumeIcon.SetActive(store.IsMuted || store.Volume <= 0.001f);

        var elapsed = store.IsSwitchingTrack ? "换歌中" : TrackItem.FormatTime(TimeSpan.FromSeconds(store.DisplayedPositionSeconds));
        var duration = TrackItem.FormatTime(TimeSpan.FromSeconds(store.DurationSeconds));
        ElapsedText.Text = elapsed;
        DurationText.Text = duration;

        ImmersiveOutputLabel.Text = store.ActiveOutputTarget.Kind == OutputTargetKind.LocalDesktop
            ? "本机"
            : store.ActiveOutputTarget.Name;

        var desktopLyricsOn = _services.DesktopLyricsWindow?.IsVisible == true;
        var p = _services.ThemeManager.CurrentPalette;
        var lyricColor = desktopLyricsOn ? p.Stone : p.Ink2;
        if (DesktopLyricsToggleText.Foreground is not SolidColorBrush current || current.Color != lyricColor)
            DesktopLyricsToggleText.Foreground = new SolidColorBrush(lyricColor);

        StageProgressBar.SongKey = store.CurrentTrack?.Id;
        StageProgressBar.IsWaiting = store.IsSwitchingTrack;
        StageProgressBar.UpdateProgress(
            store.DisplayedPositionSeconds,
            store.BufferedSeconds,
            store.DurationSeconds,
            store.IsPlaying);

        if (!_isSyncingVolume && Math.Abs(StageVolumeSlider.Value - store.Volume * 100.0) > 0.5)
        {
            _isSyncingVolume = true;
            StageVolumeSlider.Value = store.Volume * 100.0;
            _isSyncingVolume = false;
        }

        if (store.CurrentLyrics is { Lines.Count: > 0 } doc)
        {
            if (!ReferenceEquals(LyricsList.ItemsSource, doc.Lines))
            {
                LyricsList.ItemsSource = doc.Lines;
                _lastLyricIdx = -1;
            }
            var targetIdx = store.ActiveLyricLineIndex >= 0 && store.ActiveLyricLineIndex < doc.Lines.Count
                ? store.ActiveLyricLineIndex
                : 0;
            if (targetIdx != _lastLyricIdx)
            {
                var previous = _lastLyricIdx;
                _lastLyricIdx = targetIdx;
                ApplyLyricRowsStyle(targetIdx, doc.Lines.Count, previous);
            }
        }
        else
        {
            var hintText = store.CurrentLyrics?.IsInstrumental == true
                ? "纯音乐，请静心聆听"
                : (store.IsBuffering ? "正在加载歌词..." : "暂无歌词");
            if (LyricsList.ItemsSource is not IReadOnlyList<LyricLine> existing ||
                existing.Count != 1 ||
                existing[0].Text != hintText)
            {
                LyricsList.ItemsSource = new[]
                {
                    new LyricLine(TimeSpan.Zero, TimeSpan.FromMinutes(10), hintText, null, Array.Empty<LyricWord>())
                };
                _lastLyricIdx = -1;
            }
        }
        UpdateLyricSweep();
    }

    private void OnLyricContainerChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue)
        {
            if (args.ItemContainer.ContentTemplateRoot is Border { Child: StackPanel stack } && stack.Children[0] is TextBlock text)
                text.TextHighlighters.Clear();
            return;
        }
        if (args.Phase == 0) args.RegisterUpdateCallback(OnLyricContainerChanging);
        else StyleLyric(args.ItemContainer, args.ItemIndex, Math.Max(0, _lastLyricIdx), -1);
    }

    private void ApplyLyricRowsStyle(int activeIndex, int count, int previous = -1)
    {
        LyricScroll.Center(LyricsList, _animate && previous >= 0 && Math.Abs(previous - activeIndex) == 1);
        if (LyricsList.ItemsPanelRoot is not Panel panel) return;
        foreach (var child in panel.Children)
        {
            if (child is not ListViewItem container) continue;
            var index = LyricsList.IndexFromContainer(container);
            if (index >= 0 && index < count) StyleLyric(container, index, activeIndex, previous);
        }
    }

    private void StyleLyric(SelectorItem container, int index, int activeIndex, int previous)
    {
        var isPure = _viewMode == "pure";
        var baseSize = isPure ? _lyricFontSize + 4 : _lyricFontSize;
        if (container.ContentTemplateRoot is not Border { Child: StackPanel stack } card ||
            stack.Children[0] is not TextBlock main) return;
        var style = _services.LyricsStyle;
        var isAir = style == "air";
        var distance = Math.Abs(index - activeIndex);
        var active = distance == 0;
        var center = style != "left";
        var palette = _services.ThemeManager.CurrentPalette;
        stack.Opacity = distance switch { 0 => 1, 1 => isAir ? 0.56 : 0.72, 2 => 0.42, _ => 0.24 };
        stack.HorizontalAlignment = HorizontalAlignment.Stretch;
        container.HorizontalContentAlignment = HorizontalAlignment.Stretch;
        card.Background = null;
        card.Padding = new Thickness(0, style == "stage" ? 14 : isAir ? 10 : 12, 0, style == "stage" ? 14 : isAir ? 10 : 12);
        card.Projection = null;
        var translation = (TextBlock)stack.Children[1];
        main.FontFamily = (FontFamily)Application.Current.Resources["TfSansFont"];
        main.FontSize = baseSize + (style == "stage" ? 12 : isAir ? 2 : 5);
        main.FontWeight = isAir ? Microsoft.UI.Text.FontWeights.Normal :
            style == "stage" ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.SemiBold;
        var scale = active ? 1 : (baseSize - (style == "stage" ? 4 : 1)) / main.FontSize;
        main.RenderTransformOrigin = new global::Windows.Foundation.Point(center ? 0.5 : 0, 0.5);
        if (main.RenderTransform is not ScaleTransform zoom || zoom.ScaleX != scale)
            main.RenderTransform = new ScaleTransform { ScaleX = scale, ScaleY = scale };
        main.TextAlignment = translation.TextAlignment = center ? TextAlignment.Center : TextAlignment.Left;
        _lyricInkBrush.Color = palette.Ink;
        _lyricInk2Brush.Color = palette.Ink2;
        main.Foreground = active && _lastLyricIdx >= 0 ? _lyricInk2Brush : _lyricInkBrush;
        main.CharacterSpacing = style == "stage" ? 26 : isAir ? 8 : 0;
        translation.Visibility = _showLyricTranslation && !string.IsNullOrWhiteSpace(translation.Text)
            ? Visibility.Visible : Visibility.Collapsed;
        translation.FontSize = Math.Max(13, baseSize - 7);
        main.TextHighlighters.Clear();
        if (!active || _lastLyricIdx < 0) return;
        if (_sungLine != main) _sungLine?.TextHighlighters.Clear();
        _sungLine = main;
        _textBoundaries = System.Globalization.StringInfo.ParseCombiningCharacters(main.Text);
        _sung.Ranges.Clear();
        main.TextHighlighters.Add(_sung);
        UpdateLyricSweep();
    }

    private void UpdateLyricSweep()
    {
        var store = _services.PlaybackStore;
        if (_lastLyricIdx < 0 || _sungLine is null || _sungLine.TextHighlighters.Count == 0) return;
        var text = _sungLine.Text;
        var length = StageStyles.HighlightLength(_textBoundaries, text.Length, store.ActiveLyricLineProgress);
        if ((_sung.Ranges.Count == 0 ? 0 : _sung.Ranges[0].Length) == length) return;
        _sung.Ranges.Clear();
        if (length > 0) _sung.Ranges.Add(new TextRange { StartIndex = 0, Length = length });
    }

    private async Task LoadCommentsAsync(TrackItem track)
    {
        var version = ++_commentsLoadVersion;
        _commentsCts?.Cancel();
        _commentsCts?.Dispose();
        var cts = new CancellationTokenSource();
        _commentsCts = cts;

        ClearAllBubbles();
        _comments.Clear();
        CommentsBadgeText.Visibility = Visibility.Collapsed;

        CommentPage page;
        try
        {
            page = await _services.ActiveRepository.GetCommentsAsync(
                track.Id, track.Title, track.ArtistName, "hot", 0, cts.Token);
        }
        catch (OperationCanceledException)
        {
            return;
        }
        catch
        {
            return;
        }

        if (version != _commentsLoadVersion || !IsLoaded || !string.Equals(_lastTrackId, track.Id, StringComparison.Ordinal))
        {
            return;
        }

        // 对齐 Web Comments.tsx：短热评优先浮起，长热评靠后
        var shorts = page.Items.Where(c => c.Content.Length <= 100);
        var longs = page.Items.Where(c => c.Content.Length > 100);
        _comments.AddRange(shorts);
        _comments.AddRange(longs);

        _bubbleNextIdx = 0;
        _bubbleMadeCount = 0;
        _bubbleSpawnCooldown = 0.25;

        if (_comments.Count > 0)
        {
            CommentsBadgeText.Text = _comments.Count.ToString();
            CommentsBadgeText.Visibility = Visibility.Visible;
        }
        else
        {
            CommentsBadgeText.Visibility = Visibility.Collapsed;
        }
    }

    private static string FormatLikes(int n)
    {
        if (n >= 100_000_000) return $"{n / 100_000_000.0:0.#}亿";
        if (n >= 10_000) return n >= 100_000 ? $"{Math.Round(n / 10_000.0):0}万" : $"{n / 10_000.0:0.#}万";
        return n.ToString("N0");
    }

    private void ClearAllBubbles()
    {
        _activeBubbles.Clear();
        BubblesCanvas.Children.Clear();
    }

    private void TickFloatingBubbles(double dt)
    {
        if (!_bubblesEnabled || _comments.Count == 0 || BubblesCanvas.ActualWidth < 120 || BubblesCanvas.ActualHeight < 120)
        {
            return;
        }

        var hasLit = _activeBubbles.Any(b => b.IsLit);
        var paused = !_services.PlaybackStore.IsPlaying || _bubblesHovered || hasLit;
        if (paused) return;

        _bubbleSpawnCooldown -= dt;
        if (_bubbleSpawnCooldown <= 0 && _activeBubbles.Count < 2)
        {
            SpawnNextBubble();
            _bubbleSpawnCooldown = 3.6;
        }

        var w = BubblesCanvas.ActualWidth;
        var h = BubblesCanvas.ActualHeight;

        for (var i = _activeBubbles.Count - 1; i >= 0; i--)
        {
            var b = _activeBubbles[i];
            b.Progress += dt / b.LifeSeconds;
            if (b.Progress >= 1.0)
            {
                BubblesCanvas.Children.Remove(b.Element);
                _activeBubbles.RemoveAt(i);
                continue;
            }

            // 1:1 Web bub-rise 透明度与缓慢上浮轨迹
            var p = b.Progress;
            double opacity;
            if (p < 0.10) opacity = p / 0.10;
            else if (p < 0.72) opacity = 0.94;
            else opacity = Math.Max(0, 0.94 * (1.0 - (p - 0.72) / 0.28));

            var y = h * (0.94 - p * 0.78);
            var wobble = Math.Sin(p * Math.PI * 3.0 + b.Phase) * 4.0;
            var left = Math.Clamp(w * b.XRatio + wobble, 6, Math.Max(6, w - 280));

            b.Element.Opacity = opacity;
            Canvas.SetLeft(b.Element, left);
            Canvas.SetTop(b.Element, y);
        }
    }

    private void SpawnNextBubble()
    {
        if (_comments.Count == 0) return;
        var comment = _comments[_bubbleNextIdx % _comments.Count];
        _bubbleNextIdx++;
        var made = _bubbleMadeCount++;

        var p = _services.ThemeManager.CurrentPalette;
        var bodyTb = new TextBlock
        {
            Text = comment.Content,
            FontSize = 13.5,
            LineHeight = 20,
            TextWrapping = TextWrapping.Wrap,
            MaxLines = 3,
            Foreground = new SolidColorBrush(p.Ink)
        };

        var footer = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        footer.Children.Add(new TextBlock
        {
            Text = string.IsNullOrWhiteSpace(comment.AuthorName) ? "网易云用户" : comment.AuthorName,
            FontSize = 11.5,
            FontWeight = Microsoft.UI.Text.FontWeights.Medium,
            Foreground = new SolidColorBrush(p.Ink2),
            MaxWidth = 150,
            TextTrimming = TextTrimming.CharacterEllipsis
        });
        if (comment.Likes > 0)
        {
            footer.Children.Add(new TextBlock
            {
                Text = $"♥ {FormatLikes(comment.Likes)}",
                FontSize = 11,
                Foreground = new SolidColorBrush(p.Heart)
            });
        }

        var allBtn = new Button
        {
            Content = $"全部热评 {_comments.Count}",
            FontSize = 12,
            Padding = new Thickness(12, 4, 12, 4),
            CornerRadius = new CornerRadius(12),
            BorderThickness = new Thickness(0),
            Background = new SolidColorBrush(p.Stone),
            Foreground = new SolidColorBrush(p.Bg),
            Visibility = Visibility.Collapsed,
            Margin = new Thickness(0, 4, 0, 0)
        };

        var stack = new StackPanel { Spacing = 5 };
        stack.Children.Add(bodyTb);
        stack.Children.Add(footer);
        stack.Children.Add(allBtn);

        var card = new Border
        {
            MaxWidth = 276,
            Padding = new Thickness(13, 9, 13, 8),
            CornerRadius = new CornerRadius(18, 18, 18, 6),
            BorderThickness = new Thickness(1),
            Child = stack,
            Opacity = 0
        };

        var vm = new FloatingBubble
        {
            Comment = comment,
            Element = card,
            BodyText = bodyTb,
            FooterRow = footer,
            AllBtn = allBtn,
            XRatio = BubbleSpots[made % BubbleSpots.Length],
            Progress = 0,
            LifeSeconds = Math.Clamp(9.0 + comment.Content.Length / 16.0, 9.5, 14.5),
            Phase = made * 1.3
        };

        StyleBubble(vm);

        card.Tapped += (_, e) =>
        {
            e.Handled = true;
            ToggleBubbleLit(vm);
        };
        allBtn.Click += (_, _) =>
        {
            UnlitAllBubbles();
            OpenCommentsDrawer(comment.Id);
        };

        Canvas.SetLeft(card, BubblesCanvas.ActualWidth * vm.XRatio);
        Canvas.SetTop(card, BubblesCanvas.ActualHeight * 0.94);
        BubblesCanvas.Children.Add(card);
        _activeBubbles.Add(vm);
    }

    private void ToggleBubbleLit(FloatingBubble target)
    {
        var nextLit = !target.IsLit;
        foreach (var b in _activeBubbles)
        {
            b.IsLit = nextLit && ReferenceEquals(b, target);
            b.BodyText.MaxLines = b.IsLit ? 0 : 3;
            b.Element.MaxWidth = b.IsLit ? 340 : 276;
            b.AllBtn.Visibility = b.IsLit ? Visibility.Visible : Visibility.Collapsed;
            Canvas.SetZIndex(b.Element, b.IsLit ? 10 : 1);
            StyleBubble(b);
            if (nextLit)
            {
                b.Element.Opacity = b.IsLit ? 1.0 : 0.25;
            }
        }
    }

    private void UnlitAllBubbles()
    {
        foreach (var b in _activeBubbles)
        {
            b.IsLit = false;
            b.BodyText.MaxLines = 3;
            b.Element.MaxWidth = 276;
            b.AllBtn.Visibility = Visibility.Collapsed;
            Canvas.SetZIndex(b.Element, 1);
            StyleBubble(b);
        }
    }

    private void RestyleActiveBubbles()
    {
        foreach (var b in _activeBubbles) StyleBubble(b);
    }

    private void StyleBubble(FloatingBubble b)
    {
        var p = _services.ThemeManager.CurrentPalette;
        if (b.IsLit)
        {
            b.Element.Background = new SolidColorBrush(p.Elevated);
            b.Element.BorderBrush = new SolidColorBrush(p.Stone);
        }
        else
        {
            var bg = p.IsDark
                ? Color.FromArgb(172, 20, 26, 30)
                : Color.FromArgb(196, 255, 255, 255);
            b.Element.Background = new SolidColorBrush(bg);
            b.Element.BorderBrush = new SolidColorBrush(p.Line);
        }
        b.BodyText.Foreground = new SolidColorBrush(p.Ink);
    }

    private void OpenCommentsDrawer(string? highlightCommentId = null)
    {
        var track = _services.PlaybackStore.CurrentTrack;
        if (track is not null && _services.MainWindow is not null)
        {
            _ = _services.MainWindow.OpenCommentsDrawerAsync(track, highlightCommentId);
        }
    }

    private void OnBubblesPointerEntered(object sender, PointerRoutedEventArgs e) => _bubblesHovered = true;
    private void OnBubblesPointerExited(object sender, PointerRoutedEventArgs e) => _bubblesHovered = false;
    private void OnBubblesBackgroundTapped(object sender, TappedRoutedEventArgs e) => UnlitAllBubbles();

    private void OnModeSplitClick(object sender, RoutedEventArgs e) => SelectViewMode("split");
    private void OnModePureLyricsClick(object sender, RoutedEventArgs e) => SelectViewMode("pure");
    private void OnOpenCommentsDrawerClick(object sender, RoutedEventArgs e) => OpenCommentsDrawer();

    private void OnToggleBubblesClick(object sender, RoutedEventArgs e)
    {
        if (!_animate)
        {
            OpenCommentsDrawer();
            return;
        }
        _bubblesEnabled = !_bubblesEnabled;
        if (!_bubblesEnabled) ClearAllBubbles();
        UpdateModeTabsVisual();
        _services.MainWindow?.ShowToast(_bubblesEnabled ? "水面热评气泡已开启" : "水面热评气泡已关闭");
    }

    private void OnToggleLyricTranslationClick(object sender, RoutedEventArgs e)
    {
        _showLyricTranslation = !_showLyricTranslation;
        if (_services.PlaybackStore.CurrentLyrics is { Lines.Count: > 0 } doc)
        {
            ApplyLyricRowsStyle(Math.Max(0, _lastLyricIdx), doc.Lines.Count);
        }
    }

    private void OnDecreaseLyricFontClick(object sender, RoutedEventArgs e)
    {
        _lyricFontSize = Math.Max(18, _lyricFontSize - 2);
        if (_services.PlaybackStore.CurrentLyrics is { Lines.Count: > 0 } doc)
        {
            ApplyLyricRowsStyle(Math.Max(0, _lastLyricIdx), doc.Lines.Count);
        }
    }

    private void OnIncreaseLyricFontClick(object sender, RoutedEventArgs e)
    {
        _lyricFontSize = Math.Min(32, _lyricFontSize + 2);
        if (_services.PlaybackStore.CurrentLyrics is { Lines.Count: > 0 } doc)
        {
            ApplyLyricRowsStyle(Math.Max(0, _lastLyricIdx), doc.Lines.Count);
        }
    }

    private void OnOpenEqualizerClick(object sender, RoutedEventArgs e) => _services.MainWindow?.OpenEqualizerPanel();
    private void OnOpenQueueDrawerClick(object sender, RoutedEventArgs e) => _services.MainWindow?.ToggleQueueDrawer();

    private readonly List<Action<TrackFerryPalette>> _stagePainters = [];

    private void SizeStagePanel()
    {
        var top = StageLayout.Padding.Top + 46;
        StageSurface.Margin = new Thickness(12, top, 20, 12);
        StageSurface.Width = Math.Clamp(ActualWidth - 32, 0, 384);
        StageSurface.MaxHeight = Math.Max(0, ActualHeight - top - 12);
    }

    private void OnStageDismiss(object sender, TappedRoutedEventArgs args) => CloseStagePanel();
    private void OnCloseStagePanelClick(object sender, RoutedEventArgs args) => CloseStagePanel();

    internal bool CloseStagePanel()
    {
        if (StageOptions.Visibility != Visibility.Visible) return false;
        StageOptions.Visibility = Visibility.Collapsed;
        if (IsLoaded && !_hostPaused) StagePanelButton.Focus(FocusState.Programmatic);
        return true;
    }

    private void OnMotionSwitchToggled(object sender, RoutedEventArgs args)
    {
        if (IsLoaded && MotionSwitch.IsEnabled && _ui.AnimationsEnabled)
            _services.SetWaterStageEnabled(MotionSwitch.IsOn);
    }

    private void OnOpenStagePanelClick(object sender, RoutedEventArgs args)
    {
        if (CloseStagePanel()) return;
        SizeStagePanel();
        if (StageChoices.Children.Count == 0)
        {
            AddStageGroup("背景", StageStyles.Scenes, 3, () => _services.StageScene, value => _services.StageScene = value);
            AddStageGroup("封面", StageStyles.Covers, 3, () => _services.StageCoverStyle, value =>
            {
                _services.StageCoverStyle = value;
                if (_viewMode == "pure") SelectViewMode("split");
            });
            AddStageGroup("歌词", StageStyles.Lyrics, 4, () => _services.LyricsStyle, value => _services.LyricsStyle = value);
            AddStageGroup("音波", StageStyles.Waves, 3, () => _services.StageWaveStyle, value => _services.StageWaveStyle = value);
        }
        StageOptions.Visibility = Visibility.Visible;
        RefreshStagePanel();
        CloseStageOptions.Focus(FocusState.Programmatic);
    }

    private void RefreshStagePanel()
    {
        if (StageOptions.Visibility != Visibility.Visible) return;
        MotionSwitch.IsEnabled = _ui.AnimationsEnabled;
        MotionSwitch.IsOn = _animate;
        foreach (var paint in _stagePainters) paint(_services.ThemeManager.CurrentPalette);
    }

    private void AddStageGroup(string label, (string Id, string Label)[] options, int columns, Func<string> selected, Action<string> choose)
    {
        var group = new StackPanel { Spacing = 6 };
        var heading = new TextBlock { Text = label, FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold };
        _stagePainters.Add(palette => heading.Foreground = new SolidColorBrush(palette.Ink2));
        group.Children.Add(heading);
        var grid = new Grid { ColumnSpacing = 4, RowSpacing = 4 };
        for (var column = 0; column < columns; column++)
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        for (var row = 0; row < (options.Length + columns - 1) / columns; row++)
            grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        for (var index = 0; index < options.Length; index++)
        {
            var (id, text) = options[index];
            var content = new StackPanel { Spacing = 5, HorizontalAlignment = HorizontalAlignment.Stretch };
            var preview = new Border { Height = 32, CornerRadius = new CornerRadius(8) };
            if (options == StageStyles.Scenes && id == "lake")
            {
                // 独立可见 Image 立即解码暮湖缩略图，避免复用 Collapsed 状态 Landscape.Source 导致不点就不显示
                preview.Child = new Image
                {
                    Source = BrandAssets.Load("brand/lakeside.jpg"),
                    Stretch = Stretch.UniformToFill
                };
            }
            if (options == StageStyles.Scenes) content.Children.Add(preview);
            if (options == StageStyles.Covers) content.Children.Add(CoverPreview(id));
            if (options == StageStyles.Waves) content.Children.Add(WavePreview(id));
            var caption = new TextBlock { Text = text, FontSize = 13, TextAlignment = TextAlignment.Center, TextWrapping = TextWrapping.Wrap };
            content.Children.Add(caption);
            var button = new Button
            {
                Content = content, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch,
                MinWidth = 0, MinHeight = 36, Padding = new Thickness(5, 6, 5, 6), CornerRadius = new CornerRadius(11),
                BorderThickness = new Thickness(0)
            };
            button.Click += (_, _) => choose(id);
            _stagePainters.Add(palette =>
            {
                var active = selected() == id;
                var tint = Mix(_accent ?? palette.Stone, palette.Stone, 0.52);
                button.Background = new SolidColorBrush(active ? tint with { A = (byte)(palette.IsDark ? 72 : 48) } :
                    palette.Ink with { A = (byte)(palette.IsDark ? 13 : 9) });
                caption.Foreground = new SolidColorBrush(active ? palette.Ink : palette.Ink2);
                caption.FontWeight = active ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal;
                caption.Text = active ? $"✓ {text}" : text;
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(button, $"{label}，{text}{(active ? "，已选中" : "")}");
                if (options == StageStyles.Scenes)
                {
                    if (id == "lake")
                    {
                        preview.Background = new SolidColorBrush(palette.WaterTop);
                    }
                    else if (id == "aurora")
                    {
                        var auroraWash = new LinearGradientBrush { StartPoint = new(0, 0), EndPoint = new(1, 1) };
                        auroraWash.GradientStops.Add(new GradientStop { Offset = 0.0, Color = _dominant ?? palette.Teal });
                        auroraWash.GradientStops.Add(new GradientStop { Offset = 0.48, Color = _accent ?? palette.Stone });
                        auroraWash.GradientStops.Add(new GradientStop { Offset = 0.78, Color = palette.StoneHi });
                        auroraWash.GradientStops.Add(new GradientStop { Offset = 1.0, Color = palette.Teal });
                        preview.Background = auroraWash;
                    }
                    else
                    {
                        preview.Background = new SolidColorBrush(palette.Bg);
                    }
                }
            });
            Grid.SetRow(button, index / columns);
            Grid.SetColumn(button, index % columns);
            grid.Children.Add(button);
        }
        group.Children.Add(grid);
        StageChoices.Children.Add(group);
    }

    /// <summary>纯矢量封面样式预设图示：零网络/解码延迟，高 DPI 锐利，直观区分 6 种封面形态。</summary>
    private FrameworkElement CoverPreview(string id)
    {
        var host = new Grid { Width = 32, Height = 32, HorizontalAlignment = HorizontalAlignment.Center };
        if (id == "vinyl")
        {
            var disc = new Border { Width = 32, Height = 32, CornerRadius = new CornerRadius(16), Background = new SolidColorBrush(Color.FromArgb(255, 22, 24, 28)) };
            var groove = new Border { Width = 24, Height = 24, CornerRadius = new CornerRadius(12), BorderThickness = new Thickness(1) };
            var label = new Border { Width = 12, Height = 12, CornerRadius = new CornerRadius(6) };
            var spindle = new Border { Width = 4, Height = 4, CornerRadius = new CornerRadius(2), Background = new SolidColorBrush(Color.FromArgb(255, 22, 24, 28)) };
            host.Children.Add(disc);
            host.Children.Add(groove);
            host.Children.Add(label);
            host.Children.Add(spindle);
            _stagePainters.Add(p =>
            {
                groove.BorderBrush = new SolidColorBrush(Color.FromArgb(46, 255, 255, 255));
                label.Background = new SolidColorBrush(Mix(_accent ?? p.Stone, p.Stone, 0.45));
            });
            return host;
        }
        if (id == "pulse")
        {
            var outer = new Border { Width = 32, Height = 32, CornerRadius = new CornerRadius(16) };
            var mid = new Border { Width = 24, Height = 24, CornerRadius = new CornerRadius(12) };
            var core = new Border { Width = 16, Height = 16, CornerRadius = new CornerRadius(8) };
            host.Children.Add(outer);
            host.Children.Add(mid);
            host.Children.Add(core);
            _stagePainters.Add(p =>
            {
                var c = Mix(_accent ?? p.Stone, p.Teal, 0.4);
                outer.Background = new SolidColorBrush(c with { A = (byte)(p.IsDark ? 42 : 34) });
                mid.Background = new SolidColorBrush(c with { A = (byte)(p.IsDark ? 92 : 76) });
                core.Background = new SolidColorBrush(c);
            });
            return host;
        }
        if (id == "ripple")
        {
            var r1 = new Border { Width = 32, Height = 32, CornerRadius = new CornerRadius(16), BorderThickness = new Thickness(1.2) };
            var r2 = new Border { Width = 24, Height = 24, CornerRadius = new CornerRadius(12), BorderThickness = new Thickness(1.2) };
            var core = new Border { Width = 14, Height = 14, CornerRadius = new CornerRadius(7) };
            host.Children.Add(r1);
            host.Children.Add(r2);
            host.Children.Add(core);
            _stagePainters.Add(p =>
            {
                var c = Mix(_dominant ?? p.Teal, p.Teal, 0.5);
                r1.BorderBrush = new SolidColorBrush(c with { A = (byte)(p.IsDark ? 72 : 68) });
                r2.BorderBrush = new SolidColorBrush(c with { A = (byte)(p.IsDark ? 140 : 128) });
                core.Background = new SolidColorBrush(c);
            });
            return host;
        }
        if (id == "print")
        {
            var frame = new Border { Width = 28, Height = 32, CornerRadius = new CornerRadius(4), Padding = new Thickness(3, 3, 3, 8) };
            var art = new Border { CornerRadius = new CornerRadius(2) };
            frame.Child = art;
            host.Children.Add(frame);
            _stagePainters.Add(p =>
            {
                frame.Background = new SolidColorBrush(p.IsDark ? Color.FromArgb(242, 246, 244, 240) : Microsoft.UI.Colors.White);
                frame.BorderBrush = new SolidColorBrush(p.Line);
                frame.BorderThickness = new Thickness(1);
                var g = new LinearGradientBrush { StartPoint = new(0, 0), EndPoint = new(1, 1) };
                g.GradientStops.Add(new GradientStop { Offset = 0, Color = Mix(_dominant ?? p.Teal, p.Teal, 0.5) });
                g.GradientStops.Add(new GradientStop { Offset = 1, Color = Mix(_accent ?? p.Stone, p.Stone, 0.5) });
                art.Background = g;
            });
            return host;
        }
        if (id == "glass")
        {
            var crystalTile = new Border { Width = 30, Height = 30, CornerRadius = new CornerRadius(8), BorderThickness = new Thickness(1.2) };
            var inner = new Grid();
            var sheen = new Border { Height = 14, VerticalAlignment = VerticalAlignment.Top, CornerRadius = new CornerRadius(7, 7, 14, 14), Margin = new Thickness(1) };
            inner.Children.Add(sheen);
            crystalTile.Child = inner;
            host.Children.Add(crystalTile);
            _stagePainters.Add(p =>
            {
                var bg = new LinearGradientBrush { StartPoint = new(0, 0), EndPoint = new(1, 1) };
                bg.GradientStops.Add(new GradientStop { Offset = 0, Color = Mix(_dominant ?? p.Teal, p.Teal, 0.45) });
                bg.GradientStops.Add(new GradientStop { Offset = 1, Color = Mix(_accent ?? p.Stone, p.Stone, 0.45) });
                crystalTile.Background = bg;
                crystalTile.BorderBrush = new SolidColorBrush(Color.FromArgb(215, 255, 255, 255));
                var dome = new LinearGradientBrush { StartPoint = new(0.2, 0), EndPoint = new(0.6, 1) };
                dome.GradientStops.Add(new GradientStop { Offset = 0, Color = Color.FromArgb(165, 255, 255, 255) });
                dome.GradientStops.Add(new GradientStop { Offset = 1, Color = Color.FromArgb(12, 255, 255, 255) });
                sheen.Background = dome;
            });
            return host;
        }

        // 默认「原封面」：简洁圆角双色渐变方块 + 左上极微高光点
        var tile = new Border { Width = 30, Height = 30, CornerRadius = new CornerRadius(7) };
        var dot = new Border { Width = 6, Height = 6, CornerRadius = new CornerRadius(3), HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(0, 0, 4, 4) };
        tile.Child = dot;
        host.Children.Add(tile);
        _stagePainters.Add(p =>
        {
            var g = new LinearGradientBrush { StartPoint = new(0, 0), EndPoint = new(1, 1) };
            g.GradientStops.Add(new GradientStop { Offset = 0, Color = Mix(_dominant ?? p.Teal, p.Teal, 0.5) });
            g.GradientStops.Add(new GradientStop { Offset = 1, Color = Mix(_accent ?? p.Stone, p.Stone, 0.5) });
            tile.Background = g;
            dot.Background = new SolidColorBrush(Color.FromArgb(148, 255, 255, 255));
        });
        return host;
    }

    private FrameworkElement WavePreview(string id)
    {
        var bars = new StackPanel { Height = 16, Orientation = Orientation.Horizontal, Spacing = 2, HorizontalAlignment = HorizontalAlignment.Center };
        var brush = new SolidColorBrush();
        _stagePainters.Add(palette => brush.Color = Mix(_accent ?? palette.Stone, palette.Ink, 0.48));
        for (var column = 0; column < 11; column++)
        {
            var height = Math.Round(3 + 11 * Math.Abs(Math.Sin(column * 0.59 + 0.45)));
            var band = new StackPanel { VerticalAlignment = id is "bars" or "blocks" ? VerticalAlignment.Bottom : VerticalAlignment.Center, Spacing = 1 };
            if (id is "dots" or "blocks")
            {
                for (var row = 0; row < height / 4; row++)
                    band.Children.Add(new Border { Width = 3, Height = 3, Background = brush, CornerRadius = new CornerRadius(id == "dots" ? 2 : 0) });
            }
            else
            {
                band.Children.Add(new Border { Width = 3, Height = id is "off" or "flow" ? 2 : height, Background = brush,
                    CornerRadius = new CornerRadius(2), Margin = new Thickness(0, id == "flow" ? 12 * Math.Sin(column * 0.67) : 0, 0, 0) });
            }
            bars.Children.Add(band);
        }
        return bars;
    }

    public void SetFullScreen(bool active, bool secondary = false)
    {
        StageLayout.Padding = new Thickness(36, active ? 22 : 40, 36, 18);
        SizeStagePanel();
        ToolTipService.SetToolTip(FullScreenButton, active ? "退出全屏 (Esc)" : "全屏播放");
        if (!secondary) return;
        StageHeader.Visibility = StageFooter.Visibility = BubblesCanvas.Visibility = Visibility.Collapsed;
        SelectViewMode("pure");
    }

    private void OnFullScreenClick(object sender, RoutedEventArgs e)
    {
        if (_services.MainWindow is not { } window) return;
        if (window.IsStageFullScreen || Microsoft.UI.Windowing.DisplayArea.FindAll().Count <= 1)
        {
            window.ToggleImmersiveFullScreen();
            return;
        }
        var menu = new MenuFlyout();
        var current = new MenuFlyoutItem { Text = "当前显示器全屏" };
        var all = new MenuFlyoutItem { Text = "所有显示器全屏" };
        current.Click += (_, _) => window.ToggleImmersiveFullScreen();
        all.Click += (_, _) => window.ToggleImmersiveFullScreen(true);
        menu.Items.Add(current);
        menu.Items.Add(all);
        menu.ShowAt(FullScreenButton);
    }

    /// <summary>按封面显示方式摆封面：封面模式是圆角方形，其余是圆形；唱片模式封面缩成中间的标签。</summary>
    private void ApplyVisualStyles()
    {
        var cover = _services.StageCoverStyle;
        StageWave.WaveStyle = _services.StageWaveStyle;
        StageWave.Visibility = !_animate || StageWave.WaveStyle == "off" ? Visibility.Collapsed : Visibility.Visible;
        CoverBackView.CoverStyle = cover;
        CoverFrontView.CoverStyle = cover;

        var pal = _services.ThemeManager.CurrentPalette;
        var size = cover switch { "vinyl" => 206.0, "pulse" => 270.0, "ripple" => 264.0, "print" => 304.0, _ => 320.0 };
        AlbumArtBorder.Width = size;
        AlbumArtBorder.Height = size;
        AlbumArtBorder.Scale = System.Numerics.Vector3.One;
        AlbumArtBorder.CornerRadius = new CornerRadius(cover is "vinyl" or "pulse" or "ripple" ? size / 2 : cover == "print" ? 5 : cover == "glass" ? 26 : 24);
        AlbumArtBorder.BorderThickness = new Thickness(cover is "cover" or "print" ? 1 : 0);
        AlbumArtBorder.BorderBrush = new SolidColorBrush(pal.IsDark
            ? Color.FromArgb(42, 255, 255, 255)
            : Color.FromArgb(24, pal.Ink.R, pal.Ink.G, pal.Ink.B));
        AlbumArtBorder.Background = cover switch
        {
            "print" => new SolidColorBrush(pal.IsDark ? Color.FromArgb(255, 236, 231, 222) : Color.FromArgb(255, 253, 250, 244)),
            _ => (Brush)Application.Current.Resources["TfElevatedBrush"]
        };
        AlbumArtBorder.Padding = cover switch
        {
            "print" => new Thickness(12, 12, 12, 38),
            _ => new Thickness(0)
        };
        AlbumArtBorder.CenterPoint = new System.Numerics.Vector3((float)size / 2, (float)size / 2, 0);
        CoverBackView.CoverRadius = size / 2;
        CoverFrontView.CoverRadius = size / 2;
        _spectrum.SpinRate = cover == "vinyl" ? 28 : 0;
        AlbumArtBorder.Rotation = cover == "print" ? -4 : 0;
        StageWave.Redraw();
        CoverBackView.Redraw();
        CoverFrontView.Redraw();
    }

    private void TickSpectra(double elapsed)
    {
        var isPlaying = _services.PlaybackStore.IsPlaying;
        _spectrum.Update(isPlaying, _readSpectrum, elapsed);

        if (StageWave.Visibility == Visibility.Visible) StageWave.Redraw();
        if (_viewMode == "split")
        {
            var cover = _services.StageCoverStyle;
            if (cover == "vinyl") AlbumArtBorder.Rotation = (float)_spectrum.SpinDegrees;
            var bump = cover is "pulse" or "ripple" ? 1 + _spectrum.Beat * 0.012f : 1f;
            if (AlbumArtBorder.Scale.X != bump) AlbumArtBorder.Scale = new System.Numerics.Vector3(bump, bump, 1);
            CoverBackView.Redraw();
            if (CoverFrontView.Moving) CoverFrontView.Redraw();
        }
    }

    private void OnCollapseClick(object sender, RoutedEventArgs e) => CollapseRequested?.Invoke(this, EventArgs.Empty);
    private void OnDesktopLyricsClick(object sender, RoutedEventArgs e) => _services.ToggleDesktopLyrics();

    // 动作 1（Web SpeakerChip）：仅切换查看/遥控哪台设备，绝对不推送覆写目标设备当前播放！
    private async void OnOpenLookAtMenuClick(object sender, RoutedEventArgs e)
    {
        var flyout = new MenuFlyout();
        flyout.Items.Add(new MenuFlyoutItem { Text = "看哪台设备（仅切换视角，不推歌）", IsEnabled = false });
        flyout.Items.Add(new MenuFlyoutSeparator());

        var targets = await _services.ActiveRepository.GetOutputTargetsAsync();
        foreach (var target in targets)
        {
            var t = target;
            var isCurrent = t.Id == _services.PlaybackStore.ActiveOutputTarget.Id;
            var item = new MenuFlyoutItem { Text = isCurrent ? $"✓ {t.Name}" : t.Name };
            item.Click += async (_, _) =>
            {
                await _services.PlaybackStore.SelectOutputTargetAsync(t);
                _services.MainWindow?.ShowToast($"已切换到查看：{t.Name}（未推歌）");
            };
            flyout.Items.Add(item);
        }
        flyout.ShowAt(ImmersiveLookAtBtn);
    }

    // 动作 2（Web SwitchOutput）：明确把当前歌曲接力推到目标设备继续播放
    private async void OnOpenHandoffMenuClick(object sender, RoutedEventArgs e)
    {
        var curTrack = _services.PlaybackStore.CurrentTrack;
        if (curTrack is null) return;

        var flyout = new MenuFlyout();
        flyout.Items.Add(new MenuFlyoutItem { Text = $"切换输出：把《{curTrack.Title}》推到…", IsEnabled = false });
        flyout.Items.Add(new MenuFlyoutSeparator());

        var targets = await _services.ActiveRepository.GetOutputTargetsAsync();
        foreach (var target in targets)
        {
            var t = target;
            if (t.Id == _services.PlaybackStore.ActiveOutputTarget.Id) continue;
            var item = new MenuFlyoutItem { Text = $"推到 {t.Name}" };
            item.Click += async (_, _) =>
            {
                var ok = await _services.PlaybackStore.HandoffCurrentToTargetAsync(t);
                _services.MainWindow?.ShowToast(ok ? $"已接力推送至 {t.Name}" : $"推送至 {t.Name} 失败");
            };
            flyout.Items.Add(item);
        }
        flyout.ShowAt(ImmersiveHandoffBtn);
    }

    private async void OnLyricOffsetMinusClick(object sender, RoutedEventArgs e)
    {
        await _services.PlaybackStore.AdjustLyricOffsetAsync(-500);
        var ms = _services.PlaybackStore.CurrentLyrics?.OffsetMs ?? 0;
        _services.MainWindow?.ShowToast($"歌词偏移：{ms / 1000.0:+0.0;-0.0;0.0} 秒");
    }

    private async void OnLyricOffsetPlusClick(object sender, RoutedEventArgs e)
    {
        await _services.PlaybackStore.AdjustLyricOffsetAsync(500);
        var ms = _services.PlaybackStore.CurrentLyrics?.OffsetMs ?? 0;
        _services.MainWindow?.ShowToast($"歌词偏移：{ms / 1000.0:+0.0;-0.0;0.0} 秒");
    }

    private async void OnPlayPauseClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.TogglePlayPauseAsync();
    private async void OnPrevClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.PreviousAsync();
    private async void OnNextClick(object sender, RoutedEventArgs e) => await _services.PlaybackStore.NextAsync();
    private async void OnFavoriteClick(object sender, RoutedEventArgs e)
    {
        if (_services.MainWindow is { } main) await main.ToggleFavoriteWithToastAsync();
        else await _services.PlaybackStore.ToggleCurrentFavoriteAsync();
    }

    private void OnCycleModeClick(object sender, RoutedEventArgs e)
    {
        _services.PlaybackStore.CyclePlaybackMode();
        ModeIcon.SetPlaybackMode(_services.PlaybackStore.PlaybackMode);
        var modeTip = _services.PlaybackStore.PlaybackMode switch
        {
            PlaybackMode.Sequential => "顺序播放（播完停止）",
            PlaybackMode.RepeatAll => "列表循环",
            PlaybackMode.Shuffle => "随机播放",
            PlaybackMode.RepeatOne => "单曲循环",
            _ => "列表循环"
        };
        _services.MainWindow?.ShowToast($"播放模式：{modeTip}");
    }

    private void OnStageToggleMuteClick(object sender, RoutedEventArgs e)
    {
        _services.PlaybackStore.ToggleMute();
        StageVolumeIcon.SetActive(_services.PlaybackStore.IsMuted || _services.PlaybackStore.Volume <= 0.001f);
    }

    private void OnVolumeChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        // XAML 里的初始值会在加载前触发一次 ValueChanged，不能当成用户拖动，否则一打开就把音量改成 80
        if (_isSyncingVolume || sender is not FrameworkElement { IsLoaded: true }) return;
        _services.PlaybackStore.SetVolume((float)(e.NewValue / 100.0));
    }

    private async void OnLyricLineClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is LyricLine line)
        {
            await _services.PlaybackStore.CommitSeekAsync(line.StartTime);
        }
    }

    private async void OnImmersiveAddToPlaylistClick(object sender, RoutedEventArgs e)
    {
        var track = _services.PlaybackStore.CurrentTrack;
        if (track is null || _services.MainWindow is null) return;
        await _services.MainWindow.OpenAddToPlaylistSheetAsync(track);
    }

    private async void OnAcquireClick(object sender, RoutedEventArgs e)
    {
        var track = _services.PlaybackStore.CurrentTrack;
        if (track is null) return;
        if (!track.IsOnlineSource)
        {
            _services.MainWindow?.ShowToast($"《{track.Title}》已在本地曲库中，无需重复转存。");
            return;
        }
        var res = await _services.ApiClient.AcquireTrackToLibraryAsync(track.Title, track.ArtistName, track.Id);
        _services.MainWindow?.ShowToast(res.Ok ? $"已提交转存：《{track.Title}》" : $"转存失败：{res.Message}");
    }
}
