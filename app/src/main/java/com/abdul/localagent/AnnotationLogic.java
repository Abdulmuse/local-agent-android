package com.abdul.localagent;

import java.util.Locale;

/** On-screen annotation / teach mode (pure logic, unit-tested).
 *  "show me where NFC is" / "circle Wi-Fi" / "وريني وين الواي فاي"
 *  draws a ring around the matching control WITHOUT tapping it —
 *  the Skydive/Paolo signature move, done locally from the
 *  accessibility tree. "clear highlight" removes it; it also
 *  auto-hides (DURATION_MS), on app change, and over hard-denied
 *  apps (enforced in FloatingBubble/AgentEngine). The query is data:
 *  asking where "Delete" is must not need confirmation (nothing is
 *  tapped), but sensitive targets (banking/password/OTP labels,
 *  password fields, Local Agent's own controls) are refused in the
 *  engine, exactly like taps. */
public final class AnnotationLogic {
    private AnnotationLogic() {}

    public static final long DURATION_MS = 7000;
    public static final int MAX_QUERY = 80;

    public enum Action { SHOW, CLEAR }

    public static final class Intent {
        public final Action action;
        public final String query; // SHOW only, cleaned; "" for CLEAR
        Intent(Action a, String q) { action = a; query = q; }
    }

    /** Parse an annotation command, or null if it isn't one.
     *  Anchored patterns only, so ordinary commands ("show notes",
     *  "find a restaurant", "where am i") are never captured. */
    public static Intent parse(String command) {
        if (command == null) return null;
        String raw = command.trim().replaceAll("[.!?؟]+$", "").trim();
        if (raw.isEmpty() || raw.length() > 200) return null;
        String l = raw.toLowerCase(Locale.ROOT);
        String n = ArabicLogic.normalize(raw);

        // ---- clear ----
        if (l.equals("clear highlight") || l.equals("clear annotation")
                || l.equals("clear the highlight")
                || l.equals("hide highlight") || l.equals("hide the highlight")
                || l.equals("remove highlight") || l.equals("remove the circle")
                || l.equals("clear circle") || l.equals("hide annotation")
                || n.equals("امسح التحديد") || n.equals("اخف التحديد")
                || n.equals("أخف التحديد".replace("أ", "ا"))
                || n.equals("شيل التحديد") || n.equals("امسح الدائره")
                || n.equals("امسح الدائرة".replace("ة", "ه")))
            return new Intent(Action.CLEAR, "");

        // ---- English show ----
        String q = null;
        String[] prefixes = {
                "show me where ", "show where ", "where is ", "where's ",
                "highlight ", "circle ", "point to ", "point at ",
                "point out ", "locate ", "find on screen ",
                "show me the ", "show me "};
        for (String p : prefixes) {
            if (l.startsWith(p)) {
                // Bare "show me X" only when X is short and screen-ish,
                // so "show me how to cook rice" stays a model question.
                if ((p.equals("show me ") || p.equals("show me the "))
                        && !l.endsWith(" on screen")
                        && !l.endsWith(" on the screen")
                        && raw.substring(p.length()).trim()
                                .split("\\s+").length > 3)
                    return null;
                q = raw.substring(p.length()).trim();
                break;
            }
        }
        if (q == null && (l.endsWith(" on screen")
                || l.endsWith(" on the screen"))) {
            // "find Wi-Fi on screen" handled above via locate/find;
            // generic "<x> on screen" is not anchored enough.
            if (l.startsWith("find "))
                q = raw.substring(5).trim();
        }
        if (q != null) {
            q = cleanQuery(q);
            return q.isEmpty() ? null : new Intent(Action.SHOW, q);
        }

        // ---- Arabic show (match normalized, keep original words) ----
        String[] arPrefixes = {
                "وريني وين ", "وريني وين زر ", "وين زر ", "وين ",
                "اشر الي ", "أشر إلى ", "حدد ", "ضع دائره حول ",
                "ضع دائرة حول ", "علّم على ", "علم على "};
        for (String p : arPrefixes) {
            String np = ArabicLogic.normalize(p);
            if (n.startsWith(np)) {
                // Word count of the prefix maps onto the original.
                int words = np.trim().split("\\s+").length;
                String rest = restAfterWords(raw, words);
                // "حدد" alone is also "select"; require screen context
                // or a short target so dictation isn't captured.
                if (np.startsWith("حدد") && rest.split("\\s+").length > 3
                        && !n.contains("الشاشه"))
                    return null;
                rest = cleanQuery(rest);
                return rest.isEmpty() ? null
                        : new Intent(Action.SHOW, rest);
            }
        }
        return null;
    }

