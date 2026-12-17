using System.Numerics;
using System.Runtime.InteropServices;
using Microsoft.Graphics.Canvas;
using Microsoft.Graphics.Canvas.Brushes;
using Microsoft.Graphics.Canvas.Geometry;
using Microsoft.Graphics.Canvas.Text;
using TrackFerry.CoreBridge.State;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Services;
using TrackFerry.Desktop.SystemIntegration;
using Windows.Foundation;
using Windows.UI;

namespace TrackFerry.Desktop.Windows;

/// <summary>
/// 透明流光桌面歌词浮窗（DPI 感知双分层窗口 + Win2D 矢量控件 + 6 套可切换流光配色）。
/// - 默认解锁无悬停时仅呈现纯净描边流光歌词，不糊大灰框；鼠标移入即浮现轻透控制栏与调色盘
/// - 锁定穿透态下歌词本体 100% 穿透不挡底层点击，鼠标移入歌词顶部居中热区时自动浮现微型「解锁」浮标，一键解锁
/// - 支持 6 套流光渐变配色、单/双行模式、字号 22–46pt、译文开关、描边开关、±0.5s 歌词时间偏移，并全部持久化记忆
/// </summary>
public sealed class DesktopLyricsWindow : IDisposable
{
    private const string WindowClassName = "TrackFerryDesktopLyricsLayeredWindow";
    private const string UnlockClassName = "TrackFerryDesktopLyricsUnlockChip";
    private const float LogicalWidth = 880f;
    private const float ToolbarTop = 8f;
    private const float ToolbarHeight = 32f;
    private const float PaletteTop = ToolbarTop + ToolbarHeight + 6f;
    private const float PaletteHeight = 30f;
    private const float UnlockLogicalW = 90f;
    private const float UnlockLogicalH = 30f;

    public sealed record LyricsColorPreset(
        string Id,
        string Name,
        Color ActiveStart,
        Color ActiveEnd,
        Color ActiveGlow,
        Color InactiveText);

    private static readonly LyricsColorPreset[] ColorPresets =
    [
        new("tidal",   "渡口青金", Color.FromArgb(255, 53, 198, 212),  Color.FromArgb(255, 162, 248, 238), Color.FromArgb(140, 68, 224, 232),  Color.FromArgb(238, 245, 250, 252)),
        new("amber",   "琥珀鎏金", Color.FromArgb(255, 244, 178, 58),  Color.FromArgb(255, 255, 238, 174), Color.FromArgb(145, 248, 196, 82),  Color.FromArgb(238, 255, 249, 238)),
        new("coral",   "绯樱珊瑚", Color.FromArgb(255, 255, 98, 137),  Color.FromArgb(255, 255, 198, 184), Color.FromArgb(140, 255, 118, 152), Color.FromArgb(238, 255, 244, 246)),
        new("emerald", "翡翠极光", Color.FromArgb(255, 46, 230, 155),  Color.FromArgb(255, 188, 255, 228), Color.FromArgb(135, 62, 236, 172),  Color.FromArgb(238, 243, 255, 249)),
        new("pearl",   "霜雪纯白", Color.FromArgb(255, 255, 255, 255), Color.FromArgb(255, 206, 234, 255), Color.FromArgb(130, 220, 240, 255), Color.FromArgb(215, 216, 224, 232)),
        new("violet",  "星云紫电", Color.FromArgb(255, 166, 120, 255), Color.FromArgb(255, 107, 228, 255), Color.FromArgb(140, 154, 134, 255), Color.FromArgb(238, 246, 244, 255)),
    ];

    private readonly record struct ToolBtn(string Id, Rect Bounds);
    private readonly List<ToolBtn> _toolButtons = new();

    private readonly PlaybackStore _store;
    private readonly ThemeManager _themeManager;
    private readonly AppServices? _services;
    private readonly Win32Interop.WndProcDelegate _wndProc;
    private readonly Win32Interop.WndProcDelegate _unlockWndProc;
    private readonly CanvasDevice _canvasDevice;

    private CanvasRenderTarget? _renderTarget;
    private CanvasRenderTarget? _unlockTarget;
    private IntPtr _hwnd;
    private IntPtr _unlockHwnd;
    private int _windowX;
    private int _windowY;
    private float _dpi = 96f;
    private int _physWidth;
    private int _physHeight;
    private int _unlockPhysW;
    private int _unlockPhysH;

    private bool _isVisible;
    private bool _isLocked;
    private bool _singleLineMode;
    private bool _showTranslation = true;
    private float _fontSize = 30f;
    private bool _enableOutline = true;
    private string _colorPresetId = "tidal";
    private bool _paletteExpanded;
    private bool _isPointerInside;
    private string? _hoveredButtonId;
    private bool _unlockChipVisible;
    private bool _unlockChipHovered;
    private DateTimeOffset _unlockHideDeadlineUtc = DateTimeOffset.MinValue;
    private DateTimeOffset _inlineToastUntilUtc = DateTimeOffset.MinValue;
    private string _inlineToastText = string.Empty;
    private bool _trackingMouseLeave;
    private bool _trackingUnlockLeave;
    private bool _isDragging;
    private bool _disposed;

    public bool IsVisible => _isVisible;
    public bool IsLocked => _isLocked;
    public string ColorPresetId => _colorPresetId;

    public float FontSize
    {
        get => _fontSize;
        set
        {
            var clamped = Math.Clamp(value, 22f, 46f);
            if (MathF.Abs(clamped - _fontSize) < 0.1f) return;
            _fontSize = clamped;
            PersistPrefs();
            EnsureRenderSurface();
            RenderFrame();
        }
    }

    public bool EnableOutline
    {
        get => _enableOutline;
        set
        {
            _enableOutline = value;
            PersistPrefs();
            RenderFrame();
        }
    }

    private float LyricsStartY => ToolbarTop + ToolbarHeight + (_paletteExpanded ? PaletteHeight + 12f : 10f);
    private float TopLineHeight => MathF.Ceiling(_fontSize * 1.48f + 12f);
    private float BottomLineY => LyricsStartY + TopLineHeight + 4f;
    private float BottomLineHeight => _singleLineMode ? 0f : MathF.Ceiling(_fontSize * 1.24f + 10f);
    private float LogicalHeight => _singleLineMode
        ? LyricsStartY + TopLineHeight + 16f
        : BottomLineY + BottomLineHeight + 14f;
    private float DpiScale => Math.Max(1.0f, _dpi / 96f);

