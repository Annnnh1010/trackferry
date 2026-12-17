using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Controls;

/// <summary>
/// 统一音源 / 真实来源 / Subsonic 角标复合图标（1:1 对齐 Web SourceIcon.tsx 与安卓 SourceBadgeIcon）：
/// - 当音源为 Subsonic 服务器且存在标准上游 origin（QQ 音乐、汽水、网易云、Apple Music 等）时，
///   主图展示真实平台图标，右下角叠加该服务器的自定义角标或软件徽标；
/// - 曲库媒体服务器（Navidrome/Jellyfin/Emby 等）直接展示对应服务器软件徽标；
/// - 曲库 / 飞牛 / 音乐文件夹 / 小爱 / 内置在线平台统一展示对应图标或品牌色块。
/// 内置状态去重，可安全在高频刷新或列表虚拟化中调用。
/// </summary>
public sealed class SourceBadgeControl : Grid
{
    // 逐项比，不拼成一个字符串：角标是整张图的 base64，列表刷新时反复拼很费内存
    private (string Source, string? Origin, string Brand, string? Badge, double Size, string Tip)? _shown;
    private string? _source, _origin, _brand, _tooltip;

    public double BadgeSize { get; set; } = 16;

    public SourceBadgeControl()
    {
        VerticalAlignment = VerticalAlignment.Center;
        HorizontalAlignment = HorizontalAlignment.Center;
        IsHitTestVisible = true;
        Loaded += (_, _) =>
        {
            SourceNames.CatalogChanged -= OnCatalogChanged;
            SourceNames.CatalogChanged += OnCatalogChanged;
            Reapply(); // 不在界面上的时候目录可能已经变了
        };
        Unloaded += (_, _) => SourceNames.CatalogChanged -= OnCatalogChanged;
    }

    // 服务器名称和角标可能比列表晚到：到了就按原来的来源重画一次（内容没变不会重建）
    private void OnCatalogChanged(object? sender, EventArgs e) => DispatcherQueue?.TryEnqueue(Reapply);

    private void Reapply() => SetSource(_source, _origin, _brand, BadgeSize, _tooltip);

    public SourceBadgeControl(string? source, string? origin = null, string? brand = null, double size = 16, string? tooltip = null)
        : this()
    {
        BadgeSize = size;
        SetSource(source, origin, brand, size, tooltip);
    }

