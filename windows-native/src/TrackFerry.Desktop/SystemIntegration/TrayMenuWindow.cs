using System.Runtime.InteropServices;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.State;
using TrackFerry.Desktop.Services;
using Windows.Graphics;
using WinRT.Interop;

namespace TrackFerry.Desktop.SystemIntegration;

/// <summary>
/// 托盘右键菜单：自绘的小窗口，跟主题走——顶部是正在放的歌和播放键，下面是带图标、快捷键提示和勾选状态的菜单项。
/// 点菜单外面、按 Esc 都会收起。
/// </summary>
public sealed class TrayMenuWindow : Window
{
    public sealed record Item(Controls.IconKind Icon, string Label, string? Hint, bool Checked, Action Invoke);

    private const double MenuWidth = 268;
    private const double HeaderHeight = 64;
    private const double TransportHeight = 46;
    private const double ItemHeight = 34;
    private const double SeparatorHeight = 9;
    private const double PadY = 6;

    private readonly AppServices _services = AppServices.Instance;
    private readonly IntPtr _hwnd;
    private readonly AppWindow _appWindow;
    private bool _shown;
    private Controls.PlayOrb? _playIcon;

    public TrayMenuWindow()
    {
        Title = "TrackFerry";
        ExtendsContentIntoTitleBar = true;
        _hwnd = WindowNative.GetWindowHandle(this);
        _appWindow = AppWindow.GetFromWindowId(Microsoft.UI.Win32Interop.GetWindowIdFromWindow(_hwnd));
        _appWindow.IsShownInSwitchers = false;
        if (_appWindow.Presenter is OverlappedPresenter op)
        {
            op.SetBorderAndTitleBar(true, false);
            op.IsResizable = false;
            op.IsMinimizable = false;
            op.IsMaximizable = false;
            op.IsAlwaysOnTop = true;
        }
        // 圆角、细边框交给系统画，和 Windows 11 的菜单一致
        var round = 2; // DWMWCP_ROUND
        DwmSetWindowAttribute(_hwnd, 33, ref round, sizeof(int));
        Activated += (_, e) =>
        {
            if (e.WindowActivationState == WindowActivationState.Deactivated && _shown) Hide();
        };
        Closed += (_, _) => DetachPlayback();
    }

    /// <summary>在鼠标位置弹出（贴着任务栏往上展开），内容每次按当前状态重建。</summary>
    public void ShowAt(int cursorX, int cursorY, IReadOnlyList<Item?> items)
    {
        DetachPlayback();
        var p = _services.ThemeManager.CurrentPalette;
        var material = _services.ThemeManager.Backdrop;
        try { SystemBackdrop = ThemeManager.CreateSystemBackdrop(material); } catch { SystemBackdrop = null; }
        var root = new Grid
        {
            RequestedTheme = p.IsDark ? ElementTheme.Dark : ElementTheme.Light,
            Background = new SolidColorBrush(p.SheetSolid with { A = SystemBackdrop is null ? (byte)255 : WindowMaterial.TrayAlpha(material, p.IsDark) }),
            Padding = new Thickness(6, PadY, 6, PadY)
        };
        root.KeyDown += (_, e) =>
        {
            if (e.Key == global::Windows.System.VirtualKey.Escape) Hide();
        };
        var stack = new StackPanel();
        root.Children.Add(stack);
        stack.Children.Add(BuildHeader(p));
        stack.Children.Add(BuildTransport(p));
        stack.Children.Add(Separator(p));

        double height = PadY * 2 + HeaderHeight + TransportHeight + SeparatorHeight;
        foreach (var item in items)
        {
            if (item is null)
            {
                stack.Children.Add(Separator(p));
                height += SeparatorHeight;
                continue;
            }
            stack.Children.Add(BuildItem(item, p));
            height += ItemHeight;
        }
        Content = root;

        var scale = Math.Max(1.0, Win32Interop.GetDpiForWindow(_hwnd) / 96.0);
        var w = (int)Math.Ceiling(MenuWidth * scale);
        var h = (int)Math.Ceiling((height + 2) * scale);
        var area = DisplayArea.GetFromPoint(new PointInt32(cursorX, cursorY), DisplayAreaFallback.Nearest).WorkArea;
        // 默认在鼠标左上方展开（任务栏在底部时最自然），放不下再翻到另一侧
        var x = cursorX - w;
        if (x < area.X) x = cursorX;
        var y = cursorY - h;
        if (y < area.Y) y = cursorY;
        x = Math.Clamp(x, area.X, Math.Max(area.X, area.X + area.Width - w));
        y = Math.Clamp(y, area.Y, Math.Max(area.Y, area.Y + area.Height - h));
        _appWindow.MoveAndResize(new RectInt32(x, y, w, h));
        _appWindow.Show(true);
        Activate();
        Win32Interop.SetForegroundWindow(_hwnd);
        _shown = true;
        _services.PlaybackStore.PropertyChanged += OnPlaybackChanged;
        _playIcon?.SetActive(_services.PlaybackStore.IsPlaying);
    }

