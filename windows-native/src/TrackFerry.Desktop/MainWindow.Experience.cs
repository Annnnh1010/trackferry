using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.State;
using TrackFerry.Desktop.Pages;
using Member = TrackFerry.CoreBridge.Data.HttpTrackFerryApiClient.PlaybackMember;

namespace TrackFerry.Desktop;

public sealed partial class MainWindow
{
    internal bool OpenExperienceAfterLogin { get; set; }
    private bool _experienceOpen;
    private bool _localRandomBusy;
    private IReadOnlyList<PlaylistItem> _sourceLists = [];

    internal void ApplyExperience(ClientMeInfo previous, ClientMeInfo identity)
    {
        if (identity.ExperienceMode == "unconfirmed")
        {
            ShowLoginGate();
            ShowToast("暂时无法确认播放权限");
            return;
        }
        var changed = previous.IsLocalPlayer != identity.IsLocalPlayer ||
            previous.User.Id != identity.User.Id || previous.ServerId != identity.ServerId;
        SidebarCard.Visibility = _isSidebarCollapsed ? Visibility.Collapsed : Visibility.Visible;
        FloatingPlayerCapsule.Visibility = Visibility.Visible;
        if (!changed && ContentFrame.Content != null)
        {
            if (ContentFrame.Content is ConsoleHubPage hub) hub.RefreshModeChoice();
            return;
        }
        _sleepTimerEndUtc = null;
        BarTimerLabel.Visibility = DeviceSwitchDrawer.Visibility = RightDrawerBorder.Visibility = Visibility.Collapsed;
        DeviceCardsPanel.Children.Clear();
        GlobalPlaylistSheet.Close();
        GlobalCommentsDrawer.Close();
        _sourceLists = [];
        SidebarPlaylistsStack.Children.Clear();
        RouteStatusLabel.Text = identity.IsLocalPlayer ? "最近播放 · 下载 · 设置" : "音箱 · 怎么说 · 流转 · 设置";
        ToolTipService.SetToolTip(MoreNavigationButton, identity.IsLocalPlayer ? "播放和账号设置" : "管理音箱、怎么说、流转与完整服务端设置");
        ToolTipService.SetToolTip(OutputTargetChip, identity.IsLocalPlayer ? "查看播放来源" : "一键切换或推送到本机 / 小爱音箱 / 电视");
        ToolTipService.SetToolTip(BarAddToPlaylistBtn, identity.IsLocalPlayer ? "加入歌单" : "加入歌单（在线曲目将自动先下载转存入库）");
        OutputTargetChipLabel.MaxWidth = identity.IsLocalPlayer ? 134 : double.PositiveInfinity;
        OutputTargetChipLabel.TextTrimming = identity.IsLocalPlayer ? TextTrimming.CharacterEllipsis : TextTrimming.None;
        if (LoginGateHost.Visibility != Visibility.Visible) NavigateToSection("home");
        ContentFrame.BackStack.Clear();
        ContentFrame.ForwardStack.Clear();
    }

    private (Controls.IconKind Icon, string Label, string Tip) DescribeLocalSource(PlaybackStore store)
    {
        var track = store.CurrentTrack;
        if (track is not null)
        {
            if (store.ActivePlaylistId == "favorites")
                return (Controls.IconKind.Library, "我的收藏", "打开我的收藏");
            if (_sourceLists.FirstOrDefault(list => list.Id == store.ActivePlaylistId) is { } source)
                return (Controls.IconKind.Library, source.Name, $"打开歌单：{source.Name}");
            var album = track.AlbumTitle?.Trim() ?? "";
            var artist = track.ArtistName?.Trim() ?? "";
            if (!track.IsOnlineSource)
            {
                if (!string.IsNullOrWhiteSpace(track.AlbumId) && !string.IsNullOrWhiteSpace(album))
                    return (Controls.IconKind.Library, album, $"查看专辑：{album}");
                if (!string.IsNullOrWhiteSpace(track.ArtistId) && !string.IsNullOrWhiteSpace(artist))
                    return (Controls.IconKind.Library, artist, $"查看歌手：{artist}");
                if (!string.IsNullOrWhiteSpace(artist))
                    return (Controls.IconKind.Library, artist, $"搜索：{artist}");
                if (!string.IsNullOrWhiteSpace(album))
                    return (Controls.IconKind.Library, album, $"搜索：{album}");
            }
            else
            {
                if (!string.IsNullOrWhiteSpace(artist))
                    return (Controls.IconKind.Library, artist, $"搜索：{artist}");
                if (!string.IsNullOrWhiteSpace(album))
                    return (Controls.IconKind.Library, album, $"搜索：{album}");
            }
        }
        return (Controls.IconKind.Shuffle, _localRandomBusy ? "正在准备…" : "随机听听", "随手随机播放曲库");
    }

