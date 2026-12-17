using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.Foundation;
using Windows.UI;

namespace TrackFerry.Desktop.Controls;

/// <summary>
/// 1:1 复刻 Web Library.tsx + app.css .wall 标志性倾斜流动唱片封面墙：
/// - 整体 -2.2° 微倾 + scale(1.03)
/// - 3 行采用 TranslateTransform 60fps 真无缝正反双向缓慢漂移（第 2 行反向）
/// - 鼠标悬停墙面柔和暂停；悬停单张唱片放大 1.13x 并回正 +2.2° 浮起显露专辑名/歌手
/// - 点击任意唱片直接进入专辑详情页
/// </summary>
public sealed class AlbumWallControl : UserControl
{
    private const double TileSize = 112;
    private const double TileGap = 14;
    private const int RowCount = 3;

    private readonly Grid _clipViewport;
    private readonly StackPanel _tiltedRowsHost;
    private readonly List<WallRowState> _rows = new();
    private readonly DispatcherTimer _timer;
    private bool _hovered;

    private sealed class WallRowState
    {
        public required TranslateTransform Transform { get; init; }
        public required double PeriodWidth { get; init; }
        public double Offset { get; set; }
        public required double Direction { get; init; } // -1 左移, +1 右移
    }

    public event EventHandler<AlbumItem>? AlbumClicked;

    public AlbumWallControl()
    {
        _tiltedRowsHost = new StackPanel
        {
            Spacing = TileGap,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            RenderTransformOrigin = new Point(0.5, 0.5),
            RenderTransform = new CompositeTransform
            {
                Rotation = -2.2,
                ScaleX = 1.04,
                ScaleY = 1.04
            }
        };

        _clipViewport = new Grid
        {
            Height = TileSize * RowCount + TileGap * (RowCount - 1) + 46,
            Padding = new Thickness(0, 22, 0, 24),
            HorizontalAlignment = HorizontalAlignment.Stretch,
            Background = new SolidColorBrush(Color.FromArgb(0, 0, 0, 0)),
            Children = { _tiltedRowsHost }
        };

        _clipViewport.SizeChanged += (_, _) =>
        {
            _clipViewport.Clip = new RectangleGeometry
            {
                Rect = new Rect(0, 0, Math.Max(0, _clipViewport.ActualWidth), _clipViewport.Height)
            };
        };

        _clipViewport.PointerEntered += (_, _) => _hovered = true;
        _clipViewport.PointerExited += (_, _) => _hovered = false;

        Content = _clipViewport;

        _timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(16) };
        _timer.Tick += (_, _) => TickWall();

