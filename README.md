<p align="center">
  <img src="assets/icon.png" width="112" alt="Free Player icon">
</p>

<h1 align="center">Free Player</h1>

<p align="center">
轻量、原生、多端的短剧 / 漫剧 / 影视播放器：Windows（Rust + egui）、Android（Kotlin + Media3）与 iOS（SwiftUI + AVPlayer）。
</p>

---

## ⚠️ 旧版源码已不再使用

本仓库从 **v0.1.7** 起发布的是全新的原生客户端源码：

- **Windows**：Rust + egui + 原生 Media Foundation 播放后端（`desktop/`）
- **Android**：Kotlin + Android Views + Media3 ExoPlayer（`android/`）
- **iOS**：SwiftUI + AVPlayer + JavaScriptCore（`ios/`，可通过 GitHub Actions 打包未签名 IPA）
- **网关脚本**：SourceProtocol V2 脚本与协议文档（`gateway/`）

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
- `ios-sha256.txt`（iOS 未签名 IPA SHA-256）

iOS 源码保留在 `ios/`；推送 `v*` 标签后由 GitHub Actions 自动构建未签名 IPA 并附加到对应 Release（也可自行用 Xcode 构建）。

Windows 安装到当前用户目录（`%LOCALAPPDATA%\Programs\FreePlayer`），不需要管理员权限；可从桌面和开始菜单启动。

---

## v0.2.1 更新内容

### V2 协议与通用页面

- **manifest 驱动界面**：源可在 manifest 中声明 `ui.navigation`（左侧导航）、`ui.home_tabs`（首页频道）与 `ui.display`（横屏/竖屏封面、悬停预览、预览静音、彩色标签、时长等展示属性），宿主不再硬编码导航与页面内容。
- **通用 `ui_page` 页面**：支持页签、影片网格、数据网格、可点击跳转目标、排序/筛选、居中页码分页与跳页输入、滚动复位；支持 `filter_groups` 多维折叠筛选（年份、年龄、身高、罩杯等）。
- **翻页方式设置**：Windows / Android「设置 → 浏览」可选择跟随源默认、页码分页或懒加载；页面数据使用内存缓存复用，切回不重复请求，刷新按钮可强制重新加载。
- **同源重定向与超时**：V2 请求允许同源 301/302/303/307/308 跳转（最多 5 跳，跨源仍禁止）；ECH 请求同样在加密连接内跟随同源跳转，并允许更长的交互验证等待时间。
- **媒体请求头**：白名单媒体域名下的封面与进度条雪碧图请求自动注入宿主固定请求头，修复部分 CDN 图片和缩略图 403。

### 列表、预览与详情

- **卡片展示**：按源声明的比例展示横屏/竖屏封面、彩色标签与时长；Windows 悬停播放动态预览（带加载动画与失败提示，持续刷新更流畅），Android 点击一次播放预览、再次点击进入详情。
- **进度条雪碧图**：支持多张雪碧图按需加载；加载时显示进度提示，失败时显示不可用说明。
- **详情页改版**：更大的封面、更紧凑的标题字号、可直接点击跳转的信息标签（发行日期、番号、标题、演员、类型、系列、发行商、导演、标签等）；支持多组相关推荐（如相同演员、相同类型、最新内容等），推荐卡片同样带彩色标签、时长与动态预览。
- **交互修复**：修复首次点击收藏图标不刷新的问题；按窗口/全屏尺寸动态等比缩放，不再留下大片空白。
- **能力过滤**：宿主按 manifest 的 `capabilities` 隐藏当前源不支持的导航项、详情操作与资料库页签（如追更、预约等）。

### 下载与资料库

- **下载百分比**：HLS 下载按已完成分片数计算百分比，下载详情显示百分比与已下载大小，进度条正常填充；直链下载继续显示字节进度。
- **下载列表封面**：跟随源声明比例显示横屏/竖屏封面，不再固定竖屏。
- **暂停与续传**：下载列表行直接提供暂停 / 继续 / 重试按钮；排队中的任务也可以暂停；暂停保留已下载分片，继续时从断点续传。

### 发布信息

- Windows 0.2.1：`FreePlayer-Setup.exe`，SHA-256 `5c4da8c9eb0ecebcf8a45cb2b0a2217a67a4e8f9334960692082c50b61ba9f10`
- Android 0.2.1（versionCode 20）：`FreePlayer-Android.apk`，SHA-256 `f826f4ecce06c26120fe951c561f80b5c5fb6ff54a0b696e32e18ab6a87a8de3`
- iOS 源码版本 0.2.1（build 20），推送 tag 后由 Actions 构建未签名 IPA 并附加到 Release。

---

## v0.2.0 更新内容

### ECH 免代理直连与 V2 协议扩展

