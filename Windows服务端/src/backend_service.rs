
use std::collections::{HashMap, HashSet};
use std::io::{Read, Seek, SeekFrom, Write};
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant, UNIX_EPOCH};

use notify::Watcher;

/// 单个上传文件上限：2 GiB。请求体只允许比这个大很小的余量。
const MAX_UPLOAD_BYTES: u64 = 2 * 1024 * 1024 * 1024;
// ===================== 日志 =====================
#[derive(Clone, Debug)]
enum Level {
    Info,
    Ok,
    Warn,
    Err,
}

#[derive(Clone)]
struct LogLine {
    time: String,
    level: Level,
    msg: String,
}

type LogSink = Arc<Mutex<Vec<LogLine>>>;

fn push_log(sink: &LogSink, level: Level, msg: impl Into<String>) {
    let time = chrono::Local::now().format("%H:%M:%S").to_string();
    if let Ok(mut v) = sink.lock() {
        v.push(LogLine { time, level, msg: msg.into() });
        if v.len() > 400 {
            let drain = v.len() - 400;
            v.drain(0..drain);
        }
    }
}

// ===================== 配置 =====================
#[derive(Clone, serde::Serialize, serde::Deserialize)]
struct SiteCfg {
    name: String,
    path: String,
}

#[derive(Clone, serde::Serialize, serde::Deserialize, Default)]
#[serde(default)]
struct Config {
    port: u16,
    ip: usize,
    sites: Vec<SiteCfg>,
    recent: Vec<String>,
    read_only: bool,
    auth: bool,
    auth_ttl: u8,
    upload: bool,
    inbox: String,
    live: bool,
}

fn config_path() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.join("lan_deploy_config.json")))
        .unwrap_or_else(|| PathBuf::from("lan_deploy_config.json"))
}

fn load_config() -> Config {
    let path = config_path();
    if !path.exists() {
        // 兼容旧版本：发布目录被替换后，从上一级目录恢复配置文件
        if let Some(parent) = path.parent().and_then(|d| d.parent()) {
            let legacy = parent.join("lan_deploy_config.json");
            if legacy.exists() {
                let _ = std::fs::copy(&legacy, &path);
            }
        }
    }
    let text = std::fs::read_to_string(&path).unwrap_or_default();
    let mut cfg: Config = serde_json::from_str(&text).unwrap_or_default();
    if cfg.port == 0 {
        cfg.port = 8899;
    }
    if cfg.inbox.is_empty() {
        cfg.inbox = default_inbox();
    }
    cfg
}

fn save_config(cfg: &Config) {
    if let Ok(s) = serde_json::to_string_pretty(cfg) {
        let _ = std::fs::write(config_path(), s);
    }
}

fn default_inbox() -> String {
    std::env::var("USERPROFILE")
        .map(|p| format!("{}\\Documents\\局域网接收", p))
        .unwrap_or_else(|_| "局域网接收".to_string())
}

// ===================== 站点 =====================
#[derive(Clone)]
struct Mount {
    id: String,
    name: String,
    root: PathBuf,
    entry: Option<String>,
    assets: Vec<String>,
}

fn scan_assets(file: &Path) -> Vec<String> {
    let Ok(text) = std::fs::read_to_string(file) else {
        return Vec::new();
    };
    let mut out: Vec<String> = Vec::new();
    for key in ["src=\"", "href=\"", "src='", "href='"] {
        let mut rest = text.as_str();
        while let Some(pos) = rest.find(key) {
            let after = &rest[pos + key.len()..];
            let quote = key.chars().last().unwrap_or('"');
            if let Some(end) = after.find(quote) {
                let raw = after[..end].trim();
                if !raw.is_empty()
                    && !raw.starts_with("http")
                    && !raw.starts_with("//")
                    && !raw.starts_with("data:")
                    && !raw.starts_with('#')
                    && !raw.starts_with("javascript:")
                    && !raw.starts_with("mailto:")
                {
                    let clean = raw.trim_start_matches("./").trim_start_matches('/');
                    let clean = clean.split(['?', '#']).next().unwrap_or(clean);
                    if !clean.is_empty() && !out.iter().any(|x| x == clean) {
                        out.push(clean.to_string());
                    }
                }
                rest = &after[end + 1..];
            } else {
                break;
            }
        }
    }
    out
}

fn site_root(p: &Path) -> PathBuf {
    if p.is_dir() {
        p.to_path_buf()
    } else {
        p.parent().map(|x| x.to_path_buf()).unwrap_or_else(|| p.to_path_buf())
    }
}

fn site_entry(p: &Path) -> Option<String> {
    if p.is_file() {
        p.file_name().map(|n| n.to_string_lossy().to_string())
    } else {
        None
    }
}

// ===================== 设备统计 =====================
#[derive(Clone)]
struct DevStat {
    count: u64,
    last: String,
    agent: String,
}

type Stats = Arc<Mutex<HashMap<String, DevStat>>>;

fn record_stat(stats: &Stats, ip: &str, agent: &str) {
    if let Ok(mut m) = stats.lock() {
        let e = m.entry(ip.to_string()).or_insert_with(|| DevStat {
            count: 0,
            last: String::new(),
            agent: String::new(),
        });
        e.count += 1;
        e.last = chrono::Local::now().format("%H:%M:%S").to_string();
        if !agent.is_empty() {
            e.agent = agent.to_string();
        }
    }
}

fn record_site_stat(ctx: &ServerCtx, path: &str, _ip: &str) {
    let path = path.trim();
    if path.starts_with("/__api/") || path.starts_with("/__upload") || path == "/__live" {
        return;
    }
    let key = ctx
        .mounts
        .iter()
        .find(|m| {
            let id = m.id.as_str();
            path == format!("/{}/", id)
                || path.starts_with(&format!("/{}/", id))
                || (ctx.mounts.len() == 1 && !path.starts_with("/__"))
        })
        .map(|m| m.id.clone())
        .unwrap_or_else(|| "other".to_string());
    if let Ok(mut m) = ctx.site_stats.lock() {
        let e = m.entry(key).or_insert_with(|| DevStat {
            count: 0,
            last: String::new(),
            agent: String::new(),
        });
        e.count += 1;
        e.last = chrono::Local::now().format("%Y-%m-%d %H:%M:%S").to_string();
    }
}

fn site_entry_file(path: &Path) -> Option<PathBuf> {
    if path.is_file() {
        return Some(path.to_path_buf());
    }
    for n in ["index.html", "index.htm", "default.html"] {
        let f = path.join(n);
        if f.is_file() {
            return Some(f);
        }
    }
    None
}

fn first_html_preview(dir: &Path) -> String {
    let pick = ["index.html", "index.htm", "default.html"];
    for n in pick {
        let f = dir.join(n);
        if let Ok(text) = std::fs::read_to_string(&f) {
            let title = text
                .split("<title>")
                .nth(1)
                .and_then(|t| t.split("</title>").next())
                .map(|t| t.trim().to_string())
                .unwrap_or_default();
            return if title.is_empty() { format!("{} · {} 字节", n, text.len()) } else { format!("{} · {}", n, title) };
        }
    }
    "无 index.html".to_string()
}

