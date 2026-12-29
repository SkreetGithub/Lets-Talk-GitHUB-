#!/usr/bin/env python3
"""Does Let Talk still ring when it is closed? (queue job LT-05)

A copy of the app built for the throwaway server (android/e2e), used from outside like a real phone: sign in on the screen, go to the
home screen, and then Android ends the app, the phone restarts, or it falls into deep sleep. Each time somebody calls and writes.
Nothing opens Let Talk again in between. Sign-ins last 90 seconds here, so the app must also renew its sign-in while closed.

NOT proven by this: the live server, a phone maker's own battery saver (Samsung, Xiaomi...), "Force stop" in Android's settings
(Android then allows nothing until the person opens the app), hours of sleep on a real phone.
Usage: closed-app-check.py <apk> <out dir> [prefix]"""
import json, os, re, subprocess, sys, time, urllib.request, uuid
import xml.etree.ElementTree as ET
from datetime import datetime, timezone

APK, OUT, PRE = sys.argv[1], sys.argv[2], (sys.argv[3] if len(sys.argv) > 3 else "c")
PKG, SERVER = "com.upappllc.lettalk", "http://127.0.0.1:5431"
os.makedirs(OUT, exist_ok=True)
results = []

def adb(*a, timeout=90):
    try: return subprocess.run(["adb", *a], capture_output=True, text=True, errors="replace", timeout=timeout).stdout
    except subprocess.TimeoutExpired: return ""
def sh(cmd, **k): return adb("shell", cmd, **k)
def shot(name):
    with open(f"{OUT}/{PRE}_{name}.png", "wb") as f: subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=f, timeout=60)
def result(what, ok, note=""):
    results.append((what, ok)); print(f"CLOSED APP: {'PASS' if ok else 'FAIL'}  {what}{'  (' + note + ')' if note else ''}", flush=True)
    if not ok: shot("FAILED_" + re.sub(r"\W+", "_", what)[:40])
def info(what): print("CLOSED APP: note  " + what, flush=True)
def until(check, seconds, every=1.0):
    """Seconds it took, or None."""
    t = time.time()
    while time.time() - t < seconds:
        if check(): return round(time.time() - t, 1)
        time.sleep(every)

# ---------------------------------------------------------------- the server and the other people
def http(method, path, body=None, who=None, prefer="return=representation"):
    q = urllib.request.Request(SERVER + path, method=method, data=json.dumps(body).encode() if body is not None else None,
                               headers={"content-type": "application/json", "prefer": prefer, **({"authorization": "Bearer " + who["token"]} if who else {})})
    with urllib.request.urlopen(q, timeout=20) as r: raw = r.read()
    return json.loads(raw) if raw else None
def now(): return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
def person(name, n):
    email = f"{name.lower()}.{uuid.uuid4().hex[:8]}@example.test"
    s = http("POST", "/auth/v1/signup", {"email": email, "password": "secret-1", "data": {"name": name, "phone": "", "gender": "female"}})
    p = {"name": name, "email": email, "id": s["user"]["id"], "token": s["access_token"]}
    http("PATCH", f"/rest/v1/profiles?id=eq.{p['id']}", {"phone": "(907) %03d-%04d" % (200 + n, uuid.uuid4().int % 10000)}, p)
    return p
def call(frm, to):
    i = str(uuid.uuid4())
    http("POST", "/rest/v1/calls", {"id": i, "caller_id": frm["id"], "callee_id": to["id"], "is_video": False, "status": "initiated",
                                    "created_at": now(), "participants": [frm["id"], to["id"]]}, frm)
    return i
def status(i): return http("GET", f"/__test/table/calls?id=eq.{i}&select=status")[0]["status"]
def give_up(frm, i): http("PATCH", f"/rest/v1/calls?id=eq.{i}&status=eq.initiated", {"status": "missed", "ended_at": now()}, frm)
def write(frm, to, text):
    chat = "_".join(sorted([frm["id"], to["id"]]))
    if not http("GET", f"/__test/table/chats?id=eq.{chat}&select=id"): http("POST", "/rest/v1/chats", {"id": chat, "participants": [frm["id"], to["id"]]}, frm)
    http("POST", "/rest/v1/messages", {"id": str(uuid.uuid4()).upper(), "chat_id": chat, "sender_id": frm["id"], "receiver_id": to["id"], "content": text,
                                       "type": "text", "timestamp": now()}, frm)

