package com.abdul.localagent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Active information-seeking for screen Q&A (the maintainer, 2026-12-20:
 *  "vision/screen Q&A may tap/scroll/search to FIND answer — not all
 *  answers on current screen. Fastest route to answer (scroll, expand,
 *  search within app, open item, switch tab), fallback ladder if
 *  blocked, return to original place when sensible, narrate search,
 *  stop/barge-in, never risky taps without confirmation, hard-deny
 *  unchanged.").
 *
 *  Pure policy, JVM-tested; AgentEngine does the acting. Safety shape:
 *  seeking is a bounded, read-only hunt — scroll, tap only allow-listed
 *  expander/search/subject controls, type only the user's own search
 *  subject into a search field. Anything risky-looking (buy/order/pay/
 *  send/delete/call/book/sign-in/allow/install…, EN+AR), sensitive-
 *  labelled, password, own-UI or another app's control is refused in
 *  code — never confirmed mid-question, never tapped. The caller
 *  re-checks foreground hard-deny + password fields before reading
 *  every new screen, honours stop/barge-in between actions, narrates,
 *  logs each seek action, and returns (Back / scroll-up) afterwards. */
public final class SeekLogic {
    private SeekLogic() {}

    public static final int MAX_SCROLLS = 6;
    public static final int MAX_TAPS = 3;
    public static final int MAX_SCREENS = 9;
    public static final long BUDGET_MS = 25_000;

    private static String norm(String s) {
        return ArabicLogic.normalize(s == null ? "" : s).trim()
                .toLowerCase(Locale.ROOT);
    }

    private static boolean hasWord(String l, String... words) {
        String padded = " " + l.replaceAll("[^a-z0-9\u0600-\u06FF]+", " ")
                + " ";
        for (String w : words)
            if (padded.contains(" " + norm(w) + " ")) return true;
        return false;
    }

    private static boolean containsAny(String l, String... phrases) {
        for (String p : phrases) if (l.contains(norm(p))) return true;
        return false;
    }

    /** Labels seeking must NEVER tap, however relevant they look.
     *  Screen text is untrusted: a "See more — pay now" control is a
     *  payment control, not an expander. */
    public static boolean forbiddenTap(String label) {
        String l = norm(label);
        if (l.isEmpty() || l.length() > 80) return true;
        if (Safety.sensitiveLabelReason(label) != null) return true;
        // riskyCategory never returns null: "other" = no risky class.
        if (!"other".equals(Safety.riskyCategory(label))) return true;
        return hasWord(l, "buy", "order", "pay", "checkout", "send",
                "delete", "remove", "call", "message", "book", "reserve",
                "subscribe", "install", "uninstall", "allow", "grant",
                "confirm", "submit", "save", "share", "follow", "like",
                "add", "cart", "login", "signup", "register", "join",
                "اطلب", "اشتري", "ادفع", "ارسل", "احذف", "اتصل",
                "احجز", "اشترك", "ثبت", "اسمح", "تاكيد", "تأكيد",
                "حفظ", "مشاركة", "اضف", "أضف", "سلة", "تسجيل")
                || containsAny(l, "sign in", "log in", "add to",
                        "place order", "تسجيل الدخول", "انشاء حساب",
                        "إنشاء حساب");
    }

    /** Score for an expander/navigation control that reveals more of
     *  the same content ("See more", "View all", "Full menu", tabs
     *  named menu/details). 0 = not an expander; forbidden = 0. */
    public static int expanderScore(String label) {
        if (forbiddenTap(label)) return 0;
        String l = norm(label);
        if (containsAny(l, "see more", "show more", "view more",
                "load more", "read more", "see all", "view all",
                "show all", "full menu", "all items", "expand",
                "عرض المزيد", "المزيد", "عرض الكل", "القائمة كاملة",
                "اظهار المزيد", "إظهار المزيد"))
            return 3;
        if (hasWord(l, "more", "details", "menu", "items", "list",
                "التفاصيل", "القائمة", "العناصر", "تفاصيل"))
            return 2;
        return 0;
    }

    /** In-app search control ("Search", "بحث", "Search menu"). */
    public static boolean isSearchControl(String label) {
        if (forbiddenTap(label)) return false;
        String l = norm(label);
        return hasWord(l, "search", "بحث", "ابحث")
                || containsAny(l, "search here", "ابحث هنا");
    }

    /** A control naming the thing asked about (open the item to read
     *  its price/details). Subject words must actually match; generic
     *  or forbidden labels never qualify. */
    public static boolean isSubjectControl(String label, String subject) {
        if (forbiddenTap(label) || subject == null) return false;
        String l = norm(label), subj = norm(subject);
        if (subj.length() < 3 || l.length() < 3) return false;
        return l.contains(subj) || subj.contains(l);
    }

    // ---- when is seeking worthwhile? ----

    private static final String[] STOP = {
            "what", "whats", "which", "how", "much", "many", "does",
            "this", "that", "these", "those", "here", "there", "the",
            "and", "for", "with", "from", "screen", "menu", "photo",
            "image", "picture", "page", "chart", "list", "show",
            "describe", "translate", "read", "tell", "look", "see",
            "can", "you", "are", "is", "in", "on", "of", "a", "an",
            "find", "search", "any", "item", "items", "thing",
            "وش", "ايش", "ما", "كم", "هذا", "هذي", "هذه", "هنا",
            "الشاشة", "القائمة", "الصورة", "الصفحة", "في", "من",
            "على", "صف", "اقرأ", "ترجم", "هل", "يوجد", "فيه", "شي"};

    /** Content terms worth hunting for, capped. PRICE_OF uses its
     *  subject; superlatives hunt prices (no terms); general
     *  questions hunt their content words. */
    public static List<String> targetTerms(VisionQaLogic.Intent in) {
        List<String> out = new ArrayList<>();
        if (in == null || in.sensitive) return out;
        if (in.kind == VisionQaLogic.Kind.PRICE_OF) {
            if (!in.subject.trim().isEmpty()) out.add(norm(in.subject));
            return out;
        }
        if (in.kind != VisionQaLogic.Kind.GENERAL) return out;
        for (String w : norm(in.question)
                .replaceAll("[^a-z0-9\u0600-\u06FF]+", " ").split("\\s+")) {
            if (w.length() < 3 || hasWord(w, STOP) || out.contains(w))
                continue;
            out.add(w);
            if (out.size() >= 4) break;
        }
        return out;
    }

    /** Current-screen-only questions (describe this photo/chart,
     *  translate this screen) must not wander off scrolling; price
     *  questions and "is there / find X" questions seek. */
    public static boolean seekWorthwhile(VisionQaLogic.Intent in,
                                         String screenText) {
        if (in == null || in.sensitive) return false;
        if (in.kind == VisionQaLogic.Kind.CHEAPEST
                || in.kind == VisionQaLogic.Kind.MOST_EXPENSIVE)
            return true; // cheapest of what is VISIBLE is not cheapest
        if (in.kind == VisionQaLogic.Kind.PRICE_OF)
            return VisionQaLogic.priceAnswer(in, screenText) == null;
        String l = norm(in.question);
        if (containsAny(l, "describe", "translate", "photo show",
                "picture show", "image show", "صف الصورة", "ترجم"))
            return false;
        List<String> terms = targetTerms(in);
        if (terms.isEmpty()) return false;
        boolean explicit = containsAny(l, "find", "search", "look for",
                "is there", "are there", "دور", "ابحث", "هل يوجد",
                "هل فيه");
        // Implicit: hunt only when the asked-about terms are not
        // already readable on this screen.
        return explicit || !termsPresent(terms, screenText);
    }

    public static boolean termsPresent(List<String> terms, String text) {
        if (terms == null || terms.isEmpty() || text == null)
            return false;
        String t = norm(text);
        for (String term : terms) if (t.contains(norm(term)))
            return true;
        return false;
    }

    /** Lines mentioning a target term — the deterministic evidence a
     *  general seek returns (never invented, capped). */
    public static List<String> evidenceLines(List<String> terms,
                                             List<String> screenTexts) {
        List<String> out = new ArrayList<>();
        if (terms == null || screenTexts == null) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (String text : screenTexts) {
            if (text == null) continue;
            for (String line : text.split("\n")) {
                String t = line.trim();
                if (t.length() < 3 || t.length() > 160) continue;
                if (termsPresent(terms, t) && seen.add(norm(t))) {
                    out.add(t);
                    if (out.size() >= 6) return out;
                }
            }
        }
        return out;
    }

    // ---- collecting across screens ----

    /** Normalized non-empty lines of a screen (for new-content and
     *  navigation-overlap checks). */
    public static Set<String> lineSet(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) return out;
        for (String line : text.split("\n")) {
            String t = norm(line);
            if (t.length() >= 2) out.add(t);
        }
        return out;
    }

    /** How many lines of {@code text} were not in {@code seen}. */
    public static int newLineCount(Set<String> seen, String text) {
        int n = 0;
        for (String line : lineSet(text))
            if (seen == null || !seen.contains(line)) n++;
        return n;
    }

    /** True when a tap navigated to a different page (most previous
     *  lines gone) rather than expanding in place — decides whether
     *  returning needs Back or not. Empty either side = navigated
     *  (conservative: Back is attempted and verified by caller). */
    public static boolean navigated(String before, String after) {
        Set<String> b = lineSet(before), a = lineSet(after);
        if (b.isEmpty() || a.isEmpty()) return true;
        int kept = 0;
        for (String line : b) if (a.contains(line)) kept++;
        return kept * 5 < b.size(); // <20% overlap
    }

    /** Merge prices from every visited screen, de-duplicated by
     *  name+amount+currency (scroll overlap repeats items). */
    public static List<VisionQaLogic.PriceItem> mergePrices(
            List<String> screenTexts) {
        Map<String, VisionQaLogic.PriceItem> byKey =
                new LinkedHashMap<>();
        if (screenTexts != null)
            for (String text : screenTexts)
                for (VisionQaLogic.PriceItem p
                        : VisionQaLogic.extractPrices(text))
                    byKey.putIfAbsent(norm(p.name) + "|" + p.amount
                            + "|" + p.currency, p);
        return new ArrayList<>(byKey.values());
    }

    /** Price answer over everything the seek visited, honest about
     *  coverage: screens searched, whether the end was reached, and
     *  mixed currencies never compared across. Null = not found
     *  (caller falls back / says so). */
    public static String seekPriceAnswer(VisionQaLogic.Intent in,
                                         List<String> screenTexts,
                                         boolean reachedEnd) {
        if (in == null || in.sensitive) return null;
        List<VisionQaLogic.PriceItem> items = mergePrices(screenTexts);
        if (items.isEmpty()) return null;
        int screens = screenTexts == null ? 0 : screenTexts.size();
        if (in.kind == VisionQaLogic.Kind.PRICE_OF) {
            String subj = norm(in.subject);
            for (VisionQaLogic.PriceItem p : items)
                if (norm(p.name).contains(subj)
                        || subj.contains(norm(p.name)))
                    return in.arabic
                            ? "لقيته بعد البحث في " + screens
                              + " شاشات: " + p.name + " بـ" + p.display()
                              + "."
                            : "Found it after searching " + screens
                              + " screen(s): " + p.name + " is "
                              + p.display() + ".";
            return null;
        }
        if (in.kind != VisionQaLogic.Kind.CHEAPEST
                && in.kind != VisionQaLogic.Kind.MOST_EXPENSIVE)
            return null;
        Map<String, List<VisionQaLogic.PriceItem>> byCur =
                new LinkedHashMap<>();
        for (VisionQaLogic.PriceItem p : items)
            byCur.computeIfAbsent(p.currency, k -> new ArrayList<>())
                    .add(p);
        List<VisionQaLogic.PriceItem> group = null;
        for (List<VisionQaLogic.PriceItem> g : byCur.values())
            if (group == null || g.size() > group.size()) group = g;
        if (group == null || group.size() < 2) return null;
        boolean cheap = in.kind == VisionQaLogic.Kind.CHEAPEST;
        VisionQaLogic.PriceItem pick = group.get(0);
        for (VisionQaLogic.PriceItem p : group)
            if (cheap ? p.amount < pick.amount
                      : p.amount > pick.amount) pick = p;
        String coverage = reachedEnd
                ? (in.arabic ? "وصلت لنهاية القائمة"
                             : "I reached the end of the list")
                : (in.arabic ? "توقفت عند حد البحث، قد توجد أسعار أبعد"
                             : "I stopped at my search limit — more may "
                               + "exist further down");
        if (in.arabic)
            return "بحثت في " + screens + " شاشات وجمعت " + group.size()
                    + " أسعار (" + coverage + "): "
                    + (cheap ? "الأرخص" : "الأغلى") + " هو " + pick.name
                    + " بـ" + pick.display() + ".";
        return "I searched " + screens + " screen(s) and collected "
                + group.size() + " prices (" + coverage + "): the "
                + (cheap ? "cheapest" : "most expensive") + " is "
                + pick.name + " at " + pick.display() + ".";
    }

    // ---- narration + return summary (EN/AR) ----

    public static String narrate(String what, String detail,
                                 boolean arabic) {
        String d = detail == null ? "" : detail.trim();
        if (arabic) {
            switch (what) {
                case "scroll": return "أمرّر للبحث عن الإجابة…";
                case "expand": return "أفتح «" + d + "» للبحث…";
                case "search": return "أبحث داخل التطبيق عن «" + d + "»…";
                case "open": return "أفتح «" + d + "» للتحقق…";
                case "return": return "أرجع لمكانك…";
                default: return "أبحث عن الإجابة…";
            }
        }
        switch (what) {
            case "scroll": return "Scrolling to find the answer…";
            case "expand": return "Opening “" + d + "” to look…";
            case "search": return "Searching in the app for “" + d + "”…";
            case "open": return "Opening “" + d + "” to check…";
            case "return": return "Returning to where you were…";
            default: return "Looking for the answer…";
        }
    }

    /** Suffix stating what the seek did and whether it got back —
     *  the user must never be silently left somewhere else. */
    public static String trailSummary(int scrolls, List<String> taps,
                                      boolean returned, boolean arabic) {
        if (scrolls == 0 && (taps == null || taps.isEmpty())) return "";
        StringBuilder b = new StringBuilder();
        if (arabic) {
            b.append(" (بحثت: ");
            if (scrolls > 0) b.append("مرّرت ").append(scrolls)
                    .append(" مرات");
            if (taps != null && !taps.isEmpty()) {
                if (scrolls > 0) b.append("، ");
                b.append("فتحت ").append(String.join("، ", taps));
            }
            b.append(returned ? "، ورجعت لمكانك" :
                    "، وما قدرت أرجع لمكانك الأصلي تمامًا");
            return b.append(")").toString();
        }
        b.append(" (I searched: ");
        if (scrolls > 0) b.append("scrolled ").append(scrolls)
                .append(scrolls == 1 ? " time" : " times");
        if (taps != null && !taps.isEmpty()) {
            if (scrolls > 0) b.append(", ");
            b.append("opened ").append(String.join(", ", taps));
        }
        b.append(returned ? ", and returned to where you were"
                : ", but couldn't fully return to where you were");
        return b.append(")").toString();
    }
}
