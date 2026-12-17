using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;

namespace TrackFerry.Desktop.Services;

/// <summary>
/// 鼠标悬停在滑块上滚动滚轮就按步长调节（音量这类常用的条用）。
/// 只给显式打开的滑块用，设置页里的滑块不接滚轮，免得滚页面时误改数值。
/// </summary>
public static class SliderWheel
{
    public static readonly DependencyProperty StepProperty = DependencyProperty.RegisterAttached(
        "Step", typeof(double), typeof(SliderWheel), new PropertyMetadata(0d, OnStepChanged));

    public static double GetStep(DependencyObject obj) => (double)obj.GetValue(StepProperty);

    public static void SetStep(DependencyObject obj, double value) => obj.SetValue(StepProperty, value);

    private static void OnStepChanged(DependencyObject d, DependencyPropertyChangedEventArgs e)
    {
        if (d is not Slider slider) return;
        slider.PointerWheelChanged -= OnWheel;
        if (e.NewValue is double step && step > 0) slider.PointerWheelChanged += OnWheel;
    }

    private static void OnWheel(object sender, PointerRoutedEventArgs e)
    {
        if (sender is not Slider slider || !slider.IsEnabled) return;
        var delta = e.GetCurrentPoint(slider).Properties.MouseWheelDelta;
        if (delta == 0) return;
        var step = GetStep(slider);
        slider.Value = Math.Clamp(slider.Value + (delta > 0 ? step : -step), slider.Minimum, slider.Maximum);
        e.Handled = true;
    }
}
