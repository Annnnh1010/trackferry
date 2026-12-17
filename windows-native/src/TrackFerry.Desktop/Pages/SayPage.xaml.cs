using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.System;
using Windows.UI;

namespace TrackFerry.Desktop.Pages;

public sealed partial class SayPage : Page
{
    private sealed record WayPart(string Text, string? Role);
    private sealed record SayWay(string Key, string Name, string Note, WayPart[] Parts);
    private sealed record OverCase(string Key, string Say, string Who, string AfterText, string Detail, string Mode);

    private readonly AppServices _services = AppServices.Instance;
    private readonly List<SayWay> _ways = new();
    private int _wayIndex;
    private string _selectedOpener = "播放";
    private string _sampleSong = "夜渡潮声";
    private string _sampleArtist = "林渡舟";

    private string[] _openers = { "播放", "放", "来一首", "我想听", "听", "唱一首", "放一首", "来点" };
    private static readonly OverCase[] OverCases =
    {
        new("fav", "收藏这首歌", "「收藏这首歌」", "已收藏 · 接着放", "把当前正在放的歌加入你的收藏，音乐不会中断。", "same"),
        new("next", "下一首", "「下一首」", "切到下一曲", "立刻切到队列下一首或曲库随机接歌。", "next"),
        new("stop", "停止播放", "「停止播放」", "安静", "立刻停下当前接管播放，不再续播。", "stop"),
        new("ask", "今天天气怎么样", "「今天天气怎么样」", "交给小爱", "识别为非音乐问答，原样交回小爱语音回答。", "out")
    };

    public SayPage()
    {
        InitializeComponent();
        WhereLibraryImg.Source = BrandAssets.SourceIcon("library");
        WhereKuwoImg.Source = BrandAssets.SourceIcon("kuwo");
        WhereKugouImg.Source = BrandAssets.SourceIcon("kugou");
        WhereMiguImg.Source = BrandAssets.SourceIcon("migu");
        WhereNeteaseImg.Source = BrandAssets.SourceIcon("netease");
        WhereXiaomiImg.Source = BrandAssets.SourceIcon("xiaomi");
        Loaded += async (_, _) => await InitAsync();
    }

    private async Task InitAsync()
    {
        var repository = _services.ActiveRepository;
        var tracks = repository is CoreMusicRepository core
            ? (await core.GetLibraryPageAsync(null, 2)).Rows
            : await repository.GetLibraryTracksAsync();
        var first = tracks.FirstOrDefault();
        var second = tracks.Skip(1).FirstOrDefault() ?? first;
        if (first is not null)
        {
            _sampleSong = first.Title;
            _sampleArtist = first.ArtistName;
        }

        _ways.Clear();
        _ways.Add(new("by_artist", "带歌手", "连歌手带歌名，最不容易找错版本", new[]
        {
            new WayPart("播放", "口令"), new WayPart(_sampleArtist, "歌手"), new WayPart("的", null), new WayPart(_sampleSong, "歌名")
        }));
        _ways.Add(new("title_only", "只说歌名", "只报歌名时，优先放你曲库里收藏的原唱版本", new[]
        {
            new WayPart("来一首", "口令"), new WayPart(second?.Title ?? _sampleSong, "歌名")
        }));
        _ways.Add(new("artist_only", "听某位歌手", "自动挑这位歌手在曲库里的多首歌连续播放", new[]
        {
            new WayPart("我想听", "口令"), new WayPart(_sampleArtist, "歌手"), new WayPart("的歌", null)
        }));
        _ways.Add(new("favorites", "放收藏", "直接把「我的收藏」送到你说话的那台音箱", new[]
        {
            new WayPart("播放", "口令"), new WayPart("我的收藏", "歌单")
        }));
        var playlists = await _services.ActiveRepository.GetPlaylistsAsync();
        var samplePlaylistName = playlists.FirstOrDefault()?.Name ?? "我的歌单";
        _ways.Add(new("playlist", "放歌单", "报出自建歌单名字即可整张连播", new[]
        {
            new WayPart("放", "口令"), new WayPart(samplePlaylistName, "歌单")
        }));

        var guides = await _services.ApiClient.GetRemoteVoiceGuidesAsync();
        if (guides.Count > 0 && guides[0].Examples.Count > 0 && guides[0].Category.Contains("触发词"))
        {
            var serverVerbs = guides[0].Examples[0].Split(" / ", StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
            if (serverVerbs.Length > 0)
            {
                _openers = serverVerbs.Take(8).ToArray();
                _selectedOpener = _openers[0];
            }
        }

        BuildWayTabs();
        SelectWay(0);
        BuildQuickSamples();
        BuildOverTabs();
        SelectOverCase(OverCases[0]);
        BuildOpeners();
    }

    private void BuildWayTabs()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        WayTabsPanel.Children.Clear();
        for (var i = 0; i < _ways.Count; i++)
        {
            var idx = i;
            var w = _ways[i];
            var btn = new Button
            {
                Content = w.Name,
                CornerRadius = new CornerRadius(14),
                Padding = new Thickness(12, 5, 12, 5),
                FontSize = 12,
                BorderThickness = new Thickness(1),
                BorderBrush = new SolidColorBrush(palette.Line),
                Background = idx == _wayIndex ? new SolidColorBrush(palette.Stone) : new SolidColorBrush(palette.Bg),
                Foreground = idx == _wayIndex ? new SolidColorBrush(palette.Bg) : new SolidColorBrush(palette.Ink2)
            };
            btn.Click += (_, _) => SelectWay(idx);
            WayTabsPanel.Children.Add(btn);
        }
    }