- 新增 **V2 示例源脚本**：首页/频道、搜索、详情、分集、HLS 播放（360p/480p/720p/1080p）、榜单与分类；支持横屏封面、短动态预览视频、多张进度条雪碧图（`extra.thumbs.urls`/`count`）。
- **源级 ECH**：V2 源可在 `manifest.ech` 声明域名，宿主默认关闭，仅对该源声明的域名启用 DoH + ECH（TLS 1.3）直连，不降级明文 SNI；Windows 使用 rustls ECH，Android 使用 Conscrypt 2.8 ECH；支持 Cookie 持久化。
- **Cloudflare 安全验证**：ECH 请求遇到 `Just a moment...`/`cf-mitigated: challenge` 时，Windows 自动打开 Edge/Chrome 验证窗口（本地 ECH 转发代理，自动 JS 挑战无需操作，Turnstile 可人工完成）；Android 打开内置 WebView 验证页（`ProxyController` + 本地代理）；完成后自动捕获 `cf_clearance` 等 Cookie 并重试原请求。
- **V2 播放扩展**：支持 HLS 播放计划（宿主媒体头注入，Windows loopback HLS 代理 / Android Media3 HlsMediaSource）；`play(preview=true)` 可返回短 MP4 动态预览；进度条雪碧图支持多张按需加载；协议文档同步更新。

### 版本更新测速

- 程序内更新安装包前并发对 `wget.la`、`v4.gh-proxy.org`、`gh-proxy.org` 与 GitHub 原生地址做 256 KB Range 测速，按实测速度选择最优线路，失败自动回退下一候选（Windows/Android）。
- Windows 版访问部分 CDN 时使用 HTTP/2 + 规范请求头，避免被 WAF 403。

### 发布信息

- Windows 0.2.0：`FreePlayer-Setup.exe`，SHA-256 `2124ceb2109738433b2d2f6f4f6ed40cc585ad76fd09b24dbf7882642efd32db`
- Android 0.2.0（versionCode 19）：`FreePlayer-Android.apk`，SHA-256 `17cf7bb9a94d5a584b96a0a19422495e6632d7a63c816524b0863d6a813936ec`
- iOS 源码版本 0.2.0（build 19），推送 tag 后由 Actions 构建未签名 IPA 并附加到 Release。

---

## v0.1.9 更新内容

### 扫码登录修复

- 修复二维码扫描后手机端已显示“已确认”、客户端无响应或回到过期的问题：改用服务端状态决定二维码过期（保留 10 分钟上限），不再按本机时间提前停止轮询；放宽可信确认跳转域名与路径，支持跳转失败回退会话 Cookie、从会话 Cookie 派生 `x-tt-token`、Android 数字状态解析、Windows 轮询 Cookie/token 状态保存；失败时显示具体原因。
- 修复 Android/Windows 扫码登录确认链路及登录失败提示。

### Windows 启动失败修复与云端兜底

- 修复部分用户更新后出现 **“加载失败，重试”**：云端部署的脚本使用 CRLF 换行，而 `.sha256` 是 Git LF 内容的哈希，导致无本地缓存的用户首次启动校验失败。现在 sidecar 校验同时接受原始字节与 CRLF↔LF 规范化后的哈希（Android/Windows 的源更新与推荐源安装同步兼容）。
- **本地 JS 兜底**：Windows 默认启动优先使用本地缓存脚本，不依赖云端；云端不可用、校验失败或脚本过期时，继续使用本地缓存或 `%APPDATA%\FreePlayer2\sources` 下已安装的本地 JS 源，不再卡在启动失败。旧缓存首页读取失败时会自动刷新一次云端脚本。
- 启动失败界面显示具体失败原因并写入日志，方便排查。

### 发布信息

- Windows 0.1.9；Android 0.1.9（versionCode 18）。iOS 源码版本同步为 0.1.9，但本次不打包、不发布 IPA。

---

## v0.1.8 更新内容

### 扫码登录修复（0.1.8 重新上传）

- **扫码确认后无响应修复**：修复登录二维码约 60 秒有效期下客户端按本机时间提前停止轮询、确认跳转域名/路径限制过严、会话 Cookie 与 `x-tt-token` 派生缺失、Android 数字状态解析失败及 Windows 轮询 Cookie 未保存等问题；登录失败会显示明确原因。三端版本号保持 0.1.8，已重新上传同版本安装包/IPA。

### 三端播放体验

