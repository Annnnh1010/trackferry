using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Automation.Provider;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Services;
using Windows.Foundation;
using Windows.System;
using Windows.UI;

namespace TrackFerry.Desktop.Controls;

/// <summary>
/// 1:1 复刻 Web 原版经典 .swim 渡口小鱼播放条：
/// - 轨道：青绿 (--teal) → 暖桃 (--peach) 经典双色渐变
/// - 游鱼：品牌原厂 Assets/brand/fish.png（54px 常态，拖动放大至 68px，播放时柔和游动）
/// - 交互：拖动仅更新本地预览不弹回，悬停/拖动显示精准时间气泡
/// - 键盘：左右键 5 秒、翻页键 30 秒、Home/End 到头尾，停手后才真正跳转
/// </summary>
public sealed class FishProgressBar : UserControl
{
    private readonly global::Windows.UI.ViewManagement.UISettings _ui = new();
    private readonly Grid _root;
    private readonly Canvas _trackCanvas;
    private readonly Rectangle _bgTrack;
    private readonly Rectangle _bufferedTrack;
    private readonly Rectangle _playedTrack;
    private readonly Rectangle _shimmer;
    private readonly Image _fishImage;
    private readonly CompositeTransform _fishTransform;
    private readonly Border _hoverTooltip;
    private readonly TextBlock _hoverTimeText;

    private double _positionSeconds;
    private double _bufferedSeconds;
    private double _durationSeconds = 1.0;
    private bool _isCompact;
    private bool _isDock;
    private bool _isDragging;
    private bool _isHovered;
    private double _dragPreviewSeconds;
    private ThemePreset _themePreset = ThemePreset.Night;
    private double _swimPhase;
    private bool _isWaiting;
    private double _shimmerPhase;
    private long _lastUpdate;
    private readonly DispatcherTimer _keySeekTimer = new() { Interval = TimeSpan.FromMilliseconds(260) };
    public bool MotionEnabled { get; set; } = true;

    public event EventHandler<double>? ScrubStarted;
    public event EventHandler<double>? ScrubChanged;
    public event EventHandler<double>? SeekCommitted;
    /// <summary>拖到一半换了歌，这次拖动作废。</summary>
    public event EventHandler? ScrubCanceled;

    private string? _songKey;
    /// <summary>进度条正对着哪首歌。拖动中换了歌就取消拖动，不把旧歌的位置用到新歌上。</summary>
    public string? SongKey
    {
        get => _songKey;
        set
        {
            if (_songKey == value) return;
            _songKey = value;
            if (!_isDragging) return;
            _keySeekTimer.Stop();
            _isDragging = false;
            _hoverTooltip.Visibility = Visibility.Collapsed;
            UpdateTrackTone(DesignTokens.ForPreset(_themePreset));
            RedrawGeometry();
            ScrubCanceled?.Invoke(this, EventArgs.Empty);
        }
    }

    public FishProgressBar()
    {
        Height = 44;
        IsTabStop = true;
        UseSystemFocusVisuals = true;
        AutomationProperties.SetName(this, "播放进度");

        _root = new Grid { Background = new SolidColorBrush(Color.FromArgb(0, 0, 0, 0)) };
        _trackCanvas = new Canvas { VerticalAlignment = VerticalAlignment.Center, Height = 44 };

        _bgTrack = new Rectangle { Height = 4, RadiusX = 2, RadiusY = 2 };
        _bufferedTrack = new Rectangle { Height = 4, RadiusX = 2, RadiusY = 2 };
        _playedTrack = new Rectangle { Height = 4, RadiusX = 2, RadiusY = 2 };
        // 对齐 Web .swim-shimmer：换歌、缓冲时一道光沿轨道扫过
        _shimmer = new Rectangle { Height = 4, RadiusX = 2, RadiusY = 2, Visibility = Visibility.Collapsed, IsHitTestVisible = false };

        _fishTransform = new CompositeTransform { CenterX = 28, CenterY = 20 };
        _fishImage = new Image
        {
            Source = BrandAssets.Load("brand/fish.png"),
            Width = 54,
            Height = 38,
            Stretch = Stretch.Uniform,
            IsHitTestVisible = false,
            RenderTransform = _fishTransform,
        };

        _hoverTimeText = new TextBlock
        {
            FontSize = 11,
            FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
        };
        _hoverTooltip = new Border
        {
            CornerRadius = new CornerRadius(8),
            Padding = new Thickness(8, 3, 8, 3),
            Visibility = Visibility.Collapsed,
            Child = _hoverTimeText,
            IsHitTestVisible = false,
        };

        _trackCanvas.Children.Add(_bgTrack);
        _trackCanvas.Children.Add(_bufferedTrack);
        _trackCanvas.Children.Add(_playedTrack);
        _trackCanvas.Children.Add(_shimmer);
        _trackCanvas.Children.Add(_fishImage);
        _trackCanvas.Children.Add(_hoverTooltip);

        _root.Children.Add(_trackCanvas);
        Content = _root;

        ApplyThemeColors();

        SizeChanged += (_, _) => RedrawGeometry();
        PointerEntered += OnPointerEnteredBar;
        PointerExited += OnPointerExitedBar;
        PointerPressed += OnPointerPressedBar;
        PointerMoved += OnPointerMovedBar;
        PointerReleased += OnPointerReleasedBar;
        PointerCaptureLost += OnPointerCaptureLostBar;
        KeyDown += OnKeyDownBar;
        LostFocus += (_, _) => CommitKeySeek();
        Unloaded += (_, _) => CommitKeySeek();
        _keySeekTimer.Tick += (_, _) => CommitKeySeek();
    }

