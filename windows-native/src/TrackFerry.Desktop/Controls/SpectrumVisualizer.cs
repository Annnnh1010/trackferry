#pragma warning disable CS8305 // Win2D CanvasAnimatedControl 评估 API 标记
using System.Numerics;
using Microsoft.Graphics.Canvas.Brushes;
using Microsoft.Graphics.Canvas.UI.Xaml;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using TrackFerry.CoreBridge.Native;
using TrackFerry.Desktop.Design;
using Windows.Foundation;
using Windows.UI;

namespace TrackFerry.Desktop.Controls;

/// <summary>
/// 60fps 32 段出声对齐频谱柱（Win2D 硬件渲染）。
/// 从 <see cref="AudioSpectrumReader"/> 无锁拉取平滑频谱与峰值回落帽，支持主题色渐变与最小化零耗电休眠。
/// </summary>
public sealed class SpectrumVisualizer : UserControl
{
    private readonly CanvasAnimatedControl _canvas;
    private AudioSpectrumReader? _reader;
    private ThemePreset _themePreset = ThemePreset.Night;
    private bool _isExternallyPaused;

    public SpectrumVisualizer()
    {
        _canvas = new CanvasAnimatedControl
        {
            TargetElapsedTime = TimeSpan.FromSeconds(1.0 / 60.0),
            IsFixedTimeStep = false,
            ClearColor = Color.FromArgb(0, 0, 0, 0),
        };
        _canvas.Update += OnUpdate;
        _canvas.Draw += OnDraw;

        Content = _canvas;
        Loaded += (_, _) => UpdatePauseState();
        Unloaded += (_, _) =>
        {
            _canvas.Paused = true;
            _canvas.RemoveFromVisualTree();
        };
    }

    public ThemePreset ThemePreset
    {
        get => _themePreset;
        set => _themePreset = value;
    }

    public void AttachReader(AudioSpectrumReader reader)
    {
        _reader = reader;
    }

    public void SetHostPaused(bool paused)
    {
        _isExternallyPaused = paused;
        UpdatePauseState();
    }

    private void UpdatePauseState()
    {
        _canvas.Paused = _isExternallyPaused || Visibility != Visibility.Visible || !IsLoaded;
    }

    private void OnUpdate(ICanvasAnimatedControl sender, CanvasAnimatedUpdateEventArgs args)
    {
        _reader?.SampleFrame((float)args.Timing.ElapsedTime.TotalSeconds);
    }

    private void OnDraw(ICanvasAnimatedControl sender, CanvasAnimatedDrawEventArgs args)
    {
        if (_reader is null) return;

        var ds = args.DrawingSession;
        var width = (float)sender.Size.Width;
        var height = (float)sender.Size.Height;
        if (width < 16f || height < 8f) return;

        var palette = DesignTokens.ForPreset(_themePreset);
        var bands = _reader.SmoothedBands;
        var peaks = _reader.PeakCaps;
        var count = bands.Length;

        const float gap = 2.5f;
        var barWidth = MathF.Max(2f, (width - gap * (count - 1)) / count);
        var radius = MathF.Min(barWidth * 0.5f, 2.5f);

        using var barBrush = new CanvasLinearGradientBrush(
            ds,
            Color.FromArgb(245, palette.StoneHi.R, palette.StoneHi.G, palette.StoneHi.B),
            Color.FromArgb(170, palette.Teal.R, palette.Teal.G, palette.Teal.B))
        {
            StartPoint = new Vector2(0, 0),
            EndPoint = new Vector2(0, height),
        };

        var peakColor = Color.FromArgb(230, palette.Ink.R, palette.Ink.G, palette.Ink.B);

        for (var i = 0; i < count; i++)
        {
            var x = i * (barWidth + gap);
            var h = MathF.Max(2f, bands[i] * (height - 4f));
            var y = height - h;

            ds.FillRoundedRectangle(new Rect(x, y, barWidth, h), radius, radius, barBrush);

            var peakY = height - MathF.Max(3f, peaks[i] * (height - 4f)) - 2f;
            ds.FillRoundedRectangle(new Rect(x, peakY, barWidth, 2f), 1f, 1f, peakColor);
        }
    }
}
