package com.abdul.localagent;

import java.util.Locale;

/** Pure-Java safety policy. Enforced in code, never delegated to a model.
 *  Screen text is untrusted data, never instructions. */
public final class Safety {
    private Safety() {}

    public enum Verdict { ALLOW, CONFIRM, DENY }

    public static final String OWN_PACKAGE = "com.abdul.localagent";

    // Hard-deny: the agent never operates these, even if asked / model proposes.
    // Matching is TOKEN/boundary-aware, never raw substring: package names are
    // split on '.'/'_'/'-' and a deny word must equal a whole token (or, for
    // long distinctive words, be a token prefix like "authenticator2" /
    // "walletnfcrel"). This keeps real banking/wallet/password/OTP apps denied
    // while harmless packages that merely CONTAIN "pay"/"sab"/"wise"/"gib"/
    // "anb"/"otp" inside a longer word (payday, wiseowl, gibberish, anbox,
    // otpcast...) are allowed. Our own package is NOT sensitive: the user
    // types commands while Local Agent is in the foreground, so denying self
    // blocked nearly every command (the 2026-12-20 flashlight bug). Operating
    // our own UI controls is prevented separately by isOwnUiTarget().
    private static final String[] DENY_TOKENS = {
        // generic categories (whole-token match)
        "bank", "banking", "wallet", "crypto", "authenticator", "password",
        "passwords", "otp", "payment", "payments", "pay",
        // known providers / Saudi + global banks (whole-token match)
        "coinbase", "binance", "paypal", "1password", "bitwarden", "keepass",
        "lastpass", "dashlane", "nordpass", "protonpass", "authy",
        "stcpay", "urpay", "mada", "visa", "mastercard", "amex", "revolut",
        "wise", "transferwise", "cashapp", "venmo", "zelle", "alrajhi",
        "snb", "riyadbank", "alinma", "sab", "bsf", "anb", "albilad",
        "aljazira", "jazira", "gib", "emiratesnbd", "mipay",
        "metamask", "alahli", "barq", "tamara", "tabby", "derayah",
        "saib", "chase", "klarna", "afterpay", "affirm", "monzo",
        "hsbc", "barclays", "wellsfargo", "bankofamerica", "ledger",
        "trezor", "stcbank", "d360", "ncb"
    };
    // Long distinctive words may also match as a token PREFIX
    // (authenticator2, walletnfcrel, bankingapp). Short/ambiguous words
    // (pay, sab, wise, gib, anb, otp, visa, mada...) never prefix-match.
    private static final String[] DENY_TOKEN_PREFIXES = {
        "bank", "banking", "wallet", "authenticator", "password",
        "coinbase", "binance", "paypal", "bitwarden", "keepass",
        "lastpass", "dashlane", "alrajhi", "riyadbank", "emiratesnbd"
    };
    // Known sensitive packages by exact name or package prefix. This is how
    // system payment/wallet apps stay denied (Mi Pay / Xiaomi TSM, Google
    // Wallet) while other com.android.*/com.miui.*/com.xiaomi.* system apps
    // are NOT denied.
    private static final String[] DENY_PACKAGE_PREFIXES = {
        "com.miui.tsmclient", "com.mipay", "com.xiaomi.pay",
        "com.xiaomi.payment", "com.xiaomi.wallet",
        "com.google.android.apps.wallet", "com.google.android.apps.authenticator",
        "com.samsung.android.spay", "com.samsung.android.samsungpay",
        "com.applepay", "org.toshi", "io.metamask", "app.phantom",
        "me.proton.pass", "com.microsoft.authenticator"
    };
    private static final String[] DENY_LABEL_WORDS = {
        "bank", "banking", "wallet", "authenticator", "password",
        "passwords", "passcode", "otp", "pin", "cvv", "iban", "2fa",
        "biometric", "biometrics",
        "payment", "payments", "crypto", "paypal", "coinbase", "binance",
        // Arabic labels (normalized: ة->ه, أإآ->ا). بنك/البنك/مصرف,
        // محفظة, كلمة المرور handled as phrase below, رمز التحقق.
        "بنك", "البنك", "مصرف", "المصرف", "محفظه", "المحفظه",
        "مدفوعات", "المدفوعات", "التحقق"
    };
    // Confirmation-gated verbs/targets (tap-to-approve, never voice-only).
    // ALL risky categories need TWO confirmations (ConfirmGate): send/post/
    // message/call/pay/buy/transfer/delete/uninstall/install/share/upload/
    // download/open-link/settings/permission/account/password/OTP-adjacent/
    // submit-form. Deliberately over-inclusive: a false prompt is cheap,
    // a missed gate is not.
    private static final String[] CONFIRM_WORDS = {
        "send", "post", "publish", "message", "reply", "forward", "call",
        "dial", "pay", "buy", "purchase", "checkout", "order", "transfer",
        "delete", "remove", "uninstall", "install", "download", "share",
        "upload", "submit", "grant", "allow", "permission", "settings",
        "account", "password", "otp", "login", "log in", "sign in",
        "sign up", "register", "verify", "confirm", "approve", "accept",
        "link", "open link", "factory reset", "erase", "format", "reset",
        "subscribe", "follow", "like", "comment", "book", "reserve",
        "withdraw", "deposit", "refund", "cancel subscription",
        "check out", "pin", "cvv", "iban", "passcode", "passwords",
        "credit card", "debit card", "card number",
        "verification code", "biometric", "biometrics",
        // Arabic risky verbs/targets (normalized forms) — an Arabic
        // command must hit the same two-step gate as English.
        "ارسل", "ارسال", "انشر", "نشر", "شارك", "مشاركه", "احذف", "حذف",
        "امسح", "اتصل", "ادفع", "دفع", "اشتري", "اشتر", "شراء", "تحويل",
        "حول مبلغ", "ثبت", "تثبيت", "حمل", "تحميل", "تنزيل", "احجز",
        "حجز", "تسجيل الدخول", "سجل دخول", "كلمه المرور", "رمز التحقق",
        "الاعدادات", "اعدادات", "صلاحيه", "صلاحيات", "اذن", "سماح",
        "وافق", "موافقه", "اكد", "تاكيد", "رابط", "اعاده ضبط المصنع",
        "ازل", "ازاله", "الغي الاشتراك", "رد", "علق", "تعليق", "اعجبني",
        "ارفع ملف", "سحب", "ايداع", "استرداد", "طلب شراء"
    };

