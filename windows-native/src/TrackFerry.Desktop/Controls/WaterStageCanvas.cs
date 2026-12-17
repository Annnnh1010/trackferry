using System.Numerics;
using Microsoft.Graphics.Canvas;
using Microsoft.Graphics.Canvas.Brushes;
using Microsoft.Graphics.Canvas.UI.Xaml;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using TrackFerry.Desktop.Design;
using Windows.UI;

namespace TrackFerry.Desktop.Controls;

public sealed class WaterStageCanvas : UserControl
{
    private readonly CanvasControl _canvas = new() { IsHitTestVisible = false };
    private TrackFerryPalette _palette = DesignTokens.Night;
    private Color _coverPrimary = DesignTokens.Night.Teal;
    private Color _coverAccent = DesignTokens.Night.Stone;
    private string _scene = "lake";
    private float _phase;
    private float _energy;
    private float _sinceDraw;

    public WaterStageCanvas()
    {
        Content = _canvas;
        _canvas.Draw += Draw;
        Unloaded += (_, _) => _canvas.RemoveFromVisualTree();
    }

    internal void Configure(TrackFerryPalette palette, string scene, Color? coverPrimary = null, Color? coverAccent = null)
    {
        _palette = palette;
        _scene = scene;
        _coverPrimary = coverPrimary ?? palette.Teal;
        _coverAccent = coverAccent ?? palette.Stone;
        _canvas.Invalidate();
    }

    internal void Advance(double seconds, float energy)
    {
        if (_scene == "paper") return;
        _phase += (float)seconds;
        _energy += (energy - _energy) * (1 - MathF.Exp(-4 * (float)seconds));
        _sinceDraw += (float)seconds;
        if (_sinceDraw < 1f / 30) return;
        _sinceDraw = 0;
        _canvas.Invalidate();
    }

    private static Color BoostSaturation(Color c, float boost, bool dark)
    {
        var r = c.R / 255f;
        var g = c.G / 255f;
        var b = c.B / 255f;
        var lum = 0.299f * r + 0.587f * g + 0.114f * b;
        r = Math.Clamp(lum + (r - lum) * boost, 0f, 1f);
        g = Math.Clamp(lum + (g - lum) * boost, 0f, 1f);
        b = Math.Clamp(lum + (b - lum) * boost, 0f, 1f);
        if (!dark)
        {
            // 浅色流光提亮清透，避免暗封面把画面压脏
            r = Math.Clamp(r * 0.78f + 0.22f, 0f, 1f);
            g = Math.Clamp(g * 0.78f + 0.22f, 0f, 1f);
            b = Math.Clamp(b * 0.78f + 0.22f, 0f, 1f);
        }
        return Color.FromArgb(255, (byte)(r * 255), (byte)(g * 255), (byte)(b * 255));
    }

    private static Color BlendColor(Color a, Color b, float t) => Color.FromArgb(
        255,
        (byte)Math.Clamp(a.R + (b.R - a.R) * t, 0, 255),
        (byte)Math.Clamp(a.G + (b.G - a.G) * t, 0, 255),
        (byte)Math.Clamp(a.B + (b.B - a.B) * t, 0, 255));