- **自动下一集平滑过渡**：Android 使用双 TextureView 180ms 交叉淡化并提前到剩余 180 秒预加载；iOS 预取下一集播放计划、保留旧帧并用封面 0.22 秒淡入淡出；Windows 切集使用变暗/亮起过渡并保留长剧集预选计划，H.264 解码器释放等待缩短。
- **软解按需下载（不内置）**：Android/Windows 安装包仍不打包 FFmpeg；遇到硬解失败的片源时再由用户确认下载约 2.5 MB 软解组件；修复“没有可用播放地址 + 反复弹下载框”的死循环；离线剧集软解直接播放本地文件，软解/预加载/TV 重建保留音轨与字幕选择。
- **画面缩放**：Android“适应画面 / 铺满裁剪”在所有方向生效。
- **手势与后台返回**：Android 底部系统手势区不再误切下一集；从桌面重新进入保留栈顶播放页。
- **分享图标**：补齐 Material Icons 字体缺失的分享图标并新增字形覆盖测试。
- **弹幕/搜索/评论/选集**：弹幕 20 秒去重、分页去重与游标保护；搜索历史固定在搜索框下方；选集加载更多不跳组；评论/回复翻页修复。

### 内容源与首页

- **首页快速首屏**：网关 1.0.4 新增 `__feed_fast`（feed/hero），发现页卡片先返回，大体积续页交给下次分页；Android/Windows 宿主均已接入。
- **改编作品封面修复**：不再用父专辑封面顶替子剧封面，缺失封面按 ID 补齐；Android 复用列表项加载失败恢复占位图。
- **源更新双文件校验**：支持 `脚本.js` + `脚本.js.sha256`，检查更新只请求小体积 sidecar，只有哈希变化才下载完整 JS 并校验；旧服务端无 sidecar 自动回退。
- **首页新鲜直载**：Android/iOS 不再恢复旧首页快照，避免先显示旧数据再跳新数据。
- **网关 1.0.4 审查修复**：相关作品并行/缓存/封面/搜索、UTF-8 游标、榜单 meta、账号隔离缓存、播放匿名化、清晰度保留与去重、弹幕游标/去重、搜索 limit、进度冷却等。

### 三端一致性与稳定性

- **三次自查审计修复**：Android/iOS/Windows 修复 V2 重复源选择、本地脚本丢失无法更新、评论/选集分页游标、通知重开元数据、离线清晰度按钮、缓存与历史覆盖、账号刷新/登出、PiP 晚启动恢复、图片私有地址校验、HEVC 直接播放、HLS 下载变体分段、网关路径前缀与登录凭据、`fp-media` 截断范围解密等问题。

### 构建与发布

- 新增 `ios/` 源码与 `.github/workflows/ios.yml`：推送到 `v*` 标签或手动触发时，在 macOS runner 上构建未签名 IPA，并上传到 Release 资产 `FreePlayer-iOS-unsigned.ipa`（以及 `ios-sha256.txt`）。未签名 IPA 需使用自己的证书或侧载工具重签后安装。
- Windows、Android、iOS 版本统一为 **0.1.8**（Android versionCode 17，iOS build 17）。

---

## v0.1.7 历史更新内容

### 客户端更新与网关更新

- **应用内在线更新**：Windows 与 Android 都从 GitHub Releases 检查更新，优先走 `v4.gh-proxy.org` 镜像，失败后回退 GitHub 直连。
- **Windows 自动更新**：显示下载进度并校验 SHA-256；下载完成后自动退出当前程序、静默安装并重新打开。
- **Android 自动更新**：显示下载进度并校验 SHA-256；下载完成后自动调起系统安装器，替换后自动重启应用。
- **兼容旧版 Flutter 客户端更新**：继续发布 `version.txt`、`sha256.txt`、`apk-sha256.txt` 与固定文件名资产；NSIS 安装包兼容旧版 Inno Setup 的 `/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /CLOSEAPPLICATIONS /DIR=...` 参数。
- **网关更新检测**：启动后在后台检测已安装的本地网关脚本版本；发现更新时提示用户「下载更新并重载网关」，更新后自动重载当前源。
- **不再内置内容源脚本**：Windows 与 Android 安装包都不再打包内容源脚本；首次使用时从部署地址下载并缓存，之后按网关更新流程升级。
- **移除演示源**：播放源列表不再出现「演示本地源 / 演示内容」，首次启动引导也不再推荐演示源。
- **首次启动与切换源走云端推荐**：Android 首次启动不再预置硬编码的旧源，而是从官方推荐接口拉取并展示；安装并选中某个源后，下次启动会直接进入该源。
- **手机端体验修复**：播放页顶部清晰度/线路按钮可正常点击切换；「我的」页面顶部新增常驻「问题反馈」入口。

### 播放修复与体验