    public void SetSource(string? source, string? origin = null, string? brand = null, double? size = null, string? tooltip = null)
    {
        var px = size ?? BadgeSize;
        if (px <= 0) px = 16;
        BadgeSize = px;
        (_source, _origin, _brand, _tooltip) = (source, origin, brand, tooltip);

        var normSource = (source ?? string.Empty).Trim().ToLowerInvariant();
        if (normSource.Length == 0)
        {
            if (_shown is not null || Visibility == Visibility.Visible)
            {
                _shown = null;
                Children.Clear();
                ToolTipService.SetToolTip(this, null);
                Visibility = Visibility.Collapsed;
            }
            return;
        }

        var isSubsonic = SourceNames.IsServer(normSource);
        var isServerKind = normSource == "server" || isSubsonic;
        var upstream = SourceNames.ResolveOrigin(origin);
        var customBadge = isSubsonic ? SourceNames.BadgeOf(normSource) : null;
        var resolvedBrand = !string.IsNullOrWhiteSpace(brand)
            ? brand.Trim().ToLowerInvariant()
            : (SourceNames.BrandOf(normSource) ?? "");
        var tip = tooltip ?? SourceNames.Tooltip(normSource, upstream);

        var next = (normSource, upstream, resolvedBrand, customBadge, px, tip);
        if (_shown == next) return;
        _shown = next;

        Visibility = Visibility.Visible;
        Children.Clear();

        var radius = Math.Max(3, px * 0.24);
        var hasMainForUpstream = upstream is not null && (HasPlatformBitmap(upstream) || IsBuiltInTile(upstream));

        Width = px;
        Height = px;

        if (isServerKind && upstream is not null && hasMainForUpstream)
        {
            var corner = Math.Max(7, Math.Round(px * 0.54));

            var mainEl = BuildMainIcon(upstream, px, radius);
            mainEl.HorizontalAlignment = HorizontalAlignment.Left;
            mainEl.VerticalAlignment = VerticalAlignment.Top;
            Children.Add(mainEl);

            var cornerEl = BuildCornerServerBadge(resolvedBrand, customBadge, corner);
            cornerEl.HorizontalAlignment = HorizontalAlignment.Right;
            cornerEl.VerticalAlignment = VerticalAlignment.Bottom;
            cornerEl.Margin = new Thickness(0, 0, -1.5, -1.5);
            Children.Add(cornerEl);
        }
        else
        {
            if (isServerKind)
            {
                Children.Add(BuildServerBox(resolvedBrand, customBadge, px, radius));
            }
            else if (IsBuiltInTile(normSource))
            {
                Children.Add(BuildTileIcon(normSource, px, radius));
            }
            else if (HasPlatformBitmap(normSource))
            {
                Children.Add(BuildBitmapBox(BrandAssets.SourceIcon(normSource), px, radius));
            }
            else if (IsKnownServerBrand(normSource))
            {
                Children.Add(BuildServerBox(normSource, null, px, radius));
            }
            else
            {
                Children.Add(BuildBitmapBox(BrandAssets.SourceIcon(normSource), px, radius));
            }
        }

        ToolTipService.SetToolTip(this, string.IsNullOrWhiteSpace(tip) ? null : tip);
    }

    private static FrameworkElement BuildMainIcon(string key, double px, double radius)
    {
        if (IsBuiltInTile(key)) return BuildTileIcon(key, px, radius);
        return BuildBitmapBox(BrandAssets.SourceIcon(key), px, radius);
    }

    private static Border BuildBitmapBox(ImageSource? imgSrc, double px, double radius) => new()
    {
        Width = px,
        Height = px,
        CornerRadius = new CornerRadius(radius),
        Child = new Image
        {
            Source = imgSrc,
            Stretch = Stretch.UniformToFill,
            Width = px,
            Height = px,
        }
    };

