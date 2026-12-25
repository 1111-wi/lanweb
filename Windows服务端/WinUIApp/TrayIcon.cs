using System;
using System.Runtime.InteropServices;
using Microsoft.UI.Xaml;
using WinRT.Interop;

namespace LanWebDeploy_WinUI;

/// <summary>
/// 使用 Shell_NotifyIcon 的 Win32 托盘图标，窗口关闭时隐藏到托盘。
/// </summary>
public sealed class TrayIcon : IDisposable
{
    private const uint WM_APP = 0x8000;
    private const uint WM_TRAY = WM_APP + 1;
    private const uint NIM_ADD = 0;
    private const uint NIM_MODIFY = 1;
    private const uint NIM_DELETE = 2;
    private const uint NIF_MESSAGE = 0x00000001;
    private const uint NIF_ICON = 0x00000002;
    private const uint NIF_TIP = 0x00000004;
    private const uint NIF_INFO = 0x00000010;
    private const uint NIIF_INFO = 0x00000001;
    private const uint WM_LBUTTONUP = 0x0202;
    private const uint WM_LBUTTONDBLCLK = 0x0203;
    private const uint WM_RBUTTONUP = 0x0205;
    private const uint MF_STRING = 0x00000000;
    private const uint MF_SEPARATOR = 0x00000800;
    private const uint TPM_RETURNCMD = 0x0100;
    private const uint TPM_RIGHTBUTTON = 0x0002;
    private const uint IMAGE_ICON = 1;
    private const uint LR_LOADFROMFILE = 0x00000010;
    private const uint ID_OPEN = 1001;
    private const uint ID_PAGE = 1002;
    private const uint ID_STOP = 1003;
    private const uint ID_EXIT = 1004;

    private readonly IntPtr _hwnd;
    private readonly Action _show;
    private readonly Action _openPage;
    private readonly Action _stopService;
    private readonly Action _exit;
    private readonly SUBCLASSPROC _proc;
    private readonly IntPtr _menu;
    private readonly IntPtr _icon;
    private IntPtr _appIcon;
    private string[] _recent = Array.Empty<string>();
    private Action<string>? _openRecent;
    private bool _running;
    private bool? _lastRunning;
    private string _lastMenuKey = "";
    private NOTIFYICONDATAW _data;
    private bool _added;
    private bool _disposed;

    public TrayIcon(Window window, Action show, Action openPage, Action stopService, Action exit)
    {
        _hwnd = WindowNative.GetWindowHandle(window);
        _show = show;
        _openPage = openPage;
        _stopService = stopService;
        _exit = exit;

        _menu = CreatePopupMenu();
        AppendMenuW(_menu, MF_STRING, (IntPtr)ID_OPEN, "打开主界面");
        AppendMenuW(_menu, MF_STRING, (IntPtr)ID_PAGE, "打开页面");
        AppendMenuW(_menu, MF_STRING, (IntPtr)ID_STOP, "停止服务");
        AppendMenuW(_menu, MF_SEPARATOR, IntPtr.Zero, null);
        AppendMenuW(_menu, MF_STRING, (IntPtr)ID_EXIT, "退出");

        var iconPath = AppIcon.Path;
        _icon = iconPath is null
            ? IntPtr.Zero
            : LoadImageW(IntPtr.Zero, iconPath, IMAGE_ICON, GetSystemMetrics(49), GetSystemMetrics(50), LR_LOADFROMFILE);
        if (_icon == IntPtr.Zero)
        {
            _icon = LoadIconW(IntPtr.Zero, (IntPtr)32512);
        }

        _appIcon = _icon;
        _data = new NOTIFYICONDATAW
        {
            cbSize = Marshal.SizeOf<NOTIFYICONDATAW>(),
            hWnd = _hwnd,
            uID = 1,
            uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP,
            uCallbackMessage = WM_TRAY,
            hIcon = _icon,
            szTip = "局域网文件服务",
        };
        _added = Shell_NotifyIconW(NIM_ADD, ref _data);

        _proc = WndProc;
        SetWindowSubclass(_hwnd, _proc, (UIntPtr)1, IntPtr.Zero);
    }

    public void UpdateState(bool running, string[] recent, Action<string> openRecent)
    {
        var list = recent ?? Array.Empty<string>();
        _openRecent = openRecent;
        var menuKey = string.Join("|", list);
        // 只有状态或最近站点真正变化时才重建菜单/改图标，避免 800ms 轮询造成图标消失和菜单闪烁。
        if (!_added || (running == _lastRunning && menuKey == _lastMenuKey)) return;
        _running = running;
        _recent = list;
        _lastMenuKey = menuKey;
        _lastRunning = running;
        var count = GetMenuItemCount(_menu);
        for (var i = count - 1; i >= 0; i--) DeleteMenu(_menu, (uint)i, 0x0400);
        AppendMenuW(_menu, MF_STRING | 0x0003, IntPtr.Zero, _running ? "● 服务运行中" : "○ 服务已停止");
        AppendMenuW(_menu, MF_SEPARATOR, IntPtr.Zero, null);
        AppendMenuW(_menu, MF_STRING, (IntPtr)ID_OPEN, "打开主界面");
        AppendMenuW(_menu, MF_STRING, (IntPtr)ID_PAGE, "打开页面");
        if (_recent.Length > 0)
        {
            AppendMenuW(_menu, MF_SEPARATOR, IntPtr.Zero, null);
            for (var i = 0; i < Math.Min(5, _recent.Length); i++)
                AppendMenuW(_menu, MF_STRING, (IntPtr)(2000 + i), "最近：" + _recent[i]);
        }
        AppendMenuW(_menu, MF_SEPARATOR, IntPtr.Zero, null);
        AppendMenuW(_menu, MF_STRING, (IntPtr)ID_STOP, "停止服务");
        AppendMenuW(_menu, MF_SEPARATOR, IntPtr.Zero, null);
        AppendMenuW(_menu, MF_STRING, (IntPtr)ID_EXIT, "退出");
        // 始终使用程序自身图标；运行/停止状态通过提示文字和右键菜单首行区分，
        // 不再用系统默认图标（Windows 会将其显示为默认程序占位符）。
        _data.hIcon = _appIcon;
        _data.szTip = _running ? "局域网文件服务 · 运行中" : "局域网文件服务 · 已停止";
        _data.uFlags = NIF_ICON | NIF_TIP;
        Shell_NotifyIconW(NIM_MODIFY, ref _data);
    }

