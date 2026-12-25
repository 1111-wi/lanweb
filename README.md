# 局域网文件服务（LanWeb）

把电脑或安卓设备变成局域网文件服务器：在设备上发布单个 HTML 或整个网站文件夹，同一 Wi-Fi 下的电脑、平板、手机扫码即可访问；配套客户端支持扫码连接、浏览、下载、上传与文件管理。

本仓库包含四个端的完整源码与共享协议文档：

| 目录 | 说明 | 当前版本 |
| --- | --- | --- |
| `Windows服务端/` | WinUI 3 + Rust 服务端（HTTP、mDNS、站点、上传、统计、日志、托盘） | v2.4.0 |
| `Windows客户端/` | WinUI 3 桌面客户端（浏览、下载、上传、传输任务、连接诊断） | v2.2.0 |
| `Android服务端/` | 原生 Android 服务端（纯 Java HTTP 内核 + 安卓界面） | v1.6.0 |
| `Android扫码客户端/` | 原生 Android 扫码客户端（连接、浏览、上传、下载、局域网发现） | v1.25.0 |
| `协议文档.md` | 四端共用的 HTTP 接口、断点续传、热刷新与版本兼容约定 | — |

各目录内的 `README.md` 说明功能、构建方式与已知限制，`更新日志.md` 记录版本变化。

## 构建概览

- **Windows 服务端**：Rust 后端（`cargo build --release`）与 WinUI 3 前端（`dotnet publish`），详见 `Windows服务端/README.md`。
- **Windows 客户端**：`dotnet publish` 自包含发布，详见 `Windows客户端/README.md`。
- **安卓服务端 / 安卓客户端**：不依赖 Gradle，使用各目录的 `build.ps1`（aapt2 + javac + d8 + zipalign + apksigner）打包 APK。

## 说明

- 本仓库仅包含源码、资源文件与文档；APK、安装发布目录、编译产物（`target`、`bin`、`obj`）、历史版本与本地运行配置未纳入版本控制。
- 运行配置、访问口令、签名密钥等本地文件不在仓库中，请按各端 README 在本机生成或配置。