    private void SelectWay(int index)
    {
        if (index < 0 || index >= _ways.Count) return;
        _wayIndex = index;

        BuildWayTabs();
        var way = _ways[index];
        var palette = _services.ThemeManager.CurrentPalette;

        SentencePartsPanel.Children.Clear();
        foreach (var part in way.Parts)
        {
            var sp = new StackPanel { Spacing = 3, VerticalAlignment = VerticalAlignment.Bottom };
            sp.Children.Add(new TextBlock
            {
                Text = part.Text,
                FontSize = 26,
                FontWeight = part.Role is not null ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.Normal,
                Foreground = part.Role == "口令"
                    ? new SolidColorBrush(palette.Stone)
                    : part.Role is not null
                        ? new SolidColorBrush(palette.Ink)
                        : new SolidColorBrush(palette.Ink3)
            });
            sp.Children.Add(new TextBlock
            {
                Text = part.Role ?? " ",
                FontSize = 10.5,
                HorizontalAlignment = HorizontalAlignment.Center,
                Foreground = new SolidColorBrush(palette.Ink3)
            });
            SentencePartsPanel.Children.Add(sp);
        }

        WayNoteText.Text = way.Note;
        WayRouteResultText.Visibility = Visibility.Collapsed;
    }

    private async void OnTestWayClick(object sender, RoutedEventArgs e)
    {
        if (_wayIndex < 0 || _wayIndex >= _ways.Count) return;
        var spoken = string.Concat(_ways[_wayIndex].Parts.Select(p => p.Text));
        TestWayBtn.IsEnabled = false;
        try
        {
            var speakers = await _services.ApiClient.GetSpeakersAsync();
            var devId = speakers.FirstOrDefault(s => s.InAccount)?.DeviceId ?? speakers.FirstOrDefault()?.DeviceId ?? "";
            var flow = await _services.ApiClient.SimulateVoiceCommandAsync(devId, spoken);
            WayRouteResultText.Text = flow.Decision == "native"
                ? $"交给小爱处理：{flow.IntentSummary}"
                : $"命中 {SourceNames.Of(flow.MatchedSource)} → 将播放《{flow.MatchedTitle}》· {flow.MatchedArtist}（{flow.TotalMs} ms）";
            WayRouteResultText.Visibility = Visibility.Visible;
        }
        finally
        {
            TestWayBtn.IsEnabled = true;
        }
    }

