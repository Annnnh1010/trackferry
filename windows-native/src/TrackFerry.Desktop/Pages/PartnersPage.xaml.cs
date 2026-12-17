using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using TrackFerry.Desktop.Services;
using global::Windows.UI;

namespace TrackFerry.Desktop.Pages;

public sealed partial class PartnersPage : Page
{
    private sealed record Mate(
        int Id,
        string Name,
        string? AvatarUrl,
        int AmountFen,
        int Count,
        string FirstAt,
        string Message,
        int Rank,
        int Boarded,
        string TierName,
        Color BadgeColor);

    private static readonly Color[] AvatarColors =
    {
        Color.FromArgb(255, 47, 127, 138),
        Color.FromArgb(255, 184, 114, 72),
        Color.FromArgb(255, 94, 118, 168),
        Color.FromArgb(255, 138, 96, 146),
        Color.FromArgb(255, 76, 136, 108),
        Color.FromArgb(255, 172, 132, 62),
    };

    private const int WallPageSize = 24;
    private readonly AppServices _services = AppServices.Instance;
    private readonly List<Mate> _mates = new();
    private bool _sortByAmount = true;
    private IReadOnlyList<TrackFerry.CoreBridge.Models.FundingGoal> _goals = Array.Empty<TrackFerry.CoreBridge.Models.FundingGoal>();
    private int _raisedFen;
    private Action? _layoutRiver;
    private int _wallPage = 1;

    public PartnersPage()
    {
        InitializeComponent();
        BrandFishImage.Source = BrandAssets.Load("brand/fish-mark.png");
        VoyageRiver.SizeChanged += (_, _) => _layoutRiver?.Invoke();
        WxQrImage.Source = BrandAssets.Load("brand/qr-wx.png");

        Loaded += async (_, _) =>
        {
            _services.ThemeManager.ThemeChanged -= OnThemeChanged;
            _services.ThemeManager.ThemeChanged += OnThemeChanged;
            await LoadPartnersFromServerAsync();
            RenderAll();
        };
        Unloaded += (_, _) => _services.ThemeManager.ThemeChanged -= OnThemeChanged;
    }

    private void OnThemeChanged(object? sender, Design.ThemePreset preset)
        => DispatcherQueue.TryEnqueue(RenderAll);

    private static string FormatFen(int fen)
    {
        var yuan = fen / 100.0;
        return fen % 100 == 0 ? $"¥{yuan:N0}" : $"¥{yuan:N2}";
    }

    private static string TierOf(int amountFen) => amountFen switch
    {
        >= 20000 => "领航",
        >= 8800 => "掌舵",
        >= 3000 => "护航",
        _ => "同舟"
    };

    private async Task LoadPartnersFromServerAsync()
    {
        _mates.Clear();
        var funding = await _services.ApiClient.GetFundingAsync();
        _goals = funding?.Goals is { Count: > 0 } g ? g : TrackFerry.CoreBridge.Models.FundingGoals.Builtin;
        _raisedFen = funding?.RaisedFen ?? 0;
        if (funding is null || funding.Partners.Count == 0)
        {
            StatRaisedText.Text = funding is not null ? FormatFen(funding.RaisedFen) : "—";
            StatCountText.Text = funding is not null ? funding.Backers.ToString() : "0";
            StatUpdatedText.Text = !string.IsNullOrWhiteSpace(funding?.Updated) ? funding.Updated : "—";
            WallTotalHint.Text = _services.ApiClient.IsSandbox ? "0 位" : "未能读取同路人名单，请检查服务端连接";
            return;
        }

        var byBoarded = funding.Partners
            .OrderBy(x => string.IsNullOrWhiteSpace(x.FirstAt) ? "9999.99.99" : x.FirstAt)
            .ThenBy(x => x.Id)
            .Select((x, i) => (x.Id, No: i + 1))
            .ToDictionary(x => x.Id, x => x.No);

        var byAmount = funding.Partners.OrderByDescending(x => x.AmountFen).ThenBy(x => x.Id).ToList();
        for (var i = 0; i < byAmount.Count; i++)
        {
            var s = byAmount[i];
            _mates.Add(new Mate(
                s.Id,
                string.IsNullOrWhiteSpace(s.Name) ? "同路人" : s.Name,
                s.AvatarUrl,
                s.AmountFen,
                s.Count,
                s.FirstAt,
                s.Message ?? "",
                Rank: i + 1,
                Boarded: byBoarded.TryGetValue(s.Id, out var no) ? no : i + 1,
                TierName: TierOf(s.AmountFen),
                BadgeColor: AvatarColors[Math.Abs(s.Id) % AvatarColors.Length]));
        }

        if (_raisedFen <= 0) _raisedFen = _mates.Sum(m => m.AmountFen);
        StatRaisedText.Text = FormatFen(_raisedFen);
        StatCountText.Text = (funding.Backers > 0 ? funding.Backers : _mates.Count).ToString();
        StatUpdatedText.Text = !string.IsNullOrWhiteSpace(funding.Updated)
            ? funding.Updated
            : (_mates.Max(m => m.FirstAt) ?? "—");
        WallTotalHint.Text = $"{_mates.Count} 位，一个不落";
    }

