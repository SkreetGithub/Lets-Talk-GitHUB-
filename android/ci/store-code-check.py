#!/usr/bin/env python3
"""Opens the shrunk (R8) store code with sample data and the network off, walks through the main
screens, then taps at random. Proves it starts and doesn't crash. It does NOT prove real sign-in or calls."""
import os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

APK, OUT = sys.argv[1], sys.argv[2]
PKG = "com.upappllc.lettalk"
os.makedirs(OUT, exist_ok=True)

def adb(*a, **k):
    return subprocess.run(["adb", *a], capture_output=True, text=True, **k)

def shot(name):   # k_, never s_: s_ are the Google Play pictures, and two of them were overwritten from here until run 13
    with open(f"{OUT}/k_{name}.png", "wb") as f:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f)

def stop(why):
    shot("FAILED")
    log = adb("logcat", "-d").stdout
    print("\n".join(l for l in log.splitlines() if "AndroidRuntime" in l or "libc" in l and "Fatal" in l)[:6000])
    print(f"::error::Store code check: {why}")
    sys.exit(1)

def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    x = adb("shell", "cat", "/sdcard/ui.xml").stdout
    try:
        return list(ET.fromstring(x[x.index("<?xml"):]).iter("node"))
    except Exception:
        return []

def find(what, timeout=30, cls=None, index=0):
    end = time.time() + timeout
    while time.time() < end:
        if not adb("shell", "pidof", PKG).stdout.strip():
            stop(f"closed while waiting for {what}")
        hits = [n for n in nodes() if (n.get("class") == cls if cls else what in (n.get("text"), n.get("content-desc")) or
                (what.endswith("*") and what[:-1] in (n.get("text", "") + "|" + n.get("content-desc", ""))))]
        if len(hits) > index:
            return hits[index]
        time.sleep(1)
    stop(f"didn't find '{what}'")

def tap(what, **k):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", find(what, **k).get("bounds")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
    time.sleep(1)

for p in (PKG + ".test", PKG):
    adb("uninstall", p)
adb("shell", "svc", "wifi", "disable"); adb("shell", "svc", "data", "disable")
r = adb("install", "-g", APK)
if "Success" not in r.stdout:
    stop("did not install: " + r.stdout + r.stderr)
adb("logcat", "-b", "all", "-c")   # also the events: a crash in the app tests before this must not count here
adb("shell", "am", "start", "-W", "-n", PKG + "/.MainActivity", "--ez", "lettalk_demo", "true")
FIELD = "android.widget.EditText"
# Twice at most: on the 16 KB image Android's own system screen sometimes crashes right here and restarts every open screen,
# and the password is not kept then, on purpose (run 52168924850).
for attempt in (1, 2):
    tap("email", cls=FIELD)
    adb("shell", "input", "keycombination", "113", "29"); adb("shell", "input", "keyevent", "67")   # empty it first
    adb("shell", "input", "text", "demo@lettalk.app")
    tap("password", cls=FIELD, index=1); adb("shell", "input", "text", "demo1234")
    shot("1_sign_in_keyboard")
    adb("shell", "input", "keyevent", "111"); time.sleep(1)   # Esc closes the keyboard, never the app
    tap("Sign In"); time.sleep(5)
    system_crashed = any("am_crash" in l and "com.android.systemui" in l for l in adb("logcat", "-d", "-b", "events").stdout.splitlines())
    if attempt == 1 and system_crashed and len([n for n in nodes() if n.get("class") == FIELD]) >= 2:
        print("Android's own system screen crashed and restarted the app's screen: signing in once more"); continue
    break
tap("Skip")
tap("Maria Lopez*")
find("Show Original*"); shot("2_chat")
# Photo must never close the app, even on a phone with no photo picker (the 16 KB emulator has none).
tap("Add"); tap("Photo"); time.sleep(4)
if not adb("shell", "pidof", PKG).stdout.strip():
    stop("closed when Photo was tapped")
if PKG not in adb("shell", "dumpsys window | grep mCurrentFocus").stdout:
    adb("shell", "input", "keyevent", "4"); time.sleep(2)   # the picker opened: close it
tap("Voice Call"); find("Connected*"); shot("3_call")
tap("End call"); time.sleep(3)
# Text from a saved picture, read by the shrunk code with no internet.
HERE = os.path.dirname(os.path.abspath(__file__))
adb("push", f"{HERE}/scan-me.png", "/sdcard/Pictures/scan-me.png")
adb("shell", "content", "call", "--uri", "content://media", "--method", "scan_volume", "--arg", "external_primary"); time.sleep(3)
if not any(n.get("text") == "Translator" for n in nodes()):
    adb("shell", "input", "keyevent", "4"); time.sleep(2)
tap("Translator"); tap("Scan Text"); tap("Choose from Library"); time.sleep(4)
scan = "UNTESTED (Android's own picture chooser could not be used here)"
end = time.time() + 40
while time.time() < end:
    hits = [n for n in nodes() if re.match(r"(Photo taken|scan-me)", n.get("content-desc") or n.get("text") or "")]
    if hits:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", hits[0].get("bounds")))
        adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)); time.sleep(3)
        if PKG not in adb("shell", "dumpsys window | grep mCurrentFocus").stdout:
            for n in nodes():      # some versions ask to confirm
                if n.get("text") in ("Done", "Add", "Select", "Open"):
                    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)); break
        find("Platform 9 is open*", timeout=60); scan = "PASS"   # picked, so not reading it is a failure
        break
    time.sleep(1)
shot("5_scanned_text")
if scan != "PASS":
    print("on screen:", [n.get("content-desc") or n.get("text") for n in nodes() if n.get("content-desc") or n.get("text")][:40])
    adb("shell", "input", "keyevent", "4"); time.sleep(2)
print("STORE CODE SCAN TEXT:", scan)
# Other apps on the emulator may crash (Google's keyboard did, on the 16 KB image, Dec 27): monkey carries on,
# and only Let Talk's own crashes and freezes count. All the taps must still have happened.
mk = adb("shell", "monkey", "-p", PKG, "-s", "7", "--throttle", "150", "--pct-syskeys", "0", "--pct-appswitch", "0",
         "--ignore-crashes", "--ignore-native-crashes", "--ignore-timeouts", "1500")
shot("4_after_random_taps")
time.sleep(3)
main = adb("logcat", "-d", "-b", "main,crash").stdout
events = adb("logcat", "-d", "-b", "events").stdout
ours = [l for l in main.splitlines() if f"Process: {PKG}," in l or f">>> {PKG} <<<" in l]
ours += [l for l in events.splitlines() if ("am_crash" in l or "am_anr" in l) and PKG in l]
others = {l.split(",")[2] for l in events.splitlines() if "am_crash" in l and PKG not in l and l.count(",") > 2}
if others:
    print("other apps that crashed (not Let Talk):", ", ".join(sorted(others)))
if ours:
    print("\n".join(ours[:20])); print(adb("logcat", "-d", "-b", "crash").stdout[-5000:]); stop("Let Talk crashed or froze during random taps")
if "Events injected: 1500" not in mk.stdout:
    print(mk.stdout[-2000:]); stop("the random taps did not finish")
print("STORE CODE CHECK: PASS (opened, signed in to sample data, chat, demo call, 1500 random taps)")
