package com.abdul.localagent;

import java.util.Locale;

/** Live narration + barge-in policy (pure logic, unit-tested).
 *
 *  Skydive-like feel, locally: while a task runs the user sees (and,
 *  if TTS is on, hears) short progress — looking / planning / acting /
 *  verifying — instead of a silent "Working…". Speech is throttled so
 *  it never chatters; the visual line updates freely.
 *
 *  Privacy: narration details pass through safeDetail() — typed text
 *  and dialled numbers are never spoken or shown in progress, long
 *  digit runs are masked, length is capped. Note/routine contents are
 *  never passed here by callers (their describe() is already redacted).
 *
 *  Barge-in: while the agent is speaking or working, "stop" (EN/AR)
 *  interrupts immediately; any other real utterance is a new command
 *  that replaces the running one. Filler ("um", "اه") is ignored so
 *  thinking noises don't kill a task. */
public final class NarrationLogic {
    private NarrationLogic() {}

    public enum Phase {
        STARTING, LOOKING, PLANNING, THINKING, ACTING, VERIFYING,
        WAITING_CONFIRM, RETRYING, STUCK, STEP, DONE, STOPPED
    }

    public static boolean isArabic(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u0600' && c <= '\u06FF') return true;
        }
        return false;
    }

    /** Detail safe to show/speak: no typed text, no phone numbers,
     *  no long digit runs (OTP/card-like), one line, capped. */
    public static String safeDetail(String actionType, String detail) {
        if (detail == null) return "";
        String t = actionType == null ? "" : actionType.toLowerCase(Locale.ROOT);
        if (t.contains("type")) return "(text hidden)";
        if (t.contains("dial") || t.contains("call"))
            return "(number hidden)";
        String d = detail.replaceAll("\\s+", " ").trim();
        d = d.replaceAll("\\d{5,}", "•••");
        if (d.length() > 70) d = d.substring(0, 70) + "…";
        return d;
    }

    public static String message(Phase p, String detail, boolean arabic) {
        String d = detail == null ? "" : detail.trim();
        if (arabic) {
            switch (p) {
                case STARTING: return "أبدأ الآن…";
                case LOOKING: return "أنظر إلى الشاشة…";
                case PLANNING: return "أخطط للخطوات…";
                case THINKING: return "أفكر في الخطوة التالية…";
                case ACTING: return d.isEmpty() ? "أنفذ…" : "أنفذ: " + d;
                case VERIFYING: return "أتحقق من النتيجة…";
                case WAITING_CONFIRM: return "أنتظر تأكيدك…";
                case RETRYING: return "لم تنجح المحاولة، أعيد المحاولة…";
                case STUCK: return "علقت قليلاً، أجرب طريقة أخرى…";
                case STEP: return d.isEmpty() ? "خطوة…" : d;
                case DONE: return "انتهيت.";
                case STOPPED: return "توقفت.";
            }
        }
        switch (p) {
            case STARTING: return "Starting…";
            case LOOKING: return "Looking at the screen…";
            case PLANNING: return "Planning the steps…";
            case THINKING: return "Thinking about the next step…";
            case ACTING: return d.isEmpty() ? "Acting…" : "Acting: " + d;
            case VERIFYING: return "Checking the result…";
            case WAITING_CONFIRM: return "Waiting for your confirmation…";
            case RETRYING: return "That didn't work — trying again…";
            case STUCK: return "Stuck for a moment — trying another way…";
            case STEP: return d.isEmpty() ? "Working…" : d;
            case DONE: return "Done.";
            case STOPPED: return "Stopped.";
            default: return "Working…";
        }
    }

    /** Speech throttle: first progress line speaks immediately (the
     *  user just asked), then at most one spoken line per MIN_GAP_MS,
     *  never the same line twice in a row. WAITING_CONFIRM and STUCK
     *  always speak (user action / honesty). DONE/STOPPED are the
     *  final result, spoken by the result path, not here. */
    public static final class Throttle {
        public static final long MIN_GAP_MS = 4_000;
        private long lastSpokeMs = -1;
        private String lastSpoke = "";
        private String lastShown = "";

        /** Visual line: show unless identical to what's already shown. */
        public boolean shouldShow(String msg) {
            if (msg == null || msg.equals(lastShown)) return false;
            lastShown = msg;
            return true;
        }
        public boolean shouldSpeak(Phase p, String msg, long nowMs) {
            if (msg == null || msg.isEmpty()) return false;
            if (p == Phase.DONE || p == Phase.STOPPED) return false;
            if (msg.equals(lastSpoke)) return false;
            boolean urgent = p == Phase.WAITING_CONFIRM || p == Phase.STUCK;
            if (!urgent && lastSpokeMs >= 0
                    && nowMs - lastSpokeMs < MIN_GAP_MS) return false;
            lastSpokeMs = nowMs;
            lastSpoke = msg;
            return true;
        }
    }

    public enum BargeIn { STOP, NEW_COMMAND, IGNORE }

    /** Classify an utterance heard/typed while speaking or working. */
    public static BargeIn classify(String utterance) {
        if (utterance == null) return BargeIn.IGNORE;
        String raw = utterance.trim();
        if (raw.isEmpty()) return BargeIn.IGNORE;
        String ar = ArabicLogic.normalize(raw)
                .replaceAll("[.!?؟،,;:]+", " ").replaceAll("\\s+", " ").trim();
        String en = raw.toLowerCase(Locale.ROOT)
                .replaceAll("[.!?,،؟]+$", "").trim();
        // Filler / thinking noises never interrupt.
        if (en.matches("um+|uh+|er+|hmm+|ah+|oh+|yeah|yes|ok|okay")
                || ar.matches("اه+|امم+|ايه|نعم|طيب|تمام"))
            return BargeIn.IGNORE;
        // Negated stop is not a stop ("don't stop", "لا توقف").
        if (en.startsWith("don't stop") || en.startsWith("do not stop")
                || en.startsWith("never stop")
                || ar.startsWith("لا توقف") || ar.startsWith("لاتوقف"))
            return BargeIn.NEW_COMMAND;
        if (en.matches("(please )?(stop|cancel|quiet|shut up|halt|abort|"
                        + "never ?mind|forget it)( please| that| it| now)?")
                || en.startsWith("stop ") || en.startsWith("cancel ")
                || ar.matches("(وقف|توقف|اسكت|خلاص|الغ|الغي|بلاش)( .*)?")
                || ar.startsWith("وقف ") || ar.startsWith("توقف "))
            return BargeIn.STOP;
        return BargeIn.NEW_COMMAND;
    }
}