fn file_url_of(path: &Path) -> String {
    let s = path.to_string_lossy().replace('\\', "/");
    let mut out = String::from("file:///");
    for b in s.as_bytes() {
        let c = *b as char;
        if c.is_ascii_alphanumeric() || matches!(c, ':' | '/' | '-' | '_' | '.' | '~') {
            out.push(c);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}

fn find_edge() -> Option<PathBuf> {
    let mut cands = vec![
        PathBuf::from(r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"),
        PathBuf::from(r"C:\Program Files\Microsoft\Edge\Application\msedge.exe"),
    ];
    if let Ok(local) = std::env::var("LOCALAPPDATA") {
        cands.push(PathBuf::from(local).join(r"Microsoft\Edge\Application\msedge.exe"));
    }
    cands.into_iter().find(|p| p.is_file())
}

/// 用系统自带的 Edge 无头模式给站点首屏截图，缓存在临时目录；找不到 Edge 时返回空串由界面回退为文字预览。
fn make_site_thumb(root: &Path, busy: &Arc<Mutex<HashSet<String>>>) -> String {
    // 文件夹站点如果没有 index.html，也对站点根目录截图（Edge 显示目录清单），
    // 与目录浏览页的“无 index.html”文字预览互为补充。
    let entry = match site_entry_file(root) {
        Some(e) => e,
        None if root.is_dir() => root.to_path_buf(),
        None => return String::new(),
    };
    let meta = std::fs::metadata(&entry).ok();
    let mtime = meta
        .as_ref()
        .and_then(|m| m.modified().ok())
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let key_src = format!("{}|{}", entry.to_string_lossy(), mtime);
    let mut h = std::collections::hash_map::DefaultHasher::new();
    use std::hash::{Hash, Hasher};
    key_src.hash(&mut h);
    let key = format!("{:016x}", h.finish());
    let dir = std::env::temp_dir().join("lanweb_thumbs");
    let _ = std::fs::create_dir_all(&dir);
    let png = dir.join(format!("{}.png", key));
    if png.is_file() {
        return png.to_string_lossy().to_string();
    }
    let Some(edge) = find_edge() else {
        return String::new();
    };
    {
        let Ok(mut set) = busy.lock() else {
            return String::new();
        };
        if !set.insert(key.clone()) {
            return String::new();
        }
    }
    let png_clone = png.clone();
    let key_clone = key.clone();
    let busy_clone = busy.clone();
    let mut url = file_url_of(&entry);
    if entry.is_dir() && !url.ends_with('/') {
        url.push('/');
    }
    std::thread::spawn(move || {
        let profile = dir.join(format!("profile-{}", key_clone));
        let _ = std::fs::create_dir_all(&profile);
        let mut cmd = std::process::Command::new(&edge);
        cmd.arg("--headless=new")
            .arg("--disable-gpu")
            .arg("--no-first-run")
            .arg("--no-default-browser-check")
            .arg("--hide-scrollbars")
            .arg("--window-size=480,320")
            .arg("--virtual-time-budget=2500")
            .arg(format!("--user-data-dir={}", profile.to_string_lossy()))
            .arg(format!("--screenshot={}", png_clone.to_string_lossy()))
            .arg(&url);
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            cmd.creation_flags(0x08000000);
        }
        if let Ok(mut child) = cmd.spawn() {
            let start = Instant::now();
            loop {
                match child.try_wait() {
                    Ok(Some(_)) => break,
                    Ok(None) => {
                        if start.elapsed() > Duration::from_secs(15) {
                            let _ = child.kill();
                            break;
                        }
                        std::thread::sleep(Duration::from_millis(120));
                    }
                    Err(_) => break,
                }
            }
        }
        if !png_clone.is_file() {
            let _ = std::fs::remove_dir_all(&profile);
        }
        if let Ok(mut set) = busy_clone.lock() {
            set.remove(&key_clone);
        }
    });
    String::new()
}

fn note_upload(ctx: &ServerCtx, name: &str) {
    ctx.upload_seq.fetch_add(1, Ordering::Relaxed);
    if let Ok(mut g) = ctx.last_upload.lock() {
        *g = name.to_string();
    }
}

// ===================== 访问口令 =====================
#[derive(Clone)]
struct AuthState {
    pin: String,
    expires: Option<Instant>,
    label: String,
}

impl AuthState {
    fn alive(&self) -> bool {
        match self.expires {
            Some(t) => Instant::now() < t,
            None => true,
        }
    }
}

type AuthSlot = Arc<RwLock<Option<AuthState>>>;

fn ttl_expiry(ttl: u8) -> (Option<Instant>, String) {
    match ttl {
        1 => (Some(Instant::now() + Duration::from_secs(3600)), "1 小时".to_string()),
        2 => {
            let now = chrono::Local::now();
            let secs_to_midnight = (24 * 3600)
                - (now.time().num_seconds_from_midnight() as i64);
            (Some(Instant::now() + Duration::from_secs(secs_to_midnight.max(60) as u64)), "今天".to_string())
        }
        _ => (None, "仅本次".to_string()),
    }
}

trait NumSeconds {
    fn num_seconds_from_midnight(&self) -> u32;
}
impl NumSeconds for chrono::NaiveTime {
    fn num_seconds_from_midnight(&self) -> u32 {
        use chrono::Timelike;
        self.hour() * 3600 + self.minute() * 60 + self.second()
    }
}

// ===================== HTTP 服务 =====================
struct ServerCtx {
    mounts: Vec<Mount>,
    read_only: bool,
    live: bool,
    upload_dir: Option<PathBuf>,
    auth: AuthSlot,
    rev: Arc<AtomicU64>,
    stats: Stats,
    site_stats: Stats,
    upload_seq: Arc<AtomicU64>,
    last_upload: Arc<Mutex<String>>,
    sink: LogSink,
}

struct RunningServer {
    stop: Arc<AtomicBool>,
    hits: Arc<AtomicU64>,
    port: u16,
    alias: Option<String>,
    watchers: Vec<notify::RecommendedWatcher>,
    mdns: Option<mdns_sd::ServiceDaemon>,
    thread: Option<std::thread::JoinHandle<()>>,
    released: bool,
}

impl RunningServer {
    /// 停止并等待监听线程真正退出。
    ///
    /// tiny_http 自带一个独立的 accept 线程；它析构时通过连接监听地址唤醒，
    /// 但 Windows 上连接 0.0.0.0:port 会失败，线程会一直卡在 accept()，
    /// 导致端口在“服务已停止”后仍然 LISTENING。这里额外连接一次回环地址，
    /// 让 accept 线程返回并释放 listener。
    fn shutdown(&mut self) -> bool {
        if self.released {
            return true;
        }

        self.stop.store(true, Ordering::Relaxed);
        if let Some(d) = self.mdns.take() {
            let _ = d.shutdown();
        }
        self.watchers.clear();
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }

        // 工作线程退出时 tiny_http::Server 已被 drop，close 标志已置位；
        // 此时用回环连接把仍阻塞在 accept() 的内部线程叫醒。
        for _ in 0..20 {
            match std::net::TcpStream::connect(("127.0.0.1", self.port)) {
                Ok(stream) => {
                    let _ = stream.shutdown(std::net::Shutdown::Both);
                    std::thread::sleep(Duration::from_millis(10));
                }
                Err(_) => {
                    self.released = true;
                    return true;
                }
            }
        }
        false
    }
}

impl Drop for RunningServer {
    fn drop(&mut self) {
        let _ = self.shutdown();
    }
}

enum Payload {
    Empty,
    Bytes(Vec<u8>),
    File { path: PathBuf, offset: u64, len: u64 },
}

struct Resp {
    status: u16,
    headers: Vec<(String, String)>,
    body: Payload,
}

impl Resp {
    fn new(status: u16, mime: &str, body: Payload) -> Self {
        Self {
            status,
            headers: vec![
                ("Content-Type".to_string(), mime.to_string()),
                ("Cache-Control".to_string(), "no-cache".to_string()),
            ],
            body,
        }
    }
    fn html(status: u16, text: String) -> Self {
        Self::new(status, "text/html; charset=utf-8", Payload::Bytes(text.into_bytes()))
    }
    fn json(text: impl Into<String>) -> Self {
        Self::new(200, "application/json; charset=utf-8", Payload::Bytes(text.into().into_bytes()))
    }
    fn json_status(status: u16, text: impl Into<String>) -> Self {
        Self::new(status, "application/json; charset=utf-8", Payload::Bytes(text.into().into_bytes()))
    }
    fn error(status: u16, msg: &str) -> Self {
        let page = format!(
            r#"<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>{code}</title><style>body{{margin:0;height:100vh;display:flex;align-items:center;justify-content:center;
background:#0f121c;color:#e8ecf5;font-family:-apple-system,"Segoe UI","Microsoft YaHei",sans-serif}}
.box{{text-align:center}}h1{{font-size:64px;margin:0;color:#4880ff}}p{{color:#8b94aa;margin:14px 0 0}}</style></head>
<body><div class="box"><h1>{code}</h1><p>{msg}</p></div></body></html>"#,
            code = status,
            msg = html_escape(msg)
        );
        Self::html(status, page)
    }
    fn empty(status: u16) -> Self {
        Self { status, headers: Vec::new(), body: Payload::Empty }
    }
    fn header(mut self, k: &str, v: &str) -> Self {
        self.headers.push((k.to_string(), v.to_string()));
        self
    }
}

fn mime_of(path: &Path) -> &'static str {
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    match ext.as_str() {
        "html" | "htm" => "text/html; charset=utf-8",
        "css" => "text/css; charset=utf-8",
        "js" | "mjs" => "text/javascript; charset=utf-8",
        "json" => "application/json; charset=utf-8",
        "svg" => "image/svg+xml",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "ico" => "image/x-icon",
        "bmp" => "image/bmp",
        "woff" => "font/woff",
        "woff2" => "font/woff2",
        "ttf" => "font/ttf",
        "otf" => "font/otf",
        "mp4" => "video/mp4",
        "webm" => "video/webm",
        "mp3" => "audio/mpeg",
        "wav" => "audio/wav",
        "pdf" => "application/pdf",
        "txt" | "md" => "text/plain; charset=utf-8",
        "xml" => "application/xml; charset=utf-8",
        "wasm" => "application/wasm",
        _ => "application/octet-stream",
    }
}

fn is_texty(mime: &str) -> bool {
    mime.starts_with("text/")
        || mime.contains("json")
        || mime.contains("javascript")
        || mime.contains("svg")
        || mime.contains("xml")
}

fn percent_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let h = format!("{}{}", bytes[i + 1] as char, bytes[i + 2] as char);
            if let Ok(v) = u8::from_str_radix(&h, 16) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

fn html_escape(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
}

fn url_segment(s: &str) -> String {
    let mut out = String::new();
    for b in s.as_bytes() {
        match b {
            b' ' => out.push_str("%20"),
            b'#' => out.push_str("%23"),
            b'?' => out.push_str("%3F"),
            b'%' => out.push_str("%25"),
            b'&' => out.push_str("%26"),
            b'+' => out.push_str("%2B"),
            _ => {
                if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
                    out.push(*b as char);
                } else {
                    out.push_str(&format!("%{:02X}", b));
                }
            }
        }
    }
    out
}

fn join_url(prefix: &str, rel: &str, name: &str, is_dir: bool) -> String {
    let mut url = String::new();
    for seg in prefix.split('/').chain(rel.split('/')).chain(std::iter::once(name)) {
        if seg.is_empty() || seg == "." {
            continue;
        }
        url.push('/');
        url.push_str(&url_segment(seg));
    }
    if url.is_empty() {
        url.push('/');
    }
    if is_dir && !url.ends_with('/') {
        url.push('/');
    }
    url
}

fn resolve_path(root: &Path, rel: &str) -> Option<PathBuf> {
    let decoded = percent_decode(rel);
    if decoded.contains("..") {
        return None;
    }
    let mut target = root.to_path_buf();
    for part in decoded.trim_start_matches('/').split('/') {
        if part.is_empty() || part == "." {
            continue;
        }
        target.push(part);
    }
    let canon_root = std::fs::canonicalize(root).ok()?;
    match std::fs::canonicalize(&target) {
        Ok(canon) => {
            if canon.starts_with(&canon_root) {
                Some(canon)
            } else {
                None
            }
        }
        Err(_) => Some(target),
    }
}

fn inject_live(html: &str, enabled: bool) -> String {
    if !enabled || html.contains("lan-live") {
        return html.to_string();
    }
    let snippet = "<script>/*lan-live*/if(window.EventSource){var s=new EventSource('/__live');s.onmessage=function(){location.reload();};}</script>";
    let lower = html.to_lowercase();
    if let Some(pos) = lower.rfind("</body>") {
        let mut out = String::with_capacity(html.len() + snippet.len());
        out.push_str(&html[..pos]);
        out.push_str(snippet);
        out.push_str(&html[pos..]);
        out
    } else {
        format!("{}{}", html, snippet)
    }
}

/// 悬浮「上传文件」入口（右下角），注入到发布的 HTML 与目录 / 导航页
fn upload_fab() -> &'static str {
    "<a id=\"lan-upload-fab\" href=\"/__upload\" style=\"position:fixed;right:16px;bottom:16px;z-index:2147483647;display:flex;align-items:center;gap:6px;padding:11px 18px;border-radius:999px;background:#4880ff;color:#fff;font:600 13px/1 -apple-system,'Segoe UI','Microsoft YaHei',sans-serif;text-decoration:none;box-shadow:0 6px 20px rgba(72,128,255,.45)\">⬆ 上传文件</a>"
}

/// 开启上传时，给发布的 HTML 页面注入右下角悬浮「上传文件」入口
fn inject_upload(html: &str, enabled: bool) -> String {
    if !enabled || html.contains("lan-upload-fab") {
        return html.to_string();
    }
    let snippet = upload_fab();
    let lower = html.to_lowercase();
    if let Some(pos) = lower.rfind("</body>") {
        let mut out = String::with_capacity(html.len() + snippet.len());
        out.push_str(&html[..pos]);
        out.push_str(snippet);
        out.push_str(&html[pos..]);
        out
    } else {
        format!("{}{}", html, snippet)
    }
}

fn parse_range(value: &str, len: u64) -> Option<(u64, u64)> {
    let spec = value.trim().strip_prefix("bytes=")?;
    let (a, b) = spec.split_once('-')?;
    if a.is_empty() {
        let n: u64 = b.parse().ok()?;
        if n == 0 {
            return None;
        }
        return Some((len.saturating_sub(n), len.saturating_sub(1)));
    }
    let start: u64 = a.parse().ok()?;
    if start >= len {
        return None;
    }
    let end = if b.is_empty() { len - 1 } else { b.parse::<u64>().ok()?.min(len - 1) };
    if end < start {
        return None;
    }
    Some((start, end))
}

fn gzip_bytes(data: &[u8]) -> Vec<u8> {
    use flate2::write::GzEncoder;
    use flate2::Compression;
    let mut enc = GzEncoder::new(Vec::new(), Compression::fast());
    if enc.write_all(data).is_ok() {
        enc.finish().unwrap_or_default()
    } else {
        Vec::new()
    }
}

fn etag_of(meta: &std::fs::Metadata, suffix: &str) -> String {
    let secs = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0);
    format!("\"{:x}-{:x}{}\"", secs, meta.len(), suffix)
}

struct ReqInfo {
    path: String,
    query: String,
    range: Option<String>,
    ims: Option<String>,
    gzip: bool,
    cookie: Option<String>,
    ua: String,
}

