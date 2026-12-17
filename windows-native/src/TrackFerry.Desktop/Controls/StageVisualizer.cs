using System.Numerics;
using Microsoft.Graphics.Canvas;
using Microsoft.Graphics.Canvas.Brushes;
using Microsoft.Graphics.Canvas.Effects;
using Microsoft.Graphics.Canvas.Geometry;
using Microsoft.Graphics.Canvas.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using TrackFerry.Desktop.Design;
using Windows.Foundation;
using Windows.UI;

namespace TrackFerry.Desktop.Controls;

/// <summary>
/// 播放页共用的一份频谱：平滑、峰值回落、低频鼓点、唱片转速和唱臂位置都在这里算，
/// 底部音波和封面四周的效果读同一份，节奏才对得上。
/// </summary>
internal sealed class StageSpectrum
{
    public const int Count = 64;
    public readonly float[] Bands = new float[Count];
    public readonly float[] Peaks = new float[Count];
    private readonly float[] _peakVel = new float[Count];
    private readonly float[] _raw = new float[TrackFerry.CoreBridge.Native.AudioSpectrumReader.BandCount];
    private float _bassAvg = 0.2f;
    private double _sinceBeat;
    private double _spinSpeed;

    public bool Playing { get; private set; }
    public double Time { get; private set; }
    /// <summary>低频平均，0..1。</summary>
    public float Bass { get; private set; }
    /// <summary>全频平均，0..1。</summary>
    public float Energy { get; private set; }
    /// <summary>鼓点脉冲：踩中时为 1，随后很快回落。</summary>
    public float Beat { get; private set; }
    /// <summary>每踩中一次加一，效果据此生成涟漪。</summary>
    public int BeatSerial { get; private set; }
    /// <summary>封面累计转过的角度。</summary>
    public double SpinDegrees { get; private set; }
    /// <summary>唱臂：0 抬起离盘，1 落在盘上。</summary>
    public float Arm { get; private set; }
    /// <summary>转到满速时每秒多少度；由当前显示方式决定。</summary>
    public double SpinRate { get; set; }

    public void Update(bool playing, Func<float[], bool> read, double dt)
    {
        Playing = playing;
        Time += dt;
        var hasReal = playing && read(_raw);
        var any = false;
        if (hasReal)
        {
            for (var i = 0; i < _raw.Length; i++)
            {
                if (_raw[i] > 0.012f) { any = true; break; }
            }
        }

        var attack = (float)(1 - Math.Exp(-dt * 26));
        var release = (float)(1 - Math.Exp(-dt * 7));
        for (var i = 0; i < Count; i++)
        {
            float target;
            if (!playing || hasReal && !any)
            {
                target = 0;
            }
            else if (any)
            {
                var pos = i * (_raw.Length - 1) / (double)(Count - 1);
                var lo = (int)pos;
                var hi = Math.Min(_raw.Length - 1, lo + 1);
                var f = (float)(pos - lo);
                target = Math.Clamp(_raw[lo] * (1 - f) + _raw[hi] * f, 0.02f, 1f);
            }
            else
            {
                target = Synth(i);
            }

            Bands[i] += (target - Bands[i]) * (target > Bands[i] ? attack : release);

            if (Bands[i] >= Peaks[i])
            {
                Peaks[i] = Bands[i];
                _peakVel[i] = 0;
            }
            else
            {
                _peakVel[i] += (float)(dt * 1.6);
                Peaks[i] = Math.Max(Bands[i], Peaks[i] - _peakVel[i] * (float)dt);
            }
        }

        float bass = 0, all = 0;
        for (var i = 0; i < 6; i++) bass += Bands[i];
        for (var i = 0; i < Count; i++) all += Bands[i];
        Bass = bass / 6f;
        Energy = all / Count;

        _sinceBeat += dt;
        _bassAvg += (Bass - _bassAvg) * (float)(1 - Math.Exp(-dt * 2.2));
        Beat *= (float)Math.Exp(-dt * 5.5);
        if (playing && Bass > _bassAvg * 1.22f + 0.035f && _sinceBeat > 0.24)
        {
            Beat = 1;
            BeatSerial++;
            _sinceBeat = 0;
        }

        // 唱机式的起停：转速慢慢上来、慢慢停下，唱臂先落再转
        var targetSpeed = playing ? SpinRate : 0;
        _spinSpeed += (targetSpeed - _spinSpeed) * (1 - Math.Exp(-dt * (playing ? 1.6 : 2.4)));
        SpinDegrees = (SpinDegrees + _spinSpeed * dt) % 360;
        var armTarget = playing ? 1f : 0f;
        Arm += (armTarget - Arm) * (float)(1 - Math.Exp(-dt * 3.2));
    }

    private float Synth(int i)
    {
        var position = i / (double)(Count - 1);
        return (float)(Math.Sin(position * Math.PI) * (0.16 + 0.09 * Math.Sin(Time * 1.4 - position * 10)));
    }
}

internal enum StageLayer
{
    Wave,
    /// <summary>封面后面：唱片盘、律动点环、涟漪、星轨后半圈、光晕。</summary>
    CoverBack,
    /// <summary>封面前面：唱臂、星轨前半圈。</summary>
    CoverFront,
}

/// <summary>
/// 播放页的音乐可视化，用 Win2D 直接画：
/// 封面显示（封面 / 唱片 / 律动 / 涟漪 / 星轨）与底部音波（经典柱状 / 方块电平 / 镜像声波 / 流光曲线 / 点阵）。
/// </summary>
public sealed class StageVisualizer : UserControl
{
    private const float WaveSide = 40f;

    private readonly CanvasControl _canvas;
    private readonly List<double> _ripples = new();
    private int _lastBeat;
    private double _lastRippleAt = -10;

    internal StageSpectrum? Source { get; set; }
    internal StageLayer Layer { get; set; }
    internal TrackFerryPalette Palette { get; set; } = DesignTokens.ForPreset(ThemePreset.Mist);
    /// <summary>bars / blocks / mirror / flow / dots / off。</summary>
    internal string WaveStyle { get; set; } = "flow";
    /// <summary>cover / vinyl / pulse / ripple / orbit。</summary>
    internal string CoverStyle { get; set; } = "cover";
    /// <summary>封面的半径（封面后/前两层用）。</summary>
    public double CoverRadius { get; set; } = 130;
    /// <summary>音波底边离控件底部多远。</summary>
    public double WaveBottom { get; set; } = 100;
    public double WaveHeight { get; set; } = 104;

    public StageVisualizer()
    {
        _canvas = new CanvasControl { IsHitTestVisible = false, ClearColor = Microsoft.UI.Colors.Transparent };
        _canvas.Draw += OnDraw;
        IsHitTestVisible = false;
        Content = _canvas;
    }

    public void Redraw() => _canvas.Invalidate();

    private float _drawnArm = -1, _drawnEnergy = -1;

