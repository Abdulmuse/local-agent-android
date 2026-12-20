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
    # Always log what is actually on screen, so a failure is
    # diagnosable from the CI log alone (no artifact download).
    seen = []
    for node in nodes(xml):
        for attr in ("text", "content-desc"):
            v = (node.get(attr) or "").strip()
            if v and v not in seen:
                seen.append(v[:60])
    print(f"[dump {name}] nodes={len(nodes(xml))} xml_bytes={len(xml)} "
          f"texts={seen[:80]}")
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

BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")

def bounds_of(node):
    if node is None: return None  # NOT `not node`: leaf Elements are falsy
    m = BOUNDS.match(node.get("bounds", ""))
    return tuple(map(int, m.groups())) if m else None

def screen_size(xml):
    # <hierarchy> itself has no bounds; the first (root frame)
    # node covers the display. Do NOT use max extent over all
    # nodes: below-fold ScrollView children extend past the
    # screen and would inflate it.
    ns = nodes(xml)
    if ns:
        b = bounds_of(ns[0])
        if b and b[2] > b[0] and b[3] > b[1]:
            return b[2], b[3]
    w = h = 0
    for node in ns:
        b = bounds_of(node)
        if b:
            w, h = max(w, b[2]), max(h, b[3])
    return w, h

def visible(xml,node):
    """Tappable on screen: non-empty bounds whose centre lies
    inside the display. (Fully-contained was too strict for a
    panel touching the nav bar; centre-on-screen is what a tap
    needs, and off-fold ScrollView nodes get clipped/empty or
    below-screen bounds, which this still rejects.)"""
    b = bounds_of(node)
    if not b: return False
    x1,y1,x2,y2 = b
    if x2<=x1 or y2<=y1: return False
    w,h = screen_size(xml)
    return 0 <= (x1+x2)//2 <= w and 0 <= (y1+y2)//2 <= h

def describe(xml, needle):
    node = find_exact(xml, needle)
    if node is None:
        return f"{needle!r}: NOT IN HIERARCHY screen={screen_size(xml)}"
    return (f"{needle!r}: text={node.get('text')!r} "
            f"desc={node.get('content-desc')!r} "
            f"bounds={node.get('bounds')} screen={screen_size(xml)}")

def find_exact(xml,needle):
    for node in nodes(xml):
        if needle in ((node.get("text") or ""),(node.get("content-desc") or "")):
            return node
    return find(xml,needle)

def status_text(xml):
    """Text of the persistent fixed-panel status node, or ''."""
    node = find_exact(xml, "Agent status")
    return (node.get("text") or "") if node is not None else ""

