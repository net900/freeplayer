<p align="center">
  <img src="assets/icon.png" width="120" alt="Free Player icon">
</p>

<h1 align="center">Free Player</h1>

<p align="center">
轻量、原生的多端短剧 / 漫剧 / 影视播放器<br>
Windows（Rust + egui） · Android（Kotlin + Media3） · iOS（SwiftUI + AVPlayer）
</p>

<p align="center">
  <a href="https://github.com/net900/freeplayer/releases/latest"><img src="https://img.shields.io/github/v/release/net900/freeplayer?style=for-the-badge&logo=github&label=Release&color=2563EB" alt="Release"></a>
  <a href="https://github.com/net900/freeplayer/releases"><img src="https://img.shields.io/github/downloads/net900/freeplayer/total?style=for-the-badge&logo=github&label=Downloads&color=0EA5E9" alt="Downloads"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/net900/freeplayer?style=for-the-badge&label=License&color=22C55E" alt="License"></a>
  <a href="https://github.com/net900/freeplayer/stargazers"><img src="https://img.shields.io/github/stars/net900/freeplayer?style=for-the-badge&logo=github&label=Stars&color=F59E0B" alt="Stars"></a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Windows-10%20%2F%2011-0078D6?style=flat-square&logo=windows11&logoColor=white" alt="Windows">
  <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android">
  <img src="https://img.shields.io/badge/iOS-16.0%2B-000000?style=flat-square&logo=apple&logoColor=white" alt="iOS">
  <img src="https://img.shields.io/badge/Rust-1.92%2B-000000?style=flat-square&logo=rust" alt="Rust">
  <img src="https://img.shields.io/badge/Kotlin-Media3-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin">
  <img src="https://img.shields.io/badge/Swift-5-F05138?style=flat-square&logo=swift&logoColor=white" alt="Swift">
</p>

<p align="center">
  <a href="#界面预览">界面预览</a> ·
  <a href="#核心特性">核心特性</a> ·
  <a href="#数据与优势">数据与优势</a> ·
  <a href="#平台支持">平台支持</a> ·
  <a href="#下载">下载</a> ·
  <a href="#技术架构">技术架构</a> ·
  <a href="#构建">构建</a> ·
  <a href="#常见问题">常见问题</a> ·
  <a href="#协议与合规">协议与合规</a>
</p>

---

## 简介

Free Player 是一个只提供播放器、协议宿主与通用界面的多端客户端，不内置、不托管、不分发任何影视内容。播放内容与页面结构由用户自行添加的内容协议脚本提供。

客户端使用各平台原生技术栈实现：

- **Windows**：Rust + egui 原生桌面客户端，Media Foundation + 内置解码 / 渲染核心
- **Android**：Kotlin + Android Views + Media3 ExoPlayer，手机、平板与 Android TV 共用安装包
- **iOS**：SwiftUI + AVPlayer + JavaScriptCore，工程源码完整，可通过 GitHub Actions 手动打包未签名 IPA
- **协议**：SourceProtocol V2 单文件 JavaScript 协议与完整协议文档（`gateway/`）

> 旧的 Flutter / Dart 版本源码已迁移到独立归档仓库，不再维护或用于构建：<https://github.com/net900/freeplayer_old_flutter>

---

## 界面预览

| 首页 | 详情页 | 搜索 |
| :---: | :---: | :---: |
| <img src="screenshots/home.png" width="300" alt="首页"> | <img src="screenshots/detail.png" width="300" alt="详情页"> | <img src="screenshots/search.png" width="300" alt="搜索"> |

---

## 核心特性

### 轻量原生

- Windows 使用 Rust + egui + Media Foundation；Android 使用 Kotlin + Media3；iOS 使用 SwiftUI + AVPlayer。
- 不内置 Chromium / WebView / Electron / Flutter 运行时，不依赖 .NET / JVM / Node。
- 不预置大体积解码库：Android 硬解不支持的编码按需下载约 2.5 MB 软解组件；Windows 仅在遇到系统无法解码的 VVC/H.266 剧集时，才按需下载约 119 MB 的 FFmpeg 组件转码并缓存。
- 安装包体量：Windows 约 11.4 MB，Android 约 8.8 MB。

### 播放体验

