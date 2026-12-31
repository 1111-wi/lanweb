# 局域网文件服务 · Android 统一端

原生 Android 应用（纯 Java + 系统控件，不依赖 Gradle / AndroidX），把原「Android 服务端」与「Android 扫码客户端」合并为同一个应用：一套安装包同时具备服务端与客户端能力，通过左上角的「局域网文件服务」大图标弹出选项菜单切换模式。

- 包名：`cn.lanweb.app`
- 版本：v2.1.0（versionCode 38）
- 应用名：局域网文件服务
- 成品：`局域网文件服务 安卓统一端 v2.1.0.apk`

## 功能概览

### 服务端模式（启动后的默认入口）
- 概览 / 站点 / 设置 / 设备 / 日志五个标签页，横屏时标签移入左侧圆形图标侧边栏。
- 一键启动 / 停止 HTTP 服务（`LanServerEngine`，支持站点发布、上传收件箱、访问口令、访问统计与日志）。
- 站点管理、二维码分享、USB 调试端口转发地址、示例站点、上传收件箱管理。
- 设置：网络与地址、访问与上传、访问口令、外观与弹窗、关于；仍保留前台服务通知与局域网 mDNS 广播。

### 客户端模式
- 扫码连接电脑或安卓服务端，也支持同一 Wi-Fi 下的局域网自动扫描与手动输入地址。
- 文件浏览、上传 / 下载、多选、文件夹下载、多线程下载、断点续传、图片 / 视频选择、WebView 预览、传输任务管理。
- 设置目录：传输与存储、浏览与列表、外观与个性化、连接与隐私、关于与维护，以及合并后的「服务端设置」入口。

### 统一端交互
- **模式切换**：点击左上角「局域网文件服务」大图标弹出选项菜单，列出「服务端」「客户端」并勾选当前模式，点击另一项后才切换。服务端主界面顶部左侧、客户端首页、浏览页、传输任务页、设置页左上角都提供同一个大图标。
- **切换不打断后台任务**：切换只清空 Activity 任务栈（`FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK`），服务端前台服务与客户端传输服务仍在后台继续运行。
- **合并设置**：
  - 客户端设置页新增第 6 个分类「服务端设置」，可切换到服务端并直接打开服务端「设置」标签页。
  - 服务端设置根页新增「客户端设置」入口，可切换到客户端并打开客户端设置页（返回键回到客户端首页）。
  - 外观与弹窗设置统一存到 `lanweb_prefs`：浅色模式、自定义背景、玻璃透明度、背景图模糊、弹窗模糊、沉浸光感在两种模式下共享。
- **统一系统分享**：
  - 分享 HTML / XHTML（或扩展名为 `.html` / `.htm` 的 `application/octet-stream` 文件）→ 服务端导入为站点。
  - 分享图片、普通文件或多文件（`ACTION_SEND` / `ACTION_SEND_MULTIPLE`）→ 转发给客户端，上传到最近连接的服务端。
  - 系统分享选择器只出现一个「局域网文件服务」入口。

## 目录结构

```
Android统一端/
├── AndroidManifest.xml         # 统一清单（包名 cn.lanweb.app，服务端/客户端组件与权限并集）
├── build.ps1                   # aapt2 + javac + d8 + zipalign + apksigner 手工构建脚本
├── res/                        # 两端资源并集（启动图标取服务端蓝底版本）
├── libs/zxing-core-3.5.3.jar   # 二维码识别
└── src/cn/lanweb/
    ├── server/                 # 服务端源码（原 cn.lanweb.server 包，保持不变）
    │   └── core/               # LanServerEngine 等 HTTP 内核
    └── mobile/                 # 客户端源码（原 cn.lanweb.mobile 包），新增 ModeSwitch.java
```

说明：
- 原两端各有同名工具类（`Ui`、`BaseActivity`、`AppDialog`、`Settings` 等），合并时保留在各自原包中独立编译，因此服务端和客户端各自的界面代码无需整体重写；资源引用统一补上 `import cn.lanweb.app.R;`。
- 服务端与客户端各自仍有一套独立的 `Ui` 静态配色，但都会从同一份 `lanweb_prefs` 读取主题、背景、模糊、光感配置。
- 原 `Android服务端/` 与 `Android扫码客户端/` 目录保留为历史版本，不再作为新版本发布入口。

## 构建方式

环境要求：JDK 17、Android SDK build-tools 34（android-14）、平台 `android-34-ext12`。

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
```

脚本流程：复制源码到英文工作路径 → `aapt2 compile` → `aapt2 link`（minSdk 24，targetSdk 34，versionCode 38，versionName 2.1.0）→ `javac --release 8` → 将 class 打成 `classes.jar` 后交给 `d8`（避免 Windows 命令行过长）→ 写入 `classes.dex` → `zipalign` → `apksigner` 签名并校验，最终生成 `局域网文件服务 安卓统一端 v2.1.0.apk`。

## 权限说明

合并两端权限并集：网络 / Wi-Fi / 组播、相机（扫码）、通知、前台服务（dataSync）、唤醒锁、存储与媒体读取、忽略电池优化、管理外部存储等。所有权限用途与原服务端 / 客户端一致。

## 已知限制

- 统一端使用新包名 `cn.lanweb.app`，可以与原服务端 / 原客户端并存安装；旧应用内的连接记录、服务端配置与下载/上传记录不会自动迁移到新包。
- 旧版分离式 App 不会自动升级为统一端，需要手动安装新的统一端 APK。
