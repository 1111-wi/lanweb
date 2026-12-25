using System;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Graphics;
using WinRT.Interop;

namespace LanWebClient.WinUI;

public sealed partial class MainWindow : Window
{
    private bool _loaded;
    private bool _exiting;
    private DispatcherTimer? _noticeTimer;
    private TrayIcon? _tray;
    private bool _syncConnections;

    public Grid RootGridControl => RootGrid;

    public MainWindow()
    {
        InitializeComponent();
        Title = "局域网文件服务 · Windows 客户端";
        AppWindow.Title = Title;
        try
        {
            var icon = Path.Combine(AppContext.BaseDirectory, "Assets", "AppIcon.ico");
            if (File.Exists(icon)) AppWindow.SetIcon(icon);
        }
        catch { }

        RootGrid.Loaded += RootGrid_Loaded;
        TransferManager.Current.AllFinished += OnAllFinished;
        AppWindow.Closing += AppWindow_Closing;
        Closed += (_, _) =>
        {
            _noticeTimer?.Stop();
            TransferManager.Current.AllFinished -= OnAllFinished;
            _tray?.Dispose();
            _tray = null;
        };
    }

    /// <summary>窗口激活后再设置尺寸，避免被 WinUI 的默认 800×600 覆盖。</summary>
    public void ApplyInitialBounds()
    {
        try
        {
            var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary);
            if (area is null) return;
            var work = area.WorkArea;
            var width = Math.Min(1280, Math.Max(900, work.Width - 96));
            var height = Math.Min(860, Math.Max(640, work.Height - 96));
            var x = work.X + Math.Max(0, (work.Width - width) / 2);
            var y = work.Y + Math.Max(0, (work.Height - height) / 2);
            AppWindow.MoveAndResize(new RectInt32(x, y, width, height));
        }
        catch { }
    }

    private void RootGrid_Loaded(object sender, RoutedEventArgs e)
    {
        if (_loaded) return;
        _loaded = true;
        ApplyInitialBounds();
        AppState.Current.ApplyTheme();
        try { _tray = new TrayIcon(WindowNative.GetWindowHandle(this), ShowFromTray, ExitFromTray); } catch { }
        RefreshConnections();
        GoTo(AppState.Current.Connection is null ? "connect" : "browse");
    }

    /// <summary>刷新顶部多连接切换器（连接建立、关闭或切换后调用）。</summary>
    public void RefreshConnections()
    {
        _syncConnections = true;
        try
        {
            var items = AppState.Current.Connections;
            ConnSwitch.ItemsSource = null;
            ConnSwitch.ItemsSource = items;
            ConnSwitch.SelectedItem = AppState.Current.Connection;
            ConnectionBar.Visibility = items.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        }
        finally { _syncConnections = false; }
    }

    private void ConnSwitch_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_syncConnections || !_loaded) return;
        if (ConnSwitch.SelectedItem is not ServerConfig cfg) return;
        if (AppState.Current.Connection is not null && AppState.KeyOf(AppState.Current.Connection) == AppState.KeyOf(cfg)) return;
        AppState.Current.SelectConnection(cfg);
        OnConnectionChanged(cfg, false);
    }

    private void NewConnection_Click(object sender, RoutedEventArgs e) => GoTo("connect");

    private void CloseConnection_Click(object sender, RoutedEventArgs e)
    {
        var current = AppState.Current.Connection;
        if (current is null) return;
        AppState.Current.RemoveOpenConnection(current);
        RefreshConnections();
        if (AppState.Current.Connection is null)
        {
            ShowNotice(InfoBarSeverity.Informational, "已关闭连接", "没有其他已打开的连接。");
            GoTo("connect");
            return;
        }
        OnConnectionChanged(AppState.Current.Connection, false);
    }

    /// <summary>当前连接切换后同步刷新页面。</summary>
    public void OnConnectionChanged(ServerConfig? cfg, bool showNotice = true)
    {
        RefreshConnections();
        if (cfg is null) { GoTo("connect"); return; }
        if (showNotice) ShowNotice(InfoBarSeverity.Success, "已切换连接", $"{cfg.KindName} · {cfg.Host}:{cfg.Port}", 3);
        if (ContentFrame.Content is BrowsePage browse)
            _ = browse.ReloadAsync();
        else if (ContentFrame.Content is DiagnosticsPage diag)
            _ = diag.RefreshAsync();
        else
            GoTo("browse");
    }

    private void AppWindow_Closing(AppWindow sender, AppWindowClosingEventArgs args)
    {
        if (_exiting) return;
        args.Cancel = true;
        HideToTray();
    }

    private void HideToTray()
    {
        if (_exiting) return;
        AppWindow.Hide();
        _tray?.ShowBalloon("客户端仍在运行", "窗口已收进托盘，双击图标可重新打开。");
    }

    public void ShowFromTray()
    {
        if (_exiting) return;
        try
        {
            AppWindow.Show();
            var hwnd = WindowNative.GetWindowHandle(this);
            ShowWindowAsync(hwnd, 9);
            SetForegroundWindow(hwnd);
            Activate();
            AppWindow.MoveInZOrderAtTop();
        }
        catch { }
    }

    private void ExitFromTray()
    {
        if (_exiting) return;
        _exiting = true;
        try { AppWindow.Closing -= AppWindow_Closing; } catch { }
        _tray?.Dispose();
        _tray = null;
        try { Close(); } catch { }
        Application.Current.Exit();
    }

    public void GoTo(string tag)
    {
        if (!_loaded) return;
        if (tag == "browse" && AppState.Current.Connection is null) tag = "connect";
        var item = Nav.MenuItems.OfType<NavigationViewItem>()
            .FirstOrDefault(x => string.Equals(x.Tag as string, tag, StringComparison.OrdinalIgnoreCase));
        if (item is not null && !ReferenceEquals(Nav.SelectedItem, item))
        {
            Nav.SelectedItem = item;
            return;
        }
        Navigate(tag);
    }

    private void Nav_SelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (!_loaded || args.SelectedItem is not NavigationViewItem item) return;
        Navigate(item.Tag as string ?? "connect");
    }

    private void Navigate(string tag)
    {
        if (tag == "browse" && AppState.Current.Connection is null) tag = "connect";
        Type pageType = tag switch
        {
            "browse" => typeof(BrowsePage),
            "transfers" => typeof(TransfersPage),
            "diagnostics" => typeof(DiagnosticsPage),
            "settings" => typeof(SettingsPage),
            _ => typeof(ConnectPage)
        };
        if (ContentFrame.CurrentSourcePageType == pageType)
        {
            if (ContentFrame.Content is BrowsePage browse && tag == "browse")
                _ = browse.ReloadAsync();
            return;
        }
        ContentFrame.Navigate(pageType);
    }

    public void ShowNotice(InfoBarSeverity severity, string title, string message, int seconds = 6)
    {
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

    private void OnAllFinished(object? sender, EventArgs e)
    {
        if (!AppState.Current.Settings.DoneNotification) return;
        ShowNotice(InfoBarSeverity.Success, "传输完成", "下载和上传任务已全部结束。");
    }

    [DllImport("user32.dll")]
    private static extern bool ShowWindowAsync(IntPtr hwnd, int command);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr hwnd);
}
