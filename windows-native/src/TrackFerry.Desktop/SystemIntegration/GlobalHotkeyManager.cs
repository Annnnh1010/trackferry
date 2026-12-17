using TrackFerry.CoreBridge.State;
using TrackFerry.Desktop.Services;
using Windows.System;

namespace TrackFerry.Desktop.SystemIntegration;

/// <summary>
/// Win32 全局快捷键与硬件多媒体键管理器 (`RegisterHotKey` + 窗口子类化消息钩子)。
/// </summary>
public sealed class GlobalHotkeyManager : IDisposable
{
    private const int HotkeyPlayPause = 0x7F01;
    private const int HotkeyPrev = 0x7F02;
    private const int HotkeyNext = 0x7F03;
    private const int HotkeyVolUp = 0x7F04;
    private const int HotkeyVolDown = 0x7F05;
    private const int HotkeyDesktopLyrics = 0x7F06;
    private const int HotkeyToggleLyricsLock = 0x7F07;
    private static readonly UIntPtr SubclassId = new(0x5446_0001);

    private readonly IntPtr _hwnd;
    private readonly PlaybackStore _store;
    private readonly Action _toggleDesktopLyrics;
    private readonly Action? _toggleDesktopLyricsLock;
    private readonly Func<string, Shortcut> _bindingFor;
    private readonly Win32Interop.SubclassProc _subclassProc;
    private bool _disposed;

    public GlobalHotkeyManager(
        IntPtr hwnd,
        PlaybackStore store,
        Action toggleDesktopLyrics,
        Action? toggleDesktopLyricsLock,
        Func<string, Shortcut> bindingFor)
    {
        _hwnd = hwnd;
        _store = store;
        _toggleDesktopLyrics = toggleDesktopLyrics;
        _toggleDesktopLyricsLock = toggleDesktopLyricsLock;
        _bindingFor = bindingFor;
        _subclassProc = WindowSubclassProc;

        Win32Interop.SetWindowSubclass(_hwnd, _subclassProc, SubclassId, UIntPtr.Zero);
        RegisterAll();
    }

    private bool _enabled = true;

    /// <summary>设置里关掉全局快捷键时注销，让给别的程序用。</summary>
    public void SetEnabled(bool enabled)
    {
        if (_disposed || _enabled == enabled) return;
        _enabled = enabled;
        if (enabled) RegisterAll();
        else UnregisterAll();
    }

    /// <summary>被别的程序占掉、没注册上的组合；设置页据此提示。</summary>
    public IReadOnlyList<string> Conflicts => _conflicts;
    private readonly List<string> _conflicts = new();

    public void Refresh()
    {
        if (!_enabled || _disposed) return;
        UnregisterAll();
        RegisterAll();
    }

    private void RegisterAll()
    {
        _conflicts.Clear();
        void Reg(int id, string action)
        {
            var shortcut = _bindingFor(action);
            var mods = Win32Interop.MOD_NOREPEAT;
            if (shortcut.Modifiers.HasFlag(VirtualKeyModifiers.Control)) mods |= Win32Interop.MOD_CONTROL;
            if (shortcut.Modifiers.HasFlag(VirtualKeyModifiers.Menu)) mods |= Win32Interop.MOD_ALT;
            if (shortcut.Modifiers.HasFlag(VirtualKeyModifiers.Shift)) mods |= Win32Interop.MOD_SHIFT;
            if (!Win32Interop.RegisterHotKey(_hwnd, id, mods, (uint)shortcut.Key)) _conflicts.Add(shortcut.Label);
        }
        Reg(HotkeyPlayPause, "global-play");
        Reg(HotkeyPrev, "global-prev");
        Reg(HotkeyNext, "global-next");
        Reg(HotkeyVolUp, "global-up");
        Reg(HotkeyVolDown, "global-down");
        Reg(HotkeyDesktopLyrics, "global-lyrics");
        Reg(HotkeyToggleLyricsLock, "global-lock");
        if (_conflicts.Count > 0)
            TrackFerry.CoreBridge.Diagnostics.DiagLog.W("快捷键", $"被别的程序占用：{string.Join("、", _conflicts)}");
    }

    private void UnregisterAll()
    {
        foreach (var id in new[] { HotkeyPlayPause, HotkeyPrev, HotkeyNext, HotkeyVolUp, HotkeyVolDown, HotkeyDesktopLyrics, HotkeyToggleLyricsLock })
            Win32Interop.UnregisterHotKey(_hwnd, id);
    }

    private IntPtr WindowSubclassProc(
        IntPtr hWnd, uint uMsg, IntPtr wParam, IntPtr lParam, UIntPtr uIdSubclass, UIntPtr dwRefData)
    {
        if (uMsg == Win32Interop.WM_HOTKEY)
        {
            var id = wParam.ToInt32();
            _ = HandleHotkeyAsync(id);
            return IntPtr.Zero;
        }
        return Win32Interop.DefSubclassProc(hWnd, uMsg, wParam, lParam);
    }

    private async Task HandleHotkeyAsync(int hotkeyId)
    {
        try
        {
            switch (hotkeyId)
            {
                case HotkeyPlayPause:
                    await _store.TogglePlayPauseAsync();
                    break;
                case HotkeyPrev:
                    await _store.PreviousAsync();
                    break;
                case HotkeyNext:
                    await _store.NextAsync();
                    break;
                case HotkeyVolUp:
                    _store.SetVolume(_store.Volume + 0.05f);
                    break;
                case HotkeyVolDown:
                    _store.SetVolume(_store.Volume - 0.05f);
                    break;
                case HotkeyDesktopLyrics:
                    _toggleDesktopLyrics();
                    break;
                case HotkeyToggleLyricsLock:
                    _toggleDesktopLyricsLock?.Invoke();
                    break;
            }
        }
        catch
        {
            // 忽略热键分发异常
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        UnregisterAll();
        Win32Interop.RemoveWindowSubclass(_hwnd, _subclassProc, SubclassId);
    }
}
