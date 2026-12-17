using System.Numerics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Controls;

public sealed partial class CommentsDrawerControl : UserControl
{
    private sealed class CommentVm
    {
        public string Id { get; init; } = string.Empty;
        public string Author { get; init; } = string.Empty;
        public string Content { get; init; } = string.Empty;
        public int Likes { get; init; }
        public DateTimeOffset CreatedAt { get; init; }
        public bool Expanded { get; set; }
    }

    private readonly AppServices _services = AppServices.Instance;
    private readonly List<CommentVm> _items = new();
    private TrackItem? _currentTrack;
    private bool _sortHot = true;
    private bool _hasMore;
    private int _totalCount;
    private string? _highlightCommentId;

    public bool IsOpen => Visibility == Visibility.Visible;

    public CommentsDrawerControl()
    {
        InitializeComponent();
        var shadow = new ThemeShadow();
        DrawerCard.Shadow = shadow;
        DrawerCard.Translation = new Vector3(0, 0, 16);
    }

    public async Task OpenForTrackAsync(TrackItem track, string? highlightCommentId = null)
    {
        _currentTrack = track;
        _highlightCommentId = highlightCommentId;
        _sortHot = true;

        SongTitleText.Text = track.Title;
        SongArtistText.Text = track.ArtistName;
        Visibility = Visibility.Visible;
        UpdateTabVisual();
        await LoadCommentsPageAsync(reset: true);
    }

    private int _nextOffset;

    private async Task LoadCommentsPageAsync(bool reset)
    {
        if (_currentTrack is null) return;
        if (reset)
        {
            _items.Clear();
            _hasMore = false;
            _nextOffset = 0;
            SourceSummaryText.Text = "网易云 · 正在加载…";
            CommentsListStack.Children.Clear();
        }

        var tab = _sortHot ? "hot" : "new";
        var offset = reset ? 0 : (_nextOffset > 0 ? _nextOffset : _items.Count);
        var page = await _services.ActiveRepository.GetCommentsAsync(
            _currentTrack.Id, _currentTrack.Title, _currentTrack.ArtistName, tab, offset);

        foreach (var c in page.Items)
        {
            _items.Add(new CommentVm
            {
                Id = c.Id,
                Author = string.IsNullOrWhiteSpace(c.AuthorName) ? "网易云用户" : c.AuthorName,
                Content = c.Content,
                Likes = c.Likes,
                CreatedAt = c.CreatedAt,
                Expanded = !string.IsNullOrEmpty(_highlightCommentId) && c.Id == _highlightCommentId
            });
        }

        _totalCount = page.TotalCount > 0 ? page.TotalCount : _items.Count;
        _nextOffset = page.NextOffset ?? _items.Count;
        _hasMore = page.HasMore;
        SourceSummaryText.Text = _totalCount > 0 ? $"网易云　共 {_totalCount:N0} 条" : "网易云";

        RenderList();
        if (reset) CommentsScroller.ChangeView(null, 0, null, true);
    }

    public void Close()
    {
        Visibility = Visibility.Collapsed;
    }

    public void RefreshTheme()
    {
        UpdateTabVisual();
        if (IsOpen) RenderList();
    }

    private void OnBackdropTapped(object sender, TappedRoutedEventArgs e) => Close();
    private void OnCloseClick(object sender, RoutedEventArgs e) => Close();

    private async void OnTabHotClick(object sender, RoutedEventArgs e)
    {
        if (_sortHot) return;
        _sortHot = true;
        UpdateTabVisual();
        await LoadCommentsPageAsync(reset: true);
    }

    private async void OnTabNewClick(object sender, RoutedEventArgs e)
    {
        if (!_sortHot) return;
        _sortHot = false;
        UpdateTabVisual();
        await LoadCommentsPageAsync(reset: true);
    }

    private void UpdateTabVisual()
    {
        var p = _services.ThemeManager.CurrentPalette;
        TabHotBtn.Background = _sortHot ? new SolidColorBrush(p.Stone) : new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        TabHotBtn.Foreground = _sortHot ? new SolidColorBrush(p.Bg) : new SolidColorBrush(p.Ink2);
        TabNewBtn.Background = !_sortHot ? new SolidColorBrush(p.Stone) : new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        TabNewBtn.Foreground = !_sortHot ? new SolidColorBrush(p.Bg) : new SolidColorBrush(p.Ink2);
    }

