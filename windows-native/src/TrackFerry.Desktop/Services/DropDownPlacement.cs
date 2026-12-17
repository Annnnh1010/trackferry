using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Windows.Foundation;

namespace TrackFerry.Desktop.Services;

/// <summary>
/// 让下拉框的弹层贴在框的正下方展开（下方放不下而上方放得下时贴在正上方），左边与框对齐。
/// 上下都放不下时选空间大的一侧并限高滚动，横向超出窗口时往里收，保证不被窗口边缘裁掉。
/// 系统默认把弹层压在框上、让当前选中项和框重叠，选项一多看起来像从半空中间冒出来。
/// 由 Design/Controls.xaml 的下拉框样式统一打开，各页面不用单独处理。
/// </summary>
public static class DropDownPlacement
{
    private const double Gap = 4;
    private const double Edge = 8;
    private const double MinRoom = 120; // 窗口再矮也至少留出两三个选项的高度

    public static readonly DependencyProperty BelowProperty = DependencyProperty.RegisterAttached(
        "Below", typeof(bool), typeof(DropDownPlacement), new PropertyMetadata(false, OnBelowChanged));

    public static bool GetBelow(DependencyObject obj) => (bool)obj.GetValue(BelowProperty);

    public static void SetBelow(DependencyObject obj, bool value) => obj.SetValue(BelowProperty, value);

    private static void OnBelowChanged(DependencyObject d, DependencyPropertyChangedEventArgs e)
    {
        if (d is not ComboBox box) return;
        box.DropDownOpened -= OnOpened;
        box.DropDownClosed -= OnClosed;
        box.SelectionChanged -= OnSelectionChanged;
        if (e.NewValue is true)
        {
            box.DropDownOpened += OnOpened;
            box.DropDownClosed += OnClosed;
            box.SelectionChanged += OnSelectionChanged;
        }
    }

    private static void OnOpened(object? sender, object e)
    {
        if (sender is not ComboBox box || FindPopup(box) is not { } popup) return;
        KeepSelectionShown(box);
        // 系统在打开后的这一轮布局里才摆放弹层，排到它后面再挪；之后弹层尺寸变化（筛选、滚动加载）也跟着重摆
        box.DispatcherQueue.TryEnqueue(DispatcherQueuePriority.Low, () => Place(box, popup));
        if (popup.Child is FrameworkElement child)
        {
            child.MaxHeight = double.PositiveInfinity; // 上次打开时可能被限高过，按这次的位置重新算
            child.SizeChanged -= OnChildSizeChanged;
            child.SizeChanged += OnChildSizeChanged;
        }

        void OnChildSizeChanged(object s, SizeChangedEventArgs args)
        {
            if (!box.IsDropDownOpen)
            {
                ((FrameworkElement)s).SizeChanged -= OnChildSizeChanged;
                return;
            }
            Place(box, popup);
        }
    }

    /// <summary>
    /// 系统下拉框一展开就把框里的选中内容换成空占位（默认弹层盖在框上看不出来）。弹层改到框下方后框会空着，
    /// 这里用模板里单独的一行字显示选中项，收起时藏起来。系统那块内容一概不碰，免得顶掉它自己的更新。
    /// </summary>
    private static void KeepSelectionShown(ComboBox box)
    {
        if (FindNamed<TextBlock>(box, "OpenSelectionText") is not { } overlay) return;
        var text = SelectedText(box);
        overlay.Text = text ?? "";
        overlay.Visibility = string.IsNullOrEmpty(text) ? Visibility.Collapsed : Visibility.Visible;
    }

    // 展开时用方向键换选项，框里跟着变
    private static void OnSelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (sender is ComboBox { IsDropDownOpen: true } box) KeepSelectionShown(box);
    }

    private static void OnClosed(object? sender, object e)
    {
        if (sender is ComboBox box && FindNamed<TextBlock>(box, "OpenSelectionText") is { } overlay)
            overlay.Visibility = Visibility.Collapsed;
    }

    private static string? SelectedText(ComboBox box)
    {
        var item = box.SelectedItem;
        if (item is null) return null;
        if (item is ComboBoxItem ci) return ci.Content as string ?? (ci.Content as TextBlock)?.Text;
        if (!string.IsNullOrEmpty(box.DisplayMemberPath))
            return item.GetType().GetProperty(box.DisplayMemberPath)?.GetValue(item)?.ToString();
        return item.ToString();
    }

    private static T? FindNamed<T>(DependencyObject root, string name) where T : FrameworkElement
    {
        var count = VisualTreeHelper.GetChildrenCount(root);
        for (var i = 0; i < count; i++)
        {
            var child = VisualTreeHelper.GetChild(root, i);
            if (child is T fe && fe.Name == name) return fe;
            if (child is Popup) continue; // 弹层里的选项列表不算
            if (FindNamed<T>(child, name) is { } found) return found;
        }
        return null;
    }

    private static void Place(ComboBox box, Popup popup)
    {
        if (!popup.IsOpen || popup.Child is not FrameworkElement child || box.XamlRoot is null) return;
        try
        {
            var at = child.TransformToVisual(box).TransformPoint(new Point(0, 0));
            var boxAt = box.TransformToVisual(null).TransformPoint(new Point(0, 0));
            var root = box.XamlRoot.Size;
            var roomBelow = root.Height - Edge - (boxAt.Y + box.ActualHeight + Gap);
            var roomAbove = boxAt.Y - Gap - Edge;

            // 竖向：下方放得下就贴下方；否则上方放得下贴上方；两边都不够就选空间大的一侧，
            // 把弹层限高到那一侧能用的高度（里面滚动），不让窗口边缘把选项切掉
            var height = child.ActualHeight;
            var below = height <= roomBelow || (height > roomAbove && roomBelow >= roomAbove);
            var room = Math.Max(MinRoom, below ? roomBelow : roomAbove);
            if (height > room + 0.5)
            {
                child.MaxHeight = room;
                height = room;
            }
            var y = below ? box.ActualHeight + Gap : -height - Gap;

            // 横向：左边与框对齐；超出窗口右边就整体往左收，但不越过窗口左边
            var left = boxAt.X;
            var overflow = left + child.ActualWidth - (root.Width - Edge);
            if (overflow > 0) left = Math.Max(Edge, left - overflow);
            var x = left - boxAt.X;

            var dy = y - at.Y;
            var dx = x - at.X;
            if (Math.Abs(dy) > 0.5) popup.VerticalOffset += dy;
            if (Math.Abs(dx) > 0.5) popup.HorizontalOffset += dx;
        }
        catch (ArgumentException)
        {
            // 弹层刚好在关闭、已不在同一棵可视树里，忽略这一次
        }
    }

    private static Popup? FindPopup(DependencyObject root)
    {
        var count = VisualTreeHelper.GetChildrenCount(root);
        for (var i = 0; i < count; i++)
        {
            var child = VisualTreeHelper.GetChild(root, i);
            if (child is Popup { Name: "Popup" } popup) return popup;
            if (FindPopup(child) is { } found) return found;
        }
        return null;
    }
}
