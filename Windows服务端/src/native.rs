// Win32 原生界面层。
//
// 这个模块只负责窗口、控件、托盘和用户操作；HTTP 服务、配置、
// 站点扫描等仍在 crate 根模块里，避免把已经稳定的服务逻辑重写一遍。

use std::ffi::c_void;
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant};

use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi as gdi;
use windows_sys::Win32::System::Com as com;
use windows_sys::Win32::System::DataExchange as dx;
use windows_sys::Win32::System::LibraryLoader as lib;
use windows_sys::Win32::System::Memory as mem;
use windows_sys::Win32::System::Ole as ole;
use windows_sys::Win32::System::ApplicationInstallationAndServicing as act;
use windows_sys::Win32::UI::Controls as ctl;
use windows_sys::Win32::UI::Input::KeyboardAndMouse as input;
use windows_sys::Win32::UI::Shell as shell;
use windows_sys::Win32::UI::WindowsAndMessaging as wm;

use crate::{
    default_inbox, load_config, push_log, save_config, start_server, ttl_expiry, AuthSlot,
    AuthState, Config, DevStat, Level, LogSink, Mount, RunningServer, SiteCfg, Stats,
};

const APP_TITLE: &str = "局域网文件服务 · LAN File Service";
const VERSION: &str = env!("CARGO_PKG_VERSION");

const WM_APP_TRAY: u32 = wm::WM_APP + 1;
const WM_APP_SHOW: u32 = wm::WM_APP + 2;
const WM_APP_QUIT: u32 = wm::WM_APP + 3;
const WM_APP_STOP: u32 = wm::WM_APP + 4;
const WM_APP_OPEN: u32 = wm::WM_APP + 5;
const WM_APP_REFRESH: u32 = wm::WM_APP + 6;

const TIMER_ID: usize = 1;
const TRAY_ID: u32 = 1;

// 控件 ID
const ID_NAV: i32 = 100;
const ID_HEADER_TITLE: i32 = 101;
const ID_HEADER_SUB: i32 = 102;
const ID_HEADER_STATUS: i32 = 103;
const ID_HEADER_SETTINGS: i32 = 104;
const ID_STATUSBAR: i32 = 105;

const ID_OV_STATUS_GROUP: i32 = 110;
const ID_OV_STATUS_CAPTION: i32 = 111;
const ID_OV_STATUS_VALUE: i32 = 112;
const ID_OV_START: i32 = 113;
const ID_OV_URL_LABEL: i32 = 114;
const ID_OV_URL: i32 = 115;
const ID_OV_OPEN: i32 = 116;
const ID_OV_COPY: i32 = 117;
const ID_OV_UPTIME: i32 = 118;
const ID_OV_QR_GROUP: i32 = 119;
const ID_OV_QR: i32 = 120;
const ID_OV_QR_PLACEHOLDER: i32 = 121;
const ID_OV_ADD_HTML: i32 = 122;
const ID_OV_ADD_FOLDER: i32 = 123;
const ID_OV_OPEN_SETTINGS: i32 = 124;
const ID_OV_QR_TIP: i32 = 125;
const ID_OV_RECENT_GROUP: i32 = 126;
const ID_OV_RECENT: i32 = 127;

const ID_SITES_GROUP: i32 = 140;
const ID_SITES_LIST: i32 = 141;
const ID_SITES_ADD_HTML: i32 = 142;
const ID_SITES_ADD_FOLDER: i32 = 143;
const ID_SITES_REMOVE: i32 = 144;
const ID_SITES_RECENT_GROUP: i32 = 145;
const ID_SITES_RECENT: i32 = 146;

const ID_SVC_CONN_GROUP: i32 = 160;
const ID_SVC_PORT_LABEL: i32 = 161;
const ID_SVC_PORT: i32 = 162;
const ID_SVC_IP_LABEL: i32 = 163;
const ID_SVC_IP: i32 = 164;
const ID_SVC_REFRESH_IP: i32 = 165;
const ID_SVC_CONN_TIP: i32 = 166;
const ID_SVC_PROTECT_GROUP: i32 = 167;
const ID_SVC_READONLY: i32 = 168;
const ID_SVC_READONLY_DESC: i32 = 169;
const ID_SVC_LIVE: i32 = 170;
const ID_SVC_LIVE_DESC: i32 = 171;
const ID_SVC_AUTH: i32 = 172;
const ID_SVC_AUTH_DESC: i32 = 173;
const ID_SVC_PIN_LABEL: i32 = 174;
const ID_SVC_PIN: i32 = 175;
const ID_SVC_REGEN: i32 = 176;
const ID_SVC_TTL: i32 = 177;
const ID_SVC_AUTH_NOTE: i32 = 178;
const ID_SVC_UPLOAD: i32 = 179;
const ID_SVC_UPLOAD_DESC: i32 = 180;
const ID_SVC_INBOX_LABEL: i32 = 181;
const ID_SVC_INBOX: i32 = 182;
const ID_SVC_SELECT_INBOX: i32 = 183;
const ID_SVC_OPEN_INBOX: i32 = 184;
const ID_SVC_NOTE: i32 = 185;

const ID_DEV_GROUP: i32 = 200;
const ID_DEV_LIST: i32 = 201;
const ID_DEV_EXPORT: i32 = 202;
const ID_DEV_CLEAR: i32 = 203;
const ID_DEV_EMPTY: i32 = 204;

const ID_LOG_GROUP: i32 = 220;
const ID_LOG_EDIT: i32 = 221;
const ID_LOG_CLEAR: i32 = 222;

const ID_MENU_ADD_HTML: i32 = 300;
const ID_MENU_ADD_FOLDER: i32 = 301;
const ID_MENU_EXIT: i32 = 302;
const ID_MENU_START: i32 = 303;
const ID_MENU_STOP: i32 = 304;
const ID_MENU_OPEN: i32 = 305;
const ID_MENU_SETTINGS: i32 = 306;
const ID_MENU_ABOUT: i32 = 307;

const ID_TRAY_SHOW: i32 = 400;
const ID_TRAY_OPEN: i32 = 401;
const ID_TRAY_STOP: i32 = 402;
const ID_TRAY_EXIT: i32 = 403;

const SS_BITMAP_LOCAL: u32 = 14;
const SS_CENTERIMAGE_LOCAL: u32 = 512;
const SS_CENTER_LOCAL: u32 = 1;
const SS_NOPREFIX_LOCAL: u32 = 0x80;
const SW_HIDE_LOCAL: i32 = 0;
const SW_SHOW_LOCAL: i32 = 5;
const SW_RESTORE_LOCAL: i32 = 9;

#[derive(Clone, Copy)]
enum TtlKind {
    ThisTime = 0,
    Hour = 1,
    Today = 2,
}

impl TtlKind {
    fn from_u8(v: u8) -> Self {
        match v {
            1 => TtlKind::Hour,
            2 => TtlKind::Today,
            _ => TtlKind::ThisTime,
        }
    }
}

#[derive(Clone)]
struct NetAddr {
    ip: String,
    label: String,
}

fn collect_addrs() -> Vec<NetAddr> {
    let mut out = vec![NetAddr {
        ip: "127.0.0.1".to_string(),
        label: "127.0.0.1 · 本机".to_string(),
    }];
    if let Ok(list) = local_ip_address::list_afinet_netifas() {
        for (name, ip) in list {
            if let IpAddr::V4(v4) = ip {
                if v4.is_loopback() || v4.is_link_local() {
                    continue;
                }
                out.push(NetAddr {
                    ip: v4.to_string(),
                    label: format!("{} · {}", v4, name),
                });
            }
        }
    }
    out
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Page {
    Overview = 0,
    Sites = 1,
    Service = 2,
    Devices = 3,
    Logs = 4,
}

impl Page {
    fn title(self) -> &'static str {
        match self {
            Page::Overview => "概览",
            Page::Sites => "发布站点",
            Page::Service => "服务设置",
            Page::Devices => "访问设备",
            Page::Logs => "运行日志",
        }
    }

    fn subtitle(self) -> &'static str {
        match self {
            Page::Overview => "服务状态、扫码入口和最近使用情况",
            Page::Sites => "添加单个 HTML 文件或整个网站文件夹，最多 8 个站点",
            Page::Service => "连接、安全和上传选项；修改后会自动重启服务生效",
            Page::Devices => "查看通过局域网访问过本服务的设备",
            Page::Logs => "服务启动、访问和设备处理的最近记录",
        }
    }
}

fn wide(s: &str) -> Vec<u16> {
    use std::os::windows::ffi::OsStrExt;
    std::ffi::OsStr::new(s).encode_wide().chain(Some(0)).collect()
}

fn rgb(r: u8, g: u8, b: u8) -> COLORREF {
    (r as u32) | ((g as u32) << 8) | ((b as u32) << 16)
}

fn is_checked(hwnd: HWND) -> bool {
    unsafe { wm::SendMessageW(hwnd, wm::BM_GETCHECK, 0, 0) == ctl::BST_CHECKED as isize }
}

fn set_check(hwnd: HWND, on: bool) {
    unsafe {
        wm::SendMessageW(hwnd, wm::BM_SETCHECK, if on { ctl::BST_CHECKED as usize } else { 0 }, 0);
    }
}

fn get_text(hwnd: HWND) -> String {
    unsafe {
        let len = wm::GetWindowTextLengthW(hwnd);
        if len <= 0 {
            return String::new();
        }
        let mut buf = vec![0u16; len as usize + 1];
        let n = wm::GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32);
        String::from_utf16_lossy(&buf[..n.max(0) as usize])
    }
}

fn set_text(hwnd: HWND, text: &str) {
    let w = wide(text);
    unsafe {
        wm::SetWindowTextW(hwnd, w.as_ptr());
    }
}

fn lb_add(hwnd: HWND, text: &str) {
    let w = wide(text);
    unsafe {
        wm::SendMessageW(hwnd, wm::LB_ADDSTRING, 0, w.as_ptr() as isize);
    }
}

fn lb_selected_text(hwnd: HWND) -> Option<String> {
    unsafe {
        let i = wm::SendMessageW(hwnd, wm::LB_GETCURSEL, 0, 0);
        if i < 0 {
            return None;
        }
        let len = wm::SendMessageW(hwnd, wm::LB_GETTEXTLEN, i as usize, 0);
        if len <= 0 {
            return None;
        }
        let mut buf = vec![0u16; len as usize + 1];
        let n = wm::SendMessageW(hwnd, wm::LB_GETTEXT, i as usize, buf.as_mut_ptr() as isize);
        if n <= 0 {
            return None;
        }
        Some(String::from_utf16_lossy(&buf[..n as usize]))
    }
}

fn lv_add_column(hwnd: HWND, index: i32, title: &str, width: i32) {
    let mut w = wide(title);
    let col = ctl::LVCOLUMNW {
        mask: ctl::LVCF_TEXT | ctl::LVCF_WIDTH,
        fmt: ctl::LVCFMT_LEFT,
        cx: width,
        pszText: w.as_mut_ptr(),
        cchTextMax: w.len() as i32,
        ..unsafe { core::mem::zeroed() }
    };
    unsafe {
        wm::SendMessageW(hwnd, ctl::LVM_INSERTCOLUMNW, index as usize, &col as *const _ as isize);
    }
}

fn lv_clear(hwnd: HWND) {
    unsafe {
        wm::SendMessageW(hwnd, ctl::LVM_DELETEALLITEMS, 0, 0);
    }
}

fn lv_add_row(hwnd: HWND, row: i32, cells: &[String]) {
    if cells.is_empty() {
        return;
    }
    let mut first = wide(&cells[0]);
    let item = ctl::LVITEMW {
        mask: ctl::LVIF_TEXT,
        iItem: row,
        iSubItem: 0,
        pszText: first.as_mut_ptr(),
        cchTextMax: first.len() as i32,
        ..unsafe { core::mem::zeroed() }
    };
    unsafe {
        wm::SendMessageW(hwnd, ctl::LVM_INSERTITEMW, 0, &item as *const _ as isize);
        for (i, cell) in cells.iter().enumerate().skip(1) {
            let mut w = wide(cell);
            let sub = ctl::LVITEMW {
                mask: ctl::LVIF_TEXT,
                iItem: row,
                iSubItem: i as i32,
                pszText: w.as_mut_ptr(),
                cchTextMax: w.len() as i32,
                ..core::mem::zeroed()
            };
            wm::SendMessageW(hwnd, ctl::LVM_SETITEMTEXTW, row as usize, &sub as *const _ as isize);
        }
    }
}