    private LyricsColorPreset CurrentColorPreset =>
        ColorPresets.FirstOrDefault(p => string.Equals(p.Id, _colorPresetId, StringComparison.OrdinalIgnoreCase))
        ?? ColorPresets[0];

    public DesktopLyricsWindow(PlaybackStore store, ThemeManager themeManager, AppServices? services = null)
    {
        _store = store;
        _themeManager = themeManager;
        _services = services;
        _wndProc = WindowProc;
        _unlockWndProc = UnlockChipProc;
        _canvasDevice = CanvasDevice.GetSharedDevice();

        if (services is not null)
        {
            _colorPresetId = services.LyricsColorPresetId;
            _fontSize = Math.Clamp(services.LyricsFontSize, 22f, 46f);
            _singleLineMode = services.LyricsSingleLine;
            _showTranslation = services.LyricsShowTranslation;
            _enableOutline = services.LyricsEnableOutline;
        }

        CreateLayeredWindows();
        RefreshDpi();
        EnsureRenderSurface();

        var screenW = Win32Interop.GetSystemMetrics(0);
        var screenH = Win32Interop.GetSystemMetrics(1);
        _windowX = Math.Max(24, (screenW - _physWidth) / 2);
        _windowY = Math.Max(24, screenH - _physHeight - (int)(86 * DpiScale));
        if (_hwnd != IntPtr.Zero)
        {
            Win32Interop.SetWindowPos(
                _hwnd,
                Win32Interop.HWND_TOPMOST,
                _windowX, _windowY, _physWidth, _physHeight,
                Win32Interop.SWP_NOACTIVATE);
        }
    }

    private void PersistPrefs()
    {
        _services?.SaveDesktopLyricsPrefs(_colorPresetId, _fontSize, _singleLineMode, _showTranslation, _enableOutline);
    }

    private void ShowInlineToast(string text)
    {
        _inlineToastText = text;
        _inlineToastUntilUtc = DateTimeOffset.UtcNow.AddMilliseconds(1500);
    }

    public void ToggleVisible() => SetVisible(!_isVisible);

    public void SetVisible(bool visible)
    {
        if (_hwnd == IntPtr.Zero) return;
        _isVisible = visible;
        if (visible)
        {
            RefreshDpi();
            EnsureRenderSurface();
            Win32Interop.ShowWindow(_hwnd, Win32Interop.SW_SHOW);
            RenderFrame();
        }
        else
        {
            _hoveredButtonId = null;
            _paletteExpanded = false;
            _isPointerInside = false;
            HideUnlockChip();
            Win32Interop.ShowWindow(_hwnd, Win32Interop.SW_HIDE);
        }
        _services?.SyncTrayLyricsState();
    }

    /// <summary>
    /// 切换鼠标穿透锁定态：锁定时歌词主窗附加 `WS_EX_TRANSPARENT` 100% 穿透，
    /// 并启用顶部居中悬停「解锁」快捷浮标；解锁时移除穿透恢复拖动与调节。
    /// </summary>
    public void SetLocked(bool locked)
    {
        if (_hwnd == IntPtr.Zero) return;
        _isLocked = locked;
        if (locked)
        {
            _hoveredButtonId = null;
            _paletteExpanded = false;
            _isPointerInside = false;
        }
        else
        {
            HideUnlockChip();
        }

        var exStyle = (ulong)Win32Interop.GetWindowLongPtr(_hwnd, Win32Interop.GWL_EXSTYLE).ToInt64();
        if (locked)
            exStyle |= Win32Interop.WS_EX_TRANSPARENT;
        else
            exStyle &= ~Win32Interop.WS_EX_TRANSPARENT;

        Win32Interop.SetWindowLongPtr(_hwnd, Win32Interop.GWL_EXSTYLE, new IntPtr(unchecked((long)exStyle)));
        Win32Interop.SetWindowPos(
            _hwnd,
            Win32Interop.HWND_TOPMOST,
            0, 0, 0, 0,
            Win32Interop.SWP_NOMOVE | Win32Interop.SWP_NOSIZE | Win32Interop.SWP_NOACTIVATE | Win32Interop.SWP_FRAMECHANGED);

        _services?.SyncTrayLyricsState();
        RenderFrame();
    }

    private void RefreshDpi()
    {
        if (_hwnd == IntPtr.Zero) return;
        try
        {
            var raw = Win32Interop.GetDpiForWindow(_hwnd);
            if (raw >= 96 && raw <= 480) _dpi = raw;
        }
        catch
        {
            _dpi = 96f;
        }
    }

    private void EnsureRenderSurface()
    {
        var targetW = Math.Max(1, (int)MathF.Round(LogicalWidth * DpiScale));
        var targetH = Math.Max(1, (int)MathF.Round(LogicalHeight * DpiScale));
        if (_renderTarget is null || _physWidth != targetW || _physHeight != targetH)
        {
            _renderTarget?.Dispose();
            _renderTarget = new CanvasRenderTarget(_canvasDevice, LogicalWidth, LogicalHeight, _dpi);
            _physWidth = (int)_renderTarget.SizeInPixels.Width;
            _physHeight = (int)_renderTarget.SizeInPixels.Height;
        }

        var uW = Math.Max(1, (int)MathF.Round(UnlockLogicalW * DpiScale));
        var uH = Math.Max(1, (int)MathF.Round(UnlockLogicalH * DpiScale));
        if (_unlockTarget is null || _unlockPhysW != uW || _unlockPhysH != uH)
        {
            _unlockTarget?.Dispose();
            _unlockTarget = new CanvasRenderTarget(_canvasDevice, UnlockLogicalW, UnlockLogicalH, _dpi);
            _unlockPhysW = (int)_unlockTarget.SizeInPixels.Width;
            _unlockPhysH = (int)_unlockTarget.SizeInPixels.Height;
        }
    }

