# Free Player Android

原生 Kotlin + Android Views + Media3 ExoPlayer 客户端。

- 手机/平板包：`cn.freeplayer.mini`，由 `assembleRelease` 生成。
- Android TV 独立包：`cn.freeplayer.mini.tv`（`tv` buildType，`TV_EDITION=true`），由 `assembleTv` 生成；应用名 `Free Player TV`，可与手机版同时安装。
- TV 版界面与交互：强制 10-foot 深色影院配色、悬浮胶囊顶栏、白色焦点胶囊/海报焦点环；遥控器 D-pad 遍历所有页面；每个输入框按确认键打开「手机扫码输入」（同 Wi-Fi 局域网一次性网页回传）或「遥控器键盘」，搜索、源地址/脚本、登录验证码等常用输入框旁常驻扫码按钮。
- 当前版本：0.3.3（versionCode 33）；TV 版版本名 `0.3.3-tv`。支持按需下载 FFmpeg 软解组件（不随 APK 内置）。
- 不内置任何内容源脚本；官方推荐源在首装/刷新时从云端列表选择安装，本地 JS 下载后缓存到应用私有目录。
- 在线更新：`AppUpdater` 从 GitHub Release / `v4.gh-proxy.org` 镜像检查下载 APK，校验 SHA-256 后自动调起系统安装器，替换完成后自动重启；TV 版只下载 `FreePlayer-Android-TV.apk`。
- 每个剧集独立倍速（`SeriesSpeedStore`），未设置时回退到设置里的全局默认倍速。
- 播放页进度条拖动预览使用播放计划 `extra.thumbs` 雪碧图。
- 构建与签名：见 [`docs/BUILDING.md`](../docs/BUILDING.md)。
