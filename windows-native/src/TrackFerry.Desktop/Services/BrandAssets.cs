using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using TrackFerry.Desktop.SystemIntegration;

namespace TrackFerry.Desktop.Services;

/// <summary>
/// 统一加载随应用打包的全部原厂 TrackFerry 品牌素材、服务器/音源/Webhook/AI 矢量图标与高清唱片封面。
/// </summary>
public static class BrandAssets
{
    public static string AppIconPath =>
        Path.Combine(AppContext.BaseDirectory, "Assets", "brand", "app.ico");

    /// <summary>
    /// 统一为任意 WinUI 3 窗口绑定品牌任务栏/Alt+Tab/标题栏图标（AppWindow.SetIcon + Win32 WM_SETICON 双保险）。
    /// </summary>
    public static void ApplyWindowIcon(AppWindow? appWindow, IntPtr hwnd)
    {
        var iconPath = AppIconPath;
        if (!File.Exists(iconPath)) return;

        try
        {
            appWindow?.SetIcon(iconPath);
        }
        catch { }

        if (hwnd == IntPtr.Zero) return;
        try
        {
            var smW = Math.Max(16, Win32Interop.GetSystemMetrics(Win32Interop.SM_CXSMICON));
            var smH = Math.Max(16, Win32Interop.GetSystemMetrics(Win32Interop.SM_CYSMICON));
            var bigW = Math.Max(32, Win32Interop.GetSystemMetrics(Win32Interop.SM_CXICON));
            var bigH = Math.Max(32, Win32Interop.GetSystemMetrics(Win32Interop.SM_CYICON));

            var hSmall = Win32Interop.LoadImageW(IntPtr.Zero, iconPath, Win32Interop.IMAGE_ICON, smW, smH, Win32Interop.LR_LOADFROMFILE);
            if (hSmall != IntPtr.Zero)
            {
                Win32Interop.SendMessageW(hwnd, Win32Interop.WM_SETICON, new IntPtr(Win32Interop.ICON_SMALL), hSmall);
            }
            var hBig = Win32Interop.LoadImageW(IntPtr.Zero, iconPath, Win32Interop.IMAGE_ICON, bigW, bigH, Win32Interop.LR_LOADFROMFILE);
            if (hBig != IntPtr.Zero)
            {
                Win32Interop.SendMessageW(hwnd, Win32Interop.WM_SETICON, new IntPtr(Win32Interop.ICON_BIG), hBig);
            }
        }
        catch { }
    }
    private static readonly string[] CoverPool =
    {
        "covers/album-tide.png",
        "covers/album-amber.png",
        "covers/album-mist.png",
        "covers/album-beacon.png",
        "covers/playlist-deck.png",
        "covers/playlist-dac.png",
        "covers/playlist-cafe.png"
    };

    public static ImageSource? Load(string relativePath)
    {
        var full = Path.Combine(AppContext.BaseDirectory, "Assets", relativePath.Replace('/', Path.DirectorySeparatorChar));
        if (!File.Exists(full)) return null;
        var uri = new Uri(full, UriKind.Absolute);
        if (full.EndsWith(".svg", StringComparison.OrdinalIgnoreCase))
        {
            return new SvgImageSource(uri);
        }
        return new BitmapImage(uri);
    }

    public static ImageSource? AppTile() => Load("brand/app-tile.png");
    public static ImageSource? Speaker() => Load("brand/speaker.png");
    public static ImageSource? PlaylistCover(string? uri) => string.IsNullOrWhiteSpace(uri)
        ? Load("covers/library.jpg") : CoverFor(uri, null, playlist: true);
    public static ImageSource? FishMark() => Load("brand/fish-mark.png");
    public static ImageSource? FishFull() => Load("brand/fish.png");
    public static ImageSource? CrewArt() => Load("brand/crew-art.png");
    public static ImageSource? Laozu() => Load("brand/laozu.png");
    public static ImageSource? Wordmark() => Load("brand/wordmark.svg");
    public static ImageSource? QrQQ() => Load("brand/qr-qq.png");
    public static ImageSource? QrWX() => Load("brand/qr-wx.png");

    /// <summary>
    /// 优先加载真实服务端封面 URL（对受鉴权路径自动携带 Token/Cookie 异步填充），无 URL 时按专辑/歌单/歌手名稳定映射到本地高清艺术封面。
    /// </summary>
    public static ImageSource? CoverFor(string? coverUrl, string? titleOrKey, int fallbackIndex = 0, bool playlist = false)
    {
        var fallbackRelative = playlist ? "covers/library.jpg" : ResolveFallbackCoverPath(titleOrKey, fallbackIndex);
        var fallbackFull = Path.Combine(AppContext.BaseDirectory, "Assets", fallbackRelative.Replace('/', Path.DirectorySeparatorChar));

        if (!string.IsNullOrWhiteSpace(coverUrl))
        {
            if (coverUrl.StartsWith("data:", StringComparison.OrdinalIgnoreCase))
            {
                return AuthenticatedImageLoader.CreateDeferredBitmap(coverUrl, fallbackFull);
            }
            if ((coverUrl.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
                 coverUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase)) &&
                Uri.TryCreate(coverUrl, UriKind.Absolute, out var remoteUri))
            {
                if (AuthenticatedImageLoader.NeedsAuthenticatedFetch(coverUrl))
                {
                    return AuthenticatedImageLoader.CreateDeferredBitmap(coverUrl, fallbackFull);
                }
                return new BitmapImage(remoteUri);
            }
        }

