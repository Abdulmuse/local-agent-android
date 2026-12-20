package com.abdul.localagent;

import java.util.Locale;

/** Wake-word policy (pure logic, unit-tested). the maintainer's decision
 *  2026-12-20: all three modes available and user-customizable —
 *  OFF (bubble + QS tile + push-to-talk only), SCREEN_ON (default,
 *  battery-safe), ALWAYS (including screen-off, highest battery cost).
 *  The phrase defaults to "Agent" and is customizable.
 *
 *  HONEST STATUS: this class is the policy + transcript matching. The
 *  always-on acoustic detector itself needs a small keyword-spotting
 *  model (openWakeWord/microWakeWord class) which is not bundled yet —
 *  until it lands, nothing listens in the background, and the app says
 *  so in Setup instead of pretending. What already works: saying
 *  "Agent, <command>" to push-to-talk (or typing it) strips the wake
 *  phrase and runs the command through the same safety gates. The
 *  voice/transcriber model never executes anything; the separate
 *  executor model + rules do, after the usual confirmations. */
public final class WakeLogic {
    private WakeLogic() {}

    public enum Mode { OFF, SCREEN_ON, ALWAYS }

    public static final String DEFAULT_PHRASE = "agent";
    public static final String PREF_MODE = "wake_mode";
    public static final String PREF_PHRASE = "wake_phrase";

    /** Default SCREEN_ON (the maintainer's battery-safe default). Unknown values
     *  fail safe to SCREEN_ON, never to ALWAYS. */
    public static Mode modeFromPref(String v) {
        if (v == null) return Mode.SCREEN_ON;
        switch (v.trim().toLowerCase(Locale.ROOT)) {
            case "off": return Mode.OFF;
            case "always": return Mode.ALWAYS;
            case "screen_on": case "screen-on": case "screenon":
                return Mode.SCREEN_ON;
            default: return Mode.SCREEN_ON;
        }
    }

    public static String prefValue(Mode m) {
        switch (m) {
            case OFF: return "off";
            case ALWAYS: return "always";
            default: return "screen_on";
        }
    }

    public static String label(Mode m) {
        switch (m) {
            case OFF: return "Off";
            case ALWAYS: return "Always listening";
            default: return "Screen-on only";
        }
    }

    /** Validate/normalize a user wake phrase. Returns null if unusable:
     *  2–30 chars, letters/digits/spaces only (Arabic letters allowed),
     *  at least one letter. Single common words that would false-trigger
     *  constantly ("the", "a", "ok", "yes", "no", "go", "stop") refused. */
    public static String normalizePhrase(String raw) {
        if (raw == null) return null;
        String p = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[.!?,;:]+", " ")
                .replaceAll("\\s+", " ").trim();
        if (p.length() < 2 || p.length() > 30) return null;
        boolean hasLetter = false;
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (Character.isLetter(c)) hasLetter = true;
            else if (!Character.isDigit(c) && c != ' ') return null;
        }
        if (!hasLetter) return null;
        switch (p) {
            case "the": case "a": case "ok": case "okay": case "yes":
            case "no": case "go": case "stop": case "hey": case "hi":
                return null;
            default: return p;
        }
    }

    /** If {@code transcript} starts with the wake phrase (optionally
     *  preceded by hey/ok/hello), return the command after it (possibly
     *  "" for a bare wake). Otherwise return null. Word-boundary safe:
     *  "agents of shield" does not trigger on phrase "agent", and a
     *  phrase in the middle of a sentence never triggers. */
    public static String stripWakePrefix(String transcript, String phrase) {
        if (transcript == null) return null;
        String p = normalizePhrase(phrase == null ? DEFAULT_PHRASE : phrase);
        if (p == null) p = DEFAULT_PHRASE;
        String t = transcript.trim();
        String l = t.toLowerCase(Locale.ROOT);
        String[] leadIns = {"", "hey ", "ok ", "okay ", "hello "};
        for (String lead : leadIns) {
            String prefix = lead + p;
            if (!l.startsWith(prefix)) continue;
            int end = prefix.length();
            if (end == l.length()) return "";
            char next = l.charAt(end);
            if (Character.isLetterOrDigit(next)) continue; // "agents…"
            String rest = t.substring(end)
                    .replaceAll("^[\\s,.!?;:—-]+", "").trim();
            return rest;
        }
        return null;
    }

    public static boolean isWakeOnly(String transcript, String phrase) {
        String r = stripWakePrefix(transcript, phrase);
        return r != null && r.isEmpty();
    }

    /** Why background listening must NOT run right now, or null if it may.
     *  Used by the future detector service and shown in Setup so the
     *  state is never a mystery. Hard-denied foreground apps, thermal
     *  throttling, missing mic permission, and an already-active
     *  push-to-talk session all block listening. */
    public static String listenBlockReason(Mode mode, boolean screenOn,
                                           boolean micGranted,
                                           boolean foregroundDenied,
                                           boolean pushToTalkActive,
                                           boolean thermalSevere) {
        if (mode == Mode.OFF) return "Wake word is off (bubble / tile / push-to-talk only).";
        if (!micGranted) return "Microphone permission not granted.";
        if (mode == Mode.SCREEN_ON && !screenOn)
            return "Screen is off and mode is screen-on only.";
        if (foregroundDenied)
            return "A banking/password/OTP app is in the foreground — listening paused.";
        if (pushToTalkActive) return "Push-to-talk is already listening.";
        if (thermalSevere) return "Phone is thermally throttling — listening paused.";
        return null;
    }

    public static boolean shouldListen(Mode mode, boolean screenOn,
                                       boolean micGranted,
                                       boolean foregroundDenied,
                                       boolean pushToTalkActive,
                                       boolean thermalSevere) {
        return listenBlockReason(mode, screenOn, micGranted,
                foregroundDenied, pushToTalkActive, thermalSevere) == null;
    }
}