    /// <summary>
    /// 渲染当前流光逐字卡拉 OK 歌词并更新锁定态悬停解锁浮标。
    /// </summary>
    public void RenderFrame()
    {
        if (_disposed || !_isVisible || _hwnd == IntPtr.Zero || _isDragging) return;

        EnsureRenderSurface();
        if (_renderTarget is null) return;

        UpdatePointerAndUnlockChipState();

        var palette = _themeManager.CurrentPalette;
        var colorScheme = CurrentColorPreset;
        var showChrome = !_isLocked && (_isPointerInside || _paletteExpanded || DateTimeOffset.UtcNow < _inlineToastUntilUtc);
        var (topLine, bottomLine, progress, isTopActive) = ResolveDualLines();

        using (var ds = _renderTarget.CreateDrawingSession())
        {
            ds.Clear(Color.FromArgb(0, 0, 0, 0));

            if (showChrome)
            {
                // 仅悬停时呈现极简通透底衬，鼠标移开后退为纯粹漂浮的流光描边歌词
                var cardRect = new Rect(6, 4, LogicalWidth - 12, LogicalHeight - 8);
                ds.FillRoundedRectangle(
                    cardRect,
                    14f, 14f,
                    Color.FromArgb(palette.IsDark ? (byte)118 : (byte)132, palette.Bg.R, palette.Bg.G, palette.Bg.B));
                ds.DrawRoundedRectangle(
                    cardRect,
                    14f, 14f,
                    Color.FromArgb(88, colorScheme.ActiveStart.R, colorScheme.ActiveStart.G, colorScheme.ActiveStart.B),
                    1f);

                DrawToolbar(ds, palette, colorScheme);
                if (_paletteExpanded)
                {
                    DrawColorPaletteStrip(ds, palette);
                }
            }
            else
            {
                _toolButtons.Clear();
            }

            if (_singleLineMode)
            {
                DrawKaraokeLine(
                    ds,
                    topLine,
                    new Rect(28, LyricsStartY, LogicalWidth - 56, TopLineHeight),
                    CanvasHorizontalAlignment.Center,
                    progress,
                    true,
                    colorScheme);
            }
            else
            {
                DrawKaraokeLine(
                    ds,
                    topLine,
                    new Rect(28, LyricsStartY, LogicalWidth - 56, TopLineHeight),
                    CanvasHorizontalAlignment.Left,
                    isTopActive ? progress : 0.0,
                    isTopActive,
                    colorScheme);

                DrawKaraokeLine(
                    ds,
                    bottomLine,
                    new Rect(28, BottomLineY, LogicalWidth - 56, BottomLineHeight),
                    CanvasHorizontalAlignment.Right,
                    isTopActive ? 0.0 : progress,
                    !isTopActive,
                    colorScheme);
            }
        }

        BlitToLayeredWindow(_hwnd, _renderTarget, updateMainPos: true);
    }

    private void UpdatePointerAndUnlockChipState()
    {
        if (!Win32Interop.GetCursorPos(out var pt)) return;
        if (Win32Interop.GetWindowRect(_hwnd, out var wr))
        {
            _windowX = wr.Left;
            _windowY = wr.Top;
        }

        var insideLyrics = pt.X >= _windowX && pt.X <= _windowX + _physWidth &&
                           pt.Y >= _windowY && pt.Y <= _windowY + _physHeight;

        if (!_isLocked)
        {
            _isPointerInside = insideLyrics;
            if (_unlockChipVisible) HideUnlockChip();
            return;
        }

        // 锁定穿透态：鼠标移入歌词顶部居中热区（或停在解锁浮标上）立即浮现「解锁」快捷芯片
        var chipX = _windowX + (_physWidth - _unlockPhysW) / 2;
        var chipY = Math.Max(6, _windowY + (int)(6 * DpiScale));
        var hotMarginX = (int)(110 * DpiScale);
        var hotHeight = (int)(56 * DpiScale);
        var inHotZone = pt.X >= chipX - hotMarginX && pt.X <= chipX + _unlockPhysW + hotMarginX &&
                        pt.Y >= chipY - (int)(12 * DpiScale) && pt.Y <= chipY + hotHeight;
        var inChip = pt.X >= chipX && pt.X <= chipX + _unlockPhysW &&
                     pt.Y >= chipY && pt.Y <= chipY + _unlockPhysH;

        if (inHotZone || inChip)
        {
            _unlockHideDeadlineUtc = DateTimeOffset.UtcNow.AddMilliseconds(260);
            _unlockChipHovered = inChip;
            ShowAndRenderUnlockChip(chipX, chipY);
        }
        else if (_unlockChipVisible && DateTimeOffset.UtcNow >= _unlockHideDeadlineUtc)
        {
            HideUnlockChip();
        }
    }

    private void ShowAndRenderUnlockChip(int x, int y)
    {
        if (_unlockHwnd == IntPtr.Zero || _unlockTarget is null) return;

        var palette = _themeManager.CurrentPalette;
        var scheme = CurrentColorPreset;

        using (var ds = _unlockTarget.CreateDrawingSession())
        {
            ds.Clear(Color.FromArgb(0, 0, 0, 0));
            var r = new Rect(1, 1, UnlockLogicalW - 2, UnlockLogicalH - 2);
            var bgAlpha = _unlockChipHovered ? (byte)238 : (byte)204;
            ds.FillRoundedRectangle(r, 9f, 9f, Color.FromArgb(bgAlpha, 18, 22, 26));
            ds.DrawRoundedRectangle(
                r, 9f, 9f,
                _unlockChipHovered
                    ? scheme.ActiveStart
                    : Color.FromArgb(140, scheme.ActiveStart.R, scheme.ActiveStart.G, scheme.ActiveStart.B),
                1.2f);

            var fg = _unlockChipHovered ? scheme.ActiveEnd : Color.FromArgb(245, 246, 250, 252);
            var cy = UnlockLogicalH * 0.5f;
            var lx = 20f;
            // 矢量开锁图标（锁体 + 敞开的锁梁）
            ds.DrawRoundedRectangle(new Rect(lx - 4.4f, cy - 1.2f, 8.8f, 6.2f), 1.6f, 1.6f, fg, 1.4f);
            ds.DrawLine(new Vector2(lx - 2.6f, cy - 1.2f), new Vector2(lx - 2.6f, cy - 5.2f), fg, 1.4f);
            ds.DrawLine(new Vector2(lx - 2.6f, cy - 5.2f), new Vector2(lx + 2.4f, cy - 5.2f), fg, 1.4f);

            using var fmt = new CanvasTextFormat
            {
                FontFamily = "Microsoft YaHei UI",
                FontSize = 12f,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                HorizontalAlignment = CanvasHorizontalAlignment.Left,
                VerticalAlignment = CanvasVerticalAlignment.Center,
            };
            ds.DrawText("解锁", new Rect(33, 0, UnlockLogicalW - 36, UnlockLogicalH), fg, fmt);
        }

        if (!_unlockChipVisible)
        {
            _unlockChipVisible = true;
            Win32Interop.ShowWindow(_unlockHwnd, Win32Interop.SW_SHOW);
        }

        Win32Interop.SetWindowPos(
            _unlockHwnd,
            Win32Interop.HWND_TOPMOST,
            x, y, _unlockPhysW, _unlockPhysH,
            Win32Interop.SWP_NOACTIVATE);
        BlitToLayeredWindow(_unlockHwnd, _unlockTarget, updateMainPos: false, overrideX: x, overrideY: y);
    }

