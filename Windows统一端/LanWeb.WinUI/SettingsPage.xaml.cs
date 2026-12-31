using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Storage.Pickers;
using WinRT.Interop;
using ServerBackend = LanWebDeploy_WinUI.BackendClient;
using ServerBackendState = LanWebDeploy_WinUI.BackendState;
using ServerState = LanWebDeploy_WinUI.AppState;
using ServerAddrState = LanWebDeploy_WinUI.AddrState;

namespace LanWebClient.WinUI;

public sealed partial class SettingsPage : Page
{
    private readonly AppSettings _settings = AppState.Current.Settings;
    private TextBlock? _downloadPathText;
    private TextBlock? _statusText;
    private string _category = "server";
    private bool _suppressCategoryEvent;

    // 服务端设置控件
    private bool _serverLoading;
    private bool _serverSending;
    private bool _serverVisible;
    private List<ServerAddrState> _serverAddrs = new();
    private TextBox? _serverPortBox;
    private ComboBox? _serverIpCombo;
    private ToggleSwitch? _serverReadOnlyToggle;
    private ToggleSwitch? _serverLiveToggle;
    private ToggleSwitch? _serverAuthToggle;
    private ComboBox? _serverTtlCombo;
    private TextBox? _serverPinBox;
    private Button? _serverRegenButton;
    private TextBlock? _serverAuthStateText;
    private TextBlock? _serverAuthNoteText;
    private ToggleSwitch? _serverUploadToggle;
    private TextBox? _serverInboxBox;
    private Button? _serverInboxChooseButton;
    private Button? _serverInboxOpenButton;

    private static readonly SettingsCategory[] Categories =
    {
        new() { Key = "server", Title = "服务端设置", Subtitle = "连接、访问保护与上传", Glyph = "\uE774" },
        new() { Key = "transfer", Title = "客户端 · 传输与存储", Subtitle = "目录、归档、限速与保存位置", Glyph = "\uE8B7" },
        new() { Key = "browse", Title = "客户端 · 浏览与列表", Subtitle = "排序、字号与文件信息", Glyph = "\uE8A5" },
        new() { Key = "appearance", Title = "客户端 · 外观与个性化", Subtitle = "主题与界面", Glyph = "\uE790" },
        new() { Key = "privacy", Title = "客户端 · 连接与隐私", Subtitle = "最近连接与口令记忆", Glyph = "\uE72E" },
        new() { Key = "about", Title = "关于与维护", Subtitle = "版本、数据和传输记录", Glyph = "\uE946" },
    };

    public SettingsPage()
    {
        InitializeComponent();
        Loaded += SettingsPage_Loaded;
        Unloaded += (_, _) => DetachServerEvents();
    }

    private void SettingsPage_Loaded(object sender, RoutedEventArgs e)
    {
        if (CategoryList.ItemsSource is null)
        {
            CategoryList.ItemsSource = Categories;
            var index = Array.FindIndex(Categories, c => c.Key == _category);
            if (index < 0) index = 0;
            _suppressCategoryEvent = true;
            CategoryList.SelectedIndex = index;
            _suppressCategoryEvent = false;
        }
        ShowCategoryContent(_category);
    }

    /// <summary>由统一主窗口调用：切换到指定设置分栏。</summary>
    public void ShowCategory(string key)
    {
        if (!Categories.Any(c => c.Key == key)) key = "transfer";
        _category = key;
        if (CategoryList?.ItemsSource is null) return;

        for (var i = 0; i < Categories.Length; i++)
        {
            if (Categories[i].Key != key) continue;
            if (CategoryList.SelectedIndex != i)
            {
                _suppressCategoryEvent = true;
                CategoryList.SelectedIndex = i;
                _suppressCategoryEvent = false;
            }
            break;
        }
        ShowCategoryContent(key);
    }

