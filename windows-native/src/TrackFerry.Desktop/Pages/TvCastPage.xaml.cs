using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Pages;

public sealed partial class TvCastPage : Page
{
    private readonly AppServices _services = AppServices.Instance;

    public TvCastPage()
    {
        InitializeComponent();
        Loaded += async (_, _) =>
        {
            _services.ThemeManager.ThemeChanged -= OnThemeChanged;
            _services.ThemeManager.ThemeChanged += OnThemeChanged;
            await RefreshAllAsync(rescan: false);
        };
        Unloaded += (_, _) => _services.ThemeManager.ThemeChanged -= OnThemeChanged;
    }

    private void OnThemeChanged(object? sender, Design.ThemePreset preset)
        => DispatcherQueue.TryEnqueue(async () => await RefreshAllAsync(rescan: false));

    private async Task RefreshAllAsync(bool rescan)
    {
        var palette = _services.ThemeManager.CurrentPalette;
        var canManage = _services.CanSettings;
        PairPanel.Visibility = canManage ? Visibility.Visible : Visibility.Collapsed;

        var tvs = await _services.ApiClient.GetTvDevicesAsync();
        TvListStack.Children.Clear();
        if (tvs.Count == 0)
        {
            TvListStack.Children.Add(new TextBlock
            {
                Text = "尚未配对电视端。打开电视上的 TrackFerry TV 应用，输入屏幕上显示的 6 位配对码即可接入。",
                FontSize = 12.5,
                Foreground = new SolidColorBrush(palette.Ink3),
                Margin = new Thickness(4, 4, 0, 4)
            });
        }

        foreach (var tv in tvs)
        {
            var card = new Border
            {
                CornerRadius = new CornerRadius(16),
                Background = new SolidColorBrush(_services.ThemeManager.GetCardGlassColor()),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1),
                Padding = new Thickness(18, 14, 18, 14)
            };

            var stack = new StackPanel { Spacing = 10 };

            var header = new Grid { ColumnSpacing = 12 };
            header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var status = tv.Online ? "在线" : "离线";
            var playing = string.IsNullOrWhiteSpace(tv.CurrentTitle) ? "空闲" : $"正在放：{tv.CurrentTitle} - {tv.CurrentArtist}";
            var info = new StackPanel { Spacing = 3 };
            info.Children.Add(new TextBlock { Text = $"{tv.Name}（{status}）", FontSize = 15.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) });
            info.Children.Add(new TextBlock { Text = $"{playing} · 音量 {tv.Volume}% · 配对于 {tv.PairedAt}", FontSize = 12, Foreground = new SolidColorBrush(palette.Ink2) });

