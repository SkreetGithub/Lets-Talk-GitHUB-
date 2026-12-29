#!/usr/bin/env bash
# Usage: run-journey.sh <apks dir> <out dir>. The app's own code against the throwaway server that android/e2e/start.sh started on this computer.
set -uo pipefail
APKS="$1"; OUT="$2"; mkdir -p "$OUT"; R=1
for i in $(seq 1 30); do adb shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus | grep -qi launcher && break; sleep 5; done
adb install -r -g "$(find "$APKS" -name app-debug.apk | head -1)" && adb install -r -g "$(find "$APKS" -name app-debug-androidTest.apk | head -1)" || exit 1
adb logcat -G 8M || true; adb logcat -b all -c || true
timeout 1200 adb shell am instrument -w -e class com.upappllc.lettalk.RealServerJourneyTest -e server http://10.0.2.2:5431 com.upappllc.lettalk.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee "$OUT/journey.txt"
adb exec-out run-as com.upappllc.lettalk tar -cf - files/screenshots > "$OUT/shots.tar" && tar -xf "$OUT/shots.tar" -C "$OUT" --strip-components=2; rm -f "$OUT/shots.tar"
adb logcat -d > "$OUT/logcat.txt" || true
grep -qE "^OK \\([0-9]+ tests?\\)" "$OUT/journey.txt" && ! grep -q "FAILURES!!!" "$OUT/journey.txt" && R=0
# A crash in native code or in Android itself leaves no Java error: print Android's own crash list and why the app's process ended.
[ $R = 0 ] || { echo "--- crash list"; adb logcat -d -b crash | tail -60; echo "--- why it ended"; adb shell dumpsys activity exit-info com.upappllc.lettalk 2>/dev/null | head -30; }
[ $R = 0 ] || grep -E "AndroidRuntime|LetTalkGroup|LetTalkCall" "$OUT/logcat.txt" | tail -80
# Closed, ended by Android, restarted, asleep: does it still ring? (closed-app-check.py)
C=0
[ ! -f "$APKS/closed-app-before.apk" ] || timeout 1500 python3 ci/closed-app-check.py "$APKS/closed-app-before.apk" "$OUT" before | sed 's/^/BEFORE THE FIX: /' || true
timeout 1500 python3 ci/closed-app-check.py "$APKS/closed-app.apk" "$OUT" || C=1
bash ci/print-shots.sh "$OUT" journey
echo "RESULT whole-journey=$([ $R = 0 ] && echo PASS || echo FAIL)"
echo "RESULT closed-app-check=$([ $C = 0 ] && echo PASS || echo FAIL)"
exit $((R || C))
