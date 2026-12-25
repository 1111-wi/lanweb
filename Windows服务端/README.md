# 局域网文件服务（LAN File Service）

Windows 桌面端已改为 **WinUI 3 原生界面 + Rust 服务后端**：窗口启用 Mica 材质、使用原生标题栏，页面由 `NavigationView`、`Button`、`TextBox`、`ComboBox`、`ToggleSwitch`、`ListView` 等真正的 WinUI 3 控件组成，卡片带圆角和阴影。

当前版本：**v2.4.0**

> v2.0.0 完成界面架构重构：原来的 egui 自绘设置页和 Win32 经典控件版本都不再作为主界面。Rust 继续负责 HTTP 服务、mDNS、站点、上传、统计和日志，C# 只负责 WinUI 3 窗口与交互。v2.0.1 修复停止服务后端口未释放的问题并取消窗口强制置顶；v2.1.0 将单文件上传上限提升到 2 GB，并支持手机文件夹层级还原；v2.1.1 修复关闭到托盘后再次启动 exe 唤醒，关闭按钮偶尔无法再次隐藏窗口的问题；v2.1.2 在停止服务过程中把按钮显示为“正在停止”并变淡，避免重复点击；v2.1.3 将 Windows 服务端由单文件 exe 改为文件夹自包含发布，与 Windows 客户端保持一致；v2.1.4 精简发布体积：去掉未使用的 Windows App SDK AI / ML / Widgets 组件，剔除多余语言资源、`.winmd` 与调试组件，发布目录从约 220 MB 降到约 161 MB；v2.3.4 新增服务端类型标识：`/__api/info` 与 401 JSON 返回 `"platform":"windows"`，安卓 / Windows 客户端可据此把本机显示为「电脑」并与安卓服务端区分；v2.4.0 新增站点截图式缩略图、上传收件箱独立页面和上传重名策略（`X-Lan-Conflict: rename | skip | overwrite`）。

![界面预览](界面预览.png)

![服务设置页预览](设置窗口预览.png)

## 功能

**发布与访问**

- 支持单个 `.html` 文件或整个网站文件夹，可拖进窗口添加
- 多站点：最多 8 个站点共用一个端口，根路径是站点导航页，按 `/s1/`、`/s2/` 挂载
- 最近站点：自动记住最近 5 个
- 扫码直达：内置离线二维码；同一 Wi-Fi 下扫码即开
- mDNS 别名：同时提供 `http://主机名.local:端口`
- 目录浏览：文件夹没有 `index.html` 时自动生成响应式目录页

**界面**

- WinUI 3 原生控件：`NavigationView` 左侧导航，概览 / 发布站点 / 上传收件箱 / 服务设置 / 访问设备 / 运行日志页面
- 站点卡片缩略图：v2.4.0 起用系统 Microsoft Edge 无头模式为站点入口（`index.html`，没有时截站点根目录清单）截图（480×320），缓存到 `%TEMP%\lanweb_thumbs\`；未安装 Edge 时回退为文字预览
- 上传收件箱：v2.4.0 起独立页面按修改时间列出收到的文件，可打开、删除、清空或打开收件文件夹
- Mica 材质：窗口使用 `MicaBackdrop`（Base），不支持时回退到 Desktop Acrylic
- 原生标题栏：标准 Windows 标题栏与系统按钮，不做自绘
- 圆角与阴影：窗口 DWM 圆角，卡片 `CornerRadius=12` + `ThemeShadow`
- 关闭窗口收进托盘，托盘菜单可打开主界面、打开页面、停止服务、退出
- 单实例：重复双击只唤醒已有窗口

**安全与可控**

- 访问口令 / PIN：开启后二维码自动带令牌，可设「仅本次 / 1 小时 / 今天」有效
- 只读模式：发布目录只读，访客可浏览下载、不可改动；上传写入独立接收目录
- 访问记录：在线设备 IP、请求次数、最近时间、客户端，可导出 CSV
- 目录穿越防护：`..`、`%2e%2e` 等一律拒绝

**服务能力**

- Range 请求：视频、音频可拖动进度条（206 Partial Content）
- gzip + ETag：文本资源压缩传输，重复访问返回 304
- 端口自动避让：默认 8899，被占用时自动顺延
- 文件热刷新：已发布目录变动后通过 SSE 通知浏览器重载
- 手机上传：发布的网页右下角自动注入「⬆ 上传文件」入口，也可直接访问 `/__upload`

## 使用方法

1. 双击桌面快捷方式「局域网文件服务  服务端」，或进入 `局域网文件服务 服务端 v2.3.4` 发布目录运行 `LanWebDeploy.WinUI.exe`
2. 进入「发布站点」，点「添加 HTML」或「添加文件夹」，也可以直接把文件拖进窗口（可添加多个站点）
3. 进入「服务设置」，确认端口和访问 IP，按需打开「只读模式 / 保存即刷新 / 访问口令 / 允许上传」
4. 回到「概览」，点「启动服务」
5. 手机连同一个 Wi-Fi，扫码或输入界面上的地址

> 首次启动如果 Windows 弹出防火墙提示，请选择「允许访问（专用网络）」，否则其他设备连不上。

### 常用入口

| 入口 | 说明 |
| --- | --- |
| `http://IP:端口/` | 单站点直接打开网页；多站点显示站点导航页 |
| `http://IP:端口/s1/` | 第 1 个站点（依次类推） |
| `http://IP:端口/__upload` | 手机上传文件（需开启「允许上传」） |
| `http://IP:端口/__api/info` | 客户端读取站点列表、开关状态、版本号与 `platform`（`windows`） |
| `http://IP:端口/__api/list?p=` | 手机 App 读取目录结构（JSON） |
| `http://主机名.local:端口` | mDNS 别名，部分安卓浏览器可能不支持 |