struct Ui {
    nav: HWND,
    title: HWND,
    subtitle: HWND,
    header_status: HWND,
    header_settings: HWND,
    statusbar: HWND,
    font: gdi::HFONT,
    heading_font: gdi::HFONT,
    mono_font: gdi::HFONT,
    white_brush: gdi::HBRUSH,
    map: std::collections::HashMap<i32, HWND>,
    controls: Vec<(HWND, Page)>,
}

impl Ui {
    fn new() -> Self {
        unsafe {
            let mut ncm: wm::NONCLIENTMETRICSW = core::mem::zeroed();
            ncm.cbSize = core::mem::size_of::<wm::NONCLIENTMETRICSW>() as u32;
            wm::SystemParametersInfoW(
                wm::SPI_GETNONCLIENTMETRICS,
                ncm.cbSize,
                &mut ncm as *mut _ as *mut c_void,
                0,
            );
            let font = gdi::CreateFontIndirectW(&ncm.lfMessageFont);
            let mut heading = ncm.lfMessageFont;
            heading.lfHeight = -24;
            heading.lfWeight = 600;
            let heading_font = gdi::CreateFontIndirectW(&heading);
            let face = wide("Consolas");
            let mono_font = gdi::CreateFontW(
                -13,
                0,
                0,
                0,
                400,
                0,
                0,
                0,
                gdi::DEFAULT_CHARSET as u32,
                gdi::OUT_DEFAULT_PRECIS as u32,
                gdi::CLIP_DEFAULT_PRECIS as u32,
                gdi::CLEARTYPE_QUALITY as u32,
                (gdi::DEFAULT_PITCH | gdi::FF_DONTCARE) as u32,
                face.as_ptr(),
            );
            let white_brush = gdi::GetStockObject(gdi::WHITE_BRUSH) as gdi::HBRUSH;
            Self {
                nav: std::ptr::null_mut(),
                title: std::ptr::null_mut(),
                subtitle: std::ptr::null_mut(),
                header_status: std::ptr::null_mut(),
                header_settings: std::ptr::null_mut(),
                statusbar: std::ptr::null_mut(),
                font,
                heading_font,
                mono_font,
                white_brush,
                map: std::collections::HashMap::new(),
                controls: Vec::new(),
            }
        }
    }

    fn h(&self, id: i32) -> HWND {
        self.map.get(&id).copied().unwrap_or(std::ptr::null_mut())
    }

    fn add(
        &mut self,
        parent: HWND,
        page: Option<Page>,
        class: &str,
        text: &str,
        style: u32,
        ex: u32,
        id: i32,
        x: i32,
        y: i32,
        w: i32,
        h: i32,
    ) -> HWND {
        let cls = wide(class);
        let txt = wide(text);
        let hwnd = unsafe {
            wm::CreateWindowExW(
                ex,
                cls.as_ptr(),
                txt.as_ptr(),
                wm::WS_CHILD | wm::WS_VISIBLE | style,
                x,
                y,
                w,
                h,
                parent,
                id as usize as wm::HMENU,
                lib::GetModuleHandleW(std::ptr::null()),
                std::ptr::null(),
            )
        };
        if !hwnd.is_null() {
            unsafe {
                wm::SendMessageW(hwnd, wm::WM_SETFONT, self.font as usize, 1);
            }
            self.map.insert(id, hwnd);
            if let Some(p) = page {
                self.controls.push((hwnd, p));
            }
        }
        hwnd
    }

    fn label(&mut self, parent: HWND, page: Option<Page>, text: &str, id: i32) -> HWND {
        self.add(parent, page, "STATIC", text, 0, 0, id, 0, 0, 0, 0)
    }

    fn button(&mut self, parent: HWND, page: Option<Page>, text: &str, id: i32) -> HWND {
        self.add(
            parent,
            page,
            "BUTTON",
            text,
            wm::BS_PUSHBUTTON as u32 | wm::WS_TABSTOP,
            0,
            id,
            0,
            0,
            0,
            0,
        )
    }

    fn group(&mut self, parent: HWND, page: Page, text: &str, id: i32) -> HWND {
        self.add(
            parent,
            Some(page),
            "BUTTON",
            text,
            wm::BS_GROUPBOX as u32,
            0,
            id,
            0,
            0,
            0,
            0,
        )
    }

    fn drop(&self) {
        unsafe {
            if !self.font.is_null() {
                gdi::DeleteObject(self.font as gdi::HGDIOBJ);
            }
            if !self.heading_font.is_null() {
                gdi::DeleteObject(self.heading_font as gdi::HGDIOBJ);
            }
            if !self.mono_font.is_null() {
                gdi::DeleteObject(self.mono_font as gdi::HGDIOBJ);
            }
        }
    }
}

struct App {
    sites: Vec<SiteCfg>,
    recent: Vec<String>,
    port: u16,
    addrs: Vec<NetAddr>,
    sel_ip: usize,
    read_only: bool,
    live: bool,
    auth_enabled: bool,
    auth_ttl: TtlKind,
    pin: String,
    auth_state: AuthSlot,
    upload_enabled: bool,
    inbox: PathBuf,
    server: Option<RunningServer>,
    started_at: Option<Instant>,
    sink: LogSink,
    stats: Stats,
    page: Page,
    ui: Ui,
    hwnd: HWND,
    menu: wm::HMENU,
    tray: bool,
    nid: Option<shell::NOTIFYICONDATAW>,
    qr_url: Option<String>,
    qr_bitmap: Option<gdi::HBITMAP>,
    status_text: String,
    quitting: bool,
    last_log_text: String,
    last_dev_sig: String,
}

impl App {
    fn new_native() -> Self {
        let cfg = load_config();
        let addrs = collect_addrs();
        let sel_ip = cfg.ip.min(addrs.len().saturating_sub(1));
        let sink: LogSink = Arc::new(Mutex::new(Vec::new()));
        push_log(&sink, Level::Ok, "程序已就绪 · Win32 原生界面");
        if addrs.len() <= 1 {
            push_log(&sink, Level::Warn, "未检测到局域网 IP，可能当前未联网");
        }
        let stats: Stats = Arc::new(Mutex::new(std::collections::HashMap::new()));
        let inbox = PathBuf::from(if cfg.inbox.is_empty() { default_inbox() } else { cfg.inbox });
        let auth_state: AuthSlot = Arc::new(RwLock::new(None));
        Self {
            sites: cfg.sites,
            recent: cfg.recent,
            port: if cfg.port == 0 { 8899 } else { cfg.port },
            addrs,
            sel_ip,
            read_only: cfg.read_only,
            live: cfg.live,
            auth_enabled: cfg.auth,
            auth_ttl: TtlKind::from_u8(cfg.auth_ttl),
            pin: String::new(),
            auth_state,
            upload_enabled: cfg.upload,
            inbox,
            server: None,
            started_at: None,
            sink,
            stats,
            page: Page::Overview,
            ui: Ui::new(),
            hwnd: std::ptr::null_mut(),
            menu: std::ptr::null_mut(),
            tray: false,
            nid: None,
            qr_url: None,
            qr_bitmap: None,
            status_text: "就绪".to_string(),
            quitting: false,
            last_log_text: String::new(),
            last_dev_sig: String::new(),
        }
    }

    fn parse_cli(&mut self) -> bool {
        let args: Vec<String> = std::env::args().skip(1).collect();
        let mut autostart = false;
        let mut i = 0;
        while i < args.len() {
            match args[i].as_str() {
                "--path" | "-p" => {
                    if let Some(p) = args.get(i + 1) {
                        self.add_path(PathBuf::from(p));
                        i += 1;
                    }
                }
                "--port" => {
                    if let Some(p) = args.get(i + 1) {
                        if let Ok(v) = p.parse::<u16>() {
                            self.port = v;
                        }
                        i += 1;
                    }
                }
                "--pin" => {
                    if let Some(p) = args.get(i + 1) {
                        let v: String = p.chars().filter(|c| c.is_ascii_digit()).collect();
                        if !v.is_empty() {
                            self.pin = v;
                            self.auth_enabled = true;
                        }
                        i += 1;
                    }
                }
                "--autostart" | "-a" => autostart = true,
                "--settings" => {
                    self.page = Page::Service;
                }
                "--page" => {
                    if let Some(p) = args.get(i + 1) {
                        self.page = match p.as_str() {
                            "sites" => Page::Sites,
                            "service" => Page::Service,
                            "devices" => Page::Devices,
                            "logs" => Page::Logs,
                            _ => Page::Overview,
                        };
                        i += 1;
                    }
                }
                _ => {}
            }
            i += 1;
        }
        autostart
    }

    fn on_create(&mut self, hwnd: HWND) {
        self.hwnd = hwnd;
        self.build_menu();
        self.ui.create_ui(hwnd);
        self.add_tray();
        unsafe {
            shell::DragAcceptFiles(hwnd, 1);
            wm::SetTimer(hwnd, TIMER_ID, 500, None);
        }
        self.show_page(self.page);
        std::thread::spawn(single::publish_hwnd);
        self.refresh_all();
    }

    fn build_menu(&mut self) {
        unsafe {
            let menu = wm::CreateMenu();
            let file = wm::CreatePopupMenu();
            let service = wm::CreatePopupMenu();
            let help = wm::CreatePopupMenu();
            append_menu(file, ID_MENU_ADD_HTML, "添加 HTML 文件...");
            append_menu(file, ID_MENU_ADD_FOLDER, "添加网站文件夹...");
            append_menu_sep(file);
            append_menu(file, ID_MENU_EXIT, "退出");
            append_menu(service, ID_MENU_START, "启动服务");
            append_menu(service, ID_MENU_STOP, "停止服务");
            append_menu(service, ID_MENU_OPEN, "在浏览器打开");
            append_menu_sep(service);
            append_menu(service, ID_MENU_SETTINGS, "服务设置");
            append_menu(help, ID_MENU_ABOUT, "关于");
            append_popup(menu, file, "文件(&F)");
            append_popup(menu, service, "服务(&S)");
            append_popup(menu, help, "帮助(&H)");
            wm::SetMenu(self.hwnd, menu);
            wm::DrawMenuBar(self.hwnd);
            self.menu = menu;
        }
    }

    fn add_tray(&mut self) {
        unsafe {
            let icon = wm::LoadIconW(std::ptr::null_mut(), wm::IDI_APPLICATION);
            let mut nid: shell::NOTIFYICONDATAW = core::mem::zeroed();
            nid.cbSize = core::mem::size_of::<shell::NOTIFYICONDATAW>() as u32;
            nid.hWnd = self.hwnd;
            nid.uID = TRAY_ID;
            nid.uFlags = shell::NIF_MESSAGE | shell::NIF_ICON | shell::NIF_TIP;
            nid.uCallbackMessage = WM_APP_TRAY;
            nid.hIcon = icon;
            copy_wide(&mut nid.szTip, "局域网文件服务");
            if shell::Shell_NotifyIconW(shell::NIM_ADD, &nid) != 0 {
                self.tray = true;
                self.nid = Some(nid);
                push_log(&self.sink, Level::Info, "托盘图标已就绪，关闭窗口不会退出");
            } else {
                push_log(&self.sink, Level::Warn, "托盘创建失败，关闭窗口将退出");
            }
        }
    }

    fn remove_tray(&mut self) {
        if let Some(nid) = self.nid.take() {
            unsafe {
                shell::Shell_NotifyIconW(shell::NIM_DELETE, &nid);
            }
        }
        self.tray = false;
    }

