#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::collections::HashMap;
use std::io::{Read, Seek, SeekFrom, Write};
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant, UNIX_EPOCH};

use eframe::egui::{
    self, Color32, FontData, FontDefinitions, FontFamily, RichText, Rounding, Stroke, Vec2,
};
use notify::Watcher;

// ===================== 主题 =====================
// Windows 11 设置页配色：浅灰导航、白色内容卡片、蓝色强调色
const SIDEBAR_BG: Color32 = Color32::from_rgb(243, 243, 243);
const CONTENT_BG: Color32 = Color32::from_rgb(249, 249, 249);
const CARD_BG: Color32 = Color32::from_rgb(255, 255, 255);
const CARD_LINE: Color32 = Color32::from_rgb(229, 229, 229);
const BORDER_STRONG: Color32 = Color32::from_rgb(209, 209, 209);
const TEXT_MAIN: Color32 = Color32::from_rgb(26, 26, 26);
const TEXT_SUB: Color32 = Color32::from_rgb(96, 96, 96);
const TEXT_MUTED: Color32 = Color32::from_rgb(138, 138, 138);
const ACCENT: Color32 = Color32::from_rgb(0, 103, 192);
const ACCENT_TEXT: Color32 = Color32::from_rgb(0, 90, 158);
const ACCENT2: Color32 = Color32::from_rgb(0, 67, 124);
const OK_GREEN: Color32 = Color32::from_rgb(16, 124, 65);
const WARN_ORANGE: Color32 = Color32::from_rgb(157, 93, 0);
const PIN_COLOR: Color32 = Color32::from_rgb(157, 93, 0);
const DANGER: Color32 = Color32::from_rgb(196, 43, 28);
const INFO_BG: Color32 = Color32::from_rgb(240, 246, 252);
const SUBTLE_BG: Color32 = Color32::from_rgb(247, 247, 247);
// 兼容旧主题函数；新界面不再绘制渐变背景
const BG_TOP: Color32 = SIDEBAR_BG;
const BG_BOT: Color32 = SIDEBAR_BG;

// ===================== 日志 =====================
#[derive(Clone)]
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
    let text = std::fs::read_to_string(config_path()).unwrap_or_default();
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
}

impl Drop for RunningServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(d) = self.mdns.take() {
            let _ = d.shutdown();
        }
        self.watchers.clear();
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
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
<h1>上传文件到电脑</h1><p class="sub">文件会保存到发布者指定的接收目录</p>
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
  if(!files.length) return; var fd=new FormData();
  files.forEach(function(f){fd.append('file',f, f.name);});
  btn.disabled=true;btn.textContent='上传中…';
  fetch('/__upload',{method:'POST',body:fd}).then(function(r){return r.json();}).then(function(j){
    var html=''; (j.files||[]).forEach(function(n){html+='<div class="item"><span>'+n+'</span><span class="ok">已保存</span></div>';});
    (j.errors||[]).forEach(function(n){html+='<div class="item"><span>'+n+'</span><span class="bad">失败</span></div>';});
    document.getElementById('list').innerHTML=html;
    btn.textContent='上传完成'; btn.style.display='none'; files=[];
    drop.querySelector('b').textContent='点这里选择文件';
  }).catch(function(){btn.disabled=false;btn.textContent='重试';});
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

fn route(mut req: tiny_http::Request, ctx: &ServerCtx) {
    let ip = req
        .remote_addr()
        .map(|a| a.ip().to_string())
        .unwrap_or_else(|| "unknown".to_string());
    let method = req.method().as_str().to_string();
    let info = extract_req(&req);
    let short_ua: String = info.ua.chars().take(46).collect();
    record_stat(&ctx.stats, &ip, &short_ua);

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
            respond(req, Resp::json_status(401, format!("{{\"ok\":false,\"error\":\"{}\"}}", reason)));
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
        "version": env!("CARGO_PKG_VERSION"),
        "readOnly": ctx.read_only,
        "upload": ctx.upload_dir.is_some(),
        "multi": ctx.mounts.len() > 1,
        "sites": sites_json(ctx)
    })
    .to_string()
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

    if path == "/__api/info" {
        return Resp::json(api_info(ctx));
    }
    if path == "/__api/list" {
        return api_list(ctx, info);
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

    Ok(RunningServer { stop, hits, port, alias, watchers, mdns: daemon, thread: Some(thread) })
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

// ===================== 二维码 =====================
fn qr_texture(ctx: &egui::Context, text: &str, px: usize) -> Option<egui::TextureHandle> {
    let code = qrcode::QrCode::with_error_correction_level(text.as_bytes(), qrcode::EcLevel::M).ok()?;
    let modules = code.width();
    let quiet = 2usize;
    let total = modules + quiet * 2;
    let scale = (px / total).max(1);
    let side = total * scale;
    let mut pixels = vec![Color32::from_rgb(247, 249, 255); side * side];
    let colors = code.to_colors();
    for y in 0..modules {
        for x in 0..modules {
            if colors[y * modules + x] == qrcode::types::Color::Dark {
                let ox = (x + quiet) * scale;
                let oy = (y + quiet) * scale;
                for dy in 0..scale {
                    for dx in 0..scale {
                        pixels[(oy + dy) * side + ox + dx] = Color32::from_rgb(18, 22, 34);
                    }
                }
            }
        }
    }
    let image = egui::ColorImage { size: [side, side], pixels };
    Some(ctx.load_texture("qr", image, egui::TextureOptions::NEAREST))
}

// ===================== 绘制工具 =====================
fn gradient_bg(painter: &egui::Painter, rect: egui::Rect) {
    let mut mesh = egui::Mesh::default();
    mesh.vertices.push(egui::epaint::Vertex { pos: rect.left_top(), uv: egui::Pos2::ZERO, color: BG_TOP });
    mesh.vertices.push(egui::epaint::Vertex {
        pos: rect.right_top(),
        uv: egui::Pos2::ZERO,
        color: Color32::from_rgb(18, 20, 32),
    });
    mesh.vertices.push(egui::epaint::Vertex {
        pos: rect.left_bottom(),
        uv: egui::Pos2::ZERO,
        color: Color32::from_rgb(12, 13, 20),
    });
    mesh.vertices.push(egui::epaint::Vertex { pos: rect.right_bottom(), uv: egui::Pos2::ZERO, color: BG_BOT });
    mesh.add_triangle(0, 1, 2);
    mesh.add_triangle(1, 3, 2);
    painter.add(egui::Shape::mesh(mesh));
}

fn glow_blob(painter: &egui::Painter, center: egui::Pos2, radius: f32, color: Color32) {
    let mut mesh = egui::Mesh::default();
    let steps = 28;
    mesh.vertices.push(egui::epaint::Vertex { pos: center, uv: egui::Pos2::ZERO, color });
    let transparent = Color32::from_rgba_unmultiplied(color.r(), color.g(), color.b(), 0);
    for i in 0..=steps {
        let a = i as f32 / steps as f32 * std::f32::consts::TAU;
        mesh.vertices.push(egui::epaint::Vertex {
            pos: center + Vec2::new(a.cos(), a.sin()) * radius,
            uv: egui::Pos2::ZERO,
            color: transparent,
        });
    }
    for i in 0..steps {
        mesh.add_triangle(0, (i + 1) as u32, (i + 2) as u32);
    }
    painter.add(egui::Shape::mesh(mesh));
}

fn install_fonts(ctx: &egui::Context) {
    let mut fonts = FontDefinitions::default();
    let mut loaded = false;

    // Windows 11 的界面字体；中文交给系统字体补字
    if let Ok(bytes) = std::fs::read("C:\\Windows\\Fonts\\segoeui.ttf") {
        fonts.font_data.insert("segoe".to_string(), FontData::from_owned(bytes));
        fonts
            .families
            .entry(FontFamily::Proportional)
            .or_default()
            .insert(0, "segoe".to_string());
        loaded = true;
    }
    for path in [
        "C:\\Windows\\Fonts\\msyh.ttc",
        "C:\\Windows\\Fonts\\Deng.ttf",
        "C:\\Windows\\Fonts\\simhei.ttf",
        "C:\\Windows\\Fonts\\simsun.ttc",
    ] {
        if let Ok(bytes) = std::fs::read(path) {
            let key = "cjk".to_string();
            fonts.font_data.insert(key.clone(), FontData::from_owned(bytes));
            let family = fonts.families.entry(FontFamily::Proportional).or_default();
            let insert_at = if loaded { 1 } else { 0 };
            family.insert(insert_at, key.clone());
            fonts.families.entry(FontFamily::Monospace).or_default().push(key);
            loaded = true;
            break;
        }
    }
    if loaded {
        ctx.set_fonts(fonts);
    }
}

struct Theme;
impl Theme {
    fn apply(ctx: &egui::Context) {
        let mut style = (*ctx.style()).clone();
        let mut visuals = egui::Visuals::light();
        visuals.override_text_color = Some(TEXT_MAIN);
        visuals.panel_fill = CONTENT_BG;
        visuals.window_fill = CARD_BG;
        visuals.extreme_bg_color = Color32::WHITE;
        visuals.faint_bg_color = SUBTLE_BG;
        visuals.widgets.noninteractive.bg_fill = CARD_BG;
        visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0_f32, CARD_LINE);
        visuals.widgets.inactive.bg_fill = CARD_BG;
        visuals.widgets.inactive.bg_stroke = Stroke::new(1.0_f32, BORDER_STRONG);
        visuals.widgets.inactive.rounding = Rounding::same(4.0);
        visuals.widgets.hovered.bg_fill = Color32::from_rgb(245, 245, 245);
        visuals.widgets.hovered.bg_stroke = Stroke::new(1.0_f32, BORDER_STRONG);
        visuals.widgets.hovered.rounding = Rounding::same(4.0);
        visuals.widgets.active.bg_fill = Color32::from_rgb(235, 235, 235);
        visuals.widgets.active.bg_stroke = Stroke::new(1.0_f32, BORDER_STRONG);
        visuals.widgets.active.rounding = Rounding::same(4.0);
        visuals.selection.bg_fill = ACCENT;
        visuals.selection.stroke = Stroke::new(1.0_f32, Color32::WHITE);
        visuals.hyperlink_color = ACCENT;
        visuals.window_rounding = Rounding::same(8.0);
        visuals.menu_rounding = Rounding::same(8.0);
        visuals.window_shadow = egui::epaint::Shadow {
            offset: Vec2::new(0.0, 4.0),
            blur: 14.0,
            spread: 0.0,
            color: Color32::from_black_alpha(24),
        };
        style.visuals = visuals;
        style.spacing.item_spacing = Vec2::new(8.0, 8.0);
        style.spacing.button_padding = Vec2::new(12.0, 6.0);
        ctx.set_style(style);
    }
}

