using Microsoft.UI.Xaml;
using Microsoft.Windows.AppLifecycle;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Services;
using Windows.ApplicationModel.Activation;

namespace TrackFerry.Desktop;

public partial class App : Application
{
    private MainWindow? _mainWindow;

    public App()
    {
        TrackFerry.CoreBridge.Diagnostics.DiagLog.Init(Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "TrackFerry", "diag"));
        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
            WriteCrashLog("AppDomain.UnhandledException", e.ExceptionObject as Exception);
        TaskScheduler.UnobservedTaskException += (_, e) =>
        {
            WriteCrashLog("TaskScheduler.UnobservedTaskException", e.Exception);
            e.SetObserved();
        };

        try
        {
            InitializeComponent();
        }
        catch (Exception ex)
        {
            WriteCrashLog("App.InitializeComponent", ex);
            throw;
        }

        UnhandledException += OnUnhandledException;
    }

    protected override async void OnLaunched(Microsoft.UI.Xaml.LaunchActivatedEventArgs args)
    {
        try
        {
            if (!TrackFerry.CoreBridge.Native.TfCoreNative.HasCompatiblePolicyContract)
            {
                var errorWindow = new Window { Title = "TrackFerry" };
                errorWindow.Content = new Microsoft.UI.Xaml.Controls.TextBlock
                {
                    Text = "TrackFerry 核心组件无法加载，请重新安装完整安装包。",
                    Margin = new Thickness(24),
                    TextWrapping = TextWrapping.Wrap,
                };
                errorWindow.Activate();
                return;
            }
            // T10：单实例注册与 JumpList 参数重定向，避免点击任务栏 JumpList 重复新开窗口
            var mainInstance = AppInstance.FindOrRegisterForKey("TrackFerry.Desktop.Main");
            if (!mainInstance.IsCurrent)
            {
                try
                {
                    await mainInstance.RedirectActivationToAsync(AppInstance.GetCurrent().GetActivatedEventArgs());
                }
                catch { }
                Exit();
                return;
            }
            mainInstance.Activated += OnAppInstanceActivated;

            AppServices.Instance.ThemeManager.ApplyPreset(
                AppServices.Instance.ThemeManager.ResolvePreset(),
                persistPreset: false);

            _mainWindow = new MainWindow();
            _mainWindow.Activate();

            var cmdLine = string.Join(" ", Environment.GetCommandLineArgs());

            // 未配置进连接页；已配置但暂时连不上保持真实离线态并后台定时重连；正式版不提供演示假数据入口
            var startup = await AppServices.Instance.InitOnLaunchAsync();
            if (startup == AppServices.StartupResolution.NeedsConnection)
            {
                _mainWindow.ShowLoginGate();
            }
            else if (startup == AppServices.StartupResolution.OfflineReconnectScheduled)
            {
                _mainWindow.ShowToast("服务器暂不可达，已保持离线状态并在后台尝试重连");
            }

            var updated = Environment.GetCommandLineArgs().Any(arg => string.Equals(arg, "/updated", StringComparison.OrdinalIgnoreCase));
            await _mainWindow.RestoreNativeUpdateAsync(updated);
            await HandleActionArgumentsAsync(cmdLine);
        }
        catch (Exception ex)
        {
            WriteCrashLog("App.OnLaunched", ex);
            throw;
        }
    }

    private void OnAppInstanceActivated(object? sender, AppActivationArguments e)
    {
        var rawArgs = e.Data is ILaunchActivatedEventArgs launch ? launch.Arguments : "";
        _mainWindow?.DispatcherQueue.TryEnqueue(async () =>
        {
            AppServices.Instance.ShowMainWindow();
            await HandleActionArgumentsAsync(rawArgs);
        });
    }

    private async Task HandleActionArgumentsAsync(string? rawArgs)
    {
        if (string.IsNullOrWhiteSpace(rawArgs)) return;
        if (rawArgs.Contains("--action=playpause", StringComparison.OrdinalIgnoreCase))
        {
            await AppServices.Instance.PlaybackStore.TogglePlayPauseAsync();
        }
        else if (rawArgs.Contains("--action=immersive", StringComparison.OrdinalIgnoreCase))
        {
            _mainWindow?.OpenImmersiveOverlay("lyrics");
        }
        else if (rawArgs.Contains("--action=experience", StringComparison.OrdinalIgnoreCase))
        {
            if (_mainWindow is not null) await _mainWindow.OpenExperienceDialogAsync();
        }
    }

    private void OnUnhandledException(object sender, Microsoft.UI.Xaml.UnhandledExceptionEventArgs e)
    {
        WriteCrashLog("Application.UnhandledException", e.Exception);
        e.Handled = true;
    }

    private static void WriteCrashLog(string stage, Exception? ex)
    {
        try
        {
            var path = Path.Combine(AppContext.BaseDirectory, "startup.log");
            TrackFerry.CoreBridge.Diagnostics.DiagLog.Crash(stage, ex);
            var msg = $"[{DateTimeOffset.Now:yyyy-MM-dd HH:mm:ss}] [{stage}] {ex}\n\n";
            File.AppendAllText(path, msg);
        }
        catch
        {
            // 忽略写日志异常
        }
    }
}
