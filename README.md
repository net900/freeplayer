> **⚠️ 旧版源码归档 / Archived**
>
> 本仓库（Flutter / Dart 旧版）已停止维护，不再用于构建或发布。
> 请前往新版原生客户端源码仓库：<https://github.com/net900/freeplayer>
> （Windows Rust + Android Kotlin，v0.1.7 起）。
>
> 旧版 Windows 客户端仍可通过新仓库的 Release 正常检查和安装更新。

# Free Player

一个开源的**多源播放器客户端**，支持 Windows 与 Android。它只实现播放器与一套叫 **SourceProtocol v1** 的源协议：片单、菜单、搜索、播放地址、解密方式全部由「源」提供，客户端本身**不包含、不托管任何影视内容，也不内置任何官方内容源**。

首次启动会展示一份**网友推荐源**列表（社区推荐、由各源作者自行维护），选中后即可浏览和播放该源提供的内容；也可以添加自己的在线网关，或导入用 JavaScript 写的本地源。

> 多源播放器 · 短剧 / 微短剧 · Flutter · Windows · Android · SourceProtocol

---

## 界面预览

| 首页 · 信息流 | 播放（弹幕 / 选集 / 清晰度） |
| :---: | :---: |
| ![首页](screenshots/home.png) | ![播放页](screenshots/player.png) |
| **详情页** | **选集（详情页）** |
| ![详情页](screenshots/detail.png) | ![选集](screenshots/episodes.png) |
| **搜索** | **排行榜** |
| ![搜索](screenshots/search.png) | ![排行榜](screenshots/rank.png) |

---

## 项目介绍

Free Player 是一个通用播放器外壳：它负责界面、播放、缓存与解密管线，不负责内容。所有内容来自用户添加的源：

- **在线源**：一个实现了 SourceProtocol v1 的 HTTP 服务，返回源清单、菜单、页面定义与播放地址。
- **本地源**：一个 JavaScript 文件，导出 `__FP_SOURCE`，在客户端内置的 QuickJS 沙箱里运行，不需要编译、不需要重启。
- **网友推荐源**：客户端会把社区里公开推荐的一批源列出来供一键添加。推荐列表只是入口，**不代表官方运营或背书**；每个源的内容、可用性与合法性由该源自己负责。

部分源需要自己的本地组件（例如某个源的网关 / 核心二进制）才能工作，这类组件由该源自行分发，客户端只在安装该源时按它声明的地址下载并校验，不会把任何源的服端代码打进客户端。

### 主要功能

- **首页信息流**：全屏竖滑，进页面即自动播放，滑动切换下一部
- **搜索 / 榜单 / 分类**：搜索带联想，榜单支持多维筛选；列表在本次运行内只加载一次，来回切换不重复请求
- **选集播放**：剧集列表、自动连播、清晰度切换（切换后回到原来的播放进度）
- **播放器**：进度条缓冲动画、弹幕（列表 / 显示设置 / 发送）、倍速、音量悬浮滑块、右键菜单、截图预览
- **观看历史**：自动续播，记住每一集看到的位置
- **下载**：离线缓存，可只保留记录或连同文件一起清理
- **本地播放**：拖入视频或文件夹直接播放，支持文件夹连播
- **多源管理**：添加、切换、编辑、删除源；每个源的菜单与页面完全由源自己定义
- **手机端**：推荐 / 发现 / 我的三个 tab 保活，切 tab 不重建、不重载；播放页单击显隐控制栏
- **自动更新**：从 GitHub Releases 检测版本（默认走镜像，国内可直连），Windows 用安装包静默升级，Android 下载 APK 后调起系统安装界面
- **界面**：无边框窗口、深浅色主题、全屏播放

---

## 快速开始

1. 打开 [Releases](../../releases) 页面
   - Windows：下载 `FreePlayer-Setup.exe`
   - Android：下载 `FreePlayer-Android.apk`
2. 安装 / 安装 APK（Windows 安装到当前用户目录，不需要管理员权限；Android 首次安装需允许「安装未知应用」）
3. 首次启动进入「选择一个源」：选一个网友推荐源，或添加自己的源
4. 如果该源声明了自带组件，客户端会下载并校验一次，之后启动只比对哈希

卸载不会删除观看历史和设置；想彻底清空时手动删除应用数据目录即可。

---

## 使用方法

### 首页

进入首页会自动播放当前推荐，**上滑 / 下滑**切换下一部。鼠标移入会显示剧名、简介和操作栏。

### 播放

- 桌面：点击画面播放 / 暂停，双击进入全屏
- 手机：单击显隐控制栏，暂停 / 播放用画面中央按钮；横屏视频完整显示，不裁切
- 底部进度条可拖动，悬停显示雪碧图预览；缓冲时整条进度条有加载动画
- 清晰度按钮切换到其它码率，进度不会丢
- 选集面板按分组列出全部剧集，可自动连播下一集
- 右上角「更多」里可以调清晰度、倍速、选集、下载；音量是竖向悬浮滑块