    fn show_tray_menu(&mut self) {
        unsafe {
            let menu = wm::CreatePopupMenu();
            append_menu(menu, ID_TRAY_SHOW, "显示窗口");
            append_menu(menu, ID_TRAY_OPEN, "打开页面");
            append_menu(menu, ID_TRAY_STOP, "停止服务");
            append_menu_sep(menu);
            append_menu(menu, ID_TRAY_EXIT, "退出");
            if self.server.is_none() {
                wm::EnableMenuItem(menu, ID_TRAY_STOP as u32, wm::MF_BYCOMMAND | wm::MF_GRAYED);
            }
            let mut pt = POINT { x: 0, y: 0 };
            wm::GetCursorPos(&mut pt);
            wm::SetForegroundWindow(self.hwnd);
            let cmd = wm::TrackPopupMenu(
                menu,
                wm::TPM_RETURNCMD | wm::TPM_RIGHTBUTTON,
                pt.x,
                pt.y,
                0,
                self.hwnd,
                std::ptr::null(),
            );
            wm::DestroyMenu(menu);
            wm::PostMessageW(self.hwnd, wm::WM_NULL, 0, 0);
            if cmd != 0 {
                self.on_command(cmd as i32, 0);
            }
        }
    }

    fn show_window(&self) {
        unsafe {
            wm::ShowWindow(self.hwnd, SW_RESTORE_LOCAL);
            wm::ShowWindow(self.hwnd, SW_SHOW_LOCAL);
            wm::SetForegroundWindow(self.hwnd);
        }
    }

    fn current_ip(&self) -> String {
        self.addrs
            .get(self.sel_ip)
            .map(|a| a.ip.clone())
            .unwrap_or_else(|| "127.0.0.1".into())
    }

    fn access_url(&self) -> Option<String> {
        self.server.as_ref().map(|s| {
            let base = format!("http://{}:{}/", self.current_ip(), s.port);
            if self.auth_enabled {
                if let Ok(g) = self.auth_state.read() {
                    if let Some(a) = g.as_ref() {
                        return format!("{}?k={}", base, a.pin);
                    }
                }
            }
            base
        })
    }

    fn save_cfg(&self) {
        let cfg = Config {
            port: self.port,
            ip: self.sel_ip,
            sites: self.sites.clone(),
            recent: self.recent.clone(),
            read_only: self.read_only,
            auth: self.auth_enabled,
            auth_ttl: self.auth_ttl as u8,
            upload: self.upload_enabled,
            inbox: self.inbox.to_string_lossy().to_string(),
            live: self.live,
        };
        save_config(&cfg);
    }

    fn add_path(&mut self, path: PathBuf) {
        if !path.exists() {
            push_log(&self.sink, Level::Err, "路径不存在");
            self.notify("路径不存在");
            return;
        }
        let name = path
            .file_stem()
            .map(|s| s.to_string_lossy().to_string())
            .or_else(|| path.file_name().map(|s| s.to_string_lossy().to_string()))
            .unwrap_or_else(|| "未命名站点".to_string());
        let ident = path.to_string_lossy().to_string();
        if self.sites.iter().any(|s| s.path == ident) {
            self.notify("该站点已在列表中");
            return;
        }
        if self.sites.len() >= 8 {
            self.notify("最多 8 个站点");
            return;
        }
        self.sites.push(SiteCfg { name, path: ident.clone() });
        self.recent.retain(|x| x != &ident);
        self.recent.insert(0, ident);
        self.recent.truncate(5);
        self.qr_url = None;
        self.save_cfg();
        push_log(&self.sink, Level::Ok, format!("已添加站点：{}", path.display()));
        self.notify("站点已添加");
    }

    fn pick_file(&mut self) {
        if let Some(p) = rfd::FileDialog::new()
            .add_filter("网页文件", &["html", "htm"])
            .set_title("选择要发布的 HTML 网页")
            .pick_file()
        {
            self.add_path(p);
            self.refresh_sites();
            self.refresh_overview();
        }
    }

    fn pick_folder(&mut self) {
        if let Some(p) = rfd::FileDialog::new()
            .set_title("选择要发布的网站文件夹")
            .pick_folder()
        {
            self.add_path(p);
            self.refresh_sites();
            self.refresh_overview();
        }
    }

    fn build_mounts(&self) -> Vec<Mount> {
        self.sites
            .iter()
            .enumerate()
            .filter_map(|(i, s)| {
                let p = PathBuf::from(&s.path);
                if !p.exists() {
                    return None;
                }
                Some(Mount {
                    id: format!("s{}", i + 1),
                    name: s.name.clone(),
                    root: crate::site_root(&p),
                    entry: crate::site_entry(&p),
                    assets: if p.is_file() { crate::scan_assets(&p) } else { Vec::new() },
                })
            })
            .collect()
    }

    fn start(&mut self) {
        if self.server.is_some() {
            self.stop();
        }
        let mounts = self.build_mounts();
        if mounts.is_empty() {
            push_log(&self.sink, Level::Err, "请先添加要发布的网页");
            self.notify("请先添加网页");
            return;
        }
        if self.auth_enabled && self.pin.is_empty() {
            self.pin = format!("{:06}", fastrand::u32(0..1_000_000));
        }
        if let Ok(mut g) = self.auth_state.write() {
            *g = if self.auth_enabled {
                let (exp, label) = ttl_expiry(self.auth_ttl as u8);
                Some(AuthState { pin: self.pin.clone(), expires: exp, label })
            } else {
                None
            };
        }
        let mut upload_dir = if self.upload_enabled { Some(self.inbox.clone()) } else { None };
        if self.read_only && upload_dir.is_some() {
            let _ = std::fs::create_dir_all(&self.inbox);
            let inbox_canon = std::fs::canonicalize(&self.inbox).unwrap_or_else(|_| self.inbox.clone());
            let inside = mounts.iter().any(|m| {
                let root = std::fs::canonicalize(&m.root).unwrap_or_else(|_| m.root.clone());
                inbox_canon.starts_with(&root)
            });
            if inside {
                push_log(&self.sink, Level::Warn, "接收目录位于发布目录内，只读模式下已暂停上传");
                upload_dir = None;
            }
        }
        let ctx = Arc::new(crate::ServerCtx {
            mounts,
            read_only: self.read_only,
            live: self.live,
            upload_dir,
            auth: self.auth_state.clone(),
            rev: Arc::new(std::sync::atomic::AtomicU64::new(1)),
            stats: self.stats.clone(),
            sink: self.sink.clone(),
        });
        let ip = self.current_ip();
        match start_server(ctx, self.port, self.sink.clone(), &ip) {
            Ok(srv) => {
                self.port = srv.port;
                if let Some(a) = &srv.alias {
                    push_log(&self.sink, Level::Ok, format!("局域网别名：{}", a));
                }
                push_log(&self.sink, Level::Ok, format!("服务已启动 · http://{}:{}/", ip, self.port));
                if self.auth_enabled {
                    push_log(&self.sink, Level::Warn, format!("已开启访问口令：{}", self.pin));
                }
                self.server = Some(srv);
                self.started_at = Some(Instant::now());
                self.qr_url = None;
                self.notify("服务已启动");
                self.save_cfg();
            }
            Err(e) => {
                push_log(&self.sink, Level::Err, format!("启动失败：{}", e));
                self.notify("启动失败，请换端口");
            }
        }
        self.refresh_all();
    }

    fn stop(&mut self) {
        if let Some(mut srv) = self.server.take() {
            srv.stop.store(true, Ordering::Relaxed);
            if let Some(d) = srv.mdns.take() {
                let _ = d.shutdown();
            }
            srv.watchers.clear();
            if let Some(t) = srv.thread.take() {
                let _ = t.join();
            }
            push_log(&self.sink, Level::Info, "服务已停止");
            self.notify("服务已停止");
        }
        self.started_at = None;
        self.qr_url = None;
        if let Ok(mut g) = self.auth_state.write() {
            *g = None;
        }
    }

    fn restart_if_running(&mut self) {
        if self.server.is_some() {
            self.stop();
            self.start();
        }
    }

    fn notify(&mut self, msg: &str) {
        self.status_text = msg.to_string();
        if self.hwnd.is_null() {
            return;
        }
        unsafe {
            if !self.ui.statusbar.is_null() {
                self.status_part(0, msg);
            }
        }
    }

    fn status_part(&self, part: usize, text: &str) {
        let w = wide(text);
        unsafe {
            wm::SendMessageW(
                self.ui.statusbar,
                ctl::SB_SETTEXTW,
                part,
                w.as_ptr() as isize,
            );
        }
    }

    fn refresh_all(&mut self) {
        if self.hwnd.is_null() {
            return;
        }
        self.refresh_header();
        self.refresh_overview();
        self.refresh_sites();
        self.refresh_service();
        self.refresh_devices();
        self.refresh_logs();
        self.update_menu();
    }

    fn refresh_header(&mut self) {
        let running = self.server.is_some();
        let status = if running {
            format!("服务运行中 · 端口 {}", self.server.as_ref().map(|s| s.port).unwrap_or(self.port))
        } else {
            "服务未启动".to_string()
        };
        set_text(self.ui.header_status, &status);
        set_text(self.ui.title, &format!("局域网文件服务  v{}", VERSION));
        set_text(self.ui.subtitle, self.page.subtitle());
        unsafe {
            wm::ShowWindow(
                self.ui.header_settings,
                if self.page == Page::Service { SW_HIDE_LOCAL } else { SW_SHOW_LOCAL },
            );
            gdi::InvalidateRect(self.ui.header_status, std::ptr::null(), 0);
        }
        self.status_part(0, &self.status_text);
        self.status_part(1, &status);
        self.status_part(2, self.page.title());
    }

    fn refresh_overview(&mut self) {
        let running = self.server.is_some();
        let hits = self.server.as_ref().map(|s| s.hits.load(Ordering::Relaxed)).unwrap_or(0);
        let port = self.server.as_ref().map(|s| s.port).unwrap_or(self.port);
        set_text(self.ui.h( ID_OV_STATUS_VALUE), if running { "正在运行" } else { "未启动" });
        set_text(self.ui.h(ID_OV_START), if running { "停止服务" } else { "启动服务" });
        let url = self
            .access_url()
            .unwrap_or_else(|| format!("http://{}:{}/", self.current_ip(), port));
        set_text(self.ui.h(ID_OV_URL), &url);
        let uptime = match self.started_at {
            Some(t) => {
                let secs = t.elapsed().as_secs();
                format!("运行 {:02}:{:02}:{:02}  ·  已响应 {} 次", secs / 3600, (secs / 60) % 60, secs % 60, hits)
            }
            None => "服务未启动".to_string(),
        };
        set_text(self.ui.h(ID_OV_UPTIME), &uptime);
        unsafe {
            input::EnableWindow(self.ui.h(ID_OV_OPEN), running as i32);
        }
        if running {
            if self.qr_url.as_deref() != Some(url.as_str()) {
                if let Some(bmp) = make_qr_bitmap(&url, 220) {
                    let old = unsafe {
                        wm::SendMessageW(
                            self.ui.h(ID_OV_QR),
                            wm::STM_SETIMAGE,
                            wm::IMAGE_BITMAP as usize,
                            bmp as isize,
                        )
                    } as gdi::HBITMAP;
                    self.qr_bitmap = Some(bmp);
                    if !old.is_null() {
                        unsafe { gdi::DeleteObject(old as gdi::HGDIOBJ) };
                    }
                    self.qr_url = Some(url.clone());
                }
            }
            unsafe {
                wm::ShowWindow(self.ui.h(ID_OV_QR), SW_SHOW_LOCAL);
                wm::ShowWindow(self.ui.h(ID_OV_QR_PLACEHOLDER), SW_HIDE_LOCAL);
            }
        } else {
            if let Some(old) = self.qr_bitmap.take() {
                unsafe { gdi::DeleteObject(old as gdi::HGDIOBJ) };
            }
            unsafe {
                wm::SendMessageW(self.ui.h(ID_OV_QR), wm::STM_SETIMAGE, wm::IMAGE_BITMAP as usize, 0);
                wm::ShowWindow(self.ui.h(ID_OV_QR), SW_HIDE_LOCAL);
                wm::ShowWindow(self.ui.h(ID_OV_QR_PLACEHOLDER), SW_SHOW_LOCAL);
            }
        }
        unsafe {
            gdi::InvalidateRect(self.ui.h(ID_OV_STATUS_VALUE), std::ptr::null(), 0);
        }
    }