    private void Draw(CanvasControl sender, CanvasDrawEventArgs args)
    {
        var width = (float)sender.ActualWidth;
        var height = (float)sender.ActualHeight;
        if (width < 2 || height < 2) return;
        var drawing = args.DrawingSession;
        var lake = _scene == "lake";
        var quiet = _scene == "paper";
        var aurora = _scene == "aurora";
        var dark = _palette.IsDark;
        var baseColor = _palette.Bg;
        drawing.Clear(lake ? Microsoft.UI.Colors.Transparent : baseColor);

        void Wash(Color color, float centerX, float centerY, float radiusX, float radiusY, float opacity)
        {
            var clamped = Math.Clamp(opacity, 0f, 1f);
            using var light = new CanvasRadialGradientBrush(sender, new[]
            {
                new CanvasGradientStop { Position = 0, Color = color with { A = (byte)(255 * clamped) } },
                new CanvasGradientStop { Position = 0.42f, Color = color with { A = (byte)(156 * clamped) } },
                new CanvasGradientStop { Position = 0.76f, Color = color with { A = (byte)(44 * clamped) } },
                new CanvasGradientStop { Position = 1, Color = color with { A = 0 } }
            })
            {
                Center = new Vector2(width * centerX, height * centerY),
                RadiusX = radiusX * width,
                RadiusY = radiusY * height
            };
            drawing.FillEllipse(light.Center, light.RadiusX, light.RadiusY, light);
        }

        if (aurora)
        {
            // 多轨流体极光：封面主色 + 对比强调色 + 渡口青/暖石交织游走，随音频能量呼吸舒展
            var c1 = BoostSaturation(_coverPrimary, dark ? 1.48f : 1.38f, dark);
            var c2 = BoostSaturation(_coverAccent, dark ? 1.44f : 1.34f, dark);
            var c3 = BoostSaturation(BlendColor(_coverPrimary, _palette.Teal, 0.45f), dark ? 1.35f : 1.28f, dark);
            var c4 = BoostSaturation(BlendColor(_coverAccent, _palette.StoneHi, 0.52f), dark ? 1.32f : 1.25f, dark);

            var pulse = 1f + _energy * 0.14f;
            var t1 = _phase * 0.22f;
            var t2 = _phase * 0.17f + 1.4f;
            var t3 = _phase * 0.25f + 2.8f;
            var t4 = _phase * 0.15f + 4.2f;

            // 沉静柔润的底色氛围晕染，让整张画布与「留白」自然拉开层次
            using (var ambient = new CanvasLinearGradientBrush(sender, new[]
            {
                new CanvasGradientStop { Position = 0f, Color = c1 with { A = (byte)(dark ? 104 : 66) } },
                new CanvasGradientStop { Position = 0.52f, Color = c3 with { A = (byte)(dark ? 62 : 42) } },
                new CanvasGradientStop { Position = 1f, Color = c2 with { A = (byte)(dark ? 90 : 56) } }
            })
            {
                StartPoint = new Vector2(0, 0),
                EndPoint = new Vector2(width, height)
            })
            {
                drawing.FillRectangle(0, 0, width, height, ambient);
            }

            // 4 团舒缓呼吸的封面取色云团（无扫光条、不晃眼干扰歌词）
            Wash(c1, 0.22f + MathF.Sin(t1) * 0.09f, 0.34f + MathF.Cos(t1 * 0.8f) * 0.08f, 0.56f * pulse, 0.72f * pulse, dark ? 0.76f : 0.56f);
            Wash(c2, 0.76f + MathF.Cos(t2) * 0.09f, 0.28f + MathF.Sin(t2 * 0.9f) * 0.09f, 0.52f * pulse, 0.66f * pulse, dark ? 0.66f : 0.50f);
            Wash(c3, 0.52f + MathF.Sin(t3) * 0.11f, 0.78f + MathF.Cos(t3 * 0.7f) * 0.07f, 0.58f * pulse, 0.58f * pulse, dark ? 0.62f : 0.46f);
            Wash(c4, 0.18f + MathF.Cos(t4) * 0.08f, 0.80f + MathF.Sin(t4 * 1.1f) * 0.07f, 0.46f * pulse, 0.52f * pulse, dark ? 0.50f : 0.38f);

            // 底部极轻收口，保证小鱼进度条与底栏图标清晰
            using var softFoot = new CanvasLinearGradientBrush(sender, new[]
            {
                new CanvasGradientStop { Position = 0f, Color = baseColor with { A = 0 } },
                new CanvasGradientStop { Position = 0.78f, Color = baseColor with { A = 0 } },
                new CanvasGradientStop { Position = 1f, Color = baseColor with { A = (byte)(dark ? 92 : 68) } }
            })
            {
                StartPoint = Vector2.Zero,
                EndPoint = new Vector2(0, height)
            };
            drawing.FillRectangle(0, 0, width, height, softFoot);
            return;
        }

        var drift = quiet ? 0 : MathF.Sin(_phase * 0.15f);
        var strength = quiet ? 0.08f : 0.23f;
        Wash(_palette.Teal, 0.24f + drift * 0.09f, 0.38f, 0.58f, 0.86f, strength);
        Wash(_palette.Stone, 0.25f, 0.74f - drift * 0.08f, 0.43f, 0.42f, strength * (quiet ? 0.45f : 0.62f + _energy * 0.25f));
        if (quiet) return;
        using var shade = new CanvasLinearGradientBrush(sender, new[]
        {
            new CanvasGradientStop { Position = 0, Color = baseColor with { A = 52 } },
            new CanvasGradientStop { Position = 0.63f, Color = baseColor with { A = 0 } },
            new CanvasGradientStop { Position = 1, Color = baseColor with { A = 206 } }
        })
        {
            StartPoint = Vector2.Zero, EndPoint = new Vector2(0, height)
        };
        drawing.FillRectangle(0, 0, width, height, shade);
    }
}
