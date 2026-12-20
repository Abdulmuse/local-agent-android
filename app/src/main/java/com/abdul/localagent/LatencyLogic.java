package com.abdul.localagent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Pure latency telemetry logic (the maintainer 2026-12-20: sub-second voice-to-
 *  action is the minimum bar — measured on his phone, never faked).
 *  Timings are stored per session in the encrypted Logs as compact
 *  "path=ms" entries. Paths are a fixed vocabulary (no user text, no
 *  app names, no note content can ever enter a timing entry), values
 *  are clamped, and malformed/tampered entries are dropped on read.
 *  Targets come from the Paolo/redp314 local demo (self-reported):
 *  tree actions 0.28-0.34s, STT ~0.1s, model menu step ~1s. Our STT
 *  target is 500ms (batch Qwen3-ASR, not streaming); model-step 1s. */
public final class LatencyLogic {
    private LatencyLogic() {}

    public static final long MAX_MS = 600_000; // 10 min; above = bogus
    public static final int MAX_ENTRIES = 64;  // per session

    /** Canonical display order for the Speed card. */
    public static final String[] ORDER = {
            "stt", "parse", "tree-action", "open-app", "tool",
            "device", "screen-read", "local-data", "capture", "model-load",
            "model-plan",
            "model-step", "command"};

