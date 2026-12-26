<div align="center">

<img src="assets/icon.png" width="128" alt="Free Player icon" />

# Free Player

**轻量、原生、跨平台的短剧 / 漫剧 / 影视播放器**

Windows（Rust + egui） · Android（Kotlin + Media3） · iOS（SwiftUI + AVPlayer）

<a href="https://github.com/net900/freeplayer/releases/latest"><img src="https://img.shields.io/github/v/release/net900/freeplayer?style=for-the-badge&logo=github&label=Release&color=2563EB" alt="Release"></a>
<a href="https://github.com/net900/freeplayer/releases"><img src="https://img.shields.io/github/downloads/net900/freeplayer/total?style=for-the-badge&logo=github&label=Downloads&color=0EA5E9" alt="Downloads"></a>
<a href="LICENSE"><img src="https://img.shields.io/github/license/net900/freeplayer?style=for-the-badge&label=License&color=22C55E" alt="License"></a>
<a href="https://github.com/net900/freeplayer/stargazers"><img src="https://img.shields.io/github/stars/net900/freeplayer?style=for-the-badge&logo=github&label=Stars&color=F59E0B" alt="Stars"></a>

<br>

<img src="https://img.shields.io/badge/Windows-10%20%2F%2011-0078D6?style=flat-square&logo=windows11&logoColor=white" alt="Windows">
<img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android">
<img src="https://img.shields.io/badge/iOS-SwiftUI-000000?style=flat-square&logo=apple&logoColor=white" alt="iOS">
<img src="https://img.shields.io/badge/Rust-1.92%2B-000000?style=flat-square&logo=rust" alt="Rust">
<img src="https://img.shields.io/badge/Kotlin-Media3-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin">
<img src="https://img.shields.io/badge/Swift-5-F05138?style=flat-square&logo=swift&logoColor=white" alt="Swift">

<br>

<a href="#preview">界面预览</a> ·
<a href="#features">核心特性</a> ·
<a href="#download">下载</a> ·
<a href="#architecture">技术架构</a> ·
<a href="#build">构建</a> ·
<a href="#compliance">协议与合规</a>

</div>

---

<a id="preview"></a>

## 🖼️ 界面预览

<div align="center">

| 首页 | 详情页 |
| :---: | :---: |
| <img src="screenshots/home.png" width="460" alt="首页"> | <img src="screenshots/detail.png" width="460" alt="详情页"> |
| **搜索** | **跨端一致体验** |
| <img src="screenshots/search.png" width="460" alt="搜索"> | 同一套交互语言与功能，覆盖桌面、手机、平板与 Android TV。 |

</div>

<a id="features"></a>

## ✨ 核心特性

<table>
<tr>
<td width="33%" valign="top">

### 🎬 原生播放

- HLS / MP4 / DASH 播放
- 清晰度切换、倍速、字幕与音轨
- 自动连播、续播进度、下一集预取
- 进度条缩略图预览（雪碧图）
- 全屏、画中画与后台播放

</td>
<td width="33%" valign="top">

### 📱 多端一致

- Windows：Rust + egui 原生桌面端
- Android：手机、平板、Android TV 共用安装包
- iOS：SwiftUI + AVPlayer 完整源码
- 统一的数据模型、界面语言与操作习惯

</td>
<td width="33%" valign="top">

### 🧩 可扩展内容协议

- 单文件 JavaScript 协议，无本地 DLL / 网关 / 外部进程
- manifest 驱动导航、首页频道与展示样式
- 通用页面支持页签、网格、筛选、排序与分页
- 能力声明控制界面入口，按需显示功能

</td>
</tr>
<tr>
<td width="33%" valign="top">

### 🔐 安全与隐私

- 权限边界由宿主统一控制
- 支持 ECH（TLS 1.3）加密连接
- 下载文件 SHA-256 校验
- 凭据仅保存在本机，不随内容脚本传递

</td>
<td width="33%" valign="top">

### 📥 下载与资料库

- HLS 分片与直链下载、并发与断点续传
- 暂停 / 继续 / 重试 / 取消 / 队列管理
- 历史、收藏、追更与下载按来源隔离
- 离线播放与缓存清理

</td>
<td width="33%" valign="top">

### ⚡ 体验与性能

- 页面级内存缓存，返回不重复请求
- 并行请求与详情预加载
- 封面 / 缩略图按需缓存
- 桌面窗口动态等比缩放，适配高分屏

</td>
</tr>
</table>

### 平台能力一览

| 能力 | Windows | Android | iOS |
| --- | :---: | :---: | :---: |
| 原生界面与播放内核 | ✅ Rust + egui + Media Foundation | ✅ Kotlin + Media3 | ✅ SwiftUI + AVPlayer |
| HLS / MP4 播放 | ✅ | ✅ | ✅ |
| 下载与离线播放 | ✅ | ✅ | — |
| 画中画 / 后台播放 | ✅ | ✅ | ✅ |
| 手机 / 平板 / TV 布局 | ✅ | ✅ | ✅ |
| 未签名 IPA 手动构建 | — | — | ✅ GitHub Actions |

<a id="download"></a>

## 📦 下载

<div align="center">

<a href="https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe">
  <img src="https://img.shields.io/badge/Windows-Download%20Setup-0078D6?style=for-the-badge&logo=windows11&logoColor=white" alt="Download for Windows">