    /// <summary>
    /// 封面前那层自上次画过以后有没有变。多数显示方式前面没东西或是静止的高光，不必跟着每帧重画；
    /// 换显示方式、换颜色和改大小时另有一次重画。
    /// </summary>
    internal bool Moving => Source is { } s && CoverStyle switch
    {
        "orbit" => true,
        "vinyl" => Math.Abs(s.Arm - _drawnArm) > 0.001f,
        "glass" => Math.Abs(s.Energy - _drawnEnergy) > 0.02f,
        _ => false,
    };

    private void OnDraw(CanvasControl sender, CanvasDrawEventArgs args)
    {
        var s = Source;
        if (s is null) return;
        var w = (float)sender.ActualWidth;
        var h = (float)sender.ActualHeight;
        if (w < 20 || h < 20) return;
        var ds = args.DrawingSession;
        ds.Antialiasing = CanvasAntialiasing.Antialiased;

        switch (Layer)
        {
            case StageLayer.Wave:
                if (WaveStyle != "off") DrawWave(sender, ds, w, h, s);
                break;
            case StageLayer.CoverBack:
                DrawCoverBack(sender, ds, w, h, s);
                break;
            case StageLayer.CoverFront:
                DrawCoverFront(ds, w, h, s);
                break;
        }
    }

    // ───────────────────────── 颜色 ─────────────────────────

    private Color Spectral(double t, double alpha = 1)
    {
        var a = Palette.Teal;
        var b = Palette.Stone;
        var f = Math.Clamp(t, 0, 1);
        return Color.FromArgb(
            (byte)Math.Clamp(alpha * 255, 0, 255),
            (byte)(a.R + (b.R - a.R) * f),
            (byte)(a.G + (b.G - a.G) * f),
            (byte)(a.B + (b.B - a.B) * f));
    }

    private static Color WithAlpha(Color c, double alpha) =>
        Color.FromArgb((byte)Math.Clamp(alpha * 255, 0, 255), c.R, c.G, c.B);

    private Color Glint(double alpha) => Palette.IsDark
        ? Color.FromArgb((byte)Math.Clamp(alpha * 255, 0, 255), 255, 255, 255)
        : WithAlpha(Palette.Ink, alpha * 0.8);

    // 柔光用的效果建一次反复用，每帧只换底片
    private readonly GaussianBlurEffect _soft = new() { BorderMode = EffectBorderMode.Soft, Optimization = EffectOptimization.Speed };
    private readonly OpacityEffect _faded = new();

    /// <summary>先画到一张底片上，再叠一层高斯柔光，亮部才有发光感。</summary>
    private void WithGlow(ICanvasResourceCreator rc, CanvasDrawingSession ds, float blur, float glowOpacity, Action<CanvasDrawingSession> draw)
    {
        using var list = new CanvasCommandList(rc);
        using (var inner = list.CreateDrawingSession()) draw(inner);
        _soft.Source = list;
        _soft.BlurAmount = blur;
        _faded.Source = _soft;
        _faded.Opacity = glowOpacity;
        if (Palette.IsDark)
        {
            var old = ds.Blend;
            ds.Blend = CanvasBlend.Add;
            ds.DrawImage(_faded);
            ds.Blend = old;
        }
        else
        {
            ds.DrawImage(_faded);
        }
        ds.DrawImage(list);
        _soft.Source = null; // 底片马上释放，别留着引用
    }

    // ───────────────────────── 底部音波 ─────────────────────────

    private void DrawWave(ICanvasResourceCreator rc, CanvasDrawingSession ds, float w, float h, StageSpectrum s)
    {
        var baseY = h - (float)WaveBottom;
        if (!s.Playing && s.Energy < 0.015f) return;
        var top = Math.Max(4f, baseY - (float)WaveHeight);
        var left = WaveSide;
        var right = w - WaveSide;
        if (right - left < 80) return;

        // 没点亮的小点几乎透明，直接画；放进柔光里要多画一遍，又看不出差别
        if (WaveStyle == "dots") DrawDotMatrix(ds, left, right, top, baseY, s, lit: false);
        WithGlow(rc, ds, Palette.IsDark ? 5f : 3f, Palette.IsDark ? 0.45f : 0.18f, g =>
        {
            switch (WaveStyle)
            {
                case "bars": DrawDottedBars(g, left, right, top, baseY, s); break;
                case "blocks": DrawLevelBlocks(g, left, right, top, baseY, s); break;
                case "mirror": DrawMirrorDots(g, left, right, top, baseY, s); break;
                case "dots": DrawDotMatrix(g, left, right, top, baseY, s, lit: true); break;
                default: DrawFlowCurves(rc, g, left, right, top, baseY, s); break;
            }
        });
    }

    /// <summary>频带按位置取，两头稍微收一点，避免最高频那几格老是空着。</summary>
    private static float BandAt(StageSpectrum s, double t)
    {
        var pos = Math.Clamp(t, 0, 1) * (StageSpectrum.Count - 1) * 0.86;
        var lo = (int)pos;
        var f = (float)(pos - lo);
        return s.Bands[lo] * (1 - f) + s.Bands[Math.Min(StageSpectrum.Count - 1, lo + 1)] * f;
    }

    private static float PeakAt(StageSpectrum s, double t)
    {
        var idx = (int)Math.Round(Math.Clamp(t, 0, 1) * (StageSpectrum.Count - 1) * 0.86);
        return s.Peaks[idx];
    }

    private void DrawDottedBars(CanvasDrawingSession g, float left, float right, float top, float baseY, StageSpectrum s)
    {
        var cols = Math.Clamp((int)((right - left) / 8), 42, 192);
        var step = (right - left) / cols;
        var radius = Math.Min(step * 0.21f, 2.4f);
        for (var column = 0; column < cols; column++)
        {
            var fraction = column / (double)(cols - 1);
            var center = left + step * (column + 0.5f);
            var height = (baseY - top) * MathF.Sqrt(BandAt(s, fraction));
            if (height < 1) continue;
            g.FillRoundedRectangle(new Rect(center - radius, baseY - height, radius * 2, height),
                radius, radius, Spectral(fraction, 0.38 + 0.6 * height / (baseY - top)));
        }
    }

    /// <summary>方块电平：一格格亮起的电平表，下青上暖，熄灭的格子留一点底色。</summary>
    private void DrawLevelBlocks(CanvasDrawingSession g, float left, float right, float top, float baseY, StageSpectrum s)
    {
        var cols = Math.Clamp((int)((right - left) / 14), 32, 148);
        const int rows = 9;
        var step = (right - left) / cols;
        var bw = Math.Min(11, step * 0.65f);
        var pitch = (baseY - top) / rows;
        var bh = pitch * 0.68f;
        for (var c = 0; c < cols; c++)
        {
            var t = c / (double)(cols - 1);
            var x = left + step * c + (step - bw) / 2;
            var lit = BandAt(s, t) * rows;
            var peak = (int)Math.Min(rows - 1, PeakAt(s, t) * rows);
            for (var k = 0; k < rows; k++)
            {
                var y = baseY - pitch * (k + 1) + (pitch - bh) / 2;
                var rect = new Rect(x, y, bw, bh);
                var on = Math.Clamp(lit - k, 0, 1);
                if (on > 0.05)
                {
                    var color = Spectral(0.05 + k / (double)(rows - 1) * 0.9, 0.35 + 0.65 * on);
                    g.FillRoundedRectangle(rect, 2.2f, 2.2f, color);
                }
                else if (k == peak && peak > 0)
                {
                    g.FillRoundedRectangle(rect, 2.2f, 2.2f, Glint(0.75));
                }
            }
        }
    }

