using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Audio;

/// <summary>
/// 原生 Rust `tf-audio-desktop` 音频引擎封装。
/// 当原生 DLL 不可用时自动无缝委托至 <see cref="SynthFallbackAudioEngine"/>，确保零崩溃运行。
/// </summary>
public sealed class NativeAudioEngine : IAudioEngine
{
    private readonly SafeTfAudioHandle? _nativeHandle;
    private readonly IAudioEngine _fallback;
    private readonly Func<TrackItem, string, CancellationToken, Task<string?>>? _streamPreparer;
    private readonly Func<TrackItem, string, (string? CachedPath, string? CachePath, string? Bearer)>? _streamAccess;
    private readonly object _nativeStateLock = new();
    private readonly SemaphoreSlim _nativeLoadGate = new(1, 1);
    private volatile bool _activeOnFallback = true;
    private long _loadGeneration;
    private CancellationTokenSource? _activeLoadCts;
    private bool _nativeWasPlaying;
    private bool _nativeTrackEndedRaised;
    private bool _disposed;

    public bool IsNativeBackend => !_disposed && _nativeHandle is { IsInvalid: false, IsClosed: false };
    public bool IsNativeActiveForCurrentTrack => IsNativeBackend && !_activeOnFallback;
    public bool IsExclusiveModeActive { get; private set; }
    public WasapiOutputMode OutputMode { get; private set; } = WasapiOutputMode.Shared;
    public bool AutoSampleRateSwitch { get; private set; } = true;
    public string? SelectedDeviceId { get; private set; }
    public ReplayGainMode ReplayGainMode { get; set; } = ReplayGainMode.Track;

    private int _crossfadeMs;
    public int CrossfadeMs
    {
        get => _crossfadeMs;
        set
        {
            _crossfadeMs = Math.Clamp(value, 0, 12000);
            if (IsNativeBackend)
            {
                TfAudioNative.tf_audio_desktop_set_crossfade_ms(_nativeHandle!, (uint)_crossfadeMs);
            }
            _fallback.CrossfadeMs = _crossfadeMs;
        }
    }

    public event EventHandler? TrackEnded;

    public NativeAudioEngine(
        IAudioEngine? fallbackEngine = null,
        Func<TrackItem, string, CancellationToken, Task<string?>>? streamPreparer = null,
        Func<TrackItem, string, (string? CachedPath, string? CachePath, string? Bearer)>? streamAccess = null)
    {
        _fallback = fallbackEngine ?? new SynthFallbackAudioEngine();
        _streamPreparer = streamPreparer;
        _streamAccess = streamAccess;
        if (TfAudioNative.IsAvailable)
        {
            var ptr = TfAudioNative.tf_audio_desktop_create();
            if (ptr != IntPtr.Zero)
            {
                _nativeHandle = new SafeTfAudioHandle(ptr);
                _activeOnFallback = false;
            }
        }

        _fallback.TrackEnded += (_, e) =>
        {
            if (_activeOnFallback)
            {
                TrackEnded?.Invoke(this, e);
            }
        };
    }

    public static bool IsSandboxUri(string? streamUri) =>
        string.IsNullOrWhiteSpace(streamUri) ||
        streamUri.StartsWith("sandbox://", StringComparison.OrdinalIgnoreCase) ||
        streamUri.StartsWith("sandbox-cache://", StringComparison.OrdinalIgnoreCase) ||
        streamUri.StartsWith("sandbox-stream://", StringComparison.OrdinalIgnoreCase);

    private static string ResolveSandboxSynthStyle(TrackItem track)
    {
        var key = $"{track.Title} {track.AlbumTitle} {track.ArtistName}";
        if (key.Contains("胶片") || key.Contains("电车") || key.Contains("便利店") || key.Contains("咖啡"))
            return "jazz_piano";
        if (key.Contains("弦乐") || key.Contains("四重奏") || key.Contains("铜铃"))
            return "classical_strings";
        if (key.Contains("霓虹") || key.Contains("脉冲") || key.Contains("信号塔") || key.Contains("星海"))
            return "deep_bass";
        return "ambient_teal";
    }