    private static UIElement BuildAvatarContent(Mate m, double size, double fontSize)
    {
        if (!string.IsNullOrWhiteSpace(m.AvatarUrl) && Uri.TryCreate(m.AvatarUrl, UriKind.Absolute, out _))
        {
            var img = new Image
            {
                Stretch = Stretch.UniformToFill,
                Width = size,
                Height = size
            };
            AuthenticatedImageLoader.BindToImage(img, m.AvatarUrl);
            return img;
        }
        return new TextBlock
        {
            Text = m.Name.Length > 0 ? m.Name[..1] : "渡",
            FontSize = fontSize,
            FontWeight = Microsoft.UI.Text.FontWeights.Bold,
            Foreground = new SolidColorBrush(Microsoft.UI.Colors.White),
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center
        };
    }

    private void RenderAll()
    {
        RenderVoyage();
        RenderPodium();
        RenderWall();
    }

    /// <summary>
    /// 「下一程」：一条金色航线从左往右，走到已攒的位置；每一档是一个码头，到了就点亮。
    /// 下面每档一张卡，改过金额的档位把原定金额划掉，后面跟一句为什么。
    /// </summary>
    private void RenderVoyage()
    {
        var p = _services.ThemeManager.CurrentPalette;
        VoyageSection.Visibility = _goals.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        if (_goals.Count == 0) return;
        var raised = _raisedFen / 100.0;
        var top = Math.Max(1, _goals[^1].At);
        var next = _goals.FirstOrDefault(g => g.At > raised);
        VoyageLead.Text = next is null
            ? $"已经攒下 {FormatFen(_raisedFen)}，所有档位都解锁了，谢谢每一位同路人。"
            : $"已经攒下 {FormatFen(_raisedFen)}，离「{next.Title}」还差 {FormatFen((int)Math.Round((next.At - raised) * 100))}。第一档已经攒满，谢谢每一位同路人。";

        static Color A(Color c, byte a) => Color.FromArgb(a, c.R, c.G, c.B);
        string Yuan(double v) => FormatFen((int)Math.Round(v * 100));

        // 航线：底轨 + 金色已走段 + 码头
        VoyageRiver.Children.Clear();
        var canvas = new Canvas { Height = 64 };
        VoyageRiver.Children.Add(canvas);
        void Layout()
        {
            canvas.Children.Clear();
            var w = VoyageRiver.ActualWidth;
            if (w <= 0) return;
            const double railY = 18, railH = 6, inset = 12;
            var span = w - inset * 2;
            var rail = new Border { Width = span, Height = railH, CornerRadius = new CornerRadius(3), Background = new SolidColorBrush(A(p.Ink, 0x14)) };
            Canvas.SetLeft(rail, inset); Canvas.SetTop(rail, railY);
            canvas.Children.Add(rail);
            var frac = Math.Clamp(raised / top, 0.02, 1);
            var done = new Border
            {
                Width = span * frac,
                Height = railH,
                CornerRadius = new CornerRadius(3),
                Background = new LinearGradientBrush
                {
                    StartPoint = new global::Windows.Foundation.Point(0, 0),
                    EndPoint = new global::Windows.Foundation.Point(1, 0),
                    GradientStops =
                    {
                        new GradientStop { Color = A(p.Stone, 0x55), Offset = 0 },
                        new GradientStop { Color = p.Stone, Offset = 1 },
                    },
                },
            };
            Canvas.SetLeft(done, inset); Canvas.SetTop(done, railY);
            canvas.Children.Add(done);
            // 小鱼游到已攒的位置
            var fish = new Image { Source = BrandAssets.Load("brand/fish-mark.png"), Width = 34, Height = 34 };
            Canvas.SetLeft(fish, inset + span * frac - 17); Canvas.SetTop(fish, railY - 30);
            canvas.Children.Add(fish);

            for (var i = 0; i < _goals.Count; i++)
            {
                var g = _goals[i];
                var reached = raised >= g.At;
                var x = inset + span * (g.At / top);
                var dot = new Ellipse
                {
                    Width = 16,
                    Height = 16,
                    Fill = new SolidColorBrush(reached ? p.Stone : p.Elevated),
                    Stroke = new SolidColorBrush(reached ? p.Stone : (g == next ? p.Stone : p.Line)),
                    StrokeThickness = 2,
                };
                Canvas.SetLeft(dot, x - 8); Canvas.SetTop(dot, railY + railH / 2 - 8);
                canvas.Children.Add(dot);

                var label = new TextBlock { FontSize = 12.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(reached ? p.Stone : p.Ink2) };
                if (g.Was > 0)
                {
                    label.Inlines.Add(new Microsoft.UI.Xaml.Documents.Run
                    {
                        Text = Yuan(g.Was),
                        TextDecorations = global::Windows.UI.Text.TextDecorations.Strikethrough,
                        Foreground = new SolidColorBrush(p.Ink3),
                    });
                    label.Inlines.Add(new Microsoft.UI.Xaml.Documents.Run { Text = " " });
                }
                label.Inlines.Add(new Microsoft.UI.Xaml.Documents.Run { Text = Yuan(g.At) });
                label.Measure(new global::Windows.Foundation.Size(double.PositiveInfinity, double.PositiveInfinity));
                var lw = label.DesiredSize.Width;
                Canvas.SetLeft(label, Math.Clamp(x - lw / 2, 0, w - lw)); Canvas.SetTop(label, railY + 18);
                canvas.Children.Add(label);
            }
        }
        _layoutRiver = Layout;
        Layout();

        // 档位卡片
        VoyageGoals.Children.Clear();
        VoyageGoals.ColumnDefinitions.Clear();
        for (var i = 0; i < _goals.Count; i++)
        {
            var g = _goals[i];
            var reached = raised >= g.At;
            var doing = !reached && g == next;
            VoyageGoals.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            var body = new StackPanel { Spacing = 6 };
            var head = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10 };
            head.Children.Add(new TextBlock { Text = (i + 1).ToString("00"), FontSize = 13, FontWeight = Microsoft.UI.Text.FontWeights.Bold, Foreground = new SolidColorBrush(reached || doing ? p.Stone : p.Ink3), VerticalAlignment = VerticalAlignment.Center });
            head.Children.Add(new TextBlock { Text = g.Title, FontSize = 16, FontWeight = Microsoft.UI.Text.FontWeights.Bold, Foreground = new SolidColorBrush(p.Ink), TextTrimming = TextTrimming.CharacterEllipsis, VerticalAlignment = VerticalAlignment.Center });
            body.Children.Add(head);
            if (!string.IsNullOrWhiteSpace(g.Detail))
            {
                body.Children.Add(new TextBlock { Text = g.Detail, FontSize = 12.5, LineHeight = 19, TextWrapping = TextWrapping.Wrap, Foreground = new SolidColorBrush(p.Ink3) });
            }
            if (g.Was > 0)
            {
                // 改过的目标：像在便签上改的——划掉的原金额打头，后面一句为什么
                var note = new TextBlock { FontSize = 12.5, LineHeight = 19, TextWrapping = TextWrapping.Wrap, Foreground = new SolidColorBrush(p.Ink2) };
                note.Inlines.Add(new Microsoft.UI.Xaml.Documents.Run
                {
                    Text = Yuan(g.Was),
                    FontWeight = Microsoft.UI.Text.FontWeights.Bold,
                    TextDecorations = global::Windows.UI.Text.TextDecorations.Strikethrough,
                    Foreground = new SolidColorBrush(p.Ink3),
                });
                note.Inlines.Add(new Microsoft.UI.Xaml.Documents.Run { Text = "  →  " + Yuan(g.At), FontWeight = Microsoft.UI.Text.FontWeights.Bold, Foreground = new SolidColorBrush(p.Stone) });
                if (!string.IsNullOrWhiteSpace(g.Why))
                {
                    note.Inlines.Add(new Microsoft.UI.Xaml.Documents.LineBreak());
                    note.Inlines.Add(new Microsoft.UI.Xaml.Documents.Run { Text = g.Why });
                }
                body.Children.Add(new Border { Margin = new Thickness(0, 4, 0, 0), Padding = new Thickness(12, 9, 12, 9), CornerRadius = new CornerRadius(12), Background = new SolidColorBrush(A(p.Ink, 0x0C)), Child = note });
            }
            var status = reached ? "已解锁" : doing ? $"还差 {FormatFen((int)Math.Round((g.At - raised) * 100))}" : $"{Yuan(g.At)} 开启";
            body.Children.Add(new Border
            {
                HorizontalAlignment = HorizontalAlignment.Left,
                Margin = new Thickness(0, 6, 0, 0),
                Padding = new Thickness(10, 3, 10, 3),
                CornerRadius = new CornerRadius(10),
                Background = new SolidColorBrush(reached ? p.Ok : doing ? p.Stone : A(p.Ink, 0x10)),
                Child = new TextBlock { Text = status, FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(reached || doing ? p.Bg : p.Ink2) },
            });

            var card = new Border
            {
                CornerRadius = new CornerRadius(18),
                Padding = new Thickness(20, 18, 20, 18),
                Background = new SolidColorBrush(doing ? A(p.Stone, 0x14) : p.Elevated),
                BorderBrush = new SolidColorBrush(doing ? A(p.Stone, 0x66) : p.Line),
                BorderThickness = new Thickness(1),
                Child = body,
            };
            Grid.SetColumn(card, i);
            VoyageGoals.Children.Add(card);
        }
    }

    private void RenderPodium()
    {
        var p = _services.ThemeManager.CurrentPalette;
        PodiumGrid.Children.Clear();
        if (_mates.Count < 3) return;

        // 1:1 Web Podium 顺序：第 2、第 1（居中）、第 3
        var order = new[] { _mates[1], _mates[0], _mates[2] };
        for (var col = 0; col < 3; col++)
        {
            var m = order[col];
            var isFirst = m.Rank == 1;

            var stack = new StackPanel { Spacing = 8, HorizontalAlignment = HorizontalAlignment.Center };
            stack.Children.Add(new TextBlock
            {
                Text = isFirst ? "★ 心意榜第 1" : $"心意榜第 {m.Rank}",
                FontSize = 11.5,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = new SolidColorBrush(isFirst ? p.Stone : p.Ink3),
                HorizontalAlignment = HorizontalAlignment.Center
            });

            var avatarSize = isFirst ? 76.0 : 62.0;
            stack.Children.Add(new Border
            {
                Width = avatarSize,
                Height = avatarSize,
                CornerRadius = new CornerRadius(avatarSize / 2),
                Background = new SolidColorBrush(m.BadgeColor),
                HorizontalAlignment = HorizontalAlignment.Center,
                Child = BuildAvatarContent(m, avatarSize, isFirst ? 28 : 22)
            });

            stack.Children.Add(new TextBlock
            {
                Text = m.Name,
                FontSize = isFirst ? 17 : 15,
                FontWeight = Microsoft.UI.Text.FontWeights.Bold,
                Foreground = new SolidColorBrush(p.Ink),
                HorizontalAlignment = HorizontalAlignment.Center
            });

            stack.Children.Add(new TextBlock
            {
                Text = FormatFen(m.AmountFen),
                FontSize = isFirst ? 18 : 15,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = new SolidColorBrush(p.Stone),
                HorizontalAlignment = HorizontalAlignment.Center
            });

            if (!string.IsNullOrWhiteSpace(m.Message))
            {
                stack.Children.Add(new TextBlock
                {
                    Text = $"“{m.Message}”",
                    FontSize = 12,
                    Foreground = new SolidColorBrush(p.Ink2),
                    TextWrapping = TextWrapping.Wrap,
                    TextAlignment = TextAlignment.Center,
                    MaxLines = 2
                });
            }

            stack.Children.Add(new TextBlock
            {
                Text = $"{m.TierName} · No.{m.Boarded:000}",
                FontSize = 11,
                Foreground = new SolidColorBrush(p.Ink3),
                HorizontalAlignment = HorizontalAlignment.Center
            });

            var card = new Border
            {
                CornerRadius = new CornerRadius(18),
                Background = new SolidColorBrush(p.Elevated),
                BorderBrush = new SolidColorBrush(isFirst ? p.Stone : p.Line),
                BorderThickness = new Thickness(1),
                Padding = new Thickness(18, isFirst ? 22 : 18, 18, 18),
                VerticalAlignment = VerticalAlignment.Bottom,
                Child = stack
            };
            card.Tapped += (_, _) => ShowBoardingPass(m);
            Grid.SetColumn(card, col);
            PodiumGrid.Children.Add(card);
        }
    }

    private void RenderWall()
    {
        var p = _services.ThemeManager.CurrentPalette;
        SortAmountBtn.Foreground = new SolidColorBrush(_sortByAmount ? p.Stone : p.Ink3);
        SortAmountBtn.FontWeight = _sortByAmount ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.Normal;
        SortAmountBtn.BorderBrush = new SolidColorBrush(_sortByAmount ? p.Stone : Microsoft.UI.Colors.Transparent);
        SortAmountBtn.BorderThickness = new Thickness(0, 0, 0, 2);

        SortBoardedBtn.Foreground = new SolidColorBrush(!_sortByAmount ? p.Stone : p.Ink3);
        SortBoardedBtn.FontWeight = !_sortByAmount ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.Normal;
        SortBoardedBtn.BorderBrush = new SolidColorBrush(!_sortByAmount ? p.Stone : Microsoft.UI.Colors.Transparent);
        SortBoardedBtn.BorderThickness = new Thickness(0, 0, 0, 2);

        WallLeftCol.Children.Clear();
        WallRightCol.Children.Clear();

        var q = SearchPartnerBox.Text.Trim();
        IEnumerable<Mate> list = string.IsNullOrEmpty(q)
            ? _mates.Skip(3)
            : _mates.Where(m => m.Name.Contains(q, StringComparison.OrdinalIgnoreCase) || m.Message.Contains(q, StringComparison.OrdinalIgnoreCase));

        list = _sortByAmount
            ? list.OrderByDescending(m => m.AmountFen)
            : list.OrderBy(m => m.Boarded);

        var allItems = list.ToList();
        var totalPages = Math.Max(1, (allItems.Count + WallPageSize - 1) / WallPageSize);
        if (_wallPage > totalPages) _wallPage = totalPages;
        if (_wallPage < 1) _wallPage = 1;

        WallPagerBar.Visibility = totalPages > 1 ? Visibility.Visible : Visibility.Collapsed;
        WallPrevPageBtn.IsEnabled = _wallPage > 1;
        WallNextPageBtn.IsEnabled = _wallPage < totalPages;
        WallPageStatusText.Text = $"第 {_wallPage} / {totalPages} 页 · 共 {allItems.Count} 位";

        var items = allItems.Skip((_wallPage - 1) * WallPageSize).Take(WallPageSize).ToList();
        for (var i = 0; i < items.Count; i++)
        {
            var m = items[i];
            var grid = new Grid { ColumnSpacing = 12, Padding = new Thickness(14, 12, 14, 12) };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            grid.Children.Add(new Border
            {
                Width = 44,
                Height = 44,
                CornerRadius = new CornerRadius(22),
                Background = new SolidColorBrush(m.BadgeColor),
                Child = BuildAvatarContent(m, 44, 17)
            });

            var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 3 };
            info.Children.Add(new TextBlock { Text = m.Name, FontSize = 14.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink) });
            var meta = $"{m.TierName} · 元老 · No.{m.Boarded:000} · {m.FirstAt} 上船" + (m.Count > 1 ? $" · 共 {m.Count} 笔" : "");
            info.Children.Add(new TextBlock { Text = meta, FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink3) });
            if (!string.IsNullOrWhiteSpace(m.Message))
            {
                info.Children.Add(new TextBlock { Text = $"“{m.Message}”", FontSize = 12, Foreground = new SolidColorBrush(p.Ink2), TextTrimming = TextTrimming.CharacterEllipsis });
            }
            Grid.SetColumn(info, 1);
            grid.Children.Add(info);

            var amt = new TextBlock { Text = FormatFen(m.AmountFen), FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Stone), VerticalAlignment = VerticalAlignment.Center };
            Grid.SetColumn(amt, 2);
            grid.Children.Add(amt);

            var card = new Border
            {
                CornerRadius = new CornerRadius(14),
                Background = new SolidColorBrush(p.Elevated),
                BorderBrush = new SolidColorBrush(p.Line),
                BorderThickness = new Thickness(1),
                Child = grid
            };
            card.PointerEntered += (_, _) => card.BorderBrush = new SolidColorBrush(p.Stone);
            card.PointerExited += (_, _) => card.BorderBrush = new SolidColorBrush(p.Line);
            card.Tapped += (_, _) => ShowBoardingPass(m);

            if (i % 2 == 0) WallLeftCol.Children.Add(card);
            else WallRightCol.Children.Add(card);
        }
    }

    private void ShowBoardingPass(Mate m)
    {
        PassNoText.Text = $"No.{m.Boarded:000}";
        PassAvatarCircle.Background = new SolidColorBrush(m.BadgeColor);
        PassAvatarInitial.Text = m.Name[..1];
        PassNameText.Text = m.Name;
        PassTagsText.Text = m.Rank <= 3
            ? $"{m.TierName} · 元老 · 心意榜第 {m.Rank}"
            : $"{m.TierName} · 元老";
        PassQuoteText.Text = string.IsNullOrWhiteSpace(m.Message) ? string.Empty : $"「{m.Message}」";
        PassQuoteText.Visibility = string.IsNullOrWhiteSpace(m.Message) ? Visibility.Collapsed : Visibility.Visible;
        PassAmountText.Text = FormatFen(m.AmountFen);
        PassRankText.Text = $"{m.Rank} / {_mates.Count}";
        PassDateText.Text = m.FirstAt;
        BoardingPassOverlay.Visibility = Visibility.Visible;
    }

    private void OnSearchPartnerChanged(object sender, TextChangedEventArgs e) { _wallPage = 1; RenderWall(); }
    private void OnSortAmountClick(object sender, RoutedEventArgs e) { _sortByAmount = true; _wallPage = 1; RenderWall(); }
    private void OnSortBoardedClick(object sender, RoutedEventArgs e) { _sortByAmount = false; _wallPage = 1; RenderWall(); }
    private void OnWallPrevPageClick(object sender, RoutedEventArgs e) { if (_wallPage > 1) { _wallPage--; RenderWall(); } }
    private void OnWallNextPageClick(object sender, RoutedEventArgs e) { _wallPage++; RenderWall(); }

    private void OnToggleJoinClick(object sender, RoutedEventArgs e)
    {
        var open = JoinTicketPanel.Visibility != Visibility.Visible;
        JoinTicketPanel.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
        JoinIcon.SetActive(open);
        JoinToggleText.Text = open ? "收起" : "上船";
    }

    private void OnClosePassClick(object sender, RoutedEventArgs e) => BoardingPassOverlay.Visibility = Visibility.Collapsed;
    private void OnClosePassTapped(object sender, TappedRoutedEventArgs e) => BoardingPassOverlay.Visibility = Visibility.Collapsed;
}
