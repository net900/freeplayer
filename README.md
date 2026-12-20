<p align="center">
  <img src="assets/icon.png" width="112" alt="Free Player icon">
</p>

<h1 align="center">Free Player</h1>

<p align="center">
轻量、原生、多端的短剧 / 漫剧 / 影视播放器：Windows（Rust + egui）与 Android（Kotlin + Media3）。
</p>

---

## ⚠️ 旧版源码已不再使用

本仓库从 **v0.1.7** 起发布的是全新的原生客户端源码：

- **Windows**：Rust + egui + 原生 Media Foundation 播放后端（`desktop/`）
- **Android**：Kotlin + Android Views + Media3 ExoPlayer（`android/`）
- **网关脚本**：SourceProtocol V2 红果脚本与协议文档（`gateway/`）

旧的 Flutter / Dart 版本源码已迁移到独立归档仓库，**不再维护、不再合并、也不再用于构建发布包**：

> 旧版归档：<https://github.com/net900/freeplayer_old_flutter>

旧版客户端仍然可以通过本仓库的 Release 正常检查和下载更新；Windows 旧版 Flutter 客户端使用的静默安装参数（`/VERYSILENT`、`/DIR=` 等）已在新的安装包中兼容。

---

## 界面预览

| 首页 | 详情页 |
| :---: | :---: |
| ![首页](screenshots/home.png) | ![详情页](screenshots/detail.png) |
| **搜索** | |
| ![搜索](screenshots/search.png) | |

---

## 下载

始终指向最新正式版（推荐使用镜像，GitHub 直连作为兜底）：

| 平台 | 固定下载地址 |
| --- | --- |
| Windows 安装包 | <https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe> |
| Windows（镜像） | <https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe> |
| Android APK | <https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk> |
| Android（镜像） | <https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk> |

更新校验文件同样随 Release 固定发布：

- `version.txt`
- `sha256.txt`（Windows 安装包 SHA-256）
- `apk-sha256.txt`（Android APK SHA-256）

Windows 安装到当前用户目录（`%LOCALAPPDATA%\Programs\FreePlayer`），不需要管理员权限；可从桌面和开始菜单启动。

---

## v0.1.7 更新内容

### 客户端更新与网关更新

- **应用内在线更新**：Windows 与 Android 都从 GitHub Releases 检查更新，优先走 `v4.gh-proxy.org` 镜像，失败后回退 GitHub 直连。
- **Windows 自动更新**：显示下载进度并校验 SHA-256；下载完成后自动退出当前程序、静默安装并重新打开。
- **Android 自动更新**：显示下载进度并校验 SHA-256；下载完成后自动调起系统安装器，替换后自动重启应用。
- **兼容旧版 Flutter 客户端更新**：继续发布 `version.txt`、`sha256.txt`、`apk-sha256.txt` 与固定文件名资产；NSIS 安装包兼容旧版 Inno Setup 的 `/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /CLOSEAPPLICATIONS /DIR=...` 参数。
- **网关更新检测**：启动后在后台检测已安装的本地网关脚本版本；发现更新时提示用户「下载更新并重载网关」，更新后自动重载当前源。
- **不再内置红果 JS**：Windows 与 Android 安装包都不再打包红果脚本；首次使用时从部署地址下载并缓存，之后按网关更新流程升级：
  - <https://freeplayer.8a5.cn/sources/hongguo-v2.js>
- **移除演示源**：播放源列表不再出现「演示本地源 / 演示内容」，首次启动引导也不再推荐演示源。
- **首次启动与切换源走云端推荐**：Android 首次启动不再预置硬编码的「红果完整版 / 极光」等源，而是从官方推荐接口（`https://freeplayer.8a5.cn/api/sources?featured=1`）拉取并展示；安装并选中某个源后，下次启动会直接进入该源。
- **手机端体验修复**：播放页顶部清晰度/线路按钮可正常点击切换；「我的」页面顶部新增常驻「问题反馈」入口。

### 播放修复与体验

- **修复自动下一集跳集**：修复加密流复用播放器切换时旧流 `Ended` 状态被当成本集再次触发自动下一集的问题（例如 101 播完直接跳到 103）；现在按当前剧集列表顺序稳定进入下一集。
- **播放页更简洁**：PC 播放页顶部不再显示标题与副标题行，画面更干净。
- **进度条雪碧图预览**：红果 V2 播放计划补充 `big_thumbs` 缩略图雪碧图信息；PC 悬停进度条、Android 拖动进度条可看到对应时间点的画面预览。
- **新增倍速**：新增 `2.5×`、`3×`、`5×`（Android 同时保留原有全部档位）。
- **按剧独立倍速**：
  - 在播放页修改倍速只影响当前这部剧，整部剧后续集数沿用该速度；
  - 未单独设置过的剧集继续使用设置里的全局默认倍速；
  - 例如：A 剧设为 3×，切到 B 剧仍使用全局 1×；B 剧设为 5× 后整部 B 剧都是 5×，再切到 C 剧仍回到全局 1×；
  - 全局默认倍速可在 PC「设置 → 播放」或 Android「设置 → 播放」中修改。

