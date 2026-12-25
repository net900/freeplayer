#!/usr/bin/env bash
# Build a signed (when keystore/keystore.properties exists) release APK and
# print the artifact size + sha256. Run from the repository root.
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

./gradlew :app:testDebugUnitTest :app:assembleRelease "$@"

OUT="$ROOT/app/build/outputs/apk/release/app-release.apk"
if [[ ! -f "$OUT" ]]; then
  echo "release apk not found at $OUT" >&2
  exit 1
fi
mkdir -p "$ROOT/dist"
cp "$OUT" "$ROOT/dist/freeplayer-mini-release.apk"
ls -lh "$ROOT/dist/freeplayer-mini-release.apk"
sha256sum "$ROOT/dist/freeplayer-mini-release.apk" 2>/dev/null || shasum -a 256 "$ROOT/dist/freeplayer-mini-release.apk"
"$ROOT/tools/verify-android-release.sh" "$ROOT/dist/freeplayer-mini-release.apk"
