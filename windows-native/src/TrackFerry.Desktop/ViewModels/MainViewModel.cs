using CommunityToolkit.Mvvm.ComponentModel;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.ViewModels;

/// <summary>
/// 主窗口视图模型：管理三栏自适应断点、右侧队列/歌词双抽屉、内外网链路状态灯与主题快切。
/// </summary>
public sealed partial class MainViewModel : ObservableObject
{
    private readonly AppServices _services = AppServices.Instance;

    [ObservableProperty] private string _selectedNavTag = "immersive";
    [ObservableProperty] private bool _isRightDrawerOpen = true;
    [ObservableProperty] private bool _isDrawerShowingLyrics;
    [ObservableProperty] private bool _isImmersiveFullScreen;
    [ObservableProperty] private string _routeStatusText = "免登录演示模式";
    [ObservableProperty] private NetworkRouteKind _currentRoute = NetworkRouteKind.SandboxOffline;
    [ObservableProperty] private string _themeLabel = DesignTokens.Night.Label;
    [ObservableProperty] private string _globalSearchQuery = string.Empty;

    public MainViewModel()
    {
        RefreshRouteStatus();
        _services.RouteManager.RouteChanged += (_, _) => RefreshRouteStatus();
        _services.ThemeManager.ThemeChanged += (_, preset) =>
        {
            ThemeLabel = DesignTokens.ForPreset(preset).Label;
        };
    }

    public void RefreshRouteStatus()
    {
        CurrentRoute = _services.RouteManager.CurrentRoute;
        RouteStatusText = _services.RouteManager.StatusSummary;
    }

    public void ToggleQueueDrawer()
    {
        if (IsRightDrawerOpen && !IsDrawerShowingLyrics)
        {
            IsRightDrawerOpen = false;
        }
        else
        {
            IsDrawerShowingLyrics = false;
            IsRightDrawerOpen = true;
        }
    }

    public void ToggleLyricsDrawer()
    {
        if (IsRightDrawerOpen && IsDrawerShowingLyrics)
        {
            IsRightDrawerOpen = false;
        }
        else
        {
            IsDrawerShowingLyrics = true;
            IsRightDrawerOpen = true;
        }
    }
}