### 红果 V2 功能（PC / Android）

- 推荐 / 真人剧 / 漫剧 / 关注多频道首页，榜单、分类、新剧、追剧日历、搜索与联想。
- 详情页完整信息：状态、预约、追更、角色、系列、原著小说、相关推荐、相关作品、剧评与评论。
- 弹幕、评论、点赞、收藏、追更、预约、播放进度上报与云端历史 / 收藏 / 点赞（登录后走云端并支持分页）。
- 登录使用统一的「验证码登录」（浏览器完成验证码流程），PC 与 Android 共用同一套会话处理。
- V2 多线路播放、PUGC 1001 回退、加密流解密、DASH 动态流、HEVC 播放与可选的 H.264 转码兜底。
- 4K/清晰度切换、自动连播、预加载、下载与离线缓存、本机视频播放。

---

## 仓库结构

```text
.
├── assets/             应用图标（PNG / ICO）
├── screenshots/        README 截图
├── desktop/            Windows 客户端（Rust）
│   ├── crates/         fp-app、fp-playback、fp-local-js、fp-protocol、fp-store 等
│   ├── vendor/         alhazen-core 与 re_mp4（含 5× 倍速与切换竞态修复）
│   └── installer/      NSIS 安装脚本（FreePlayer-Setup.exe）
├── android/            Android 客户端（Kotlin / Media3）
├── gateway/            红果 SourceProtocol V2 网关脚本与协议文档
└── docs/               构建与发布说明
```

### Windows 客户端

- 入口：`desktop/crates/fp-app`
- 播放：`desktop/crates/fp-playback`（原生 Media Foundation + 内置 alhazen-core 解码/渲染）
- 源协议：`desktop/crates/fp-local-js`（QuickJS 跑 V2 JS）、`fp-protocol`
- 存储：`desktop/crates/fp-store`（SQLite，本地历史/收藏/按剧倍速等）
- 安装包脚本：`desktop/installer/FreePlayer.nsi`

### Android 客户端

- 入口：`android/app/src/main/java/cn/freeplayer/mini`
- 播放：Media3 ExoPlayer + 自研 DirectPlayback / 本地离线缓存
- 源协议：`LocalJsV2Source`、协议 V2 宿主与 `RemoteV2Script`（从网关地址下载并缓存红果脚本）
- 更新：`AppUpdater` + `UpdateActivity` + `PackageReplacedReceiver`

### 网关脚本

`gateway/hongguo-v2.js` 是红果短剧的 SourceProtocol V2 脚本。把它部署到：

```text
https://freeplayer.8a5.cn/sources/hongguo-v2.js
```

客户端不会再打包该脚本；旧版本缓存的脚本会在启动后的后台更新检测中发现变化并提示「更新并重载」。协议字段、操作列表和宿主限制见 [`gateway/README.md`](gateway/README.md)。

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

---

## 更新与发布说明

发布新版本时，在 GitHub Release 上传以下固定文件名资产即可被新旧客户端识别：

- `FreePlayer-Setup.exe`
- `FreePlayer-Android.apk`
- `version.txt`（仅包含版本号，如 `0.1.7`）
- `sha256.txt`（Windows 安装包 SHA-256，小写十六进制）
- `apk-sha256.txt`（Android APK SHA-256，小写十六进制）

客户端检查逻辑：

1. 读取 `version.txt`（镜像优先，直连兜底），与当前版本比较；
2. 读取对应的 SHA-256 文件；
3. 从 `releases/latest/download/` 下载固定文件名安装包并校验；
4. Windows 静默执行安装器并自动重启；Android 调起系统安装器并在替换后自动拉起。

> 说明：旧版 Flutter Android 客户端使用旧包名与调试签名，新版 Android 客户端使用独立包名 `cn.freeplayer.mini` 与发布签名。旧版 Android 客户端可以检测并下载新版 APK，但系统会将其作为独立新应用安装（旧版 Windows 客户端则可原地覆盖升级）。

---

## 协议与合规

Free Player 只提供播放器、协议宿主和空壳界面，**不内置、不托管、不分发任何影视内容**。所有内容均由用户自行添加的网关或本地 JS 源提供；请遵守当地法律法规与源站条款。

红果 V2 网关脚本仅实现客户端与上游之间的协议适配，不包含媒体内容。

## License

[MIT](LICENSE)
