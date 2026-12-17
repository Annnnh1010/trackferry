using System.Numerics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.System;

namespace TrackFerry.Desktop.Controls;

public sealed partial class PlaylistSheetControl : UserControl
{
    private sealed record DestSource(string Id, string Name, string Hint, int MaxLen);

    private static readonly DestSource Local = new("local", "TrackFerry 本地", "保存在这台 NAS 上，可加入曲库和在线歌曲。", 40);
    private readonly List<DestSource> _destinations = [Local];
    private int _request;
    private bool _loading;

    private readonly AppServices _services = AppServices.Instance;
    private readonly List<(PlaylistItem Playlist, string SourceId, string SourceName)> _allPlaylists = new();
    private TrackItem? _pendingTrack;
    private bool _createOnlyMode;
    private string _filterSource = "all";
    private string _newListDestId = "local";

    public bool IsOpen => Visibility == Visibility.Visible;
    public event EventHandler? PlaylistsMutated;

    public PlaylistSheetControl()
    {
        InitializeComponent();
        var shadow = new ThemeShadow();
        SheetCard.Shadow = shadow;
        SheetCard.Translation = new Vector3(0, 0, 16);
    }

    public async Task OpenAddToAsync(TrackItem track)
    {
        var request = ++_request;
        _pendingTrack = track;
        _createOnlyMode = false;
        _filterSource = "all";
        _newListDestId = "local";

        SheetTitleText.Text = $"把《{track.Title}》加入";
        OnlineNoteText.Visibility = _services.CanUseHomeControl && IsOnlineTrack(track) ? Visibility.Visible : Visibility.Collapsed;

        var list = await _services.ActiveRepository.GetPlaylistsAsync();
        if (request != _request) return;
        _allPlaylists.Clear();
        foreach (var playlist in list.Where(item => !item.IsReadOnly && item.CanManage))
        {
            var id = ResolvePlaylistSourceId(playlist);
            _allPlaylists.Add((playlist, id, id == "local" ? Local.Name : SourceNames.Of(id)));
        }
        ShowPickView();
        Visibility = Visibility.Visible;
    }

    public async Task OpenNewPlaylistAsync(string initialDestId = "local")
    {
        _pendingTrack = null;
        _createOnlyMode = true;
        SheetTitleText.Text = "新建歌单";
        Visibility = Visibility.Visible;
        await ShowNewListFormAsync(initialDestId);
    }

    public void Close()
    {
        ++_request;
        Visibility = Visibility.Collapsed;
    }

    public void RefreshTheme()
    {
        if (!IsOpen) return;
        if (NewListForm.Visibility == Visibility.Visible) RenderNewListDestChips();
        else
        {
            RenderSourceFilterChips();
            RenderPickList();
        }
    }

    private static bool IsOnlineTrack(TrackItem track) => track.IsOnlineSource;

    private static string ResolvePlaylistSourceId(PlaylistItem pl)
    {
        if (!string.IsNullOrWhiteSpace(pl.SourceKind) && pl.SourceKind != "server")
        {
            return pl.SourceKind.ToLowerInvariant();
        }
        var tilde = pl.Id.IndexOf('~');
        if (tilde > 0) return pl.Id[..tilde].ToLowerInvariant();
        var colon = pl.Id.IndexOf(':');
        if (colon > 0) return pl.Id[..colon].ToLowerInvariant();
        return "local";
    }

    private void ShowPickView()
    {
        PickerHeaderStack.Visibility = Visibility.Visible;
        PickListScroll.Visibility = Visibility.Visible;
        NewListForm.Visibility = Visibility.Collapsed;
        RenderSourceFilterChips();
        RenderPickList();
    }