    fn refresh_sites(&mut self) {
        let list = self.ui.h(ID_SITES_LIST);
        lv_clear(list);
        for (i, s) in self.sites.iter().enumerate() {
            let p = PathBuf::from(&s.path);
            let alive = p.exists();
            lv_add_row(
                list,
                i as i32,
                &[
                    s.name.clone(),
                    s.path.clone(),
                    if p.is_dir() { "文件夹".into() } else { "单页".into() },
                    if alive { "可访问".into() } else { "已丢失".into() },
                ],
            );
        }
        self.refresh_recent();
        unsafe {
            input::EnableWindow(self.ui.h(ID_SITES_REMOVE), if self.site_selected().is_some() { 1 } else { 0 });
        }
    }

    fn refresh_recent(&mut self) {
        for id in [ID_OV_RECENT, ID_SITES_RECENT] {
            let list = self.ui.h(id);
            unsafe {
                wm::SendMessageW(list, wm::LB_RESETCONTENT, 0, 0);
            }
            for r in &self.recent {
                let name = Path::new(r)
                    .file_stem()
                    .map(|s| s.to_string_lossy().to_string())
                    .unwrap_or_else(|| r.clone());
                lb_add(list, &name);
            }
        }
    }

    fn refresh_service(&mut self) {
        if unsafe { input::GetFocus() } != self.ui.h(ID_SVC_PORT) {
            set_text(self.ui.h(ID_SVC_PORT), &self.port.to_string());
        }
        let combo = self.ui.h(ID_SVC_IP);
        unsafe {
            wm::SendMessageW(combo, wm::CB_RESETCONTENT, 0, 0);
        }
        for a in &self.addrs {
            let w = wide(&a.label);
            unsafe {
                wm::SendMessageW(combo, wm::CB_ADDSTRING, 0, w.as_ptr() as isize);
            }
        }
        unsafe {
            wm::SendMessageW(combo, wm::CB_SETCURSEL, self.sel_ip, 0);
        }
        set_check(self.ui.h(ID_SVC_READONLY), self.read_only);
        set_check(self.ui.h(ID_SVC_LIVE), self.live);
        set_check(self.ui.h(ID_SVC_AUTH), self.auth_enabled);
        set_check(self.ui.h(ID_SVC_UPLOAD), self.upload_enabled);
        set_text(
            self.ui.h(ID_SVC_PIN),
            if self.pin.is_empty() { "开启后自动生成" } else { &self.pin },
        );
        let ttl_index = match self.auth_ttl {
            TtlKind::ThisTime => 0,
            TtlKind::Hour => 1,
            TtlKind::Today => 2,
        };
        unsafe {
            wm::SendMessageW(self.ui.h(ID_SVC_TTL), wm::CB_SETCURSEL, ttl_index, 0);
            input::EnableWindow(self.ui.h(ID_SVC_PIN), self.auth_enabled as i32);
            input::EnableWindow(self.ui.h(ID_SVC_REGEN), self.auth_enabled as i32);
            input::EnableWindow(self.ui.h(ID_SVC_TTL), self.auth_enabled as i32);
            input::EnableWindow(self.ui.h(ID_SVC_SELECT_INBOX), self.upload_enabled as i32);
            input::EnableWindow(self.ui.h(ID_SVC_OPEN_INBOX), self.upload_enabled as i32);
        }
        set_text(self.ui.h(ID_SVC_INBOX), &self.inbox.to_string_lossy());
        let expired = self
            .auth_state
            .read()
            .ok()
            .and_then(|g| g.as_ref().map(|a| !a.alive()))
            .unwrap_or(false);
        set_text(
            self.ui.h(ID_SVC_AUTH_NOTE),
            if self.auth_enabled && expired {
                "口令已过期，点「换一个」或重启服务"
            } else if self.auth_enabled {
                "当前口令会随二维码一起带出，陌生人无法直接进入"
            } else {
                ""
            },
        );
    }

    fn refresh_devices(&mut self) {
        let rows: Vec<(String, DevStat)> = match self.stats.lock() {
            Ok(m) => {
                let mut v: Vec<(String, DevStat)> = m.iter().map(|(k, v)| (k.clone(), v.clone())).collect();
                v.sort_by(|a, b| b.1.count.cmp(&a.1.count));
                v
            }
            Err(_) => Vec::new(),
        };
        let sig = rows
            .iter()
            .take(40)
            .map(|(ip, st)| format!("{}|{}|{}|{}", ip, st.count, st.last, st.agent))
            .collect::<Vec<_>>()
            .join("\n");
        if sig == self.last_dev_sig {
            return;
        }
        self.last_dev_sig = sig;
        let list = self.ui.h(ID_DEV_LIST);
        lv_clear(list);
        for (i, (ip, st)) in rows.iter().take(40).enumerate() {
            lv_add_row(
                list,
                i as i32,
                &[
                    ip.clone(),
                    format!("{} 次", st.count),
                    st.last.clone(),
                    st.agent.clone(),
                ],
            );
        }
        let empty = rows.is_empty();
        unsafe {
            wm::ShowWindow(self.ui.h(ID_DEV_EMPTY), if empty { SW_SHOW_LOCAL } else { SW_HIDE_LOCAL });
            input::EnableWindow(self.ui.h(ID_DEV_EXPORT), if empty { 0 } else { 1 });
            input::EnableWindow(self.ui.h(ID_DEV_CLEAR), if empty { 0 } else { 1 });
        }
    }

    fn refresh_logs(&mut self) {
        let logs = self.sink.lock().map(|v| v.clone()).unwrap_or_default();
        let mut text = String::new();
        if logs.is_empty() {
            text.push_str("暂无日志，启动服务后这里会实时显示。");
        } else {
            for l in logs {
                let tag = match l.level {
                    Level::Info => "信息",
                    Level::Ok => "成功",
                    Level::Warn => "警告",
                    Level::Err => "错误",
                };
                text.push_str(&format!("{}  [{}]  {}\r\n", l.time, tag, l.msg));
            }
        }
        if text == self.last_log_text {
            return;
        }
        self.last_log_text = text.clone();
        let edit = self.ui.h(ID_LOG_EDIT);
        set_text(edit, &text);
        unsafe {
            wm::SendMessageW(edit, ctl::EM_SETSEL, usize::MAX, isize::MAX);
            wm::SendMessageW(edit, ctl::EM_SCROLLCARET, 0, 0);
        }
    }

    fn update_menu(&self) {
        if self.menu.is_null() {
            return;
        }
        let running = self.server.is_some();
        unsafe {
            wm::EnableMenuItem(
                self.menu,
                ID_MENU_START as u32,
                wm::MF_BYCOMMAND | if running { wm::MF_GRAYED } else { wm::MF_ENABLED },
            );
            wm::EnableMenuItem(
                self.menu,
                ID_MENU_STOP as u32,
                wm::MF_BYCOMMAND | if running { wm::MF_ENABLED } else { wm::MF_GRAYED },
            );
            wm::EnableMenuItem(
                self.menu,
                ID_MENU_OPEN as u32,
                wm::MF_BYCOMMAND | if running { wm::MF_ENABLED } else { wm::MF_GRAYED },
            );
        }
    }

    fn show_page(&mut self, page: Page) {
        self.page = page;
        unsafe {
            wm::SendMessageW(self.ui.nav, wm::LB_SETCURSEL, page as usize, 0);
            for (hwnd, p) in &self.ui.controls {
                wm::ShowWindow(*hwnd, if *p == page { SW_SHOW_LOCAL } else { SW_HIDE_LOCAL });
            }
        }
        set_text(self.ui.subtitle, page.subtitle());
        self.layout();
        match page {
            Page::Overview => self.refresh_overview(),
            Page::Sites => self.refresh_sites(),
            Page::Service => self.refresh_service(),
            Page::Devices => self.refresh_devices(),
            Page::Logs => self.refresh_logs(),
        }
        self.refresh_header();
    }

    fn layout(&self) {
        if self.hwnd.is_null() || self.ui.nav.is_null() {
            return;
        }
        let mut rc = RECT { left: 0, top: 0, right: 0, bottom: 0 };
        unsafe {
            wm::GetClientRect(self.hwnd, &mut rc);
            wm::MoveWindow(self.ui.statusbar, 0, rc.bottom - 24, rc.right, 24, 1);
            wm::SendMessageW(self.ui.statusbar, wm::WM_SIZE, 0, 0);
        }
        let cw = rc.right;
        let ch = rc.bottom - 24;
        let content_x = 16 + 176 + 16;
        let content_y = 66;
        let content_w = (cw - content_x - 16).max(200);
        let content_h = (ch - content_y - 12).max(200);

        unsafe {
            wm::MoveWindow(self.ui.title, 18, 12, 360, 28, 1);
            wm::MoveWindow(self.ui.subtitle, 18, 42, 620, 20, 1);
            wm::MoveWindow(self.ui.header_status, (cw - 330).max(420), 18, 190, 24, 1);
            wm::MoveWindow(self.ui.header_settings, (cw - 132).max(620), 16, 112, 30, 1);
            wm::MoveWindow(self.ui.nav, 16, content_y, 176, (ch - content_y - 12).max(120), 1);
        }
        self.layout_overview(content_x, content_y, content_w, content_h);
        self.layout_sites(content_x, content_y, content_w, content_h);
        self.layout_service(content_x, content_y, content_w, content_h);
        self.layout_devices(content_x, content_y, content_w, content_h);
        self.layout_logs(content_x, content_y, content_w, content_h);
        unsafe {
            let parts = [
                (cw as f32 * 0.46) as i32,
                (cw as f32 * 0.76) as i32,
                cw,
            ];
            wm::SendMessageW(self.ui.statusbar, ctl::SB_SETPARTS, 3, parts.as_ptr() as isize);
        }
    }

    fn layout_overview(&self, x: i32, y: i32, w: i32, h: i32) {
        move_(self.ui.h(ID_OV_STATUS_GROUP), x, y, w, 196);
        move_(self.ui.h(ID_OV_STATUS_CAPTION), x + 16, y + 26, 100, 18);
        move_(self.ui.h(ID_OV_STATUS_VALUE), x + 16, y + 46, 240, 32);
        move_(self.ui.h(ID_OV_START), x + w - 146, y + 28, 130, 32);
        move_(self.ui.h(ID_OV_URL_LABEL), x + 16, y + 88, 80, 18);
        move_(self.ui.h(ID_OV_URL), x + 16, y + 106, w - 32, 26);
        move_(self.ui.h(ID_OV_OPEN), x + 16, y + 142, 104, 28);
        move_(self.ui.h(ID_OV_COPY), x + 128, y + 142, 104, 28);
        move_(self.ui.h(ID_OV_UPTIME), x + 244, y + 146, w - 260, 20);

        move_(self.ui.h(ID_OV_QR_GROUP), x, y + 204, w, 254);
        move_(self.ui.h(ID_OV_QR), x + 16, y + 232, 220, 220);
        move_(self.ui.h(ID_OV_QR_PLACEHOLDER), x + 16, y + 232, 220, 220);
        let qx = x + 252;
        let qw = (w - 268).max(180);
        move_(self.ui.h(ID_OV_ADD_HTML), qx, y + 238, qw, 30);
        move_(self.ui.h(ID_OV_ADD_FOLDER), qx, y + 274, qw, 30);
        move_(self.ui.h(ID_OV_OPEN_SETTINGS), qx, y + 310, qw, 30);
        move_(self.ui.h(ID_OV_QR_TIP), qx, y + 350, qw, 36);

        let recent_y = y + 470;
        let recent_h = (h - 470).max(100);
        move_(self.ui.h(ID_OV_RECENT_GROUP), x, recent_y, w, recent_h);
        move_(self.ui.h(ID_OV_RECENT), x + 16, recent_y + 26, w - 32, (recent_h - 42).max(40));
    }