</a>
&nbsp;&nbsp;
<a href="https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk">
  <img src="https://img.shields.io/badge/Android-Download%20APK-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Download for Android">
</a>

</div>

> [!TIP]
> 始终从 [最新正式版](https://github.com/net900/freeplayer/releases/latest) 下载。Release 同时提供 `version.txt`、`sha256.txt` 与 `apk-sha256.txt` 校验文件；客户端内置更新测速，自动在镜像与 GitHub 直连之间选择最快线路。

| 平台 | 推荐方式 | 说明 |
| --- | --- | --- |
| **Windows** | `FreePlayer-Setup.exe` | Windows 10 / 11 x64；安装到 `%LOCALAPPDATA%\Programs\FreePlayer`，无需管理员权限 |
| **Android** | `FreePlayer-Android.apk` | Android 7.0+（minSdk 24）；包名 `cn.freeplayer.mini`，支持手机、平板与 Android TV |
| **iOS** | 源码构建 | `ios/` 提供完整工程；可在 Actions 手动触发 `ios.yml` 生成未签名 IPA，或使用 Xcode 自签安装 |

<details>
<summary><b>镜像下载地址（GitHub 直连不可用时）</b></summary>
<br>

- Windows：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe>
- Android：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk>

</details>

<a id="architecture"></a>

## 🏗️ 技术架构

Free Player 只提供**播放器、协议宿主与通用界面**，不内置、不托管、不分发任何影视内容。播放内容与页面结构由用户自行添加的内容协议脚本提供。

```text
┌─────────────────────────────────────────────────────────────┐
│                        Free Player                          │
├───────────────────┬───────────────────┬─────────────────────┤
│      Windows      │      Android      │         iOS         │
│   Rust + egui     │ Kotlin + Media3   │  SwiftUI + AVPlayer │
│  QuickJS (rquickjs)│ Rhino JS Runtime │  JavaScriptCore     │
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
| **Windows** | Rust 1.92+、egui / eframe 0.38、Media Foundation、内置 alhazen-core 解码 / 渲染、rquickjs（QuickJS）、reqwest、rustls（ECH）、tokio、SQLite、image、NSIS |
| **Android** | Kotlin、Android Views / RecyclerView / ViewPager2、Media3 ExoPlayer 1.11（HLS / DownloadManager）、OkHttp、Conscrypt 2.8（ECH）、Rhino JavaScript 运行时、Coil、AndroidX WebKit、ZXing、协程、可选 FFmpeg 软解组件 |
| **iOS** | SwiftUI、AVPlayer / AVKit、JavaScriptCore、Combine、URLSession / Network、Keychain、SQLite、GitHub Actions |
| **协议** | SourceProtocol V2 单文件 ES5 JavaScript、JSON manifest、HTTP / 并行步骤、宿主权限策略、DoH + ECH（TLS 1.3）、同源重定向 |
| **存储与缓存** | SQLite、内存页面缓存、封面与缩略图内存 / 磁盘缓存、HLS 分片缓存、下载 `.part` 断点续传 |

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

- **界面与协议解耦**：协议层只负责加载脚本、执行网络步骤与注入宿主策略；界面层消费统一的 `Item` / `Episode` / `MediaPlan` / `UiPage` 模型。
- **播放计划与安全边界**：媒体域名与请求头由宿主白名单统一授予；HLS 在 Windows 通过本地 loopback 代理注入媒体头，在 Android 使用 Media3 `HlsMediaSource` 与自定义数据源。
- **原生解码优先**：Windows 使用 Media Foundation 与内置解码核心；Android 以硬件解码为主，遇到不支持的编码时按需提示下载软解组件，避免安装包膨胀。
- **更新校验**：客户端更新前对多个下载线路做 Range 测速，下载后校验 SHA-256；失败自动回退。
- **性能优化**：页面结果按参数缓存、协议并行步骤、预取下一集与预热播放计划、列表视图复用、封面按需缓存与按窗口尺寸动态缩放。

<a id="build"></a>

## 🛠️ 构建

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

## 🤝 致谢与友链

- 界面交互与工程实现参考了 [MyDouyin](https://github.com/margbug01/MyDouyin) 的公开设计经验。
- <img src="assets/linuxdo.png" width="18" height="18" alt="linux.do"> [linux.do](https://linux.do) —— 真诚、友善、团结、专业，共建你我引以为荣之社区。

<a id="compliance"></a>

## 📄 协议与合规

> [!IMPORTANT]
> Free Player **不内置、不托管、不分发任何影视内容**。所有内容均由用户自行添加的内容协议脚本提供；请遵守当地法律法规与相关站点条款。

`gateway/` 中的协议脚本仅实现客户端与上游之间的协议适配，不包含媒体内容。协议字段、操作列表、宿主限制与部署方式见 [`gateway/README.md`](gateway/README.md)。

## 📜 License

本项目基于 [MIT License](LICENSE) 开源。

<div align="center">

**如果 Free Player 对你有帮助，欢迎点一个 ⭐ Star 支持一下！**

<a href="https://github.com/net900/freeplayer/stargazers"><img src="https://img.shields.io/github/stars/net900/freeplayer?style=social" alt="GitHub stars"></a>

</div>
