using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Services;
using Windows.UI;

namespace TrackFerry.Desktop.Controls;

public sealed partial class ThemePanelControl : UserControl
{
    private sealed record PresetMeta(ThemePreset Preset, string Label, string Note, Color[] Swatches);

    private static PresetMeta BuildMeta(ThemePreset preset, string note)
    {
        var p = DesignTokens.ForPreset(preset);
        return new PresetMeta(preset, p.Label, note, new[] { p.Bg, p.Stone, p.Teal });
    }

    private static readonly PresetMeta[] LightCards =
    {
        BuildMeta(ThemePreset.Mist, "清透青灰水雾"),
        BuildMeta(ThemePreset.Paper, "温润护眼暖纸"),
    };

    private static readonly PresetMeta[] DarkCards =
    {
        BuildMeta(ThemePreset.Night, "深青静谧江面"),
        BuildMeta(ThemePreset.Obsidian, "纯粹高对比玄墨"),
    };

    private readonly AppServices _services = AppServices.Instance;

    public bool IsOpen => Visibility == Visibility.Visible;
    public event EventHandler? ThemeSelectionChanged;

    public ThemePanelControl()
    {
        InitializeComponent();
    }

    public void Open()
    {
        Visibility = Visibility.Visible;
        RefreshVisuals();
    }

    public void Close() => Visibility = Visibility.Collapsed;

    public void RefreshVisuals()
    {
        var tm = _services.ThemeManager;
        var p = tm.CurrentPalette;

        var primaryFill = Application.Current?.Resources["TfPrimaryFillBrush"] as Brush ?? new SolidColorBrush(p.Stone);
        var transparent = new SolidColorBrush(Microsoft.UI.Colors.Transparent);

        void StyleSeg(Button btn, bool active)
        {
            btn.Background = active ? primaryFill : transparent;
            btn.BorderBrush = transparent;
            btn.BorderThickness = new Thickness(0);
            btn.Foreground = new SolidColorBrush(active ? (p.IsDark ? p.Bg : Microsoft.UI.Colors.White) : p.Ink2);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetItemStatus(btn, active ? "已选择" : "");
        }

        StyleSeg(ModeSystemBtn, tm.Mode == ThemeModePreference.System);
        StyleSeg(ModeLightBtn, tm.Mode == ThemeModePreference.Light);
        StyleSeg(ModeDarkBtn, tm.Mode == ThemeModePreference.Dark);

        StyleSeg(BackdropAcrylicBtn, tm.Backdrop == WindowBackdropPreference.Acrylic);
        StyleSeg(BackdropMicaBtn, tm.Backdrop == WindowBackdropPreference.Mica);
        StyleSeg(BackdropSolidBtn, tm.Backdrop == WindowBackdropPreference.Solid);

        var currentLabel = DesignTokens.ForPreset(tm.CurrentPreset).Label;
        ModeHintText.Text = tm.Mode == ThemeModePreference.System
            ? $"跟随系统 · 当前「{currentLabel}」"
            : $"固定{(p.IsDark ? "深色" : "浅色")} · 当前「{currentLabel}」";

        BuildCards(LightPresetsGrid, LightCards, tm.LightPreset, tm.CurrentPreset);
        BuildCards(DarkPresetsGrid, DarkCards, tm.DarkPreset, tm.CurrentPreset);
    }

    private void BuildCards(Grid host, PresetMeta[] items, ThemePreset preferredForTone, ThemePreset livePreset)
    {
        var p = _services.ThemeManager.CurrentPalette;
        host.Children.Clear();

        for (var i = 0; i < items.Length; i++)
        {
            var meta = items[i];
            var isLive = meta.Preset == livePreset;
            var isPreferred = meta.Preset == preferredForTone;

            var dots = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 5 };
            foreach (var c in meta.Swatches)
            {
                dots.Children.Add(new Ellipse
                {
                    Width = 13,
                    Height = 13,
                    Fill = new SolidColorBrush(c),
                    Stroke = new SolidColorBrush(p.Line),
                    StrokeThickness = WindowMaterial.Stroke(1, XamlRoot?.RasterizationScale ?? 1)
                });
            }

            var content = new StackPanel { Spacing = 8 };
            content.Children.Add(dots);
            content.Children.Add(new StackPanel
            {
                Spacing = 2,
                Children =
                {
                    new TextBlock { Text = meta.Label, FontSize = 13.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink) },
                    new TextBlock { Text = meta.Note, FontSize = 12, Foreground = new SolidColorBrush(p.Ink3) }
                }
            });

            var card = new Button
            {
                CornerRadius = new CornerRadius(12),
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                Padding = new Thickness(14, 12, 14, 12),
                Background = new SolidColorBrush(p.IsDark ? p.Bg : p.Elevated),
                BorderBrush = new SolidColorBrush(isLive ? p.Stone : (isPreferred ? Color.FromArgb(26, p.Ink.R, p.Ink.G, p.Ink.B) : p.Line)),
                BorderThickness = new Thickness(isLive ? 1.5 : 1),
                Content = content
            };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(card, meta.Label);
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetItemStatus(card, isLive ? "当前主题" : isPreferred ? "已选择" : "");
            var selectedIndex = i;
            card.Click += (_, _) =>
            {
                var keyboard = card.FocusState == FocusState.Keyboard;
                _services.MainWindow?.PickThemePreset(meta.Preset);
                if (keyboard && host.Children[selectedIndex] is Button selected) selected.Focus(FocusState.Keyboard);
                ThemeSelectionChanged?.Invoke(this, EventArgs.Empty);
            };

            Grid.SetColumn(card, i);
            host.Children.Add(card);
        }
    }

    private void OnModeSystemClick(object sender, RoutedEventArgs e)
    {
        _services.MainWindow?.SetThemeMode(ThemeModePreference.System);
    }

    private void OnModeLightClick(object sender, RoutedEventArgs e)
    {
        _services.MainWindow?.SetThemeMode(ThemeModePreference.Light);
    }

    private void OnModeDarkClick(object sender, RoutedEventArgs e)
    {
        _services.MainWindow?.SetThemeMode(ThemeModePreference.Dark);
    }

    private void OnBackdropAcrylicClick(object sender, RoutedEventArgs e)
    {
        _services.MainWindow?.SetWindowBackdrop(WindowBackdropPreference.Acrylic);
        RefreshVisuals();
    }

    private void OnBackdropMicaClick(object sender, RoutedEventArgs e)
    {
        _services.MainWindow?.SetWindowBackdrop(WindowBackdropPreference.Mica);
        RefreshVisuals();
    }

    private void OnBackdropSolidClick(object sender, RoutedEventArgs e)
    {
        _services.MainWindow?.SetWindowBackdrop(WindowBackdropPreference.Solid);
        RefreshVisuals();
    }

    private void OnBackdropTapped(object sender, TappedRoutedEventArgs e) => Close();
    private void OnCloseClick(object sender, RoutedEventArgs e) => Close();
}