fn extract_req(req: &tiny_http::Request) -> ReqInfo {
    let url = req.url().to_string();
    let (path, query) = match url.split_once('?') {
        Some((p, q)) => (percent_decode(p), q.to_string()),
        None => (percent_decode(&url), String::new()),
    };
    let mut range = None;
    let mut ims = None;
    let mut gzip = false;
    let mut cookie = None;
    let mut ua = String::new();
    for h in req.headers() {
        let name = h.field.as_str().as_str().to_ascii_lowercase();
        let val = h.value.as_str().to_string();
        match name.as_str() {
            "range" => range = Some(val),
            "if-none-match" => ims = Some(val),
            "accept-encoding" => gzip = val.to_ascii_lowercase().contains("gzip"),
            "cookie" => cookie = Some(val),
            "user-agent" => ua = val,
            _ => {}
        }
    }
    ReqInfo { path, query, range, ims, gzip, cookie, ua }
}

fn query_param(q: &str, key: &str) -> Option<String> {
    for part in q.split('&') {
        let (k, v) = part.split_once('=').unwrap_or((part, ""));
        if percent_decode(k) == key {
            return Some(percent_decode(v));
        }
    }
    None
}

fn cookie_value(c: &str, key: &str) -> Option<String> {
    for part in c.split(';') {
        if let Some((k, v)) = part.trim().split_once('=') {
            if k.trim() == key {
                return Some(v.trim().to_string());
            }
        }
    }
    None
}

fn auth_ok(ctx: &ServerCtx, info: &ReqInfo) -> (bool, bool) {
    let guard = match ctx.auth.read() {
        Ok(g) => g,
        Err(_) => return (true, false),
    };
    let Some(state) = guard.as_ref() else {
        return (true, false);
    };
    if !state.alive() {
        return (false, false);
    }
    let token = query_param(&info.query, "k")
        .or_else(|| info.cookie.as_ref().and_then(|c| cookie_value(c, "lan_key")));
    let ok = token.as_deref().map(|t| t == state.pin).unwrap_or(false);
    let via_query = ok && query_param(&info.query, "k").is_some();
    (ok, via_query)
}