    private void OnKeyDownBar(object sender, KeyRoutedEventArgs e)
    {
        // 带 Ctrl/Alt 的方向键是上一首、下一首这些快捷键，不拦
        if (_durationSeconds <= 1 || IsDown(VirtualKey.Control) || IsDown(VirtualKey.Menu)) return;
        var from = _isDragging ? _dragPreviewSeconds : _positionSeconds;
        double? to = e.Key switch
        {
            VirtualKey.Left or VirtualKey.Down => from - 5,
            VirtualKey.Right or VirtualKey.Up => from + 5,
            VirtualKey.PageDown => from - 30,
            VirtualKey.PageUp => from + 30,
            VirtualKey.Home => 0,
            VirtualKey.End => _durationSeconds,
            _ => null,
        };
        if (to is not { } target) return;
        e.Handled = true;
        if (_isDragging && !_keySeekTimer.IsEnabled) return; // 鼠标正拖着
        var first = !_isDragging;
        _isDragging = true;
        _dragPreviewSeconds = Math.Clamp(target, 0, _durationSeconds);
        UpdateHoverTooltip(new Point(_dragPreviewSeconds / _durationSeconds * _trackCanvas.ActualWidth, 0), _dragPreviewSeconds);
        RedrawGeometry();
        (first ? ScrubStarted : ScrubChanged)?.Invoke(this, _dragPreviewSeconds);
        // 按住不放会连着来：停手后只跳一次
        _keySeekTimer.Stop();
        _keySeekTimer.Start();
    }

    private static bool IsDown(VirtualKey key) =>
        Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(key).HasFlag(global::Windows.UI.Core.CoreVirtualKeyStates.Down);

    private void CommitKeySeek()
    {
        if (!_keySeekTimer.IsEnabled) return;
        _keySeekTimer.Stop();
        if (_isDragging) FinishDrag();
    }

    protected override AutomationPeer OnCreateAutomationPeer() => new ProgressPeer(this);

    /// <summary>让读屏软件把它当成可调的进度条，单位是秒。</summary>
    private sealed class ProgressPeer(FishProgressBar owner) : FrameworkElementAutomationPeer(owner), IRangeValueProvider
    {
        protected override AutomationControlType GetAutomationControlTypeCore() => AutomationControlType.Slider;
        protected override string GetClassNameCore() => nameof(FishProgressBar);
        protected override object GetPatternCore(PatternInterface patternInterface) =>
            patternInterface == PatternInterface.RangeValue ? this : base.GetPatternCore(patternInterface);

        public bool IsReadOnly => owner._durationSeconds <= 1;
        public double Minimum => 0;
        public double Maximum => owner._durationSeconds;
        public double SmallChange => 5;
        public double LargeChange => 30;
        public double Value => owner._isDragging ? owner._dragPreviewSeconds : owner._positionSeconds;

        public void SetValue(double value)
        {
            if (IsReadOnly) return;
            owner._keySeekTimer.Stop();
            owner._isDragging = true;
            owner._dragPreviewSeconds = Math.Clamp(value, 0, owner._durationSeconds);
            owner.ScrubStarted?.Invoke(owner, owner._dragPreviewSeconds);
            owner.FinishDrag();
        }
    }

    public bool IsCompact
    {
        get => _isCompact;
        set
        {
            _isCompact = value;
            if (value) _isDock = false;
            ApplyModeMetrics();
        }
    }

