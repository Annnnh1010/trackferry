using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.System;
using Windows.UI;

namespace TrackFerry.Desktop.Pages;

public sealed partial class FlowPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private readonly FlowHistory _flows = new();
    private string _filterDeviceId = string.Empty;
    private string? _selectedFlowId;

    public FlowPage()
    {
        InitializeComponent();
        Loaded += OnLoaded;
        Unloaded += OnUnloaded;
    }

    private async void OnLoaded(object sender, RoutedEventArgs e)
    {
        _services.ApiClient.LiveFlowReceived += OnLiveFlowReceived;
        await ReloadAsync();
    }

    private void OnUnloaded(object sender, RoutedEventArgs e)
    {
        _services.ApiClient.LiveFlowReceived -= OnLiveFlowReceived;
    }

    private void OnLiveFlowReceived(object? sender, CommandFlowRecord record)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            if (!IsLoaded) return;
            var following = _selectedFlowId is null || _selectedFlowId == Filtered().FirstOrDefault()?.Id;
            if (!_flows.Merge(record)) return;
            if (following) _selectedFlowId = null;
            RenderAll();
        });
    }

    private async Task ReloadAsync()
    {
        var speakers = await _services.ApiClient.GetSpeakersAsync();
        var onlineCount = speakers.Count(s => string.Equals(s.Presence, "online", StringComparison.OrdinalIgnoreCase));
        LivePulseSummaryText.Text = onlineCount > 0 ? $"{onlineCount} 台音箱实时监听中" : "当前没有音箱在听";

        BuildEarsFilter(speakers);

        foreach (var record in await _services.ApiClient.GetRecentFlowsAsync())
            _flows.Merge(record, historical: true);
        RenderAll();
    }

    private void BuildEarsFilter(IReadOnlyList<SpeakerDevice> speakers)
    {
        var palette = _services.ThemeManager.CurrentPalette;
        EarsFilterPanel.Children.Clear();

        void AddChip(string id, string label)
        {
            var active = _filterDeviceId == id;
            var btn = new Button
            {
                Content = label,
                FontSize = 12,
                CornerRadius = new CornerRadius(14),
                Padding = new Thickness(12, 5, 12, 5),
                Background = active ? new SolidColorBrush(palette.Stone) : new SolidColorBrush(palette.Elevated),
                Foreground = active ? new SolidColorBrush(palette.Bg) : new SolidColorBrush(palette.Ink2),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1)
            };
            btn.Click += (_, _) =>
            {
                _filterDeviceId = id;
                BuildEarsFilter(speakers);
                RenderAll();
            };
            EarsFilterPanel.Children.Add(btn);
        }

        AddChip(string.Empty, "全部音箱");
        foreach (var s in speakers.Where(d => d.InAccount))
        {
            AddChip(s.DeviceId, string.IsNullOrWhiteSpace(s.Alias) ? s.Name : s.Alias);
        }
    }

    private IReadOnlyList<CommandFlowRecord> Filtered() => string.IsNullOrEmpty(_filterDeviceId)
        ? _flows.Items
        : _flows.Items.Where(flow => flow.DeviceId == _filterDeviceId).ToList();

    private void RenderAll()
    {
        var filtered = Filtered();
        var focus = filtered.FirstOrDefault(f => f.Id == _selectedFlowId) ?? filtered.FirstOrDefault();
        FocusPanel.Visibility = focus is null ? Visibility.Collapsed : Visibility.Visible;
        if (focus is not null)
        {
            _selectedFlowId = focus.Id;
            RenderFocus(focus);
        }

        RenderHistory(filtered);
    }

    private static string SourceName(string? source, string? origin = null) =>
        TrackFerry.CoreBridge.Models.SourceNames.DisplayName(source, origin) is { Length: > 0 } name
            ? name
            : TrackFerry.CoreBridge.Models.SourceNames.Of(source);

    private void RenderFocus(CommandFlowRecord flow)
    {
        var palette = _services.ThemeManager.CurrentPalette;
        FocusSpokenText.Text = $"“{flow.SpokenText}”";
        FocusOutcomeText.Text = flow.Decision == "native" ? "交给小爱" : flow.Outcome;
        FocusTrackText.Text = string.IsNullOrWhiteSpace(flow.MatchedTitle)
            ? flow.IntentSummary
            : string.Join(" — ", new[] { flow.MatchedTitle, flow.MatchedArtist }.Where(value => !string.IsNullOrWhiteSpace(value)));
        var focusSrc = flow.Decision == "native" ? "xiaomi" : flow.MatchedSource;
        var focusOrigin = flow.Decision == "native" ? "" : flow.MatchedOrigin;
        FocusSourceIcon.SetSource(focusSrc, focusOrigin, size: 14);
        FocusSourceText.Text = SourceName(focusSrc, focusOrigin);
        FocusTotalMsText.Text = Duration(flow.TotalMs);
        FocusDeviceTimeText.Text = $"{flow.DeviceName} · {flow.Timestamp.LocalDateTime:HH:mm:ss}";

        // 分段耗时比例条（Scrub）
        ScrubBarGrid.Children.Clear();
        ScrubBarGrid.ColumnDefinitions.Clear();
        ScrubLegendPanel.Children.Clear();

        var stageColors = new[]
        {
            palette.Stone,
            Color.FromArgb(255, 62, 138, 126),
            Color.FromArgb(255, 198, 146, 72),
            Color.FromArgb(255, 114, 134, 178),
            Color.FromArgb(255, 92, 160, 108)
        };

        var totalStageMs = Math.Max(1, flow.Stages.Sum(s => Math.Max(40, s.DurationMs)));
        for (var i = 0; i < flow.Stages.Count; i++)
        {
            var st = flow.Stages[i];
            var col = stageColors[i % stageColors.Length];
            var weight = Math.Max(40, st.DurationMs) / (double)totalStageMs;
            ScrubBarGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(weight, GridUnitType.Star) });

            var bar = new Border
            {
                Background = new SolidColorBrush(col),
                Margin = new Thickness(i == 0 ? 0 : 1, 0, i == flow.Stages.Count - 1 ? 0 : 1, 0),
                CornerRadius = new CornerRadius(i == 0 ? 5 : 1, i == flow.Stages.Count - 1 ? 5 : 1, i == flow.Stages.Count - 1 ? 5 : 1, i == 0 ? 5 : 1)
            };
            Grid.SetColumn(bar, i);
            ScrubBarGrid.Children.Add(bar);

            var legendItem = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 5 };
            legendItem.Children.Add(new Ellipse { Width = 7, Height = 7, Fill = new SolidColorBrush(col), VerticalAlignment = VerticalAlignment.Center });
            legendItem.Children.Add(new TextBlock { Text = $"{st.Label} {Duration(st.DurationMs)}".TrimEnd(), FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink2) });
            ScrubLegendPanel.Children.Add(legendItem);
        }

        // 渡河节点步骤卡片
        StageNodesGrid.Children.Clear();
        StageNodesGrid.ColumnDefinitions.Clear();
        for (var i = 0; i < flow.Stages.Count; i++)
        {
            var st = flow.Stages[i];
            StageNodesGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            var card = new Border
            {
                CornerRadius = new CornerRadius(12),
                Background = new SolidColorBrush(palette.Bg),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1),
                Padding = new Thickness(12, 10, 12, 10),
                Child = new StackPanel
                {
                    Spacing = 4,
                    Children =
                    {
                        new TextBlock { Text = $"{i + 1}. {st.Label}", FontSize = 12.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) },
                        new TextBlock { Text = Duration(st.DurationMs), Visibility = st.DurationMs > 0 ? Visibility.Visible : Visibility.Collapsed, FontSize = 11, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(stageColors[i % stageColors.Length]) },
                        new TextBlock { Text = st.Detail, FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink2), TextWrapping = TextWrapping.Wrap }
                    }
                }
            };
            Grid.SetColumn(card, i);
            StageNodesGrid.Children.Add(card);
        }
    }

    private static string Duration(int ms) => ms > 0 ? $"{ms:N0} ms" : "";

    private void RenderHistory(IReadOnlyList<CommandFlowRecord> items)
    {
        var palette = _services.ThemeManager.CurrentPalette;
        HistoryListPanel.Children.Clear();
        foreach (var item in items)
        {
            var selected = item.Id == _selectedFlowId;
            var grid = new Grid { ColumnSpacing = 12 };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var left = new StackPanel { Spacing = 2 };
            left.Children.Add(new TextBlock
            {
                Text = $"“{item.SpokenText}”",
                FontSize = 13.5,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = new SolidColorBrush(palette.Ink)
            });
            var itemSrc = item.Decision == "native" ? "xiaomi" : item.MatchedSource;
            var itemOrigin = item.Decision == "native" ? "" : item.MatchedOrigin;
            var subRow = new Grid { VerticalAlignment = VerticalAlignment.Center };
            subRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            subRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            if (!string.IsNullOrWhiteSpace(itemSrc))
            {
                subRow.Children.Add(new Controls.SourceBadgeControl(itemSrc, itemOrigin, size: 13) { Margin = new Thickness(0, 0, 5, 0) });
            }
            var subText = new TextBlock
            {
                Text = $"{item.DeviceName} · {SourceName(itemSrc, itemOrigin)} · {item.MatchedTitle}",
                FontSize = 12,
                Foreground = new SolidColorBrush(palette.Ink2),
                TextTrimming = TextTrimming.CharacterEllipsis,
                VerticalAlignment = VerticalAlignment.Center
            };
            Grid.SetColumn(subText, 1);
            subRow.Children.Add(subText);
            left.Children.Add(subRow);
            if (item.Decision == "native" && long.TryParse(item.Id, out var cmdId))
            {
                var noteBar = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6, Margin = new Thickness(0, 6, 0, 0) };
                foreach (var (noteVal, noteLabel) in new[] { ("right", "唱对了"), ("wrong", "放错了"), ("silent", "没响") })
                {
                    var nv = noteVal;
                    var nl = noteLabel;
                    var nb = new Button
                    {
                        Content = nl,
                        FontSize = 11,
                        Padding = new Thickness(8, 2, 8, 2),
                        CornerRadius = new CornerRadius(6),
                        Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                        BorderBrush = new SolidColorBrush(palette.Line),
                        BorderThickness = new Thickness(1)
                    };
                    nb.Click += async (_, _) =>
                    {
                        var r = await _services.ApiClient.SetCommandNativeNoteAsync(cmdId, nv);
                        _services.MainWindow?.ShowToast(r.Message);
                    };
                    noteBar.Children.Add(nb);
                }
                left.Children.Add(noteBar);
            }
            Grid.SetColumn(left, 0);
            grid.Children.Add(left);

            var right = new StackPanel { HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
            right.Children.Add(new TextBlock
            {
                Text = Duration(item.TotalMs),
                FontSize = 12.5,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                HorizontalAlignment = HorizontalAlignment.Right,
                Foreground = new SolidColorBrush(palette.Stone)
            });
            right.Children.Add(new TextBlock
            {
                Text = item.Timestamp.LocalDateTime.ToString("HH:mm"),
                FontSize = 11,
                HorizontalAlignment = HorizontalAlignment.Right,
                Foreground = new SolidColorBrush(palette.Ink3)
            });
            Grid.SetColumn(right, 1);
            grid.Children.Add(right);

            var btn = new Button
            {
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                CornerRadius = new CornerRadius(14),
                Padding = new Thickness(16, 12, 16, 12),
                Background = new SolidColorBrush(palette.Elevated),
                BorderBrush = new SolidColorBrush(selected ? palette.Stone : palette.Line),
                BorderThickness = new Thickness(1),
                Content = grid
            };
            btn.Click += (_, _) =>
            {
                _selectedFlowId = item.Id;
                RenderAll();
            };
            HistoryListPanel.Children.Add(btn);
        }
    }

    private async void OnTryRouteClick(object sender, RoutedEventArgs e) => await RunTryAsync();

    private async void OnTryKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter) await RunTryAsync();
    }

    private async Task RunTryAsync()
    {
        var text = TryRouteInput.Text.Trim();
        if (string.IsNullOrEmpty(text)) return;
        TryRouteBtn.IsEnabled = false;
        try
        {
            var speakers = await _services.ApiClient.GetSpeakersAsync();
            var devId = speakers.FirstOrDefault(s => s.InAccount)?.DeviceId ?? speakers.FirstOrDefault()?.DeviceId ?? "";
            var flow = await _services.ApiClient.SimulateVoiceCommandAsync(devId, text);
            _flows.Merge(flow);
            _selectedFlowId = flow.Id;
            TryRouteInput.Text = string.Empty;
            RenderAll();
        }
        finally
        {
            TryRouteBtn.IsEnabled = true;
        }
    }
}
