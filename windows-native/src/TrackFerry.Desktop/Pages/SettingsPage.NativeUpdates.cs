using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Pages;

public sealed partial class SettingsPage
{
    private void OnNativeUpdateStatusChanged(object? sender, EventArgs args) =>
        DispatcherQueue.TryEnqueue(RenderNativeUpdateVersion);

    private void RenderNativeUpdateVersion()
    {
        var updater = _services.NativeUpdates;
        var status = updater.Status;
        NativeAppVersionText.Text = $"v{NativeAppUpdater.InstalledVersion}";
        var serverVersion = status?.Server.Current ?? _lastSnap?.CurrentVersion;
        NativeServerVersionText.Text = string.IsNullOrWhiteSpace(serverVersion) ? "尚未连接" : $"v{serverVersion.TrimStart('v')}";
        UpdateProxyPanel.Visibility = _services.CanSettings ? Visibility.Visible : Visibility.Collapsed;
        if (status is null) return;

        var appText = NativeAppUpdater.TransferText(updater.Transfer);
        NativeAppPhaseText.Text = appText.Length > 0 ? appText : updater.HasAppUpdate
            ? $"有新版本 {status.App.Version}" + (status.App.Size > 0 ? $" · {NativeAppUpdater.Megabytes(status.App.Size)}" : "")
            : "已是最新";
        NativeAppUpdateButton.Visibility = updater.HasAppUpdate || updater.Transfer.Stage != NativeAppUpdater.Stage.Idle
            ? Visibility.Visible : Visibility.Collapsed;
        NativeAppUpdateButton.Content = updater.Transfer.Stage == NativeAppUpdater.Stage.Ready ? "立即安装" : "更新";
        PaintUpdateTile(NativeAppTile, NativeAppDot, updater.HasAppUpdate || updater.Transfer.Stage != NativeAppUpdater.Stage.Idle);

        var server = status.Server;
        NativeServerPhaseText.Text = server.Newer
            ? !_services.CanSettings ? "服务端有新版本，请管理员更新"
            : server.Installable ? $"有新版本 {server.Latest}"
            : server.Packaged ? "在飞牛应用中心更新" : server.Image is { Length: > 0 } ? "需要拉取新镜像" : $"有新版本 {server.Latest}"
            : "已是最新";
        InstallUpdateBtn.Visibility = _services.CanSettings && server.Newer && server.Installable
            ? Visibility.Visible : Visibility.Collapsed;
        InstallUpdateBtn.IsEnabled = !updater.ServerWorking;
        PaintUpdateTile(NativeServerTile, NativeServerDot, server.Newer);
        UpdateNotesText.Visibility = Visibility.Collapsed;
        NativeUpdateNotesButton.Visibility = server.Notes is { Length: > 0 } ? Visibility.Visible : Visibility.Collapsed;
        NativeUpdateLogsButton.Visibility = _services.CanSettings &&
            (server.Failed is { Length: > 0 } || server.Install?.Error is { Length: > 0 })
            ? Visibility.Visible : Visibility.Collapsed;
        var installed = server.Install;
        UpdateInstallProgressText.Text = updater.ServerNotice.Length > 0 && (installed is null || !updater.ServerWorking)
            ? updater.ServerNotice
            : installed is null ? "" : installed.Error is { Length: > 0 } ? "服务端更新失败，请查看运行日志"
            : FormatInstallPhaseText(installed.Phase, installed.Total > 0 ? (int)(installed.Done * 100 / installed.Total) : 0);
        UpdateInstallProgressText.Visibility = UpdateInstallProgressText.Text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        var imageHint = _services.CanSettings && server.Newer && !server.Installable && server.Image is { Length: > 0 };
        UpdateUpgradeHintText.Visibility = imageHint ? Visibility.Visible : Visibility.Collapsed;
        if (imageHint) UpdateUpgradeHintText.Text = "docker compose pull && docker compose up -d";
        var elapsed = Math.Max(0, (DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - server.CheckedAt) / 60000);
        NativeUpdateCheckTime.Text = server.CheckedAt == 0 ? "" : elapsed == 0 ? "最近检查：刚刚" : $"最近检查：{elapsed} 分钟前";
    }

    /// <summary>有新版本的那一块描一圈金边、点换成金色；已是最新就安安静静的绿点。</summary>
    private void PaintUpdateTile(Border tile, Microsoft.UI.Xaml.Shapes.Ellipse dot, bool attention)
    {
        var p = _services.ThemeManager.CurrentPalette;
        tile.BorderBrush = new SolidColorBrush(attention ? global::Windows.UI.Color.FromArgb(0x88, p.Stone.R, p.Stone.G, p.Stone.B) : p.Line);
        tile.Background = new SolidColorBrush(attention ? global::Windows.UI.Color.FromArgb(0x12, p.Stone.R, p.Stone.G, p.Stone.B) : p.Elevated);
        dot.Fill = new SolidColorBrush(attention ? p.Stone : p.Ok);
    }

    private async void OnNativeAppUpdateClick(object sender, RoutedEventArgs e)
    {
        if (_services.MainWindow is not null) await _services.MainWindow.ShowAppUpdateAsync();
    }

    private async void OnNativeUpdateNotesClick(object sender, RoutedEventArgs e)
    {
        if (_services.NativeUpdates.Status?.Server.Notes is not { Length: > 0 } markdown) return;
        var palette = _services.ThemeManager.CurrentPalette;
        var text = new TextBlock { TextWrapping = TextWrapping.Wrap, Foreground = new SolidColorBrush(palette.Ink) };
        MainWindow.RenderUpdateMarkdown(text, markdown);
        await AccountDialog("更新说明", new ScrollViewer { Content = text, MaxHeight = 420 }, palette).ShowAsync();
    }

    private async void OnNativeUpdateLogsClick(object sender, RoutedEventArgs e)
    {
        RuntimeLogsExpander.IsExpanded = true;
        var offset = RuntimeLogsExpander.TransformToVisual((UIElement)SettingsScroll.Content).TransformPoint(new global::Windows.Foundation.Point(0, 0));
        SettingsScroll.ChangeView(null, Math.Max(0, offset.Y - 12), null);
        await LoadRuntimeLogsAsync();
    }
}
