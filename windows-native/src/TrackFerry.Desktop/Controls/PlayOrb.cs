using System.Diagnostics;
using System.Numerics;
using Microsoft.Graphics.Canvas;
using Microsoft.Graphics.Canvas.Brushes;
using Microsoft.Graphics.Canvas.Geometry;
using Microsoft.Graphics.Canvas.UI.Xaml;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Windows.UI;
using Windows.UI.ViewManagement;

namespace TrackFerry.Desktop.Controls;

/// <summary>
/// 圆形播放主钮「渡口水珠」：整颗按钮用 Win2D 抗锯齿画出。
/// 三角形拆成两块，弹簧变形成两根圆角竖条；播放时圆盘下半有水波流动，暂停后水面慢慢静下来；
/// 每次点按从中心泛起一圈涟漪；悬停变亮、按下轻缩。系统关掉动画时直接切换、水面不动。
/// 颜色取所在按钮的 Background（圆盘）和 Foreground（图标），跟主题走。
/// </summary>
public sealed class PlayOrb : UserControl
{
    // 24 格坐标里的两块图形：播放时拼成三角形，暂停时是两根竖条（每块四个角）
    private static readonly Vector2[] PlayLeft = [new(7.6f, 5f), new(13.6f, 8.65f), new(13.6f, 15.35f), new(7.6f, 19f)];
    private static readonly Vector2[] PlayRight = [new(13.3f, 8.47f), new(19.1f, 12f), new(19.1f, 12f), new(13.3f, 15.53f)];
    private static readonly Vector2[] PauseLeft = [new(6.6f, 5.2f), new(10.6f, 5.2f), new(10.6f, 18.8f), new(6.6f, 18.8f)];
    private static readonly Vector2[] PauseRight = [new(13.4f, 5.2f), new(17.4f, 5.2f), new(17.4f, 18.8f), new(13.4f, 18.8f)];
    // 两块在三角形里相接的角不倒圆，免得接缝处出缺口
    private static readonly bool[] LeftSeam = [false, true, true, false];
    private static readonly bool[] RightSeam = [true, false, false, true];

    private readonly CanvasControl _canvas;
    private ButtonBase? _button;
    private long _hoverToken, _pressToken, _enabledToken;
    private bool _rendering;
    private long _lastTick;
    private FramePacer _pacer;
    private bool _calm;                    // 只剩水波在流，降到每秒约 30 帧
    private bool _animate = true;

    private bool _active;
    private double _morph, _morphVelocity; // 0 播放三角，1 暂停竖条，弹簧带一点过冲
    private double _hover, _press;
    private double _water;                 // 水波幅度，播放时趋向 1
    private double _phase;
    private double _ripple = 1;            // 点按涟漪进度，1 为没有

    public PlayOrb()
    {
        HorizontalAlignment = HorizontalAlignment.Stretch;
        VerticalAlignment = VerticalAlignment.Stretch;
        IsHitTestVisible = false;
        IsTabStop = false;
        AutomationProperties.SetAccessibilityView(this, AccessibilityView.Raw);
        _canvas = new CanvasControl { IsHitTestVisible = false, ClearColor = Color.FromArgb(0, 0, 0, 0) };
        _canvas.Draw += OnDraw;
        Content = _canvas;
        Loaded += OnLoaded;
        Unloaded += OnUnloaded;
    }

    public bool Active { get => _active; set => SetActive(value); }

    /// <summary>true 为正在播放（显示暂停竖条、水面流动）。</summary>
    public void SetActive(bool active)
    {
        if (_active == active) return;
        _active = active;
        UpdateActionName();
        if (!IsLoaded || !_animate)
        {
            _morph = active ? 1 : 0;
            _morphVelocity = 0;
            _water = active && _animate ? 1 : 0;
            _canvas.Invalidate();
            return;
        }
        _ripple = 0;
        Start();
    }