    private void HideUnlockChip()
    {
        if (!_unlockChipVisible) return;
        _unlockChipVisible = false;
        _unlockChipHovered = false;
        if (_unlockHwnd != IntPtr.Zero)
        {
            Win32Interop.ShowWindow(_unlockHwnd, Win32Interop.SW_HIDE);
        }
    }

    private void DrawToolbar(CanvasDrawingSession ds, TrackFerryPalette palette, LyricsColorPreset scheme)
    {
        _toolButtons.Clear();

        var specs = new (string Id, float Width, bool DividerAfter)[]
        {
            ("prev",         30f, false),
            ("play",         32f, false),
            ("next",         30f, true),
            ("color",        32f, false),
            ("layout",       32f, false),
            ("dec",          30f, false),
            ("inc",          30f, false),
            ("trans",        28f, false),
            ("outline",      28f, true),
            ("offset_minus", 34f, false),
            ("offset_plus",  34f, true),
            ("lock",         60f, false),
            ("close",        30f, false),
        };

        const float padX = 8f;
        const float gap = 3f;
        const float divW = 9f;

        var totalW = padX * 2f;
        for (var i = 0; i < specs.Length; i++)
        {
            totalW += specs[i].Width;
            if (i < specs.Length - 1) totalW += specs[i].DividerAfter ? divW : gap;
        }

        var barX = MathF.Round((LogicalWidth - totalW) * 0.5f);
        var barRect = new Rect(barX, ToolbarTop, totalW, ToolbarHeight);

        ds.FillRoundedRectangle(
            barRect,
            10f, 10f,
            Color.FromArgb(palette.IsDark ? (byte)222 : (byte)236, palette.Elevated.R, palette.Elevated.G, palette.Elevated.B));
        ds.DrawRoundedRectangle(
            barRect,
            10f, 10f,
            Color.FromArgb(130, palette.Line.R, palette.Line.G, palette.Line.B),
            1f);

        using var labelFmt = new CanvasTextFormat
        {
            FontFamily = "Microsoft YaHei UI",
            FontSize = 11.5f,
            FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
            HorizontalAlignment = CanvasHorizontalAlignment.Center,
            VerticalAlignment = CanvasVerticalAlignment.Center,
        };

        var curX = barX + padX;
        var btnY = ToolbarTop + 3f;
        const float btnH = ToolbarHeight - 6f;

        for (var i = 0; i < specs.Length; i++)
        {
            var (id, width, divAfter) = specs[i];
            var rect = new Rect(curX, btnY, width, btnH);
            _toolButtons.Add(new ToolBtn(id, rect));

            var isHovered = string.Equals(_hoveredButtonId, id, StringComparison.Ordinal);
            var isToggled =
                (id == "trans" && _showTranslation) ||
                (id == "outline" && _enableOutline) ||
                (id == "color" && _paletteExpanded) ||
                (id == "layout" && _singleLineMode);

            if (isHovered)
            {
                var hoverBg = id == "close"
                    ? Color.FromArgb(56, 224, 76, 76)
                    : Color.FromArgb(46, scheme.ActiveStart.R, scheme.ActiveStart.G, scheme.ActiveStart.B);
                ds.FillRoundedRectangle(rect, 7f, 7f, hoverBg);
            }
            else if (isToggled)
            {
                ds.FillRoundedRectangle(rect, 7f, 7f, Color.FromArgb(28, scheme.ActiveStart.R, scheme.ActiveStart.G, scheme.ActiveStart.B));
            }

            var fg = (id == "play" || isToggled) ? scheme.ActiveStart : palette.Ink;
            if (id == "close" && isHovered) fg = Color.FromArgb(255, 232, 92, 92);

            DrawToolButtonGlyph(ds, id, rect, fg, scheme, labelFmt);

            curX += width;
            if (i < specs.Length - 1)
            {
                if (divAfter)
                {
                    var dx = curX + divW * 0.5f;
                    ds.DrawLine(
                        new Vector2(dx, ToolbarTop + 8f),
                        new Vector2(dx, ToolbarTop + ToolbarHeight - 8f),
                        Color.FromArgb(100, palette.Line.R, palette.Line.G, palette.Line.B),
                        1f);
                    curX += divW;
                }
                else
                {
                    curX += gap;
                }
            }
        }

        // 工具栏右侧微提示（例如调节 ±0.5s 偏移或换色后的即时确认）
        if (DateTimeOffset.UtcNow < _inlineToastUntilUtc && !string.IsNullOrWhiteSpace(_inlineToastText))
        {
            var toastX = barX + totalW + 10f;
            if (toastX + 110f < LogicalWidth - 10f)
            {
                using var toastFmt = new CanvasTextFormat
                {
                    FontFamily = "Microsoft YaHei UI",
                    FontSize = 11f,
                    FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                    HorizontalAlignment = CanvasHorizontalAlignment.Left,
                    VerticalAlignment = CanvasVerticalAlignment.Center,
                };
                ds.DrawText(_inlineToastText, new Rect(toastX, ToolbarTop, LogicalWidth - toastX - 10f, ToolbarHeight), scheme.ActiveEnd, toastFmt);
            }
        }
    }