    fn layout_sites(&self, x: i32, y: i32, w: i32, h: i32) {
        let recent_h = 88;
        let main_h = (h - recent_h - 10).max(200);
        move_(self.ui.h(ID_SITES_GROUP), x, y, w, main_h);
        move_(self.ui.h(ID_SITES_ADD_HTML), x + w - 320, y + 8, 94, 26);
        move_(self.ui.h(ID_SITES_ADD_FOLDER), x + w - 220, y + 8, 104, 26);
        move_(self.ui.h(ID_SITES_REMOVE), x + w - 110, y + 8, 94, 26);
        move_(self.ui.h(ID_SITES_LIST), x + 16, y + 40, w - 32, (main_h - 56).max(100));
        move_(self.ui.h(ID_SITES_RECENT_GROUP), x, y + h - recent_h, w, recent_h);
        move_(self.ui.h(ID_SITES_RECENT), x + 16, y + h - recent_h + 26, w - 32, recent_h - 34);
    }

    fn layout_service(&self, x: i32, y: i32, w: i32, h: i32) {
        move_(self.ui.h(ID_SVC_CONN_GROUP), x, y, w, 150);
        move_(self.ui.h(ID_SVC_PORT_LABEL), x + 16, y + 28, 42, 24);
        move_(self.ui.h(ID_SVC_PORT), x + 62, y + 26, 78, 26);
        move_(self.ui.h(ID_SVC_IP_LABEL), x + 162, y + 28, 58, 24);
        move_(self.ui.h(ID_SVC_IP), x + 222, y + 26, 240, 220);
        move_(self.ui.h(ID_SVC_REFRESH_IP), x + 472, y + 26, 72, 28);
        move_(self.ui.h(ID_SVC_CONN_TIP), x + 16, y + 70, w - 32, 54);

        let protect_h = (h - 160).max(300);
        move_(self.ui.h(ID_SVC_PROTECT_GROUP), x, y + 160, w, protect_h);
        move_(self.ui.h(ID_SVC_READONLY), x + 16, y + 188, 110, 24);
        move_(self.ui.h(ID_SVC_READONLY_DESC), x + 132, y + 190, w - 150, 20);
        move_(self.ui.h(ID_SVC_LIVE), x + 16, y + 222, 110, 24);
        move_(self.ui.h(ID_SVC_LIVE_DESC), x + 132, y + 224, w - 150, 20);
        move_(self.ui.h(ID_SVC_AUTH), x + 16, y + 256, 110, 24);
        move_(self.ui.h(ID_SVC_AUTH_DESC), x + 132, y + 258, w - 150, 20);
        move_(self.ui.h(ID_SVC_PIN_LABEL), x + 16, y + 292, 64, 22);
        move_(self.ui.h(ID_SVC_PIN), x + 84, y + 288, 96, 26);
        move_(self.ui.h(ID_SVC_REGEN), x + 188, y + 287, 82, 28);
        move_(self.ui.h(ID_SVC_TTL), x + 278, y + 288, 100, 220);
        move_(self.ui.h(ID_SVC_AUTH_NOTE), x + 16, y + 322, w - 32, 20);
        move_(self.ui.h(ID_SVC_UPLOAD), x + 16, y + 354, 130, 24);
        move_(self.ui.h(ID_SVC_UPLOAD_DESC), x + 152, y + 356, w - 170, 20);
        move_(self.ui.h(ID_SVC_INBOX_LABEL), x + 16, y + 390, 64, 22);
        move_(self.ui.h(ID_SVC_INBOX), x + 84, y + 386, (w - 304).max(100), 26);
        move_(self.ui.h(ID_SVC_SELECT_INBOX), x + w - 190, y + 386, 82, 28);
        move_(self.ui.h(ID_SVC_OPEN_INBOX), x + w - 102, y + 386, 86, 28);
        move_(self.ui.h(ID_SVC_NOTE), x + 16, y + protect_h - 34, w - 32, 20);
    }

    fn layout_devices(&self, x: i32, y: i32, w: i32, h: i32) {
        move_(self.ui.h(ID_DEV_GROUP), x, y, w, h);
        move_(self.ui.h(ID_DEV_EXPORT), x + w - 210, y + 8, 94, 26);
        move_(self.ui.h(ID_DEV_CLEAR), x + w - 108, y + 8, 92, 26);
        move_(self.ui.h(ID_DEV_LIST), x + 16, y + 40, w - 32, h - 56);
        move_(self.ui.h(ID_DEV_EMPTY), x + 16, y + 72, w - 32, 26);
    }

    fn layout_logs(&self, x: i32, y: i32, w: i32, h: i32) {
        move_(self.ui.h(ID_LOG_GROUP), x, y, w, h);
        move_(self.ui.h(ID_LOG_CLEAR), x + w - 108, y + 8, 92, 26);
        move_(self.ui.h(ID_LOG_EDIT), x + 16, y + 40, w - 32, h - 56);
    }

    fn site_selected(&self) -> Option<usize> {
        let i = unsafe {
            wm::SendMessageW(
                self.ui.h(ID_SITES_LIST),
                ctl::LVM_GETNEXTITEM,
                usize::MAX,
                ctl::LVNI_SELECTED as isize,
            )
        };
        if i >= 0 {
            Some(i as usize)
        } else {
            None
        }
    }

    fn on_command(&mut self, id: i32, code: u16) {
        match id {
            ID_NAV => {
                let i = unsafe { wm::SendMessageW(self.ui.nav, wm::LB_GETCURSEL, 0, 0) };
                if i >= 0 {
                    let page = match i {
                        0 => Page::Overview,
                        1 => Page::Sites,
                        2 => Page::Service,
                        3 => Page::Devices,
                        _ => Page::Logs,
                    };
                    self.show_page(page);
                }
            }
            ID_MENU_ADD_HTML | ID_OV_ADD_HTML | ID_SITES_ADD_HTML => self.pick_file(),
            ID_MENU_ADD_FOLDER | ID_OV_ADD_FOLDER | ID_SITES_ADD_FOLDER => self.pick_folder(),
            ID_MENU_START | ID_OV_START => {
                if self.server.is_some() {
                    self.stop();
                } else {
                    self.start();
                }
                self.refresh_all();
            }
            ID_MENU_STOP => {
                self.stop();
                self.refresh_all();
            }
            ID_MENU_OPEN | ID_OV_OPEN | ID_TRAY_OPEN => self.open_url(),
            ID_OV_COPY => {
                if let Some(url) = self.access_url() {
                    copy_text(self.hwnd, &url);
                    self.notify("地址已复制");
                }
            }
            ID_MENU_SETTINGS | ID_OV_OPEN_SETTINGS | ID_HEADER_SETTINGS => self.show_page(Page::Service),
            ID_SITES_REMOVE => self.remove_site(),
            ID_SVC_REFRESH_IP => {
                self.addrs = collect_addrs();
                self.sel_ip = self.sel_ip.min(self.addrs.len().saturating_sub(1));
                self.qr_url = None;
                push_log(&self.sink, Level::Info, "已刷新网卡");
                self.refresh_service();
                self.refresh_overview();
            }
            ID_SVC_PORT => {
                if let Ok(v) = get_text(self.ui.h(ID_SVC_PORT)).trim().parse::<u16>() {
                    if v > 0 {
                        self.port = v;
                        self.qr_url = None;
                    }
                }
            }
            ID_SVC_IP => {
                let i = unsafe {
                    wm::SendMessageW(self.ui.h(ID_SVC_IP), wm::CB_GETCURSEL, 0, 0)
                };
                if i >= 0 {
                    self.sel_ip = i as usize;
                    self.qr_url = None;
                    self.save_cfg();
                    self.refresh_overview();
                }
            }
            ID_SVC_TTL => {
                let i = unsafe {
                    wm::SendMessageW(self.ui.h(ID_SVC_TTL), wm::CB_GETCURSEL, 0, 0)
                };
                if i >= 0 {
                    self.auth_ttl = TtlKind::from_u8(i as u8);
                    self.propagate_pin();
                    self.save_cfg();
                    self.refresh_service();
                    self.refresh_overview();
                }
            }
            ID_SVC_READONLY => {
                self.read_only = is_checked(self.ui.h(ID_SVC_READONLY));
                self.save_cfg();
                self.restart_if_running();
                self.refresh_all();
            }
            ID_SVC_LIVE => {
                self.live = is_checked(self.ui.h(ID_SVC_LIVE));
                self.save_cfg();
                self.restart_if_running();
                self.refresh_all();
            }
            ID_SVC_AUTH => {
                self.auth_enabled = is_checked(self.ui.h(ID_SVC_AUTH));
                if self.auth_enabled && self.pin.is_empty() {
                    self.pin = format!("{:06}", fastrand::u32(0..1_000_000));
                }
                self.qr_url = None;
                self.save_cfg();
                self.restart_if_running();
                self.refresh_all();
            }
            ID_SVC_REGEN => {
                self.pin = format!("{:06}", fastrand::u32(0..1_000_000));
                self.propagate_pin();
                self.qr_url = None;
                self.notify("已重新生成口令");
                self.refresh_service();
                self.refresh_overview();
            }
            ID_SVC_UPLOAD => {
                self.upload_enabled = is_checked(self.ui.h(ID_SVC_UPLOAD));
                self.save_cfg();
                self.restart_if_running();
                self.refresh_all();
            }
            ID_SVC_SELECT_INBOX => {
                if let Some(p) = rfd::FileDialog::new().set_title("选择接收目录").pick_folder() {
                    self.inbox = p;
                    self.save_cfg();
                    self.restart_if_running();
                    self.refresh_service();
                }
            }
            ID_SVC_OPEN_INBOX => {
                let _ = std::fs::create_dir_all(&self.inbox);
                let _ = open::that(self.inbox.clone());
            }
            ID_DEV_EXPORT => self.export_csv(),
            ID_DEV_CLEAR => {
                if self.ask("清空访问记录？", "这会清空当前所有设备统计。") {
                    if let Ok(mut m) = self.stats.lock() {
                        m.clear();
                    }
                    self.last_dev_sig.clear();
                    self.refresh_devices();
                }
            }
            ID_LOG_CLEAR => {
                if let Ok(mut v) = self.sink.lock() {
                    v.clear();
                }
                self.last_log_text.clear();
                self.refresh_logs();
            }
            ID_MENU_EXIT | ID_TRAY_EXIT => {
                self.quitting = true;
                unsafe { wm::DestroyWindow(self.hwnd) };
            }
            ID_MENU_ABOUT => {
                self.info(
                    "关于",
                    &format!(
                        "局域网文件服务 v{}\n\nWin32 原生界面：菜单、按钮、输入框、下拉框、列表、状态栏和托盘均调用 Windows 系统控件。\n\n服务逻辑与浏览器端接口保持兼容。",
                        VERSION
                    ),
                );
            }
            ID_TRAY_SHOW => self.show_window(),
            ID_TRAY_STOP => {
                self.stop();
                self.refresh_all();
            }
            ID_OV_RECENT | ID_SITES_RECENT => {
                if code == wm::LBN_DBLCLK as u16 {
                    let i = unsafe {
                        wm::SendMessageW(self.ui.h(id), wm::LB_GETCURSEL, 0, 0)
                    };
                    if i >= 0 {
                        if let Some(path) = self.recent.get(i as usize).cloned() {
                            self.add_path(PathBuf::from(path));
                            self.refresh_all();
                        }
                    }
                }
            }
            _ => {}
        }
    }

    fn remove_site(&mut self) {
        let Some(i) = self.site_selected() else {
            self.notify("请先选择一个站点");
            return;
        };
        let name = self.sites.get(i).map(|s| s.name.clone()).unwrap_or_default();
        if !self.ask("移除站点", &format!("确定移除「{}」吗？", name)) {
            return;
        }
        self.sites.remove(i);
        self.save_cfg();
        self.restart_if_running();
        push_log(&self.sink, Level::Info, "已移除站点");
        self.refresh_all();
    }

    fn open_url(&mut self) {
        if let Some(url) = self.access_url() {
            let _ = open::that(url);
        } else {
            self.notify("服务未启动");
        }
    }

