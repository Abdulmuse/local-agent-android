package com.abdul.localagent;

/**
 * UI detail policy (pure logic, unit-tested).
 *
 * the maintainer's direction (2026-12-20): SIMPLE yet fully customizable — far
 * less text, progressive disclosure, clean home screen, advanced
 * details behind taps. So the default is Simple: essentials only.
 * Detailed restores every explanation. Nothing safety-relevant is
 * ever hidden by Simple: warnings, confirmations, install consent
 * dialogs, hard-deny notices and problem diagnostics always show;
 * only explanatory/verbose text collapses.
 */
public final class UiLogic {
    public static final String PREF_DETAIL = "ui_detail";
    public static final String SIMPLE = "simple";
    public static final String DETAILED = "detailed";

    private UiLogic() {}

    /** Unknown / unset values fail to Simple (the chosen default). */
    public static boolean isDetailed(String pref) {
        return DETAILED.equals(pref);
    }

    public static String prefValue(boolean detailed) {
        return detailed ? DETAILED : SIMPLE;
    }

    /** Example command chips on the Agent tab. */
    public static int exampleCount(boolean detailed) {
        return detailed ? 24 : 6;
    }

    /**
     * Voice diagnostics: always in Detailed; in Simple only when
     * something is actually wrong (mic denied or transcriber not
     * ready) so a broken voice setup is never silently hidden.
     */
    public static boolean showVoiceDiag(boolean detailed,
                                        boolean micGranted,
                                        boolean transcriberReady) {
        return detailed || !micGranted || !transcriberReady;
    }

    /**
     * Model-card secondary actions (Source / Copy link / Import /
     * Delete) live behind the Details tap in Simple; the primary
     * actions (Install, Set active) always show. Detailed shows all.
     */
    public static boolean showSecondaryModelActions(boolean detailed,
                                                    boolean expanded) {
        return detailed || expanded;
    }

    /**
     * Rank badges ("#1 Speed" etc.) are clutter in Simple; warning
     * badges (license-gated / contamination / experimental) are
     * safety-relevant and always show.
     */
    public static boolean showRankBadges(boolean detailed) {
        return detailed;
    }

    /**
     * Persistent one-line status for the FIXED command panel.
     * The full result lives in a card inside the scrollable content,
     * which can be below the fold (CI run #12: Stop worked, but
     * "Stopped. Ready." was not in the hierarchy texts). This line
     * is always on screen, so it carries only the state:
     * Ready / Working… / Stopped. Ready.
     */
    public static String statusLine(String result) {
        if (result == null || result.trim().isEmpty())
            return "Ready. Give me a command.";
        String r = result.trim();
        String l = r.toLowerCase(java.util.Locale.ROOT);
        if (l.startsWith("shared text ready"))
            return "Shared text ready — tap Run command.";
        if (l.startsWith("nothing was running"))
            return "Nothing was running. Ready.";
        // Annotation outcome must survive in the fixed panel: the
        // command finishes while the TARGET app is foreground, so
        // when the user returns, a generic "Ready." overwrote the
        // only visible evidence that anything was circled (the
        // full result card can be below the fold / lost on
        // activity recreation). Keep the circled label + not-tapped.
        if (l.startsWith("circled")) {
            int a = r.indexOf('\u201c'), b = r.indexOf('\u201d');
            String label = (a >= 0 && b > a)
                    ? r.substring(a, b + 1) : "target";
            return "Circled " + label + " \u2014 not tapped. Ready.";
        }
        if (r.startsWith("\u062d\u062f\u0651\u062f\u062a")
                || r.startsWith("\u062d\u062f\u062f\u062a")) {
            int a = r.indexOf('\u201c'), b = r.indexOf('\u201d');
            String label = (a >= 0 && b > a)
                    ? r.substring(a, b + 1) : "";
            return "\u062d\u062f\u0651\u062f\u062a " + label
                    + " \u2014 \u0645\u0627 \u0636\u063a\u0637\u062a\u0647.";
        }
        if (l.startsWith("highlight cleared"))
            return "Highlight cleared. Ready.";
        if (l.startsWith("i can't see") && l.contains("on this screen")) {
            int a = r.indexOf('\u201c'), b = r.indexOf('\u201d');
            String label = (a >= 0 && b > a)
                    ? r.substring(a, b + 1) : "that";
            return "Can't see " + label + " on this screen. Ready.";
        }
        // ANY stopped result is the stopped state, never generic
        // "Ready." (CI run #17: hierarchy texts contained
        // "Stopped. Ready." while the status node read "Ready.").
        // Covers "Stopped.", "Stopped. Ready — …", "Stopped: …",
        // "Stopped while searching.", "Stopped speaking.", and a
        // stopped-ready phrase embedded after a prefix.
        if (l.startsWith("stopped") || l.contains("stopped. ready")
                || l.contains("stopped — ready")
                || l.contains("stopped - ready"))
            return "Stopped. Ready.";
        String[] working = {"working", "starting", "looking at",
                "planning", "thinking about", "acting", "checking the",
                "waiting for your confirmation", "that didn't work",
                "stuck for a moment", "listening", "still transcribing",
                "in-app asr:", "step…"};
        for (String w : working)
            if (l.startsWith(w)) return "Working…";
        // Arabic / generic progress lines end in an ellipsis.
        if (r.endsWith("…") && r.length() <= 80) return "Working…";
        return "Ready.";
    }

