using Microsoft.UI.Dispatching;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Diagnostics;
using TrackFerry.Desktop.Services;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace TrackFerry.Desktop.Pages;

/// <summary>诊断日志页：最新在上，复制 / 导出 / 清空，上次闪退单独一块。</summary>
public sealed partial class DiagnosticsPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private readonly DispatcherQueue _ui;
    private bool _refreshQueued;

    public DiagnosticsPage()
    {
        InitializeComponent();
        _ui = DispatcherQueue.GetForCurrentThread();
        Loaded += (_, _) =>
        {
            DiagLog.Changed += OnLogChanged;
            Refresh();
        };
        Unloaded += (_, _) => DiagLog.Changed -= OnLogChanged;
    }

    private void OnLogChanged(object? sender, EventArgs e)
    {
        if (_refreshQueued) return;
        _refreshQueued = true;
        _ui.TryEnqueue(() =>
        {
            _refreshQueued = false;
            Refresh();
        });
    }

    private void Refresh()
    {
        var entries = DiagLog.Snapshot();
        var problems = entries.Count(e => e.Level >= DiagLevel.Warn);
        SummaryText.Text = entries.Count == 0
            ? "记录闪退、播放和网络报错，不含账号密码"
            : $"本次运行 {entries.Count} 条，其中警告和错误 {problems} 条 · 不含账号密码";

        EntryList.Items.Clear();
        for (var i = entries.Count - 1; i >= 0; i--) EntryList.Items.Add(BuildRow(entries[i]));
        EmptyText.Visibility = entries.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

        var crash = DiagLog.LastCrash();
        CrashCard.Visibility = string.IsNullOrWhiteSpace(crash) ? Visibility.Collapsed : Visibility.Visible;
        if (!string.IsNullOrWhiteSpace(crash))
        {
            var lines = crash.Split('\n', StringSplitOptions.RemoveEmptyEntries);
            CrashHeadText.Text = lines.Length > 1 ? $"{lines[0]} · {lines[1].Trim()}" : lines.FirstOrDefault() ?? string.Empty;
            CrashBodyText.Text = crash.TrimEnd();
        }
    }

    private static UIElement BuildRow(DiagEntry e)
    {
        var levelBrush = e.Level switch
        {
            DiagLevel.Crash or DiagLevel.Error => Res("TfBadBrush"),
            DiagLevel.Warn => Res("TfStoneBrush"),
            _ => Res("TfInk3Brush"),
        };
        var grid = new Grid { ColumnSpacing = 12 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(104) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(40) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

        var time = new TextBlock { Text = e.TimeText, FontSize = 12, FontFamily = new FontFamily("Consolas"), Foreground = Res("TfInk3Brush"), VerticalAlignment = VerticalAlignment.Top };
        var level = new TextBlock { Text = e.LevelLabel, FontSize = 12, FontWeight = FontWeights.SemiBold, Foreground = levelBrush };
        var tag = new TextBlock { Text = e.Tag, FontSize = 12, Foreground = Res("TfInk2Brush") };
        var msg = new TextBlock { Text = e.Message, FontSize = 12, TextWrapping = TextWrapping.Wrap, IsTextSelectionEnabled = true, Foreground = Res("TfInkBrush") };
        Grid.SetColumn(level, 1);
        Grid.SetColumn(tag, 2);
        Grid.SetColumn(msg, 3);
        grid.Children.Add(time);
        grid.Children.Add(level);
        grid.Children.Add(tag);
        grid.Children.Add(msg);
        return grid;
    }

    private static Brush Res(string key) => (Brush)Application.Current.Resources[key];

    private string BuildExport() => BuildExport(_services);

    /// <summary>导出全文（设置页的「导出本机日志」也用这个）。</summary>
    public static string BuildExport(AppServices services)
    {
        var _services = services;
        var store = _services.PlaybackStore;
        var extra = new List<KeyValuePair<string, string>>
        {
            new("版本", $"v{NativeAppUpdater.InstalledVersion}"),
            new("服务器", _services.ApiClient.IsSandbox ? "未连接（沙盒）" : "已连接"),
            new("输出", store.ActiveOutputTarget.Name),
            new("音频引擎", _services.AudioEngine.IsNativeBackend
                ? (_services.AudioEngine.IsExclusiveModeActive ? "原生 WASAPI · 独占" : "原生 WASAPI · 共享")
                : "系统播放器"),
            new("当前歌曲", store.CurrentTrack is { } t ? $"{t.Title} — {t.ArtistName}" : "无"),
        };
        return DiagLog.ExportText(extra);
    }

    private void OnMarkClick(object sender, RoutedEventArgs e)
    {
        var store = _services.PlaybackStore;
        DiagLog.W("此刻", $"用户标记：这时候有问题 · 输出 {store.ActiveOutputTarget.Name} · 歌曲 {(store.CurrentTrack is { } t ? $"{t.Title} — {t.ArtistName}" : "无")} · 进度 {store.DisplayedPositionSeconds:0.0}s · 播放中 {store.IsPlaying}");
        SummaryText.Text = "已记下这一刻，接着点「导出文件」发给开发者";
    }

    private void OnOpenFolderClick(object sender, RoutedEventArgs e)
    {
        var dir = DiagLog.Directory;
        if (string.IsNullOrEmpty(dir) || !Directory.Exists(dir))
        {
            SummaryText.Text = "日志文件夹还不存在";
            return;
        }
        try { System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("explorer.exe", $"\"{dir}\"") { UseShellExecute = true }); }
        catch (Exception ex) { DiagLog.W("诊断", "打不开日志文件夹", ex); SummaryText.Text = dir; }
    }

    private async void OnExportClick(object sender, RoutedEventArgs e)
    {
        try
        {
            var hwnd = _services.MainWindow is not null ? WindowNative.GetWindowHandle(_services.MainWindow) : IntPtr.Zero;
            if (hwnd == IntPtr.Zero) return;
            var picker = new FileSavePicker { SuggestedFileName = $"trackferry-诊断-{DateTime.Now:yyyyMMdd-HHmm}" };
            InitializeWithWindow.Initialize(picker, hwnd);
            picker.FileTypeChoices.Add("文本", new List<string> { ".txt" });
            var file = await picker.PickSaveFileAsync();
            if (file is null) return;
            await File.WriteAllTextAsync(file.Path, BuildExport());
            SummaryText.Text = $"已导出到 {file.Path}";
        }
        catch (Exception ex)
        {
            DiagLog.W("诊断", "导出失败", ex);
            SummaryText.Text = $"导出失败：{ex.Message}";
        }
    }

    private void OnClearClick(object sender, RoutedEventArgs e)
    {
        DiagLog.Clear();
        CrashBodyText.Visibility = Visibility.Collapsed;
        CrashToggleText.Text = "展开";
    }

    private void OnCrashToggleClick(object sender, RoutedEventArgs e)
    {
        var show = CrashBodyText.Visibility != Visibility.Visible;
        CrashBodyText.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
        CrashToggleText.Text = show ? "收起" : "展开";
    }
}