    fn export_csv(&mut self) {
        let rows = match self.stats.lock() {
            Ok(m) => {
                let mut v: Vec<(String, DevStat)> = m.iter().map(|(k, v)| (k.clone(), v.clone())).collect();
                v.sort_by(|a, b| b.1.count.cmp(&a.1.count));
                v
            }
            Err(_) => Vec::new(),
        };
        if rows.is_empty() {
            self.notify("还没有访问记录");
            return;
        }
        let default_name = format!("访问记录_{}.csv", chrono::Local::now().format("%Y%m%d_%H%M"));
        let Some(p) = rfd::FileDialog::new().set_file_name(default_name).save_file() else {
            return;
        };
        let mut s = String::from("IP,请求数,最近访问,客户端\n");
        for (ip, st) in rows {
            s.push_str(&format!(
                "{},{},{},\"{}\"\n",
                ip,
                st.count,
                st.last,
                st.agent.replace('"', "'")
            ));
        }
        match std::fs::write(&p, s) {
            Ok(_) => {
                push_log(&self.sink, Level::Ok, format!("访问记录已导出：{}", p.display()));
                self.notify("已导出 CSV");
                self.refresh_logs();
            }
            Err(e) => push_log(&self.sink, Level::Err, format!("导出失败：{}", e)),
        }
    }

    fn propagate_pin(&mut self) {
        if let Ok(mut g) = self.auth_state.write() {
            if let Some(a) = g.as_mut() {
                let (exp, label) = ttl_expiry(self.auth_ttl as u8);
                a.pin = self.pin.clone();
                a.expires = exp;
                a.label = label;
            }
        }
    }

    fn on_timer(&mut self) {
        self.refresh_header();
        match self.page {
            Page::Overview => self.refresh_overview(),
            Page::Devices => self.refresh_devices(),
            Page::Logs => self.refresh_logs(),
            Page::Service => {
                self.refresh_service();
            }
            Page::Sites => {}
        }
    }

    fn on_drop(&mut self, hdrop: shell::HDROP) {
        unsafe {
            let count = shell::DragQueryFileW(hdrop, 0xFFFFFFFF, std::ptr::null_mut(), 0);
            for i in 0..count {
                let len = shell::DragQueryFileW(hdrop, i, std::ptr::null_mut(), 0);
                if len == 0 {
                    continue;
                }
                let mut buf = vec![0u16; len as usize + 1];
                let n = shell::DragQueryFileW(hdrop, i, buf.as_mut_ptr(), buf.len() as u32);
                if n == 0 {
                    continue;
                }
                let p = PathBuf::from(String::from_utf16_lossy(&buf[..n as usize]));
                if p.is_dir()
                    || p.extension()
                        .map(|e| e.eq_ignore_ascii_case("html") || e.eq_ignore_ascii_case("htm"))
                        .unwrap_or(false)
                {
                    self.add_path(p);
                } else {
                    push_log(&self.sink, Level::Warn, "只支持 .html / .htm 或文件夹");
                }
            }
            shell::DragFinish(hdrop);
        }
        self.refresh_all();
    }

    fn info(&self, title: &str, text: &str) {
        let t = wide(title);
        let m = wide(text);
        unsafe {
            wm::MessageBoxW(self.hwnd, m.as_ptr(), t.as_ptr(), wm::MB_OK | wm::MB_ICONINFORMATION);
        }
    }

    fn ask(&self, title: &str, text: &str) -> bool {
        let t = wide(title);
        let m = wide(text);
        unsafe {
            wm::MessageBoxW(
                self.hwnd,
                m.as_ptr(),
                t.as_ptr(),
                wm::MB_YESNO | wm::MB_ICONQUESTION,
            ) == wm::IDYES
        }
    }

    fn shutdown(&mut self) {
        if self.quitting && self.hwnd.is_null() {
            return;
        }
        self.quitting = true;
        self.stop();
        self.remove_tray();
        if !self.hwnd.is_null() {
            unsafe { wm::KillTimer(self.hwnd, TIMER_ID) };
        }
        if let Some(bmp) = self.qr_bitmap.take() {
            unsafe { gdi::DeleteObject(bmp as gdi::HGDIOBJ) };
        }
        self.hwnd = std::ptr::null_mut();
    }
}

impl Drop for App {
    fn drop(&mut self) {
        self.stop();
        self.remove_tray();
        self.ui.drop();
    }
}

fn move_(hwnd: HWND, x: i32, y: i32, w: i32, h: i32) {
    if !hwnd.is_null() {
        unsafe {
            wm::MoveWindow(hwnd, x, y, w, h, 1);
        }
    }
}

fn append_menu(menu: wm::HMENU, id: i32, text: &str) {
    let w = wide(text);
    unsafe {
        wm::AppendMenuW(menu, wm::MF_STRING, id as usize, w.as_ptr());
    }
}

fn append_menu_sep(menu: wm::HMENU) {
    unsafe {
        wm::AppendMenuW(menu, wm::MF_SEPARATOR, 0, std::ptr::null());
    }
}

fn append_popup(menu: wm::HMENU, popup: wm::HMENU, text: &str) {
    let w = wide(text);
    unsafe {
        wm::AppendMenuW(menu, wm::MF_POPUP, popup as usize, w.as_ptr());
    }
}

fn copy_wide(dst: &mut [u16], text: &str) {
    let src = wide(text);
    let n = (dst.len() - 1).min(src.len().saturating_sub(1));
    dst[..n].copy_from_slice(&src[..n]);
    dst[n] = 0;
}

fn copy_text(hwnd: HWND, text: &str) {
    unsafe {
        if dx::OpenClipboard(hwnd) == 0 {
            return;
        }
        dx::EmptyClipboard();
        let units: Vec<u16> = text.encode_utf16().chain(Some(0)).collect();
        let bytes = units.len() * 2;
        let h = mem::GlobalAlloc(mem::GMEM_MOVEABLE, bytes);
        if !h.is_null() {
            let p = mem::GlobalLock(h) as *mut u8;
            if !p.is_null() {
                std::ptr::copy_nonoverlapping(units.as_ptr() as *const u8, p, bytes);
                mem::GlobalUnlock(h);
                dx::SetClipboardData(ole::CF_UNICODETEXT as u32, h);
            }
        }
        dx::CloseClipboard();
    }
}

fn make_qr_bitmap(text: &str, px: usize) -> Option<gdi::HBITMAP> {
    let code = qrcode::QrCode::with_error_correction_level(text.as_bytes(), qrcode::EcLevel::M).ok()?;
    let modules = code.width();
    let quiet = 3usize;
    let total = modules + quiet * 2;
    let scale = (px / total).max(1);
    let side = total * scale;
    let mut pixels = vec![255u8; side * side * 4];
    let bits = code.to_vec();
    for y in 0..modules {
        for x in 0..modules {
            if bits[y * modules + x] {
                let ox = (x + quiet) * scale;
                let oy = (y + quiet) * scale;
                for dy in 0..scale {
                    for dx in 0..scale {
                        let i = ((oy + dy) * side + ox + dx) * 4;
                        pixels[i] = 0;
                        pixels[i + 1] = 0;
                        pixels[i + 2] = 0;
                        pixels[i + 3] = 255;
                    }
                }
            }
        }
    }
    unsafe {
        let mut bmi: gdi::BITMAPINFO = core::mem::zeroed();
        bmi.bmiHeader.biSize = core::mem::size_of::<gdi::BITMAPINFOHEADER>() as u32;
        bmi.bmiHeader.biWidth = side as i32;
        bmi.bmiHeader.biHeight = -(side as i32);
        bmi.bmiHeader.biPlanes = 1;
        bmi.bmiHeader.biBitCount = 32;
        bmi.bmiHeader.biCompression = gdi::BI_RGB;
        let dc = gdi::GetDC(std::ptr::null_mut());
        let mut raw: *mut c_void = std::ptr::null_mut();
        let bmp = gdi::CreateDIBSection(dc, &bmi, gdi::DIB_RGB_COLORS, &mut raw, std::ptr::null_mut(), 0);
        if !raw.is_null() {
            std::ptr::copy_nonoverlapping(pixels.as_ptr(), raw as *mut u8, pixels.len());
        }
        gdi::ReleaseDC(std::ptr::null_mut(), dc);
        if bmp.is_null() { None } else { Some(bmp) }
    }
}

const VISUAL_MANIFEST: &str = r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
  <assemblyIdentity type="win32" name="LanWebDeploy.Native" version="2.0.0.0" processorArchitecture="*"/>
  <description>LAN File Service Native UI</description>
  <dependency>
    <dependentAssembly>
      <assemblyIdentity type="win32" name="Microsoft.Windows.Common-Controls" version="6.0.0.0" processorArchitecture="*" publicKeyToken="6595b64144ccf1df" language="*"/>
    </dependentAssembly>
  </dependency>
  <compatibility xmlns="urn:schemas-microsoft-com:compatibility.v1">
    <application>
      <supportedOS Id="{8e0f7a12-bfb3-4fe8-b9a5-48fd50a15a9a}"/>
    </application>
  </compatibility>
  <application xmlns="urn:schemas-microsoft-com:asm.v3">
    <windowsSettings>
      <dpiAware xmlns="http://schemas.microsoft.com/SMI/2005/WindowsSettings">true</dpiAware>
    </windowsSettings>
  </application>
</assembly>
"#;

fn activate_visual_styles() -> Option<(HANDLE, usize)> {
    let path = std::env::temp_dir().join("lan_web_deploy_native_v2.manifest");
    std::fs::write(&path, VISUAL_MANIFEST).ok()?;
    let src = wide(&path.to_string_lossy());
    unsafe {
        let mut ctx = act::ACTCTXW::default();
        ctx.cbSize = core::mem::size_of::<act::ACTCTXW>() as u32;
        ctx.lpSource = src.as_ptr();
        let handle = act::CreateActCtxW(&ctx);
        if handle == INVALID_HANDLE_VALUE {
            return None;
        }
        let mut cookie = 0usize;
        if act::ActivateActCtx(handle, &mut cookie) == 0 {
            act::ReleaseActCtx(handle);
            return None;
        }
        Some((handle, cookie))
    }
}