- HLS / MP4 网络播放与本机视频播放。
- 清晰度切换、倍速播放、全局默认倍速与按剧倍速、字幕与音轨选择、自动连播。
- 上次观看定位、续播进度、下一集预取、播放计划预加载与平滑切集。
- 进度条缩略图预览（多张雪碧图按需加载）。
- 全屏、画中画 / 自动小窗、后台播放与锁屏控制（Android / iOS）。
- 播放器手势：双击播放或暂停、左右滑动调进度、长按 2× 倍速并可锁定、锁定屏幕（Android）。
- 音量增强：提供 +4 dB / +8 dB 等档位，按设备能力自动适配（Android）。
- 自动跳过片头片尾：支持全局与按剧自定义秒数，或采用内容提供的片头 / 片尾标记（Android）。
- 省流模式：检测到移动网络时自动暂停自动播放与预加载，不影响主动播放、下载与更新；手动关闭后不再自动开启（Android）。
- 本地视频：文件夹扫描、系统文件关联打开、外挂字幕（Windows）。
- 播放器右键菜单：播放 / 暂停、全屏、选集、详情、程序内最大化（Windows）。

### 多端与 TV

- Windows 10 / 11 x64 桌面端。
- Android 7.0+（minSdk 24），提供 arm64-v8a 与 armeabi-v7a，手机、平板与 Android TV 共用安装包。
- iOS 16.0+ 完整源码与 Xcode 工程，支持手动构建未签名 IPA。
- Android TV 遥控器焦点操作与电视布局（Android）。
- 手机模式 / TV 模式切换，界面语言支持简体中文与 English（Android）。
- 深色 / 浅色 / 跟随系统主题，字体与字号设置。
- 桌面窗口按物理尺寸动态等比缩放，适配高分屏与全屏（Windows）。

### 一起看与投屏（Android）

- 一起看：同一 Wi-Fi 自动直连；不同网络经公共 MQTT 中继同步。
- 房主控制剧集、播放与进度，加入者自动跟随；只同步片名、集数、进度、倍速与播放状态，不传输视频。
- DLNA 投屏：搜索同一 Wi-Fi 下的电视并投屏播放。

### 发现、搜索与详情

- 关键词搜索、搜索历史、搜索建议、热门搜索（视协议能力）。
- 分类筛选、榜单与榜单筛选、新片日历、专题页、标签页（视协议能力）。
- 详情页：剧集信息、选集、评分 / 热度 / 集数等元数据、可点击标签、猜你喜欢与相关推荐（视协议能力）。
- 卡片展示：更新集数、评分、热度、分类标签、横竖屏封面自适应、时长与彩色徽标（视协议能力）。
- 通用页面：页签、影片网格、数据网格、排序、筛选、页码分页与跳页、惰性加载切换。

### 评论、弹幕与账号

- 本集评论 / 剧评、回复、评论点赞、删除自己的评论、举报、表情与评论图片（视协议能力）。
- 弹幕列表、发送弹幕、合并重复弹幕、屏蔽词设置（视协议能力）。
- 二维码登录、浏览器验证码登录与短信验证码登录（视平台与协议能力）。
- 登录后云端同步收藏 / 点赞 / 追更 / 预约 / 历史 / 播放进度（视协议能力）。
- 观看历史、本机收藏与搜索记录保存在本机 SQLite；iOS 账号凭据保存于系统 Keychain。

### 下载与资料库

- 单集下载、整剧下载、选择集数与下载画质选择。
- HLS 分片与直链下载、并发下载、进度百分比、暂停 / 继续 / 重试 / 取消、断点续传（Windows / Android）。
- 后台下载与下载通知（Android 前台服务；Windows 本地下载队列）。
- 离线播放、下载完成长度校验、缓存上限与缓存清理。
- 历史记录、收藏 / 点赞、追更、预约、下载按账号与来源隔离，支持批量管理。
- 视频缓存上限、封面缓存与缓存清理；清除数据等操作需二次确认（视平台）。

### 设置与个性化

- 主题：深色 / 浅色 / 跟随系统。
- 字体与字号：系统字体与自定义字号，应用后全局生效。
- 播放偏好：默认清晰度、全局默认倍速、按剧独立倍速、自动播放下一集、预加载下一条 / 下一集、仅 Wi-Fi 预加载（Android）。
- 弹幕显示、弹幕合并与屏蔽词设置（视平台与协议能力）。
- 存储管理：视频缓存上限、封面缓存、清除视频缓存与清除全部数据（需确认）。
- 列表翻页方式：跟随内容默认 / 页码分页 / 惰性加载（Android）。

### 安全、隐私与更新