    /// <summary>底部悬浮控制栏专属小鱼模式：精致小鱼独立悬浮在玻璃胶囊底缘游动，不撑高播放栏，保留青绿→暖桃轨道与悬停时间气泡。</summary>
    public bool IsDock
    {
        get => _isDock;
        set
        {
            _isDock = value;
            if (value) _isCompact = false;
            ApplyModeMetrics();
        }
    }

    private void ApplyModeMetrics()
    {
        if (_isCompact)
        {
            Height = 14;
            _trackCanvas.Height = 14;
            _bgTrack.Height = _bufferedTrack.Height = _playedTrack.Height = 3;
            _fishImage.Visibility = Visibility.Collapsed;
        }
        else if (_isDock)
        {
            Height = 24;
            _trackCanvas.Height = 24;
            _bgTrack.Height = _bufferedTrack.Height = _playedTrack.Height = 2.5;
            _fishImage.Width = 46;
            _fishImage.Height = 32;
            _fishTransform.CenterX = 23;
            _fishTransform.CenterY = 16;
            _fishImage.Visibility = Visibility.Visible;
        }
        else
        {
            Height = 44;
            _trackCanvas.Height = 44;
            _bgTrack.Height = _bufferedTrack.Height = _playedTrack.Height = 4;
            _fishImage.Width = 54;
            _fishImage.Height = 38;
            _fishTransform.CenterX = 28;
            _fishTransform.CenterY = 20;
            _fishImage.Visibility = Visibility.Visible;
        }
        RedrawGeometry();
    }

    public ThemePreset ThemePreset
    {
        get => _themePreset;
        set
        {
            _themePreset = value;
            ApplyThemeColors();
        }
    }

    /// <summary>正在换歌或缓冲：轨道上扫光，鱼摆得快一点（对齐 Web 的 searching）。</summary>
    public bool IsWaiting
    {
        get => _isWaiting;
        set
        {
            if (_isWaiting == value) return;
            _isWaiting = value;
            if (value) _shimmerPhase = 0;
        }
    }

    public void UpdateProgress(double positionSeconds, double bufferedSeconds, double durationSeconds, bool isPlaying)
    {
        _durationSeconds = Math.Max(0.1, durationSeconds);
        _bufferedSeconds = Math.Clamp(bufferedSeconds, 0, _durationSeconds);
        if (!_isDragging)
        {
            _positionSeconds = Math.Clamp(positionSeconds, 0, _durationSeconds);
        }

        var stamp = System.Diagnostics.Stopwatch.GetTimestamp();
        var seconds = Math.Min(0.1, System.Diagnostics.Stopwatch.GetElapsedTime(_lastUpdate, stamp).TotalSeconds);
        _lastUpdate = stamp;
        var animate = MotionEnabled && _ui.AnimationsEnabled;
        _shimmer.Visibility = _isWaiting && animate ? Visibility.Visible : Visibility.Collapsed;
        if (_isWaiting && animate)
        {
            _shimmerPhase = (_shimmerPhase + seconds * 1.5) % 1.4;
            _swimPhase += seconds * 12;
            _fishTransform.Rotation = Math.Sin(_swimPhase) * 7;
            _fishTransform.TranslateY = Math.Sin(_swimPhase * 1.4) * 2;
        }
        else if (isPlaying && animate)
        {
            _swimPhase += seconds * 5;
            _fishTransform.Rotation = Math.Sin(_swimPhase) * 4.2;
            _fishTransform.TranslateY = Math.Sin(_swimPhase * 1.4) * 1.4;
        }
        else
        {
            _fishTransform.Rotation = 0;
            _fishTransform.TranslateY = 0;
        }

        var targetScale = !animate ? 1 : _isDragging ? (_isDock ? 1.14 : 1.12) : _isHovered ? (_isDock ? 1.06 : 1.04) : 1;
        _fishTransform.ScaleX = targetScale;
        _fishTransform.ScaleY = targetScale;

        RedrawGeometry();
    }

