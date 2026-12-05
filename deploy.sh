#!/usr/bin/env bash
#
# Build, install and launch on a device.
#
#   ./deploy.sh              build + install + launch + clear logcat
#   ./deploy.sh log          the above, then follow the app's logcat
#   ./deploy.sh log-only     just follow the logcat
#
# DEVICE=<serial or ip:port> picks a device; with it unset, adb uses the only
# one attached. ADB overrides the adb binary.
#
set -euo pipefail

cd "$(dirname "$0")"

ADB="${ADB:-}"
if [ -z "$ADB" ]; then
  for candidate in /c/workenv/platform-tools/adb.exe \
                   "${ANDROID_SDK_ROOT:-}/platform-tools/adb" \
                   "${ANDROID_SDK_ROOT:-}/platform-tools/adb.exe"; do
    [ -f "$candidate" ] && { ADB="$candidate"; break; }
  done
  ADB="${ADB:-adb}"
fi

DEVICE="${DEVICE:-}"
APK="out/datapad-debug.apk"
PKG="com.example.datapad"
TAGS="DesktopActivity:I DatapadService:I BootReceiver:I AndroidRuntime:E"

adb_() {
  if [ -n "$DEVICE" ]; then "$ADB" -s "$DEVICE" "$@"; else "$ADB" "$@"; fi
}

follow_log() {
  adb_ logcat -v brief -s $TAGS
}

if [ "${1:-}" = "log-only" ]; then
  follow_log
  exit 0
fi

case "$DEVICE" in
  *:*) echo "==> connecting to $DEVICE"; "$ADB" connect "$DEVICE" >/dev/null || true ;;
esac

echo "==> building"
sh ./build.sh debug

echo "==> installing"
adb_ install -r "$APK"

echo "==> launching"
adb_ logcat -c || true
adb_ shell am start -n "$PKG/.DesktopActivity" >/dev/null

echo "==> up"
if [ "${1:-}" = "log" ]; then
  follow_log
fi
