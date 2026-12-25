# Free Player Desktop (Windows)

Rust + egui + 原生 Media Foundation / alhazen-core 播放后端。

- 权限/协议宿主：`crates/fp-local-js`（QuickJS 运行 SourceProtocol V2 脚本）
- 播放：`crates/fp-playback`（已修复加密流切集时旧的 `Ended` 状态导致自动跳集的问题）
- 存储：`crates/fp-store`（SQLite；按剧倍速覆盖 `series_playback_rates` 与全局默认倍速 `playback_rate`）
- 图标资源：`crates/fp-app/assets/icon.ico`、`icon.png`（通过 `build.rs` + `app.rc` 嵌入可执行文件）
- 安装脚本：`installer/FreePlayer.nsi`

构建：

```powershell
cargo test -p fp-app
cargo build --release -p fp-app
& "C:\Program Files (x86)\NSIS\makensis.exe" installer\FreePlayer.nsi
```

产物：`dist\FreePlayer-Setup.exe`。更多说明见仓库根目录 [`README.md`](../README.md) 与 [`docs/BUILDING.md`](../docs/BUILDING.md)。