    public async Task LoadTrackAsync(TrackItem track, string streamUri, bool gaplessPreload = false, CancellationToken ct = default)
    {
        var isSandbox = IsSandboxUri(streamUri);

        long myGen = 0;
        CancellationToken effectiveCt = ct;
        CancellationTokenSource? linkedCts = null;
        if (!gaplessPreload)
        {
            myGen = Interlocked.Increment(ref _loadGeneration);
            linkedCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            var prev = Interlocked.Exchange(ref _activeLoadCts, linkedCts);
            if (prev is not null)
            {
                try { prev.Cancel(); } catch { }
                prev.Dispose();
            }
            effectiveCt = linkedCts.Token;
        }

        if (IsNativeBackend)
        {
            if (isSandbox)
            {
                // 免登录演示模式优先走 Rust 内置合成音源 + WASAPI，真实出声并驱动真 32 段 FFT 频谱与 10 段 EQ
                var style = ResolveSandboxSynthStyle(track);
                var sr = (uint)Math.Clamp(track.SampleRateHz > 0 ? track.SampleRateHz : 48000, 44100, 96000);
                var durMs = (ulong)Math.Max(1000, (long)track.Duration.TotalMilliseconds);

                await _nativeLoadGate.WaitAsync(CancellationToken.None).ConfigureAwait(false);
                TfNativeStatus synthStatus;
                try
                {
                    if (!gaplessPreload && myGen != Volatile.Read(ref _loadGeneration)) return;
                    synthStatus = await Task.Run(
                        () => TfAudioNative.tf_audio_desktop_play_synth(_nativeHandle!, style, sr, durMs, (byte)(gaplessPreload ? 1 : 0)),
                        CancellationToken.None).ConfigureAwait(false);
                }
                finally
                {
                    _nativeLoadGate.Release();
                }

                if (!gaplessPreload && myGen != Volatile.Read(ref _loadGeneration)) return;
                if (synthStatus == TfNativeStatus.Ok)
                {
                    if (!gaplessPreload)
                    {
                        _activeOnFallback = false;
                        lock (_nativeStateLock)
                        {
                            _nativeWasPlaying = true;
                            _nativeTrackEndedRaised = false;
                        }
                        await _fallback.StopAsync(effectiveCt).ConfigureAwait(false);
                    }
                    return;
                }
            }
            else
            {
                var replayGain = ReplayGainMode == ReplayGainMode.Off ? 0.0 : track.ReplayGainDb;
                var nativePreload = (byte)(gaplessPreload ? 1 : 0);
                if (Uri.TryCreate(streamUri, UriKind.Absolute, out var httpUri) &&
                    (httpUri.Scheme == Uri.UriSchemeHttp || httpUri.Scheme == Uri.UriSchemeHttps))
                {
                    var access = _streamAccess?.Invoke(track, streamUri) ?? default;
                    if (!string.IsNullOrEmpty(access.CachedPath) &&
                        await LoadNativeSourceAsync(
                            () => TfAudioNative.tf_audio_desktop_load_uri(_nativeHandle!, access.CachedPath, replayGain, nativePreload),
                            myGen, gaplessPreload, effectiveCt).ConfigureAwait(false))
                    {
                        return;
                    }

                    if (!IsCurrentLoad(myGen, gaplessPreload, effectiveCt)) return;
                    using var ready = await Task.Run(
                        () => PrepareHttpSource(httpUri.AbsoluteUri, access.Bearer, access.CachePath),
                        CancellationToken.None).ConfigureAwait(false);
                    if (ready is { IsInvalid: false } &&
                        await LoadNativeSourceAsync(
                            () => TfAudioNative.tf_audio_desktop_load_prepared(_nativeHandle!, ready, replayGain, nativePreload),
                            myGen, gaplessPreload, effectiveCt).ConfigureAwait(false))
                    {
                        return;
                    }

                    if (!IsCurrentLoad(myGen, gaplessPreload, effectiveCt)) return;
                    var prepared = _streamPreparer is null ? null :
                        await _streamPreparer(track, streamUri, effectiveCt).ConfigureAwait(false);
                    if (!string.IsNullOrWhiteSpace(prepared) && File.Exists(prepared) &&
                        await LoadNativeSourceAsync(
                            () => TfAudioNative.tf_audio_desktop_load_uri(_nativeHandle!, prepared, replayGain, nativePreload),
                            myGen, gaplessPreload, effectiveCt).ConfigureAwait(false))
                    {
                        return;
                    }
                }
                else if (await LoadNativeSourceAsync(
                    () => TfAudioNative.tf_audio_desktop_load_uri(_nativeHandle!, streamUri, replayGain, nativePreload),
                    myGen, gaplessPreload, effectiveCt).ConfigureAwait(false))
                {
                    return;
                }
            }
        }

        if (!IsCurrentLoad(myGen, gaplessPreload, effectiveCt)) return;
        if (!gaplessPreload)
        {
            _activeOnFallback = true;
            if (IsNativeBackend)
            {
                TfAudioNative.tf_audio_desktop_stop(_nativeHandle!);
            }
            lock (_nativeStateLock)
            {
                _nativeWasPlaying = false;
                _nativeTrackEndedRaised = false;
            }
        }

        await _fallback.LoadTrackAsync(track, streamUri, gaplessPreload, effectiveCt).ConfigureAwait(false);
    }