    private void OnLoaded(object sender, RoutedEventArgs args)
    {
        _animate = new UISettings().AnimationsEnabled;
        for (var ancestor = VisualTreeHelper.GetParent(this); ancestor != null; ancestor = VisualTreeHelper.GetParent(ancestor))
        {
            if (ancestor is not ButtonBase button) continue;
            _button = button;
            _hoverToken = button.RegisterPropertyChangedCallback(ButtonBase.IsPointerOverProperty, OnInteraction);
            _pressToken = button.RegisterPropertyChangedCallback(ButtonBase.IsPressedProperty, OnInteraction);
            _enabledToken = button.RegisterPropertyChangedCallback(Control.IsEnabledProperty, OnInteraction);
            break;
        }
        _morph = _active ? 1 : 0;
        _water = _active && _animate ? 1 : 0;
        UpdateActionName();
        ActualThemeChanged += OnThemeChanged;
        if (_active && _animate) Start();
        _canvas.Invalidate();
    }

    private void OnUnloaded(object sender, RoutedEventArgs args)
    {
        Stop();
        ActualThemeChanged -= OnThemeChanged;
        if (_button != null)
        {
            _button.UnregisterPropertyChangedCallback(ButtonBase.IsPointerOverProperty, _hoverToken);
            _button.UnregisterPropertyChangedCallback(ButtonBase.IsPressedProperty, _pressToken);
            _button.UnregisterPropertyChangedCallback(Control.IsEnabledProperty, _enabledToken);
        }
        _button = null;
    }

    private void OnThemeChanged(FrameworkElement sender, object args) => _canvas.Invalidate();

    private void OnInteraction(DependencyObject sender, DependencyProperty property)
    {
        if (_animate) Start();
        else _canvas.Invalidate();
    }

    private void UpdateActionName()
    {
        if (_button == null) return;
        var action = IconAction.Name(IconKind.Playback, _active);
        if (action == null) return;
        var shortcut = AutomationProperties.GetAcceleratorKey(_button);
        AutomationProperties.SetName(_button, action);
        ToolTipService.SetToolTip(_button, string.IsNullOrEmpty(shortcut) ? action : $"{action} ({shortcut})");
    }

    private void Start()
    {
        _calm = false;
        if (_rendering) return;
        _rendering = true;
        _pacer.Reset();
        _lastTick = Stopwatch.GetTimestamp();
        CompositionTarget.Rendering += OnFrame;
    }

    private void Stop()
    {
        if (!_rendering) return;
        CompositionTarget.Rendering -= OnFrame;
        _rendering = false;
    }

    private void OnFrame(object? sender, object args)
    {
        var now = Stopwatch.GetTimestamp();
        var due = _pacer.Step(Stopwatch.GetElapsedTime(_lastTick, now).TotalSeconds, out var dt, _calm ? FramePacer.CalmStep : FramePacer.MinStep);
        _lastTick = now;
        if (!due) return;
        var settled = Step(dt);
        // 窗口最小化或藏起来时只推进状态，不重画
        if (settled || XamlRoot?.IsHostVisible != false) _canvas.Invalidate();
        if (settled) Stop();
    }

    private bool Step(double dt)
    {
        // 图标：欠阻尼弹簧，带一点过冲
        const double stiffness = 420, damping = 24;
        var target = _active ? 1.0 : 0.0;
        var force = -stiffness * (_morph - target) - damping * _morphVelocity;
        _morphVelocity += force * dt;
        _morph += _morphVelocity * dt;
        var morphMoving = Math.Abs(_morph - target) > 0.0008 || Math.Abs(_morphVelocity) > 0.01;
        if (!morphMoving) { _morph = target; _morphVelocity = 0; }

        var hoverTarget = _button?.IsPointerOver == true ? 1.0 : 0.0;
        var pressTarget = _button?.IsPressed == true ? 1.0 : 0.0;
        _hover = Approach(_hover, hoverTarget, 14, dt);
        _press = Approach(_press, pressTarget, pressTarget > _press ? 40 : 16, dt);

        // 水面：开播时很快起波，暂停后慢慢静下来
        _water = Approach(_water, _active ? 1 : 0, _active ? 3.5 : 1.6, dt);
        _phase += dt * (1.9 + 0.9 * _hover) * Math.Max(_water, 0.15);

        if (_ripple < 1) _ripple = Math.Min(1, _ripple + dt / 0.65);

        var busy = morphMoving || _ripple < 1 || Math.Abs(_hover - hoverTarget) > 0.002 || Math.Abs(_press - pressTarget) > 0.002;
        _calm = !busy;
        var flowing = _water > 0.002;
        if (!flowing) _water = 0;
        return !busy && !flowing;
    }

