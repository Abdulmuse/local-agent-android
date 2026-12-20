#!/usr/bin/env python3
"""Emulator core smoke test: drives the real UI via UiAutomator dumps.

Covers: launch, Talk UI present, accessibility enable via adb,
one typed command + share-intent command delivery, Stop clearing state, model-state
honesty, calculator, notes (EN + Arabic via share intent, never
auto-run), risky two-step confirmation + cancel, Models/Logs tab
honesty + note-content privacy in Logs, open Settings via command
(two-step confirmed), annotation (show me where, no tap), scroll
in Settings, back, home.

Does NOT cover arm64 native inference or speech transcription;
the x86_64 emulator cannot load the arm64 .so files.
"""
import os, re, subprocess, sys, time, xml.etree.ElementTree as ET

PKG = "com.abdul.localagent"
OUT = sys.argv[1] if len(sys.argv) > 1 else "ci-artifacts"
os.makedirs(OUT, exist_ok=True)
failures = []

# Hard budgets (run #46 looped in shade recovery for 35 min until
# the job timeout). Every adb call checks both deadlines and caps
# its subprocess timeout at the remaining budget, so no section --
# and no recovery loop -- can hang the run. Exceeding a budget
# aborts immediately with the failures collected so far.
START = time.monotonic()
# Global stays below the workflow's 840s wrapper so artifacts upload.
# 540s was outgrown when sections were added (v0.33 volume-level):
# a healthy run hit the global cap mid-Settings. Per-section budgets
# still fail fast; this only raises the whole-run ceiling.
GLOBAL_BUDGET = float(os.environ.get("SMOKE_GLOBAL_TIMEOUT", "780"))
SECTION_BUDGET = float(os.environ.get("SMOKE_SECTION_TIMEOUT", "90"))
_section = ["launch", START + SECTION_BUDGET, SECTION_BUDGET]

class SmokeAbort(Exception):
    pass

class AdbTimeout(SmokeAbort):
    """One adb call timed out; callers may retry within budget."""
    pass

def _deadline_check(where):
    now = time.monotonic()
    if now - START > GLOBAL_BUDGET:
        raise SmokeAbort(f"global timeout {GLOBAL_BUDGET:.0f}s at {where}")
    if now > _section[1]:
        raise SmokeAbort(f"section '{_section[0]}' timeout "
                         f"{_section[2]:.0f}s at {where}")
    return min(START + GLOBAL_BUDGET, _section[1]) - now

def section(name, budget=None):
    _section[0] = name
    _section[2] = budget or SECTION_BUDGET
    _section[1] = time.monotonic() + _section[2]
    print(f"\n=== section {name} "
          f"(elapsed {time.monotonic()-START:.0f}s, "
          f"budget {budget or SECTION_BUDGET:.0f}s) ===")

def adb(*args, timeout=60):
    remaining = _deadline_check("adb " + " ".join(args[:2]))
    try:
        return subprocess.run(["adb", *args], capture_output=True,
                              text=True,
                              timeout=max(1, min(timeout, remaining)))
    except subprocess.TimeoutExpired:
        raise AdbTimeout(f"adb timed out: {args[:3]}")

def sh(cmd, timeout=60):
    return adb("shell", cmd, timeout=timeout).stdout

def dump(name):
    # UiAutomator intermittently hangs ("could not get idle state")
    # or returns a truncated/stale file, especially around Settings
    # transitions. One hang must not abort the whole run: retry with
    # backoff, a short per-attempt timeout, a fresh output file each
    # attempt, and XML validation -- all still inside the section /
    # global budgets (deadline checks run before every adb call, and
    # backoff never sleeps past the remaining budget).
    xml = ""
    last_err = "no attempt"
    for attempt in range(4):
        try:
            sh("rm -f /sdcard/window_dump.xml", timeout=10)
            out = sh("uiautomator dump /sdcard/window_dump.xml",
                     timeout=20)
            xml = sh("cat /sdcard/window_dump.xml", timeout=10)
            if xml and nodes(xml):
                break
            last_err = (f"empty/invalid dump "
                        f"(uiautomator: {out.strip()[:120]!r}, "
                        f"xml_bytes={len(xml)})")
        except AdbTimeout as e:
            last_err = str(e)
            xml = ""
        if attempt < 3:
            backoff = 1.0 * (2 ** attempt)  # 1s, 2s, 4s
            remaining = _deadline_check(f"dump {name} retry")
            print(f"[dump {name}] attempt {attempt + 1} failed: "
                  f"{last_err}; retrying in {backoff:.0f}s")
            time.sleep(min(backoff, max(0.0, remaining - 1)))
    else:
        raise SmokeAbort(f"uiautomator dump failed after 4 attempts "
                         f"at {name}: {last_err}")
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

def all_text(xml):
    """All hierarchy text/content-desc values joined."""
    return " | ".join(((n.get("text") or "") + " " +
                       (n.get("content-desc") or ""))
                      for n in nodes(xml))

_dims = None
def screen_dims():
    """Physical display size via wm size (cached); fallback Pixel 6."""
    global _dims
    if _dims:
        return _dims
    m = re.search(r"(\d+)x(\d+)", sh("wm size"))
    _dims = (int(m.group(1)), int(m.group(2))) if m else (1080, 2400)
    return _dims