### 搜索与发现

顶部搜索框支持联想与回车搜索；榜单、分类页由源提供的筛选项自动生成，不用手动配置。手机端「发现」页提供搜索、排行榜、分类、新上四个入口。

### 本地文件

把视频文件或整个文件夹拖进窗口即可播放；文件夹会按文件名顺序连播。也可以在设置里关联文件类型，之后双击视频就能用 Free Player 打开。

### 切换源

侧栏顶部的源名称可以打开源管理页：添加、编辑、删除都在这里。切换源后，程序的菜单、页面、搜索都会换成新源提供的内容。

### 更新

设置 → 关于 → 检查更新，或启动时自动检查（每次启动一次，失败静默）。版本检测与下载走 `v4.gh-proxy.org` 镜像，直连 GitHub 作为兜底；固定地址始终指向最新正式版：

```
https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Setup.exe
https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/FreePlayer-Android.apk
```

---

## 自定义开发

Free Player 的所有页面、菜单和播放逻辑都由源驱动，因此**给播放器加一个新站点不需要改客户端代码**。

### 写一个本地源

本地源就是一个 JavaScript 文件，导出 `__FP_SOURCE` 对象，声明站点信息、接口地址和解析函数。程序内置 QuickJS 运行它，Dart 侧负责 HTTP、播放列表校验和本地 HLS 代理。

完整的协议说明、字段定义、示例代码和自检脚本见：

- [`docs/SOURCE_DEVELOPMENT.md`](docs/SOURCE_DEVELOPMENT.md) — 源开发指南
- [`docs/source-dev/`](docs/source-dev/) — 可运行的 Python 网关示例与协议自检工具

导入方式：程序内「添加源」→ 输入脚本地址、粘贴脚本内容，或把 `.js` 文件放进本地源目录。

### 接一个在线网关

在线源是一个实现了 SourceProtocol v1 的 HTTP 服务，返回 `{code, message, data, trace_id}` 信封。把网关地址添加到源管理里，客户端会自动拉取它的源清单、菜单配置和页面定义。

---

## 从源码构建

环境要求：Flutter 3.x、Windows 10/11、Visual Studio 2022（C++ 桌面开发）用于 Windows 端；Android SDK / NDK 用于手机端；Go 用于构建应用内更新器；Inno Setup 6 用于生成安装包。

```bash
# 1. 客户端（Windows）
cd shell
flutter pub get
flutter build windows --release --dart-define=FP_APP_VERSION=0.1.6

# 2. Android（arm64）
flutter build apk --release --target-platform android-arm64

# 3. 应用内更新器（Go）
cd ../native/updater && ./build.ps1

# 4. 组装 Windows 运行目录（复制 ffmpeg/ffprobe 与更新器到构建产物旁）
cd ../..
scripts/assemble.ps1 -FfmpegDir <包含 ffmpeg.exe 和 ffprobe.exe 的目录>

# 5. 生成安装包
#    用 Inno Setup 6 打开 installer/FreePlayer.iss 并编译
```

`ffmpeg` / `ffprobe` 只用于生成缩略图雪碧图，不随源码提供，需要自行准备。

### 目录结构

```
shell/            Flutter 客户端（Windows + Android）
  lib/app/        启动、依赖装配、全局状态
  lib/core/       协议、网关、页面、播放内核、本地源运行时、主题、窗口、Agent Bridge
  lib/features/   首次启动、主框架、设置、源管理
  test/           单元测试
  windows/        Windows runner（无边框窗口、窗口激活）
  android/        Android runner（CENC / VVC 播放、本地网络）
native/updater/   应用内更新器（Go）
installer/        Inno Setup 安装脚本
docs/             源开发文档
```

> 本仓库**只包含客户端源码**。服务端网关、核心二进制、发布服务、本地数据与日志都不在仓库里；需要时请按 [docs/SOURCE_DEVELOPMENT.md](docs/SOURCE_DEVELOPMENT.md) 自行实现与部署。

---

## 常见问题

**为什么添加某个源时要下载一次组件？**
有些源需要自己的本地网关 / 核心才能解析播放地址。该组件由源作者提供并声明，客户端只在安装时下载一次并校验哈希，之后启动只比对，不会重复下载。

**更新检查失败？**
客户端优先走 `v4.gh-proxy.org` 镜像，失败再直连 GitHub。如果你所在网络两者都不通，可以手动到 Releases 下载安装包覆盖安装。

**播放黑屏 / 没声音？**
播放地址通常带有效期，切集或长时间暂停后可能失效，重新进入该集通常即可恢复；也先确认系统音量、静音键与锁屏状态。

---

## 许可证

[MIT License](LICENSE)

本项目只提供播放器客户端，**不提供、不存储、不分发任何影视内容**。所有片源、弹幕与评论均来自用户自行添加的第三方源；推荐列表仅为社区入口，与项目不存在隶属或背书关系。使用时请遵守当地法律与各内容平台的用户协议。