fn card_frame() -> egui::Frame {
    egui::Frame::none()
        .fill(CARD_BG)
        .rounding(Rounding::same(8.0))
        .stroke(Stroke::new(1.0_f32, CARD_LINE))
        .inner_margin(egui::Margin::same(20.0))
        .shadow(egui::epaint::Shadow {
            offset: Vec2::new(0.0, 2.0),
            blur: 6.0,
            spread: 0.0,
            color: Color32::from_black_alpha(12),
        })
}

fn section_title(ui: &mut egui::Ui, title: &str) {
    ui.label(RichText::new(title).size(14.0).strong().color(TEXT_MAIN));
}

fn small_button(text: &str) -> egui::Button<'static> {
    egui::Button::new(RichText::new(text.to_string()).size(12.0).color(TEXT_MAIN))
        .fill(CARD_BG)
        .stroke(Stroke::new(1.0_f32, BORDER_STRONG))
        .rounding(Rounding::same(4.0))
        .min_size(Vec2::new(0.0, 30.0))
}

fn primary_button(text: &str) -> egui::Button<'static> {
    egui::Button::new(RichText::new(text.to_string()).size(12.5).color(Color32::WHITE))
        .fill(ACCENT)
        .stroke(Stroke::NONE)
        .rounding(Rounding::same(4.0))
        .min_size(Vec2::new(0.0, 32.0))
}

fn danger_button(text: &str) -> egui::Button<'static> {
    egui::Button::new(RichText::new(text.to_string()).size(12.5).color(DANGER))
        .fill(CARD_BG)
        .stroke(Stroke::new(1.0_f32, Color32::from_rgb(232, 170, 164)))
        .rounding(Rounding::same(4.0))
        .min_size(Vec2::new(0.0, 32.0))
}

fn toggle_switch(ui: &mut egui::Ui, on: &mut bool) -> egui::Response {
    let (rect, mut resp) = ui.allocate_exact_size(Vec2::new(40.0, 20.0), egui::Sense::click());
    if resp.clicked() {
        *on = !*on;
        resp.mark_changed();
    }
    let bg = if *on { ACCENT } else { Color32::from_rgb(138, 138, 138) };
    ui.painter().rect_filled(rect, Rounding::same(10.0), bg);
    let cx = if *on { rect.right() - 10.0 } else { rect.left() + 10.0 };
    ui.painter()
        .circle_filled(egui::pos2(cx, rect.center().y), 7.0, Color32::WHITE);
    resp
}

fn draw_app_logo(ui: &mut egui::Ui, size: f32) {
    let (rect, _) = ui.allocate_exact_size(Vec2::splat(size), egui::Sense::hover());
    let painter = ui.painter();
    painter.rect_filled(rect, Rounding::same(size * 0.24), ACCENT);
    let c = rect.center();
    let white = Color32::WHITE;
    let stroke = Stroke::new(size * 0.055, white);
    painter.line_segment(
        [
            egui::pos2(c.x, c.y - size * 0.23),
            egui::pos2(c.x, c.y + size * 0.13),
        ],
        stroke,
    );
    painter.line_segment(
        [
            egui::pos2(c.x, c.y - size * 0.23),
            egui::pos2(c.x - size * 0.14, c.y - size * 0.09),
        ],
        stroke,
    );
    painter.line_segment(
        [
            egui::pos2(c.x, c.y - size * 0.23),
            egui::pos2(c.x + size * 0.14, c.y - size * 0.09),
        ],
        stroke,
    );
    painter.line_segment(
        [
            egui::pos2(c.x - size * 0.20, c.y + size * 0.20),
            egui::pos2(c.x + size * 0.20, c.y + size * 0.20),
        ],
        Stroke::new(size * 0.055, white),
    );
}

fn draw_nav_icon(painter: &egui::Painter, rect: egui::Rect, page: Page, color: Color32) {
    let stroke = Stroke::new(1.5_f32, color);
    match page {
        Page::Overview => {
            for (dx, dy) in [(0.0, 0.0), (9.0, 0.0), (0.0, 9.0), (9.0, 9.0)] {
                painter.rect_stroke(
                    egui::Rect::from_min_size(
                        rect.min + Vec2::new(dx + 1.0, dy),
                        Vec2::splat(6.0),
                    ),
                    Rounding::same(1.0),
                    stroke,
                );
            }
        }
        Page::Sites => {
            painter.rect_stroke(
                egui::Rect::from_min_size(
                    rect.min + Vec2::new(2.0, 6.0),
                    Vec2::new(14.0, 9.0),
                ),
                Rounding::same(1.5),
                stroke,
            );
            painter.line_segment(
                [
                    rect.min + Vec2::new(2.0, 6.0),
                    rect.min + Vec2::new(7.0, 3.0),
                ],
                stroke,
            );
            painter.line_segment(
                [
                    rect.min + Vec2::new(7.0, 3.0),
                    rect.min + Vec2::new(16.0, 3.0),
                ],
                stroke,
            );
        }
        Page::Service => {
            for (i, x) in [5.0_f32, 10.0, 15.0].iter().enumerate() {
                let y = rect.top() + 4.0 + i as f32 * 5.0;
                painter.line_segment(
                    [
                        egui::pos2(rect.left() + 2.0, y),
                        egui::pos2(rect.left() + 16.0, y),
                    ],
                    stroke,
                );
                painter.circle_filled(egui::pos2(rect.left() + x, y), 2.0, color);
            }
        }
        Page::Devices => {
            painter.rect_stroke(
                egui::Rect::from_min_size(
                    rect.min + Vec2::new(2.0, 3.0),
                    Vec2::new(14.0, 10.0),
                ),
                Rounding::same(1.5),
                stroke,
            );
            painter.line_segment(
                [
                    rect.min + Vec2::new(9.0, 13.0),
                    rect.min + Vec2::new(9.0, 16.0),
                ],
                stroke,
            );
            painter.line_segment(
                [
                    rect.min + Vec2::new(5.0, 16.0),
                    rect.min + Vec2::new(13.0, 16.0),
                ],
                stroke,
            );
        }
        Page::Logs => {
            painter.rect_stroke(
                egui::Rect::from_min_size(
                    rect.min + Vec2::new(3.0, 2.0),
                    Vec2::new(12.0, 14.0),
                ),
                Rounding::same(1.5),
                stroke,
            );
            for y in [7.0_f32, 10.0, 13.0] {
                painter.line_segment(
                    [
                        rect.min + Vec2::new(6.0, y),
                        rect.min + Vec2::new(12.0, y),
                    ],
                    stroke,
                );
            }
        }
    }
}

fn status_chip(ui: &mut egui::Ui, running: bool) {
    let (rect, _) = ui.allocate_exact_size(Vec2::new(86.0, 28.0), egui::Sense::hover());
    ui.painter().rect_filled(
        rect,
        Rounding::same(4.0),
        if running {
            Color32::from_rgb(232, 245, 233)
        } else {
            SUBTLE_BG
        },
    );
    ui.painter().circle_filled(
        egui::pos2(rect.left() + 14.0, rect.center().y),
        4.0,
        if running { OK_GREEN } else { TEXT_MUTED },
    );
    ui.painter().text(
        egui::pos2(rect.left() + 24.0, rect.center().y),
        egui::Align2::LEFT_CENTER,
        if running { "运行中" } else { "未启动" },
        egui::FontId::proportional(11.5),
        if running { OK_GREEN } else { TEXT_SUB },
    );
}

fn draw_status_icon(ui: &mut egui::Ui, size: f32, running: bool) {
    let (rect, _) = ui.allocate_exact_size(Vec2::splat(size), egui::Sense::hover());
    let bg = if running {
        Color32::from_rgb(232, 245, 233)
    } else {
        SUBTLE_BG
    };
    ui.painter().rect_filled(rect, Rounding::same(8.0), bg);
    let color = if running { OK_GREEN } else { TEXT_MUTED };
    let inner = egui::Rect::from_min_size(
        rect.min + Vec2::new(10.0, 9.0),
        Vec2::new(size - 20.0, size - 18.0),
    );
    ui.painter()
        .rect_stroke(inner, Rounding::same(2.0), Stroke::new(1.6_f32, color));
    let mid = inner.center().y;
    ui.painter().line_segment(
        [
            egui::pos2(inner.left() + 4.0, mid),
            egui::pos2(inner.right() - 4.0, mid),
        ],
        Stroke::new(1.2_f32, color),
    );
    ui.painter()
        .circle_filled(egui::pos2(inner.left() + 6.0, inner.top() + 5.0), 1.8, color);
    ui.painter()
        .circle_filled(egui::pos2(inner.left() + 6.0, inner.bottom() - 5.0), 1.8, color);
}

fn draw_file_icon(ui: &mut egui::Ui, size: f32, dir: bool, alive: bool) {
    let (rect, _) = ui.allocate_exact_size(Vec2::splat(size), egui::Sense::hover());
    let color = if alive { ACCENT } else { WARN_ORANGE };
    let fill = Color32::from_rgb(240, 246, 252);
    let body = egui::Rect::from_min_size(
        rect.min + Vec2::new(3.0, 5.0),
        Vec2::new(size - 6.0, size - 10.0),
    );
    if dir {
        ui.painter().rect_filled(body, Rounding::same(3.0), fill);
        ui.painter()
            .rect_stroke(body, Rounding::same(3.0), Stroke::new(1.2_f32, color));
        ui.painter().line_segment(
            [
                egui::pos2(body.left() + 1.0, body.top()),
                egui::pos2(body.left() + 7.0, body.top() - 3.0),
            ],
            Stroke::new(1.2_f32, color),
        );
    } else {
        ui.painter().rect_filled(body, Rounding::same(3.0), fill);
        ui.painter()
            .rect_stroke(body, Rounding::same(3.0), Stroke::new(1.2_f32, color));
        for i in 0..3 {
            let y = body.top() + 6.0 + i as f32 * 5.0;
            ui.painter().line_segment(
                [
                    egui::pos2(body.left() + 5.0, y),
                    egui::pos2(body.right() - 5.0, y),
                ],
                Stroke::new(1.0_f32, color),
            );
        }
    }
}

// ===================== 托盘 / 单实例 =====================
#[derive(Clone, Copy)]
enum TrayCmd {
    Stop,
}

struct TrayHandle {
    _icon: tray_icon::TrayIcon,
}

fn make_icon_rgba(size: u32) -> Vec<u8> {
    let mut data = Vec::with_capacity((size * size * 4) as usize);
    for y in 0..size {
        for x in 0..size {
            let fx = x as f32 / size as f32;
            let fy = y as f32 / size as f32;
            let cx = (fx - 0.5).abs() * 2.0;
            let cy = (fy - 0.5).abs() * 2.0;
            if cx >= 0.94 || cy >= 0.94 {
                data.extend_from_slice(&[0, 0, 0, 0]);
                continue;
            }
            let ax = (fx - 0.5).abs();
            let shaft = ax < 0.055 && (0.26..0.68).contains(&fy);
            let head = ax < 0.19 && (0.13..0.30).contains(&fy) && (fy - 0.13) > ax * 0.85;
            let base = ax < 0.25 && (0.68..0.76).contains(&fy);
            if shaft || head || base {
                data.extend_from_slice(&[255, 255, 255, 255]);
            } else {
                let r = (72.0 + fx * 56.0) as u8;
                let g = (128.0 + fy * 30.0) as u8;
                data.extend_from_slice(&[r, g, 255, 255]);
            }
        }
    }
    data
}

