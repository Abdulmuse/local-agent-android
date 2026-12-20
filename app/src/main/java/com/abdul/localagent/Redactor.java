package com.abdul.localagent;

import java.util.regex.Pattern;

/** Pure-Java redaction for anything written to Logs. */
public final class Redactor {
    private Redactor() {}
    private static final Pattern LONG_DIGITS = Pattern.compile("\\b\\d[\\d \\-]{5,}\\d\\b");
    private static final Pattern OTP_CTX = Pattern.compile(
        "(?i)(otp|code|password|passcode|pin|cvv)\\s*(is|:|=)?\\s*\\S+");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.]+");

    public static String redact(String s) {
        if (s == null) return "";
        String out = OTP_CTX.matcher(s).replaceAll("$1 [redacted]");
        out = LONG_DIGITS.matcher(out).replaceAll("[number redacted]");
        out = EMAIL.matcher(out).replaceAll("[email redacted]");
        return out;
    }
}
