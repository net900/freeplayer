<p align="center">
  <img src="assets/icon.png" width="112" alt="Free Player icon">
</p>

<h1 align="center">Free Player</h1>

<p align="center">
开源、原生、无广告的多端播放器<br>
Windows · Android · Android TV · iOS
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
  <img src="https://img.shields.io/badge/Android%20TV-supported-3DDC84?style=flat-square&logo=androidtv&logoColor=white" alt="Android TV">
  <img src="https://img.shields.io/badge/iOS-17.0%2B-000000?style=flat-square&logo=apple&logoColor=white" alt="iOS">
  <img src="https://img.shields.io/badge/Rust-1.92%2B-000000?style=flat-square&logo=rust" alt="Rust">
  <img src="https://img.shields.io/badge/Kotlin-Media3-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin">
  <img src="https://img.shields.io/badge/Swift-5-F05138?style=flat-square&logo=swift&logoColor=white" alt="Swift">
</p>

<p align="center">
  <a href="#截图">截图</a> ·
  <a href="#推荐源">推荐源</a> ·
  <a href="#核心特性">核心特性</a> ·
  <a href="#与旧版对比">与旧版对比</a> ·
  <a href="#下载">下载</a> ·
  <a href="#构建">构建</a> ·
  <a href="#常见问题">常见问题</a> ·
  <a href="#反馈">反馈</a> ·
  <a href="#协议与合规">协议与合规</a>
</p>

---

## 简介

Free Player 是一个开源的多端播放器客户端，只提供播放器、协议宿主和通用界面，不内置、不托管、不分发任何影视内容。内容和页面由用户自行添加的 SourceProtocol V2 脚本提供。

Windows 版使用 Rust + egui 和系统 Media Foundation；Android 版使用 Kotlin + Media3，手机/平板与 Android TV 分别提供 `FreePlayer-Android.apk` 与 `FreePlayer-Android-TV.apk`（TV 版为独立包名 `cn.freeplayer.mini.tv`，可同时安装）；iOS 版使用 SwiftUI + AVPlayer，Release 提供未签名 IPA，需自行签名后安装。

旧的 Flutter 版本已归档，不再维护：<https://github.com/net900/freeplayer_old_flutter>

---

## 截图

<p align="center">
  <img src="screenshots/home.png" width="88%" alt="桌面端首页">
</p>
<p align="center"><sub>桌面端首页 · 某短剧推荐流</sub></p>

<p align="center">
  <img src="screenshots/detail.png" width="48%" alt="桌面端详情页">
  <img src="screenshots/search.png" width="48%" alt="桌面端搜索">
</p>
<p align="center"><sub>桌面端详情页与搜索</sub></p>

### iOS

模拟器截图，内容源为某短剧和极光影视。

<p align="center">
  <img src="screenshots/ios-hongguo-feed.png" width="23%" alt="iOS 某短剧推荐流">
  <img src="screenshots/ios-hongguo-discover.png" width="23%" alt="iOS 某短剧排行榜">
  <img src="screenshots/ios-hongguo-detail.png" width="23%" alt="iOS 某短剧详情页">
</p>
<p align="center"><sub>iOS · 某短剧：推荐、发现与详情</sub></p>

<p align="center">
  <img src="screenshots/ios-jiguang-home.png" width="23%" alt="iOS 极光影视首页">
  <img src="screenshots/ios-jiguang-discover.png" width="23%" alt="iOS 极光影视排行榜">
  <img src="screenshots/ios-jiguang-detail.png" width="23%" alt="iOS 极光影视详情页">
</p>
<p align="center"><sub>iOS · 极光影视：首页、发现与详情</sub></p>

---

## 推荐源

客户端不内置、不打包任何内容脚本，但提供了云端推荐源列表，可以在内容源页面直接下载、添加和检查更新。目前列表中有：

| 推荐源 | 内容 |
| --- | --- |
| 某短剧 | 真人短剧、漫剧，支持推荐、分类、搜索、评论弹幕与登录同步 |
| 黄果短剧 | 18+ 短剧，包含 AI 短剧、AI 漫剧、专题、排行榜、评论回复等 |
| 极光影视 | 全网影视剧、番剧、Netflix、海外剧等，支持 1080P 直连播放 |
| ThisAv | 18+ 内容，支持多清晰度 HLS 播放与相关推荐 |

其中黄果短剧和 ThisAv 含 18+ 内容，请确认你已成年并遵守当地法律法规。

