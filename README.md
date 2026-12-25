<p align="center">
  <img src="assets/icon.png" width="112" alt="Free Player icon">
</p>

<h1 align="center">Free Player</h1>

<p align="center">
轻量、原生、多端的短剧 / 漫剧 / 影视播放器：Windows（Rust + egui）、Android（Kotlin + Media3）与 iOS（SwiftUI + AVPlayer）。
</p>

---

## 简介

Free Player 是一个**只提供播放器、协议宿主和通用界面**的多端客户端，不内置、不托管、不分发任何影视内容。播放内容与页面结构由用户添加的 SourceProtocol V2 单文件 JavaScript 源提供：

- **Windows**：Rust + egui 原生桌面客户端，Media Foundation + 内置解码/渲染核心
- **Android**：Kotlin + Android Views + Media3 ExoPlayer，手机与 Android TV 共用安装包
- **iOS**：SwiftUI + AVPlayer + JavaScriptCore（源码完整；可通过 GitHub Actions 手动打包未签名 IPA）
- **网关脚本**：SourceProtocol V2 协议脚本与完整协议文档（`gateway/`）

> 旧的 Flutter / Dart 版本源码已迁移到独立归档仓库，不再维护或用于构建：<https://github.com/net900/freeplayer_old_flutter>

---

## 界面预览

| 首页 | 详情页 |
| :---: | :---: |
| ![首页](screenshots/home.png) | ![详情页](screenshots/detail.png) |
| **搜索** | |
| ![搜索](screenshots/search.png) | |

---

## 主要特性

### 通用播放器

- 本机视频与网络流播放，支持 HLS / MP4 / DASH，清晰度切换、倍速播放、字幕与音轨选择、自动连播与续播进度。
- 播放列表预加载、下一集预取与平滑过渡、按剧独立倍速、进度条缩略图预览（雪碧图）。
- 播放页适配桌面窗口、手机、平板与 Android TV，支持全屏、画中画及后台播放。

### SourceProtocol V2 与 manifest 驱动界面

- **单文件 JS 源**：源导出 `__FP_SOURCE_V2 = { manifest, start, resume }`，通过步骤描述 HTTP 请求（支持并行步骤、同源重定向与宿主能力约束），不依赖本地 DLL、Go 网关或外部进程。
- **manifest 驱动导航与页面**：`ui.navigation` 定义侧栏导航，`ui.home_tabs` 定义首页频道，`ui.display` 定义横屏/竖屏封面、悬停预览、预览静音、彩色标签与时长等展示属性；宿主不硬编码具体源的页面内容。
- **通用 `ui_page` 页面**：支持页签、影片网格、数据网格、可点击跳转目标、排序/筛选、居中页码分页与跳页输入、滚动复位，以及 `filter_groups` 多维折叠筛选。
- **能力声明与裁剪**：manifest 通过 `capabilities` 声明支持的搜索、详情、分集、播放、下载、榜单、分类、筛选、资料库等能力；宿主据此显示或隐藏导航项、详情操作与资料库页签。
- **列表展示**：横屏/竖屏封面自适应、彩色分类标签、时长、动态预览视频、多张进度条雪碧图；详情页支持可点击元数据字段与多组相关推荐。

### 网络与安全

- **源级 ECH**：manifest 可声明 `ech: { enabled, domains }`，宿主默认关闭，仅对该源声明的域名启用 DoH + ECH（TLS 1.3）直连，不降级明文 SNI；支持 Cookie 持久化。
- **人机验证**：遇到 Cloudflare 挑战时，Windows 自动打开 Edge/Chrome 验证窗口（本地 ECH 转发代理）；Android 使用内置 WebView 验证页与本地代理；自动 JS 校验无需操作，交互式验证完成后自动捕获 Cookie 并重试原请求。
- **权限边界由宿主控制**：源不能自行扩大网络或媒体域名权限；允许的 origin、请求头、媒体域名后缀与固定媒体请求头由宿主内置策略授予。
- **更新测速**：客户端更新安装包前对多个候选线路做 Range 测速并按实测速度选择最优地址，失败自动回退。

### 下载与资料库