    public void Hide()
    {
        DetachPlayback();
        _appWindow.Hide();
    }

    private void DetachPlayback()
    {
        _shown = false;
        _services.PlaybackStore.PropertyChanged -= OnPlaybackChanged;
        _playIcon = null;
    }

    private void OnPlaybackChanged(object? sender, System.ComponentModel.PropertyChangedEventArgs args)
    {
        if (args.PropertyName is not (nameof(PlaybackStore.IsPlaying) or nameof(PlaybackStore.CurrentTrack) or nameof(PlaybackStore.ActiveOutputTarget))) return;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (!_shown || _playIcon == null) return;
            _playIcon.SetActive(_services.PlaybackStore.IsPlaying);
            if (args.PropertyName != nameof(PlaybackStore.IsPlaying) && Content is Grid { Children: [StackPanel stack] })
                stack.Children[0] = BuildHeader(_services.ThemeManager.CurrentPalette);
        });
    }

    private FrameworkElement BuildHeader(Design.TrackFerryPalette p)
    {
        var store = _services.PlaybackStore;
        var t = store.CurrentTrack;
        var g = new Grid { Height = HeaderHeight, ColumnSpacing = 12, Padding = new Thickness(8, 8, 8, 6) };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        var cover = new Border
        {
            Width = 46,
            Height = 46,
            CornerRadius = new CornerRadius(8),
            Background = new SolidColorBrush(p.Elevated),
            Child = t is null
                ? new Image { Source = BrandAssets.AppTile(), Stretch = Stretch.UniformToFill }
                : new Image { Source = BrandAssets.CoverFor(t.CoverUri, t.AlbumTitle ?? t.Title), Stretch = Stretch.UniformToFill }
        };
        g.Children.Add(cover);
        var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
        info.Children.Add(new TextBlock
        {
            Text = t?.Title ?? "TrackFerry",
            FontSize = 14,
            FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
            Foreground = new SolidColorBrush(p.Ink),
            TextTrimming = TextTrimming.CharacterEllipsis
        });
        var output = store.ActiveOutputTarget;
        var sub = t is null ? "还没有在放的歌" : t.ArtistName;
        if (t is not null && output.Kind != CoreBridge.Models.OutputTargetKind.LocalDesktop) sub += $" · {output.Name}";
        info.Children.Add(new TextBlock
        {
            Text = sub,
            FontSize = 12,
            Foreground = new SolidColorBrush(p.Ink3),
            TextTrimming = TextTrimming.CharacterEllipsis
        });
        Grid.SetColumn(info, 1);
        g.Children.Add(info);
        return g;
    }

    private FrameworkElement BuildTransport(Design.TrackFerryPalette p)
    {
        var store = _services.PlaybackStore;
        var row = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            HorizontalAlignment = HorizontalAlignment.Center,
            Spacing = 14,
            Height = TransportHeight,
            Padding = new Thickness(0, 2, 0, 6)
        };
        _playIcon = new Controls.PlayOrb { Active = store.IsPlaying };
        row.Children.Add(RoundButton(new Controls.MorphIcon { Kind = Controls.IconKind.Previous, Size = 14, Foreground = new SolidColorBrush(p.Ink) }, "上一首", _services.BindingFor("global-prev").Label, () => _ = store.PreviousAsync()));
        row.Children.Add(RoundButton(_playIcon, store.IsPlaying ? "暂停" : "播放", _services.BindingFor("global-play").Label, () => _ = store.TogglePlayPauseAsync()));
        row.Children.Add(RoundButton(new Controls.MorphIcon { Kind = Controls.IconKind.Next, Size = 14, Foreground = new SolidColorBrush(p.Ink) }, "下一首", _services.BindingFor("global-next").Label, () => _ = store.NextAsync()));
        return row;
    }

    private bool HasShortcut(string shortcut) => _services.GlobalHotkeysEnabled &&
        _services.Hotkeys is { } hotkeys && !hotkeys.Conflicts.Contains(shortcut);

    private Button RoundButton(FrameworkElement glyph, string name, string shortcut, Action click)
    {
        var style = glyph is Controls.PlayOrb ? "TfPlayButtonStyle" : "TfIconButtonStyle";
        var button = new Button
        {
            Style = (Style)Application.Current.Resources[style],
            Width = 38,
            Height = 38,
            CornerRadius = new CornerRadius(19),
            Padding = new Thickness(0),
            Content = glyph
        };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(button, name);
        var showShortcut = HasShortcut(shortcut);
        if (showShortcut) Microsoft.UI.Xaml.Automation.AutomationProperties.SetAcceleratorKey(button, shortcut);
        ToolTipService.SetToolTip(button, showShortcut ? $"{name} ({shortcut})" : name);
        button.Click += (_, _) => click();
        return button;
    }

    private FrameworkElement BuildItem(Item item, Design.TrackFerryPalette p)
    {
        var hover = new SolidColorBrush(global::Windows.UI.Color.FromArgb(p.IsDark ? (byte)26 : (byte)14, p.Ink.R, p.Ink.G, p.Ink.B));
        var clear = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        var g = new Grid
        {
            Height = ItemHeight,
            Padding = new Thickness(10, 0, 10, 0),
            ColumnSpacing = 12,
            CornerRadius = new CornerRadius(6),
            Background = clear
        };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(18) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var icon = new Controls.MorphIcon
        {
            Kind = item.Icon,
            Size = 14,
            Active = item.Checked,
            Foreground = new SolidColorBrush(item.Checked ? p.Stone : p.Ink2),
            VerticalAlignment = VerticalAlignment.Center
        };
        g.Children.Add(icon);
        var label = new TextBlock
        {
            Text = item.Label,
            FontSize = 13,
            Foreground = new SolidColorBrush(p.Ink),
            VerticalAlignment = VerticalAlignment.Center,
            TextTrimming = TextTrimming.CharacterEllipsis
        };
        Grid.SetColumn(label, 1);
        g.Children.Add(label);
        FrameworkElement? right = item.Checked
            ? new FontIcon { Glyph = "", FontSize = 12, Foreground = new SolidColorBrush(p.Stone) }
            : item.Hint is { Length: > 0 } hint && HasShortcut(hint)
                ? new TextBlock { Text = hint, FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink3) }
                : null;
        if (right is not null)
        {
            right.VerticalAlignment = VerticalAlignment.Center;
            Grid.SetColumn(right, 2);
            g.Children.Add(right);
        }
        var toggle = item.Icon is Controls.IconKind.Lock or Controls.IconKind.Lyrics;
        g.PointerEntered += (_, _) => { g.Background = hover; if (!toggle) icon.SetActive(true); };
        g.PointerExited += (_, _) => { g.Background = clear; if (!toggle) icon.SetActive(false); };
        g.Tapped += (_, _) =>
        {
            Hide();
            item.Invoke();
        };
        return g;
    }

    private static FrameworkElement Separator(Design.TrackFerryPalette p) => new Border
    {
        Height = 1,
        Margin = new Thickness(8, 4, 8, 4),
        Background = new SolidColorBrush(p.Line)
    };

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int value, int size);
}