    private static String restAfterWords(String raw, int words) {
        String rest = raw.trim();
        for (int i = 0; i < words && !rest.isEmpty(); i++) {
            int sp = rest.indexOf(' ');
            rest = sp < 0 ? "" : rest.substring(sp + 1).trim();
        }
        return rest;
    }

    /** Strip filler that hurts tree matching: leading the/a, quotes,
     *  trailing "is / on screen / button / icon / option / please".
     *  Caps length; a query that is only filler becomes "". */
    public static String cleanQuery(String q) {
        if (q == null) return "";
        String s = q.trim().replaceAll("^[\"'“”]+|[\"'“”]+$", "").trim();
        String l = s.toLowerCase(Locale.ROOT);
        for (String lead : new String[]{"the ", "a ", "an "}) {
            if (l.startsWith(lead)) {
                s = s.substring(lead.length()).trim();
                l = s.toLowerCase(Locale.ROOT);
                break;
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String tail : new String[]{" on the screen",
                    " on screen", " please", " button", " icon",
                    " option", " is", "؟", "?"}) {
                if (l.endsWith(tail) && s.length() > tail.length()) {
                    s = s.substring(0, s.length() - tail.length()).trim();
                    l = s.toLowerCase(Locale.ROOT);
                    changed = true;
                }
            }
            // Arabic tails: على الشاشة / زر (leading handled in parse)
            String n = ArabicLogic.normalize(s);
            if (n.endsWith(" علي الشاشه") && s.length() > 12) {
                s = restAfterWordsReverse(s, 2);
                l = s.toLowerCase(Locale.ROOT);
                changed = true;
            }
        }
        if (s.length() > MAX_QUERY) s = s.substring(0, MAX_QUERY).trim();
        // Pure-filler / pronoun queries teach nothing.
        String ln = s.toLowerCase(Locale.ROOT);
        if (ln.equals("it") || ln.equals("that") || ln.equals("this")
                || ln.equals("there") || ln.equals("here"))
            return "";
        return s;
    }

    private static String restAfterWordsReverse(String s, int dropWords) {
        String[] w = s.trim().split("\\s+");
        if (w.length <= dropWords) return s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < w.length - dropWords; i++) {
            if (b.length() > 0) b.append(' ');
            b.append(w[i]);
        }
        return b.toString();
    }

    /** Pad + clamp element bounds to the screen, enforcing a minimum
     *  ring size so tiny icons are still visible. Returns
     *  {left, top, right, bottom} or null for degenerate bounds. */
    public static int[] paddedClamped(int left, int top, int right,
                                      int bottom, int screenW,
                                      int screenH, int pad, int minSize) {
        if (screenW <= 0 || screenH <= 0) return null;
        if (right <= left || bottom <= top) return null;
        int cx = (left + right) / 2, cy = (top + bottom) / 2;
        int w = Math.max(right - left + 2 * pad, minSize);
        int h = Math.max(bottom - top + 2 * pad, minSize);
        w = Math.min(w, screenW); h = Math.min(h, screenH);
        int l = Math.max(0, Math.min(cx - w / 2, screenW - w));
        int t = Math.max(0, Math.min(cy - h / 2, screenH - h));
        return new int[]{l, t, l + w, t + h};
    }

    /** Human position: "top-right" / "middle" / Arabic equivalents. */
    public static String position(int cx, int cy, int screenW,
                                  int screenH, boolean arabic) {
        if (screenW <= 0 || screenH <= 0) return arabic ? "الشاشة" : "screen";
        int col = cx * 3 / screenW; if (col > 2) col = 2; if (col < 0) col = 0;
        int row = cy * 3 / screenH; if (row > 2) row = 2; if (row < 0) row = 0;
        if (arabic) {
            String[] rows = {"أعلى", "وسط", "أسفل"};
            String[] cols = {"اليسار", "الوسط", "اليمين"};
            if (row == 1 && col == 1) return "وسط الشاشة";
            return rows[row] + " " + cols[col];
        }
        String[] rows = {"top", "middle", "bottom"};
        String[] cols = {"left", "center", "right"};
        if (row == 1 && col == 1) return "center";
        if (col == 1) return rows[row] + "-center";
        if (row == 1) return "middle-" + cols[col];
        return rows[row] + "-" + cols[col];
    }

    /** Label safe to draw/log: single line, long digit runs masked
     *  (codes/numbers never annotated), capped. */
    public static String safeLabel(String label) {
        if (label == null) return "";
        String s = label.replaceAll("\\s+", " ").trim()
                .replaceAll("\\d{5,}", "•••••");
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }
}
