using System.Diagnostics;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Audio;

/// <summary>
/// 纯 C# 合成测试音频引擎（当 `tf_audio_desktop.dll` 缺失或处于免登录演示模式时启用）。
/// 提供高精度时钟推进、真实律动 32 段频谱（受 10 段 EQ 增益实时调制）、模拟 WASAPI 独占设备列表、
/// 以及可配置的 Seek 确认延迟（供测试与演示防弹回机制）。
/// </summary>
public sealed class SynthFallbackAudioEngine : IAudioEngine
{
    private readonly object _sync = new();
    private readonly Stopwatch _clock = new();
    private readonly float[] _eqGainsDb = new float[EqPresets.BandCount];
    private readonly Timer _endWatchTimer;

    private TrackItem? _currentTrack;
    private double _basePositionSeconds;
    private double _durationSeconds;
    private float _volume = 0.85f;
    private bool _isPlaying;
    private bool _eqEnabled;
    private ulong _seekGeneration;
    private bool _disposed;

    public bool IsNativeBackend => false;
    public bool IsExclusiveModeActive { get; private set; }
    public WasapiOutputMode OutputMode { get; private set; } = WasapiOutputMode.Shared;
    public bool AutoSampleRateSwitch { get; private set; } = true;
    public string? SelectedDeviceId { get; private set; }
    public ReplayGainMode ReplayGainMode { get; set; } = ReplayGainMode.Track;
    public int CrossfadeMs { get; set; }

    /// <summary>
    /// 人为注入 Seek 确认延迟（毫秒），单元测试可用于验证 300ms 超时校正逻辑。
    /// </summary>
    public int SimulatedSeekDelayMs { get; set; }

    public event EventHandler? TrackEnded;

    public SynthFallbackAudioEngine()
    {
        _endWatchTimer = new Timer(CheckNaturalEnd, null, TimeSpan.FromMilliseconds(200), TimeSpan.FromMilliseconds(200));
    }

    public Task LoadTrackAsync(TrackItem track, string streamUri, bool gaplessPreload = false, CancellationToken ct = default)
    {
        lock (_sync)
        {
            _currentTrack = track;
            _durationSeconds = Math.Max(1.0, track.Duration.TotalSeconds);
            if (!gaplessPreload)
            {
                _basePositionSeconds = 0;
                _clock.Reset();
                if (_isPlaying)
                {
                    _clock.Start();
                }
            }
        }
        return Task.CompletedTask;
    }

    public Task PlayAsync(CancellationToken ct = default)
    {
        lock (_sync)
        {
            if (!_isPlaying)
            {
                _isPlaying = true;
                _clock.Restart();
            }
        }
        return Task.CompletedTask;
    }

    public Task PauseAsync(CancellationToken ct = default)
    {
        lock (_sync)
        {
            if (_isPlaying)
            {
                _basePositionSeconds = ComputePositionUnsafe();
                _clock.Stop();
                _clock.Reset();
                _isPlaying = false;
            }
        }
        return Task.CompletedTask;
    }

    public Task StopAsync(CancellationToken ct = default)
    {
        lock (_sync)
        {
            _isPlaying = false;
            _basePositionSeconds = 0;
            _clock.Reset();
        }
        return Task.CompletedTask;
    }

    public async Task<ulong> SeekAsync(TimeSpan position, CancellationToken ct = default)
    {
        if (SimulatedSeekDelayMs > 0)
        {
            await Task.Delay(SimulatedSeekDelayMs, ct).ConfigureAwait(false);
        }

        lock (_sync)
        {
            _basePositionSeconds = Math.Clamp(position.TotalSeconds, 0, Math.Max(0, _durationSeconds));
            if (_isPlaying)
            {
                _clock.Restart();
            }
            else
            {
                _clock.Reset();
            }
            _seekGeneration++;
            return _seekGeneration;
        }
    }

    public void SetVolume(float linearVolume)
    {
        lock (_sync)
        {
            _volume = Math.Clamp(linearVolume, 0f, 1f);
        }
    }

    public Task<bool> ConfigureOutputAsync(
        string? deviceId,
        WasapiOutputMode mode,
        bool autoSampleRateSwitch,
        CancellationToken ct = default)
    {
        lock (_sync)
        {
            SelectedDeviceId = deviceId;
            OutputMode = mode;
            AutoSampleRateSwitch = autoSampleRateSwitch;
            IsExclusiveModeActive = mode == WasapiOutputMode.ExclusiveBitPerfect;
        }
        return Task.FromResult(true);
    }

    public IReadOnlyList<AudioDeviceInfo> EnumerateDevices() =>
    [
        new("default", "系统默认输出 (WASAPI)", true, true, 192000, 32),
        new("dac-usb-01", "Topping D90 III Sabre USB DAC (WASAPI 独占)", false, true, 384000, 32),
        new("hdmi-earc-02", "客厅功放 HDMI Audio (24bit/192kHz)", false, true, 192000, 24),
        new("bt-ldac-03", "WH-1000XM5 蓝牙耳机 (共享模式)", false, false, 48000, 16),
    ];

