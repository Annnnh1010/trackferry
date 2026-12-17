using System.Numerics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using TrackFerry.CoreBridge.Audio;
using TrackFerry.Desktop.Services;
using Windows.Foundation;
using Windows.UI;

namespace TrackFerry.Desktop.Controls;

/// <summary>
/// 均衡器面板：功能、预设和文案与安卓端「均衡器」一致。
/// 所有改动立即写进 AppServices（原声对比除外，它只是临时直通）。
/// </summary>
public sealed partial class EqualizerPanelControl : UserControl
{
    private const int PresetColumns = 7;

    private readonly AppServices _services = AppServices.Instance;
    private readonly Slider[] _faders = new Slider[EqPresets.BandCount];
    private readonly TextBlock[] _faderValues = new TextBlock[EqPresets.BandCount];
    private readonly TextBlock[] _faderLabels = new TextBlock[EqPresets.BandCount];
    private readonly List<(string Id, Button Button)> _presetButtons = [];
    private EqSettings _eq = EqSettings.Flat;
    private bool _syncing;

    public bool IsOpen => Visibility == Visibility.Visible;

    public EqualizerPanelControl()
    {
        InitializeComponent();
        PanelCard.Shadow = new ThemeShadow();
        PanelCard.Translation = new Vector3(0, 0, 16);

        BuildPresetButtons();
        BuildFaders();
        _services.EqualizerChanged += (_, _) => DispatcherQueue.TryEnqueue(() =>
        {
            // 自己发出的改动已经同步过，只处理别处（设置页、旧配置迁移）的变化
            if (!ReferenceEquals(_eq, _services.Eq)) SyncFromShared();
        });
        RootGrid.SizeChanged += (_, e) => PanelCard.MaxHeight = Math.Max(320, e.NewSize.Height - 48);
        SyncFromShared();
    }

    public void Open()
    {
        SyncFromShared();
        Visibility = Visibility.Visible;
    }

    public void Close()
    {
        if (!IsOpen) return;
        Visibility = Visibility.Collapsed;
        // 关掉面板时结束原声对比，免得忘了切回来
        if (_eq.Bypassed) Commit(_eq with { Bypassed = false });
    }

    public void RefreshTheme()
    {
        RenderAll();
    }

    // ---------- 同步 ----------

    private void SyncFromShared()
    {
        _eq = _services.Eq;
        _syncing = true;
        try
        {
            EnableSwitch.IsOn = _eq.Enabled;
            AutoPreampSwitch.IsOn = _eq.AutoPreamp;
            for (var i = 0; i < EqPresets.BandCount; i++) _faders[i].Value = _eq.GainsDb[i];
            PreampSlider.Value = _eq.PreampDb;
            BassSlider.Value = Math.Round(_eq.BassBoost * 100);
            WidthSlider.Value = Math.Round(_eq.StereoWidth * 100);
            BalanceSlider.Value = Math.Round(_eq.Balance * 100);
        }
        finally { _syncing = false; }
        RenderAll();
    }

    private void Commit(EqSettings next)
    {
        _services.UpdateEqualizer(next);
        _eq = _services.Eq;
        RenderAll();
    }

    private void RenderAll()
    {
        var p = _services.ThemeManager.CurrentPalette;
        RenderStatus();
        RenderPresetButtons(p);
        RenderFaderLabels(p);
        RenderAdvancedValues();
        RenderCompareButton(p);
        DrawCurve();
        FadersGrid.Opacity = _eq.Enabled ? 1 : 0.45;
        FadersGrid.IsHitTestVisible = _eq.Enabled;
        PresetGrid.Opacity = _eq.Enabled ? 1 : 0.45;
        PresetGrid.IsHitTestVisible = _eq.Enabled;
        CompareButton.IsEnabled = _eq.Enabled;
    }

    private void RenderStatus()
    {
        if (!_eq.Enabled)
        {
            StatusText.Text = "均衡器已关闭（纯直通）";
            return;
        }
        if (_eq.Bypassed)
        {
            StatusText.Text = "原声对比中：当前为未调音原声";
            return;
        }
        var name = EqPresets.FindById(_eq.PresetId)?.Name ?? "自定义";
        var db = _eq.EffectivePreampDb;
        var auto = _eq.AutoPreamp && db < _eq.PreampDb - 0.05f;
        StatusText.Text = auto
            ? $"{name} · 防削波 {FormatDb(db)}"
            : $"{name} · 前级 {FormatDb(db)}";
    }

    // ---------- 预设 ----------

