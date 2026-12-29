#!/usr/bin/env bash
# Usage: run-emulator.sh <apks dir> <out dir> <true|false: also check the shrunk store code>
# Waits for a calm home screen first ("booted" is not "ready" on Android 16), then runs the tests.
set -uo pipefail
APKS="$1"; OUT="$2"; mkdir -p "$OUT"; A=0; B=0
for i in $(seq 1 36); do
  LOAD=$(adb shell cat /proc/loadavg 2>/dev/null | cut -d. -f1 | tr -d '\r')
  FOCUS=$(adb shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus | tr -d '\r')
  echo "settling $i: load=$LOAD $FOCUS"
  case "$FOCUS" in *auncher*) [ "${LOAD:-99}" -lt 6 ] && break;; esac
  sleep 5
done
echo "Android $(adb shell getprop ro.build.version.release | tr -d '\r'), memory page $(adb shell getconf PAGE_SIZE | tr -d '\r') bytes"
# The 16 KB emulator's own Android sometimes crashes and restarts itself before Let Talk is even installed
# (run 52147424721: "Can't find service: package"). Only installing is tried again, never a failed test.
put() {
  for n in 1 2 3 4; do
    adb install -r -g "$1" && return 0
    echo "INSTALL FAILED, try $n: waiting for Android"
    for w in $(seq 1 24); do sleep 5; adb shell pm path android 2>/dev/null | grep -q package: && [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; done
    sleep 20
  done
  return 1
}
NEW="$(find "$APKS" -name app-debug.apk | head -1)"; OLD="$(find "$APKS" -name old-version.apk | head -1)"
U=0; [ -z "$OLD" ] || bash ci/update-check.sh "$OLD" "$NEW" "$OUT" || U=1
put "$NEW"
put "$(find "$APKS" -name app-debug-androidTest.apk | head -1)"
# On the 16 KB image Android's own "Profile Saver" thread sometimes crashes inside Android (libart: "Check failed: copied_methods_start")
# and takes the running app along (runs 52254882191 and 52260080245). It only notes which code is used often, to start apps faster later.
# Switched off on that image only; an app asks for it when it starts (LoadedApk), so no restart is needed.
if [ "$(adb shell getconf PAGE_SIZE | tr -d '\r')" = 16384 ]; then
  adb root; sleep 3; adb wait-for-device
  adb shell setprop dalvik.vm.usejitprofiles false
  adb unroot; sleep 3; adb wait-for-device
  echo "16 KB image: usejitprofiles=$(adb shell getprop dalvik.vm.usejitprofiles | tr -d '\r')"
fi
adb logcat -G 8M || true; adb logcat -b all -c || true
LOCKED="com.upappllc.lettalk.CallRealTest#ringsOnALockedPhone,com.upappllc.lettalk.GroupCallRealTest#groupCallOnALockedPhone"
all_tests() {
  timeout 2100 adb shell am instrument -w -e notClass com.upappllc.lettalk.StorePicturesTest,com.upappllc.lettalk.PermissionRefusedTest,com.upappllc.lettalk.RealServerJourneyTest,$LOCKED com.upappllc.lettalk.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee "$OUT/instrumentation.txt"
}
all_tests
# Android's own test tool ("UiAutomation" thread) sometimes crashes inside Android's code on the 16 KB image and takes the app along
# (run 52187736193). Only for exactly that crash everything runs once more. A failed test, or a crash anywhere else, stays a failure.
adb logcat -d -b crash > "$OUT/crash.txt" 2>/dev/null || true
if grep -q "Process crashed" "$OUT/instrumentation.txt" && grep -q "name: UiAutomation  >>> com.upappllc.lettalk <<<" "$OUT/crash.txt" \
   && ! grep -E "pid: .*>>> com.upappllc.lettalk <<<" "$OUT/crash.txt" | grep -qv "name: UiAutomation " && ! grep -q "Process: com.upappllc.lettalk," "$OUT/crash.txt"; then
  echo "ANDROID'S TEST TOOL CRASHED (not Let Talk): running all tests once more"
  mv "$OUT/instrumentation.txt" "$OUT/instrumentation-first.txt"; adb logcat -b all -c || true; sleep 10
  all_tests
fi
# Pictures for Google Play: sample data, clean status bar, group calls hidden like in the store version.
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 36 ] && [ "$(adb shell getconf PAGE_SIZE | tr -d '\r')" = 4096 ]; then
  timeout 300 adb shell am instrument -w -e class com.upappllc.lettalk.StorePicturesTest com.upappllc.lettalk.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee "$OUT/pictures.txt"