推荐源由第三方提供和维护，客户端只提供下载与 SHA-256 校验入口，不代表官方运营或背书。列表会随云端更新，以客户端内显示为准；请只添加你信任的源。

---

## 核心特性

- **体积小、原生实现**：Windows 安装包约 11 MB，Android APK 约 9 MB（同时包含 arm64-v8a 与 armeabi-v7a）。Windows 使用 Rust + egui 和 Media Foundation，Android 使用 Kotlin + Media3，iOS 使用 SwiftUI + AVPlayer，不打包 Chromium、WebView、Flutter 或 Electron 运行时。
- **Android TV 独立版**：`FreePlayer-Android-TV.apk` 强制启用 10-foot 界面（深色影院配色、悬浮胶囊顶栏、白色焦点选中态、海报白色焦点环）与完整遥控器焦点路径；所有输入框按确认键即可打开「手机扫码输入」（同 Wi-Fi 局域网网页回传）或「遥控器键盘」，搜索、源地址/脚本、登录验证码等常用输入框旁常驻扫码按钮；TV 包单独更新，不会误装手机版。
- **解码器按需下载**：不预置 FFmpeg。Android 遇到硬解不支持的编码时按需下载约 2.5 MB 软解组件；Windows 只在播放 VVC/H.266 时按需下载约 119 MB 的 FFmpeg 转码组件，转码结果会缓存在本地。
- **一起看和投屏（Android）**：同一 Wi-Fi 下自动直连，不同网络通过公共 MQTT 中继同步。房主控制剧集和进度，其他人自动跟随；只同步片名、集数、进度、倍速和播放状态，不传输视频。支持 DLNA 投屏到同一 Wi-Fi 下的电视。
- **Android 播放细节**：支持跳过片头片尾（全局或按剧自定义）、移动网络自动省流、音量增强（+4 / +8 dB）、长按 2 倍速并锁定、播放器手势与屏幕锁定，以及画中画、自动小窗和后台播放。
- **Windows 本地播放**：支持本地视频、文件夹扫描、文件关联打开和外挂字幕。
- **干净、无广告**：没有广告和第三方统计 SDK，不强制登录；不登录也可以使用本地和匿名功能。历史、收藏和搜索记录保存在本机 SQLite，iOS 凭据保存在 Keychain。评论、弹幕、登录、云端同步、下载等与内容相关的功能由所添加的协议脚本决定。
- **ECH 与权限控制**：支持 DoH + ECH（TLS 1.3），握手失败不会回退到明文 SNI。遇到人机验证时 Windows 打开系统浏览器，Android 打开内置 WebView，完成后自动重试。协议能访问的域名、请求头和媒体域名由宿主白名单控制。
- **单文件协议扩展**：SourceProtocol V2 是单个 ES5 JavaScript 文件（不超过 2 MB），通过 manifest 定义导航、首页频道、页面和展示属性，不需要 DLL、Go 网关或本地服务。

---

## 与旧版对比

| 项目 | Free Player（当前版本） | 旧版 Free Player（Flutter） |
| --- | --- | --- |
| 实现 | Windows：Rust + egui + Media Foundation；Android：Kotlin + Media3；iOS：SwiftUI + AVPlayer | Flutter + Dart；播放使用 media_kit；Windows 更新器为 Go |
| 支持平台 | Windows 10 / 11 x64；Android 7.0+（arm64-v8a、armeabi-v7a）；iOS 17.0+ | Windows；Android（仅 arm64） |
| 安装包 | Windows 约 11 MB；Android 约 9 MB（包含两个 ABI）；iOS 未签名 IPA 约 8 MB | 包含 Flutter 引擎；Windows 运行目录另附 ffmpeg / ffprobe |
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
  <a href="https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android-TV.apk">
    <img src="https://img.shields.io/badge/Android%20TV-Download%20APK-0D0F14?style=for-the-badge&logo=androidtv&logoColor=white" alt="Download for Android TV">
  </a>
  <a href="https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-iOS-unsigned.ipa">
    <img src="https://img.shields.io/badge/iOS-Download%20IPA-000000?style=for-the-badge&logo=apple&logoColor=white" alt="Download for iOS">
  </a>
</p>

