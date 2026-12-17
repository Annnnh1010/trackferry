using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using TrackFerry.CoreBridge.Audio;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Design;
using TrackFerry.Desktop.Services;
using TrackFerry.Desktop.ViewModels;
using Windows.Graphics.Imaging;
using Windows.System;
using Windows.Storage.Pickers;
using Windows.Storage.Streams;
using WinRT.Interop;

namespace TrackFerry.Desktop.Pages;

public sealed partial class SettingsPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private readonly SettingsViewModel _vm = new();
    private readonly List<LibrarySourceItem> _orderedLibSources = new();
    private readonly List<AcquirePlaceItem> _acquirePlaces = new();
    private readonly List<LogEntryItem> _logEntries = new();
    private readonly HashSet<string> _knownLogTopics = new(StringComparer.OrdinalIgnoreCase);
    private ServerSettingsSnapshot? _lastSnap;
    private string? _editingWebhookId;
    private bool _editingWebhookEnabled = true;
    private Dictionary<string, string> _editingWebhookTemplates = new(StringComparer.Ordinal);
    private string? _editingSubsonicId;
    private CancellationTokenSource? _logStreamCts;
    private CancellationTokenSource? _updatePollCts;
    private bool _isInitializing = true;
    private bool _moreLibrariesOpen;

    public SettingsPage()
    {
        InitializeComponent();
        ArrangeLibraries(_services.LastLibraryKinds);
        LoadBrandIcons();
        BindInitialState();
        if (_services.IsLocalPlayer)
        {
            NavDeviceBtn.Text = "我的账号";
            PasswordTitle.Text = "修改密码";
            QualitySummarySays.Text = "播放音质和本机声卡";
            VersionSummaryText.Text = "渡歌入耳";
            CastFormatCombo.Visibility = OnlineQualityCombo.Visibility = FfmpegWarnText.Visibility = Visibility.Collapsed;
            if (SecDevice.Children.FirstOrDefault() is TextBlock label) label.Text = "我的账号";
            var keep = false;
            foreach (var child in SecDevice.Children.Skip(1))
            {
                if (child == DeviceNameSection) keep = true;
                if (!keep && child != PasswordSection) child.Visibility = Visibility.Collapsed;
                if (child == LocalCacheSection) keep = false;
            }
        }
        Loaded += async (_, _) =>
        {
            _services.ThemeManager.ThemeChanged -= OnExternalThemeChanged;
            _services.ThemeManager.ThemeChanged += OnExternalThemeChanged;
            _services.ThemeManager.BackdropChanged -= OnExternalBackdropChanged;
            _services.ThemeManager.BackdropChanged += OnExternalBackdropChanged;
            _services.EqualizerChanged -= OnExternalEqChanged;
            _services.EqualizerChanged += OnExternalEqChanged;
            _services.MediaAudioEngine.DevicesRefreshed -= OnAudioDevicesRefreshed;
            _services.MediaAudioEngine.DevicesRefreshed += OnAudioDevicesRefreshed;
            _services.NativeUpdates.Changed += OnNativeUpdateStatusChanged;
            SyncEqControlsFromShared();
            RenderNativeUpdateVersion();
            await RefreshServerAdminAsync();
            RenderNativeUpdateVersion();
        };
        Unloaded += (_, _) =>
        {
            _services.ThemeManager.ThemeChanged -= OnExternalThemeChanged;
            _services.ThemeManager.BackdropChanged -= OnExternalBackdropChanged;
            _services.EqualizerChanged -= OnExternalEqChanged;
            _services.MediaAudioEngine.DevicesRefreshed -= OnAudioDevicesRefreshed;
            _services.NativeUpdates.Changed -= OnNativeUpdateStatusChanged;
            StopLogStream();
            StopUpdatePoll();
        };
    }

    private void OnAudioDevicesRefreshed(object? sender, EventArgs e)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            var prev = _isInitializing;
            _isInitializing = true;
            try
            {
                _vm.RefreshAudioDevices();
                AudioDeviceCombo.SelectedItem = _vm.SelectedDevice;
            }
            finally
            {
                _isInitializing = prev;
            }
        });
    }

    private void OnExternalEqChanged(object? sender, EventArgs e)
        => DispatcherQueue.TryEnqueue(SyncEqControlsFromShared);

    private void SyncEqControlsFromShared()
    {
        var eq = _services.Eq;
        EqSummaryText.Text = !eq.Enabled ? "已关闭"
            : EqPresets.FindById(eq.PresetId)?.Name ?? "自定义";
    }

    private void OnExternalThemeChanged(object? sender, ThemePreset preset)
        => DispatcherQueue.TryEnqueue(SyncThemeControlsFromManager);

    private void OnExternalBackdropChanged(object? sender, WindowBackdropPreference backdrop)
        => DispatcherQueue.TryEnqueue(SyncThemeControlsFromManager);

    private void LoadBrandIcons()
    {
        FeiniuGroupIcon.Source = BrandAssets.SourceIcon("feiniu");
        NavidromeIcon.Source = BrandAssets.SourceIcon("navidrome");
        JellyfinIcon.Source = BrandAssets.SourceIcon("jellyfin");
        EmbyIcon.Source = BrandAssets.SourceIcon("emby");
        XiaoaiGroupIcon.Source = BrandAssets.SourceIcon("xiaoai");
        NeteaseGroupIcon.Source = BrandAssets.SourceIcon("netease");
        SubsonicGroupIcon.Source = BrandAssets.SourceIcon("subsonic");
        FeishuGroupIcon.Source = BrandAssets.SourceIcon("feishu");
        AboutFishImage.Source = BrandAssets.AppTile();
        CrewArtImage.Source = BrandAssets.Laozu() ?? BrandAssets.CrewArt();
        QrQqImage.Source = BrandAssets.QrQQ();
        QrWxImage.Source = BrandAssets.QrWX();
    }

    private void BindInitialState()
    {
        _isInitializing = true;
        try
        {
            SyncThemeControlsFromManager();
            WaterStageSwitch.IsOn = _services.WaterStageEnabled;
            CloseActionCombo.SelectedIndex = _services.CloseAction switch { "tray" => 1, "exit" => 2, _ => 0 };
            GlobalHotkeysCombo.SelectedIndex = _services.GlobalHotkeysEnabled ? 0 : 1;
            RenderShortcutTable();

            AudioDeviceCombo.ItemsSource = _vm.AudioDevices;
            AudioDeviceCombo.SelectedItem = _vm.SelectedDevice;

            WasapiExclusiveSwitch.IsOn = _vm.IsExclusiveMode;
            AutoSampleRateSwitch.IsOn = _vm.AutoSampleRateSwitch;
            ReplayGainCombo.SelectedIndex = _vm.ReplayGainMode switch
            {
                ReplayGainMode.Track => 1,
                ReplayGainMode.Album => 2,
                _ => 0
            };
            CrossfadeSlider.Value = _vm.CrossfadeMs;
            CrossfadeLabel.Text = _vm.CrossfadeMs <= 0 ? "切歌淡化：关闭" : $"切歌淡化：{_vm.CrossfadeMs} ms";

            SyncEqControlsFromShared();

            if (_services.DesktopLyricsWindow is { } lyr)
            {
                DesktopLyricsFontSlider.Value = lyr.FontSize;
                DesktopLyricsFontSlider.Header = $"字号：{lyr.FontSize:0} pt";
                LyricsSummaryText.Text = lyr.IsVisible ? "已开启" : "未开启";
            }
        }
        finally
        {
            _isInitializing = false;
        }
    }

    private void SyncThemeControlsFromManager()
    {
        var prev = _isInitializing;
        _isInitializing = true;
        try
        {
            var tm = _services.ThemeManager;
            SelectComboByTag(ThemeModeCombo, tm.Mode switch
            {
                ThemeModePreference.Light => "light",
                ThemeModePreference.Dark => "dark",
                _ => "system"
            });
            SelectComboByTag(LightThemeCombo, tm.LightPreset == ThemePreset.Paper ? "paper" : "mist");
            SelectComboByTag(DarkThemeCombo, tm.DarkPreset == ThemePreset.Obsidian ? "obsidian" : "night");
            SelectComboByTag(WindowBackdropCombo, tm.Backdrop switch
            {
                WindowBackdropPreference.Mica => "mica",
                WindowBackdropPreference.Solid => "solid",
                _ => "acrylic"
            });
            var modeLabel = tm.Mode switch { ThemeModePreference.Light => "浅色", ThemeModePreference.Dark => "深色", _ => "跟随系统" };
            ThemeSummaryText.Text = $"{modeLabel} · {DesignTokens.ForPreset(tm.CurrentPreset).Label}";
        }
        finally
        {
            _isInitializing = prev;
        }
    }

    private Border? _multiUserAccountCard;

    internal void RefreshModeChoice()
    {
        ModeSection.Visibility = _services.CurrentMe.CanChangeMode ? Visibility.Visible : Visibility.Collapsed;
        if (ModeSection.Visibility != Visibility.Visible) return;
        var mode = AccountAction("使用模式", _services.IsLocalPlayer ? "纯听模式" : "全功能模式", _services.ThemeManager.CurrentPalette);
        mode.MinHeight = 42;
        mode.Padding = new Thickness(12, 6, 12, 6);
        mode.Click += async (_, _) => { if (_services.MainWindow is { } window) await window.OpenExperienceDialogAsync(); };
        ModeSection.Child = mode;
    }

    private async Task RefreshMultiUserCardAsync()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        var user = _services.CurrentMe.User;
        var client = _services.ApiClient;
        var canManageFamily = _services.CanSettings && user.IsAdmin && !_services.IsSandboxMode;
        var devicesTask = _services.ApiClient.GetMyDevicesAsync();
        var usersTask = canManageFamily ? _services.ApiClient.GetUsersAsync() : null;
        var devices = await devicesTask;
        var users = usersTask is null ? Array.Empty<UserAccountSummary>() : await usersTask;
        if (!ReferenceEquals(client, _services.ApiClient) || !IsLoaded) return;

        var root = new StackPanel();

        // 头部：首字母头像 + 名字 + 身份
        var role = user.IsAdmin ? "管理员" : user.Role == "member" ? "家庭成员" : "身份待确认";
        var display = string.IsNullOrWhiteSpace(user.Name) || user.Name == role ? user.Username : user.Name;
        if (string.IsNullOrWhiteSpace(display)) display = role;
        var heading = new Grid { ColumnSpacing = 14, Padding = new Thickness(18, 16, 18, 14) };
        heading.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        heading.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        heading.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        heading.Children.Add(new Border
        {
            Width = 42,
            Height = 42,
            CornerRadius = new CornerRadius(21),
            Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(palette.IsDark ? (byte)46 : (byte)30, palette.Stone.R, palette.Stone.G, palette.Stone.B)),
            VerticalAlignment = VerticalAlignment.Center,
            Child = new TextBlock
            {
                Text = display[..1].ToUpperInvariant(),
                FontSize = 17,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                Foreground = new SolidColorBrush(palette.StoneHi),
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center
            }
        });
        var identity = new StackPanel { Spacing = 2, VerticalAlignment = VerticalAlignment.Center };
        identity.Children.Add(new TextBlock
        {
            Text = display,
            FontSize = 15,
            FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
            Foreground = new SolidColorBrush(palette.Ink),
            TextTrimming = TextTrimming.CharacterEllipsis
        });
        identity.Children.Add(new TextBlock
        {
            Text = display == user.Username || string.IsNullOrWhiteSpace(user.Username) ? "当前登录的账号" : $"账号 {user.Username}",
            FontSize = 11.5,
            Foreground = new SolidColorBrush(palette.Ink3),
            TextTrimming = TextTrimming.CharacterEllipsis
        });
        Grid.SetColumn(identity, 1);
        heading.Children.Add(identity);
        var badge = new Border
        {
            Padding = new Thickness(9, 3, 9, 4),
            CornerRadius = new CornerRadius(6),
            VerticalAlignment = VerticalAlignment.Center,
            Background = Segmented.WellBrush(palette),
            Child = new TextBlock
            {
                Text = role,
                FontSize = 11.5,
                Foreground = new SolidColorBrush(user.IsAdmin ? palette.StoneHi : palette.Ink2)
            }
        };
        Grid.SetColumn(badge, 2);
        heading.Children.Add(badge);
        root.Children.Add(heading);

        var rows = new StackPanel { Padding = new Thickness(6, 0, 6, 6) };
        var manageDevices = AccountAction(Controls.IconKind.Monitor, "登录设备", "看看账号在哪些设备上登录，不用的可以移除", $"{devices.Count} 台", palette);
        manageDevices.Click += async (_, _) => await ShowAccountDevicesAsync();
        rows.Children.Add(AccountDivider(palette));
        rows.Children.Add(manageDevices);
        if (_services.IsLocalPlayer)
            DeviceNameBox.Text = devices.FirstOrDefault(entry => entry.Current)?.Name ?? "";

        if (canManageFamily)
        {
            var manageFamily = AccountAction(Controls.IconKind.House, "家庭成员", "添加成员，分配能管的歌单和闹钟音箱", $"{users.Count} 人", palette);
            manageFamily.Click += async (_, _) => await ShowFamilyMembersAsync(
                await _services.ApiClient.GetUsersAsync());
            rows.Children.Add(AccountDivider(palette));
            rows.Children.Add(manageFamily);
            if (_services.CurrentMe.CanChangeMode)
            {
                var permissions = AccountAction(Controls.IconKind.Settings, "成员播放权限", "为每位成员选择可用的播放模式", "", palette);
                permissions.Click += async (_, _) =>
                {
                    if (_services.MainWindow is not { } window) return;
                    await window.OpenExperienceDialogAsync(members: true);
                    if (IsLoaded) await RefreshMultiUserCardAsync();
                };
                rows.Children.Add(AccountDivider(palette));
                rows.Children.Add(permissions);
            }
        }
        root.Children.Add(rows);

        if (_multiUserAccountCard is null)
        {
            _multiUserAccountCard = new Border
            {
                CornerRadius = new CornerRadius(14),
                BorderThickness = new Thickness(1),
                Child = root
            };
            SecDevice.Children.Insert(Math.Min(1, SecDevice.Children.Count), _multiUserAccountCard);
        }
        else
        {
            _multiUserAccountCard.Child = root;
        }
        _multiUserAccountCard.Background = (Brush)Application.Current.Resources["TfElevatedBrush"];
        _multiUserAccountCard.BorderBrush = new SolidColorBrush(palette.Line);
    }

    private static Border AccountDivider(UIElement child, TrackFerryPalette palette) => new()
    {
        BorderBrush = new SolidColorBrush(palette.Line),
        BorderThickness = new Thickness(0, 1, 0, 0),
        Child = child
    };

    /// <summary>弹窗列表里的一行（成员、设备）：标题 + 右侧说明 + 箭头。</summary>
    private static Button AccountAction(string title, string count, TrackFerryPalette palette)
    {
        var content = new Grid { ColumnSpacing = 10 };
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        content.Children.Add(new TextBlock { Text = title, VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis });
        var countText = new TextBlock { Text = count, FontSize = 12, Foreground = new SolidColorBrush(palette.Ink2), VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(countText, 1);
        content.Children.Add(countText);
        var chevron = new Controls.MorphIcon { Kind = Controls.IconKind.Right, Size = 10, Foreground = new SolidColorBrush(palette.Ink3), VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(chevron, 2);
        content.Children.Add(chevron);
        var button = new Button
        {
            Content = content,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            Background = new SolidColorBrush(Colors.Transparent),
            Foreground = new SolidColorBrush(palette.Ink),
            BorderThickness = new Thickness(0),
            Padding = new Thickness(4, 10, 4, 10),
            CornerRadius = new CornerRadius(8)
        };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(button, $"{title}，{count}");
        return button;
    }

    /// <summary>行间分隔线：从文字起点开始，和图标列错开。</summary>
    private static Border AccountDivider(TrackFerryPalette palette) => new()
    {
        Height = 1,
        Margin = new Thickness(50, 0, 12, 0),
        Background = new SolidColorBrush(palette.Line)
    };

    private static Button AccountAction(Controls.IconKind icon, string title, string hint, string count, TrackFerryPalette palette)
    {
        var content = new Grid { ColumnSpacing = 14 };
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(30) });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        content.Children.Add(new Controls.MorphIcon
        {
            Kind = icon,
            Size = 15,
            Foreground = new SolidColorBrush(palette.StoneHi),
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center
        });
        var text = new StackPanel { Spacing = 1, VerticalAlignment = VerticalAlignment.Center };
        text.Children.Add(new TextBlock { Text = title, FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) });
        text.Children.Add(new TextBlock { Text = hint, FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink3), TextTrimming = TextTrimming.CharacterEllipsis });
        Grid.SetColumn(text, 1);
        content.Children.Add(text);
        var countText = new TextBlock { Text = count, FontSize = 12.5, Foreground = new SolidColorBrush(palette.Ink2), VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(countText, 2);
        content.Children.Add(countText);
        var chevron = new Controls.MorphIcon { Kind = Controls.IconKind.Right, Size = 10, Foreground = new SolidColorBrush(palette.Ink3), VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(chevron, 3);
        content.Children.Add(chevron);
        var button = new Button
        {
            Content = content,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            Background = new SolidColorBrush(Colors.Transparent),
            Foreground = new SolidColorBrush(palette.Ink),
            BorderThickness = new Thickness(0),
            Padding = new Thickness(6, 11, 12, 11),
            CornerRadius = new CornerRadius(10)
        };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(button, $"{title}，{count}");
        return button;
    }

    private async Task ShowAccountDevicesAsync()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        var root = new StackPanel { Spacing = 8 };
        var status = new TextBlock { Foreground = new SolidColorBrush(palette.Ink2), TextWrapping = TextWrapping.Wrap };
        var rows = new StackPanel();
        root.Children.Add(status);
        root.Children.Add(new ScrollViewer { Content = rows, MaxHeight = 360, VerticalScrollBarVisibility = ScrollBarVisibility.Auto });
        var dialog = AccountDialog("登录设备", root, palette);
        var changed = false;

        void Display(IReadOnlyList<UserDeviceEntry> devices)
        {
            status.Text = devices.Count == 0 ? "暂无登录设备" : $"{devices.Count} 台设备已登录。移除设备后，该设备需要重新登录。";
            rows.Children.Clear();
            foreach (var device in devices.OrderByDescending(device => device.Current))
            {
                var row = new Grid { Padding = new Thickness(0, 8, 0, 8), ColumnSpacing = 12 };
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                var description = new StackPanel { Spacing = 3, VerticalAlignment = VerticalAlignment.Center };
                description.Children.Add(new TextBlock
                {
                    Text = device.Name, TextTrimming = TextTrimming.CharacterEllipsis,
                    FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink)
                });
                var platform = device.Kind == "web" ? "网页" : device.Platform;
                description.Children.Add(new TextBlock
                {
                    Text = device.Current ? $"当前设备 · {platform}" : platform,
                    TextTrimming = TextTrimming.CharacterEllipsis,
                    FontSize = 12, Foreground = new SolidColorBrush(palette.Ink2)
                });
                row.Children.Add(description);
                var remove = new Button
                {
                    Content = device.Current ? "退出登录" : "移除",
                    Background = new SolidColorBrush(Colors.Transparent),
                    BorderThickness = new Thickness(0),
                    Foreground = new SolidColorBrush(palette.Stone),
                    VerticalAlignment = VerticalAlignment.Center
                };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(remove, $"{remove.Content}：{device.Name}");
                remove.Click += async (_, _) =>
                {
                    remove.IsEnabled = false;
                    var result = await _services.ApiClient.KickMyDeviceAsync(device.Kind, device.Id);
                    if (!result.Ok)
                    {
                        status.Text = result.Message;
                        remove.IsEnabled = true;
                        return;
                    }
                    changed = true;
                    if (device.Current)
                    {
                        changed = false;
                        dialog.Hide();
                        _services.HandleTokenRevoked("已退出这台设备。");
                        return;
                    }
                    Display(await _services.ApiClient.GetMyDevicesAsync());
                };
                Grid.SetColumn(remove, 1);
                row.Children.Add(remove);
                rows.Children.Add(AccountDivider(row, palette));
            }
        }

        Display(await _services.ApiClient.GetMyDevicesAsync());
        await dialog.ShowAsync();
        if (changed && IsLoaded) await RefreshMultiUserCardAsync();
    }

    private ContentDialog AccountDialog(string title, FrameworkElement content, TrackFerryPalette palette)
    {
        var foreground = new SolidColorBrush(palette.Ink);
        var divider = new SolidColorBrush(palette.Line);
        var dialog = new ContentDialog
        {
            Title = title,
            Content = content,
            CloseButtonText = "完成",
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = XamlRoot,
            RequestedTheme = palette.IsDark ? ElementTheme.Dark : ElementTheme.Light,
            Foreground = foreground,
            BorderBrush = divider
        };
        dialog.Resources["ContentDialogSeparatorBorderBrush"] = divider;
        dialog.Resources["ContentDialogMinWidth"] = Math.Min(500d, Math.Max(0d, XamlRoot.Size.Width - 48d));
        return dialog;
    }

    private async Task RefreshServerAdminAsync()
    {
        var canAdmin = _services.CanSettings;
        SecLibrary.Visibility = canAdmin ? Visibility.Visible : Visibility.Collapsed;
        SecXiaomi.Visibility = canAdmin ? Visibility.Visible : Visibility.Collapsed;
        SecFind.Visibility = canAdmin ? Visibility.Visible : Visibility.Collapsed;
        NavLibraryBtn.Visibility = NavXiaomiBtn.Visibility = NavFindBtn.Visibility = SecLibrary.Visibility;
        HighlightSection(canAdmin ? NavLibraryBtn : NavPlayBtn);
        RefreshModeChoice();
        await RefreshMultiUserCardAsync();
        if (!canAdmin)
        {
            return;
        }
        var snap = await _services.ApiClient.GetServerSettingsAsync();
        _lastSnap = snap;
        var palette = _services.ThemeManager.CurrentPalette;

        _isInitializing = true;
        try
        {
            // 1. 飞牛音乐
            FeiniuEnableSwitch.IsOn = snap.FeiniuEnabled;
            if (snap.Feiniu is { } fn)
            {
                FeiniuUrlBox.Text = fn.BaseUrl;
                FeiniuUserBox.Text = fn.User;
                FeiniuStateText.Text = fn.Linked ? (fn.Expired ? "登录已过期" : (snap.FeiniuEnabled ? "已连接" : "已暂停")) : "未连接";
                FeiniuSaysText.Text = fn.Linked
                    ? $"{fn.ServerName} {fn.Version} · 用户 {fn.User}".Trim()
                    : "连接飞牛 NAS 音乐库，自动扫描曲目、收藏和歌单";
                FeiniuUnlinkBtn.Visibility = fn.Linked ? Visibility.Visible : Visibility.Collapsed;
            }
            SelectComboByTag(FeiniuScanEveryCombo, snap.EveryMinutes.ToString());
            SelectComboByTag(FolderScanCombo, snap.EveryMinutes.ToString());

            // 2. Navidrome / Jellyfin / Emby
            if (snap.MediaServers is not null)
            {
                foreach (var ms in snap.MediaServers)
                {
                    var state = ms.Linked ? (ms.Enabled ? "已连接" : "已停用") : "未连接";
                    switch (ms.Kind.ToLowerInvariant())
                    {
                        case "navidrome":
                            NavidromeStateText.Text = state;
                            NavidromeEnableSwitch.IsOn = ms.Enabled;
                            NavidromeUrlBox.Text = ms.Url;
                            NavidromeUserBox.Text = ms.User;
                            NavidromeUnlinkBtn.Visibility = ms.Linked ? Visibility.Visible : Visibility.Collapsed;
                            break;
                        case "jellyfin":
                            JellyfinStateText.Text = state;
                            JellyfinEnableSwitch.IsOn = ms.Enabled;
                            JellyfinUrlBox.Text = ms.Url;
                            JellyfinUserBox.Text = ms.User;
                            SelectComboByTag(JellyfinAuthModeCombo, ms.UsesKey ? "key" : "password");
                            ApplyJellyfinAuthModeUi();
                            JellyfinUnlinkBtn.Visibility = ms.Linked ? Visibility.Visible : Visibility.Collapsed;
                            break;
                        case "emby":
                            EmbyStateText.Text = state;
                            EmbyEnableSwitch.IsOn = ms.Enabled;
                            EmbyUrlBox.Text = ms.Url;
                            EmbyUserBox.Text = ms.User;
                            SelectComboByTag(EmbyAuthModeCombo, ms.UsesKey ? "key" : "password");
                            ApplyEmbyAuthModeUi();
                            EmbyUnlinkBtn.Visibility = ms.Linked ? Visibility.Visible : Visibility.Collapsed;
                            break;
                    }
                }
            }

            // 0. 管理员会话检查（纯 6 位码配对或重启后若无管理员 Cookie，显示补登入口）
            if (!_services.IsSandboxMode)
            {
                var session = await _services.ApiClient.GetSessionAsync();
                AdminReloginBtn.Visibility = session.Authenticated ? Visibility.Collapsed : Visibility.Visible;
            }
            else
            {
                AdminReloginBtn.Visibility = Visibility.Collapsed;
            }

            // 3. 音乐文件夹（修复 5.7 反向逻辑 Bug + 跳过明细 + 仅 folder_empty && empty_since 时显示「清空文件夹记录」）
            FolderEnableSwitch.IsOn = snap.FolderEnabled;
            FolderEnableSwitch.IsEnabled = snap.FolderAllowed;
            FolderStateText.Text = !snap.FolderAllowed ? "不可用" : (snap.FolderEnabled ? (snap.FolderEmpty ? "目录是空的" : "已开启") : "已关闭");
            ForgetFolderBtn.Visibility = (snap.FolderEnabled && snap.FolderEmpty && !string.IsNullOrWhiteSpace(snap.FolderEmptySince))
                ? Visibility.Visible
                : Visibility.Collapsed;
            var folderNotes = new List<string>();
            if (!snap.FolderAllowed)
            {
                folderNotes.Add(snap.FolderWhy switch
                {
                    "packaged" => "当前为应用包部署方式，无法扫描本地挂载目录。",
                    "not_docker" => "非 Docker 环境未启用音乐文件夹扫描，请使用曲库服务器或挂载 /music。",
                    "missing" => "未检测到挂载的音乐目录（/music），请在容器中挂载后重试。",
                    _ => "当前环境暂不支持音乐文件夹扫描。"
                });
            }
            else if (!snap.FolderReadOnly)
            {
                folderNotes.Add($"提示：目录 {snap.FolderPath} 当前为可写挂载，建议在 Docker 中加上 :ro 只读挂载，避免曲库原文件被误改。");
            }
            if (snap.FolderEnabled && snap.FolderEmpty && !string.IsNullOrWhiteSpace(snap.FolderEmptySince))
            {
                folderNotes.Add($"警告：自 {snap.FolderEmptySince} 起目录读不到歌曲，连续 24 小时为空将自动清理，确认不再需要可点下方「清空文件夹记录」。");
            }
            if (snap.LibrarySkippedCount > 0)
            {
                folderNotes.Add($"最近扫描跳过或损坏文件：{snap.LibrarySkippedCount} 个（请检查文件权限或音频完整性）。");
            }
            FolderStatusNoteText.Text = string.Join("\n", folderNotes);
            FolderStatusNoteText.Visibility = folderNotes.Count > 0 ? Visibility.Visible : Visibility.Collapsed;

            // 4. 来源顺序（仅 2 家及以上来源时展示）
            _orderedLibSources.Clear();
            _orderedLibSources.AddRange(snap.LibrarySources);
            if (snap.LibraryReported)
            {
                var enabled = _orderedLibSources.Where(source => source.Enabled).Select(source => source.Id).ToArray();
                _services.RememberLibraryKinds(enabled);
                ArrangeLibraries(enabled);
            }
            else if (_services.LastLibraryKinds is null) ArrangeLibraries([]);
            RenderLibraryOrderList();

            // 5. 收藏和歌单（按 ListsHasServer 显隐/禁用曲库服务器选项）
            FavServerItem.IsEnabled = snap.ListsHasServer;
            CopyListsFromServerBtn.Visibility = snap.ListsHasServer ? Visibility.Visible : Visibility.Collapsed;
            SelectComboByTag(FavTargetCombo, snap.ListsHome == "server" && snap.ListsHasServer ? "server" : "local");
            ListsSummaryText.Text = snap.ListsHome == "server" && snap.ListsHasServer ? "曲库服务器" : "TrackFerry";

            // 6. 音质 & ffmpeg（修复 5.6：canCast = ffmpeg || hasLibraryServer）
            var hasLibraryServer = snap.FeiniuEnabled || (snap.MediaServers?.Any(m => m.Linked && m.Ready) ?? false);
            var canCastMp3 = snap.FfmpegAvailable || hasLibraryServer;
            SelectComboByTag(CastFormatCombo, snap.CastMp3 ? "mp3" : "orig");
            SelectComboByTag(OnlineQualityCombo, snap.OnlineQuality == "standard" ? "standard" : "high");
            CastFormatCombo.IsEnabled = canCastMp3;
            FfmpegWarnText.Visibility = canCastMp3 ? Visibility.Collapsed : Visibility.Visible;
            var savedConn = _services.LoadSavedServerConfig();
            var hasBothRoutes = savedConn is not null && !string.IsNullOrWhiteSpace(savedConn.LanUrl) && !string.IsNullOrWhiteSpace(savedConn.WanUrl);
            var onlyAwayRoute = savedConn is not null && string.IsNullOrWhiteSpace(savedConn.LanUrl) && !string.IsNullOrWhiteSpace(savedConn.WanUrl);
            static string QualityToTag(AudioQuality? q, string fallback) => q switch
            {
                AudioQuality.Original => "original",
                AudioQuality.High320 => "320",
                AudioQuality.Standard192 => "192",
                AudioQuality.Low128 => "128",
                _ => fallback
            };
            ClientLanQualityCombo.Header = hasBothRoutes ? "在家" : "音质";
            ClientLanQualityCombo.Visibility = onlyAwayRoute ? Visibility.Collapsed : Visibility.Visible;
            ClientWanQualityCombo.Header = hasBothRoutes ? "在外" : "音质";
            ClientWanQualityCombo.Visibility = hasBothRoutes || onlyAwayRoute ? Visibility.Visible : Visibility.Collapsed;
            SelectComboByTag(ClientLanQualityCombo, QualityToTag(savedConn?.LanQuality, "original"));
            SelectComboByTag(ClientWanQualityCombo, QualityToTag(savedConn?.WanQuality, "320"));
            UpdateQualitySummaryText();

            // 7. 小米账号
            XiaomiSummaryText.Text = snap.Xiaomi.Linked ? (snap.Xiaomi.RelinkRequired ? "需重新登录" : "已关联") : "未连接";
            XiaomiDetailText.Text = snap.Xiaomi.Linked
                ? $"小米 ID {snap.Xiaomi.UserId} · {snap.Xiaomi.DeviceCount} 台音箱 · 同步 {snap.Xiaomi.LastSyncTime}"
                : "点击展开扫码或账号密码登录小米账号";
            XiaomiMetaText.Text = snap.Xiaomi.Linked
                ? $"小米 ID：{snap.Xiaomi.UserId} · 关联时间：{snap.Xiaomi.LinkedAt ?? "-"} · 令牌更新：{snap.Xiaomi.TokenObtainedAt ?? "-"}"
                : "尚未关联小米账号";
            XiaomiUnlinkBtn.Visibility = snap.Xiaomi.Linked ? Visibility.Visible : Visibility.Collapsed;

            // 8. 音箱取歌地址与在外地址
            PublicBaseUrlBox.Text = snap.PublicBaseUrl;
            AddressSummaryText.Text = string.IsNullOrWhiteSpace(snap.PublicBaseUrl)
                ? "还没有设置"
                : snap.PublicUrlFrom == "config" ? $"{snap.PublicBaseUrl}（安装时的地址）" : snap.PublicBaseUrl;
            if (AwayBaseUrlBox is not null)
            {
                _ = RefreshAwayStateAsync(savedConn?.WanUrl ?? "");
            }

            // 9. 听歌识别
            if (snap.Listening is { } ls)
            {
                ListeningMasterSwitch.IsOn = ls.Listen;
                SelectComboByTag(PollIntervalCombo, ls.IntervalMs.ToString());
                IdleSlowSwitch.IsOn = ls.Idle;
                SelectComboByTag(QuietMinCombo, ls.QuietMin.ToString());
                SelectComboByTag(IdleIntervalCombo, ls.IdleMs.ToString());
                RateLimitTogetherSwitch.IsOn = ls.Together;
                SleepWindowSwitch.IsOn = ls.Sleep;
                SleepFromBox.Text = string.IsNullOrWhiteSpace(ls.SleepFrom) ? "00:00" : ls.SleepFrom;
                SleepToBox.Text = string.IsNullOrWhiteSpace(ls.SleepTo) ? "07:00" : ls.SleepTo;
                if (!string.IsNullOrWhiteSpace(ls.ClockZone))
                {
                    var localOffset = (int)TimeZoneInfo.Local.GetUtcOffset(DateTime.Now).TotalMinutes;
                    var diffMin = (ls.ClockOffsetMin ?? localOffset) - localOffset;
                    NasClockText.Visibility = Visibility.Visible;
                    NasClockText.Text = diffMin == 0
                        ? $"NAS 时区：{ls.ClockZone}（与本机一致）"
                        : $"注意：NAS 时区为 {ls.ClockZone}，与本机相差 {diffMin / 60.0:+0.#;-0.#} 小时，睡眠时段按 NAS 时间执行。";
                }
                else
                {
                    NasClockText.Visibility = Visibility.Collapsed;
                }
                ListeningSummaryText.Text = ls.Listen ? $"开 · {ls.IntervalMs / 1000.0:0.#}s" : "关";
                ApplyListeningVisibility();
            }

            // 10. 连续播放
            if (snap.Playing is { } pl)
            {
                SelectComboByTag(AfterSingleTrackCombo, pl.Single ? "single" : "continue");
                SelectComboByTag(RandomPoolCombo, pl.Pool == "favorites" ? "favorites" : "library");
                SelectComboByTag(AutoContinueDurationCombo, pl.Hours.ToString());
                ContinuousPlaySummaryText.Text = pl.Single ? "播完停止" : "继续随机放音乐";
                RandomPoolRow.Visibility = pl.Single ? Visibility.Collapsed : Visibility.Visible;
            }

            // 11. 在线音源 & 网易云 & 补全元数据 & 留一份
            var enabledOnline = snap.OnlineSources.Count(s => s.Enabled);
            OnlineSummaryText.Text = $"已开启 {enabledOnline} 家";
            OnlineSourcesStack.Children.Clear();
            foreach (var src in snap.OnlineSources)
            {
                OnlineSourcesStack.Children.Add(BuildIconSettingRow(
                    src.Id,
                    src.Name,
                    src.StatusText,
                    src.Enabled,
                    async isOn =>
                    {
                        var res = await _services.ApiClient.ToggleOnlineSourceAsync(src.Id, isOn);
                        NotifyFeedback(res.Message);
                    },
                    palette));
            }
            NeteaseAccountText.Text = snap.NeteaseLinked
                ? $"网易云已登录：{snap.NeteaseName ?? "账号"}{(snap.NeteaseVip ? "（黑胶 VIP）" : "")}"
                : "网易云：未登录";
            NeteaseLogoutBtn.Visibility = snap.NeteaseLinked ? Visibility.Visible : Visibility.Collapsed;
            FillMetaSwitch.IsOn = snap.FillMetaOn;
            KeepOnlineSongSwitch.IsOn = snap.AutoCacheOnline;
            AutoCacheOnlineSwitch.IsOn = snap.AutoCacheOnline;

            // 12. Subsonic 服务器列表
            RenderSubsonicList(snap.SubsonicServers ?? Array.Empty<SubsonicServerItem>(), palette);

            // 13. 转存（全部 11 项）
            if (snap.Acquire is { } acq)
            {
                AcquireSummaryText.Text = acq.Ready ? "可用" : "未就绪";
                AcquireDirStatusText.Text = !string.IsNullOrWhiteSpace(acq.Error)
                    ? $"提示：{acq.Error}"
                    : $"当前目录：{acq.EffectiveDir} · 已转存 {acq.DownloadedFiles} 首（{FormatBytes(acq.DownloadedBytes)}）";
                _acquirePlaces.Clear();
                _acquirePlaces.AddRange(acq.Places);
                AcquirePlaceCombo.Items.Clear();
                foreach (var p in _acquirePlaces)
                {
                    var free = p.FreeBytes.HasValue ? $" · 余 {FormatBytes(p.FreeBytes.Value)}" : "";
                    AcquirePlaceCombo.Items.Add(new ComboBoxItem { Content = $"{p.Label}{free}", Tag = p.Id });
                }
                SelectComboByTag(AcquirePlaceCombo, string.IsNullOrEmpty(acq.Settings.Place) ? acq.CurrentPlace : acq.Settings.Place);
                AcquireDirBox.Text = acq.Settings.Subdir;
                SelectComboByTag(AcquireLayoutCombo, acq.Settings.Layout);
                SelectComboByTag(AcquireQualityCombo, acq.Settings.PreferQuality);
                SelectComboByTag(AcquireDupCombo, acq.Settings.DuplicatePolicy);
                AcquireAutoFavSwitch.IsChecked = acq.Settings.AutoFavorite;
                AutoAcquirePlaylistSwitch.IsChecked = acq.Settings.AutoPlaylist;
                AcquireAutoScanSwitch.IsChecked = acq.Settings.AutoScan;
                AcquireEmbedTagsCheck.IsChecked = acq.Settings.EmbedTags;
                AcquireEmbedCoverCheck.IsChecked = acq.Settings.EmbedCover;
                AcquireSaveAlbumCoverCheck.IsChecked = acq.Settings.SaveAlbumCover;
                AcquireEmbedLyricsCheck.IsChecked = acq.Settings.EmbedLyrics;
                AcquireLrcCheck.IsChecked = acq.Settings.Lrc;
            }

            // 14. 歌曲热评
            if (snap.Comments is { } cm)
            {
                CommentsEnableSwitch.IsOn = cm.On;
                CommentsCoverFallbackSwitch.IsOn = cm.Covers;
                CommentsCoverRow.Visibility = cm.On ? Visibility.Visible : Visibility.Collapsed;
                CommentsSettingSummaryText.Text = !cm.On ? "关" : (cm.Covers ? "开 · 含翻唱" : "开 · 仅原版");
            }

            // 15. 缓存与空间
            SelectComboByTag(CacheLimitCombo, snap.CacheLimitMb.ToString());
            var limitText = snap.CacheLimitMb < 0 ? "不限" : (snap.CacheLimitMb >= 1024 ? $"{snap.CacheLimitMb / 1024} GB" : $"{snap.CacheLimitMb} MB");
            CacheSummaryText.Text = $"{snap.CacheUsedGb:0.00} GB / {limitText}";
            if (snap.Storage is { } st)
            {
                var dataFree = st.DataFreeBytes.HasValue ? $"数据目录 {st.DataDir}（剩余 {FormatBytes(st.DataFreeBytes.Value)}）" : $"数据目录 {st.DataDir}";
                var cacheFree = st.CacheFreeBytes.HasValue ? $" · 缓存目录 {st.CacheDir}（剩余 {FormatBytes(st.CacheFreeBytes.Value)}）" : "";
                DiskFreeSummaryText.Text = dataFree + cacheFree;
                RenderStorageDiskCards(st, palette);

                StorageSongsTitle.Text = $"线上听过的歌 · {FormatBytes(st.SongsBytes)}（{st.SongsCount} 首）";
                ClearStorageSongsBtn.Visibility = st.SongsCount > 0 ? Visibility.Visible : Visibility.Collapsed;
                if (st.SongsBySource is { Count: > 0 })
                {
                    StorageSongsBySourceText.Text = "按来源拆分：" + string.Join(" · ", st.SongsBySource
                        .OrderByDescending(kv => kv.Value.Bytes)
                        .Select(kv => $"{kv.Key} {kv.Value.Songs} 首 ({FormatBytes(kv.Value.Bytes)})"));
                    StorageSongsBySourceText.Visibility = Visibility.Visible;
                }
                else
                {
                    StorageSongsBySourceText.Visibility = Visibility.Collapsed;
                }
                if (!string.IsNullOrWhiteSpace(st.SongsLastPruneSummary))
                {
                    StorageSongsPruneText.Text = $"最近留存：{st.SongsLastPruneSummary}";
                    StorageSongsPruneText.Visibility = Visibility.Visible;
                }
                else
                {
                    StorageSongsPruneText.Visibility = Visibility.Collapsed;
                }

                if (snap.Acquire is { DownloadedFiles: > 0 } acqSaved)
                {
                    StorageSavedTitle.Text = $"转存的歌 · {FormatBytes(acqSaved.DownloadedBytes)}（{acqSaved.DownloadedFiles} 首）";
                    StorageSavedRow.Visibility = Visibility.Visible;
                }
                else
                {
                    StorageSavedRow.Visibility = Visibility.Collapsed;
                }
                long mp3Bytes = 0, covBytes = 0, thmBytes = 0, dbBytes = 0;
                foreach (var pt in st.Parts)
                {
                    var label = $"{FormatBytes(pt.Bytes)}（{pt.Files} 个文件）";
                    switch (pt.Kind)
                    {
                        case "mp3":
                            StorageMp3Title.Text = $"转码的文件 · {label}";
                            ClearStorageMp3Btn.Visibility = pt.Files > 0 ? Visibility.Visible : Visibility.Collapsed;
                            mp3Bytes = pt.Bytes;
                            break;
                        case "covers":
                            StorageCoversTitle.Text = $"线上封面 · {label}";
                            ClearStorageCoversBtn.Visibility = pt.Files > 0 ? Visibility.Visible : Visibility.Collapsed;
                            covBytes = pt.Bytes;
                            break;
                        case "thumbs":
                            StorageThumbsTitle.Text = $"曲库小封面 · {label}";
                            ClearStorageThumbsBtn.Visibility = pt.Files > 0 ? Visibility.Visible : Visibility.Collapsed;
                            thmBytes = pt.Bytes;
                            break;
                        case "db":
                            StorageDbTitle.Text = $"数据库 · {FormatBytes(pt.Bytes)}";
                            dbBytes = pt.Bytes;
                            break;
                    }
                }
                RenderStorageBreakdownBar(st.SongsBytes, mp3Bytes, covBytes, thmBytes, dbBytes, palette);
                CacheMountPlaceGrid.Visibility = (st.SongsCanCache || st.TranscodeCanCache) ? Visibility.Visible : Visibility.Collapsed;
                SelectComboByTag(SongsPlaceCombo, st.SongsPlace);
                SelectComboByTag(TranscodePlaceCombo, st.TranscodePlace);
            }

            // 16. 这台设备名
            if (!string.IsNullOrWhiteSpace(snap.DeviceName))
            {
                DeviceNameBox.Text = snap.DeviceName;
            }

            // 17. Home Assistant
            HomeAssistantSwitch.IsOn = snap.HomeAssistantEnabled;
            HaTokenPanel.Visibility = snap.HomeAssistantEnabled ? Visibility.Visible : Visibility.Collapsed;
            if (!snap.HomeAssistantEnabled) HaTokenOutputText.Text = string.Empty;
            GenerateHaTokenBtn.Content = snap.HomeAssistantHasToken ? "换新令牌" : "生成令牌";
            HaSummaryText.Text = !snap.HomeAssistantEnabled
                ? "已关闭"
                : snap.HomeAssistantConnected > 0 ? $"已连接 {snap.HomeAssistantConnected} 台" : (snap.HomeAssistantHasToken ? "等待连接" : "未生成令牌");

            // 18. Webhook 列表与独立历史
            RenderWebhooks(snap.Webhooks, snap.WebhookAllResults, palette);

            // 19. 关于与更新（严格按 snap.UpdatePackaged 控制「抢先更新」显隐，按 UpdateInstallable 控制一键安装）
            UpdateProxyBox.Text = snap.UpdateProxy;
            UpdateEarlyPanel.Visibility = snap.UpdatePackaged ? Visibility.Visible : Visibility.Collapsed;
            UpdateEarlySwitch.IsOn = snap.UpdateEarly;
            InstallUpdateBtn.Visibility = (snap.UpdateInstallable && snap.HasUpdate) ? Visibility.Visible : Visibility.Collapsed;

            if (snap.HasUpdate)
            {
                UpdateNotesText.Visibility = Visibility.Visible;
                var pub = !string.IsNullOrWhiteSpace(snap.UpdatePublishedAt) ? $"（发布于 {snap.UpdatePublishedAt}）" : "";
                var notes = string.IsNullOrWhiteSpace(snap.UpdateNotes) ? "包含问题修复与体验改进。" : snap.UpdateNotes;
                UpdateNotesText.Text = $"发现新版本 {snap.LatestVersion}{pub}\n{notes}";
            }
            else if (!string.IsNullOrWhiteSpace(snap.UpdateFailedVersion))
            {
                UpdateNotesText.Visibility = Visibility.Visible;
                UpdateNotesText.Text = $"上次更新 {snap.UpdateFailedVersion} 没能启动，服务端已自动退回稳定版本。";
            }
            else
            {
                UpdateNotesText.Text = string.Empty;
                UpdateNotesText.Visibility = Visibility.Collapsed;
            }

            if (snap.HasUpdate)
            {
                UpdateUpgradeHintText.Visibility = Visibility.Visible;
                UpdateUpgradeHintText.Text = snap.UpdatePackaged
                    ? "飞牛应用包部署：可前往飞牛应用中心升级，或直接点击上方「一键安装更新」。"
                    : string.Equals(snap.UpdateImage, "ffmpeg", StringComparison.OrdinalIgnoreCase)
                        ? $"ffmpeg 镜像不支持页内更新，请在 compose.yaml 目录执行：docker compose pull && docker compose up -d（标签可改 {snap.LatestVersion}-ffmpeg）"
                        : "Docker 部署升级命令：docker compose pull && docker compose up -d（数据卷不受影响）";
            }
            else
            {
                UpdateUpgradeHintText.Visibility = Visibility.Collapsed;
            }

            if (!string.IsNullOrWhiteSpace(snap.UpdateInstallStage) || !string.IsNullOrWhiteSpace(snap.UpdateInstallError))
            {
                UpdateInstallProgressText.Visibility = Visibility.Visible;
                UpdateInstallProgressText.Text = !string.IsNullOrWhiteSpace(snap.UpdateInstallError)
                    ? $"更新安装失败：{snap.UpdateInstallError}"
                    : FormatInstallPhaseText(snap.UpdateInstallStage, snap.UpdateInstallPercent);
            }
            else if (_updatePollCts is null)
            {
                UpdateInstallProgressText.Visibility = Visibility.Collapsed;
            }

            var winVer = typeof(SettingsPage).Assembly.GetName().Version;
            var winVerText = winVer is not null ? $"v{winVer.Major}.{winVer.Minor}.{winVer.Build}" : "v1.20.0";
            VersionSummaryText.Text = $"服务端 {snap.CurrentVersion} · Windows 客户端 {winVerText}" + (snap.HasUpdate ? $"（有新版 {snap.LatestVersion}）" : " · 已是最新");
        }
        finally
        {
            _isInitializing = false;
        }

        UpdateAcquirePathPreview();
        await RenderSpeakerMp3SummaryAsync(palette);
        await RefreshAcquireTasksAsync();
    }

    private async Task RenderSpeakerMp3SummaryAsync(TrackFerryPalette palette)
    {
        var speakers = await _services.ApiClient.GetSpeakersAsync();
        SpeakerMp3SummaryStack.Children.Clear();
        // 5.6：过滤 mode != "off" 的已接入音箱，并对不支持无损型号给提示
        var inAcc = speakers.Where(s => s.InAccount && !string.Equals(s.Mode, "off", StringComparison.OrdinalIgnoreCase)).ToList();
        SpeakerMp3Section.Visibility = inAcc.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        foreach (var spk in inAcc)
        {
            var row = new Grid { Padding = new Thickness(4, 3, 4, 3), ColumnSpacing = 12 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 1 };
            info.Children.Add(new TextBlock
            {
                Text = $"{spk.Name}（{spk.Hardware}）",
                FontSize = 13,
                Foreground = new SolidColorBrush(palette.Ink)
            });
            if (!spk.CanMp3 && !spk.ServerMp3)
            {
                info.Children.Add(new TextBlock { Text = "当前服务端缺少转码条件", FontSize = 11, Foreground = new SolidColorBrush(palette.Ink3) });
            }
            else if (spk.LosslessToMp3)
            {
                info.Children.Add(new TextBlock { Text = "已开启无损转 MP3（老型号放不了 FLAC 时推荐保持开启）", FontSize = 11, Foreground = new SolidColorBrush(palette.Ink3) });
            }
            row.Children.Add(info);
            var sw = new ToggleSwitch
            {
                IsOn = spk.LosslessToMp3,
                IsEnabled = spk.CanMp3 || spk.ServerMp3,
                OnContent = "MP3",
                OffContent = "原文件",
                MinWidth = 90
            };
            sw.Toggled += async (_, _) =>
            {
                var res = await _services.ApiClient.UpdateSpeakerOptionsAsync(spk.DeviceId, spk.HushMode, sw.IsOn);
                NotifyFeedback(res.Message);
            };
            Grid.SetColumn(sw, 1);
            row.Children.Add(sw);
            SpeakerMp3SummaryStack.Children.Add(row);
        }
    }

    private void RenderStorageBreakdownBar(long songs, long mp3, long covers, long thumbs, long db, TrackFerryPalette palette)
    {
        StorageBreakdownBar.Children.Clear();
        StorageBreakdownBar.ColumnDefinitions.Clear();
        StorageBreakdownLegend.Children.Clear();

        var segments = new (string Name, long Bytes, global::Windows.UI.Color Color)[]
        {
            ("听过的歌", songs, palette.Stone),
            ("转码", mp3, global::Windows.UI.Color.FromArgb(255, 62, 138, 126)),
            ("封面", covers + thumbs, global::Windows.UI.Color.FromArgb(255, 198, 146, 72)),
            ("数据库", db, global::Windows.UI.Color.FromArgb(255, 118, 132, 174))
        };
        var total = Math.Max(1L, segments.Sum(s => s.Bytes));
        var colIdx = 0;
        foreach (var seg in segments)
        {
            if (seg.Bytes <= 0) continue;
            StorageBreakdownBar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(Math.Max(0.03, seg.Bytes / (double)total), GridUnitType.Star) });
            var bar = new Border { Background = new SolidColorBrush(seg.Color), CornerRadius = new CornerRadius(colIdx == 0 ? 4 : 0, 0, 0, colIdx == 0 ? 4 : 0) };
            Grid.SetColumn(bar, colIdx++);
            StorageBreakdownBar.Children.Add(bar);

            var leg = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 5 };
            leg.Children.Add(new Border { Width = 8, Height = 8, CornerRadius = new CornerRadius(4), Background = new SolidColorBrush(seg.Color), VerticalAlignment = VerticalAlignment.Center });
            leg.Children.Add(new TextBlock { Text = $"{seg.Name} {FormatBytes(seg.Bytes)}", FontSize = 11, Foreground = new SolidColorBrush(palette.Ink3) });
            StorageBreakdownLegend.Children.Add(leg);
        }
    }

    private void RenderStorageDiskCards(StorageOverviewModel st, TrackFerryPalette palette)
    {
        StorageDisksGrid.Children.Clear();
        StorageDisksGrid.ColumnDefinitions.Clear();

        var disks = new List<(string Name, string Dir, long? Free, long? Total)>
        {
            ("数据目录磁盘", st.DataDir, st.DataFreeBytes, st.DataDiskBytes)
        };
        if (!string.IsNullOrWhiteSpace(st.CacheDir))
        {
            disks.Add(("缓存目录磁盘", st.CacheDir!, st.CacheFreeBytes, st.CacheDiskBytes));
        }

        for (var i = 0; i < disks.Count; i++)
        {
            StorageDisksGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            var d = disks[i];
            var usedPct = (d.Total.HasValue && d.Total.Value > 0 && d.Free.HasValue)
                ? Math.Clamp((d.Total.Value - d.Free.Value) / (double)d.Total.Value, 0.0, 1.0)
                : 0.0;
            var card = new Border
            {
                CornerRadius = new CornerRadius(10),
                Background = new SolidColorBrush(palette.Bg),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1),
                Padding = new Thickness(12, 8, 12, 8)
            };
            var sp = new StackPanel { Spacing = 4 };
            var summary = d.Total.HasValue && d.Free.HasValue
                ? $"剩 {FormatBytes(d.Free.Value)} / 共 {FormatBytes(d.Total.Value)}（已用 {usedPct * 100:0}%）"
                : (d.Free.HasValue ? $"剩余 {FormatBytes(d.Free.Value)}" : "容量未知");
            sp.Children.Add(new TextBlock { Text = $"{d.Name} · {summary}", FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) });
            sp.Children.Add(new TextBlock { Text = d.Dir, FontSize = 11, FontFamily = new FontFamily("Consolas"), Foreground = new SolidColorBrush(palette.Ink3), TextTrimming = TextTrimming.CharacterEllipsis });
            if (d.Total.HasValue && d.Total.Value > 0 && d.Free.HasValue)
            {
                var barGrid = new Grid { Height = 6, CornerRadius = new CornerRadius(3), Background = new SolidColorBrush(palette.Elevated) };
                barGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(Math.Max(0.02, usedPct), GridUnitType.Star) });
                barGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(Math.Max(0.02, 1.0 - usedPct), GridUnitType.Star) });
                var fill = new Border { Background = new SolidColorBrush(usedPct > 0.9 ? palette.Bad : palette.Stone), CornerRadius = new CornerRadius(3) };
                Grid.SetColumn(fill, 0);
                barGrid.Children.Add(fill);
                sp.Children.Add(barGrid);
            }
            card.Child = sp;
            Grid.SetColumn(card, i);
            StorageDisksGrid.Children.Add(card);
        }
    }

    private void RenderSubsonicList(IReadOnlyList<SubsonicServerItem> items, TrackFerryPalette palette)
    {
        SubsonicSummaryText.Text = items.Count > 0 ? $"已添加 {items.Count} 台" : "未添加";
        SubsonicListStack.Children.Clear();
        var mediaServers = _lastSnap?.MediaServers ?? Array.Empty<MediaServerStatus>();
        foreach (var item in items)
        {
            var cur = item;
            var box = new Border
            {
                CornerRadius = new CornerRadius(10),
                Background = new SolidColorBrush(palette.Bg),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1),
                Padding = new Thickness(12, 8, 12, 8)
            };
            var stack = new StackPanel { Spacing = 6 };
            var head = new Grid { ColumnSpacing = 10 };
            head.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            head.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            head.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var badgeImg = new Image
            {
                Source = !string.IsNullOrWhiteSpace(cur.BadgeDataUrl)
                    ? AuthenticatedImageLoader.CreateDeferredBitmap(cur.BadgeDataUrl)
                    : BrandAssets.ServerLogo(cur.Type),
                Stretch = !string.IsNullOrWhiteSpace(cur.BadgeDataUrl) ? Stretch.UniformToFill : Stretch.Uniform
            };
            var badgeBorder = new Border
            {
                Width = 28,
                Height = 28,
                CornerRadius = new CornerRadius(7),
                Background = new SolidColorBrush(palette.Elevated),
                Child = badgeImg,
                VerticalAlignment = VerticalAlignment.Center
            };
            head.Children.Add(badgeBorder);

            var title = new StackPanel { Spacing = 1 };
            var songText = cur.SongCount > 0 ? $" · {cur.SongCount} 首" : "";
            title.Children.Add(new TextBlock { Text = $"{cur.Name}（{cur.Type}）{songText}", FontSize = 13.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) });
            title.Children.Add(new TextBlock { Text = $"{cur.Url} · 用户 {cur.User} · {cur.StatusText}", FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink3) });

            // twin 告警：同一台服务器既接在曲库媒体服务器又加在 Subsonic，提醒避免重复搜索
            var isTwin = mediaServers.Any(m =>
                m.Linked &&
                string.Equals(NormalizeRootUrl(m.Url), NormalizeRootUrl(cur.Url), StringComparison.OrdinalIgnoreCase) &&
                string.Equals(m.User ?? "", cur.User ?? "", StringComparison.OrdinalIgnoreCase));
            if (isTwin)
            {
                title.Children.Add(new TextBlock
                {
                    Text = "提示：该服务器同时已作为曲库媒体服务器连接，点歌时会重复查询一遍。",
                    FontSize = 11,
                    Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 214, 152, 54)),
                    TextWrapping = TextWrapping.Wrap
                });
            }
            Grid.SetColumn(title, 1);
            head.Children.Add(title);

            var actBtns = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6, VerticalAlignment = VerticalAlignment.Center };
            var editBtn = new Button { Content = "编辑", CornerRadius = new CornerRadius(8), Padding = new Thickness(9, 4, 9, 4) };
            editBtn.Click += (_, _) => BeginEditSubsonic(cur);
            var badgeBtn = new Button { Content = string.IsNullOrWhiteSpace(cur.BadgeDataUrl) ? "自选角标" : "换/清角标", CornerRadius = new CornerRadius(8), Padding = new Thickness(9, 4, 9, 4) };
            badgeBtn.Click += async (_, _) => await PickOrClearSubsonicBadgeAsync(cur);
            var delBtn = new Button { Content = "移除", CornerRadius = new CornerRadius(8), Padding = new Thickness(9, 4, 9, 4) };
            delBtn.Click += async (_, _) =>
            {
                if (!await ConfirmAsync("移除 Subsonic 服务器", $"确定移除「{cur.Name}」吗？")) return;
                var res = await _services.ApiClient.DeleteSubsonicServerAsync(cur.Id);
                NotifyFeedback(res.Message);
                await RefreshServerAdminAsync();
            };
            actBtns.Children.Add(editBtn);
            actBtns.Children.Add(badgeBtn);
            actBtns.Children.Add(delBtn);
            Grid.SetColumn(actBtns, 2);
            head.Children.Add(actBtns);
            stack.Children.Add(head);

            var opts = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 16 };
            var keepChk = new CheckBox { Content = "听过的存到本机", IsChecked = cur.Keep };
            keepChk.Click += async (_, _) => NotifyFeedback((await _services.ApiClient.UpdateSubsonicKeepAsync(cur.Id, keep: keepChk.IsChecked == true)).Message);
            var keepMp3Chk = new CheckBox { Content = "存本机转 MP3", IsChecked = cur.KeepMp3 };
            keepMp3Chk.Click += async (_, _) => NotifyFeedback((await _services.ApiClient.UpdateSubsonicKeepAsync(cur.Id, keepMp3: keepMp3Chk.IsChecked == true)).Message);
            var castMp3Chk = new CheckBox { Content = "投屏转 MP3", IsChecked = cur.CastMp3 };
            castMp3Chk.Click += async (_, _) => NotifyFeedback((await _services.ApiClient.UpdateSubsonicKeepAsync(cur.Id, castMp3: castMp3Chk.IsChecked == true)).Message);
            opts.Children.Add(keepChk);
            opts.Children.Add(keepMp3Chk);
            opts.Children.Add(castMp3Chk);
            stack.Children.Add(opts);

            box.Child = stack;
            SubsonicListStack.Children.Add(box);
        }
    }

    private static string NormalizeRootUrl(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return "";
        var s = raw.Trim().TrimEnd('/');
        if (!s.Contains("://")) s = "http://" + s;
        if (s.EndsWith("/rest", StringComparison.OrdinalIgnoreCase)) s = s[..^5];
        return s.TrimEnd('/');
    }

    private void BeginEditSubsonic(SubsonicServerItem srv)
    {
        _editingSubsonicId = srv.Id;
        SubsonicNameBox.Text = srv.Name;
        SubsonicUrlBox.Text = srv.Url;
        SubsonicUserBox.Text = srv.User;
        SubsonicPassBox.Password = string.Empty;
        SubsonicSubmitBtn.Content = "保存修改";
        SubsonicCancelEditBtn.Visibility = Visibility.Visible;
        SubsonicProbeResultText.Visibility = Visibility.Collapsed;
    }

    private void OnCancelEditSubsonicClick(object sender, RoutedEventArgs e)
    {
        _editingSubsonicId = null;
        SubsonicNameBox.Text = string.Empty;
        SubsonicUrlBox.Text = string.Empty;
        SubsonicUserBox.Text = string.Empty;
        SubsonicPassBox.Password = string.Empty;
        SubsonicSubmitBtn.Content = "连接并添加";
        SubsonicCancelEditBtn.Visibility = Visibility.Collapsed;
        SubsonicProbeResultText.Visibility = Visibility.Collapsed;
    }

    private void OnSubsonicQuickKindClick(object sender, RoutedEventArgs e)
    {
        if (sender is not Button btn || btn.Tag is not string tag) return;
        var parts = tag.Split('|');
        if (parts.Length != 2) return;
        if (string.IsNullOrWhiteSpace(SubsonicNameBox.Text)) SubsonicNameBox.Text = parts[0];
        if (string.IsNullOrWhiteSpace(SubsonicUrlBox.Text))
        {
            var host = "192.168.1.10";
            if (Uri.TryCreate(_services.RouteManager.ActiveBaseUrl, UriKind.Absolute, out var u) && !string.IsNullOrWhiteSpace(u.Host))
            {
                host = u.Host;
            }
            SubsonicUrlBox.Text = $"http://{host}:{parts[1]}";
        }
    }

    private async void OnTrySubsonicClick(object sender, RoutedEventArgs e)
    {
        var url = SubsonicUrlBox.Text.Trim();
        if (string.IsNullOrEmpty(url)) { NotifyFeedback("请先填写 Subsonic 服务器地址。"); return; }
        SubsonicProbeResultText.Visibility = Visibility.Visible;
        SubsonicProbeResultText.Text = "正在执行 5 步探测（地址 → 连接 → 登录 → 曲库 → 搜歌）…";
        var rep = await _services.ApiClient.TrySubsonicServerAsync(
            SubsonicNameBox.Text, url, SubsonicUserBox.Text, SubsonicPassBox.Password, _editingSubsonicId);
        if (rep.Steps.Count > 0)
        {
            var lines = rep.Steps.Select(s => $"{(s.Ok ? "✓" : "✗")} {s.Step}：{s.Detail}");
            SubsonicProbeResultText.Text = string.Join(" ｜ ", lines) + (string.IsNullOrWhiteSpace(rep.Error) ? "" : $"\n错误：{rep.Error}");
        }
        else
        {
            SubsonicProbeResultText.Text = rep.Ok ? "探测通过：连接与搜歌正常。" : $"探测失败：{rep.Error}";
        }
    }

    private async Task PickOrClearSubsonicBadgeAsync(SubsonicServerItem srv)
    {
        var dlg = new ContentDialog
        {
            Title = $"自定义角标：{srv.Name}",
            Content = "可选择一张 PNG / JPG / WebP 小图（建议 ≤ 64KB）作为该服务器的专属角标，或恢复为默认角标。",
            PrimaryButtonText = "选择图片上传",
            SecondaryButtonText = "恢复默认角标",
            CloseButtonText = "取消",
            XamlRoot = XamlRoot
        };
        var choice = await dlg.ShowAsync();
        if (choice == ContentDialogResult.Secondary)
        {
            var r = await _services.ApiClient.SetSubsonicBadgeAsync(srv.Id, "");
            NotifyFeedback(r.Message);
            if (r.Ok)
            {
                SourceNames.LearnSource(string.IsNullOrWhiteSpace(srv.Source) ? srv.Id : srv.Source, srv.Name, srv.Type, "");
                await RefreshServerAdminAsync();
            }
            return;
        }
        if (choice != ContentDialogResult.Primary) return;

        var hwnd = _services.MainWindow is not null ? WindowNative.GetWindowHandle(_services.MainWindow) : IntPtr.Zero;
        if (hwnd == IntPtr.Zero) return;
        var picker = new FileOpenPicker();
        InitializeWithWindow.Initialize(picker, hwnd);
        picker.FileTypeFilter.Add(".png");
        picker.FileTypeFilter.Add(".jpg");
        picker.FileTypeFilter.Add(".jpeg");
        picker.FileTypeFilter.Add(".webp");
        var file = await picker.PickSingleFileAsync();
        if (file is null) return;
        string dataUrl;
        try
        {
            // S5：对齐 Go MaxBadge = 48 KiB，先按短边居中裁切为正方形，再缩放至 96×96 PNG 避免比例拉伸
            using var inStream = await file.OpenReadAsync();
            var decoder = await BitmapDecoder.CreateAsync(inStream);
            var origW = Math.Max(1u, decoder.OrientedPixelWidth);
            var origH = Math.Max(1u, decoder.OrientedPixelHeight);
            uint scaledW, scaledH;
            if (origW >= origH)
            {
                scaledH = 96;
                scaledW = Math.Max(96u, (uint)Math.Round(96.0 * origW / origH));
            }
            else
            {
                scaledW = 96;
                scaledH = Math.Max(96u, (uint)Math.Round(96.0 * origH / origW));
            }
            var cropX = (scaledW - 96) / 2;
            var cropY = (scaledH - 96) / 2;

            using var outStream = new InMemoryRandomAccessStream();
            var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, outStream);
            var pixelProvider = await decoder.GetPixelDataAsync(
                BitmapPixelFormat.Bgra8,
                BitmapAlphaMode.Premultiplied,
                new BitmapTransform
                {
                    ScaledWidth = scaledW,
                    ScaledHeight = scaledH,
                    Bounds = new BitmapBounds { X = cropX, Y = cropY, Width = 96, Height = 96 },
                    InterpolationMode = BitmapInterpolationMode.Fant
                },
                ExifOrientationMode.RespectExifOrientation,
                ColorManagementMode.DoNotColorManage);
            encoder.SetPixelData(
                BitmapPixelFormat.Bgra8,
                BitmapAlphaMode.Premultiplied,
                96,
                96,
                96,
                96,
                pixelProvider.DetachPixelData());
            await encoder.FlushAsync();

            var pngBytes = new byte[outStream.Size];
            outStream.Seek(0);
            using (var reader = new DataReader(outStream.GetInputStreamAt(0)))
            {
                await reader.LoadAsync((uint)pngBytes.Length);
                reader.ReadBytes(pngBytes);
            }
            dataUrl = $"data:image/png;base64,{Convert.ToBase64String(pngBytes)}";
            if (dataUrl.Length > 48 * 1024)
            {
                NotifyFeedback($"压缩后的角标仍超过服务端 48 KB 上限（当前 {dataUrl.Length / 1024} KB），请换一张更简洁的图标。");
                return;
            }
        }
        catch (Exception ex)
        {
            NotifyFeedback($"处理角标图片失败：{ex.Message}");
            return;
        }
        var res = await _services.ApiClient.SetSubsonicBadgeAsync(srv.Id, dataUrl);
        NotifyFeedback(res.Message);
        if (res.Ok)
        {
            SourceNames.LearnSource(string.IsNullOrWhiteSpace(srv.Source) ? srv.Id : srv.Source, srv.Name, srv.Type, dataUrl);
            await RefreshServerAdminAsync();
        }
    }

    private void RenderWebhooks(IReadOnlyList<WebhookTargetItem> hooks, IReadOnlyList<string>? allResults, TrackFerryPalette palette)
    {
        HooksSummaryText.Text = $"{hooks.Count} 个目标";
        HookSubmitBtn.IsEnabled = _editingWebhookId is not null || hooks.Count < 10;
        WebhooksStack.Children.Clear();
        foreach (var hk in hooks)
        {
            var item = hk;
            var outer = new StackPanel { Spacing = 4, Padding = new Thickness(6, 6, 6, 6) };
            var grid = new Grid { ColumnSpacing = 10 };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            var iconBox = new Border
            {
                Width = 28,
                Height = 28,
                CornerRadius = new CornerRadius(7),
                Background = (Brush)Application.Current.Resources["TfBgBrush"],
                Child = new Image { Source = BrandAssets.SourceIcon(item.Provider), Stretch = Stretch.UniformToFill }
            };
            var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 1 };
            var stateTag = item.Enabled ? "已启用" : "已停用";
            info.Children.Add(new TextBlock { Text = $"{item.Name} ({item.Provider}) · {stateTag}", FontSize = 13.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
            info.Children.Add(new TextBlock { Text = item.LastResult ?? string.Join(", ", item.Events), FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink3) });
            Grid.SetColumn(info, 1);

            var btns = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6, VerticalAlignment = VerticalAlignment.Center };
            var enableSw = new ToggleSwitch { IsOn = item.Enabled, OnContent = "开", OffContent = "关", MinWidth = 68 };
            enableSw.Toggled += async (_, _) =>
            {
                // 严禁把脱敏 target 传给 PUT /api/hooks/{id}：非 generic 通道传空字符串保留服务端真实 URL
                var safeUrl = string.Equals(item.Provider, "generic", StringComparison.OrdinalIgnoreCase)
                    ? (item.RawUrl ?? "")
                    : "";
                var res = await _services.ApiClient.SaveWebhookAsync(
                    item.Provider, item.Name, safeUrl, item.Keyword, null, null, item.ChatId, item.ThreadId, item.Events, on: enableSw.IsOn, id: item.Id, templates: item.Templates);
                NotifyFeedback(res.Message);
                await RefreshServerAdminAsync();
            };
            var editBtn = new Button { Content = "编辑", CornerRadius = new CornerRadius(8), Padding = new Thickness(9, 4, 9, 4) };
            editBtn.Click += (_, _) => BeginEditWebhook(item);
            var testBtn = new Button { Content = "测试", CornerRadius = new CornerRadius(8), Padding = new Thickness(9, 4, 9, 4) };
            testBtn.Click += async (_, _) =>
            {
                var res = await _services.ApiClient.TestWebhookAsync(item.Id);
                NotifyFeedback(res.Message);
                await RefreshServerAdminAsync();
            };
            btns.Children.Add(enableSw);
            btns.Children.Add(editBtn);
            btns.Children.Add(testBtn);
            if (string.Equals(item.Provider, "generic", StringComparison.OrdinalIgnoreCase))
            {
                var secBtn = new Button { Content = "换密钥", CornerRadius = new CornerRadius(8), Padding = new Thickness(9, 4, 9, 4) };
                secBtn.Click += async (_, _) =>
                {
                    if (!await ConfirmAsync("轮换通用 Webhook 签名密钥", "更换后旧签名密钥立即失效，接收端需更新 HMAC 密钥，确定继续？")) return;
                    var (ok, sec, msg) = await _services.ApiClient.RotateWebhookSecretAsync(item.Id);
                    if (ok && !string.IsNullOrEmpty(sec)) CopyToClipboard(sec);
                    NotifyFeedback(ok && !string.IsNullOrEmpty(sec) ? $"{msg}（新密钥已复制）" : msg);
                    await RefreshServerAdminAsync();
                };
                btns.Children.Add(secBtn);
            }
            var delBtn = new Button { Content = "删除", CornerRadius = new CornerRadius(8), Padding = new Thickness(9, 4, 9, 4) };
            delBtn.Click += async (_, _) =>
            {
                if (!await ConfirmAsync("删除推送目标", $"确定删除推送目标「{item.Name}」吗？")) return;
                var res = await _services.ApiClient.DeleteWebhookAsync(item.Id);
                NotifyFeedback(res.Message);
                await RefreshServerAdminAsync();
            };
            btns.Children.Add(delBtn);
            Grid.SetColumn(btns, 2);

            grid.Children.Add(iconBox);
            grid.Children.Add(info);
            grid.Children.Add(btns);
            outer.Children.Add(grid);

            if (item.RecentHistory is { Count: > 0 })
            {
                outer.Children.Add(new TextBlock
                {
                    Text = "最近发送：" + string.Join(" ｜ ", item.RecentHistory.Take(3)),
                    FontSize = 11,
                    Foreground = new SolidColorBrush(palette.Ink3),
                    TextWrapping = TextWrapping.Wrap,
                    Margin = new Thickness(38, 0, 0, 0)
                });
            }
            WebhooksStack.Children.Add(outer);
        }

        // 独立发送历史折叠面板（展示顶层 results[]）
        HookHistoryStack.Children.Clear();
        if (allResults is { Count: > 0 })
        {
            HookHistoryExpander.Visibility = Visibility.Visible;
            HookHistoryExpander.Header = $"最近发送历史（{allResults.Count} 条）";
            foreach (var line in allResults.Take(20))
            {
                HookHistoryStack.Children.Add(new TextBlock
                {
                    Text = line,
                    FontFamily = new FontFamily("Consolas"),
                    FontSize = 11,
                    Foreground = new SolidColorBrush(line.Contains("失败") ? palette.Bad : palette.Ink2),
                    TextWrapping = TextWrapping.Wrap
                });
            }
        }
        else
        {
            HookHistoryExpander.Visibility = Visibility.Collapsed;
        }
    }

    private void BeginEditWebhook(WebhookTargetItem hk)
    {
        _editingWebhookId = hk.Id;
        _editingWebhookEnabled = hk.Enabled;
        _editingWebhookTemplates = hk.Templates is not null
            ? new Dictionary<string, string>(hk.Templates, StringComparer.Ordinal)
            : new Dictionary<string, string>(StringComparer.Ordinal);
        HookFormTitleText.Text = $"编辑推送目标：{hk.Name}";
        HookSubmitBtn.Content = "保存修改";
        HookSubmitBtn.IsEnabled = true;
        HookCancelEditBtn.Visibility = Visibility.Visible;
        SelectComboByTag(HookProviderCombo, hk.Provider);
        HookNameBox.Text = hk.Name;
        // 仅 generic 通道回填明文 URL，其余通道留空并在占位符展示脱敏地址，避免覆盖真实 URL
        if (string.Equals(hk.Provider, "generic", StringComparison.OrdinalIgnoreCase))
        {
            HookUrlBox.Text = hk.RawUrl ?? "";
            HookUrlBox.PlaceholderText = "https://...";
        }
        else
        {
            HookUrlBox.Text = "";
            HookUrlBox.PlaceholderText = $"已保存：{hk.TargetUrl}（留空保持不变）";
        }
        HookKeywordBox.Text = hk.Keyword ?? "";
        HookSecretBox.Password = "";
        HookTgTokenBox.Password = "";
        HookTgTokenBox.PlaceholderText = "已保存 Bot Token（留空保持不变）";
        HookTgChatIdBox.Text = hk.ChatId ?? "";
        HookTgThreadIdBox.Text = hk.ThreadId?.ToString() ?? "";
        EvStartedCheck.IsChecked = hk.Events.Contains("song.started");
        EvFinishedCheck.IsChecked = hk.Events.Contains("song.finished");
        EvFailedCheck.IsChecked = hk.Events.Contains("song.failed");
        EvMissingCheck.IsChecked = hk.Events.Contains("song.missing");
        EvPlayedCheck.IsChecked = hk.Events.Contains("song.played");
        EvListSyncedCheck.IsChecked = hk.Events.Contains("list.synced");
        EvListSyncFailCheck.IsChecked = hk.Events.Contains("list.sync_failed");
        EvCommandCheck.IsChecked = hk.Events.Contains("command");
    }

    private void OnCancelEditWebhookClick(object sender, RoutedEventArgs e)
    {
        _editingWebhookId = null;
        _editingWebhookEnabled = true;
        _editingWebhookTemplates.Clear();
        HookFormTitleText.Text = "添加推送目标";
        HookSubmitBtn.Content = "保存并添加推送";
        HookCancelEditBtn.Visibility = Visibility.Collapsed;
        HookNameBox.Text = string.Empty;
        HookUrlBox.Text = string.Empty;
        HookUrlBox.PlaceholderText = "https://open.feishu.cn/open-apis/bot/v2/hook/...";
        HookKeywordBox.Text = string.Empty;
        HookSecretBox.Password = string.Empty;
        HookTgTokenBox.Password = string.Empty;
        HookTgTokenBox.PlaceholderText = "123456:ABC-DEF...";
        HookTgChatIdBox.Text = string.Empty;
        HookTgThreadIdBox.Text = string.Empty;
    }

    private void RenderLibraryOrderList()
    {
        var palette = _services.ThemeManager.CurrentPalette;
        LibrarySummaryText.Text = $"{_orderedLibSources.Count} 个来源";
        LibrarySourcesStack.Children.Clear();
        for (var i = 0; i < _orderedLibSources.Count; i++)
        {
            var idx = i;
            var src = _orderedLibSources[i];
            var row = new Grid { Padding = new Thickness(6, 6, 6, 6), ColumnSpacing = 12 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(24) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            row.Children.Add(new TextBlock { Text = $"{i + 1}", FontSize = 13, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink3), VerticalAlignment = VerticalAlignment.Center });

            var iconBox = new Border { Width = 26, Height = 26, CornerRadius = new CornerRadius(6), Background = new SolidColorBrush(palette.Bg), Child = new Image { Source = BrandAssets.SourceIcon(src.Kind), Stretch = Stretch.UniformToFill } };
            Grid.SetColumn(iconBox, 1);
            row.Children.Add(iconBox);

            var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 1 };
            info.Children.Add(new TextBlock { Text = src.Name, FontSize = 13.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) });
            info.Children.Add(new TextBlock { Text = src.StatusText, FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink3) });
            Grid.SetColumn(info, 2);
            row.Children.Add(info);

            var moveBtns = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4, VerticalAlignment = VerticalAlignment.Center };
            var upBtn = new Button { Content = new Controls.MorphIcon { Kind = Controls.IconKind.MoveUp, Size = 14 }, IsEnabled = idx > 0, Padding = new Thickness(8, 3, 8, 3), CornerRadius = new CornerRadius(8) };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(upBtn, $"上移{src.Name}");
            ToolTipService.SetToolTip(upBtn, "上移");
            upBtn.Click += async (_, _) =>
            {
                (_orderedLibSources[idx - 1], _orderedLibSources[idx]) = (_orderedLibSources[idx], _orderedLibSources[idx - 1]);
                RenderLibraryOrderList();
                var res = await _services.ApiClient.SaveLibraryOrderAsync(_orderedLibSources.Select(s => s.Id).ToList());
                NotifyFeedback(res.Message);
            };
            var downBtn = new Button { Content = new Controls.MorphIcon { Kind = Controls.IconKind.MoveDown, Size = 14 }, IsEnabled = idx < _orderedLibSources.Count - 1, Padding = new Thickness(8, 3, 8, 3), CornerRadius = new CornerRadius(8) };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(downBtn, $"下移{src.Name}");
            ToolTipService.SetToolTip(downBtn, "下移");
            downBtn.Click += async (_, _) =>
            {
                (_orderedLibSources[idx + 1], _orderedLibSources[idx]) = (_orderedLibSources[idx], _orderedLibSources[idx + 1]);
                RenderLibraryOrderList();
                var res = await _services.ApiClient.SaveLibraryOrderAsync(_orderedLibSources.Select(s => s.Id).ToList());
                NotifyFeedback(res.Message);
            };
            moveBtns.Children.Add(upBtn);
            moveBtns.Children.Add(downBtn);
            Grid.SetColumn(moveBtns, 3);
            row.Children.Add(moveBtns);

            LibrarySourcesStack.Children.Add(row);
        }
    }

    private static Grid BuildIconSettingRow(string iconKey, string title, string subtitle, bool isEnabled, Func<bool, Task> onToggle, TrackFerryPalette palette)
    {
        var grid = new Grid { Padding = new Thickness(4, 6, 4, 6), ColumnSpacing = 12 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var iconBox = new Border
        {
            Width = 28,
            Height = 28,
            CornerRadius = new CornerRadius(7),
            Background = (Brush)Application.Current.Resources["TfBgBrush"],
            Child = new Image { Source = BrandAssets.SourceIcon(iconKey), Stretch = Stretch.UniformToFill }
        };

        var info = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 1 };
        info.Children.Add(new TextBlock { Text = title, FontSize = 13.5, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        info.Children.Add(new TextBlock { Text = subtitle, FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink3), TextTrimming = TextTrimming.CharacterEllipsis });
        Grid.SetColumn(info, 1);

        var sw = new ToggleSwitch { IsOn = isEnabled, OnContent = "开", OffContent = "关", MinWidth = 70, VerticalAlignment = VerticalAlignment.Center };
        sw.Toggled += async (_, _) => await onToggle(sw.IsOn);
        Grid.SetColumn(sw, 2);

        grid.Children.Add(iconBox);
        grid.Children.Add(info);
        grid.Children.Add(sw);
        return grid;
    }

    // ==================== 曲库事件 ====================

    private async void OnFeiniuEnableToggled(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        var res = await _services.ApiClient.ToggleLibrarySourceAsync("feiniu", FeiniuEnableSwitch.IsOn);
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private async void OnDiscoverFeiniuClick(object sender, RoutedEventArgs e)
    {
        var list = await _services.ApiClient.DiscoverFeiniuAsync();
        if (list.Count == 0)
        {
            NotifyFeedback("局域网未发现运行中的飞牛音乐服务，请手动输入地址。");
            return;
        }
        if (list.Count == 1)
        {
            FeiniuUrlBox.Text = list[0].BaseUrl;
            NotifyFeedback($"已发现飞牛音乐：{list[0].Name} ({list[0].BaseUrl})");
            return;
        }

        // 多台飞牛 NAS 时弹窗供用户选择，不再盲选第 0 台
        var picker = new ComboBox { HorizontalAlignment = HorizontalAlignment.Stretch };
        foreach (var item in list)
        {
            picker.Items.Add(new ComboBoxItem { Content = $"{item.Name} · {item.BaseUrl} (v{item.Version})", Tag = item.BaseUrl });
        }
        picker.SelectedIndex = 0;
        var dlg = new ContentDialog
        {
            Title = $"发现 {list.Count} 台飞牛音乐服务",
            Content = picker,
            PrimaryButtonText = "填入地址",
            CloseButtonText = "取消",
            XamlRoot = XamlRoot
        };
        if (await dlg.ShowAsync() == ContentDialogResult.Primary && picker.SelectedItem is ComboBoxItem picked && picked.Tag is string chosenUrl)
        {
            FeiniuUrlBox.Text = chosenUrl;
            NotifyFeedback($"已选中飞牛音乐：{chosenUrl}");
        }
    }

    private async void OnSaveFeiniuClick(object sender, RoutedEventArgs e)
    {
        var url = FeiniuUrlBox.Text.Trim();
        if (string.IsNullOrEmpty(url)) { NotifyFeedback("请填写飞牛音乐地址。"); return; }
        var res = await _services.ApiClient.LinkFeiniuAsync(url, FeiniuUserBox.Text, FeiniuPassBox.Password, FeiniuCodeBox.Text);
        NotifyFeedback(res.Message);
        if (res.Ok)
        {
            FeiniuPassBox.Password = string.Empty;
            await RefreshServerAdminAsync();
        }
    }

    private async void OnUnlinkFeiniuClick(object sender, RoutedEventArgs e)
    {
        var btn = sender as Button;
        if (btn is not null && !btn.IsEnabled) return;
        if (!await ConfirmAsync("断开飞牛音乐", "断开后会删除飞牛登录凭据并停止扫描，确定继续吗？")) return;
        if (btn is not null) btn.IsEnabled = false;
        try
        {
            var res = await _services.ApiClient.UnlinkFeiniuAsync();
            NotifyFeedback(res.Message);
            await RefreshServerAdminAsync();
        }
        finally
        {
            if (btn is not null) btn.IsEnabled = true;
        }
    }

    private async void OnMediaServerEnableToggled(object sender, RoutedEventArgs e)
    {
        if (_isInitializing || sender is not ToggleSwitch sw || sw.Tag is not string kind) return;
        var res = await _services.ApiClient.ToggleLibrarySourceAsync(kind, sw.IsOn);
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private void OnJellyfinAuthModeChanged(object sender, SelectionChangedEventArgs e) => ApplyJellyfinAuthModeUi();
    private void OnEmbyAuthModeChanged(object sender, SelectionChangedEventArgs e) => ApplyEmbyAuthModeUi();

    private void ApplyJellyfinAuthModeUi()
    {
        if (JellyfinPassBox is null || JellyfinApiKeyBox is null) return;
        var useKey = GetSelectedTag(JellyfinAuthModeCombo) == "key";
        JellyfinPassBox.Visibility = useKey ? Visibility.Collapsed : Visibility.Visible;
        JellyfinApiKeyBox.Visibility = useKey ? Visibility.Visible : Visibility.Collapsed;
    }

    private void ApplyEmbyAuthModeUi()
    {
        if (EmbyPassBox is null || EmbyApiKeyBox is null) return;
        var useKey = GetSelectedTag(EmbyAuthModeCombo) == "key";
        EmbyPassBox.Visibility = useKey ? Visibility.Collapsed : Visibility.Visible;
        EmbyApiKeyBox.Visibility = useKey ? Visibility.Visible : Visibility.Collapsed;
    }

    private async void OnConnectMediaLibClick(object sender, RoutedEventArgs e)
    {
        if (sender is not Button btn || btn.Tag is not string kind) return;
        string url, user;
        string? pass = null, key = null;
        if (kind == "navidrome")
        {
            url = NavidromeUrlBox.Text;
            user = NavidromeUserBox.Text;
            pass = NavidromePassBox.Password;
        }
        else if (kind == "jellyfin")
        {
            url = JellyfinUrlBox.Text;
            user = JellyfinUserBox.Text;
            if (GetSelectedTag(JellyfinAuthModeCombo) == "key") key = JellyfinApiKeyBox.Password;
            else pass = JellyfinPassBox.Password;
        }
        else
        {
            url = EmbyUrlBox.Text;
            user = EmbyUserBox.Text;
            if (GetSelectedTag(EmbyAuthModeCombo) == "key") key = EmbyApiKeyBox.Password;
            else pass = EmbyPassBox.Password;
        }
        if (string.IsNullOrWhiteSpace(url)) { NotifyFeedback("请先填写服务器地址。"); return; }
        var res = await _services.ApiClient.LinkMediaServerAsync(kind, url, user, pass, key);
        NotifyFeedback(res.Message);
        if (res.Ok) await RefreshServerAdminAsync();
    }

    private async void OnUnlinkMediaLibClick(object sender, RoutedEventArgs e)
    {
        if (sender is not Button btn || btn.Tag is not string kind || !btn.IsEnabled) return;
        if (!await ConfirmAsync($"断开 {kind}", $"确定断开 {kind} 曲库服务器连接吗？")) return;
        btn.IsEnabled = false;
        try
        {
            var res = await _services.ApiClient.UnlinkMediaServerAsync(kind);
            NotifyFeedback(res.Message);
            await RefreshServerAdminAsync();
        }
        finally
        {
            btn.IsEnabled = true;
        }
    }

    private async void OnScanEveryChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing || sender is not ComboBox cb) return;
        if (!int.TryParse(GetSelectedTag(cb), out var mins)) return;
        var res = await _services.ApiClient.SaveLibraryEveryMinutesAsync(mins);
        NotifyFeedback(res.Message);
        _isInitializing = true;
        SelectComboByTag(FeiniuScanEveryCombo, mins.ToString());
        SelectComboByTag(FolderScanCombo, mins.ToString());
        _isInitializing = false;
    }

    private async void OnFolderToggled(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        var res = await _services.ApiClient.ToggleLibrarySourceAsync("folder", FolderEnableSwitch.IsOn);
        FolderStateText.Text = FolderEnableSwitch.IsOn ? "已开启" : "已关闭";
        NotifyFeedback(res.Message);
    }

    private async void OnForgetFolderClick(object sender, RoutedEventArgs e)
    {
        if (!await ConfirmAsync("清空文件夹记录", "将清除来自音乐文件夹的索引记录（不会删除磁盘音频文件），重新扫描可恢复。确定继续吗？")) return;
        var res = await _services.ApiClient.ForgetEmptyFolderAsync();
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private async void OnTriggerLibrarySyncClick(object sender, RoutedEventArgs e)
        => NotifyFeedback((await _services.ApiClient.TriggerLibrarySyncAsync()).Message);

    private async void OnListsHomeChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var target = GetSelectedTag(FavTargetCombo) ?? "local";
        var label = target == "server" ? "曲库服务器" : "TrackFerry";
        if (!await ConfirmAsync("切换歌单默认位置", $"确定将新歌单默认位置改为「{label}」吗？"))
        {
            _isInitializing = true;
            SelectComboByTag(FavTargetCombo, _lastSnap?.ListsHome == "server" ? "server" : "local");
            _isInitializing = false;
            return;
        }
        var res = await _services.ApiClient.SetListsHomeAsync(target);
        ListsSummaryText.Text = label;
        NotifyFeedback(res.Message);
    }

    private async void OnCopyListsFromServerClick(object sender, RoutedEventArgs e)
        => NotifyFeedback((await _services.ApiClient.CopyListsFromServerAsync()).Message);

    // ==================== 播放 / 音质 / 均衡器 / 桌面歌词 ====================

    private async void OnCastFormatChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var mp3 = GetSelectedTag(CastFormatCombo) == "mp3";
        var res = await _services.ApiClient.SetCastMp3Async(mp3);
        UpdateQualitySummaryText();
        NotifyFeedback(res.Message);
    }

    private async void OnOnlineQualityChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var q = GetSelectedTag(OnlineQualityCombo) ?? "high";
        var res = await _services.ApiClient.SetOnlineQualityAsync(q);
        UpdateQualitySummaryText();
        NotifyFeedback(res.Message);
    }

    private void UpdateQualitySummaryText()
    {
        var mp3 = GetSelectedTag(CastFormatCombo) == "mp3";
        var std = GetSelectedTag(OnlineQualityCombo) == "standard";
        QualitySummarySays.Text = $"网页原文件 · {(mp3 ? "投屏 MP3" : "投屏原文件")} · {(std ? "线上省流量" : "线上要最高")}";
        AudioSummaryText.Text = mp3 ? "投屏 MP3" : "原文件";
    }

    private void OnRefreshDevicesClick(object sender, RoutedEventArgs e)
    {
        _vm.RefreshAudioDevices();
        AudioDeviceCombo.ItemsSource = _vm.AudioDevices;
        AudioDeviceCombo.SelectedItem = _vm.SelectedDevice;
        NotifyFeedback("已刷新本机音频输出设备");
    }

    private async void OnAudioOutputChanged(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        _vm.SelectedDevice = AudioDeviceCombo.SelectedItem as AudioDeviceInfo;
        _vm.IsExclusiveMode = WasapiExclusiveSwitch.IsOn;
        _vm.AutoSampleRateSwitch = AutoSampleRateSwitch.IsOn;
        var rgTag = GetSelectedTag(ReplayGainCombo) ?? "Off";
        _vm.ReplayGainMode = rgTag switch { "Track" => ReplayGainMode.Track, "Album" => ReplayGainMode.Album, _ => ReplayGainMode.Off };
        _vm.CrossfadeMs = (int)CrossfadeSlider.Value;
        await _vm.ApplyAudioOutputAsync();
        NotifyFeedback(_vm.StatusFeedback);
    }

    private void OnCrossfadeChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_isInitializing) return;
        var ms = (int)e.NewValue;
        CrossfadeLabel.Text = ms <= 0 ? "切歌淡化：关闭" : $"切歌淡化：{ms} ms";
        OnAudioOutputChanged(sender, new RoutedEventArgs());
    }

    private void OnOpenEqualizerClick(object sender, RoutedEventArgs e) =>
        _services.MainWindow?.OpenEqualizerPanel();

    private void OnToggleDesktopLyricsClick(object sender, RoutedEventArgs e)
    {
        _services.ToggleDesktopLyrics();
        LyricsSummaryText.Text = _services.DesktopLyricsWindow?.IsVisible == true ? "已开启" : "未开启";
    }

    private void OnToggleDesktopLyricsLockClick(object sender, RoutedEventArgs e)
    {
        if (_services.DesktopLyricsWindow is null) return;
        var next = !_services.DesktopLyricsWindow.IsLocked;
        _services.DesktopLyricsWindow.SetLocked(next);
        NotifyFeedback(next ? "桌面歌词已锁定鼠标穿透" : "桌面歌词已解锁拖动");
    }

    private void OnDesktopLyricsFontChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_isInitializing || _services.DesktopLyricsWindow is null) return;
        var pt = (float)e.NewValue;
        DesktopLyricsFontSlider.Header = $"字号：{pt:0} pt";
        _services.DesktopLyricsWindow.FontSize = pt;
    }

    // ==================== 小爱音箱：小米扫码/密码/解绑 + 取歌地址 + 听歌识别 + 连续播放 ====================

    private async void OnXiaomiQrLoginClick(object sender, RoutedEventArgs e)
    {
        var qr = await _services.ApiClient.StartXiaomiQrAsync();
        if (qr is null || qr.State == "failed" || string.IsNullOrEmpty(qr.ImageUrl))
        {
            NotifyFeedback(qr?.Error ?? "无法发起小米扫码登录。");
            return;
        }

        using var cts = new CancellationTokenSource();
        var statusText = new TextBlock { Text = "请打开米家 App 或小米账号扫码确认…", FontSize = 13, TextWrapping = TextWrapping.Wrap, HorizontalAlignment = HorizontalAlignment.Center };
        var qrImg = new Image { Width = 220, Height = 220, Stretch = Stretch.Uniform, Source = AuthenticatedImageLoader.CreateDeferredBitmap(qr.ImageUrl) };
        var body = new StackPanel { Spacing = 12, HorizontalAlignment = HorizontalAlignment.Center };
        body.Children.Add(new Border { Background = new SolidColorBrush(Colors.White), CornerRadius = new CornerRadius(12), Padding = new Thickness(10), Child = qrImg });
        body.Children.Add(statusText);

        var dlg = new ContentDialog
        {
            Title = "小米账号扫码登录",
            Content = body,
            CloseButtonText = "取消",
            XamlRoot = XamlRoot
        };

        _ = Task.Run(async () =>
        {
            while (!cts.Token.IsCancellationRequested)
            {
                await Task.Delay(2000, cts.Token).ContinueWith(_ => { });
                if (cts.Token.IsCancellationRequested) break;
                var poll = await _services.ApiClient.PollXiaomiQrAsync(cts.Token);
                if (poll is null) continue;
                DispatcherQueue.TryEnqueue(() =>
                {
                    if (poll.State == "confirming") statusText.Text = "已扫码，请在手机上点击确认登录…";
                    else if (poll.State == "linked")
                    {
                        statusText.Text = "登录成功！";
                        dlg.Hide();
                    }
                    else if (poll.State is "expired" or "failed")
                    {
                        statusText.Text = poll.Error ?? "二维码已过期，请重新打开。";
                    }
                });
                if (poll.State is "linked" or "expired" or "failed") break;
            }
        });

        await dlg.ShowAsync();
        cts.Cancel();
        if (statusText.Text == "登录成功！")
        {
            NotifyFeedback("小米账号关联成功。");
            await RefreshServerAdminAsync();
        }
        else
        {
            await _services.ApiClient.CancelXiaomiQrAsync();
        }
    }

    private async void OnXiaomiPasswordLoginClick(object sender, RoutedEventArgs e)
    {
        var accBox = new TextBox { Header = "小米账号（手机号 / 邮箱 / 小米 ID）" };
        var pwdBox = new PasswordBox { Header = "密码" };
        var panel = new StackPanel { Spacing = 10, MinWidth = 340 };
        panel.Children.Add(accBox);
        panel.Children.Add(pwdBox);

        var dlg = new ContentDialog
        {
            Title = "小米账号密码登录",
            Content = panel,
            PrimaryButtonText = "登录",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = XamlRoot
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return;

        var st = await _services.ApiClient.StartXiaomiPasswordLoginAsync(accBox.Text, pwdBox.Password);
        while (st is not null && st.State is "need_captcha" or "need_verify")
        {
            var stepPanel = new StackPanel { Spacing = 10, MinWidth = 320 };
            if (!string.IsNullOrWhiteSpace(st.Message))
                stepPanel.Children.Add(new TextBlock { Text = st.Message, TextWrapping = TextWrapping.Wrap, FontSize = 12.5 });
            if (st.State == "need_captcha" && !string.IsNullOrEmpty(st.CaptchaImageUrl))
            {
                var captchaRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, VerticalAlignment = VerticalAlignment.Center };
                var captchaImg = new Image { Height = 64, Source = AuthenticatedImageLoader.CreateDeferredBitmap(st.CaptchaImageUrl), Stretch = Stretch.Uniform };
                var refreshBtn = new Button { Content = "看不清，换一张", CornerRadius = new CornerRadius(8), VerticalAlignment = VerticalAlignment.Center };
                refreshBtn.Click += async (_, _) =>
                {
                    refreshBtn.IsEnabled = false;
                    var next = await _services.ApiClient.RefreshXiaomiCaptchaAsync();
                    if (!string.IsNullOrWhiteSpace(next?.CaptchaImageUrl))
                    {
                        captchaImg.Source = AuthenticatedImageLoader.CreateDeferredBitmap(next.CaptchaImageUrl);
                    }
                    refreshBtn.IsEnabled = true;
                };
                captchaRow.Children.Add(captchaImg);
                captchaRow.Children.Add(refreshBtn);
                stepPanel.Children.Add(captchaRow);
            }
            var codeBox = new TextBox { Header = st.State == "need_captcha" ? "图形验证码" : $"二次验证码（{st.VerifyType ?? "短信/邮箱"}）" };
            stepPanel.Children.Add(codeBox);

            var stepDlg = new ContentDialog
            {
                Title = st.State == "need_captcha" ? "请输入图形验证码" : "小米账号二次验证",
                Content = stepPanel,
                PrimaryButtonText = "提交",
                CloseButtonText = "取消",
                XamlRoot = XamlRoot
            };
            if (await stepDlg.ShowAsync() != ContentDialogResult.Primary) return;
            st = st.State == "need_captcha"
                ? await _services.ApiClient.SubmitXiaomiCaptchaAsync(codeBox.Text)
                : await _services.ApiClient.SubmitXiaomiVerifyAsync(codeBox.Text);
        }

        if (st?.State == "linked")
        {
            NotifyFeedback("小米账号密码登录成功。");
            await RefreshServerAdminAsync();
        }
        else
        {
            NotifyFeedback(st?.Message ?? "小米账号登录失败。");
        }
    }

    private async void OnUnlinkXiaomiClick(object sender, RoutedEventArgs e)
    {
        if (!await ConfirmAsync("解除小米账号关联", "解除后会删除 NAS 上的小米登录凭据，不再读取口令。确定解除吗？")) return;
        var res = await _services.ApiClient.UnlinkXiaomiAsync();
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private async void OnRefreshServerClick(object sender, RoutedEventArgs e)
    {
        await RefreshServerAdminAsync();
        NotifyFeedback("已刷新音箱与服务端状态");
    }

    private async void OnSavePublicUrlClick(object sender, RoutedEventArgs e)
    {
        var url = PublicBaseUrlBox.Text.Trim();
        if (string.IsNullOrEmpty(url)) { NotifyFeedback("请填写局域网或公网可访问的 TrackFerry 地址。"); return; }
        if (url.Contains("127.0.0.1", StringComparison.OrdinalIgnoreCase) || url.Contains("localhost", StringComparison.OrdinalIgnoreCase))
        {
            PublicUrlCheckText.Visibility = Visibility.Visible;
            PublicUrlCheckText.Text = "拦截：127.0.0.1 和 localhost 指的是音箱自己，音箱无法连到 NAS，请填局域网 IP（如 http://192.168.x.x:18561）。";
            NotifyFeedback("不能填写 127.0.0.1 或 localhost");
            return;
        }
        var chk = await _services.ApiClient.CheckPublicUrlAsync(url);
        PublicUrlCheckText.Visibility = Visibility.Visible;
        PublicUrlCheckText.Text = chk.Ok
            ? $"回连检测通过（{chk.Ms} ms）"
            : $"回连检测未通过（{chk.Why ?? "unreachable"}）：{chk.Detail ?? "请检查端口与防火墙"}";
        if (!chk.Ok)
        {
            if (!await ConfirmAsync("回连检测未通过", $"音箱可能无法从该地址取歌（{chk.Why ?? "unreachable"}：{chk.Detail ?? "请检查防火墙与端口映射"}）。仍要强行保存吗？"))
            {
                NotifyFeedback("已取消保存不可达的取歌地址。");
                return;
            }
        }
        var res = await _services.ApiClient.SavePublicUrlAsync(url);
        AddressSummaryText.Text = url;
        NotifyFeedback(res.Message);
    }

    private async void OnClearPublicUrlClick(object sender, RoutedEventArgs e)
    {
        var res = await _services.ApiClient.ClearPublicUrlAsync();
        PublicUrlCheckText.Visibility = Visibility.Collapsed;
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private async void OnSaveAwayUrlClick(object sender, RoutedEventArgs e)
    {
        var raw = AwayBaseUrlBox?.Text?.Trim() ?? "";
        if (string.IsNullOrWhiteSpace(raw))
        {
            NotifyFeedback("请填一个在外面能打开 TrackFerry 的网址，例如 https://music.example.com");
            return;
        }
        var chk = await _services.ApiClient.CheckNetworkAsync(raw);
        if (AwayUrlCheckText is not null)
        {
            AwayUrlCheckText.Visibility = Visibility.Visible;
            AwayUrlCheckText.Text = chk.Message;
        }
        if (chk.Status == "other_service")
        {
            NotifyFeedback(chk.Message);
            return;
        }
        var allowHttp = false;
        if (chk.InsecureHttp)
        {
            allowHttp = await ConfirmAsync("未加密连接确认", "这个网址是公网 HTTP，没有加密，密码可能被看到。仍要保存吗？");
            if (!allowHttp) return;
        }
        var forceUnverified = false;
        string? verifyId = null;
        if (!chk.CanSave)
        {
            (var proceed, verifyId) = await VerifyAwayWithPhoneAsync(chk.Url, chk.Message);
            if (!proceed) return;
            forceUnverified = verifyId is null;
        }
        var res = await _services.ApiClient.SaveAwayUrlAsync(chk.Url, chk.ClientOk, chk.StreamOk, chk.CanSave, allowHttp, forceUnverified, verifyId);
        NotifyFeedback(res.Message);
        if (res.Ok)
        {
            await _services.SyncServerAddressesAsync();
            await RefreshServerAdminAsync();
        }
    }

    /// <summary>从家里连不上时，让手机用流量扫码打开一次。手机打开了就返回验证编号；也可以先不验证就保存。</summary>
    private async Task<(bool Proceed, string? VerifyId)> VerifyAwayWithPhoneAsync(string url, string message)
    {
        if (await _services.ApiClient.StartNetworkVerifyAsync(url) is not { } session)
            return (await ConfirmAsync("从家里连不上", message + "\n\n要仍然保存（先标记为「还没验证」）吗？"), null);
        using var cts = new CancellationTokenSource();
        var status = new TextBlock { Text = "关掉手机 Wi-Fi，用相机扫一下。手机能打开就说明在外面可以用。", FontSize = 13, TextWrapping = TextWrapping.Wrap };
        var panel = new StackPanel { Spacing = 10, MinWidth = 360 };
        panel.Children.Add(new TextBlock { Text = message, FontSize = 13, TextWrapping = TextWrapping.Wrap });
        panel.Children.Add(new Border
        {
            Background = new SolidColorBrush(Colors.White),
            CornerRadius = new CornerRadius(12),
            Padding = new Thickness(10),
            HorizontalAlignment = HorizontalAlignment.Center,
            Child = new Image { Width = 200, Height = 200, Stretch = Stretch.Uniform, Source = await QrCodeHelper.RenderAsync(session.Url, 10) }
        });
        panel.Children.Add(status);
        var dlg = new ContentDialog
        {
            Title = "用手机流量试一下", Content = panel, PrimaryButtonText = "仍然保存", CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Close, XamlRoot = XamlRoot
        };
        var verified = false;
        async Task Poll()
        {
            try
            {
                while (true)
                {
                    await Task.Delay(2000, cts.Token);
                    var (done, expired) = await _services.ApiClient.PollNetworkVerifyAsync(session.Id, cts.Token);
                    if (done) { verified = true; dlg.Hide(); return; }
                    if (expired) { status.Text = "二维码已过期，请关闭后重新检测。"; return; }
                }
            }
            catch (OperationCanceledException) { }
        }
        var polling = Poll();
        var choice = await dlg.ShowAsync();
        cts.Cancel();
        await polling;
        return verified ? (true, session.Id) : (choice == ContentDialogResult.Primary, null);
    }

    /// <summary>在外地址以服务端为准，并显示还没验证、各设备是否就绪。</summary>
    private async Task RefreshAwayStateAsync(string localAway)
    {
        var net = await _services.ApiClient.GetNetworkStateAsync();
        var away = net?.AwayUrl ?? localAway;
        AwayBaseUrlBox.Text = away;
        DeleteAwayUrlBtn.Visibility = string.IsNullOrWhiteSpace(away) ? Visibility.Collapsed : Visibility.Visible;
        var lines = new List<string>();
        if (net is not null && away.Length > 0)
        {
            if (!net.AwayVerified)
                lines.Add(net.AwayInUse.Length > 0 ? $"还没验证，各设备先继续用 {net.AwayInUse}" : "还没验证");
            foreach (var (name, state) in net.Devices)
                lines.Add($"{name}　{state switch { "ready" => "已就绪", "need_update" => "需要更新", _ => "在家打开一次" }}");
        }
        AwayStateText.Text = string.Join("\n", lines);
        AwayStateText.Visibility = lines.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private async void OnDeleteAwayUrlClick(object sender, RoutedEventArgs e)
    {
        var usingAway = _services.RouteManager.CurrentRoute == NetworkRouteKind.WanHttps;
        var tip = usingAway ? "你现在就在用它，删除后这台设备会断开。" : "删除后，在外面就打不开了。";
        if (!await ConfirmAsync("删除在外地址", tip)) return;
        var res = await _services.ApiClient.DeleteAwayUrlAsync();
        NotifyFeedback(res.Message);
        if (res.Ok)
        {
            await _services.SyncServerAddressesAsync();
            await RefreshServerAdminAsync();
        }
    }

    private void ApplyListeningVisibility()
    {
        ListeningDetailsPanel.Visibility = ListeningMasterSwitch.IsOn ? Visibility.Visible : Visibility.Collapsed;
        IdleDetailsGrid.Visibility = IdleSlowSwitch.IsOn ? Visibility.Visible : Visibility.Collapsed;
        SleepDetailsGrid.Visibility = SleepWindowSwitch.IsOn ? Visibility.Visible : Visibility.Collapsed;
    }

    private async void OnSaveListeningSettingsClick(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        ApplyListeningVisibility();

        var intervalMs = int.TryParse(GetSelectedTag(PollIntervalCombo), out var iv) ? iv : 1000;
        var idleMs = int.TryParse(GetSelectedTag(IdleIntervalCombo), out var im) ? im : 5000;
        // 放慢后间隔不得短于正常轮询间隔
        if (idleMs < intervalMs)
        {
            idleMs = intervalMs;
            _isInitializing = true;
            SelectComboByTag(IdleIntervalCombo, idleMs.ToString());
            _isInitializing = false;
        }
        var quietMin = int.TryParse(GetSelectedTag(QuietMinCombo), out var qm) ? qm : 5;

        var sleepFrom = SleepFromBox.Text.Trim();
        var sleepTo = SleepToBox.Text.Trim();
        if (SleepWindowSwitch.IsOn && (!IsValidHhMm(sleepFrom) || !IsValidHhMm(sleepTo)))
        {
            NotifyFeedback("睡眠时段格式必须为 HH:MM（如 00:00 到 07:00）。");
            return;
        }

        var model = new ListeningSettings(
            ListeningMasterSwitch.IsOn,
            intervalMs,
            IdleSlowSwitch.IsOn,
            idleMs,
            quietMin,
            SleepWindowSwitch.IsOn,
            sleepFrom,
            sleepTo,
            RateLimitTogetherSwitch.IsOn);

        var res = await _services.ApiClient.SaveListeningSettingsAsync(model);
        ListeningSummaryText.Text = model.Listen ? $"开 · {model.IntervalMs / 1000.0:0.#}s" : "关";
        NotifyFeedback(res.Message);
    }

    private async void OnSaveContinuousPlayClick(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var single = GetSelectedTag(AfterSingleTrackCombo) == "single";
        RandomPoolRow.Visibility = single ? Visibility.Collapsed : Visibility.Visible;
        var pool = GetSelectedTag(RandomPoolCombo) ?? "library";
        var hours = int.TryParse(GetSelectedTag(AutoContinueDurationCombo), out var h) ? h : 3;
        var res = await _services.ApiClient.SavePlayingSettingsAsync(new PlayingSettings(single, pool, hours));
        ContinuousPlaySummaryText.Text = single ? "播完停止" : "继续随机放音乐";
        NotifyFeedback(res.Message);
    }

    // ==================== 找歌：网易云 / 补全 / Subsonic / 转存 / 热评 ====================

    private async void OnNeteaseQrLoginClick(object sender, RoutedEventArgs e)
    {
        var qr = await _services.ApiClient.StartNeteaseQrAsync();
        if (qr is null || qr.State == "failed" || string.IsNullOrEmpty(qr.ImageUrl))
        {
            NotifyFeedback(qr?.Error ?? "无法生成网易云登录二维码。");
            return;
        }

        using var cts = new CancellationTokenSource();
        var statusText = new TextBlock { Text = "请用网易云音乐 App 扫描下方二维码登录：", FontSize = 13, TextWrapping = TextWrapping.Wrap, HorizontalAlignment = HorizontalAlignment.Center };
        var qrImage = new Image { Width = 220, Height = 220, Stretch = Stretch.Uniform };
        if (qr.ImageUrl.StartsWith("data:", StringComparison.OrdinalIgnoreCase) ||
            qr.ImageUrl.EndsWith(".png", StringComparison.OrdinalIgnoreCase))
        {
            qrImage.Source = AuthenticatedImageLoader.CreateDeferredBitmap(qr.ImageUrl);
        }
        else
        {
            qrImage.Source = await QrCodeHelper.RenderAsync(qr.ImageUrl, 10);
        }
        var urlBox = new TextBox { Text = qr.ImageUrl, IsReadOnly = true, Header = "二维码原链接（也可复制到手机打开）" };
        var panel = new StackPanel { Spacing = 10, MinWidth = 360, HorizontalAlignment = HorizontalAlignment.Center };
        panel.Children.Add(statusText);
        panel.Children.Add(new Border
        {
            Background = new SolidColorBrush(Colors.White),
            CornerRadius = new CornerRadius(12),
            Padding = new Thickness(10),
            HorizontalAlignment = HorizontalAlignment.Center,
            Child = qrImage
        });
        panel.Children.Add(urlBox);

        var dlg = new ContentDialog { Title = "网易云扫码登录", Content = panel, CloseButtonText = "关闭", XamlRoot = XamlRoot };
        _ = Task.Run(async () =>
        {
            while (!cts.Token.IsCancellationRequested)
            {
                await Task.Delay(2000, cts.Token).ContinueWith(_ => { });
                if (cts.Token.IsCancellationRequested) break;
                var poll = await _services.ApiClient.PollNeteaseQrAsync(cts.Token);
                if (poll is null) continue;
                DispatcherQueue.TryEnqueue(() =>
                {
                    if (poll.State == "scanned") statusText.Text = "已扫码，请在网易云 App 点击确认…";
                    else if (poll.State == "done") { statusText.Text = "登录成功！"; dlg.Hide(); }
                    else if (poll.State == "expired") statusText.Text = "二维码已过期，请关闭后重试。";
                });
                if (poll.State is "done" or "expired") break;
            }
        });
        await dlg.ShowAsync();
        cts.Cancel();
        if (statusText.Text == "登录成功！")
        {
            NotifyFeedback("网易云账号登录成功。");
            await RefreshServerAdminAsync();
        }
    }

    private async void OnNeteaseCookieLoginClick(object sender, RoutedEventArgs e)
    {
        var box = new TextBox { Header = "粘贴网易云 Cookie（含 MUSIC_U）", AcceptsReturn = true, TextWrapping = TextWrapping.Wrap, MinHeight = 90, MinWidth = 380 };
        var dlg = new ContentDialog
        {
            Title = "网易云 Cookie 登录",
            Content = box,
            PrimaryButtonText = "登录",
            CloseButtonText = "取消",
            XamlRoot = XamlRoot
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary || string.IsNullOrWhiteSpace(box.Text)) return;
        var res = await _services.ApiClient.SignInNeteaseCookieAsync(box.Text);
        NotifyFeedback(res.Message);
        if (res.Ok) await RefreshServerAdminAsync();
    }

    private async void OnNeteaseLogoutClick(object sender, RoutedEventArgs e)
    {
        if (!await ConfirmAsync("退出网易云账号", "确定退出已登录的网易云账号吗？")) return;
        var res = await _services.ApiClient.LogoutNeteaseAsync();
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private async void OnFillMetaToggled(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        NotifyFeedback((await _services.ApiClient.SetFillMetaAsync(FillMetaSwitch.IsOn)).Message);
    }

    private async void OnAddSubsonicClick(object sender, RoutedEventArgs e)
    {
        var url = SubsonicUrlBox.Text.Trim();
        if (string.IsNullOrEmpty(url)) { NotifyFeedback("请填写 Subsonic 服务器地址。"); return; }
        var res = await _services.ApiClient.SaveSubsonicServerAsync(
            SubsonicNameBox.Text, url, SubsonicUserBox.Text, SubsonicPassBox.Password, _editingSubsonicId);
        NotifyFeedback(res.Message);
        if (res.Ok)
        {
            OnCancelEditSubsonicClick(sender, e);
            await RefreshServerAdminAsync();
        }
    }

    private async void OnSaveAcquireSettingsClick(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        var settings = new AcquireSettingsModel(
            AcquireAutoFavSwitch.IsChecked == true,
            AutoAcquirePlaylistSwitch.IsChecked == true,
            AcquireAutoScanSwitch.IsChecked == true,
            GetSelectedTag(AcquirePlaceCombo) ?? "",
            AcquireDirBox.Text.Trim(),
            GetSelectedTag(AcquireLayoutCombo) ?? "artist_dir",
            GetSelectedTag(AcquireQualityCombo) ?? "lossless",
            GetSelectedTag(AcquireDupCombo) ?? "skip",
            AcquireEmbedTagsCheck.IsChecked == true,
            AcquireEmbedCoverCheck.IsChecked == true,
            AcquireEmbedLyricsCheck.IsChecked == true,
            AcquireLrcCheck.IsChecked == true,
            AcquireSaveAlbumCoverCheck.IsChecked == true);

        var res = await _services.ApiClient.SaveAcquireSettingsAsync(settings);
        NotifyFeedback(res.Message);
    }

    private async void OnNotifyAcquireScanClick(object sender, RoutedEventArgs e)
        => NotifyFeedback((await _services.ApiClient.TriggerAcquireScanAsync()).Message);

    private async void OnCommentsSettingToggled(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        CommentsCoverRow.Visibility = CommentsEnableSwitch.IsOn ? Visibility.Visible : Visibility.Collapsed;
        var res = await _services.ApiClient.SaveCommentsSettingsAsync(new CommentsSettingsModel(CommentsEnableSwitch.IsOn, CommentsCoverFallbackSwitch.IsOn));
        CommentsSettingSummaryText.Text = !CommentsEnableSwitch.IsOn ? "关" : (CommentsCoverFallbackSwitch.IsOn ? "开 · 含翻唱" : "开 · 仅原版");
        NotifyFeedback(res.Message);
    }

    // ==================== 设备与安全：缓存 / 这台设备 / HA / Webhook / 日志诊断 / 备份 / 密码 ====================

    private async void OnCacheLimitChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        if (!int.TryParse(GetSelectedTag(CacheLimitCombo), out var limitMb)) return;
        var res = await _services.ApiClient.SaveCacheLimitMbAsync(limitMb);
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private async void OnCacheSongsToggled(object sender, RoutedEventArgs e)
    {
        if (_isInitializing || sender is not ToggleSwitch sw) return;
        var on = sw.IsOn;
        // 同步两处“听过的歌留一份”开关
        _isInitializing = true;
        KeepOnlineSongSwitch.IsOn = on;
        AutoCacheOnlineSwitch.IsOn = on;
        _isInitializing = false;
        var res = await _services.ApiClient.SaveCacheSongsAsync(on);
        NotifyFeedback(res.Message);
    }

    private async void OnSongsPlaceChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var place = GetSelectedTag(SongsPlaceCombo) ?? "data";
        if (!await ConfirmAsync("切换「听过的歌」存放目录", "切换目录位置后，原来存的线上歌曲缓存会被清空并改存到新目录，确定继续吗？"))
        {
            await RefreshServerAdminAsync();
            return;
        }
        NotifyFeedback((await _services.ApiClient.SetStoragePlaceAsync("songs", place)).Message);
        await RefreshServerAdminAsync();
    }

    private async void OnTranscodePlaceChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var place = GetSelectedTag(TranscodePlaceCombo) ?? "data";
        if (!await ConfirmAsync("切换「转码文件」存放目录", "切换目录位置后，原来存的转码缓存会被清空并改存到新目录，确定继续吗？"))
        {
            await RefreshServerAdminAsync();
            return;
        }
        NotifyFeedback((await _services.ApiClient.SetStoragePlaceAsync("transcode", place)).Message);
        await RefreshServerAdminAsync();
    }

    private async void OnClearStoragePartClick(object sender, RoutedEventArgs e)
    {
        if (sender is not Button b || b.Tag is not string kind) return;
        if (!await ConfirmAsync("清空缓存", $"确定清空「{kind}」缓存吗？")) return;
        var res = await _services.ApiClient.ClearStoragePartAsync(kind);
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private async void OnSaveDeviceNameClick(object sender, RoutedEventArgs e)
    {
        var name = DeviceNameBox.Text.Trim();
        if (string.IsNullOrEmpty(name)) return;
        NotifyFeedback((await _services.ApiClient.SaveDeviceNameAsync(name)).Message);
    }

    private void OnThemePrefsChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var tm = _services.ThemeManager;
        var mode = GetSelectedTag(ThemeModeCombo) switch
        {
            "light" => ThemeModePreference.Light,
            "dark" => ThemeModePreference.Dark,
            _ => ThemeModePreference.System
        };
        var lightPreset = GetSelectedTag(LightThemeCombo) == "paper" ? ThemePreset.Paper : ThemePreset.Mist;
        var darkPreset = GetSelectedTag(DarkThemeCombo) == "obsidian" ? ThemePreset.Obsidian : ThemePreset.Night;
        if (tm.LightPreset == lightPreset && tm.DarkPreset == darkPreset && tm.Mode == mode) return;
        _services.MainWindow?.SetThemePreferences(mode, lightPreset, darkPreset);
        SyncThemeControlsFromManager();
    }

    private void OnBackdropChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var bd = GetSelectedTag(WindowBackdropCombo) switch
        {
            "mica" => WindowBackdropPreference.Mica,
            "solid" => WindowBackdropPreference.Solid,
            _ => WindowBackdropPreference.Acrylic
        };
        _services.MainWindow?.SetWindowBackdrop(bd);
    }

    private void OnWaterStageToggled(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        _services.SetWaterStageEnabled(WaterStageSwitch.IsOn);
    }

    private void OnCloseActionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        if (CloseActionCombo.SelectedItem is ComboBoxItem { Tag: string tag }) _services.CloseAction = tag;
    }

    private void OnGlobalHotkeysChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        _services.GlobalHotkeysEnabled = GlobalHotkeysCombo.SelectedIndex == 0;
        RenderShortcutTable();
    }

    private void OnResetShortcuts(object sender, RoutedEventArgs e)
    {
        _services.ResetShortcuts();
        _services.MainWindow?.ApplyShortcuts();
        RenderShortcutTable();
    }

    private async Task EditShortcutAsync(string id, string title)
    {
        var current = _services.BindingFor(id);
        var preview = new TextBlock { Text = current.Label, FontSize = 22, HorizontalAlignment = HorizontalAlignment.Center };
        var message = new TextBlock { Text = "按下新的组合键，例如 Ctrl + Shift + J", TextWrapping = TextWrapping.Wrap };
        var dialog = new ContentDialog
        {
            Title = title,
            XamlRoot = XamlRoot,
            Content = new StackPanel { Spacing = 18, Children = { preview, message } },
            CloseButtonText = "取消",
            PrimaryButtonText = "保存",
            IsPrimaryButtonEnabled = false
        };
        dialog.PreviewKeyDown += (_, args) =>
        {
            if (args.Key is VirtualKey.Escape or VirtualKey.Tab or VirtualKey.Enter) return;
            args.Handled = true;
            if (args.Key is VirtualKey.Control or VirtualKey.Menu or VirtualKey.Shift) return;
            static bool Held(VirtualKey key) => Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(key)
                .HasFlag(global::Windows.UI.Core.CoreVirtualKeyStates.Down);
            var mods = VirtualKeyModifiers.None;
            if (Held(VirtualKey.Control)) mods |= VirtualKeyModifiers.Control;
            if (Held(VirtualKey.Shift)) mods |= VirtualKeyModifiers.Shift;
            if (Held(VirtualKey.Menu)) mods |= VirtualKeyModifiers.Menu;
            current = new Shortcut(args.Key, mods);
            dialog.IsPrimaryButtonEnabled = current.Valid(id.StartsWith("global-"));
            preview.Text = current.Label;
            message.Text = dialog.IsPrimaryButtonEnabled ? "保存后立即生效" : "请按住 Ctrl 或 Alt，再按字母、数字、方向键、空格或功能键";
        };
        _services.MainWindow?.ApplyShortcuts(false);
        _services.Hotkeys?.SetEnabled(false);
        ContentDialogResult result;
        try { result = await dialog.ShowAsync(); }
        finally
        {
            _services.Hotkeys?.SetEnabled(_services.GlobalHotkeysEnabled);
            _services.MainWindow?.ApplyShortcuts();
        }
        if (result != ContentDialogResult.Primary) return;
        var error = _services.SaveShortcut(id, current);
        _services.MainWindow?.ApplyShortcuts();
        RenderShortcutTable();
        if (error.Length > 0) _services.MainWindow?.ShowToast(error);
    }

    private void RenderShortcutTable()
    {
        var p = _services.ThemeManager.CurrentPalette;
        var global = _services.GlobalHotkeysEnabled;
        ShortcutTable.Children.Clear();
        ShortcutTable.ColumnDefinitions.Clear();
        ShortcutTable.RowDefinitions.Clear();
        for (var c = 0; c < 2; c++)
            ShortcutTable.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        void Column(int col, string head, (string Id, string Name, Shortcut Default)[] list, bool dim)
        {
            var panel = new StackPanel { Spacing = 6, Opacity = dim ? 0.45 : 1 };
            panel.Children.Add(new TextBlock { Text = head, FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink3) });
            foreach (var (id, what, _) in list)
            {
                var row = new Grid { ColumnSpacing = 12 };
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                row.Children.Add(new TextBlock { Text = what, FontSize = 12.5, Foreground = new SolidColorBrush(p.Ink2), VerticalAlignment = VerticalAlignment.Center });
                var key = new Button
                {
                    MinWidth = col == 0 ? 110 : 148,
                    CornerRadius = new CornerRadius(7),
                    Padding = new Thickness(10, 5, 10, 5),
                    FontSize = 12,
                    Content = _services.BindingFor(id).Label
                };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(key, $"{head} {what} {key.Content}");
                key.Click += async (_, _) => await EditShortcutAsync(id, $"{head} · {what}");
                Grid.SetColumn(key, 1);
                row.Children.Add(key);
                panel.Children.Add(row);
            }
            Grid.SetColumn(panel, col);
            ShortcutTable.Children.Add(panel);
        }
        Column(0, "窗口内", Shortcut.Window, false);
        Column(1, global ? "全局" : "全局（已关闭）", Shortcut.Global, !global);
        var conflicts = global ? _services.Hotkeys?.Conflicts : null;
        HotkeyConflictText.Visibility = conflicts is { Count: > 0 } ? Visibility.Visible : Visibility.Collapsed;
        if (conflicts is { Count: > 0 })
            HotkeyConflictText.Text = $"{string.Join("、", conflicts)} 已被其他程序占用，点击对应按键可重新设置。";
    }

    private async void OnHaEnabledToggled(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        HaTokenPanel.Visibility = HomeAssistantSwitch.IsOn ? Visibility.Visible : Visibility.Collapsed;
        if (!HomeAssistantSwitch.IsOn) HaTokenOutputText.Text = string.Empty;
        var res = await _services.ApiClient.SaveHomeAssistantEnabledAsync(HomeAssistantSwitch.IsOn);
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private async void OnGenerateHaTokenClick(object sender, RoutedEventArgs e)
    {
        if (_lastSnap?.HomeAssistantHasToken == true)
        {
            if (!await ConfirmAsync("换新 Home Assistant 令牌", "生成新令牌后，旧令牌将立即失效。确定换新吗？")) return;
        }
        var (ok, token, msg) = await _services.ApiClient.GenerateHomeAssistantTokenAsync();
        if (ok && !string.IsNullOrEmpty(token))
        {
            HaTokenOutputText.Text = token;
            CopyToClipboard(token);
        }
        NotifyFeedback(msg);
        await RefreshServerAdminAsync();
    }

    private void OnHookProviderChanged(object sender, SelectionChangedEventArgs e)
    {
        if (HookTelegramGrid is null || HookAuthGrid is null || HookUrlBox is null) return;
        var provider = GetSelectedTag(HookProviderCombo) ?? "feishu";
        var isTg = provider == "telegram";
        var isSigned = provider is "feishu" or "dingtalk";
        HookTelegramGrid.Visibility = isTg ? Visibility.Visible : Visibility.Collapsed;
        HookAuthGrid.Visibility = isSigned ? Visibility.Visible : Visibility.Collapsed;
        HookUrlBox.Visibility = isTg ? Visibility.Collapsed : Visibility.Visible;
    }

    private async void OnPreviewHookTemplateClick(object sender, RoutedEventArgs e)
    {
        var provider = GetSelectedTag(HookProviderCombo) ?? "feishu";
        var isGeneric = string.Equals(provider, "generic", StringComparison.OrdinalIgnoreCase);
        var eventCombo = new ComboBox { Header = "事件类型", HorizontalAlignment = HorizontalAlignment.Stretch };
        var eventChoices = new (string Id, string Label)[]
        {
            ("song.started", "音箱开始播放 (song.started)"),
            ("song.finished", "音箱播放完毕 (song.finished)"),
            ("song.failed", "音箱播放失败 (song.failed)"),
            ("song.missing", "歌曲未找到 (song.missing)"),
            ("song.played", "发出播放请求 (song.played)"),
            ("list.synced", "歌单刷新成功 (list.synced)"),
            ("list.sync_failed", "歌单刷新失败 (list.sync_failed)"),
            ("command", "音箱听到口令 (command)")
        };
        foreach (var (eid, label) in eventChoices)
        {
            eventCombo.Items.Add(new ComboBoxItem { Content = label, Tag = eid });
        }
        eventCombo.SelectedIndex = 0;

        var tplBox = new TextBox
        {
            Header = isGeneric ? "JSON 模板（留空使用默认结构）" : "消息模板（支持 {{title}} / {{artist}} / {{device}} / {{message}}）",
            Text = _editingWebhookTemplates.TryGetValue("song.started", out var saved0) ? saved0 : "",
            PlaceholderText = isGeneric ? "{\"event\":\"{{event}}\",\"content\":\"{{message}}\"}" : "正在播放《{{title}}》- {{artist}}",
            AcceptsReturn = true,
            MinHeight = 90
        };
        eventCombo.SelectionChanged += (_, _) =>
        {
            var ev = GetSelectedTag(eventCombo) ?? "song.started";
            tplBox.Text = _editingWebhookTemplates.TryGetValue(ev, out var val) ? val : "";
        };

        var previewOut = new TextBlock { Text = "点击「渲染预览」由服务端实际渲染；点「应用模板」暂存并在保存推送目标时落盘。", TextWrapping = TextWrapping.Wrap, FontSize = 12, Foreground = new SolidColorBrush(_services.ThemeManager.CurrentPalette.Ink2) };
        var body = new StackPanel { Spacing = 10, MinWidth = 440 };
        body.Children.Add(eventCombo);
        body.Children.Add(tplBox);
        var btn = new Button { Content = "渲染预览", CornerRadius = new CornerRadius(8) };
        btn.Click += async (_, _) =>
        {
            var ev = GetSelectedTag(eventCombo) ?? "song.started";
            var kw = provider is "feishu" or "dingtalk" ? HookKeywordBox.Text.Trim() : "";
            var (ok, rendered, msg) = await _services.ApiClient.PreviewWebhookTemplateAsync(provider, ev, tplBox.Text, kw);
            previewOut.Text = ok ? rendered : msg;
        };
        body.Children.Add(btn);
        body.Children.Add(previewOut);
        var dlg = new ContentDialog
        {
            Title = $"消息模板编辑与预览（{provider}）",
            Content = body,
            PrimaryButtonText = "应用此事件模板",
            CloseButtonText = "关闭",
            XamlRoot = XamlRoot
        };
        if (await dlg.ShowAsync() == ContentDialogResult.Primary)
        {
            var ev = GetSelectedTag(eventCombo) ?? "song.started";
            if (string.IsNullOrWhiteSpace(tplBox.Text))
                _editingWebhookTemplates.Remove(ev);
            else
                _editingWebhookTemplates[ev] = tplBox.Text;
            NotifyFeedback($"已暂存 {ev} 的自定义消息模板，点击「{( _editingWebhookId is not null ? "保存修改" : "保存并添加推送" )}」生效。");
        }
    }

    private async void OnAddWebhookClick(object sender, RoutedEventArgs e)
    {
        var provider = GetSelectedTag(HookProviderCombo) ?? "feishu";
        var isEdit = !string.IsNullOrWhiteSpace(_editingWebhookId);
        var events = new List<string>();
        if (EvStartedCheck.IsChecked == true) events.Add("song.started");
        if (EvFinishedCheck.IsChecked == true) events.Add("song.finished");
        if (EvFailedCheck.IsChecked == true) events.Add("song.failed");
        if (EvMissingCheck.IsChecked == true) events.Add("song.missing");
        if (EvPlayedCheck.IsChecked == true) events.Add("song.played");
        if (EvListSyncedCheck.IsChecked == true) events.Add("list.synced");
        if (EvListSyncFailCheck.IsChecked == true) events.Add("list.sync_failed");
        if (EvCommandCheck.IsChecked == true) events.Add("command");
        if (events.Count == 0) { NotifyFeedback("请至少勾选一项订阅事件。"); return; }

        int? threadId = int.TryParse(HookTgThreadIdBox.Text.Trim(), out var tid) ? tid : null;
        if (provider == "telegram")
        {
            if (string.IsNullOrWhiteSpace(HookTgChatIdBox.Text) || (!isEdit && string.IsNullOrWhiteSpace(HookTgTokenBox.Password)))
            {
                NotifyFeedback(isEdit ? "请填写 Telegram 聊天 ID（Bot Token 留空则保持不变）。" : "请填写 Telegram Bot Token 和聊天 ID。");
                return;
            }
        }
        else if (!isEdit && string.IsNullOrWhiteSpace(HookUrlBox.Text))
        {
            NotifyFeedback("请填写 Webhook 地址。");
            return;
        }

        var isSigned = provider is "feishu" or "dingtalk";
        var res = await _services.ApiClient.SaveWebhookAsync(
            provider,
            HookNameBox.Text,
            HookUrlBox.Text,
            isSigned ? HookKeywordBox.Text : null,
            isSigned ? HookSecretBox.Password : null,
            HookTgTokenBox.Password,
            HookTgChatIdBox.Text,
            threadId,
            events,
            on: isEdit ? _editingWebhookEnabled : true,
            id: _editingWebhookId,
            templates: _editingWebhookTemplates.Count > 0 ? new Dictionary<string, string>(_editingWebhookTemplates) : null);
        NotifyFeedback(res.Message);
        if (res.Ok)
        {
            OnCancelEditWebhookClick(sender, e);
            await RefreshServerAdminAsync();
        }
    }

    private async void OnLogFilterChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        await LoadRuntimeLogsAsync();
    }

    private async void OnRefreshLogsClick(object sender, RoutedEventArgs e) => await LoadRuntimeLogsAsync();

    private void OnToggleLogStreamClick(object sender, RoutedEventArgs e)
    {
        if (_logStreamCts is not null)
        {
            StopLogStream();
            NotifyFeedback("已暂停运行日志实时跟随");
            return;
        }
        _logStreamCts = new CancellationTokenSource();
        var token = _logStreamCts.Token;
        LogStreamToggleBtn.Content = "暂停跟随";
        NotifyFeedback("已开启运行日志实时 SSE 跟随…");
        _ = Task.Run(async () =>
        {
            await _services.ApiClient.StreamLogsAsync(
                entry =>
                {
                    DispatcherQueue.TryEnqueue(() =>
                    {
                        if (!string.IsNullOrWhiteSpace(entry.Topic) && _knownLogTopics.Add(entry.Topic))
                        {
                            LogTopicCombo.Items.Add(new ComboBoxItem { Content = entry.Topic, Tag = entry.Topic });
                        }
                        if (!MatchesCurrentLogFilter(entry)) return;
                        _logEntries.Add(entry);
                        if (_logEntries.Count > 400) _logEntries.RemoveAt(0);
                        RenderStructuredLogs();
                    });
                },
                state =>
                {
                    DispatcherQueue.TryEnqueue(() =>
                    {
                        if (state == "connected" && _logStreamCts is not null)
                        {
                            LogStreamToggleBtn.Content = "暂停跟随";
                        }
                        else if (state == "reconnecting" && _logStreamCts is not null)
                        {
                            LogStreamToggleBtn.Content = "重连中（点此停止）";
                        }
                        else if (state == "stopped")
                        {
                            LogStreamToggleBtn.Content = "实时跟随";
                        }
                    });
                },
                token);
        }, token);
    }

    private bool MatchesCurrentLogFilter(LogEntryItem entry)
    {
        var level = GetSelectedTag(LogLevelCombo);
        if (!string.IsNullOrWhiteSpace(level) && !string.Equals(entry.Level, level, StringComparison.OrdinalIgnoreCase))
        {
            // 按最低日志级别过滤（debug < info < warn < error）
            static int Rank(string l) => l.ToLowerInvariant() switch
            {
                "debug" => 0,
                "info" => 1,
                "warn" => 2,
                "error" => 3,
                _ => 1
            };
            if (Rank(entry.Level) < Rank(level)) return false;
        }
        var topic = GetSelectedTag(LogTopicCombo);
        if (!string.IsNullOrWhiteSpace(topic) && !string.Equals(entry.Topic, topic, StringComparison.OrdinalIgnoreCase))
        {
            return false;
        }
        var q = LogQueryBox.Text.Trim();
        if (!string.IsNullOrWhiteSpace(q))
        {
            var hit = (entry.Message?.Contains(q, StringComparison.OrdinalIgnoreCase) ?? false) ||
                      (entry.Topic?.Contains(q, StringComparison.OrdinalIgnoreCase) ?? false) ||
                      (entry.AttrsSummary?.Contains(q, StringComparison.OrdinalIgnoreCase) ?? false);
            if (!hit) return false;
        }
        return true;
    }

    private void StopLogStream()
    {
        if (_logStreamCts is not null)
        {
            try { _logStreamCts.Cancel(); } catch { }
            _logStreamCts.Dispose();
            _logStreamCts = null;
        }
        if (LogStreamToggleBtn is not null) LogStreamToggleBtn.Content = "实时跟随";
    }

    private async Task LoadRuntimeLogsAsync()
    {
        var level = GetSelectedTag(LogLevelCombo);
        var topic = GetSelectedTag(LogTopicCombo);
        var q = LogQueryBox.Text.Trim();
        var detailed = await _services.ApiClient.GetLogsDetailedAsync(
            string.IsNullOrEmpty(level) ? null : level,
            string.IsNullOrEmpty(topic) ? null : topic,
            string.IsNullOrEmpty(q) ? null : q);

        // 动态补充服务端返回的 topics 下拉选项
        foreach (var tp in detailed.Topics)
        {
            if (!string.IsNullOrWhiteSpace(tp) && _knownLogTopics.Add(tp))
            {
                LogTopicCombo.Items.Add(new ComboBoxItem { Content = tp, Tag = tp });
            }
        }

        _logEntries.Clear();
        _logEntries.AddRange(detailed.Items);
        RenderStructuredLogs();
        NotifyFeedback(_logEntries.Count > 0 ? $"已加载 {_logEntries.Count} 条真实运行日志" : "日志查询完成（0 条）");
    }

    private void RenderStructuredLogs()
    {
        var p = _services.ThemeManager.CurrentPalette;
        RuntimeLogsListPanel.Children.Clear();
        if (_logEntries.Count == 0)
        {
            RuntimeLogsListPanel.Children.Add(new TextBlock
            {
                Text = _services.ApiClient.IsSandbox
                    ? "当前处于免登录演示模式，未连接真实服务端，暂无运行日志。"
                    : "未查到符合条件的服务端运行日志。",
                FontFamily = new FontFamily("Consolas"),
                FontSize = 11.5,
                Foreground = new SolidColorBrush(p.Ink3)
            });
            return;
        }
        foreach (var entry in _logEntries)
        {
            var e = entry;
            var lvlColor = e.Level.ToLowerInvariant() switch
            {
                "error" => p.Bad,
                "warn" => global::Windows.UI.Color.FromArgb(255, 214, 152, 54),
                "debug" => p.Ink3,
                _ => p.Stone
            };
            var attrsPart = string.IsNullOrWhiteSpace(e.AttrsSummary) ? "" : $"  [{e.AttrsSummary}]";
            var fullLine = $"[{e.Time}] {e.Level.ToUpperInvariant(),-5} {e.Topic,-12} {e.Message}{attrsPart}";

            var linePanel = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
            linePanel.Children.Add(new TextBlock { Text = e.Time, FontFamily = new FontFamily("Consolas"), FontSize = 11, Foreground = new SolidColorBrush(p.Ink3) });
            linePanel.Children.Add(new TextBlock { Text = e.Level.ToUpperInvariant(), FontFamily = new FontFamily("Consolas"), FontSize = 11, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, Foreground = new SolidColorBrush(lvlColor) });
            if (!string.IsNullOrWhiteSpace(e.Topic))
            {
                linePanel.Children.Add(new TextBlock { Text = e.Topic, FontFamily = new FontFamily("Consolas"), FontSize = 11, Foreground = new SolidColorBrush(p.Ink2) });
            }
            linePanel.Children.Add(new TextBlock { Text = e.Message + attrsPart, FontFamily = new FontFamily("Consolas"), FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink), TextWrapping = TextWrapping.Wrap });

            var rowBtn = new Button
            {
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Left,
                Padding = new Thickness(4, 2, 4, 2),
                Background = new SolidColorBrush(Colors.Transparent),
                BorderThickness = new Thickness(0),
                Content = linePanel
            };
            rowBtn.Click += (_, _) =>
            {
                CopyToClipboard(fullLine);
                NotifyFeedback("已复制该条日志到剪贴板");
            };
            RuntimeLogsListPanel.Children.Add(rowBtn);
        }
    }

    private void OnCopyLogsClick(object sender, RoutedEventArgs e)
    {
        var text = string.Join("\n", _logEntries.Select(x =>
            $"[{x.Time}] {x.Level.ToUpperInvariant(),-5} {x.Topic,-12} {x.Message}" +
            (string.IsNullOrWhiteSpace(x.AttrsSummary) ? "" : $"  [{x.AttrsSummary}]")));
        CopyToClipboard(string.IsNullOrEmpty(text) ? RuntimeLogsText.Text : text);
        NotifyFeedback("已复制运行日志到剪贴板");
    }

    private void OnOpenLocalDiagClick(object sender, RoutedEventArgs e)
        => _services.MainWindow?.NavigateToSection("console", "diagnostics");

    private async void OnExportLocalDiagClick(object sender, RoutedEventArgs e)
    {
        var saved = await SaveTextFileAsync($"trackferry-诊断-{DateTime.Now:yyyyMMdd-HHmm}.txt", ".txt", DiagnosticsPage.BuildExport(_services));
        if (saved is not null)
        {
            LocalDiagSummaryText.Text = $"已导出到 {saved}";
            NotifyFeedback($"诊断日志已保存：{saved}");
        }
    }

    private async void OnDownloadDiagClick(object sender, RoutedEventArgs e)
    {
        var (ok, content, msg) = await _services.ApiClient.DownloadDiagnosticsAsync();
        if (!ok) { NotifyFeedback(msg); return; }
        // 5.1：Go /api/diagnostics 返回 JSON，保存为 .json
        var saved = await SaveTextFileAsync($"trackferry-diagnostics-{DateTime.Now:yyyyMMdd-HHmm}.json", ".json", content);
        NotifyFeedback(saved is not null ? $"诊断包已保存：{saved}" : msg);
    }

    private async void OnExportBackupClick(object sender, RoutedEventArgs e)
    {
        var opts = new ConfigExportOptionsModel(
            ExportSettingsCheck.IsChecked == true,
            ExportDevicesCheck.IsChecked == true,
            ExportSubsonicCheck.IsChecked == true,
            ExportAlarmsCheck.IsChecked == true,
            ExportCredentialsCheck.IsChecked == true);
        if (opts.Credentials)
        {
            if (!await ConfirmAsync("导出包含敏感凭据的备份", "该备份将包含小米/曲库/Subsonic 账号凭据，请勿外传给他人。确认导出吗？")) return;
        }
        var (ok, json, msg) = await _services.ApiClient.ExportConfigBackupAsync(opts);
        if (!ok) { NotifyFeedback(msg); return; }
        var saved = await SaveTextFileAsync($"trackferry-backup-{DateTime.Now:yyyyMMdd-HHmm}.json", ".json", json);
        if (saved is not null) BackupSummaryText.Text = $"已导出 ({DateTime.Now:HH:mm})";
        NotifyFeedback(saved is not null ? $"配置备份已保存：{saved}" : msg);
    }

    private async void OnImportBackupClick(object sender, RoutedEventArgs e)
    {
        var hwnd = _services.MainWindow is not null ? WindowNative.GetWindowHandle(_services.MainWindow) : IntPtr.Zero;
        if (hwnd == IntPtr.Zero) return;
        var picker = new FileOpenPicker();
        InitializeWithWindow.Initialize(picker, hwnd);
        picker.FileTypeFilter.Add(".json");
        var file = await picker.PickSingleFileAsync();
        if (file is null) return;

        // 5.2：4 MB 大小校验
        var fi = new FileInfo(file.Path);
        if (fi.Length > 4L * 1024 * 1024)
        {
            NotifyFeedback("备份文件超过 4 MB 上限，请确认选择了正确的 TrackFerry 备份 JSON。");
            return;
        }

        var json = await File.ReadAllTextAsync(file.Path);
        var (ok, report, msg) = await _services.ApiClient.ImportConfigBackupAsync(json, dryRun: true);
        if (!ok || report is null) { NotifyFeedback(msg); return; }

        var palette = _services.ThemeManager.CurrentPalette;
        var panel = new StackPanel { Spacing = 8, MinWidth = 420 };
        panel.Children.Add(new TextBlock { Text = msg, TextWrapping = TextWrapping.Wrap, FontSize = 13, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });

        var detailLines = new List<string>
        {
            $"通用设置：{report.AppliedSettings} 项" + (report.SkippedSettings is { Count: > 0 } ? $"（跳过 {report.SkippedSettings.Count} 项）" : ""),
            $"匹配音箱：{string.Join("、", report.AppliedDevices.DefaultIfEmpty("无"))}",
            $"跳过音箱：{string.Join("、", report.SkippedDevices.DefaultIfEmpty("无"))}",
            $"Subsonic：已应用 {report.AppliedSubsonic?.Count ?? 0} 台" + (report.PendingSubsonic is { Count: > 0 } ? $"，待配 {string.Join("、", report.PendingSubsonic)}" : ""),
            $"音乐闹钟：{report.ImportedAlarms.Count} 个（导入后默认关闭以防误响）" + (report.SkippedAlarms is { Count: > 0 } ? $"，跳过 {report.SkippedAlarms.Count} 个" : "")
        };
        panel.Children.Add(new TextBlock
        {
            Text = string.Join("\n", detailLines),
            TextWrapping = TextWrapping.Wrap,
            FontSize = 12,
            Foreground = new SolidColorBrush(palette.Ink2)
        });

        var credChk = new CheckBox
        {
            Content = $"同时恢复加密凭据（{string.Join("、", report.CredentialItems)}）",
            Visibility = report.HasCredentials ? Visibility.Visible : Visibility.Collapsed
        };
        panel.Children.Add(credChk);

        // 5.2：跨机改写 Subsonic 内网地址映射（优先按数组 SubsonicUrlRefs 展示名称与原地址）
        var urlBoxes = new Dictionary<string, TextBox>(StringComparer.Ordinal);
        if (report.SubsonicUrlRefs is { Count: > 0 } || report.SubsonicUrls is { Count: > 0 })
        {
            var mapPanel = new StackPanel { Spacing = 6, Visibility = Visibility.Collapsed };
            mapPanel.Children.Add(new TextBlock { Text = "跨机迁移可按需改写 Subsonic 服务器地址：", FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink3) });
            if (report.SubsonicUrlRefs is { Count: > 0 })
            {
                foreach (var r in report.SubsonicUrlRefs)
                {
                    var box = new TextBox { Header = $"{r.Name}（原地址：{r.Url}）", Text = r.Url };
                    urlBoxes[r.Id] = box;
                    mapPanel.Children.Add(box);
                }
            }
            else if (report.SubsonicUrls is { Count: > 0 })
            {
                foreach (var kv in report.SubsonicUrls)
                {
                    var box = new TextBox { Header = $"原地址：{kv.Value}", Text = kv.Value };
                    urlBoxes[kv.Key] = box;
                    mapPanel.Children.Add(box);
                }
            }
            credChk.Checked += (_, _) => mapPanel.Visibility = Visibility.Visible;
            credChk.Unchecked += (_, _) => mapPanel.Visibility = Visibility.Collapsed;
            panel.Children.Add(mapPanel);
        }

        var dlg = new ContentDialog
        {
            Title = "确认导入配置备份",
            Content = new ScrollViewer { MaxHeight = 420, Content = panel },
            PrimaryButtonText = "立即恢复",
            CloseButtonText = "取消",
            XamlRoot = XamlRoot
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return;

        Dictionary<string, string>? urlMap = null;
        if (credChk.IsChecked == true && urlBoxes.Count > 0)
        {
            urlMap = urlBoxes.ToDictionary(kv => kv.Key, kv => kv.Value.Text.Trim());
        }
        var apply = await _services.ApiClient.ImportConfigBackupAsync(json, dryRun: false, credChk.IsChecked == true, urlMap);
        var finalMsg = apply.Message;
        if (apply.Ok && apply.Report is { } appliedRep)
        {
            if (appliedRep.RestoredCreds is { Count: > 0 })
            {
                finalMsg += $"（已恢复凭据：{string.Join("、", appliedRep.RestoredCreds)}）";
            }
            if (appliedRep.RestartRecommended)
            {
                finalMsg += " 请重启 TrackFerry 服务以使新凭据生效。";
            }
        }
        NotifyFeedback(finalMsg);
        if (apply.Ok) await RefreshServerAdminAsync();
    }

    private async void OnChangePasswordClick(object sender, RoutedEventArgs e)
    {
        if (NewPasswordBox.Password.Length < 8) { NotifyFeedback("新密码长度不能少于 8 位"); return; }
        var res = await _services.ApiClient.ChangeAdminPasswordAsync(CurPasswordBox.Password, NewPasswordBox.Password);
        if (res.Ok)
        {
            CurPasswordBox.Password = string.Empty;
            NewPasswordBox.Password = string.Empty;
        }
        NotifyFeedback(res.Message);
    }

    private async void OnLogoutServerClick(object sender, RoutedEventArgs e)
    {
        if (_services.IsLocalPlayer && _services.LiveApiClient is { } client)
        {
            _services.HandleTokenRevoked("已退出登录");
            await client.LogoutDeviceAsync();
            return;
        }
        NotifyFeedback((await _services.ApiClient.LogoutAsync()).Message);
    }

    private async void OnSaveUpdateProxyClick(object sender, RoutedEventArgs e)
        => NotifyFeedback((await _services.ApiClient.SaveUpdateProxyAsync(UpdateProxyBox.Text)).Message);

    private async void OnClearUpdateProxyClick(object sender, RoutedEventArgs e)
    {
        UpdateProxyBox.Text = string.Empty;
        NotifyFeedback((await _services.ApiClient.SaveUpdateProxyAsync("")).Message);
    }

    private async void OnCheckUpdateClick(object sender, RoutedEventArgs e)
    {
        await _services.NativeUpdates.RefreshAsync(checkRemote: _services.CanSettings);
        if (_services.NativeUpdates.Status is not null)
        {
            RenderNativeUpdateVersion();
            return;
        }
        if (!_services.CanSettings) return;
        NotifyFeedback((await _services.ApiClient.CheckUpdateAsync()).Message);
        await RefreshServerAdminAsync();
    }

    private async void OnInstallUpdateClick(object sender, RoutedEventArgs e)
    {
        if (!_services.CanSettings) return;
        if (_services.NativeUpdates.Status is { } status)
        {
            var text = $"{status.Server.Current} → {status.Server.Latest}\n\n更新时音乐服务会中断约半分钟，音箱正在播放的会停一下。";
            var confirmation = new TextBlock { Text = text, TextWrapping = TextWrapping.Wrap };
            var panel = new StackPanel { Spacing = 12 };
            panel.Children.Add(confirmation);
            if (status.Server.Notes is { Length: > 0 } markdown)
            {
                var notes = new TextBlock { TextWrapping = TextWrapping.Wrap };
                MainWindow.RenderUpdateMarkdown(notes, markdown, 6);
                panel.Children.Add(new ScrollViewer { Content = notes, MaxHeight = 220 });
            }
            var dialog = AccountDialog("更新服务端", panel, _services.ThemeManager.CurrentPalette);
            dialog.PrimaryButtonText = "开始更新";
            dialog.CloseButtonText = "稍后";
            if (await dialog.ShowAsync() == ContentDialogResult.Primary)
                await _services.NativeUpdates.InstallServerAsync();
            RenderNativeUpdateVersion();
            return;
        }
        var ver = _lastSnap?.LatestVersion ?? "新版本";
        var runningVer = _lastSnap?.CurrentVersion ?? "";
        if (!await ConfirmAsync($"安装服务端更新 {ver}", $"服务端将先备份数据库，再下载并换上 {ver} 后自动重启，期间正在放的歌会停。新版本起不来时自动退回。确定立即安装吗？")) return;
        var res = await _services.ApiClient.InstallServerUpdateAsync();
        NotifyFeedback(res.Message);
        if (res.Ok)
        {
            StartUpdatePoll(runningVer, ver);
        }
    }

    private void StartUpdatePoll(string runningVersion, string targetVersion)
    {
        StopUpdatePoll();
        _updatePollCts = new CancellationTokenSource();
        var token = _updatePollCts.Token;
        UpdateInstallProgressText.Visibility = Visibility.Visible;
        UpdateInstallProgressText.Text = $"正在下载 {targetVersion}…";
        InstallUpdateBtn.IsEnabled = false;

        _ = Task.Run(async () =>
        {
            var started = DateTimeOffset.UtcNow;
            while (!token.IsCancellationRequested && (DateTimeOffset.UtcNow - started).TotalMinutes < 30)
            {
                await Task.Delay(1200, token).ContinueWith(_ => { });
                if (token.IsCancellationRequested) break;
                var poll = await _services.ApiClient.PollUpdateStatusAsync(token);
                if (poll is null)
                {
                    DispatcherQueue.TryEnqueue(() => UpdateInstallProgressText.Text = "服务端正在重启，等待恢复连接…");
                    continue;
                }
                if (!string.IsNullOrWhiteSpace(runningVersion) &&
                    !string.IsNullOrWhiteSpace(poll.CurrentVersion) &&
                    !string.Equals(poll.CurrentVersion, runningVersion, StringComparison.OrdinalIgnoreCase))
                {
                    DispatcherQueue.TryEnqueue(async () =>
                    {
                        UpdateInstallProgressText.Text = $"服务端已成功升级至 {poll.CurrentVersion}！";
                        InstallUpdateBtn.IsEnabled = true;
                        StopUpdatePoll();
                        await RefreshServerAdminAsync();
                    });
                    return;
                }
                if (!string.IsNullOrWhiteSpace(poll.InstallError))
                {
                    DispatcherQueue.TryEnqueue(() =>
                    {
                        UpdateInstallProgressText.Text = $"更新失败：{poll.InstallError}";
                        InstallUpdateBtn.IsEnabled = true;
                        StopUpdatePoll();
                    });
                    return;
                }
                if (!poll.Installing && !string.IsNullOrWhiteSpace(poll.FailedVersion))
                {
                    DispatcherQueue.TryEnqueue(() =>
                    {
                        UpdateInstallProgressText.Text = $"{poll.FailedVersion} 启动失败，服务端已自动退回 {runningVersion}。";
                        InstallUpdateBtn.IsEnabled = true;
                        StopUpdatePoll();
                    });
                    return;
                }
                var pct = poll.TotalBytes > 0 && poll.DoneBytes > 0
                    ? (int)Math.Clamp(poll.DoneBytes * 100 / poll.TotalBytes, 0, 99)
                    : 0;
                DispatcherQueue.TryEnqueue(() => UpdateInstallProgressText.Text = FormatInstallPhaseText(poll.Phase, pct));
            }
        }, token);
    }

    private void StopUpdatePoll()
    {
        if (_updatePollCts is not null)
        {
            try { _updatePollCts.Cancel(); } catch { }
            _updatePollCts.Dispose();
            _updatePollCts = null;
        }
    }

    private static string FormatInstallPhaseText(string? phase, int pct) => phase switch
    {
        "restart" => "正在重启服务端以应用新版本…",
        "check" => "正在校验更新包完整性…",
        _ => pct > 0 ? $"正在下载更新包 {pct}%…" : "正在准备下载更新包…"
    };

    private async void OnUpdateEarlyToggled(object sender, RoutedEventArgs e)
    {
        if (_isInitializing) return;
        var res = await _services.ApiClient.SetEarlyUpdateChannelAsync(UpdateEarlySwitch.IsOn);
        NotifyFeedback(res.Message);
        await RefreshServerAdminAsync();
    }

    private async void OnAdminLoginDialogClick(object sender, RoutedEventArgs e)
    {
        var pwdBox = new PasswordBox { Header = "TrackFerry 管理员密码", PlaceholderText = "输入管理员密码以解锁服务端管理设置" };
        var dlg = new ContentDialog
        {
            Title = "管理员会话登录",
            Content = pwdBox,
            PrimaryButtonText = "登录",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = XamlRoot
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return;
        var res = await _services.LoginAdminSessionAsync(pwdBox.Password);
        NotifyFeedback(res.Message);
        if (res.Ok) await RefreshServerAdminAsync();
    }

    private void OnClientLanQualityChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var tag = GetSelectedTag(ClientLanQualityCombo) ?? "original";
        var q = tag switch
        {
            "320" => AudioQuality.High320,
            "192" => AudioQuality.Standard192,
            "128" => AudioQuality.Low128,
            _ => AudioQuality.Original
        };
        var saved = _services.LoadSavedServerConfig();
        if (saved is not null)
        {
            var updated = saved with { LanQuality = q };
            _services.SaveServerConfig(updated);
            _services.RouteManager.Configure(updated);
            _services.CoreRepository.ConfigureServer(updated);
        }
        NotifyFeedback($"在家音质已设为：{(tag == "original" ? "原文件" : tag + "k")}");
    }

    private void OnClientWanQualityChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_isInitializing) return;
        var tag = GetSelectedTag(ClientWanQualityCombo) ?? "320";
        var q = tag switch
        {
            "original" => AudioQuality.Original,
            "320" => AudioQuality.High320,
            "128" => AudioQuality.Low128,
            _ => AudioQuality.Standard192
        };
        var saved = _services.LoadSavedServerConfig();
        if (saved is not null)
        {
            var updated = saved with { WanQuality = q };
            _services.SaveServerConfig(updated);
            _services.RouteManager.Configure(updated);
            _services.CoreRepository.ConfigureServer(updated);
        }
        NotifyFeedback($"在外音质已设为：{(tag == "original" ? "原文件" : tag + "k")}");
    }

    private void OnAcquirePreviewInputsChanged(object sender, SelectionChangedEventArgs e) => UpdateAcquirePathPreview();
    private void OnAcquirePreviewTextChanged(object sender, TextChangedEventArgs e) => UpdateAcquirePathPreview();

    private void UpdateAcquirePathPreview()
    {
        if (AcquirePathPreviewText is null) return;
        var root = _acquirePlaces.ElementAtOrDefault(Math.Max(0, AcquirePlaceCombo.SelectedIndex))?.Root;
        if (string.IsNullOrWhiteSpace(root)) root = "/music";
        var sub = AcquireDirBox?.Text.Trim().Trim('/') ?? "";
        var layout = GetSelectedTag(AcquireLayoutCombo) ?? "artist_dir";
        var rel = layout switch
        {
            "flat" => "周杰伦 - 晴天.flac",
            "title_first" => "晴天 - 周杰伦.flac",
            "nested" => "周杰伦/叶惠美/周杰伦 - 晴天.flac",
            "track_nested" => "周杰伦/叶惠美/03 - 晴天.flac",
            _ => "周杰伦/周杰伦 - 晴天.flac"
        };
        var prefix = string.IsNullOrEmpty(sub) ? root.TrimEnd('/') : $"{root.TrimEnd('/')}/{sub}";
        AcquirePathPreviewText.Text = $"路径示例：{prefix}/{rel}";
    }

    private async void OnRefreshAcquireTasksClick(object sender, RoutedEventArgs e) => await RefreshAcquireTasksAsync();

    private async Task RefreshAcquireTasksAsync()
    {
        if (AcquireTasksStack is null || AcquireQueueTitleText is null) return;
        var tasks = await _services.ApiClient.GetAcquireTasksAsync();
        var failedCount = tasks.Count(t => string.Equals(t.State, "failed", StringComparison.OrdinalIgnoreCase));
        AcquireQueueTitleText.Text = failedCount > 0
            ? $"转存任务队列（{tasks.Count} 条 · {failedCount} 条失败）"
            : $"转存任务队列（{tasks.Count} 条）";
        AcquireTasksStack.Children.Clear();
        var p = _services.ThemeManager.CurrentPalette;
        if (tasks.Count == 0)
        {
            AcquireTasksStack.Children.Add(new TextBlock { Text = "当前暂无转存任务。", FontSize = 11.5, Foreground = new SolidColorBrush(p.Ink3) });
            return;
        }
        foreach (var t in tasks.Take(20))
        {
            var item = t;
            var row = new Grid { ColumnSpacing = 10 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var info = new StackPanel { Spacing = 1 };
            var failed = string.Equals(item.State, "failed", StringComparison.OrdinalIgnoreCase);
            var head = string.IsNullOrWhiteSpace(item.Artist) ? item.Title : $"{item.Title} · {item.Artist}";
            info.Children.Add(new TextBlock { Text = $"{head}　{AcquireStatusLabel(item.State)}", FontSize = 12, Foreground = new SolidColorBrush(p.Ink), TextTrimming = TextTrimming.CharacterEllipsis });
            if (!string.IsNullOrWhiteSpace(item.Error))
            {
                info.Children.Add(new TextBlock { Text = failed ? $"原因：{item.Error}" : item.Error, FontSize = 11, Foreground = new SolidColorBrush(failed ? p.Bad : p.Ink3), TextWrapping = TextWrapping.Wrap });
            }
            row.Children.Add(info);
            if (string.Equals(item.State, "failed", StringComparison.OrdinalIgnoreCase))
            {
                var retryBtn = new Button { Content = "重试", CornerRadius = new CornerRadius(6), Padding = new Thickness(8, 2, 8, 2), FontSize = 11 };
                retryBtn.Click += async (_, _) =>
                {
                    NotifyFeedback((await _services.ApiClient.RetryAcquireTasksAsync(item.Id)).Message);
                    await RefreshAcquireTasksAsync();
                };
                Grid.SetColumn(retryBtn, 1);
                row.Children.Add(retryBtn);
            }
            AcquireTasksStack.Children.Add(row);
        }
    }

    /// <summary>转存状态的中文，和网页一致。</summary>
    private static string AcquireStatusLabel(string? status) => status switch
    {
        "queued" => "排队中",
        "downloading" => "转存中",
        "tagging" => "写标签",
        "scanning" => "同步曲库",
        "done" => "已入库",
        "existed" => "曲库已有",
        "failed" => "没下成",
        _ => status ?? "",
    };

    private async void OnRetryAllAcquireTasksClick(object sender, RoutedEventArgs e)
    {
        NotifyFeedback((await _services.ApiClient.RetryAcquireTasksAsync()).Message);
        await RefreshAcquireTasksAsync();
    }

    private async void OnClearAcquireTasksClick(object sender, RoutedEventArgs e)
    {
        NotifyFeedback((await _services.ApiClient.ClearAcquireTasksAsync()).Message);
        await RefreshAcquireTasksAsync();
    }

    private static bool IsValidHhMm(string text)
    {
        if (string.IsNullOrWhiteSpace(text) || text.Length != 5 || text[2] != ':') return false;
        return int.TryParse(text[..2], out var h) && int.TryParse(text[3..], out var m) && h is >= 0 and <= 23 && m is >= 0 and <= 59;
    }

    private void OnOpenPartnersClick(object sender, RoutedEventArgs e)
        => _services.MainWindow?.NavigateToSection("console", "partners:settings");

    private void ArrangeLibraries(string[]? enabled)
    {
        (string Kind, string Name, Expander Card)[] cards = [
            ("feiniu", "飞牛音乐", FeiniuLibrary), ("navidrome", "Navidrome", NavidromeLibrary), ("jellyfin", "Jellyfin", JellyfinLibrary),
            ("emby", "Emby", EmbyLibrary), ("files", "音乐文件夹", FilesLibrary)
        ];
        var other = new List<string>();
        var insertAt = 1;
        foreach (var (kind, name, card) in cards)
        {
            var hidden = enabled is { Length: > 0 } && !enabled.Contains(kind);
            if (hidden) other.Add(name);
            var parent = hidden ? OtherLibraries : SecLibrary;
            var position = hidden ? other.Count - 1 : insertAt++;
            if (parent.Children.IndexOf(card) == position) continue;
            if (SecLibrary.Children.Contains(card)) SecLibrary.Children.Remove(card);
            else OtherLibraries.Children.Remove(card);
            parent.Children.Insert(position, card);
        }
        LibraryOrderExpander.Visibility = enabled is { Length: >= 2 } ? Visibility.Visible : Visibility.Collapsed;
        MoreLibraries.Visibility = other.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        OtherLibrariesNames.Text = string.Join("、", other);
        OtherLibrariesCount.Text = $"{other.Count} 个未启用";
        if (other.Count == 0) _moreLibrariesOpen = false;
        UpdateLibraryToggle();
    }

    private void UpdateLibraryToggle()
    {
        OtherLibraries.Visibility = _moreLibrariesOpen ? Visibility.Visible : Visibility.Collapsed;
        OtherLibrariesTitle.Text = _moreLibrariesOpen ? "收起其他曲库" : "更多曲库";
        OtherLibrariesArrow.Glyph = _moreLibrariesOpen ? "\uE70E" : "\uE70D";
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(MoreLibraries, $"{OtherLibrariesTitle.Text}，{OtherLibrariesCount.Text}");
    }

    private void OnMoreLibrariesClick(object sender, RoutedEventArgs e)
    {
        _moreLibrariesOpen = !_moreLibrariesOpen;
        UpdateLibraryToggle();
    }

    private void OnLocalCacheClick(object sender, RoutedEventArgs e) => _services.MainWindow?.NavigateToSection("downloads");

    private void HighlightSection(MenuFlyoutItem item)
    {
        if (SectionPicker.Content as string != item.Text) SectionPicker.Content = item.Text;
    }

    private void OnSettingsViewChanged(object sender, ScrollViewerViewChangedEventArgs e)
    {
        if (!IsLoaded || SettingsScroll.Content is not UIElement content) return;
        (MenuFlyoutItem Tab, FrameworkElement Section)[] sections = [
            (NavLibraryBtn, SecLibrary), (NavPlayBtn, SecPlay), (NavXiaomiBtn, SecXiaomi),
            (NavFindBtn, SecFind), (NavDeviceBtn, SecDevice), (NavAboutBtn, SecAbout)
        ];
        var active = sections.LastOrDefault(item => item.Section.Visibility == Visibility.Visible &&
            item.Section.TransformToVisual(content).TransformPoint(default).Y <= SettingsScroll.VerticalOffset + 24);
        if (SettingsScroll.ScrollableHeight > 0 && SettingsScroll.VerticalOffset >= SettingsScroll.ScrollableHeight - 1)
            HighlightSection(NavAboutBtn);
        else if (active.Tab != null) HighlightSection(active.Tab);
    }

    private void OnJumpSectionClick(object sender, RoutedEventArgs e)
    {
        if (sender is not MenuFlyoutItem btn || btn.Tag is not string key) return;
        HighlightSection(btn);
        FrameworkElement? target = key switch
        {
            "library" => SecLibrary,
            "play" => SecPlay,
            "xiaomi" => SecXiaomi,
            "find" => SecFind,
            "device" => SecDevice,
            "about" => SecAbout,
            _ => null
        };
        if (target is null) return;
        var transform = target.TransformToVisual((UIElement)SettingsScroll.Content);
        var pt = transform.TransformPoint(new global::Windows.Foundation.Point(0, 0));
        SettingsScroll.ChangeView(null, Math.Max(0, pt.Y - 12), null);
    }

    // ==================== 辅助工具 ====================

    private void NotifyFeedback(string msg)
    {
        StatusFeedbackText.Text = msg;
        _services.MainWindow?.ShowToast(msg);
    }

    private async Task<bool> ConfirmAsync(string title, string message)
    {
        var root = XamlRoot ?? Content?.XamlRoot ?? _services.MainWindow?.Content?.XamlRoot;
        if (root is null)
        {
            NotifyFeedback("无法弹出确认窗口，请稍后重试。");
            return false;
        }
        try
        {
            var dlg = new ContentDialog
            {
                Title = title,
                Content = new TextBlock { Text = message, TextWrapping = TextWrapping.Wrap },
                PrimaryButtonText = "确定",
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Close,
                XamlRoot = root
            };
            return await dlg.ShowAsync() == ContentDialogResult.Primary;
        }
        catch (Exception ex)
        {
            NotifyFeedback($"确认窗口打开失败：{ex.Message}");
            return false;
        }
    }

    private async Task<string?> SaveTextFileAsync(string suggestedName, string ext, string content)
    {
        var hwnd = _services.MainWindow is not null ? WindowNative.GetWindowHandle(_services.MainWindow) : IntPtr.Zero;
        if (hwnd == IntPtr.Zero) return null;
        var picker = new FileSavePicker { SuggestedFileName = suggestedName };
        InitializeWithWindow.Initialize(picker, hwnd);
        picker.FileTypeChoices.Add(ext.ToUpperInvariant().TrimStart('.'), new List<string> { ext });
        var file = await picker.PickSaveFileAsync();
        if (file is null) return null;
        await File.WriteAllTextAsync(file.Path, content);
        return file.Path;
    }

    private static void CopyToClipboard(string text)
    {
        var dp = new global::Windows.ApplicationModel.DataTransfer.DataPackage();
        dp.SetText(text);
        global::Windows.ApplicationModel.DataTransfer.Clipboard.SetContent(dp);
    }

    private static string? GetSelectedTag(ComboBox cb)
        => (cb.SelectedItem as ComboBoxItem)?.Tag as string;

    private static void SelectComboByTag(ComboBox cb, string tag)
    {
        for (var i = 0; i < cb.Items.Count; i++)
        {
            if (cb.Items[i] is ComboBoxItem ci && string.Equals(ci.Tag as string, tag, StringComparison.OrdinalIgnoreCase))
            {
                cb.SelectedIndex = i;
                return;
            }
        }
    }

    private static string FormatBytes(long bytes)
    {
        if (bytes >= 1024L * 1024 * 1024) return $"{bytes / (1024.0 * 1024 * 1024):0.##} GB";
        if (bytes >= 1024L * 1024) return $"{bytes / (1024.0 * 1024):0.#} MB";
        if (bytes >= 1024L) return $"{bytes / 1024.0:0.#} KB";
        return $"{bytes} B";
    }
}