else echo "OK (0 tests)" > "$OUT/pictures.txt"; fi
# Again with the permissions taken away: tapping "Don't allow" on Android's own question.
for p in RECORD_AUDIO CAMERA READ_CONTACTS ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do
  adb shell pm revoke com.upappllc.lettalk android.permission.$p
  adb shell pm clear-permission-flags com.upappllc.lettalk android.permission.$p user-set user-fixed >/dev/null 2>&1   # Android 11 has no such command
done
timeout 400 adb shell am instrument -w -e class com.upappllc.lettalk.PermissionRefusedTest com.upappllc.lettalk.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee "$OUT/refused.txt"
# Last and alone: calls on a phone locked with a PIN. A lock screen left behind would spoil every test after it (run 52406309877).
for p in RECORD_AUDIO CAMERA READ_CONTACTS ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do adb shell pm grant com.upappllc.lettalk android.permission.$p; done
timeout 400 adb shell am instrument -w -e class "$LOCKED" com.upappllc.lettalk.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee "$OUT/locked.txt"
# Screenshots are in the app's private files (debug build, so run-as can read them).
adb exec-out run-as com.upappllc.lettalk tar -cf - files/screenshots > "$OUT/shots.tar" && tar -xf "$OUT/shots.tar" -C "$OUT" --strip-components=2; rm -f "$OUT/shots.tar"
adb logcat -d > "$OUT/logcat.txt" || true
adb logcat -d -b crash > "$OUT/crash-end.txt" 2>/dev/null || true
adb logcat -d -b events 2>/dev/null | grep "am_anr" | grep "com.upappllc.lettalk," > "$OUT/anr.txt" || true
echo "LET TALK DURING THE APP TESTS: crashes=$(cat "$OUT/crash.txt" "$OUT/crash-end.txt" | grep -E "Process: com.upappllc.lettalk,|>>> com.upappllc.lettalk <<<" | sort -u | wc -l) freezes=$(wc -l < "$OUT/anr.txt")"
grep -hE "outgoing (not placed|connection refused)|phone account not registered|incoming (not reported|connection refused)|sound goes to" "$OUT/logcat.txt" | cut -c32-200 | sort | uniq -c | head -20   # Android's call system
grep -h "LetTalkDump" "$OUT/logcat.txt" | cut -c1-400 | head -80   # what a test saw or fell back to
ok() { grep -qE "^OK \([0-9]+ tests?\)" "$1" && ! grep -q "FAILURES!!!" "$1"; }
if ! ok "$OUT/instrumentation.txt" || ! ok "$OUT/refused.txt" || ! ok "$OUT/pictures.txt" || ! ok "$OUT/locked.txt"; then
  A=1; grep -E "AndroidRuntime|DEBUG   :" "$OUT/logcat.txt" | head -80; grep -E "LetTalkGroup|LetTalkCall|LetTalkTelecom" "$OUT/logcat.txt" | tail -60
fi
if [ "$3" = true ]; then python3 ci/store-code-check.py "$(find "$APKS" -name store-check.apk | head -1)" "$OUT" || B=1; fi
bash ci/print-shots.sh "$OUT" "api$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
echo "RESULT update=$([ -z "$OLD" ] && echo SKIPPED || ([ $U = 0 ] && echo PASS || echo FAIL))"
echo "RESULT app-tests=$([ $A = 0 ] && echo PASS || echo FAIL) store-code=$([ "$3" != true ] && echo SKIPPED || ([ $B = 0 ] && echo PASS || echo FAIL))"
exit $((A || B || U))