### 托盘

- 点窗口右上角关闭 → 收进托盘，服务不中断
- 托盘图标左键 → 显示窗口
- 托盘右键 → 打开主界面 / 打开页面 / 停止服务 / 退出

### 访问口令

开启后界面会显示 6 位 PIN，二维码里已带 `?k=PIN`。访客首次打开会看到口令页，验证通过后写入 Cookie，后续资源请求自动放行。有效期到点后需要重新生成或重启服务。

### 手机上传

开启「允许上传」并选好接收目录后，发布的 HTML 页面、目录列表页和站点导航页右下角都会出现上传入口；手机也可以直接访问 `/__upload`。单个文件上限 **2 GB**，新版手机端多选文件夹时会保留手机里的目录层级；重名文件默认自动加序号，不会覆盖。Windows 客户端 v1.4.0 起可通过 `X-Lan-Conflict: rename | skip | overwrite` 选择重命名 / 跳过 / 覆盖（v2.4.0 服务端支持）。只读模式与上传可同时开启；只有把接收目录设在发布目录内部时，只读模式才会暂停上传并写日志提示。

### 配套手机 App

`Android扫码客户端` 目录里是与本工具配套的原生安卓 App：

- 扫码直连：扫电脑窗口里的二维码，自动带上地址和口令
- 站点浏览、文件预览/下载、多选与整文件夹递归下载
- 上传：点上传前会检查电脑端「允许上传」开关；关闭时手机端直接提示，不会打开文件选择器
- 下载和上传任务统一进「传输任务」，切换后台继续跑，并在通知栏显示总进度和当前速度
- 手动连接：填 `192.168.x.x:8899` 加口令；最近连接会记住 5 台电脑

App 走的是 `/__api/info`、`/__api/list` 和 `/__upload`；`/__api/info` 与未通过口令的 401 JSON 会返回 `"platform":"windows"`，客户端据此把本机显示为「电脑」，连接安卓服务端时则显示为「安卓设备」。

### 命令行参数（可选）

```powershell
$exe = "E:\Desktop\大点兵\Windows服务端\局域网文件服务 服务端 v2.4.0\LanWebDeploy.WinUI.exe"

# 发布单个网页
& $exe --path "E:\站点\index.html"

# 一次发布多个站点（可重复 --path）
& $exe --path "E:\站点A" --path "E:\站点B\index.html"

# 指定端口并启动
& $exe --path "E:\站点" --port 8899 --autostart

# 打开后直接进入服务设置
& $exe --settings
```

| 参数 | 说明 |
| --- | --- |
| `--path` / `-p` | 要发布的 HTML 文件或文件夹，可重复使用 |
| `--port` | 指定端口（默认 8899） |
| `--autostart` / `-a` | 添加完站点后立即启动服务 |
| `--settings` | 启动时直接进入「服务设置」页 |

## 构建

### 1. Rust 服务后端

需要 `x86_64-pc-windows-gnu` 工具链（MinGW 链接器）。

```powershell
$env:CARGO_TARGET_DIR = "C:\RustTargets\lan_html_deploy"
$env:PATH = "C:\RustTargets\mingw\ucrt64\bin;" + $env:PATH
cargo build --release --lib --manifest-path "E:\Desktop\大点兵\Windows服务端\Cargo.toml"
```

产物：`C:\RustTargets\lan_html_deploy\release\lanweb_backend.dll`，复制到 `WinUIApp\native\lanweb_backend.dll`。

### 2. WinUI 3 前端

需要 .NET 10 SDK 和 Windows App SDK 1.8。

```powershell
dotnet build "E:\Desktop\大点兵\Windows服务端\WinUIApp\LanWebDeploy.WinUI.csproj" -c Debug
```

调试输出在 `WinUIApp\bin\Debug\net10.0-windows10.0.26100.0\win-x64\`。

### 3. 发布文件夹版（自包含）

```powershell
dotnet publish "E:\Desktop\大点兵\Windows服务端\WinUIApp\LanWebDeploy.WinUI.csproj" `
  -c Release -r win-x64 --self-contained true `
  -p:EnableMsixTooling=true `
  -p:DebugType=None -p:DebugSymbols=false `
  -o "E:\Desktop\大点兵\Windows服务端\局域网文件服务 服务端 v2.4.0"