pub fn run() -> i32 {
    let _mutex = match single::acquire() {
        Some(h) => h,
        None => {
            single::signal_show();
            return 0;
        }
    };
    unsafe {
        wm::SetProcessDPIAware();
        let actx = activate_visual_styles();
        com::CoInitializeEx(std::ptr::null(), com::COINIT_APARTMENTTHREADED as u32);
        let mut icc: ctl::INITCOMMONCONTROLSEX = core::mem::zeroed();
        icc.dwSize = core::mem::size_of::<ctl::INITCOMMONCONTROLSEX>() as u32;
        icc.dwICC = ctl::ICC_LISTVIEW_CLASSES | ctl::ICC_STANDARD_CLASSES | ctl::ICC_BAR_CLASSES;
        ctl::InitCommonControlsEx(&icc);

        let mut app = App::new_native();
        let cls = wide("LanWebDeployNativeWindow");
        let title = wide(APP_TITLE);
        let wc = wm::WNDCLASSW {
            style: wm::CS_HREDRAW | wm::CS_VREDRAW,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: lib::GetModuleHandleW(std::ptr::null()),
            hIcon: wm::LoadIconW(std::ptr::null_mut(), wm::IDI_APPLICATION),
            hCursor: wm::LoadCursorW(std::ptr::null_mut(), wm::IDC_ARROW),
            hbrBackground: (gdi::COLOR_WINDOW + 1) as usize as gdi::HBRUSH,
            lpszMenuName: std::ptr::null(),
            lpszClassName: cls.as_ptr(),
        };
        if wm::RegisterClassW(&wc) == 0 {
            return 1;
        }
        let mut rect = RECT { left: 0, top: 0, right: 1240, bottom: 880 };
        wm::AdjustWindowRectEx(&mut rect, wm::WS_OVERLAPPEDWINDOW, 1, wm::WS_EX_CONTROLPARENT);
        let hwnd = wm::CreateWindowExW(
            wm::WS_EX_CONTROLPARENT,
            cls.as_ptr(),
            title.as_ptr(),
            wm::WS_OVERLAPPEDWINDOW | wm::WS_CLIPCHILDREN,
            wm::CW_USEDEFAULT,
            wm::CW_USEDEFAULT,
            rect.right - rect.left,
            rect.bottom - rect.top,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            lib::GetModuleHandleW(std::ptr::null()),
            &mut app as *mut App as *const c_void,
        );
        if hwnd.is_null() {
            return 1;
        }
        wm::ShowWindow(hwnd, SW_SHOW_LOCAL);
        gdi::UpdateWindow(hwnd);

        let autostart = app.parse_cli();
        if autostart {
            app.start();
        }
        app.show_page(app.page);
        app.refresh_all();

        if let Ok(ms) = std::env::var("LAN_WEB_DEPLOY_QUIT_AFTER_MS") {
            if let Ok(ms) = ms.parse::<u64>() {
                let h = hwnd as isize;
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(ms));
                    wm::PostMessageW(h as HWND, WM_APP_QUIT, 0, 0);
                });
            }
        }
        if let Ok(ms) = std::env::var("LAN_WEB_DEPLOY_TRAY_SHOW_AFTER_MS") {
            if let Ok(ms) = ms.parse::<u64>() {
                let h = hwnd as isize;
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(ms));
                    wm::PostMessageW(h as HWND, WM_APP_SHOW, 0, 0);
                });
            }
        }

        let mut msg: wm::MSG = core::mem::zeroed();
        while wm::GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) > 0 {
            wm::TranslateMessage(&msg);
            wm::DispatchMessageW(&msg);
        }
        app.shutdown();
        drop(app);
        com::CoUninitialize();
        if let Some((handle, cookie)) = actx {
            act::DeactivateActCtx(0, cookie);
            act::ReleaseActCtx(handle);
        }
        0
    }
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    if msg == wm::WM_NCCREATE {
        let cs = &*(lparam as *const wm::CREATESTRUCTW);
        wm::SetWindowLongPtrW(hwnd, wm::GWLP_USERDATA, cs.lpCreateParams as isize);
        return wm::DefWindowProcW(hwnd, msg, wparam, lparam);
    }
    let app_ptr = wm::GetWindowLongPtrW(hwnd, wm::GWLP_USERDATA) as *mut App;
    if app_ptr.is_null() {
        return wm::DefWindowProcW(hwnd, msg, wparam, lparam);
    }
    let app = &mut *app_ptr;
    match msg {
        wm::WM_CREATE => {
            app.on_create(hwnd);
            0
        }
        wm::WM_COMMAND => {
            let id = (wparam & 0xffff) as i32;
            let code = ((wparam >> 16) & 0xffff) as u16;
            app.on_command(id, code);
            0
        }
        wm::WM_SIZE => {
            app.layout();
            0
        }
        wm::WM_TIMER => {
            app.on_timer();
            0
        }
        wm::WM_CLOSE => {
            if app.quitting || !app.tray {
                app.quitting = true;
                wm::DestroyWindow(hwnd);
            } else {
                wm::ShowWindow(hwnd, SW_HIDE_LOCAL);
                app.notify("已隐藏到托盘，服务继续运行");
            }
            0
        }
        wm::WM_DESTROY => {
            app.shutdown();
            wm::PostQuitMessage(0);
            0
        }
        wm::WM_NCDESTROY => {
            wm::SetWindowLongPtrW(hwnd, wm::GWLP_USERDATA, 0);
            wm::DefWindowProcW(hwnd, msg, wparam, lparam)
        }
        wm::WM_ERASEBKGND => {
            let mut rc = RECT { left: 0, top: 0, right: 0, bottom: 0 };
            wm::GetClientRect(hwnd, &mut rc);
            gdi::FillRect(wparam as gdi::HDC, &rc, app.ui.white_brush);
            1
        }
        wm::WM_CTLCOLORSTATIC => {
            let hdc = wparam as gdi::HDC;
            let ctl_hwnd = lparam as HWND;
            gdi::SetBkMode(hdc, gdi::TRANSPARENT as i32);
            gdi::SetBkColor(hdc, rgb(255, 255, 255));
            let color = if ctl_hwnd == app.ui.h(ID_OV_STATUS_VALUE) {
                if app.server.is_some() { rgb(16, 124, 65) } else { rgb(26, 26, 26) }
            } else if ctl_hwnd == app.ui.header_status {
                if app.server.is_some() { rgb(16, 124, 65) } else { rgb(96, 96, 96) }
            } else if ctl_hwnd == app.ui.h(ID_OV_UPTIME)
                || ctl_hwnd == app.ui.h(ID_OV_QR_TIP)
                || ctl_hwnd == app.ui.h(ID_SVC_NOTE)
                || ctl_hwnd == app.ui.h(ID_SVC_CONN_TIP)
                || ctl_hwnd == app.ui.h(ID_DEV_EMPTY)
            {
                rgb(110, 110, 110)
            } else if ctl_hwnd == app.ui.h(ID_SVC_AUTH_NOTE) {
                rgb(157, 93, 0)
            } else {
                rgb(45, 45, 45)
            };
            gdi::SetTextColor(hdc, color);
            app.ui.white_brush as LRESULT
        }
        wm::WM_NOTIFY => {
            let hdr = &*(lparam as *const ctl::NMHDR);
            if hdr.idFrom as i32 == ID_SITES_LIST && hdr.code == ctl::LVN_ITEMCHANGED {
                input::EnableWindow(
                    app.ui.h(ID_SITES_REMOVE),
                    if app.site_selected().is_some() { 1 } else { 0 },
                );
            }
            0
        }
        wm::WM_GETMINMAXINFO => {
            let mmi = &mut *(lparam as *mut wm::MINMAXINFO);
            mmi.ptMinTrackSize.x = 1020;
            mmi.ptMinTrackSize.y = 700;
            0
        }
        wm::WM_DROPFILES => {
            app.on_drop(wparam as shell::HDROP);
            0
        }
        WM_APP_TRAY => {
            let ev = lparam as u32;
            if ev == wm::WM_RBUTTONUP || ev == wm::WM_CONTEXTMENU {
                app.show_tray_menu();
            } else if ev == wm::WM_LBUTTONUP || ev == wm::WM_LBUTTONDBLCLK {
                app.show_window();
            }
            0
        }
        WM_APP_SHOW => {
            app.show_window();
            0
        }
        WM_APP_QUIT => {
            app.quitting = true;
            wm::DestroyWindow(hwnd);
            0
        }
        WM_APP_STOP => {
            app.stop();
            app.refresh_all();
            0
        }
        WM_APP_OPEN => {
            app.open_url();
            0
        }
        WM_APP_REFRESH => {
            app.refresh_all();
            0
        }
        _ => wm::DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}

impl Ui {
    fn create_ui(&mut self, hwnd: HWND) {
        self.nav = self.add(
            hwnd,
            None,
            "LISTBOX",
            "",
            (wm::WS_BORDER | wm::WS_VSCROLL) as u32
                | (wm::LBS_NOINTEGRALHEIGHT | wm::LBS_NOTIFY) as u32,
            wm::WS_EX_CLIENTEDGE,
            ID_NAV,
            0,
            0,
            0,
            0,
        );
        for item in ["概览", "发布站点", "服务设置", "访问设备", "运行日志"] {
            lb_add(self.nav, item);
        }
        unsafe {
            wm::SendMessageW(self.nav, wm::LB_SETCURSEL, 0, 0);
        }

        self.title = self.add(
            hwnd,
            None,
            "STATIC",
            "局域网文件服务",
            SS_NOPREFIX_LOCAL,
            0,
            ID_HEADER_TITLE,
            0,
            0,
            0,
            0,
        );
        unsafe {
            wm::SendMessageW(self.title, wm::WM_SETFONT, self.heading_font as usize, 1);
        }
        self.subtitle = self.add(
            hwnd,
            None,
            "STATIC",
            "Win32 原生控件 · 同一 Wi-Fi 扫码访问",
            SS_NOPREFIX_LOCAL,
            0,
            ID_HEADER_SUB,
            0,
            0,
            0,
            0,
        );
        self.header_status = self.add(
            hwnd,
            None,
            "STATIC",
            "服务未启动",
            SS_CENTER_LOCAL,
            0,
            ID_HEADER_STATUS,
            0,
            0,
            0,
            0,
        );
        self.header_settings = self.button(hwnd, None, "服务设置", ID_HEADER_SETTINGS);
        self.statusbar = self.add(
            hwnd,
            None,
            "msctls_statusbar32",
            "",
            ctl::SBARS_SIZEGRIP,
            0,
            ID_STATUSBAR,
            0,
            0,
            0,
            0,
        );

        self.create_overview(hwnd);
        self.create_sites(hwnd);
        self.create_service(hwnd);
        self.create_devices(hwnd);
        self.create_logs(hwnd);
    }

    fn create_overview(&mut self, hwnd: HWND) {
        let p = Some(Page::Overview);
        self.group(hwnd, Page::Overview, "服务状态", ID_OV_STATUS_GROUP);
        self.label(hwnd, p, "服务状态", ID_OV_STATUS_CAPTION);
        let status_value = self.label(hwnd, p, "未启动", ID_OV_STATUS_VALUE);
        unsafe {
            wm::SendMessageW(status_value, wm::WM_SETFONT, self.heading_font as usize, 1);
        }
        self.button(hwnd, p, "启动服务", ID_OV_START);
        self.label(hwnd, p, "访问地址", ID_OV_URL_LABEL);
        self.add(
            hwnd,
            p,
            "EDIT",
            "",
            wm::ES_READONLY as u32 | wm::ES_AUTOHSCROLL as u32 | wm::WS_BORDER,
            wm::WS_EX_CLIENTEDGE,
            ID_OV_URL,
            0,
            0,
            0,
            0,
        );
        self.button(hwnd, p, "在浏览器打开", ID_OV_OPEN);
        self.button(hwnd, p, "复制链接", ID_OV_COPY);
        self.label(hwnd, p, "", ID_OV_UPTIME);

        self.group(hwnd, Page::Overview, "扫码访问", ID_OV_QR_GROUP);
        self.add(
            hwnd,
            p,
            "STATIC",
            "",
            SS_BITMAP_LOCAL | SS_CENTERIMAGE_LOCAL,
            wm::WS_EX_CLIENTEDGE,
            ID_OV_QR,
            0,
            0,
            0,
            0,
        );
        self.add(
            hwnd,
            p,
            "STATIC",
            "启动服务后显示二维码",
            SS_CENTER_LOCAL,
            0,
            ID_OV_QR_PLACEHOLDER,
            0,
            0,
            0,
            0,
        );
        self.button(hwnd, p, "添加 HTML 文件", ID_OV_ADD_HTML);
        self.button(hwnd, p, "添加文件夹", ID_OV_ADD_FOLDER);
        self.button(hwnd, p, "打开服务设置", ID_OV_OPEN_SETTINGS);
        self.label(
            hwnd,
            p,
            "手机和电脑连同一 Wi-Fi，扫码即可打开站点。\n关闭窗口只是收进托盘，服务继续运行。",
            ID_OV_QR_TIP,
        );
        self.group(hwnd, Page::Overview, "最近站点", ID_OV_RECENT_GROUP);
        self.add(
            hwnd,
            p,
            "LISTBOX",
            "",
            (wm::WS_VSCROLL | wm::WS_BORDER) as u32
                | (wm::LBS_NOTIFY | wm::LBS_NOINTEGRALHEIGHT) as u32,
            wm::WS_EX_CLIENTEDGE,
            ID_OV_RECENT,
            0,
            0,
            0,
            0,
        );
    }

    fn create_sites(&mut self, hwnd: HWND) {
        let p = Some(Page::Sites);
        self.group(hwnd, Page::Sites, "已发布站点", ID_SITES_GROUP);
        self.button(hwnd, p, "添加 HTML", ID_SITES_ADD_HTML);
        self.button(hwnd, p, "添加文件夹", ID_SITES_ADD_FOLDER);
        self.button(hwnd, p, "移除", ID_SITES_REMOVE);
        let list = self.add(
            hwnd,
            p,
            "SysListView32",
            "",
            ctl::LVS_REPORT | ctl::LVS_SINGLESEL | ctl::LVS_SHOWSELALWAYS | wm::WS_BORDER | wm::WS_TABSTOP,
            wm::WS_EX_CLIENTEDGE,
            ID_SITES_LIST,
            0,
            0,
            0,
            0,
        );
        lv_add_column(list, 0, "名称", 180);
        lv_add_column(list, 1, "路径", 360);
        lv_add_column(list, 2, "类型", 80);
        lv_add_column(list, 3, "状态", 90);
        unsafe {
            wm::SendMessageW(
                list,
                ctl::LVM_SETEXTENDEDLISTVIEWSTYLE,
                (ctl::LVS_EX_FULLROWSELECT | ctl::LVS_EX_GRIDLINES) as usize,
                (ctl::LVS_EX_FULLROWSELECT | ctl::LVS_EX_GRIDLINES) as isize,
            );
        }
        self.group(hwnd, Page::Sites, "最近使用", ID_SITES_RECENT_GROUP);
        self.add(
            hwnd,
            p,
            "LISTBOX",
            "",
            (wm::WS_VSCROLL | wm::WS_BORDER) as u32
                | (wm::LBS_NOTIFY | wm::LBS_NOINTEGRALHEIGHT) as u32,
            wm::WS_EX_CLIENTEDGE,
            ID_SITES_RECENT,
            0,
            0,
            0,
            0,
        );
    }