- 无广告、无第三方统计 SDK；意见反馈仅在用户主动提交时发送。
- 凭据只保存在本机；播放保持匿名，账号态由宿主管理。
- 权限边界由宿主控制：协议脚本不能自行扩大允许的 origin、请求头与媒体域名。
- 支持 DoH + ECH（TLS 1.3）直连（视协议声明）。
- 遇到 Cloudflare 人机验证时，Windows 打开系统浏览器验证窗口，Android 使用内置 WebView 验证页；验证完成后自动捕获 Cookie 并重试原请求。
- 客户端更新支持多线路 Range 测速、镜像与直连自动回退，下载完成后校验 SHA-256。
- 每次发布提供 `version.txt`、`sha256.txt`、`apk-sha256.txt` 校验文件。

### 可扩展内容协议

- SourceProtocol V2 单文件 ES5 JavaScript，无本地 DLL、无 Go 网关、无外部进程。
- manifest 驱动导航、首页频道、展示样式与能力声明。
- 通用页面协议：页签、网格、数据网格、排序、筛选、分页、跳页与多维折叠筛选。
- 支持 HTTP 步骤、并行步骤、同源重定向与宿主请求 / 响应预算限制。
- 通过 `capabilities` 按需显示或隐藏导航项、详情操作与资料库页签。

### 性能优化

- 页面结果按页面 / 页签 / 排序 / 筛选 / 查询参数缓存，返回页面直接复用，刷新才重新请求。
- 详情相关推荐并行抓取；首页与详情页提前预取下一集与播放计划。
- 封面、头像、缩略图按需下载并缓存；列表滚动复用视图，不可见卡片暂停预览解码。
- 下载分片批量并发、整段写入与按分片续传；桌面端动态缩放与首帧优化。

---

## 数据与优势

以下数据来自 Free Player 0.2.5 正式发布包（具体数值随版本与平台略有差异）：

| 指标 | 数据 | 说明 |
| --- | --- | --- |
| Windows 安装包 | 约 11.4 MB | Rust + egui + 系统 Media Foundation，无 Chromium / Electron |
| Android APK | 约 8.8 MB | 同时包含 arm64-v8a 与 armeabi-v7a |
| Android 软解组件 | 约 2.5 MB（按需） | 仅硬解不支持的编码才下载，加载前 SHA-256 校验 |
| Windows VVC 组件 | 约 119 MB（按需） | 仅 VVC/H.266 剧集需要，转码为 H.264 后缓存 |
| 内置影视内容 | 0 | 只提供播放器、协议宿主与通用界面 |
| 广告 / 第三方统计 SDK | 0 / 0 | 仅主动提交反馈时发送反馈内容 |
| 强制登录 | 否 | 本地与匿名功能可直接使用 |
| 协议脚本 | 单文件 ≤ 2 MB | 无 DLL、无本地网关、无外部进程 |
| 更新校验 | SHA-256 + 多线路测速 | 下载前测速，下载后校验，失败自动回退 |
| 支持平台 | 3 端 | Windows 10 / 11 x64、Android 7.0+、iOS 16.0+ |
| 界面主题 | 3 种 | 深色 / 浅色 / 跟随系统 |
| 额外运行时依赖 | 无 | 不依赖 .NET / JVM / Node / 浏览器内核 |
| 本地数据存储 | SQLite | 历史 / 收藏 / 下载 / 设置 / 按剧倍速；iOS 凭据使用 Keychain |

### 方案对比

| 维度 | Free Player | 传统跨平台封装客户端 |
| --- | --- | --- |
| 界面与播放 | 各平台原生 UI 与解码栈 | 通常依赖内置 WebView / 跨平台引擎 |
| 安装包体量 | Windows 约 11.4 MB，Android 约 8.8 MB | 通常需要随包分发更大的运行时 |
| 软解能力 | Android 约 2.5 MB 按需下载；Windows 仅 VVC 场景按需下载 | 常整包内置或不支持 |
| 协议扩展 | 单文件 JS 协议，无 DLL / 本地网关 | 常依赖本地服务或外部进程 |
| 隐私 | 无广告、无统计 SDK、无强制登录 | 视项目而定 |
| 覆盖设备 | 桌面、手机、平板、Android TV | 视项目而定 |

---

## 平台支持

| 能力 | Windows | Android | iOS |
| --- | :---: | :---: | :---: |
| 原生界面与播放内核 | Rust + egui + Media Foundation | Kotlin + Media3 | SwiftUI + AVPlayer |
| HLS / MP4 播放 | 支持 | 支持 | 支持 |
| 本地视频与文件夹扫描 | 支持 | — | — |
| 下载与离线播放 | 支持 | 支持 | — |
| 画中画 / 后台播放 | — | 支持 | 支持 |
| 手机 / 平板 / TV 布局 | — | 支持 | — |
| 一起看 / DLNA 投屏 | — | 支持 | — |
| 跳过片头片尾 / 省流模式 | — | 支持 | — |
| 按需软解组件 | 支持（VVC） | 支持 | — |
| 评论 / 弹幕 | 支持 | 支持 | 支持 |
| 主题切换 | 支持 | 支持 | 支持 |
| 未签名 IPA 手动构建 | — | — | 支持 |

