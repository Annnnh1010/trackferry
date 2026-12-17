using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Documents;
using Microsoft.UI.Xaml.Media;
using TrackFerry.Desktop.Services;
using Windows.Graphics;

namespace TrackFerry.Desktop;

public sealed partial class MainWindow
{
    private bool _nativeUpdateDialogOpen;
    private string _reminderVersion = "";
    private bool _reminderIsServer;

    private void OnNativeUpdaterChanged(object? sender, EventArgs e) =>
        DispatcherQueue.TryEnqueue(RefreshNativeUpdateSurfaces);

    private void RefreshNativeUpdateSurfaces()
    {
        var update = _services.NativeUpdates;
        var signedIn = _services.LiveApiClient is not null && LoginGateHost.Visibility != Visibility.Visible;
        var required = signedIn && _services.RouteManager.MinClientProtocol > 1;
        NativeUpdateGate.Visibility = required ? Visibility.Visible : Visibility.Collapsed;
        if (required)
        {
            var p = _services.ThemeManager.CurrentPalette;
            NativeUpdateGateFish.Source ??= BrandAssets.Load("brand/fish-mark.png");
            NativeUpdateGate.Background = new LinearGradientBrush
            {
                StartPoint = new global::Windows.Foundation.Point(0.5, 0),
                EndPoint = new global::Windows.Foundation.Point(0.5, 1),
                GradientStops =
                {
                    new GradientStop { Color = p.WaterTop, Offset = 0 },
                    new GradientStop { Color = p.Bg, Offset = 0.62 },
                },
            };
        }
        foreach (var accelerator in RootShell.KeyboardAccelerators) accelerator.IsEnabled = !required;
        var status = update.Status;
        _reminderIsServer = _services.CanSettings && status?.Server.Newer == true;
        _reminderVersion = (_reminderIsServer ? status?.Server.Latest : status?.App.Version) ?? "";
        var show = signedIn && !required && _currentSection == "home" && _reminderVersion != "" &&
            (_reminderIsServer || update.HasAppUpdate) && !NativeAppUpdater.IsReminderDismissed(_reminderIsServer, _reminderVersion);
        NativeUpdateReminder.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
        if (show)
        {
            NativeUpdateReminderText.Text = _reminderIsServer ? $"服务端可以升到 {_reminderVersion}" : $"新版 {_reminderVersion} 到港了";
            NativeUpdateReminderAction.Content = _reminderIsServer ? "查看" : "更新";
        }
    }

    private async void OnNativeUpdateReminderClick(object sender, RoutedEventArgs e)
    {
        if (_reminderIsServer) NavigateToSection("settings");
        else await ShowAppUpdateAsync();
    }

    private void OnDismissNativeUpdateReminder(object sender, RoutedEventArgs e)
    {
        NativeAppUpdater.DismissReminder(_reminderIsServer, _reminderVersion);
        NativeUpdateReminder.Visibility = Visibility.Collapsed;
    }

    private async void OnRequiredNativeUpdateClick(object sender, RoutedEventArgs e) => await ShowAppUpdateAsync();

    private void OnChooseDifferentUpdateServerClick(object sender, RoutedEventArgs e)
    {
        _services.HandleTokenRevoked("请连接另一台服务端");
        _services.ClearSavedServerConfig();
        ShowLoginGate();
    }