    fn create_service(&mut self, hwnd: HWND) {
        let p = Some(Page::Service);
        self.group(hwnd, Page::Service, "连接", ID_SVC_CONN_GROUP);
        self.label(hwnd, p, "端口", ID_SVC_PORT_LABEL);
        self.add(
            hwnd,
            p,
            "EDIT",
            "",
            wm::ES_NUMBER as u32 | wm::ES_AUTOHSCROLL as u32 | wm::WS_BORDER | wm::WS_TABSTOP,
            wm::WS_EX_CLIENTEDGE,
            ID_SVC_PORT,
            0,
            0,
            0,
            0,
        );
        self.label(hwnd, p, "访问 IP", ID_SVC_IP_LABEL);
        self.add(
            hwnd,
            p,
            "COMBOBOX",
            "",
            wm::CBS_DROPDOWNLIST as u32 | wm::WS_VSCROLL | wm::WS_TABSTOP,
            0,
            ID_SVC_IP,
            0,
            0,
            0,
            0,
        );
        self.button(hwnd, p, "刷新", ID_SVC_REFRESH_IP);
        self.label(
            hwnd,
            p,
            "端口 1–65535，被占用时会自动顺延。\n访问 IP 一般选当前 Wi-Fi 网卡。",
            ID_SVC_CONN_TIP,
        );

        self.group(hwnd, Page::Service, "访问与保护", ID_SVC_PROTECT_GROUP);
        self.add(
            hwnd,
            p,
            "BUTTON",
            "只读模式",
            wm::BS_AUTOCHECKBOX as u32 | wm::WS_TABSTOP,
            0,
            ID_SVC_READONLY,
            0,
            0,
            0,
            0,
        );
        self.label(hwnd, p, "发布目录只读，访客可浏览下载、不可改动", ID_SVC_READONLY_DESC);
        self.add(
            hwnd,
            p,
            "BUTTON",
            "保存即刷新",
            wm::BS_AUTOCHECKBOX as u32 | wm::WS_TABSTOP,
            0,
            ID_SVC_LIVE,
            0,
            0,
            0,
            0,
        );
        self.label(hwnd, p, "页面文件变动后，浏览器自动重载", ID_SVC_LIVE_DESC);
        self.add(
            hwnd,
            p,
            "BUTTON",
            "访问口令",
            wm::BS_AUTOCHECKBOX as u32 | wm::WS_TABSTOP,
            0,
            ID_SVC_AUTH,
            0,
            0,
            0,
            0,
        );
        self.label(hwnd, p, "同网段陌生人需输入 6 位口令", ID_SVC_AUTH_DESC);
        self.label(hwnd, p, "当前口令", ID_SVC_PIN_LABEL);
        self.add(
            hwnd,
            p,
            "EDIT",
            "",
            wm::ES_READONLY as u32 | wm::ES_AUTOHSCROLL as u32 | wm::WS_BORDER,
            wm::WS_EX_CLIENTEDGE,
            ID_SVC_PIN,
            0,
            0,
            0,
            0,
        );
        self.button(hwnd, p, "换一个", ID_SVC_REGEN);
        let ttl = self.add(
            hwnd,
            p,
            "COMBOBOX",
            "",
            wm::CBS_DROPDOWNLIST as u32 | wm::WS_VSCROLL | wm::WS_TABSTOP,
            0,
            ID_SVC_TTL,
            0,
            0,
            0,
            0,
        );
        for label in ["仅本次", "1 小时", "今天"] {
            let w = wide(label);
            unsafe {
                wm::SendMessageW(ttl, wm::CB_ADDSTRING, 0, w.as_ptr() as isize);
            }
        }
        self.label(hwnd, p, "", ID_SVC_AUTH_NOTE);
        self.add(
            hwnd,
            p,
            "BUTTON",
            "允许上传",
            wm::BS_AUTOCHECKBOX as u32 | wm::WS_TABSTOP,
            0,
            ID_SVC_UPLOAD,
            0,
            0,
            0,
            0,
        );
        self.label(hwnd, p, "网页右下角显示上传按钮，手机可传文件回电脑", ID_SVC_UPLOAD_DESC);
        self.label(hwnd, p, "接收目录", ID_SVC_INBOX_LABEL);
        self.add(
            hwnd,
            p,
            "EDIT",
            "",
            wm::ES_READONLY as u32 | wm::ES_AUTOHSCROLL as u32 | wm::WS_BORDER,
            wm::WS_EX_CLIENTEDGE,
            ID_SVC_INBOX,
            0,
            0,
            0,
            0,
        );
        self.button(hwnd, p, "选择", ID_SVC_SELECT_INBOX);
        self.button(hwnd, p, "打开", ID_SVC_OPEN_INBOX);
        self.label(
            hwnd,
            p,
            "改动端口、IP 或开关后会自动重启服务使其生效。",
            ID_SVC_NOTE,
        );
    }

    fn create_devices(&mut self, hwnd: HWND) {
        let p = Some(Page::Devices);
        self.group(hwnd, Page::Devices, "访问设备", ID_DEV_GROUP);
        self.button(hwnd, p, "导出 CSV", ID_DEV_EXPORT);
        self.button(hwnd, p, "清空", ID_DEV_CLEAR);
        let list = self.add(
            hwnd,
            p,
            "SysListView32",
            "",
            ctl::LVS_REPORT | ctl::LVS_SINGLESEL | ctl::LVS_SHOWSELALWAYS | wm::WS_BORDER | wm::WS_TABSTOP,
            wm::WS_EX_CLIENTEDGE,
            ID_DEV_LIST,
            0,
            0,
            0,
            0,
        );
        lv_add_column(list, 0, "设备 IP", 160);
        lv_add_column(list, 1, "访问次数", 100);
        lv_add_column(list, 2, "最近访问", 150);
        lv_add_column(list, 3, "客户端", 360);
        unsafe {
            wm::SendMessageW(
                list,
                ctl::LVM_SETEXTENDEDLISTVIEWSTYLE,
                (ctl::LVS_EX_FULLROWSELECT | ctl::LVS_EX_GRIDLINES) as usize,
                (ctl::LVS_EX_FULLROWSELECT | ctl::LVS_EX_GRIDLINES) as isize,
            );
        }
        self.label(
            hwnd,
            p,
            "还没有设备访问，扫码打开后这里会列出 IP、次数和最近时间",
            ID_DEV_EMPTY,
        );
    }

    fn create_logs(&mut self, hwnd: HWND) {
        let p = Some(Page::Logs);
        self.group(hwnd, Page::Logs, "运行日志", ID_LOG_GROUP);
        self.button(hwnd, p, "清空", ID_LOG_CLEAR);
        self.add(
            hwnd,
            p,
            "EDIT",
            "",
            wm::ES_MULTILINE as u32
                | wm::ES_AUTOVSCROLL as u32
                | wm::ES_READONLY as u32
                | wm::ES_NOHIDESEL as u32
                | wm::WS_VSCROLL
                | wm::WS_BORDER,
            wm::WS_EX_CLIENTEDGE,
            ID_LOG_EDIT,
            0,
            0,
            0,
            0,
        );
    }
}


mod single {
    use std::ffi::c_void;

    type Handle = *mut c_void;
    const ERROR_ALREADY_EXISTS: u32 = 183;

    #[link(name = "kernel32")]
    extern "system" {
        fn CreateMutexW(attrs: *mut c_void, initial: i32, name: *const u16) -> Handle;
        fn GetLastError() -> u32;
        fn CloseHandle(h: Handle) -> i32;
        fn GetCurrentProcessId() -> u32;
    }

    #[link(name = "user32")]
    extern "system" {
        fn EnumWindows(cb: extern "system" fn(Handle, isize) -> i32, lparam: isize) -> i32;
        fn GetWindowThreadProcessId(h: Handle, pid: *mut u32) -> u32;
        fn GetWindowTextW(h: Handle, buf: *mut u16, max: i32) -> i32;
        fn IsWindow(h: Handle) -> i32;
        fn ShowWindow(hwnd: Handle, cmd: i32) -> i32;
        fn SetForegroundWindow(hwnd: Handle) -> i32;
    }

    struct Search {
        pid: u32,
        found: Handle,
    }

    extern "system" fn enum_cb(h: Handle, lp: isize) -> i32 {
        let s = unsafe { &mut *(lp as *mut Search) };
        let mut pid = 0u32;
        unsafe { GetWindowThreadProcessId(h, &mut pid) };
        if pid == s.pid {
            let mut buf = [0u16; 256];
            let n = unsafe { GetWindowTextW(h, buf.as_mut_ptr(), 256) };
            if n > 0 {
                let title = String::from_utf16_lossy(&buf[..n as usize]);
                if title.contains("局域网文件服务") {
                    s.found = h;
                    return 0;
                }
            }
        }
        1
    }

    fn find_own_window() -> Handle {
        let mut s = Search { pid: unsafe { GetCurrentProcessId() }, found: std::ptr::null_mut() };
        unsafe { EnumWindows(enum_cb, &mut s as *mut Search as isize) };
        s.found
    }

    fn title_of(h: Handle) -> String {
        let mut buf = [0u16; 256];
        let n = unsafe { GetWindowTextW(h, buf.as_mut_ptr(), 256) };
        if n > 0 {
            String::from_utf16_lossy(&buf[..n as usize])
        } else {
            String::new()
        }
    }

    fn hwnd_file() -> std::path::PathBuf {
        std::env::temp_dir().join("lan_web_deploy_hwnd.txt")
    }

    pub fn publish_hwnd() {
        for _ in 0..40 {
            let h = find_own_window();
            if !h.is_null() {
                let _ = std::fs::write(hwnd_file(), format!("{}", h as isize));
                return;
            }
            std::thread::sleep(std::time::Duration::from_millis(200));
        }
    }

    pub fn signal_show() {
        let path = hwnd_file();
        for _ in 0..40 {
            if let Ok(s) = std::fs::read_to_string(&path) {
                if let Ok(v) = s.trim().parse::<isize>() {
                    let h = v as Handle;
                    if !h.is_null() && unsafe { IsWindow(h) } != 0 && title_of(h).contains("局域网文件服务") {
                        unsafe {
                            ShowWindow(h, 5);
                            SetForegroundWindow(h);
                        }
                        return;
                    }
                }
            }
            std::thread::sleep(std::time::Duration::from_millis(100));
        }
    }

    fn wide(s: &str) -> Vec<u16> {
        use std::os::windows::ffi::OsStrExt;
        std::ffi::OsStr::new(s).encode_wide().chain(Some(0)).collect()
    }

    fn mutex_name() -> Vec<u16> {
        let suffix = std::env::var("LAN_WEB_DEPLOY_INSTANCE").unwrap_or_default();
        wide(&format!("Local\\LanWebDeploy.SingleInstance.v3{}", suffix))
    }

    pub fn acquire() -> Option<Handle> {
        let name = mutex_name();
        let h = unsafe { CreateMutexW(std::ptr::null_mut(), 0, name.as_ptr()) };
        if h.is_null() {
            return Some(h);
        }
        if unsafe { GetLastError() } == ERROR_ALREADY_EXISTS {
            unsafe { CloseHandle(h) };
            None
        } else {
            Some(h)
        }
    }
}
