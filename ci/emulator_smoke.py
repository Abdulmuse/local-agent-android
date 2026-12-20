#!/usr/bin/env python3
"""Emulator core smoke test: drives the real UI via UiAutomator dumps.

Covers: launch, Talk UI present, accessibility enable via adb,
typed deterministic commands, Stop clearing state, model-state
honesty (fresh install must not claim a ready/active executor).

Does NOT cover arm64 native inference or speech transcription;
the x86_64 emulator cannot load the arm64 .so files.
"""
import os, re, subprocess, sys, time, xml.etree.ElementTree as ET

PKG = "com.abdul.localagent"
OUT = sys.argv[1] if len(sys.argv) > 1 else "ci-artifacts"
os.makedirs(OUT, exist_ok=True)
failures = []

def adb(*args, timeout=60):
    return subprocess.run(["adb", *args], capture_output=True,
                          text=True, timeout=timeout)

def sh(cmd):
    return adb("shell", cmd).stdout

def dump(name):
    sh("uiautomator dump /sdcard/window_dump.xml >/dev/null 2>&1")
    xml = sh("cat /sdcard/window_dump.xml")
    with open(os.path.join(OUT, name + ".xml"), "w") as f:
        f.write(xml)
    return xml

def shot(name):
    with open(os.path.join(OUT, name + ".png"), "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"],
                               capture_output=True).stdout)

def nodes(xml):
    try:
        return list(ET.fromstring(xml).iter("node"))
    except ET.ParseError:
        return []

def find(xml, needle):
    """Node whose text or content-desc contains needle (case-insens.)."""
    n = needle.lower()
    for node in nodes(xml):
        for attr in ("text", "content-desc"):
            if n in (node.get(attr) or "").lower():
                return node
    return None

def screen_h(xml):
    try:
        m=re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",
                   ET.fromstring(xml).get("bounds",""))
        return int(m.group(4)) if m else 10**9
    except Exception:
        return 10**9

def visible(xml,node):
    if not node: return False
    m=re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",node.get("bounds",""))
    if not m: return False
    x1,y1,x2,y2=map(int,m.groups())
    return x2>x1 and y2>y1 and y1>=0 and y2<=screen_h(xml)

def find_exact(xml,needle):
    for node in nodes(xml):
        if needle in ((node.get("text") or ""),(node.get("content-desc") or "")):
            return node
    return find(xml,needle)

def tap(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if not m:
        return False
    x1, y1, x2, y2 = map(int, m.groups())
    sh(f"input tap {(x1+x2)//2} {(y1+y2)//2}")
    time.sleep(1.2)
    return True

def check(name, cond, detail=""):
    print(("PASS " if cond else "FAIL ") + name + (f" — {detail}" if detail else ""))
    if not cond:
        failures.append(name)

def type_command(text):
    xml = dump("before-type")
    field = find_exact(xml, "Command input")
    if field and not visible(xml,field):
        sh("input swipe 540 1800 540 700 300"); time.sleep(1)
        xml=dump("before-type-scrolled"); field=find_exact(xml,"Command input")
    if not field or not tap(field):
        return False
    time.sleep(0.8)
    sh("input keyevent 123")  # move to end
    for _ in range(40):
        sh("input keyevent 67")  # delete existing draft
    sh("input text " + text.replace(" ", "%s"))
    time.sleep(0.5)
    sh("input keyevent 111")  # hide keyboard (ESC)
    time.sleep(0.8)
    xml = dump("typed")
    if text.lower() not in xml.lower():
        print(f"  typed text not in hierarchy for {text!r}")
    run = find_exact(xml, "Run command")
    if run and not visible(xml,run):
        sh("input swipe 540 1800 540 700 300"); time.sleep(1)
        xml=dump("typed-scrolled"); run=find_exact(xml,"Run command")
    return bool(run and visible(xml,run) and tap(run))

# --- launch ---
sh(f"am force-stop {PKG}")
sh(f"pm grant {PKG} android.permission.RECORD_AUDIO")
sh(f"am start -n {PKG}/.MainActivity")
time.sleep(4)
xml = dump("01-launch"); shot("01-launch")
check("app launches to Agent screen", find(xml, "What should I do") is not None)
check("Talk button present and visible on launch",
      visible(xml, find_exact(xml, "Talk")))
check("Command input present and visible on launch",
      visible(xml, find_exact(xml, "Command input")))
check("Stop button present and visible on launch",
      visible(xml, find_exact(xml, "Stop")))

# --- model-state honesty on fresh install ---
check("no fake ready executor on fresh install",
      find(xml, "No executor model installed") is not None
      or find(xml, "Ready") is None,
      "fresh emulator has no models; UI must not claim one is ready")

# --- enable accessibility service via adb ---
sh(f"settings put secure enabled_accessibility_services "
   f"{PKG}/{PKG}.AgentAccessibilityService")
sh("settings put secure accessibility_enabled 1")
time.sleep(2)
sh(f"am start -n {PKG}/.MainActivity")
time.sleep(2)
xml = dump("02-accessibility"); shot("02-accessibility")
check("accessibility service enables via adb",
      find(xml, "Accessibility ON") is not None)

# --- typed deterministic command: scroll down (own screen) ---
check("typed 'scroll down' runs", type_command("scroll down"))
time.sleep(2)
xml = dump("03-scroll"); shot("03-scroll")
check("scroll command not stuck behind phantom task",
      find(xml, "Stopping current task") is None)

# --- identity question answered instantly, honestly ---
check("typed 'what model are you' runs", type_command("what model are you"))
time.sleep(2)
xml = dump("04-identity"); shot("04-identity")
check("identity answer is honest about missing model",
      find(xml, "No executor model installed") is not None
      or find(xml, "not installed") is not None)

# --- Stop clears state, next command still runs ---
xml = dump("05-before-stop")
stop = find_exact(xml, "Stop")
if stop and not visible(xml,stop):
    sh("input swipe 540 1800 540 700 300"); time.sleep(1)
    xml=dump("05-before-stop-scrolled"); stop=find_exact(xml,"Stop")
check("Stop tappable", bool(stop and visible(xml,stop) and tap(stop)))
time.sleep(1)
xml = dump("06-after-stop"); shot("06-after-stop")
check("Stop reports ready state",
      find(xml, "Ready") is not None or find(xml, "Nothing was running") is not None)
check("command after Stop runs", type_command("scroll down"))
time.sleep(2)
xml = dump("07-after-stop-command")
check("no phantom-task queue after Stop",
      find(xml, "Stopping current task") is None)

# --- crash check ---
log = sh("logcat -d -t 400")
with open(os.path.join(OUT, "logcat.txt"), "w") as f:
    f.write(log)
check("no fatal crash in logcat",
      "FATAL EXCEPTION" not in log or PKG not in log)

print(f"\n{len(failures)} failure(s): {failures}" if failures else "\nAll smoke checks passed")
sys.exit(1 if failures else 0)
