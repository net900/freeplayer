# 构建与发布说明

## 目录约定

- `desktop/`：Windows 客户端（Rust）
- `android/`：Android 客户端（Kotlin / Gradle）
- `ios/`：iOS 客户端（SwiftUI / AVFoundation）
- `gateway/`：SourceProtocol V2 脚本与协议说明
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

手机/平板产物：`android/app/build/outputs/apk/release/app-release.apk`（包名 `cn.freeplayer.mini`）。

Android TV 独立版使用 `tv` buildType（`TV_EDITION=true`、包名 `cn.freeplayer.mini.tv`、版本名带 `-tv`、应用名 `Free Player TV`）：

```bash
cd android
./gradlew :app:testTvUnitTest --offline
./gradlew :app:assembleTv --offline
# 产物：android/app/build/outputs/apk/tv/app-tv.apk
# 或一键构建 + 复制到 dist/FreePlayer-Android-TV.apk + 校验：
./tools/build_android_tv.sh --offline
```

TV 版与手机版可同时安装；TV 版强制走 10-foot 界面与遥控器焦点路径，不依赖设备是否正确上报 `UI_MODE_TYPE_TELEVISION`。输入框支持手机扫码（局域网一次性 HTTP 表单）与遥控器虚拟键盘。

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
- 下载 APK 时显示进度并校验 SHA-256 / release digest；
- 手机版选择 `FreePlayer-Android.apk`（校验文件 `apk-sha256.txt`）；TV 版只选择 `FreePlayer-Android-TV.apk`（校验文件 `tv-apk-sha256.txt`），不会回退去下载手机版；
- 发布新版本时需同时上传两个 APK 与对应校验文件，否则 TV 版检查更新会明确报错而不是安装错误包；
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

`.github/workflows/ios.yml` 仅通过 `workflow_dispatch` 手动触发：在 `macos-latest` runner 上执行上述构建，上传 `FreePlayer-iOS-unsigned.ipa`、`ios-sha256.txt` 与构建日志（不会随正式版本标签自动打包）。

未签名 IPA 需要自行使用证书签名或通过侧载工具重签后安装。

## Gateway 脚本部署

客户端不内置任何内容源脚本；`gateway/` 提供 SourceProtocol V2 参考脚本与协议文档。请将需要使用的脚本部署到自己的静态托管地址，并在同目录提供同名 `.sha256` 校验文件：

```text
https://<your-static-host>/sources/<script>.js
https://<your-static-host>/sources/<script>.js.sha256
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