# ---------------------------------------------------------------- the phone
def notes():
    """The text of Let Talk's notifications, by channel. May still name one that is gone: ringing() asks what shows now."""
    out = {}
    for r in re.split(r"(?=NotificationRecord\()", sh("dumpsys notification --noredact").split("mArchive")[0]):
        if r.startswith("NotificationRecord(") and f"pkg={PKG} " in r[:300]:
            m = re.search(r"channel=(\w+)", r)
            if m: out[m[1]] = out.get(m[1], "") + r
    return out
def on_top(): return PKG in sh("dumpsys activity activities | grep -m1 -i topResumedActivity")
def words(): return " | ".join(n.get(k) for n in nodes() for k in ("text", "content-desc") if n.get(k))
def ringing():
    """The ringing notification, or (dark screen) the call screen that it opened."""
    # Only what shows now: "dumpsys notification" also lists old ones (run 52605001362).
    return f"|{PKG}|4202|" in sh("cmd notification list") or on_top() and "Decline" in words()
def pid(): return sh(f"pidof {PKG}").strip()
def ready():
    s = sh(f"dumpsys activity services {PKG}")
    m = re.search(r"ServiceRecord\{[^\n]*ReadyService.*?(?=\n  \* ServiceRecord|\Z)", s, re.S)
    return bool(m and "isForeground=true" in m[0])
def nodes():
    sh("uiautomator dump /sdcard/c.xml"); x = sh("cat /sdcard/c.xml")
    try: return list(ET.fromstring(x[x.index("<?xml"):]).iter("node"))
    except Exception: return []
def press(n):
    a = list(map(int, re.findall(r"\d+", n.get("bounds")))); sh(f"input tap {(a[0] + a[2]) // 2} {(a[1] + a[3]) // 2}"); time.sleep(1)
def tap(text, seconds=30, must=True):
    end = time.time() + seconds
    while time.time() < end:
        hit = [n for n in nodes() if text.lower() in ((n.get("text") or "").lower(), (n.get("content-desc") or "").lower())]
        if hit: press(hit[0]); return True
        time.sleep(1)
    if must: shot("FAILED"); print("on screen:", [n.get("text") for n in nodes() if n.get("text")][:30]); sys.exit(f"CLOSED APP: FAIL  did not find '{text}'")
    return False
def root():
    adb("root"); time.sleep(3); adb("wait-for-device")
def end_by_android():
    """What Android does when it needs memory: the process is gone at once, without a goodbye."""
    old = pid(); sh(f"kill -9 {old}"); gone = until(lambda: pid() != old, 10, 0.3)
    if gone is None: sys.exit("CLOSED APP: FAIL  could not end the app's process (no root on this emulator?)")
def back(what, seconds):
    t = until(ready, seconds); result(f"{what}: Let Talk comes back by itself", t is not None, f"{t} s" if t is not None else f"not within {seconds} s")
    return t is not None
def rings(what, decline=False):
    i = call(ben, ana); t = until(ringing, 43)
    result(f"{what}: a call rings", t is not None, f"after {t} s" if t is not None else "nothing in 43 s")
    if t is None: give_up(ben, i); return
    time.sleep(2); shot(re.sub(r"\W+", "_", what))
    result(f"{what}: with the caller's name", "Ben" in (notes().get("lettalk_incoming") or words()))
    if decline:
        sh("cmd statusbar expand-notifications"); time.sleep(2)
        if tap("Decline", 15, must=False): result(f"{what}: Decline works without opening the app", until(lambda: status(i) == "rejected", 15) is not None, "server says " + status(i))
        else: result(f"{what}: Decline is there to tap", False); give_up(ben, i)
        sh("cmd statusbar collapse")
    else: give_up(ben, i)
    result(f"{what}: the ringing stops", until(lambda: not ringing(), 15) is not None)
def written(what, text, seconds):
    t = until(lambda: text in notes().get("lettalk_messages", ""), seconds, 2)
    result(what, t is not None, f"after {t} s" if t is not None else f"nothing in {seconds} s")

# ---------------------------------------------------------------- the story
http("GET", "/__test/signins-last?seconds=7200")
ben, chi, ana = person("Ben", 1), person("Chi", 2), person("Ana", 3)
http("POST", "/rest/v1/blocks", {"blocker_id": ana["id"], "blocked_id": chi["id"]}, ana)
# The server's own rule already hides what a blocked person writes, so the steps about blocking could never fail (that is why run 21 couldn't
# prove them). Taken out here, on the throwaway database only: now it is the app that must keep them quiet, as on a server without that rule.
subprocess.run(["psql", "-q", "-h", "127.0.0.1", "-p", "5499", "-U", "postgres", "-d", "postgres", "-v", "ON_ERROR_STOP=1", "-c",
    'ALTER POLICY "Users can view messages in their chats" ON messages USING (auth.uid()::text IN (sender_id, receiver_id))'], check=True)