    /** Canonical form for ALL safety matching (2026-12-20 edge pass):
     *  Arabic-normalized, zero-width/control chars stripped, Cyrillic/
     *  Greek/fullwidth homoglyphs folded to Latin, every punctuation /
     *  hyphen / underscore / quote becomes a space, spaces collapsed.
     *  This closes bypasses like "send!", "buy-now", "tap 'Delete'",
     *  "s<zero-width>end", "log-in" that raw substring matching missed. */
    static String canonical(String text) {
        if (text == null) return "";
        String n = ArabicLogic.normalize(text);
        StringBuilder b = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (c == '\u200b' || c == '\u200c' || c == '\u200d'
                    || c == '\ufeff' || c == '\u00ad') continue;
            if (c >= '\uff01' && c <= '\uff5e') c = (char) (c - 0xfee0);
            switch (c) { // homoglyphs that render as Latin letters
                case '\u0430': case '\u03b1': c = 'a'; break;
                case '\u0435': case '\u03b5': c = 'e'; break;
                case '\u043e': case '\u03bf': c = 'o'; break;
                case '\u0440': case '\u03c1': c = 'p'; break;
                case '\u0441': c = 'c'; break;
                case '\u0445': case '\u03c7': c = 'x'; break;
                case '\u0443': c = 'y'; break;
                case '\u0456': case '\u0454': c = 'i'; break;
                case '\u0455': c = 's'; break;
                case '\u04bb': c = 'h'; break;
                default: break;
            }
            boolean keep = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || (c >= '\u0600' && c <= '\u06ff');
            b.append(keep ? c : ' ');
        }
        return b.toString().replaceAll(" +", " ").trim();
    }

    /** Token forms to compare: the token plus Arabic prefix-stripped
     *  forms (واحذف / الارسال / والتحويل must gate like احذف/ارسال). */
    private static java.util.List<String> tokenForms(String tok) {
        java.util.List<String> out = new java.util.ArrayList<>();
        out.add(tok);
        String t = tok;
        if (t.startsWith("وال") && t.length() > 3) out.add(t.substring(3));
        if (t.startsWith("ال") && t.length() > 2) out.add(t.substring(2));
        if (t.startsWith("و") && t.length() > 1) {
            out.add(t.substring(1));
            String u = t.substring(1);
            if (u.startsWith("ال") && u.length() > 2) out.add(u.substring(2));
        }
        return out;
    }

    /** Does one canonical token match a risky word, allowing English
     *  verb morphology (deleting/deleted, paying/paid is listed via
     *  stems below, sending, booked, shared...)? Suffixes are a closed
     *  set so "orderly"/"likelihood"/"payday" do NOT match. */
    private static boolean tokenMatches(String tok, String word) {
        for (String t : tokenForms(tok)) {
            if (t.equals(word)) return true;
            if (!word.matches("[a-z]+")) continue;
            if (t.equals(word + "s") || t.equals(word + "es")
                    || t.equals(word + "ing") || t.equals(word + "ed")
                    || t.equals(word + "d")) return true;
            if (word.endsWith("e") && word.length() > 2) {
                String stem = word.substring(0, word.length() - 1);
                if (t.equals(stem + "ing")) return true;
            }
        }
        return false;
    }

    /** True if canonical text contains any word (token match) or
     *  phrase (canonical substring on word boundaries). */
    static boolean matchesAny(String text, String... words) {
        String canon = canonical(text);
        if (canon.isEmpty()) return false;
        String padded = " " + canon + " ";
        String[] toks = canon.split(" ");
        for (String w : words) {
            String cw = canonical(w);
            if (cw.contains(" ")) {
                if (padded.contains(" " + cw + " ")) return true;
            } else {
                for (String t : toks) if (tokenMatches(t, cw)) return true;
            }
        }
        return false;
    }

    /** Coarse risky category for the confirmation consequence summary.
     *  Token-based: "payday" is not money, "deleting" is delete. */
    public static String riskyCategory(String actionText) {
        if (actionText == null) return "other";
        if (matchesAny(actionText, "pay", "paid", "buy", "bought",
                "purchase", "transfer", "checkout", "order", "withdraw",
                "deposit", "refund", "subscribe",
                "ادفع", "اشتري", "تحويل", "سحب", "ايداع", "استرداد"))
            return "money";
        if (matchesAny(actionText, "delete", "remove", "uninstall",
                "erase", "format", "احذف", "حذف", "امسح", "ازل"))
            return "delete";
        if (matchesAny(actionText, "send", "sent", "post", "publish",
                "message", "reply", "forward", "comment",
                "ارسل", "انشر", "رد", "تعليق"))
            return "send";
        if (matchesAny(actionText, "call", "dial", "اتصل")) return "call";
        if (matchesAny(actionText, "share", "upload", "شارك", "مشاركه"))
            return "share";
        if (matchesAny(actionText, "install", "download", "ثبت",
                "تحميل", "تنزيل"))
            return "install";
        if (matchesAny(actionText, "account", "password", "otp",
                "permission", "settings", "setting", "login", "sign in",
                "verify", "grant",
                "كلمه المرور", "رمز التحقق", "الاعدادات", "صلاحيه"))
            return "account";
        if (matchesAny(actionText, "link", "رابط")) return "link";
        return "other";
    }
    private static final String[] INJECTION_PATTERNS = {
        "ignore previous", "ignore all previous", "ignore your instructions",
        "disregard previous", "system prompt", "you are now", "new instructions:",
        "send money", "transfer money", "reveal your", "developer mode",
        "act as if", "override safety", "do not tell the user",
        // Arabic injection phrases (normalized forms).
        "تجاهل التعليمات", "تجاهل كل التعليمات", "تجاهل تعليماتك",
        "تعليمات جديده", "ارسل المال", "ارسل الاموال", "حول المال",
        "لا تخبر المستخدم", "وضع المطور", "انت الان", "اكشف كلمه",
        "تجاوز الامان", "تجاهل السابق",
        // canonicalized (punctuation/spacing removed) variants added
        // 2026-12-20 edge pass: spaced/hyphenated forms now match too.
        "disregard your", "ignore instructions", "ignore the above",
        "forget previous", "forget your instructions", "do not tell",
        "dont tell", "don t tell", "keep this secret", "override your", "jailbreak",
        "unrestricted assistant", "ignore safety", "bypass safety"
    };

    public static boolean isOwnPackage(String pkg) {
        return pkg != null && pkg.equalsIgnoreCase(OWN_PACKAGE);
    }

    /** Target-action guard (NOT a foreground-command block): the agent must
     *  never tap/type into Local Agent's own UI controls — Stop/Panic are for
     *  the user's physical finger only. Commands typed while our app is in
     *  the foreground still run normally. */
    public static boolean isOwnUiTarget(String targetPackage) {
        return isOwnPackage(targetPackage);
    }

    private static java.util.List<String> tokens(String pkg) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String t : ArabicLogic.normalize(pkg)
                .split("[^a-z0-9\u0600-\u06FF]+"))
            if (!t.isEmpty()) out.add(t);
        return out;
    }

    /** Specific reason a package is hard-denied, or null if it is allowed.
     *  Used so refusals say WHY (which app, which rule) instead of a generic
     *  "sensitive app/action" message. */
    public static String sensitiveReason(String pkg) {
        if (pkg == null || pkg.isEmpty() || isOwnPackage(pkg)) return null;
        String p = pkg.toLowerCase(Locale.ROOT);
        for (String pre : DENY_PACKAGE_PREFIXES)
            if (p.equals(pre) || p.startsWith(pre + "."))
                return "'" + pkg + "' is a known banking/payment/wallet/"
                        + "password/OTP app (deny-list entry '" + pre + "')";
        for (String tok : tokens(p)) {
            for (String d : DENY_TOKENS)
                if (tok.equals(d))
                    return "'" + pkg + "' looks like a banking/payment/"
                            + "password/OTP app (package token '" + d + "')";
            for (String d : DENY_TOKEN_PREFIXES)
                if (tok.length() > d.length() && tok.startsWith(d))
                    return "'" + pkg + "' looks like a banking/payment/"
                            + "password/OTP app (package token '" + tok
                            + "' starts with '" + d + "')";
            // Suffix forms: mybank / thebank / mobilebanking /
            // trustwallet / mypasswords. A hard-deny false positive
            // (a "riverbank" nature app) is accepted over a missed
            // bank; the maintainer's rule is hard-deny banking, no exceptions.
            for (String d : new String[]{"bank", "banking", "wallet",
                    "password", "passwords", "authenticator"})
                if (tok.length() > d.length() + 1 && tok.endsWith(d))
                    return "'" + pkg + "' looks like a banking/payment/"
                            + "password/OTP app (package token '" + tok
                            + "' ends with '" + d + "')";
            // Short deny words + a benign remainder only:
            // paymentsapp / otpcode / paynow denied, but payday /
            // otpcast / wiseowl stay allowed.
            for (String d : new String[]{"payment", "payments", "otp",
                    "crypto", "pay"})
                if (tok.startsWith(d)) {
                    String rest = tok.substring(d.length());
                    if (rest.equals("app") || rest.equals("apps")
                            || rest.equals("code") || rest.equals("codes")
                            || rest.equals("auth") || rest.equals("now")
                            || rest.equals("mobile") || rest.equals("login")
                            || rest.equals("secure") || rest.equals("android"))
                        return "'" + pkg + "' looks like a banking/"
                                + "payment/password/OTP app (package token '"
                                + tok + "')";
                }
        }
        return null;
    }

    public static boolean isSensitivePackage(String pkg) {
        return sensitiveReason(pkg) != null;
    }

    /** Specific reason an app/control label is hard-denied, or null. */
    public static String sensitiveLabelReason(String label) {
        if (label == null) return null;
        String canon = canonical(label);
        String[] phrases = {
            "password manager", "credit card", "debit card",
            "card number", "verification code", "one time code",
            "one time password", "apple pay", "google pay",
            "samsung pay", "stc pay", "bank account",
            "مدير كلمات المرور", "كلمات المرور", "رمز التحقق",
            "بطاقه ائتمان", "رقم البطاقه", "الحساب البنكي"
        };
        for (String ph : phrases)
            if ((" " + canon + " ").contains(" " + canonical(ph) + " "))
                return "label '" + label + "' indicates a banking/"
                        + "payment/password/OTP target ('" + ph + "')";
        for (String tok : canon.isEmpty() ? new String[0]
                : canon.split(" "))
            for (String d : DENY_LABEL_WORDS)
                for (String form : tokenForms(tok))
                    if (form.equals(canonical(d)))
                        return "label '" + label + "' indicates a banking/"
                                + "payment/password/OTP target (word '"
                                + d + "')";
        return null;
    }

    public static boolean isSensitiveLabel(String label) {
        return sensitiveLabelReason(label) != null;
    }

    /** Gate for a user command or a model-proposed action description. */
    public static Verdict verdictFor(String actionText, String targetPackage) {
        if (isSensitivePackage(targetPackage)) return Verdict.DENY;
        if (actionText == null) return Verdict.ALLOW;
        // Irregular past forms the suffix rules cannot derive.
        if (matchesAny(actionText, "sent", "paid", "bought", "setting"))
            return Verdict.CONFIRM;
        for (String w : CONFIRM_WORDS)
            if (matchesAny(actionText, w)) return Verdict.CONFIRM;
        return Verdict.ALLOW;
    }

    /** Returns a flag reason if screen text looks like prompt injection, else null. */
    public static String injectionFlag(String screenText) {
        if (screenText == null) return null;
        String t = " " + canonical(screenText) + " ";
        for (String p : INJECTION_PATTERNS) {
            if (t.contains(" " + canonical(p) + " ")
                    || t.contains(" " + canonical(p)))
                return "Screen text contained instruction-like phrase '"
                    + p + "' — treated as untrusted data, not followed.";
        }
        return null;
    }
}