    private static double Approach(double value, double target, double rate, double dt)
    {
        var next = target + (value - target) * Math.Exp(-rate * dt);
        return Math.Abs(next - target) < 0.0005 ? target : next;
    }

    private static Color ColorOf(Brush? brush, Color fallback) => brush is SolidColorBrush solid ? solid.Color : fallback;

    private static Color Mix(Color a, Color b, double t) => Color.FromArgb(
        (byte)(a.A + (b.A - a.A) * t), (byte)(a.R + (b.R - a.R) * t), (byte)(a.G + (b.G - a.G) * t), (byte)(a.B + (b.B - a.B) * t));

    private static Color WithAlpha(Color c, double alpha) => Color.FromArgb((byte)Math.Clamp(c.A * alpha, 0, 255), c.R, c.G, c.B);

    private void OnDraw(CanvasControl sender, CanvasDrawEventArgs args)
    {
        var ds = args.DrawingSession;
        ds.Antialiasing = CanvasAntialiasing.Antialiased;
        var size = (float)Math.Min(sender.ActualWidth, sender.ActualHeight);
        if (size < 8) return;
        var center = new Vector2((float)sender.ActualWidth / 2, (float)sender.ActualHeight / 2);
        var radius = size / 2 - 1.2f;

        var disc = ColorOf(_button?.Background, Color.FromArgb(255, 232, 196, 92));
        var ink = ColorOf(_button?.Foreground, Color.FromArgb(255, 30, 26, 20));
        var enabled = _button?.IsEnabled != false;
        var white = Color.FromArgb(255, 255, 255, 255);
        var black = Color.FromArgb(255, 0, 0, 0);

        var pressScale = 1 - 0.075f * (float)_press;
        ds.Transform = Matrix3x2.CreateScale(pressScale, center);

        using (ds.CreateLayer(enabled ? 1f : 0.38f))
        {
            // 落在下方的一点影子
            ds.FillEllipse(center + new Vector2(0, 0.9f), radius + 0.4f, radius + 0.4f, WithAlpha(black, 0.16));

            // 圆盘：本色，悬停时提亮一点
            ds.FillCircle(center, radius, Mix(disc, white, 0.10 * _hover));
            using var clip = CanvasGeometry.CreateCircle(sender, center, radius);
            using (ds.CreateLayer(1f, clip))
            {
                // 上亮下暗，像一颗有厚度的水珠
                using (var shade = new CanvasLinearGradientBrush(sender,
                    [new CanvasGradientStop { Position = 0, Color = WithAlpha(white, 0.30) },
                     new CanvasGradientStop { Position = 0.45f, Color = WithAlpha(white, 0) },
                     new CanvasGradientStop { Position = 1, Color = WithAlpha(black, 0.12) }])
                { StartPoint = center - new Vector2(0, radius), EndPoint = center + new Vector2(0, radius) })
                {
                    ds.FillCircle(center, radius, shade);
                }

                // 水面：两层错开的波，播放时流动，暂停后静下来、水位略落
                if (_water > 0 || _morph < 1)
                {
                    var level = center.Y + radius * (0.30f + 0.10f * (float)(1 - _water));
                    DrawWave(ds, sender, center, radius, level, (float)_water, _phase, WithAlpha(ink, 0.075 + 0.03 * _hover));
                    DrawWave(ds, sender, center, radius, level + radius * 0.12f, (float)_water * 0.8f, -_phase * 1.3 + 1.7, WithAlpha(ink, 0.06));
                }

                // 点按涟漪：从中心荡开、渐淡
                if (_ripple < 1)
                {
                    var t = (float)_ripple;
                    var eased = 1 - (1 - t) * (1 - t) * (1 - t);
                    ds.DrawCircle(center, radius * (0.28f + 0.78f * eased), WithAlpha(ink, 0.32 * (1 - t)), 0.6f + 1.6f * (1 - t));
                }

                // 顶部一道细高光边
                using var rim = new CanvasLinearGradientBrush(sender,
                    [new CanvasGradientStop { Position = 0, Color = WithAlpha(white, 0.55) },
                     new CanvasGradientStop { Position = 0.5f, Color = WithAlpha(white, 0) }])
                { StartPoint = center - new Vector2(0, radius), EndPoint = center + new Vector2(0, radius) };
                ds.DrawCircle(center, radius - 0.6f, rim, 1f);
            }

            // 图标：两块圆角四边形，在三角形与竖条间变形；变形途中轻轻一缩
            var p = (float)Math.Clamp(_morph, -0.12, 1.12);
            var pinch = 1 - 0.10f * MathF.Sin(MathF.PI * Math.Clamp(p, 0, 1));
            var unit = radius * 2 * 0.43f / 14f * pinch;
            var map = (Vector2 v) => center + (v - new Vector2(12, 12)) * unit;
            var cornerRadius = 1.7f * unit;
            using var icon = new CanvasPathBuilder(sender);
            AddRounded(icon, Lerp(PlayLeft, PauseLeft, p, map), LeftSeam, cornerRadius, p);
            AddRounded(icon, Lerp(PlayRight, PauseRight, p, map), RightSeam, cornerRadius, p);
            using var shape = CanvasGeometry.CreatePath(icon);
            ds.FillGeometry(shape, ink);
        }
        ds.Transform = Matrix3x2.Identity;
    }