    /// <summary>镜像声波：以中线为轴上下对称的点列，越往外越淡越小。</summary>
    private void DrawMirrorDots(CanvasDrawingSession g, float left, float right, float top, float baseY, StageSpectrum s)
    {
        var cols = Math.Clamp((int)((right - left) / 10), 52, 180);
        var mid = (top + baseY) / 2;
        var half = (baseY - top) / 2;
        var step = (right - left) / cols;
        var r = Math.Min(step * 0.18f, 1.75f);
        var pitch = r * 2.6f;
        var rows = (int)(half / pitch);
        for (var c = 0; c < cols; c++)
        {
            var t = c / (double)(cols - 1);
            // 中间放低频，两边对称往高频走，左右看起来像一对翅膀
            var f = Math.Abs(t * 2 - 1);
            var v = BandAt(s, f);
            var x = left + step * (c + 0.5f);
            var color = Spectral(t);
            var lit = v * rows;
            g.FillCircle(x, mid, r, WithAlpha(color, 0.9));
            for (var k = 1; k <= rows; k++)
            {
                var on = Math.Clamp(lit - k + 1, 0, 1);
                if (on <= 0.02) break;
                var fall = 1 - (k / (double)rows) * 0.7;
                var rr = r * (float)(0.55 + 0.45 * fall);
                var a = on * fall;
                g.FillCircle(x, mid - pitch * k, rr, WithAlpha(color, a));
                g.FillCircle(x, mid + pitch * k, rr, WithAlpha(color, a * 0.8));
            }
        }
    }

    /// <summary>点阵：整片点阵都在，被音乐点亮的那部分变大变亮，熄灭处只剩细小的底点。lit 选这次画哪一种。</summary>
    private void DrawDotMatrix(CanvasDrawingSession g, float left, float right, float top, float baseY, StageSpectrum s, bool lit)
    {
        var cols = Math.Clamp((int)((right - left) / 7), 64, 220);
        const int rows = 8;
        var stepX = (right - left) / cols;
        var stepY = (baseY - top) / rows;
        var rMax = Math.Min(stepX, stepY) * 0.36f;
        var idle = WithAlpha(Palette.Ink, 0.035);
        var sweep = s.Time * 0.35 % 1.0;
        for (var c = 0; c < cols; c++)
        {
            var t = c / (double)(cols - 1);
            var level = BandAt(s, t) * rows;
            var x = left + stepX * (c + 0.5f);
            // 一道很淡的亮带从左往右扫，静音时点阵也不死板
            var shine = Math.Max(0, 1 - Math.Abs(t - sweep) * 9) * 0.25;
            for (var k = 0; k < rows; k++)
            {
                var on = Math.Clamp(level - k, 0, 1);
                if (on > 0.04 != lit) continue;
                var y = baseY - stepY * (k + 0.5f);
                if (lit)
                {
                    g.FillCircle(x, y, rMax * (0.55f + 0.45f * (float)on), Spectral(t, 0.4 + 0.6 * on));
                }
                else
                {
                    g.FillCircle(x, y, rMax * 0.32f, shine > 0.01 ? Glint(0.12 + shine) : idle);
                }
            }
        }
    }

    // 每帧都用的描边样式和曲线点，建一次反复用
    private readonly CanvasStrokeStyle _flowStroke = new() { StartCap = CanvasCapStyle.Round, EndCap = CanvasCapStyle.Round, LineJoin = CanvasLineJoin.Round };
    private readonly Vector2[] _flowUpper = new Vector2[FlowPoints], _flowLower = new Vector2[FlowPoints];
    private readonly float[] _flowSpec = new float[FlowPoints];
    private const int FlowPoints = 48;
    private const int FlowStops = 7;
    // 两端收尖和渐变淡出只跟位置有关，算一次就够
    private static readonly float[] FlowEnvelope = Taper(FlowPoints, 1.65);
    private static readonly float[] FlowFade = Taper(FlowStops, 0.85);

    /// <summary>末点的正弦会因误差略小于 0，不夹住开方就成了 NaN。</summary>
    private static float[] Taper(int count, double power)
    {
        var values = new float[count];
        for (var i = 0; i < count; i++) values[i] = (float)Math.Pow(Math.Max(0, Math.Sin(i / (double)(count - 1) * Math.PI)), power);
        return values;
    }

    // 三层交错液态丝绸光带（由远及近，叠加出柔润通透的极光纵深感）
    private readonly record struct FlowLayer(float Speed, float Freq, float Phase, float Scale, float FillAlpha, float LineAlpha, float Thickness);
    private static readonly FlowLayer[] DarkFlow =
    [
        new(1.15f, 2.2f, 2.1f, 0.72f, 0.14f, 0.34f, 1.1f),
        new(-1.55f, 3.1f, 4.4f, 0.86f, 0.20f, 0.56f, 1.5f),
        new(2.05f, 2.6f, 0.0f, 1.00f, 0.30f, 0.94f, 2.2f),
    ];
    private static readonly FlowLayer[] LightFlow =
    [
        new(1.15f, 2.2f, 2.1f, 0.72f, 0.10f, 0.24f, 1.1f),
        new(-1.55f, 3.1f, 4.4f, 0.86f, 0.15f, 0.42f, 1.5f),
        new(2.05f, 2.6f, 0.0f, 1.00f, 0.22f, 0.80f, 2.2f),
    ];

