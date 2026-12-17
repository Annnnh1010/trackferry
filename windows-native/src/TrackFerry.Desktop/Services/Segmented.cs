using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using TrackFerry.Desktop.Design;
using Windows.UI;

namespace TrackFerry.Desktop.Services;

/// <summary>
/// 分段选择与选项按钮的统一样式，对应网页端 <c>.segmented</c> / <c>.seg</c>：
/// 浅底槽，选中项用强调色实底（和主按钮、开关、榜单选中同一种颜色），不用描边。
/// </summary>
public static class Segmented
{
    /// <summary>分段槽的底色（墨色的极淡一层）。</summary>
    public static Brush WellBrush(TrackFerryPalette p) =>
        new SolidColorBrush(Color.FromArgb(p.IsDark ? (byte)26 : (byte)14, p.Ink.R, p.Ink.G, p.Ink.B));

    /// <summary>强调色上的字色，与主按钮一致。</summary>
    private static Color OnStone(TrackFerryPalette p) => p.IsDark ? p.Bg : Color.FromArgb(255, 255, 255, 255);

    /// <summary>放在分段槽里的一段。</summary>
    public static void StyleSegment(Button btn, bool active, TrackFerryPalette p, double fontSize = 13.5)
    {
        btn.Padding = new Thickness(14, 6, 14, 6);
        btn.MinHeight = 32;
        btn.FontSize = fontSize;
        btn.CornerRadius = new CornerRadius(6);
        btn.BorderThickness = new Thickness(0);
        btn.Background = active ? new SolidColorBrush(p.Stone) : new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        btn.Foreground = new SolidColorBrush(active ? OnStone(p) : p.Ink2);
        btn.FontWeight = active ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal;
    }

    /// <summary>单独摆放的选项按钮（预设、服务商等）：未选中也带浅底，选中同分段。</summary>
    public static void StyleChip(Button btn, bool active, TrackFerryPalette p)
    {
        btn.Padding = new Thickness(12, 6, 12, 6);
        btn.MinHeight = 32;
        btn.FontSize = 12.5;
        btn.CornerRadius = new CornerRadius(6);
        btn.BorderThickness = new Thickness(0);
        btn.Background = active ? new SolidColorBrush(p.Stone) : WellBrush(p);
        btn.Foreground = new SolidColorBrush(active ? OnStone(p) : p.Ink2);
        btn.FontWeight = active ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal;
    }

    /// <summary>次要操作按钮（唤醒、测试等）：浅底、无描边。</summary>
    public static Button Secondary(string text, TrackFerryPalette p)
    {
        var btn = new Button { Content = text };
        StyleChip(btn, false, p);
        btn.Foreground = new SolidColorBrush(p.Ink);
        return btn;
    }
}