- 下载管理支持 HLS 分片与直链下载、百分比进度、并发分片、暂停/继续/取消、断点续传与队列管理。
- 下载列表跟随源声明比例显示横屏/竖屏封面，列表行直接提供暂停/继续/重试操作，排队任务也可暂停。
- 历史记录、收藏/点赞、追更/预约、下载等资料库按当前源能力与来源隔离；支持批量管理、离线播放与缓存清理。

### 体验与细节

- 列表页面使用内存缓存复用，切回同页签/筛选/排序/页码不重复请求；支持刷新强制重载。
- 分页与懒加载两种浏览方式可切换；切换页码、排序、筛选、Tab、搜索词或返回页面时自动回到顶部。
- 统一的加载动画、空状态、错误重试、按钮按压与焦点反馈；桌面窗口/全屏按尺寸动态等比缩放。
- 统一的播放与下载资源管理：封面/缩略图缓存、播放器复用、下载配额与失败重试。

---

## 技术栈

| 模块 | 技术 |
| --- | --- |
| Windows | Rust 1.92+、egui / eframe 0.38、Media Foundation、内置 alhazen-core 解码/渲染、rquickjs（QuickJS）、reqwest、rustls（ECH）、tokio、SQLite、image、NSIS 安装器 |
| Android | Kotlin、Android Views / RecyclerView / ViewPager2、Media3 ExoPlayer 1.11（HLS / DownloadManager）、OkHttp、Conscrypt 2.8（ECH）、Rhino JavaScript 运行时、Coil、AndroidX WebKit（验证页）、ZXing、协程、可选 FFmpeg 软解组件 |
| iOS | SwiftUI、AVPlayer / AVKit、JavaScriptCore、Combine、URLSession / Network、Keychain、SQLite、GitHub Actions（macOS 构建未签名 IPA） |
| 协议 | SourceProtocol V2 单文件 ES5 JavaScript、JSON manifest、HTTP / 并行步骤、宿主权限策略、DoH + ECH（TLS 1.3）、同源重定向跟随 |
| 存储与缓存 | SQLite（历史/收藏/下载/设置/按剧倍速）、内存页面缓存、封面与缩略图内存/磁盘缓存、HLS 分片缓存、下载 `.part` 断点续传 |

---

## 架构与设计

### 目录结构

```text
.
├── assets/             应用图标（PNG / ICO）
├── screenshots/        README 截图
├── desktop/            Windows 客户端（Rust）
│   ├── crates/         fp-app、fp-playback、fp-local-js、fp-protocol、fp-store 等
│   ├── vendor/         alhazen-core 与 re_mp4
│   └── installer/      NSIS 安装脚本（FreePlayer-Setup.exe）
├── android/            Android 客户端（Kotlin / Media3）
├── ios/                iOS 客户端（SwiftUI / AVPlayer）与 Xcode 工程
├── .github/workflows/  CI：iOS IPA 打包（ios.yml）
├── gateway/            SourceProtocol V2 脚本与协议文档
└── docs/               构建与发布说明
```

### 播放器宿主

- **协议层与界面层分离**：`fp-local-js` / `LocalJsV2Source` 等负责加载源脚本、执行 HTTP 步骤、注入宿主请求头与媒体策略；界面层只消费统一的 `Item`、`Episode`、`MediaPlan`、`UiPage` 等模型。
- **播放计划**：源返回 HLS / MP4 / DASH 播放计划与清晰度列表；媒体域名只允许落在宿主授予的白名单内。HLS 在 Windows 通过本地 loopback 代理转发并注入媒体头，在 Android 使用 Media3 `HlsMediaSource` + 自定义数据源工厂。
- **预览与雪碧图**：列表卡片可播放短 MP4 预览（Windows 悬停、Android 点按一次，再次进入详情）；进度条缩略图支持多张雪碧图按需加载，媒体请求头由宿主固定注入。
- **解码与兼容**：Windows 默认使用原生 Media Foundation 与内置解码/渲染核心；Android 以硬件解码为主，遇到不支持的编码时按需提示下载软解组件，不把大体积解码库打进安装包。
- **自定义源页面**：`ui.navigation` 与 `ui_page` 把导航、视频列表、数据网格、筛选、排序、分页和跳页统一成协议，新源只需返回数据，不用修改客户端界面代码。

### 更新与资料库

