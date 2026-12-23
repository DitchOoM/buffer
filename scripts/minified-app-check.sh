#!/usr/bin/env bash
# Installs the minified app (:buffer-minified-app:assembleRelease: R8, no default rules), starts it on the device <serial> and reads its
# answer from the log: OK when every native function of the library was found by its name. Nothing stays on the device.
#
#   ANDROID_HOME=... scripts/minified-app-check.sh <serial> [apk]
set -euo pipefail
serial="$1"
here="$(cd "$(dirname "$0")/.." && pwd)"
apk="${2:-$here/buffer-minified-app/build/outputs/apk/release/buffer-minified-app-release.apk}"
adb="${ANDROID_HOME:?}/platform-tools/adb"
package=com.ditchoom.buffer.minified
trap '"$adb" -s "$serial" uninstall $package >/dev/null 2>&1 || true' EXIT
"$adb" -s "$serial" install -r "$apk" >/dev/null
"$adb" -s "$serial" logcat -c
"$adb" -s "$serial" shell am start -n $package/.CheckActivity >/dev/null
for _ in $(seq 1 30); do
  answer="$("$adb" -s "$serial" logcat -d -s MINIFIED:I | grep -m1 'MINIFIED' || true)"
  [ -n "$answer" ] && break
  sleep 1
done
echo "${answer:-no answer}"
case "$answer" in *" OK") exit 0 ;; *) exit 1 ;; esac