    private void DrawColorPaletteStrip(CanvasDrawingSession ds, TrackFerryPalette palette)
    {
        const float itemW = 58f;
        const float gap = 6f;
        const float padX = 10f;
        var totalW = padX * 2f + ColorPresets.Length * itemW + (ColorPresets.Length - 1) * gap;
        var x0 = MathF.Round((LogicalWidth - totalW) * 0.5f);
        var stripRect = new Rect(x0, PaletteTop, totalW, PaletteHeight);

        ds.FillRoundedRectangle(
            stripRect,
            9f, 9f,
            Color.FromArgb(palette.IsDark ? (byte)228 : (byte)242, palette.Elevated.R, palette.Elevated.G, palette.Elevated.B));
        ds.DrawRoundedRectangle(
            stripRect,
            9f, 9f,
            Color.FromArgb(125, palette.Line.R, palette.Line.G, palette.Line.B),
            1f);

        using var fmt = new CanvasTextFormat
        {
            FontFamily = "Microsoft YaHei UI",
            FontSize = 10.5f,
            FontWeight = Microsoft.UI.Text.FontWeights.Medium,
            HorizontalAlignment = CanvasHorizontalAlignment.Left,
            VerticalAlignment = CanvasVerticalAlignment.Center,
        };

        var curX = x0 + padX;
        var cy = PaletteTop + PaletteHeight * 0.5f;
        foreach (var preset in ColorPresets)
        {
            var btnId = $"color:{preset.Id}";
            var rect = new Rect(curX, PaletteTop + 3f, itemW, PaletteHeight - 6f);
            _toolButtons.Add(new ToolBtn(btnId, rect));

            var isSelected = string.Equals(preset.Id, _colorPresetId, StringComparison.OrdinalIgnoreCase);
            var isHovered = string.Equals(_hoveredButtonId, btnId, StringComparison.Ordinal);

            if (isSelected || isHovered)
            {
                ds.FillRoundedRectangle(
                    rect, 6f, 6f,
                    Color.FromArgb(isSelected ? (byte)44 : (byte)26, preset.ActiveStart.R, preset.ActiveStart.G, preset.ActiveStart.B));
                if (isSelected)
                {
                    ds.DrawRoundedRectangle(rect, 6f, 6f, Color.FromArgb(165, preset.ActiveStart.R, preset.ActiveStart.G, preset.ActiveStart.B), 1f);
                }
            }

            // 渐变小色珠
            var dotCenter = new Vector2(curX + 12f, cy);
            using var dotBrush = new CanvasLinearGradientBrush(_canvasDevice, preset.ActiveStart, preset.ActiveEnd)
            {
                StartPoint = new Vector2(dotCenter.X - 6f, cy - 6f),
                EndPoint = new Vector2(dotCenter.X + 6f, cy + 6f),
            };
            ds.FillCircle(dotCenter, isSelected ? 5.6f : 5.0f, dotBrush);
            if (isSelected)
            {
                ds.DrawCircle(dotCenter, 7.0f, Color.FromArgb(200, 255, 255, 255), 1.1f);
            }

            var shortName = preset.Name.Length > 2 ? preset.Name[..2] : preset.Name;
            ds.DrawText(shortName, new Rect(curX + 22f, rect.Y, itemW - 24f, rect.Height), palette.Ink, fmt);
            curX += itemW + gap;
        }
    }

    private void DrawToolButtonGlyph(
        CanvasDrawingSession ds,
        string id,
        Rect rect,
        Color fg,
        LyricsColorPreset scheme,
        CanvasTextFormat labelFmt)
    {
        var cx = (float)(rect.X + rect.Width * 0.5);
        var cy = (float)(rect.Y + rect.Height * 0.5);

        switch (id)
        {
            case "prev":
                ds.FillRectangle(new Rect(cx - 5.2f, cy - 4.8f, 1.7f, 9.6f), fg);
                FillTriangle(ds, new Vector2(cx - 2.3f, cy), new Vector2(cx + 5.2f, cy - 4.8f), new Vector2(cx + 5.2f, cy + 4.8f), fg);
                break;

            case "play":
                if (_store.IsPlaying)
                {
                    ds.FillRoundedRectangle(new Rect(cx - 4.2f, cy - 5.2f, 2.8f, 10.4f), 1f, 1f, fg);
                    ds.FillRoundedRectangle(new Rect(cx + 1.4f, cy - 5.2f, 2.8f, 10.4f), 1f, 1f, fg);
                }
                else
                {
                    FillTriangle(ds, new Vector2(cx - 3.6f, cy - 5.5f), new Vector2(cx - 3.6f, cy + 5.5f), new Vector2(cx + 5.2f, cy), fg);
                }
                break;

            case "next":
                FillTriangle(ds, new Vector2(cx - 5.2f, cy - 4.8f), new Vector2(cx - 5.2f, cy + 4.8f), new Vector2(cx + 2.3f, cy), fg);
                ds.FillRectangle(new Rect(cx + 3.5f, cy - 4.8f, 1.7f, 9.6f), fg);
                break;

            case "color":
            {
                using var ringBrush = new CanvasLinearGradientBrush(_canvasDevice, scheme.ActiveStart, scheme.ActiveEnd)
                {
                    StartPoint = new Vector2(cx - 6f, cy - 6f),
                    EndPoint = new Vector2(cx + 6f, cy + 6f),
                };
                ds.FillCircle(new Vector2(cx, cy), 6.2f, ringBrush);
                ds.DrawCircle(new Vector2(cx, cy), 6.2f, Color.FromArgb(190, 255, 255, 255), 1.2f);
                break;
            }

            case "layout":
                ds.DrawText(_singleLineMode ? "单" : "双", rect, fg, labelFmt);
                break;

            case "dec":
                ds.DrawText("A-", rect, fg, labelFmt);
                break;

            case "inc":
                ds.DrawText("A+", rect, fg, labelFmt);
                break;

            case "trans":
                ds.DrawText("译", rect, fg, labelFmt);
                break;

            case "outline":
                ds.DrawText("描", rect, fg, labelFmt);
                break;

            case "offset_minus":
                ds.DrawText("-0.5", rect, fg, labelFmt);
                break;

            case "offset_plus":
                ds.DrawText("+0.5", rect, fg, labelFmt);
                break;

            case "lock":
            {
                var lx = (float)rect.X + 11.5f;
                ds.DrawRoundedRectangle(new Rect(lx - 4.0f, cy - 1.0f, 8.0f, 5.8f), 1.5f, 1.5f, fg, 1.3f);
                ds.DrawRoundedRectangle(new Rect(lx - 2.4f, cy - 4.8f, 4.8f, 4.6f), 2.2f, 2.2f, fg, 1.3f);
                ds.DrawText("锁定", new Rect(rect.X + 19f, rect.Y, rect.Width - 20f, rect.Height), fg, labelFmt);
                break;
            }

            case "close":
                ds.DrawLine(new Vector2(cx - 4.0f, cy - 4.0f), new Vector2(cx + 4.0f, cy + 4.0f), fg, 1.5f);
                ds.DrawLine(new Vector2(cx + 4.0f, cy - 4.0f), new Vector2(cx - 4.0f, cy + 4.0f), fg, 1.5f);
                break;
        }
    }

