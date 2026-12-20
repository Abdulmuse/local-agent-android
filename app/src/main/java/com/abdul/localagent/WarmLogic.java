package com.abdul.localagent;

/** Pure model keep-warm policy (the maintainer 2026-12-20: instant response,
 *  minimal battery/performance impact, fully customizable).
 *
 *  Why this exists: the executor used to be constructed fresh for
 *  every command, so the multi-GB vision model reloaded from storage
 *  on EVERY model task — and the previous copy stayed resident for
 *  its 90s idle window, so two copies could sit in RAM at once. That
 *  alone breaks the sub-second voice-to-action bar. Now one shared
 *  engine is kept warm between commands per this policy:
 *
 *   OFF    unload as soon as a task finishes (least RAM, slowest
 *          next model command — reload every time).
 *   SMART  default: keep 5 minutes; 90s when battery is low and not
 *          charging, the phone is warm, or RAM is tight. Preload in
 *          the background while the user is speaking, so the load
 *          overlaps recording + transcription instead of adding to it.
 *   ALWAYS keep 30 minutes (never forever: a resident 4B model
 *          blocks RAM reclaim and can get the app killed by HyperOS;
 *          30 min covers a working session). Still unloads early on
 *          severe thermal / low-memory pressure.
 *
 *  A resident-but-idle model uses ~no CPU; the cost is RAM. Loading
 *  is the expensive part (storage + CPU), which is exactly what
 *  keep-warm avoids repeating. Keep-warm never changes safety gates,
 *  confirmation, deny-list or what the model may do. */
public final class WarmLogic {
    private WarmLogic() {}

    public static final String PREF = "keep_warm";

    public enum Mode { OFF, SMART, ALWAYS }

    public static final long SMART_IDLE_MS = 5 * 60_000L;
    public static final long ALWAYS_IDLE_MS = 30 * 60_000L;
    public static final long PRESSURE_IDLE_MS = 90_000L;
    /** Battery % at/below which SMART stops holding the model long. */
    public static final int LOW_BATTERY_PCT = 20;
    /** Thermal status (PowerManager scale): 0 none … 3 severe. */
    public static final int THERMAL_MODERATE = 2;
    public static final int THERMAL_SEVERE = 3;

    public static Mode modeFromPref(String v) {
        if (v == null) return Mode.SMART;
        switch (v.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "off": return Mode.OFF;
            case "always": return Mode.ALWAYS;
            default: return Mode.SMART; // unknown/tampered -> default
        }
    }

    public static String prefValue(Mode m) {
        return m == null ? "smart"
                : m.name().toLowerCase(java.util.Locale.ROOT);
    }

    public static String label(Mode m) {
        if (m == null) m = Mode.SMART;
        switch (m) {
            case OFF: return "Off";
            case ALWAYS: return "Always";
            default: return "Smart";
        }
    }

    public static String description(Mode m) {
        if (m == null) m = Mode.SMART;
        switch (m) {
            case OFF:
                return "Unload the model after every task — least "
                        + "RAM, but the next model command waits for "
                        + "a full reload.";
            case ALWAYS:
                return "Keep the model loaded 30 minutes — fastest "
                        + "follow-ups, uses RAM the whole time (idle "
                        + "CPU ~0). Unloads early if the phone gets "
                        + "hot or RAM runs low.";
            default:
                return "Keep the model loaded 5 minutes and preload "
                        + "it while you speak — fast follow-ups, "
                        + "unloads sooner on low battery, heat or "
                        + "low RAM.";
        }
    }

    /** How long a loaded model may sit idle before unloading.
     *  0 = unload now. batteryPct <0 or >100 = unknown (treated as
     *  fine — never punish the user for a missing probe). */
    public static long idleMs(Mode m, int batteryPct, boolean charging,
                              int thermalStatus, boolean lowMemory) {
        if (m == null) m = Mode.SMART;
        if (m == Mode.OFF) return 0;
        // Hard pressure beats every mode, even ALWAYS.
        if (lowMemory || thermalStatus >= THERMAL_SEVERE)
            return PRESSURE_IDLE_MS;
        if (m == Mode.ALWAYS) return ALWAYS_IDLE_MS;
        boolean lowBatt = batteryPct >= 0 && batteryPct <= LOW_BATTERY_PCT
                && !charging;
        if (lowBatt || thermalStatus >= THERMAL_MODERATE)
            return PRESSURE_IDLE_MS;
        return SMART_IDLE_MS;
    }

    /** Background-preload the executor while the user speaks / opens
     *  the bubble, so load time overlaps instead of adding latency.
     *  Never preload under pressure: loading is CPU+storage work. */
    public static boolean shouldPreload(Mode m, int batteryPct,
                                        boolean charging,
                                        int thermalStatus,
                                        boolean lowMemory) {
        if (m == null) m = Mode.SMART;
        if (m == Mode.OFF) return false;
        if (lowMemory || thermalStatus >= THERMAL_MODERATE) return false;
        if (m == Mode.SMART && batteryPct >= 0
                && batteryPct <= LOW_BATTERY_PCT && !charging)
            return false;
        return true;
    }

    /** Human idle-window text for the Setup card. */
    public static String idleText(long ms) {
        if (ms <= 0) return "unloads after each task";
        if (ms < 120_000) return "unloads after " + (ms / 1000) + "s idle";
        return "unloads after " + (ms / 60_000) + " min idle";
    }
}
