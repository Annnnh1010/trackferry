using System.Diagnostics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Data;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.Foundation;
using Windows.UI.ViewManagement;
using VectorPath = Microsoft.UI.Xaml.Shapes.Path;

namespace TrackFerry.Desktop.Controls;

public sealed class MorphIcon : UserControl
{
    private readonly IconMotion _motion = new();
    private readonly VectorPath _path = new()
    {
        Stretch = Stretch.None,
        StrokeStartLineCap = PenLineCap.Round,
        StrokeEndLineCap = PenLineCap.Round,
        StrokeLineJoin = PenLineJoin.Round
    };
    private readonly PathGeometry _geometry = new() { Figures = new PathFigureCollection() };
    private ButtonBase? _button;
    private Expander? _expander;
    private long _expandToken;
    private long _hoverToken, _pressToken, _focusToken;
    private long _lastTick;
    private bool? _active;
    private bool _watchInteraction;
    private bool _rendering;
    private IconKind _kind;
    private double _size = 14;
    private XamlRoot? _root;
    private double _lastScale;

    public bool Active { get => _active == true; set => SetActive(value); }
    internal string? ActionSubject { get; init; }

    public IconKind Kind
    {
        get => _kind;
        set
        {
            if (_kind == value) return;
            _kind = value;
            if (IsLoaded)
            {
                BuildPath();
                UpdateActionName();
            }
        }
    }

    public double Size
    {
        get => _size;
        set
        {
            _size = value;
            Width = Height = value;
            if (IsLoaded) Draw();
        }
    }

    public MorphIcon()
    {
        Width = Height = _size;
        HorizontalAlignment = HorizontalAlignment.Center;
        VerticalAlignment = VerticalAlignment.Center;
        IsHitTestVisible = false;
        IsTabStop = false;
        AutomationProperties.SetAccessibilityView(this, AccessibilityView.Raw);
        _path.Data = _geometry;
        Content = new Canvas { Children = { _path } };
        Loaded += OnLoaded;
        Unloaded += OnUnloaded;
    }

    public void SetActive(bool active)
    {
        if (_active == active) return;
        _active = active;
        if (!IsLoaded) return;
        UpdateActionName();
        Transition(active);
    }

    public void SetPlaybackMode(PlaybackMode mode) => Kind = mode switch
    {
        PlaybackMode.RepeatAll => IconKind.Repeat,
        PlaybackMode.RepeatOne => IconKind.RepeatOne,
        PlaybackMode.Shuffle => IconKind.Shuffle,
        _ => IconKind.Sequential
    };

    public static IconKind Output(OutputTargetKind kind) => kind switch
    {
        OutputTargetKind.XiaoAiSpeaker or OutputTargetKind.DlnaRenderer => IconKind.Speaker,
        OutputTargetKind.AndroidTv => IconKind.Tv,
        _ => IconKind.Monitor
    };

    private void OnLoaded(object sender, RoutedEventArgs args)
    {
        _root = XamlRoot;
        if (_root != null) _root.Changed += OnRootChanged;
        for (var ancestor = VisualTreeHelper.GetParent(this); ancestor != null; ancestor = VisualTreeHelper.GetParent(ancestor))
        {
            if (ancestor is Expander expander)
            {
                _expander = expander;
                _expandToken = expander.RegisterPropertyChangedCallback(Expander.IsExpandedProperty, OnInteraction);
                break;
            }
            if (ancestor is not ButtonBase button || button is ToggleButton && !ReferenceEquals(button.Content, this)) continue;
            _button = button;
            if (_active.HasValue) break;
            _watchInteraction = true;
            _hoverToken = button.RegisterPropertyChangedCallback(ButtonBase.IsPointerOverProperty, OnInteraction);
            _pressToken = button.RegisterPropertyChangedCallback(ButtonBase.IsPressedProperty, OnInteraction);
            _focusToken = button.RegisterPropertyChangedCallback(FocusStateProperty, OnInteraction);
            break;
        }
        _motion.Set(_active ?? Interacting, false);
        BuildPath();
        UpdateActionName();
    }

    private void OnUnloaded(object sender, RoutedEventArgs args)
    {
        if (_root != null) _root.Changed -= OnRootChanged;
        _root = null;
        Stop();
        _expander?.UnregisterPropertyChangedCallback(Expander.IsExpandedProperty, _expandToken);
        _expander = null;
        if (_watchInteraction && _button != null)
        {
            _button.UnregisterPropertyChangedCallback(ButtonBase.IsPointerOverProperty, _hoverToken);
            _button.UnregisterPropertyChangedCallback(ButtonBase.IsPressedProperty, _pressToken);
            _button.UnregisterPropertyChangedCallback(FocusStateProperty, _focusToken);
        }
        _watchInteraction = false;
        _button = null;
    }