    private static string FormatLikes(int n)
    {
        if (n >= 100_000_000) return $"{n / 100_000_000.0:0.#}亿";
        if (n >= 10_000) return n >= 100_000 ? $"{Math.Round(n / 10_000.0):0}万" : $"{n / 10_000.0:0.#}万";
        return n.ToString("N0");
    }

    private void RenderList()
    {
        var p = _services.ThemeManager.CurrentPalette;
        CommentsListStack.Children.Clear();

        var ordered = _items;

        if (ordered.Count == 0)
        {
            CommentsListStack.Children.Add(new TextBlock
            {
                Text = "还没有评论",
                FontSize = 13.5,
                Foreground = new SolidColorBrush(p.Ink3),
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 64, 0, 0)
            });
            return;
        }

        for (var idx = 0; idx < ordered.Count; idx++)
        {
            var item = ordered[idx];
            var box = new StackPanel
            {
                Spacing = 7,
                Padding = new Thickness(2, 16, 2, 15)
            };

            var header = new Grid();
            var leftMeta = new StackPanel
            {
                Orientation = Orientation.Horizontal,
                Spacing = 10,
                VerticalAlignment = VerticalAlignment.Center
            };
            leftMeta.Children.Add(new TextBlock
            {
                Text = item.Author,
                FontSize = 12.5,
                FontWeight = Microsoft.UI.Text.FontWeights.Medium,
                Foreground = new SolidColorBrush(p.Ink2),
                MaxWidth = 220,
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            if (item.CreatedAt.Year > 2000)
            {
                leftMeta.Children.Add(new TextBlock
                {
                    Text = item.CreatedAt.Year.ToString(),
                    FontSize = 12,
                    Foreground = new SolidColorBrush(p.Ink3),
                    VerticalAlignment = VerticalAlignment.Center
                });
            }
            header.Children.Add(leftMeta);

            if (item.Likes > 0)
            {
                var likesMeta = new StackPanel
                {
                    Orientation = Orientation.Horizontal,
                    Spacing = 4,
                    HorizontalAlignment = HorizontalAlignment.Right,
                    VerticalAlignment = VerticalAlignment.Center
                };
                likesMeta.Children.Add(new FontIcon
                {
                    Glyph = "\uEB52",
                    FontSize = 10.5,
                    Foreground = new SolidColorBrush(p.Heart)
                });
                likesMeta.Children.Add(new TextBlock
                {
                    Text = FormatLikes(item.Likes),
                    FontSize = 12,
                    Foreground = new SolidColorBrush(p.Ink3)
                });
                header.Children.Add(likesMeta);
            }
            box.Children.Add(header);

            var isLong = item.Content.Length > 135;
            box.Children.Add(new TextBlock
            {
                Text = item.Content,
                FontSize = 15,
                LineHeight = 26,
                TextWrapping = TextWrapping.Wrap,
                MaxLines = isLong && !item.Expanded ? 6 : 0,
                Foreground = new SolidColorBrush(p.Ink)
            });

            if (isLong)
            {
                var foldBtn = new Button
                {
                    Content = item.Expanded ? "收起" : "展开",
                    FontSize = 12.5,
                    Padding = new Thickness(0, 3, 0, 3),
                    Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                    BorderThickness = new Thickness(0),
                    Foreground = new SolidColorBrush(p.Ink2),
                    HorizontalAlignment = HorizontalAlignment.Left
                };
                foldBtn.Click += (_, _) =>
                {
                    item.Expanded = !item.Expanded;
                    RenderList();
                };
                box.Children.Add(foldBtn);
            }

            CommentsListStack.Children.Add(box);

            if (idx < ordered.Count - 1)
            {
                CommentsListStack.Children.Add(new Border
                {
                    Height = 1,
                    Background = new SolidColorBrush(p.Line)
                });
            }
        }

        if (_hasMore)
        {
            var moreBtn = new Button
            {
                Content = "加载更多评论",
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(18, 6, 18, 6),
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 16, 0, 12)
            };
            moreBtn.Click += async (_, _) => await LoadCommentsPageAsync(reset: false);
            CommentsListStack.Children.Add(moreBtn);
        }
        else
        {
            CommentsListStack.Children.Add(new TextBlock
            {
                Text = "没有更多了",
                FontSize = 12,
                Foreground = new SolidColorBrush(p.Ink3),
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 22, 0, 12)
            });
        }
    }
}