            var manageBtns = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, VerticalAlignment = VerticalAlignment.Center };
            manageBtns.Visibility = canManage ? Visibility.Visible : Visibility.Collapsed;
            var renameBox = new TextBox { PlaceholderText = "新名称", Text = tv.Name, Width = 140, Visibility = Visibility.Collapsed };
            var confirmRenameBtn = new Button { Content = "保存", CornerRadius = new CornerRadius(9), Padding = new Thickness(10, 5, 10, 5), Visibility = Visibility.Collapsed };
            var renameBtn = new Button { Content = "改名", CornerRadius = new CornerRadius(9), Padding = new Thickness(10, 5, 10, 5), Background = new SolidColorBrush(Colors.Transparent), BorderBrush = new SolidColorBrush(palette.Line), BorderThickness = new Thickness(1) };
            renameBtn.Click += (_, _) =>
            {
                renameBox.Visibility = Visibility.Visible;
                confirmRenameBtn.Visibility = Visibility.Visible;
                renameBtn.Visibility = Visibility.Collapsed;
            };
            confirmRenameBtn.Click += async (_, _) =>
            {
                if (!string.IsNullOrWhiteSpace(renameBox.Text))
                {
                    var res = await _services.ApiClient.RenameTvDeviceAsync(tv.Id, renameBox.Text);
                    TvFeedbackText.Text = res.Message;
                    await RefreshAllAsync(false);
                }
            };

            var revokeBtn = new Button { Content = "撤销配对", CornerRadius = new CornerRadius(9), Padding = new Thickness(10, 5, 10, 5), Background = new SolidColorBrush(Colors.Transparent), BorderBrush = new SolidColorBrush(palette.Line), BorderThickness = new Thickness(1), Foreground = new SolidColorBrush(palette.Bad) };
            revokeBtn.Click += async (_, _) =>
            {
                var confirm = new ContentDialog
                {
                    Title = $"撤销「{tv.Name}」配对？",
                    Content = "撤销后该电视需要重新扫码或输入 6 位码配对才能接收投屏播放。",
                    PrimaryButtonText = "确认撤销",
                    CloseButtonText = "取消",
                    XamlRoot = XamlRoot
                };
                if (await confirm.ShowAsync() != ContentDialogResult.Primary) return;
                var res = await _services.ApiClient.RevokeTvDeviceAsync(tv.Id);
                TvFeedbackText.Text = res.Message;
                await RefreshAllAsync(false);
            };

            manageBtns.Children.Add(renameBox);
            manageBtns.Children.Add(confirmRenameBtn);
            manageBtns.Children.Add(renameBtn);
            manageBtns.Children.Add(revokeBtn);
            Grid.SetColumn(manageBtns, 1);

            header.Children.Add(info);
            header.Children.Add(manageBtns);
            stack.Children.Add(header);

            // 遥控与音量行
            var ctrlRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, VerticalAlignment = VerticalAlignment.Center };
            var prevBtn = new Button { Content = "上一首", CornerRadius = new CornerRadius(9), Padding = new Thickness(10, 5, 10, 5) };
            prevBtn.Click += async (_, _) => TvFeedbackText.Text = (await _services.ApiClient.SendTvCommandAsync(tv.Id, "previous")).Message;

            var toggleBtn = new Button { Content = tv.Phase == "playing" ? "暂停" : "播放", CornerRadius = new CornerRadius(9), Padding = new Thickness(12, 5, 12, 5) };
            toggleBtn.Click += async (_, _) =>
            {
                TvFeedbackText.Text = (await _services.ApiClient.SendTvCommandAsync(tv.Id, tv.Phase == "playing" ? "pause" : "play")).Message;
                await RefreshAllAsync(false);
            };

            var nextBtn = new Button { Content = "下一首", CornerRadius = new CornerRadius(9), Padding = new Thickness(10, 5, 10, 5) };
            nextBtn.Click += async (_, _) => TvFeedbackText.Text = (await _services.ApiClient.SendTvCommandAsync(tv.Id, "next")).Message;

            var stopBtn = new Button { Content = "停止", CornerRadius = new CornerRadius(9), Padding = new Thickness(10, 5, 10, 5) };
            stopBtn.Click += async (_, _) =>
            {
                TvFeedbackText.Text = (await _services.ApiClient.SendTvCommandAsync(tv.Id, "stop")).Message;
                await RefreshAllAsync(false);
            };

            var volLabel = new TextBlock { Text = $"音量 {tv.Volume}%", FontSize = 12, Foreground = new SolidColorBrush(palette.Ink2), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(8, 0, 0, 0) };
            var volSlider = new Slider { Minimum = 0, Maximum = 100, Value = tv.Volume, Width = 110, VerticalAlignment = VerticalAlignment.Center };
            volSlider.PointerCaptureLost += async (_, _) =>
            {
                var v = (int)Math.Round(volSlider.Value);
                volLabel.Text = $"音量 {v}%";
                TvFeedbackText.Text = (await _services.ApiClient.SendTvCommandAsync(tv.Id, "volume", v)).Message;
            };

            ctrlRow.Children.Add(prevBtn);
            ctrlRow.Children.Add(toggleBtn);
            ctrlRow.Children.Add(nextBtn);
            ctrlRow.Children.Add(stopBtn);
            ctrlRow.Children.Add(volLabel);
            ctrlRow.Children.Add(volSlider);
            stack.Children.Add(ctrlRow);

            card.Child = stack;
            TvListStack.Children.Add(card);
        }

        var casts = await _services.ApiClient.GetCastDevicesAsync(rescan);
        CastListStack.Children.Clear();
        if (casts.Count == 0)
        {
            CastListStack.Children.Add(new TextBlock
            {
                Text = "暂未发现局域网 DLNA / Chromecast 设备，可点击右上角「重新扫描」。",
                FontSize = 12.5,
                Foreground = new SolidColorBrush(palette.Ink3),
                Margin = new Thickness(4, 4, 0, 4)
            });
        }

        foreach (var cast in casts)
        {
            var card = new Border
            {
                CornerRadius = new CornerRadius(16),
                Background = new SolidColorBrush(_services.ThemeManager.GetCardGlassColor()),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1),
                Padding = new Thickness(18, 12, 18, 12)
            };

            var grid = new Grid();
            var info = new StackPanel { Spacing = 3 };
            info.Children.Add(new TextBlock { Text = $"{cast.Name} [{cast.Kind.ToUpperInvariant()}]", FontSize = 15, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) });
            info.Children.Add(new TextBlock { Text = $"{cast.Model} · {(cast.Online ? "在线可投放" : "当前离线")}", FontSize = 12, Foreground = new SolidColorBrush(palette.Ink2) });

            var toggle = new ToggleSwitch
            {
                IsOn = cast.Enabled,
                OnContent = "已启用投放",
                OffContent = "已停用",
                IsEnabled = canManage,
                HorizontalAlignment = HorizontalAlignment.Right,
                VerticalAlignment = VerticalAlignment.Center
            };
            toggle.Toggled += async (_, _) =>
            {
                var res = await _services.ApiClient.ToggleCastDeviceAsync(cast.Id, toggle.IsOn);
                TvFeedbackText.Text = res.Message;
            };

            grid.Children.Add(info);
            grid.Children.Add(toggle);
            card.Child = grid;
            CastListStack.Children.Add(card);
        }
    }

    private async void OnRescanClick(object sender, RoutedEventArgs e)
    {
        TvFeedbackText.Text = "正在扫描局域网 DLNA / Chromecast 设备...";
        await RefreshAllAsync(rescan: true);
        TvFeedbackText.Text = "局域网投放设备扫描完成。";
    }

    private async void OnPairTvClick(object sender, RoutedEventArgs e)
    {
        var res = await _services.ApiClient.PairTvByCodeAsync(PairCodeBox.Text, TvAliasBox.Text);
        TvFeedbackText.Text = res.Message;
        if (res.Ok)
        {
            PairCodeBox.Text = string.Empty;
            TvAliasBox.Text = string.Empty;
            await RefreshAllAsync(false);
        }
    }
}