| 平台 | 文件 | 安装说明 |
| --- | --- | --- |
| Windows | `FreePlayer-Setup.exe` | Windows 10 / 11 x64；安装到 `%LOCALAPPDATA%\Programs\FreePlayer`，不需要管理员权限 |
| Android | `FreePlayer-Android.apk` | Android 7.0+（minSdk 24）；包名 `cn.freeplayer.mini`；手机和平板 |
| Android TV | `FreePlayer-Android-TV.apk` | Android TV 专用版；包名 `cn.freeplayer.mini.tv`；10-foot 深色界面、遥控器焦点导航、扫码/遥控器输入，可与手机版同时安装 |
| iOS | `FreePlayer-iOS-unsigned.ipa` | iOS 17.0+；包名 `cn.freeplayer.mini`；未签名 IPA，需用全能签等工具自行签名后安装 |

下载安装后：

1. 打开 Free Player，进入内容源页面；
2. 添加你自己的 SourceProtocol V2 脚本或网关地址；
3. 返回首页即可开始使用。播放、搜索、评论、下载等功能取决于添加的协议脚本。

Release 同时提供 `version.txt`、`sha256.txt`、`apk-sha256.txt` 和 `ios-sha256.txt`；TV 版校验文件为 `tv-apk-sha256.txt`。Windows 和 Android 客户端更新前会对多个下载线路测速，下载完成后校验 SHA-256。

<details>
<summary>镜像下载地址（GitHub 直连不可用时）</summary>
<br>

- Windows：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe>
- Android：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk>
- Android TV：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android-TV.apk>
- iOS：<https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-iOS-unsigned.ipa>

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
# 手机/平板产物：app/build/outputs/apk/release/app-release.apk

# Android TV 独立版（buildType tv，包名 cn.freeplayer.mini.tv）
./gradlew :app:testTvUnitTest :app:assembleTv
# 产物：app/build/outputs/apk/tv/app-tv.apk
# 或一键打包并校验：./tools/build_android_tv.sh
```

发布签名读取 `android/keystore/keystore.properties`，仓库不包含私钥和密码。

### iOS

工程文件为 `ios/FreePlayerMini.xcodeproj`（由 `ios/project.yml` 生成）。

```bash
xcodebuild -project ios/FreePlayerMini.xcodeproj -scheme FreePlayerMini \
  -configuration Release -sdk iphoneos -derivedDataPath build/ios \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build
```

正式版 Release 提供未签名 IPA。也可以在 GitHub Actions 手动触发 `ios.yml`，或按上面的命令自行构建，再签名安装。

---

## 常见问题

**Free Player 内置影视内容吗？**
不内置。客户端只提供播放器、协议宿主和通用界面，内容与页面由用户自行添加的协议脚本提供。

**为什么安装包只有 10 MB 左右？**
三端分别使用 Rust + egui + Media Foundation、Kotlin + Media3 和 SwiftUI + AVPlayer，不打包 Chromium、WebView、Flutter 或 Electron 运行时。Android 软解组件约 2.5 MB，Windows 的 VVC 转码组件约 119 MB，均只在需要时下载，不随安装包分发。

**如何更新？**
Windows 和 Android 支持应用内检查更新，下载前会做多线路测速，下载后校验 SHA-256。也可以从 [GitHub Releases](https://github.com/net900/freeplayer/releases/latest) 手动下载覆盖安装。iOS 从同一页面下载未签名 IPA，签名后再安装。

**iOS 怎么安装？**
从 [GitHub Releases](https://github.com/net900/freeplayer/releases/latest) 下载 `FreePlayer-iOS-unsigned.ipa`，用全能签等工具自行签名后安装。仓库也提供完整 iOS 源码和 Xcode 工程。

---

## 反馈

遇到问题或有功能建议，欢迎提交 [Issue](https://github.com/net900/freeplayer/issues)。提交代码前可以先看 [`docs/BUILDING.md`](docs/BUILDING.md)。

---

## 致谢与友链

- 界面交互与工程实现参考了 [MyDouyin](https://github.com/margbug01/MyDouyin) 的公开设计经验。
- AI 辅助开发：[DeepSeek](https://github.com/deepseek-ai)。
- <img src="assets/linuxdo.png" width="18" height="18" alt="linux.do"> [linux.do](https://linux.do) —— 真诚、友善、团结、专业，共建你我引以为荣之社区。

---

## 协议与合规

> [!IMPORTANT]
> Free Player 不内置、不托管、不分发任何影视内容。所有内容均由用户自行添加的协议脚本提供；请遵守当地法律法规和相关站点条款。

`gateway/` 中的协议脚本只负责客户端与上游之间的协议适配，不包含媒体内容。协议字段、操作列表、宿主限制和部署方式见 [`gateway/README.md`](gateway/README.md)。

## License

本项目基于 [MIT License](LICENSE) 开源。
