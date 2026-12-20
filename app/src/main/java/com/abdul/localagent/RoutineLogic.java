package com.abdul.localagent;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Saved routines / macros (pure logic, offline, no model).
 *  A routine is a named, deterministic multi-step command the user
 *  saved once and can replay by name ("run routine morning").
 *  Safety invariants, enforced here at save time AND re-checked at
 *  run time (stored data is never trusted):
 *   - steps must parse to known deterministic kinds only: no model
 *     (UNKNOWN), no notes/reminders (private text), no nested
 *     routines, no stop, no dial, no typing (typing can submit/send);
 *   - no risky wording (Safety CONFIRM) and no sensitive label
 *     (banking/password/OTP...) in any step: risky actions must be
 *     asked live each time so the two-step confirmation is fresh;
 *   - caps: 50 routines, name 40 chars, steps text 500 chars,
 *     at most 10 steps.
 *  Deleting a routine is two-step gated (ConfirmGate). Routine
 *  contents are the user's own commands; they are stored encrypted
 *  (RoutineStore) and logged only by name + step count. */
public final class RoutineLogic {
    private RoutineLogic() {}

    public enum Action { CREATE, LIST, SHOW, RUN, DELETE }

    public static final class Intent {
        public final Action action;
        public final String name;   // display name as typed ("" for LIST)
        public final String steps;  // CREATE only, else ""
        Intent(Action a, String name, String steps) {
            this.action = a; this.name = name; this.steps = steps;
        }
        public boolean isDelete() { return action == Action.DELETE; }
    }

    public static final int MAX_ROUTINES = 50;
    public static final int MAX_NAME = 40;
    public static final int MAX_STEPS_TEXT = 500;
    public static final int MAX_STEPS = 10;

