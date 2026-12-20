package com.abdul.localagent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Self-diagnosis ("doctor") — pure logic, unit-tested.
 *
 *  After the 2026-12-20 on-device "nothing works" report, the agent must
 *  be able to say exactly which part is broken and what the user taps to
 *  fix it, instead of failing silently. AgentEngine gathers a Snapshot
 *  from Android APIs; this class turns it into an honest capability
 *  matrix (what works now / what is blocked / fix steps), EN + AR.
 *  Read-only: a health check never changes settings, never confirms
 *  anything, and its Logs entry is counts only. Known gaps (wake-word
 *  detector not bundled yet) are reported, never hidden. */
public final class HealthLogic {
    private HealthLogic() {}

    public enum Level { OK, WARN, BLOCK, INFO }

    /** Everything the diagnosis needs; gathered by AgentEngine.
     *  -1 / null = unknown (reported as unknown, never guessed). */
    public static final class Snapshot {
        public boolean accessibilityOn;
        public boolean micGranted;
        public boolean nativeOk;            // llama.cpp library present
        public String executorName;         // resolved active executor
        public int executorInstalled;       // runnable executors installed
        public boolean asrInstalled;        // local Qwen3-ASR ready files
        public boolean androidRecognizer;   // on-device recognizer present
        public boolean bubbleEnabled;
        public String wakeMode;             // OFF / SCREEN_ON / ALWAYS
        public boolean strictMode;
        public int batteryPct = -1;
        public boolean charging;
        public int thermalStatus = -1;      // PowerManager 0..6
        public boolean lowMemory;
        public long availMemMb = -1;
        public long freeStorageMb = -1;
    }

    public static final class Check {
        public final String id;
        public final Level level;
        public final String en, ar, fixEn, fixAr;
        Check(String id, Level level, String en, String ar,
              String fixEn, String fixAr) {
            this.id = id; this.level = level;
            this.en = en; this.ar = ar;
            this.fixEn = fixEn; this.fixAr = fixAr;
        }
    }

    /** True if the command is a self-diagnosis request. Exact-phrase
     *  matching only, so "what's wrong with my car" or "doctor
     *  appointment" are never captured. */
    public static boolean isHealthCommand(String raw) {
        if (raw == null) return false;
        String l = raw.trim().toLowerCase(Locale.ROOT)
                .replace('\u2019', '\'')
                .replaceAll("[.!?؟]+$", "").trim()
                .replaceAll("\\s+", " ");
        switch (l) {
            case "doctor": case "run doctor": case "health check":
            case "run diagnostics": case "diagnostics":
            case "check yourself": case "self check": case "self-check":
            case "are you ok": case "are you okay": case "are you working":
            case "why aren't you working": case "why are you not working":
            case "why don't you work": case "what's wrong":
            case "what is wrong": case "status check":
            case "check your health": case "system check":
            case "run a health check": case "do a health check":
                return true;
            default:
                break;
        }
        // Arabic, matched on the normalized form (ة→ه, ى→ي, إ→ا).
        String n = ArabicLogic.normalize(raw).trim()
                .replaceAll("[.!?؟]+$", "").trim()
                .replaceAll("\\s+", " ");
        switch (n) {
            case "افحص نفسك": case "فحص الحاله": case "وش المشكله":
            case "ايش المشكله": case "هل انت شغال": case "انت شغال":
            case "ليش ما تشتغل": case "حالتك": case "تشخيص":
            case "افحص الحاله": case "وش فيك":
                return true;
            default:
                return false;
        }
    }