    private SafeTfAudioSourceHandle? PrepareHttpSource(string uri, string? bearer, string? cachePath)
    {
        if (_disposed) return null;
        try
        {
            return new SafeTfAudioSourceHandle(
                TfAudioNative.tf_audio_desktop_prepare_http(_nativeHandle!, uri, bearer, cachePath));
        }
        catch (EntryPointNotFoundException)
        {
            return null;
        }
        catch (ObjectDisposedException)
        {
            return null;
        }
    }

    private bool IsCurrentLoad(long generation, bool preload, CancellationToken ct) =>
        !_disposed && !ct.IsCancellationRequested && (preload || generation == Volatile.Read(ref _loadGeneration));

    private async Task<bool> LoadNativeSourceAsync(
        Func<TfNativeStatus> load, long generation, bool preload, CancellationToken ct)
    {
        if (!IsCurrentLoad(generation, preload, ct)) return false;
        await _nativeLoadGate.WaitAsync(CancellationToken.None).ConfigureAwait(false);
        TfNativeStatus status;
        try
        {
            if (!IsCurrentLoad(generation, preload, ct)) return false;
            status = await Task.Run(load, CancellationToken.None).ConfigureAwait(false);
        }
        finally
        {
            _nativeLoadGate.Release();
        }

        if (!IsCurrentLoad(generation, preload, ct) || status != TfNativeStatus.Ok) return false;
        if (!preload)
        {
            _activeOnFallback = false;
            lock (_nativeStateLock)
            {
                _nativeWasPlaying = true;
                _nativeTrackEndedRaised = false;
            }
            await _fallback.StopAsync(ct).ConfigureAwait(false);
        }
        return true;
    }

    public async Task PlayAsync(CancellationToken ct = default)
    {
        if (IsNativeActiveForCurrentTrack)
        {
            var st = await Task.Run(() => TfAudioNative.tf_audio_desktop_play(_nativeHandle!), CancellationToken.None).ConfigureAwait(false);
            if (st == TfNativeStatus.Ok)
            {
                lock (_nativeStateLock)
                {
                    _nativeWasPlaying = true;
                    _nativeTrackEndedRaised = false;
                }
            }
            return;
        }
        await _fallback.PlayAsync(ct).ConfigureAwait(false);
    }

