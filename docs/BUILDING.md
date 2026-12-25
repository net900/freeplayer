# 构建与发布说明

## 目录约定

- `desktop/`：Windows 客户端（Rust）
- `android/`：Android 客户端（Kotlin / Gradle）
- `ios/`：iOS 客户端（SwiftUI / AVFoundation）
- `gateway/`：SourceProtocol V2 红果脚本与协议说明
- `assets/`：应用图标（PNG/ICO）
- `screenshots/`：README 截图

## Windows

### 环境

- Windows 10/11 x64
- Rust 1.92+（MSVC 工具链）
- NASM（编译 alhazen-core 的 rav1d 需要）
- NSIS 3（`makensis.exe`，默认路径 `C:\Program Files (x86)\NSIS`）

`vendor/alhazen-core` 与 `vendor/re_mp4` 已随仓库提供，`Cargo.toml` 通过本地 path 引用，无需联网拉取这两个依赖。

### 测试与构建

```powershell
cd desktop
cargo test -p fp-store -p fp-playback -p fp-app
cargo build --release -p fp-app
```

发布安装包：

```powershell
& "C:\Program Files (x86)\NSIS\makensis.exe" installer\FreePlayer.nsi
```

产物：`desktop\dist\FreePlayer-Setup.exe`。

安装脚本要点：

- 默认安装目录：`%LOCALAPPDATA%\Programs\FreePlayer`（当前用户，无需管理员权限）
- 安装主程序名为 `free_player.exe`，兼容旧版 Flutter 客户端的快捷方式/安装目录
- 支持静默安装：`/S`、`/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /CLOSEAPPLICATIONS`
- 支持 `/DIR=<目录>` 指定安装目录
- 新版客户端更新时传入 `/FP_PID=<pid> /FP_RESTART=1`，安装器会等待/结束旧进程、覆盖文件并重新启动
- 安装时清理旧版 Inno Setup 卸载信息与遗留的 Flutter 文件
- `/FP_NOLAUNCH=1` 仅用于自动化验证，不用于客户端更新

运行时会按需下载 ffmpeg/ffprobe 到用户数据目录（`%APPDATA%\FreePlayer2\tools`），不随安装包分发。

## Android

### 环境

- JDK 17 或 21（`JAVA_HOME`）
- Android SDK（`ANDROID_HOME` / `local.properties`）
- compileSdk 36，minSdk 24

### 测试与构建

```bash
cd android
./gradlew :app:testDebugUnitTest --offline
./gradlew :app:assembleRelease --offline
```

产物：`android/app/build/outputs/apk/release/app-release.apk`。

### 签名

发布构建读取 `android/keystore/keystore.properties`：

```properties
storeFile=keystore/your-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

**私钥、`.jks` 与 `keystore.properties` 不提交到仓库。** 未配置签名时 release 使用未签名输出，调试请用 `assembleDebug`。

### 更新行为

- `AppUpdater` 检查 `version.txt`（镜像优先）和 GitHub Release API；
- 下载 APK 时显示进度并校验 `apk-sha256.txt` / release digest；
- 下载完成后调用系统安装器并退出界面；
- 新包替换后由 `PackageReplacedReceiver` 自动拉起主界面。

## iOS

### 环境

- macOS + Xcode 16+
- 工程：`ios/FreePlayerMini.xcodeproj`（由 `ios/project.yml` 生成）

### 本地构建未签名 IPA

```bash
xcodebuild -project ios/FreePlayerMini.xcodeproj -scheme FreePlayerMini -configuration Release -sdk iphoneos -derivedDataPath build/ios CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build
mkdir -p Payload
cp -R build/ios/Build/Products/Release-iphoneos/FreePlayerMini.app Payload/
zip -qry FreePlayer-iOS-unsigned.ipa Payload
```

### GitHub Actions 自动打包

`.github/workflows/ios.yml` 支持手动 `workflow_dispatch` 和 `v*` 标签触发：在 `macos-latest` runner 上执行上述构建，上传 `FreePlayer-iOS-unsigned.ipa`、`ios-sha256.txt` 与构建日志；标签触发时自动附加到对应 GitHub Release。

未签名 IPA 需要自行使用证书签名或通过侧载工具重签后安装。

## Gateway 脚本部署

客户端不再内置 `hongguo-v2.js`。请将 `gateway/hongguo-v2.js` 部署到：

```text
https://freeplayer.8a5.cn/sources/hongguo-v2.js
```

客户端首次加载会下载并缓存到应用私有目录；后续启动会在后台比较远端与本地哈希，发现变化时提示用户「下载更新并重载网关」。

## 发布清单

每次正式发布需上传以下资产到 GitHub Release：

| 文件 | 说明 |
| --- | --- |
| `FreePlayer-Setup.exe` | Windows 安装包 |
| `FreePlayer-Android.apk` | Android 安装包 |
| `FreePlayer-iOS-unsigned.ipa` | iOS 未签名 IPA（需自签） |
| `version.txt` | 例如 `0.1.8` |
| `sha256.txt` | Windows 安装包 SHA-256（小写十六进制） |
| `apk-sha256.txt` | Android APK SHA-256（小写十六进制） |
| `ios-sha256.txt` | iOS IPA SHA-256（小写十六进制） |

Tag 示例：`v0.1.8`。`releases/latest/download/<文件名>` 始终指向最新正式版。