    public void ApplyDsp(EqSettings settings)
    {
        lock (_sync)
        {
            _eqEnabled = settings.IsActive;
            var len = Math.Min(settings.GainsDb.Length, _eqGainsDb.Length);
            for (var i = 0; i < len; i++)
            {
                _eqGainsDb[i] = EqPresets.ClampGain(settings.GainsDb[i]);
            }
        }
    }

    public TfAudioClockSnapshot ReadClockSnapshot()
    {
        lock (_sync)
        {
            var pos = ComputePositionUnsafe();
            var sampleRate = (uint)(_currentTrack?.SampleRateHz ?? 48000);
            var bitDepth = (uint)(_currentTrack?.BitDepth > 0 ? _currentTrack.BitDepth : 24);
            return new TfAudioClockSnapshot
            {
                PositionSeconds = pos,
                DurationSeconds = _durationSeconds,
                BufferedSeconds = Math.Min(_durationSeconds, pos + 24.0),
                OutputLatencySeconds = IsExclusiveModeActive ? 0.008 : 0.032,
                SampleRateHz = sampleRate,
                BitDepth = bitDepth,
                IsPlaying = (byte)(_isPlaying ? 1 : 0),
                IsExclusiveActive = (byte)(IsExclusiveModeActive ? 1 : 0),
                SeekGeneration = _seekGeneration,
            };
        }
    }

    public bool TryCopySpectrum(Span<float> destination32, out float peakLeft, out float peakRight)
    {
        if (destination32.Length < TfSpectrumSnapshot.BandCount)
        {
            peakLeft = 0f;
            peakRight = 0f;
            return false;
        }

        double pos;
        float vol;
        bool playing;
        bool eqOn;
        int seed;
        Span<float> eqSnapshot = stackalloc float[EqPresets.BandCount];

        lock (_sync)
        {
            playing = _isPlaying;
            pos = ComputePositionUnsafe();
            vol = _volume;
            eqOn = _eqEnabled;
            seed = _currentTrack?.Id.GetHashCode() ?? 17;
            _eqGainsDb.CopyTo(eqSnapshot);
        }

        if (!playing || vol <= 0.001f)
        {
            destination32[..TfSpectrumSnapshot.BandCount].Clear();
            peakLeft = 0f;
            peakRight = 0f;
            return false;
        }

        // 基于曲目种子与播放时间戳生成音乐感节拍与和声频谱，并实时叠乘 10 段 EQ 曲线
        var bpm = 86.0 + (Math.Abs(seed) % 44);
        var beatPhase = (pos * bpm / 60.0) % 1.0;
        var kickEnv = MathF.Exp((float)(-beatPhase * 5.8));
        var snarePhase = ((pos * bpm / 60.0) + 0.5) % 1.0;
        var snareEnv = MathF.Exp((float)(-snarePhase * 7.5)) * 0.72f;

        var leftAccum = 0f;
        var rightAccum = 0f;

        for (var i = 0; i < TfSpectrumSnapshot.BandCount; i++)
        {
            var norm = i / (float)(TfSpectrumSnapshot.BandCount - 1);
            var bassWeight = MathF.Exp(-norm * 4.5f) * kickEnv * 0.82f;
            var midWave = (0.35f + 0.35f * MathF.Sin((float)(pos * (2.6 + norm * 5.2) + i * 0.45 + (seed & 15))))
                          * MathF.Exp(-MathF.Pow((norm - 0.42f) / 0.34f, 2f));
            var highSparkle = (0.28f + 0.28f * MathF.Sin((float)(pos * (7.1 + i * 0.7) + seed * 0.1)))
                              * snareEnv * MathF.Pow(norm, 1.3f);

            var mag = (bassWeight + midWave + highSparkle) * (0.35f + 0.65f * vol);

            if (eqOn)
            {
                var eqIndex = Math.Clamp((int)MathF.Round(norm * (EqPresets.BandCount - 1)), 0, EqPresets.BandCount - 1);
                var linearGain = MathF.Pow(10f, eqSnapshot[eqIndex] / 24f);
                mag *= linearGain;
            }

            var clamped = Math.Clamp(mag, 0.02f, 1.0f);
            destination32[i] = clamped;
            if ((i & 1) == 0) leftAccum = Math.Max(leftAccum, clamped);
            else rightAccum = Math.Max(rightAccum, clamped);
        }

        peakLeft = leftAccum;
        peakRight = rightAccum;
        return true;
    }

    private double ComputePositionUnsafe()
    {
        var elapsed = _isPlaying ? _clock.Elapsed.TotalSeconds : 0.0;
        return Math.Clamp(_basePositionSeconds + elapsed, 0.0, Math.Max(0.0, _durationSeconds));
    }

    private void CheckNaturalEnd(object? state)
    {
        var shouldFire = false;
        lock (_sync)
        {
            if (_isPlaying && _durationSeconds > 0 && ComputePositionUnsafe() >= _durationSeconds - 0.05)
            {
                _isPlaying = false;
                _basePositionSeconds = _durationSeconds;
                _clock.Reset();
                shouldFire = true;
            }
        }

        if (shouldFire)
        {
            TrackEnded?.Invoke(this, EventArgs.Empty);
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _endWatchTimer.Dispose();
    }
}