        return Load(fallbackRelative);
    }

    private static string ResolveFallbackCoverPath(string? titleOrKey, int fallbackIndex)
    {
        var key = (titleOrKey ?? string.Empty).ToLowerInvariant();
        if (key.Contains("潮汐") || key.Contains("夜渡") || key.Contains("林渡") || key.Contains("tide")) return "covers/album-tide.png";
        if (key.Contains("旧城") || key.Contains("琥珀") || key.Contains("绯红") || key.Contains("苏晚") || key.Contains("amber")) return "covers/album-amber.png";
        if (key.Contains("山岚") || key.Contains("四重奏") || key.Contains("青岚") || key.Contains("mist")) return "covers/album-mist.png";
        if (key.Contains("航标") || key.Contains("脉冲") || key.Contains("灯塔") || key.Contains("beacon")) return "covers/album-beacon.png";
        if (key.Contains("渡轮") || key.Contains("甲板") || key.Contains("编码")) return "covers/playlist-deck.png";
        if (key.Contains("dac") || key.Contains("试音") || key.Contains("192")) return "covers/playlist-dac.png";
        if (key.Contains("咖啡") || key.Contains("宣纸") || key.Contains("午后")) return "covers/playlist-cafe.png";

        var idx = Math.Abs(fallbackIndex != 0 ? fallbackIndex : (titleOrKey?.GetHashCode() ?? 0)) % CoverPool.Length;
        return CoverPool[idx];
    }

    public static ImageSource? ServerLogo(string? brand)
    {
        var key = (brand ?? string.Empty).Trim().ToLowerInvariant();
        if (key.Contains("navidrome")) return Load("servers/navidrome.svg");
        if (key.Contains("jellyfin")) return Load("servers/jellyfin.svg");
        if (key.Contains("emby")) return Load("servers/emby.svg");
        if (key.Contains("gonic")) return Load("servers/gonic.svg");
        if (key.Contains("airsonic")) return Load("servers/airsonic.svg");
        if (key.Contains("funkwhale")) return Load("servers/funkwhale.svg");
        return Load("servers/subsonic.png");
    }

    public static ImageSource? SourceIcon(string kindOrId)
    {
        var key = (kindOrId ?? string.Empty).ToLowerInvariant();
        if (key is "library" or "曲库") return FishMark();
        if (key.Contains("feiniu")) return Load("sources/feiniu.jpg");
        if (key.Contains("kuwo")) return Load("sources/kuwo.jpg");
        if (key.Contains("kugou")) return Load("sources/kugou.jpg");
        if (key.Contains("migu")) return Load("sources/migu.jpg");
        if (key.Contains("netease")) return Load("sources/netease.jpg");
        if (key.Contains("qq")) return Load("sources/qq.jpg");
        if (key.Contains("qishui")) return Load("sources/qishui.jpg");
        if (key.Contains("bili")) return Load("sources/bili.jpg");
        if (key.Contains("ytm")) return Load("sources/ytm.jpg");
        if (key.Contains("deezer")) return Load("sources/deezer.jpg");
        if (key.Contains("qianqian")) return Load("sources/qianqian.jpg");
        if (key.Contains("xiaoai") || key.Contains("xiaomi")) return Load("sources/xiaoai.jpg");

        if (key.Contains("navidrome")) return Load("servers/navidrome.svg");
        if (key.Contains("jellyfin")) return Load("servers/jellyfin.svg");
        if (key.Contains("emby")) return Load("servers/emby.svg");
        if (key.Contains("gonic")) return Load("servers/gonic.svg");
        if (key.Contains("airsonic")) return Load("servers/airsonic.svg");
        if (key.Contains("funkwhale")) return Load("servers/funkwhale.svg");
        if (key.Contains("subsonic")) return Load("servers/subsonic.png");

        if (key.Contains("feishu")) return Load("hooks/feishu.jpg");
        if (key.Contains("dingtalk")) return Load("hooks/dingtalk.png");
        if (key.Contains("wecom")) return Load("hooks/wecom.png");
        if (key.Contains("discord")) return Load("hooks/discord.png");
        if (key.Contains("slack")) return Load("hooks/slack.png");
        if (key.Contains("telegram")) return Load("hooks/telegram.svg");

        if (key.Contains("deepseek")) return Load("ai/deepseek.svg");
        if (key.Contains("openai")) return Load("ai/openai.svg");
        if (key.Contains("claude")) return Load("ai/claude.svg");
        if (key.Contains("gemini")) return Load("ai/gemini.svg");
        if (key.Contains("ollama")) return Load("ai/ollama.svg");
        if (key.Contains("qwen")) return Load("ai/qwen.svg");
        if (key.Contains("kimi")) return Load("ai/kimi.svg");
        if (key.Contains("doubao")) return Load("ai/doubao.svg");
        if (key.Contains("zhipu")) return Load("ai/zhipu.svg");
        return FishMark();
    }
}