def swipe_mid(down=True):
    """Short scroll gesture confined to the middle of the screen.

    Run #37: long swipes (1700->800 / 800->1700, and 1800->700 in
    type_command) opened the notification shade, after which every
    tap landed on the shade and the run cascaded. A swipe that
    starts near the top edge and travels down is exactly the
    shade-open gesture, so NEVER start above 35% of the height
    (down-scroll starts at 62%, up-scroll at 38%) and keep travel
    short (~24% of height). Callers loop if more scroll is needed.
    """
    w, h = screen_dims()
    x = w // 2
    y_lo, y_hi = int(h * 0.38), int(h * 0.62)
    y1, y2 = (y_hi, y_lo) if down else (y_lo, y_hi)
    sh(f"input swipe {x} {y1} {x} {y2} 250")
    time.sleep(0.9)

SHADE_MARKERS = ("no notifications", "clear all",
                 "notification shade", "quick settings")
def shade_open(xml=None):
    """Notification shade expanded? Probe statusbar state first,
    fall back to shade-only hierarchy markers from SystemUI."""
    info = sh("dumpsys statusbar")
    for pat in (r"mPanelExpanded=(true|false)",
                r"panelExpanded=(true|false)",
                r"mExpanded=(true|false)",
                r"expandedHeight=(\d+)"):
        m = re.search(pat, info)
        if m:
            v = m.group(1)
            return v == "true" or (v.isdigit() and int(v) > 0)
    if xml:
        for node in nodes(xml):
            if node.get("package") == "com.android.systemui":
                t = ((node.get("text") or "") + " " +
                     (node.get("content-desc") or "")).lower()
                b = bounds_of(node)
                # Shade content occupies most of the display; the
                # collapsed status bar is a thin strip at the top.
                if b and b[3] - b[1] > screen_dims()[1] // 2 and \
                        any(k in t for k in SHADE_MARKERS):
                    return True
    return False

def ensure_no_shade(tag):
    """Close the notification shade if open; return fresh dump.

    Checked before taps/scrolls so a shade opened by an earlier
    gesture cannot swallow the rest of the run (run #37 cascade).
    BACK collapses the shade; a short mid-screen up-swipe is the
    fallback. Never swipe from the top edge here."""
    xml = dump(tag)
    for attempt in range(2):  # max 2 recoveries, then fail fast
        if not shade_open(xml):
            return xml
        print(f"  notification shade open at {tag} "
              f"(attempt {attempt}); closing with BACK")
        press_back_safely("shade")  # BACK collapses shade
        xml = dump(f"{tag}-shade{attempt}")
        if shade_open(xml):
            swipe_mid(down=True)  # content-up closes shade too
            xml = dump(f"{tag}-shade{attempt}b")
    if shade_open(xml):
        # Run #46: warning-and-continue looped shade recovery in
        # every later helper until the 35-min job timeout. A shade
        # that survives 2 recoveries is a hard failure: abort now
        # with evidence instead of cascading.
        raise SmokeAbort(f"notification shade stuck open at {tag} "
                         "after 2 recovery attempts")
    return xml