    private void UpdateActionName()
    {
        if (_button == null || !ReferenceEquals(_button.Content, this)) return;
        var action = IconAction.Name(Kind, Active);
        if (action != null)
        {
            var shortcut = AutomationProperties.GetAcceleratorKey(_button);
            AutomationProperties.SetName(_button, action + ActionSubject);
            ToolTipService.SetToolTip(_button, string.IsNullOrEmpty(shortcut) ? action : $"{action} ({shortcut})");
        }
        else if (string.IsNullOrEmpty(AutomationProperties.GetName(_button)) && ToolTipService.GetToolTip(_button) is string label)
        {
            AutomationProperties.SetName(_button, label);
        }
    }

    private bool Interacting => _expander?.IsExpanded == true || (_button != null &&
        (_button.IsPointerOver || _button.IsPressed || _button.FocusState == FocusState.Keyboard));

    private void OnInteraction(DependencyObject sender, DependencyProperty property)
    {
        if (!_active.HasValue) Transition(Interacting);
    }

    private void Transition(bool active)
    {
        if (_motion.Target == (active ? 1 : 0)) return;
        _motion.Set(active, new UISettings().AnimationsEnabled);
        if (!_motion.Moving)
        {
            Stop();
            Draw();
        }
        else if (!_rendering)
        {
            _rendering = true;
            _lastTick = Stopwatch.GetTimestamp();
            CompositionTarget.Rendering += OnFrame;
        }
    }

    private void OnFrame(object? sender, object args)
    {
        var now = Stopwatch.GetTimestamp();
        _motion.Advance(Stopwatch.GetElapsedTime(_lastTick, now).TotalSeconds);
        _lastTick = now;
        Draw();
        if (!_motion.Moving) Stop();
    }

    private void Stop()
    {
        if (!_rendering) return;
        CompositionTarget.Rendering -= OnFrame;
        _rendering = false;
    }

    private void BuildPath()
    {
        var paths = IconPaths.For(Kind);
        _geometry.Figures.Clear();
        _geometry.FillRule = paths.EvenOdd ? FillRule.EvenOdd : FillRule.Nonzero;
        _path.ClearValue(Shape.FillProperty);
        _path.ClearValue(Shape.StrokeProperty);
        var inheritButtonInk = _button != null && ReadLocalValue(ForegroundProperty) == DependencyProperty.UnsetValue;
        _path.SetBinding(paths.Filled ? Shape.FillProperty : Shape.StrokeProperty,
            new Binding { Source = inheritButtonInk ? _button : this, Path = new PropertyPath(nameof(Foreground)), Mode = BindingMode.OneWay });
        foreach (var contour in paths.Contours)
        {
            var segment = new PolyLineSegment { Points = new PointCollection() };
            for (var index = 2; index < contour.Keys[0].Length; index += 2)
                segment.Points.Add(new Point());
            _geometry.Figures.Add(new PathFigure
            {
                IsClosed = contour.Closed,
                IsFilled = paths.Filled,
                Segments = new PathSegmentCollection { segment }
            });
        }
        Draw();
    }

    private void OnRootChanged(XamlRoot root, XamlRootChangedEventArgs args)
    {
        if (root.RasterizationScale != _lastScale) Draw();
    }

    private void Draw()
    {
        var pixels = _lastScale = XamlRoot?.RasterizationScale ?? 1;
        var scale = Math.Round(Size * pixels) / (24 * pixels);
        var paths = IconPaths.For(Kind);
        _path.StrokeThickness = paths.Filled ? 0 : WindowMaterial.Stroke(Math.Max(1.25, scale * 2.2), pixels);
        for (var index = 0; index < _geometry.Figures.Count; index++)
        {
            var figure = _geometry.Figures[index];
            var points = ((PolyLineSegment)figure.Segments[0]).Points;
            var keys = paths.Contours[index].Keys;
            var (start, fraction) = IconMotion.Segment(keys.Length, _motion.Position);
            double Coordinate(int offset) => scale * (keys[start][offset] * (1 - fraction) + keys[start + 1][offset] * fraction);
            figure.StartPoint = new Point(Coordinate(0), Coordinate(1));
            for (var offset = 2; offset < keys[start].Length; offset += 2)
                points[offset / 2 - 1] = new Point(Coordinate(offset), Coordinate(offset + 1));
        }
    }
}
