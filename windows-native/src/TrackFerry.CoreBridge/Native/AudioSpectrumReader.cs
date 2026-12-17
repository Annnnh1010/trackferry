using TrackFerry.CoreBridge.Audio;

namespace TrackFerry.CoreBridge.Native;

/// <summary>
/// 60fps 32 段出声对齐频谱无锁快照读取器。
/// UI 渲染线程（Win2D Draw 循环）直接拉取平滑后的频谱柱高度与峰值回落点，不产生 GC 分配，不跨 FFI 回调。
/// </summary>
public sealed class AudioSpectrumReader
{
    public const int BandCount = TfSpectrumSnapshot.BandCount;

    private readonly IAudioEngine _engine;
    private readonly float[] _rawBands = new float[BandCount];
    private readonly float[] _smoothedBands = new float[BandCount];
    private readonly float[] _peakCaps = new float[BandCount];
    private readonly float[] _peakVelocity = new float[BandCount];

    public AudioSpectrumReader(IAudioEngine engine)
    {
        _engine = engine;
    }

    public ReadOnlySpan<float> SmoothedBands => _smoothedBands;
    public ReadOnlySpan<float> PeakCaps => _peakCaps;
    public float PeakLeft { get; private set; }
    public float PeakRight { get; private set; }

    /// <summary>
    /// 按帧步进拉取最新频谱快照并计算阻尼平滑与峰值重力回落。
    /// </summary>
    /// <param name="deltaSeconds">距离上一帧的秒数。</param>
    public void SampleFrame(float deltaSeconds)
    {
        var dt = Math.Clamp(deltaSeconds, 0.004f, 0.1f);
        var hasSignal = _engine.TryCopySpectrum(_rawBands, out var left, out var right);
        PeakLeft = hasSignal ? left : PeakLeft * MathF.Exp(-dt * 12f);
        PeakRight = hasSignal ? right : PeakRight * MathF.Exp(-dt * 12f);

        var attackAlpha = 1f - MathF.Exp(-dt * 28f);
        var decayAlpha = 1f - MathF.Exp(-dt * 10f);

        for (var i = 0; i < BandCount; i++)
        {
            var target = hasSignal ? Math.Clamp(_rawBands[i], 0f, 1f) : 0f;
            var current = _smoothedBands[i];
            var alpha = target > current ? attackAlpha : decayAlpha;
            var next = current + (target - current) * alpha;
            _smoothedBands[i] = next < 0.002f ? 0f : next;

            if (next >= _peakCaps[i])
            {
                _peakCaps[i] = next;
                _peakVelocity[i] = 0f;
            }
            else
            {
                _peakVelocity[i] += dt * 1.45f;
                _peakCaps[i] = Math.Max(next, _peakCaps[i] - _peakVelocity[i] * dt);
            }
        }
    }

    /// <summary>
    /// 重置所有频谱柱（用于停止播放或切歌瞬间）。
    /// </summary>
    public void Reset()
    {
        Array.Clear(_rawBands);
        Array.Clear(_smoothedBands);
        Array.Clear(_peakCaps);
        Array.Clear(_peakVelocity);
        PeakLeft = 0f;
        PeakRight = 0f;
    }
}
