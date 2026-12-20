package com.abdul.localagent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Deterministic intent parser — the instant path. No model, no network.
 *  Pure Java so it is unit-testable on the JVM. */
public final class CommandParser {
    private CommandParser() {}

    public enum Kind { OPEN_APP, BACK, HOME, RECENTS, TAP_TEXT, SCROLL, SWIPE,
        TYPE_TEXT, WAIT, READ_SCREEN, FLASHLIGHT, VOLUME, BATTERY, TIME,
        TIMER, ALARM, DIAL, STOP, TOOL, NOTE, ROUTINE, ANNOTATE, TOOLPACK,
        VISION_QA, FAST, HEALTH, APP_SEARCH, PREFERENCE, UNKNOWN }

    public static final class Step {
        public final Kind kind; public final String arg; public final String raw;
        Step(Kind k, String a, String r) { kind = k; arg = a; raw = r; }
        /** Device actions need no screen operation: they run regardless of
         *  which app is in the foreground (even Local Agent itself, even a
         *  hard-denied app) and, where Android allows, with accessibility
         *  off. Flashlight uses CameraManager torch directly. */
        public boolean isDeviceAction() {
            switch (kind) {
                case FLASHLIGHT: case VOLUME: case BATTERY: case TIME:
                case TIMER: case ALARM: case STOP: case WAIT: case TOOL: case NOTE:
                case HEALTH: // read-only self-diagnosis, any foreground
                case APP_SEARCH: // read-only app inventory, any foreground
                case TOOLPACK: // data-only packs; delete two-step gated
                case PREFERENCE: // standing prefs; delete two-step gated
                case ROUTINE: // create/list/show/delete; RUN expands
                    // into steps that are each re-gated in AgentEngine
                    return true;
                default: return false;
            }
        }
        /** Steps that must not be blocked merely because of the foreground
         *  app: device actions plus leaving/opening (open-app targets are
         *  deny-checked individually in AgentEngine.openApp) and dial-prep
         *  (still two-step confirmation gated by its wording). */
        public boolean isForegroundIndependent() {
            if (kind == Kind.FAST)
                // Intent/device fast paths run from anywhere; in-app
                // search and WhatsApp chat-open operate a screen, so
                // hard-deny foreground still applies to those.
                return !(arg.startsWith("search:")
                        || arg.startsWith("whatsapp:"));
            return isDeviceAction() || kind == Kind.OPEN_APP
                    || kind == Kind.BACK || kind == Kind.HOME
                    || kind == Kind.RECENTS || kind == Kind.DIAL;
        }
        /** Steps that operate/read the current screen; these (only) are
         *  refused inside a hard-denied foreground app. */
        public boolean operatesScreen() {
            return !isForegroundIndependent();
        }
        public String describe() {
            switch (kind) {
                case OPEN_APP: return "Open app '" + arg + "'";
                case TAP_TEXT: return "Tap '" + arg + "'";
                case TYPE_TEXT: return "Type text into focused field";
                case SCROLL: return "Scroll " + arg;
                case SWIPE: return "Swipe " + arg;
                case TIMER: return "Set timer " + arg;
                case ALARM: return "Set alarm " + arg;
                case DIAL: return "Prepare call to " + arg;
                case FLASHLIGHT: return "Flashlight " + arg;
                case VOLUME: return "Volume " + arg;
                case NOTE: return NotesLogic.redactedDescription(arg);
                case TOOLPACK: return ToolPackLogic.redactedDescription(arg);
                case ROUTINE: return RoutineLogic.redactedDescription(arg);
                case ANNOTATE: return arg.isEmpty()
                        ? "Clear on-screen highlight"
                        : "Highlight '" + AnnotationLogic.safeLabel(arg)
                                + "' on screen (no tap)";
                case VISION_QA: return "Answer question about screen "
                        + "(read-only, no tap)";
                case FAST: return "Fast path: " + arg;
                case HEALTH: return "Self-diagnosis (read-only)";
                case APP_SEARCH: return AppSearchLogic.redactedDescription(arg);
                case PREFERENCE: return CustomLogic.redactedDescription(arg);
                case TOOL: return "Local tool (" + LocalTools.toolName(arg)
                        + "): " + (arg.length() > 60
                            ? arg.substring(0, 60) + "…" : arg);
                default: return kind.name().toLowerCase(Locale.ROOT).replace('_', ' ');
            }
        }
    }

