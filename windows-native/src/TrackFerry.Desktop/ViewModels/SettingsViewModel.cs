using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using TrackFerry.CoreBridge.Audio;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.ViewModels;

/// <summary>
/// 设置页本机状态视图模型：主题外观、WASAPI 输出与位完美采样率、ReplayGain、切歌淡化与托盘行为。
/// </summary>
public sealed partial class SettingsViewModel : ObservableObject
{
    private readonly AppServices _services = AppServices.Instance;

    [ObservableProperty] private ThemePreset _selectedTheme;
    [ObservableProperty] private AudioDeviceInfo? _selectedDevice;
    [ObservableProperty] private bool _isExclusiveMode;
    [ObservableProperty] private bool _autoSampleRateSwitch = true;
    [ObservableProperty] private ReplayGainMode _replayGainMode = ReplayGainMode.Track;
    [ObservableProperty] private int _crossfadeMs;
    [ObservableProperty] private bool _minimizeToTray = true;
    [ObservableProperty] private string _statusFeedback = string.Empty;

    public ObservableCollection<AudioDeviceInfo> AudioDevices { get; } = [];

    public SettingsViewModel()
    {
        _selectedTheme = _services.ThemeManager.CurrentPreset;
        _isExclusiveMode = _services.AudioEngine.OutputMode == WasapiOutputMode.ExclusiveBitPerfect;
        _autoSampleRateSwitch = _services.AudioEngine.AutoSampleRateSwitch;
        _replayGainMode = _services.AudioEngine.ReplayGainMode;
        _crossfadeMs = _services.AudioEngine.CrossfadeMs;
        _minimizeToTray = _services.MinimizeToTrayOnClose;

        RefreshAudioDevices();
    }

    public void RefreshAudioDevices()
    {
        AudioDevices.Clear();
        foreach (var dev in _services.AudioEngine.EnumerateDevices())
        {
            AudioDevices.Add(dev);
        }
        SelectedDevice = AudioDevices.FirstOrDefault(d => d.DeviceId == _services.AudioEngine.SelectedDeviceId)
                         ?? AudioDevices.FirstOrDefault(d => d.IsDefault)
                         ?? AudioDevices.FirstOrDefault();
    }

    public async Task ApplyAudioOutputAsync()
    {
        var mode = IsExclusiveMode ? WasapiOutputMode.ExclusiveBitPerfect : WasapiOutputMode.Shared;
        var ok = await _services.AudioEngine.ConfigureOutputAsync(
            SelectedDevice?.DeviceId,
            mode,
            AutoSampleRateSwitch);

        _services.AudioEngine.ReplayGainMode = ReplayGainMode;
        _services.AudioEngine.CrossfadeMs = CrossfadeMs;

        StatusFeedback = ok
            ? (IsExclusiveMode
                ? $"已启用 WASAPI 独占位完美输出 · {SelectedDevice?.FriendlyName ?? "默认设备"}"
                : $"已切换至 WASAPI 共享模式 · {SelectedDevice?.FriendlyName ?? "默认设备"}")
            : "独占模式被其他程序占用，已自动回退共享模式";
    }
}
