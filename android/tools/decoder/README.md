# On-demand software decoder

The release APK no longer bundles `libffmpegJNI.so`. The player downloads it
only when a hardware decoder fails, verifies SHA-256 + size, stores it under
`filesDir/decoder/<abi>/libffmpegJNI.so`, and loads it with `System.load`.

## Server manifest

Host `manifest.production.example.json` at
`https://freeplayer.8a5.cn/api/decoder/mini` (or change
`DECODER_MANIFEST_URL` in `app/build.gradle.kts`), and upload the two `.so`
files to the URLs in it. The manifest is JSON:

```json
{"files":{"arm64-v8a":{"url":"https://...","sha256":"...","size":2722080}}}
```

`tools/decoder/manifest.json` uses `10.0.2.2:8099` for emulator testing; run:

```bash
node tools/decoder/server.js
```

## Security / policy

- HTTPS + SHA-256 + exact size are checked before `System.load`.
- Only the fixed path `filesDir/decoder/<abi>/libffmpegJNI.so` is loaded.
- Downloading native code on demand is not allowed for Google Play-distributed
  apps; this project is sideloaded. If Play distribution is needed, ship the
  decoder as a Play Feature Delivery module or bundle it.
- Android 10+ may restrict loading code from writable app data on some OEMs;
  tested on API 35/36 emulator (`appDataLoad=true`). If a device rejects it,
  the app shows the failed-download/load error rather than crashing.
- FFmpeg is LGPL 2.1+; the downloaded `.so` is the same binary described in
  `tools/ffmpeg/README.md`. Keep the license/NOTICE assets in the APK.
