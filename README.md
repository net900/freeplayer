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
  <a href="#方案对比">方案对比</a> ·
  <a href="#功能概览">功能概览</a> ·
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

- **Windows**：Rust + egui 原生桌面客户端，Media Foundation + 内置解码 / 渲染核心
- **Android**：Kotlin + Android Views + Media3 ExoPlayer，手机、平板与 Android TV 共用安装包
- **iOS**：SwiftUI + AVPlayer + JavaScriptCore，工程源码完整，可通过 GitHub Actions 手动打包未签名 IPA
- **协议**：SourceProtocol V2 单文件 JavaScript 协议与完整协议文档（`gateway/`）

> 旧的 Flutter / Dart 版本源码已归档，不再维护或用于构建：<https://github.com/net900/freeplayer_old_flutter>

---

## 界面预览

| 首页 | 详情页 | 搜索 |
| :---: | :---: | :---: |
| <img src="screenshots/home.png" width="300" alt="首页"> | <img src="screenshots/detail.png" width="300" alt="详情页"> | <img src="screenshots/search.png" width="300" alt="搜索"> |

---

## 核心特性

- **原生轻量**：Windows 使用 Rust + egui，Android 使用 Kotlin + Media3，iOS 使用 SwiftUI + AVPlayer；不打包 Chromium、WebView、Flutter 或 Electron 运行时。Windows 安装包约 11.4 MB，Android APK 约 8.8 MB。
- **解码器按需加载**：不预置 FFmpeg。Android 硬解不支持时按需下载约 2.5 MB 软解组件；Windows 仅 VVC/H.266 剧集按需下载约 119 MB 转码组件并缓存。
- **单文件协议扩展**：SourceProtocol V2 用单个 ES5 JavaScript 文件（≤ 2 MB）描述内容与页面，由 manifest 驱动导航、首页频道、展示样式和通用页面；不需要 DLL、Go 网关或外部进程。
- **全场景覆盖**：Windows、Android（手机 / 平板 / Android TV 同一安装包）与 iOS 使用同一套交互语言与数据模型；Android TV 支持遥控器焦点操作。
- **安全与隐私**：支持 DoH + ECH（TLS 1.3）直连，连接失败不退回明文 SNI；无广告、无第三方统计 SDK、无强制登录；凭据仅保存在本机，协议权限由宿主白名单统一约束。
- **差异化体验**：Android 支持一起看（同一 Wi-Fi 直连 / 跨网中继）、DLNA 投屏、跳过片头片尾、省流模式与音量增强；Windows 支持本地视频文件夹扫描、文件关联打开与外挂字幕。

---

## 方案对比

| 对比项 | Free Player（当前版本） | 旧版 Free Player（Flutter） | 常见跨平台封装方案 |
| --- | --- | --- | --- |
| 维护状态 | 持续维护 | 已归档，不再更新 | — |
| 界面与播放内核 | 各平台原生 UI 与系统解码：Rust + egui / Kotlin + Media3 / SwiftUI + AVPlayer | Flutter + media_kit（Dart） | 通常依赖内置 WebView 或跨平台引擎 |
| 支持平台 | Windows、Android（含 Android TV）、iOS | Windows、Android（arm64） | 视项目而定 |
| 安装包体量 | Windows 约 11.4 MB；Android 约 8.8 MB（含 32 / 64 位） | 需要携带 Flutter 引擎，Windows 另附 ffmpeg / ffprobe | 通常需随包分发更大的运行时 |
| 解码与软解 | 系统硬解优先；Android 约 2.5 MB 按需软解；Windows 仅 VVC 场景按需下载 | Flutter 播放内核 + ffmpeg / ffprobe | 常整包内置或不支持 |
| 协议扩展 | SourceProtocol V2 单文件 JS，无 DLL / 本地网关 / 外部进程 | SourceProtocol v1，可依赖本地网关或核心组件 | 常依赖本地服务或外部进程 |
| 安全连接 | 支持 DoH + ECH（视协议声明） | 无 ECH | 视项目而定 |
| 更新与校验 | 多线路测速 + SHA-256 校验 + 镜像回退 | 镜像更新 | 视项目而定 |
| 隐私 | 无广告、无统计 SDK、无强制登录 | 开源客户端，无内置内容 | 视项目而定 |

---

## 功能概览

- **播放**：HLS / MP4、清晰度切换、倍速（全局与按剧）、字幕与音轨、上次观看与续播、下一集预取、自动连播、进度条缩略图预览、画中画 / 后台播放（视平台）。
- **发现**：关键词搜索、搜索历史、搜索建议、热门搜索、分类筛选、榜单筛选、新片日历、专题页、标签页（视协议能力）。
- **详情**：剧集信息、评分 / 热度 / 集数、可点击标签、选集、上次观看定位、猜你喜欢与相关推荐（视协议能力）。
- **互动**：本集评论 / 剧评、回复、点赞、删除、举报、表情与图片、弹幕列表与发送、合并重复弹幕、屏蔽词、账号登录与云端同步（视协议能力）。
- **下载**：单集 / 整剧下载、画质选择、下载队列、并发下载、暂停 / 继续 / 重试 / 取消、断点续传、离线播放、缓存管理（Windows / Android）。
- **本地播放**：文件夹扫描、文件关联打开、外挂字幕、本地历史（Windows）。
- **一起看与投屏**：同一 Wi-Fi 直连、跨网络 MQTT 中继、房主同步控制、DLNA 投屏（Android）。
- **界面**：深色 / 浅色 / 跟随系统、字体与字号、手机 / TV 模式切换、Android TV 遥控器焦点、桌面动态缩放（视平台）。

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