fn build_tray(
    ctx: egui::Context,
    cmd_tx: Arc<Mutex<Vec<TrayCmd>>>,
    quit: Arc<AtomicBool>,
    url: Arc<Mutex<Option<String>>>,
) -> Option<TrayHandle> {
    let show = muda::MenuItem::with_id("show", "显示窗口", true, None);
    let open = muda::MenuItem::with_id("open", "打开页面", true, None);
    let stop = muda::MenuItem::with_id("stop", "停止服务", true, None);
    let quit_item = muda::MenuItem::with_id("quit", "退出", true, None);
    let menu = muda::Menu::with_items(&[
        &show as &dyn muda::IsMenuItem,
        &open as &dyn muda::IsMenuItem,
        &stop as &dyn muda::IsMenuItem,
        &quit_item as &dyn muda::IsMenuItem,
    ])
    .ok()?;
    let icon = tray_icon::Icon::from_rgba(make_icon_rgba(32), 32, 32).ok()?;
    let tray = tray_icon::TrayIconBuilder::new()
        .with_menu(Box::new(menu))
        .with_tooltip("局域网文件服务")
        .with_icon(icon)
        .build()
        .ok()?;

    std::thread::spawn(move || loop {
        while let Ok(ev) = muda::MenuEvent::receiver().try_recv() {
            match ev.id.as_ref() {
                "show" => {
                    show_via_tray(&ctx);
                }
                "open" => {
                    if let Ok(u) = url.lock() {
                        if let Some(u) = u.as_ref() {
                            let _ = open::that(u.clone());
                        }
                    }
                }
                "stop" => {
                    if let Ok(mut q) = cmd_tx.lock() {
                        q.push(TrayCmd::Stop);
                    }
                    ctx.request_repaint();
                }
                "quit" => {
                    quit_via_tray(&ctx, &quit);
                }
                _ => {}
            }
        }
        while let Ok(ev) = tray_icon::TrayIconEvent::receiver().try_recv() {
            if let tray_icon::TrayIconEvent::Click { button: tray_icon::MouseButton::Left, .. } = ev {
                show_via_tray(&ctx);
            }
        }
        std::thread::sleep(Duration::from_millis(120));
    });

    Some(TrayHandle { _icon: tray })
}

/// 托盘「显示窗口」/ 图标左键：窗口隐藏后系统不再派发重绘事件，
/// 单靠 egui 的 Visible 命令会一直积压；先用 Win32 恢复并置前，再同步 egui 状态。
fn show_via_tray(ctx: &egui::Context) {
    single::show_and_focus_own_window();
    ctx.send_viewport_cmd(egui::ViewportCommand::Visible(true));
    ctx.send_viewport_cmd(egui::ViewportCommand::Focus);
    ctx.request_repaint();
}

/// 托盘「退出」动作：窗口隐藏时系统不再派发重绘事件，Close 命令会一直积压；
/// 先用 Win32 恢复窗口让事件循环转起来，再关闭，update() 里另有 quit 兜底。
fn quit_via_tray(ctx: &egui::Context, quit: &Arc<AtomicBool>) {
    quit.store(true, Ordering::Relaxed);
    single::wake_own_window();
    ctx.send_viewport_cmd(egui::ViewportCommand::Visible(true));
    ctx.send_viewport_cmd(egui::ViewportCommand::Close);
    ctx.request_repaint();
}

// 单实例：命名互斥体 + 命名事件（不占端口，避免被系统保留端口影响）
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

    /// 从本进程内直接用 Win32 唤醒自己的窗口（隐藏时 winit 不派发重绘，
    /// egui 的 ViewportCommand 可能积压不执行，需要系统级 ShowWindow 兜底）
    pub fn wake_own_window() {
        let h = find_own_window();
        if !h.is_null() {
            unsafe { ShowWindow(h, 5) };
        }
    }

    /// 托盘「显示窗口」用：恢复（含最小化）并置前。
    /// 不能只发 egui 命令——窗口隐藏后事件循环停转，命令会一直积压。
    pub fn show_and_focus_own_window() -> bool {
        let h = find_own_window();
        if h.is_null() {
            return false;
        }
        unsafe {
            ShowWindow(h, 9); // SW_RESTORE：同时处理隐藏与最小化
            ShowWindow(h, 5); // SW_SHOW：确保可见
            SetForegroundWindow(h);
        }
        true
    }

    fn wide(s: &str) -> Vec<u16> {
        use std::os::windows::ffi::OsStrExt;
        std::ffi::OsStr::new(s).encode_wide().chain(Some(0)).collect()
    }

    fn mutex_name() -> Vec<u16> {
        let suffix = std::env::var("LAN_WEB_DEPLOY_INSTANCE").unwrap_or_default();
        wide(&format!("Local\\LanWebDeploy.SingleInstance.v2{}", suffix))
    }

    /// 返回 Some(句柄) = 首实例；None = 已有实例（已尝试唤醒）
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

// ===================== 应用 =====================
#[derive(Clone, Copy, PartialEq)]
enum TtlKind {
    ThisTime = 0,
    Hour = 1,
    Today = 2,
}

impl TtlKind {
    fn label(self) -> &'static str {
        match self {
            TtlKind::ThisTime => "仅本次",
            TtlKind::Hour => "1 小时",
            TtlKind::Today => "今天",
        }
    }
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
    label: String,
    ip: String,
}

fn collect_addrs() -> Vec<NetAddr> {
    let mut out = Vec::new();
    if let Ok(list) = local_ip_address::list_afinet_netifas() {
        for (name, ip) in list {
            if let IpAddr::V4(v4) = ip {
                if v4.is_loopback() || v4.is_link_local() || v4.is_unspecified() {
                    continue;
                }
                out.push(NetAddr { label: format!("{}  ·  {}", name, v4), ip: v4.to_string() });
            }
        }
    }
    out.sort_by(|a, b| {
        let pa = a.ip.starts_with("192.168.");
        let pb = b.ip.starts_with("192.168.");
        pb.cmp(&pa)
    });
    if out.is_empty() {
        out.push(NetAddr { label: "未检测到局域网地址 · 127.0.0.1".into(), ip: "127.0.0.1".into() });
    }
    out
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Page {
    Overview,
    Sites,
    Service,
    Devices,
    Logs,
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
    qr_cache: Option<(String, egui::TextureHandle)>,
    toast: Option<(String, Instant)>,
    cmd_rx: Arc<Mutex<Vec<TrayCmd>>>,
    quit: Arc<AtomicBool>,
    _tray: Option<TrayHandle>,
    url_shared: Arc<Mutex<Option<String>>>,
    pin_toast: Option<Instant>,
    show_settings: bool,
    page: Page,
}

fn parse_cli(app: &mut App) -> bool {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let mut autostart = false;
    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--path" | "-p" => {
                if let Some(p) = args.get(i + 1) {
                    app.add_path(PathBuf::from(p));
                    i += 1;
                }
            }
            "--port" => {
                if let Some(p) = args.get(i + 1) {
                    if let Ok(v) = p.parse::<u16>() {
                        app.port = v;
                    }
                    i += 1;
                }
            }
            "--pin" => {
                if let Some(p) = args.get(i + 1) {
                    let v: String = p.chars().filter(|c| c.is_ascii_digit()).collect();
                    if !v.is_empty() {
                        app.pin = v;
                        app.auth_enabled = true;
                    }
                    i += 1;
                }
            }
            "--autostart" | "-a" => autostart = true,
            "--settings" => {
                app.page = Page::Service;
                app.show_settings = true;
            }
            _ => {}
        }
        i += 1;
    }
    autostart
}

impl App {
    fn new(cc: &eframe::CreationContext<'_>) -> Self {
        install_fonts(&cc.egui_ctx);
        Theme::apply(&cc.egui_ctx);
        let cfg = load_config();
        let addrs = collect_addrs();
        let sel_ip = cfg.ip.min(addrs.len().saturating_sub(1));
        let sink: LogSink = Arc::new(Mutex::new(Vec::new()));
        push_log(&sink, Level::Ok, "程序已就绪");
        if addrs.len() <= 1 {
            push_log(&sink, Level::Warn, "未检测到局域网 IP，可能当前未联网");
        }
        let stats: Stats = Arc::new(Mutex::new(HashMap::new()));
        let cmd_rx = Arc::new(Mutex::new(Vec::new()));
        let quit = Arc::new(AtomicBool::new(false));
        let url_shared = Arc::new(Mutex::new(None));
        let tray = build_tray(cc.egui_ctx.clone(), cmd_rx.clone(), quit.clone(), url_shared.clone());
        if tray.is_some() {
            push_log(&sink, Level::Info, "托盘图标已就绪，关闭窗口不会退出");
        } else {
            push_log(&sink, Level::Warn, "托盘创建失败，关闭窗口将退出");
        }

        std::thread::spawn(single::publish_hwnd);

        let inbox = PathBuf::from(if cfg.inbox.is_empty() { default_inbox() } else { cfg.inbox.clone() });
        Self {
            sites: cfg.sites.clone(),
            recent: cfg.recent.clone(),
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
            stats,
            qr_cache: None,
            toast: None,
            cmd_rx,
            quit,
            _tray: tray,
            url_shared,
            pin_toast: None,
            show_settings: false,
            page: Page::Overview,
        }
    }
}

impl App {
    fn current_ip(&self) -> String {
        self.addrs.get(self.sel_ip).map(|a| a.ip.clone()).unwrap_or_else(|| "127.0.0.1".into())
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
        self.qr_cache = None;
        self.save_cfg();
        push_log(&self.sink, Level::Ok, format!("已添加站点：{}", path.display()));
    }

    fn pick_file(&mut self) {
        if let Some(p) = rfd::FileDialog::new()
            .add_filter("网页文件", &["html", "htm"])
            .set_title("选择要发布的 HTML 网页")
            .pick_file()
        {
            self.add_path(p);
        }
    }

    fn pick_folder(&mut self) {
        if let Some(p) = rfd::FileDialog::new().set_title("选择要发布的网站文件夹").pick_folder() {
            self.add_path(p);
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
        let ctx = Arc::new(ServerCtx {
            mounts,
            read_only: self.read_only,
            live: self.live,
            upload_dir,
            auth: self.auth_state.clone(),
            rev: Arc::new(AtomicU64::new(1)),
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
                self.qr_cache = None;
                self.notify("服务已启动");
                self.save_cfg();
            }
            Err(e) => {
                push_log(&self.sink, Level::Err, format!("启动失败：{}", e));
                self.notify("启动失败，请换端口");
            }
        }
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
        self.qr_cache = None;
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
        self.toast = Some((msg.to_string(), Instant::now()));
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
        if let Some(p) = rfd::FileDialog::new().set_file_name(default_name).save_file() {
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
                }
                Err(e) => push_log(&self.sink, Level::Err, format!("导出失败：{}", e)),
            }
        }
    }
}