    public static List<Check> checks(Snapshot s) {
        List<Check> out = new ArrayList<>();
        if (s == null) s = new Snapshot();

        out.add(s.accessibilityOn
            ? new Check("accessibility", Level.OK,
                "Accessibility control: ON — I can read and tap screens.",
                "التحكم بإمكانية الوصول: شغال — أقدر أقرأ الشاشة وأضغط.",
                "", "")
            : new Check("accessibility", Level.BLOCK,
                "Accessibility control: OFF — I cannot see or tap other "
                    + "apps (tools, notes, flashlight still work). HyperOS "
                    + "sometimes turns this off by itself.",
                "التحكم بإمكانية الوصول: مطفي — ما أقدر أشوف أو أضغط في "
                    + "التطبيقات الثانية (الأدوات والملاحظات والكشاف تشتغل).",
                "Setup → step 1 → Open Accessibility settings → turn on "
                    + "“Local Agent control”. If greyed out: Settings → "
                    + "Apps → Local Agent → ⋮ → Allow restricted settings.",
                "الإعداد → الخطوة ١ → افتح إعدادات إمكانية الوصول → شغّل "
                    + "«Local Agent control»."));

        out.add(s.nativeOk
            ? new Check("native", Level.OK,
                "Local model engine (llama.cpp): present.",
                "محرك النماذج المحلي: موجود.", "", "")
            : new Check("native", Level.BLOCK,
                "Local model engine (llama.cpp): MISSING in this APK — "
                    + "model tasks and offline voice cannot run; rules, "
                    + "tools and notes still work.",
                "محرك النماذج المحلي: غير موجود في هذا الإصدار — مهام "
                    + "النموذج والصوت المحلي ما تشتغل؛ القواعد والأدوات تشتغل.",
                "Install the newest Local Agent APK (with native libs).",
                "ثبّت أحدث نسخة من التطبيق."));

        if (s.executorName != null && !s.executorName.trim().isEmpty()) {
            out.add(new Check("executor", Level.OK,
                "Executor model: " + clean(s.executorName)
                    + " (installed, runs on-device; "
                    + s.executorInstalled + " executor(s) installed).",
                "نموذج التنفيذ: " + clean(s.executorName)
                    + " (مثبت ويشتغل على الجهاز).", "", ""));
        } else {
            out.add(new Check("executor", Level.WARN,
                "Executor model: NONE installed — quick commands (open, "
                    + "scroll, tap, tools) work; unknown screens and "
                    + "screen questions that need vision cannot.",
                "نموذج التنفيذ: غير مثبت — الأوامر السريعة تشتغل؛ الشاشات "
                    + "غير المعروفة تحتاج نموذجًا.",
                "Models tab → Install best model (one tap, hash-verified, "
                    + "then fully offline).",
                "تبويب النماذج → ثبّت أفضل نموذج (ضغطة واحدة)."));
        }

        if (!s.micGranted) {
            out.add(new Check("voice", Level.BLOCK,
                "Voice: microphone permission NOT granted — push-to-talk "
                    + "cannot hear you (typing works).",
                "الصوت: إذن الميكروفون غير ممنوح — ما أقدر أسمعك "
                    + "(الكتابة تشتغل).",
                "Setup → step 2 → Grant microphone.",
                "الإعداد → الخطوة ٢ → امنح إذن الميكروفون."));
        } else if (s.asrInstalled && s.nativeOk) {
            out.add(new Check("voice", Level.OK,
                "Voice: local Qwen3-ASR transcriber installed — speech "
                    + "stays on this phone.",
                "الصوت: نموذج التفريغ المحلي مثبت — الكلام يبقى على الجهاز.",
                "", ""));
        } else if (s.androidRecognizer) {
            out.add(new Check("voice", Level.WARN,
                "Voice: microphone OK, but the local transcriber is not "
                    + "installed — push-to-talk falls back to Android's "
                    + "recognizer, which may be slower/less private.",
                "الصوت: الميكروفون شغال، لكن نموذج التفريغ المحلي غير "
                    + "مثبت — أستخدم متعرف أندرويد مؤقتًا.",
                "Setup → Install offline voice (one tap, hash-verified).",
                "الإعداد → ثبّت الصوت المحلي (ضغطة واحدة)."));
        } else {
            out.add(new Check("voice", Level.BLOCK,
                "Voice: microphone OK, but NO transcriber available "
                    + "(local model not installed and no Android "
                    + "recognizer) — voice commands cannot work yet.",
                "الصوت: الميكروفون شغال لكن ما فيه نموذج تفريغ — الأوامر "
                    + "الصوتية ما تشتغل بعد.",
                "Setup → Install offline voice (one tap, hash-verified).",
                "الإعداد → ثبّت الصوت المحلي (ضغطة واحدة)."));
        }

        if (!s.bubbleEnabled) {
            out.add(new Check("bubble", Level.INFO,
                "Floating bubble: OFF in settings (your choice) — use "
                    + "the app, widget or Quick Settings tile.",
                "الفقاعة العائمة: مطفية في الإعدادات (اختيارك).", "", ""));
        } else if (!s.accessibilityOn) {
            out.add(new Check("bubble", Level.WARN,
                "Floating bubble: enabled but cannot show until "
                    + "accessibility is ON.",
                "الفقاعة العائمة: مفعّلة لكن ما تظهر إلا بعد تشغيل "
                    + "إمكانية الوصول.",
                "Turn accessibility ON (fix above).",
                "شغّل إمكانية الوصول أولًا."));
        } else {
            out.add(new Check("bubble", Level.OK,
                "Floating bubble: ON over other apps.",
                "الفقاعة العائمة: شغالة فوق التطبيقات.", "", ""));
        }

        String wake = s.wakeMode == null ? "SCREEN_ON" : s.wakeMode;
        if ("OFF".equals(wake)) {
            out.add(new Check("wake", Level.INFO,
                "Wake word: OFF (your choice) — bubble, tile and "
                    + "push-to-talk only.",
                "كلمة التنبيه: مطفية (اختيارك).", "", ""));
        } else {
            // Honest known gap: settings exist, detector not bundled.
            out.add(new Check("wake", Level.WARN,
                "Wake word: mode is " + wake.toLowerCase(Locale.ROOT)
                    .replace('_', '-') + ", but the listening detector "
                    + "is not bundled yet — I do NOT listen in the "
                    + "background in this build. Push-to-talk and the "
                    + "bubble work now.",
                "كلمة التنبيه: الوضع مضبوط، لكن كاشف الاستماع غير مضمّن "
                    + "بعد — ما أسمع في الخلفية في هذا الإصدار. اضغط "
                    + "للكلام أو استخدم الفقاعة.",
                "Nothing to fix on your side — this is on my list. "
                    + "Use push-to-talk / bubble meanwhile.",
                "لا شيء عليك — هذا ضمن قائمة التحسينات."));
        }

        if (s.batteryPct >= 0) {
            if (s.batteryPct < 15 && !s.charging)
                out.add(new Check("battery", Level.WARN,
                    "Battery: " + s.batteryPct + "% and not charging — "
                        + "model tasks drain fast; HyperOS may also kill "
                        + "accessibility to save power.",
                    "البطارية: " + s.batteryPct + "٪ وغير موصلة بالشاحن.",
                    "Plug in before long model tasks.",
                    "اشبك الشاحن قبل المهام الطويلة."));
            else
                out.add(new Check("battery", Level.OK,
                    "Battery: " + s.batteryPct + "%"
                        + (s.charging ? " (charging)" : "") + ".",
                    "البطارية: " + s.batteryPct + "٪.", "", ""));
        }

        if (s.thermalStatus >= 3) {
            out.add(new Check("thermal", Level.WARN,
                "Heat: phone is hot (thermal level " + s.thermalStatus
                    + "/6) — the model will run slower and may pause "
                    + "until it cools.",
                "الحرارة: الجهاز حار — النموذج بيكون أبطأ لين يبرد.",
                "Let the phone cool; quick commands stay instant.",
                "خلّ الجهاز يبرد؛ الأوامر السريعة تبقى فورية."));
        } else if (s.thermalStatus >= 0) {
            out.add(new Check("thermal", Level.OK,
                "Heat: normal.", "الحرارة: طبيعية.", "", ""));
        }

        if (s.lowMemory || (s.availMemMb >= 0 && s.availMemMb < 800)) {
            out.add(new Check("memory", Level.WARN,
                "Memory: low free RAM"
                    + (s.availMemMb >= 0 ? " (~" + s.availMemMb + " MB)"
                                          : "")
                    + " — a 4B model may load slowly or fail; close "
                    + "heavy apps first.",
                "الذاكرة: الرام الحر قليل — النموذج قد يبطأ أو يفشل.",
                "Close heavy apps/games, then retry.",
                "سكّر التطبيقات الثقيلة ثم حاول مرة ثانية."));
        } else if (s.availMemMb >= 0) {
            out.add(new Check("memory", Level.OK,
                "Memory: ~" + s.availMemMb + " MB free RAM.",
                "الذاكرة: ~" + s.availMemMb + " ميجا رام حر.", "", ""));
        }

        if (s.freeStorageMb >= 0 && s.freeStorageMb < 500) {
            out.add(new Check("storage", Level.WARN,
                "Storage: only ~" + s.freeStorageMb + " MB free — new "
                    + "model installs (1–3 GB) will fail until space "
                    + "is freed.",
                "التخزين: المساحة الحرة قليلة — تثبيت نماذج جديدة بيفشل.",
                "Free a few GB, then install models.",
                "حرّر كم جيجا ثم ثبّت النماذج."));
        } else if (s.freeStorageMb >= 0) {
            out.add(new Check("storage", Level.OK,
                "Storage: ~" + (s.freeStorageMb / 1024) + " GB free.",
                "التخزين: ~" + (s.freeStorageMb / 1024) + " جيجا حر.",
                "", ""));
        }

        out.add(new Check("safety", Level.INFO,
            "Safety: Strict Mode " + (s.strictMode ? "ON (confirm "
                + "every model action)" : "OFF (confirm only risky "
                + "actions, two-step)")
                + "; banking/password/OTP apps always hard-denied; "
                + "internet only for downloads you tap.",
            "الأمان: الوضع الصارم " + (s.strictMode ? "شغال" : "مطفي "
                + "(تأكيد للأفعال الخطرة فقط)") + "؛ تطبيقات البنوك "
                + "وكلمات المرور ممنوعة دائمًا.", "", ""));
        return out;
    }

