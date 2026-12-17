using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;
using Windows.UI;

namespace TrackFerry.Desktop.Pages;

public sealed partial class SpeakersPage
{
    private sealed record StereoRouteSpec(string Value, string Title, string Method, string Hint, string? Badge = null);

    private static readonly StereoRouteSpec[] StereoRoutes =
    {
        new("url", "直推地址", "player_play_url", "小爱 Pro（LX06）、Sound / Sound Pro 等立体声常用", "推荐先试"),
        new("music_type", "音乐模式", "player_play_music · MUSIC", "带正式音乐标识，部分固件可启用灯效与更稳播控"),
        new("music", "标准模式", "player_play_music", "默认单机接管接口，适合作为对照排查")
    };

    private static string StereoRouteDisplay(string playApi)
    {
        var spec = StereoRoutes.FirstOrDefault(r => r.Value == playApi);
        return spec is null ? "未实测" : $"{spec.Title}（{spec.Method}）";
    }

    private static string StereoRunOutcomeLabel(string outcome) => outcome switch
    {
        "running" => "试听测试中…",
        "confirmed" or "fetched" => "音箱已取流，请听双边是否同时出声",
        "dispatched" => "已下发，未确认取流",
        "failed" => "推送失败",
        "cancelled" => "已被新测试取代",
        _ => outcome
    };

    private (string Text, bool Active)? GetStereoRoleBadge(string deviceId)
    {
        foreach (var pair in _stereoPairs)
        {
            if (pair.LeadDeviceId == deviceId)
                return (pair.Verified ? $"立体声 · 主推（{pair.Name}）" : $"立体声 · 待确认（{pair.Name}）", pair.Verified);
            if (pair.PeerDeviceId == deviceId)
                return (pair.Verified ? $"立体声 · 跟随「{pair.LeadName}」" : $"立体声 · 待确认（{pair.Name}）", pair.Verified);
        }
        return null;
    }

    private static void ApplyPrimaryButtonStyle(Button btn)
    {
        if (Application.Current.Resources.TryGetValue("TfPrimaryButtonStyle", out var styleObj) && styleObj is Style style)
        {
            btn.Style = style;
        }
    }

    private void RenderStereoPairsSection(Design.TrackFerryPalette palette)
    {
        StereoPairsSectionStack.Children.Clear();
        var present = _speakers.Where(s => s.InAccount).ToList();
        if (present.Count < 2 && _stereoPairs.Count == 0) return;

        var occupied = new HashSet<string>();
        foreach (var p in _stereoPairs)
        {
            occupied.Add(p.LeadDeviceId);
            occupied.Add(p.PeerDeviceId);
        }
        var freeCount = present.Count(s => !occupied.Contains(s.DeviceId));

        var container = new Border
        {
            CornerRadius = new CornerRadius(16),
            Background = new SolidColorBrush(_services.ThemeManager.GetCardGlassColor()),
            BorderBrush = new SolidColorBrush(palette.Line),
            BorderThickness = new Thickness(1),
            Padding = new Thickness(20, 18, 20, 18)
        };
        var body = new StackPanel { Spacing = 14 };

        var headGrid = new Grid { ColumnSpacing = 12 };
        headGrid.ColumnDefinitions.Add(new ColumnDefinition());
        headGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var titleCol = new StackPanel { Spacing = 5 };
        var titleRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        titleRow.Children.Add(new TextBlock
        {
            Text = "立体声组合",
            FontSize = 17,
            FontWeight = FontWeights.SemiBold,
            Foreground = new SolidColorBrush(palette.Ink),
            VerticalAlignment = VerticalAlignment.Center
        });
        titleRow.Children.Add(BuildStereoExpBadge(palette));
        titleCol.Children.Add(titleRow);
        titleCol.Children.Add(new TextBlock
        {
            Text = "仅用于已在米家 / 小爱音箱 App 组成原生立体声的两台音箱（不做双推）。组合后逐条试听，只有亲耳确认满意的方案才会启用。",
            FontSize = 12.5,
            Foreground = new SolidColorBrush(palette.Ink2),
            TextWrapping = TextWrapping.Wrap
        });
        headGrid.Children.Add(titleCol);

        if (freeCount >= 2)
        {
            var createBtn = new Button
            {
                Content = "新建组合",
                FontSize = 12.5,
                VerticalAlignment = VerticalAlignment.Center
            };
            ApplyPrimaryButtonStyle(createBtn);
            createBtn.Click += async (_, _) => await OpenStereoLabDialogAsync(null);
            Grid.SetColumn(createBtn, 1);
            headGrid.Children.Add(createBtn);
        }
        body.Children.Add(headGrid);

        if (_stereoPairs.Count == 0)
        {
            body.Children.Add(new Border
            {
                CornerRadius = new CornerRadius(12),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1),
                Background = new SolidColorBrush(Color.FromArgb(14, palette.Ink.R, palette.Ink.G, palette.Ink.B)),
                Padding = new Thickness(14, 12, 14, 12),
                Child = new TextBlock
                {
                    Text = "还没有立体声组合。若两台音箱已在小米端组成原生立体声，但点歌时只有应答那一只出声，可在这里配对并逐条实测。",
                    FontSize = 12.5,
                    Foreground = new SolidColorBrush(palette.Ink2),
                    TextWrapping = TextWrapping.Wrap
                }
            });
        }
        else
        {
            foreach (var pair in _stereoPairs)
            {
                body.Children.Add(BuildStereoPairCard(pair, palette));
            }
        }

