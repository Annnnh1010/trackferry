using Windows.System;

namespace TrackFerry.Desktop.Services;

public readonly record struct Shortcut(VirtualKey Key, VirtualKeyModifiers Modifiers)
{
    public string Label => string.Concat(
        Modifiers.HasFlag(VirtualKeyModifiers.Control) ? "Ctrl+" : "",
        Modifiers.HasFlag(VirtualKeyModifiers.Menu) ? "Alt+" : "",
        Modifiers.HasFlag(VirtualKeyModifiers.Shift) ? "Shift+" : "",
        Key switch
        {
            VirtualKey.Space => "空格", VirtualKey.Left => "←", VirtualKey.Right => "→",
            VirtualKey.Up => "↑", VirtualKey.Down => "↓",
            >= VirtualKey.Number0 and <= VirtualKey.Number9 => ((int)Key - (int)VirtualKey.Number0).ToString(),
            _ => Key.ToString()
        });

    public bool Valid(bool global)
    {
        var function = Key is >= VirtualKey.F1 and <= VirtualKey.F12;
        if (!function && Key is not (VirtualKey.Space or >= VirtualKey.Left and <= VirtualKey.Down
            or >= VirtualKey.A and <= VirtualKey.Z or >= VirtualKey.Number0 and <= VirtualKey.Number9)) return false;
        if ((Modifiers & ~(VirtualKeyModifiers.Menu | VirtualKeyModifiers.Control | VirtualKeyModifiers.Shift)) != 0) return false;
        if (Key == VirtualKey.F4 && Modifiers.HasFlag(VirtualKeyModifiers.Menu)) return false;
        return (Modifiers & (VirtualKeyModifiers.Control | VirtualKeyModifiers.Menu)) != 0 ||
            !global && (function || Key == VirtualKey.Space);
    }

    private const VirtualKeyModifiers Ctrl = VirtualKeyModifiers.Control;
    private const VirtualKeyModifiers Both = Ctrl | VirtualKeyModifiers.Menu;
    public static readonly (string Id, string Name, Shortcut Default)[] Window =
    [
        ("play", "播放 / 暂停", new(VirtualKey.Space, 0)),
        ("prev", "上一首", new(VirtualKey.Left, Ctrl)),
        ("next", "下一首", new(VirtualKey.Right, Ctrl)),
        ("up", "增大音量", new(VirtualKey.Up, Ctrl)),
        ("down", "减小音量", new(VirtualKey.Down, Ctrl)),
        ("lyrics", "桌面歌词", new(VirtualKey.D, Ctrl)),
        ("mute", "静音", new(VirtualKey.M, Ctrl)),
        ("search", "搜索", new(VirtualKey.F, Ctrl)),
        ("stage", "沉浸播放", new(VirtualKey.L, Ctrl)),
        ("queue", "播放队列", new(VirtualKey.Q, Ctrl)),
        ("full", "全屏", new(VirtualKey.F11, 0))
    ];
    public static readonly (string Id, string Name, Shortcut Default)[] Global =
    [
        ("global-play", "播放 / 暂停", new(VirtualKey.Space, Both)),
        ("global-prev", "上一首", new(VirtualKey.Left, Both)),
        ("global-next", "下一首", new(VirtualKey.Right, Both)),
        ("global-up", "增大音量", new(VirtualKey.Up, Both)),
        ("global-down", "减小音量", new(VirtualKey.Down, Both)),
        ("global-lyrics", "桌面歌词", new(VirtualKey.L, Both)),
        ("global-lock", "锁定桌面歌词", new(VirtualKey.L, Both | VirtualKeyModifiers.Shift))
    ];
}