    private async void OpenLocalSource()
    {
        var store = _services.PlaybackStore;
        var track = store.CurrentTrack;
        if (track is not null)
        {
            if (store.ActivePlaylistId == "favorites") { NavigateToSection("library", "favorites"); return; }
            if (_sourceLists.FirstOrDefault(list => list.Id == store.ActivePlaylistId) is { } source)
            {
                ContentFrame.Navigate(typeof(PlaylistDetailPage), source);
                return;
            }
            var album = track.AlbumTitle?.Trim() ?? "";
            var artist = track.ArtistName?.Trim() ?? "";
            if (!track.IsOnlineSource)
            {
                if (!string.IsNullOrWhiteSpace(track.AlbumId) && !string.IsNullOrWhiteSpace(album))
                {
                    ContentFrame.Navigate(typeof(AlbumDetailPage), track.AlbumId);
                    return;
                }
                if (!string.IsNullOrWhiteSpace(track.ArtistId) && !string.IsNullOrWhiteSpace(artist))
                {
                    ContentFrame.Navigate(typeof(ArtistDetailPage), track.ArtistId);
                    return;
                }
                if (!string.IsNullOrWhiteSpace(artist)) { ContentFrame.Navigate(typeof(SearchPage), artist); return; }
                if (!string.IsNullOrWhiteSpace(album)) { ContentFrame.Navigate(typeof(SearchPage), album); return; }
            }
            else
            {
                if (!string.IsNullOrWhiteSpace(artist)) { ContentFrame.Navigate(typeof(SearchPage), artist); return; }
                if (!string.IsNullOrWhiteSpace(album)) { ContentFrame.Navigate(typeof(SearchPage), album); return; }
            }
        }
        if (_localRandomBusy) return;
        _localRandomBusy = true;
        OutputTargetChipLabel.Text = "正在准备…";
        try
        {
            IReadOnlyList<TrackItem> tracks = _services.ActiveRepository is CoreMusicRepository core
                ? await core.GetRandomLibraryTracksAsync()
                : (await _services.ActiveRepository.GetLibraryTracksAsync()).OrderBy(_ => Random.Shared.Next()).ToList();
            if (tracks.Count > 0) await store.PlayQueueAsync(tracks, 0);
            else ShowToast("曲库里还没有歌");
        }
        catch (Exception ex)
        {
            ShowToast($"随机播放失败：{ex.Message}");
        }
        finally
        {
            _localRandomBusy = false;
        }
    }