    /// <summary>液态丝绸流光波：多层相位交错的对称光绸丝带 + 游走流光高光丝线 + 鼓点呼吸柔光，零锯齿。</summary>
    private void DrawFlowCurves(ICanvasResourceCreator rc, CanvasDrawingSession g, float left, float right, float top, float baseY, StageSpectrum s)
    {
        const int pts = FlowPoints;
        var round = _flowStroke;
        var span = baseY - top;
        var midY = top + span * 0.56f;
        var maxHalf = span * 0.48f;
        var width = right - left;
        var dark = Palette.IsDark;

        // 提取 4 个频段能量（低频鼓点 / 暖中低 / 旋律中高 / 泛音高亮），驱动丝滑谐波而非锯齿折线
        float AvgBand(int start, int end)
        {
            float sum = 0;
            var count = Math.Max(1, end - start);
            for (var i = start; i < end && i < StageSpectrum.Count; i++) sum += s.Bands[i];
            return sum / count;
        }
        var bass = MathF.Sqrt(Math.Clamp(s.Bass, 0f, 1f));
        var midLow = MathF.Sqrt(Math.Clamp(AvgBand(6, 18), 0f, 1f));
        var midHigh = MathF.Sqrt(Math.Clamp(AvgBand(18, 36), 0f, 1f));
        var treble = MathF.Sqrt(Math.Clamp(AvgBand(36, 56), 0f, 1f));
        var energy = MathF.Sqrt(Math.Clamp(s.Energy, 0f, 1f));
        var beatLift = 1f + s.Beat * 0.24f;
        var time = (float)s.Time;

        // 沿水平方向构造三色流光渐变，带一道缓慢游走的柔亮光段
        var sheen = (float)((s.Time * 0.22) % 1.0);
        Color RibbonColor(double t, double alpha)
        {
            var baseCol = Spectral(t, 1.0);
            var mix = Math.Max(0, 1.0 - Math.Abs(t - sheen) * 3.8);
            var hi = dark ? Color.FromArgb(255, 255, 255, 255) : Palette.StoneHi;
            var r = (byte)Math.Clamp(baseCol.R + (hi.R - baseCol.R) * mix * (dark ? 0.42 : 0.28), 0, 255);
            var gr = (byte)Math.Clamp(baseCol.G + (hi.G - baseCol.G) * mix * (dark ? 0.42 : 0.28), 0, 255);
            var b = (byte)Math.Clamp(baseCol.B + (hi.B - baseCol.B) * mix * (dark ? 0.42 : 0.28), 0, 255);
            return Color.FromArgb((byte)Math.Clamp(alpha * 255, 0, 255), r, gr, b);
        }

        // 各层颜色一样，只差浓淡：一帧只建一支渐变，画之前改不透明度
        var stops = new CanvasGradientStop[FlowStops];
        for (var i = 0; i < stops.Length; i++)
        {
            var pos = i / (double)(stops.Length - 1);
            stops[i] = new CanvasGradientStop { Position = (float)pos, Color = RibbonColor(pos, FlowFade[i]) };
        }
        using var flow = new CanvasLinearGradientBrush(rc, stops)
        {
            StartPoint = new Vector2(left, midY),
            EndPoint = new Vector2(right, midY),
        };

        // 5 抽头空间平滑取局部频谱，让丝带保留真实乐句轮廓但不出现任何毛刺锯齿
        float SmoothBand(double t)
        {
            var c = BandAt(s, t);
            var l1 = BandAt(s, Math.Max(0, t - 0.035));
            var r1 = BandAt(s, Math.Min(1, t + 0.035));
            var l2 = BandAt(s, Math.Max(0, t - 0.075));
            var r2 = BandAt(s, Math.Min(1, t + 0.075));
            return c * 0.34f + (l1 + r1) * 0.23f + (l2 + r2) * 0.10f;
        }

        // 三层共用同一份局部频谱
        for (var i = 0; i < pts; i++) _flowSpec[i] = MathF.Sqrt(Math.Clamp(SmoothBand(i / (double)(pts - 1)), 0f, 1f));

        var upper = _flowUpper;
        var lower = _flowLower;

        foreach (var cfg in dark ? DarkFlow : LightFlow)
        {
            for (var i = 0; i < pts; i++)
            {
                var t = i / (double)(pts - 1);
                var x = left + width * (float)t;
                var env = FlowEnvelope[i]; // 两端柔和收尖融进空气
                var localSpec = _flowSpec[i];

                var w1 = MathF.Sin((float)(t * Math.PI * cfg.Freq) + time * cfg.Speed + cfg.Phase) * (0.42f + bass * 0.58f);
                var w2 = MathF.Sin((float)(t * Math.PI * (cfg.Freq * 1.85f)) - time * (cfg.Speed * 1.32f) + cfg.Phase * 1.4f) * (0.28f + midLow * 0.48f);
                var w3 = MathF.Cos((float)(t * Math.PI * (cfg.Freq * 2.9f)) + time * (cfg.Speed * 1.8f)) * (0.14f + midHigh * 0.32f + treble * 0.18f);

                // 脊线偏移（丝绸整体波浪感）+ 丝带厚度（随音乐能量舒张）
                var crest = (w1 * 0.52f + w2 * 0.32f + w3 * 0.16f) * env * maxHalf * cfg.Scale * (0.38f + energy * 0.72f) * beatLift;
                var thickness = (0.12f + localSpec * 0.44f + energy * 0.24f) * env * maxHalf * cfg.Scale * beatLift;
                var asym = (w2 - w3) * 0.26f * thickness;

                upper[i] = new Vector2(x, midY + crest - thickness + asym);
                lower[i] = new Vector2(x, midY + crest * 0.55f + thickness * 0.82f + asym * 0.4f);
            }

            // 1. 丝绸光带柔和半透明填充
            using (var ribbonGeo = SmoothRibbon(rc, upper, lower))
            {
                flow.Opacity = cfg.FillAlpha;
                g.FillGeometry(ribbonGeo, flow);
            }

            // 2. 丝绸上沿主光丝（流光亮点沿曲线平滑游走）
            using (var topLine = Smooth(rc, upper, false, baseY))
            {
                flow.Opacity = cfg.LineAlpha;
                g.DrawGeometry(topLine, flow, cfg.Thickness, round);
            }

            // 3. 丝绸下沿细回声丝线，强化玻璃水波折光感
            using (var botLine = Smooth(rc, lower, false, baseY))
            {
                flow.Opacity = cfg.LineAlpha * 0.48f;
                g.DrawGeometry(botLine, flow, MathF.Max(0.9f, cfg.Thickness * 0.55f), round);
            }
        }

        // 中心极细水平光丝 + 鼓点柔光核：稳住整条丝绸波的视觉重心
        flow.Opacity = dark ? 0.32f + s.Beat * 0.28f : 0.20f + s.Beat * 0.18f;
        g.DrawLine(new Vector2(left, midY), new Vector2(right, midY), flow, 1.0f, round);
        if (s.Beat > 0.08f)
        {
            using var pulseGlow = new CanvasRadialGradientBrush(rc, new[]
            {
                new CanvasGradientStop { Position = 0f, Color = Glint((dark ? 0.28 : 0.14) * s.Beat) },
                new CanvasGradientStop { Position = 1f, Color = Glint(0) },
            })
            {
                Center = new Vector2(left + width * 0.5f, midY),
                RadiusX = width * 0.36f,
                RadiusY = maxHalf * 0.65f,
            };
            g.FillEllipse(pulseGlow.Center, pulseGlow.RadiusX, pulseGlow.RadiusY, pulseGlow);
        }
    }