    private void FillTriangle(CanvasDrawingSession ds, Vector2 p1, Vector2 p2, Vector2 p3, Color color)
    {
        using var builder = new CanvasPathBuilder(_canvasDevice);
        builder.BeginFigure(p1);
        builder.AddLine(p2);
        builder.AddLine(p3);
        builder.EndFigure(CanvasFigureLoop.Closed);
        using var geo = CanvasGeometry.CreatePath(builder);
        ds.FillGeometry(geo, color);
    }

    private (string Top, string Bottom, double Progress, bool IsTopActive) ResolveDualLines()
    {
        var doc = _store.CurrentLyrics;
        if (doc is null || doc.IsInstrumental || doc.Lines.Count == 0)
        {
            var title = _store.CurrentTrack is { } t ? $"{t.Title} — {t.ArtistName}" : "TrackFerry · 准备就绪";
            var sub = doc?.IsInstrumental == true
                ? "纯音乐，请静心聆听"
                : (_store.IsBuffering ? "正在加载歌词..." : "等待歌词...");
            return (title, sub, 0.0, true);
        }

        var idx = _store.ActiveLyricLineIndex;
        if (idx < 0)
        {
            var first = doc.Lines[0].Text;
            var second = _showTranslation && !string.IsNullOrWhiteSpace(doc.Lines[0].Translation)
                ? doc.Lines[0].Translation!
                : (doc.Lines.Count > 1 ? doc.Lines[1].Text : string.Empty);
            return (first, second, 0.0, true);
        }

        var currentText = doc.Lines[idx].Text;
        var progress = _store.ActiveLyricLineProgress;
        if (_singleLineMode)
        {
            return (currentText, string.Empty, progress, true);
        }

        if (_showTranslation && !string.IsNullOrWhiteSpace(doc.Lines[idx].Translation))
        {
            return (currentText, doc.Lines[idx].Translation!, progress, true);
        }

        var nextText = idx + 1 < doc.Lines.Count ? doc.Lines[idx + 1].Text : string.Empty;
        return (idx % 2 == 0)
            ? (currentText, nextText, progress, true)
            : (nextText, currentText, progress, false);
    }

    private void DrawKaraokeLine(
        CanvasDrawingSession ds,
        string text,
        Rect bounds,
        CanvasHorizontalAlignment alignment,
        double progress,
        bool isActive,
        LyricsColorPreset scheme)
    {
        if (string.IsNullOrWhiteSpace(text)) return;

        using var format = new CanvasTextFormat
        {
            FontFamily = "Microsoft YaHei UI",
            FontSize = isActive ? _fontSize : _fontSize * 0.80f,
            FontWeight = isActive ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.Medium,
            HorizontalAlignment = alignment,
            VerticalAlignment = CanvasVerticalAlignment.Center,
            WordWrapping = CanvasWordWrapping.NoWrap,
            TrimmingGranularity = CanvasTextTrimmingGranularity.Character,
        };

        using var layout = new CanvasTextLayout(ds, text, format, (float)bounds.Width, (float)bounds.Height);
        var origin = new Vector2((float)bounds.X, (float)bounds.Y);

        if (_enableOutline)
        {
            var strokeColor = Color.FromArgb(208, 8, 12, 16);
            ds.DrawTextLayout(layout, origin + new Vector2(-1.5f, 0f), strokeColor);
            ds.DrawTextLayout(layout, origin + new Vector2(1.5f, 0f), strokeColor);
            ds.DrawTextLayout(layout, origin + new Vector2(0f, -1.5f), strokeColor);
            ds.DrawTextLayout(layout, origin + new Vector2(0f, 1.5f), strokeColor);
            ds.DrawTextLayout(layout, origin + new Vector2(0f, 2.6f), Color.FromArgb(145, 0, 0, 0));
        }
        else
        {
            // 即使关闭硬描边也保留极轻柔底影，保证亮壁纸下依然可读
            ds.DrawTextLayout(layout, origin + new Vector2(0f, 2.0f), Color.FromArgb(115, 0, 0, 0));
        }

        var baseColor = isActive
            ? scheme.InactiveText
            : Color.FromArgb(192, scheme.InactiveText.R, scheme.InactiveText.G, scheme.InactiveText.B);
        ds.DrawTextLayout(layout, origin, baseColor);

        if (isActive && progress > 0.005)
        {
            var layoutBounds = layout.LayoutBounds;
            var left = (float)(bounds.X + layoutBounds.X);
            var fullW = Math.Max(1f, (float)layoutBounds.Width);
            var clampedP = (float)Math.Clamp(progress, 0.0, 1.0);
            var clipWidth = fullW * clampedP;
            var clipRect = new Rect(left - 3.0, bounds.Y - 6.0, clipWidth + 6.0, bounds.Height + 12.0);

            using var gradBrush = new CanvasLinearGradientBrush(_canvasDevice, new CanvasGradientStop[]
            {
                new() { Position = 0.0f, Color = scheme.ActiveStart },
                new() { Position = 0.72f, Color = scheme.ActiveEnd },
                new() { Position = 1.0f, Color = Color.FromArgb(255, 255, 255, 255) },
            })
            {
                StartPoint = new Vector2(left, (float)bounds.Y),
                EndPoint = new Vector2(left + Math.Max(24f, clipWidth), (float)bounds.Y),
            };

            using (ds.CreateLayer(1.0f, clipRect))
            {
                // 极淡流光柔晕
                ds.DrawTextLayout(layout, origin + new Vector2(0f, 0.8f), Color.FromArgb(80, scheme.ActiveGlow.R, scheme.ActiveGlow.G, scheme.ActiveGlow.B));
                ds.DrawTextLayout(layout, origin, gradBrush);
            }
        }
    }