    public async Task PauseAsync(CancellationToken ct = default)
    {
        if (IsNativeActiveForCurrentTrack)
        {
            var st = await Task.Run(() => TfAudioNative.tf_audio_desktop_pause(_nativeHandle!), CancellationToken.None).ConfigureAwait(false);
            if (st == TfNativeStatus.Ok)
            {
                lock (_nativeStateLock)
                {
                    _nativeWasPlaying = false;
                }
            }
            return;
        }
        await _fallback.PauseAsync(ct).ConfigureAwait(false);
    }

    public Task StopAsync(CancellationToken ct = default)
    {
        if (IsNativeBackend)
        {
            TfAudioNative.tf_audio_desktop_stop(_nativeHandle!);
        }
        lock (_nativeStateLock)
        {
            _nativeWasPlaying = false;
            _nativeTrackEndedRaised = false;
        }
        return _fallback.StopAsync(ct);
    }

    public Task<ulong> SeekAsync(TimeSpan position, CancellationToken ct = default)
    {
        if (IsNativeActiveForCurrentTrack)
        {
            var status = TfAudioNative.tf_audio_desktop_seek(_nativeHandle!, Math.Max(0, position.TotalSeconds), out var gen);
            if (status != TfNativeStatus.Ok) return Task.FromResult(0UL);
            lock (_nativeStateLock)
            {
                _nativeTrackEndedRaised = false;
            }
            return Task.FromResult(gen);
        }
        return _fallback.SeekAsync(position, ct);
    }

    public void SetVolume(float linearVolume)
    {
        var clamped = Math.Clamp(linearVolume, 0f, 1f);
        if (IsNativeBackend)
        {
            TfAudioNative.tf_audio_desktop_set_volume(_nativeHandle!, clamped);
        }
        _fallback.SetVolume(clamped);
    }

    public async Task<bool> ConfigureOutputAsync(
        string? deviceId,
        WasapiOutputMode mode,
        bool autoSampleRateSwitch,
        CancellationToken ct = default)
    {
        SelectedDeviceId = deviceId;
        OutputMode = mode;
        AutoSampleRateSwitch = autoSampleRateSwitch;

        if (IsNativeBackend)
        {
            var status = await Task.Run(() => TfAudioNative.tf_audio_desktop_set_output_device(
                _nativeHandle!,
                deviceId,
                (byte)(mode == WasapiOutputMode.ExclusiveBitPerfect ? 1 : 0),
                (byte)(autoSampleRateSwitch ? 1 : 0)), CancellationToken.None).ConfigureAwait(false);

            if (status == TfNativeStatus.Ok)
            {
                IsExclusiveModeActive = mode == WasapiOutputMode.ExclusiveBitPerfect;
                _ = await _fallback.ConfigureOutputAsync(deviceId, WasapiOutputMode.Shared, autoSampleRateSwitch, ct).ConfigureAwait(false);
                return true;
            }
            if (status == TfNativeStatus.ExclusiveModeDenied)
            {
                IsExclusiveModeActive = false;
                return false;
            }
        }

        var ok = await _fallback.ConfigureOutputAsync(deviceId, mode, autoSampleRateSwitch, ct).ConfigureAwait(false);
        IsExclusiveModeActive = _fallback.IsExclusiveModeActive;
        return ok;
    }

    public IReadOnlyList<AudioDeviceInfo> EnumerateDevices()
    {
        if (IsNativeBackend)
        {
            var buffer = new TfDeviceDescriptor[32];
            var status = TfAudioNative.tf_audio_desktop_enumerate_devices(_nativeHandle!, buffer, (uint)buffer.Length, out var count);
            if (status == TfNativeStatus.Ok && count > 0)
            {
                var list = new List<AudioDeviceInfo>((int)count);
                for (var i = 0; i < count && i < buffer.Length; i++)
                {
                    var d = buffer[i];
                    list.Add(new AudioDeviceInfo(
                        d.DeviceId,
                        d.FriendlyName,
                        d.IsDefault != 0,
                        d.SupportsExclusive != 0,
                        (int)d.MaxSampleRateHz,
                        (int)d.MaxBitDepth));
                }
                return list;
            }
        }

        return _fallback.EnumerateDevices();
    }