    /// <summary>把上下两条曲线用 Catmull-Rom 三次贝塞尔首尾平滑闭合成一条液态丝绸光带。</summary>
    private static CanvasGeometry SmoothRibbon(ICanvasResourceCreator rc, Vector2[] upper, Vector2[] lower)
    {
        using var pb = new CanvasPathBuilder(rc);
        pb.BeginFigure(upper[0]);
        for (var i = 0; i < upper.Length - 1; i++)
        {
            var p0 = i > 0 ? upper[i - 1] : upper[i];
            var p1 = upper[i];
            var p2 = upper[i + 1];
            var p3 = i + 2 < upper.Length ? upper[i + 2] : p2;
            pb.AddCubicBezier(p1 + (p2 - p0) / 6f, p2 - (p3 - p1) / 6f, p2);
        }
        pb.AddLine(lower[^1]);
        for (var i = lower.Length - 1; i > 0; i--)
        {
            var p0 = i + 1 < lower.Length ? lower[i + 1] : lower[i];
            var p1 = lower[i];
            var p2 = lower[i - 1];
            var p3 = i - 2 >= 0 ? lower[i - 2] : p2;
            pb.AddCubicBezier(p1 + (p2 - p0) / 6f, p2 - (p3 - p1) / 6f, p2);
        }
        pb.EndFigure(CanvasFigureLoop.Closed);
        return CanvasGeometry.CreatePath(pb);
    }

    /// <summary>把点串成连续三次贝塞尔（Catmull-Rom），closed 时向下封口用来填色。</summary>
    private static CanvasGeometry Smooth(ICanvasResourceCreator rc, Vector2[] p, bool closed, float baseY)
    {
        using var pb = new CanvasPathBuilder(rc);
        if (closed)
        {
            pb.BeginFigure(new Vector2(p[0].X, baseY));
            pb.AddLine(p[0]);
        }
        else
        {
            pb.BeginFigure(p[0]);
        }
        for (var i = 0; i < p.Length - 1; i++)
        {
            var p0 = i > 0 ? p[i - 1] : p[i];
            var p1 = p[i];
            var p2 = p[i + 1];
            var p3 = i + 2 < p.Length ? p[i + 2] : p2;
            pb.AddCubicBezier(p1 + (p2 - p0) / 6f, p2 - (p3 - p1) / 6f, p2);
        }
        if (closed)
        {
            pb.AddLine(new Vector2(p[^1].X, baseY));
            pb.EndFigure(CanvasFigureLoop.Closed);
        }
        else
        {
            pb.EndFigure(CanvasFigureLoop.Open);
        }
        return CanvasGeometry.CreatePath(pb);
    }

    // ───────────────────────── 封面四周 ─────────────────────────

    private void DrawCoverBack(ICanvasResourceCreator rc, CanvasDrawingSession ds, float w, float h, StageSpectrum s)
    {
        var c = new Vector2(w / 2, h / 2);
        var r = (float)CoverRadius;
        var edge = Math.Min(w, h) / 2 - 4;

        switch (CoverStyle)
        {
            case "vinyl":
                DrawVinylDisc(rc, ds, c, edge - 6, s);
                break;
            case "pulse":
                DrawHalo(rc, ds, c, r, s, 1.4f);
                WithGlow(rc, ds, 5f, Palette.IsDark ? 0.9f : 0.3f, g => DrawPulseRing(g, c, r, edge, s));
                break;
            case "ripple":
                DrawHalo(rc, ds, c, r, s, 1.5f);
                DrawRipples(rc, ds, c, r, edge, s);
                break;
            case "orbit":
                DrawHalo(rc, ds, c, r, s, 1.3f);
                WithGlow(rc, ds, 4f, Palette.IsDark ? 0.9f : 0.3f, g => DrawOrbits(g, c, r, s, front: false));
                break;
            case "glass":
                DrawHalo(rc, ds, c, r * 1.12f, s, 1.32f);
                DrawCrystalBackShadow(rc, ds, c, r);
                break;
            default:
                DrawHalo(rc, ds, c, r * 1.05f, s, 1.25f);
                break;
        }
    }

    private void DrawCoverFront(CanvasDrawingSession ds, float w, float h, StageSpectrum s)
    {
        (_drawnArm, _drawnEnergy) = (s.Arm, s.Energy);
        var c = new Vector2(w / 2, h / 2);
        var r = (float)CoverRadius;
        switch (CoverStyle)
        {
            case "vinyl":
                DrawTonearm(ds, c, Math.Min(w, h) / 2 - 10, s);
                break;
            case "orbit":
                DrawOrbits(ds, c, r, s, front: true);
                break;
            case "glass":
                DrawCrystalSticker(ds, c, r, s);
                break;
            case "ripple":
                // 玻璃唱盘的高光边：上亮下暗
                using (var rim = new CanvasLinearGradientBrush(ds, new[]
                {
                    new CanvasGradientStop { Position = 0, Color = Color.FromArgb(170, 255, 255, 255) },
                    new CanvasGradientStop { Position = 0.45f, Color = Color.FromArgb(20, 255, 255, 255) },
                    new CanvasGradientStop { Position = 1, Color = Color.FromArgb(90, 255, 255, 255) },
                })
                {
                    StartPoint = new Vector2(c.X - r, c.Y - r),
                    EndPoint = new Vector2(c.X + r, c.Y + r),
                })
                {
                    ds.DrawCircle(c, r - 0.5f, rim, 1.6f);
                }
                break;
        }
    }

    /// <summary>封面背后一团随低频呼吸的彩色柔光。</summary>
    private void DrawHalo(ICanvasResourceCreator rc, CanvasDrawingSession ds, Vector2 c, float r, StageSpectrum s, float reach)
    {
        var strength = Palette.IsDark ? 0.26 + s.Bass * 0.34 + s.Beat * 0.12 : 0.14 + s.Bass * 0.18;
        var tint = Spectral(0.5 + 0.45 * Math.Sin(s.Time * 0.23));
        using var brush = new CanvasRadialGradientBrush(rc, new[]
        {
            new CanvasGradientStop { Position = 0.55f, Color = WithAlpha(tint, strength) },
            new CanvasGradientStop { Position = 1f, Color = WithAlpha(tint, 0) },
        })
        {
            Center = c,
            RadiusX = r * reach,
            RadiusY = r * reach,
        };
        ds.FillCircle(c, r * reach, brush);
    }

    /// <summary>水晶贴底层立体贴合投影与透底微折射光。</summary>
    private void DrawCrystalBackShadow(ICanvasResourceCreator rc, CanvasDrawingSession ds, Vector2 c, float r)
    {
        var dark = Palette.IsDark;
        var rect = new Rect(c.X - r, c.Y - r + 7, r * 2, r * 2);
        using var shadowGeo = CanvasGeometry.CreateRoundedRectangle(rc, rect, 28f, 28f);
        ds.FillGeometry(shadowGeo, Color.FromArgb((byte)(dark ? 78 : 34), 0, 0, 0));
    }