    private async Task ShowNewListFormAsync(string initialDestId)
    {
        var request = ++_request;
        PickerHeaderStack.Visibility = Visibility.Collapsed;
        PickListScroll.Visibility = Visibility.Collapsed;
        NewListForm.Visibility = Visibility.Visible;
        NewListNameBox.Text = string.Empty;
        NewListErrorText.Visibility = Visibility.Collapsed;
        CreateListSubmitBtn.Content = _pendingTrack is not null ? "创建并加入" : "创建歌单";
        _loading = true;
        CreateListSubmitBtn.IsEnabled = false;
        NewListDestBar.IsHitTestVisible = true;
        NewListNameBox.MaxLength = Local.MaxLen;
        NewListDestBar.Children.Clear();
        NewListDestHint.Text = "正在读取可用曲库…";
        NewListNameBox.Focus(FocusState.Programmatic);
        IReadOnlyList<(string Id, string Name)> sources = _services.IsSandboxMode
            ? [("local", Local.Name), ("feiniu", "飞牛音乐"), ("navidrome", "Navidrome")]
            : await _services.CoreRepository.GetPlaylistDestinationsAsync();
        if (request != _request) return;
        _loading = false;
        _destinations.Clear();
        foreach (var (id, name) in sources)
        {
            _destinations.Add(id switch
            {
                "local" => Local,
                "feiniu" => new(id, name, $"保存到{name}，歌单名最多 32 个字。", 32),
                _ => new(id, name, $"保存到{name}的歌单。", 40)
            });
        }
        if (_destinations.Count == 0)
        {
            _destinations.Add(Local);
            NewListErrorText.Text = "暂时读不到服务器歌单来源，重新打开可重试。";
            NewListErrorText.Visibility = Visibility.Visible;
        }
        _newListDestId = initialDestId;
        RenderNewListDestChips();
        CreateListSubmitBtn.IsEnabled = true;
    }

    private void RenderSourceFilterChips()
    {
        var p = _services.ThemeManager.CurrentPalette;
        SourceFilterBar.Children.Clear();

        var items = new List<(string Id, string Name)> { ("all", "全部歌单") };
        items.AddRange(_allPlaylists.Select(entry => (entry.SourceId, entry.SourceName)).DistinctBy(entry => entry.SourceId));

        foreach (var item in items)
        {
            var target = item;
            var active = _filterSource == target.Id;
            var btn = new Button
            {
                Content = target.Name,
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(11, 4, 11, 4),
                FontSize = 12,
                Background = new SolidColorBrush(active ? p.Stone : p.Bg),
                Foreground = new SolidColorBrush(active ? p.Bg : p.Ink2),
                BorderBrush = new SolidColorBrush(active ? p.Stone : p.Line),
                BorderThickness = new Thickness(1)
            };
            btn.Click += (_, _) =>
            {
                _filterSource = target.Id;
                RenderSourceFilterChips();
                RenderPickList();
            };
            SourceFilterBar.Children.Add(btn);
        }
    }