    private void CategoryList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressCategoryEvent) return;
        if (CategoryList.SelectedItem is SettingsCategory category)
        {
            _category = category.Key;
            ShowCategoryContent(_category);
        }
    }

    private void ShowCategoryContent(string key)
    {
        if (SettingsPanel is null) return;
        DetachServerEvents();
        SettingsPanel.Children.Clear();
        _statusText = null;
        switch (key)
        {
            case "server":
                _serverVisible = true;
                BuildServer();
                break;
            case "browse":
                BuildBrowse();
                break;
            case "appearance":
                BuildAppearance();
                break;
            case "privacy":
                BuildPrivacy();
                break;
            case "about":
                BuildAbout();
                break;
            default:
                BuildTransfer();
                break;
        }
        SettingsPanel.Children.Add(StatusLine());
        if (key == "server")
        {
            ServerState.Current.StateChanged += ServerState_Changed;
            RefreshServerControls();
        }
    }

    // ───────────────────────── 服务端设置 ─────────────────────────

    private void BuildServer()
    {
        _serverLoading = true;
        try
        {
            var state = ServerState.Current;

            var connect = Section("连接", "端口 1–65535，被占用时会自动顺延。访问 IP 一般选当前 Wi-Fi 网卡。");
            var row = new Grid { ColumnSpacing = 10 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(130) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

            _serverPortBox = new TextBox { Header = "端口", Text = state.PortText };
            _serverPortBox.LostFocus += ServerPortBox_LostFocus;
            row.Children.Add(_serverPortBox);

            _serverAddrs = state.Addrs.ToList();
            _serverIpCombo = new ComboBox
            {
                Header = "访问 IP",
                HorizontalAlignment = HorizontalAlignment.Stretch,
                DisplayMemberPath = "Label",
                ItemsSource = _serverAddrs,
            };
            if (_serverAddrs.Count > 0)
            {
                _serverIpCombo.SelectedIndex = Math.Clamp(state.SelectedIp, 0, _serverAddrs.Count - 1);
            }
            _serverIpCombo.SelectionChanged += ServerIpCombo_SelectionChanged;
            Grid.SetColumn(_serverIpCombo, 1);
            row.Children.Add(_serverIpCombo);

            var refreshIp = new Button { Content = "刷新网卡", VerticalAlignment = VerticalAlignment.Bottom, Height = 32 };
            refreshIp.Click += ServerRefreshIp_Click;
            Grid.SetColumn(refreshIp, 2);
            row.Children.Add(refreshIp);

            connect.Children.Add(row);
            SettingsPanel.Children.Add(Card(connect));

            var access = Section("访问与保护", "修改端口、IP 或开关后会自动重启服务使其生效。");

            var (readOnlyPanel, readOnlyToggle) = ServerToggle(
                "只读模式", "发布目录只读，访客可浏览下载、不可改动", state.ReadOnly);
            _serverReadOnlyToggle = readOnlyToggle;
            access.Children.Add(readOnlyPanel);

            var (livePanel, liveToggle) = ServerToggle(
                "保存即刷新", "页面文件变动后，浏览器自动重载", state.Live);
            _serverLiveToggle = liveToggle;
            access.Children.Add(livePanel);

            var (authPanel, authToggle) = ServerToggle(
                "访问口令", "同网段陌生人需输入 6 位口令", state.Auth);
            _serverAuthToggle = authToggle;
            access.Children.Add(authPanel);

            var authRow = new Grid { ColumnSpacing = 8 };
            authRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            authRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            authRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            authRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            authRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            var pinLabel = new TextBlock { Text = "当前口令", VerticalAlignment = VerticalAlignment.Center };
            authRow.Children.Add(pinLabel);

            _serverPinBox = new TextBox
            {
                Width = 112,
                Text = state.Pin,
                IsReadOnly = true,
                FontFamily = new FontFamily("Consolas"),
                VerticalAlignment = VerticalAlignment.Center,
            };
            Grid.SetColumn(_serverPinBox, 1);
            authRow.Children.Add(_serverPinBox);

            _serverRegenButton = new Button { Content = "换一个", VerticalAlignment = VerticalAlignment.Center };
            _serverRegenButton.Click += ServerRegenPin_Click;
            Grid.SetColumn(_serverRegenButton, 2);
            authRow.Children.Add(_serverRegenButton);

            _serverTtlCombo = new ComboBox { MinWidth = 112, VerticalAlignment = VerticalAlignment.Center };
            _serverTtlCombo.Items.Add("仅本次");
            _serverTtlCombo.Items.Add("1 小时");
            _serverTtlCombo.Items.Add("今天");
            _serverTtlCombo.SelectedIndex = Math.Clamp(state.AuthTtl, 0, 2);
            _serverTtlCombo.SelectionChanged += ServerTtlCombo_SelectionChanged;
            Grid.SetColumn(_serverTtlCombo, 3);
            authRow.Children.Add(_serverTtlCombo);

            _serverAuthStateText = new TextBlock
            {
                Text = state.AuthStateText,
                VerticalAlignment = VerticalAlignment.Center,
            };
            Grid.SetColumn(_serverAuthStateText, 4);
            authRow.Children.Add(_serverAuthStateText);
            access.Children.Add(authRow);

            _serverAuthNoteText = new TextBlock
            {
                Text = state.AuthNote,
                Style = CaptionStyle(),
            };
            access.Children.Add(_serverAuthNoteText);

            var (uploadPanel, uploadToggle) = ServerToggle(
                "允许上传", "网页右下角显示上传按钮，手机可传文件回电脑", state.Upload);
            _serverUploadToggle = uploadToggle;
            access.Children.Add(uploadPanel);

            var inboxRow = new Grid { ColumnSpacing = 8 };
            inboxRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            inboxRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            inboxRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            inboxRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var inboxLabel = new TextBlock { Text = "接收目录", VerticalAlignment = VerticalAlignment.Center };
            inboxRow.Children.Add(inboxLabel);

            _serverInboxBox = new TextBox { Text = state.Inbox, IsReadOnly = true };
            Grid.SetColumn(_serverInboxBox, 1);
            inboxRow.Children.Add(_serverInboxBox);

            _serverInboxChooseButton = new Button { Content = "选择", IsEnabled = state.Upload };
            _serverInboxChooseButton.Click += ServerChooseInbox_Click;
            Grid.SetColumn(_serverInboxChooseButton, 2);
            inboxRow.Children.Add(_serverInboxChooseButton);

            _serverInboxOpenButton = new Button { Content = "打开", IsEnabled = state.Upload };
            _serverInboxOpenButton.Click += ServerOpenInbox_Click;
            Grid.SetColumn(_serverInboxOpenButton, 3);
            inboxRow.Children.Add(_serverInboxOpenButton);

            access.Children.Add(inboxRow);
            SettingsPanel.Children.Add(Card(access));
        }
        finally
        {
            _serverLoading = false;
        }
    }

    private (StackPanel Panel, ToggleSwitch Switch) ServerToggle(string header, string description, bool value)
    {
        var toggle = new ToggleSwitch
        {
            Header = header,
            OnContent = "开启",
            OffContent = "关闭",
            IsOn = value,
        };
        toggle.Toggled += async (_, _) =>
        {
            if (_serverLoading) return;
            await SendServerConfigAsync();
        };
        var panel = new StackPanel { Spacing = 4 };
        panel.Children.Add(toggle);
        panel.Children.Add(new TextBlock
        {
            Text = description,
            Style = CaptionStyle(),
            Margin = new Thickness(0, -4, 0, 0),
        });
        return (panel, toggle);
    }

    private void ServerState_Changed(object? sender, EventArgs e)
    {
        if (!_serverVisible) return;
        if (DispatcherQueue.HasThreadAccess) RefreshServerControls();
        else DispatcherQueue.TryEnqueue(RefreshServerControls);
    }

    private void RefreshServerControls()
    {
        if (_serverLoading || _serverPortBox is null) return;
        var state = ServerState.Current;
        _serverLoading = true;
        try
        {
            if (_serverPortBox.FocusState == FocusState.Unfocused && _serverPortBox.Text != state.PortText)
            {
                _serverPortBox.Text = state.PortText;
            }

            if (_serverIpCombo is not null)
            {
                var addrs = state.Addrs.ToList();
                if (!_serverAddrs.SequenceEqual(addrs))
                {
                    _serverAddrs = addrs;
                    _serverIpCombo.ItemsSource = _serverAddrs;
                }
                if (_serverAddrs.Count > 0)
                {
                    var index = Math.Clamp(state.SelectedIp, 0, _serverAddrs.Count - 1);
                    if (_serverIpCombo.SelectedIndex != index) _serverIpCombo.SelectedIndex = index;
                }
            }

            if (_serverReadOnlyToggle is not null) _serverReadOnlyToggle.IsOn = state.ReadOnly;
            if (_serverLiveToggle is not null) _serverLiveToggle.IsOn = state.Live;
            if (_serverAuthToggle is not null) _serverAuthToggle.IsOn = state.Auth;

            if (_serverTtlCombo is not null)
            {
                var index = Math.Clamp(state.AuthTtl, 0, 2);
                if (_serverTtlCombo.SelectedIndex != index) _serverTtlCombo.SelectedIndex = index;
            }
            if (_serverPinBox is not null) _serverPinBox.Text = state.Pin;
            if (_serverRegenButton is not null) _serverRegenButton.IsEnabled = state.Auth;
            if (_serverAuthStateText is not null) _serverAuthStateText.Text = state.AuthStateText;
            if (_serverAuthNoteText is not null) _serverAuthNoteText.Text = state.AuthNote;

            if (_serverUploadToggle is not null) _serverUploadToggle.IsOn = state.Upload;
            if (_serverInboxBox is not null) _serverInboxBox.Text = state.Inbox;
            if (_serverInboxChooseButton is not null) _serverInboxChooseButton.IsEnabled = state.Upload;
            if (_serverInboxOpenButton is not null) _serverInboxOpenButton.IsEnabled = state.Upload;
        }
        finally
        {
            _serverLoading = false;
        }
    }

    private object CurrentServerConfig(string? inboxOverride = null)
    {
        var state = ServerState.Current;
        var port = int.TryParse(_serverPortBox?.Text, out var parsedPort) && parsedPort is > 0 and <= 65535
            ? parsedPort
            : state.Port;
        var ip = _serverIpCombo?.SelectedIndex >= 0 ? _serverIpCombo.SelectedIndex : state.SelectedIp;
        return new
        {
            port,
            ip,
            read_only = _serverReadOnlyToggle?.IsOn ?? state.ReadOnly,
            live = _serverLiveToggle?.IsOn ?? state.Live,
            auth = _serverAuthToggle?.IsOn ?? state.Auth,
            auth_ttl = _serverTtlCombo?.SelectedIndex >= 0 ? _serverTtlCombo.SelectedIndex : state.AuthTtl,
            upload = _serverUploadToggle?.IsOn ?? state.Upload,
            inbox = inboxOverride ?? state.Inbox,
        };
    }

    private async Task SendServerConfigAsync()
    {
        if (_serverLoading || _serverSending) return;
        _serverSending = true;
        try
        {
            var state = await ServerBackend.SetConfigAsync(CurrentServerConfig());
            ServerState.Current.Apply(state);
            RefreshServerControls();
            SetStatus("服务端设置已保存并重启服务生效。");
        }
        catch (Exception ex)
        {
            SetStatus("服务端设置保存失败：" + ex.Message);
        }
        finally
        {
            _serverSending = false;
        }
    }

    private async void ServerPortBox_LostFocus(object sender, RoutedEventArgs e)
    {
        if (_serverLoading || _serverPortBox is null) return;
        if (!int.TryParse(_serverPortBox.Text, out var port) || port is < 1 or > 65535)
        {
            _serverLoading = true;
            _serverPortBox.Text = ServerState.Current.PortText;
            _serverLoading = false;
            return;
        }
        await SendServerConfigAsync();
    }

    private async void ServerIpCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_serverLoading) return;
        await SendServerConfigAsync();
    }

    private async void ServerTtlCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_serverLoading) return;
        await SendServerConfigAsync();
    }

    private async void ServerRegenPin_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            var state = await ServerBackend.CommandAsync("regen");
            ServerState.Current.Apply(state);
            RefreshServerControls();
            SetStatus("已生成新口令。");
        }
        catch (Exception ex)
        {
            SetStatus("生成口令失败：" + ex.Message);
        }
    }

    private async void ServerRefreshIp_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            _serverLoading = true;
            var state = await ServerBackend.CommandAsync("refresh_ip");
            ServerState.Current.Apply(state);
            _serverLoading = false;
            RefreshServerControls();
            SetStatus("网卡列表已刷新。");
        }
        catch (Exception ex)
        {
            _serverLoading = false;
            SetStatus("刷新网卡失败：" + ex.Message);
        }
    }

    private async void ServerChooseInbox_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            var picker = new FolderPicker();
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(App.MainWindow!));
            picker.FileTypeFilter.Add("*");
            var folder = await picker.PickSingleFolderAsync();
            if (folder is null) return;
            var state = await ServerBackend.SetConfigAsync(CurrentServerConfig(folder.Path));
            ServerState.Current.Apply(state);
            RefreshServerControls();
            SetStatus("服务端接收目录已更新。");
        }
        catch (Exception ex)
        {
            SetStatus("选择接收目录失败：" + ex.Message);
        }
    }

    private void ServerOpenInbox_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            var path = ServerState.Current.Inbox;
            if (!string.IsNullOrWhiteSpace(path))
            {
                Process.Start(new ProcessStartInfo(path) { UseShellExecute = true });
            }
        }
        catch { }
    }

    private void DetachServerEvents()
    {
        ServerState.Current.StateChanged -= ServerState_Changed;
        _serverVisible = false;
        _serverPortBox = null;
        _serverIpCombo = null;
        _serverReadOnlyToggle = null;
        _serverLiveToggle = null;
        _serverAuthToggle = null;
        _serverTtlCombo = null;
        _serverPinBox = null;
        _serverRegenButton = null;
        _serverAuthStateText = null;
        _serverAuthNoteText = null;
        _serverUploadToggle = null;
        _serverInboxBox = null;
        _serverInboxChooseButton = null;
        _serverInboxOpenButton = null;
    }

    // ───────────────────────── 客户端设置 ─────────────────────────

    private void BuildTransfer()
    {
        var queue = Section("下载队列", "同时传输任务控制整体并发；多线程下载只对大文件分段，小于 1 MB 自动走单线程。");
        var parallel = new ComboBox { Header = "同时传输任务", HorizontalAlignment = HorizontalAlignment.Stretch };
        parallel.Items.Add(new ComboBoxItem { Content = "1 个（最省资源）", Tag = 1 });
        parallel.Items.Add(new ComboBoxItem { Content = "2 个（推荐）", Tag = 2 });
        parallel.Items.Add(new ComboBoxItem { Content = "3 个（最快）", Tag = 3 });
        parallel.SelectedIndex = Math.Clamp(_settings.MaxParallel, 1, 3) - 1;
        parallel.SelectionChanged += (_, _) =>
        {
            if (parallel.SelectedItem is ComboBoxItem item && item.Tag is int n)
            {
                _settings.MaxParallel = n;
                Save();
                SetStatus($"同时传输任务已设为 {n} 个。");
            }
        };
        queue.Children.Add(parallel);

        var threads = new ComboBox { Header = "多线程下载（单个文件）", HorizontalAlignment = HorizontalAlignment.Stretch };
        foreach (var n in new[] { 1, 2, 4, 8 })
        {
            threads.Items.Add(new ComboBoxItem
            {
                Content = n == 1 ? "1 段（关闭多线程）" : n == 4 ? "4 段（推荐）" : n + " 段",
                Tag = n
            });
        }
        threads.SelectedIndex = _settings.DownloadThreads switch { 1 => 0, 2 => 1, 8 => 3, _ => 2 };
        threads.SelectionChanged += (_, _) =>
        {
            if (threads.SelectedItem is ComboBoxItem item && item.Tag is int n)
            {
                _settings.DownloadThreads = n;
                Save();
                SetStatus(n == 1 ? "已关闭多线程下载。" : $"多线程下载已设为 {n} 段。");
            }
        };
        queue.Children.Add(threads);
        queue.Children.Add(Toggle("下载完成提示", "全部下载和上传任务结束时，在窗口底部显示提示。", _settings.DoneNotification,
            v => { _settings.DoneNotification = v; Save(); }));
        SettingsPanel.Children.Add(Card(queue));

        var section = Section("保存方式", "下载文件默认放在用户下载目录下的「局域网文件服务」文件夹。");
        var pathRow = new Grid { ColumnSpacing = 10 };
        pathRow.ColumnDefinitions.Add(new ColumnDefinition());
        pathRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        _downloadPathText = new TextBlock
        {
            Text = _settings.EffectiveDownloadFolder,
            TextTrimming = TextTrimming.CharacterEllipsis,
            VerticalAlignment = VerticalAlignment.Center,
            TextWrapping = TextWrapping.NoWrap
        };
        pathRow.Children.Add(_downloadPathText);
        var choose = new Button { Content = "选择文件夹…" };
        choose.Click += async (_, _) => await ChooseDownloadFolderAsync();
        Grid.SetColumn(choose, 1);
        pathRow.Children.Add(choose);
        section.Children.Add(pathRow);
        section.Children.Add(Toggle("按站点分文件夹", "下载时把文件放进以站点名命名的子目录。", _settings.SiteFolder,
            v => { _settings.SiteFolder = v; Save(); }));
        section.Children.Add(Toggle("按日期归档", "在保存目录下增加 yyyy-MM-dd 日期文件夹。", _settings.DateFolder,
            v => { _settings.DateFolder = v; Save(); }));
        SettingsPanel.Children.Add(Card(section));

        var speed = Section("速度上限", "按单个任务生效，0 表示不限速。下载限速对多线程下载的各分段合并计算；上传限速在发送时生效。");
        var dl = new NumberBox
        {
            Header = "下载速度上限（KB/s）",
            Minimum = 0, Maximum = 1048576, SmallChange = 64,
            Value = Math.Clamp(_settings.DownloadLimitKBps, 0, 1048576),
            SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact,
            HorizontalAlignment = HorizontalAlignment.Stretch
        };
        dl.ValueChanged += (_, e) =>
        {
            if (double.IsNaN(e.NewValue)) return;
            _settings.DownloadLimitKBps = (int)Math.Clamp(Math.Round(e.NewValue), 0, 1048576);
            Save();
            SetStatus(_settings.DownloadLimitKBps == 0 ? "下载不限速。" : $"下载速度上限已设为 {_settings.DownloadLimitKBps} KB/s（新任务生效）。");
        };
        speed.Children.Add(dl);
        var ul = new NumberBox
        {
            Header = "上传速度上限（KB/s）",
            Minimum = 0, Maximum = 1048576, SmallChange = 64,
            Value = Math.Clamp(_settings.UploadLimitKBps, 0, 1048576),
            SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact,
            HorizontalAlignment = HorizontalAlignment.Stretch
        };
        ul.ValueChanged += (_, e) =>
        {
            if (double.IsNaN(e.NewValue)) return;
            _settings.UploadLimitKBps = (int)Math.Clamp(Math.Round(e.NewValue), 0, 1048576);
            Save();
            SetStatus(_settings.UploadLimitKBps == 0 ? "上传不限速。" : $"上传速度上限已设为 {_settings.UploadLimitKBps} KB/s（新任务生效）。");
        };
        speed.Children.Add(ul);
        SettingsPanel.Children.Add(Card(speed));

        var conflict = Section("上传重名处理", "上传前也可以在浏览页「上传」菜单里临时选择；服务端版本低于 2.4.0 时只会自动重命名。");
        var conflictBox = new ComboBox { Header = "目标目录存在同名文件时", HorizontalAlignment = HorizontalAlignment.Stretch };
        conflictBox.Items.Add(new ComboBoxItem { Content = "自动重命名，如 文件 (1).txt", Tag = "rename" });
        conflictBox.Items.Add(new ComboBoxItem { Content = "跳过这个文件", Tag = "skip" });
        conflictBox.Items.Add(new ComboBoxItem { Content = "覆盖已有文件", Tag = "overwrite" });
        conflictBox.SelectedIndex = _settings.UploadConflict switch { "skip" => 1, "overwrite" => 2, _ => 0 };
        conflictBox.SelectionChanged += (_, _) =>
        {
            if (conflictBox.SelectedItem is ComboBoxItem item)
            {
                _settings.UploadConflict = item.Tag?.ToString() ?? "rename";
                Save();
                SetStatus("上传重名处理已更新。");
            }
        };
        conflict.Children.Add(conflictBox);
        SettingsPanel.Children.Add(Card(conflict));
    }

    private void BuildBrowse()
    {
        var section = Section("列表显示", "只影响当前 Windows 客户端的浏览页。");
        var sort = new ComboBox { Header = "文件排序", HorizontalAlignment = HorizontalAlignment.Stretch };
        sort.Items.Add(new ComboBoxItem { Content = "按名称", Tag = "name" });
        sort.Items.Add(new ComboBoxItem { Content = "按类型（扩展名）", Tag = "type" });
        sort.Items.Add(new ComboBoxItem { Content = "按修改时间（新→旧）", Tag = "time" });
        sort.Items.Add(new ComboBoxItem { Content = "按大小（大→小）", Tag = "size" });
        sort.SelectedIndex = _settings.Sort switch { "type" => 1, "time" => 2, "size" => 3, _ => 0 };
        sort.SelectionChanged += (_, _) =>
        {
            if (sort.SelectedItem is ComboBoxItem item)
            {
                _settings.Sort = item.Tag?.ToString() ?? "name";
                Save();
            }
        };
        section.Children.Add(sort);

        var view = new ComboBox { Header = "默认文件视图", HorizontalAlignment = HorizontalAlignment.Stretch };
        view.Items.Add(new ComboBoxItem { Content = "列表视图（紧凑、加载快）", Tag = "list" });
        view.Items.Add(new ComboBoxItem { Content = "网格 / 缩略图视图（大文件夹虚拟化加载）", Tag = "grid" });
        view.SelectedIndex = _settings.ViewMode == "grid" ? 1 : 0;
        view.SelectionChanged += (_, _) =>
        {
            if (view.SelectedItem is ComboBoxItem item)
            {
                _settings.ViewMode = item.Tag?.ToString() ?? "list";
                Save();
            }
        };
        section.Children.Add(view);
        section.Children.Add(new TextBlock
        {
            Text = "浏览页工具栏还提供「搜索当前目录」「按类型排序」「按修改时间倒序」以及列表 / 网格视图即时切换。",
            Style = CaptionStyle(),
            TextWrapping = TextWrapping.Wrap
        });
        section.Children.Add(Toggle("大字号文件列表", "文件名更大，便于触控或远距离查看。", _settings.BigFont,
            v => { _settings.BigFont = v; Save(); }));
        section.Children.Add(Toggle("显示文件详情", "在文件名下显示大小和修改时间。", _settings.FileDetails,
            v => { _settings.FileDetails = v; Save(); }));
        SettingsPanel.Children.Add(Card(section));
    }

    private void BuildAppearance()
    {
        var section = Section("主题", "跟随系统或固定深色/浅色；窗口继续使用 Mica 材质。");
        var theme = new ComboBox { Header = "界面主题", HorizontalAlignment = HorizontalAlignment.Stretch };
        theme.Items.Add(new ComboBoxItem { Content = "跟随系统", Tag = "system" });
        theme.Items.Add(new ComboBoxItem { Content = "浅色", Tag = "light" });
        theme.Items.Add(new ComboBoxItem { Content = "深色", Tag = "dark" });
        theme.SelectedIndex = _settings.Theme switch { "light" => 1, "dark" => 2, _ => 0 };
        theme.SelectionChanged += (_, _) =>
        {
            if (theme.SelectedItem is ComboBoxItem item)
            {
                _settings.Theme = item.Tag?.ToString() ?? "system";
                Save();
                AppState.Current.ApplyTheme();
            }
        };
        section.Children.Add(theme);
        SettingsPanel.Children.Add(Card(section));
    }

    private void BuildPrivacy()
    {
        var section = Section("连接与隐私", "最近连接最多保留 5 个服务端。");
        section.Children.Add(Toggle("记住最近连接口令", "关闭后会立即清除最近连接里保存的口令。", _settings.RememberPin,
            v =>
            {
                _settings.RememberPin = v;
                if (!v) AppState.Current.DropPins();
                Save();
            }));
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var drop = new Button { Content = "清除已保存口令" };
        drop.Click += (_, _) =>
        {
            AppState.Current.DropPins();
            SetStatus("已清除最近连接中的口令。");
        };
        var clear = new Button { Content = "清空最近连接" };
        clear.Click += (_, _) =>
        {
            AppState.Current.ClearRecent();
            SetStatus("最近连接已清空。");
        };
        buttons.Children.Add(drop);
        buttons.Children.Add(clear);
        section.Children.Add(buttons);
        SettingsPanel.Children.Add(Card(section));
    }

    private void BuildAbout()
    {
        var section = Section("关于", "局域网文件服务 Windows 统一端 v3.1.0 · 服务端 + 客户端 · WinUI 3 / Windows App SDK 1.8");
        section.Children.Add(new TextBlock
        {
            Text = "同一程序内点击左上角「局域网文件服务」大图标弹出选项菜单，选择服务端或客户端后切换：服务端提供站点发布、访问保护、上传收件箱与运行日志；客户端复用 /__api 接口连接 Windows / 安卓服务端，支持断点续传、限速、搜索排序、多连接切换与连接诊断。",
            TextWrapping = TextWrapping.Wrap,
            Style = CaptionStyle()
        });
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var clear = new Button { Content = "清理已结束的传输记录" };
        clear.Click += (_, _) =>
        {
            TransferManager.Current.ClearFinished();
            SetStatus("已清理结束的传输记录。");
        };
        var open = new Button { Content = "打开数据目录" };
        open.Click += (_, _) => OpenDataFolder();
        buttons.Children.Add(clear);
        buttons.Children.Add(open);
        section.Children.Add(buttons);
        section.Children.Add(new TextBlock
        {
            Text = "客户端数据目录：" + AppState.Current.DataFolder,
            Style = CaptionStyle(),
            TextWrapping = TextWrapping.Wrap
        });
        SettingsPanel.Children.Add(Card(section));
    }

    private async Task ChooseDownloadFolderAsync()
    {
        var picker = new FolderPicker();
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(App.MainWindow!));
        picker.FileTypeFilter.Add("*");
        var folder = await picker.PickSingleFolderAsync();
        if (folder is null) return;
        _settings.DownloadFolder = folder.Path;
        if (_downloadPathText is not null) _downloadPathText.Text = folder.Path;
        Save();
        SetStatus("下载目录已更新。");
    }

    private void OpenDataFolder()
    {
        try
        {
            Directory.CreateDirectory(AppState.Current.DataFolder);
            Process.Start(new ProcessStartInfo("explorer.exe", AppState.Current.DataFolder) { UseShellExecute = true });
        }
        catch { }
    }

    private void Save() => AppState.Current.SaveSettings();

    private void SetStatus(string text)
    {
        if (_statusText is null) return;
        _statusText.Text = text;
    }

    private StackPanel Section(string title, string caption)
    {
        var panel = new StackPanel { Spacing = 12 };
        panel.Children.Add(new TextBlock { Text = title, Style = SectionTitleStyle() });
        panel.Children.Add(new TextBlock { Text = caption, Style = CaptionStyle() });
        return panel;
    }

    private static StackPanel Toggle(string header, string description, bool value, Action<bool> changed)
    {
        var toggle = new ToggleSwitch
        {
            Header = header,
            OnContent = "开启",
            OffContent = "关闭",
            IsOn = value
        };
        var hint = new TextBlock { Text = description, Style = CaptionStyle(), Margin = new Thickness(0, -4, 0, 0) };
        var panel = new StackPanel { Spacing = 4 };
        panel.Children.Add(toggle);
        panel.Children.Add(hint);
        toggle.Toggled += (_, _) => changed(toggle.IsOn);
        return panel;
    }

    private Border Card(UIElement content)
        => new() { Style = (Style)Application.Current.Resources["CardStyle"], Child = content };

    private TextBlock StatusLine()
    {
        _statusText = new TextBlock { Style = CaptionStyle(), Margin = new Thickness(2, 0, 2, 8) };
        return _statusText;
    }

    private static Style? CaptionStyle() => Application.Current.Resources["CaptionStyle"] as Style;
    private static Style? SectionTitleStyle() => Application.Current.Resources["SectionTitleStyle"] as Style;
}