    private void BuildPresetButtons()
    {
        var items = EqPresets.BuiltIn.Select(x => (x.Id, x.Name)).Append((EqPresets.CustomId, "自定义")).ToList();
        var rows = (items.Count + PresetColumns - 1) / PresetColumns;
        for (var c = 0; c < PresetColumns; c++) PresetGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        for (var r = 0; r < rows; r++) PresetGrid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

        for (var i = 0; i < items.Count; i++)
        {
            var (id, name) = items[i];
            var btn = new Button
            {
                Content = name,
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Padding = new Thickness(0, 6, 0, 6),
                FontSize = 12.5,
            };
            if (id == EqPresets.CustomId)
            {
                // 「自定义」只表示当前状态：拖动任意推子就会选中它
                ToolTipService.SetToolTip(btn, "拖动下方推子即为自定义");
            }
            else
            {
                var preset = EqPresets.GetById(id);
                btn.Click += (_, _) => Commit(_eq.WithPreset(preset));
            }
            Grid.SetRow(btn, i / PresetColumns);
            Grid.SetColumn(btn, i % PresetColumns);
            PresetGrid.Children.Add(btn);
            _presetButtons.Add((id, btn));
        }
    }

    private void RenderPresetButtons(TrackFerry.Desktop.Design.TrackFerryPalette p)
    {
        var activeId = EqPresets.FindById(_eq.PresetId)?.Id ?? EqPresets.CustomId;
        foreach (var (id, btn) in _presetButtons)
        {
            var active = id == activeId;
            btn.Background = new SolidColorBrush(active ? WithAlpha(p.Stone, 36) : Color.FromArgb(0, 0, 0, 0));
            btn.BorderBrush = new SolidColorBrush(active ? p.Stone : p.Line);
            btn.Foreground = new SolidColorBrush(active ? p.Stone : p.Ink2);
            btn.FontWeight = active ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal;
            if (id == EqPresets.CustomId) btn.IsHitTestVisible = false;
        }
    }

    // ---------- 推子 ----------

    private void BuildFaders()
    {
        for (var i = 0; i < EqPresets.BandCount; i++)
        {
            var idx = i;
            FadersGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            var col = new Grid { RowSpacing = 6 };
            col.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            col.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
            col.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

            var value = new TextBlock { FontSize = 11, HorizontalAlignment = HorizontalAlignment.Center };
            var slider = new Slider
            {
                Orientation = Orientation.Vertical,
                Minimum = EqPresets.MinGainDb,
                Maximum = EqPresets.MaxGainDb,
                StepFrequency = 0.5,
                IsThumbToolTipEnabled = false,
                HorizontalAlignment = HorizontalAlignment.Center,
            };
            SliderWheel.SetStep(slider, 0.5);
            ToolTipService.SetToolTip(slider, $"{EqPresets.FrequencyLabels[idx]} Hz · 双击归零");
            slider.ValueChanged += (_, e) =>
            {
                if (_syncing) return;
                Commit(_eq.WithBand(idx, (float)e.NewValue));
            };
            slider.DoubleTapped += (_, _) => slider.Value = 0;
            var label = new TextBlock { Text = EqPresets.FrequencyLabels[idx], FontSize = 11, HorizontalAlignment = HorizontalAlignment.Center };

            Grid.SetRow(slider, 1);
            Grid.SetRow(label, 2);
            col.Children.Add(value);
            col.Children.Add(slider);
            col.Children.Add(label);
            Grid.SetColumn(col, idx);
            FadersGrid.Children.Add(col);

            _faders[idx] = slider;
            _faderValues[idx] = value;
            _faderLabels[idx] = label;
        }
    }

    private void RenderFaderLabels(TrackFerry.Desktop.Design.TrackFerryPalette p)
    {
        for (var i = 0; i < EqPresets.BandCount; i++)
        {
            var g = _eq.GainsDb[i];
            _faderValues[i].Text = Math.Abs(g) < 0.05f ? "0" : g.ToString("+0.#;-0.#");
            _faderValues[i].Foreground = new SolidColorBrush(Math.Abs(g) < 0.05f ? p.Ink3 : p.Ink);
            _faderLabels[i].Foreground = new SolidColorBrush(p.Ink3);
        }
    }

    // ---------- 专业音频调校 ----------

    private void RenderAdvancedValues()
    {
        PreampValue.Text = FormatDb(_eq.PreampDb);
        BassValue.Text = _eq.BassBoost < 0.005f ? "关" : $"{_eq.BassBoost * 100:0}%";
        WidthValue.Text = _eq.StereoWidth < 0.005f ? "原样" : $"{_eq.StereoWidth * 100:0}%";
        var bal = (int)Math.Round(_eq.Balance * 100);
        BalanceValue.Text = bal == 0 ? "居中" : bal < 0 ? $"左 {-bal}%" : $"右 {bal}%";
    }