    private async Task ShowPlaybackMembersAsync(HttpTrackFerryApiClient client, bool returnToMode = true)
    {
        bool Available() => _services.CanSettings && _services.CurrentMe.User.IsAdmin &&
            _services.CurrentMe.CanChangeMode && ReferenceEquals(client, _services.ApiClient);
        if (!Available()) return;
        var panel = new StackPanel { Spacing = 12, MinWidth = 340 };
        var status = new TextBlock { TextWrapping = TextWrapping.Wrap };
        var dialog = new ContentDialog
        {
            Title = "成员播放权限", CloseButtonText = "返回", XamlRoot = RootShell.XamlRoot,
            Content = new ScrollViewer { Content = panel, MaxHeight = Math.Max(200, RootShell.ActualHeight - 250) }
        };
        var busy = false;
        var editing = false;
        var confirming = false;
        var back = new Action(() => { });
        Button ActionButton(string title, Action action)
        {
            var button = new Button { Content = title, HorizontalAlignment = HorizontalAlignment.Stretch };
            button.Click += (_, _) => { if (!busy && Available()) action(); };
            return button;
        }

        void Edit(Member? member)
        {
            editing = true;
            confirming = false;
            dialog.Title = member?.Name ?? "添加成员";
            panel.Children.Clear();
            status.Text = "";
            var login = new TextBox { Header = "用户名", MaxLength = 20 };
            var name = new TextBox { Header = "显示名", MaxLength = 20 };
            var password = new PasswordBox { Header = "初始密码（至少 8 位）" };
            if (member == null)
            {
                panel.Children.Add(login);
                panel.Children.Add(name);
                panel.Children.Add(password);
            }
            var locked = new RadioButton { Content = "仅纯听模式", GroupName = "policy", IsChecked = member?.Policy != "switchable" };
            var free = new RadioButton { Content = "允许自由切换", GroupName = "policy", IsChecked = member?.Policy == "switchable" };
            var submit = new Button
            {
                Content = "保存",
                IsEnabled = member == null,
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Style = (Style)Application.Current.Resources["TfPrimaryButtonStyle"]
            };
            void ResetConfirmation()
            {
                confirming = false;
                status.Text = "";
                submit.Content = "保存";
                submit.IsEnabled = member == null || (member.Policy == "local_only") != (locked.IsChecked == true);
            }
            back = () =>
            {
                if (confirming) ResetConfirmation();
                else _ = ListMembersAsync();
            };
            locked.Checked += (_, _) => ResetConfirmation();
            free.Checked += (_, _) => ResetConfirmation();
            submit.Click += async (_, _) =>
            {
                if (!Available() || busy) return;
                if (member != null && locked.IsChecked == true && !confirming)
                {
                    confirming = true;
                    status.Text = "该成员所有已登录设备将切换到纯听模式，家里正在播放的音乐会继续。";
                    submit.Content = "确认";
                    return;
                }
                busy = true;
                submit.IsEnabled = panel.IsHitTestVisible = false;
                try
                {
                    var result = await client.SavePlaybackMemberAsync(member?.Id ?? 0,
                        locked.IsChecked == true ? "local_only" : "switchable", login.Text.Trim(), name.Text.Trim(), password.Password);
                    if (!Available()) return;
                    if (!result.Ok) { status.Text = result.Message; return; }
                    password.Password = "";
                    await ListMembersAsync(result.Message);
                }
                finally { busy = false; submit.IsEnabled = panel.IsHitTestVisible = true; }
            };
            panel.Children.Add(locked);
            panel.Children.Add(free);
            panel.Children.Add(status);
            var actions = new Grid { ColumnSpacing = 10 };
            actions.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            actions.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            var cancel = ActionButton("取消", back);
            Grid.SetColumn(cancel, 0);
            Grid.SetColumn(submit, 1);
            actions.Children.Add(cancel);
            actions.Children.Add(submit);
            panel.Children.Add(actions);
        }

        async Task ListMembersAsync(string message = "")
        {
            editing = false;
            dialog.Title = "成员播放权限";
            panel.Children.Clear();
            status.Text = "正在读取成员…";
            panel.Children.Add(status);
            try
            {
                var members = await client.GetPlaybackMembersAsync();
                if (!Available()) return;
                status.Text = message;
                foreach (var person in members)
                {
                    var policy = person.Policy == "local_only" ? "仅纯听模式" : "允许自由切换";
                    var row = ActionButton($"{person.Name}{(person.Disabled ? " · 已停用" : "")}　{policy}", () => Edit(person));
                    row.IsEnabled = !person.Admin;
                    panel.Children.Add(row);
                }
                panel.Children.Add(ActionButton("添加成员", () => Edit(null)));
            }
            catch (InvalidDataException error)
            {
                status.Text = error.Message;
                panel.Children.Add(ActionButton("重试", () => _ = ListMembersAsync()));
            }
        }

        dialog.Closing += (_, args) =>
        {
            if (!Available()) return;
            args.Cancel = busy || editing;
            if (!busy && editing) back();
        };
        await ListMembersAsync();
        if (Available()) await dialog.ShowAsync();
        if (returnToMode && Available()) await ShowExperienceChoicesAsync();
    }
}
