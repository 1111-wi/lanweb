# 局域网文件服务（LanWeb）

把电脑或安卓设备变成局域网文件服务器：在设备上发布单个 HTML 或整个网站文件夹，同一 Wi-Fi 下的电脑、平板、手机扫码即可访问；配套客户端支持扫码连接、浏览、下载、上传与文件管理。

本仓库包含 Windows 与 Android 两端统一应用的完整源码与共享协议文档：

| 目录 | 说明 | 当前版本 |
| --- | --- | --- |
| `Windows统一端/` | WinUI 3 + Rust 服务端 / 客户端统一端，点击左上角大图标弹出选项菜单选择模式，设置页分栏合并两端选项 | v3.1.0 |
| `Android统一端/` | 原生 Android 服务端 / 客户端统一端，点击左上角大图标弹出选项菜单选择模式，设置合并两端入口并共享外观偏好 | v2.1.0 |
| `Android服务端/` | 原分离式 Android 服务端（纯 Java HTTP 内核 + 安卓界面），历史版本 | v1.6.0 |
| `Android扫码客户端/` | 原分离式 Android 扫码客户端（连接、浏览、上传、下载、局域网发现），历史版本 | v1.25.0 |
| `协议文档.md` | 各端共用的 HTTP 接口、断点续传、热刷新与版本兼容约定 | — |

旧版分离式 Windows 端保留在 `Windows服务端/`（v2.4.0）与 `Windows客户端/`（v2.2.0），旧版分离式 Android 端保留在 `Android服务端/`（v1.6.0）与 `Android扫码客户端/`（v1.25.0），均作为历史版本，不再作为新版本发布入口。各目录内的 `README.md` 说明功能、构建方式与已知限制，`更新日志.md` 记录版本变化。

## 构建概览

- **Windows 统一端**：Rust 后端从 `Windows服务端/Cargo.toml` 编译为 `lanweb_backend.dll` 放入 `Windows统一端/LanWeb.WinUI/native/`，再用 `dotnet publish` 自包含发布，详见 `Windows统一端/README.md`。
- **Android 统一端**：不依赖 Gradle，使用 `Android统一端/build.ps1`（aapt2 + javac + d8 + zipalign + apksigner）打包 APK，详见 `Android统一端/README.md`。

## 说明

- 本仓库仅包含源码、资源文件与文档；APK、安装发布目录、编译产物（`target`、`bin`、`obj`）、历史版本与本地运行配置未纳入版本控制。
- 运行配置、访问口令、签名密钥等本地文件不在仓库中，请按各端 README 在本机生成或配置。
