# 局域网文件服务 Windows 统一端 v3.1.0

Windows 服务端与 Windows 客户端合并后的单一 WinUI 3 应用：点击左上角「局域网文件服务」大图标弹出选项菜单，选择服务端或客户端后切换；设置页把两端选项整合进统一的分栏导航。

## 界面说明

- **模式切换**：点击左上角大图标（PaneHeader 整块区域）弹出选项菜单，菜单中列出「服务端」「客户端」并勾选当前模式，点击另一项后才切换；窗口标题、左侧菜单、页脚与底部提示同步变化，并记住上次使用的模式与页面。
- **服务端**：概览、发布站点、访问设备、上传收件箱、运行日志、设置。
- **客户端**：连接服务端、浏览文件、传输任务、连接诊断、设置，保留多连接切换器与全部原有功能。
- **统一设置页**：
  - 服务端设置（连接端口 / IP、只读模式、保存即刷新、访问口令与有效期、允许上传与接收目录）
  - 客户端 · 传输与存储（并发、多线程、下载目录、按站点 / 日期归档、下载与上传限速、重名策略）
  - 客户端 · 浏览与列表（排序、默认视图、大字号、文件详情）
  - 客户端 · 外观与个性化（主题）
  - 客户端 · 连接与隐私（最近连接、口令记忆）
  - 关于与维护（版本、数据目录、传输记录）
- **单实例与托盘**：重复双击会唤醒已运行窗口；关闭窗口只收进托盘，可从托盘重新打开或彻底退出。服务端运行状态、最近站点与上传通知仍在托盘中管理。

## 构建

需要 .NET 10 SDK（Windows）以及 Rust 后端 `native/lanweb_backend.dll`。后端与 `Windows服务端/src` 为同一份 Rust 源码，在仓库根目录执行：

```powershell
cargo build --release --lib --manifest-path "Windows服务端/Cargo.toml"
# 将 target/release/lanweb_backend.dll 复制到 Windows统一端/LanWeb.WinUI/native/lanweb_backend.dll
```

随后在 `Windows统一端/LanWeb.WinUI` 目录执行：

```powershell
dotnet publish LanWeb.WinUI.csproj -c Release -r win-x64 --self-contained true -p:Platform=x64 -p:PublishReadyToRun=false -p:PublishTrimmed=false -p:WindowsPackageType=None -p:WindowsAppSDKSelfContained=true -o "..\局域网文件服务 Windows端"
```

发布目录保持完整，主程序为 `LanWeb.WinUI.exe`；不要只单独拷贝 exe。

## 数据与配置

- **服务端配置**：可执行文件同目录的 `lan_deploy_config.json`（站点、端口、口令、上传收件箱等）。从旧版 Windows 服务端迁移时，把旧的 `lan_deploy_config.json` 复制到本目录即可保留配置。
- **客户端数据**：`%LOCALAPPDATA%\LanWebClient`（与旧版 Windows 客户端一致）。
- **统一端界面状态**：`%LOCALAPPDATA%\LanWebUnified\ui.json`（记住当前模式与上次页面）。
- 服务端与客户端共用同一份 `/__api` 协议，详见仓库根目录 `协议文档.md`。

## 与旧版目录的关系

`Windows服务端/` 与 `Windows客户端/` 保留为 v2.x 分离式版本的历史源码与发布记录；新功能与修复统一在 `Windows统一端/` 维护。

## 已知限制

- 仅提供 Windows 10 1809+ / Windows 11 x64 自包含版本。
- 服务端运行期间切换至客户端模式不会停止后台服务；需要停止时可在概览页或托盘菜单停止服务。
