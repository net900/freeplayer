#!/usr/bin/env bash
# Minimal on-device smoke check for the release APK.
# Usage: tools/adb-smoke.sh [apk] [package]
set -euo pipefail

APK="${1:-dist/FreePlayerMini-1.0.0.apk}"
PKG="${2:-cn.freeplayer.mini}"

if ! command -v adb >/dev/null 2>&1; then
  echo "adb not found in PATH" >&2
  exit 2
fi
if ! adb get-state >/dev/null 2>&1; then
  echo "no adb device/emulator connected" >&2
  exit 2
fi
if [[ ! -f "$APK" ]]; then
  echo "APK not found: $APK" >&2
  exit 2
fi

echo "== install =="
adb install -r "$APK"
adb logcat -c || true
adb shell am force-stop "$PKG"
echo "== launch =="
adb shell am start -W -n "$PKG/.MainActivity"

sleep 6
echo "== focus =="
adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" || true

CRASH="$(adb logcat -d -b crash)"
if grep -q "FATAL EXCEPTION" <<<"$CRASH"; then
  echo "== crash log ==" >&2
  echo "$CRASH" >&2
  exit 1
fi
echo "SMOKE OK: MainActivity launched without a fatal crash"