    public static int count(List<Check> checks, Level level) {
        int n = 0;
        if (checks != null) for (Check c : checks) if (c.level == level) n++;
        return n;
    }

    /** Logs-safe one-liner: counts only, no device details. */
    public static String logSummary(Snapshot s) {
        List<Check> cs = checks(s);
        return "health: " + count(cs, Level.BLOCK) + " blocked, "
                + count(cs, Level.WARN) + " warnings, "
                + count(cs, Level.OK) + " ok";
    }

    /** Full user-facing report. Capabilities first (what works NOW),
     *  then every check, then the single most important fix. */
    public static String render(Snapshot s, boolean arabic) {
        if (s == null) s = new Snapshot();
        List<Check> cs = checks(s);
        int block = count(cs, Level.BLOCK), warn = count(cs, Level.WARN);
        StringBuilder b = new StringBuilder();
        if (arabic) {
            b.append(block > 0 ? "فحص الحالة: فيه أشياء معطلة ("
                        + block + ") تحتاج إصلاحًا."
                     : warn > 0 ? "فحص الحالة: شغال، مع تنبيهات ("
                        + warn + ")."
                     : "فحص الحالة: كل شيء شغال ✓");
            b.append("\nيشتغل الآن: الأوامر السريعة والأدوات والملاحظات");
            if (s.accessibilityOn) b.append(" + التحكم بالشاشة");
            if (s.micGranted && (s.asrInstalled || s.androidRecognizer))
                b.append(" + الصوت");
            if (s.nativeOk && s.executorName != null)
                b.append(" + مهام النموذج");
            b.append(".");
        } else {
            b.append(block > 0 ? "Health check: " + block
                        + " thing(s) blocked — fixes below."
                     : warn > 0 ? "Health check: working, with " + warn
                        + " warning(s)."
                     : "Health check: everything working ✓");
            b.append("\nWorks now: quick commands, tools, notes");
            if (s.accessibilityOn) b.append(" + screen control");
            if (s.micGranted && (s.asrInstalled || s.androidRecognizer))
                b.append(" + voice");
            if (s.nativeOk && s.executorName != null)
                b.append(" + model tasks");
            b.append(".");
        }
        for (Check c : cs) {
            b.append('\n').append(icon(c.level)).append(' ')
             .append(arabic ? c.ar : c.en);
        }
        Check first = null;
        for (Check c : cs) if (c.level == Level.BLOCK) { first = c; break; }
        if (first == null)
            for (Check c : cs) if (c.level == Level.WARN) { first = c; break; }
        if (first != null) {
            String fix = arabic ? first.fixAr : first.fixEn;
            if (fix != null && !fix.isEmpty())
                b.append('\n').append(arabic ? "أصلح أولًا: " : "Fix first: ")
                 .append(fix);
        }
        return b.toString();
    }

    private static String icon(Level l) {
        switch (l) {
            case OK: return "✓";
            case WARN: return "⚠";
            case BLOCK: return "✕";
            default: return "ℹ";
        }
    }

    /** Model names come from our catalog, but never trust a string
     *  into a report unchecked: strip control/bidi chars, cap length. */
    public static String clean(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < 60; i++) {
            char c = s.charAt(i);
            if (c < 0x20 || (c >= 0x202A && c <= 0x202E)
                    || (c >= 0x2066 && c <= 0x2069) || c == 0xFEFF)
                continue;
            b.append(c);
        }
        return b.toString().trim();
    }
}
