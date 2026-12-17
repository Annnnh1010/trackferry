using System.Security.Cryptography;
using System.Text;
using TrackFerry.CoreBridge.Audio;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;
using Windows.Devices.Enumeration;
using Windows.Media.Core;
using Windows.Media.Devices;
using Windows.Media.Playback;
using Windows.Storage.Streams;

namespace TrackFerry.Desktop.Services;

/// <summary>
/// Windows 11 原生 Media Foundation 真实音频播放引擎：
/// - 真实解码并出声播放 FLAC / ALAC / MP3 / AAC / WAV / OGG；
/// - 自动携带 Device Bearer Token / 管理员 Cookie 拉取 TrackFerry HTTP/HTTPS 音频流并支持毫秒级 Seek；
/// - 沙盒虚拟流（sandbox://）自动回退至 SynthFallbackAudioEngine，零报错；
/// - 额外提供 PlayOneShotBytesAsync 供 AI 语音本机试听直接出声。
/// </summary>
public sealed class WindowsMediaAudioEngine : IAudioEngine
{
    private readonly Func<string, string, string?, CancellationToken, Task<string?>> _streamDownloader;
    private readonly Func<string> _streamCacheNamespace;
    private readonly SynthFallbackAudioEngine _sandboxFallback = new();
    private readonly MediaPlayer _player;
    private readonly MediaPlayer _previewPlayer;
    private readonly Func<string> _cacheDirectory;
    private string CacheDirectory => _cacheDirectory();
    private readonly object _sync = new();

    private MediaSource? _currentMediaSource;
    private MediaSource? _previewMediaSource;
    private IReadOnlyList<AudioDeviceInfo> _cachedDevices =
    [
        new("default", "系统默认输出设备（跟随 Windows 混音器）", true, false, 192000, 24)
    ];
    private int _deviceRefreshRunning;

    private bool _usingSandbox;
    private bool _disposed;
    private ulong _seekGeneration;
    private float _userVolume = 0.85f;
    private double _durationSeconds;
    private uint _sampleRateHz = 48000;
    private uint _bitDepth = 24;
    private string? _lastPreloadedUri;
    private string? _lastPreloadedPath;
    private CancellationTokenSource? _loadCts;
    private readonly float[] _eqGains = new float[EqPresets.BandCount];
    private bool _eqEnabled = true;

