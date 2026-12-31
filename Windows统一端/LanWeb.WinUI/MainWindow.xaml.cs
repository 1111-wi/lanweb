using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Threading.Tasks;
using Microsoft.UI.Composition.SystemBackdrops;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Graphics;
using WinRT.Interop;
using ClientState = LanWebClient.WinUI.AppState;
using ClientServerConfig = LanWebClient.WinUI.ServerConfig;
using ClientBrowsePage = LanWebClient.WinUI.BrowsePage;
using ClientConnectPage = LanWebClient.WinUI.ConnectPage;
using ClientDiagnosticsPage = LanWebClient.WinUI.DiagnosticsPage;
using ClientTransfersPage = LanWebClient.WinUI.TransfersPage;
using ClientSettingsPage = LanWebClient.WinUI.SettingsPage;
using ClientTransferManager = LanWebClient.WinUI.TransferManager;

namespace LanWebDeploy_WinUI;

public sealed partial class MainWindow : Window
{
    private const string ModeServer = "server";
    private const string ModeClient = "client";

    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromMilliseconds(800) };
    private TrayIcon? _tray;
    private DispatcherTimer? _noticeTimer;
    private string _mode = ModeServer;
    private string _lastServerTag = "overview";
    private string _lastClientTag = "connect";
    private bool _loaded;
    private bool _suppressNav;
    private bool _syncConnections;
    private bool _refreshing;
    private bool _reallyClose;
    private long _lastUploadSeq = -1;
    private bool? _trayRunning;

    private static readonly string UiPrefsFolder =
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "LanWebUnified");
    private static readonly string UiPrefsPath = Path.Combine(UiPrefsFolder, "ui.json");

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attribute, ref int value, int size);

    private static readonly IntPtr HwndNotTopmost = new(-2);
    private const uint SwpNoSize = 0x0001;
    private const uint SwpNoMove = 0x0002;
    private const uint SwpNoActivate = 0x0010;

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int x, int y, int cx, int cy, uint flags);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr LoadImageW(IntPtr hInst, string name, uint type, int cx, int cy, uint load);

    [DllImport("user32.dll")]
    private static extern IntPtr SendMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern bool ShowWindowAsync(IntPtr hwnd, int command);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr hwnd);

    public Grid RootGridControl => RootGrid;

    public MainWindow()
    {
        InitializeComponent();
        LoadUiPrefs();
        Title = "局域网文件服务";
        AppWindow.Title = Title;
        if (AppIcon.Path is { } iconPath)
        {
            AppWindow.SetIcon(iconPath);
        }

        ConfigureWindow();
        InitializeBackdrop();
        ApplyWindowIcon();
        EnsureNotTopMost();

        _tray = new TrayIcon(this, ShowFromTray, OpenPageFromTray, StopServiceFromTray, ExitApp);
        AppWindow.Closing += OnWindowClosing;
        ClientTransferManager.Current.AllFinished += OnClientAllFinished;
        RootGrid.Loaded += RootGrid_Loaded;

        Closed += (_, _) =>
        {
            _timer.Stop();
            _noticeTimer?.Stop();
            ClientTransferManager.Current.AllFinished -= OnClientAllFinished;
            _tray?.Dispose();
            _tray = null;
            BackendClient.Shutdown();
        };
    }

    private async void RootGrid_Loaded(object sender, RoutedEventArgs e)
    {
        if (_loaded) return;
        _loaded = true;
        ApplyWindowIcon();
        EnsureNotTopMost();

        try { ClientState.Current.ApplyTheme(); } catch { }

        var startup = await ApplyStartupArgumentsAsync();
        if (startup.ServerArgs)
        {
            _mode = ModeServer;
            _lastServerTag = startup.OpenSettings ? "settings" : "overview";
        }

        ApplyModeChrome(true);
        await RefreshAsync();
        _timer.Tick += Timer_Tick;
        _timer.Start();
    }

    private async Task<(bool OpenSettings, bool ServerArgs)> ApplyStartupArgumentsAsync()
    {
        var args = Environment.GetCommandLineArgs();
        string? port = null;
        var autostart = false;
        var openSettings = false;
        var serverArgs = false;

        for (var i = 1; i < args.Length; i++)
        {
            switch (args[i].ToLowerInvariant())
            {
                case "--path":
                case "-p":
                    if (i + 1 < args.Length)
                    {
                        var added = await BackendClient.CommandAsync("add", new { path = args[++i] });
                        AppState.Current.Apply(added);
                    }
                    serverArgs = true;
                    break;
                case "--port":
                    if (i + 1 < args.Length) port = args[++i];
                    serverArgs = true;
                    break;
                case "--autostart":
                case "-a":
                    autostart = true;
                    serverArgs = true;
                    break;
                case "--settings":
                    openSettings = true;
                    serverArgs = true;
                    break;
            }
        }

        if (int.TryParse(port, out var portNumber) && portNumber is > 0 and <= 65535)
        {
            var state = await BackendClient.SetConfigAsync(new
            {
                port = portNumber,
                ip = AppState.Current.SelectedIp,
                read_only = AppState.Current.ReadOnly,
                live = AppState.Current.Live,
                auth = AppState.Current.Auth,
                auth_ttl = AppState.Current.AuthTtl,
                upload = AppState.Current.Upload,
                inbox = AppState.Current.Inbox,
            });
            AppState.Current.Apply(state);
        }

        if (autostart)
        {
            AppState.Current.Apply(await BackendClient.CommandAsync("start"));
        }

        return (openSettings, serverArgs);
    }

    private void ApplyWindowIcon()
    {
        try
        {
            var path = AppIcon.Path;
            if (path is null) return;
            var hwnd = WindowNative.GetWindowHandle(this);
            const uint imageIcon = 1;
            const uint lrLoadFromFile = 0x00000010;
            const uint wmSetIcon = 0x0080;
            var icon = LoadImageW(IntPtr.Zero, path, imageIcon, 32, 32, lrLoadFromFile);
            if (icon == IntPtr.Zero) return;
            SendMessage(hwnd, wmSetIcon, IntPtr.Zero, icon);
            SendMessage(hwnd, wmSetIcon, new IntPtr(1), icon);
        }
        catch
        {
        }
    }

    private void ApplyModeChrome(bool navigateToRemembered)
    {
        ModeSubtitleText.Text = _mode == ModeServer ? "服务端 · 点击选择模式" : "客户端 · 点击选择模式";
        SyncModeMenuState();
        FooterHintText.Text = _mode == ModeServer ? "Rust 服务后端" : "与安卓版共用接口";
        Title = _mode == ModeServer ? "局域网文件服务 · 服务端" : "局域网文件服务 · 客户端";
        AppWindow.Title = Title;

        _suppressNav = true;
        Nav.SelectedItem = null;
        Nav.MenuItems.Clear();
        if (_mode == ModeServer)
        {
            Nav.MenuItems.Add(CreateNavItem("概览", "\uE80F", "overview"));
            Nav.MenuItems.Add(CreateNavItem("发布站点", "\uE8B7", "sites"));
            Nav.MenuItems.Add(CreateNavItem("访问设备", "\uE977", "devices"));
            Nav.MenuItems.Add(CreateNavItem("上传收件箱", "\uE896", "inbox"));
            Nav.MenuItems.Add(CreateNavItem("运行日志", "\uE9D9", "logs"));
            Nav.MenuItems.Add(CreateNavItem("设置", "\uE713", "settings"));
        }
        else
        {
            Nav.MenuItems.Add(CreateNavItem("连接服务端", "\uE703", "connect"));
            Nav.MenuItems.Add(CreateNavItem("浏览文件", "\uE8B7", "browse"));
            Nav.MenuItems.Add(CreateNavItem("传输任务", "\uE896", "transfers"));
            Nav.MenuItems.Add(CreateNavItem("连接诊断", "\uE9D9", "diagnostics"));
            Nav.MenuItems.Add(CreateNavItem("设置", "\uE713", "settings"));
        }

        var targetTag = ResolveTargetTag();
        var targetItem = FindNavItem(targetTag) ?? Nav.MenuItems.OfType<NavigationViewItem>().FirstOrDefault();
        Nav.SelectedItem = targetItem;
        _suppressNav = false;

        RefreshConnections();
        if (navigateToRemembered)
        {
            Navigate(targetTag);
        }
    }

    private string ResolveTargetTag()
    {
        if (_mode == ModeServer)
        {
            if (FindNavItem(_lastServerTag) is null) _lastServerTag = "overview";
            return _lastServerTag;
        }

        if (_lastClientTag == "browse" && ClientState.Current.Connection is null)
        {
            _lastClientTag = "connect";
        }
        if (FindNavItem(_lastClientTag) is null)
        {
            _lastClientTag = ClientState.Current.Connection is null ? "connect" : "browse";
        }
        return _lastClientTag;
    }

    private static NavigationViewItem CreateNavItem(string content, string glyph, string tag)
        => new()
        {
            Content = content,
            Tag = tag,
            Icon = new FontIcon { Glyph = glyph },
        };

    private NavigationViewItem? FindNavItem(string tag)
        => Nav.MenuItems.OfType<NavigationViewItem>()
            .FirstOrDefault(x => string.Equals(x.Tag as string, tag, StringComparison.OrdinalIgnoreCase));

    private static string? ModeOfTag(string tag) => tag switch
    {
        "overview" or "sites" or "devices" or "inbox" or "logs" => "server",
        "connect" or "browse" or "transfers" or "diagnostics" => "client",
        _ => null,
    };

    private void StoreTag(string tag)
    {
        if (string.IsNullOrWhiteSpace(tag)) return;
        if (ModeOfTag(tag) == ModeServer || (tag == "settings" && _mode == ModeServer))
            _lastServerTag = tag;
        else if (ModeOfTag(tag) == ModeClient || (tag == "settings" && _mode == ModeClient))
            _lastClientTag = tag;
    }

    private void ModeServerItem_Click(object sender, RoutedEventArgs e)
        => SelectModeFromMenu(ModeServer);

    private void ModeClientItem_Click(object sender, RoutedEventArgs e)
        => SelectModeFromMenu(ModeClient);

    /// <summary>点击左上角模式按钮弹出选项菜单后，按选择的模式切换。</summary>
    private void SelectModeFromMenu(string mode)
    {
        if (!_loaded)
        {
            SyncModeMenuState();
            return;
        }
        if (_mode == mode)
        {
            SyncModeMenuState();
            return;
        }
        SaveCurrentTag();
        _mode = mode;
        SaveUiPrefs();
        SyncModeMenuState();
        ApplyModeChrome(true);
        ShowNotice(InfoBarSeverity.Informational,
            _mode == ModeServer ? "已切换至服务端" : "已切换至客户端",
            _mode == ModeServer ? "当前显示服务端页面，服务继续在后台运行。" : "当前显示客户端页面，可直接连接局域网内的服务端。",
            3);
    }

    private void SyncModeMenuState()
    {
        if (ModeServerItem is null || ModeClientItem is null) return;
        ModeServerItem.IsChecked = _mode == ModeServer;
        ModeClientItem.IsChecked = _mode == ModeClient;
    }

    private void SaveCurrentTag()
    {
        if (Nav.SelectedItem is NavigationViewItem item && item.Tag is string tag)
        {
            StoreTag(tag);
        }
    }

    private void LoadUiPrefs()
    {
        try
        {
            if (!File.Exists(UiPrefsPath)) return;
            var prefs = JsonSerializer.Deserialize<UiPrefs>(File.ReadAllText(UiPrefsPath),
                new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
            if (prefs is null) return;
            _mode = string.Equals(prefs.Mode, ModeClient, StringComparison.OrdinalIgnoreCase) ? ModeClient : ModeServer;
            if (!string.IsNullOrWhiteSpace(prefs.LastServerTag)) _lastServerTag = prefs.LastServerTag;
            if (!string.IsNullOrWhiteSpace(prefs.LastClientTag)) _lastClientTag = prefs.LastClientTag;
        }
        catch { }
    }

    private void SaveUiPrefs()
    {
        try
        {
            Directory.CreateDirectory(UiPrefsFolder);
            var prefs = new UiPrefs
            {
                Mode = _mode,
                LastServerTag = _lastServerTag,
                LastClientTag = _lastClientTag,
            };
            File.WriteAllText(UiPrefsPath, JsonSerializer.Serialize(prefs));
        }
        catch { }
    }

    private sealed class UiPrefs
    {
        public string Mode { get; set; } = ModeServer;
        public string LastServerTag { get; set; } = "overview";
        public string LastClientTag { get; set; } = "connect";
    }

    private void OnWindowClosing(AppWindow sender, AppWindowClosingEventArgs args)
    {
        if (_reallyClose) return;
        args.Cancel = true;
        HideToTray();
    }

    private void HideToTray()
    {
        if (_reallyClose) return;
        AppWindow.Hide();
        _tray?.ShowBalloon("局域网文件服务",
            _mode == ModeServer ? "程序已收进托盘，服务继续运行。" : "客户端仍在运行，窗口已收进托盘，双击图标可重新打开。");
    }

    public void ShowFromTray()
    {
        if (_reallyClose) return;
        try
        {
            AppWindow.Show();
            var hwnd = WindowNative.GetWindowHandle(this);
            ShowWindowAsync(hwnd, 9);
            SetForegroundWindow(hwnd);
            Activate();
            EnsureNotTopMost();
        }
        catch { }
    }

    private void OpenPageFromTray()
    {
        if (!AppState.Current.CanOpen) return;
        try
        {
            Process.Start(new ProcessStartInfo(AppState.Current.UrlDisplay) { UseShellExecute = true });
        }
        catch { }
    }

    private void OpenRecentFromTray(string item)
    {
        try
        {
            var url = item.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? item : "http://" + item;
            Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
        }
        catch { }
    }

    private async void StopServiceFromTray()
    {
        var state = await BackendClient.CommandAsync("stop");
        AppState.Current.Apply(state);
    }

    private void ExitApp()
    {
        if (_reallyClose) return;
        _reallyClose = true;
        _timer.Stop();
        try { AppWindow.Closing -= OnWindowClosing; } catch { }
        _tray?.Dispose();
        _tray = null;
        BackendClient.Shutdown();
        try { Close(); } catch { }
        Application.Current.Exit();
    }

    private void ConfigureWindow()
    {
        try
        {
            var display = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary);
            var work = display.WorkArea;
            var width = Math.Min(1280, Math.Max(960, work.Width - 96));
            var height = Math.Min(860, Math.Max(680, work.Height - 96));
            var x = work.X + Math.Max(0, (work.Width - width) / 2);
            var y = work.Y + Math.Max(0, (work.Height - height) / 2);
            AppWindow.MoveAndResize(new RectInt32(x, y, width, height));
        }
        catch
        {
            // 某些远程桌面/无显示器环境下无法取工作区，保留默认尺寸。
        }

        try
        {
            var hwnd = WindowNative.GetWindowHandle(this);
            var corner = 2; // DWMWCP_ROUND
            DwmSetWindowAttribute(hwnd, 33, ref corner, sizeof(int));
        }
        catch
        {
        }
    }

    /// <summary>明确把窗口移出 topmost 层，避免被托盘/激活逻辑或其他外部设置带到最前。</summary>
    private void EnsureNotTopMost()
    {
        try
        {
            var hwnd = WindowNative.GetWindowHandle(this);
            SetWindowPos(hwnd, HwndNotTopmost, 0, 0, 0, 0, SwpNoMove | SwpNoSize | SwpNoActivate);
        }
        catch { }
    }

    private void InitializeBackdrop()
    {
        var log = Path.Combine(Path.GetTempPath(), "lanweb_winui_backdrop.log");
        try
        {
            var supported = MicaController.IsSupported();
            SystemBackdrop = supported ? new MicaBackdrop { Kind = MicaKind.Base } : new DesktopAcrylicBackdrop();
            File.AppendAllText(log, $"{DateTime.Now:HH:mm:ss} micaSupported={supported} actual={SystemBackdrop?.GetType().Name}\n");
        }
        catch (Exception ex)
        {
            SystemBackdrop = new DesktopAcrylicBackdrop();
            File.AppendAllText(log, $"{DateTime.Now:HH:mm:ss} mica failed={ex.GetType().Name} actual={SystemBackdrop.GetType().Name}\n");
        }
    }

    private void Nav_SelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (!_loaded || _suppressNav) return;
        if (args.SelectedItemContainer?.Tag is string tag)
        {
            StoreTag(tag);
            Navigate(tag);
        }
        else if (args.SelectedItem is NavigationViewItem item && item.Tag is string itemTag)
        {
            StoreTag(itemTag);
            Navigate(itemTag);
        }
    }

    public void GoTo(string tag)
    {
        if (!_loaded) return;
        if (tag == "service") tag = "settings";
        if (tag == "browse" && ClientState.Current.Connection is null) tag = "connect";

        var requiredMode = ModeOfTag(tag);
        if (requiredMode is not null && _mode != requiredMode)
        {
            _mode = requiredMode;
            ApplyModeChrome(false);
        }

        StoreTag(tag);
        var item = FindNavItem(tag);
        if (item is not null && !ReferenceEquals(Nav.SelectedItem, item))
        {
            _suppressNav = true;
            Nav.SelectedItem = item;
            _suppressNav = false;
            Navigate(tag);
            return;
        }

        Navigate(tag);
    }

    private void Navigate(string tag)
    {
        try
        {
            File.AppendAllText(Path.Combine(Path.GetTempPath(), "lanweb_winui_nav.log"),
                $"{DateTime.Now:HH:mm:ss.fff} mode={_mode} nav={tag}\n");
        }
        catch { }

        if (tag == "browse" && ClientState.Current.Connection is null) tag = "connect";

        if (tag == "settings")
        {
            var desiredCategory = _mode == ModeServer ? "server" : "transfer";
            if (RootFrame.Content is ClientSettingsPage currentSettings)
            {
                currentSettings.ShowCategory(desiredCategory);
                return;
            }
        }

        Type pageType = tag switch
        {
            "overview" => typeof(OverviewPage),
            "sites" => typeof(SitesPage),
            "devices" => typeof(DevicesPage),
            "inbox" => typeof(InboxPage),
            "logs" => typeof(LogsPage),
            "settings" => typeof(ClientSettingsPage),
            "browse" => typeof(ClientBrowsePage),
            "transfers" => typeof(ClientTransfersPage),
            "diagnostics" => typeof(ClientDiagnosticsPage),
            "connect" => typeof(ClientConnectPage),
            _ => _mode == ModeServer ? typeof(OverviewPage) : typeof(ClientConnectPage),
        };

        if (RootFrame.CurrentSourcePageType == pageType)
        {
            if (pageType == typeof(ClientBrowsePage) && RootFrame.Content is ClientBrowsePage browse)
            {
                _ = browse.ReloadAsync();
            }
            return;
        }

        RootFrame.Navigate(pageType);
        if (pageType == typeof(ClientSettingsPage) && RootFrame.Content is ClientSettingsPage settings)
        {
            settings.ShowCategory(_mode == ModeServer ? "server" : "transfer");
        }
    }

    /// <summary>刷新顶部多连接切换器（连接建立、关闭或切换后调用）。</summary>
    public void RefreshConnections()
    {
        if (ConnectionBar is null || ConnSwitch is null) return;
        _syncConnections = true;
        try
        {
            var items = ClientState.Current.Connections;
            ConnSwitch.ItemsSource = null;
            ConnSwitch.ItemsSource = items;
            ConnSwitch.SelectedItem = ClientState.Current.Connection;
            ConnectionBar.Visibility = _mode == ModeClient && items.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        }
        finally { _syncConnections = false; }
    }

    private void ConnSwitch_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_syncConnections || !_loaded || _mode != ModeClient) return;
        if (ConnSwitch.SelectedItem is not ClientServerConfig cfg) return;
        if (ClientState.Current.Connection is not null && ClientState.KeyOf(ClientState.Current.Connection) == ClientState.KeyOf(cfg)) return;
        ClientState.Current.SelectConnection(cfg);
        OnConnectionChanged(cfg, false);
    }

    private void NewConnection_Click(object sender, RoutedEventArgs e) => GoTo("connect");

    private void CloseConnection_Click(object sender, RoutedEventArgs e)
    {
        var current = ClientState.Current.Connection;
        if (current is null) return;
        ClientState.Current.RemoveOpenConnection(current);
        RefreshConnections();
        if (ClientState.Current.Connection is null)
        {
            ShowNotice(InfoBarSeverity.Informational, "已关闭连接", "没有其他已打开的连接。");
            GoTo("connect");
            return;
        }
        OnConnectionChanged(ClientState.Current.Connection, false);
    }

    /// <summary>当前连接切换后同步刷新页面。</summary>
    public void OnConnectionChanged(ClientServerConfig? cfg, bool showNotice = true)
    {
        RefreshConnections();
        if (cfg is null) { GoTo("connect"); return; }
        if (showNotice) ShowNotice(InfoBarSeverity.Success, "已切换连接", $"{cfg.KindName} · {cfg.Host}:{cfg.Port}", 3);
        if (RootFrame.Content is ClientBrowsePage browse)
            _ = browse.ReloadAsync();
        else if (RootFrame.Content is ClientDiagnosticsPage diag)
            _ = diag.RefreshAsync();
        else
            GoTo("browse");
    }

    public void ShowNotice(InfoBarSeverity severity, string title, string message, int seconds = 6)
    {
        if (GlobalBar is null) return;
        GlobalBar.Severity = severity;
        GlobalBar.Title = title;
        GlobalBar.Message = message;
        GlobalBar.IsOpen = true;
        _noticeTimer ??= new DispatcherTimer();
        _noticeTimer.Stop();
        _noticeTimer.Interval = TimeSpan.FromSeconds(Math.Max(2, seconds));
        _noticeTimer.Tick -= NoticeTimer_Tick;
        _noticeTimer.Tick += NoticeTimer_Tick;
        _noticeTimer.Start();
    }

    private void NoticeTimer_Tick(object? sender, object e)
    {
        _noticeTimer?.Stop();
        GlobalBar.IsOpen = false;
    }

    private void OnClientAllFinished(object? sender, EventArgs e)
    {
        if (!ClientState.Current.Settings.DoneNotification) return;
        ShowNotice(InfoBarSeverity.Success, "传输完成", "下载和上传任务已全部结束。");
    }

    private async void Timer_Tick(object? sender, object e)
    {
        await RefreshAsync();
    }

    private async Task RefreshAsync()
    {
        if (_refreshing) return;
        _refreshing = true;
        try
        {
            var state = await BackendClient.CommandAsync("state");
            DispatcherQueue.TryEnqueue(() =>
            {
                AppState.Current.Apply(state);
                if (_tray is not null)
                {
                    _tray.UpdateState(state.Running, state.Recent.Take(5).ToArray(), OpenRecentFromTray);
                    if (_trayRunning != state.Running)
                    {
                        _trayRunning = state.Running;
                    }
                }
                if (state.UploadSeq > _lastUploadSeq && _lastUploadSeq >= 0)
                {
                    _tray?.ShowBalloon("收到新上传", string.IsNullOrEmpty(state.LastUpload) ? "上传收件箱有新文件" : state.LastUpload);
                }
                _lastUploadSeq = state.UploadSeq;
            });
        }
        catch
        {
            // 后端暂时不可用时保持上一次界面状态。
        }
        finally
        {
            _refreshing = false;
        }
    }
}