    private void BuildQuickSamples()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        QuickSamplesPanel.Children.Clear();
        var samples = new[] { $"播放{_sampleArtist}的{_sampleSong}", "帮我放首安静的歌", "收藏这首歌", "下一首", "播放今日新闻", "今天天气怎么样" };
        foreach (var s in samples)
        {
            var btn = new Button
            {
                Content = s,
                FontSize = 11.5,
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(10, 4, 10, 4),
                Background = new SolidColorBrush(palette.Bg),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1),
                Foreground = new SolidColorBrush(palette.Ink2)
            };
            btn.Click += async (_, _) =>
            {
                ExplainInputBox.Text = s;
                await RunExplainAsync(s);
            };
            QuickSamplesPanel.Children.Add(btn);
        }
    }

    private async void OnExplainClick(object sender, RoutedEventArgs e) => await RunExplainAsync(ExplainInputBox.Text);

    private async void OnExplainKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter) await RunExplainAsync(ExplainInputBox.Text);
    }

    private async Task RunExplainAsync(string raw)
    {
        var text = raw.Trim();
        if (string.IsNullOrEmpty(text)) return;

        var (ok, summary, detail) = await _services.ApiClient.ExplainVoiceIntentAsync(text);
        var speakers = await _services.ApiClient.GetSpeakersAsync();
        var devId = speakers.FirstOrDefault(s => s.InAccount)?.DeviceId ?? speakers.FirstOrDefault()?.DeviceId ?? "";
        var flow = await _services.ApiClient.SimulateVoiceCommandAsync(devId, text);
        var palette = _services.ThemeManager.CurrentPalette;

        ExplainTokensPanel.Children.Clear();
        AddTokenChip("原话", text, palette.Ink);
        AddTokenChip("意图", ok ? summary : flow.IntentSummary, palette.Stone);
        AddTokenChip("路由", flow.Decision == "native" ? "交回小爱" : $"{SourceNames.Of(flow.MatchedSource)} ({flow.TotalMs} ms)", palette.Ink2);

        ExplainVerdictText.Text = flow.Decision == "native"
            ? $"{detail} — 不会拦截，交由小爱原生处理。"
            : $"{detail} — 命中 {SourceNames.Of(flow.MatchedSource)}：《{flow.MatchedTitle}》{flow.MatchedArtist}（{flow.TotalMs} ms）。";
        ExplainResultBox.Visibility = Visibility.Visible;
    }

    private void AddTokenChip(string label, string value, Color valueColor)
    {
        var palette = _services.ThemeManager.CurrentPalette;
        var sp = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 5 };
        sp.Children.Add(new TextBlock { Text = label, FontSize = 11, Foreground = new SolidColorBrush(palette.Ink3), VerticalAlignment = VerticalAlignment.Center });
        sp.Children.Add(new TextBlock { Text = value, FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(valueColor), VerticalAlignment = VerticalAlignment.Center });
        ExplainTokensPanel.Children.Add(new Border
        {
            CornerRadius = new CornerRadius(8),
            Padding = new Thickness(9, 4, 9, 4),
            Background = new SolidColorBrush(palette.Elevated),
            BorderBrush = new SolidColorBrush(palette.Line),
            BorderThickness = new Thickness(1),
            Child = sp
        });
    }

    private void BuildOverTabs()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        OverTabsPanel.Children.Clear();
        foreach (var c in OverCases)
        {
            var btn = new Button
            {
                Content = c.Say,
                Tag = c.Key,
                FontSize = 12,
                CornerRadius = new CornerRadius(14),
                Padding = new Thickness(11, 5, 11, 5),
                Background = new SolidColorBrush(palette.Bg),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1),
                Foreground = new SolidColorBrush(palette.Ink2)
            };
            btn.Click += (_, _) => SelectOverCase(c);
            OverTabsPanel.Children.Add(btn);
        }
    }

    private void SelectOverCase(OverCase c)
    {
        var palette = _services.ThemeManager.CurrentPalette;
        foreach (var child in OverTabsPanel.Children)
        {
            if (child is Button b)
            {
                var active = (b.Tag as string) == c.Key;
                b.Background = active ? new SolidColorBrush(palette.Stone) : new SolidColorBrush(palette.Bg);
                b.Foreground = active ? new SolidColorBrush(palette.Bg) : new SolidColorBrush(palette.Ink2);
            }
        }

        OverBeforeText.Text = $"正在放：{_sampleSong}";
        OverWhoText.Text = c.Who;
        OverAfterText.Text = c.AfterText;
        OverDetailText.Text = c.Detail;

        // 48 柱声波打断示意图：前 20 柱原曲，中段 8 柱说话打断，后 20 柱根据模式呈现续播/新歌/安静/小爱
        OverWaveGrid.Children.Clear();
        OverWaveGrid.ColumnDefinitions.Clear();
        const int bars = 48;
        for (var i = 0; i < bars; i++)
        {
            OverWaveGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            double h;
            Color col;
            if (i < 19)
            {
                h = 14 + (Math.Sin(i * 0.72) * 0.5 + 0.5) * 26;
                col = Color.FromArgb(140, palette.Ink2.R, palette.Ink2.G, palette.Ink2.B);
            }
            else if (i < 27)
            {
                h = 18 + (Math.Cos((i - 19) * 0.9) * 0.5 + 0.5) * 26;
                col = palette.Stone;
            }
            else
            {
                h = c.Mode switch
                {
                    "stop" => 4,
                    "out" => 10 + (Math.Sin(i * 1.1) * 0.5 + 0.5) * 14,
                    "next" => 16 + (Math.Cos(i * 0.65) * 0.5 + 0.5) * 28,
                    _ => 14 + (Math.Sin(i * 0.72) * 0.5 + 0.5) * 26
                };
                col = c.Mode == "stop"
                    ? Color.FromArgb(65, palette.Ink3.R, palette.Ink3.G, palette.Ink3.B)
                    : c.Mode == "out"
                        ? Color.FromArgb(165, 224, 140, 68)
                        : palette.Stone;
            }

            var rect = new Rectangle
            {
                Width = 4,
                Height = h,
                RadiusX = 2,
                RadiusY = 2,
                Fill = new SolidColorBrush(col),
                VerticalAlignment = VerticalAlignment.Center,
                HorizontalAlignment = HorizontalAlignment.Center
            };
            Grid.SetColumn(rect, i);
            OverWaveGrid.Children.Add(rect);
        }
    }

    private void BuildOpeners()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        OpenersChipsPanel.Children.Clear();
        var row1 = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var row2 = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };

        for (var i = 0; i < _openers.Length; i++)
        {
            var w = _openers[i];
            var active = w == _selectedOpener;
            var btn = new Button
            {
                Content = w,
                FontSize = 12,
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(11, 4, 11, 4),
                Background = active ? new SolidColorBrush(palette.Stone) : new SolidColorBrush(palette.Bg),
                Foreground = active ? new SolidColorBrush(palette.Bg) : new SolidColorBrush(palette.Ink2),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1)
            };
            btn.Click += (_, _) =>
            {
                _selectedOpener = w;
                BuildOpeners();
            };
            (i < 4 ? row1 : row2).Children.Add(btn);
        }

        OpenersChipsPanel.Children.Add(row1);
        OpenersChipsPanel.Children.Add(row2);

        OpenersPreviewPanel.Children.Clear();
        OpenersPreviewPanel.Children.Add(new TextBlock { Text = "帮我", FontSize = 17, Foreground = new SolidColorBrush(palette.Ink3) });
        OpenersPreviewPanel.Children.Add(new TextBlock { Text = _selectedOpener, FontSize = 17, FontWeight = Microsoft.UI.Text.FontWeights.Bold, Foreground = new SolidColorBrush(palette.Stone) });
        OpenersPreviewPanel.Children.Add(new TextBlock { Text = $"{_sampleArtist}的{_sampleSong}", FontSize = 17, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) });
        OpenersPreviewPanel.Children.Add(new TextBlock { Text = "吧", FontSize = 17, Foreground = new SolidColorBrush(palette.Ink3) });
    }
}
