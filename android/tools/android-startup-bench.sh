#!/usr/bin/env bash
# Cold-start benchmark for FreePlayer Mini on ONE connected Android device.
#
# Requires: adb on PATH (or ADB=/path/to/adb), git-bash/coreutils on Windows.
# Never launches an emulator. Both APKs must use the same signing key.
#
# Markers are read from `adb logcat -s FPStartup:I` (see core/StartupTrace.kt).
# FreePlayerMini-BaselineTrace-0.1.7.apk is commit f6efd25 plus only the
# StartupTrace markers (identical markers, no startup optimizations).
#
# Workflow (interactive):
#   1. Script installs baseline APK, then asks you to open the app and install
#      the Hongguo/Jiguang source once so the source is cached on disk.
#   2. Script measures N cold starts (force-stop + am start -W + logcat).
#   3. Same for the optimized APK, then prints a before/after table.
#
# Usage:
#   tools/android-startup-bench.sh [--runs 5] [--baseline APK] [--optimized APK]
#                                  [--skip-install] [--non-interactive]
set -u
ROOT=$(cd "$(dirname "$0")/.." && pwd)
ADB=${ADB:-adb}
PKG=cn.freeplayer.mini
ACTIVITY=$PKG/.MainActivity
RUNS=5
BASELINE="$ROOT/dist/FreePlayerMini-BaselineTrace-0.1.7.apk"
OPTIMIZED="$ROOT/dist/FreePlayerMini-Startup-0.2.1.apk"
SKIP_INSTALL=0
NON_INTERACTIVE=0
WAIT_CONTENT_SEC=${WAIT_CONTENT_SEC:-10}

while [ $# -gt 0 ]; do
  case "$1" in
    --runs) RUNS=${2:-5}; shift 2 ;;
    --baseline) BASELINE=$2; shift 2 ;;
    --optimized) OPTIMIZED=$2; shift 2 ;;
    --skip-install) SKIP_INSTALL=1; shift ;;
    --non-interactive) NON_INTERACTIVE=1; shift ;;
    -h|--help) sed -n '2,25p' "$0"; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; exit 64 ;;
  esac
done

if [ "$NON_INTERACTIVE" -eq 0 ] && [ ! -t 0 ]; then
  NON_INTERACTIVE=1
fi

die() { echo "ERROR: $*" >&2; exit 1; }

[ -x "$ADB" ] || command -v "$ADB" >/dev/null 2>&1 || die "adb not found ($ADB)"
[ -f "$BASELINE" ] || die "baseline APK missing: $BASELINE"
[ -f "$OPTIMIZED" ] || die "optimized APK missing: $OPTIMIZED"

devices_out=$("$ADB" devices 2>/dev/null || true)
device_count=$(printf '%s\n' "$devices_out" | awk 'NR>1 && $2=="device" {n++} END {print n+0}')
if [ "$device_count" -eq 0 ]; then
  other=$(printf '%s\n' "$devices_out" | awk 'NR>1 && NF>=2 {print "  " $1 " (" $2 ")"}')
  if [ -n "$other" ]; then
    echo "Android device(s) found but not ready for adb:" >&2
    echo "$other" >&2
    echo "Unlock the phone, enable USB debugging, and accept the RSA fingerprint prompt; then rerun." >&2
  else
    echo "No Android device connected (adb devices is empty)." >&2
    echo "Connect one physical device with USB debugging enabled; this script never starts an emulator." >&2
  fi
  exit 2
fi
wanted=${ANDROID_SERIAL:-}
if [ -n "$wanted" ]; then
  SERIAL=$(printf '%s\n' "$devices_out" | awk -v want="$wanted" 'NR>1 && $1==want && $2=="device" {print $1; exit}')
  [ -n "$SERIAL" ] || die "ANDROID_SERIAL=$wanted is not a ready adb device"
elif [ "$device_count" -gt 1 ]; then
  echo "More than one device detected; set ANDROID_SERIAL to the target serial and rerun." >&2
  "$ADB" devices -l >&2
  exit 2
else
  SERIAL=$(printf '%s\n' "$devices_out" | awk 'NR>1 && $2=="device" {print $1; exit}')
fi
MODEL=$("$ADB" -s "$SERIAL" shell getprop ro.product.model 2>/dev/null | tr -d '\r' | head -1)
echo "Device: $SERIAL ${MODEL:+($MODEL)}"

adb_cmd() { "$ADB" -s "$SERIAL" "$@"; }