// ===================== UI =====================
impl eframe::App for App {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        // 托盘「退出」兜底：只要 update 有机会跑，就立即停服并关闭，不依赖 close_requested
        if self.quit.load(Ordering::Relaxed) {
            self.stop();
            ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            return;
        }
        let cmds: Vec<TrayCmd> = self.cmd_rx.lock().map(|mut g| g.drain(..).collect()).unwrap_or_default();
        for c in cmds {
            match c {
                TrayCmd::Stop => self.stop(),
            }
        }
        if let Some(url) = self.access_url() {
            if let Ok(mut u) = self.url_shared.lock() {
                *u = Some(url);
            }
        }

        if ctx.input(|i| i.viewport().close_requested()) {
            if self.quit.load(Ordering::Relaxed) {
                self.stop();
            } else {
                ctx.send_viewport_cmd(egui::ViewportCommand::CancelClose);
                ctx.send_viewport_cmd(egui::ViewportCommand::Visible(false));
                self.notify("已隐藏到托盘，服务继续运行");
            }
        }

        let dropped = ctx.input(|i| i.raw.dropped_files.clone());
        if let Some(f) = dropped.first() {
            if let Some(p) = f.path.clone() {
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
        }

        if self.server.is_some() || self.toast.is_some() || self.pin_toast.is_some() {
            ctx.request_repaint_after(Duration::from_millis(500));
        }

        let screen = ctx.screen_rect();

        egui::SidePanel::left("windows_settings_nav")
            .resizable(false)
            .exact_width(260.0)
            .frame(
                egui::Frame::none()
                    .fill(SIDEBAR_BG)
                    .inner_margin(egui::Margin::symmetric(12.0, 14.0)),
            )
            .show(ctx, |ui| self.sidebar(ui));

        egui::CentralPanel::default()
            .frame(
                egui::Frame::none()
                    .fill(CONTENT_BG)
                    .inner_margin(egui::Margin::symmetric(30.0, 20.0)),
            )
            .show(ctx, |ui| {
                egui::ScrollArea::vertical()
                    .id_salt(format!("page-{:?}", self.page))
                    .auto_shrink([false, false])
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        match self.page {
                            Page::Overview => self.page_overview(ui),
                            Page::Sites => self.page_sites(ui),
                            Page::Service => self.page_service(ui),
                            Page::Devices => self.page_devices(ui),
                            Page::Logs => self.page_logs(ui),
                        }
                    });
            });

        if let Some((msg, at)) = self.toast.clone() {
            if at.elapsed() < Duration::from_secs(2) {
                let p = ctx.layer_painter(egui::LayerId::new(
                    egui::Order::Foreground,
                    egui::Id::new("toast_layer"),
                ));
                let text = msg.clone();
                let galley = ctx.fonts(|f| f.layout_no_wrap(text, egui::FontId::proportional(13.0), TEXT_MAIN));
                let size = Vec2::new(galley.size().x + 34.0, 36.0);
                let rect = egui::Rect::from_center_size(
                    egui::pos2(screen.center().x, screen.bottom() - 54.0),
                    size,
                );
                p.rect_filled(rect, Rounding::same(6.0), CARD_BG);
                p.rect_stroke(rect, Rounding::same(6.0), Stroke::new(1.0_f32, BORDER_STRONG));
                p.galley(rect.center() - galley.size() * 0.5, galley, TEXT_MAIN);
            } else {
                self.toast = None;
            }
        }
    }

    fn on_exit(&mut self, _gl: Option<&eframe::glow::Context>) {
        self.stop();
    }
}

impl App {
    // ===================== Windows 设置风格导航 =====================

    fn sidebar(&mut self, ui: &mut egui::Ui) {
        ui.add_space(4.0);
        ui.horizontal(|ui| {
            draw_app_logo(ui, 36.0);
            ui.add_space(4.0);
            ui.vertical(|ui| {
                ui.label(RichText::new("局域网文件服务").size(14.5).strong().color(TEXT_MAIN));
                ui.add_space(1.0);
                ui.label(RichText::new("LAN File Service").size(10.0).color(TEXT_MUTED));
            });
        });
        ui.add_space(22.0);

        self.nav_item(ui, Page::Overview, "概览");
        self.nav_item(ui, Page::Sites, "发布站点");
        self.nav_item(ui, Page::Service, "服务设置");
        self.nav_item(ui, Page::Devices, "访问设备");
        self.nav_item(ui, Page::Logs, "运行日志");

        ui.with_layout(egui::Layout::bottom_up(egui::Align::Min), |ui| {
            ui.add_space(4.0);
            ui.label(
                RichText::new(format!("v{}", env!("CARGO_PKG_VERSION")))
                    .size(10.0)
                    .color(TEXT_MUTED),
            );
            ui.add_space(6.0);
            let running = self.server.is_some();
            ui.horizontal(|ui| {
                let (dot, _) = ui.allocate_exact_size(Vec2::splat(8.0), egui::Sense::hover());
                ui.painter().circle_filled(
                    dot.center(),
                    3.5,
                    if running { OK_GREEN } else { Color32::from_rgb(138, 138, 138) },
                );
                ui.label(
                    RichText::new(if running { "服务运行中" } else { "服务未启动" })
                        .size(11.0)
                        .color(TEXT_SUB),
                );
            });
        });
    }

    fn nav_item(&mut self, ui: &mut egui::Ui, page: Page, title: &str) {
        let selected = self.page == page;
        let (rect, response) = ui.allocate_exact_size(
            Vec2::new(ui.available_width(), 40.0),
            egui::Sense::click(),
        );
        let response = response.on_hover_cursor(egui::CursorIcon::PointingHand);
        let fill = if selected {
            CARD_BG
        } else if response.hovered() {
            Color32::from_rgb(235, 235, 235)
        } else {
            Color32::TRANSPARENT
        };
        ui.painter().rect_filled(rect, Rounding::same(4.0), fill);
        if selected {
            ui.painter().rect_filled(
                egui::Rect::from_min_size(
                    rect.min + Vec2::new(0.0, 10.0),
                    Vec2::new(3.0, 20.0),
                ),
                Rounding::same(1.5),
                ACCENT,
            );
        }
        let icon_rect = egui::Rect::from_center_size(
            egui::pos2(rect.left() + 22.0, rect.center().y),
            Vec2::splat(18.0),
        );
        draw_nav_icon(
            ui.painter(),
            icon_rect,
            page,
            if selected { ACCENT } else { TEXT_SUB },
        );
        ui.painter().text(
            egui::pos2(rect.left() + 40.0, rect.center().y),
            egui::Align2::LEFT_CENTER,
            title,
            egui::FontId::proportional(14.0),
            if selected { TEXT_MAIN } else { TEXT_SUB },
        );
        if response.clicked() {
            self.page = page;
        }
        ui.add_space(2.0);
    }