    internal async Task ShowAppUpdateAsync()
    {
        if (_nativeUpdateDialogOpen) return;
        var updater = _services.NativeUpdates;
        _nativeUpdateDialogOpen = true;
        var palette = _services.ThemeManager.CurrentPalette;
        static global::Windows.UI.Color A(global::Windows.UI.Color c, byte a) => global::Windows.UI.Color.FromArgb(a, c.R, c.G, c.B);
        var root = new StackPanel { Spacing = 16, Width = 440 };

        // 头部：鱼徽 + 「从 → 到」，版本号做大
        var head = new Grid { ColumnSpacing = 16 };
        head.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        head.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        head.Children.Add(new Border
        {
            Width = 56,
            Height = 56,
            CornerRadius = new CornerRadius(16),
            Background = new SolidColorBrush(palette.WaterTop),
            Child = new Image { Source = BrandAssets.Load("brand/fish-mark.png"), Width = 38, Height = 38 },
        });
        var headText = new StackPanel { Spacing = 2, VerticalAlignment = VerticalAlignment.Center };
        var kicker = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        kicker.Children.Add(new TextBlock { Text = "新版到港", FontSize = 12.5, Foreground = new SolidColorBrush(palette.Ink3), VerticalAlignment = VerticalAlignment.Center });
        kicker.Children.Add(new Border
        {
            CornerRadius = new CornerRadius(5),
            Padding = new Thickness(6, 0, 6, 1),
            BorderBrush = new SolidColorBrush(palette.Stone),
            BorderThickness = new Thickness(1),
            VerticalAlignment = VerticalAlignment.Center,
            Child = new TextBlock { Text = "BETA", FontSize = 10, FontWeight = Microsoft.UI.Text.FontWeights.Bold, CharacterSpacing = 80, Foreground = new SolidColorBrush(palette.Stone) },
        });
        headText.Children.Add(kicker);
        var version = new TextBlock { FontSize = 24, FontWeight = Microsoft.UI.Text.FontWeights.Bold, CharacterSpacing = -10, Foreground = new SolidColorBrush(palette.Ink) };
        var size = new TextBlock { FontSize = 12.5, Foreground = new SolidColorBrush(palette.Ink3) };
        headText.Children.Add(version);
        headText.Children.Add(size);
        Grid.SetColumn(headText, 1);
        head.Children.Add(headText);
        root.Children.Add(head);

        // 更新说明：浅底卡片，默认三行，可展开
        var notes = new TextBlock { FontSize = 13, LineHeight = 21, Foreground = new SolidColorBrush(palette.Ink2), TextWrapping = TextWrapping.Wrap };
        var expand = new HyperlinkButton { Padding = new Thickness(0), FontSize = 12.5, Foreground = new SolidColorBrush(palette.Stone) };
        var notesBody = new StackPanel { Spacing = 6 };
        notesBody.Children.Add(new ScrollViewer { Content = notes, MaxHeight = 220, VerticalScrollBarVisibility = ScrollBarVisibility.Auto });
        notesBody.Children.Add(expand);
        var notesScroll = new Border
        {
            CornerRadius = new CornerRadius(14),
            Padding = new Thickness(16, 12, 16, 10),
            Background = new SolidColorBrush(A(palette.Ink, 0x0A)),
            BorderBrush = new SolidColorBrush(palette.Line),
            BorderThickness = new Thickness(1),
            Child = notesBody,
        };
        root.Children.Add(notesScroll);

        // 进度：细条 + 一行状态
        var progress = new ProgressBar { Minimum = 0, Maximum = 100, Height = 4, CornerRadius = new CornerRadius(2), Foreground = new SolidColorBrush(palette.Stone), Background = new SolidColorBrush(A(palette.Ink, 0x14)) };
        var state = new TextBlock { FontSize = 12.5, Foreground = new SolidColorBrush(palette.Ink2), TextWrapping = TextWrapping.Wrap };
        var proxy = new HyperlinkButton { Content = "连不上 GitHub？去设置代理", Padding = new Thickness(0), FontSize = 12.5, Foreground = new SolidColorBrush(palette.Stone) };
        var progressBox = new StackPanel { Spacing = 8 };
        progressBox.Children.Add(progress);
        progressBox.Children.Add(state);
        progressBox.Children.Add(proxy);
        root.Children.Add(progressBox);
        root.Children.Add(new TextBlock
        {
            Text = "原生客户端还在公测，可能有不稳定的地方。更新会自动保存播放队列，装好后接着放。",
            FontSize = 11.5,
            LineHeight = 18,
            TextWrapping = TextWrapping.Wrap,
            Foreground = new SolidColorBrush(palette.Ink3),
        });

        var dialog = new ContentDialog
        {
            XamlRoot = RootShell.XamlRoot,
            RequestedTheme = palette.IsDark ? ElementTheme.Dark : ElementTheme.Light,
            Foreground = new SolidColorBrush(palette.Ink),
            BorderBrush = new SolidColorBrush(palette.Line),
            CornerRadius = new CornerRadius(22),
            CloseButtonText = "稍后",
            DefaultButton = ContentDialogButton.Primary,
            Content = root,
        };
        dialog.Resources["AccentButtonBackground"] = new SolidColorBrush(palette.Stone);
        dialog.Resources["AccentButtonBackgroundPointerOver"] = new SolidColorBrush(A(palette.Stone, 0xE6));
        dialog.Resources["AccentButtonBackgroundPressed"] = new SolidColorBrush(A(palette.Stone, 0xCC));
        dialog.Resources["AccentButtonForeground"] = new SolidColorBrush(palette.Bg);
        dialog.Resources["AccentButtonForegroundPointerOver"] = new SolidColorBrush(palette.Bg);
        dialog.Resources["AccentButtonForegroundPressed"] = new SolidColorBrush(palette.Bg);
        proxy.Click += (_, _) =>
        {
            dialog.Hide();
            NavigateToSection("settings");
        };
        var expanded = false;
        expand.Click += (_, _) => { expanded = !expanded; Render(); };
        void Render()
        {
            var current = updater.Status;
            var transfer = updater.Transfer;
            var asset = current?.App;
            var target = string.IsNullOrEmpty(transfer.Version) ? asset?.Version : transfer.Version;
            version.Text = string.IsNullOrWhiteSpace(target)
                ? $"v{NativeAppUpdater.InstalledVersion}"
                : $"v{NativeAppUpdater.InstalledVersion}  →  v{target.TrimStart('v')}";
            size.Text = asset?.Size > 0 ? $"安装包 {NativeAppUpdater.Megabytes(asset.Size)} · 下载完再装，不打断播放" : "下载完再装，不打断播放";
            state.Text = NativeAppUpdater.TransferText(transfer);
            var releaseUnavailable = transfer.ErrorCode == "release_unreachable";
            proxy.Visibility = releaseUnavailable && _services.CanSettings ? Visibility.Visible : Visibility.Collapsed;
            if (releaseUnavailable && !_services.CanSettings) state.Text += "，请管理员处理";
            progress.Visibility = transfer.Stage is NativeAppUpdater.Stage.Preparing or NativeAppUpdater.Stage.Download or NativeAppUpdater.Stage.Verifying
                ? Visibility.Visible : Visibility.Collapsed;
            progress.IsIndeterminate = transfer.Total <= 0;
            progress.Value = transfer.Total > 0 ? Math.Clamp(100.0 * transfer.Done / transfer.Total, 0, 100) : 0;
            var hasNotes = !string.IsNullOrWhiteSpace(current?.Server.Notes);
            notesScroll.Visibility = hasNotes ? Visibility.Visible : Visibility.Collapsed;
            expand.Content = expanded ? "收起" : "看完整更新说明";
            state.Visibility = state.Text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
            if (hasNotes) RenderUpdateMarkdown(notes, current!.Server.Notes!, expanded ? int.MaxValue : 3);
            dialog.PrimaryButtonText = transfer.Stage switch
            {
                NativeAppUpdater.Stage.Preparing or NativeAppUpdater.Stage.Download or NativeAppUpdater.Stage.Verifying => "后台下载",
                NativeAppUpdater.Stage.Ready => "立即安装",
                NativeAppUpdater.Stage.Installing => "",
                NativeAppUpdater.Stage.Failed => transfer.Message.Contains("已保存进度", StringComparison.Ordinal) ? "继续下载" : "重新下载",
                _ => "开始更新",
            };
        }
        EventHandler changed = (_, _) => DispatcherQueue.TryEnqueue(Render);
        dialog.PrimaryButtonClick += async (sender, args) =>
        {
            var stage = updater.Transfer.Stage;
            if (stage is NativeAppUpdater.Stage.Preparing or NativeAppUpdater.Stage.Download or NativeAppUpdater.Stage.Verifying) return;
            args.Cancel = true;
            if (stage == NativeAppUpdater.Stage.Ready)
            {
                var deferral = args.GetDeferral();
                try
                {
                    var position = _appWindow.Position;
                    var size = _appWindow.Size;
                    var serverId = _services.RouteManager.CurrentConfig?.ServerId ?? "";
                    var playback = await _services.PlaybackStore.CaptureForUpdateAsync(NativeAppUpdater.PendingOrder);
                    var point = new NativeAppUpdater.RestorePoint("", serverId, position.X, position.Y,
                        size.Width, size.Height, playback);
                    if (await updater.LaunchInstallerAsync(point)) _services.ExitApplication();
                }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException or ObjectDisposedException)
                {
                    state.Text = "播放队列保存失败，请稍后重试";
                }
                finally { deferral.Complete(); }
            }
            else _ = updater.StartAsync();
        };
        updater.Changed += changed;
        try { Render(); await dialog.ShowAsync(); }
        finally { updater.Changed -= changed; _nativeUpdateDialogOpen = false; }
    }

    internal async Task RestoreNativeUpdateAsync(bool relaunched)
    {
        if (NativeAppUpdater.ReadRestorePoint() is not { } state) return;
        if (!relaunched || state.Version != NativeAppUpdater.InstalledVersion)
        {
            ShowToast("上次更新没有完成，打开设置的「版本与更新」可以重试。");
            return;
        }
        if (state.Width > 0 && state.Height > 0)
        {
            var bounds = new RectInt32(state.X, state.Y, state.Width, state.Height);
            var area = Microsoft.UI.Windowing.DisplayArea.GetFromRect(bounds, Microsoft.UI.Windowing.DisplayAreaFallback.Nearest).WorkArea;
            var width = Math.Min(bounds.Width, area.Width);
            var height = Math.Min(bounds.Height, area.Height);
            _appWindow.MoveAndResize(new RectInt32(Math.Clamp(bounds.X, area.X, area.X + area.Width - width),
                Math.Clamp(bounds.Y, area.Y, area.Y + area.Height - height), width, height));
        }
        if (state.ServerId == (_services.RouteManager.CurrentConfig?.ServerId ?? ""))
        {
            var order = File.Exists(NativeAppUpdater.PendingOrder) ? NativeAppUpdater.PendingOrder : null;
            try { await _services.PlaybackStore.RestoreAfterUpdateAsync(state.Playback, order); }
            catch (IOException) { ShowToast("新版已安装，播放队列暂时无法恢复。"); }
        }
        NativeAppUpdater.CompleteRestore();
        ShowToast($"已更新到 {state.Version}");
    }

    internal static void RenderUpdateMarkdown(TextBlock output, string source, int lineLimit = int.MaxValue)
    {
        output.Inlines.Clear();
        foreach (var row in source.Split('\n').Where(static line => !string.IsNullOrWhiteSpace(line)).Take(lineLimit))
        {
            var text = row.Trim();
            var heading = text.StartsWith('#');
            if (heading) text = text.TrimStart('#', ' ');
            if (text.StartsWith("- ", StringComparison.Ordinal) || text.StartsWith("* ", StringComparison.Ordinal)) text = "• " + text[2..];
            var parts = text.Split("**", StringSplitOptions.None);
            for (var index = 0; index < parts.Length; index++)
            {
                var run = new Run { Text = parts[index].Replace("`", "", StringComparison.Ordinal) };
                if (heading || index % 2 == 1) run.FontWeight = Microsoft.UI.Text.FontWeights.SemiBold;
                output.Inlines.Add(run);
            }
            output.Inlines.Add(new LineBreak());
        }
    }
}
