using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Audio;

/// <summary>
/// 桌面音频引擎统一抽象（原生 Rust `tf-audio-desktop` 与纯 C# 合成回退引擎共享）。
/// </summary>
public interface IAudioEngine : IDisposable
{
    /// <summary>
    /// 指示当前是否运行在原生 Rust WASAPI 音频引擎上。
    /// </summary>
    bool IsNativeBackend { get; }

    /// <summary>
    /// 当前是否处于 WASAPI 独占位完美输出状态。
    /// </summary>
    bool IsExclusiveModeActive { get; }

    /// <summary>
    /// 当前输出模式设置。
    /// </summary>
    WasapiOutputMode OutputMode { get; }

    /// <summary>
    /// 是否启用位完美自动采样率切换。
    /// </summary>
    bool AutoSampleRateSwitch { get; }

    /// <summary>
    /// 当前选中的输出设备 ID（null 表示系统默认设备）。
    /// </summary>
    string? SelectedDeviceId { get; }

    /// <summary>
    /// 当前 ReplayGain 模式。
    /// </summary>
    ReplayGainMode ReplayGainMode { get; set; }

    /// <summary>
    /// 交叉淡化时长（毫秒，0 表示关闭）。
    /// </summary>
    int CrossfadeMs { get; set; }

    /// <summary>
    /// 加载曲目音频流或缓存文件。
    /// </summary>
    Task LoadTrackAsync(TrackItem track, string streamUri, bool gaplessPreload = false, CancellationToken ct = default);

    Task PlayAsync(CancellationToken ct = default);
    Task PauseAsync(CancellationToken ct = default);
    Task StopAsync(CancellationToken ct = default);

    /// <summary>
    /// 发起底层 Seek，返回对应的 Seek 代号，供 PlaybackStore 校验 300ms 确认。
    /// </summary>
    Task<ulong> SeekAsync(TimeSpan position, CancellationToken ct = default);

    /// <summary>
    /// 设置线性音量（0.0 ~ 1.0）。
    /// </summary>
    void SetVolume(float linearVolume);

    /// <summary>
    /// 配置 WASAPI 输出设备、独占模式与自动采样率切换。
    /// </summary>
    Task<bool> ConfigureOutputAsync(
        string? deviceId,
        WasapiOutputMode mode,
        bool autoSampleRateSwitch,
        CancellationToken ct = default);

    /// <summary>
    /// 枚举可用音频输出设备。
    /// </summary>
    IReadOnlyList<AudioDeviceInfo> EnumerateDevices();

    /// <summary>
    /// 下发整套音效设置（10 段 EQ、前级 / 防削波、低音增强、声场、平衡；关闭或对比原声时直通）。
    /// </summary>
    void ApplyDsp(EqSettings settings);

    /// <summary>
    /// 无锁读取底层播放时钟快照。
    /// </summary>
    TfAudioClockSnapshot ReadClockSnapshot();

    /// <summary>
    /// 无锁拉取 32 段出声对齐频谱数据。
    /// </summary>
    bool TryCopySpectrum(Span<float> destination32, out float peakLeft, out float peakRight);

    /// <summary>
    /// 曲目自然播放结束事件。
    /// </summary>
    event EventHandler? TrackEnded;
}