    public void ApplyDsp(EqSettings settings)
    {
        if (IsNativeBackend)
        {
            var s = settings.Sanitized();
            var native = new TfDspSettingsNative
            {
                Enabled = (byte)(s.IsActive ? 1 : 0),
                AutoPreamp = (byte)(s.AutoPreamp ? 1 : 0),
                PreampDb = s.PreampDb,
                BassBoost = s.BassBoost,
                StereoWidth = s.StereoWidth,
                Balance = s.Balance,
            };
            unsafe
            {
                for (var i = 0; i < EqPresets.BandCount; i++) native.GainsDb[i] = s.GainsDb[i];
            }
            TfAudioNative.tf_audio_desktop_set_dsp(_nativeHandle!, in native);
        }
        _fallback.ApplyDsp(settings);
    }

    public TfAudioClockSnapshot ReadClockSnapshot()
    {
        // 退出时引擎先释放，界面的时钟计时器可能还会再跳一次：读不到就当没在放，不能闪退
        if (_disposed) return default;
        try { return ReadClockSnapshotCore(); }
        catch (ObjectDisposedException) { return default; }
    }

    private TfAudioClockSnapshot ReadClockSnapshotCore()
    {
        if (IsNativeActiveForCurrentTrack &&
            TfAudioNative.tf_audio_desktop_read_clock_snapshot(_nativeHandle!, out var snap) == TfNativeStatus.Ok)
        {
            var raiseEnded = false;
            lock (_nativeStateLock)
            {
                if (snap.IsPlaying != 0)
                {
                    _nativeWasPlaying = true;
                }
                else if (_nativeWasPlaying && !_nativeTrackEndedRaised &&
                         snap.DurationSeconds > 0.5 &&
                         snap.PositionSeconds >= snap.DurationSeconds - 0.6)
                {
                    _nativeWasPlaying = false;
                    _nativeTrackEndedRaised = true;
                    raiseEnded = true;
                }
            }
            if (raiseEnded)
            {
                ThreadPool.QueueUserWorkItem(_ => TrackEnded?.Invoke(this, EventArgs.Empty));
            }
            return snap;
        }
        return _fallback.ReadClockSnapshot();
    }

    public bool TryCopySpectrum(Span<float> destination32, out float peakLeft, out float peakRight)
    {
        peakLeft = peakRight = 0;
        if (_disposed) return false;
        try { return TryCopySpectrumCore(destination32, out peakLeft, out peakRight); }
        catch (ObjectDisposedException) { return false; }
    }

    private unsafe bool TryCopySpectrumCore(Span<float> destination32, out float peakLeft, out float peakRight)
    {
        if (IsNativeActiveForCurrentTrack &&
            destination32.Length >= TfSpectrumSnapshot.BandCount &&
            TfAudioNative.tf_audio_desktop_read_spectrum_snapshot(_nativeHandle!, out var snap) == TfNativeStatus.Ok)
        {
            for (var i = 0; i < TfSpectrumSnapshot.BandCount; i++)
            {
                destination32[i] = snap.Bands[i];
            }
            peakLeft = snap.PeakLeft;
            peakRight = snap.PeakRight;
            return true;
        }

        return _fallback.TryCopySpectrum(destination32, out peakLeft, out peakRight);
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        var cts = Interlocked.Exchange(ref _activeLoadCts, null);
        if (cts is not null)
        {
            try { cts.Cancel(); } catch { }
            cts.Dispose();
        }
        _nativeLoadGate.Dispose();
        _nativeHandle?.Dispose();
        _fallback.Dispose();
    }
}