    private void BlitToLayeredWindow(IntPtr targetHwnd, CanvasRenderTarget target, bool updateMainPos, int overrideX = 0, int overrideY = 0)
    {
        if (targetHwnd == IntPtr.Zero) return;

        int dstX = overrideX;
        int dstY = overrideY;
        if (updateMainPos)
        {
            if (Win32Interop.GetWindowRect(targetHwnd, out var rect))
            {
                _windowX = rect.Left;
                _windowY = rect.Top;
            }
            dstX = _windowX;
            dstY = _windowY;
        }

        var pixels = target.GetPixelBytes();
        var w = (int)target.SizeInPixels.Width;
        var h = (int)target.SizeInPixels.Height;
        if (w <= 0 || h <= 0 || pixels.Length < w * h * 4) return;

        var screenDc = Win32Interop.GetDC(IntPtr.Zero);
        var memDc = Win32Interop.CreateCompatibleDC(screenDc);
        var hBitmap = IntPtr.Zero;
        var oldBitmap = IntPtr.Zero;

        try
        {
            var bmi = new Win32Interop.BITMAPINFO
            {
                bmiHeader = new Win32Interop.BITMAPINFOHEADER
                {
                    biSize = (uint)Marshal.SizeOf<Win32Interop.BITMAPINFOHEADER>(),
                    biWidth = w,
                    biHeight = -h,
                    biPlanes = 1,
                    biBitCount = 32,
                    biCompression = 0,
                },
            };

            hBitmap = Win32Interop.CreateDIBSection(memDc, ref bmi, Win32Interop.DIB_RGB_COLORS, out var bitsPtr, IntPtr.Zero, 0);
            if (hBitmap == IntPtr.Zero || bitsPtr == IntPtr.Zero) return;

            Marshal.Copy(pixels, 0, bitsPtr, w * h * 4);
            oldBitmap = Win32Interop.SelectObject(memDc, hBitmap);

            var ptDst = new Win32Interop.POINT { X = dstX, Y = dstY };
            var size = new Win32Interop.SIZE { cx = w, cy = h };
            var ptSrc = new Win32Interop.POINT { X = 0, Y = 0 };
            var blend = new Win32Interop.BLENDFUNCTION
            {
                BlendOp = Win32Interop.AC_SRC_OVER,
                BlendFlags = 0,
                SourceConstantAlpha = 255,
                AlphaFormat = Win32Interop.AC_SRC_ALPHA,
            };

            Win32Interop.UpdateLayeredWindow(
                targetHwnd, screenDc, ref ptDst, ref size, memDc, ref ptSrc, 0, ref blend, Win32Interop.ULW_ALPHA);
        }
        finally
        {
            if (oldBitmap != IntPtr.Zero) Win32Interop.SelectObject(memDc, oldBitmap);
            if (hBitmap != IntPtr.Zero) Win32Interop.DeleteObject(hBitmap);
            if (memDc != IntPtr.Zero) Win32Interop.DeleteDC(memDc);
            if (screenDc != IntPtr.Zero) Win32Interop.ReleaseDC(IntPtr.Zero, screenDc);
        }
    }

    private void CreateLayeredWindows()
    {
        var hInstance = Win32Interop.GetModuleHandleW(null);
        var defaultCursor = Win32Interop.LoadCursorW(IntPtr.Zero, new IntPtr(Win32Interop.IDC_ARROW));

        var wcMain = new Win32Interop.WNDCLASSEXW
        {
            cbSize = (uint)Marshal.SizeOf<Win32Interop.WNDCLASSEXW>(),
            lpfnWndProc = Marshal.GetFunctionPointerForDelegate(_wndProc),
            hInstance = hInstance,
            hCursor = defaultCursor,
            lpszClassName = WindowClassName,
        };
        Win32Interop.RegisterClassExW(ref wcMain);

        var wcUnlock = new Win32Interop.WNDCLASSEXW
        {
            cbSize = (uint)Marshal.SizeOf<Win32Interop.WNDCLASSEXW>(),
            lpfnWndProc = Marshal.GetFunctionPointerForDelegate(_unlockWndProc),
            hInstance = hInstance,
            hCursor = Win32Interop.LoadCursorW(IntPtr.Zero, new IntPtr(Win32Interop.IDC_HAND)),
            lpszClassName = UnlockClassName,
        };
        Win32Interop.RegisterClassExW(ref wcUnlock);

        const uint exStyle =
            Win32Interop.WS_EX_LAYERED |
            Win32Interop.WS_EX_TOPMOST |
            Win32Interop.WS_EX_TOOLWINDOW |
            Win32Interop.WS_EX_NOACTIVATE;

        _hwnd = Win32Interop.CreateWindowExW(
            exStyle,
            WindowClassName,
            "TrackFerry 桌面歌词",
            Win32Interop.WS_POPUP,
            100, 100, (int)LogicalWidth, (int)LogicalHeight,
            IntPtr.Zero, IntPtr.Zero, hInstance, IntPtr.Zero);

        _unlockHwnd = Win32Interop.CreateWindowExW(
            exStyle,
            UnlockClassName,
            "解锁桌面歌词",
            Win32Interop.WS_POPUP,
            100, 100, (int)UnlockLogicalW, (int)UnlockLogicalH,
            IntPtr.Zero, IntPtr.Zero, hInstance, IntPtr.Zero);
    }

    private string? HitTestButton(int physX, int physY)
    {
        var lx = physX / DpiScale;
        var ly = physY / DpiScale;
        foreach (var btn in _toolButtons)
        {
            if (lx >= btn.Bounds.X && lx <= btn.Bounds.X + btn.Bounds.Width &&
                ly >= btn.Bounds.Y && ly <= btn.Bounds.Y + btn.Bounds.Height)
            {
                return btn.Id;
            }
        }
        return null;
    }

    private IntPtr UnlockChipProc(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam)
    {
        if (msg == Win32Interop.WM_MOUSEMOVE)
        {
            if (!_trackingUnlockLeave)
            {
                var tme = new Win32Interop.TRACKMOUSEEVENT
                {
                    cbSize = (uint)Marshal.SizeOf<Win32Interop.TRACKMOUSEEVENT>(),
                    dwFlags = Win32Interop.TME_LEAVE,
                    hwndTrack = hWnd,
                };
                Win32Interop.TrackMouseEvent(ref tme);
                _trackingUnlockLeave = true;
            }
            _unlockChipHovered = true;
            return IntPtr.Zero;
        }
        if (msg == Win32Interop.WM_MOUSELEAVE)
        {
            _trackingUnlockLeave = false;
            _unlockChipHovered = false;
            return IntPtr.Zero;
        }
        if (msg == Win32Interop.WM_SETCURSOR)
        {
            Win32Interop.SetCursor(Win32Interop.LoadCursorW(IntPtr.Zero, new IntPtr(Win32Interop.IDC_HAND)));
            return new IntPtr(1);
        }
        if (msg == Win32Interop.WM_LBUTTONDOWN)
        {
            SetLocked(false);
            ShowInlineToast("已解锁桌面歌词");
            RenderFrame();
            return IntPtr.Zero;
        }
        return Win32Interop.DefWindowProcW(hWnd, msg, wParam, lParam);
    }

