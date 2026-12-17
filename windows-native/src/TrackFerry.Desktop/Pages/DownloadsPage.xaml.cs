using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Pages;

public sealed partial class DownloadsPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private long _limitBytes = 8L * 1024 * 1024 * 1024;
    private bool _initializing;

    public DownloadsPage()
    {
        InitializeComponent();
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        await RefreshAsync();
    }

    private async Task RefreshAsync()
    {
        _initializing = true;
        try
        {
            MediaPathText.Text = _services.CoreRepository.MediaRoot;
            var status = await _services.ActiveRepository.GetCachePoolStatusAsync();
            _limitBytes = status.LimitBytes;
            var usedGb = status.UsedBytes / (1024.0 * 1024.0 * 1024.0);
            var limitGb = Math.Max(0.5, status.LimitBytes / (1024.0 * 1024.0 * 1024.0));
            CacheUsageText.Text = $"已使用 {usedGb:0.00} GB / {limitGb:0.#} GB · 共 {status.CachedTrackCount} 首已缓存";
            CacheUsageBar.Value = Math.Clamp(usedGb / limitGb * 100.0, 0, 100);
            WifiOnlySwitch.IsOn = status.WifiOnlyLossless;

            DownloadsListView.ItemsSource = await _services.ActiveRepository.GetDownloadTasksAsync();
        }
        finally
        {
            _initializing = false;
        }
    }

    private async void OnChooseFolder(object sender, RoutedEventArgs e)
    {
        if (_services.MainWindow is not { } window) return;
        try
        {
            var picker = new global::Windows.Storage.Pickers.FolderPicker();
            picker.FileTypeFilter.Add("*");
            WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(window));
            if (await picker.PickSingleFolderAsync() is { } folder) await ChangeFolderAsync(folder.Path);
        }
        catch (Exception) { window.ShowToast("无法打开目录，请检查访问权限"); }
    }

    private async void OnResetFolder(object sender, RoutedEventArgs e) => await ChangeFolderAsync(null);

    private async Task ChangeFolderAsync(string? parent)
    {
        try
        {
            await Task.Run(() => _services.CoreRepository.SetMediaFolder(parent));
            await RefreshAsync();
            _services.MainWindow?.ShowToast("已更新保存位置");
        }
        catch (Exception) { _services.MainWindow?.ShowToast("无法写入所选目录，请检查可用空间和权限"); }
    }

    private async void OnWifiOnlyToggled(object sender, RoutedEventArgs e)
    {
        if (_initializing) return;
        await _services.ActiveRepository.UpdateCachePolicyAsync(_limitBytes, WifiOnlySwitch.IsOn);
    }

    private async void OnClearCacheClick(object sender, RoutedEventArgs e)
    {
        await _services.ActiveRepository.ClearCachePoolAsync();
        await RefreshAsync();
    }
}