    public static List<Step> parse(String command) {
        List<Step> out = new ArrayList<>();
        if (command == null) return out;
        String c = command.trim();
        // Notes/reminders are single steps: their text is data, so a
        // "then" inside a note must never become a second command.
        String unwaked = WakeLogic.stripWakePrefix(c, WakeLogic.DEFAULT_PHRASE);
        // Routines are single steps too: the steps text after the colon
        // is data to save, never commands to run now. Checked before
        // notes so "create routine x: note that ..." is not captured
        // as a note ("note that create routine ..." still is a note:
        // routine patterns are anchored to their own verbs).
        if (RoutineLogic.parse(unwaked != null ? unwaked : c) != null) {
            out.add(new Step(Kind.ROUTINE, unwaked != null ? unwaked : c, c));
            return out;
        }
        if (NotesLogic.parse(unwaked != null ? unwaked : c) != null) {
            out.add(new Step(Kind.NOTE, unwaked != null ? unwaked : c, c));
            return out;
        }
        // Arabic notes/reminders likewise: single step, text is data.
        Step arNote = ArabicLogic.noteStep(unwaked != null ? unwaked : c);
        if (arNote != null) { out.add(arNote); return out; }
        // Tool-pack commands are single steps: a lookup query is data,
        // so a "then" inside it must never become a second command.
        // Standing preferences are single steps too: the preference
        // text is data to save, never a command to run now. Checked
        // after notes so "note that my preference is ..." stays a note.
        if (CustomLogic.parse(unwaked != null ? unwaked : c) != null) {
            out.add(new Step(Kind.PREFERENCE,
                    unwaked != null ? unwaked : c, c));
            return out;
        }
        if (ToolPackLogic.parseCommand(unwaked != null ? unwaked : c) != null) {
            out.add(new Step(Kind.TOOLPACK, unwaked != null ? unwaked : c, c));
            return out;
        }
        // Split multi-step: "open X then tap Y and then scroll down".
        // Also split natural follow-ups that used to be swallowed into an
        // app name: "Open Muse app on my android here, tell it how can i
        // access..." / "open WhatsApp and tell it hello" / "open X, ask it Y".
        // The follow-up becomes its own step (rules if it parses as one,
        // otherwise the local model) instead of part of the app name.
        String[] parts = c.split("(?i)\\s+(?:and\\s+then|then)\\s+"
                + "|\\s+(?:ثم|وبعدين|بعدها)\\s+"
                + "|\\s*,\\s*(?=(?:tell|ask|say|type|tap|click|press|scroll|"
                + "swipe|send|message|reply|search|find|go|play|call)\\b)"
                + "|\\s+and\\s+(?=(?:tell|ask|say)\\s+(?:it|him|her|them)\\b)");
        for (String part : parts) {
            Step s = parseOne(part.trim());
            if (s != null) out.add(s);
        }
        return out;
    }

