package com.abdul.localagent;

import java.util.Locale;

/** Arabic command parsing (pure logic, unit-tested). Modern Standard
 *  Arabic plus common Saudi-dialect phrasing, mapped onto the SAME
 *  deterministic steps as English — same safety gates, same deny-list,
 *  same two-step confirmations (Safety knows the Arabic risky words,
 *  so an Arabic command can never slip past a gate English would hit).
 *  No model, no network. Matching is done on a normalized form
 *  (diacritics/tatweel stripped, alef/ya/ta-marbuta unified) while
 *  arguments (app names, tap/type/note text) keep the user's original
 *  words. Anything not recognized returns null and falls through to
 *  the normal parser/model path, exactly like unknown English. */
public final class ArabicLogic {
    private ArabicLogic() {}

    public static boolean containsArabic(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '؀' && c <= 'ۿ') return true;
        }
        return false;
    }

    /** Normalize for MATCHING only (never shown to the user): strip
     *  harakat/tatweel, unify أإآٱ->ا, ى->ي, ة->ه, ؤ->و, ئ->ي,
     *  Arabic-Indic digits -> ASCII, lowercase Latin. */
    public static String normalize(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'ً' && c <= 'ٟ') continue;   // harakat
            if (c == 'ٰ' || c == 'ـ') continue;   // superscript alef, tatweel
            switch (c) {
                case 'أ': case 'إ': case 'آ': case 'ٱ': c = 'ا'; break;
                case 'ى': case 'ئ': c = 'ي'; break;
                case 'ة': c = 'ه'; break;
                case 'ؤ': c = 'و'; break;
                default: break;
            }
            b.append(c);
        }
        return LocalTools.normalizeDigits(b.toString())
                .toLowerCase(Locale.ROOT);
    }

    private static String[] words(String normalized) {
        // Punctuation attached to a word (وكيل،) must not break matching.
        String t = normalized.replaceAll("[.!?؟،,;:]+", " ")
                .replaceAll("\\s+", " ").trim();
        return t.isEmpty() ? new String[0] : t.split("\\s+");
    }

    /** Original text after the first {@code k} whitespace-separated
     *  words, trailing sentence punctuation removed. */
    private static String restAfter(String raw, int k) {
        String rest = raw.trim();
        for (int i = 0; i < k && !rest.isEmpty(); i++) {
            int sp = rest.indexOf(' ');
            // Also treat tabs/newlines as separators.
            int tb = rest.indexOf('\t');
            if (tb >= 0 && (sp < 0 || tb < sp)) sp = tb;
            rest = sp < 0 ? "" : rest.substring(sp + 1).trim();
        }
        return rest.replaceAll("[.!?؟]+$", "").trim();
    }

    // Literals are normalized too, so authors can write natural
    // Arabic (الرئيسية/على/زائد) and still match normalized input.
    private static boolean has(String[] w, String... any) {
        for (String x : w)
            for (String a : any) if (x.equals(normalize(a))) return true;
        return false;
    }

    private static boolean starts(String[] w, String... seq) {
        if (w.length < seq.length) return false;
        for (int i = 0; i < seq.length; i++)
            if (!w[i].equals(normalize(seq[i]))) return false;
        return true;
    }

    /** Arabic number words (normalized forms) for timers/reminders. */
    private static Integer numberWord(String w) {
        switch (w) {
            case "واحد": case "واحده": case "دقيقه": case "ساعه":
            case "يوم": return 1;
            case "اثنين": case "اثنتين": case "دقيقتين": case "ساعتين":
            case "يومين": return 2;
            case "ثلاث": case "ثلاثه": return 3;
            case "اربع": case "اربعه": return 4;
            case "خمس": case "خمسه": return 5;
            case "ست": case "سته": return 6;
            case "سبع": case "سبعه": return 7;
            case "ثمان": case "ثمانيه": return 8;
            case "تسع": case "تسعه": return 9;
            case "عشر": case "عشره": return 10;
            case "نصف": return -30; // نصف ساعة = 30 minutes (special-cased)
            default:
                try { return Integer.parseInt(w); }
                catch (NumberFormatException e) { return null; }
        }
    }

    private static CommandParser.Step step(CommandParser.Kind k,
                                           String arg, String raw) {
        return new CommandParser.Step(k, arg, raw);
    }

    /** Arabic notes/reminders, translated to the canonical English
     *  command NotesLogic already parses — so encrypted storage,
     *  log redaction, and the delete two-step gate are reused, not
     *  reimplemented. Checked BEFORE multi-step splitting so a ثم
     *  inside note text stays data. Returns null if not a note. */
    public static CommandParser.Step noteStep(String raw) {
        if (raw == null || !containsArabic(raw)) return null;
        String[] w = words(normalize(raw));
        if (w.length == 0) return null;
        // List notes / reminders.
        if (has(w, "ملاحظاتي", "الملاحظات", "ملاحظات")
                && (w.length == 1 || has(w, "اعرض", "اظهر", "وريني", "اقرا",
                        "شوف", "عرض")))
            return step(CommandParser.Kind.NOTE, "list notes", raw);
        if (has(w, "تذكيراتي", "التذكيرات", "تذكيرات")
                && (w.length == 1 || has(w, "اعرض", "اظهر", "وريني", "شوف")))
            return step(CommandParser.Kind.NOTE, "list reminders", raw);
        // Search notes: ابحث في ملاحظاتي عن X
        if ((starts(w, "ابحث") || starts(w, "دور") || starts(w, "فتش"))
                && has(w, "ملاحظاتي", "الملاحظات", "ملاحظات")) {
            int at = indexOf(w, "عن");
            if (at >= 0 && at + 1 < w.length)
                return step(CommandParser.Kind.NOTE,
                        "search notes for " + restAfter(raw, at + 1), raw);
            return null;
        }
        // Delete note/reminder by number or topic (two-step gated).
        // Delete verb must LEAD: "سجل ملاحظة احذف الملفات" is a note
        // whose text mentions deleting, not a delete command.
        if ((starts(w, "احذف") || starts(w, "امسح") || starts(w, "الغي")
                || starts(w, "شيل"))
                && has(w, "ملاحظه", "الملاحظه", "تذكير", "التذكير")) {
            boolean reminder = has(w, "تذكير", "التذكير");
            String noun = reminder ? "reminder" : "note";
            for (int i = 0; i < w.length; i++) {
                Integer n = numberWord(w[i]);
                if (n != null && n > 0 && i > 0)
                    return step(CommandParser.Kind.NOTE,
                            "delete " + noun + " " + n, raw);
            }
            int at = indexOf(w, "عن");
            if (at >= 0 && at + 1 < w.length)
                return step(CommandParser.Kind.NOTE, "delete " + noun
                        + " about " + restAfter(raw, at + 1), raw);
            return null;
        }
        // Remind in N units: ذكرني بعد ١٠ دقائق باجتماع / ذكرني بعد ساعة أن أتصل
        if (starts(w, "ذكرني", "بعد") && w.length >= 4) {
            Integer n = numberWord(w[2]);
            if (n != null) {
                int used = 3;
                String unit = null;
                if (n == -30) { // نصف ساعة
                    n = 30; unit = "minutes";
                    if (w.length > 3 && w[3].equals("ساعه")) used = 4;
                } else if (w.length > 3) {
                    String u = w[3];
                    if (u.startsWith("دقيق") || u.equals("دقايق")) unit = "minutes";
                    else if (u.startsWith("ساع")) unit = "hours";
                    else if (u.startsWith("يوم") || u.equals("ايام")) unit = "days";
                    if (unit != null) used = 4;
                    else if (w[2].equals("دقيقه")) { unit = "minutes"; }
                    else if (w[2].equals("ساعه")) { unit = "hours"; }
                    else if (w[2].equals("يوم")) { unit = "days"; }
                }
                if (unit != null) {
                    String text = reminderText(raw, w, used);
                    if (!text.isEmpty())
                        return step(CommandParser.Kind.NOTE,
                                "remind me in " + n + " " + unit
                                        + " to " + text, raw);
                }
            }
            return null;
        }
        // Remind at time: ذكرني بكره الساعة ٧ مساء باجتماع
        if (starts(w, "ذكرني")) {
            int at = indexOf(w, "الساعه");
            if (at >= 0 && at + 1 < w.length) {
                Integer h = numberWord(w[at + 1].split(":")[0]);
                if (h != null && h >= 0 && h <= 23) {
                    String min = "00";
                    if (w[at + 1].contains(":")) {
                        String[] hm = w[at + 1].split(":");
                        if (hm.length == 2 && hm[1].matches("\\d{1,2}"))
                            min = hm[1].length() == 1 ? "0" + hm[1] : hm[1];
                    }
                    int used = at + 2;
                    String ampm = "";
                    if (used < w.length && (w[used].equals("صباحا")
                            || w[used].equals("الصباح"))) { ampm = " am"; used++; }
                    else if (used < w.length && (w[used].equals("مساء")
                            || w[used].equals("المساء")
                            || w[used].equals("ليلا"))) { ampm = " pm"; used++; }
                    boolean tomorrow = has(w, "بكره", "غدا", "بكرة");
                    String text = reminderText(raw, w, used);
                    if (!text.isEmpty())
                        return step(CommandParser.Kind.NOTE,
                                "remind me " + (tomorrow ? "tomorrow " : "")
                                        + "at " + h + ":" + min + ampm
                                        + " to " + text, raw);
                }
            }
            return null;
        }
        // Add note: سجل ملاحظة X / أضف ملاحظة X / ملاحظة: X / تذكر أن X
        if (starts(w, "تذكر", "ان") && w.length > 2)
            return step(CommandParser.Kind.NOTE,
                    "note that " + restAfter(raw, 2), raw);
        if (w[0].equals("ملاحظه") && w.length > 1)
            return step(CommandParser.Kind.NOTE, "note that "
                    + restAfter(raw, 1).replaceAll("^[:،,-]\\s*", ""), raw);
        if ((starts(w, "سجل") || starts(w, "اضف") || starts(w, "اكتب")
                || starts(w, "دون") || starts(w, "احفظ"))
                && w.length > 2
                && (w[1].equals("ملاحظه") || w[1].equals("الملاحظه")))
            return step(CommandParser.Kind.NOTE,
                    "note that " + restAfter(raw, 2), raw);
        return null;
    }

    private static int indexOf(String[] w, String x) {
        for (int i = 0; i < w.length; i++)
            if (w[i].equals(normalize(x))) return i;
        return -1;
    }

    /** Reminder text after the time phrase; a leading ب/أن connector
     *  is dropped (باجتماع -> اجتماع only when glued to one word is
     *  ambiguous, so only standalone connectors are stripped). */
    private static String reminderText(String raw, String[] w, int used) {
        int u = used;
        if (u < w.length && (w[u].equals("ان") || w[u].equals("ب")
                || w[u].equals("ل"))) u++;
        return restAfter(raw, u);
    }

    /** Parse an Arabic command into a deterministic step, or null. */
    public static CommandParser.Step parse(String raw) {
        if (raw == null || !containsArabic(raw)) return null;
        CommandParser.Step note = noteStep(raw);
        if (note != null) return note;
        String[] w = words(normalize(raw));
        if (w.length == 0) return null;
        String joined = String.join(" ", w);

        // Wake phrase in Arabic: يا وكيل، افتح الكاميرا / bare وكيل.
        if (starts(w, "يا", "وكيل") || starts(w, "وكيل")) {
            int used = starts(w, "يا", "وكيل") ? 2 : 1;
            String rest = restAfter(raw, used)
                    .replaceAll("^[،,.:;-]+\\s*", "").trim();
            if (rest.isEmpty())
                return step(CommandParser.Kind.TOOL, "agent", raw);
            CommandParser.Step inner = parse(rest);
            if (inner != null)
                return step(inner.kind, inner.arg, raw);
            // English remainder ("يا وكيل open Camera") via main parser
            // is handled by caller fall-through; here return UNKNOWN
            // with the remainder so the wake word is never executed.
            return step(CommandParser.Kind.UNKNOWN, rest, raw);
        }

        // Stop / navigation.
        if (joined.equals("توقف") || joined.equals("اوقف")
                || joined.equals("وقف") || joined.equals("الغاء")
                || joined.equals("الغي") || joined.equals("خلاص وقف"))
            return step(CommandParser.Kind.STOP, "", raw);
        if (joined.equals("ارجع") || joined.equals("رجوع")
                || joined.equals("عوده") || joined.equals("للخلف")
                || joined.equals("ارجع للخلف"))
            return step(CommandParser.Kind.BACK, "", raw);
        if (has(w, "الرئيسيه") && w.length <= 4
                && (has(w, "الشاشه", "روح", "اذهب", "ارجع", "وديني")
                    || w.length == 1))
            return step(CommandParser.Kind.HOME, "", raw);
        if (joined.contains("التطبيقات الاخيره")
                || joined.equals("الاخيره") || joined.equals("المهام"))
            return step(CommandParser.Kind.RECENTS, "", raw);
        if (joined.contains("اقرا الشاشه") || joined.contains(normalize("وش على الشاشه"))
                || joined.contains(normalize("ايش على الشاشه"))
                || joined.contains(normalize("ماذا على الشاشه"))
                || joined.contains(normalize("شو على الشاشه")))
            return step(CommandParser.Kind.READ_SCREEN, "", raw);

        // Flashlight before open-verb (شغل الكشاف is not "open an app").
        if (has(w, "الكشاف", "كشاف", "الفلاش", "فلاش", "المصباح", "مصباح")) {
            boolean off = has(w, "اطفي", "طفي", "اغلق", "سكر", "اقفل", "اطفئ");
            return step(CommandParser.Kind.FLASHLIGHT, off ? "off" : "on", raw);
        }
        // Volume.
        if (has(w, "الصوت", "صوت")) {
            if (has(w, "اكتم", "كتم", "اسكت"))
                return step(CommandParser.Kind.VOLUME, "mute", raw);
            if (has(w, "اخفض", "نقص", "وطي", "قلل", "نزل"))
                return step(CommandParser.Kind.VOLUME, "down", raw);
            if (has(w, "ارفع", "علي", "زود", "كبر"))
                return step(CommandParser.Kind.VOLUME, "up", raw);
        }
        // Battery / time questions.
        if (has(w, "البطاريه", "بطاريه")
                && !starts(w, "افتح") && !starts(w, "شغل"))
            return step(CommandParser.Kind.BATTERY, "", raw);
        if (joined.contains("كم الساعه") || joined.equals("الوقت")
                || joined.contains("كم الوقت"))
            return step(CommandParser.Kind.TIME, "", raw);

        // Timer: مؤقت ٥ دقائق / اضبط مؤقت خمس دقائق / مؤقت ساعة
        if (has(w, "مؤقت", "موقت", "تايمر")) {
            for (int i = 0; i < w.length; i++) {
                Integer n = numberWord(w[i]);
                if (n == null || n == 0) continue;
                int mins;
                if (n == -30) mins = 30;
                else if (i + 1 < w.length && w[i + 1].startsWith("ساع"))
                    mins = n * 60;
                else if (w[i].equals("ساعه")) mins = 60;
                else mins = n;
                if (mins > 0 && mins <= 24 * 60)
                    return step(CommandParser.Kind.TIMER,
                            String.valueOf(mins), raw);
            }
            return step(CommandParser.Kind.TIMER, "5", raw);
        }
        // Alarm: منبه الساعة ٧ / اضبط منبه على ٧
        if (has(w, "منبه", "المنبه")) {
            for (String x : w) {
                Integer n = numberWord(x.split(":")[0]);
                if (n != null && n >= 0 && n <= 23
                        && x.matches("\\d+(:\\d+)?"))
                    return step(CommandParser.Kind.ALARM,
                            String.valueOf(n), raw);
            }
            return step(CommandParser.Kind.ALARM, "7", raw);
        }
        // Dial: اتصل على ٠٥٥٥... (prepare only; two-step gated by اتصل).
        if (starts(w, "اتصل") || starts(w, "دق")) {
            String digits = normalize(raw).replaceAll("[^0-9+]", "");
            return step(CommandParser.Kind.DIAL,
                    digits.length() >= 3 ? digits : restAfter(raw, 1), raw);
        }
        // Calculator: احسب ٥ زائد ٣ / كم يساوي ١٢ في ٤ / كم ١٥٪ من ٢٠٠
        if (starts(w, "احسب") || starts(w, "كم", "يساوي")
                || starts(w, "كم", "ناتج") || starts(w, "حساب")) {
            int used = starts(w, "كم") ? 2 : 1;
            String expr = toExpression(restAfter(raw, used));
            if (expr != null)
                return step(CommandParser.Kind.TOOL,
                        "calculate " + expr, raw);
            return null;
        }
        if (starts(w, "كم") && joined.contains("%")
                || starts(w, "كم") && joined.contains("٪")) {
            String expr = toExpression(restAfter(raw, 1));
            if (expr != null)
                return step(CommandParser.Kind.TOOL, expr, raw);
        }

        // Open app: افتح/شغل/ابدأ X (strip تطبيق and polite tails).
        if (starts(w, "افتح") || starts(w, "شغل") || starts(w, "ابدا")
                || starts(w, "فتح")) {
            String name = restAfter(raw, 1);
            String[] nw = words(normalize(name));
            if (nw.length > 1 && (nw[0].equals("تطبيق")
                    || nw[0].equals("برنامج")))
                name = restAfter(name, 1);
            name = name.replaceAll("\\s+(من فضلك|لو سمحت|الان|الحين)$", "")
                    .trim();
            if (!name.isEmpty())
                return step(CommandParser.Kind.OPEN_APP, name, raw);
            return null;
        }
        // Tap: اضغط على X / انقر X / دوس على X
        if (starts(w, "اضغط") || starts(w, "انقر") || starts(w, "دوس")
                || starts(w, "اضغطي")) {
            int used = (w.length > 1 && w[1].equals(normalize("على"))) ? 2 : 1;
            String target = restAfter(raw, used);
            if (!target.isEmpty())
                return step(CommandParser.Kind.TAP_TEXT, target, raw);
            return null;
        }
        // Type: اكتب X (note phrasing already handled above).
        if (starts(w, "اكتب") && w.length > 1)
            return step(CommandParser.Kind.TYPE_TEXT, restAfter(raw, 1), raw);
        // Scroll / swipe.
        if (starts(w, "مرر") || starts(w, "نزل") || starts(w, "طلع")
                || starts(w, "اسحب")) {
            String dir = "down";
            if (has(w, "لفوق", "لاعلى", "فوق", "اعلى")) dir = "up";
            else if (has(w, "يسار", "لليسار")) dir = "left";
            else if (has(w, "يمين", "لليمين")) dir = "right";
            if (starts(w, "طلع")) dir = "up";
            return step(starts(w, "اسحب")
                    ? CommandParser.Kind.SWIPE : CommandParser.Kind.SCROLL,
                    dir, raw);
        }
        if (starts(w, "انتظر")) {
            for (String x : w) {
                Integer n = numberWord(x);
                if (n != null && n > 0)
                    return step(CommandParser.Kind.WAIT,
                            String.valueOf(Math.min(10, n)), raw);
            }
            return step(CommandParser.Kind.WAIT, "1", raw);
        }
        return null;
    }

    /** Arabic arithmetic words -> an expression LocalTools can safely
     *  evaluate, or "N% of M" for percent phrasing. Null if it does
     *  not look like arithmetic (never guess). */
    static String toExpression(String text) {
        if (text == null) return null;
        String e = " " + normalize(text) + " ";
        e = e.replace("٪", "%");
        java.util.regex.Matcher pct = java.util.regex.Pattern
                .compile("(\\d+(?:\\.\\d+)?)\\s*%\\s*من\\s*(\\d+(?:\\.\\d+)?)")
                .matcher(e);
        if (pct.find())
            return pct.group(1) + "% of " + pct.group(2);
        e = e.replace(" زايد ", " + ").replace(" ناقص ", " - ")
             .replace(" ضرب ", " * ").replace(" في ", " * ")
             .replace(" قسمه علي ", " / ").replace(" علي ", " / ")
             .replace("×", "*").replace("÷", "/").replace("−", "-")
             .trim();
        if (!e.matches("[0-9+\\-*/(). %]+")) return null;
        if (!e.matches(".*\\d.*") || !e.matches(".*[+\\-*/%].*"))
            return null;
        return e;
    }

    /** English label alias for common Arabic app names, so "افتح
     *  الكاميرا" still finds an app labelled "Camera" on an English
     *  locale (and vice versa the Arabic label is tried first). */
    public static String englishAlias(String name) {
        if (name == null) return null;
        switch (normalize(name).trim()) {
            case "الكاميرا": case "كاميرا": return "Camera";
            case "الاعدادات": case "اعدادات": return "Settings";
            case "الصور": case "المعرض": return "Photos";
            case "الملفات": return "Files";
            case "الساعه": return "Clock";
            case "الحاسبه": return "Calculator";
            case "الخرائط": return "Maps";
            case "المتصفح": return "Chrome";
            case "الرسائل": return "Messages";
            case "الهاتف": case "الاتصال": return "Phone";
            case "البريد": return "Gmail";
            case "التقويم": return "Calendar";
            case "الطقس": return "Weather";
            case "الملاحظات": return "Notes";
            case "واتساب": return "WhatsApp";
            case "يوتيوب": return "YouTube";
            case "انستقرام": case "انستغرام": return "Instagram";
            case "تيليجرام": case "تلغرام": return "Telegram";
            case "تويتر": return "Twitter";
            case "فيسبوك": return "Facebook";
            case "سناب شات": case "سنابشات": return "Snapchat";
            case "تيك توك": return "TikTok";
            default: return null;
        }
    }
}
