using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace TrackFerry.Desktop.Services;

/// <summary>
/// 横向货架（专辑、歌单、歌手一排）：桌面端不显示横向滚动条，标题旁一对左右按钮翻一屏。
/// </summary>
public static class RailScroll
{
    /// <summary>按钮的 Tag 为 "-1" 往前，其余往后；每次翻约八成可见宽度。</summary>
    public static void Step(ScrollViewer? rail, object sender)
    {
        if (rail is null) return;
        var dir = sender is FrameworkElement { Tag: string t } && t == "-1" ? -1 : 1;
        var target = Math.Clamp(rail.HorizontalOffset + dir * Math.Max(160, rail.ViewportWidth * 0.8), 0, rail.ScrollableWidth);
        rail.ChangeView(target, null, null);
    }

    /// <summary>列表控件内部的 ScrollViewer。</summary>
    public static ScrollViewer? Find(DependencyObject root)
    {
        if (root is ScrollViewer sv) return sv;
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(root); i++)
        {
            if (Find(VisualTreeHelper.GetChild(root, i)) is { } found) return found;
        }
        return null;
    }
}