    private static Border BuildServerBox(string brand, string? customBadgeUrl, double px, double radius)
    {
        if (!string.IsNullOrWhiteSpace(customBadgeUrl) && customBadgeUrl.StartsWith("data:image/", StringComparison.OrdinalIgnoreCase))
        {
            return new Border
            {
                Width = px,
                Height = px,
                CornerRadius = new CornerRadius(radius),
                Child = new Image
                {
                    Source = AuthenticatedImageLoader.CreateDeferredBitmap(customBadgeUrl),
                    Stretch = Stretch.UniformToFill,
                    Width = px,
                    Height = px,
                }
            };
        }

        var logoKey = string.IsNullOrWhiteSpace(brand) ? "subsonic" : brand;
        var pad = px >= 16 ? 1.5 : 1.0;
        return new Border
        {
            Width = px,
            Height = px,
            CornerRadius = new CornerRadius(radius),
            Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(245, 255, 255, 255)),
            Padding = new Thickness(pad),
            Child = new Image
            {
                Source = BrandAssets.ServerLogo(logoKey),
                Stretch = Stretch.Uniform,
            }
        };
    }

    private static Border BuildCornerServerBadge(string brand, string? customBadgeUrl, double corner)
    {
        var isCustom = !string.IsNullOrWhiteSpace(customBadgeUrl) && customBadgeUrl.StartsWith("data:image/", StringComparison.OrdinalIgnoreCase);
        var logoKey = string.IsNullOrWhiteSpace(brand) ? "subsonic" : brand;
        return new Border
        {
            Width = corner,
            Height = corner,
            CornerRadius = new CornerRadius(corner / 2.0),
            Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(245, 255, 255, 255)),
            BorderBrush = new SolidColorBrush(global::Windows.UI.Color.FromArgb(215, 22, 34, 43)),
            BorderThickness = new Thickness(1),
            Padding = new Thickness(isCustom ? 0 : 1),
            Child = new Image
            {
                Source = isCustom
                    ? AuthenticatedImageLoader.CreateDeferredBitmap(customBadgeUrl!)
                    : BrandAssets.ServerLogo(logoKey),
                Stretch = isCustom ? Stretch.UniformToFill : Stretch.Uniform,
            }
        };
    }

    private static Border BuildTileIcon(string kind, double px, double radius)
    {
        var (from, to) = kind switch
        {
            "apple" => (global::Windows.UI.Color.FromArgb(255, 250, 88, 106), global::Windows.UI.Color.FromArgb(255, 216, 34, 67)),
            "xiami" => (global::Windows.UI.Color.FromArgb(255, 255, 143, 43), global::Windows.UI.Color.FromArgb(255, 224, 88, 12)),
            "folder" => (global::Windows.UI.Color.FromArgb(255, 247, 207, 114), global::Windows.UI.Color.FromArgb(255, 224, 138, 60)),
            _ => (global::Windows.UI.Color.FromArgb(255, 143, 220, 192), global::Windows.UI.Color.FromArgb(255, 43, 122, 102)),
        };

        var grad = new LinearGradientBrush
        {
            StartPoint = new global::Windows.Foundation.Point(0, 0),
            EndPoint = new global::Windows.Foundation.Point(0, 1),
        };
        grad.GradientStops.Add(new GradientStop { Color = from, Offset = 0 });
        grad.GradientStops.Add(new GradientStop { Color = to, Offset = 1 });

        var canvas = new Canvas { Width = 24, Height = 24 };
        var white = new SolidColorBrush(Colors.White);

        if (kind == "folder")
        {
            var tab = new Rectangle { Width = 6.6, Height = 3.6, RadiusX = 1.2, RadiusY = 1.2, Fill = white };
            Canvas.SetLeft(tab, 5);
            Canvas.SetTop(tab, 6.4);
            var body = new Rectangle { Width = 14, Height = 9.8, RadiusX = 1.8, RadiusY = 1.8, Fill = white };
            Canvas.SetLeft(body, 5);
            Canvas.SetTop(body, 8.2);
            canvas.Children.Add(tab);
            canvas.Children.Add(body);
        }
        else
        {
            // Apple Music / 虾米简洁音符轮廓
            var head = new Ellipse { Width = 5.2, Height = 5.2, Fill = white };
            Canvas.SetLeft(head, 6.9);
            Canvas.SetTop(head, 13.8);
            var stem = new Line { X1 = 11.6, Y1 = 16.2, X2 = 11.6, Y2 = 6.8, Stroke = white, StrokeThickness = 2.1, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round };
            var flag = new Line { X1 = 11.4, Y1 = 7.2, X2 = 16.8, Y2 = 5.8, Stroke = white, StrokeThickness = 2.2, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round };
            canvas.Children.Add(head);
            canvas.Children.Add(stem);
            canvas.Children.Add(flag);
        }

        return new Border
        {
            Width = px,
            Height = px,
            CornerRadius = new CornerRadius(radius),
            Background = grad,
            Child = new Viewbox { Stretch = Stretch.Uniform, Child = canvas }
        };
    }

    private static bool IsBuiltInTile(string key) => key is "apple" or "xiami" or "folder";

    private static bool HasPlatformBitmap(string key) => key is
        "library" or "曲库" or "feiniu" or "kuwo" or "kugou" or "migu" or "netease" or
        "qq" or "qishui" or "bili" or "ytm" or "deezer" or "qianqian" or "xiaomi" or "xiaoai";

    private static bool IsKnownServerBrand(string key) => key is
        "navidrome" or "gonic" or "airsonic" or "airsonic-advanced" or "funkwhale" or "jellyfin" or "emby" or "subsonic";
}