- **发布校验**：GitHub Release 提供 Windows 安装包、Android APK 与 `version.txt`、`sha256.txt`、`apk-sha256.txt`（iOS 未签名 IPA 可按需手动构建后附带 `ios-sha256.txt`）；客户端优先走镜像并自动回退直连，下载后校验 SHA-256。
- **数据库隔离**：历史、收藏、追更/预约、下载记录按源保存；切换源时界面只显示当前源的数据，避免不同源相互混用。
- **下载实现**：Windows 自行管理下载队列、分片并发、`.part` 与分片进度 sidecar；Android 基于 Media3 `DownloadManager` 与直接下载服务，支持前台服务、暂停/恢复、过期签名地址重试与本地离线播放。

### 性能优化

- **页面缓存**：`ui_page` 结果按页面/页签/排序/筛选/查询参数缓存，返回页面时直接复用，刷新时才重新请求。
- **并行请求**：协议支持 `parallel` 步骤并限制并发与体积预算；详情页相关推荐分组并发抓取。
- **图片与列表**：封面/头像/雪碧图按需下载并缓存；列表滚动复用视图，非可见卡片暂停预览解码与上传。
- **播放预加载**：首页与详情提前缓存播放计划，下一集提前预取；切换清晰度/选集复用同一播放器，减少黑屏与抖动。
- **下载效率**：HLS 分片批量并发下载、整段写入与按分片续传；直链支持 Range 续传与总量校验。
- **桌面缩放**：按窗口与全屏物理尺寸动态计算缩放因子，让侧栏、卡片、详情与播放器控件等比例适配高分屏。

---

## 下载

始终指向最新正式版（推荐使用镜像，GitHub 直连作为兜底）：

| 平台 | 固定下载地址 |
| --- | --- |
| Windows 安装包 | <https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe> |
| Windows（镜像） | <https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe> |
| Android APK | <https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk> |
| Android（镜像） | <https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk> |

- 更新校验文件随 Release 发布：`version.txt`、`sha256.txt`、`apk-sha256.txt`、`ios-sha256.txt`。
- iOS 源码在 `ios/`；如需安装包，可在 GitHub Actions 手动触发 `ios.yml` 构建未签名 IPA，或自行用 Xcode 构建。
- Windows 安装到 `%LOCALAPPDATA%\Programs\FreePlayer`，不需要管理员权限。
- Android 包名 `cn.freeplayer.mini`，要求 Android 7.0+（minSdk 24）。

---

## 构建

详细步骤见 [`docs/BUILDING.md`](docs/BUILDING.md)。

### Windows（简版）

需要 Rust（1.92+）、NASM、NSIS。

```powershell
cd desktop
cargo test -p fp-app
cargo build --release -p fp-app
& "C:\Program Files (x86)\NSIS\makensis.exe" installer\FreePlayer.nsi
# 产物：desktop\dist\FreePlayer-Setup.exe
```

### Android（简版）

需要 JDK 17+、Android SDK（compileSdk 36）。

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

发布签名通过 `android/keystore/keystore.properties` 配置，仓库不包含私钥或密码。

### iOS

工程文件位于 `ios/FreePlayerMini.xcodeproj`（由 `ios/project.yml` 生成）。

```bash
xcodebuild -project ios/FreePlayerMini.xcodeproj -scheme FreePlayerMini \
  -configuration Release -sdk iphoneos -derivedDataPath build/ios \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build
```

---

## 致谢与友链

- 界面交互与工程实现参考了 [MyDouyin](https://github.com/margbug01/MyDouyin) 的公开设计经验。

<img src="assets/linuxdo.png" width="20" height="20" alt="linux.do Logo"> [linux.do](https://linux.do) —— 真诚、友善、团结、专业，共建你我引以为荣之社区。

---

## 协议与合规

Free Player 只提供播放器、协议宿主和通用界面，**不内置、不托管、不分发任何影视内容**。所有内容均由用户自行添加的网关或本地 JS 源提供；请遵守当地法律法规与源站条款。

`gateway/` 中的协议脚本仅实现客户端与上游之间的协议适配，不包含媒体内容。协议字段、操作列表、宿主限制与部署方式见 [`gateway/README.md`](gateway/README.md)。

## License

[MIT](LICENSE)
