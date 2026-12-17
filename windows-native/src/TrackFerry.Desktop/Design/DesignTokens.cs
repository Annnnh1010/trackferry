// 自动生成自 design/tokens.json，请勿手改；修改请运行 python3 design/generate.py
using Windows.UI;

namespace TrackFerry.Desktop.Design;

public enum ThemePreset
{
    Night,
    Obsidian,
    Mist,
    Paper,
}

public sealed record TrackFerryPalette(
    ThemePreset Preset,
    string Label,
    bool IsDark,
    Color Bg,
    Color WaterTop,
    Color WaterBot,
    Color Ink,
    Color Ink2,
    Color Ink3,
    Color Stone,
    Color StoneHi,
    Color Ok,
    Color Bad,
    Color Heart,
    Color Teal,
    Color Line,
    Color Panel,
    Color Elevated,
    Color SheetSolid,
    Color GlassFill,
    Color GlassRimStart
);

public static class DesignTokens
{
    public static readonly TrackFerryPalette Night = new(
        ThemePreset.Night, "夜渡深青", true,
        Color.FromArgb(255, 13, 20, 23), Color.FromArgb(255, 23, 50, 58), Color.FromArgb(255, 13, 20, 23),
        Color.FromArgb(255, 246, 243, 236), Color.FromArgb(189, 246, 243, 236), Color.FromArgb(128, 246, 243, 236),
        Color.FromArgb(255, 244, 201, 93), Color.FromArgb(255, 248, 215, 129),
        Color.FromArgb(255, 159, 224, 180), Color.FromArgb(255, 255, 141, 120), Color.FromArgb(255, 236, 106, 92), Color.FromArgb(255, 143, 211, 214),
        Color.FromArgb(41, 246, 243, 236), Color.FromArgb(219, 13, 19, 22), Color.FromArgb(255, 24, 34, 38),
        Color.FromArgb(255, 26, 38, 42), Color.FromArgb(56, 12, 20, 24), Color.FromArgb(148, 255, 255, 255)
    );

    public static readonly TrackFerryPalette Obsidian = new(
        ThemePreset.Obsidian, "玄墨纯黑", true,
        Color.FromArgb(255, 4, 5, 6), Color.FromArgb(255, 9, 12, 15), Color.FromArgb(255, 4, 5, 6),
        Color.FromArgb(255, 242, 240, 234), Color.FromArgb(189, 242, 240, 234), Color.FromArgb(128, 242, 240, 234),
        Color.FromArgb(255, 240, 192, 80), Color.FromArgb(255, 246, 209, 120),
        Color.FromArgb(255, 159, 224, 180), Color.FromArgb(255, 255, 141, 120), Color.FromArgb(255, 236, 106, 92), Color.FromArgb(255, 143, 211, 214),
        Color.FromArgb(41, 242, 240, 234), Color.FromArgb(230, 10, 12, 15), Color.FromArgb(255, 20, 23, 27),
        Color.FromArgb(255, 19, 22, 26), Color.FromArgb(64, 10, 12, 15), Color.FromArgb(140, 255, 255, 255)
    );

    public static readonly TrackFerryPalette Mist = new(
        ThemePreset.Mist, "晨雾青", false,
        Color.FromArgb(255, 239, 244, 243), Color.FromArgb(255, 225, 236, 234), Color.FromArgb(255, 239, 244, 243),
        Color.FromArgb(255, 21, 35, 40), Color.FromArgb(184, 21, 35, 40), Color.FromArgb(133, 21, 35, 40),
        Color.FromArgb(255, 60, 124, 134), Color.FromArgb(255, 51, 110, 119),
        Color.FromArgb(255, 24, 117, 75), Color.FromArgb(255, 200, 68, 46), Color.FromArgb(255, 217, 76, 62), Color.FromArgb(255, 27, 122, 133),
        Color.FromArgb(48, 21, 35, 40), Color.FromArgb(199, 255, 255, 255), Color.FromArgb(255, 255, 255, 255),
        Color.FromArgb(255, 244, 248, 247), Color.FromArgb(89, 255, 255, 255), Color.FromArgb(255, 255, 255, 255)
    );

    public static readonly TrackFerryPalette Paper = new(
        ThemePreset.Paper, "暖宣纸", false,
        Color.FromArgb(255, 247, 243, 235), Color.FromArgb(255, 237, 230, 217), Color.FromArgb(255, 247, 243, 235),
        Color.FromArgb(255, 38, 33, 28), Color.FromArgb(184, 38, 33, 28), Color.FromArgb(133, 38, 33, 28),
        Color.FromArgb(255, 168, 97, 58), Color.FromArgb(255, 150, 84, 48),
        Color.FromArgb(255, 43, 115, 71), Color.FromArgb(255, 200, 68, 46), Color.FromArgb(255, 217, 76, 62), Color.FromArgb(255, 42, 118, 114),
        Color.FromArgb(48, 38, 33, 28), Color.FromArgb(204, 255, 253, 248), Color.FromArgb(255, 255, 253, 248),
        Color.FromArgb(255, 248, 244, 236), Color.FromArgb(97, 255, 253, 248), Color.FromArgb(255, 255, 253, 248)
    );

    public static TrackFerryPalette ForPreset(ThemePreset preset) => preset switch
    {
        ThemePreset.Night => Night,
        ThemePreset.Obsidian => Obsidian,
        ThemePreset.Mist => Mist,
        ThemePreset.Paper => Paper,
        _ => Night,
    };

    public const double SidebarWidth = 248;
    public const double NowPlayingBarHeight = 84;
    public const double Gutter = 18;
    public const double EaseOutMs = 320;
}