    // create/save/make (a) routine (called|named) NAME (:|to) STEPS
    private static final Pattern CREATE = Pattern.compile(
            "^(?:please\\s+)?(?:create|save|make|add)\\s+(?:a\\s+)?routine\\s+"
            + "(?:called\\s+|named\\s+)?(.+?)\\s*(?::|\\bto\\b|\\bthat\\b)\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LIST = Pattern.compile(
            "^(?:list|show|what are)?\\s*(?:my\\s+)?routines$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SHOW = Pattern.compile(
            "^(?:show|what is|what's in|describe)\\s+(?:the\\s+|my\\s+)?routine\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern RUN = Pattern.compile(
            "^(?:run|start|do|execute|play)\\s+(?:the\\s+|my\\s+)?routine\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern DELETE = Pattern.compile(
            "^(?:delete|remove|erase)\\s+(?:the\\s+|my\\s+)?routine\\s+(.+)$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** Parse a routine command (English or Arabic), or null. Narrow:
     *  the word routine/روتين must be present, so ordinary commands
     *  are never captured. A malformed create still returns CREATE
     *  with the raw pieces so the engine can explain the problem
     *  instead of handing it to the model. */
    public static Intent parse(String command) {
        if (command == null) return null;
        String c = command.trim().replaceAll("[.!?؟]+$", "").trim();
        if (c.isEmpty() || c.length() > MAX_STEPS_TEXT + MAX_NAME + 60)
            return null;
        String l = c.toLowerCase(Locale.ROOT);
        Matcher m;
        if (LIST.matcher(l).matches() && l.contains("routine"))
            return new Intent(Action.LIST, "", "");
        if ((m = CREATE.matcher(c)).matches())
            return new Intent(Action.CREATE, cleanName(m.group(1)),
                    m.group(2).trim());
        if ((m = DELETE.matcher(c)).matches())
            return new Intent(Action.DELETE, cleanName(m.group(1)), "");
        if ((m = RUN.matcher(c)).matches())
            return new Intent(Action.RUN, cleanName(m.group(1)), "");
        if ((m = SHOW.matcher(c)).matches())
            return new Intent(Action.SHOW, cleanName(m.group(1)), "");
        return parseArabic(c);
    }

    // Arabic: أنشئ/احفظ روتين <name>: <steps> · اعرض الروتينات ·
    // شغل/نفذ روتين <name> · احذف روتين <name> · اعرض روتين <name>
    // Matching on normalized text; name/steps keep original words by
    // locating the روتين token in the original string.
    private static Intent parseArabic(String c) {
        if (!ArabicLogic.containsArabic(c)) return null;
        String n = ArabicLogic.normalize(c);
        if (n.matches("^(اعرض|وش|ما هي)? ?(الروتينات|روتيناتي)$"))
            return new Intent(Action.LIST, "", "");
        int idx = c.indexOf("روتين");
        if (idx < 0) return null;
        String verb = ArabicLogic.normalize(c.substring(0, idx)).trim();
        String rest = c.substring(idx + "روتين".length()).trim();
        if (verb.equals("انشي") || verb.equals("انشاء")
                || verb.equals("احفظ") || verb.equals("سوي")
                || verb.equals("اصنع")) {
            int colon = Math.max(rest.indexOf(':'), rest.indexOf('：'));
            if (colon < 0) return new Intent(Action.CREATE,
                    cleanName(rest), "");
            return new Intent(Action.CREATE,
                    cleanName(rest.substring(0, colon)),
                    rest.substring(colon + 1).trim());
        }
        if (verb.equals("شغل") || verb.equals("نفذ") || verb.equals("ابدا"))
            return new Intent(Action.RUN, cleanName(rest), "");
        if (verb.equals("احذف") || verb.equals("امسح") || verb.equals("ازل"))
            return new Intent(Action.DELETE, cleanName(rest), "");
        if (verb.equals("اعرض") || verb.equals("وريني"))
            return new Intent(Action.SHOW, cleanName(rest), "");
        return null;
    }

    private static String cleanName(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("^[\"'“”]+|[\"'“”]+$", "")
                .replaceAll("[.!?؟]+$", "").trim();
    }

    /** Lookup key: case/Arabic-normalized, whitespace-collapsed. */
    public static String key(String name) {
        return ArabicLogic.normalize(name == null ? "" : name)
                .replaceAll("\\s+", " ").trim();
    }

    private static final String[] RESERVED = {
            "stop", "cancel", "back", "home", "agent", "routine",
            "routines", "note", "notes", "reminder", "reminders"};

    /** Null if the name is usable, else a user-facing reason. */
    public static String validateName(String name) {
        if (name == null || name.trim().isEmpty())
            return "Give the routine a name, e.g. “create routine "
                    + "morning: flashlight on then battery”.";
        if (name.length() > MAX_NAME)
            return "Routine name is too long (max " + MAX_NAME + " characters).";
        if (!name.matches("[\\p{L}\\p{N} _\\-]+"))
            return "Routine names can use letters, numbers, spaces, "
                    + "hyphens and underscores only.";
        for (String r : RESERVED)
            if (key(name).equals(r))
                return "“" + name + "” is reserved — pick another name.";
        return null;
    }

    /** Null if the steps are safe to save/run, else a user-facing
     *  reason naming the offending step. Called at save time and
     *  again before every run, so a tampered/legacy store entry can
     *  never smuggle in a risky or model step. */
    public static String validateSteps(String stepsText) {
        if (stepsText == null || stepsText.trim().isEmpty())
            return "A routine needs steps, e.g. “create routine "
                    + "morning: flashlight on then battery”.";
        if (stepsText.length() > MAX_STEPS_TEXT)
            return "Routine steps are too long (max " + MAX_STEPS_TEXT
                    + " characters).";
        List<CommandParser.Step> steps = CommandParser.parse(stepsText);
        if (steps.isEmpty()) return "Those steps didn't parse as commands.";
        if (steps.size() > MAX_STEPS)
            return "Too many steps (" + steps.size() + ", max "
                    + MAX_STEPS + " per routine).";
        for (CommandParser.Step st : steps) {
            String why = stepProblem(st);
            if (why != null) return why;
        }
        return null;
    }

    private static String stepProblem(CommandParser.Step st) {
        switch (st.kind) {
            case OPEN_APP: case BACK: case HOME: case RECENTS:
            case TAP_TEXT: case SCROLL: case SWIPE: case WAIT:
            case READ_SCREEN: case FLASHLIGHT: case VOLUME:
            case BATTERY: case TIME: case TIMER: case ALARM:
            case TOOL: case ANNOTATE: case HEALTH: case APP_SEARCH:
                break;
            case TYPE_TEXT:
                return "Routines can't type text (typing can submit or "
                        + "send). Ask for that live instead. Step: “"
                        + abbrev(st.raw) + "”.";
            case NOTE:
                return "Routines can't contain notes/reminders (their "
                        + "text is private). Step: “" + abbrev(st.raw) + "”.";
            case ROUTINE:
                return "Routines can't run other routines. Step: “"
                        + abbrev(st.raw) + "”.";
            case VISION_QA:
                return "Routines can't ask screen questions (the answer "
                        + "may need the vision model, and routines replay "
                        + "deterministically). Ask live instead. Step: \u201c"
                        + abbrev(st.raw) + "\u201d.";
            case DIAL:
                return "Routines can't prepare calls. Ask live instead. "
                        + "Step: “" + abbrev(st.raw) + "”.";
            case PREFERENCE:
                return "Routines can't change standing preferences. "
                        + "Ask live instead. Step: \u201c"
                        + abbrev(st.raw) + "\u201d.";
            case TOOLPACK:
                return "Routines can't manage tool packs. Ask live "
                        + "instead. Step: \u201c" + abbrev(st.raw) + "\u201d.";
            case STOP:
                return "Routines can't contain stop. Step: “"
                        + abbrev(st.raw) + "”.";
            default: // UNKNOWN -> would need the model
                return "I don't have a deterministic command for “"
                        + abbrev(st.raw) + "”, and routines never use "
                        + "the model (they must replay exactly). "
                        + "Rephrase it as simple steps joined by “then”.";
        }
        if (Safety.sensitiveLabelReason(st.raw) != null
                || Safety.sensitiveLabelReason(st.arg) != null)
            return "Routines can't target banking/password/OTP apps or "
                    + "controls. Step: “" + abbrev(st.raw) + "”.";
        if (Safety.verdictFor(st.raw, null) != Safety.Verdict.ALLOW)
            return "“" + abbrev(st.raw) + "” is a risky action. "
                    + "Routines only hold safe steps — risky actions "
                    + "must be asked live so you confirm them fresh "
                    + "(two-step) each time.";
        if (Safety.injectionFlag(st.raw) != null)
            return "That step looks like an instruction to override "
                    + "safety; routines can't contain it.";
        return null;
    }

    private static String abbrev(String s) {
        if (s == null) return "";
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }

    /** Log-safe description: action + name + step count, never steps. */
    public static String redactedDescription(String command) {
        Intent in = parse(command);
        if (in == null) return "routine command";
        int n = in.action == Action.CREATE
                ? CommandParser.parse(in.steps).size() : 0;
        return "Routine " + in.action.name().toLowerCase(Locale.ROOT)
                + (in.name.isEmpty() ? "" : " '" + in.name + "'")
                + (n > 0 ? " (" + n + " steps, contents not logged)" : "");
    }
}
