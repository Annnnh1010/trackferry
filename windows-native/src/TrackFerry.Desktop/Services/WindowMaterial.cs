namespace TrackFerry.Desktop.Services;

public enum WindowBackdropPreference
{
    Acrylic,
    Mica,
    Solid
}

internal static class WindowMaterial
{
    public const WindowBackdropPreference Default = WindowBackdropPreference.Acrylic;

    // WinUI 3 Fluent 2 官方 AcrylicBrush 配方（全端弹窗、抽屉、底部悬浮播放栏统一对齐 EQ 面板质感）：
    // 浅色靠极低 TintOpacity（去死白油漆/塑料感）+ 合适 TintLuminosityOpacity（防发脏发黑又保清透）
    public static double SheetTint(WindowBackdropPreference backdrop, bool dark) =>
        backdrop == WindowBackdropPreference.Solid ? 1 : dark ? 0.12 : 0.04;

    public static double SheetLuminosity(WindowBackdropPreference backdrop, bool dark) =>
        backdrop == WindowBackdropPreference.Solid ? 1 : dark ? 0.76 : 0.72;

    public static byte TrayAlpha(WindowBackdropPreference backdrop, bool dark) =>
        backdrop == WindowBackdropPreference.Solid ? (byte)255 : (byte)Math.Round(255 * (dark ? 0.56 : 0.62));

    public static double Stroke(double width, double scale) =>
        Math.Max(1, Math.Round(width * scale, MidpointRounding.AwayFromZero)) / scale;

    public static double LineCenter(double position, double width, double scale) =>
        Math.Round((position - width / 2) * scale) / scale + width / 2;

    public static WindowBackdropPreference FromPreference(string? saved) =>
        Enum.TryParse<WindowBackdropPreference>(saved, true, out var value) && Enum.IsDefined(value)
            ? value : Default;

    public static byte ShellAlpha(WindowBackdropPreference backdrop, bool dark) => backdrop switch
    {
        WindowBackdropPreference.Acrylic => dark ? (byte)60 : (byte)48,
        WindowBackdropPreference.Mica => dark ? (byte)80 : (byte)68,
        _ => 255
    };

    public static byte PanelAlpha(WindowBackdropPreference backdrop, bool dark) => backdrop switch
    {
        WindowBackdropPreference.Acrylic => dark ? (byte)184 : (byte)196,
        WindowBackdropPreference.Mica => dark ? (byte)206 : (byte)216,
        _ => 255
    };
}