    /// <summary>光学水晶贴封层：曲面滴胶弧光 + 5px 厚水晶折射倒角 + 内部焦散反光 + 锐利镜面棱边。</summary>
    private void DrawCrystalSticker(CanvasDrawingSession ds, Vector2 c, float r, StageSpectrum s)
    {
        var dark = Palette.IsDark;
        const float corner = 26f;
        var rect = new Rect(c.X - r, c.Y - r, r * 2, r * 2);
        using var clipGeo = CanvasGeometry.CreateRoundedRectangle(ds, rect, corner, corner);
        using (ds.CreateLayer(1f, clipGeo))
        {
            // 1. 水晶贴隆起曲面：上方自然柔和弧形镜面反射（非生硬斜条）
            var domeCenter = new Vector2(c.X - r * 0.14f, c.Y - r * 0.92f);
            using (var domeBrush = new CanvasRadialGradientBrush(ds, new[]
            {
                new CanvasGradientStop { Position = 0f, Color = Color.FromArgb((byte)(dark ? 116 : 138), 255, 255, 255) },
                new CanvasGradientStop { Position = 0.56f, Color = Color.FromArgb((byte)(dark ? 44 : 58), 255, 255, 255) },
                new CanvasGradientStop { Position = 0.88f, Color = Color.FromArgb((byte)(dark ? 14 : 20), 255, 255, 255) },
                new CanvasGradientStop { Position = 1f, Color = Color.FromArgb(0, 255, 255, 255) },
            })
            {
                Center = domeCenter,
                RadiusX = r * 1.38f,
                RadiusY = r * 0.94f,
            })
            {
                ds.FillEllipse(domeCenter, r * 1.38f, r * 0.94f, domeBrush);
            }

            // 2. 顶部极细腻曲面高光月牙缘（强化滴胶水晶的饱满弧度）
            var crestCenter = new Vector2(c.X - r * 0.08f, c.Y - r * 0.72f);
            using (var crestBrush = new CanvasRadialGradientBrush(ds, new[]
            {
                new CanvasGradientStop { Position = 0f, Color = Color.FromArgb((byte)(dark ? 68 : 88), 255, 255, 255) },
                new CanvasGradientStop { Position = 0.72f, Color = Color.FromArgb(0, 255, 255, 255) },
            })
            {
                Center = crestCenter,
                RadiusX = r * 0.78f,
                RadiusY = r * 0.30f,
            })
            {
                ds.FillEllipse(crestCenter, r * 0.78f, r * 0.30f, crestBrush);
            }

            // 3. 水晶砖内部底缘折射焦散光（光线穿过厚玻璃在底角折回，随音乐能量微息）
            var breath = 0.88f + s.Energy * 0.24f;
            var causticCenter = new Vector2(c.X + r * 0.22f, c.Y + r * 0.96f);
            var tint = Spectral(0.68, 1.0);
            using (var caustic = new CanvasRadialGradientBrush(ds, new[]
            {
                new CanvasGradientStop { Position = 0f, Color = Color.FromArgb((byte)Math.Clamp((dark ? 88 : 74) * breath, 0, 255), 255, 255, 255) },
                new CanvasGradientStop { Position = 0.45f, Color = WithAlpha(tint, (dark ? 0.26 : 0.18) * breath) },
                new CanvasGradientStop { Position = 1f, Color = Color.FromArgb(0, 255, 255, 255) },
            })
            {
                Center = causticCenter,
                RadiusX = r * 0.95f,
                RadiusY = r * 0.42f,
            })
            {
                ds.FillEllipse(causticCenter, r * 0.95f, r * 0.42f, caustic);
            }

            // 4. 5.5px 厚水晶折射倒角带（四周像真实 5mm 光学透明玻璃边缘的折光厚度）
            const float bevelInset = 3.2f;
            var bevelRect = new Rect(rect.X + bevelInset, rect.Y + bevelInset, rect.Width - bevelInset * 2, rect.Height - bevelInset * 2);
            using (var bevelBrush = new CanvasLinearGradientBrush(ds, new[]
            {
                new CanvasGradientStop { Position = 0f, Color = Color.FromArgb((byte)(dark ? 118 : 148), 255, 255, 255) },
                new CanvasGradientStop { Position = 0.35f, Color = Color.FromArgb((byte)(dark ? 28 : 38), 255, 255, 255) },
                new CanvasGradientStop { Position = 0.68f, Color = Color.FromArgb((byte)(dark ? 22 : 18), 0, 0, 0) },
                new CanvasGradientStop { Position = 1f, Color = Color.FromArgb((byte)(dark ? 96 : 112), 255, 255, 255) },
            })
            {
                StartPoint = new Vector2((float)rect.X, (float)rect.Y),
                EndPoint = new Vector2((float)(rect.X + rect.Width), (float)(rect.Y + rect.Height)),
            })
            {
                ds.DrawRoundedRectangle(bevelRect, corner - bevelInset, corner - bevelInset, bevelBrush, 5.5f);
            }

            // 5. 内侧晶面折光细线（玻璃厚度内缘的极细折射边界）
            const float innerInset = 6.4f;
            var innerRect = new Rect(rect.X + innerInset, rect.Y + innerInset, rect.Width - innerInset * 2, rect.Height - innerInset * 2);
            using (var innerLine = new CanvasLinearGradientBrush(ds, new[]
            {
                new CanvasGradientStop { Position = 0f, Color = Color.FromArgb((byte)(dark ? 72 : 84), 255, 255, 255) },
                new CanvasGradientStop { Position = 0.5f, Color = Color.FromArgb(14, 255, 255, 255) },
                new CanvasGradientStop { Position = 1f, Color = Color.FromArgb((byte)(dark ? 54 : 62), 255, 255, 255) },
            })
            {
                StartPoint = new Vector2((float)rect.X, (float)rect.Y),
                EndPoint = new Vector2((float)(rect.X + rect.Width), (float)(rect.Y + rect.Height)),
            })
            {
                ds.DrawRoundedRectangle(innerRect, corner - innerInset, corner - innerInset, innerLine, 0.9f);
            }
        }

        // 6. 最外缘锐利镜面水晶棱线（左上纯白高光，右下清透折光）
        var rimRect = new Rect(rect.X + 0.75, rect.Y + 0.75, rect.Width - 1.5, rect.Height - 1.5);
        using var outerRim = new CanvasLinearGradientBrush(ds, new[]
        {
            new CanvasGradientStop { Position = 0f, Color = Color.FromArgb(232, 255, 255, 255) },
            new CanvasGradientStop { Position = 0.28f, Color = Color.FromArgb(110, 255, 255, 255) },
            new CanvasGradientStop { Position = 0.55f, Color = Color.FromArgb((byte)(dark ? 36 : 44), 255, 255, 255) },
            new CanvasGradientStop { Position = 1f, Color = Color.FromArgb(165, 255, 255, 255) },
        })
        {
            StartPoint = new Vector2((float)rect.X, (float)rect.Y),
            EndPoint = new Vector2((float)(rect.X + rect.Width), (float)(rect.Y + rect.Height)),
        };
        ds.DrawRoundedRectangle(rimRect, corner - 0.75f, corner - 0.75f, outerRim, 1.5f);
    }