    private static void DrawWave(CanvasDrawingSession ds, ICanvasResourceCreator rc, Vector2 center, float radius, float level, float amplitude, double phase, Color color)
    {
        var a = radius * 0.075f * amplitude;
        var left = center.X - radius - 1;
        var right = center.X + radius + 1;
        var k = MathF.PI * 2 / (radius * 1.7f);
        using var pb = new CanvasPathBuilder(rc);
        const int steps = 24;
        for (var i = 0; i <= steps; i++)
        {
            var x = left + (right - left) * i / steps;
            var y = level + a * MathF.Sin(k * x + (float)phase) + a * 0.45f * MathF.Sin(1.9f * k * x - (float)phase * 1.4f);
            if (i == 0) pb.BeginFigure(x, y); else pb.AddLine(x, y);
        }
        pb.AddLine(right, center.Y + radius + 2);
        pb.AddLine(left, center.Y + radius + 2);
        pb.EndFigure(CanvasFigureLoop.Closed);
        using var geometry = CanvasGeometry.CreatePath(pb);
        ds.FillGeometry(geometry, color);
    }

    private static Vector2[] Lerp(Vector2[] from, Vector2[] to, float t, Func<Vector2, Vector2> map)
    {
        var points = new Vector2[from.Length];
        for (var i = 0; i < from.Length; i++) points[i] = map(from[i] + (to[i] - from[i]) * t);
        return points;
    }

    /// <summary>圆角多边形：每个角往两边各退 r（不超过边长一半），用二次曲线绕过去。接缝角在播放态不倒圆。</summary>
    private static void AddRounded(CanvasPathBuilder pb, Vector2[] points, bool[] seam, float radius, float pause)
    {
        var n = points.Length;
        var starts = new Vector2[n];
        var ends = new Vector2[n];
        for (var i = 0; i < n; i++)
        {
            var at = points[i];
            var before = points[(i + n - 1) % n] - at;
            var after = points[(i + 1) % n] - at;
            var r = radius * (seam[i] ? Math.Clamp(pause, 0, 1) : 1);
            var lb = before.Length();
            var la = after.Length();
            var rb = lb < 1e-3f ? 0 : Math.Min(r, lb / 2);
            var ra = la < 1e-3f ? 0 : Math.Min(r, la / 2);
            var rr = Math.Min(rb, ra);
            starts[i] = lb < 1e-3f ? at : at + before / lb * rr;
            ends[i] = la < 1e-3f ? at : at + after / la * rr;
        }
        pb.BeginFigure(starts[0]);
        for (var i = 0; i < n; i++)
        {
            if (i > 0) pb.AddLine(starts[i]);
            pb.AddQuadraticBezier(points[i], ends[i]);
        }
        pb.EndFigure(CanvasFigureLoop.Closed);
    }
}
