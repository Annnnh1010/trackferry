using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Navigation;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.System;

namespace TrackFerry.Desktop.Pages;

/// <summary>
/// 登录 TrackFerry。参数为 "gate" 时是整窗登录界面（没有有效令牌），登录成功后进主界面；
/// 否则是「更多 → 连接服务器」里换服务器、重新登录。
/// </summary>
public sealed partial class ConnectionPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private bool _asGate;
    private string _probedUrl = string.Empty;
    private bool _busy;

    public ConnectionPage()
    {
        InitializeComponent();
        BrandImage.Source = BrandAssets.FishMark();
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        _asGate = e.Parameter as string == "gate";
        if (_asGate) ShowModeIntent();
        ConnectionContentGrid.Padding = _asGate
            ? new Thickness(24, 24, 24, 28)
            : new Thickness(24, 24, 24, (_services.MainWindow?.PlayerBarInset ?? 88) + 28);
        if (!_asGate)
        {
            TitleText.Text = "连接服务器";
            SubtitleText.Text = "换一台服务器，或重新登录";
        }

        var saved = _services.LoadSavedServerConfig();
        if (saved is not null)
        {
            if (string.IsNullOrWhiteSpace(LanUrlBox.Text) && !string.IsNullOrWhiteSpace(saved.LanUrl))
                LanUrlBox.Text = saved.LanUrl;
            if (!string.IsNullOrWhiteSpace(saved.WanUrl))
            {
                WanUrlBox.Text = saved.WanUrl;
                ShowWan();
            }
        }

        if (!string.IsNullOrWhiteSpace(LanUrlBox.Text)) _ = ProbeAsync(LanUrlBox.Text.Trim());
        await ScanServersAsync();
    }

    internal void ShowModeIntent()
    {
        ExperienceIntent.Visibility = Visibility.Visible;
        ExperienceIntent.Content = _services.MainWindow?.OpenExperienceAfterLogin == true ? "登录后选择使用模式 · 取消" : "使用模式";
    }

    private void OnModeIntent(object sender, RoutedEventArgs args)
    {
        if (_services.MainWindow is not { } window) return;
        window.OpenExperienceAfterLogin = !window.OpenExperienceAfterLogin;
        ShowModeIntent();
    }

    private async Task ScanServersAsync()
    {
        SearchingPanel.Visibility = Visibility.Visible;
        try
        {
            var found = await _services.CoreRepository.DiscoverLanServersAsync();
            DiscoveredServersList.ItemsSource = found;
            FoundPanel.Visibility = found.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
            // 只找到一台、地址还空着：直接填上
            if (found.Count == 1 && string.IsNullOrWhiteSpace(LanUrlBox.Text))
            {
                LanUrlBox.Text = found[0].LanUrl;
                await ProbeAsync(found[0].LanUrl);
            }
        }
        catch
        {
            FoundPanel.Visibility = Visibility.Collapsed;
        }
        finally
        {
            SearchingPanel.Visibility = Visibility.Collapsed;
        }
    }

    private async void OnDiscoveredServerClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is DiscoveredServer srv)
        {
            LanUrlBox.Text = srv.LanUrl;
            await ProbeAsync(srv.LanUrl);
            AdminPasswordBox.Focus(FocusState.Programmatic);
        }
    }

    private async void OnAddressLostFocus(object sender, RoutedEventArgs e)
    {
        var url = LanUrlBox.Text.Trim();
        if (!string.IsNullOrWhiteSpace(url)) await ProbeAsync(url);
    }

    /// <summary>看服务器在不在、要不要用户名、是不是还没设密码；同一地址只问一次。</summary>
    private async Task ProbeAsync(string url)
    {
        if (string.Equals(url, _probedUrl, StringComparison.OrdinalIgnoreCase)) return;
        _probedUrl = url;
        var probe = await _services.CoreRepository.ProbeServerStatusAsync(url);
        if (!string.Equals(url, _probedUrl, StringComparison.OrdinalIgnoreCase)) return;
        if (!probe.Reachable)
        {
            _probedUrl = string.Empty;
            Say(string.IsNullOrWhiteSpace(probe.Error) ? "连不上这个地址，确认服务器开着、地址和端口没写错。" : probe.Error);
            return;
        }
        SetupPasswordBanner.Visibility = probe.SetupRequired ? Visibility.Visible : Visibility.Collapsed;
        Say(probe.SetupRequired ? string.Empty : $"已找到 {probe.InstanceName}");
    }

    private void OnShowWanClick(object sender, RoutedEventArgs e) => ShowWan();

    private void ShowWan()
    {
        WanUrlBox.Visibility = Visibility.Visible;
        ShowWanBtn.Visibility = Visibility.Collapsed;
    }

    private void OnPasswordKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter)
        {
            e.Handled = true;
            OnConnectServerClick(sender, new RoutedEventArgs());
        }
    }

    private async void OnConnectServerClick(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        var lanUrl = LanUrlBox.Text.Trim();
        var wanUrl = WanUrlBox.Text.Trim();
        var username = UsernameBox.Text.Trim();
        var password = AdminPasswordBox.Password;

        if (string.IsNullOrWhiteSpace(lanUrl) && string.IsNullOrWhiteSpace(wanUrl))
        {
            Say("先填服务器地址。");
            return;
        }
        if (string.IsNullOrWhiteSpace(password))
        {
            Say("请输入密码。");
            return;
        }

        SetBusy(true, "正在登录…");
        try
        {
            var cfg = new ServerEndpointConfig(
                ServerId: string.Empty,
                InstanceName: "TrackFerry Server",
                LanUrl: lanUrl,
                WanUrl: wanUrl,
                DeviceToken: null);
            var (route, msg, setupRequired) = await _services.ConnectServerAsync(
                cfg, password, string.IsNullOrWhiteSpace(username) ? null : username);
            if (setupRequired)
            {
                SetupPasswordBanner.Visibility = Visibility.Visible;
                Say(string.Empty);
                return;
            }
            if (route is NetworkRouteKind.LanDirect or NetworkRouteKind.WanHttps)
            {
                AdminPasswordBox.Password = string.Empty;
                SetupPasswordBanner.Visibility = Visibility.Collapsed;
                Say(string.Empty);
                Done();
                return;
            }
            Say(msg);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void OnSetupPasswordClick(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        var lanUrl = LanUrlBox.Text.Trim();
        var wanUrl = WanUrlBox.Text.Trim();
        var setupCode = SetupCodeBox.Text.Trim();
        var password = SetupPasswordBox.Password;
        var confirm = SetupConfirmPasswordBox.Password;

        if (string.IsNullOrWhiteSpace(lanUrl) && string.IsNullOrWhiteSpace(wanUrl)) { Say("先填服务器地址。"); return; }
        if (string.IsNullOrWhiteSpace(setupCode)) { Say("请输入启动码，在服务器的启动日志里。"); return; }
        if (password.Length < 8) { Say("管理密码至少 8 位。"); return; }
        if (!string.Equals(password, confirm, StringComparison.Ordinal)) { Say("两次输入的密码不一样。"); return; }

        SetBusy(true, "正在设置密码…");
        try
        {
            var cfg = new ServerEndpointConfig(
                ServerId: string.Empty,
                InstanceName: "TrackFerry Server",
                LanUrl: lanUrl,
                WanUrl: wanUrl,
                DeviceToken: null);
            var (route, msg) = await _services.SetupAndConnectServerAsync(cfg, setupCode, password);
            if (route is NetworkRouteKind.LanDirect or NetworkRouteKind.WanHttps)
            {
                SetupPasswordBanner.Visibility = Visibility.Collapsed;
                SetupCodeBox.Text = string.Empty;
                SetupPasswordBox.Password = string.Empty;
                SetupConfirmPasswordBox.Password = string.Empty;
                Say(string.Empty);
                Done();
                return;
            }
            Say(msg);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private void Done()
    {
        if (_asGate)
        {
            _services.MainWindow?.HideLoginGate();
        }
        else
        {
            _services.MainWindow?.ShowToast("已连接");
            _services.MainWindow?.NavigateToSection("home");
        }
    }

    private void SetBusy(bool busy, string? text = null)
    {
        _busy = busy;
        LoginBtn.IsEnabled = !busy;
        LoginRing.IsActive = busy;
        LoginRing.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
        LoginBtnText.Text = busy ? text ?? "正在登录…" : "登录";
    }

    private void Say(string text)
    {
        ConnectionStatusText.Text = text;
        ConnectionStatusText.Visibility = string.IsNullOrWhiteSpace(text) ? Visibility.Collapsed : Visibility.Visible;
    }
}