---

## 下载

<p align="center">
  <a href="https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe">
    <img src="https://img.shields.io/badge/Windows-Download%20Setup-0078D6?style=for-the-badge&logo=windows11&logoColor=white" alt="Download for Windows">
  </a>
  <a href="https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk">
    <img src="https://img.shields.io/badge/Android-Download%20APK-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Download for Android">
  </a>
</p>

| 平台 | 文件 | 系统要求与说明 |
| --- | --- | --- |
| Windows | `FreePlayer-Setup.exe` | Windows 10 / 11 x64；安装到 `%LOCALAPPDATA%\Programs\FreePlayer`，无需管理员权限 |
| Android | `FreePlayer-Android.apk` | Android 7.0+（minSdk 24）；包名 `cn.freeplayer.mini`，支持手机、平板与 Android TV |
| iOS | 源码构建 | 需要 iOS 16.0+；可通过 GitHub Actions 手动触发 `ios.yml` 生成未签名 IPA，或使用 Xcode 自签安装 |

- 始终从 [最新正式版](https://github.com/net900/freeplayer/releases/latest) 下载。
- Release 提供 `version.txt`、`sha256.txt` 与 `apk-sha256.txt` 校验文件；客户端更新内置多线路测速与 SHA-256 校验。

<details>
<summary><b>镜像下载地址（GitHub 直连不可用时）</b></summary>
<br>

- Windows：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe>
- Android：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk>

</details>

---

## 技术架构

Free Player 只提供播放器、协议宿主与通用界面，不内置、不托管、不分发任何影视内容。播放内容与页面结构由用户自行添加的内容协议脚本提供。

```text
┌─────────────────────────────────────────────────────────────┐
│                        Free Player                          │
├───────────────────┬───────────────────┬─────────────────────┤
│      Windows      │      Android      │         iOS         │
│   Rust + egui     │ Kotlin + Media3   │  SwiftUI + AVPlayer │
│ QuickJS (rquickjs)│ Rhino JS Runtime  │  JavaScriptCore     │
├───────────────────┴───────────────────┴─────────────────────┤
│              SourceProtocol V2 单文件 JS 协议层              │
│         manifest · HTTP / 并行步骤 · 宿主权限策略            │
├─────────────────────────────────────────────────────────────┤
│   统一模型：Item · Episode · MediaPlan · UiPage · Comment   │
├─────────────────────────────────────────────────────────────┤
│        本地存储：SQLite · 缓存 · 下载队列 · 播放进度          │
└─────────────────────────────────────────────────────────────┘
```

### 技术栈

| 模块 | 技术 |
| --- | --- |
| Windows | Rust 1.92+、egui / eframe 0.38、Media Foundation、内置 alhazen-core 解码 / 渲染、rquickjs（QuickJS）、reqwest、rustls（ECH）、tokio、SQLite、image、NSIS |
| Android | Kotlin、Android Views / RecyclerView / ViewPager2、Media3 ExoPlayer 1.11（HLS / DownloadManager）、OkHttp、Conscrypt 2.8（ECH）、Rhino JavaScript 运行时、Coil、AndroidX WebKit、ZXing、协程、可选 FFmpeg 软解组件 |
| iOS | SwiftUI、AVPlayer / AVKit、JavaScriptCore、Combine、URLSession / Network、Keychain、SQLite、GitHub Actions |
| 协议 | SourceProtocol V2 单文件 ES5 JavaScript、JSON manifest、HTTP / 并行步骤、宿主权限策略、DoH + ECH（TLS 1.3）、同源重定向 |
| 存储与缓存 | SQLite、内存页面缓存、封面与缩略图内存 / 磁盘缓存、HLS 分片缓存、下载 `.part` 断点续传 |

### 目录结构

```text
.
├── assets/              应用图标与 README 资源
├── screenshots/         界面截图
├── desktop/             Windows 客户端（Rust + egui）
│   ├── crates/          fp-app / fp-playback / fp-local-js / fp-protocol / fp-store ...
│   ├── vendor/          alhazen-core 与 re_mp4
│   └── installer/       NSIS 安装脚本
├── android/             Android 客户端（Kotlin + Media3）
├── ios/                 iOS 客户端（SwiftUI + AVPlayer）与 Xcode 工程
├── gateway/             内容协议脚本与协议文档
├── docs/                构建与发布说明
└── .github/workflows/   CI（iOS 未签名 IPA 打包）
```

### 设计要点

- **界面与协议解耦**：协议层负责加载脚本、执行网络步骤与注入宿主策略；界面层消费统一的 `Item` / `Episode` / `MediaPlan` / `UiPage` 模型。
- **播放计划与安全边界**：媒体域名与请求头由宿主白名单统一授予；HLS 在 Windows 通过本地 loopback 代理注入媒体头，在 Android 使用 Media3 `HlsMediaSource` 与自定义数据源。
- **原生解码优先**：Windows 使用 Media Foundation 与内置解码核心；Android 以硬件解码为主，遇到不支持的编码时按需提示下载软解组件，避免安装包膨胀。
- **更新校验**：客户端更新前对多个下载线路做 Range 测速，下载后校验 SHA-256；失败自动回退。
- **性能优化**：页面结果按参数缓存、协议并行步骤、预取下一集与预热播放计划、列表视图复用、封面按需缓存与按窗口尺寸动态缩放。

---

## 构建

完整步骤、环境要求与发布清单见 [`docs/BUILDING.md`](docs/BUILDING.md)。

<details>
<summary><b>Windows（Rust + NSIS）</b></summary>
<br>

需要 Rust 1.92+、NASM 与 NSIS。

```powershell
cd desktop
cargo test -p fp-app
cargo build --release -p fp-app
& "C:\Program Files (x86)\NSIS\makensis.exe" installer\FreePlayer.nsi
# 产物：desktop\dist\FreePlayer-Setup.exe
```

</details>

<details>
<summary><b>Android（Kotlin + Gradle）</b></summary>
<br>

需要 JDK 17+ 与 Android SDK（compileSdk 36）。

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

发布签名通过 `android/keystore/keystore.properties` 配置，仓库不包含私钥或密码。

</details>

<details>
<summary><b>iOS（SwiftUI / Xcode）</b></summary>
<br>

工程文件位于 `ios/FreePlayerMini.xcodeproj`（由 `ios/project.yml` 生成）。

```bash
xcodebuild -project ios/FreePlayerMini.xcodeproj -scheme FreePlayerMini \
  -configuration Release -sdk iphoneos -derivedDataPath build/ios \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build
```

也可以在 GitHub Actions 中手动触发 `ios.yml` 工作流，下载未签名 IPA 后自行签名安装。

</details>

---

## 常见问题

<details>
<summary><b>Free Player 内置影视内容吗？</b></summary>
<br>

不内置、不托管、不分发任何影视内容。客户端只提供播放器、协议宿主与通用界面，内容与页面由用户自行添加的内容协议脚本提供。

</details>

<details>
<summary><b>为什么安装包可以做到 11.4 MB / 8.8 MB？</b></summary>
<br>

三端均使用系统原生 UI 与解码能力，不打包 Chromium、WebView 或跨平台引擎运行时。Android 软解组件约 2.5 MB、在硬解不支持时按需下载；Windows 仅在 VVC/H.266 场景按需下载 FFmpeg 转码组件，均不随安装包分发。

</details>

<details>
<summary><b>如何更新客户端？</b></summary>
<br>

Windows 与 Android 支持应用内检查更新：下载前对多个线路测速，下载完成后校验 SHA-256，再安装并重启。也可以从 [GitHub Releases](https://github.com/net900/freeplayer/releases/latest) 手动下载覆盖安装。

</details>

<details>
<summary><b>iOS 如何安装？</b></summary>
<br>

仓库提供完整 iOS 源码与 Xcode 工程，可在 GitHub Actions 手动触发 `ios.yml` 下载未签名 IPA，再使用证书签名或侧载工具安装。

</details>

---

## 致谢与友链

- 界面交互与工程实现参考了 [MyDouyin](https://github.com/margbug01/MyDouyin) 的公开设计经验。
- <img src="assets/linuxdo.png" width="18" height="18" alt="linux.do"> [linux.do](https://linux.do) —— 真诚、友善、团结、专业，共建你我引以为荣之社区。

---

## 协议与合规

> [!IMPORTANT]
> Free Player 不内置、不托管、不分发任何影视内容。所有内容均由用户自行添加的内容协议脚本提供；请遵守当地法律法规与相关站点条款。

`gateway/` 中的协议脚本仅实现客户端与上游之间的协议适配，不包含媒体内容。协议字段、操作列表、宿主限制与部署方式见 [`gateway/README.md`](gateway/README.md)。

## License

本项目基于 [MIT License](LICENSE) 开源。
