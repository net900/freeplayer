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
  <a href="#截图">截图</a> ·
  <a href="#核心特性">核心特性</a> ·
  <a href="#与旧版对比">与旧版对比</a> ·
  <a href="#下载">下载</a> ·
  <a href="#构建">构建</a> ·
  <a href="#常见问题">常见问题</a> ·
  <a href="#协议与合规">协议与合规</a>
</p>

---

## 简介

Free Player 是一个开源的多端播放器客户端，只提供播放器、协议宿主和通用界面，不内置、不托管、不分发任何影视内容。内容和页面由用户自行添加的 SourceProtocol V2 脚本提供。

Windows 版使用 Rust + egui 和系统 Media Foundation；Android 版使用 Kotlin + Media3，手机、平板和 Android TV 共用一个安装包；iOS 版使用 SwiftUI + AVPlayer，提供完整工程源码，可通过 GitHub Actions 手动打包未签名 IPA。

旧的 Flutter 版本已归档，不再维护：<https://github.com/net900/freeplayer_old_flutter>

---

## 截图

| 首页 | 详情页 | 搜索 |
| :---: | :---: | :---: |
| <img src="screenshots/home.png" width="300" alt="首页"> | <img src="screenshots/detail.png" width="300" alt="详情页"> | <img src="screenshots/search.png" width="300" alt="搜索"> |

---

## 核心特性

- Windows 安装包 11.4 MB，Android APK 8.8 MB（同时包含 arm64-v8a 和 armeabi-v7a）。不预置 FFmpeg：Android 遇到硬解不支持的编码时按需下载约 2.5 MB 软解组件；Windows 只有播放 VVC/H.266 时才下载约 119 MB 的 FFmpeg 转码组件。
- Windows 使用 Rust + egui 和 Media Foundation，Android 使用 Kotlin + Media3，iOS 使用 SwiftUI + AVPlayer，不打包 Chromium、WebView、Flutter 或 Electron 运行时。
- 协议是单个 ES5 JavaScript 文件（SourceProtocol V2，不超过 2 MB），通过 manifest 定义导航、首页频道、页面和展示属性；不需要 DLL、Go 网关或本地服务。
- Android 安装包同时支持手机、平板和 Android TV，支持遥控器焦点操作。
- 支持 DoH + ECH（TLS 1.3），握手失败时不会回退到明文 SNI。遇到人机验证时，Windows 打开系统浏览器，Android 打开内置 WebView，完成后自动重试。
- 历史、收藏和搜索记录保存在本机 SQLite，iOS 凭据保存在 Keychain；无广告、无第三方统计 SDK、不强制登录。协议允许访问的域名、请求头和媒体域名由宿主白名单控制。
- Android 支持一起看（同一 Wi-Fi 直连或跨网中继）、DLNA 投屏、跳过片头片尾、省流模式和音量增强；Windows 支持本地视频、文件夹扫描、文件关联和外挂字幕。

---

## 与旧版对比

| 项目 | Free Player 0.2.5 | 旧版 Free Player（Flutter） |
| --- | --- | --- |
| 实现 | Windows：Rust + egui + Media Foundation；Android：Kotlin + Media3；iOS：SwiftUI + AVPlayer | Flutter + Dart；播放使用 media_kit；Windows 使用 Go 更新器 |
| 支持平台 | Windows 10 / 11 x64；Android 7.0+（arm64-v8a、armeabi-v7a）；iOS 16+（源码） | Windows；Android（仅 arm64） |
| 安装包 | Windows 11.4 MB；Android 8.8 MB（包含两个 ABI） | 包含 Flutter 引擎；Windows 运行目录另附 ffmpeg / ffprobe |
| 视频解码 | Windows：Media Foundation，VVC 按需下载 FFmpeg 转码；Android：硬解优先，不支持的编码按需下载约 2.5 MB 软解组件 | 使用 media_kit（libmpv）；Windows 运行目录另附 ffmpeg / ffprobe |
| 扩展协议 | SourceProtocol V2：单个 ES5 JavaScript 文件（不超过 2 MB），无网关或本地组件 | SourceProtocol v1：在线网关或本地 JS；部分功能依赖源提供的本地网关 / 核心组件 |
| ECH | 支持 DoH + ECH（视协议声明） | 未实现 ECH |
| 更新 | 应用内检查更新，多线路测速，SHA-256 校验；Windows 使用 NSIS，Android 下载 APK | 应用内检查更新，镜像优先；Windows 使用 Go 更新器 + Inno Setup |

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