    public static boolean validPath(String p) {
        if (p == null || p.isEmpty() || p.length() > 24) return false;
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || c == '-'
                    || (i > 0 && c >= '0' && c <= '9');
            if (!ok) return false;
        }
        return p.charAt(0) >= 'a' && p.charAt(0) <= 'z';
    }

    /** Build a storage entry, or null if the path is not in vocabulary
     *  shape. Negative durations (clock skew) clamp to 0. */
    public static String entry(String path, long ms) {
        if (!validPath(path)) return null;
        long v = Math.max(0, Math.min(MAX_MS, ms));
        return path + "=" + v;
    }

    /** Parse a stored entry; null for anything malformed/tampered. */
    public static String[] parseEntry(String e) {
        if (e == null) return null;
        int eq = e.indexOf('=');
        if (eq <= 0 || eq != e.lastIndexOf('=')) return null;
        String path = e.substring(0, eq);
        String num = e.substring(eq + 1);
        if (!validPath(path) || num.isEmpty() || num.length() > 7)
            return null;
        for (int i = 0; i < num.length(); i++)
            if (!Character.isDigit(num.charAt(i))) return null;
        long v;
        try { v = Long.parseLong(num); } catch (NumberFormatException ex) {
            return null;
        }
        if (v > MAX_MS) return null;
        return new String[]{path, num};
    }

    /** Which latency bucket a deterministic step kind belongs to. */
    public static String pathForKind(String kind) {
        if (kind == null) return "tree-action";
        switch (kind) {
            case "OPEN_APP": case "FAST": return "open-app";
            case "TOOL": return "tool";
            case "NOTE": case "ROUTINE": case "TOOLPACK": case "APP_SEARCH":
            case "PREFERENCE":
            case "HEALTH": return "local-data";
            case "READ_SCREEN": case "ANNOTATE": case "VISION_QA":
                return "screen-read";
            case "FLASHLIGHT": case "VOLUME": case "BATTERY":
            case "TIME": case "TIMER": case "ALARM": case "DIAL":
            case "STOP": case "WAIT":
                return "device";
            default: return "tree-action"; // tap/type/scroll/swipe/nav
        }
    }

    /** Median target in ms, or -1 = report only (varies by task). */
    public static long targetMs(String path) {
        if (path == null) return -1;
        switch (path) {
            case "parse": return 50;
            case "stt": return 500;
            case "tree-action": case "open-app": case "tool":
            case "device": case "screen-read": case "local-data":
                return 300;
            case "model-step": return 1000;
            case "model-plan": return 2000;
            default: return -1; // command total mixes paths
        }
    }

    public static String label(String path) {
        if (path == null) return "Other";
        switch (path) {
            case "stt": return "Voice transcription (STT)";
            case "parse": return "Command parsing";
            case "tree-action": return "Tree actions (tap/scroll/…)";
            case "open-app": return "Open app";
            case "tool": return "Local tools";
            case "device": return "Device actions";
            case "screen-read": return "Screen read / highlight";
            case "local-data": return "Notes / routines";
            case "capture": return "Screenshot + screen tree";
            case "model-load": return "Model load (cold)";
            case "model-plan": return "Model planning";
            case "model-step": return "Model step (vision)";
            case "command": return "Whole command";
            default: return path;
        }
    }

    public static String formatMs(long ms) {
        if (ms < 0) return "—";
        if (ms < 1000) return ms + "ms";
        String s = String.format(Locale.ROOT, "%.2f", ms / 1000.0);
        if (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return s + "s";
    }

    public static final class Stats {
        public final String path;
        public final int count;
        public final long median, p90, min, max, last;
        Stats(String p, List<Long> vals) {
            path = p; count = vals.size();
            last = vals.get(vals.size() - 1);
            List<Long> sorted = new ArrayList<>(vals);
            Collections.sort(sorted);
            min = sorted.get(0);
            max = sorted.get(sorted.size() - 1);
            median = percentile(sorted, 50);
            p90 = percentile(sorted, 90);
        }
        public long target() { return targetMs(path); }
        public boolean meetsTarget() {
            return target() >= 0 && median <= target();
        }
        public String line() {
            StringBuilder b = new StringBuilder();
            b.append(label(path)).append(": median ")
             .append(formatMs(median)).append(" · p90 ")
             .append(formatMs(p90)).append(" · last ")
             .append(formatMs(last)).append(" · n=").append(count);
            if (target() >= 0)
                b.append(meetsTarget() ? " · ✓ within " : " · above ")
                 .append(formatMs(target())).append(" target");
            return b.toString();
        }
    }

    /** Nearest-rank percentile of a sorted non-empty list. */
    static long percentile(List<Long> sorted, int pct) {
        if (sorted.isEmpty()) return -1;
        int rank = (int) Math.ceil(pct / 100.0 * sorted.size());
        int idx = Math.max(0, Math.min(sorted.size() - 1, rank - 1));
        return sorted.get(idx);
    }

    /** Aggregate timing entries (any sessions, oldest first so "last"
     *  is the most recent). Malformed entries are ignored. Result is
     *  in canonical ORDER, unknown paths after, alphabetically. */
    public static List<Stats> summarize(List<String> entries) {
        Map<String, List<Long>> byPath = new LinkedHashMap<>();
        if (entries != null) {
            for (String e : entries) {
                String[] p = parseEntry(e);
                if (p == null) continue;
                byPath.computeIfAbsent(p[0], k -> new ArrayList<>())
                        .add(Long.parseLong(p[1]));
            }
        }
        List<Stats> out = new ArrayList<>();
        for (String path : ORDER) {
            List<Long> v = byPath.remove(path);
            if (v != null && !v.isEmpty()) out.add(new Stats(path, v));
        }
        List<String> rest = new ArrayList<>(byPath.keySet());
        Collections.sort(rest);
        for (String path : rest) out.add(new Stats(path, byPath.get(path)));
        return out;
    }

    /** One-line session timing summary for the Logs card, or "" when
     *  the session has no timings (older logs). */
    public static String sessionLine(List<String> entries) {
        if (entries == null || entries.isEmpty()) return "";
        List<String> parts = new ArrayList<>();
        for (Stats st : summarize(entries))
            parts.add(label(st.path) + " " + formatMs(st.median)
                    + (st.count > 1 ? "×" + st.count : ""));
        return String.join(" · ", parts);
    }

    // ---- Hot-path policy (pure, so it is unit-tested) ----

    /** After a step, do we need to settle + hash the screen for loop
     *  detection? Only when a later step will act on that screen AND
     *  this step was expected to change it. The old code slept 350ms
     *  after EVERY step — including the final one and pure device/
     *  tool/note steps — which alone broke the sub-second budget. */
    public static boolean needsSettle(String kind, boolean isLastStep) {
        if (isLastStep || kind == null) return false;
        switch (kind) {
            case "TAP_TEXT": case "TYPE_TEXT": case "SCROLL":
            case "SWIPE": case "OPEN_APP": case "FAST": case "BACK": case "HOME":
            case "RECENTS": case "UNKNOWN":
                return true;
            default:
                return false; // device/tool/note/read/annotate/…
        }
    }

    public static final long SETTLE_MS = 350;

    /** Prompt-injection scan walks the whole accessibility tree; only
     *  pay that cost for steps that read/operate the screen (the model
     *  loop scans separately before every screenshot). */
    public static boolean needsInjectionScan(String kind) {
        if (kind == null) return false;
        switch (kind) {
            case "TAP_TEXT": case "TYPE_TEXT": case "SCROLL":
            case "SWIPE": case "READ_SCREEN": case "ANNOTATE":
            case "VISION_QA": case "UNKNOWN":
                return true;
            default:
                return false;
        }
    }
}