    fn page_header(&mut self, ui: &mut egui::Ui, title: &str, subtitle: &str) {
        ui.horizontal(|ui| {
            ui.vertical(|ui| {
                ui.label(RichText::new(title).size(28.0).strong().color(TEXT_MAIN));
                ui.add_space(3.0);
                ui.label(RichText::new(subtitle).size(12.5).color(TEXT_SUB));
            });
            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                status_chip(ui, self.server.is_some());
                if self.page != Page::Service && ui.add(small_button("服务设置")).clicked() {
                    self.page = Page::Service;
                }
            });
        });
        ui.add_space(18.0);
    }

    // ===================== 概览 =====================

    fn page_overview(&mut self, ui: &mut egui::Ui) {
        self.page_header(ui, "概览", "服务状态、扫码入口和最近使用情况");
        self.status_card(ui);
        ui.add_space(12.0);

        if ui.available_width() > 720.0 {
            ui.columns(2, |cols| {
                self.qr_card(&mut cols[0]);
                self.overview_side_card(&mut cols[1]);
            });
        } else {
            self.qr_card(ui);
            ui.add_space(12.0);
            self.overview_side_card(ui);
        }
        ui.add_space(12.0);
        self.tips_card(ui);
    }

    fn status_card(&mut self, ui: &mut egui::Ui) {
        let running = self.server.is_some();
        let hits = self.server.as_ref().map(|s| s.hits.load(Ordering::Relaxed)).unwrap_or(0);
        let port = self.server.as_ref().map(|s| s.port).unwrap_or(self.port);
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                draw_status_icon(ui, 44.0, running);
                ui.add_space(10.0);
                ui.vertical(|ui| {
                    ui.label(RichText::new("服务状态").size(11.5).color(TEXT_MUTED));
                    ui.add_space(2.0);
                    ui.label(
                        RichText::new(if running { "正在运行" } else { "未启动" })
                            .size(20.0)
                            .strong()
                            .color(if running { OK_GREEN } else { TEXT_MAIN }),
                    );
                });
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    let button = if running {
                        danger_button("停止服务")
                    } else {
                        primary_button("启动服务")
                    };
                    if ui.add_sized([124.0, 34.0], button).clicked() {
                        if running {
                            self.stop();
                        } else {
                            self.start();
                        }
                    }
                });
            });
            ui.add_space(14.0);

            if running {
                let url = self.access_url().unwrap_or_else(|| {
                    format!("http://{}:{}/", self.current_ip(), port)
                });
                egui::Frame::none()
                    .fill(SUBTLE_BG)
                    .rounding(Rounding::same(4.0))
                    .stroke(Stroke::new(1.0_f32, CARD_LINE))
                    .inner_margin(egui::Margin::symmetric(10.0, 8.0))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.add(
                            egui::Label::new(
                                RichText::new(url.clone())
                                    .size(12.0)
                                    .color(ACCENT_TEXT)
                                    .monospace(),
                            )
                            .truncate(),
                        );
                    });
                ui.add_space(8.0);
                ui.horizontal(|ui| {
                    if ui.add_sized([104.0, 30.0], small_button("在浏览器打开")).clicked() {
                        let _ = open::that(url.clone());
                    }
                    if ui.add_sized([84.0, 30.0], small_button("复制链接")).clicked() {
                        ui.ctx().copy_text(url.clone());
                        self.notify("地址已复制");
                    }
                    ui.add_space(8.0);
                    stat_pill(ui, format!("已响应 {} 次", hits));
                    stat_pill(ui, format!("端口 {}", port));
                    if self.auth_enabled {
                        stat_pill(ui, "口令已开".to_string());
                    }
                    if self.upload_enabled {
                        stat_pill(ui, "可接收上传".to_string());
                    }
                });
            } else {
                egui::Frame::none()
                    .fill(INFO_BG)
                    .rounding(Rounding::same(4.0))
                    .stroke(Stroke::new(1.0_f32, Color32::from_rgb(198, 224, 245)))
                    .inner_margin(egui::Margin::symmetric(12.0, 9.0))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.label(
                            RichText::new("启动后同一 Wi-Fi 下的手机、平板都能访问；关闭窗口只是收进托盘，服务继续运行。")
                                .size(11.5)
                                .color(TEXT_SUB),
                        );
                    });
            }
        });
    }

    fn overview_side_card(&mut self, ui: &mut egui::Ui) {
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            section_title(ui, "快捷操作");
            ui.add_space(8.0);
            let width = ui.available_width();
            if ui.add_sized([width, 34.0], primary_button("添加 HTML 文件")).clicked() {
                self.pick_file();
            }
            ui.add_space(6.0);
            if ui.add_sized([width, 30.0], small_button("添加文件夹")).clicked() {
                self.pick_folder();
            }
            ui.add_space(6.0);
            if ui.add_sized([width, 30.0], small_button("打开服务设置")).clicked() {
                self.page = Page::Service;
            }
            ui.add_space(12.0);
            ui.separator();
            ui.add_space(10.0);
            section_title(ui, "最近站点");
            ui.add_space(6.0);
            if self.recent.is_empty() {
                ui.label(RichText::new("还没有最近记录").size(11.5).color(TEXT_SUB));
            } else {
                for r in self.recent.clone() {
                    let name = Path::new(&r)
                        .file_stem()
                        .map(|s| s.to_string_lossy().to_string())
                        .unwrap_or_else(|| r.clone());
                    if ui.add_sized([width, 28.0], small_button(&name)).clicked() {
                        self.add_path(PathBuf::from(r));
                    }
                    ui.add_space(4.0);
                }
            }
            ui.add_space(4.0);
            ui.label(
                RichText::new("也可以把网页或文件夹直接拖进窗口")
                    .size(10.5)
                    .color(TEXT_MUTED),
            );
        });
    }

    // ===================== 发布站点 =====================

    fn page_sites(&mut self, ui: &mut egui::Ui) {
        self.page_header(ui, "发布站点", "添加单个 HTML 文件或整个网站文件夹，最多 8 个站点");
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                section_title(ui, "已发布站点");
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.add(small_button("添加文件夹")).clicked() {
                        self.pick_folder();
                    }
                    if ui.add(small_button("添加 HTML")).clicked() {
                        self.pick_file();
                    }
                });
            });
            ui.add_space(8.0);

            if self.sites.is_empty() {
                egui::Frame::none()
                    .fill(SUBTLE_BG)
                    .rounding(Rounding::same(4.0))
                    .inner_margin(egui::Margin::symmetric(14.0, 22.0))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.label(
                            RichText::new("还没有站点 · 点右上角添加，或把网页拖进窗口")
                                .size(12.0)
                                .color(TEXT_SUB),
                        );
                    });
            } else {
                let mut remove: Option<usize> = None;
                let count = self.sites.len();
                for i in 0..count {
                    let site = self.sites[i].clone();
                    let path = PathBuf::from(&site.path);
                    let alive = path.exists();
                    ui.horizontal(|ui| {
                        draw_file_icon(ui, 30.0, path.is_dir(), alive);
                        let name_width = (ui.available_width() - 180.0).max(120.0);
                        ui.allocate_ui_with_layout(
                            Vec2::new(name_width, 42.0),
                            egui::Layout::top_down(egui::Align::Min),
                            |ui| {
                                ui.set_max_width(name_width);
                                ui.label(RichText::new(&site.name).size(13.5).color(TEXT_MAIN));
                                ui.add_space(2.0);
                                ui.add(
                                    egui::Label::new(
                                        RichText::new(site.path.clone())
                                            .size(10.5)
                                            .color(TEXT_MUTED),
                                    )
                                    .truncate(),
                                );
                            },
                        );
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            if ui.add(small_button("移除")).clicked() {
                                remove = Some(i);
                            }
                            ui.label(
                                RichText::new(if path.is_dir() { "文件夹" } else { "单页" })
                                    .size(10.5)
                                    .color(if alive { ACCENT } else { WARN_ORANGE }),
                            );
                        });
                    });
                    ui.add_space(6.0);
                    if i + 1 < count {
                        ui.separator();
                        ui.add_space(6.0);
                    }
                }
                if let Some(i) = remove {
                    self.sites.remove(i);
                    self.save_cfg();
                    self.restart_if_running();
                    push_log(&self.sink, Level::Info, "已移除站点");
                }
            }
            ui.add_space(10.0);
            ui.label(
                RichText::new("提示：拖入窗口也可以添加；单页站点只放行 HTML 直接引用的资源。")
                    .size(10.5)
                    .color(TEXT_MUTED),
            );
        });

        ui.add_space(12.0);
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            section_title(ui, "最近使用");
            ui.add_space(8.0);
            if self.recent.is_empty() {
                ui.label(RichText::new("还没有最近记录").size(11.5).color(TEXT_SUB));
            } else {
                ui.horizontal_wrapped(|ui| {
                    for r in self.recent.clone() {
                        let name = Path::new(&r)
                            .file_stem()
                            .map(|s| s.to_string_lossy().to_string())
                            .unwrap_or_else(|| r.clone());
                        if ui.add(small_button(&name)).clicked() {
                            self.add_path(PathBuf::from(r));
                        }
                    }
                });
            }
        });
    }

    // ===================== 服务设置 =====================

    fn page_service(&mut self, ui: &mut egui::Ui) {
        self.page_header(ui, "服务设置", "连接、安全和上传选项；修改后会自动重启服务生效");

        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            section_title(ui, "连接");
            ui.add_space(10.0);

            ui.horizontal(|ui| {
                ui.add_sized(
                    [96.0, 28.0],
                    egui::Label::new(RichText::new("端口").size(12.5).color(TEXT_MAIN)),
                );
                let mut port_txt = self.port.to_string();
                let response = egui::Frame::none()
                    .fill(Color32::WHITE)
                    .stroke(Stroke::new(1.0_f32, BORDER_STRONG))
                    .rounding(Rounding::same(4.0))
                    .inner_margin(egui::Margin::symmetric(6.0, 2.0))
                    .show(ui, |ui| {
                        ui.add_sized(
                            [108.0, 24.0],
                            egui::TextEdit::singleline(&mut port_txt)
                                .frame(false)
                                .horizontal_align(egui::Align::Center)
                                .char_limit(5),
                        )
                    })
                    .inner;
                if response.changed() {
                    if let Ok(v) = port_txt.trim().parse::<u16>() {
                        if v >= 1 {
                            self.port = v;
                            self.qr_cache = None;
                        }
                    }
                }
                ui.label(RichText::new("1–65535").size(10.5).color(TEXT_MUTED));
            });
            ui.add_space(6.0);
            ui.separator();
            ui.add_space(6.0);

            ui.horizontal(|ui| {
                ui.add_sized(
                    [96.0, 28.0],
                    egui::Label::new(RichText::new("访问 IP").size(12.5).color(TEXT_MAIN)),
                );
                let current = self
                    .addrs
                    .get(self.sel_ip)
                    .map(|a| a.ip.clone())
                    .unwrap_or_else(|| "未检测到".to_string());
                egui::ComboBox::from_id_salt("windows_ip_pick")
                    .selected_text(RichText::new(current).size(12.0))
                    .width(250.0)
                    .show_ui(ui, |ui| {
                        for (i, addr) in self.addrs.clone().iter().enumerate() {
                            if ui.selectable_label(self.sel_ip == i, addr.label.clone()).clicked() {
                                self.sel_ip = i;
                                self.qr_cache = None;
                            }
                        }
                    });
                if ui.add(small_button("刷新")).clicked() {
                    self.addrs = collect_addrs();
                    self.sel_ip = self.sel_ip.min(self.addrs.len().saturating_sub(1));
                    self.qr_cache = None;
                    push_log(&self.sink, Level::Info, "已刷新网卡");
                }
            });
            ui.add_space(4.0);
            ui.label(
                RichText::new("端口被占用时会自动顺延；访问 IP 一般选当前 Wi-Fi 网卡。")
                    .size(10.5)
                    .color(TEXT_MUTED),
            );
        });

        ui.add_space(12.0);
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            section_title(ui, "访问与保护");
            ui.add_space(2.0);

            let mut read_only = self.read_only;
            if setting_row(ui, "只读模式", "发布目录只读，访客可浏览下载、不可改动", &mut read_only) {
                self.read_only = read_only;
                self.save_cfg();
                self.restart_if_running();
            }
            let mut live = self.live;
            if setting_row(ui, "保存即刷新", "页面文件变动后，浏览器自动重载", &mut live) {
                self.live = live;
                self.save_cfg();
                self.restart_if_running();
            }

            let mut auth_on = self.auth_enabled;
            if setting_row(ui, "访问口令", "同网段陌生人需输入 6 位口令", &mut auth_on) {
                self.auth_enabled = auth_on;
                if auth_on && self.pin.is_empty() {
                    self.pin = format!("{:06}", fastrand::u32(0..1_000_000));
                }
                self.qr_cache = None;
                self.save_cfg();
                self.restart_if_running();
            }
            if self.auth_enabled {
                egui::Frame::none()
                    .fill(Color32::from_rgb(255, 249, 235))
                    .rounding(Rounding::same(4.0))
                    .stroke(Stroke::new(1.0_f32, Color32::from_rgb(240, 220, 176)))
                    .inner_margin(egui::Margin::symmetric(12.0, 10.0))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.horizontal(|ui| {
                            ui.label(RichText::new("当前口令").size(10.5).color(TEXT_SUB));
                            egui::Frame::none()
                                .fill(Color32::WHITE)
                                .rounding(Rounding::same(3.0))
                                .inner_margin(egui::Margin::symmetric(9.0, 4.0))
                                .show(ui, |ui| {
                                    ui.label(
                                        RichText::new(&self.pin)
                                            .size(15.0)
                                            .color(PIN_COLOR)
                                            .monospace(),
                                    );
                                });
                            if ui.add(small_button("换一个")).clicked() {
                                self.pin = format!("{:06}", fastrand::u32(0..1_000_000));
                                self.propagate_pin();
                                self.qr_cache = None;
                                self.pin_toast = Some(Instant::now());
                            }
                            egui::ComboBox::from_id_salt("windows_ttl")
                                .selected_text(RichText::new(self.auth_ttl.label()).size(11.5))
                                .width(96.0)
                                .show_ui(ui, |ui| {
                                    for k in [TtlKind::ThisTime, TtlKind::Hour, TtlKind::Today] {
                                        if ui.selectable_label(self.auth_ttl == k, k.label()).clicked() {
                                            self.auth_ttl = k;
                                            self.propagate_pin();
                                            self.save_cfg();
                                        }
                                    }
                                });
                            if let Some(t) = self.pin_toast {
                                if t.elapsed() < Duration::from_secs(2) {
                                    ui.label(RichText::new("已重新生成").size(11.0).color(OK_GREEN));
                                }
                            }
                        });
                        if let Ok(g) = self.auth_state.read() {
                            if let Some(a) = g.as_ref() {
                                if !a.alive() {
                                    ui.add_space(3.0);
                                    ui.label(
                                        RichText::new("口令已过期，点「换一个」或重启服务")
                                            .size(10.5)
                                            .color(WARN_ORANGE),
                                    );
                                }
                            }
                        }
                    });
                ui.add_space(6.0);
            }

            let mut upload = self.upload_enabled;
            if setting_row(ui, "允许上传", "网页右下角显示上传按钮，手机可传文件回电脑", &mut upload) {
                self.upload_enabled = upload;
                self.save_cfg();
                self.restart_if_running();
            }
            if self.upload_enabled {
                egui::Frame::none()
                    .fill(SUBTLE_BG)
                    .rounding(Rounding::same(4.0))
                    .inner_margin(egui::Margin::symmetric(12.0, 10.0))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.horizontal(|ui| {
                            ui.vertical(|ui| {
                                ui.label(RichText::new("接收目录").size(10.5).color(TEXT_MUTED));
                                ui.add_space(2.0);
                                ui.add(
                                    egui::Label::new(
                                        RichText::new(self.inbox.to_string_lossy().to_string())
                                            .size(11.0)
                                            .color(TEXT_SUB),
                                    )
                                    .truncate(),
                                );
                            });
                            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                if ui.add(small_button("打开")).clicked() {
                                    let _ = std::fs::create_dir_all(&self.inbox);
                                    let _ = open::that(self.inbox.clone());
                                }
                                if ui.add(small_button("选择")).clicked() {
                                    if let Some(p) =
                                        rfd::FileDialog::new().set_title("选择接收目录").pick_folder()
                                    {
                                        self.inbox = p;
                                        self.save_cfg();
                                        self.restart_if_running();
                                    }
                                }
                            });
                        });
                    });
            }
            ui.add_space(10.0);
            ui.separator();
            ui.add_space(8.0);
            ui.label(
                RichText::new("改动端口、IP 或开关后会自动重启服务使其生效。")
                    .size(10.5)
                    .color(TEXT_MUTED),
            );
        });
    }

    // ===================== 访问设备 / 日志 =====================

    fn page_devices(&mut self, ui: &mut egui::Ui) {
        self.page_header(ui, "访问设备", "查看通过局域网访问过本服务的设备");
        self.device_card(ui);
    }

    fn page_logs(&mut self, ui: &mut egui::Ui) {
        self.page_header(ui, "运行日志", "服务启动、访问和设备处理的最近记录");
        self.log_card(ui, 520.0);
    }
}

