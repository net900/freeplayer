#!/usr/bin/env bash
# Verify a signed release APK without a device: v2 signature, certificate,
# 16 KB page alignment, package/badging, launcher/Leanback entries, size, SHA-256.
#
# Usage: tools/verify-android-release.sh [APK] [--expect-cert SHA256]
#   Default APK: app/build/outputs/apk/release/app-release.apk
#   ANDROID_BUILD_TOOLS may point at the build-tools directory.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:-$ROOT/app/build/outputs/apk/release/app-release.apk}"
EXPECT_CERT=""
if [[ "${2:-}" == "--expect-cert" ]]; then
  EXPECT_CERT="${3:-}"
fi
if [[ ! -f "$APK" ]]; then
  echo "APK not found: $APK" >&2
  exit 1
fi

BT="${ANDROID_BUILD_TOOLS:-}"
if [[ -z "$BT" ]]; then
  for candidate in \
    "${ANDROID_HOME:-}/build-tools/36.0.0" \
    "/d/tools/android-sdk/build-tools/36.0.0" \
    "D:/tools/android-sdk/build-tools/36.0.0"; do
    if [[ -x "$candidate/apksigner" || -f "$candidate/apksigner.bat" ]]; then
      BT="$candidate"
      break
    fi
  done
fi
[[ -n "$BT" ]] || { echo "Android build-tools not found; set ANDROID_BUILD_TOOLS" >&2; exit 1; }

run_bt() {
  local tool="$1"; shift
  if [[ -x "$BT/$tool" ]]; then "$BT/$tool" "$@"
  elif [[ -f "$BT/$tool.bat" ]]; then "$BT/$tool.bat" "$@"
  elif [[ -f "$BT/$tool.exe" ]]; then "$BT/$tool.exe" "$@"
  else echo "missing build-tool: $tool in $BT" >&2; exit 1
  fi
}

echo "== APK: $APK"
BYTES=$(wc -c < "$APK" | tr -d ' ')
echo "size: $BYTES bytes"
if command -v sha256sum >/dev/null 2>&1; then
  sha256sum "$APK"
else
  shasum -a 256 "$APK"
fi

CERTS="$(run_bt apksigner verify --verbose --print-certs "$APK" 2>&1)"
echo "$CERTS" | grep -E "Verifies|Verified using v[123]|Signer #1 certificate (DN|SHA-256)" || echo "$CERTS"
CERT_SHA="$(echo "$CERTS" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | head -1 | tr -d '\r')"
echo "cert-sha256: $CERT_SHA"
if [[ -n "$EXPECT_CERT" && "$CERT_SHA" != "$EXPECT_CERT" ]]; then
  echo "ERROR: certificate mismatch (expected $EXPECT_CERT)" >&2
  exit 1
fi
if ! echo "$CERTS" | grep -q "Verifies"; then
  echo "ERROR: apksigner verification failed" >&2
  exit 1
fi

if ! run_bt zipalign -c -P 16 -v 4 "$APK" >/tmp/fp-zipalign.log 2>&1; then
  tail -20 /tmp/fp-zipalign.log >&2
  echo "ERROR: 16 KB zipalign verification failed" >&2
  exit 1
fi
echo "16KB-alignment: OK"

BADGING="$(run_bt aapt2 dump badging "$APK" 2>/dev/null)"
echo "$BADGING" | grep -E "^package:|^sdkVersion:|^targetSdkVersion:|^launchable-activity:|^leanback-launchable-activity:" || true
if ! echo "$BADGING" | grep -Eq "package: name='cn\.freeplayer\.mini(\.tv)?' "; then
  echo "ERROR: unexpected package name" >&2
  exit 1
fi
if ! echo "$BADGING" | grep -q "launchable-activity: name='cn.freeplayer.mini.MainActivity'"; then
  echo "ERROR: phone launcher entry missing" >&2
  exit 1
fi
if ! echo "$BADGING" | grep -q "leanback-launchable-activity: name='cn.freeplayer.mini.MainActivity'"; then
  echo "ERROR: Leanback launcher entry missing" >&2
  exit 1
fi

# Only the bundled native-ech JNI library is expected; the optional FFmpeg
# software decoder is downloaded at runtime.
if command -v python >/dev/null 2>&1; then
  if python - "$APK" <<'PY'
import sys, zipfile
allowed = {
    'lib/arm64-v8a/liblindo_ech.so',
    'lib/armeabi-v7a/liblindo_ech.so',
}
bad = [n for n in zipfile.ZipFile(sys.argv[1]).namelist()
       if n.endswith('.so') and n not in allowed]
if bad:
    print('unexpected bundled .so:', bad[:5], file=sys.stderr)
    raise SystemExit(1)
PY
  then echo "native-libs: native-ech only (expected)"; else exit 1; fi
fi
echo "verify: OK"