def tap(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if not m:
        return False
    if shade_open():
        print("  shade open before tap; closing first")
        press_back_safely("shade-before-tap")
        if shade_open():
            return False  # bounds are stale under the shade
    x1, y1, x2, y2 = map(int, m.groups())
    sh(f"input tap {(x1+x2)//2} {(y1+y2)//2}")
    time.sleep(1.2)
    return True

def _crash_in_logcat():
    log = sh("logcat -d -t 300")
    return "FATAL EXCEPTION" in log and PKG in log

def ensure_app_foreground(tag):
    """Relaunch recovery (run #47: app ended up on the launcher
    during list-notes, cascading). If our app is not foreground,
    check logcat first so a real crash is recorded as a failure,
    never masked by the relaunch; then relaunch and continue so
    later sections still run. Returns True if app is foreground
    (originally or after recovery)."""
    fg = foreground_pkg()
    if fg == PKG:
        return True
    print(f"  app not foreground at {tag}: foreground={fg!r}; recovering")
    if _crash_in_logcat():
        check(f"no app crash before relaunch at {tag}", False,
              "FATAL EXCEPTION for " + PKG + " in logcat")
    sh(f"am start -n {PKG}/.MainActivity")
    for _ in range(10):
        time.sleep(1)
        if foreground_pkg() == PKG:
            print(f"  relaunched at {tag}")
            return True
    print(f"  relaunch failed at {tag}: foreground={foreground_pkg()!r}")
    return False

def press_back_safely(reason):
    """One BACK, with before/after foreground verification.
    BACK is only safe when something (IME/shade) will consume it;
    if it instead exits our activity to the launcher, relaunch
    immediately and report False so callers know state changed."""
    before = foreground_pkg()
    sh("input keyevent 4")
    time.sleep(0.8)
    after = foreground_pkg()
    if before == PKG and after != PKG:
        print(f"  BACK ({reason}) exited app to {after!r}; relaunching")
        ensure_app_foreground("back-exit-" + reason)
        return False
    return True

def hide_keyboard():
    """Hide IME without risking exiting the activity (run #47).

    ESC (111) does not hide Gboard (run #20), so BACK is needed --
    but BACK exits the activity if the IME does not consume it.
    Race: while the IME is already hiding (focus cleared by a
    result render / Run tap), mInputShown can still read true
    while mShowRequested is false; a BACK then lands on the
    activity -> launcher during list-notes. Safer rules:
    - BACK only when mInputShown AND mShowRequested are both
      true (IME fully shown and still wanted), and our app is
      the foreground package the IME is serving.
    - At most ONE BACK per call; then poll for the IME to go
      away instead of pressing BACK again into the activity.
    - Verify foreground afterwards; relaunch if BACK exited us.
    If the IME is mid-hide, just wait for it -- no BACK at all."""
    for _ in range(6):  # wait out a mid-hide IME, never BACK it
        info = sh("dumpsys input_method | grep -E "
                  "'mInputShown|mShowRequested|mServedView'")
        shown = "mInputShown=true" in info
        if not shown:
            return True
        if "mShowRequested=true" in info or "mShowRequested" not in info:
            # Field absent on some images: fall back to shown-only,
            # still single-BACK + foreground verify below.
            break
        time.sleep(0.5)
    else:
        return "mInputShown=true" not in sh(
            "dumpsys input_method | grep mInputShown")
    if foreground_pkg() != PKG:
        # IME belongs to another app (e.g. Settings); a BACK here
        # could navigate that app. Leave its keyboard alone.
        print("  hide_keyboard: IME shown but app not foreground; "
              "not pressing BACK")
        return False
    if not press_back_safely("hide-keyboard"):
        return False
    for _ in range(6):  # poll only; a 2nd BACK could exit the app
        if "mInputShown=true" not in sh(
                "dumpsys input_method | grep mInputShown"):
            return True
        time.sleep(0.5)
    print("  hide_keyboard: IME still shown after one BACK; "
          "leaving it (no further BACK)")
    return False

def check(name, cond, detail=""):
    print(("PASS " if cond else "FAIL ") + name + (f" — {detail}" if detail else ""))
    if not cond:
        failures.append(name)

def type_command(text):
    ensure_app_foreground("before-type-" + text[:20])
    xml = ensure_no_shade("before-type")
    field = find_exact(xml, "Command input")
    if field is not None and not visible(xml,field):
        swipe_mid(down=True)
        xml=dump("before-type-scrolled"); field=find_exact(xml,"Command input")
    print("  " + describe(xml, "Command input"))
    if field is None or not tap(field):
        return False
    time.sleep(0.8)
    # Run #51: keyevent 123 (MOVE_END) + a 120x DEL loop timed out
    # (each `input` spawn is slow) and left a suffix of the old
    # draft after the cursor, so typed text gained a trailing
    # stray char ("...youg") and identity/calculator/note failed.
    # Clear fast and cursor-independently: Ctrl+A select-all
    # (113=CTRL_LEFT, 29=A) + one DEL. Escape for the device
    # shell: single-quote the arg, % -> %% (literal), space -> %s
    # (adb input text encoding); apostrophes close/reopen quote.
    def adb_text(t):
        enc = t.replace("%", "%%").replace(" ", "%s")
        return "'" + enc.replace("'", "'\\''") + "'"
    typed_ok = False
    for attempt in range(3):
        sh("input keycombination 113 29")
        time.sleep(0.3)
        sh("input keyevent 67")
        time.sleep(0.3)
        sh("input text " + adb_text(text))
        time.sleep(0.5)
        xml = dump("typed")
        node = find_exact(xml, "Command input")
        actual = (node.get("text") or "") if node is not None else ""
        print(f"  typed attempt {attempt}: field={actual!r} want={text!r}")
        if actual.strip().lower() == text.strip().lower():
            typed_ok = True
            break
    if not typed_ok:
        print(f"  typed text mismatch for {text!r}")
        return False
    # NO hide_keyboard()/BACK here (run #47 launcher): the fixed
    # panel rides above the IME (adjustResize) so Run is tappable
    # with the keyboard up, and the app hides the IME itself on
    # Run. A BACK to dismiss the IME races the async result
    # render and exits the activity to the launcher.
    run = find_exact(xml, "Run command")
    if run is not None and not visible(xml,run):
        swipe_mid(down=True)
        xml=dump("typed-scrolled"); run=find_exact(xml,"Run command")
    print("  " + describe(xml, "Run command"))
    return bool(run is not None and visible(xml,run) and tap(run))



def field_text(xml):
    node = find_exact(xml, "Command input")
    return (node.get("text") or "") if node is not None else ""

def share_draft(text, tag="share"):
    """Deliver a command via ACTION_SEND draft-fill (v0.32).

    Typed delivery kept failing identity/calculator/note in CI
    (runs #51+): adb `input text` + IME autocorrect/suggestion
    merging corrupts the draft, and taps can land on the keyboard
    covering the fixed panel. The app's share handler fills the
    draft exactly and never auto-runs (untrusted input), so this
    is the reliable command path: verify the field holds the
    EXACT text and status says Shared text ready, then the caller
    taps Run. Exact field/status are logged every attempt."""
    ensure_app_foreground("before-share-" + text[:20])
    ensure_no_shade("before-share")
    hide_keyboard(); time.sleep(0.4)
    quoted = "'" + text.replace("'", "'\\''") + "'"
    for attempt in range(2):
        out = sh("am start -a android.intent.action.SEND "
                 "-t text/plain --es android.intent.extra.TEXT "
                 + quoted + f" -n {PKG}/.MainActivity")
        print(f"  share attempt {attempt} for {text!r}: "
              f"{out.strip()[:200]!r}")
        for i in range(8):
            xml = dump(f"{tag}-draft")
            actual = field_text(xml)
            print(f"  share poll {i}: field={actual!r} "
                  f"status={status_text(xml)!r}")
            if actual == text and \
                    "Shared text ready" in status_text(xml):
                return True
            time.sleep(1)
        print(f"  share draft mismatch for {text!r}; retrying")
        return_agent(tag + "-retry")
        hide_keyboard(); time.sleep(0.4)
    return False

def send_command(text):
    """Share-intent draft fill + Run tap. No IME involved."""
    if not share_draft(text, "send"):
        return False
    xml = dump("send-before-run")
    run = find_exact(xml, "Run command")
    print("  " + describe(xml, "Run command")
          + f" field={field_text(xml)!r}")
    return bool(run is not None and visible(xml, run) and tap(run))

# --- v0.25 one-screen helpers: Diagnosis card is tall, so More /
# Share / status card can be below the fold (run #34: 22 failures
# from checking/tapping them without scrolling or expanding).
# Scroll the content (not the fixed panel) until a node is truly
# visible/tappable, then tap it. Checks stay strict: visible()
# centre-on-screen is still required before any tap.
def scroll_content(down=True):
    hide_keyboard()
    if shade_open():
        ensure_no_shade("scroll-shade")
    swipe_mid(down=down)
    if shade_open():
        # Gesture still opened it (shouldn't with mid-screen
        # bounds): recover immediately so it cannot cascade.
        ensure_no_shade("scroll-opened-shade")

def scroll_to_top(tag):
    # Shorter gestures need more reps; stop early at the top
    # (Talk + status visible) instead of swiping blindly, which
    # is what kept pulling the shade down in run #37.
    xml = ensure_no_shade(tag)
    for _ in range(6):
        # Talk/status are in the FIXED panel (always visible);
        # the scrollable header is the real at-top signal.
        if visible(xml, find(xml, "What should I do")):
            break
        scroll_content(down=False)
        xml = ensure_no_shade(tag + "-up")
    return xml

def swipe_gentle(down=True):
    """Slow, short drag: a fast swipe flings the ScrollView far
    past the target and the search oscillates above/below it
    (run #38 Share diagnostics). 600ms drag, ~16% travel."""
    w, h = screen_dims()
    x = w // 2
    y_lo, y_hi = int(h * 0.42), int(h * 0.58)
    y1, y2 = (y_hi, y_lo) if down else (y_lo, y_hi)
    sh(f"input swipe {x} {y1} {x} {y2} 600")
    time.sleep(0.9)

def scroll_until_visible(name, tag, tries=20):
    # More/Share sit below the tall Diagnosis card; short
    # mid-screen gestures (run #37 shade fix) travel less, so
    # allow more reps. Shade check each rep: a recovered shade
    # must not burn the search or hide the target.
    xml = ensure_no_shade(tag)
    for i in range(tries):
        node = find_exact(xml, name)
        if visible(xml, node):
            return xml
        # Direction from the node's own bounds when present:
        # below the display -> scroll down, above -> scroll up.
        # Absent from hierarchy -> search down first, then up.
        b = bounds_of(node)
        _, h = screen_size(xml)
        hide_keyboard()
        if shade_open():
            ensure_no_shade(tag + "-shade")
        if b and h and (b[1] + b[3]) // 2 < 0:
            swipe_gentle(down=False)
        elif b and h and (b[1] + b[3]) // 2 > h:
            swipe_gentle(down=True)
        else:
            swipe_gentle(down=(i < tries // 2))
        xml = ensure_no_shade(f"{tag}-scroll{i}")
    if not visible(xml, find_exact(xml, name)):
        print("  " + describe(xml, name))
    return xml

def tap_visible(name, tag):
    hide_keyboard(); time.sleep(0.4)
    ensure_no_shade(tag + "-preshade")
    xml = scroll_until_visible(name, tag)
    xml = ensure_no_shade(tag + "-pretap")
    if not visible(xml, find_exact(xml, name)):
        xml = scroll_until_visible(name, tag + "-retry")
    node = find_exact(xml, name)
    print("  " + describe(xml, name))
    return bool(node is not None and visible(xml, node) and tap(node))

more_open = False
def expand_more(tag):
    """Tap More to reveal status/examples/install cards."""
    global more_open
    if more_open:
        return True
    ok = tap_visible("More", tag)
    if ok:
        more_open = True
        time.sleep(1)
    return ok

def collapse_more(tag):
    """Tap Less back to the one-screen layout (result card near top)."""
    global more_open
    if not more_open:
        return True
    ok = tap_visible("Less", tag)
    if ok:
        more_open = False
        time.sleep(1)
        scroll_to_top(tag + "-top")
    return ok

# --- helpers used by main execution below: ALL defs must precede
# section("launch"). foreground_pkg was defined at old line 733
# but called earlier via ensure_app_foreground/hide_keyboard/
# press_back_safely, raising NameError at runtime. ---
def tap_stop(tag):
    xml = dump(tag)
    stop = find_exact(xml, "Stop")
    if stop is not None and not visible(xml, stop):
        swipe_mid(down=True)
        xml = dump(tag + "-scrolled"); stop = find_exact(xml, "Stop")
    print("  " + describe(xml, "Stop"))
    return bool(stop is not None and visible(xml, stop) and tap(stop))


# --- expanded core acceptance (run 23 green baseline) ---
def wait_text(needle, tag, tries=12):
    xml = ""
    for _ in range(tries):
        xml = dump(tag)
        if needle.lower() in all_text(xml).lower():
            return xml
        time.sleep(1)
    return xml


def scroll_until_text(needle, tag, tries=6):
    """Result card sits below Diagnosis+More in one-screen UI, so
    poll while scrolling down until the text enters hierarchy."""
    xml = wait_text(needle, tag, tries=4)
    for i in range(tries):
        if needle.lower() in all_text(xml).lower():
            return xml
        scroll_content(down=True)
        xml = dump(f"{tag}-scroll{i}")
    return xml


def scroll_until_all(needles, tag, tries=8):
    """Wait for EVERY needle without scrolling away from it.

    Run #43 (only list-notes EN+AR failed): type_command returns
    as soon as Run is tapped, so the first dump can precede the
    async result. The old loop then scrolled DOWN; when the
    result card (rendered first, at the top) arrived it was
    above the fold / out of the hierarchy, and further down
    scrolls could never recover it. Fix: poll IN PLACE first
    (async result + app now scrolls terminal results to top),
    then alternate a safe scroll_to_top recovery with one
    gentle down-scroll, checking after every step. Never drag
    down from the top edge (run #42 shade cascade)."""
    xml = ensure_no_shade(tag)
    for i in range(10):  # in-place poll: result is async
        if all(n in all_text(xml) for n in needles):
            return xml
        if foreground_pkg() != PKG:
            # Run #47: launcher during list-notes. Recover so the
            # section (and later ones) can proceed; the needles
            # check below still decides pass/fail honestly.
            ensure_app_foreground(tag + "-poll")
            xml = dump(f"{tag}-recovered{i}")
            continue
        time.sleep(1)
        xml = dump(f"{tag}-poll{i}")
    for i in range(tries):
        if all(n in all_text(xml) for n in needles):
            return xml
        xml = scroll_to_top(f"{tag}-top{i}")
        if all(n in all_text(xml) for n in needles):
            return xml
        # No hide_keyboard()/BACK: app hid IME on Run; a BACK here
        # is exactly what exited to the launcher after list-notes.
        swipe_gentle(down=True)  # finger up only
        xml = ensure_no_shade(f"{tag}-scroll{i}")
    print(f"  scroll_until_all {tag} missing="
          f"{[n for n in needles if n not in all_text(xml)]!r} "
          f"status={status_text(xml)!r}")
    return xml


def foreground_pkg():
    out = sh("dumpsys activity activities | grep -E "
             "'topResumedActivity|mResumedActivity' | head -n 3")
    m = re.search(r"([a-z][\w.]+)/[\w.$]+", out)
    return m.group(1) if m else ""


def wait_pkg(pkg, tries=12):
    got = ""
    for _ in range(tries):
        got = foreground_pkg()
        if got == pkg:
            return got
        time.sleep(1)
    return got


def tap_exact(name, tag):
    return tap_visible(name, tag)


def confirm_two_step(tag):
    """Risky gate: step 1 -> step 2 (2s deliberate delay) -> execute."""
    xml = wait_text("Risky action", tag + "-step1")
    if "step 1 of 2" not in all_text(xml):
        print(f"  no step-1 dialog; texts={all_text(xml)[:300]!r}")
        return False
    if not tap_exact("I understand — continue", tag + "-step1-tap"):
        return False
    xml = wait_text("Final confirmation", tag + "-step2")
    if "step 2 of 2" not in all_text(xml):
        return False
    time.sleep(2.6)  # CONFIRM enables after the 2s delay
    return tap_exact("CONFIRM — execute", tag + "-step2-tap")


def return_agent(tag):
    """Section isolation: every section starts from a known state
    — shade closed, keyboard hidden, Agent foreground, scrolled
    to top, More-state re-detected from the hierarchy (the flag
    alone goes stale across activity recreation / Settings trips).
    One section's failure must not cascade into the next."""
    global more_open
    ensure_no_shade(tag + "-preshade")
    hide_keyboard()
    sh(f"am start -n {PKG}/.MainActivity")
    time.sleep(2)
    xml = wait_text("Talk", tag)
    xml = ensure_no_shade(tag + "-shade")
    if find_exact(xml, "Talk") is None:
        sh(f"am start -n {PKG}/.MainActivity"); time.sleep(2)
        xml = ensure_no_shade(tag + "-shade2")
    scroll_to_top(tag + "-top")
    xml = ensure_no_shade(tag + "-agent")
    more_open = find_exact(xml, "Less") is not None
    print(f"  return_agent {tag}: Talk visible="
          f"{visible(xml, find_exact(xml, 'Talk'))} "
          f"more_open={more_open} shade={shade_open(xml)}")
    return xml


_orig_excepthook = sys.excepthook
def _abort_report(exc_type, exc, tb):
    if issubclass(exc_type, SmokeAbort):
        print(f"\nSMOKE ABORT after {time.monotonic()-START:.0f}s "
              f"in section {_section[0]!r}: {exc}")
        print(f"failures so far: {failures}")
        sys.exit(1)
    _orig_excepthook(exc_type, exc, tb)
sys.excepthook = _abort_report
section("launch")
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
check("Run command present and visible on launch",
      visible(xml, find_exact(xml, "Run command")),
      describe(xml, "Run command"))
# Fresh install is NOT ready: no accessibility yet, no voice model,
# no executor. Status must say so, and no OFFLINE/Ready claim may
# appear anywhere on the launch screen (run #34 fake OFFLINE READY).
check("Agent status honest on fresh install (not fake Ready)",
      visible(xml, find_exact(xml, "Agent status"))
      and status_text(xml).startswith("Setup needed"),
      describe(xml, "Agent status") + f" status={status_text(xml)!r}")
check("no OFFLINE READY claim on launch",
      "OFFLINE" not in all_text(xml)
      and "Ready \u00b7 offline" not in all_text(xml)
      and "Ready offline" not in all_text(xml),
      f"texts={all_text(xml)[:300]!r}")
# Diagnosis card: scroll it into view, verify every row is honest.
xml = scroll_until_visible("Diagnosis", "01b-diagnosis")
check("Diagnosis card visible",
      visible(xml, find_exact(xml, "Diagnosis")),
      describe(xml, "Diagnosis"))
diag = all_text(xml)
for _i in range(8):
    if ("Accessibility: OFF" in diag
            and "Voice model: not installed" in diag
            and "Executor model: not installed" in diag):
        break
    swipe_gentle(down=True)
    xml = ensure_no_shade(f"01b-diagnosis-rows{_i}")
    diag = all_text(xml)
check("diagnosis honest: a11y off, voice+executor not installed",
      "Accessibility: OFF" in diag
      and "Voice model: not installed" in diag
      and "Executor model: not installed" in diag,
      f"texts={diag[:600]!r}")
xml = scroll_until_visible("Share diagnostics", "01c-share")
check("Share diagnostics visible",
      visible(xml, find_exact(xml, "Share diagnostics")),
      describe(xml, "Share diagnostics"))
xml = scroll_until_visible("More", "01d-more")
check("More button visible",
      visible(xml, find_exact(xml, "More")), describe(xml, "More"))
# Tap More to reveal the status/install cards, verify, then Less.
check("More expands one-screen UI", expand_more("01e-expand"))
xml = scroll_until_visible("No executor model installed", "01f-more-open")
check("More reveals no-executor status card",
      visible(xml, find_exact(xml, "No executor model installed")),
      describe(xml, "No executor model installed"))
check("no fake ready executor on fresh install",
      "ACTIVE" not in all_text(xml)
      and "Ready offline" not in all_text(xml)
      and "Installed \u00b7 runs offline" not in all_text(xml),
      f"texts={all_text(xml)[:400]!r}")
check("Less collapses back to one screen", collapse_more("01g-collapse"))
xml = dump("01h-one-screen")
check("one-screen restored: Talk visible after Less",
      visible(xml, find_exact(xml, "Talk")), describe(xml, "Talk"))

section("accessibility")
# --- enable accessibility service via adb ---
sh(f"settings put secure enabled_accessibility_services "
   f"{PKG}/{PKG}.AgentAccessibilityService")
sh("settings put secure accessibility_enabled 1")
time.sleep(2)
sh(f"am start -n {PKG}/.MainActivity")
time.sleep(2)
xml = dump("02-accessibility"); shot("02-accessibility")
xml = scroll_until_visible("Diagnosis", "02b-diagnosis")
check("accessibility service enables via adb",
      "Accessibility: ON" in all_text(xml),
      f"texts={all_text(xml)[:400]!r}")
check("More expands after accessibility on", expand_more("02c-expand"))
xml = scroll_until_visible("Accessibility ON", "02d-a11y-chip")
check("More reveals Accessibility ON chip",
      visible(xml, find_exact(xml, "Accessibility ON")),
      describe(xml, "Accessibility ON"))
check("Less collapses after accessibility check",
      collapse_more("02e-collapse"))

section("scroll-command")
# --- typed deterministic command: scroll down (own screen) ---
check("typed 'scroll down' runs", type_command("scroll down"))
time.sleep(2)
xml = dump("03-scroll"); shot("03-scroll")
check("scroll command not stuck behind phantom task",
      find(xml, "Stopping current task") is None)

# --- identity question answered instantly, honestly ---
check("command 'what model are you' runs", send_command("what model are you"))
time.sleep(2)
xml = dump("04-identity"); shot("04-identity")
check("identity answer is honest about missing model",
      "No executor model installed yet" in all_text(xml),
      f"texts={all_text(xml)[:400]!r}")

section("stop")
# --- Stop clears state, next command still runs ---
# Hide the keyboard first: it can cover the fixed panel while the
# Stop node's bounds still report on-screen, so the tap would land
# on a key instead of Stop (run #10: screen stayed "Working…").
hide_keyboard(); time.sleep(0.5)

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
stop_texts = ""
ready_ok = False
for attempt in range(8):
    xml = dump("06-after-stop")
    stop_texts = " | ".join(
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
      f"last texts={stop_texts[:400]!r}")
check("command after Stop runs", send_command("scroll down"))
time.sleep(2)
xml = dump("07-after-stop-command")
check("no phantom-task queue after Stop",
      find(xml, "Stopping current task") is None)


section("calculator")
return_agent("08-before-calculator")
# Calculator: deterministic local tool, exact answer.
check("calculator command runs",
      send_command("calculate 6 times 7 plus 1"))
xml = scroll_until_text("43", "08-calculator"); shot("08-calculator")
check("calculator answer is 43",
      "43" in all_text(xml), f"status={status_text(xml)!r}")

section("volume-level")
return_agent("08b-before-volume")
# v0.33: "set volume to 50 percent" must set the level (it used to
# just raise once) and report the measured percentage.
check("volume level command runs",
      send_command("set volume to 50 percent"))
xml = scroll_until_text("Volume set to 50%", "08b-volume"); shot("08b-volume")
check("volume level reported as 50%",
      "Volume set to 50%" in all_text(xml),
      f"status={status_text(xml)!r}")
# Bare level (no percent word) must also set, not just raise once.
check("bare volume level command runs",
      send_command("set volume to 30"))
xml = scroll_until_text("Volume set to 30%", "08c-volume-bare")
shot("08c-volume-bare")
check("bare volume level reported as 30%",
      "Volume set to 30%" in all_text(xml),
      f"status={status_text(xml)!r}")

section("notes")
return_agent("09-before-notes")
# Notes EN, then Arabic via share intent (adb cannot type Arabic;
# ACTION_SEND fills the draft and must NOT auto-run).
check("note command runs", send_command("note that ci acceptance note"))
xml = scroll_until_text("Note saved", "09-note-en")
check("english note saved", "Note saved" in all_text(xml),
      f"status={status_text(xml)!r}")
share_draft("سجل ملاحظة اختبار عربي", "10-arabic")
hide_keyboard(); time.sleep(0.5)
xml = dump("10-arabic-shared"); shot("10-arabic-shared")
check("arabic shared text fills draft, not auto-run",
      "اختبار عربي" in all_text(xml)
      and "Shared text ready" in all_text(xml)
      and "Shared text ready" in status_text(xml)
      and "Note saved" not in status_text(xml),
      f"status={status_text(xml)!r}")
check("arabic command runs on Run tap",
      tap_exact("Run command", "10-arabic-run"))
xml = scroll_until_text("Note saved", "11-note-ar")
check("arabic note saved", "Note saved" in all_text(xml),
      f"status={status_text(xml)!r}")

return_agent("12-before-list")
check("list notes runs", send_command("list notes"))
xml = scroll_until_all(["Your notes", "ci acceptance note",
                        "اختبار عربي"], "12-list-notes")
shot("12-list-notes")
check("app stays foreground after list notes (no launcher exit)",
      foreground_pkg() == PKG, f"foreground={foreground_pkg()!r}")
check("list notes shows EN + AR notes",
      "ci acceptance note" in all_text(xml)
      and "اختبار عربي" in all_text(xml),
      f"en_count={all_text(xml).count('ci acceptance note')} "
      f"ar_count={all_text(xml).count('اختبار عربي')} "
      f"status={status_text(xml)!r}")

section("risky-confirm")
return_agent("13-before-risky")
# Risky: delete note 1 needs two-step; cancel at step 1, note survives.
check("risky delete command runs", send_command("delete note 1"))
xml = wait_text("Risky action", "13-risky-dialog")
shot("13-risky-dialog")
check("risky confirmation appears (step 1 of 2)",
      "step 1 of 2" in all_text(xml)
      and "Cancel — do nothing" in all_text(xml))
check("risky cancel tappable",
      tap_exact("Cancel — do nothing", "13-risky-cancel"))
xml = scroll_until_text("Cancelled", "14-risky-cancelled")
check("cancel executes nothing",
      "Cancelled — nothing was executed" in all_text(xml),
      f"status={status_text(xml)!r}")
check("list notes after cancel runs", send_command("list notes"))
xml = scroll_until_all(["Your notes", "ci acceptance note",
                        "اختبار عربي"], "15-notes-survive")
check("note survives cancelled delete",
      "اختبار عربي" in all_text(xml)
      and "ci acceptance note" in all_text(xml),
      f"en_count={all_text(xml).count('ci acceptance note')} "
      f"ar_count={all_text(xml).count('اختبار عربي')}")

section("models-logs-tabs")
return_agent("16-before-models")
# Models tab honesty on fresh install.
check("Models tab tappable", tap_exact("Models tab", "16-models-tab"))
xml = scroll_until_visible("Model presets \u2014 one tap", "16-models")
shot("16-models")
xml = scroll_until_visible("Current: none installed yet", "16b-models")
mt = all_text(xml)
check("Models tab honest: none installed, no ACTIVE, install offered",
      "none installed yet" in mt and "ACTIVE" not in mt
      and "Ready offline" not in mt and "Install" in mt,
      f"texts={mt[:400]!r}")

# Logs tab: sessions recorded, note CONTENT never in logs.
check("Logs tab tappable", tap_exact("Logs tab", "17-logs-tab"))
xml = scroll_until_visible("Activity logs", "17-logs"); shot("17-logs")
xml = scroll_until_visible("Encrypted on this phone", "17b-logs")
lt = all_text(xml)
check("Logs tab opens with encrypted sessions",
      "Encrypted on this phone" in lt
      and "No sessions yet" not in lt)
check("note content absent from Logs (EN + AR)",
      "ci acceptance note" not in lt and "اختبار عربي" not in lt)
check("Agent tab tappable", tap_exact("Agent tab", "18-agent-tab"))
xml = wait_text("Talk", "18-agent")

section("settings-annotate", budget=150)
return_agent("19-before-settings")
# Open Settings via command + annotation: gated two-step, circles
# Network, does NOT tap it (still in Settings afterwards).
check("open Settings + annotate command runs",
      send_command("open Settings then show me where Network is"))
check("open Settings two-step confirmed",
      confirm_two_step("19-settings-confirm"))
got = wait_pkg("com.android.settings")
xml = dump("20-settings-annotation"); shot("20-settings-annotation")
settings_texts_before = set(all_text(xml).split(" | "))
check("Settings opened via command",
      got == "com.android.settings", f"foreground={got!r}")
# Do NOT assert on the Settings app's own labels ("Network" etc.):
# that wording is AOSP's, varies by image, and is not our app.
# Foreground + the circled-result check below are the contract.
check("annotation stays in Settings (target not tapped)",
      foreground_pkg() == "com.android.settings")
xml = return_agent("21-after-annotation")
# Result card is below Diagnosis/More; poll while gentle-scrolling
# until the annotation wording itself is in the hierarchy.
xml = dump("21b-annotation-result")
for i in range(10):
    if "Circled" in all_text(xml) or "is at the" in all_text(xml):
        break
    time.sleep(1)
    hide_keyboard(); swipe_gentle(down=True)
    xml = dump(f"21b-annotation-result-{i}")
shot("21b-annotation-result")
check("annotation result reported (circled, not tapped)",
      "Circled" in all_text(xml) or "is at the" in all_text(xml),
      f"status={status_text(xml)!r} texts={all_text(xml)[:400]!r}")

section("settings-scroll-back-home", budget=180)
return_agent("22-before-settings-scroll")
# Scroll inside Settings via command.
check("open Settings + scroll command runs",
      send_command("open Settings then scroll down"))
check("scroll two-step confirmed", confirm_two_step("22-scroll-confirm"))
got = wait_pkg("com.android.settings")
time.sleep(2)
xml = dump("23-settings-scrolled"); shot("23-settings-scrolled")
settings_texts_after = set(all_text(xml).split(" | "))
check("scroll command lands in Settings",
      got == "com.android.settings",
      f"foreground={got!r} items={len(settings_texts_after)}")

# Back via command returns to Local Agent.
xml = return_agent("24-before-back")
check("open Settings + back command runs",
      send_command("open Settings then go back"))
check("back two-step confirmed", confirm_two_step("25-back-confirm"))
got = wait_pkg(PKG)
xml = dump("26-after-back"); shot("26-after-back")
check("back command returns to Local Agent", got == PKG,
      f"foreground={got!r}")

section("settings-home", budget=180)
# Home via command leaves both apps (launcher foreground).
xml = return_agent("27-before-home")
check("open Settings + home command runs",
      send_command("open Settings then go home"))
check("home two-step confirmed", confirm_two_step("28-home-confirm"))
time.sleep(2)
got = foreground_pkg()
xml = dump("29-after-home"); shot("29-after-home")
check("home command goes to launcher",
      got not in (PKG, "com.android.settings", ""),
      f"foreground={got!r}")
sh(f"am start -n {PKG}/.MainActivity")
xml = wait_text("Talk", "30-final-agent")
check("agent relaunchable after home",
      visible(xml, find_exact(xml, "Talk")))

section("crash-check")
# --- crash check ---
log = sh("logcat -d -t 400")
with open(os.path.join(OUT, "logcat.txt"), "w") as f:
    f.write(log)
check("no fatal crash in logcat",
      "FATAL EXCEPTION" not in log or PKG not in log)

print(f"\n{len(failures)} failure(s): {failures}" if failures else "\nAll smoke checks passed")
sys.exit(1 if failures else 0)