    /** Strip filler around an app name: "the Muse app on my android here
     *  please" -> "Muse". Only trailing/leading filler is removed, so real
     *  names containing these words mid-name are untouched as far as
     *  possible; AgentEngine additionally matches against installed labels. */
    public static String stripAppFiller(String name) {
        if (name == null) return "";
        String n = name.trim().replaceAll("[.!?,;]+$", "").trim();
        String l = n.toLowerCase(Locale.ROOT);
        if (l.startsWith("the ")) { n = n.substring(4).trim(); l = n.toLowerCase(Locale.ROOT); }
        String[] tails = {" on my android phone", " on my android",
                " on my phone", " on this phone", " on the phone",
                " application", " app", " here", " please", " for me",
                " now"};
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String t : tails) {
                if (l.endsWith(t) && n.length() > t.length()) {
                    n = n.substring(0, n.length() - t.length()).trim()
                            .replaceAll("[.!?,;]+$", "").trim();
                    l = n.toLowerCase(Locale.ROOT);
                    changed = true;
                }
            }
        }
        return n;
    }

    /** Result of matching an "open <...>" phrase against installed labels. */
    public static final class AppMatch {
        public final String label;       // matched installed label, or null
        public final String remainder;   // follow-up instruction, may be ""
        public final List<String> suggestions; // when label == null
        AppMatch(String label, String remainder, List<String> suggestions) {
            this.label = label; this.remainder = remainder;
            this.suggestions = suggestions;
        }
    }

    private static String normApp(String s) {
        // Keep Arabic letters (normalized) so Arabic-labelled apps
        // match Arabic commands; Latin behaviour unchanged.
        return s == null ? "" : ArabicLogic.normalize(s)
                .replaceAll("[^a-z0-9\u0600-\u06FF ]+", " ")
                .replaceAll("\\s+", " ").trim();
    }

    /** Match the app named at the START of {@code query} against installed
     *  labels (exact label prefix first, longest such label so "Google
     *  Maps" beats "Google"; then fuzzy: label words are a prefix of the
     *  query words allowing small typos / joined words like "whats app").
     *  Anything after the app name is returned as the follow-up remainder
     *  with filler stripped — never treated as part of the app name.
     *  Pure logic, unit-tested; AgentEngine maps label -> package. */
    public static AppMatch resolveOpenApp(String query, List<String> labels) {
        // NOTE: do not strip filler here — "whats app" must still be able
        // to fuzzy-match WhatsApp; remainderAfter() removes filler that
        // followed a matched app name.
        String q = query == null ? "" : query.trim()
                .replaceAll("[.!?]+$", "").trim();
        String[] qWords = normApp(q).isEmpty()
                ? new String[0] : normApp(q).split(" ");
        String best = null; int bestWords = -1;
        // 1) Exact label prefix (word-boundary).
        for (String label : labels) {
            String nl = normApp(label);
            if (nl.isEmpty()) continue;
            String[] lw = nl.split(" ");
            if (lw.length > qWords.length) continue;
            boolean ok = true;
            for (int i = 0; i < lw.length; i++)
                if (!lw[i].equals(qWords[i])) { ok = false; break; }
            if (ok && lw.length > bestWords) { best = label; bestWords = lw.length; }
        }
        if (best != null) return new AppMatch(best, remainderAfter(q, bestWords), null);
        // 2) Fuzzy prefix: joined-words equality ("whats app" -> WhatsApp)
        //    or per-word edit distance <=1 for words of length >=4.
        String bestFuzzy = null; int bestFuzzyWords = -1; int bestFuzzyScore = -1;
        for (String label : labels) {
            String nl = normApp(label);
            if (nl.isEmpty()) continue;
            String[] lw = nl.split(" ");
            for (int take = 1; take <= Math.min(qWords.length, lw.length + 1); take++) {
                StringBuilder joined = new StringBuilder();
                for (int i = 0; i < take; i++) joined.append(qWords[i]);
                int score = -1;
                if (joined.toString().equals(nl.replace(" ", ""))) score = 3;
                else if (take == lw.length) {
                    boolean ok = true;
                    for (int i = 0; i < lw.length; i++) {
                        if (lw[i].equals(qWords[i])) continue;
                        if (lw[i].length() >= 4 && editDistance(lw[i], qWords[i]) <= 1)
                            continue;
                        ok = false; break;
                    }
                    if (ok) score = 2;
                }
                if (score > bestFuzzyScore
                        || (score == bestFuzzyScore && take > bestFuzzyWords)) {
                    if (score >= 0) {
                        bestFuzzy = label; bestFuzzyWords = take;
                        bestFuzzyScore = score;
                    }
                }
            }
        }
        if (bestFuzzy != null)
            return new AppMatch(bestFuzzy, remainderAfter(q, bestFuzzyWords), null);
        // 2b) Unique prefix completion: the parser strips a trailing
        // " app", so "open whats app" arrives as "whats" -> WhatsApp.
        if (qWords.length >= 1 && qWords[0].length() >= 4) {
            String only = null; int count = 0;
            for (String label : labels) {
                String nl = normApp(label).replace(" ", "");
                if (nl.startsWith(qWords[0])
                        && nl.length() - qWords[0].length() <= 3) {
                    only = label; count++;
                }
            }
            if (count == 1)
                return new AppMatch(only, remainderAfter(q, 1), null);
        }
        // 3) No match: suggestions from first word similarity / containment.
        List<String> sugg = new ArrayList<>();
        if (qWords.length > 0) {
            for (String label : labels) {
                String nl = normApp(label);
                if (nl.isEmpty()) continue;
                String first = nl.split(" ")[0];
                if (nl.contains(qWords[0]) || qWords[0].contains(first)
                        || (first.length() >= 4
                            && editDistance(first, qWords[0]) <= 2))
                    if (!sugg.contains(label)) sugg.add(label);
                if (sugg.size() >= 5) break;
            }
        }
        return new AppMatch(null, "", sugg);
    }

    /** Original-text remainder after consuming {@code words} leading words,
     *  with leading connectors/filler removed ("app on my android here,
     *  tell it X" -> "tell it X"; "and then scroll" -> "scroll"). */
    private static String remainderAfter(String q, int words) {
        String rest = q.trim();
        for (int i = 0; i < words && !rest.isEmpty(); i++) {
            int sp = rest.indexOf(' ');
            rest = sp < 0 ? "" : rest.substring(sp + 1).trim();
        }
        // Drop leading punctuation/connectors, then filler-only prefixes.
        rest = rest.replaceAll("^[,.!?;:\\-]+\\s*", "");
        String l = rest.toLowerCase(Locale.ROOT);
        String[] lead = {"and then ", "then ", "and ", "please "};
        for (String pre : lead)
            if (l.startsWith(pre)) {
                rest = rest.substring(pre.length()).trim();
                l = rest.toLowerCase(Locale.ROOT);
            }
        // Filler that belonged to the app phrase, e.g. "app on my android
        // here, tell it ..." — only strip if a real follow-up follows it.
        String[] fillerLead = {"app on my android here", "app on my phone here",
                "app on my android", "app on my phone", "application here",
                "app here", "on my android here", "on my phone here",
                "on my android", "on my phone", "app", "application", "here"};
        for (String f : fillerLead) {
            if (l.equals(f)) return "";
            if (l.startsWith(f + " ") || l.startsWith(f + ",")) {
                String after = rest.substring(f.length())
                        .replaceAll("^[,.!?;:\\-]+\\s*", "").trim();
                if (!after.isEmpty()) { rest = after; break; }
                return "";
            }
        }
        return rest.trim();
    }

    static int editDistance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1),
                        prev[j - 1] + cost);
            }
            prev = cur;
        }
        return prev[b.length()];
    }

    private static Step parseOne(String raw) {
        if (raw.isEmpty()) return null;
        // Wake phrase: "Agent, open Camera" / "hey agent calculate 2+2"
        // runs the command after the phrase (same safety gates). A bare
        // "Agent" is answered by the local tools, never the model.
        String afterWake = WakeLogic.stripWakePrefix(
                raw, WakeLogic.DEFAULT_PHRASE);
        if (afterWake != null) {
            if (afterWake.isEmpty())
                return new Step(Kind.TOOL, raw, raw);
            raw = afterWake;
        }
        // Self-diagnosis ("doctor" / "are you working" / Arabic):
        // read-only, foreground-independent, never the model.
        if (HealthLogic.isHealthCommand(raw))
            return new Step(Kind.HEALTH, raw, raw);
        // App inventory ("do I have WhatsApp?", "list my apps",
        // Arabic equivalents): read-only, foreground-independent,
        // never opens anything. Checked before the FAST in-app
        // search pattern, which would otherwise swallow
        // "search apps for X"; plain "search X" still goes FAST.
        if (AppSearchLogic.parse(raw) != null)
            return new Step(Kind.APP_SEARCH, raw, raw);
        // Screen Q&A ("where am i", "what can I tap", "summarize
        // this", Arabic equivalents): instant deterministic read,
        // still hard-deny checked for the foreground app in engine.
        String qa = ConversationLogic.screenQaMode(raw);
        if (qa != null) return new Step(Kind.READ_SCREEN, qa, raw);
        // Teach mode: "show me where NFC is" circles it, never taps.
        // Operates/reads the screen, so hard-deny foreground applies.
        AnnotationLogic.Intent ann = AnnotationLogic.parse(raw);
        if (ann != null) return new Step(Kind.ANNOTATE,
                ann.action == AnnotationLogic.Action.CLEAR ? "" : ann.query,
                raw);
        // Vision screen Q&A ("what's the cheapest ramen on this
        // menu?", "what does this photo show?", Arabic equivalents):
        // read-only, operates/reads the screen so hard-deny foreground
        // applies; secret questions are captured only to refuse them.
        if (VisionQaLogic.parse(raw) != null)
            return new Step(Kind.VISION_QA, raw, raw);
        // Arabic deterministic commands (same steps/gates as English).
        Step ar = ArabicLogic.parse(raw);
        if (ar != null) return ar;
        String l = raw.toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", "").trim();
        if (l.equals("stop") || l.equals("cancel") || l.equals("abort"))
            return new Step(Kind.STOP, "", raw);
        if (l.equals("back") || l.equals("go back")) return new Step(Kind.BACK, "", raw);
        if (l.equals("home") || l.equals("go home")) return new Step(Kind.HOME, "", raw);
        if (l.contains("recents") || l.contains("recent apps"))
            return new Step(Kind.RECENTS, "", raw);
// ---- Deterministic fast paths (Skydive/Paolo level: most
        // common tasks never touch the model). Intents + tree only.
        // Checked before open/tap so "open bluetooth settings" is a
        // settings deep-link, not an app named "bluetooth settings".
        Step fast = parseFast(raw, l);
        if (fast != null) return fast;
        if (l.startsWith("open ") || l.startsWith("launch ") || l.startsWith("start "))
            return new Step(Kind.OPEN_APP,
                    stripAppFiller(raw.substring(raw.indexOf(' ') + 1).trim()), raw);
        if (l.startsWith("tell it ") || l.startsWith("ask it ")
                || l.startsWith("say to it ")) {
            // Follow-up instruction for the just-opened app: hand the actual
            // request (without "tell it") to rules/model.
            int words = l.startsWith("say to it ") ? 3 : 2;
            String rest = raw.trim();
            for (int i = 0; i < words; i++) {
                int sp = rest.indexOf(' ');
                rest = sp < 0 ? "" : rest.substring(sp + 1).trim();
            }
            return new Step(Kind.UNKNOWN, rest, raw);
        }
        if (l.startsWith("tap ") || l.startsWith("click ") || l.startsWith("press "))
            return new Step(Kind.TAP_TEXT, raw.substring(raw.indexOf(' ') + 1).trim(), raw);
        if (l.startsWith("type ") || l.startsWith("write ") || l.startsWith("enter "))
            return new Step(Kind.TYPE_TEXT, raw.substring(raw.indexOf(' ') + 1).trim(), raw);
        if (l.startsWith("scroll")) {
            String dir = l.contains("up") ? "up" : l.contains("left") ? "left"
                    : l.contains("right") ? "right" : "down";
            return new Step(Kind.SCROLL, dir, raw);
        }
        if (l.startsWith("swipe")) {
            String dir = l.contains("up") ? "up" : l.contains("left") ? "left"
                    : l.contains("right") ? "right" : "down";
            return new Step(Kind.SWIPE, dir, raw);
        }
        if (l.startsWith("wait")) return new Step(Kind.WAIT, l.replaceAll("\\D", ""), raw);
        if (l.contains("what's on screen") || l.contains("what is on screen")
                || l.contains("read screen") || l.contains("read the screen")
                || l.contains("describe screen"))
            return new Step(Kind.READ_SCREEN, "", raw);
        if (l.contains("flashlight") || l.contains("torch"))
            return new Step(Kind.FLASHLIGHT, l.contains("off") ? "off" : "on", raw);
        if (l.contains("volume"))
            return new Step(Kind.VOLUME, l.contains("down") ? "down"
                    : l.contains("mute") ? "mute" : "up", raw);
        if (l.contains("battery")) return new Step(Kind.BATTERY, "", raw);
        if (l.contains("what time") || l.equals("time") || l.contains("what's the time"))
            return new Step(Kind.TIME, "", raw);
        if (l.contains("timer")) return new Step(Kind.TIMER, l, raw);
        if (l.contains("alarm")) return new Step(Kind.ALARM, l, raw);
        if (l.startsWith("call ") || l.startsWith("dial "))
            return new Step(Kind.DIAL, raw.substring(raw.indexOf(' ') + 1).trim(), raw);
        // Built-in offline tools (calculator/converter/…) — instant,
        // deterministic, no model, no network. Checked last so device
        // commands above always win.
        if (LocalTools.looksLikeTool(raw))
            return new Step(Kind.TOOL, raw, raw);
        return new Step(Kind.UNKNOWN, raw, raw);
    }

    /** Deterministic fast paths. arg is "type:payload". Returns null
     *  when no pattern matches (model loop then handles it). */
    static Step parseFast(String raw, String l) {
        java.util.regex.Matcher m;
        // Maps search / directions (geo intent, no model, no tapping).
        m = java.util.regex.Pattern.compile(
            "^(?:open (?:google )?maps (?:and )?(?:search(?: for)?|find) )(.+)$")
            .matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "maps:" + raw.substring(raw.length() - m.group(1).length()).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^(?:directions to|navigate to|route to|take me to|drive to) (.+)$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "directions:" + raw.substring(raw.length() - m.group(1).length()).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^(?:show|find|search for) (.+?) on (?:the )?map$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "maps:" + raw.substring(raw.toLowerCase(Locale.ROOT)
                        .indexOf(m.group(1)),
                        raw.toLowerCase(Locale.ROOT).indexOf(m.group(1))
                        + m.group(1).length()).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^nearest (.+)$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "maps:" + m.group(1).trim() + " near me", raw);
        m = java.util.regex.Pattern.compile(
            "^(?:find |search for |look for |show me )?(.+?) (?:near me|nearby|on maps|in maps|on google maps)$")
            .matcher(l);
        if (m.matches() && !m.group(1).contains("note"))
            return new Step(Kind.FAST,
                "maps:" + m.group(1).trim() + " near me", raw);
        // Settings deep-links + toggles Android won't let apps flip
        // silently: open the exact panel (one tap for the user),
        // never a model wander through Settings.
        m = java.util.regex.Pattern.compile(
            "^(?:open |go to )?(wi-?fi|bluetooth|nfc|display|sound|battery|"
            + "airplane mode|mobile data|hotspot|do not disturb|"
            + "accessibility|location|apps|notifications|privacy|storage|"
            + "brightness|volume) settings$")
            .matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "settings:" + settingsKey(m.group(1)), raw);
        m = java.util.regex.Pattern.compile(
            "^turn (?:on|off) (wi-?fi|bluetooth|nfc|airplane mode|"
            + "do not disturb|hotspot|mobile data|location)$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "settings:" + settingsKey(m.group(1)), raw);
        m = java.util.regex.Pattern.compile(
            "^(wi-?fi|bluetooth|nfc|airplane mode|hotspot|mobile data|"
            + "location) (?:on|off)$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "settings:" + settingsKey(m.group(1)), raw);
        // "open Settings" stays OPEN_APP (gated, CI chains rely on
        // the two-step confirm before operating Settings).
        if (l.equals("settings") || l.equals("go to settings"))
            return new Step(Kind.FAST, "settings:main", raw);
        // WhatsApp: open the chat (search + tap result), NEVER send.
        m = java.util.regex.Pattern.compile(
            "^(?:open )?whatsapp (?:and )?(?:chat with|message|text) (.+)$")
            .matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "whatsapp:" + raw.substring(raw.length() - m.group(1).length()).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^(?:open )?(?:whatsapp )?chat with (.+)$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "whatsapp:" + raw.substring(raw.length() - m.group(1).length()).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^(?:message|text) (.+?) on whatsapp$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "whatsapp:" + raw.substring(
                        raw.toLowerCase(Locale.ROOT)
                           .indexOf(m.group(1)),
                        raw.toLowerCase(Locale.ROOT)
                           .indexOf(m.group(1)) + m.group(1).length())
                        .trim(), raw);
        // YouTube: search intent + optional play first result.
        m = java.util.regex.Pattern.compile(
            "^(?:open youtube (?:and )?(?:search(?: for)?|find|play) )(.+)$")
            .matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                (l.contains("play") ? "youtube-play:" : "youtube:")
                + raw.substring(raw.length() - m.group(1).length()).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^(?:search youtube for|youtube search(?: for)?) (.+)$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "youtube:" + raw.substring(raw.length() - m.group(1).length()).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^play (.+?) on youtube$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "youtube-play:" + raw.substring(5,
                        raw.toLowerCase(Locale.ROOT).lastIndexOf(" on youtube")).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^(?:search for|find) (.+?) on youtube$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "youtube:" + m.group(1).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^watch (.+?) on youtube$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "youtube-play:" + raw.substring(6,
                        raw.toLowerCase(Locale.ROOT)
                           .lastIndexOf(" on youtube")).trim(), raw);
        m = java.util.regex.Pattern.compile(
            "^youtube (.+)$").matcher(l);
        if (m.matches()) return new Step(Kind.FAST,
                "youtube:" + raw.substring(8).trim(), raw);
        // Media keys + screenshot (device intents).
        if (l.matches("^(play|resume)( music| song| media| playback)?$"))
            return new Step(Kind.FAST, "media:play", raw);
        if (l.matches("^pause( music| song| media| playback)?$"))
            return new Step(Kind.FAST, "media:pause", raw);
        if (l.matches("^next (song|track)$"))
            return new Step(Kind.FAST, "media:next", raw);
        if (l.matches("^(previous|last) (song|track)$"))
            return new Step(Kind.FAST, "media:prev", raw);
        if (l.matches("^take (a )?screenshot$"))
            return new Step(Kind.FAST, "screenshot:", raw);
        // In-app search: tap the app's own search field, type query.
        m = java.util.regex.Pattern.compile(
            "^(?:search for|search|find) (.+)$").matcher(l);
        if (m.matches() && m.group(1).length() >= 2
                && !m.group(1).startsWith("note"))
            return new Step(Kind.FAST,
                "search:" + raw.substring(raw.length() - m.group(1).length()).trim(), raw);
        return null;
    }

    static String settingsKey(String name) {
        String k = name.replace("-", "").replace(" ", "");
        if (k.equals("brightness")) return "display";
        if (k.equals("volume")) return "sound";
        return k;
    }
}