    private void RenderPickList()
    {
        var p = _services.ThemeManager.CurrentPalette;
        PickListStack.Children.Clear();

        // 首项：1:1 Web .pick-new「新建歌单 · 建好就把这首放进去」
        var newRow = new Grid { ColumnSpacing = 12, Padding = new Thickness(12, 10, 12, 10) };
        newRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        newRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        var addIcon = new MorphIcon { Kind = IconKind.Add, Size = 15, Foreground = new SolidColorBrush(p.Bg) };
        newRow.Children.Add(new Border
        {
            Width = 40,
            Height = 40,
            CornerRadius = new CornerRadius(10),
            Background = new SolidColorBrush(p.Stone),
            Child = addIcon
        });
        var newMeta = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
        newMeta.Children.Add(new TextBlock { Text = "新建歌单", FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink) });
        newMeta.Children.Add(new TextBlock { Text = "建好就把这首放进去", FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink3) });
        Grid.SetColumn(newMeta, 1);
        newRow.Children.Add(newMeta);

        var newCard = new Border
        {
            CornerRadius = new CornerRadius(13),
            Background = new SolidColorBrush(p.Bg),
            BorderBrush = new SolidColorBrush(p.Line),
            BorderThickness = new Thickness(1),
            Child = newRow
        };
        newCard.PointerEntered += (_, _) => { addIcon.SetActive(true); newCard.BorderBrush = new SolidColorBrush(p.Stone); };
        newCard.PointerExited += (_, _) => { addIcon.SetActive(false); newCard.BorderBrush = new SolidColorBrush(p.Line); };
        newCard.Tapped += async (_, _) => await ShowNewListFormAsync(_filterSource == "all" ? "local" : _filterSource);
        PickListStack.Children.Add(newCard);

        // 过滤后的现有歌单
        var filtered = _filterSource == "all"
            ? _allPlaylists
            : _allPlaylists.Where(x => x.SourceId == _filterSource).ToList();

        if (filtered.Count == 0)
        {
            PickListStack.Children.Add(new TextBlock
            {
                Text = "这个曲库还没有歌单。",
                FontSize = 12.5,
                Foreground = new SolidColorBrush(p.Ink3),
                HorizontalAlignment = HorizontalAlignment.Center,
                Margin = new Thickness(0, 18, 0, 6)
            });
            return;
        }

        for (var i = 0; i < filtered.Count; i++)
        {
            var entry = filtered[i];
            var row = new Grid { ColumnSpacing = 12, Padding = new Thickness(12, 9, 12, 9) };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            row.Children.Add(new Border
            {
                Width = 40,
                Height = 40,
                CornerRadius = new CornerRadius(9),
                BorderBrush = new SolidColorBrush(p.Line),
                BorderThickness = new Thickness(1),
                Child = new Image { Source = BrandAssets.PlaylistCover(entry.Playlist.CoverUri), Stretch = Stretch.UniformToFill }
            });

            var meta = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
            meta.Children.Add(new TextBlock { Text = entry.Playlist.Name, FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(p.Ink), TextTrimming = TextTrimming.CharacterEllipsis });
            meta.Children.Add(new TextBlock { Text = $"{entry.SourceName} · {entry.Playlist.DisplayTrackCount} 首", FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink3) });
            Grid.SetColumn(meta, 1);
            row.Children.Add(meta);

            var card = new Border
            {
                CornerRadius = new CornerRadius(13),
                Background = new SolidColorBrush(p.Bg),
                BorderBrush = new SolidColorBrush(p.Line),
                BorderThickness = new Thickness(1),
                Child = row
            };
            card.PointerEntered += (_, _) => card.BorderBrush = new SolidColorBrush(p.Stone);
            card.PointerExited += (_, _) => card.BorderBrush = new SolidColorBrush(p.Line);
            card.Tapped += async (_, _) => await CommitAddToPlaylistAsync(entry.Playlist, entry.SourceId);
            PickListStack.Children.Add(card);
        }
    }

    private void RenderNewListDestChips()
    {
        var p = _services.ThemeManager.CurrentPalette;
        NewListDestBar.Children.Clear();

        if (_loading) return;
        if (!_destinations.Any(dest => dest.Id == _newListDestId)) _newListDestId = _destinations[0].Id;
        NewListDestBar.ColumnDefinitions.Clear();
        NewListDestBar.RowDefinitions.Clear();
        var columns = Math.Min(_destinations.Count, 3);
        for (var column = 0; column < columns; column++)
            NewListDestBar.ColumnDefinitions.Add(new ColumnDefinition());

        foreach (var dest in _destinations)
        {
            var target = dest;
            var active = _newListDestId == target.Id;
            var btn = new Button
            {
                Content = new TextBlock { Text = target.Name, TextTrimming = TextTrimming.CharacterEllipsis },
                HorizontalAlignment = HorizontalAlignment.Stretch,
                CornerRadius = new CornerRadius(10),
                Padding = new Thickness(12, 5, 12, 5),
                FontSize = 12,
                Background = new SolidColorBrush(active ? p.Stone : p.Bg),
                Foreground = new SolidColorBrush(active ? p.Bg : p.Ink2),
                BorderBrush = new SolidColorBrush(active ? p.Stone : p.Line),
                BorderThickness = new Thickness(1)
            };
            btn.Click += (_, _) =>
            {
                _newListDestId = target.Id;
                NewListNameBox.MaxLength = target.MaxLen;
                NewListDestHint.Text = target.Hint;
                RenderNewListDestChips();
            };
            var index = NewListDestBar.Children.Count;
            if (index % columns == 0) NewListDestBar.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            Grid.SetRow(btn, index / columns);
            Grid.SetColumn(btn, index % columns);
            ToolTipService.SetToolTip(btn, dest.Name);
            NewListDestBar.Children.Add(btn);
        }

        var current = _destinations.First(dest => dest.Id == _newListDestId);
        NewListNameBox.MaxLength = current.MaxLen;
        NewListDestHint.Text = current.Hint;
    }

    private async Task CommitAddToPlaylistAsync(PlaylistItem playlist, string destSourceId)
    {
        var track = _pendingTrack;
        if (track is null) return;

        Close();
        if (_services.CanUseHomeControl && IsOnlineTrack(track) && destSourceId != "local")
        {
            _services.MainWindow?.ShowToast($"正在提交转存《{track.Title}》，入库后将自动写入「{playlist.Name}」…");
            var res = await _services.ApiClient.AcquireTrackForPlaylistsAsync(track, new[] { playlist.Id });
            _services.MainWindow?.ShowToast(res.Message);
        }
        else
        {
            var res = await _services.ApiClient.AddTrackToServerPlaylistsAsync(new[] { playlist.Id }, track);
            if (_services.IsSandboxMode)
            {
                await _services.ActiveRepository.AddTrackToPlaylistAsync(playlist.Id, track.Id);
            }
            _services.MainWindow?.ShowToast(res.Message);
        }
        PlaylistsMutated?.Invoke(this, EventArgs.Empty);
    }

    private async void OnConfirmCreateListClick(object sender, RoutedEventArgs e)
    {
        if (!CreateListSubmitBtn.IsEnabled) return;
        var name = NewListNameBox.Text.Trim();
        if (string.IsNullOrWhiteSpace(name))
        {
            NewListErrorText.Text = "请输入歌单名称。";
            NewListErrorText.Visibility = Visibility.Visible;
            return;
        }

        var dest = _destinations.First(item => item.Id == _newListDestId);
        var request = _request;
        CreateListSubmitBtn.IsEnabled = false;
        NewListDestBar.IsHitTestVisible = false;
        PlaylistItem? created;
        if (_services.IsSandboxMode)
        {
            created = await _services.ActiveRepository.CreatePlaylistAsync(name, $"保存于 {dest.Name}");
        }
        else
        {
            var (ok, srvPl, msg) = await _services.ApiClient.CreateServerPlaylistAsync(name, dest.Id);
            if (request != _request) return;
            if (!ok || srvPl is null)
            {
                NewListDestBar.IsHitTestVisible = true;
                CreateListSubmitBtn.IsEnabled = true;
                NewListErrorText.Text = msg;
                NewListErrorText.Visibility = Visibility.Visible;
                return;
            }
            created = srvPl;
        }
        if (request != _request) return;

        if (_pendingTrack is not null)
        {
            await CommitAddToPlaylistAsync(created, dest.Id);
        }
        else
        {
            Close();
            PlaylistsMutated?.Invoke(this, EventArgs.Empty);
            _services.MainWindow?.ShowToast($"已新建{dest.Name}歌单「{created.Name}」");
        }
    }

    private void OnCancelNewListClick(object sender, RoutedEventArgs e)
    {
        if (_createOnlyMode) Close();
        else { ++_request; ShowPickView(); }
    }

    private void OnNewListNameKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter)
        {
            OnConfirmCreateListClick(sender, new RoutedEventArgs());
        }
    }

    private void OnBackdropTapped(object sender, TappedRoutedEventArgs e) => Close();
    private void OnCloseClick(object sender, RoutedEventArgs e) => Close();
}