fn login_page(ctx: &ServerCtx, path: &str, expired: bool) -> String {
    let msg = if expired {
        "口令已过期，请在电脑端重新生成"
    } else {
        "请输入电脑端显示的访问口令"
    };
    let pin_hint = match ctx.auth.read().ok().and_then(|g| g.as_ref().map(|a| a.label.clone())) {
        Some(l) => format!("本次口令有效期：{}", l),
        None => String::new(),
    };
    format!(
        r#"<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>需要访问口令</title>
<style>
*{{box-sizing:border-box}}body{{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
background:radial-gradient(1000px 600px at 20% 0%,#1b2440 0%,#0e1119 55%,#090a10 100%);
font-family:-apple-system,"Segoe UI","Microsoft YaHei",sans-serif;color:#e8ecf5;padding:24px}}
.card{{width:100%;max-width:380px;background:#181b26;border:1px solid #2c3142;border-radius:18px;padding:28px;
box-shadow:0 20px 50px rgba(0,0,0,.45)}}
.brand{{display:flex;align-items:center;gap:10px;margin-bottom:18px}}
.dot{{width:10px;height:10px;border-radius:50%;background:#4880ff;box-shadow:0 0 12px #4880ff}}
h1{{font-size:19px;margin:0;font-weight:600}}
p{{color:#8b94aa;font-size:13px;line-height:1.7;margin:0 0 18px}}
input{{width:100%;height:46px;border-radius:12px;border:1px solid #333a4e;background:#11141d;color:#e8ecf5;
font-size:20px;letter-spacing:4px;text-align:center;outline:none}}
input:focus{{border-color:#4880ff}}
button{{width:100%;height:44px;margin-top:12px;border:0;border-radius:12px;background:#4880ff;color:#fff;
font-size:15px;font-weight:600;cursor:pointer}}
button:active{{background:#3a6fe0}}
.tip{{color:#6d768c;font-size:11.5px;margin-top:14px;text-align:center}}
</style></head><body>
<div class="card">
<div class="brand"><div class="dot"></div><h1>需要访问口令</h1></div>
<p>{msg}<br><span style="color:#6d768c">{pin_hint}</span></p>
<input id="k" inputmode="numeric" autocomplete="one-time-code" placeholder="● ● ● ● ● ●" autofocus>
<button onclick="go()">进入</button>
<p class="tip">口令由电脑端「局域网文件服务」生成</p>
</div>
<script>
function go(){{
  var v=document.getElementById('k').value.trim();
  if(!v){{return;}}
  var base={path:?};
  location.href=base+(base.indexOf('?')>=0?'&':'?')+'k='+encodeURIComponent(v);
}}
document.getElementById('k').addEventListener('keydown',function(e){{if(e.key==='Enter')go();}});
</script></body></html>"#,
        msg = msg,
        pin_hint = pin_hint,
        path = serde_json::to_string(path).unwrap_or_else(|_| "\"/\"".to_string())
    )
}

// ===================== 页面 =====================
fn page_shell(title: &str, body: &str) -> String {
    format!(
        r#"<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>{title}</title>
<style>
*{{box-sizing:border-box}}
body{{margin:0;min-height:100vh;background:radial-gradient(1200px 600px at 10% 0%,#1d2745 0%,#0d1018 55%,#090a10 100%);
color:#e8ecf5;font-family:-apple-system,"Segoe UI","Microsoft YaHei",sans-serif;padding:38px 20px}}
.wrap{{max-width:860px;margin:0 auto}}
.head{{display:flex;align-items:center;gap:14px;margin-bottom:8px}}
.dot{{width:10px;height:10px;border-radius:50%;background:#34c77b;box-shadow:0 0 12px #34c77b}}
h1{{font-size:20px;margin:0;font-weight:600;letter-spacing:.5px}}
.sub{{color:#8b94aa;font-size:13px;margin:0 0 24px 24px}}
.list{{background:rgba(255,255,255,.035);border:1px solid rgba(255,255,255,.08);border-radius:16px;overflow:hidden;backdrop-filter:blur(8px)}}
.row{{display:flex;align-items:center;gap:12px;padding:15px 20px;text-decoration:none;color:#e8ecf5;
border-bottom:1px solid rgba(255,255,255,.05);transition:background .18s}}
.row:last-child{{border-bottom:none}}
.row:hover{{background:rgba(72,128,255,.14)}}
.ico{{font-size:18px;width:22px;text-align:center}}
.name{{flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}}
.size{{color:#7c869c;font-size:12px}}
.foot{{margin-top:18px;color:#5d6579;font-size:12px;text-align:center}}
.cards{{display:grid;gap:12px}}
.card{{background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.08);border-radius:16px;padding:18px 20px;
text-decoration:none;color:#e8ecf5;display:flex;align-items:center;justify-content:space-between;gap:12px}}
.card:hover{{border-color:#4880ff;background:rgba(72,128,255,.1)}}
.card b{{font-size:15px}}
.card span{{color:#8b94aa;font-size:12px;word-break:break-all}}
.tag{{color:#4880ff;font-size:12px;white-space:nowrap}}
</style></head><body><div class="wrap">{body}
<p class="foot">由「局域网文件服务」提供 · 仅限本地网络访问</p></div></body></html>"#,
        title = html_escape(title),
        body = body
    )
}

fn dir_listing(prefix: &str, rel: &str, entries: &[(String, bool, u64)], upload: bool) -> String {
    let mut rows = String::new();
    if upload {
        rows.push_str("<a class=\"row\" href=\"/__upload\"><span class=\"ico\">⬆</span><span class=\"name\">上传文件到电脑</span><span class=\"size\">去上传 ›</span></a>");
    }
    if !rel.is_empty() {
        let parent = rel.rsplit_once('/').map(|(p, _)| p).unwrap_or("");
        let href = join_url(prefix, parent, "", true);
        rows.push_str(&format!(
            "<a class=\"row\" href=\"{}\"><span class=\"ico\">↩</span><span class=\"name\">返回上一级</span></a>",
            href
        ));
    }
    for (name, is_dir, size) in entries {
        let icon = if *is_dir { "📁" } else { "📄" };
        let size_txt = if *is_dir {
            "文件夹".to_string()
        } else if *size >= 1024 * 1024 {
            format!("{:.1} MB", *size as f64 / 1048576.0)
        } else if *size >= 1024 {
            format!("{:.0} KB", *size as f64 / 1024.0)
        } else {
            format!("{} B", size)
        };
        let href = join_url(prefix, rel, name, *is_dir);
        rows.push_str(&format!(
            "<a class=\"row\" href=\"{}\"><span class=\"ico\">{}</span><span class=\"name\">{}</span><span class=\"size\">{}</span></a>",
            href,
            icon,
            html_escape(name),
            size_txt
        ));
    }
    let body = format!(
        "<div class=\"head\"><div class=\"dot\"></div><h1>局域网文件服务</h1></div><p class=\"sub\">{}</p><div class=\"list\">{}</div>{}",
        if rel.is_empty() { "根目录".to_string() } else { format!("/{}", html_escape(rel)) },
        rows,
        if upload { upload_fab() } else { "" }
    );
    page_shell("局域网文件服务", &body)
}

fn landing_page(mounts: &[Mount], upload: bool) -> String {
    let mut cards = String::new();
    for m in mounts {
        cards.push_str(&format!(
            "<a class=\"card\" href=\"/{}/\"><div><b>{}</b><br><span>{}</span></div><div class=\"tag\">打开 ›</div></a>",
            url_segment(&m.id),
            html_escape(&m.name),            html_escape(&m.root.to_string_lossy())
        ));
    }
    let upload_card = if upload {
        "<a class=\"card\" href=\"/__upload\"><div><b>上传文件</b><br><span>手机把照片 / 作业传到电脑</span></div><div class=\"tag\">去上传 ›</div></a>"
    } else {
        ""
    };
    let body = format!(
        "<div class=\"head\"><div class=\"dot\"></div><h1>局域网文件服务</h1></div><p class=\"sub\">共 {} 个站点</p><div class=\"cards\">{}{}</div>{}",
        mounts.len(),
        cards,
        upload_card,
        if upload { upload_fab() } else { "" }
    );
    page_shell("局域网文件服务", &body)
}

fn upload_page_html() -> String {
    r#"<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>上传文件</title>
<style>
*{box-sizing:border-box}
body{margin:0;min-height:100vh;background:radial-gradient(1000px 600px at 30% 0%,#1b2440,#0d1018 60%,#090a10);
color:#e8ecf5;font-family:-apple-system,"Segoe UI","Microsoft YaHei",sans-serif;padding:30px 18px}
.wrap{max-width:620px;margin:0 auto}
h1{font-size:20px;margin:0 0 6px}p.sub{color:#8b94aa;font-size:13px;margin:0 0 22px}
.drop{border:1.5px dashed #3a4257;border-radius:18px;padding:46px 20px;text-align:center;background:rgba(255,255,255,.03);
transition:.2s;cursor:pointer}
.drop.hot{border-color:#4880ff;background:rgba(72,128,255,.12)}
.icon{font-size:34px;display:block;margin-bottom:10px}
.drop b{font-size:15px}.drop span{display:block;color:#8b94aa;font-size:12.5px;margin-top:6px}
input[type=file]{display:none}
.btn{margin-top:18px;width:100%;height:46px;border:0;border-radius:12px;background:#4880ff;color:#fff;font-size:15px;font-weight:600;display:none}
.list{margin-top:18px}
.item{display:flex;justify-content:space-between;background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.07);
border-radius:12px;padding:12px 14px;margin-bottom:8px;font-size:13px}
.item .ok{color:#34c77b}.item .bad{color:#f0646e}
.foot{color:#5d6579;font-size:12px;text-align:center;margin-top:24px}
</style></head><body><div class="wrap">
<h1>上传文件到电脑</h1><p class="sub">文件会保存到发布者指定的接收目录 · 单个文件最大 2 GB</p>
<div class="drop" id="drop"><span class="icon">⬆</span>
<b>点这里选择文件</b><span>也可以把文件拖进来 · 支持多选</span></div>
<input type="file" id="f" multiple>
<button class="btn" id="btn" onclick="send()">开始上传</button>
<div class="list" id="list"></div>
<p class="foot">仅限同一局域网内使用</p>
<script>
var files=[];var drop=document.getElementById('drop');
var inp=document.getElementById('f');var btn=document.getElementById('btn');
drop.addEventListener('click',function(){inp.click();});
['dragenter','dragover'].forEach(function(t){drop.addEventListener(t,function(e){e.preventDefault();drop.classList.add('hot');});});
['dragleave','drop'].forEach(function(t){drop.addEventListener(t,function(e){e.preventDefault();drop.classList.remove('hot');});});
drop.addEventListener('drop',function(e){pick(e.dataTransfer.files);});
inp.addEventListener('change',function(){pick(inp.files);});
function pick(fs){ if(!fs||!fs.length) return; files=Array.prototype.slice.call(fs); btn.style.display='block';
 drop.querySelector('b').textContent='已选择 '+files.length+' 个文件'; }
function send(){
  if(!files.length) return;
  var list=document.getElementById('list'); list.innerHTML='';
  btn.disabled=true;btn.textContent='上传中…';
  var done=0, failed=0;
  function addRow(name, ok, note){
    var row=document.createElement('div'); row.className='item';
    var a=document.createElement('span'); a.textContent=name;
    var b=document.createElement('span'); b.className=ok?'ok':'bad'; b.textContent=note;
    row.appendChild(a); row.appendChild(b); list.appendChild(row);
  }
  var i=0;
  function next(){
    if(i>=files.length){
      btn.textContent=failed?'重试':'上传完成';
      btn.disabled=false;
      if(!failed) btn.style.display='none';
      if(failed) addRow('', false, '失败 '+failed+' 个');
      return;
    }
    var f=files[i++];
    var rel=(f.webkitRelativePath&&f.webkitRelativePath.length)?f.webkitRelativePath:f.name;
    fetch('/__upload',{method:'POST',headers:{'Content-Type':f.type||'application/octet-stream','X-Lan-Rel-Path':encodeURIComponent(rel)},body:f})
      .then(function(r){return r.json().then(function(j){return {ok:r.ok,status:r.status,j:j};});})
      .then(function(x){
        if(!x.ok||!x.j||!x.j.ok) throw new Error((x.j&&x.j.error)||('HTTP '+x.status));
        done++; addRow((x.j.files&&x.j.files[0])||rel, true, '已保存');
        next();
      })
      .catch(function(e){failed++;addRow(rel,'失败',e&&e.message?e.message:'上传失败');next();});
  }
  next();
}
</script></div></body></html>"#
        .to_string()
}

// ===================== 响应 =====================
fn respond(req: tiny_http::Request, resp: Resp) {
    let headers: Vec<tiny_http::Header> = resp
        .headers
        .iter()
        .filter_map(|(k, v)| tiny_http::Header::from_bytes(k.as_bytes(), v.as_bytes()).ok())
        .collect();
    let (reader, len): (Box<dyn Read + Send>, Option<usize>) = match resp.body {
        Payload::Empty => (Box::new(std::io::empty()), Some(0)),
        Payload::Bytes(b) => {
            let n = b.len();
            (Box::new(std::io::Cursor::new(b)), Some(n))
        }
        Payload::File { path, offset, len } => match std::fs::File::open(&path) {
            Ok(mut f) => {
                let _ = f.seek(SeekFrom::Start(offset));
                (Box::new(f.take(len)), Some(len as usize))
            }
            Err(_) => (Box::new(std::io::empty()), Some(0)),
        },
    };
    let response = tiny_http::Response::new(tiny_http::StatusCode(resp.status), headers, reader, len, None);
    let _ = req.respond(response);
}

fn serve_file(path: &Path, info: &ReqInfo, live: bool, upload: bool) -> Resp {
    let meta = match std::fs::metadata(path) {
        Ok(m) => m,
        Err(_) => return Resp::error(404, "文件不存在"),
    };
    let len = meta.len();
    let etag = etag_of(&meta, &format!("{}{}", if live { "l" } else { "" }, if upload { "u" } else { "" }));
    if let Some(t) = &info.ims {
        if t.split(',').any(|x| x.trim() == etag) {
            return Resp::empty(304).header("ETag", &etag).header("Cache-Control", "no-cache");
        }
    }
    let mime = mime_of(path);
    let mut headers: Vec<(String, String)> = vec![
        ("Content-Type".to_string(), mime.to_string()),
        ("Cache-Control".to_string(), "no-cache".to_string()),
        ("ETag".to_string(), etag.clone()),
        ("Accept-Ranges".to_string(), "bytes".to_string()),
    ];

    if len > 0 {
        if let Some(r) = info.range.as_deref().and_then(|h| parse_range(h, len)) {
            let (start, end) = r;
            headers.push(("Content-Range".to_string(), format!("bytes {}-{}/{}", start, end, len)));
            return Resp {
                status: 206,
                headers,
                body: Payload::File { path: path.to_path_buf(), offset: start, len: end - start + 1 },
            };
        }
    }

    if mime.starts_with("text/html") && len < 12 * 1024 * 1024 {
        if let Ok(bytes) = std::fs::read(path) {
            let text = String::from_utf8_lossy(&bytes).to_string();
            let mut data = inject_upload(&inject_live(&text, live), upload).into_bytes();
            if info.gzip && data.len() > 1024 {
                let gz = gzip_bytes(&data);
                if !gz.is_empty() {
                    data = gz;
                    headers.push(("Content-Encoding".to_string(), "gzip".to_string()));
                    headers.push(("Vary".to_string(), "Accept-Encoding".to_string()));
                }
            }
            return Resp { status: 200, headers, body: Payload::Bytes(data) };
        }
    }

    if info.gzip && is_texty(mime) && len < 8 * 1024 * 1024 {
        if let Ok(bytes) = std::fs::read(path) {
            let gz = gzip_bytes(&bytes);
            if !gz.is_empty() {
                headers.push(("Content-Encoding".to_string(), "gzip".to_string()));
                headers.push(("Vary".to_string(), "Accept-Encoding".to_string()));
                return Resp { status: 200, headers, body: Payload::Bytes(gz) };
            }
        }
    }

    Resp { status: 200, headers, body: Payload::File { path: path.to_path_buf(), offset: 0, len } }
}

fn multipart_files(content_type: &str, body: &[u8]) -> Vec<(String, Vec<u8>)> {
    let mut out = Vec::new();
    let boundary = content_type
        .split(';')
        .find_map(|p| p.trim().strip_prefix("boundary="))
        .map(|b| b.trim_matches('"').to_string())
        .unwrap_or_default();
    if boundary.is_empty() {
        return out;
    }
    let sep = format!("--{}", boundary).into_bytes();
    let mut pos = 0usize;
    while let Some(start) = find_bytes(&body[pos..], &sep) {
        let abs = pos + start + sep.len();
        if body.get(abs..abs + 2) == Some(b"--") {
            break;
        }
        let part_start = abs + 2;
        let Some(hdr_end) = find_bytes(&body[part_start..], b"\r\n\r\n") else {
            break;
        };
        let headers = String::from_utf8_lossy(&body[part_start..part_start + hdr_end]).to_string();
        let data_start = part_start + hdr_end + 4;
        let Some(next) = find_bytes(&body[data_start..], &sep) else {
            break;
        };
        let data_end = data_start + next;
        let data = &body[data_start..data_end.saturating_sub(2)];
        let name = headers
            .lines()
            .find(|l| l.to_ascii_lowercase().contains("filename="))
            .and_then(|l| l.split("filename=").nth(1))
            .map(|v| v.trim().trim_matches('"').to_string())
            .filter(|v| !v.is_empty());
        if let Some(n) = name {
            out.push((n, data.to_vec()));
        }
        pos = data_end;
    }
    out
}

fn find_bytes(hay: &[u8], needle: &[u8]) -> Option<usize> {
    if needle.is_empty() || hay.len() < needle.len() {
        return None;
    }
    hay.windows(needle.len()).position(|w| w == needle)
}

fn safe_name(name: &str) -> String {
    let base = name.rsplit(|c| c == '/' || c == '\\').next().unwrap_or(name);
    let cleaned: String = base
        .chars()
        .map(|c| {
            if c.is_control() || matches!(c, '<' | '>' | ':' | '"' | '|' | '?' | '*') {
                '_'
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.').to_string();
    if trimmed.is_empty() {
        "unnamed".to_string()
    } else {
        trimmed
    }
}

fn unique_path(dir: &Path, name: &str) -> PathBuf {
    let mut p = dir.join(name);
    if !p.exists() {
        return p;
    }
    let path = Path::new(name);
    let stem = path.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or(name.to_string());
    let ext = path.extension().map(|e| format!(".{}", e.to_string_lossy())).unwrap_or_default();
    for i in 1..10000 {
        p = dir.join(format!("{} ({}){}", stem, i, ext));
        if !p.exists() {
            return p;
        }
    }
    p
}

fn hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

/// 接收 Android / 浏览器用 URL 编码传来的相对路径（允许中文和子目录）。
fn percent_decode_upload(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(a), Some(b)) = (hex_nibble(bytes[i + 1]), hex_nibble(bytes[i + 2])) {
                out.push(a * 16 + b);
                i += 3;
                continue;
            }
        }
        out.push(if bytes[i] == b'+' { b' ' } else { bytes[i] });
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

/// 把客户端传来的相对路径按段清洗，保留文件夹层级但拒绝绝对路径和 `..`。
fn safe_rel_path(raw: &str) -> Option<PathBuf> {
    let normalized = percent_decode_upload(raw).replace('\\', "/");
    let mut out = PathBuf::new();
    for segment in normalized.split('/') {
        let segment = segment.trim();
        if segment.is_empty() || segment == "." || segment == ".." {
            continue;
        }
        let cleaned = safe_name(segment);
        if !cleaned.is_empty() {
            out.push(cleaned);
        }
    }
    if out.as_os_str().is_empty() { None } else { Some(out) }
}

/// 原始二进制上传：一边读请求体一边落盘，避免 2 GB 文件把内存撑爆。
fn save_raw_upload(
    req: &mut tiny_http::Request,
    ctx: &ServerCtx,
    raw_name: &str,
    content_length: Option<u64>,
    conflict: &str,
) -> Resp {
    if let Some(n) = content_length {
        if n > MAX_UPLOAD_BYTES {
            return Resp::json_status(
                413,
                serde_json::json!({"ok": false, "error": "文件超过 2 GB 上限"}).to_string(),
            );
        }
    }

    let dir = ctx.upload_dir.clone().unwrap_or_else(|| PathBuf::from("."));
    let rel = safe_rel_path(raw_name).unwrap_or_else(|| PathBuf::from("unnamed"));
    let parent_rel = rel.parent().unwrap_or_else(|| Path::new(""));
    let parent = dir.join(parent_rel);
    if std::fs::create_dir_all(&parent).is_err() {
        return Resp::json_status(
            500,
            serde_json::json!({"ok": false, "error": "无法创建接收目录"}).to_string(),
        );
    }

    let file_name = rel
        .file_name()
        .map(|s| s.to_string_lossy().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "unnamed".to_string());
    let existing = parent.join(&file_name);
    let target = match conflict {
        "skip" if existing.exists() => {
            return Resp::json(
                serde_json::json!({"ok": true, "skipped": true, "files": [], "errors": []}).to_string(),
            );
        }
        "overwrite" => existing.clone(),
        _ => unique_path(&parent, &file_name),
    };
    let stamp = std::time::SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let tmp = unique_path(&parent, &format!(".lanweb-upload-{}-{}.part", std::process::id(), stamp));
    let mut file = match std::fs::File::create(&tmp) {
        Ok(f) => f,
        Err(_) => {
            return Resp::json_status(
                500,
                serde_json::json!({"ok": false, "error": "无法写入接收目录"}).to_string(),
            )
        }
    };

    let reader = req.as_reader();
    let mut buf = [0u8; 65536];
    let mut written = 0u64;
    loop {
        match reader.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => {
                if written + n as u64 > MAX_UPLOAD_BYTES {
                    drop(file);
                    let _ = std::fs::remove_file(&tmp);
                    return Resp::json_status(
                        413,
                        serde_json::json!({"ok": false, "error": "文件超过 2 GB 上限"}).to_string(),
                    );
                }
                if file.write_all(&buf[..n]).is_err() {
                    drop(file);
                    let _ = std::fs::remove_file(&tmp);
                    return Resp::json_status(
                        500,
                        serde_json::json!({"ok": false, "error": "写入文件失败"}).to_string(),
                    );
                }
                written += n as u64;
            }
            Err(_) => {
                drop(file);
                let _ = std::fs::remove_file(&tmp);
                return Resp::json_status(
                    400,
                    serde_json::json!({"ok": false, "error": "上传中断"}).to_string(),
                );
            }
        }
    }

    if file.flush().is_err() {
        drop(file);
        let _ = std::fs::remove_file(&tmp);
        return Resp::json_status(
            500,
            serde_json::json!({"ok": false, "error": "写入文件失败"}).to_string(),
        );
    }
    drop(file);

    if conflict == "overwrite" && target.exists() {
        let _ = std::fs::remove_file(&target);
    }
    if std::fs::rename(&tmp, &target).is_err() {
        let _ = std::fs::remove_file(&tmp);
        return Resp::json_status(
            500,
            serde_json::json!({"ok": false, "error": "保存文件失败"}).to_string(),
        );
    }

    let display = rel.to_string_lossy().replace('\\', "/");
    push_log(&ctx.sink, Level::Ok, format!("收到 1 个上传文件：{}", display));
    note_upload(ctx, &display);
    Resp::json(
        serde_json::json!({"ok": true, "files": [display], "errors": [], "bytes": written}).to_string(),
    )
}

fn route(mut req: tiny_http::Request, ctx: &ServerCtx) {
    let ip = req
        .remote_addr()
        .map(|a| a.ip().to_string())
        .unwrap_or_else(|| "unknown".to_string());
    let method = req.method().as_str().to_string();
    let info = extract_req(&req);
    let short_ua: String = info.ua.chars().take(46).collect();
    record_stat(&ctx.stats, &ip, &short_ua);
    // 按站点记录访问次数与最近访问时间
    record_site_stat(ctx, &info.path, &ip);

    let (ok, via_query) = auth_ok(ctx, &info);
    if !ok {
        if info.path.starts_with("/__api/") {
            let reason = if ctx
                .auth
                .read()
                .ok()
                .and_then(|g| g.as_ref().map(|a| !a.alive()))
                .unwrap_or(false)
            {
                "pin_expired"
            } else {
                "need_pin"
            };
            respond(
                req,
                Resp::json_status(
                    401,
                    format!("{{\"ok\":false,\"error\":\"{}\",\"platform\":\"windows\"}}", reason),
                ),
            );
            return;
        }
        let expired = ctx
            .auth
            .read()
            .ok()
            .and_then(|g| g.as_ref().map(|a| !a.alive()))
            .unwrap_or(false);
        respond(req, Resp::html(200, login_page(ctx, &info.path, expired)));
        return;
    }

    let mut cookie_hdr: Option<String> = None;
    if via_query {
        if let Ok(g) = ctx.auth.read() {
            if let Some(a) = g.as_ref() {
                cookie_hdr = Some(format!("lan_key={}; Path=/; SameSite=Lax; Max-Age=86400", a.pin));
            }
        }
    }

    if info.path == "/__live" {
        let mut w = req.into_writer();
        let cookie_line = cookie_hdr
            .as_ref()
            .map(|c| format!("Set-Cookie: {}\r\n", c))
            .unwrap_or_default();
        let head = format!(
            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: close\r\n{}X-Accel-Buffering: no\r\n\r\n",
            cookie_line
        );
        if w.write_all(head.as_bytes()).is_err() {
            return;
        }
        let _ = w.flush();
        let rev = ctx.rev.clone();
        let mut last = rev.load(Ordering::Relaxed);
        let deadline = Instant::now() + Duration::from_secs(240);
        let mut beat = Instant::now();
        while Instant::now() < deadline {
            let cur = rev.load(Ordering::Relaxed);
            if cur != last {
                last = cur;
                if w.write_all(format!("data: {}\n\n", cur).as_bytes()).is_err() {
                    break;
                }
                if w.flush().is_err() {
                    break;
                }
                beat = Instant::now();
            } else if beat.elapsed() > Duration::from_secs(15) {
                if w.write_all(b": ping\n\n").is_err() {
                    break;
                }
                if w.flush().is_err() {
                    break;
                }
                beat = Instant::now();
            }
            std::thread::sleep(Duration::from_millis(200));
        }
        return;
    }

    if info.path == "/__upload" || info.path == "/__upload/" {
        if ctx.upload_dir.is_none() {
            let msg = if ctx.read_only { "只读模式下接收目录不能位于发布目录内" } else { "未开启上传" };
            respond(req, Resp::error(404, msg));
            return;
        }
        if method == "POST" {
            let ct = req
                .headers()
                .iter()
                .find(|h| h.field.as_str().as_str().eq_ignore_ascii_case("content-type"))
                .map(|h| h.value.as_str().to_string())
                .unwrap_or_default();
            let rel_header = req
                .headers()
                .iter()
                .find(|h| h.field.as_str().as_str().eq_ignore_ascii_case("x-lan-rel-path"))
                .map(|h| h.value.as_str().to_string())
                .unwrap_or_default();

            let conflict_header = req
                .headers()
                .iter()
                .find(|h| h.field.as_str().as_str().eq_ignore_ascii_case("x-lan-conflict"))
                .map(|h| h.value.as_str().to_ascii_lowercase())
                .unwrap_or_else(|| "rename".to_string());
            // 新版手机端和网页端使用原始二进制请求，可流式落盘到 2 GB；
            // 旧版 multipart 客户端继续保留，但只作为 120 MB 的兼容路径。
            if !ct.to_ascii_lowercase().starts_with("multipart/form-data") {
                let total = req.body_length().map(|n| n as u64);
                let resp = save_raw_upload(&mut req, ctx, &rel_header, total, &conflict_header);
                respond(req, resp);
                return;
            }

            let mut body = Vec::new();
            let mut limited = req.as_reader().take(120 * 1024 * 1024);
            if limited.read_to_end(&mut body).is_err() {
                respond(req, Resp::json("{\"ok\":false}"));
                return;
            }
            let dir = ctx.upload_dir.clone().unwrap();
            let _ = std::fs::create_dir_all(&dir);
            let mut saved = Vec::new();
            let mut errors = Vec::new();
            for (name, data) in multipart_files(&ct, &body) {
                let safe = safe_name(&name);
                let target = unique_path(&dir, &safe);
                match std::fs::write(&target, &data) {
                    Ok(_) => saved.push(safe),
                    Err(_) => errors.push(safe),
                }
            }
            if !saved.is_empty() {
                push_log(&ctx.sink, Level::Ok, format!("收到 {} 个上传文件", saved.len()));
                note_upload(ctx, &saved.first().cloned().unwrap_or_default());
            }
            let json = serde_json::json!({"ok": errors.is_empty(), "files": saved, "errors": errors});
            respond(req, Resp::json(json.to_string()));
            return;
        }
        respond(req, Resp::html(200, upload_page_html()));
        return;
    }

    if method != "GET" {
        respond(req, Resp::error(405, "只支持 GET / POST"));
        return;
    }

    let mut resp = dispatch(ctx, &info);
    if let Some(c) = cookie_hdr {
        resp = resp.header("Set-Cookie", &c);
    }
    respond(req, resp);
}

// ===================== 手机端 JSON 接口 =====================
fn percent_encode_path(s: &str) -> String {
    let mut out = String::new();
    for b in s.as_bytes() {
        let c = *b as char;
        if c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.' | '~' | '/') {
            out.push(c);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}

fn sites_json(ctx: &ServerCtx) -> serde_json::Value {
    let multi = ctx.mounts.len() > 1;
    serde_json::Value::Array(
        ctx.mounts
            .iter()
            .map(|m| {
                serde_json::json!({
                    "id": m.id,
                    "name": m.name,
                    "kind": if m.entry.is_some() { "page" } else { "folder" },
                    "url": if multi { format!("/{}/", m.id) } else { "/".to_string() }
                })
            })
            .collect(),
    )
}

fn api_info(ctx: &ServerCtx) -> String {
    serde_json::json!({
        "ok": true,
        "app": "LanWebDeploy",
        "api": 1,
        "platform": "windows",
        "version": env!("CARGO_PKG_VERSION"),
        "readOnly": ctx.read_only,
        "upload": ctx.upload_dir.is_some(),
        "manage": ctx.upload_dir.is_some() && !ctx.read_only,
        "features": ["fs", "resume", "search"],
        "multi": ctx.mounts.len() > 1,
        "sites": sites_json(ctx)
    })
    .to_string()
}

fn valid_fs_name(name: &str) -> Option<String> {
    let n = name.trim();
    if n.is_empty()
        || n == "."
        || n == ".."
        || n.starts_with('.')
        || n.contains('/')
        || n.contains('\\')
        || n.contains(':')
        || n.contains('*')
        || n.contains('?')
        || n.contains('"')
        || n.contains('<')
        || n.contains('>')
        || n.contains('|')
        || n.contains('\0')
    {
        return None;
    }
    Some(n.to_string())
}

fn delete_tree(f: &Path) -> bool {
    if !f.exists() {
        return false;
    }
    if f.is_dir() {
        if let Ok(rd) = std::fs::read_dir(f) {
            for e in rd.flatten() {
                if !delete_tree(&e.path()) {
                    return false;
                }
            }
        }
    }
    std::fs::remove_file(f).is_ok() || std::fs::remove_dir(f).is_ok()
}

/// 可选文件管理：仅在允许上传且非只读时开放，操作范围限站点根目录内。
fn api_fs(ctx: &ServerCtx, info: &ReqInfo) -> Resp {
    if ctx.upload_dir.is_none() || ctx.read_only {
        return Resp::json_status(403, "{\"ok\":false,\"error\":\"manage_disabled\"}");
    }
    if ctx.mounts.is_empty() {
        return Resp::json_status(404, "{\"ok\":false,\"error\":\"no_site\"}");
    }
    let op = query_param(&info.query, "op").unwrap_or_default();
    let raw = query_param(&info.query, "p").unwrap_or_default();
    let raw = raw.trim_matches('/').to_string();
    let (mount, rel) = if ctx.mounts.len() > 1 {
        let (id, tail) = raw.split_once('/').map(|(a, b)| (a.to_string(), b.to_string())).unwrap_or((raw.clone(), String::new()));
        match ctx.mounts.iter().find(|m| m.id == id) {
            Some(m) => (m.clone(), tail.trim_matches('/').to_string()),
            None => return Resp::json_status(404, "{\"ok\":false,\"error\":\"no_site\"}"),
        }
    } else {
        (ctx.mounts[0].clone(), raw)
    };
    if mount.entry.is_some() {
        return Resp::json_status(403, "{\"ok\":false,\"error\":\"page_site\"}");
    }
    let name = query_param(&info.query, "name").unwrap_or_default();
    match op.as_str() {
        "delete" => {
            if rel.is_empty() {
                return Resp::json_status(403, "{\"ok\":false,\"error\":\"forbidden\"}");
            }
            let Some(target) = resolve_path(&mount.root, &rel) else {
                return Resp::json_status(403, "{\"ok\":false,\"error\":\"forbidden\"}");
            };
            if !delete_tree(&target) {
                return Resp::json_status(500, "{\"ok\":false,\"error\":\"delete_failed\"}");
            }
            ctx.rev.fetch_add(1, Ordering::Relaxed);
            push_log(&ctx.sink, Level::Ok, format!("已删除：{}", rel));
            Resp::json("{\"ok\":true}")
        }
        "mkdir" => {
            let Some(safe) = valid_fs_name(&name) else {
                return Resp::json_status(400, "{\"ok\":false,\"error\":\"bad_name\"}");
            };
            let Some(dir) = resolve_path(&mount.root, &rel) else {
                return Resp::json_status(403, "{\"ok\":false,\"error\":\"forbidden\"}");
            };
            if !dir.is_dir() {
                return Resp::json_status(403, "{\"ok\":false,\"error\":\"forbidden\"}");
            }
            let target = dir.join(&safe);
            if target.exists() {
                return Resp::json_status(409, "{\"ok\":false,\"error\":\"exists\"}");
            }
            if std::fs::create_dir_all(&target).is_err() {
                return Resp::json_status(500, "{\"ok\":false,\"error\":\"mkdir_failed\"}");
            }
            ctx.rev.fetch_add(1, Ordering::Relaxed);
            push_log(&ctx.sink, Level::Ok, format!("新建文件夹：{}", safe));
            Resp::json("{\"ok\":true}")
        }
        "rename" => {
            let Some(safe) = valid_fs_name(&name) else {
                return Resp::json_status(400, "{\"ok\":false,\"error\":\"bad_name\"}");
            };
            if rel.is_empty() {
                return Resp::json_status(403, "{\"ok\":false,\"error\":\"forbidden\"}");
            }
            let Some(target) = resolve_path(&mount.root, &rel) else {
                return Resp::json_status(404, "{\"ok\":false,\"error\":\"not_found\"}");
            };
            if !target.exists() {
                return Resp::json_status(404, "{\"ok\":false,\"error\":\"not_found\"}");
            }
            let Some(parent) = target.parent() else {
                return Resp::json_status(403, "{\"ok\":false,\"error\":\"forbidden\"}");
            };
            let dest = parent.join(&safe);
            if dest.exists() {
                return Resp::json_status(409, "{\"ok\":false,\"error\":\"exists\"}");
            }
            if std::fs::rename(&target, &dest).is_err() {
                return Resp::json_status(500, "{\"ok\":false,\"error\":\"rename_failed\"}");
            }
            ctx.rev.fetch_add(1, Ordering::Relaxed);
            push_log(&ctx.sink, Level::Ok, format!("已重命名：{} → {}", rel, safe));
            Resp::json("{\"ok\":true}")
        }
        _ => Resp::json_status(400, "{\"ok\":false,\"error\":\"bad_op\"}"),
    }
}

fn api_list(ctx: &ServerCtx, info: &ReqInfo) -> Resp {
    if ctx.mounts.is_empty() {
        return Resp::json_status(404, "{\"ok\":false,\"error\":\"no_site\"}");
    }
    let raw = query_param(&info.query, "p").unwrap_or_default();
    let raw = raw.trim_matches('/').to_string();

    let mount;
    let rel;
    if ctx.mounts.len() > 1 {
        if raw.is_empty() {
            return Resp::json(
                serde_json::json!({"ok": true, "kind": "root", "sites": sites_json(ctx)}).to_string(),
            );
        }
        let (id, tail) = match raw.split_once('/') {
            Some((a, b)) => (a.to_string(), b.to_string()),
            None => (raw.clone(), String::new()),
        };
        match ctx.mounts.iter().find(|m| m.id == id) {
            Some(m) => {
                mount = m.clone();
                rel = tail.trim_matches('/').to_string();
            }
            None => return Resp::json_status(404, "{\"ok\":false,\"error\":\"no_site\"}"),
        }
    } else {
        mount = ctx.mounts[0].clone();
        rel = raw.clone();
    }

    let prefix = if ctx.mounts.len() > 1 {
        format!("/{}/", mount.id)
    } else {
        "/".to_string()
    };
    let parent = if rel.is_empty() {
        serde_json::Value::Null
    } else {
        serde_json::Value::String(match rel.rfind('/') {
            Some(i) => rel[..i].to_string(),
            None => String::new(),
        })
    };

    if let Some(entry) = &mount.entry {
        let meta = std::fs::metadata(mount.root.join(entry)).ok();
        return Resp::json(
            serde_json::json!({
                "ok": true,
                "kind": "page",
                "site": {"id": &mount.id, "name": &mount.name, "kind": "page"},
                "path": "",
                "prefix": prefix,
                "parent": serde_json::Value::Null,
                "entries": [{
                    "name": entry,
                    "dir": false,
                    "size": meta.as_ref().map(|m| m.len()).unwrap_or(0),
                    "mtime": meta.as_ref().and_then(|m| m.modified().ok())
                        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                        .map(|d| d.as_secs()).unwrap_or(0),
                    "url": format!("{}{}", prefix, percent_encode_path(entry))
                }]
            })
            .to_string(),
        );
    }

    let Some(target) = resolve_path(&mount.root, &rel) else {
        return Resp::json_status(403, "{\"ok\":false,\"error\":\"forbidden\"}");
    };

    let mut rows: Vec<(String, bool, u64, u64, String)> = Vec::new();
    if target.is_file() {
        let meta = std::fs::metadata(&target).ok();
        let name = target
            .file_name()
            .map(|x| x.to_string_lossy().to_string())
            .unwrap_or_default();
        rows.push((
            name,
            false,
            meta.as_ref().map(|m| m.len()).unwrap_or(0),
            meta.as_ref()
                .and_then(|m| m.modified().ok())
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_secs())
                .unwrap_or(0),
            format!("{}{}", prefix, percent_encode_path(&rel)),
        ));
    } else if let Ok(rd) = std::fs::read_dir(&target) {
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().to_string();
            if name.starts_with('.') {
                continue;
            }
            let meta = e.metadata().ok();
            let is_dir = meta.as_ref().map(|x| x.is_dir()).unwrap_or(false);
            let rel_file = if rel.is_empty() { name.clone() } else { format!("{}/{}", rel, name) };
            let url = format!(
                "{}{}{}",
                prefix,
                percent_encode_path(&rel_file),
                if is_dir { "/" } else { "" }
            );
            rows.push((
                name,
                is_dir,
                meta.as_ref().map(|x| x.len()).unwrap_or(0),
                meta.as_ref()
                    .and_then(|m| m.modified().ok())
                    .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                    .map(|d| d.as_secs())
                    .unwrap_or(0),
                url,
            ));
        }
    }
    rows.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
    let entries: Vec<serde_json::Value> = rows
        .into_iter()
        .map(|(name, dir, size, mtime, url)| {
            serde_json::json!({"name": name, "dir": dir, "size": size, "mtime": mtime, "url": url})
        })
        .collect();

    Resp::json(
        serde_json::json!({
            "ok": true,
            "kind": "dir",
            "site": {
                "id": &mount.id,
                "name": &mount.name,
                "kind": if mount.entry.is_some() { "page" } else { "folder" }
            },
            "path": rel,
            "prefix": prefix,
            "parent": parent,
            "entries": entries
        })
        .to_string(),
    )
}

fn dispatch(ctx: &ServerCtx, info: &ReqInfo) -> Resp {
    let path = info.path.as_str();

    if info.path == "/__api/info" {
        return Resp::json(api_info(ctx));
    }
    if info.path == "/__api/list" {
        return api_list(ctx, info);
    }
    if info.path == "/__api/fs" {
        return api_fs(ctx, info);
    }

    if ctx.mounts.is_empty() {
        return Resp::error(404, "还没有配置站点");
    }

    if ctx.mounts.len() > 1 {
        if path == "/" || path.is_empty() {
            return Resp::html(200, landing_page(&ctx.mounts, ctx.upload_dir.is_some()));
        }
        if let Some(rest) = path.strip_prefix('/') {
            let (id, tail) = match rest.split_once('/') {
                Some((a, b)) => (a, b),
                None => (rest, ""),
            };
            if let Some(m) = ctx.mounts.iter().find(|m| m.id == id) {
                if tail.is_empty() && !path.ends_with('/') {
                    return Resp::empty(301).header("Location", &format!("/{}/", id));
                }
                let sub = format!("/{}", tail);
                return serve_mount(ctx, m, &sub, info);
            }
        }
        return Resp::error(404, "页面不存在");
    }

    serve_mount(ctx, &ctx.mounts[0], path, info)
}

fn serve_mount(ctx: &ServerCtx, m: &Mount, path: &str, info: &ReqInfo) -> Resp {
    let prefix = if ctx.mounts.len() > 1 { format!("/{}", m.id) } else { String::new() };
    let rel = path.trim_start_matches('/');
    if let Some(entry) = &m.entry {
        if rel.is_empty() {
            let file = m.root.join(entry);
            if file.exists() {
                return serve_file(&file, info, ctx.live, ctx.upload_dir.is_some());
            }
        }
        let decoded = percent_decode(rel);
        let allowed = decoded == *entry || m.assets.iter().any(|a| a == &decoded);
        if !allowed {
            return Resp::error(404, "单页站点只开放页面本身和它引用的资源");
        }
    }
    let Some(target) = resolve_path(&m.root, rel) else {
        return Resp::error(403, "禁止访问该路径");
    };
    if target.is_dir() {
        let index = target.join("index.html");
        if index.is_file() {
            return serve_file(&index, info, ctx.live, ctx.upload_dir.is_some());
        }
        let mut entries = Vec::new();
        if let Ok(rd) = std::fs::read_dir(&target) {
            for e in rd.flatten() {
                let name = e.file_name().to_string_lossy().to_string();
                if name.starts_with('.') {
                    continue;
                }
                let meta = e.metadata().ok();
                let is_dir = meta.as_ref().map(|x| x.is_dir()).unwrap_or(false);
                let size = meta.as_ref().map(|x| x.len()).unwrap_or(0);
                entries.push((name, is_dir, size));
            }
        }
        entries.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
        let canon_root = std::fs::canonicalize(&m.root).unwrap_or_else(|_| m.root.clone());
        let canon = std::fs::canonicalize(&target).unwrap_or_else(|_| target.clone());
        let mut rel_disp = canon
            .strip_prefix(&canon_root)
            .map(|p| p.to_string_lossy().replace('\\', "/"))
            .unwrap_or_default();
        if rel_disp == "." {
            rel_disp.clear();
        }
        return Resp::html(200, dir_listing(&prefix, &rel_disp, &entries, ctx.upload_dir.is_some()));
    }
    if target.is_file() {
        return serve_file(&target, info, ctx.live, ctx.upload_dir.is_some());
    }
    Resp::error(404, "页面不存在")
}

// ===================== 启动服务 =====================
fn start_server(ctx: Arc<ServerCtx>, port_hint: u16, sink: LogSink, ip: &str) -> std::io::Result<RunningServer> {
    let mut chosen = None;
    let mut server = None;
    for p in port_hint..port_hint.saturating_add(20) {
        if std::net::TcpListener::bind(("0.0.0.0", p)).is_err() {
            continue;
        }
        if let Ok(s) = tiny_http::Server::http(format!("0.0.0.0:{}", p)) {
            chosen = Some(p);
            server = Some(s);
            break;
        }
    }
    let port = chosen.ok_or_else(|| std::io::Error::new(std::io::ErrorKind::AddrInUse, "端口被占用"))?;
    let server = server.unwrap();
    if port != port_hint {
        push_log(&sink, Level::Warn, format!("端口 {} 被占用，已改用 {}", port_hint, port));
    }

    let stop = Arc::new(AtomicBool::new(false));
    let hits = Arc::new(AtomicU64::new(0));
    let thread = {
        let stop = stop.clone();
        let hits = hits.clone();
        let ctx2 = ctx.clone();
        std::thread::spawn(move || loop {
            if stop.load(Ordering::Relaxed) {
                break;
            }
            match server.recv_timeout(Duration::from_millis(250)) {
                Ok(Some(req)) => {
                    hits.fetch_add(1, Ordering::Relaxed);
                    let c = ctx2.clone();
                    std::thread::spawn(move || route(req, &c));
                }
                Ok(None) => {}
                Err(_) => break,
            }
        })
    };

    let mut watchers = Vec::new();
    let mut roots: Vec<PathBuf> = Vec::new();
    for m in &ctx.mounts {
        if !roots.iter().any(|x| x == &m.root) {
            roots.push(m.root.clone());
        }
    }
    for root in roots {
        let rev = ctx.rev.clone();
        let sink2 = sink.clone();
        let last = Arc::new(Mutex::new(Instant::now() - Duration::from_secs(1)));
        let mut w = match notify::recommended_watcher(move |res: notify::Result<notify::Event>| {
            if res.is_ok() {
                if let Ok(mut t) = last.lock() {
                    if t.elapsed() > Duration::from_millis(400) {
                        *t = Instant::now();
                        rev.fetch_add(1, Ordering::Relaxed);
                        push_log(&sink2, Level::Info, "检测到文件变化，已通知页面刷新");
                    }
                }
            }
        }) {
            Ok(w) => w,
            Err(_) => continue,
        };
        if w.watch(&root, notify::RecursiveMode::Recursive).is_ok() {
            watchers.push(w);
        }
    }

    let mut daemon = None;
    let mut alias = None;
    if let Ok(d) = mdns_sd::ServiceDaemon::new() {
        let host = hostname();
        let full = format!("{}.local.", host);
        let props: HashMap<String, String> = HashMap::new();
        if let Ok(info) = mdns_sd::ServiceInfo::new(
            "_http._tcp.local.",
            "局域网文件服务",
            &full,
            ip.to_string(),
            port,
            props,
        ) {
            if d.register(info).is_ok() {
                alias = Some(format!("http://{}:{}", full, port));
                daemon = Some(d);
            }
        }
    }

    Ok(RunningServer { stop, hits, port, alias, watchers, mdns: daemon, thread: Some(thread), released: false })
}

fn hostname() -> String {
    let raw = std::env::var("COMPUTERNAME").unwrap_or_else(|_| "lanpage".to_string());
    let mut s = String::new();
    for c in raw.chars() {
        if c.is_ascii_alphanumeric() || c == '-' {
            s.push(c.to_ascii_lowercase());
        } else if c == ' ' || c == '_' {
            s.push('-');
        }
    }
    if s.is_empty() {
        s = "lanpage".to_string();
    }
    if s.len() > 40 {
        s.truncate(40);
    }
    s
}

// ===================== WinUI 3 后端接口 =====================
// UI 进程通过 C ABI 调用这些函数；服务、配置、mDNS、热刷新等仍在这里。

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

struct Backend {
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
    site_stats: Stats,
    upload_seq: Arc<AtomicU64>,
    last_upload: Arc<Mutex<String>>,
    thumb_busy: Arc<Mutex<HashSet<String>>>,
    status: String,
}

impl Backend {
    fn new() -> Self {
        let cfg = load_config();
        let addrs = collect_addrs();
        let sel_ip = if cfg.ip == 0 && addrs.len() > 1 {
            addrs
                .iter()
                .position(|a| a.label.ends_with("· WLAN") || a.label.ends_with("· Wi-Fi"))
                .or_else(|| addrs.iter().position(|a| !a.ip.starts_with("127.") && !a.ip.starts_with("169.254.")))
                .unwrap_or(0)
        } else {
            cfg.ip.min(addrs.len().saturating_sub(1))
        };
        let sink: LogSink = Arc::new(Mutex::new(Vec::new()));
        push_log(&sink, Level::Ok, "后端已就绪 · WinUI 3 前端");
        if addrs.len() <= 1 {
            push_log(&sink, Level::Warn, "未检测到局域网 IP，可能当前未联网");
        }
        let inbox = PathBuf::from(if cfg.inbox.is_empty() { default_inbox() } else { cfg.inbox });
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
            auth_state: Arc::new(RwLock::new(None)),
            upload_enabled: cfg.upload,
            inbox,
            server: None,
            started_at: None,
            sink,
            stats: Arc::new(Mutex::new(HashMap::new())),
            site_stats: Arc::new(Mutex::new(HashMap::new())),
            upload_seq: Arc::new(AtomicU64::new(0)),
            last_upload: Arc::new(Mutex::new(String::new())),
            thumb_busy: Arc::new(Mutex::new(HashSet::new())),
            status: "就绪".to_string(),
        }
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
                        if a.alive() {
                            return format!("{}?k={}", base, a.pin);
                        }
                    }
                }
            }
            base
        })
    }

    fn add_path(&mut self, path: PathBuf) {
        if !path.exists() {
            self.status = "路径不存在".to_string();
            push_log(&self.sink, Level::Err, "路径不存在");
            return;
        }
        let name = path
            .file_stem()
            .map(|s| s.to_string_lossy().to_string())
            .or_else(|| path.file_name().map(|s| s.to_string_lossy().to_string()))
            .unwrap_or_else(|| "未命名站点".to_string());
        let ident = path.to_string_lossy().to_string();
        if self.sites.iter().any(|s| s.path == ident) {
            self.status = "该站点已在列表中".to_string();
            return;
        }
        if self.sites.len() >= 8 {
            self.status = "最多 8 个站点".to_string();
            return;
        }
        self.sites.push(SiteCfg { name, path: ident.clone() });
        self.recent.retain(|x| x != &ident);
        self.recent.insert(0, ident);
        self.recent.truncate(5);
        self.save_cfg();
        self.status = "站点已添加".to_string();
        push_log(&self.sink, Level::Ok, format!("已添加站点：{}", path.display()));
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
                    root: site_root(&p),
                    entry: site_entry(&p),
                    assets: if p.is_file() { scan_assets(&p) } else { Vec::new() },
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
            self.status = "请先添加要发布的网页".to_string();
            push_log(&self.sink, Level::Err, "请先添加要发布的网页");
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
        let ctx = Arc::new(ServerCtx {
            mounts,
            read_only: self.read_only,
            live: self.live,
            upload_dir,
            auth: self.auth_state.clone(),
            rev: Arc::new(AtomicU64::new(1)),
            stats: self.stats.clone(),
            site_stats: self.site_stats.clone(),
            upload_seq: self.upload_seq.clone(),
            last_upload: self.last_upload.clone(),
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
                self.status = "服务已启动".to_string();
                self.server = Some(srv);
                self.started_at = Some(Instant::now());
                self.save_cfg();
            }
            Err(e) => {
                self.status = format!("启动失败：{}", e);
                push_log(&self.sink, Level::Err, format!("启动失败：{}", e));
            }
        }
    }

    fn stop(&mut self) {
        if let Some(mut srv) = self.server.take() {
            let released = srv.shutdown();
            if released {
                push_log(&self.sink, Level::Info, "服务已停止 · 端口已释放");
                self.status = "服务已停止".to_string();
            } else {
                push_log(&self.sink, Level::Warn, "服务已停止 · 端口释放超时");
                self.status = "服务已停止，端口释放超时".to_string();
            }
        }
        self.started_at = None;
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

    fn apply_config(&mut self, v: &serde_json::Value) {
        if let Some(port) = v.get("port").and_then(|x| x.as_u64()) {
            if (1..=65535).contains(&port) {
                self.port = port as u16;
            }
        }
        if let Some(ip) = v.get("ip").and_then(|x| x.as_u64()) {
            self.sel_ip = (ip as usize).min(self.addrs.len().saturating_sub(1));
        }
        if let Some(b) = v.get("read_only").and_then(|x| x.as_bool()) {
            self.read_only = b;
        }
        if let Some(b) = v.get("live").and_then(|x| x.as_bool()) {
            self.live = b;
        }
        if let Some(b) = v.get("auth").and_then(|x| x.as_bool()) {
            self.auth_enabled = b;
            if b && self.pin.is_empty() {
                self.pin = format!("{:06}", fastrand::u32(0..1_000_000));
            }
        }
        if let Some(t) = v.get("auth_ttl").and_then(|x| x.as_u64()) {
            self.auth_ttl = TtlKind::from_u8(t as u8);
        }
        if let Some(b) = v.get("upload").and_then(|x| x.as_bool()) {
            self.upload_enabled = b;
        }
        if let Some(s) = v.get("inbox").and_then(|x| x.as_str()) {
            if !s.trim().is_empty() {
                self.inbox = PathBuf::from(s);
            }
        }
        self.save_cfg();
        self.restart_if_running();
    }

    fn snapshot(&self, ok: bool, err: Option<String>) -> serde_json::Value {
        let running = self.server.is_some();
        let hits = self.server.as_ref().map(|s| s.hits.load(Ordering::Relaxed)).unwrap_or(0);
        let port = self.server.as_ref().map(|s| s.port).unwrap_or(self.port);
        let uptime = self.started_at.map(|t| t.elapsed().as_secs()).unwrap_or(0);
        let url = self
            .access_url()
            .unwrap_or_else(|| format!("http://{}:{}/", self.current_ip(), port));
        let logs: Vec<serde_json::Value> = self
            .sink
            .lock()
            .map(|v| {
                v.iter()
                    .rev()
                    .take(160)
                    .rev()
                    .map(|l| {
                        serde_json::json!({
                            "time": l.time,
                            "level": match l.level {
                                Level::Info => "info",
                                Level::Ok => "ok",
                                Level::Warn => "warn",
                                Level::Err => "error",
                            },
                            "msg": l.msg,
                        })
                    })
                    .collect()
            })
            .unwrap_or_default();
        let devices: Vec<serde_json::Value> = self
            .stats
            .lock()
            .map(|m| {
                let mut rows: Vec<(String, DevStat)> = m.iter().map(|(k, v)| (k.clone(), v.clone())).collect();
                rows.sort_by(|a, b| b.1.count.cmp(&a.1.count));
                rows.into_iter()
                    .take(50)
                    .map(|(ip, st)| {
                        serde_json::json!({
                            "ip": ip,
                            "count": st.count,
                            "last": st.last,
                            "agent": st.agent,
                        })
                    })
                    .collect()
            })
            .unwrap_or_default();
        let site_stats_snapshot = self.site_stats.lock().map(|m| m.clone()).unwrap_or_default();
        let sites: Vec<serde_json::Value> = self
            .sites
            .iter()
            .enumerate()
            .map(|(i, s)| {
                let p = PathBuf::from(&s.path);
                let sid = format!("s{}", i + 1);
                let st = site_stats_snapshot.get(&sid);
                let st = if st.is_none() && self.sites.len() == 1 { site_stats_snapshot.get("s1") } else { st };
                serde_json::json!({
                    "index": i,
                    "id": sid,
                    "name": s.name,
                    "path": s.path,
                    "kind": if p.is_dir() { "文件夹" } else { "单页" },
                    "alive": p.exists(),
                    "preview": if p.is_dir() { first_html_preview(&p) } else { p.file_name().map(|x| x.to_string_lossy().to_string()).unwrap_or_default() },
                    "thumb": if p.exists() { make_site_thumb(&p, &self.thumb_busy) } else { String::new() },
                    "visits": st.map(|x| x.count).unwrap_or(0),
                    "last_visit": st.map(|x| x.last.clone()).unwrap_or_default(),
                })
            })
            .collect();
        let mut inbox_rows: Vec<(String, u64, std::time::SystemTime)> = Vec::new();
        if let Ok(rd) = std::fs::read_dir(&self.inbox) {
            for e in rd.flatten() {
                if let Ok(md) = e.metadata() {
                    if md.is_file() {
                        inbox_rows.push((e.file_name().to_string_lossy().to_string(), md.len(), md.modified().unwrap_or(std::time::UNIX_EPOCH)));
                    }
                }
            }
        }
        inbox_rows.sort_by(|a, b| b.2.cmp(&a.2));
        let inbox_files: Vec<serde_json::Value> = inbox_rows
            .iter()
            .take(300)
            .map(|(n, size, t)| {
                let dt: chrono::DateTime<chrono::Local> = (*t).into();
                serde_json::json!({"name": n, "size": size, "mtime": dt.format("%Y-%m-%d %H:%M:%S").to_string()})
            })
            .collect();
        let log_file = std::env::temp_dir().join("lanweb_server_log.txt").to_string_lossy().to_string();
        let auth_alive = self
            .auth_state
            .read()
            .ok()
            .and_then(|g| g.as_ref().map(|a| a.alive()))
            .unwrap_or(false);
        serde_json::json!({
            "ok": ok,
            "error": err,
            "running": running,
            "port": port,
            "url": url,
            "ip": self.current_ip(),
            "alias": self.server.as_ref().and_then(|s| s.alias.clone()),
            "hits": hits,
            "uptime": uptime,
            "status": self.status,
            "config": {
                "port": self.port,
                "ip": self.sel_ip,
                "read_only": self.read_only,
                "live": self.live,
                "auth": self.auth_enabled,
                "auth_ttl": self.auth_ttl as u8,
                "upload": self.upload_enabled,
                "inbox": self.inbox.to_string_lossy(),
            },
            "addrs": self.addrs.iter().map(|a| serde_json::json!({"ip": a.ip, "label": a.label})).collect::<Vec<_>>(),
            "sites": sites,
            "recent": self.recent,
            "inbox_files": inbox_files,
            "inbox_dir": self.inbox.to_string_lossy(),
            "upload_seq": self.upload_seq.load(Ordering::Relaxed),
            "last_upload": self.last_upload.lock().map(|s| s.clone()).unwrap_or_default(),
            "log_file": log_file,
            "logs": logs,
            "devices": devices,
            "pin": self.pin,
            "auth_alive": auth_alive,
            "auth_label": match self.auth_ttl { TtlKind::ThisTime => "仅本次", TtlKind::Hour => "1 小时", TtlKind::Today => "今天" },
        })
    }

    fn command(&mut self, req: &serde_json::Value) -> serde_json::Value {
        let cmd = req.get("cmd").and_then(|x| x.as_str()).unwrap_or("state");
        match cmd {
            "start" => self.start(),
            "stop" => self.stop(),
            "add" => {
                if let Some(p) = req.get("path").and_then(|x| x.as_str()) {
                    self.add_path(PathBuf::from(p));
                }
            }
            "remove" => {
                if let Some(i) = req.get("index").and_then(|x| x.as_u64()) {
                    let i = i as usize;
                    if i < self.sites.len() {
                        self.sites.remove(i);
                        self.save_cfg();
                        self.restart_if_running();
                        self.status = "已移除站点".to_string();
                    }
                }
            }
            "config" => {
                if let Some(v) = req.get("config") {
                    self.apply_config(v);
                }
            }
            "regen" => {
                self.pin = format!("{:06}", fastrand::u32(0..1_000_000));
                if let Ok(mut g) = self.auth_state.write() {
                    if let Some(a) = g.as_mut() {
                        let (exp, label) = ttl_expiry(self.auth_ttl as u8);
                        a.pin = self.pin.clone();
                        a.expires = exp;
                        a.label = label;
                    }
                }
                self.save_cfg();
                self.status = "已重新生成口令".to_string();
            }
            "clear_logs" => {
                if let Ok(mut v) = self.sink.lock() {
                    v.clear();
                }
            }
            "clear_stats" => {
                if let Ok(mut m) = self.stats.lock() {
                    m.clear();
                }
            }
            "refresh_ip" => {
                self.addrs = collect_addrs();
                self.sel_ip = self.sel_ip.min(self.addrs.len().saturating_sub(1));
                self.status = "已刷新网卡".to_string();
            }
            "rename_site" => {
                let i = req.get("index").and_then(|x| x.as_u64()).unwrap_or(9999) as usize;
                let name = req.get("name").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
                if i < self.sites.len() && !name.is_empty() {
                    self.sites[i].name = name;
                    self.save_cfg();
                    self.restart_if_running();
                    self.status = "已重命名站点".to_string();
                }
            }
            "move_site" => {
                // dir = -1 上移 / +1 下移；改变顺序即改变 /s1../s8 编号
                let i = req.get("index").and_then(|x| x.as_u64()).unwrap_or(9999) as usize;
                let dir = req.get("dir").and_then(|x| x.as_i64()).unwrap_or(0);
                let j = if dir < 0 { i.wrapping_sub(1) } else if dir > 0 { i + 1 } else { usize::MAX };
                if i < self.sites.len() && j < self.sites.len() {
                    self.sites.swap(i, j);
                    self.save_cfg();
                    self.restart_if_running();
                    self.status = "已调整站点顺序".to_string();
                }
            }
            "inbox_delete" => {
                let name = req.get("name").and_then(|x| x.as_str()).unwrap_or("");
                if !name.is_empty() && !name.contains('/') && !name.contains('\\') && name != ".." {
                    let _ = std::fs::remove_file(self.inbox.join(name));
                    let _ = std::fs::remove_dir_all(self.inbox.join(name));
                    self.status = "已删除收件文件".to_string();
                }
            }
            "inbox_clear" => {
                if let Ok(rd) = std::fs::read_dir(&self.inbox) {
                    for e in rd.flatten() {
                        if e.path().is_dir() {
                            let _ = std::fs::remove_dir_all(e.path());
                        } else {
                            let _ = std::fs::remove_file(e.path());
                        }
                    }
                }
                self.status = "已清空收件箱".to_string();
            }
            "inbox_open" => {
                let _ = std::fs::create_dir_all(&self.inbox);
                let _ = std::process::Command::new("explorer").arg(self.inbox.as_os_str()).spawn();
            }
            "open_log_file" => {
                let text = self
                    .sink
                    .lock()
                    .map(|v| v.iter().map(|l| format!("{} [{:?}] {}\r\n", l.time, l.level, l.msg)).collect::<Vec<_>>().join(""))
                    .unwrap_or_default();
                let path = std::env::temp_dir().join("lanweb_server_log.txt");
                let _ = std::fs::write(&path, text);
                let _ = std::process::Command::new("notepad").arg(&path).spawn();
                self.status = "已打开日志文件".to_string();
            }
            _ => {}
        }
        self.snapshot(true, None)
    }
}

fn json_response(value: serde_json::Value) -> *mut std::ffi::c_char {
    let text = serde_json::to_string(&value).unwrap_or_else(|_| "{\"ok\":false,\"error\":\"json\"}".to_string());
    let c = std::ffi::CString::new(text).unwrap_or_else(|_| std::ffi::CString::new("{\"ok\":false}").unwrap());
    c.into_raw()
}

#[no_mangle]
pub extern "C" fn lanweb_create() -> *mut std::ffi::c_void {
    let b = Box::new(Mutex::new(Backend::new()));
    Box::into_raw(b) as *mut std::ffi::c_void
}

#[no_mangle]
pub extern "C" fn lanweb_destroy(handle: *mut std::ffi::c_void) {
    if handle.is_null() {
        return;
    }
    unsafe {
        drop(Box::from_raw(handle as *mut Mutex<Backend>));
    }
}

#[no_mangle]
pub extern "C" fn lanweb_call(handle: *mut std::ffi::c_void, request: *const std::ffi::c_char) -> *mut std::ffi::c_char {
    if handle.is_null() || request.is_null() {
        return json_response(serde_json::json!({"ok": false, "error": "handle"}));
    }
    let text = unsafe { std::ffi::CStr::from_ptr(request) }.to_string_lossy().to_string();
    let req: serde_json::Value = serde_json::from_str(&text).unwrap_or_else(|_| serde_json::json!({"cmd": "state"}));
    let backend = unsafe { &*(handle as *mut Mutex<Backend>) };
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        match backend.lock() {
            Ok(mut b) => b.command(&req),
            Err(_) => serde_json::json!({"ok": false, "error": "lock"}),
        }
    }));
    match result {
        Ok(v) => json_response(v),
        Err(_) => json_response(serde_json::json!({"ok": false, "error": "panic"})),
    }
}

#[no_mangle]
pub extern "C" fn lanweb_free(p: *mut std::ffi::c_char) {
    if p.is_null() {
        return;
    }
    unsafe {
        drop(std::ffi::CString::from_raw(p));
    }
}



