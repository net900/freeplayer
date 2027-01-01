#!/usr/bin/env bash
# Build the standalone Android TV edition (cn.freeplayer.mini.tv) release APK.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
if [[ -n "${JAVA_HOME:-}" ]]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi
if [[ -z "${ANDROID_HOME:-}" && -f local.properties ]]; then
  ANDROID_HOME="$(sed -n 's/^sdk\.dir=//p' local.properties)"
  export ANDROID_HOME
fi
./gradlew :app:assembleTv "$@"
OUT="$ROOT/app/build/outputs/apk/tv/app-tv.apk"
[[ -f "$OUT" ]] || { echo "TV apk not found at $OUT" >&2; exit 1; }
mkdir -p "$ROOT/dist"
cp "$OUT" "$ROOT/dist/FreePlayer-Android-TV.apk"
ls -lh "$ROOT/dist/FreePlayer-Android-TV.apk"
sha256sum "$ROOT/dist/FreePlayer-Android-TV.apk" 2>/dev/null || shasum -a 256 "$ROOT/dist/FreePlayer-Android-TV.apk"
"$ROOT/tools/verify-android-release.sh" "$ROOT/dist/FreePlayer-Android-TV.apk"