    /// <summary>黑胶唱盘：细密纹路、两道不随盘转的反光、随盘转的几道暗纹，转起来才看得出来。</summary>
    private void DrawVinylDisc(ICanvasResourceCreator rc, CanvasDrawingSession ds, Vector2 c, float R, StageSpectrum s)
    {
        // 底下的投影
        using (var shadow = new CanvasRadialGradientBrush(rc, new[]
        {
            new CanvasGradientStop { Position = 0.86f, Color = Color.FromArgb(90, 0, 0, 0) },
            new CanvasGradientStop { Position = 1f, Color = Color.FromArgb(0, 0, 0, 0) },
        })
        {
            Center = c + new Vector2(0, 6),
            RadiusX = R * 1.06f,
            RadiusY = R * 1.06f,
        })
        {
            ds.FillCircle(c + new Vector2(0, 6), R * 1.06f, shadow);
        }

        using (var body = new CanvasRadialGradientBrush(rc, new[]
        {
            new CanvasGradientStop { Position = 0f, Color = Color.FromArgb(255, 30, 30, 34) },
            new CanvasGradientStop { Position = 0.7f, Color = Color.FromArgb(255, 18, 18, 21) },
            new CanvasGradientStop { Position = 1f, Color = Color.FromArgb(255, 8, 8, 10) },
        })
        {
            Center = c,
            RadiusX = R,
            RadiusY = R,
        })
        {
            ds.FillCircle(c, R, body);
        }

        var label = (float)CoverRadius;
        for (var g = label + 6; g < R - 4; g += 2.6f)
        {
            var a = 10 + (int)(Math.Sin(g * 0.9) * 5 + 5);
            ds.DrawCircle(c, g, Color.FromArgb((byte)a, 255, 255, 255), 0.6f);
        }
        // 两圈稍明显的曲间空白
        ds.DrawCircle(c, label + (R - label) * 0.38f, Color.FromArgb(34, 0, 0, 0), 2.4f);
        ds.DrawCircle(c, label + (R - label) * 0.70f, Color.FromArgb(34, 0, 0, 0), 2.4f);

        // 随盘转的暗纹
        var spin = (float)(s.SpinDegrees * Math.PI / 180);
        for (var k = 0; k < 3; k++)
        {
            var a0 = spin + k * 2.1f;
            using var pb = new CanvasPathBuilder(rc);
            var rr = label + (R - label) * (0.25f + k * 0.22f);
            pb.BeginFigure(c + new Vector2(MathF.Cos(a0), MathF.Sin(a0)) * rr);
            pb.AddArc(c, rr, rr, a0, 0.9f);
            pb.EndFigure(CanvasFigureLoop.Open);
            using var arc = CanvasGeometry.CreatePath(pb);
            ds.DrawGeometry(arc, Color.FromArgb(22, 255, 255, 255), 1.2f);
        }

        // 固定的两道扇形反光（灯在上方，盘转反光不转）
        foreach (var mid in new[] { -0.75f, MathF.PI - 0.75f })
        {
            using var pb = new CanvasPathBuilder(rc);
            pb.BeginFigure(c + new Vector2(MathF.Cos(mid - 0.32f), MathF.Sin(mid - 0.32f)) * (label + 4));
            pb.AddArc(c, label + 4, label + 4, mid - 0.32f, 0.64f);
            pb.AddLine(c + new Vector2(MathF.Cos(mid + 0.32f), MathF.Sin(mid + 0.32f)) * (R - 2));
            pb.AddArc(c, R - 2, R - 2, mid + 0.32f, -0.64f);
            pb.EndFigure(CanvasFigureLoop.Closed);
            using var wedge = CanvasGeometry.CreatePath(pb);
            using var sheen = new CanvasRadialGradientBrush(rc, new[]
            {
                new CanvasGradientStop { Position = 0.3f, Color = Color.FromArgb(0, 255, 255, 255) },
                new CanvasGradientStop { Position = 0.75f, Color = Spectral(0.72, 0.21) },
                new CanvasGradientStop { Position = 1f, Color = Color.FromArgb(6, 255, 255, 255) },
            })
            {
                Center = c,
                RadiusX = R,
                RadiusY = R,
            };
            ds.FillGeometry(wedge, sheen);
        }

        // 外沿高光 + 随鼓点的一圈微光
        ds.DrawCircle(c, R - 0.8f, Color.FromArgb(60, 255, 255, 255), 1.2f);
        if (s.Beat > 0.05)
        {
            ds.DrawCircle(c, R + 3, WithAlpha(Spectral(0.5), s.Beat * 0.45), 2f);
        }
        // 标签外圈
        ds.DrawCircle(c, label + 2, Color.FromArgb(70, 0, 0, 0), 4f);
    }

    /// <summary>唱臂：右上角的金属底座，播放时落到盘面外圈，暂停抬回去。</summary>
    private void DrawTonearm(CanvasDrawingSession ds, Vector2 c, float R, StageSpectrum s)
    {
        var pivot = c + new Vector2(R * 0.93f, -R * 0.90f);
        var tip = c + new Vector2(R * 0.60f, R * 0.12f);
        var len = Vector2.Distance(pivot, tip);
        var playAngle = MathF.Atan2(tip.Y - pivot.Y, tip.X - pivot.X);
        var restAngle = MathF.PI / 2 - 0.12f;
        var ang = restAngle + (playAngle - restAngle) * s.Arm;
        var dir = new Vector2(MathF.Cos(ang), MathF.Sin(ang));
        var end = pivot + dir * len;
        var bend = pivot + dir * (len * 0.78f);

        var round = _flowStroke;
        // 影子
        var sh = new Vector2(4, 7);
        ds.DrawLine(pivot + sh, bend + sh, Color.FromArgb(60, 0, 0, 0), 6f, round);
        // 臂杆：金属渐变
        using (var metal = new CanvasLinearGradientBrush(ds, new[]
        {
            new CanvasGradientStop { Position = 0, Color = Color.FromArgb(255, 236, 238, 242) },
            new CanvasGradientStop { Position = 0.5f, Color = Color.FromArgb(255, 168, 172, 180) },
            new CanvasGradientStop { Position = 1, Color = Color.FromArgb(255, 222, 224, 230) },
        })
        {
            StartPoint = pivot,
            EndPoint = end,
        })
        {
            ds.DrawLine(pivot, bend, metal, 4.4f, round);
            // 末端向内折一点，像真唱臂
            var hookDir = Vector2.Transform(dir, Matrix3x2.CreateRotation(0.45f));
            var head = bend + hookDir * (len * 0.22f);
            ds.DrawLine(bend, head, metal, 4.0f, round);
            // 唱头
            var old = ds.Transform;
            ds.Transform = Matrix3x2.CreateRotation(MathF.Atan2(hookDir.Y, hookDir.X), head);
            ds.FillRoundedRectangle(new Rect(head.X - 4, head.Y - 6, 16, 12), 2.5f, 2.5f, Color.FromArgb(255, 58, 60, 66));
            ds.FillRoundedRectangle(new Rect(head.X + 9, head.Y - 4.5, 5, 9), 1.5f, 1.5f, Color.FromArgb(255, 210, 170, 90));
            ds.Transform = old;
        }
        // 配重 + 底座
        var back = pivot - dir * 26;
        ds.DrawLine(pivot, back, Color.FromArgb(255, 120, 124, 132), 5f, round);
        ds.FillCircle(back, 8f, Color.FromArgb(255, 70, 72, 78));
        ds.FillCircle(back, 5.5f, Color.FromArgb(255, 110, 112, 120));
        ds.FillCircle(pivot + new Vector2(2, 4), 17f, Color.FromArgb(70, 0, 0, 0));
        using (var baseBrush = new CanvasRadialGradientBrush(ds, Color.FromArgb(255, 244, 245, 248), Color.FromArgb(255, 132, 136, 146))
        {
            Center = pivot - new Vector2(4, 5),
            RadiusX = 18,
            RadiusY = 18,
        })
        {
            ds.FillCircle(pivot, 15f, baseBrush);
        }
        ds.FillCircle(pivot, 5f, Color.FromArgb(255, 80, 82, 90));
    }