```

发布前请先把现有的 `lan_deploy_config.json` 复制到发布源目录，再整体镜像到发布目录，避免覆盖配置。发布产物是文件夹自包含版（v2.4.0 约 254 个文件、160 MB）：入口为 `LanWebDeploy.WinUI.exe`，目录内已包含 .NET 10、Windows App SDK 1.8（WinUI / Foundation / InteractiveExperiences / DWrite）与 Rust 后端 `lanweb_backend.dll`，不需要额外安装运行时。运行时配置写在 `LanWebDeploy.WinUI.exe` 同目录的 `lan_deploy_config.json`（发布目录里另附了现有配置）。当前发布目录名按约定不显示版本号，版本只在应用内显示。

工程只引用 WinUI 运行所需的 Windows App SDK 分组件（`Base`、`Foundation`、`InteractiveExperiences`、`WinUI`、`DWrite`），不再引用 `Microsoft.WindowsAppSDK` 元包和自带整包 MSIX 的 `Runtime` 包，因此未使用的 AI / ML（`onnxruntime.dll`、`DirectML.dll` 等）与 Widgets 不会进入发布目录；`dotnet publish` 结束后会执行 csproj 里的 `TrimPublishOutput` 目标，自动删除未保留语言的 `.mui`（只保留 `zh-CN`、`zh-TW`、`en-us`）、`.winmd` 元数据与仅调试器使用的 .NET 诊断组件。如需重新发布，直接执行上方命令即可得到精简后的目录。

WinUI 3 单文件模式（`PublishSingleFile`）在解包后容易出现 XAML 资源加载异常，因此不再使用单文件 exe；请保持发布目录内文件完整，不要只拷走 exe。

## 技术栈

| 用途 | 实现 |
| --- | --- |
| 桌面界面 | C# / WinUI 3 / Windows App SDK 1.8 |
| 窗口材质 | `MicaBackdrop`（Base） |
| 标题栏 | 系统原生标题栏 + DWM 圆角 |
| 服务后端 | Rust `cdylib`（HTTP、mDNS、配置、上传、统计、日志） |
| HTTP 服务 | `tiny_http` |
| 托盘 | Win32 `Shell_NotifyIcon` + 窗口子类化 |
| 文件监听 | `notify` |
| 压缩 | `flate2` |
| mDNS | `mdns-sd` |
| 文件选择 | WinUI `FileOpenPicker` / `FolderPicker` |
| 二维码 | `QRCoder` |
| 网卡枚举 | `local-ip-address` |

## 目录结构

```
Windows服务端/
├── WinUIApp/
│   ├── App.xaml / App.xaml.cs          # 应用入口、单实例
│   ├── MainWindow.xaml / .xaml.cs      # 原生标题栏、Mica、NavigationView、轮询
│   ├── OverviewPage.xaml / .cs         # 概览、二维码、启动/停止
│   ├── SitesPage.xaml / .cs            # 发布站点
│   ├── ServicePage.xaml / .cs          # 服务设置
│   ├── DevicesPage.xaml / .cs          # 访问设备
│   ├── LogsPage.xaml / .cs             # 运行日志
│   ├── BackendClient.cs                # P/Invoke、状态模型
│   ├── TrayIcon.cs                     # 托盘图标与右键菜单
│   ├── native/lanweb_backend.dll       # Rust 后端
│   └── LanWebDeploy.WinUI.csproj
├── src/
│   ├── backend_service.rs              # Rust 服务逻辑 + FFI
│   ├── lib.rs                          # cdylib 入口
│   ├── main.rs                         # 旧 Win32 bin 入口（保留对照）
│   └── native.rs                       # 旧 Win32 界面（保留对照）
├── Cargo.toml
├── 局域网文件服务 服务端 v2.3.4/        # 文件夹版发布目录（入口 LanWebDeploy.WinUI.exe）
├── 历史版本/                            # 旧单文件 exe 归档（含 v2.1.2）
├── 界面预览.png
├── 设置窗口预览.png
├── README.md
├── 更新日志.md
└── lan_deploy_config.json              # 运行时配置示例：端口 / 站点 / 开关等（实际读写发布目录内的同名文件）
```

## 已知限制

- 仅面向本地局域网，不提供公网穿透、账号体系或 HTTPS
- mDNS 别名依赖系统与浏览器支持；Windows / iOS 一般可用，部分安卓浏览器只认 IP
- 「保存即刷新」使用 SSE，浏览器断线后会自动重连
- 访问口令是轻量防护，不能替代真正的身份认证；不可信网络建议只开「只读 + 口令」
- 单文件站点只放行 HTML 里直接引用的 `src` / `href` 资源；由 CSS/JS 动态加载的资源可能被挡，改成发布整个文件夹最稳
- WinUI 3 的 Mica 需要 Windows 11；不支持时会自动回退到 Acrylic
- 服务端采用文件夹自包含发布（v2.1.3 起），请整体保留发布目录，不要只拷走 `LanWebDeploy.WinUI.exe`；桌面快捷方式「局域网文件服务  服务端」指向新目录，更新版本后需同步更新快捷方式