http("GET", "/__test/signins-last?seconds=90")       # from here on: Ana's own sign-in, renewed again and again
root(); print("Android", sh("getprop ro.build.version.release").strip())
adb("uninstall", PKG + ".test"); adb("uninstall", PKG)
if "Success" not in adb("install", "-g", APK, timeout=240): sys.exit("CLOSED APP: FAIL  did not install")
sh("logcat -b all -c"); sh("input keyevent 3")
sh(f"am start -W -n {PKG}/.MainActivity")
until(lambda: len([n for n in nodes() if n.get("class") == "android.widget.EditText"]) >= 2, 40)
for k, v in ((0, ana["email"]), (1, "secret-1")):
    press([n for n in nodes() if n.get("class") == "android.widget.EditText"][k]); sh(f"input text {v}")
sh("input keyevent 111"); time.sleep(1); tap("Sign In")
if until(ready, 40) is None: shot("FAILED"); sys.exit("CLOSED APP: FAIL  signed in, but 'Ready for calls' did not start")
tap("Skip", 15, must=False); tap("Cancel", 10, must=False)      # the tour; the battery question: NOT allowed yet
time.sleep(3); sh("input keyevent 3"); time.sleep(3)

info("battery saving is still on for Let Talk (the person said no)")
rings("in the background")
end_by_android()
if back("ended by Android", 60): rings("ended by Android", decline=True)
write(ben, ana, "Words from while it was ended"); end_by_android(); write(chi, ana, "Words from somebody blocked")
back("ended again", 90)
written("a message from the moment it was ended still shows", "Words from while it was ended", 80)
write(chi, ana, "More from somebody blocked"); time.sleep(1); write(ben, ana, "Later words")
written("a message after coming back shows", "Later words", 80)
time.sleep(5); result("somebody I blocked stays silent", "somebody blocked" not in notes().get("lettalk_messages", ""))

adb("reboot"); time.sleep(5); write(chi, ana, "Night words from somebody blocked"); write(ben, ana, "Words from while the phone was off")
adb("wait-for-device", timeout=240); until(lambda: sh("getprop sys.boot_completed").strip() == "1", 240, 3); root()
sh("input keyevent 82"); info("the phone restarted; nobody opens Let Talk")
if back("phone restarted", 240): rings("phone restarted")
written("a message from while the phone was off still shows", "while the phone was off", 80)
result("somebody I blocked stays silent after the restart", "somebody blocked" not in notes().get("lettalk_messages", ""))

def sleep_deep():
    sh("input keyevent 3"); sh("dumpsys battery unplug"); sh("input keyevent 223"); time.sleep(3)
    state = sh("dumpsys deviceidle force-idle").strip(); time.sleep(5); return state + ", now " + sh("dumpsys deviceidle get deep").strip()
info("deep sleep, battery saving on: " + sleep_deep()); rings("deep sleep, battery question refused")
sh("dumpsys deviceidle unforce"); sh("input keyevent 224"); time.sleep(3)
sh(f"dumpsys deviceidle whitelist +{PKG}")
info("deep sleep, battery question allowed: " + sleep_deep()); rings("deep sleep, battery question allowed")
sh("dumpsys deviceidle unforce"); sh("dumpsys battery reset"); sh("input keyevent 224"); sh("input keyevent 82")

crashes = [l for l in adb("logcat", "-d", "-b", "crash").splitlines() if f"Process: {PKG}," in l or f">>> {PKG} <<<" in l]
result("no crash since the restart", not crashes, "; ".join(crashes[:3]))
with open(f"{OUT}/{PRE}_logcat.txt", "w") as f: f.write(adb("logcat", "-d"))
bad = [w for w, ok in results if not ok]
if bad: print("\n".join(l for l in open(f"{OUT}/{PRE}_logcat.txt") .read().splitlines() if "LetTalk" in l or "ForegroundServiceStart" in l or PKG in l and "Restart" in l)[-6000:])
print(f"RESULT closed-app={'PASS' if not bad else 'FAIL'} ({len(results) - len(bad)} of {len(results)})")
sys.exit(1 if bad else 0)
