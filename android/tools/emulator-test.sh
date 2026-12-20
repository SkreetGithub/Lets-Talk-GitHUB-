#!/usr/bin/env bash
# Runs the demo-mode UI walkthrough on the CI emulator and collects screenshots.
# Called by .github/workflows/android.yml (job "emulator-test") from the android/ folder.
set -u
OUT=build/emulator-screens
mkdir -p "$OUT"
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.upappllc.lettalk.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee "$OUT/instrumentation.txt"
adb pull /sdcard/Android/data/com.upappllc.lettalk/files/screenshots/. "$OUT/" || true
adb logcat -d > "$OUT/logcat.txt" || true
ls -la "$OUT"
grep -q "^OK (" "$OUT/instrumentation.txt"
