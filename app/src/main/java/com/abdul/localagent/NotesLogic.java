package com.abdul.localagent;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure-logic parsing for encrypted local notes + reminders (offline,
 *  no model, no network). Note/reminder TEXT is data, never an
 *  instruction: it is stored verbatim, never fed to the model, never
 *  executed, and never written to the Logs tab (only the action kind).
 *  Deleting is the only risky operation and is two-step gated by
 *  ConfirmGate based on the action kind, not on words in the text —
 *  so "note that delete the old files" is just a note. */
public final class NotesLogic {
    private NotesLogic() {}

    public enum Action { ADD_NOTE, LIST_NOTES, SEARCH_NOTES, DELETE_NOTE,
        ADD_REMINDER, LIST_REMINDERS, DELETE_REMINDER }

    public static final class Intent {
        public final Action action;
        public final String text;      // note/reminder text or search query
        public final int index;        // 1-based list index for delete, or -1
        public final long delayMs;     // reminder: relative delay, or -1
        public final int hour;         // reminder: wall-clock hour, or -1
        public final int minute;
        public final boolean tomorrow;
        Intent(Action a, String text, int index, long delayMs,
               int hour, int minute, boolean tomorrow) {
            this.action = a; this.text = text; this.index = index;
            this.delayMs = delayMs; this.hour = hour;
            this.minute = minute; this.tomorrow = tomorrow;
        }
        public boolean isDelete() {
            return action == Action.DELETE_NOTE
                    || action == Action.DELETE_REMINDER;
        }
        public String name() {
            switch (action) {
                case ADD_NOTE: return "add note";
                case LIST_NOTES: return "list notes";
                case SEARCH_NOTES: return "search notes";
                case DELETE_NOTE: return "delete note";
                case ADD_REMINDER: return "add reminder";
                case LIST_REMINDERS: return "list reminders";
                default: return "delete reminder";
            }
        }
    }

    public static final int MAX_TEXT = 2000;
    public static final int MAX_NOTES = 500;
    public static final int MAX_REMINDERS = 200;
    private static final long MAX_DELAY_MS = 30L * 24 * 3600 * 1000;