impl App {
    fn header(&mut self, ui: &mut egui::Ui) {
        ui.horizontal(|ui| {
            let (rect, _) = ui.allocate_exact_size(Vec2::new(44.0, 44.0), egui::Sense::hover());
            ui.painter().rect_filled(rect, Rounding::same(13.0), ACCENT);
            ui.painter().rect_filled(
                egui::Rect::from_min_size(rect.min + Vec2::new(17.0, 0.0), Vec2::new(27.0, 44.0)),
                Rounding { nw: 0.0, ne: 13.0, sw: 0.0, se: 13.0 },
                ACCENT2,
            );
            let c = rect.center();
            let white = Color32::WHITE;
            ui.painter().line_segment([c + Vec2::new(0.0, -12.0), c + Vec2::new(0.0, 5.0)], Stroke::new(2.1_f32, white));
            let mut head = egui::Mesh::default();
            head.vertices.push(egui::epaint::Vertex { pos: c + Vec2::new(0.0, -14.0), uv: egui::Pos2::ZERO, color: white });
            head.vertices.push(egui::epaint::Vertex { pos: c + Vec2::new(-5.5, -6.0), uv: egui::Pos2::ZERO, color: white });
            head.vertices.push(egui::epaint::Vertex { pos: c + Vec2::new(5.5, -6.0), uv: egui::Pos2::ZERO, color: white });
            head.add_triangle(0, 1, 2);
            ui.painter().add(egui::Shape::mesh(head));
            ui.painter().line_segment([c + Vec2::new(-8.5, 8.5), c + Vec2::new(8.5, 8.5)], Stroke::new(2.1_f32, white));
            ui.painter().line_segment([c + Vec2::new(-8.5, 8.5), c + Vec2::new(-8.5, 4.5)], Stroke::new(2.1_f32, white));
            ui.painter().line_segment([c + Vec2::new(8.5, 8.5), c + Vec2::new(8.5, 4.5)], Stroke::new(2.1_f32, white));

            ui.add_space(2.0);
            ui.vertical(|ui| {
                ui.horizontal(|ui| {
                    ui.label(RichText::new("局域网文件服务").size(21.0).color(TEXT_MAIN));
                    egui::Frame::none()
                        .fill(Color32::from_rgb(36, 44, 64))
                        .rounding(Rounding::same(6.0))
                        .inner_margin(egui::Margin::symmetric(7.0, 2.0))
                        .show(ui, |ui| {
                            ui.label(RichText::new(concat!("v", env!("CARGO_PKG_VERSION"))).size(11.0).color(ACCENT));
                        });
                });
                ui.label(RichText::new("多站点 · 扫码访问 · 保存即刷新 · 口令保护").size(12.0).color(TEXT_SUB));
            });

            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                let gear = egui::Button::new(RichText::new("⚙ 服务设置").size(12.5).color(TEXT_MAIN))
                    .fill(Color32::from_rgb(32, 36, 50))
                    .stroke(Stroke::new(1.0_f32, Color32::from_rgb(52, 58, 76)))
                    .rounding(Rounding::same(10.0))
                    .min_size(Vec2::new(0.0, 32.0));
                if ui.add(gear).clicked() {
                    self.show_settings = !self.show_settings;
                }
                let running = self.server.is_some();
                let (text, dot) = if running { ("运行中", OK_GREEN) } else { ("未启动", Color32::from_rgb(110, 118, 138)) };
                let (rect, _) = ui.allocate_exact_size(Vec2::new(88.0, 30.0), egui::Sense::hover());
                ui.painter().rect_filled(
                    rect,
                    Rounding::same(15.0),
                    if running { Color32::from_rgb(20, 52, 40) } else { Color32::from_rgb(26, 29, 40) },
                );
                ui.painter().rect_stroke(
                    rect,
                    Rounding::same(15.0),
                    Stroke::new(
                        1.0_f32,
                        if running { Color32::from_rgb(38, 92, 68) } else { CARD_LINE },
                    ),
                );
                let pulse = if running {
                    let t = ui.input(|i| i.time) as f32;
                    0.55 + 0.45 * (t * 2.2).sin().abs()
                } else {
                    1.0
                };
                let dc = egui::pos2(rect.left() + 19.0, rect.center().y);
                ui.painter().circle_filled(
                    dc,
                    7.0,
                    Color32::from_rgba_unmultiplied(dot.r(), dot.g(), dot.b(), (60.0 * pulse) as u8),
                );
                ui.painter().circle_filled(dc, 4.0, dot);
                ui.painter().text(
                    egui::pos2(rect.left() + 33.0, rect.center().y),
                    egui::Align2::LEFT_CENTER,
                    text,
                    egui::FontId::proportional(13.0),
                    if running { OK_GREEN } else { TEXT_SUB },
                );
            });
        });
    }

    fn site_card(&mut self, ui: &mut egui::Ui) {
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                section_title(ui, "发布站点");
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.add(small_button("添加文件夹")).clicked() {
                        self.pick_folder();
                    }
                    if ui.add(small_button("添加 HTML")).clicked() {
                        self.pick_file();
                    }
                });
            });
            ui.add_space(6.0);
            if self.sites.is_empty() {
                egui::Frame::none()
                    .fill(Color32::from_rgb(17, 19, 27))
                    .rounding(Rounding::same(10.0))
                    .inner_margin(egui::Margin::symmetric(12.0, 16.0))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.label(RichText::new("还没有站点 · 点右上角添加，或把网页拖进窗口").size(12.0).color(TEXT_SUB));
                    });
            }
            let mut remove: Option<usize> = None;
            egui::ScrollArea::vertical().id_salt("sites").max_height(150.0).auto_shrink([false, true]).show(ui, |ui| {
                for i in 0..self.sites.len() {
                    let s = self.sites[i].clone();
                    let p = PathBuf::from(&s.path);
                    let alive = p.exists();
                    egui::Frame::none()
                        .fill(Color32::from_rgb(20, 23, 32))
                        .rounding(Rounding::same(10.0))
                        .stroke(Stroke::new(1.0_f32, Color32::from_rgb(38, 43, 58)))
                        .inner_margin(egui::Margin::symmetric(10.0, 8.0))
                        .show(ui, |ui| {
                            ui.set_width(ui.available_width());
                            ui.horizontal(|ui| {
                                let (dot, _) = ui.allocate_exact_size(Vec2::splat(8.0), egui::Sense::hover());
                                ui.painter().circle_filled(dot.center(), 3.5, if alive { OK_GREEN } else { WARN_ORANGE });
                                ui.label(RichText::new(format!("{}", i + 1)).size(10.0).color(TEXT_SUB));
                                ui.label(RichText::new(&s.name).size(12.5).color(TEXT_MAIN));
                                ui.label(RichText::new(if p.is_dir() { "文件夹" } else { "单页" }).size(10.0).color(ACCENT));
                                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                    if ui.add(small_button("移除")).clicked() {
                                        remove = Some(i);
                                    }
                                    ui.add(egui::Label::new(RichText::new(s.path.clone()).size(10.5).color(TEXT_SUB)).truncate());
                                });
                            });
                        });
                    ui.add_space(6.0);
                }
            });
            if let Some(i) = remove {
                self.sites.remove(i);
                self.save_cfg();
                self.restart_if_running();
                push_log(&self.sink, Level::Info, "已移除站点");
            }
            if !self.recent.is_empty() {
                ui.add_space(4.0);
                ui.horizontal_wrapped(|ui| {
                    ui.label(RichText::new("最近").size(11.0).color(TEXT_SUB));
                    for r in self.recent.clone() {
                        let name = Path::new(&r)
                            .file_stem()
                            .map(|s| s.to_string_lossy().to_string())
                            .unwrap_or_else(|| r.clone());
                        if ui.add(small_button(&name)).clicked() {
                            self.add_path(PathBuf::from(r));
                        }
                    }
                });
            }
        });
    }

    fn control_card(&mut self, ui: &mut egui::Ui) {
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            let running = self.server.is_some();
            let label = if running { "停止服务" } else { "启动局域网服务" };
            let btn = egui::Button::new(RichText::new(label).size(15.0).color(Color32::WHITE))
                .fill(if running { Color32::from_rgb(180, 64, 74) } else { ACCENT })
                .stroke(Stroke::NONE)
                .rounding(Rounding::same(12.0))
                .min_size(Vec2::new(ui.available_width(), 44.0));
            if ui.add(btn).clicked() {
                if running {
                    self.stop();
                } else {
                    self.start();
                }
            }
            ui.add_space(4.0);
            let hint = if running {
                "关闭窗口只是收进托盘，服务继续运行"
            } else {
                "启动后同一 Wi-Fi 下的手机、平板都能访问"
            };
            ui.label(RichText::new(hint).size(10.5).color(TEXT_SUB));
        });
    }

    fn settings_window(&mut self, ctx: &egui::Context) {
        if !self.show_settings {
            return;
        }
        let mut open = self.show_settings;
        egui::Window::new(RichText::new("⚙ 服务设置").size(15.0).color(TEXT_MAIN))
            .open(&mut open)
            .collapsible(false)
            .resizable(false)
            .anchor(egui::Align2::CENTER_CENTER, [0.0, -20.0])
            .frame(
                egui::Frame::none()
                    .fill(CARD_BG)
                    .rounding(Rounding::same(16.0))
                    .stroke(Stroke::new(1.0_f32, CARD_LINE))
                    .inner_margin(egui::Margin::same(18.0))
                    .shadow(egui::epaint::Shadow {
                        offset: Vec2::new(0.0, 10.0),
                        blur: 30.0,
                        spread: 0.0,
                        color: Color32::from_black_alpha(110),
                    }),
            )
            .show(ctx, |ui| {
                ui.set_min_width(420.0);
                ui.set_max_width(440.0);

            ui.horizontal(|ui| {
                ui.label(RichText::new("端口").size(12.5).color(TEXT_SUB));
                let mut port_txt = self.port.to_string();
                let resp = ui.add_sized(
                    [70.0, 28.0],
                    egui::TextEdit::singleline(&mut port_txt).horizontal_align(egui::Align::Center).char_limit(5),
                );
                if resp.changed() {
                    if let Ok(v) = port_txt.trim().parse::<u16>() {
                        if v >= 1 {
                            self.port = v;
                            self.qr_cache = None;
                        }
                    }
                }
                ui.add_space(6.0);
                ui.label(RichText::new("访问 IP").size(12.5).color(TEXT_SUB));
                let current = self.addrs.get(self.sel_ip).map(|a| a.ip.clone()).unwrap_or_default();
                egui::ComboBox::from_id_salt("ip_pick")
                    .selected_text(RichText::new(current).size(12.0))
                    .width((ui.available_width() - 4.0).max(110.0))
                    .show_ui(ui, |ui| {
                        for (i, a) in self.addrs.clone().iter().enumerate() {
                            if ui.selectable_label(self.sel_ip == i, a.label.clone()).clicked() {
                                self.sel_ip = i;
                                self.qr_cache = None;
                            }
                        }
                    });
                if ui.add(small_button("刷新")).clicked() {
                    self.addrs = collect_addrs();
                    self.sel_ip = self.sel_ip.min(self.addrs.len().saturating_sub(1));
                    push_log(&self.sink, Level::Info, "已刷新网卡");
                }
            });

            ui.add_space(6.0);
            ui.separator();
            ui.add_space(6.0);

            let mut ro = self.read_only;
            if setting_row(ui, "只读模式", "发布目录只读，访客可浏览下载、不可改动", &mut ro) {
                self.read_only = ro;
                self.save_cfg();
                self.restart_if_running();
            }
            let mut lv = self.live;
            if setting_row(ui, "保存即刷新", "页面文件变动后，浏览器自动重载", &mut lv) {
                self.live = lv;
                self.save_cfg();
                self.restart_if_running();
            }

            let mut auth_on = self.auth_enabled;
            if setting_row(ui, "访问口令", "同网段陌生人需输入 6 位口令", &mut auth_on) {
                self.auth_enabled = auth_on;
                if auth_on && self.pin.is_empty() {
                    self.pin = format!("{:06}", fastrand::u32(0..1_000_000));
                }
                self.qr_cache = None;
                self.save_cfg();
                self.restart_if_running();
            }
            if self.auth_enabled {
                ui.horizontal(|ui| {
                    egui::Frame::none()
                        .fill(Color32::from_rgb(54, 43, 20))
                        .rounding(Rounding::same(8.0))
                        .inner_margin(egui::Margin::symmetric(10.0, 5.0))
                        .show(ui, |ui| {
                            ui.label(RichText::new(&self.pin).size(15.0).color(PIN_COLOR).monospace());
                        });
                    if ui.add(small_button("换一个")).clicked() {
                        self.pin = format!("{:06}", fastrand::u32(0..1_000_000));
                        self.propagate_pin();
                        self.qr_cache = None;
                        self.pin_toast = Some(Instant::now());
                    }
                    egui::ComboBox::from_id_salt("ttl")
                        .selected_text(RichText::new(self.auth_ttl.label()).size(11.5))
                        .width(96.0)
                        .show_ui(ui, |ui| {
                            for k in [TtlKind::ThisTime, TtlKind::Hour, TtlKind::Today] {
                                if ui.selectable_label(self.auth_ttl == k, k.label()).clicked() {
                                    self.auth_ttl = k;
                                    self.propagate_pin();
                                    self.save_cfg();
                                }
                            }
                        });
                    if let Some(t) = self.pin_toast {
                        if t.elapsed() < Duration::from_secs(2) {
                            ui.label(RichText::new("已重新生成").size(11.0).color(OK_GREEN));
                        }
                    }
                });
                if let Ok(g) = self.auth_state.read() {
                    if let Some(a) = g.as_ref() {
                        if !a.alive() {
                            ui.label(RichText::new("口令已过期，点「换一个」或重启服务").size(11.0).color(WARN_ORANGE));
                        }
                    }
                }
            }

            let mut up = self.upload_enabled;
            if setting_row(ui, "允许上传", "网页右下角显示上传按钮，手机可传文件回电脑", &mut up) {
                self.upload_enabled = up;
                self.save_cfg();
                self.restart_if_running();
            }
            if self.upload_enabled {
                ui.horizontal(|ui| {
                    ui.label(RichText::new("接收目录").size(11.5).color(TEXT_SUB));
                    ui.add_sized(
                        [168.0, 20.0],
                        egui::Label::new(
                            RichText::new(self.inbox.to_string_lossy().to_string()).size(11.0).color(TEXT_SUB),
                        )
                        .truncate(),
                    );
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if ui.add(small_button("打开")).clicked() {
                            let _ = std::fs::create_dir_all(&self.inbox);
                            let _ = open::that(self.inbox.clone());
                        }
                        if ui.add(small_button("选择")).clicked() {
                            if let Some(p) = rfd::FileDialog::new().set_title("选择接收目录").pick_folder() {
                                self.inbox = p;
                                self.save_cfg();
                                self.restart_if_running();
                            }
                        }
                    });
                });
            }

            ui.add_space(4.0);
            ui.separator();
            ui.add_space(2.0);
            ui.label(
                RichText::new("改动端口、IP 或开关后会自动重启服务使其生效")
                    .size(10.5)
                    .color(TEXT_SUB),
            );
        });
        self.show_settings = open;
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

    fn qr_card(&mut self, ui: &mut egui::Ui) {
        let running = self.server.is_some();
        let url = self.access_url().unwrap_or_else(|| format!("http://{}:{}/", self.current_ip(), self.port));
        if running && self.qr_cache.as_ref().map(|(k, _)| k != &url).unwrap_or(true) {
            if let Some(tex) = qr_texture(ui.ctx(), &url, 720) {
                self.qr_cache = Some((url.clone(), tex));
            }
        }
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                section_title(ui, "扫码访问");
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if let Some(t) = &self.started_at {
                        let secs = t.elapsed().as_secs();
                        ui.label(
                            RichText::new(format!("运行 {:02}:{:02}:{:02}", secs / 3600, (secs / 60) % 60, secs % 60))
                                .size(11.0)
                                .color(TEXT_MUTED)
                                .monospace(),
                        );
                    } else {
                        ui.label(RichText::new("服务未启动").size(11.0).color(TEXT_MUTED));
                    }
                });
            });
            ui.add_space(4.0);
            ui.label(
                RichText::new("手机与电脑连接同一 Wi-Fi，扫码即可打开站点。")
                    .size(11.0)
                    .color(TEXT_SUB),
            );
            ui.add_space(10.0);

            let qr_h = if running { 246.0 } else { 204.0 };
            let (rect, _) = ui.allocate_exact_size(Vec2::new(ui.available_width(), qr_h), egui::Sense::hover());
            ui.painter().rect_filled(rect, Rounding::same(6.0), SUBTLE_BG);
            ui.painter().rect_stroke(rect, Rounding::same(6.0), Stroke::new(1.0_f32, CARD_LINE));
            if running {
                if let Some((_, tex)) = &self.qr_cache {
                    let pad = 16.0;
                    let side = (qr_h - pad * 2.0).min(rect.width() - pad * 2.0);
                    let bg = egui::Rect::from_center_size(rect.center(), Vec2::splat(side + 14.0));
                    ui.painter().rect_filled(bg, Rounding::same(4.0), Color32::WHITE);
                    let img = egui::Rect::from_center_size(rect.center(), Vec2::splat(side));
                    ui.painter().image(
                        tex.id(),
                        img,
                        egui::Rect::from_min_max(egui::pos2(0.0, 0.0), egui::pos2(1.0, 1.0)),
                        Color32::WHITE,
                    );
                }
            } else {
                let box_rect = egui::Rect::from_center_size(rect.center(), Vec2::splat(132.0));
                ui.painter().rect_stroke(
                    box_rect,
                    Rounding::same(6.0),
                    Stroke::new(1.2_f32, BORDER_STRONG),
                );
                ui.painter().text(
                    rect.center(),
                    egui::Align2::CENTER_CENTER,
                    "启动服务后显示二维码",
                    egui::FontId::proportional(12.0),
                    TEXT_MUTED,
                );
            }

            ui.add_space(10.0);
            egui::Frame::none()
                .fill(SUBTLE_BG)
                .rounding(Rounding::same(4.0))
                .stroke(Stroke::new(1.0_f32, CARD_LINE))
                .inner_margin(egui::Margin::symmetric(10.0, 8.0))
                .show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.add(
                        egui::Label::new(
                            RichText::new(url.clone())
                                .size(11.5)
                                .color(if running { ACCENT_TEXT } else { TEXT_MUTED })
                                .monospace(),
                        )
                        .truncate(),
                    );
                });
            ui.add_space(8.0);
            let btn_w = (ui.available_width() - 8.0) / 2.0;
            ui.horizontal(|ui| {
                if ui.add_sized([btn_w, 32.0], small_button("在浏览器打开")).clicked() && running {
                    let _ = open::that(url.clone());
                }
                if ui.add_sized([btn_w, 32.0], small_button("复制链接")).clicked() {
                    ui.ctx().copy_text(url.clone());
                    self.notify("地址已复制");
                }
            });
            if let Some(srv) = &self.server {
                if let Some(alias) = &srv.alias {
                    ui.add_space(8.0);
                    ui.label(
                        RichText::new(format!("mDNS 别名 · {}", alias))
                            .size(10.0)
                            .color(TEXT_MUTED)
                            .monospace(),
                    );
                }
            }
        });
    }
    fn tips_card(&mut self, ui: &mut egui::Ui) {
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            section_title(ui, "使用提示");
            ui.add_space(3.0);
            ui.label(
                RichText::new("几个最常用的开关，按需开启即可。")
                    .size(11.0)
                    .color(TEXT_SUB),
            );
            ui.add_space(10.0);
            let tips = [
                ("托盘常驻", "关闭窗口只是收进托盘，服务继续运行"),
                ("保存即刷新", "开启后改完网页，手机上的页面会自动重载"),
                ("口令保护", "开启后二维码自动带上访问令牌，陌生人进不来"),
                ("手机传文件", "开启后网页右下角有上传按钮，也可打开 /__upload"),
            ];
            if ui.available_width() > 620.0 {
                ui.columns(2, |cols| {
                    for (i, (title, desc)) in tips.iter().enumerate() {
                        tip_item(&mut cols[i % 2], title, desc);
                        cols[i % 2].add_space(8.0);
                    }
                });
            } else {
                for (title, desc) in tips {
                    tip_item(ui, title, desc);
                    ui.add_space(8.0);
                }
            }
        });
    }
    fn device_card(&mut self, ui: &mut egui::Ui) {
        let rows: Vec<(String, DevStat)> = match self.stats.lock() {
            Ok(m) => {
                let mut v: Vec<(String, DevStat)> = m.iter().map(|(k, v)| (k.clone(), v.clone())).collect();
                v.sort_by(|a, b| b.1.count.cmp(&a.1.count));
                v
            }
            Err(_) => Vec::new(),
        };
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                section_title(ui, "访问设备");
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.add(small_button("导出 CSV")).clicked() {
                        self.export_csv();
                    }
                    if ui.add(small_button("清空")).clicked() {
                        if let Ok(mut m) = self.stats.lock() {
                            m.clear();
                        }
                    }
                });
            });
            ui.add_space(3.0);
            ui.label(
                RichText::new("记录通过局域网访问过本服务的设备，按访问次数排序。")
                    .size(11.0)
                    .color(TEXT_SUB),
            );
            ui.add_space(10.0);

            if rows.is_empty() {
                egui::Frame::none()
                    .fill(SUBTLE_BG)
                    .rounding(Rounding::same(6.0))
                    .inner_margin(egui::Margin::symmetric(14.0, 22.0))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        ui.horizontal(|ui| {
                            draw_file_icon(ui, 28.0, false, true);
                            ui.add_space(4.0);
                            ui.label(
                                RichText::new("还没有设备访问，扫码打开后这里会列出 IP、次数和最近时间")
                                    .size(11.5)
                                    .color(TEXT_SUB),
                            );
                        });
                    });
            } else {
                egui::ScrollArea::vertical()
                    .id_salt("devs")
                    .max_height(340.0)
                    .auto_shrink([false, true])
                    .show(ui, |ui| {
                        egui::Grid::new("device_grid")
                            .num_columns(4)
                            .striped(true)
                            .spacing([16.0, 9.0])
                            .show(ui, |ui| {
                                ui.label(RichText::new("设备 IP").size(10.5).color(TEXT_MUTED));
                                ui.label(RichText::new("访问次数").size(10.5).color(TEXT_MUTED));
                                ui.label(RichText::new("最近访问").size(10.5).color(TEXT_MUTED));
                                ui.label(RichText::new("客户端").size(10.5).color(TEXT_MUTED));
                                ui.end_row();
                                for (ip, st) in rows.iter().take(40) {
                                    ui.label(RichText::new(ip).size(11.5).color(TEXT_MAIN).monospace());
                                    ui.label(
                                        RichText::new(format!("{} 次", st.count))
                                            .size(11.0)
                                            .color(ACCENT_TEXT),
                                    );
                                    ui.label(RichText::new(&st.last).size(10.5).color(TEXT_SUB));
                                    ui.add_sized(
                                        [240.0, 18.0],
                                        egui::Label::new(
                                            RichText::new(&st.agent).size(10.0).color(TEXT_MUTED),
                                        )
                                        .truncate(),
                                    );
                                    ui.end_row();
                                }
                            });
                    });
            }
        });
    }
    fn log_card(&mut self, ui: &mut egui::Ui, height: f32) {
        card_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                section_title(ui, "运行日志");
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.add(small_button("清空")).clicked() {
                        if let Ok(mut v) = self.sink.lock() {
                            v.clear();
                        }
                    }
                });
            });
            ui.add_space(3.0);
            ui.label(
                RichText::new("服务启动、访问、上传与设备处理的最近记录。")
                    .size(11.0)
                    .color(TEXT_SUB),
            );
            ui.add_space(10.0);
            egui::Frame::none()
                .fill(SUBTLE_BG)
                .rounding(Rounding::same(6.0))
                .stroke(Stroke::new(1.0_f32, CARD_LINE))
                .inner_margin(egui::Margin::symmetric(12.0, 10.0))
                .show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.set_min_height((height - 92.0).max(140.0));
                    let logs = self.sink.lock().map(|v| v.clone()).unwrap_or_default();
                    egui::ScrollArea::vertical()
                        .id_salt("logs")
                        .max_height((height - 124.0).max(120.0))
                        .stick_to_bottom(true)
                        .auto_shrink([false, false])
                        .show(ui, |ui| {
                            if logs.is_empty() {
                                ui.label(
                                    RichText::new("暂无日志，启动服务后这里会实时显示。")
                                        .size(11.0)
                                        .color(TEXT_MUTED),
                                );
                            }
                            for l in &logs {
                                let color = match l.level {
                                    Level::Info => TEXT_SUB,
                                    Level::Ok => OK_GREEN,
                                    Level::Warn => WARN_ORANGE,
                                    Level::Err => DANGER,
                                };
                                ui.horizontal_wrapped(|ui| {
                                    let (dot, _) = ui.allocate_exact_size(Vec2::splat(6.0), egui::Sense::hover());
                                    ui.painter().circle_filled(dot.center(), 2.5, color);
                                    ui.label(
                                        RichText::new(&l.time)
                                            .size(10.0)
                                            .color(TEXT_MUTED)
                                            .monospace(),
                                    );
                                    ui.label(RichText::new(&l.msg).size(10.8).color(color));
                                });
                                ui.add_space(3.0);
                            }
                        });
                });
        });
    }
}
fn stat_pill(ui: &mut egui::Ui, text: String) {
    egui::Frame::none()
        .fill(SUBTLE_BG)
        .rounding(Rounding::same(10.0))
        .stroke(Stroke::new(1.0_f32, CARD_LINE))
        .inner_margin(egui::Margin::symmetric(8.0, 4.0))
        .show(ui, |ui| {
            ui.label(RichText::new(text).size(10.5).color(TEXT_SUB));
        });
}