def tap(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if not m:
        return False
    x1, y1, x2, y2 = map(int, m.groups())
    sh(f"input tap {(x1+x2)//2} {(y1+y2)//2}")
    time.sleep(1.2)
    return True

def hide_keyboard():
    """Hide IME reliably. ESC (111) does not hide Gboard in the
    emulator, so taps at fixed-panel bounds landed on keys and
    status never changed from initial (run #20). BACK hides the
    IME only when it is shown; when not shown BACK would exit the
    activity, so check dumpsys first."""
    for _ in range(3):
        info = sh("dumpsys input_method | grep -E 'mInputShown|mShowRequested'")
        if "mInputShown=true" not in info:
            return True
        sh("input keyevent 4")  # BACK: hides IME when shown
        time.sleep(0.8)
    return "mInputShown=true" not in sh(
        "dumpsys input_method | grep mInputShown")

def check(name, cond, detail=""):
    print(("PASS " if cond else "FAIL ") + name + (f" — {detail}" if detail else ""))
    if not cond:
        failures.append(name)

def type_command(text):
    xml = dump("before-type")
    field = find_exact(xml, "Command input")
    if field is not None and not visible(xml,field):
        sh("input swipe 540 1800 540 700 300"); time.sleep(1)
        xml=dump("before-type-scrolled"); field=find_exact(xml,"Command input")
    print("  " + describe(xml, "Command input"))
    if field is None or not tap(field):
        return False
    time.sleep(0.8)
    sh("input keyevent 123")  # move to end
    for _ in range(40):
        sh("input keyevent 67")  # delete existing draft
    sh("input text " + text.replace(" ", "%s"))
    time.sleep(0.5)
    hide_keyboard()
    time.sleep(0.5)
    xml = dump("typed")
    if text.lower() not in xml.lower():
        print(f"  typed text not in hierarchy for {text!r}; "
              f"status={status_text(xml)!r}")
        return False
    run = find_exact(xml, "Run command")
    if run is not None and not visible(xml,run):
        sh("input swipe 540 1800 540 700 300"); time.sleep(1)
        xml=dump("typed-scrolled"); run=find_exact(xml,"Run command")
    print("  " + describe(xml, "Run command"))
    return bool(run is not None and visible(xml,run) and tap(run))

# --- launch ---
sh(f"am force-stop {PKG}")
sh(f"pm grant {PKG} android.permission.RECORD_AUDIO")
sh(f"am start -n {PKG}/.MainActivity")
time.sleep(4)
xml = dump("01-launch"); shot("01-launch")
check("app launches to Agent screen", find(xml, "What should I do") is not None)
check("Talk button present and visible on launch",
      visible(xml, find_exact(xml, "Talk")), describe(xml, "Talk"))
check("Command input present and visible on launch",
      visible(xml, find_exact(xml, "Command input")),
      describe(xml, "Command input"))
check("Stop button present and visible on launch",
      visible(xml, find_exact(xml, "Stop")), describe(xml, "Stop"))
check("Agent status line present and visible on launch",
      visible(xml, find_exact(xml, "Agent status"))
      and status_text(xml).startswith("Ready."),
      describe(xml, "Agent status") + f" status={status_text(xml)!r}")
check("Run command present and visible on launch",
      visible(xml, find_exact(xml, "Run command")),
      describe(xml, "Run command"))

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
# Hide the keyboard first: it can cover the fixed panel while the
# Stop node's bounds still report on-screen, so the tap would land
# on a key instead of Stop (run #10: screen stayed "Working…").
hide_keyboard(); time.sleep(0.5)

def tap_stop(tag):
    xml = dump(tag)
    stop = find_exact(xml, "Stop")
    if stop is not None and not visible(xml, stop):
        sh("input swipe 540 1800 540 700 300"); time.sleep(1)
        xml = dump(tag + "-scrolled"); stop = find_exact(xml, "Stop")
    print("  " + describe(xml, "Stop"))
    return bool(stop is not None and visible(xml, stop) and tap(stop))

check("Stop tappable", tap_stop("05-before-stop"))
time.sleep(1)
# Poll: Stop must immediately clear any in-progress status to an
# exact idle wording. Bare "ready"/"stopped" are NOT accepted (they
# can match unrelated text), and "Working…" IS a stuck state here.
READY_WORDS = ("stopped. ready", "nothing was running. ready")
STUCK_WORDS = ("stopping current task", "finishing current task",
               "thinking about", "working", "looking at the screen",
               "planning the steps", "acting:", "acting…")
xml = ""
texts = ""
ready_ok = False
for attempt in range(8):
    xml = dump("06-after-stop")
    texts = " | ".join(
        ((n.get("text") or "") + " " + (n.get("content-desc") or ""))
        for n in nodes(xml)).lower()
    # The result card can be below the fold (run #12); the fixed
    # panel's status node is the authoritative, always-visible
    # state. Require it visible + exact ready wording + not stuck.
    st = status_text(xml).lower()
    print(f"  agent status={status_text(xml)!r} "
          + describe(xml, "Agent status"))
    if visible(xml, find_exact(xml, "Agent status")) and \
            any(w in st for w in READY_WORDS) and \
            not any(w in st for w in STUCK_WORDS):
        ready_ok = True
        break
    if attempt < 7:
        # Tap may have been covered by the IME (run #20: status
        # stayed at the initial line, i.e. no tap ever landed).
        # Stop is idempotent, so re-tap with fresh bounds after
        # hiding the keyboard; exact idle wording still required.
        print("  Stop not reflected yet; hiding keyboard, re-tapping")
        hide_keyboard()
        tap_stop("06-after-stop-retap")
    time.sleep(1)
shot("06-after-stop")
check("Stop reports ready state", ready_ok,
      "requires fixed-panel Agent status "
      "'Stopped. Ready.'/'Nothing was running. Ready.' visible "
      f"and not stuck; status={status_text(xml)!r} "
      f"last texts={texts[:400]!r}")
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