- **修复自动下一集跳集**：修复加密流复用播放器切换时旧流 `Ended` 状态被当成本集再次触发自动下一集的问题（例如 101 播完直接跳到 103）；现在按当前剧集列表顺序稳定进入下一集。
- **播放页更简洁**：PC 播放页顶部不再显示标题与副标题行，画面更干净。
- **进度条雪碧图预览**：V2 播放计划补充 `big_thumbs` 缩略图雪碧图信息；PC 悬停进度条、Android 拖动进度条可看到对应时间点的画面预览。
- **新增倍速**：新增 `2.5×`、`3×`、`5×`（Android 同时保留原有全部档位）。
- **按剧独立倍速**：
  - 在播放页修改倍速只影响当前这部剧，整部剧后续集数沿用该速度；
  - 未单独设置过的剧集继续使用设置里的全局默认倍速；
  - 例如：A 剧设为 3×，切到 B 剧仍使用全局 1×；B 剧设为 5× 后整部 B 剧都是 5×，再切到 C 剧仍回到全局 1×；
  - 全局默认倍速可在 PC「设置 → 播放」或 Android「设置 → 播放」中修改。

### V2 功能（PC / Android）

- 推荐 / 真人剧 / 漫剧 / 关注多频道首页，榜单、分类、新剧、追剧日历、搜索与联想。
- 详情页完整信息：状态、预约、追更、角色、系列、原著小说、相关推荐、相关作品、剧评与评论。
- 弹幕、评论、点赞、收藏、追更、预约、播放进度上报与云端历史 / 收藏 / 点赞（登录后走云端并支持分页）。
- 登录使用统一的「验证码登录」（浏览器完成验证码流程），PC 与 Android 共用同一套会话处理。
- V2 多线路播放、加密流解密、DASH 动态流、HEVC 播放与可选的 H.264 转码兜底。
- 4K/清晰度切换、自动连播、预加载、下载与离线缓存、本机视频播放。

---

## 仓库结构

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

### Windows 客户端

- 入口：`desktop/crates/fp-app`
- 播放：`desktop/crates/fp-playback`（原生 Media Foundation + 内置 alhazen-core 解码/渲染）
- 源协议：`desktop/crates/fp-local-js`（QuickJS 跑 V2 JS）、`fp-protocol`
- 存储：`desktop/crates/fp-store`（SQLite，本地历史/收藏/按剧倍速等）
- 安装包脚本：`desktop/installer/FreePlayer.nsi`

### Android 客户端

- 入口：`android/app/src/main/java/cn/freeplayer/mini`
- 播放：Media3 ExoPlayer + 自研 DirectPlayback / 本地离线缓存
- 源协议：`LocalJsV2Source`、协议 V2 宿主与 `RemoteV2Script`（从部署地址下载并缓存脚本）
- 更新：`AppUpdater` + `UpdateActivity` + `PackageReplacedReceiver`

### 网关脚本

`gateway/` 提供 SourceProtocol V2 参考脚本与协议文档。将需要使用的脚本部署到自己的静态托管地址（同时提供 `.js` 与同名 `.js.sha256` sidecar）：

```text
https://<your-static-host>/sources/<script>.js
https://<your-static-host>/sources/<script>.js.sha256
```

客户端不会内置或打包脚本；旧版本缓存的脚本会在启动后的后台更新检测中发现变化并提示「更新并重载」。协议字段、操作列表和宿主限制见 [`gateway/README.md`](gateway/README.md)。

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
- `FreePlayer-iOS-unsigned.ipa`（未签名 IPA，需自签）
- `version.txt`（仅包含版本号，如 `0.2.1`）
- `sha256.txt`（Windows 安装包 SHA-256，小写十六进制）
- `apk-sha256.txt`（Android APK SHA-256，小写十六进制）
- `ios-sha256.txt`（iOS IPA SHA-256，小写十六进制）

客户端检查逻辑：

1. 读取 `version.txt`（镜像优先，直连兜底），与当前版本比较；
2. 读取对应的 SHA-256 文件；
3. 从 `releases/latest/download/` 下载固定文件名安装包并校验；
4. Windows 静默执行安装器并自动重启；Android 调起系统安装器并在替换后自动拉起。

> 说明：旧版 Flutter Android 客户端使用旧包名与调试签名，新版 Android 客户端使用独立包名 `cn.freeplayer.mini` 与发布签名。旧版 Android 客户端可以检测并下载新版 APK，但系统会将其作为独立新应用安装（旧版 Windows 客户端则可原地覆盖升级）。

---

## 协议与合规

Free Player 只提供播放器、协议宿主和空壳界面，**不内置、不托管、不分发任何影视内容**。所有内容均由用户自行添加的网关或本地 JS 源提供；请遵守当地法律法规与源站条款。

`gateway/` 中的协议脚本仅实现客户端与上游之间的协议适配，不包含媒体内容。

## License

[MIT](LICENSE)