    private void ApplyThemeColors()
    {
        var p = DesignTokens.ForPreset(_themePreset);
        UpdateTrackTone(p);

        // 1:1 复刻 Web .swim i: linear-gradient(90deg, var(--teal), var(--peach))
        var teal = p.IsDark ? Color.FromArgb(255, 86, 188, 198) : Color.FromArgb(255, 47, 127, 138);
        var peach = p.IsDark ? Color.FromArgb(255, 255, 190, 158) : Color.FromArgb(255, 224, 146, 112);
        var grad = new LinearGradientBrush
        {
            StartPoint = new Point(0, 0.5),
            EndPoint = new Point(1, 0.5),
        };
        grad.GradientStops.Add(new GradientStop { Color = teal, Offset = 0.0 });
        grad.GradientStops.Add(new GradientStop { Color = peach, Offset = 1.0 });
        _playedTrack.Fill = grad;

        var glow = Color.FromArgb(p.IsDark ? (byte)150 : (byte)170, 255, 255, 255);
        var shine = new LinearGradientBrush { StartPoint = new Point(0, 0.5), EndPoint = new Point(1, 0.5) };
        shine.GradientStops.Add(new GradientStop { Color = Color.FromArgb(0, 255, 255, 255), Offset = 0.0 });
        shine.GradientStops.Add(new GradientStop { Color = glow, Offset = 0.5 });
        shine.GradientStops.Add(new GradientStop { Color = Color.FromArgb(0, 255, 255, 255), Offset = 1.0 });
        _shimmer.Fill = shine;

        _hoverTooltip.Background = Application.Current?.Resources["TfSheetBrush"] as Brush ?? new SolidColorBrush(p.Elevated);
        _hoverTooltip.BorderBrush = new SolidColorBrush(Color.FromArgb(p.IsDark ? (byte)20 : (byte)12, p.Ink.R, p.Ink.G, p.Ink.B));
        _hoverTooltip.BorderThickness = new Thickness(1);
        _hoverTimeText.Foreground = new SolidColorBrush(p.Ink);
    }

    private void UpdateTrackTone(TrackFerryPalette p)
    {
        var active = _isHovered || _isDragging;
        byte bgAlpha = _isDock
            ? (active ? (p.IsDark ? (byte)42 : (byte)36) : (p.IsDark ? (byte)20 : (byte)14))
            : (byte)42;
        byte bufAlpha = _isDock
            ? (active ? (p.IsDark ? (byte)64 : (byte)52) : (p.IsDark ? (byte)34 : (byte)24))
            : (byte)78;
        _bgTrack.Fill = new SolidColorBrush(Color.FromArgb(bgAlpha, p.Ink.R, p.Ink.G, p.Ink.B));
        _bufferedTrack.Fill = new SolidColorBrush(Color.FromArgb(bufAlpha, p.Ink.R, p.Ink.G, p.Ink.B));
    }

    private void RedrawGeometry()
    {
        var w = _trackCanvas.ActualWidth;
        var h = _trackCanvas.ActualHeight;
        if (w <= 4 || h <= 4) return;

        var scale = XamlRoot?.RasterizationScale ?? 1;
        double Snap(double value) => Math.Round(value * scale) / scale;
        var barH = Snap(_isCompact ? 3.0 : _isDock ? (_isDragging || _isHovered ? 4.0 : 2.5) : (_isDragging || _isHovered ? 5.5 : 4.0));
        _bgTrack.Height = barH;
        _bgTrack.RadiusX = barH / 2;
        _bgTrack.RadiusY = barH / 2;
        _bufferedTrack.Height = barH;
        _bufferedTrack.RadiusX = barH / 2;
        _bufferedTrack.RadiusY = barH / 2;
        _playedTrack.Height = barH;
        _playedTrack.RadiusX = barH / 2;
        _playedTrack.RadiusY = barH / 2;

        var trackY = Snap((h - barH) * 0.5);
        var activePos = _isDragging ? _dragPreviewSeconds : _positionSeconds;
        var ratio = Math.Clamp(activePos / _durationSeconds, 0.0, 1.0);
        var bufRatio = Math.Clamp(_bufferedSeconds / _durationSeconds, 0.0, 1.0);

        _bgTrack.Width = w;
        Canvas.SetLeft(_bgTrack, 0);
        Canvas.SetTop(_bgTrack, trackY);

        _bufferedTrack.Width = Snap(w * bufRatio);
        Canvas.SetLeft(_bufferedTrack, 0);
        Canvas.SetTop(_bufferedTrack, trackY);

        var playedW = Snap(w * ratio);
        _playedTrack.Width = playedW;
        Canvas.SetLeft(_playedTrack, 0);
        Canvas.SetTop(_playedTrack, trackY);

        if (_isWaiting)
        {
            _shimmer.Width = Math.Max(24, w * 0.28);
            _shimmer.Height = barH;
            _shimmer.RadiusX = barH / 2;
            _shimmer.RadiusY = barH / 2;
            Canvas.SetLeft(_shimmer, (_shimmerPhase - 0.3) * w);
            Canvas.SetTop(_shimmer, trackY);
        }

        if (!_isCompact)
        {
            // 对齐 Web transform: translate(-72%, -50%)，让鱼头精准领游在进度末端；底栏模式起点不裁出左侧
            var rawLeft = playedW - _fishImage.Width * (_isDock ? 0.68 : 0.72);
            var fishLeft = _isDock ? Math.Clamp(rawLeft, -4, Math.Max(-4, w - _fishImage.Width + 4)) : rawLeft;
            Canvas.SetLeft(_fishImage, fishLeft);
            Canvas.SetTop(_fishImage, (h - _fishImage.Height) * 0.5);
        }
    }