    public void ShowBalloon(string title, string text)
    {
        if (!_added) return;
        var data = _data;
        data.uFlags = NIF_INFO;
        data.szInfoTitle = title;
        data.szInfo = text;
        data.dwInfoFlags = NIIF_INFO;
        data.uTimeoutOrVersion = 4000;
        Shell_NotifyIconW(NIM_MODIFY, ref data);
    }

    private IntPtr WndProc(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam, IntPtr uIdSubclass, IntPtr dwRefData)
    {
        if (msg == WM_TRAY)
        {
            var mouseMessage = (uint)(lParam.ToInt64() & 0xFFFF);
            if (mouseMessage is WM_LBUTTONUP or WM_LBUTTONDBLCLK)
            {
                _show();
                return IntPtr.Zero;
            }
            if (mouseMessage == WM_RBUTTONUP)
            {
                GetCursorPos(out var point);
                SetForegroundWindow(hWnd);
                var command = TrackPopupMenu(_menu, TPM_RETURNCMD | TPM_RIGHTBUTTON,
                    point.X, point.Y, 0, hWnd, IntPtr.Zero);
                PostMessage(hWnd, 0x0000, IntPtr.Zero, IntPtr.Zero);
                if ((uint)command == ID_OPEN) _show();
                else if ((uint)command == ID_PAGE) _openPage();
                else if ((uint)command == ID_STOP) _stopService();
                else if ((uint)command == ID_EXIT) _exit();
                else if ((uint)command >= 2000 && (int)(uint)command - 2000 < _recent.Length)
                    _openRecent?.Invoke(_recent[(int)(uint)command - 2000]);
                return IntPtr.Zero;
            }
        }
        return DefSubclassProc(hWnd, msg, wParam, lParam);
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        RemoveWindowSubclass(_hwnd, _proc, (UIntPtr)1);
        if (_added)
        {
            Shell_NotifyIconW(NIM_DELETE, ref _data);
            _added = false;
        }
        if (_menu != IntPtr.Zero) DestroyMenu(_menu);
        if (_icon != IntPtr.Zero) DestroyIcon(_icon);
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct NOTIFYICONDATAW
    {
        public int cbSize;
        public IntPtr hWnd;
        public uint uID;
        public uint uFlags;
        public uint uCallbackMessage;
        public IntPtr hIcon;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)]
        public string szTip;
        public uint dwState;
        public uint dwStateMask;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 256)]
        public string szInfo;
        public uint uTimeoutOrVersion;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 64)]
        public string szInfoTitle;
        public uint dwInfoFlags;
        public Guid guidItem;
        public IntPtr hBalloonIcon;
    }

    private struct POINT
    {
        public int X;
        public int Y;
    }

    [UnmanagedFunctionPointer(CallingConvention.Winapi)]
    private delegate IntPtr SUBCLASSPROC(IntPtr hWnd, uint uMsg, IntPtr wParam, IntPtr lParam, IntPtr uIdSubclass, IntPtr dwRefData);

    [DllImport("shell32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool Shell_NotifyIconW(uint message, ref NOTIFYICONDATAW data);

    [DllImport("comctl32.dll", SetLastError = true)]
    private static extern bool SetWindowSubclass(IntPtr hWnd, SUBCLASSPROC pfnSubclass, UIntPtr uIdSubclass, IntPtr dwRefData);

    [DllImport("user32.dll")]
    private static extern int GetMenuItemCount(IntPtr hMenu);

    [DllImport("user32.dll")]
    private static extern bool DeleteMenu(IntPtr hMenu, uint uPosition, uint uFlags);

    [DllImport("comctl32.dll")]
    private static extern bool RemoveWindowSubclass(IntPtr hWnd, SUBCLASSPROC pfnSubclass, UIntPtr uIdSubclass);

    [DllImport("comctl32.dll")]
    private static extern IntPtr DefSubclassProc(IntPtr hWnd, uint uMsg, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern IntPtr CreatePopupMenu();

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool AppendMenuW(IntPtr hMenu, uint uFlags, IntPtr uIDNewItem, string? lpNewItem);

    [DllImport("user32.dll")]
    private static extern bool DestroyMenu(IntPtr hMenu);

    [DllImport("user32.dll")]
    private static extern uint TrackPopupMenu(IntPtr hMenu, uint uFlags, int x, int y, int nReserved, IntPtr hWnd, IntPtr prcRect);

    [DllImport("user32.dll")]
    private static extern bool GetCursorPos(out POINT point);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr hWnd);

    [DllImport("user32.dll")]
    private static extern bool PostMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr LoadImageW(IntPtr hInst, string name, uint type, int cx, int cy, uint load);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr LoadIconW(IntPtr hInstance, IntPtr lpIconName);

    [DllImport("user32.dll")]
    private static extern int GetSystemMetrics(int nIndex);

    [DllImport("user32.dll")]
    private static extern bool DestroyIcon(IntPtr hIcon);
}
