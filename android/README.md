# Free Player Android

原生 Kotlin + Android Views + Media3 ExoPlayer 客户端（包名 `cn.freeplayer.mini`）。

- 不再内置红果 JS；`RemoteV2Script` 从 `https://freeplayer.8a5.cn/sources/hongguo-v2.js` 下载并缓存，启动时后台检测网关更新。
- 在线更新：`AppUpdater` 从 GitHub Release / `v4.gh-proxy.org` 镜像检查下载 APK，校验 SHA-256 后自动调起系统安装器，替换完成后自动重启。
- 每个剧集独立倍速（`SeriesSpeedStore`），未设置时回退到设置里的全局默认倍速。
- 播放进度条拖动预览使用播放计划 `extra.thumbs` 雪碧图。

构建与签名说明见仓库根目录 [`README.md`](../README.md) 与 [`docs/BUILDING.md`](../docs/BUILDING.md)。