    /// <summary>律动：封面外一圈放射状的点列，顶上低频、左右对称，整圈慢慢转。</summary>
    private void DrawPulseRing(CanvasDrawingSession g, Vector2 c, float r, float edge, StageSpectrum s)
    {
        const int rays = 90;
        var start = r + 10;
        var room = edge - start - 2;
        const float pitch = 7.2f;
        var maxDots = Math.Max(2, (int)(room / pitch));
        var turn = (float)(s.Time * 0.06);
        for (var i = 0; i < rays; i++)
        {
            var a = i / (float)rays;
            var f = a < 0.5f ? a * 2 : (1 - a) * 2;
            var ang = -MathF.PI / 2 + a * MathF.PI * 2 + turn;
            var d = new Vector2(MathF.Cos(ang), MathF.Sin(ang));
            var v = BandAt(s, f);
            var lit = v * maxDots;
            var color = Spectral(f);
            g.FillCircle(c + d * start, 1.7f, WithAlpha(color, 0.55 + s.Beat * 0.3));
            for (var k = 1; k < maxDots; k++)
            {
                var on = Math.Clamp(lit - k + 1, 0, 1);
                if (on <= 0.03) break;
                var fall = 1 - k / (float)maxDots * 0.55f;
                g.FillCircle(c + d * (start + pitch * k), 2.3f * fall, WithAlpha(color, on * fall));
            }
        }
    }

    /// <summary>涟漪：每个鼓点从封面边上荡开一圈，没有明显鼓点时也按呼吸节奏荡。</summary>
    private void DrawRipples(ICanvasResourceCreator rc, CanvasDrawingSession ds, Vector2 c, float r, float edge, StageSpectrum s)
    {
        const double life = 2.6;
        if (s.Playing && (s.BeatSerial != _lastBeat || s.Time - _lastRippleAt > 1.9) && s.Time - _lastRippleAt > 0.32)
        {
            _ripples.Add(s.Time);
            _lastRippleAt = s.Time;
        }
        _lastBeat = s.BeatSerial;
        _ripples.RemoveAll(t => s.Time - t > life);

        WithGlow(rc, ds, 3.5f, Palette.IsDark ? 0.8f : 0.25f, g =>
        {
            foreach (var born in _ripples)
            {
                var p = (s.Time - born) / life;
                var ease = 1 - Math.Pow(1 - p, 2.4);
                var rr = r + (float)(ease * (edge - r));
                var a = Math.Pow(1 - p, 1.6);
                g.DrawCircle(c, rr, Glint(a * 0.75), (float)(2.2 - p * 1.6));
                g.DrawCircle(c, rr - 5, WithAlpha(Spectral((born * 0.1) % 1.0), a * 0.45), 1f);
            }
            // 静止的玻璃外圈
            g.DrawCircle(c, r + 6, Glint(0.18 + s.Bass * 0.25), 1f);
        });
    }

    /// <summary>星轨：三条倾斜的金属轨道，光点拖着尾巴绕封面转；前半圈画在封面前面，有穿过去的纵深感。</summary>
    private void DrawOrbits(CanvasDrawingSession g, Vector2 c, float r, StageSpectrum s, bool front)
    {
        var specs = new (float Rx, float Tilt, float Speed, float Offset)[]
        {
            (r + 22, -0.32f, 0.55f, 0f),
            (r + 40, 0.42f, -0.38f, 2.1f),
            (r + 56, 1.18f, 0.30f, 4.0f),
        };
        const int segs = 72;
        var energy = 0.6f + s.Energy * 1.8f;
        for (var o = 0; o < specs.Length; o++)
        {
            var (rx, tilt, speed, offset) = specs[o];
            var ry = rx * 0.30f;
            var rot = Matrix3x2.CreateRotation(tilt);
            Vector2 At(float th) => c + Vector2.Transform(new Vector2(MathF.Cos(th) * rx, MathF.Sin(th) * ry), rot);

            // 轨道线：前半圈（sin>0，更靠近人）亮一些
            for (var k = 0; k < segs; k++)
            {
                var t0 = k / (float)segs * MathF.PI * 2;
                var t1 = (k + 1) / (float)segs * MathF.PI * 2;
                var isFront = MathF.Sin((t0 + t1) / 2) > 0;
                if (isFront != front) continue;
                var shade = 0.5f + 0.5f * MathF.Cos((t0 + t1) / 2 - 0.8f);
                var a = (front ? 0.5 : 0.22) + shade * 0.3;
                g.DrawLine(At(t0), At(t1), Glint(a), front ? 1.3f : 1f);
            }

            // 光点和尾巴
            var head = (float)(s.Time * speed * energy + offset);
            for (var k = 0; k < 16; k++)
            {
                var th = head - Math.Sign(speed) * k * 0.045f;
                if (MathF.Sin(th) > 0 != front) continue;
                var fade = 1 - k / 16f;
                var col = Spectral((o / 2.0 * 0.8 + 0.1) % 1.0, fade * (front ? 1 : 0.6));
                g.FillCircle(At(th), (k == 0 ? 4.2f : 3f) * fade + 0.6f, col);
            }
            if (MathF.Sin(head) > 0 == front)
            {
                g.FillCircle(At(head), 2f, Glint(front ? 1 : 0.6));
            }
        }
    }
}