    private static final Pattern ADD_NOTE = Pattern.compile(
            "^(?:please\\s+)?(?:note|remember|save|add|take|make|write)"
            + "(?:\\s+(?:a\\s+)?note)?(?:\\s+down)?(?:\\s+that)?\\s*[:,-]?\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LIST_NOTES = Pattern.compile(
            "^(?:list|show|read|what are|what's in)?\\s*(?:my\\s+)?notes?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SEARCH_NOTES = Pattern.compile(
            "^(?:search|find|look up)\\s+(?:my\\s+)?notes?\\s+(?:for|about|containing)\\s+(.+)$"
            + "|^what did i (?:note|write|save)(?: down)? about\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern DELETE_NOTE = Pattern.compile(
            "^(?:delete|remove|erase)\\s+(?:my\\s+)?note\\s+(?:number\\s+|#)?(\\d+)$"
            + "|^(?:delete|remove|erase)\\s+(?:my\\s+)?note\\s+(?:about|containing|for)\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LIST_REMINDERS = Pattern.compile(
            "^(?:list|show|read|what are)?\\s*(?:my\\s+)?reminders?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DELETE_REMINDER = Pattern.compile(
            "^(?:delete|remove|cancel)\\s+(?:my\\s+)?reminder\\s+(?:number\\s+|#)?(\\d+)$"
            + "|^(?:delete|remove|cancel)\\s+(?:my\\s+)?reminder\\s+(?:about|containing|for|to)\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    // remind me in 10 minutes to X / remind me to X in 2 hours
    private static final Pattern REMIND_IN = Pattern.compile(
            "^remind me in\\s+(\\d+)\\s*(minutes?|mins?|hours?|hrs?|days?)\\s+(?:to\\s+)?(.+)$"
            + "|^remind me to\\s+(.+?)\\s+in\\s+(\\d+)\\s*(minutes?|mins?|hours?|hrs?|days?)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    // remind me (tomorrow) at 7:30 pm to X / remind me to X at 19:00
    private static final Pattern REMIND_AT = Pattern.compile(
            "^remind me\\s+(tomorrow\\s+)?at\\s+(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\s+(?:to\\s+)?(.+)$"
            + "|^remind me to\\s+(.+?)\\s+(tomorrow\\s+)?at\\s+(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** Parse a notes/reminders command, or null if it is not one.
     *  Deliberately narrow: ambiguous phrasing falls through to the
     *  normal parser/model instead of being captured as a note. */
    public static Intent parse(String command) {
        if (command == null) return null;
        String c = command.trim().replaceAll("[.!?]+$", "").trim();
        if (c.isEmpty() || c.length() > MAX_TEXT + 100) return null;
        String l = c.toLowerCase(Locale.ROOT);

        Matcher m;
        if (LIST_NOTES.matcher(l).matches()
                && (l.contains("note")))
            return new Intent(Action.LIST_NOTES, "", -1, -1, -1, 0, false);
        if (LIST_REMINDERS.matcher(l).matches() && l.contains("reminder"))
            return new Intent(Action.LIST_REMINDERS, "", -1, -1, -1, 0, false);
        if ((m = SEARCH_NOTES.matcher(c)).matches())
            return new Intent(Action.SEARCH_NOTES,
                    clean(m.group(1) != null ? m.group(1) : m.group(2)),
                    -1, -1, -1, 0, false);
        if ((m = DELETE_NOTE.matcher(c)).matches())
            return deleteIntent(Action.DELETE_NOTE, m);
        if ((m = DELETE_REMINDER.matcher(c)).matches())
            return deleteIntent(Action.DELETE_REMINDER, m);
        if ((m = REMIND_IN.matcher(c)).matches()) {
            String num = m.group(1) != null ? m.group(1) : m.group(5);
            String unit = m.group(2) != null ? m.group(2) : m.group(6);
            String text = m.group(3) != null ? m.group(3) : m.group(4);
            long delay = delayMs(num, unit);
            if (delay <= 0 || clean(text).isEmpty()) return null;
            return new Intent(Action.ADD_REMINDER, clean(text), -1,
                    delay, -1, 0, false);
        }
        if ((m = REMIND_AT.matcher(c)).matches()) {
            boolean first = m.group(2) != null;
            boolean tomorrow = (first ? m.group(1) : m.group(7)) != null;
            int hour = parseInt(first ? m.group(2) : m.group(8));
            int minute = parseInt(first ? m.group(3) : m.group(9));
            String ampm = first ? m.group(4) : m.group(10);
            String text = first ? m.group(5) : m.group(6);
            hour = to24Hour(hour, ampm);
            if (hour < 0 || minute < 0 || minute > 59
                    || clean(text).isEmpty()) return null;
            return new Intent(Action.ADD_REMINDER, clean(text), -1,
                    -1, hour, minute, tomorrow);
        }
        // Add-note last, and only with an explicit note verb so ordinary
        // commands ("save the file", "write hello") are not captured:
        // require "note"/"remember"/"write down" in the phrasing.
        if ((l.startsWith("note") || l.startsWith("remember")
                || l.startsWith("write down") || l.contains(" note")
                || l.startsWith("please note")
                || l.startsWith("please remember"))
                && (m = ADD_NOTE.matcher(c)).matches()) {
            String text = clean(m.group(1));
            // "note 5 in hex" / "remember the time" style non-notes:
            // a bare short fragment with no space is not a note.
            if (text.isEmpty() || text.length() > MAX_TEXT) return null;
            if (l.startsWith("note ") && !text.contains(" ")
                    && !l.startsWith("note that")) return null;
            return new Intent(Action.ADD_NOTE, text, -1, -1, -1, 0, false);
        }
        return null;
    }

    private static Intent deleteIntent(Action a, Matcher m) {
        if (m.group(1) != null) {
            int idx = parseInt(m.group(1));
            if (idx < 1 || idx > 10000) return null;
            return new Intent(a, "", idx, -1, -1, 0, false);
        }
        String q = clean(m.group(2));
        if (q.isEmpty()) return null;
        return new Intent(a, q, -1, -1, -1, 0, false);
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("[.!?]+$", "").trim();
    }

    private static int parseInt(String s) {
        if (s == null) return 0;
        try { return Integer.parseInt(s); }
        catch (NumberFormatException e) { return -1; }
    }

    private static long delayMs(String num, String unit) {
        long n;
        try { n = Long.parseLong(num); }
        catch (NumberFormatException e) { return -1; }
        if (n < 1) return -1;
        String u = unit.toLowerCase(Locale.ROOT);
        long mult = u.startsWith("day") ? 24L * 3600 * 1000
                : (u.startsWith("hour") || u.startsWith("hr"))
                        ? 3600L * 1000 : 60L * 1000;
        long delay = n * mult;
        return (delay > MAX_DELAY_MS || delay / mult != n) ? -1 : delay;
    }

    /** 12h -> 24h. Returns -1 for invalid. No am/pm: hour must be 0-23. */
    static int to24Hour(int hour, String ampm) {
        if (ampm == null) return (hour >= 0 && hour <= 23) ? hour : -1;
        if (hour < 1 || hour > 12) return -1;
        boolean pm = ampm.equalsIgnoreCase("pm");
        if (hour == 12) return pm ? 12 : 0;
        return pm ? hour + 12 : hour;
    }

    /** Absolute due time for a reminder intent. Wall-clock times that
     *  already passed today roll to tomorrow (unless "tomorrow" was
     *  explicit, which always means tomorrow). Pure + testable. */
    public static long dueMs(Intent in, long nowMs, ZoneId zone) {
        if (in.delayMs > 0) return nowMs + in.delayMs;
        LocalDateTime now = LocalDateTime.ofInstant(
                Instant.ofEpochMilli(nowMs), zone);
        LocalDateTime due = now.toLocalDate()
                .plusDays(in.tomorrow ? 1 : 0)
                .atTime(in.hour, in.minute);
        if (!in.tomorrow && !due.isAfter(now)) due = due.plusDays(1);
        return due.atZone(zone).toInstant().toEpochMilli();
    }

    /** True for note/reminder commands in English OR Arabic. The
     *  Arabic path translates to a canonical English arg, so log
     *  redaction must check it too — otherwise Arabic note text
     *  would land in the Logs tab verbatim. */
    public static boolean isPrivateCommand(String command) {
        if (parse(command) != null) return true;
        CommandParser.Step ar = ArabicLogic.noteStep(command);
        return ar != null && parse(ar.arg) != null;
    }

    /** Log-safe description: action kind + text length, never content. */
    public static String redactedDescription(String command) {
        Intent in = parse(command);
        if (in == null) {
            CommandParser.Step ar = ArabicLogic.noteStep(command);
            if (ar != null) in = parse(ar.arg);
        }
        if (in == null) return "note/reminder command";
        return "Local " + in.name() + " ("
                + in.text.length() + " chars, content not logged)";
    }

    /** Case-insensitive substring search over note texts; returns
     *  0-based indices of matches, newest-first order preserved. */
    public static java.util.List<Integer> searchIndices(
            java.util.List<String> texts, String query) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        String q = query == null ? "" : query.toLowerCase(Locale.ROOT).trim();
        if (q.isEmpty()) return out;
        for (int i = 0; i < texts.size(); i++)
            if (texts.get(i) != null
                    && texts.get(i).toLowerCase(Locale.ROOT).contains(q))
                out.add(i);
        return out;
    }
}
