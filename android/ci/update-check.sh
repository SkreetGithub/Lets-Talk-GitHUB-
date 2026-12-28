#!/usr/bin/env bash
# Usage: update-check.sh <older apk> <new apk> <out dir>
# Installs an older Let Talk, uses it in Spanish, installs the new one over it: it must open, still be in Spanish, and not crash.
# It does NOT prove that somebody stays signed in: that needs the real server key.
set -uo pipefail
OLD="$1"; NEW="$2"; OUT="$3"; P=com.upappllc.lettalk; F=shared_prefs/lettalk_settings.xml
fail() { echo "::error::Update check: $1"; adb exec-out screencap -p > "$OUT/u_FAILED.png"; adb logcat -d -b crash | tail -40; exit 1; }
code() { adb shell dumpsys package $P | grep -m1 -oE 'versionCode=[0-9]+' | cut -d= -f2; }
screen() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml 2>/dev/null; }
shows() { for i in $(seq 1 30); do screen | grep -q "$1" && return 0; sleep 2; done; return 1; }
adb uninstall $P >/dev/null 2>&1
for n in 1 2 3 4; do adb install -g "$OLD" && break; sleep 30; done
A=$(code); [ "$A" = 2 ] || fail "the older version is '$A', not 2"
adb logcat -b crash -c || true
adb shell am start -W -n $P/.MainActivity >/dev/null; shows 'Sign In' || fail "the older version did not open"
adb shell am force-stop $P
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n    <string name="language">es</string>\n    <boolean name="autoTranslate" value="false" />\n</map>\n' > "$OUT/u.xml"
adb push "$OUT/u.xml" /data/local/tmp/u.xml >/dev/null; adb shell chmod 644 /data/local/tmp/u.xml
adb shell run-as $P mkdir -p shared_prefs; adb shell run-as $P cp /data/local/tmp/u.xml $F || fail "could not save the settings"
adb shell am start -W -n $P/.MainActivity >/dev/null; shows 'Iniciar sesi' || fail "the older version is not in Spanish"
adb install -r "$NEW" || fail "the new version did not install over the older one"
B=$(code); [ "${B:-0}" -gt "$A" ] || fail "the version did not go up ($A to $B)"
adb shell am start -W -n $P/.MainActivity >/dev/null; shows 'Iniciar sesi' || fail "after the update the app did not open in Spanish"
adb shell run-as $P cat $F | grep -q 'name="autoTranslate" value="false"' || fail "a setting was lost"
adb exec-out screencap -p > "$OUT/u_after_update.png"
adb logcat -d -b crash | grep -qE "Process: $P,|>>> $P <<<" && fail "the app crashed"
adb uninstall $P >/dev/null      # the other tests start on a clean phone
echo "UPDATE CHECK: PASS (version $A to $B, language and settings kept)"
