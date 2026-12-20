package com.abdul.localagent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** App search / phone knowledge ("do I have WhatsApp?", "list my
 *  apps", "how many apps do I have?", Arabic equivalents) — pure
 *  logic, unit-tested.
 *
 *  Deterministic and read-only: it answers from the launcher-visible
 *  app labels AgentEngine already caches for "open X" (no new
 *  permission, no model, no network, works with accessibility off
 *  and from any foreground app). It NEVER opens the app it finds —
 *  it tells the user the exact "open <name>" command, which then
 *  passes the normal hard-deny gate (so searching for a banking app
 *  is allowed, opening/operating it is still refused).
 *
 *  Privacy: the query and the app names in the answer are the user's
 *  own data, so Logs get counts only (see redactedDescription /
 *  logSummary) — an app inventory must not accumulate in Logs.
 *  Anchored patterns only: "find restaurants near me" (Maps fast
 *  path), "search for shoes" (in-app search), "do I have to delete
 *  this" and "is it installed yet" are NOT captured. A query bundled
 *  with a risky action ("do I have X and delete it") is not captured
 *  either, so the action is never silently dropped. */
public final class AppSearchLogic {
    private AppSearchLogic() {}

    public enum Action { SEARCH, LIST, COUNT }

    public static final class Intent {
        public final Action action;
        public final String query;   // SEARCH only, else ""
        public final boolean arabic;
        Intent(Action a, String q, boolean ar) {
            action = a; query = q; arabic = ar;
        }
    }

    static final int MAX_QUERY = 60;
    static final int MAX_RESULTS = 8;
    static final int MAX_LIST = 30;

    /** Parse a command, or null if it is not an app-search request. */
    public static Intent parse(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 200) return null;
        Intent en = parseEnglish(trimmed);
        if (en != null) return en;
        return parseArabic(trimmed);
    }

    private static Intent parseEnglish(String raw) {
        String l = raw.toLowerCase(Locale.ROOT).replace('\u2019', '\'')
                .replaceAll("[.!?]+$", "").trim()
                .replaceAll("\\s+", " ");
        switch (l) {
            case "list apps": case "list my apps": case "show apps":
            case "show my apps": case "show installed apps":
            case "list installed apps": case "what apps do i have":
            case "which apps do i have": case "what apps are installed":
            case "which apps are installed": case "my apps":
            case "apps on my phone": case "what apps are on my phone":
                return new Intent(Action.LIST, "", false);
            case "how many apps do i have": case "how many apps":
            case "how many apps are installed":
            case "how many apps on my phone":
            case "how many apps are on my phone":
                return new Intent(Action.COUNT, "", false);
            default:
                break;
        }
        // "is <x> installed" / "is the <x> app installed"
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "^is (?:the )?(.+?)(?: app)? installed$").matcher(l);
        if (m.matches()) return search(m.group(1), raw, false);
        // "do i have <x>" / "have i got <x>" — but not "do i have to …"
        m = java.util.regex.Pattern.compile(
                "^(?:do i have|have i got) (?:the )?(?:app )?(.+?)(?: app)?$")
                .matcher(l);
        if (m.matches() && !m.group(1).startsWith("to "))
            return search(m.group(1), raw, false);
        // Explicit app search verbs. Plain "find/search <x>" stays the
        // in-app/Maps fast path — the word "app(s)" must be present.
        m = java.util.regex.Pattern.compile(
                "^(?:find|search|look for|search for) (?:the )?"
                + "(?:app |apps for |my apps for |installed apps for )(.+)$")
                .matcher(l);
        if (m.matches()) return search(m.group(1), raw, false);
        m = java.util.regex.Pattern.compile(
                "^(?:search|look in|check) my apps for (.+)$").matcher(l);
        if (m.matches()) return search(m.group(1), raw, false);
        // "find <x> app" (trailing app makes intent explicit)
        m = java.util.regex.Pattern.compile(
                "^(?:find|look for) (.+?) app$").matcher(l);
        if (m.matches()) return search(m.group(1), raw, false);
        return null;
    }

    private static Intent parseArabic(String raw) {
        // Matched on the normalized form (ة→ه, ى→ي, إ→ا, diacritics
        // stripped); the query keeps that normalized spelling, which
        // is also how labels are compared, so matching still works.
        String n = ArabicLogic.normalize(raw).trim()
                .replaceAll("[.!?؟]+$", "").trim()
                .replaceAll("\\s+", " ");
        switch (n) {
            case "اعرض تطبيقاتي": case "عرض التطبيقات":
            case "قائمه التطبيقات": case "وش التطبيقات عندي":
            case "ايش التطبيقات عندي": case "تطبيقاتي":
            case "ما هي التطبيقات المثبته":
                return new Intent(Action.LIST, "", true);
            case "كم تطبيق عندي": case "كم عدد التطبيقات":
            case "كم تطبيق مثبت": case "كم عندي تطبيق":
                return new Intent(Action.COUNT, "", true);
            default:
                break;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "^(?:هل عندي|عندي تطبيق|هل لدي) (?:تطبيق )?(.+)$")
                .matcher(n);
        if (m.matches()) return search(m.group(1), null, true);
        // "تطبيق" must be explicit: bare "ابحث عن X" is a general /
        // in-app search, not an app-inventory question.
        m = java.util.regex.Pattern.compile(
                "^(?:ابحث عن تطبيق|دور على تطبيق|ابحث في تطبيقاتي عن) "
                + "(.+)$").matcher(n);
        if (m.matches()) return search(m.group(1), null, true);
        m = java.util.regex.Pattern.compile(
                "^هل (?:تطبيق )?(.+?) مثبت$").matcher(n);
        if (m.matches()) return search(m.group(1), null, true);
        return null;
    }

    /** Validate a candidate query; null intent = not captured. The
     *  display query keeps the user's original casing when available. */
    private static Intent search(String qLower, String raw, boolean arabic) {
        String q = qLower == null ? "" : qLower.trim()
                .replaceAll("[.!?؟,;]+$", "").trim();
        if (q.isEmpty() || q.length() > MAX_QUERY) return null;
        String nq = norm(q);
        if (nq.isEmpty()) return null;
        // Pronouns / filler are not app names ("is it installed").
        switch (nq) {
            case "it": case "that": case "this": case "them": case "one":
            case "any": case "anything": case "app": case "apps":
            case "the": case "a": case "an":
                return null;
            default:
                break;
        }
        // Bundled action ("do I have X and delete it", "find app X then
        // open it"): refuse capture so the action goes through the
        // normal gated parser instead of being silently dropped.
        for (String w : nq.split(" ")) {
            switch (w) {
                case "delete": case "send": case "pay": case "open":
                case "tap": case "uninstall": case "remove":
                case "احذف": case "ارسل": case "ادفع": case "افتح":
                    return null;
                default:
                    break;
            }
        }
        if (!arabic && raw != null) {
            // Recover original casing: find the query words in raw.
            String orig = recoverCase(raw, q);
            if (orig != null) q = orig;
        }
        return new Intent(Action.SEARCH, q, arabic);
    }

    private static String recoverCase(String raw, String qLower) {
        String r = raw.replaceAll("[.!?]+$", "").trim();
        int idx = r.toLowerCase(Locale.ROOT).indexOf(qLower);
        if (idx < 0) return null;
        return r.substring(idx, idx + qLower.length()).trim();
    }

    /** Label/query normalization: Arabic-normalized, punctuation to
     *  space, same rules as CommandParser's app matching. */
    static String norm(String s) {
        return s == null ? "" : ArabicLogic.normalize(s)
                .replaceAll("[^a-z0-9\u0600-\u06FF ]+", " ")
                .replaceAll("\\s+", " ").trim();
    }

    /** Ranked matches for a query over installed labels. Also tries
     *  the English alias of an Arabic name (واتساب → WhatsApp) when
     *  {@code aliasQuery} is given. Best score first, then A–Z. */
    public static List<String> matches(String query, String aliasQuery,
                                       List<String> labels) {
        List<String[]> scored = new ArrayList<>(); // [label, score]
        if (labels == null) return new ArrayList<>();
        for (String label : labels) {
            if (label == null || label.trim().isEmpty()) continue;
            int sc = score(query, label);
            if (aliasQuery != null && !aliasQuery.isEmpty())
                sc = Math.max(sc, score(aliasQuery, label));
            if (sc >= 40) scored.add(new String[]{label, String.valueOf(sc)});
        }
        Collections.sort(scored, (a, b) -> {
            int d = Integer.compare(Integer.parseInt(b[1]),
                    Integer.parseInt(a[1]));
            return d != 0 ? d : a[0].compareToIgnoreCase(b[0]);
        });
        List<String> out = new ArrayList<>();
        for (String[] s : scored) {
            if (!out.contains(s[0])) out.add(s[0]);
            if (out.size() >= MAX_RESULTS) break;
        }
        return out;
    }

    static int score(String query, String label) {
        String q = norm(query), l = norm(label);
        if (q.isEmpty() || l.isEmpty()) return 0;
        if (q.equals(l)) return 100;
        String qj = q.replace(" ", ""), lj = l.replace(" ", "");
        if (qj.equals(lj)) return 95;               // "whats app"
        if (l.startsWith(q + " ") || lj.startsWith(qj)) return 80;
        for (String w : l.split(" "))
            if (w.startsWith(q) && q.length() >= 3) return 75;
        if (l.contains(q) || lj.contains(qj)) return 60;
        // All query words appear in the label (any order).
        boolean all = true;
        for (String w : q.split(" "))
            if (!l.contains(w)) { all = false; break; }
        if (all && q.contains(" ")) return 55;
        // Small typos on the joined form ("whatsap", "telgram").
        if (qj.length() >= 5 && lj.length() >= 5
                && Math.abs(qj.length() - lj.length()) <= 2
                && CommandParser.editDistance(qj, lj) <= 2) return 40;
        return 0;
    }

    /** User-facing answer. {@code labels} = launcher-visible apps. */
    public static String render(Intent in, List<String> labels,
                                String aliasQuery) {
        List<String> all = labels == null
                ? new ArrayList<>() : new ArrayList<>(labels);
        Collections.sort(all, String.CASE_INSENSITIVE_ORDER);
        boolean ar = in != null && in.arabic;
        if (in == null) return ar ? "ما فهمت طلب البحث عن التطبيقات."
                : "I didn't understand that app search.";
        switch (in.action) {
            case COUNT:
                return ar
                    ? "عندك " + all.size() + " تطبيق ظاهر في الشاشة "
                      + "الرئيسية. قل «اعرض تطبيقاتي» أو «هل عندي "
                      + "واتساب؟»."
                    : "You have " + all.size() + " launchable apps "
                      + "installed. Say “list my apps” or “do I have "
                      + "WhatsApp?”.";
            case LIST: {
                if (all.isEmpty())
                    return ar ? "ما قدرت أقرأ قائمة التطبيقات."
                              : "I couldn't read the app list.";
                List<String> head = all.subList(0,
                        Math.min(MAX_LIST, all.size()));
                String more = all.size() > MAX_LIST
                        ? (ar ? " … و" + (all.size() - MAX_LIST)
                                + " تطبيق ثاني."
                              : " … and " + (all.size() - MAX_LIST)
                                + " more.")
                        : ".";
                return (ar ? "عندك " + all.size() + " تطبيق: "
                           : "Your " + all.size() + " apps: ")
                        + String.join(" · ", head) + more
                        + (ar ? " قل «هل عندي …؟» للبحث عن تطبيق معين."
                              : " Say “do I have …?” to check one app.");
            }
            default: { // SEARCH
                List<String> hit = matches(in.query, aliasQuery, all);
                if (hit.isEmpty())
                    return ar
                        ? "ما لقيت تطبيقًا باسم «" + in.query
                          + "» على جوالك. جرّب اسمًا أقصر، أو قل "
                          + "«اعرض تطبيقاتي»."
                        : "No app matching “" + in.query + "” on this "
                          + "phone. Try a shorter name, or say “list "
                          + "my apps”.";
                String best = hit.get(0);
                boolean exact = score(in.query, best) >= 95
                        || (aliasQuery != null
                            && score(aliasQuery, best) >= 95);
                StringBuilder b = new StringBuilder();
                if (ar) {
                    b.append(exact ? "نعم، عندك «" : "أقرب تطبيق: «")
                     .append(best).append("».");
                    if (hit.size() > 1)
                        b.append(" تطبيقات مشابهة: ")
                         .append(String.join(" · ",
                                 hit.subList(1, hit.size()))).append(".");
                    b.append(" قل «افتح ").append(best)
                     .append("» لفتحه — ما فتحته بنفسي.");
                } else {
                    b.append(exact ? "Yes — “" : "Closest match: “")
                     .append(best).append("” is installed.");
                    if (hit.size() > 1)
                        b.append(" Also matching: ")
                         .append(String.join(" · ",
                                 hit.subList(1, hit.size()))).append(".");
                    b.append(" Say “open ").append(best)
                     .append("” and I'll open it — I haven't opened "
                             + "anything yet.");
                }
                return b.toString();
            }
        }
    }

    /** Logs-safe description: action only, never the query/names. */
    public static String redactedDescription(String command) {
        Intent in = parse(command);
        if (in == null) return "App search (read-only)";
        switch (in.action) {
            case LIST: return "List installed apps (names not logged)";
            case COUNT: return "Count installed apps";
            default: return "Search installed apps (query not logged)";
        }
    }

    /** Logs-safe outcome: counts only. */
    public static String logSummary(Intent in, int totalApps,
                                    int matchCount) {
        if (in == null) return "app search: unrecognized";
        return "app search " + in.action.name().toLowerCase(Locale.ROOT)
                + ": " + totalApps + " apps, " + matchCount + " match(es)";
    }
}
