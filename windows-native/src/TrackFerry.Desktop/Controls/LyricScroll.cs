using System.Runtime.CompilerServices;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;

namespace TrackFerry.Desktop.Controls;

internal static class LyricScroll
{
    private sealed class FollowState
    {
        public long ResumeAt;
        public bool Held;
        public bool Animate;
        public int Retries;
        public readonly DispatcherTimer Timer = new();
        public ScrollViewer? Scroller;

        public void Schedule(int delay = 1)
        {
            Timer.Stop();
            if (Held) return;
            Timer.Interval = TimeSpan.FromMilliseconds(Math.Max(delay, ResumeAt - Environment.TickCount64));
            Timer.Start();
        }
    }

    private static readonly ConditionalWeakTable<ListView, FollowState> States = new();

    public static void KeepCentered(ListView list, Func<int> current)
    {
        var state = States.GetOrCreateValue(list);
        var timer = state.Timer;
        timer.Tick += (_, _) =>
        {
            timer.Stop();
            if (!list.IsLoaded || list.Visibility != Visibility.Visible || state.Held) return;
            if (Environment.TickCount64 < state.ResumeAt) { state.Schedule(); return; }
            list.UpdateLayout();
            Align(list, current(), state);
        };
        list.Loaded += (_, _) => Center(list, false);
        list.Unloaded += (_, _) =>
        {
            timer.Stop();
            state.Scroller = null;
            state.Held = false;
            state.ResumeAt = 0;
        };
        list.AddHandler(UIElement.PointerWheelChangedEvent, new PointerEventHandler((_, _) =>
        {
            state.ResumeAt = Environment.TickCount64 + 3200;
            Center(list, true);
        }), true);
        list.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler((_, _) =>
        {
            state.Held = true;
            timer.Stop();
        }), true);
        void Released(object sender, PointerRoutedEventArgs args)
        {
            if (!state.Held) return;
            state.Held = false;
            state.ResumeAt = Environment.TickCount64 + 2500;
            Center(list, true);
        }
        list.AddHandler(UIElement.PointerReleasedEvent, new PointerEventHandler(Released), true);
        list.AddHandler(UIElement.PointerCaptureLostEvent, new PointerEventHandler(Released), true);
        list.AddHandler(UIElement.PointerCanceledEvent, new PointerEventHandler(Released), true);
        list.SizeChanged += (_, args) =>
        {
            var half = Math.Max(0, args.NewSize.Height / 2);
            list.Padding = new Thickness(list.Padding.Left, half, list.Padding.Right, half);
            Center(list, false);
        };
    }

    public static void Center(ListView list, bool animate)
    {
        if (!list.IsLoaded || list.Visibility != Visibility.Visible) return;
        var state = States.GetOrCreateValue(list);
        state.Animate = animate;
        state.Retries = 0;
        state.Schedule();
    }

    private static void Align(ListView list, int index, FollowState state)
    {
        if (index < 0 || index >= list.Items.Count || list.ActualHeight < 1) return;
        var scroller = state.Scroller ??= FindScroller(list);
        if (scroller is null || scroller.ViewportHeight <= 0 ||
            list.ContainerFromIndex(index) is not FrameworkElement row || row.ActualHeight < 1)
        {
            if (state.Retries++ >= 5) return;
            if (state.Retries == 1) list.ScrollIntoView(list.Items[index], ScrollIntoViewAlignment.Default);
            state.Schedule(32);
            return;
        }
        var top = row.TransformToVisual(scroller).TransformPoint(default).Y;
        var delta = top + (row.ActualHeight - scroller.ViewportHeight) / 2;
        var scale = list.XamlRoot?.RasterizationScale ?? 1;
        var target = Math.Clamp(Math.Round((scroller.VerticalOffset + delta) * scale) / scale, 0, scroller.ScrollableHeight);
        if (Math.Abs(target - scroller.VerticalOffset) <= 1 / scale) return;
        scroller.ChangeView(null, target, null, !state.Animate);
    }

    private static ScrollViewer? FindScroller(DependencyObject root)
    {
        for (var index = 0; index < VisualTreeHelper.GetChildrenCount(root); index++)
        {
            var child = VisualTreeHelper.GetChild(root, index);
            if (child is ScrollViewer viewer) return viewer;
            if (FindScroller(child) is { } found) return found;
        }
        return null;
    }
}