prepare_and_measure() {
  local label=$1 apk=$2
  echo
  echo "=== $label: $apk ==="
  if [ "$SKIP_INSTALL" -eq 0 ]; then
    adb_cmd uninstall "$PKG" >/dev/null 2>&1 || true
    adb_cmd install -r -d "$apk" || die "adb install failed for $apk"
  fi
  if [ "$NON_INTERACTIVE" -eq 0 ]; then
    echo "On the device: open FreePlayer Mini, install/select your normal source (Hongguo/Jiguang),"
    echo "open Home so the feed has loaded once, then press Enter here to start measuring."
    read -r _
  else
    echo "Non-interactive mode: assuming source + first feed are already prepared on the device."
  fi

  local raw="/tmp/fp-startup-$label-$$.txt"
  : > "$raw"
  local i
  for i in $(seq 1 "$RUNS"); do
    adb_cmd shell am force-stop "$PKG" >/dev/null 2>&1 || true
    sleep 1
    adb_cmd logcat -c >/dev/null 2>&1 || true
    local start_out
    start_out=$(adb_cmd shell am start -W -n "$ACTIVITY" 2>&1)
    local status total wait
    status=$(printf '%s\n' "$start_out" | awk -F': ' '/^Status:/ {print $2; exit}' | tr -d '\r')
    total=$(printf '%s\n' "$start_out" | awk -F': ' '/^TotalTime:/ {print $2; exit}' | tr -d '\r')
    wait=$(printf '%s\n' "$start_out" | awk -F': ' '/^WaitTime:/ {print $2; exit}' | tr -d '\r')
    sleep "$WAIT_CONTENT_SEC"
    local logs
    logs=$(adb_cmd logcat -d -s FPStartup:I 2>/dev/null | tr -d '\r')
    local app_create main_draw first_content first_plan first_frame v2_compile v1_compile
    app_create=$(printf '%s\n' "$logs" | awk '/app_create_start at=/ {sub(/.*app_create_start at=/,""); print $1; exit}')
    main_draw=$(printf '%s\n' "$logs" | awk '/main_first_draw at=/ {sub(/.*main_first_draw at=/,""); print $1; exit}')
    first_content=$(printf '%s\n' "$logs" | awk '/first_content at=/ {sub(/.*first_content at=/,""); print $1; exit}')
    first_plan=$(printf '%s\n' "$logs" | awk '/first_plan_settled at=/ {sub(/.*first_plan_settled at=/,""); print $1; exit}')
    first_frame=$(printf '%s\n' "$logs" | awk '/first_frame at=/ {sub(/.*first_frame at=/,""); print $1; exit}')
    v2_compile=$(printf '%s\n' "$logs" | awk '/v2_(init_compile|compile) at=.*ms=/ {sub(/.*ms=/,""); print $1; exit}')
    v1_compile=$(printf '%s\n' "$logs" | awk '/v1_(eager_compile|runtime_compile) at=.*ms=/ {sub(/.*ms=/,""); print $1; exit}')
    local rel_content rel_plan rel_frame rel_draw
    rel() { if [ -n "$1" ] && [ -n "$2" ]; then echo $(( $1 - $2 )); else echo ""; fi; }
    rel_draw=$(rel "$main_draw" "$app_create")
    rel_content=$(rel "$first_content" "$app_create")
    rel_plan=$(rel "$first_plan" "$app_create")
    rel_frame=$(rel "$first_frame" "$app_create")
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
      "$i" "${status:-?}" "${total:-}" "${wait:-}" "${rel_draw:-}" "${rel_content:-}" \
      "${rel_plan:-}" "${rel_frame:-}" "${v2_compile:-}" "${v1_compile:-}" >> "$raw"
    ms() { if [ -n "$1" ]; then echo "${1}ms"; else echo "n/a"; fi; }
    echo "run $i: Status=${status:-?} TotalTime=$(ms "$total") WaitTime=$(ms "$wait") first_draw=$(ms "$rel_draw") first_content=$(ms "$rel_content") first_plan=$(ms "$rel_plan") first_frame=$(ms "$rel_frame") v2_compile=$(ms "$v2_compile") v1_compile=$(ms "$v1_compile")"
  done
  echo "RAW $label (run status TotalTime WaitTime main_draw first_content first_plan first_frame v2_compile v1_compile)"
  cat "$raw"
  echo "RAW_FILE=$raw"
}

prepare_and_measure baseline "$BASELINE"
prepare_and_measure optimized "$OPTIMIZED"

echo
echo "Done. Raw TSV files are listed above; compute medians with e.g.:"
echo "  awk -F'\t' 'NR>1 && \$3!=\"\" {print \$3}' <file> | sort -n"
echo "Notes:"
echo "- Compare identical source (e.g. Hongguo V2 already installed) and identical network/device state."
echo "- On a warmed device, optimized should log feed_snapshot_restored before feed_refresh_done;"
echo "  second cold starts should not log v2_compile/v1_runtime_compile until after first_content."
echo "- First-ever install (empty app) cannot use snapshots/manifest caches and still downloads+compiles JS once."