    private double PointToSeconds(Point pt)
    {
        var w = Math.Max(1.0, _trackCanvas.ActualWidth);
        var ratio = Math.Clamp(pt.X / w, 0.0, 1.0);
        return ratio * _durationSeconds;
    }

    private void UpdateHoverTooltip(Point pt, double seconds)
    {
        if (_isCompact) return;
        _hoverTimeText.Text = TrackItem.FormatTime(TimeSpan.FromSeconds(seconds));
        _hoverTooltip.Visibility = Visibility.Visible;
        var tipX = Math.Clamp(pt.X - 24, 0, Math.Max(0, _trackCanvas.ActualWidth - 52));
        Canvas.SetLeft(_hoverTooltip, tipX);
        Canvas.SetTop(_hoverTooltip, _isDock ? -28 : -20);
    }

    private void OnPointerEnteredBar(object sender, PointerRoutedEventArgs e)
    {
        _isHovered = true;
        UpdateTrackTone(DesignTokens.ForPreset(_themePreset));
        var pt = e.GetCurrentPoint(_trackCanvas).Position;
        UpdateHoverTooltip(pt, PointToSeconds(pt));
        RedrawGeometry();
    }

    private void OnPointerExitedBar(object sender, PointerRoutedEventArgs e)
    {
        _isHovered = false;
        UpdateTrackTone(DesignTokens.ForPreset(_themePreset));
        if (!_isDragging)
        {
            _hoverTooltip.Visibility = Visibility.Collapsed;
        }
        RedrawGeometry();
    }

    private void OnPointerPressedBar(object sender, PointerRoutedEventArgs e)
    {
        var point = e.GetCurrentPoint(_trackCanvas);
        if (!point.Properties.IsLeftButtonPressed) return; // 右键、中键不跳转；手指和笔按下也算左键
        _keySeekTimer.Stop(); // 键盘还没提交的跳转让位给鼠标
        CapturePointer(e.Pointer);
        var pt = point.Position;
        _isDragging = true;
        UpdateTrackTone(DesignTokens.ForPreset(_themePreset));
        _dragPreviewSeconds = PointToSeconds(pt);
        UpdateHoverTooltip(pt, _dragPreviewSeconds);
        RedrawGeometry();
        ScrubStarted?.Invoke(this, _dragPreviewSeconds);
        e.Handled = true;
    }

    private void OnPointerMovedBar(object sender, PointerRoutedEventArgs e)
    {
        var pt = e.GetCurrentPoint(_trackCanvas).Position;
        var sec = PointToSeconds(pt);
        UpdateHoverTooltip(pt, sec);
        if (_isDragging)
        {
            _dragPreviewSeconds = sec;
            RedrawGeometry();
            ScrubChanged?.Invoke(this, _dragPreviewSeconds);
        }
    }

    private void OnPointerReleasedBar(object sender, PointerRoutedEventArgs e)
    {
        if (!_isDragging) return;
        // 先结束拖动再放开指针：放开会立刻触发 PointerCaptureLost，顺序反了一次拖动会提交两遍
        FinishDrag();
        ReleasePointerCapture(e.Pointer);
        e.Handled = true;
    }

    private void OnPointerCaptureLostBar(object sender, PointerRoutedEventArgs e)
    {
        if (_isDragging)
        {
            FinishDrag();
        }
    }

    private void FinishDrag()
    {
        _isDragging = false;
        _positionSeconds = _dragPreviewSeconds;
        _hoverTooltip.Visibility = Visibility.Collapsed;
        UpdateTrackTone(DesignTokens.ForPreset(_themePreset));
        RedrawGeometry();
        SeekCommitted?.Invoke(this, _dragPreviewSeconds);
    }
}
