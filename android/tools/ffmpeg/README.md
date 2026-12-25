# Software H.264 decoder (High 10, on demand)

The release APK **does not bundle** `libffmpegJNI.so`. The binaries live in
`tools/decoder/<abi>/` and are downloaded only when MediaCodec rejects a
stream; normal playback keeps hardware decoding. It exists because some sources
(for example the Jiguang title `火场追凶`, id 148717) publish H.264 **High 10**
streams, which many phones cannot decode in hardware. FFmpeg decodes High 10
and `swscale` converts the frame to 8-bit YUV420P before it is copied to the
Surface.

Debug builds expose `DecoderProbeActivity` (copy app-data load + manifest
download) and `SoftwareProbeActivity` (first-frame probe). They log
`FP_PROBE` / `FP_SWPROBE` and are not part of the release APK.

## Why this implementation

Surveyed on 2026-12-13 (all projects checked for recent updates):

| Option | Status | Verdict |
|---|---|---|
| [NextLib](https://github.com/anilbeesetti/nextlib) `1.11.1-0.19.0` | video H.264/HEVC/VP8/VP9/AV1, updated 2026-12-10 | **Rejected**: GPL-3.0; 24 MB AAR / 12.5 MB arm64 native, over the 10 MB budget |
| [Jellyfin media3-ffmpeg-decoder](https://github.com/jellyfin/jellyfin-androidx-media) `1.9.0+1` | 1.46 MB arm64, but Java renderer is the non-functional `ExperimentalFfmpegVideoRenderer` placeholder | **Rejected**: audio-only in practice; Media3 1.9.0 pin |
| [mpv-android](https://github.com/mpv-android/mpv-android) | decodes everything | **Rejected**: 34 MB arm64 APK |
| [Media3 PR #1591](https://github.com/androidx/media/pull/1591) (Apache 2.0) + FFmpeg 6.0 (LGPL) | functional `ExperimentalFfmpegVideoDecoder`/renderer/JNI, B-frame caveat | **Used**, with libyuv removed |

The PR is not merged upstream, so the Java classes are vendored under
`app/src/main/java/androidx/media3/decoder/ffmpeg/`. They keep their Apache
2.0 headers.

## Build

Tested with NDK `27.2.12479018` and CMake 3.22.1 on Windows Git Bash plus GNU
make. FFmpeg is built as **static** libraries so the APK contains one `.so`
and no versioned FFmpeg sonames.

```bash
# 1. FFmpeg 6.0 source (one checkout per ABI, or reconfigure + make distclean)
git clone --depth 1 --branch n6.0 https://github.com/FFmpeg/FFmpeg.git

# 2. configure (arm64 shown; use armv7a-linux-androideabi21-clang and
#    --arch=arm --cpu=armv7-a for armeabi-v7a)
./configure --prefix=<out> --target-os=android --arch=aarch64 --cpu=armv8-a \
  --enable-cross-compile \
  --cc=$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android21-clang \
  --cxx=$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android21-clang++ \
  --nm=$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-nm \
  --ar=$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-ar \
  --ranlib=$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-ranlib \
  --strip=$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip \
  --sysroot=$NDK/toolchains/llvm/prebuilt/windows-x86_64/sysroot \
  --disable-everything --disable-programs --disable-doc --disable-avdevice \
  --disable-avformat --disable-avfilter --disable-postproc --disable-network \
  --disable-vulkan --disable-hwaccels --disable-shared --enable-static \
  --enable-swscale --enable-swresample --enable-decoder=h264 \
  --enable-parser=h264 --enable-pic --disable-symver \
  --extra-cflags="-fPIC -O2"
make -j8 && make install

# 3. JNI (libyuv is not needed; the wrapper copies/rotates planes itself)
$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android21-clang++ \
  -shared -fPIC -O2 -std=c++11 -ffunction-sections -fdata-sections \
  -I<out>/include -o libffmpegJNI.so tools/ffmpeg/ffmpeg_jni.cc \
  -Wl,--start-group <out>/lib/libavcodec.a <out>/lib/libswscale.a \
  <out>/lib/libswresample.a <out>/lib/libavutil.a -Wl,--end-group \
  -landroid -llog -lm -lz -static-libstdc++ -Wl,--gc-sections \
  -Wl,-z,max-page-size=16384 -Wl,-Bsymbolic
$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip --strip-unneeded \
  libffmpegJNI.so
# copy to tools/decoder/<abi>/libffmpegJNI.so and upload with the manifest
# (see tools/decoder/README.md)
```

The linker command deliberately uses `-static-libstdc++` (otherwise the APK
would need `libc++_shared.so`) and `-Wl,-z,max-page-size=16384` (Android 15
16 KB pages). The release APK is checked with:

```bash
zipalign -c -P 16 -v 4 app-release.apk
```

## License / compliance

- The Kotlin/Java wrapper and the JNI changes are from AndroidX Media3
  PR #1591 and are Apache License 2.0.
- FFmpeg 6.0 is built **without** `--enable-gpl` / `--enable-nonfree`; it is
  LGPL 2.1 or later. The license text is bundled at
  `app/src/main/assets/licenses/FFMPEG-LGPL-2.1.txt`.
- The JNI source (`tools/ffmpeg/ffmpeg_jni.cc`) and this build recipe are
  included so the FFmpeg portion can be relinked/replaced, as LGPL requires
  for static linking. FFmpeg source: https://ffmpeg.org/releases/ffmpeg-6.0.tar.xz
- No GPL project code is linked into the app.

## Known limitations

The upstream PR notes that the 1-in/1-out `SimpleDecoder` model does not flush
FFmpeg's B-frame reorder buffer at end-of-stream: streams with B-frames can lose
the last few frames and show minor timestamp jitter. Frame PTS matching keeps
order correct. Software 1080p decoding is CPU-heavy; this path is deliberately
only used after a hardware decoder failure.