using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Pages;

public sealed partial class ConsoleHubPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private string _parentLabel = "更多";
    private string _parentRoute = "more";

    public ConsoleHubPage()
    {
        InitializeComponent();
        XiaomiIconImg.Source = BrandAssets.SourceIcon("xiaomi");
    }

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        var route = e.Parameter as string ?? "more";
        var routeParts = route.Split(':', 2, StringSplitOptions.TrimEntries);
        var tab = routeParts[0];
        _parentRoute = routeParts.Length == 2 && routeParts[1].Equals("settings", StringComparison.OrdinalIgnoreCase)
            ? "settings"
            : "more";
        _parentLabel = _parentRoute == "settings" ? "设置" : "更多";
        if (string.IsNullOrWhiteSpace(tab) || tab == "more")
        {
            ShowMoreIndex();
        }
        else
        {
            SelectTab(tab);
        }
    }

    private async Task RefreshSummariesAsync()
    {
        var speakers = await _services.ApiClient.GetSpeakersAsync();
        var online = speakers.Count(s => string.Equals(s.Presence, "online", StringComparison.OrdinalIgnoreCase));
        SpeakersStateBadge.Text = speakers.Count == 0 ? "未同步" : $"{online}/{speakers.Count} 在线";
        SpeakersAlertDot.Visibility = online == 0 ? Visibility.Visible : Visibility.Collapsed;

        var flows = await _services.ApiClient.GetRecentFlowsAsync();
        if (flows.Count > 0)
        {
            var latest = flows[0];
            var source = latest.MatchedSource == "library" ? "曲库" : SourceNames.Of(latest.MatchedSource);
            FlowSummaryText.Text = $"上次点歌「{latest.SpokenText}」 · {source} · {latest.TotalMs} ms";
        }

        ConnectionSummaryText.Text = _services.ApiClient.IsSandbox
            ? "还没连接服务器"
            : $"已连接 {_services.ApiClient.BaseUrl}";
    }

    public void ShowMoreIndex()
    {
        if (!_services.CanUseHomeControl)
        {
            SelectTab("settings");
            return;
        }
        MoreIndexView.Visibility = Visibility.Visible;
        SubPageHost.Visibility = Visibility.Collapsed;
        _ = RefreshSummariesAsync();
    }

    public void SelectTab(string tab)
    {
        if (!_services.CanUseHomeControl && tab is not ("downloads" or "partners")) tab = "settings";
        var (title, pageType) = tab switch
        {
            "speakers" => ("音箱", typeof(SpeakersPage)),
            "tv" => ("电视和投放", typeof(TvCastPage)),
            "flow" => ("流转", typeof(FlowPage)),
            "say" => ("怎么说", typeof(SayPage)),
            "downloads" => ("离线下载与缓存", typeof(DownloadsPage)),
            "connection" => ("连接服务器", typeof(ConnectionPage)),
            "partners" => ("同路人", typeof(PartnersPage)),
            "diagnostics" => ("诊断日志", typeof(DiagnosticsPage)),
            _ => (_services.IsLocalPlayer ? "播放与账号" : "设置", typeof(SettingsPage))
        };

        if (!HubFrame.Navigate(pageType, title)) return;
        HubFrame.BackStack.Clear();
        MoreIndexView.Visibility = Visibility.Collapsed;
        SubPageHost.Visibility = Visibility.Visible;
    }

    private void OnHubNavigated(object sender, NavigationEventArgs e)
    {
        ParentTitleText.Text = _parentLabel;
        SubPageTitleText.Text = e.Parameter as string ?? "设置";
        ClaimLink.Visibility = e.Content is PartnersPage ? Visibility.Visible : Visibility.Collapsed;
        TrackFerry.CoreBridge.Diagnostics.DiagLog.I("页面", $"{ParentTitleText.Text} / {SubPageTitleText.Text}");
    }

    private void OnMoreItemClick(object sender, RoutedEventArgs e)
    {
        if (sender is Microsoft.UI.Xaml.Controls.Primitives.ButtonBase btn && btn.Tag is string tab)
        {
            SelectTab(tab);
        }
    }

    private void OnBackClick(object sender, RoutedEventArgs e)
    {
        if (_services.IsLocalPlayer)
        {
            if (HubFrame.Content is SettingsPage) _services.MainWindow?.NavigateToSection("home");
            else SelectTab("settings");
            return;
        }
        if (_parentRoute == "settings")
        {
            _services.MainWindow?.NavigateToSection("console", "settings");
            return;
        }
        ShowMoreIndex();
    }

    internal void RefreshModeChoice()
    {
        if (HubFrame.Content is SettingsPage settings) settings.RefreshModeChoice();
    }
}