    public bool IsNativeBackend => !_usingSandbox;
    public bool IsExclusiveModeActive => false;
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
            _sandboxFallback.CrossfadeMs = _crossfadeMs;
        }
    }

    public event EventHandler? TrackEnded;
    public event EventHandler? DevicesRefreshed;

    public WindowsMediaAudioEngine(
        Func<string, string, string?, CancellationToken, Task<string?>> streamDownloader,
        Func<string> streamCacheNamespace,
        Func<string> cacheDirectory)
    {
        _streamDownloader = streamDownloader;
        _streamCacheNamespace = streamCacheNamespace;
        _cacheDirectory = cacheDirectory;
        Directory.CreateDirectory(CacheDirectory);

        _player = new MediaPlayer
        {
            AutoPlay = false,
            AudioCategory = MediaPlayerAudioCategory.Media,
            Volume = _userVolume
        };
        _player.MediaEnded += OnMediaEnded;
        _player.MediaFailed += (_, e) =>
            TrackFerry.CoreBridge.Diagnostics.DiagLog.E("播放器", $"系统播放器报错 {e.Error}：{e.ErrorMessage}");

        _previewPlayer = new MediaPlayer
        {
            AutoPlay = true,
            AudioCategory = MediaPlayerAudioCategory.Communications,
            Volume = 0.9
        };

        _sandboxFallback.TrackEnded += (_, e) =>
        {
            if (_usingSandbox) TrackEnded?.Invoke(this, e);
        };

        TriggerDeviceRefreshAsync();
        CleanupOldPreviewFiles();
    }

    private void OnMediaEnded(MediaPlayer sender, object args)
    {
        if (!_usingSandbox)
        {
            TrackEnded?.Invoke(this, EventArgs.Empty);
        }
    }

    /// <summary>
    /// 供 NativeAudioEngine 与自身共用：把 HTTP/HTTPS 音频流（或历史 .audio 离线文件）
    /// 通过长超时流式下载缓存为带真实扩展名的本地文件，按哈希通配复用缓存。
    /// </summary>
    public Task<string?> PrepareLocalPlayableFileAsync(TrackItem track, string streamUri, CancellationToken ct = default)
        => ResolvePlayableLocalPathAsync(track, streamUri, ct);

    public (string? CachedPath, string CachePath) GetRangeCachePaths(TrackItem track, string streamUri)
    {
        var hash = StreamCacheKey(track, streamUri);
        var directory = CacheDirectory;
        var existing = FindCachedAudioByPrefix(directory, hash);
        if (existing is null) TrimStreamCache();
        return (existing, Path.Combine(directory, hash + ".audio"));
    }

    public async Task LoadTrackAsync(TrackItem track, string streamUri, bool gaplessPreload = false, CancellationToken ct = default)
    {
        if (NativeAudioEngine.IsSandboxUri(streamUri))
        {
            if (!gaplessPreload)
            {
                _usingSandbox = true;
                SafePauseMediaPlayer();
            }
            await _sandboxFallback.LoadTrackAsync(track, streamUri, gaplessPreload, ct).ConfigureAwait(false);
            return;
        }

        if (gaplessPreload)
        {
            // 后台预热下一首流文件，不打断当前播放
            _ = Task.Run(async () =>
            {
                try
                {
                    var cached = await ResolvePlayableLocalPathAsync(track, streamUri, CancellationToken.None).ConfigureAwait(false);
                    if (!string.IsNullOrWhiteSpace(cached))
                    {
                        lock (_sync)
                        {
                            _lastPreloadedUri = streamUri;
                            _lastPreloadedPath = cached;
                        }
                    }
                }
                catch { }
            }, CancellationToken.None);
            return;
        }

        _loadCts?.Cancel();
        _loadCts?.Dispose();
        _loadCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        var loadToken = _loadCts.Token;

        _usingSandbox = false;
        _ = _sandboxFallback.PauseAsync();
        _durationSeconds = Math.Max(1.0, track.Duration.TotalSeconds);
        _sampleRateHz = (uint)Math.Clamp(track.SampleRateHz > 0 ? track.SampleRateHz : 48000, 8000, 384000);
        _bitDepth = (uint)Math.Clamp(track.BitDepth > 0 ? track.BitDepth : 24, 16, 32);

        string? localPath = null;
        lock (_sync)
        {
            if (string.Equals(_lastPreloadedUri, streamUri, StringComparison.Ordinal) &&
                !string.IsNullOrWhiteSpace(_lastPreloadedPath) &&
                File.Exists(_lastPreloadedPath))
            {
                localPath = _lastPreloadedPath;
            }
        }

        localPath ??= await ResolvePlayableLocalPathAsync(track, streamUri, loadToken).ConfigureAwait(false);
        if (loadToken.IsCancellationRequested) return;

        if (!string.IsNullOrWhiteSpace(localPath) && File.Exists(localPath))
        {
            try
            {
                SetPlayerSource(MediaSource.CreateFromUri(new Uri(localPath, UriKind.Absolute)));
                ApplyEffectiveVolume();
                return;
            }
            catch (Exception ex)
            {
                TrackFerry.CoreBridge.Diagnostics.DiagLog.W("播放器", "本地缓存文件打不开", ex);
                // 解码器异常时退回沙盒时钟避免崩溃
            }
        }
        else if (Uri.TryCreate(streamUri, UriKind.Absolute, out var directUri) &&
                 !streamUri.Contains("/api/client/v1/", StringComparison.OrdinalIgnoreCase))
        {
            try
            {
                SetPlayerSource(MediaSource.CreateFromUri(directUri));
                ApplyEffectiveVolume();
                return;
            }
            catch { }
        }

        // 若完全拉取失败，退回计时器并维持界面不崩溃
        _usingSandbox = true;
        await _sandboxFallback.LoadTrackAsync(track, streamUri, false, ct).ConfigureAwait(false);
    }

    private void SetPlayerSource(MediaSource nextSource)
    {
        var old = Interlocked.Exchange(ref _currentMediaSource, nextSource);
        _player.Source = nextSource;
        try { old?.Dispose(); } catch { }
    }

    private async Task<string?> ResolvePlayableLocalPathAsync(TrackItem track, string streamUri, CancellationToken ct)
    {
        if (File.Exists(streamUri))
        {
            return EnsurePlayableFileExtension(streamUri);
        }
        if (Uri.TryCreate(streamUri, UriKind.Absolute, out var fileUri) && fileUri.IsFile && File.Exists(fileUri.LocalPath))
        {
            return EnsurePlayableFileExtension(fileUri.LocalPath);
        }

        if (!streamUri.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
            !streamUri.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            return null;
        }

        var hash = StreamCacheKey(track, streamUri);
        // 通配匹配任意已知音频扩展名（.flac / .mp3 / .m4a / .wav / .ogg），彻底解决 FLAC 缓存未命中重复下载
        var directory = CacheDirectory;
        var existing = FindCachedAudioByPrefix(directory, hash);
        if (!string.IsNullOrWhiteSpace(existing))
        {
            return existing;
        }

        var fallbackExt = GuessAudioExtension(track.Format, streamUri);
        var destinationWithoutExt = Path.Combine(directory, hash);
        var savedPath = await _streamDownloader(streamUri, destinationWithoutExt, fallbackExt, ct).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(savedPath) || !File.Exists(savedPath) || ct.IsCancellationRequested)
        {
            return null;
        }

        TrimStreamCache();
        return savedPath;
    }

    private string StreamCacheKey(TrackItem track, string streamUri)
    {
        var mediaOptions = new Uri(streamUri).Query.TrimStart('?').Split('&')
            .Where(option => option.StartsWith("quality=", StringComparison.OrdinalIgnoreCase) ||
                             option.StartsWith("codec=", StringComparison.OrdinalIgnoreCase))
            .Select(option => option.ToLowerInvariant())
            .OrderBy(option => option, StringComparer.Ordinal);
        var identity = string.Join('\n', _streamCacheNamespace(), track.Id, track.MediaRevision, string.Join('&', mediaOptions));
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(identity))).ToLowerInvariant()[..24];
    }

    private static string? FindCachedAudioByPrefix(string dir, string prefix)
    {
        try
        {
            if (!Directory.Exists(dir)) return null;
            foreach (var f in Directory.EnumerateFiles(dir, $"{prefix}.*"))
            {
                if (f.EndsWith(".tmp", StringComparison.OrdinalIgnoreCase) ||
                    f.EndsWith(".part", StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }
                if (new FileInfo(f).Length > 1024)
                {
                    return EnsurePlayableFileExtension(f);
                }
            }
        }
        catch { }
        return null;
    }

    private static string EnsurePlayableFileExtension(string path)
    {
        if (!path.EndsWith(".audio", StringComparison.OrdinalIgnoreCase)) return path;
        try
        {
            var head = new byte[16];
            int read;
            using (var fs = File.OpenRead(path))
            {
                read = fs.Read(head, 0, head.Length);
            }
            var ext = DetectExtensionByMagic(head.AsSpan(0, read)) ?? ".mp3";
            var target = Path.ChangeExtension(path, ext);
            if (!File.Exists(target))
            {
                File.Move(path, target, overwrite: true);
            }
            return File.Exists(target) ? target : path;
        }
        catch
        {
            return path;
        }
    }

    private static string GuessAudioExtension(string? formatHint, string uri)
    {
        var f = (formatHint ?? string.Empty).ToLowerInvariant();
        if (f.Contains("flac")) return ".flac";
        if (f.Contains("wav")) return ".wav";
        if (f.Contains("alac") || f.Contains("m4a") || f.Contains("aac")) return ".m4a";
        if (f.Contains("ogg") || f.Contains("opus")) return ".ogg";
        if (uri.Contains("quality=128", StringComparison.OrdinalIgnoreCase) ||
            uri.Contains("quality=192", StringComparison.OrdinalIgnoreCase) ||
            uri.Contains("quality=320", StringComparison.OrdinalIgnoreCase))
        {
            return ".mp3";
        }
        return ".mp3";
    }

    private static string? DetectExtensionByMagic(ReadOnlySpan<byte> b)
    {
        if (b.Length < 12) return null;
        if (b[0] == (byte)'f' && b[1] == (byte)'L' && b[2] == (byte)'a' && b[3] == (byte)'C') return ".flac";
        if (b[0] == (byte)'R' && b[1] == (byte)'I' && b[2] == (byte)'F' && b[3] == (byte)'F') return ".wav";
        if (b[0] == (byte)'O' && b[1] == (byte)'g' && b[2] == (byte)'g' && b[3] == (byte)'S') return ".ogg";
        if (b[4] == (byte)'f' && b[5] == (byte)'t' && b[6] == (byte)'y' && b[7] == (byte)'p') return ".m4a";
        if ((b[0] == (byte)'I' && b[1] == (byte)'D' && b[2] == (byte)'3') || (b[0] == 0xFF && (b[1] & 0xE0) == 0xE0)) return ".mp3";
        return null;
    }

    private void CleanupOldPreviewFiles()
    {
        try
        {
            var cutoff = DateTime.UtcNow.AddMinutes(-3);
            foreach (var f in new DirectoryInfo(CacheDirectory).GetFiles("ai-preview-*"))
            {
                if (f.LastWriteTimeUtc < cutoff)
                {
                    try { f.Delete(); } catch { }
                }
            }
        }
        catch { }
    }

    private void TrimStreamCache()
    {
        try
        {
            CleanupOldPreviewFiles();
            var files = new DirectoryInfo(CacheDirectory)
                .GetFiles()
                .Where(file => TrackFerry.CoreBridge.Data.CoreMusicRepository.IsStreamCacheFile(file.Name))
                .OrderByDescending(f => f.LastWriteTimeUtc)
                .Skip(24)
                .ToList();
            foreach (var f in files)
            {
                try { f.Delete(); } catch { }
            }
        }
        catch { }
    }

    /// <summary>
    /// 播放一次性短音频字节（专用于 AI 语音本机试听，返回是否成功出声）。
    /// </summary>
    public async Task<bool> PlayOneShotBytesAsync(byte[] audioBytes, string? contentType = null)
    {
        if (audioBytes is null || audioBytes.Length == 0) return false;
        try
        {
            CleanupOldPreviewFiles();
            var ext = DetectExtensionByMagic(audioBytes)
                ?? (contentType?.Contains("wav", StringComparison.OrdinalIgnoreCase) == true ? ".wav" : ".mp3");
            var path = Path.Combine(CacheDirectory, $"ai-preview-{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()}{ext}");
            await File.WriteAllBytesAsync(path, audioBytes).ConfigureAwait(false);
            var next = MediaSource.CreateFromUri(new Uri(path, UriKind.Absolute));
            var old = Interlocked.Exchange(ref _previewMediaSource, next);
            _previewPlayer.Source = next;
            try { old?.Dispose(); } catch { }
            _previewPlayer.Play();
            return true;
        }
        catch
        {
            return false;
        }
    }

    public Task PlayAsync(CancellationToken ct = default)
    {
        if (_usingSandbox) return _sandboxFallback.PlayAsync(ct);
        try { _player.Play(); } catch { }
        return Task.CompletedTask;
    }

    public Task PauseAsync(CancellationToken ct = default)
    {
        if (_usingSandbox) return _sandboxFallback.PauseAsync(ct);
        SafePauseMediaPlayer();
        return Task.CompletedTask;
    }

    public Task StopAsync(CancellationToken ct = default)
    {
        if (_usingSandbox) return _sandboxFallback.StopAsync(ct);
        try
        {
            _player.Pause();
            _player.PlaybackSession.Position = TimeSpan.Zero;
        }
        catch { }
        return Task.CompletedTask;
    }

    public Task<ulong> SeekAsync(TimeSpan position, CancellationToken ct = default)
    {
        if (_usingSandbox) return _sandboxFallback.SeekAsync(position, ct);
        ulong gen;
        lock (_sync)
        {
            gen = ++_seekGeneration;
        }
        try
        {
            var clamped = position < TimeSpan.Zero ? TimeSpan.Zero : position;
            _player.PlaybackSession.Position = clamped;
        }
        catch { }
        return Task.FromResult(gen);
    }

    public void SetVolume(float linearVolume)
    {
        _userVolume = Math.Clamp(linearVolume, 0f, 1f);
        ApplyEffectiveVolume();
        _sandboxFallback.SetVolume(_userVolume);
    }

    private void ApplyEffectiveVolume()
    {
        try
        {
            _player.Volume = Math.Clamp(_userVolume, 0.0, 1.0);
        }
        catch { }
    }

    public async Task<bool> ConfigureOutputAsync(
        string? deviceId,
        WasapiOutputMode mode,
        bool autoSampleRateSwitch,
        CancellationToken ct = default)
    {
        SelectedDeviceId = deviceId;
        AutoSampleRateSwitch = autoSampleRateSwitch;

        if (!string.IsNullOrWhiteSpace(deviceId) && !string.Equals(deviceId, "default", StringComparison.OrdinalIgnoreCase))
        {
            try
            {
                var info = await DeviceInformation.CreateFromIdAsync(deviceId).AsTask().ConfigureAwait(false);
                if (info is not null)
                {
                    _player.AudioDevice = info;
                }
            }
            catch { }
        }
        else
        {
            try { _player.AudioDevice = null; } catch { }
        }

        // Media Foundation 兜底引擎仅支持共享混音模式，不支持 WASAPI 独占，绝不谎报独占成功
        OutputMode = WasapiOutputMode.Shared;
        await _sandboxFallback.ConfigureOutputAsync(deviceId, WasapiOutputMode.Shared, autoSampleRateSwitch, ct).ConfigureAwait(false);
        return mode != WasapiOutputMode.ExclusiveBitPerfect;
    }

    private void TriggerDeviceRefreshAsync()
    {
        if (Interlocked.Exchange(ref _deviceRefreshRunning, 1) == 1) return;
        _ = Task.Run(async () =>
        {
            try
            {
                var selector = MediaDevice.GetAudioRenderSelector();
                var defaultId = MediaDevice.GetDefaultAudioRenderId(AudioDeviceRole.Default);
                var devices = await DeviceInformation.FindAllAsync(selector).AsTask().ConfigureAwait(false);
                if (devices.Count > 0)
                {
                    var list = new List<AudioDeviceInfo>(devices.Count + 1)
                    {
                        new("default", "系统默认输出设备（跟随 Windows 混音器）", true, false, 192000, 24)
                    };
                    foreach (var d in devices)
                    {
                        list.Add(new AudioDeviceInfo(
                            d.Id,
                            d.Name,
                            string.Equals(d.Id, defaultId, StringComparison.OrdinalIgnoreCase),
                            false,
                            192000,
                            24));
                    }
                    _cachedDevices = list;
                    DevicesRefreshed?.Invoke(this, EventArgs.Empty);
                }
            }
            catch { }
            finally
            {
                Interlocked.Exchange(ref _deviceRefreshRunning, 0);
            }
        });
    }

    public IReadOnlyList<AudioDeviceInfo> EnumerateDevices()
    {
        TriggerDeviceRefreshAsync();
        return _cachedDevices;
    }

    public void ApplyDsp(EqSettings settings)
    {
        lock (_sync)
        {
            _eqEnabled = settings.IsActive;
            var len = Math.Min(settings.GainsDb.Length, _eqGains.Length);
            for (var i = 0; i < len; i++)
            {
                _eqGains[i] = EqPresets.ClampGain(settings.GainsDb[i]);
            }
        }
        // 注：EQ 由原生引擎执行；这条系统播放器兜底路径不处理音效，只记下增益给频谱动画用
        _sandboxFallback.ApplyDsp(settings);
    }

    public TfAudioClockSnapshot ReadClockSnapshot()
    {
        if (_usingSandbox) return _sandboxFallback.ReadClockSnapshot();

        try
        {
            var session = _player.PlaybackSession;
            var pos = session.Position.TotalSeconds;
            var dur = session.NaturalDuration.TotalSeconds;
            if (double.IsNaN(dur) || double.IsInfinity(dur) || dur <= 0.1) dur = _durationSeconds;
            else _durationSeconds = dur;

            var isPlaying = session.PlaybackState == MediaPlaybackState.Playing;
            ulong gen;
            lock (_sync) { gen = _seekGeneration; }

            return new TfAudioClockSnapshot
            {
                PositionSeconds = double.IsNaN(pos) ? 0 : Math.Clamp(pos, 0, Math.Max(dur, pos)),
                DurationSeconds = Math.Max(0.1, dur),
                BufferedSeconds = Math.Max(0.1, dur),
                OutputLatencySeconds = 0.025,
                SampleRateHz = _sampleRateHz,
                BitDepth = _bitDepth,
                IsPlaying = (byte)(isPlaying ? 1 : 0),
                IsExclusiveActive = 0,
                SeekGeneration = gen
            };
        }
        catch
        {
            return _sandboxFallback.ReadClockSnapshot();
        }
    }

    public bool TryCopySpectrum(Span<float> destination32, out float peakLeft, out float peakRight)
    {
        if (_usingSandbox) return _sandboxFallback.TryCopySpectrum(destination32, out peakLeft, out peakRight);

        var snap = ReadClockSnapshot();
        if (snap.IsPlaying == 0)
        {
            destination32[..Math.Min(32, destination32.Length)].Clear();
            peakLeft = 0f;
            peakRight = 0f;
            return true;
        }

        // MediaPlayer 不暴露原始 PCM，按播放时钟 + EQ 轮廓生成平滑频谱包络驱动舞台波形
        var t = snap.PositionSeconds;
        var maxL = 0f;
        var maxR = 0f;
        for (var i = 0; i < 32 && i < destination32.Length; i++)
        {
            var eqIdx = Math.Clamp(i * EqPresets.BandCount / 32, 0, EqPresets.BandCount - 1);
            var eqBoost = _eqEnabled ? (1f + _eqGains[eqIdx] * 0.04f) : 1f;
            var baseWave = 0.28 + 0.34 * Math.Sin(t * (2.6 + i * 0.21) + i * 0.45)
                                + 0.22 * Math.Cos(t * (5.1 + i * 0.13) - i * 0.31);
            var falloff = 1.0 - (i / 42.0);
            var v = (float)Math.Clamp(baseWave * falloff * eqBoost * Math.Max(0.25f, _userVolume), 0.02, 0.96);
            destination32[i] = v;
            if (i < 16) maxL = Math.Max(maxL, v);
            else maxR = Math.Max(maxR, v);
        }
        peakLeft = maxL;
        peakRight = maxR;
        return true;
    }

    private void SafePauseMediaPlayer()
    {
        try { _player.Pause(); } catch { }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _loadCts?.Cancel();
        _loadCts?.Dispose();
        _player.MediaEnded -= OnMediaEnded;
        try { _currentMediaSource?.Dispose(); } catch { }
        try { _previewMediaSource?.Dispose(); } catch { }
        _player.Dispose();
        _previewPlayer.Dispose();
        _sandboxFallback.Dispose();
    }
}
