package com.abdul.localagent;

/** Pure action-pace + user-takeover logic (the maintainer 2026-12-20, Skydive
 *  minimum bar: adjustable action speed + instant yield when the user
 *  grabs the phone back).
 *
 *  Pace: Deliberate / Balanced (default, = the timings shipped before
 *  this setting existed, so upgrading changes nothing) / Fast. Pace
 *  only scales waits and gesture durations — it never changes safety
 *  gates, confirmation, deny-list, step budgets or verification. Fast
 *  trades settle time for speed and can miss slow-loading screens;
 *  Deliberate is for slow apps / watching every step.
 *
 *  Takeover: while a task runs, a user click / long-click / typing /
 *  repeated scrolling in another app — outside the suppression window
 *  after the agent's own action (our taps and typing generate the same
 *  accessibility events) — means "I'm driving now": the engine stops
 *  at the next checkpoint and says so. Only the event TYPE, package
 *  and timestamp are ever examined; event text/content is never read.
 *  Clicks inside Local Agent itself (Stop button, confirm dialogs,
 *  bubble) never count. A single scroll never counts (feeds and chats
 *  auto-scroll); two user scrolls in quick succession do. */
public final class PaceLogic {
    private PaceLogic() {}

    public static final String PREF_PACE = "action_speed";
    public static final String PREF_TAKEOVER = "takeover_enabled";

    public enum Mode { DELIBERATE, BALANCED, FAST }

    public static Mode modeFromPref(String v) {
        if (v == null) return Mode.BALANCED;
        switch (v.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "deliberate": return Mode.DELIBERATE;
            case "fast": return Mode.FAST;
            default: return Mode.BALANCED; // unknown/tampered -> safe
        }
    }

    public static String prefValue(Mode m) {
        return m == null ? "balanced" : m.name().toLowerCase(
                java.util.Locale.ROOT);
    }

    public static String label(Mode m) {
        if (m == null) m = Mode.BALANCED;
        switch (m) {
            case DELIBERATE: return "Deliberate";
            case FAST: return "Fast";
            default: return "Balanced";
        }
    }

    public static String description(Mode m) {
        if (m == null) m = Mode.BALANCED;
        switch (m) {
            case DELIBERATE:
                return "Longer waits between actions — easiest to "
                        + "follow, best for slow-loading apps.";
            case FAST:
                return "Shortest waits — quickest feel; may miss "
                        + "slow-loading screens and retry more.";
            default:
                return "Default waits between actions.";
        }
    }

    /** Settle wait after a screen-changing deterministic step. */
    public static long settleMs(Mode m) {
        if (m == null) m = Mode.BALANCED;
        switch (m) {
            case DELIBERATE: return 600;
            case FAST: return 150;
            default: return 350; // == LatencyLogic.SETTLE_MS (shipped)
        }
    }

    /** Tap gesture duration. */
    public static long tapMs(Mode m) {
        if (m == null) m = Mode.BALANCED;
        switch (m) {
            case DELIBERATE: return 90;
            case FAST: return 40;
            default: return 60; // shipped value
        }
    }

    /** Swipe gesture duration. */
    public static long swipeMs(Mode m) {
        if (m == null) m = Mode.BALANCED;
        switch (m) {
            case DELIBERATE: return 420;
            case FAST: return 180;
            default: return 280; // shipped value
        }
    }

    /** Wait after a seek tap/scroll before reading the new screen. */
    public static long seekWaitMs(Mode m) {
        if (m == null) m = Mode.BALANCED;
        switch (m) {
            case DELIBERATE: return 800;
            case FAST: return 300;
            default: return 500; // shipped value
        }
    }

    /** Wait after typing into an in-app search field during seek. */
    public static long seekTypeWaitMs(Mode m) {
        if (m == null) m = Mode.BALANCED;
        switch (m) {
            case DELIBERATE: return 1000;
            case FAST: return 450;
            default: return 700; // shipped value
        }
    }

    /** Wait between seek return-to-place Back / scroll-up actions. */
    public static long seekReturnMs(Mode m) {
        if (m == null) m = Mode.BALANCED;
        switch (m) {
            case DELIBERATE: return 650;
            case FAST: return 280;
            default: return 450; // shipped value
        }
    }

    /** Scale the model loop's wait-for-idle budget by pace, floored so
     *  Fast still lets a window finish drawing. */
    public static long scaledIdleMs(Mode m, long baseMs) {
        long base = Math.max(0, baseMs);
        if (m == null) m = Mode.BALANCED;
        switch (m) {
            case DELIBERATE: return base * 3 / 2;
            case FAST: return Math.max(300, base * 3 / 5);
            default: return base;
        }
    }

    // ---- user takeover ------------------------------------------------

    public enum Event { CLICK, LONG_CLICK, TEXT, SCROLL, OTHER }

    /** Grace after task start: the tap that launched the command
     *  (bubble / tile / voice button) must not read as takeover. */
    public static final long START_GRACE_MS = 600;
    /** Our own tap/click echoes back as a click event almost at once. */
    public static final long CLICK_SUPPRESS_MS = 900;
    /** Our set-text + autocomplete/app reactions echo longer. */
    public static final long TEXT_SUPPRESS_MS = 1500;
    /** Our swipe keeps generating scroll events while it settles. */
    public static final long SCROLL_SUPPRESS_MS = 2500;
    /** Two user scrolls inside this window = deliberate takeover. */
    public static final long SCROLL_WINDOW_MS = 3000;

    /** Decide whether an accessibility event means the user took over.
     *  msSinceAgentAction: Long.MAX_VALUE if the agent has not acted
     *  yet this task. recentUserScrolls: unsuppressed scroll events
     *  already seen inside SCROLL_WINDOW_MS before this one. */
    public static boolean isTakeover(Event ev, String pkg,
                                     boolean taskActive, boolean enabled,
                                     long msSinceAgentAction,
                                     long msSinceTaskStart,
                                     int recentUserScrolls) {
        if (!enabled || !taskActive || ev == null || ev == Event.OTHER)
            return false;
        if (pkg == null || pkg.isEmpty()) return false;
        if (Safety.isOwnPackage(pkg)) return false; // Stop/confirm/bubble
        if (msSinceTaskStart < START_GRACE_MS) return false;
        long since = Math.max(0, msSinceAgentAction); // clock skew safe
        switch (ev) {
            case CLICK:
            case LONG_CLICK:
                return since > CLICK_SUPPRESS_MS;
            case TEXT:
                return since > TEXT_SUPPRESS_MS;
            case SCROLL:
                return since > SCROLL_SUPPRESS_MS
                        && recentUserScrolls >= 1;
            default:
                return false;
        }
    }

    /** Short log-safe reason (event kind only, never content). */
    public static String reason(Event ev) {
        if (ev == null) return "user interaction";
        switch (ev) {
            case CLICK: return "user tapped the screen";
            case LONG_CLICK: return "user long-pressed the screen";
            case TEXT: return "user started typing";
            case SCROLL: return "user scrolled the screen";
            default: return "user interaction";
        }
    }

    public static String stoppedMessage(Event ev, boolean arabic) {
        if (arabic)
            return "أخذت التحكم، فتوقفت. كرر الأمر متى ما بغيت أكمل.";
        return "You took over (" + reason(ev) + "), so I stopped. "
                + "Repeat the command when you want me to continue.";
    }
}