    /**
     * Next persistent status given the current one and a new result.
     * An empty/null result must NEVER reset a stopped (or any)
     * status back to the generic initial line (CI run #20: status
     * read "Ready. Give me a command." after Stop — that string is
     * only the initial/empty status, so something repainted from
     * an empty result or a fresh state). Stopped status persists
     * until a real next command/result supersedes it.
     */
    public static String nextStatus(String current, String result) {
        if (result == null || result.trim().isEmpty())
            return (current == null || current.trim().isEmpty())
                    ? "Ready. Give me a command." : current;
        return statusLine(result);
    }

    /**
     * Initial fixed-panel status. NEVER claim "Ready" while setup
     * is incomplete (run #34: OFFLINE chip + "Ready. Give me a
     * command." on a fresh install with no accessibility, no voice
     * model and no executor read as fake OFFLINE READY). Only a
     * fully set-up phone is Ready; otherwise say setup is needed
     * and point at the always-visible Diagnosis card.
     */
    public static String initialStatus(boolean accessibility,
                                       boolean microphone,
                                       boolean voiceModel,
                                       boolean executorModel) {
        if (accessibility && microphone && voiceModel && executorModel)
            return "Ready. Give me a command.";
        return "Setup needed \u2014 see Diagnosis. Quick commands only.";
    }

    /**
     * A finished result must be brought on screen. The Result card
     * is first in the scroll content, but if the user (or CI) had
     * scrolled down while the command ran, the async result lands
     * above the fold and looks like nothing happened / stuck
     * (run #43 list-notes EN+AR). Progress lines do not yank the
     * scroll; only a terminal result does.
     */
    public static boolean shouldRevealResult(String result) {
        if (result == null || result.trim().isEmpty()) return false;
        return !"Working\u2026".equals(statusLine(result));
    }

    /** v0.25 diagnosis row: check/cross + label + value. */
    public static String diagLine(boolean ok, String label, String value) {
        return (ok ? "\u2713 " : "\u2717 ") + label + ": " + value;
    }
    /** Commands that can run with accessibility OFF (intents/tools/device). */
    public static boolean worksWithoutAccessibility(String cmd) {
        if (cmd == null) return false;
        String l = cmd.trim().toLowerCase(java.util.Locale.ROOT);
        String[] ok = {"open ", "launch ", "flashlight", "torch", "calculate",
            "what model", "battery", "volume", "timer", "alarm", "note that",
            "list notes", "doctor", "diagnostics", "what time", "flip a coin",
            "convert", "افتح", "شغل الكشاف", "احسب"};
        for (String k : ok) if (l.startsWith(k) || l.contains(k)) return true;
        return false;
    }
    public static boolean isWarningBadge(String badge) {
        if (badge == null) return false;
        String b = badge.toLowerCase(java.util.Locale.ROOT);
        return b.contains("license-gated") || b.contains("contamination")
                || b.contains("experimental") || b.contains("unverified")
                || b.contains("non-commercial") || b.contains("research");
    }
}