        container.Child = body;
        StereoPairsSectionStack.Children.Add(container);
    }

    private Border BuildStereoPairCard(StereoPairModel pair, Design.TrackFerryPalette palette)
    {
        var card = new Border
        {
            CornerRadius = new CornerRadius(14),
            BorderThickness = new Thickness(1),
            BorderBrush = new SolidColorBrush(pair.Verified
                ? Color.FromArgb(90, palette.Stone.R, palette.Stone.G, palette.Stone.B)
                : palette.Line),
            Background = new SolidColorBrush(pair.Verified
                ? Color.FromArgb(18, palette.Stone.R, palette.Stone.G, palette.Stone.B)
                : Color.FromArgb(12, palette.Ink.R, palette.Ink.G, palette.Ink.B)),
            Padding = new Thickness(16, 14, 16, 14)
        };

        var stack = new StackPanel { Spacing = 10 };

        var topGrid = new Grid { ColumnSpacing = 12 };
        topGrid.ColumnDefinitions.Add(new ColumnDefinition());
        topGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var leftHead = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, VerticalAlignment = VerticalAlignment.Center };
        leftHead.Children.Add(new TextBlock
        {
            Text = pair.Name,
            FontSize = 15.5,
            FontWeight = FontWeights.SemiBold,
            Foreground = new SolidColorBrush(palette.Ink),
            VerticalAlignment = VerticalAlignment.Center
        });
        var shortRoute = StereoRoutes.FirstOrDefault(r => r.Value == pair.PlayApi)?.Title ?? pair.PlayApi;
        var statusColor = pair.Verified ? palette.Ok : palette.Stone;
        leftHead.Children.Add(new Border
        {
            CornerRadius = new CornerRadius(999),
            Padding = new Thickness(9, 2, 9, 2),
            Background = new SolidColorBrush(Color.FromArgb(30, statusColor.R, statusColor.G, statusColor.B)),
            BorderBrush = new SolidColorBrush(Color.FromArgb(85, statusColor.R, statusColor.G, statusColor.B)),
            BorderThickness = new Thickness(1),
            Child = new TextBlock
            {
                Text = pair.Verified ? $"已启用 · {shortRoute}" : "待实测确认",
                FontSize = 11.5,
                FontWeight = FontWeights.Medium,
                Foreground = new SolidColorBrush(statusColor)
            }
        });
        topGrid.Children.Add(leftHead);

        var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var editBtn = Segmented.Secondary("测试与编辑", palette);
        editBtn.Click += async (_, _) => await OpenStereoLabDialogAsync(pair);
        var delBtn = Segmented.Secondary("解散", palette);
        delBtn.Click += async (_, _) =>
        {
            delBtn.IsEnabled = false;
            var res = await _services.ApiClient.DeleteStereoPairAsync(pair.Id);
            SpeakerFeedbackText.Text = res.Message;
            await RefreshAllAsync();
        };
        actions.Children.Add(editBtn);
        actions.Children.Add(delBtn);
        Grid.SetColumn(actions, 1);
        topGrid.Children.Add(actions);
        stack.Children.Add(topGrid);

        var flowGrid = new Grid { ColumnSpacing = 10 };
        flowGrid.ColumnDefinitions.Add(new ColumnDefinition());
        flowGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        flowGrid.ColumnDefinitions.Add(new ColumnDefinition());

        var leadNode = BuildStereoNode("主推音箱", pair.LeadName, $"{(string.IsNullOrWhiteSpace(pair.LeadHardware) ? "未知型号" : pair.LeadHardware)} · {(pair.LeadOnline ? "在线" : "离线")}", true, palette);
        var linkArrow = new TextBlock
        {
            Text = "⇄",
            FontSize = 16,
            Foreground = new SolidColorBrush(palette.Ink3),
            VerticalAlignment = VerticalAlignment.Center
        };
        var peerNode = BuildStereoNode("配对音箱", pair.PeerName, $"{(string.IsNullOrWhiteSpace(pair.PeerHardware) ? "未知型号" : pair.PeerHardware)} · {(pair.PeerOnline ? "在线" : "离线")}", false, palette);
        Grid.SetColumn(linkArrow, 1);
        Grid.SetColumn(peerNode, 2);
        flowGrid.Children.Add(leadNode);
        flowGrid.Children.Add(linkArrow);
        flowGrid.Children.Add(peerNode);
        stack.Children.Add(flowGrid);

        stack.Children.Add(new TextBlock
        {
            Text = pair.Verified
                ? $"推流已锁定为 {StereoRouteDisplay(pair.PlayApi)}；对「{pair.PeerName}」说话点歌也会自动归并到「{pair.LeadName}」出声。"
                : "尚未实测确认，当前仍按普通单机运行；点击「测试与编辑」逐条试听并确认满意方案。",
            FontSize = 12.5,
            Foreground = new SolidColorBrush(palette.Ink2),
            TextWrapping = TextWrapping.Wrap
        });

        if (pair.LeadMode != "takeover" || pair.PeerMode != "takeover")
        {
            stack.Children.Add(new Border
            {
                CornerRadius = new CornerRadius(10),
                Background = new SolidColorBrush(Color.FromArgb(26, palette.Stone.R, palette.Stone.G, palette.Stone.B)),
                BorderBrush = new SolidColorBrush(Color.FromArgb(68, palette.Stone.R, palette.Stone.G, palette.Stone.B)),
                BorderThickness = new Thickness(1),
                Padding = new Thickness(12, 8, 12, 8),
                Child = new TextBlock
                {
                    Text = "提示：请将两台音箱都设为「接管」，保证喊任一只音箱都能接管并归并到主推音箱。",
                    FontSize = 12,
                    Foreground = new SolidColorBrush(palette.Stone),
                    TextWrapping = TextWrapping.Wrap
                }
            });
        }

        card.Child = stack;
        return card;
    }

    private static Border BuildStereoNode(string role, string name, string meta, bool lead, Design.TrackFerryPalette palette)
    {
        return new Border
        {
            CornerRadius = new CornerRadius(10),
            BorderThickness = new Thickness(1),
            BorderBrush = new SolidColorBrush(lead
                ? Color.FromArgb(72, palette.Stone.R, palette.Stone.G, palette.Stone.B)
                : palette.Line),
            Background = new SolidColorBrush(lead
                ? Color.FromArgb(20, palette.Stone.R, palette.Stone.G, palette.Stone.B)
                : Color.FromArgb(10, palette.Ink.R, palette.Ink.G, palette.Ink.B)),
            Padding = new Thickness(12, 8, 12, 8),
            Child = new StackPanel
            {
                Spacing = 2,
                Children =
                {
                    new TextBlock { Text = role, FontSize = 11.5, Foreground = new SolidColorBrush(lead ? palette.Stone : palette.Ink3) },
                    new TextBlock { Text = name, FontSize = 14, FontWeight = FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink), TextTrimming = TextTrimming.CharacterEllipsis },
                    new TextBlock { Text = meta, FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink3), TextTrimming = TextTrimming.CharacterEllipsis }
                }
            }
        };
    }

    private static Border BuildStereoExpBadge(Design.TrackFerryPalette palette) => new()
    {
        CornerRadius = new CornerRadius(999),
        Padding = new Thickness(8, 2, 8, 2),
        VerticalAlignment = VerticalAlignment.Center,
        Background = new SolidColorBrush(Color.FromArgb(36, palette.Stone.R, palette.Stone.G, palette.Stone.B)),
        BorderBrush = new SolidColorBrush(Color.FromArgb(96, palette.Stone.R, palette.Stone.G, palette.Stone.B)),
        BorderThickness = new Thickness(1),
        Child = new TextBlock
        {
            Text = "实验性",
            FontSize = 11,
            FontWeight = FontWeights.SemiBold,
            Foreground = new SolidColorBrush(palette.Stone)
        }
    };

    /// <summary>
    /// 立体声组合与专项测试对话框（1:1 对齐 Web 与 Android：无原生 ComboBox、双槽配对台 + 自研音箱清单、宽度严格自适应不裁切）。
    /// </summary>
    private async Task OpenStereoLabDialogAsync(StereoPairModel? initial)
    {
        var palette = _services.ThemeManager.CurrentPalette;
        var occupiedByOthers = new HashSet<string>();
        foreach (var p in _stereoPairs)
        {
            if (initial is not null && p.Id == initial.Id) continue;
            occupiedByOthers.Add(p.LeadDeviceId);
            occupiedByOthers.Add(p.PeerDeviceId);
        }
        var available = _speakers.Where(s => s.InAccount && !occupiedByOthers.Contains(s.DeviceId)).ToList();
        if (available.Count < 2)
        {
            SpeakerFeedbackText.Text = "至少需要 2 台未加入其他立体声组合的在线账号音箱。";
            return;
        }

        var leadId = initial?.LeadDeviceId ?? available[0].DeviceId;
        var peerId = initial?.PeerDeviceId ?? available.FirstOrDefault(s => s.DeviceId != leadId)?.DeviceId ?? "";
        string? pickingSlot = null; // "lead" | "peer" | null
        var source = "stereo_tone";
        var runsByApi = new Dictionary<string, StereoTestRunModel>();
        string? testingApi = null;
        string? savingApi = null;
        var ready = _stereoStreamReady;
        var pairGen = 0;
        var pollCts = new CancellationTokenSource();

        // 严格贴合 ContentDialog 内容区，右侧预留 14px 给竖向滚动条，绝不写死超宽 MinWidth 导致裁切
        var rootStack = new StackPanel
        {
            Spacing = 14,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            Padding = new Thickness(0, 0, 14, 0)
        };

        var errorBanner = new Border
        {
            Visibility = Visibility.Collapsed,
            CornerRadius = new CornerRadius(10),
            Background = new SolidColorBrush(Color.FromArgb(30, palette.Bad.R, palette.Bad.G, palette.Bad.B)),
            BorderBrush = new SolidColorBrush(Color.FromArgb(90, palette.Bad.R, palette.Bad.G, palette.Bad.B)),
            BorderThickness = new Thickness(1),
            Padding = new Thickness(12, 8, 12, 8)
        };
        var errorText = new TextBlock { FontSize = 12.5, Foreground = new SolidColorBrush(palette.Bad), TextWrapping = TextWrapping.Wrap };
        errorBanner.Child = errorText;

        void ShowError(string? msg)
        {
            if (string.IsNullOrWhiteSpace(msg))
            {
                errorBanner.Visibility = Visibility.Collapsed;
                errorText.Text = "";
            }
            else
            {
                errorText.Text = msg;
                errorBanner.Visibility = Visibility.Visible;
            }
        }

        // 顶部实验性前提横幅
        var bannerRow = new Grid { ColumnSpacing = 10 };
        bannerRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        bannerRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        var expBadge = BuildStereoExpBadge(palette);
        expBadge.VerticalAlignment = VerticalAlignment.Top;
        var bannerText = new TextBlock
        {
            Text = "仅用于已在米家 / 小爱音箱 App 组成原生立体声的两台音箱（不做双推）。请逐条试听，亲耳听到双边出声后再点「满意，启用这个方案」。",
            FontSize = 12.5,
            Foreground = new SolidColorBrush(palette.Ink2),
            TextWrapping = TextWrapping.Wrap
        };
        Grid.SetColumn(bannerText, 1);
        bannerRow.Children.Add(expBadge);
        bannerRow.Children.Add(bannerText);
        rootStack.Children.Add(new Border
        {
            CornerRadius = new CornerRadius(12),
            Background = new SolidColorBrush(Color.FromArgb(24, palette.Stone.R, palette.Stone.G, palette.Stone.B)),
            BorderBrush = new SolidColorBrush(Color.FromArgb(72, palette.Stone.R, palette.Stone.G, palette.Stone.B)),
            BorderThickness = new Thickness(1),
            Padding = new Thickness(12, 10, 12, 10),
            Child = bannerRow
        });

        if (!ready)
        {
            ShowError("尚未配置取歌地址：请先在「设置 → 取歌地址」确认局域网地址后再试听。");
        }
        rootStack.Children.Add(errorBanner);

        // 步骤 1：双槽主副控制台 + 自研音箱清单 + 组合名称
        rootStack.Children.Add(BuildStereoStepTitle("1", "选择主副音箱", "点左侧或右侧卡片切换音箱；若 3 条路线都只响一只，点中间对调主副再试。", palette));

        var slotDeckHost = new StackPanel { Spacing = 8 };
        rootStack.Children.Add(slotDeckHost);

        var nameBox = new TextBox
        {
            Header = "组合名称（可选）",
            PlaceholderText = "例如：客厅立体声（留空自动命名）",
            Text = initial?.Name ?? "",
            MaxLength = 32,
            HorizontalAlignment = HorizontalAlignment.Stretch
        };
        rootStack.Children.Add(nameBox);

        // 步骤 2：试听音频（等宽单行，不折行）
        rootStack.Children.Add(BuildStereoStepTitle("2", "选择试听音频", "推荐测试音：先左 2 秒 → 再右 2 秒 → 双边合奏 2 秒（循环两轮）。", palette));
        var toneBtn = new Button { Content = "左右声道测试音", HorizontalAlignment = HorizontalAlignment.Stretch };
        var libBtn = new Button { Content = "曲库随机一首", HorizontalAlignment = HorizontalAlignment.Stretch };
        var srcGrid = new Grid { ColumnSpacing = 4 };
        srcGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        srcGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        Grid.SetColumn(libBtn, 1);
        srcGrid.Children.Add(toneBtn);
        srcGrid.Children.Add(libBtn);
        rootStack.Children.Add(new Border
        {
            HorizontalAlignment = HorizontalAlignment.Stretch,
            CornerRadius = new CornerRadius(10),
            Padding = new Thickness(4),
            Background = Segmented.WellBrush(palette),
            Child = srcGrid
        });

        // 步骤 3：3 条路线卡片
        rootStack.Children.Add(BuildStereoStepTitle("3", "逐条试听并启用", "专项测试严格固定接口，不会自动切换，也不会改写单机记录。", palette));
        var routesStack = new StackPanel { Spacing = 10 };
        rootStack.Children.Add(routesStack);

        ContentDialog? dlg = null;

        void RefreshSourceButtons()
        {
            Segmented.StyleSegment(toneBtn, source == "stereo_tone", palette, 13);
            Segmented.StyleSegment(libBtn, source == "library", palette, 13);
            toneBtn.HorizontalAlignment = HorizontalAlignment.Stretch;
            libBtn.HorizontalAlignment = HorizontalAlignment.Stretch;
        }

        Button BuildSlotCard(string role, SpeakerDevice? spk, bool highlight, bool open, bool enabled, RoutedEventHandler onClick)
        {
            var bgColor = (highlight, open) switch
            {
                (true, true) => Color.FromArgb(36, palette.Stone.R, palette.Stone.G, palette.Stone.B),
                (true, false) => Color.FromArgb(20, palette.Stone.R, palette.Stone.G, palette.Stone.B),
                (false, true) => Color.FromArgb(26, palette.Ink.R, palette.Ink.G, palette.Ink.B),
                _ => Color.FromArgb(12, palette.Ink.R, palette.Ink.G, palette.Ink.B)
            };
            var borderColor = (highlight, open) switch
            {
                (true, true) => Color.FromArgb(168, palette.Stone.R, palette.Stone.G, palette.Stone.B),
                (true, false) => Color.FromArgb(88, palette.Stone.R, palette.Stone.G, palette.Stone.B),
                (false, true) => Color.FromArgb(128, palette.Ink2.R, palette.Ink2.G, palette.Ink2.B),
                _ => palette.Line
            };

            var content = new StackPanel { Spacing = 2, HorizontalAlignment = HorizontalAlignment.Stretch };
            var topLine = new Grid { ColumnSpacing = 4 };
            topLine.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            topLine.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            topLine.Children.Add(new TextBlock
            {
                Text = role,
                FontSize = 11.5,
                Foreground = new SolidColorBrush(highlight ? palette.Stone : palette.Ink3),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            var chevron = new TextBlock
            {
                Text = open ? "▴" : "▾",
                FontSize = 12,
                Foreground = new SolidColorBrush(palette.Ink3)
            };
            Grid.SetColumn(chevron, 1);
            topLine.Children.Add(chevron);
            content.Children.Add(topLine);
            content.Children.Add(new TextBlock
            {
                Text = spk?.Name ?? "请选择音箱",
                FontSize = 13.5,
                FontWeight = FontWeights.SemiBold,
                Foreground = new SolidColorBrush(palette.Ink),
                TextTrimming = TextTrimming.CharacterEllipsis
            });
            var meta = spk is null
                ? "点击选择"
                : $"{(string.IsNullOrWhiteSpace(spk.Hardware) ? "未知型号" : spk.Hardware)} · {(spk.Presence == "online" ? "在线" : "离线")}";
            content.Children.Add(new TextBlock
            {
                Text = meta,
                FontSize = 11.5,
                Foreground = new SolidColorBrush(palette.Ink3),
                TextTrimming = TextTrimming.CharacterEllipsis
            });

            var btn = new Button
            {
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                Padding = new Thickness(11, 9, 11, 9),
                CornerRadius = new CornerRadius(12),
                Background = new SolidColorBrush(bgColor),
                BorderBrush = new SolidColorBrush(borderColor),
                BorderThickness = new Thickness(1),
                IsEnabled = enabled,
                Content = content
            };
            btn.Click += onClick;
            return btn;
        }

        void RenderAll()
        {
            var anyRunning = testingApi is not null || runsByApi.Values.Any(r => r.Outcome == "running");
            var leadDev = available.FirstOrDefault(s => s.DeviceId == leadId) ?? _speakers.FirstOrDefault(s => s.DeviceId == leadId);
            var peerDev = available.FirstOrDefault(s => s.DeviceId == peerId) ?? _speakers.FirstOrDefault(s => s.DeviceId == peerId);

            // 渲染双槽配对台 + 自研选择抽屉
            slotDeckHost.Children.Clear();
            var deckGrid = new Grid { ColumnSpacing = 8 };
            deckGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            deckGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            deckGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            var leadSlot = BuildSlotCard("主推 · 接收推流", leadDev, true, pickingSlot == "lead", !anyRunning, (_, _) =>
            {
                pickingSlot = pickingSlot == "lead" ? null : "lead";
                RenderAll();
            });
            var swapBtn = new Button
            {
                Content = "⇄",
                Width = 34,
                Height = 34,
                Padding = new Thickness(0),
                CornerRadius = new CornerRadius(17),
                VerticalAlignment = VerticalAlignment.Center,
                Background = new SolidColorBrush(Color.FromArgb(18, palette.Ink.R, palette.Ink.G, palette.Ink.B)),
                BorderBrush = new SolidColorBrush(palette.Line),
                BorderThickness = new Thickness(1),
                Foreground = new SolidColorBrush(palette.Ink),
                IsEnabled = !anyRunning && !string.IsNullOrWhiteSpace(leadId) && !string.IsNullOrWhiteSpace(peerId)
            };
            ToolTipService.SetToolTip(swapBtn, "对调主推与配对音箱");
            swapBtn.Click += (_, _) =>
            {
                pairGen++;
                (leadId, peerId) = (peerId, leadId);
                pickingSlot = null;
                runsByApi.Clear();
                testingApi = null;
                ShowError(null);
                RenderAll();
            };
            var peerSlot = BuildSlotCard("配对 · 语音转主推", peerDev, false, pickingSlot == "peer", !anyRunning, (_, _) =>
            {
                pickingSlot = pickingSlot == "peer" ? null : "peer";
                RenderAll();
            });
            Grid.SetColumn(swapBtn, 1);
            Grid.SetColumn(peerSlot, 2);
            deckGrid.Children.Add(leadSlot);
            deckGrid.Children.Add(swapBtn);
            deckGrid.Children.Add(peerSlot);
            slotDeckHost.Children.Add(deckGrid);

            if (pickingSlot is not null)
            {
                var slot = pickingSlot;
                var drawerCol = new StackPanel { Spacing = 2 };
                var drawerHead = new Grid { Padding = new Thickness(12, 8, 12, 8) };
                drawerHead.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                drawerHead.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                drawerHead.Children.Add(new TextBlock
                {
                    Text = slot == "lead" ? "选择主推音箱（接收推流）" : "选择配对音箱（语音转主推）",
                    FontSize = 12,
                    Foreground = new SolidColorBrush(palette.Ink3),
                    VerticalAlignment = VerticalAlignment.Center
                });
                var closePickBtn = new Button
                {
                    Content = "收起",
                    FontSize = 12,
                    Padding = new Thickness(6, 2, 6, 2),
                    Background = new SolidColorBrush(Color.FromArgb(0, 0, 0, 0)),
                    BorderThickness = new Thickness(0),
                    Foreground = new SolidColorBrush(palette.Ink2)
                };
                closePickBtn.Click += (_, _) => { pickingSlot = null; RenderAll(); };
                Grid.SetColumn(closePickBtn, 1);
                drawerHead.Children.Add(closePickBtn);
                drawerCol.Children.Add(drawerHead);
                drawerCol.Children.Add(new Border { Height = 1, Background = new SolidColorBrush(palette.Line) });

                var listStack = new StackPanel { Spacing = 2, Padding = new Thickness(4) };
                foreach (var spk in available)
                {
                    var isSelected = slot == "lead" ? spk.DeviceId == leadId : spk.DeviceId == peerId;
                    var isOther = slot == "lead" ? spk.DeviceId == peerId : spk.DeviceId == leadId;
                    var itemGrid = new Grid { ColumnSpacing = 8 };
                    itemGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                    itemGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

                    var left = new StackPanel { Spacing = 2 };
                    left.Children.Add(new TextBlock
                    {
                        Text = spk.Name,
                        FontSize = 13,
                        FontWeight = FontWeights.SemiBold,
                        Foreground = new SolidColorBrush(isSelected ? palette.Stone : palette.Ink),
                        TextTrimming = TextTrimming.CharacterEllipsis
                    });
                    left.Children.Add(new TextBlock
                    {
                        Text = $"{(string.IsNullOrWhiteSpace(spk.Hardware) ? "未知型号" : spk.Hardware)} · {(spk.Presence == "online" ? "在线" : "离线")}",
                        FontSize = 11.5,
                        Foreground = new SolidColorBrush(palette.Ink3)
                    });
                    itemGrid.Children.Add(left);

                    var right = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, VerticalAlignment = VerticalAlignment.Center };
                    if (isOther)
                    {
                        right.Children.Add(new TextBlock
                        {
                            Text = slot == "lead" ? "当前配对（选此对调）" : "当前主推（选此对调）",
                            FontSize = 11,
                            Foreground = new SolidColorBrush(palette.Ink3),
                            VerticalAlignment = VerticalAlignment.Center
                        });
                    }
                    if (isSelected)
                    {
                        right.Children.Add(new TextBlock
                        {
                            Text = "✓",
                            FontSize = 14,
                            FontWeight = FontWeights.Bold,
                            Foreground = new SolidColorBrush(palette.Stone),
                            VerticalAlignment = VerticalAlignment.Center
                        });
                    }
                    Grid.SetColumn(right, 1);
                    itemGrid.Children.Add(right);

                    var itemBtn = new Button
                    {
                        HorizontalAlignment = HorizontalAlignment.Stretch,
                        HorizontalContentAlignment = HorizontalAlignment.Stretch,
                        Padding = new Thickness(10, 8, 10, 8),
                        CornerRadius = new CornerRadius(8),
                        BorderThickness = new Thickness(0),
                        Background = new SolidColorBrush(isSelected
                            ? Color.FromArgb(34, palette.Stone.R, palette.Stone.G, palette.Stone.B)
                            : Color.FromArgb(0, 0, 0, 0)),
                        Content = itemGrid
                    };
                    var chosenId = spk.DeviceId;
                    itemBtn.Click += (_, _) =>
                    {
                        pairGen++;
                        if (slot == "lead")
                        {
                            if (chosenId == peerId) peerId = leadId;
                            leadId = chosenId;
                        }
                        else
                        {
                            if (chosenId == leadId) leadId = peerId;
                            peerId = chosenId;
                        }
                        pickingSlot = null;
                        runsByApi.Clear();
                        testingApi = null;
                        ShowError(null);
                        RenderAll();
                    };
                    listStack.Children.Add(itemBtn);
                }
                drawerCol.Children.Add(listStack);
                slotDeckHost.Children.Add(new Border
                {
                    CornerRadius = new CornerRadius(12),
                    Background = new SolidColorBrush(palette.Elevated),
                    BorderBrush = new SolidColorBrush(palette.Line),
                    BorderThickness = new Thickness(1),
                    Child = drawerCol
                });
            }

            // 渲染 3 条路线卡片
            routesStack.Children.Clear();
            var samePairAsInitial = initial is not null && initial.LeadDeviceId == leadId && initial.PeerDeviceId == peerId;

            foreach (var spec in StereoRoutes)
            {
                runsByApi.TryGetValue(spec.Value, out var run);
                var isTesting = testingApi == spec.Value || run?.Outcome == "running";
                var isActiveSaved = samePairAsInitial && initial!.Verified && initial.PlayApi == spec.Value;
                var runAudible = run is not null && (run.Outcome == "confirmed" || run.Outcome == "fetched");
                var canConfirm = !string.IsNullOrWhiteSpace(leadId) && !string.IsNullOrWhiteSpace(peerId) && leadId != peerId && runAudible && !isTesting;

                var routeCard = new Border
                {
                    CornerRadius = new CornerRadius(12),
                    BorderThickness = new Thickness(1),
                    BorderBrush = new SolidColorBrush(isActiveSaved
                        ? Color.FromArgb(115, palette.Ok.R, palette.Ok.G, palette.Ok.B)
                        : palette.Line),
                    Background = new SolidColorBrush(isActiveSaved
                        ? Color.FromArgb(18, palette.Ok.R, palette.Ok.G, palette.Ok.B)
                        : Color.FromArgb(10, palette.Ink.R, palette.Ink.G, palette.Ink.B)),
                    Padding = new Thickness(14, 12, 14, 12)
                };
                var col = new StackPanel { Spacing = 8 };

                var top = new Grid { ColumnSpacing = 12 };
                top.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                top.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

                var meta = new StackPanel { Spacing = 4 };
                var titleLine = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
                titleLine.Children.Add(new TextBlock { Text = spec.Title, FontSize = 14.5, FontWeight = FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) });
                if (!string.IsNullOrWhiteSpace(spec.Badge))
                {
                    titleLine.Children.Add(new Border
                    {
                        CornerRadius = new CornerRadius(999),
                        Padding = new Thickness(7, 1, 7, 1),
                        Background = new SolidColorBrush(Color.FromArgb(34, palette.Stone.R, palette.Stone.G, palette.Stone.B)),
                        VerticalAlignment = VerticalAlignment.Center,
                        Child = new TextBlock { Text = spec.Badge, FontSize = 11, FontWeight = FontWeights.Medium, Foreground = new SolidColorBrush(palette.Stone) }
                    });
                }
                if (isActiveSaved)
                {
                    titleLine.Children.Add(new TextBlock { Text = "当前启用", FontSize = 11.5, FontWeight = FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ok), VerticalAlignment = VerticalAlignment.Center });
                }
                meta.Children.Add(titleLine);
                meta.Children.Add(new Border
                {
                    HorizontalAlignment = HorizontalAlignment.Left,
                    CornerRadius = new CornerRadius(6),
                    Padding = new Thickness(7, 1, 7, 1),
                    Background = new SolidColorBrush(Color.FromArgb(18, palette.Ink.R, palette.Ink.G, palette.Ink.B)),
                    Child = new TextBlock { Text = spec.Method, FontSize = 11.5, Foreground = new SolidColorBrush(palette.Ink2) }
                });
                meta.Children.Add(new TextBlock { Text = spec.Hint, FontSize = 12, Foreground = new SolidColorBrush(palette.Ink2), TextWrapping = TextWrapping.Wrap });
                top.Children.Add(meta);

                var testBtn = Segmented.Secondary(isTesting ? "试听中…" : (run is not null ? "再试" : "试听"), palette);
                testBtn.VerticalAlignment = VerticalAlignment.Top;
                testBtn.IsEnabled = ready && !anyRunning && !string.IsNullOrWhiteSpace(leadId) && !string.IsNullOrWhiteSpace(peerId) && leadId != peerId;
                testBtn.Click += async (_, _) =>
                {
                    var gen = pairGen;
                    ShowError(null);
                    pickingSlot = null;
                    testingApi = spec.Value;
                    RenderAll();
                    var (ok, startedRun, msg) = await _services.ApiClient.TestStereoPairAsync(leadId, peerId, spec.Value, source);
                    if (pairGen != gen) return;
                    testingApi = null;
                    if (!ok)
                    {
                        ShowError(msg);
                    }
                    else if (startedRun is not null)
                    {
                        runsByApi[spec.Value] = startedRun;
                        if (startedRun.Outcome == "running")
                        {
                            _ = PollStereoRunsAsync(gen);
                        }
                    }
                    RenderAll();
                };
                Grid.SetColumn(testBtn, 1);
                top.Children.Add(testBtn);
                col.Children.Add(top);

                if (run is not null)
                {
                    var stColor = run.Outcome switch
                    {
                        "confirmed" or "fetched" => palette.Ok,
                        "failed" => palette.Bad,
                        "dispatched" => palette.Stone,
                        _ => palette.Ink2
                    };
                    var resultBox = new StackPanel { Spacing = 6 };
                    var statusRow = new Grid { ColumnSpacing = 10 };
                    statusRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                    statusRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                    statusRow.Children.Add(new TextBlock
                    {
                        Text = StereoRunOutcomeLabel(run.Outcome),
                        FontSize = 12.5,
                        FontWeight = FontWeights.Medium,
                        Foreground = new SolidColorBrush(stColor),
                        VerticalAlignment = VerticalAlignment.Center,
                        TextWrapping = TextWrapping.Wrap
                    });
                    if (canConfirm)
                    {
                        var confirmBtn = new Button
                        {
                            Content = savingApi == spec.Value ? "保存中…" : (isActiveSaved ? "更新名称" : "满意，启用这个方案"),
                            FontSize = 12,
                            IsEnabled = savingApi is null
                        };
                        ApplyPrimaryButtonStyle(confirmBtn);
                        confirmBtn.Click += async (_, _) => await SaveRouteAndCloseAsync(spec.Value);
                        Grid.SetColumn(confirmBtn, 1);
                        statusRow.Children.Add(confirmBtn);
                    }
                    resultBox.Children.Add(statusRow);

                    if (!string.IsNullOrWhiteSpace(run.Detail))
                    {
                        resultBox.Children.Add(new TextBlock
                        {
                            Text = run.Detail,
                            FontSize = 12,
                            Foreground = new SolidColorBrush(palette.Ink2),
                            TextWrapping = TextWrapping.Wrap
                        });
                    }
                    if (run.Steps.Count > 0)
                    {
                        resultBox.Children.Add(new TextBlock
                        {
                            Text = string.Join("\n", run.Steps.TakeLast(6)),
                            FontSize = 11.5,
                            Foreground = new SolidColorBrush(palette.Ink3),
                            TextWrapping = TextWrapping.Wrap
                        });
                    }
                    col.Children.Add(new Border
                    {
                        CornerRadius = new CornerRadius(8),
                        Background = new SolidColorBrush(Color.FromArgb(14, palette.Ink.R, palette.Ink.G, palette.Ink.B)),
                        Padding = new Thickness(10, 8, 10, 8),
                        Child = resultBox
                    });
                }
                else if (isActiveSaved)
                {
                    var keepRow = new Grid { ColumnSpacing = 10 };
                    keepRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                    keepRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                    keepRow.Children.Add(new TextBlock
                    {
                        Text = "当前组合正在使用这条路线。",
                        FontSize = 12,
                        Foreground = new SolidColorBrush(palette.Ink3),
                        VerticalAlignment = VerticalAlignment.Center
                    });
                    var saveNameBtn = Segmented.Secondary(savingApi == spec.Value ? "保存中…" : "保存名称", palette);
                    saveNameBtn.IsEnabled = savingApi is null;
                    saveNameBtn.Click += async (_, _) => await SaveRouteAndCloseAsync(spec.Value);
                    Grid.SetColumn(saveNameBtn, 1);
                    keepRow.Children.Add(saveNameBtn);
                    col.Children.Add(keepRow);
                }

                routeCard.Child = col;
                routesStack.Children.Add(routeCard);
            }
        }

        async Task PollStereoRunsAsync(int gen)
        {
            var startedAt = DateTimeOffset.UtcNow;
            var missStreak = 0;
            while (!pollCts.IsCancellationRequested && pairGen == gen && runsByApi.Values.Any(r => r.Outcome == "running" && r.Id > 0))
            {
                try { await Task.Delay(700, pollCts.Token); } catch { break; }
                if (pairGen != gen) break;
                if ((DateTimeOffset.UtcNow - startedAt).TotalSeconds > 35)
                {
                    foreach (var key in runsByApi.Keys.ToList())
                    {
                        if (runsByApi[key].Outcome == "running")
                            runsByApi[key] = runsByApi[key] with { Outcome = "dispatched", Detail = "等待测试结果超时，请点击「再试」重新测试。" };
                    }
                    DispatcherQueue.TryEnqueue(RenderAll);
                    break;
                }
                var (runs, streamReadyNow) = await _services.ApiClient.GetTakeoverRunsAsync(30, pollCts.Token);
                if (pairGen != gen) break;
                ready = streamReadyNow;
                var changed = false;
                var foundAny = false;
                foreach (var key in runsByApi.Keys.ToList())
                {
                    var cur = runsByApi[key];
                    if (cur.Outcome != "running") continue;
                    var fresh = runs.FirstOrDefault(r => r.Id == cur.Id);
                    if (fresh is not null)
                    {
                        foundAny = true;
                        if (fresh.Outcome != cur.Outcome || fresh.Detail != cur.Detail || fresh.Steps.Count != cur.Steps.Count)
                        {
                            runsByApi[key] = fresh;
                            changed = true;
                        }
                    }
                }
                missStreak = foundAny ? 0 : missStreak + 1;
                if (missStreak >= 3)
                {
                    foreach (var key in runsByApi.Keys.ToList())
                    {
                        if (runsByApi[key].Outcome == "running")
                            runsByApi[key] = runsByApi[key] with { Outcome = "dispatched", Detail = "暂时读不到测试结果，请点击「再试」。" };
                    }
                    DispatcherQueue.TryEnqueue(RenderAll);
                    break;
                }
                if (changed)
                {
                    DispatcherQueue.TryEnqueue(RenderAll);
                }
            }
        }

        async Task SaveRouteAndCloseAsync(string playApi)
        {
            ShowError(null);
            savingApi = playApi;
            RenderAll();
            var leadDev = available.FirstOrDefault(s => s.DeviceId == leadId);
            var finalName = string.IsNullOrWhiteSpace(nameBox.Text) ? $"{leadDev?.Name ?? "客厅"} 立体声" : nameBox.Text.Trim();
            var (ok, _, msg) = await _services.ApiClient.SaveStereoPairAsync(new StereoPairDraftModel(
                Id: initial?.Id,
                Name: finalName,
                LeadDeviceId: leadId,
                PeerDeviceId: peerId,
                PlayApi: playApi,
                Verified: true));
            savingApi = null;
            if (!ok)
            {
                ShowError(msg);
                RenderAll();
                return;
            }
            SpeakerFeedbackText.Text = msg;
            pollCts.Cancel();
            dlg?.Hide();
            await RefreshAllAsync();
        }

        toneBtn.Click += (_, _) => { source = "stereo_tone"; RefreshSourceButtons(); };
        libBtn.Click += (_, _) => { source = "library"; RefreshSourceButtons(); };

        RefreshSourceButtons();
        RenderAll();

        dlg = new ContentDialog
        {
            Title = initial is not null ? $"立体声测试 · {initial.Name}" : "新建立体声组合",
            Content = new ScrollViewer
            {
                MaxHeight = 560,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
                HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
                HorizontalScrollMode = ScrollMode.Disabled,
                Content = rootStack
            },
            CloseButtonText = "关闭",
            SecondaryButtonText = initial is not null ? "解散此组合" : "",
            XamlRoot = XamlRoot
        };
        dlg.Resources["ContentDialogMaxWidth"] = 580.0;
        dlg.Closed += (_, _) => pollCts.Cancel();

        var result = await dlg.ShowAsync();
        pollCts.Cancel();
        if (result == ContentDialogResult.Secondary && initial is not null)
        {
            var res = await _services.ApiClient.DeleteStereoPairAsync(initial.Id);
            SpeakerFeedbackText.Text = res.Message;
            await RefreshAllAsync();
        }
    }

    private static Grid BuildStereoStepTitle(string number, string title, string subtitle, Design.TrackFerryPalette palette)
    {
        var grid = new Grid { ColumnSpacing = 10, Margin = new Thickness(0, 4, 0, 0) };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.Children.Add(new Border
        {
            Width = 22,
            Height = 22,
            CornerRadius = new CornerRadius(11),
            Background = new SolidColorBrush(palette.Stone),
            VerticalAlignment = VerticalAlignment.Top,
            Margin = new Thickness(0, 2, 0, 0),
            Child = new TextBlock
            {
                Text = number,
                FontSize = 12,
                FontWeight = FontWeights.Bold,
                Foreground = new SolidColorBrush(Color.FromArgb(255, 36, 21, 3)),
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center
            }
        });
        var textCol = new StackPanel { Spacing = 2 };
        textCol.Children.Add(new TextBlock { Text = title, FontSize = 14.5, FontWeight = FontWeights.SemiBold, Foreground = new SolidColorBrush(palette.Ink) });
        textCol.Children.Add(new TextBlock { Text = subtitle, FontSize = 12, Foreground = new SolidColorBrush(palette.Ink3), TextWrapping = TextWrapping.Wrap });
        Grid.SetColumn(textCol, 1);
        grid.Children.Add(textCol);
        return grid;
    }
}