    private void OnAdvancedSliderChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_syncing || !IsLoaded) return;
        Commit(_eq with
        {
            PreampDb = (float)PreampSlider.Value,
            BassBoost = (float)(BassSlider.Value / 100.0),
            StereoWidth = (float)(WidthSlider.Value / 100.0),
            Balance = (float)(BalanceSlider.Value / 100.0),
            Bypassed = false,
        });
    }

    private void OnAutoPreampToggled(object sender, RoutedEventArgs e)
    {
        if (_syncing || !IsLoaded) return;
        Commit(_eq with { AutoPreamp = AutoPreampSwitch.IsOn });
    }

    private void OnAdvancedToggleClick(object sender, RoutedEventArgs e)
    {
        var show = AdvancedPanel.Visibility != Visibility.Visible;
        AdvancedPanel.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
        AdvancedToggleText.Text = show ? "收起" : "展开";
    }

    // ---------- 标题行 ----------

    private void OnEnableToggled(object sender, RoutedEventArgs e)
    {
        if (_syncing || !IsLoaded) return;
        Commit(_eq with { Enabled = EnableSwitch.IsOn, Bypassed = false });
    }

    private void OnCompareClick(object sender, RoutedEventArgs e) =>
        Commit(_eq with { Bypassed = !_eq.Bypassed });

    private void RenderCompareButton(TrackFerry.Desktop.Design.TrackFerryPalette p)
    {
        var on = _eq.Bypassed;
        CompareButton.Content = on ? "听调音效果" : "原声对比";
        CompareButton.Background = new SolidColorBrush(on ? WithAlpha(p.Stone, 36) : Color.FromArgb(0, 0, 0, 0));
        CompareButton.BorderBrush = new SolidColorBrush(on ? p.Stone : p.Line);
        CompareButton.Foreground = new SolidColorBrush(on ? p.Stone : p.Ink2);
    }

    private void OnResetClick(object sender, RoutedEventArgs e) =>
        Commit(EqSettings.Flat with { Enabled = _eq.Enabled });

    private void OnBackdropTapped(object sender, TappedRoutedEventArgs e) => Close();
    private void OnCloseClick(object sender, RoutedEventArgs e) => Close();

    // ---------- 频响曲线 ----------

    private void OnCurveSizeChanged(object sender, SizeChangedEventArgs e) => DrawCurve();

    private void DrawCurve()
    {
        var w = CurveCanvas.ActualWidth;
        var h = CurveCanvas.ActualHeight;
        if (w < 40 || h < 40) return;
        var p = _services.ThemeManager.CurrentPalette;
        CurveCanvas.Children.Clear();

        var scale = XamlRoot?.RasterizationScale ?? 1;
        var stroke = WindowMaterial.Stroke(1, scale);
        var mid = WindowMaterial.LineCenter(h / 2, stroke, scale);
        CurveCanvas.Children.Add(new Line { X1 = 0, X2 = w, Y1 = mid, Y2 = mid, Stroke = new SolidColorBrush(p.Line), StrokeThickness = stroke });

        var active = _eq.IsActive;
        var count = EqPresets.BandCount;
        // 推子列等宽，曲线的点对准每列中线，和下面的推子上下对齐
        var colW = w / count;
        var pts = new Point[count];
        for (var i = 0; i < count; i++)
        {
            var g = active ? _eq.GainsDb[i] : 0f;
            var y = mid - g / EqPresets.MaxGainDb * (h / 2 - 4);
            pts[i] = new Point(colW * (i + 0.5), y);
        }

        var line = new PathFigure { StartPoint = pts[0] };
        var fill = new PathFigure { StartPoint = new Point(pts[0].X, mid), IsClosed = true };
        fill.Segments.Add(new LineSegment { Point = pts[0] });
        for (var i = 0; i < count - 1; i++)
        {
            var p0 = i > 0 ? pts[i - 1] : pts[i];
            var p1 = pts[i];
            var p2 = pts[i + 1];
            var p3 = i + 2 < count ? pts[i + 2] : p2;
            var c1 = new Point(p1.X + (p2.X - p0.X) / 6, p1.Y + (p2.Y - p0.Y) / 6);
            var c2 = new Point(p2.X - (p3.X - p1.X) / 6, p2.Y - (p3.Y - p1.Y) / 6);
            line.Segments.Add(new BezierSegment { Point1 = c1, Point2 = c2, Point3 = p2 });
            fill.Segments.Add(new BezierSegment { Point1 = c1, Point2 = c2, Point3 = p2 });
        }
        fill.Segments.Add(new LineSegment { Point = new Point(pts[^1].X, mid) });

        var color = active ? p.Stone : p.Ink3;
        var fillGeom = new PathGeometry();
        fillGeom.Figures.Add(fill);
        CurveCanvas.Children.Add(new Microsoft.UI.Xaml.Shapes.Path { Data = fillGeom, Fill = new SolidColorBrush(WithAlpha(color, 28)) });
        var lineGeom = new PathGeometry();
        lineGeom.Figures.Add(line);
        CurveCanvas.Children.Add(new Microsoft.UI.Xaml.Shapes.Path
        {
            Data = lineGeom,
            Stroke = new SolidColorBrush(color),
            StrokeThickness = WindowMaterial.Stroke(2, scale),
            StrokeLineJoin = PenLineJoin.Round,
        });
    }

    private static Color WithAlpha(Color c, byte a) => Color.FromArgb(a, c.R, c.G, c.B);

    private static string FormatDb(float db) => Math.Abs(db) < 0.05f ? "0 dB" : $"{db:+0.0;-0.0} dB";
}
