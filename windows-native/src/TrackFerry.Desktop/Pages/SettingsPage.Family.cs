using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using TrackFerry.CoreBridge.Models;

namespace TrackFerry.Desktop.Pages;

public sealed partial class SettingsPage
{
    private async Task ShowFamilyMembersAsync(IReadOnlyList<UserAccountSummary> users)
    {
        var api = _services.ApiClient;
        var palette = _services.ThemeManager.CurrentPalette;
        var root = new StackPanel { Spacing = 12 };
        var body = new StackPanel { Spacing = 10 };
        var status = new TextBlock { Foreground = new SolidColorBrush(palette.Ink), TextWrapping = TextWrapping.Wrap };
        var scroll = new ScrollViewer { Content = body, MaxHeight = Math.Min(440, XamlRoot.Size.Height * 0.55) };
        root.Children.Add(status);
        root.Children.Add(scroll);
        var dialog = AccountDialog("家庭成员", root, palette);
        var busy = false;
        long? selected = null;
        var tab = "资料";
        var changed = false;
        dialog.Closing += (_, args) => args.Cancel = busy;

        TextBlock Note(string text) => new()
        {
            Text = text, Foreground = new SolidColorBrush(palette.Ink2), TextWrapping = TextWrapping.Wrap
        };

        Button ActionButton(string label, Func<Task> action)
        {
            var button = new Button { Content = label, HorizontalAlignment = HorizontalAlignment.Stretch };
            button.Click += async (_, _) => await Run(action);
            return button;
        }

        async Task Run(Func<Task> action)
        {
            if (busy) return;
            busy = true;
            root.IsHitTestVisible = false;
            status.Text = "正在处理…";
            try
            {
                if (!_services.CanSettings || !ReferenceEquals(api, _services.ApiClient))
                    throw new InvalidOperationException("账号已变化，请重新打开");
                await action();
                if (status.Text == "正在处理…") status.Text = "";
            }
            catch (Exception error)
            {
                status.Text = error.Message;
            }
            finally
            {
                root.IsHitTestVisible = true;
                busy = false;
            }
        }

        async Task Save(Task<ApiActionResult> operation, bool home = false)
        {
            var result = await operation;
            status.Text = result.Message;
            if (!result.Ok) return;
            changed = true;
            users = await api.GetUsersAsync();
            if (home) selected = null;
            await Render();
        }

        void Toggle(StackPanel panel, string label, bool enabled, Func<bool, Task> change)
        {
            var control = new CheckBox { Content = new TextBlock { Text = label, TextWrapping = TextWrapping.Wrap },
                IsChecked = enabled, HorizontalAlignment = HorizontalAlignment.Stretch };
            control.Click += async (_, _) =>
            {
                control.IsChecked = enabled;
                await Run(() => change(!enabled));
            };
            panel.Children.Add(control);
        }

        async Task Navigate(long? id, string page = "资料")
        {
            selected = id;
            tab = page;
            scroll.ChangeView(null, 0, null);
            await Render();
        }

        async Task Render()
        {
            body.Children.Clear();
            if (users.Count == 0)
            {
                body.Children.Add(Note("未能读取家庭成员。"));
                body.Children.Add(ActionButton("重新加载", async () => { users = await api.GetUsersAsync(); await Render(); }));
                return;
            }
            if (selected is null && tab != "闹钟授权")
            {
                foreach (var person in users)
                {
                    var hint = person.Role == "admin" ? "全部权限" : $"{person.ListIds.Count} 张歌单 · {person.AlarmDevices.Count} 台音箱";
                    var item = AccountAction(person.DisplayName + (person.Disabled ? " · 已停用" : ""), hint, palette);
                    item.Click += async (_, _) => await Run(() => Navigate(person.Id));
                    body.Children.Add(AccountDivider(item, palette));
                }
                body.Children.Add(ActionButton("添加成员", () => Navigate(0)));
                body.Children.Add(ActionButton("闹钟授权", () => Navigate(null, "闹钟授权")));
                return;
            }
            body.Children.Add(ActionButton("返回全部成员", () => Navigate(null)));
            var user = users.FirstOrDefault(item => item.Id == selected);
            var member = user?.Role == "member";
            if (user != null)
            {
                body.Children.Add(Note($"{user.DisplayName} · {user.Username} · {user.DeviceCount} 台设备"));
                var tabs = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
                foreach (var title in member ? new[] { "资料", "歌单", "闹钟", "设备" } : new[] { "资料", "设备" })
                {
                    var button = ActionButton(title, () => Navigate(user.Id, title));
                    button.IsEnabled = title != tab;
                    tabs.Children.Add(button);
                }
                body.Children.Add(tabs);
            }
            if (tab is "闹钟" or "闹钟授权")
            {
                var speakers = (await api.GetSpeakersAsync()).Where(device => device.InAccount).ToList();
                var members = users.Where(person => person.Role == "member" && (user == null || person.Id == user.Id)).ToList();
                if (members.Count == 0) body.Children.Add(Note("还没有家庭成员。"));
                if (speakers.Count == 0) body.Children.Add(Note("没有读到可授权的音箱。"));
                if (user != null && speakers.Count > 0)
                {
                    var all = speakers.All(device => user.AlarmDevices.Contains(device.DeviceId));
                    body.Children.Add(ActionButton(all ? "全部收回" : "全部授权",
                        () => Save(api.SetMemberAlarmsAsync(user.Id, all ? Array.Empty<string>() : speakers.Select(device => device.DeviceId)))));
                }
                foreach (var speaker in speakers)
                {
                    var name = string.IsNullOrWhiteSpace(speaker.Alias) ? speaker.Name : speaker.Alias;
                    body.Children.Add(AccountDivider(Note(name), palette));
                    foreach (var person in members)
                        Toggle(body, person.DisplayName, person.AlarmDevices.Contains(speaker.DeviceId), enabled =>
                            Save(api.SetMemberAlarmsAsync(person.Id, enabled ? person.AlarmDevices.Append(speaker.DeviceId) :
                                person.AlarmDevices.Where(id => id != speaker.DeviceId))));
                }
                return;
            }
            if (user == null && selected != 0) return;
            if (tab == "设备" && user != null)
            {
                var devices = await api.GetUserDevicesAsync(user.Id);
                if (devices.Count == 0) body.Children.Add(Note("没有读到登录设备。"));
                foreach (var device in devices)
                {
                    var item = ActionButton(device.Current ? $"{device.Name} · 当前设备" : $"移除设备 · {device.Name}",
                        () => Save(api.KickUserDeviceAsync(user.Id, device.Kind, device.Id)));
                    item.IsEnabled = !device.Current;
                    body.Children.Add(item);
                }
                return;
            }
            if (tab == "歌单" && user != null && member)
            {
                body.Children.Add(Note("未指定管理者时全家都能改，指定后仅管理者和管理员能改。"));
                var lists = await api.GetAssignablePlaylistsAsync();
                var search = new TextBox { PlaceholderText = "找歌单" };
                var matches = new StackPanel();
                void Filter()
                {
                    matches.Children.Clear();
                    foreach (var list in lists.Where(item => item.Name.Contains(search.Text.Trim(), StringComparison.OrdinalIgnoreCase)))
                    {
                        var managers = users.Where(person => person.ListIds.Contains(list.Id)).ToList();
                        var names = managers.Count == 0 ? "全家可改" : string.Join("、", managers.Select(person => person.DisplayName));
                        Toggle(matches, $"{list.Name} · {names}", user.ListIds.Contains(list.Id), enabled =>
                        {
                            var others = managers.Select(person => person.Id).Where(id => id != user.Id);
                            return Save(api.SetListManagersAsync(list.Id, enabled ? others.Append(user.Id) : others));
                        });
                    }
                }
                if (lists.Count == 0) body.Children.Add(Note("还没有可以分配的歌单。"));
                if (lists.Count > 8) body.Children.Add(search);
                search.TextChanged += (_, _) => Filter();
                Filter();
                body.Children.Add(matches);
                return;
            }
            var login = new TextBox { Header = "用户名", Text = user?.Username ?? "", MaxLength = 20 };
            var nameBox = new TextBox { Header = "显示名", Text = user?.DisplayName ?? "", MaxLength = 20 };
            var password = new PasswordBox { Header = user == null ? "初始密码（至少 8 位）" : "新密码（至少 8 位）" };
            body.Children.Add(login);
            body.Children.Add(nameBox);
            if (user == null) body.Children.Add(password);
            body.Children.Add(ActionButton(user == null ? "添加成员" : "保存资料", () =>
                Save(api.SaveAccountAsync(user?.Id ?? 0, login.Text, nameBox.Text, user == null ? password.Password : null), user == null)));
            if (!member || user == null) return;
            body.Children.Add(password);
            body.Children.Add(Note("重设密码或停用后，该成员的设备将退出登录。"));
            body.Children.Add(ActionButton("重设密码", () => Save(api.ResetMemberPasswordAsync(user.Id, password.Password))));
            Toggle(body, "允许登录", !user.Disabled, enabled => Save(api.SetMemberDisabledAsync(user.Id, !enabled)));
            body.Children.Add(ActionButton("删除成员…", () =>
            {
                body.Children.Clear();
                body.Children.Add(Note($"确认删除 {user.DisplayName} 的账号和登录设备？歌单、闹钟将保留给全家。"));
                body.Children.Add(ActionButton("取消", Render));
                body.Children.Add(ActionButton("确认删除", () => Save(api.DeleteMemberAsync(user.Id), true)));
                return Task.CompletedTask;
            }));
        }

        await Render();
        await dialog.ShowAsync();
        if (changed && IsLoaded) await RefreshMultiUserCardAsync();
    }
}