fn setting_row(ui: &mut egui::Ui, title: &str, desc: &str, on: &mut bool) -> bool {
    let mut changed = false;
    ui.horizontal(|ui| {
        let w = (ui.available_width() - 64.0).max(160.0);
        ui.allocate_ui_with_layout(
            Vec2::new(w, 44.0),
            egui::Layout::top_down(egui::Align::Min),
            |ui| {
                ui.set_min_height(44.0);
                ui.add_space(3.0);
                ui.label(RichText::new(title).size(12.5).color(TEXT_MAIN));
                ui.add_space(2.0);
                ui.label(RichText::new(desc).size(10.5).color(TEXT_SUB));
            },
        );
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            if toggle_switch(ui, on).changed() {
                changed = true;
            }
        });
    });
    ui.add_space(3.0);
    ui.separator();
    ui.add_space(7.0);
    changed
}

fn tip_item(ui: &mut egui::Ui, title: &str, desc: &str) {
    egui::Frame::none()
        .fill(SUBTLE_BG)
        .rounding(Rounding::same(6.0))
        .stroke(Stroke::new(1.0_f32, CARD_LINE))
        .inner_margin(egui::Margin::symmetric(12.0, 10.0))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.horizontal(|ui| {
                let (icon, _) = ui.allocate_exact_size(Vec2::splat(28.0), egui::Sense::hover());
                ui.painter().rect_filled(
                    icon,
                    Rounding::same(6.0),
                    Color32::from_rgb(232, 241, 250),
                );
                let c = icon.center();
                ui.painter().line_segment(
                    [c + Vec2::new(-5.5, 0.0), c + Vec2::new(-1.5, 4.0)],
                    Stroke::new(1.8_f32, ACCENT),
                );
                ui.painter().line_segment(
                    [c + Vec2::new(-1.5, 4.0), c + Vec2::new(6.0, -4.5)],
                    Stroke::new(1.8_f32, ACCENT),
                );
                ui.add_space(4.0);
                ui.vertical(|ui| {
                    ui.label(RichText::new(title).size(12.0).strong().color(TEXT_MAIN));
                    ui.add_space(2.0);
                    ui.label(RichText::new(desc).size(10.5).color(TEXT_SUB));
                });
            });
        });
}
// ===================== 入口 =====================
fn main() -> eframe::Result<()> {
    let _mutex = match single::acquire() {
        Some(h) => h,
        None => {
            single::signal_show();
            return Ok(());
        }
    };

    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_inner_size([1240.0, 880.0])
            .with_min_inner_size([1020.0, 700.0])
            .with_title("局域网文件服务 · LAN File Service"),
        ..Default::default()
    };
    eframe::run_native(
        "局域网文件服务",
        options,
        Box::new(|cc| {
            let mut app = App::new(cc);
            let autostart = parse_cli(&mut app);
            if autostart {
                app.start();
            }
            // 自动化回归钩子：LAN_WEB_DEPLOY_QUIT_AFTER_MS=毫秒数，
            // 到点后走与托盘「退出」完全相同的代码路径
            if let Ok(ms) = std::env::var("LAN_WEB_DEPLOY_QUIT_AFTER_MS") {
                if let Ok(ms) = ms.parse::<u64>() {
                    let ctx = cc.egui_ctx.clone();
                    let q = app.quit.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(ms));
                        quit_via_tray(&ctx, &q);
                    });
                }
            }
            // 自动化回归钩子：LAN_WEB_DEPLOY_TRAY_SHOW_AFTER_MS=毫秒数，
            // 到点后走与托盘「显示窗口」完全相同的代码路径
            if let Ok(ms) = std::env::var("LAN_WEB_DEPLOY_TRAY_SHOW_AFTER_MS") {
                if let Ok(ms) = ms.parse::<u64>() {
                    let ctx = cc.egui_ctx.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(Duration::from_millis(ms));
                        show_via_tray(&ctx);
                    });
                }
            }
            Ok(Box::new(app))
        }),
    )
}