| 平台 | 文件 | 说明 |
| --- | --- | --- |
| Windows | `FreePlayer-Setup.exe` | Windows 10 / 11 x64；安装到 `%LOCALAPPDATA%\Programs\FreePlayer`，不需要管理员权限 |
| Android | `FreePlayer-Android.apk` | Android 7.0+（minSdk 24）；包名 `cn.freeplayer.mini`，支持手机、平板和 Android TV |
| iOS | 源码构建 | iOS 16.0+；可通过 GitHub Actions 手动触发 `ios.yml` 生成未签名 IPA，或自行用 Xcode 构建 |

Release 同时提供 `version.txt`、`sha256.txt` 和 `apk-sha256.txt`。客户端更新前会对多个下载线路做测速，下载完成后校验 SHA-256。

<details>
<summary>镜像下载地址</summary>
<br>

- Windows：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe>
- Android：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk>

</details>

---

## 构建

完整步骤和环境要求见 [`docs/BUILDING.md`](docs/BUILDING.md)。

### Windows

需要 Rust 1.92+、NASM 和 NSIS。

```powershell
cd desktop
cargo test -p fp-app
cargo build --release -p fp-app
& "C:\Program Files (x86)\NSIS\makensis.exe" installer\FreePlayer.nsi
# 产物：desktop\dist\FreePlayer-Setup.exe
```

### Android

需要 JDK 17+ 和 Android SDK（compileSdk 36）。

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

发布签名读取 `android/keystore/keystore.properties`，仓库不包含私钥和密码。

### iOS

工程文件为 `ios/FreePlayerMini.xcodeproj`（由 `ios/project.yml` 生成）。

```bash
xcodebuild -project ios/FreePlayerMini.xcodeproj -scheme FreePlayerMini \
  -configuration Release -sdk iphoneos -derivedDataPath build/ios \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build
```

也可以在 GitHub Actions 手动触发 `ios.yml`，下载未签名 IPA 后自行签名安装。

---

## 常见问题

**Free Player 内置影视内容吗？**
不内置。客户端只提供播放器、协议宿主和通用界面，内容与页面来自用户自行添加的协议脚本。

**为什么安装包是 11.4 MB / 8.8 MB？**
三端均使用系统原生 UI 和解码能力，不打包 Chromium、WebView 或跨平台引擎。Android 软解组件约 2.5 MB，Windows 的 VVC 转码组件约 119 MB，均只在需要时下载，不随安装包分发。

**如何更新？**
Windows 和 Android 支持应用内检查更新，下载前会做多线路测速，下载后校验 SHA-256。也可以从 [GitHub Releases](https://github.com/net900/freeplayer/releases/latest) 手动下载覆盖安装。

**iOS 怎么安装？**
仓库提供完整 iOS 源码和 Xcode 工程。可以在 GitHub Actions 手动触发 `ios.yml` 下载未签名 IPA，再自行签名或侧载安装。

---

## 致谢与友链

- 界面交互与工程实现参考了 [MyDouyin](https://github.com/margbug01/MyDouyin) 的公开设计经验。
- <img src="assets/linuxdo.png" width="18" height="18" alt="linux.do"> [linux.do](https://linux.do) —— 真诚、友善、团结、专业，共建你我引以为荣之社区。

---

## 协议与合规

> [!IMPORTANT]
> Free Player 不内置、不托管、不分发任何影视内容。所有内容均由用户自行添加的协议脚本提供；请遵守当地法律法规和相关站点条款。

`gateway/` 中的协议脚本只负责客户端与上游之间的协议适配，不包含媒体内容。协议字段、操作列表、宿主限制和部署方式见 [`gateway/README.md`](gateway/README.md)。

## License

本项目基于 [MIT License](LICENSE) 开源。