    private IntPtr WindowProc(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam)
    {
        if (msg == Win32Interop.WM_MOUSEMOVE && !_isLocked)
        {
            if (!_trackingMouseLeave)
            {
                var tme = new Win32Interop.TRACKMOUSEEVENT
                {
                    cbSize = (uint)Marshal.SizeOf<Win32Interop.TRACKMOUSEEVENT>(),
                    dwFlags = Win32Interop.TME_LEAVE,
                    hwndTrack = hWnd,
                };
                Win32Interop.TrackMouseEvent(ref tme);
                _trackingMouseLeave = true;
            }

            var wasInside = _isPointerInside;
            _isPointerInside = true;
            var x = (short)(lParam.ToInt64() & 0xFFFF);
            var y = (short)((lParam.ToInt64() >> 16) & 0xFFFF);
            var hit = HitTestButton(x, y);
            if (!wasInside || !string.Equals(hit, _hoveredButtonId, StringComparison.Ordinal))
            {
                _hoveredButtonId = hit;
                RenderFrame();
            }
            return IntPtr.Zero;
        }

        if (msg == Win32Interop.WM_MOUSELEAVE)
        {
            _trackingMouseLeave = false;
            _isPointerInside = false;
            _hoveredButtonId = null;
            RenderFrame();
            return IntPtr.Zero;
        }

        if (msg == Win32Interop.WM_SETCURSOR && !_isLocked)
        {
            var cursorId = _hoveredButtonId is not null ? Win32Interop.IDC_HAND : Win32Interop.IDC_SIZEALL;
            Win32Interop.SetCursor(Win32Interop.LoadCursorW(IntPtr.Zero, new IntPtr(cursorId)));
            return new IntPtr(1);
        }

        if (msg == Win32Interop.WM_LBUTTONDOWN && !_isLocked)
        {
            var x = (short)(lParam.ToInt64() & 0xFFFF);
            var y = (short)((lParam.ToInt64() >> 16) & 0xFFFF);
            var hit = HitTestButton(x, y);
            if (hit is not null)
            {
                HandleToolbarAction(hit);
                return IntPtr.Zero;
            }

            _isDragging = true;
            try
            {
                Win32Interop.ReleaseCapture();
                Win32Interop.SendMessageW(hWnd, Win32Interop.WM_NCLBUTTONDOWN, new IntPtr(Win32Interop.HTCAPTION), IntPtr.Zero);
                if (Win32Interop.GetWindowRect(hWnd, out var afterRect))
                {
                    _windowX = afterRect.Left;
                    _windowY = afterRect.Top;
                }
            }
            finally
            {
                _isDragging = false;
            }
            RenderFrame();
            return IntPtr.Zero;
        }

        if (msg == Win32Interop.WM_MOVE)
        {
            if (Win32Interop.GetWindowRect(hWnd, out var rect))
            {
                _windowX = rect.Left;
                _windowY = rect.Top;
            }
        }
        else if (msg == Win32Interop.WM_DPICHANGED)
        {
            var newDpi = (uint)(wParam.ToInt64() & 0xFFFF);
            if (newDpi >= 96 && newDpi <= 480)
            {
                _dpi = newDpi;
                EnsureRenderSurface();
                RenderFrame();
            }
        }

        return Win32Interop.DefWindowProcW(hWnd, msg, wParam, lParam);
    }

    private void HandleToolbarAction(string actionId)
    {
        if (actionId.StartsWith("color:", StringComparison.Ordinal))
        {
            var nextId = actionId["color:".Length..];
            _colorPresetId = nextId;
            _paletteExpanded = false;
            PersistPrefs();
            ShowInlineToast($"配色：{CurrentColorPreset.Name}");
            EnsureRenderSurface();
            RenderFrame();
            return;
        }

        switch (actionId)
        {
            case "prev":
                _ = _store.PreviousAsync();
                break;
            case "play":
                _ = _store.TogglePlayPauseAsync();
                break;
            case "next":
                _ = _store.NextAsync();
                break;
            case "color":
                _paletteExpanded = !_paletteExpanded;
                EnsureRenderSurface();
                RenderFrame();
                break;
            case "layout":
                _singleLineMode = !_singleLineMode;
                PersistPrefs();
                ShowInlineToast(_singleLineMode ? "单行居中模式" : "双行交替模式");
                EnsureRenderSurface();
                RenderFrame();
                break;
            case "dec":
                FontSize = Math.Max(22f, _fontSize - 3f);
                ShowInlineToast($"字号 {(int)_fontSize}pt");
                break;
            case "inc":
                FontSize = Math.Min(46f, _fontSize + 3f);
                ShowInlineToast($"字号 {(int)_fontSize}pt");
                break;
            case "trans":
                _showTranslation = !_showTranslation;
                PersistPrefs();
                ShowInlineToast(_showTranslation ? "译文：开" : "译文：关");
                RenderFrame();
                break;
            case "outline":
                _enableOutline = !_enableOutline;
                PersistPrefs();
                ShowInlineToast(_enableOutline ? "描边：开" : "描边：关");
                RenderFrame();
                break;
            case "offset_minus":
                _ = AdjustOffsetAsync(-500);
                break;
            case "offset_plus":
                _ = AdjustOffsetAsync(500);
                break;
            case "lock":
                SetLocked(true);
                break;
            case "close":
                SetVisible(false);
                break;
        }
    }

    private async Task AdjustOffsetAsync(int deltaMs)
    {
        await _store.AdjustLyricOffsetAsync(deltaMs);
        var ms = _store.CurrentLyrics?.OffsetMs ?? 0;
        ShowInlineToast($"偏移 {ms / 1000.0:+0.0;-0.0;0.0}s");
        RenderFrame();
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        if (_unlockHwnd != IntPtr.Zero)
        {
            Win32Interop.DestroyWindow(_unlockHwnd);
            _unlockHwnd = IntPtr.Zero;
        }
        if (_hwnd != IntPtr.Zero)
        {
            Win32Interop.DestroyWindow(_hwnd);
            _hwnd = IntPtr.Zero;
        }
        _unlockTarget?.Dispose();
        _unlockTarget = null;
        _renderTarget?.Dispose();
        _renderTarget = null;
    }
}
