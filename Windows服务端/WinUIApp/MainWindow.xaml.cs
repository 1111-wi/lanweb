using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using Microsoft.UI.Composition.SystemBackdrops;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Graphics;
using WinRT.Interop;

namespace LanWebDeploy_WinUI;

public sealed partial class MainWindow : Window
{
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromMilliseconds(800) };
    private bool _refreshing;
    private TrayIcon? _tray;
    private bool _reallyClose;
    private long _lastUploadSeq = -1;
    private bool? _trayRunning;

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

    public MainWindow()
    {
        InitializeComponent();
        Title = "局域网文件服务";
        AppWindow.Title = "局域网文件服务";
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

        RootGrid.Loaded += async (_, _) =>
        {
            EnsureNotTopMost();
            var overview = Nav.MenuItems.OfType<NavigationViewItem>()
                .FirstOrDefault(item => (item.Tag as string) == "overview");
            Nav.SelectedItem = overview ?? Nav.MenuItems[0];
            Navigate("overview");

            await ApplyStartupArgumentsAsync();

            await RefreshAsync();
            _timer.Tick += Timer_Tick;
            _timer.Start();
        };

        Closed += (_, _) =>
        {
            _timer.Stop();
            _tray?.Dispose();
            BackendClient.Shutdown();
        };
    }

    private async Task ApplyStartupArgumentsAsync()
    {
        var args = Environment.GetCommandLineArgs();
        string? port = null;
        var autostart = false;
        var openSettings = false;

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
                    break;
                case "--port":
                    if (i + 1 < args.Length) port = args[++i];
                    break;
                case "--autostart":
                case "-a":
                    autostart = true;
                    break;
                case "--settings":
                    openSettings = true;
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

        if (openSettings)
        {
            GoTo("service");
        }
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

    private void OnWindowClosing(AppWindow sender, AppWindowClosingEventArgs args)
    {
        if (_reallyClose) return;
        args.Cancel = true;
        HideToTray();
    }

    private void HideToTray()
    {
        AppWindow.Hide();
        _tray?.ShowBalloon("局域网文件服务", "程序已收进托盘，服务继续运行。");
    }

    private void ShowFromTray()
    {
        AppWindow.Show();
        Activate();
        EnsureNotTopMost();
    }

    private void OpenPageFromTray()
    {
        if (!AppState.Current.CanOpen) return;
        try
        {
            Process.Start(new ProcessStartInfo(AppState.Current.UrlDisplay) { UseShellExecute = true });
        }
        catch
        {
        }
    }

    private void OpenRecentFromTray(string item)
    {
        try
        {
            var url = item.StartsWith("http", StringComparison.OrdinalIgnoreCase) ? item : "http://" + item;
            Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
        }
        catch
        {
        }
    }

    private async void StopServiceFromTray()
    {
        var state = await BackendClient.CommandAsync("stop");
        AppState.Current.Apply(state);
    }

    private void ExitApp()
    {
        _reallyClose = true;
        _tray?.Dispose();
        _tray = null;
        BackendClient.Shutdown();
        Close();
    }

    private void ConfigureWindow()
    {
        try
        {
            AppWindow.Resize(new SizeInt32(1240, 840));
            var display = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary);
            var work = display.WorkArea;
            AppWindow.Move(new PointInt32(
                work.X + Math.Max(0, (work.Width - 1240) / 2),
                work.Y + Math.Max(0, (work.Height - 840) / 2)));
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

    /// <summary>
    /// 明确把窗口移出 topmost 层，避免被托盘/激活逻辑或其他外部设置带到最前。
    /// </summary>
    private void EnsureNotTopMost()
    {
        try
        {
            var hwnd = WindowNative.GetWindowHandle(this);
            SetWindowPos(hwnd, HwndNotTopmost, 0, 0, 0, 0, SwpNoMove | SwpNoSize | SwpNoActivate);
        }
        catch
        {
        }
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
        if (args.SelectedItemContainer?.Tag is string tag)
        {
            Navigate(tag);
        }
    }

    private void Navigate(string tag)
    {
        try
        {
            File.AppendAllText(Path.Combine(Path.GetTempPath(), "lanweb_winui_nav.log"),
                $"{DateTime.Now:HH:mm:ss.fff} nav={tag}\n");
        }
        catch
        {
        }
        var page = tag switch
        {
            "sites" => typeof(SitesPage),
            "service" => typeof(ServicePage),
            "devices" => typeof(DevicesPage),
            "inbox" => typeof(InboxPage),
            "logs" => typeof(LogsPage),
            _ => typeof(OverviewPage),
        };
        if (RootFrame.CurrentSourcePageType != page)
        {
            RootFrame.Navigate(page);
        }
    }

    public void GoTo(string tag)
    {
        foreach (var item in Nav.MenuItems)
        {
            if (item is NavigationViewItem nvi && (nvi.Tag as string) == tag)
            {
                Nav.SelectedItem = nvi;
                return;
            }
        }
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