        Loaded += (_, _) => _timer.Start();
        Unloaded += (_, _) => _timer.Stop();
    }

    public void SetAlbums(IReadOnlyList<AlbumItem> albums, bool shuffle = false)
    {
        _tiltedRowsHost.Children.Clear();
        _rows.Clear();
        if (albums.Count == 0) return;

        var source = shuffle ? albums.OrderBy(_ => Random.Shared.Next()).ToList() : albums.ToList();
        var expanded = new List<AlbumItem>();
        while (expanded.Count < 30)
        {
            expanded.AddRange(source);
        }

        for (var r = 0; r < RowCount; r++)
        {
            var rowAlbums = expanded.Where((_, idx) => idx % RowCount == r).ToList();
            if (rowAlbums.Count == 0) continue;

            var stride = TileSize + TileGap;
            var period = rowAlbums.Count * stride;
            var tx = new TranslateTransform();

            var strip = new StackPanel
            {
                Orientation = Orientation.Horizontal,
                Spacing = TileGap,
                Height = TileSize,
                HorizontalAlignment = HorizontalAlignment.Left,
                RenderTransform = tx
            };

            // 两份首尾拼接实现零接缝循环流动
            for (var copy = 0; copy < 2; copy++)
            {
                for (var i = 0; i < rowAlbums.Count; i++)
                {
                    var album = rowAlbums[i];
                    strip.Children.Add(BuildTile(album, r * 11 + i));
                }
            }

            var rowContainer = new Grid
            {
                Height = TileSize,
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Children = { strip }
            };
            _tiltedRowsHost.Children.Add(rowContainer);

            var dir = r % 2 == 1 ? 1.0 : -1.0; // 第 2 行反向向右流动
            var initialOffset = dir > 0 ? -period : 0.0;
            tx.X = initialOffset;
            _rows.Add(new WallRowState
            {
                Transform = tx,
                PeriodWidth = period,
                Offset = initialOffset,
                Direction = dir
            });
        }
    }

    private UIElement BuildTile(AlbumItem album, int seedIdx)
    {
        var overlayBg = new LinearGradientBrush
        {
            StartPoint = new Point(0.5, 0),
            EndPoint = new Point(0.5, 1)
        };
        overlayBg.GradientStops.Add(new GradientStop { Color = Color.FromArgb(0, 10, 14, 18), Offset = 0.25 });
        overlayBg.GradientStops.Add(new GradientStop { Color = Color.FromArgb(228, 10, 14, 18), Offset = 1.0 });

        var caption = new Border
        {
            Background = overlayBg,
            Padding = new Thickness(8, 6, 8, 7),
            VerticalAlignment = VerticalAlignment.Stretch,
            Opacity = 0,
            Child = new StackPanel
            {
                VerticalAlignment = VerticalAlignment.Bottom,
                Spacing = 1,
                Children =
                {
                    new TextBlock
                    {
                        Text = album.Title,
                        FontSize = 11.5,
                        FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                        Foreground = new SolidColorBrush(Color.FromArgb(255, 246, 249, 251)),
                        TextTrimming = TextTrimming.CharacterEllipsis
                    },
                    new TextBlock
                    {
                        Text = album.ArtistName,
                        FontSize = 10,
                        Foreground = new SolidColorBrush(Color.FromArgb(205, 215, 224, 230)),
                        TextTrimming = TextTrimming.CharacterEllipsis
                    }
                }
            }
        };

        var root = new Grid { Width = TileSize, Height = TileSize };
        root.Children.Add(new Image
        {
            Source = BrandAssets.CoverFor(album.CoverUri, album.Title, seedIdx),
            Stretch = Stretch.UniformToFill
        });
        root.Children.Add(caption);

        var tileTransform = new CompositeTransform();
        var tile = new Border
        {
            Width = TileSize,
            Height = TileSize,
            CornerRadius = new CornerRadius(12),
            RenderTransformOrigin = new Point(0.5, 0.5),
            RenderTransform = tileTransform,
            Child = root
        };

        tile.PointerEntered += (_, _) =>
        {
            caption.Opacity = 1.0;
            tileTransform.ScaleX = 1.13;
            tileTransform.ScaleY = 1.13;
            tileTransform.Rotation = 2.2; // 悬停回正（抵消墙面 -2.2° 倾斜）
            Canvas.SetZIndex(tile, 20);
        };
        tile.PointerExited += (_, _) =>
        {
            caption.Opacity = 0.0;
            tileTransform.ScaleX = 1.0;
            tileTransform.ScaleY = 1.0;
            tileTransform.Rotation = 0.0;
            Canvas.SetZIndex(tile, 0);
        };
        tile.Tapped += (_, _) => AlbumClicked?.Invoke(this, album);
        return tile;
    }

    private void TickWall()
    {
        if (_hovered || _rows.Count == 0) return;

        const double speed = 0.52;
        foreach (var row in _rows)
        {
            var next = row.Offset + row.Direction * speed;
            if (row.Direction < 0 && next <= -row.PeriodWidth)
            {
                next += row.PeriodWidth;
            }
            else if (row.Direction > 0 && next >= 0)
            {
                next -= row.PeriodWidth;
            }
            row.Offset = next;
            row.Transform.X = next;
        }
    }
}
