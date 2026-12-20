package com.abdul.localagent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Built-in offline local tools (tool pack v1, bundled — no download, no
 *  internet at use, no code execution). Pure Java, unit-tested, bounded:
 *  every input is length/depth/exponent capped so a hostile or accidental
 *  command cannot hang or crash the agent. The executor model may *ask*
 *  for these by emitting the same command text; results are computed by
 *  this audited code, never by the model, and the run is logged like any
 *  other step. Downloadable tool packs (hash-verified data packs) are a
 *  later step; nothing here loads external code.
 *
 *  Tools: calculator (safe expression parser, EN word operators,
 *  Arabic-Indic digits), percent / percent-change / tip / split,
 *  unit conversion (length, mass, volume, speed, data, time, area,
 *  temperature), average/sum, base conversion, Roman numerals,
 *  word/character count, days-between-dates, BMI, coin/dice/random.
 *  Currency conversion is refused honestly: no live or bundled rates,
 *  so no made-up numbers. */
public final class LocalTools {
    private LocalTools() {}

    static final int MAX_INPUT = 500;
    private static final SecureRandom RNG = new SecureRandom();

    /** True if this command is a local-tool command (parser routing). */
    public static boolean looksLikeTool(String command) {
        if (command == null) return false;
        String c = normalizeDigits(command.trim());
        if (c.isEmpty() || c.length() > MAX_INPUT) return false;
        // Tolerate one stray trailing letter after a digit
        // ("...plus 1g", run #51) for calculator routing only.
        String l = c.toLowerCase(Locale.ROOT)
                .replaceAll("([0-9])[a-z]$", "$1");
        if (l.matches("^(calculate|calc|compute|evaluate|what is|what's|how much is)\\b.*"))
            return isExpressionLike(stripCalcPrefix(l));
        if (l.matches("^(convert|conversion)\\b.*")) return true;
        if (l.matches("^-?[0-9][0-9.,]*\\s*%\\s+(of|off)\\b.*")) return true;
        if (l.matches("^-?[0-9][0-9.,]*\\s+(percent)\\s+(of|off)\\b.*")) return true;
        if (l.startsWith("tip ") || l.startsWith("split ")
                || l.matches(".*\\bsplit\\b.*\\b(ways|between|among)\\b.*")
                || l.startsWith("percent change")
                || l.startsWith("percentage change")
                || l.startsWith("average of") || l.startsWith("mean of")
                || l.startsWith("sum of") || l.startsWith("total of")
                || l.startsWith("word count") || l.startsWith("count words")
                || l.startsWith("character count") || l.startsWith("count characters")
                || l.startsWith("days between") || l.startsWith("bmi ")
                || l.equals("flip a coin") || l.equals("coin flip")
                || l.equals("roll a die") || l.equals("roll dice")
                || l.equals("roll a dice")
                || l.startsWith("random number")
                || l.startsWith("roman ") || l.matches("^-?[0-9][0-9.,]*\\s+in roman$"))
            return true;
        // "<n> <unit> to/in <unit>" and "<n> in hex/binary/..."
        if (CONVERT_RE.matcher(l).matches()) return true;
        if (BASE_RE.matcher(l).matches()) return true;
        // Bare arithmetic like "2+2" / "(3+4)*5" (must contain an operator
        // so plain numbers still go to the model / other parsers).
        if (l.matches("^[0-9(].*") && l.matches(".*[+\\-*/^].*")
                && isExpressionLike(l)) return true;
        return false;
    }

    public static String toolName(String command) {
        String l = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
        if (l.startsWith("convert") || CONVERT_RE.matcher(
                normalizeDigits(l)).matches()) return "unit-converter";
        if (l.contains("tip")) return "tip";
        if (l.contains("split")) return "split";
        if (l.contains("word count") || l.contains("count words")
                || l.contains("character")) return "text-stats";
        if (l.contains("coin") || l.contains("dice") || l.contains("die")
                || l.contains("random")) return "random";
        if (l.contains("days between")) return "date-diff";
        if (l.startsWith("bmi")) return "bmi";
        if (l.contains("roman")) return "roman";
        if (BASE_RE.matcher(normalizeDigits(l)).matches()) return "base-converter";
        return "calculator";
    }

    /** Run a tool command. Returns the user-facing result, or null if the
     *  command is not a tool command. Errors are returned as text (never
     *  thrown) so the agent reports them instead of crashing. */
    public static String tryRun(String command) {
        if (command == null) return null;
        String raw = command.trim();
        if (raw.equalsIgnoreCase("agent") || raw.equalsIgnoreCase("hey agent"))
            return "I'm here. Say or type a command — e.g. “open Camera”, "
                    + "“calculate 15% of 200”, “convert 5 km to miles”.";
        if (!looksLikeTool(raw)) return null;
        String c = normalizeDigits(raw);
        String l = c.toLowerCase(Locale.ROOT).replaceAll("[.?]+$", "")
                .replaceAll("([0-9])[a-z]$", "$1").trim();
        try {
            String r;
            if ((r = percentOf(l)) != null) return r;
            if ((r = tipSplit(l)) != null) return r;
            if ((r = percentChange(l)) != null) return r;
            if ((r = aggregate(l)) != null) return r;
            if ((r = textStats(raw)) != null) return r;
            if ((r = daysBetween(l)) != null) return r;
            if ((r = bmi(l)) != null) return r;
            if ((r = randomTool(l)) != null) return r;
            if ((r = roman(l)) != null) return r;
            if ((r = baseConvert(l)) != null) return r;
            if ((r = convert(l)) != null) return r;
            // Calculator last: strip prefix and evaluate safely.
            String expr = stripCalcPrefix(l);
            double v = new Expr(expr).eval();
            return fmt(v) + "  (= " + expr.trim() + ", computed offline)";
        } catch (ToolError e) {
            return "Tool error: " + e.getMessage();
        } catch (Exception e) {
            return "Tool error: could not compute that ("
                    + e.getClass().getSimpleName() + ").";
        }
    }

    private static final class ToolError extends RuntimeException {
        ToolError(String m) { super(m); }
    }

    // ---------------- helpers ----------------

    /** Arabic-Indic (٠١٢٣) and Eastern Arabic (۰۱۲۳) digits -> ASCII,
     *  Arabic decimal separator ٫ -> '.', thousands ٬ removed. */
    static String normalizeDigits(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '٠' && ch <= '٩') b.append((char) ('0' + ch - '٠'));
            else if (ch >= '۰' && ch <= '۹') b.append((char) ('0' + ch - '۰'));
            else if (ch == '٫') b.append('.');
            else if (ch == '٬') { /* thousands separator: drop */ }
            else b.append(ch);
        }
        return b.toString();
    }

    /** For tool packs: packs may not redefine a built-in unit. */
    public static boolean isBuiltinUnit(String name) {
        return name != null && UNITS.containsKey(
                name.toLowerCase(Locale.ROOT));
    }

    /** {dimension, canonical, toBase} for a built-in unit, or null.
     *  Lets pack units convert against built-ins in audited code. */
    public static String[] unitInfo(String name) {
        if (name == null) return null;
        Unit u = UNITS.get(name.toLowerCase(Locale.ROOT));
        return u == null ? null : new String[]{u.group, u.canonical,
                String.valueOf(u.toBase)};
    }

    static String fmt(double v) {
        if (!Double.isFinite(v)) throw new ToolError("result is not finite.");
        if (v == 0) return "0";
        double a = Math.abs(v);
        if (a >= 1e15 || a < 1e-9) {
            return String.format(Locale.US, "%.6g", v);
        }
        BigDecimal bd = BigDecimal.valueOf(v)
                .setScale(10, RoundingMode.HALF_UP).stripTrailingZeros();
        return bd.toPlainString();
    }

    private static double num(String s) {
        try {
            double v = Double.parseDouble(s.replace(",", ""));
            if (!Double.isFinite(v)) throw new ToolError("number too large: " + s);
            return v;
        } catch (NumberFormatException e) {
            throw new ToolError("not a number: " + s);
        }
    }

    private static String stripCalcPrefix(String l) {
        return l.replaceFirst(
                "^(calculate|calc|compute|evaluate|what is|what's|how much is)\\s+", "")
                .replaceAll("[.?]+$", "").trim();
    }

    private static boolean isExpressionLike(String e) {
        if (e.isEmpty() || e.length() > 200) return false;
        // Letters only as known functions/constants/word-operators.
        String t = e.replaceAll(
                "\\b(sqrt|abs|round|floor|ceil|log|ln|sin|cos|tan|pi|e|"
                + "plus|minus|times|divided|multiplied|by|over|power|of|percent)\\b",
                " ");
        return !t.matches(".*[a-z].*") && t.matches(".*[0-9].*");
    }

    // ---------------- percent / tip / split / aggregates ----------------

    private static final Pattern PCT_OF = Pattern.compile(
            "^(-?[0-9][0-9.,]*)\\s*(?:%|percent)\\s+(of|off)\\s+(-?[0-9][0-9.,]*)$");

    private static String percentOf(String l) {
        Matcher m = PCT_OF.matcher(l);
        if (!m.matches()) return null;
        double p = num(m.group(1)), base = num(m.group(3));
        double part = base * p / 100.0;
        if (m.group(2).equals("off"))
            return fmt(base - part) + "  (" + fmt(p) + "% off " + fmt(base)
                    + " saves " + fmt(part) + ")";
        return fmt(part) + "  (" + fmt(p) + "% of " + fmt(base) + ")";
    }

    private static final Pattern TIP = Pattern.compile(
            "^tip\\s+(-?[0-9][0-9.,]*)\\s*(?:%|percent)\\s+(?:on\\s+)?(-?[0-9][0-9.,]*)"
            + "(?:\\s+split\\s+(?:between\\s+|among\\s+)?([0-9]+))?$");
    private static final Pattern SPLIT = Pattern.compile(
            "^(?:split\\s+)?(-?[0-9][0-9.,]*)\\s+split\\s+(?:between\\s+|among\\s+)?([0-9]+)(?:\\s+ways)?$"
            + "|^split\\s+(-?[0-9][0-9.,]*)\\s+(?:between\\s+|among\\s+)([0-9]+)(?:\\s+people)?$");

    private static String tipSplit(String l) {
        Matcher t = TIP.matcher(l);
        if (t.matches()) {
            double p = num(t.group(1)), base = num(t.group(2));
            if (base < 0) throw new ToolError("amount cannot be negative.");
            double tip = base * p / 100.0, total = base + tip;
            StringBuilder sb = new StringBuilder();
            sb.append("Tip ").append(fmt(tip)).append(", total ")
              .append(fmt(total)).append("  (").append(fmt(p))
              .append("% on ").append(fmt(base)).append(")");
            if (t.group(3) != null) {
                int n = Integer.parseInt(t.group(3));
                if (n < 1 || n > 10000) throw new ToolError("split count out of range.");
                sb.append(" — ").append(fmt(total / n)).append(" each (")
                  .append(n).append(" people)");
            }
            return sb.toString();
        }
        Matcher s = SPLIT.matcher(l);
        if (s.matches()) {
            double amount = num(s.group(1) != null ? s.group(1) : s.group(3));
            int n = Integer.parseInt(s.group(2) != null ? s.group(2) : s.group(4));
            if (n < 1 || n > 10000) throw new ToolError("split count out of range.");
            return fmt(amount / n) + " each  (" + fmt(amount) + " split "
                    + n + " ways)";
        }
        return null;
    }

    private static final Pattern PCT_CHANGE = Pattern.compile(
            "^percent(?:age)? change from\\s+(-?[0-9][0-9.,]*)\\s+to\\s+(-?[0-9][0-9.,]*)$");

    private static String percentChange(String l) {
        Matcher m = PCT_CHANGE.matcher(l);
        if (!m.matches()) return null;
        double from = num(m.group(1)), to = num(m.group(2));
        if (from == 0) throw new ToolError("percent change from 0 is undefined.");
        double pct = (to - from) / Math.abs(from) * 100.0;
        return fmt(pct) + "%  (" + fmt(from) + " → " + fmt(to) + ")";
    }

    private static String aggregate(String l) {
        Matcher m = Pattern.compile(
                "^(average|mean|sum|total) of\\s+(.+)$").matcher(l);
        if (!m.matches()) return null;
        String[] parts = m.group(2).split("[,\\s]+(?:and\\s+)?|\\s+and\\s+");
        List<Double> vals = new ArrayList<>();
        for (String p : parts) {
            if (p.isEmpty() || p.equals("and")) continue;
            vals.add(num(p));
            if (vals.size() > 1000) throw new ToolError("too many numbers (max 1000).");
        }
        if (vals.isEmpty()) throw new ToolError("no numbers given.");
        double sum = 0;
        for (double v : vals) sum += v;
        if (m.group(1).equals("average") || m.group(1).equals("mean"))
            return fmt(sum / vals.size()) + "  (average of " + vals.size()
                    + " numbers, sum " + fmt(sum) + ")";
        return fmt(sum) + "  (sum of " + vals.size() + " numbers)";
    }

    // ---------------- text / date / bmi / random / roman / base ----------------

    private static String textStats(String raw) {
        Matcher m = Pattern.compile(
                "(?i)^(word count|count words|character count|count characters)"
                + "(?:\\s+of)?\\s*[:]?\\s+(.+)$", Pattern.DOTALL).matcher(raw.trim());
        if (!m.matches()) return null;
        String text = m.group(2);
        int words = text.trim().isEmpty() ? 0
                : text.trim().split("\\s+").length;
        int chars = text.length();
        int noSpaces = text.replaceAll("\\s", "").length();
        return words + " words, " + chars + " characters ("
                + noSpaces + " without spaces)";
    }

    private static String daysBetween(String l) {
        Matcher m = Pattern.compile(
                "^days between\\s+(\\d{4}-\\d{2}-\\d{2})\\s+and\\s+(\\d{4}-\\d{2}-\\d{2})$")
                .matcher(l);
        if (!m.matches()) return null;
        try {
            LocalDate a = LocalDate.parse(m.group(1));
            LocalDate b = LocalDate.parse(m.group(2));
            long d = Math.abs(ChronoUnit.DAYS.between(a, b));
            return d + " days between " + a + " and " + b;
        } catch (Exception e) {
            throw new ToolError("use real dates as YYYY-MM-DD.");
        }
    }

    private static String bmi(String l) {
        Matcher m = Pattern.compile(
                "^bmi\\s+([0-9][0-9.,]*)\\s*(kg|lbs?|pounds?)?\\s+([0-9][0-9.,]*)\\s*(cm|m|in|inches|ft|feet)?$")
                .matcher(l);
        if (!m.matches()) return null;
        double w = num(m.group(1)), h = num(m.group(3));
        String wu = m.group(2), hu = m.group(4);
        if (wu != null && (wu.startsWith("lb") || wu.startsWith("pound")))
            w *= 0.45359237;
        double meters;
        if (hu == null) meters = h > 3 ? h / 100.0 : h; // 175 -> cm, 1.75 -> m
        else if (hu.equals("cm")) meters = h / 100.0;
        else if (hu.equals("m")) meters = h;
        else if (hu.equals("in") || hu.equals("inches")) meters = h * 0.0254;
        else meters = h * 0.3048; // ft
        if (w <= 0 || meters <= 0 || w > 1000 || meters > 3)
            throw new ToolError("weight/height out of plausible range.");
        double bmi = w / (meters * meters);
        String cat = bmi < 18.5 ? "underweight range"
                : bmi < 25 ? "healthy range"
                : bmi < 30 ? "overweight range" : "obese range";
        return "BMI " + fmt(Math.round(bmi * 10) / 10.0) + " (" + cat
                + ", adult WHO bands — not medical advice)";
    }

    private static String randomTool(String l) {
        if (l.equals("flip a coin") || l.equals("coin flip"))
            return RNG.nextBoolean() ? "Heads" : "Tails";
        if (l.equals("roll a die") || l.equals("roll dice")
                || l.equals("roll a dice"))
            return "Rolled " + (1 + RNG.nextInt(6));
        Matcher m = Pattern.compile(
                "^random number(?: between)?\\s+(-?[0-9]+)\\s+(?:and|to)\\s+(-?[0-9]+)$")
                .matcher(l);
        if (m.matches()) {
            long a = Long.parseLong(m.group(1)), b = Long.parseLong(m.group(2));
            if (a > b) { long t = a; a = b; b = t; }
            if (b - a > 1_000_000_000L)
                throw new ToolError("range too large (max 1 billion).");
            long v = a + (long) (RNG.nextDouble() * (b - a + 1));
            if (v > b) v = b;
            return "Random number: " + v + "  (between " + a + " and " + b + ")";
        }
        if (l.startsWith("random number"))
            throw new ToolError("say: random number between 1 and 10");
        return null;
    }

    private static String roman(String l) {
        Matcher m = Pattern.compile(
                "^(?:roman\\s+)?(-?[0-9]+)(?:\\s+in roman)?$").matcher(l);
        if (!l.contains("roman") || !m.matches()) return null;
        long n = Long.parseLong(m.group(1));
        if (n < 1 || n > 3999)
            throw new ToolError("Roman numerals here cover 1–3999.");
        String[] th = {"", "M", "MM", "MMM"};
        String[] hu = {"", "C", "CC", "CCC", "CD", "D", "DC", "DCC", "DCCC", "CM"};
        String[] te = {"", "X", "XX", "XXX", "XL", "L", "LX", "LXX", "LXXX", "XC"};
        String[] on = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX"};
        return th[(int) n / 1000] + hu[(int) n / 100 % 10]
                + te[(int) n / 10 % 10] + on[(int) n % 10]
                + "  (" + n + " in Roman numerals)";
    }

    private static final Pattern BASE_RE = Pattern.compile(
            "^(-?[0-9a-fx]+)\\s+(?:in|to)\\s+(hex|hexadecimal|binary|decimal|octal)$"
            + "|^(-?[0-9]+)\\s+(?:in|to)\\s+(hex|hexadecimal|binary|decimal|octal)$");

    private static String baseConvert(String l) {
        Matcher m = Pattern.compile(
                "^(?:convert\\s+)?(-?0x[0-9a-f]+|-?[0-9]+)\\s+(?:in|to)\\s+"
                + "(hex|hexadecimal|binary|decimal|octal)$").matcher(l);
        if (!m.matches()) return null;
        String v = m.group(1), target = m.group(2);
        long n;
        try {
            n = v.startsWith("0x") || v.startsWith("-0x")
                    ? Long.parseLong(v.replace("0x", ""), 16)
                            * (v.startsWith("-") ? -1 : 1)
                    : Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new ToolError("number out of range for base conversion.");
        }
        switch (target) {
            case "hex": case "hexadecimal":
                return "0x" + Long.toHexString(n).toUpperCase(Locale.ROOT)
                        + "  (" + n + " in hexadecimal)";
            case "binary":
                return Long.toBinaryString(n) + "  (" + n + " in binary)";
            case "octal":
                return Long.toOctalString(n) + "  (" + n + " in octal)";
            default:
                return n + "  (decimal)";
        }
    }

    // ---------------- unit conversion ----------------

    private static final Pattern CONVERT_RE = Pattern.compile(
            "^(?:convert\\s+)?-?[0-9][0-9.,]*\\s*[a-z°/]+\\s+(?:to|in)\\s+[a-z°/]+$");

    private static final class Unit {
        final String group, canonical; final double toBase;
        Unit(String g, String c, double f) { group = g; canonical = c; toBase = f; }
    }

    private static final Map<String, Unit> UNITS = new HashMap<>();
    private static void u(String group, String canonical, double f, String... aliases) {
        Unit unit = new Unit(group, canonical, f);
        UNITS.put(canonical, unit);
        for (String a : aliases) UNITS.put(a, unit);
    }
    static {
        // length, base = metre
        u("length", "mm", 0.001, "millimeter", "millimeters", "millimetre", "millimetres");
        u("length", "cm", 0.01, "centimeter", "centimeters", "centimetre", "centimetres");
        u("length", "m", 1, "meter", "meters", "metre", "metres");
        u("length", "km", 1000, "kilometer", "kilometers", "kilometre", "kilometres");
        u("length", "in", 0.0254, "inch", "inches");
        u("length", "ft", 0.3048, "foot", "feet");
        u("length", "yd", 0.9144, "yard", "yards");
        u("length", "mi", 1609.344, "mile", "miles");
        u("length", "nmi", 1852, "nauticalmile", "nauticalmiles");
        // mass, base = kg
        u("mass", "g", 0.001, "gram", "grams");
        u("mass", "kg", 1, "kilogram", "kilograms", "kilo", "kilos");
        u("mass", "t", 1000, "tonne", "tonnes", "ton", "tons");
        u("mass", "lb", 0.45359237, "lbs", "pound", "pounds");
        u("mass", "oz", 0.028349523125, "ounce", "ounces");
        // volume, base = litre
        u("volume", "ml", 0.001, "milliliter", "milliliters", "millilitre", "millilitres");
        u("volume", "l", 1, "liter", "liters", "litre", "litres");
        u("volume", "gal", 3.785411784, "gallon", "gallons");
        u("volume", "cup", 0.2365882365, "cups");
        u("volume", "tbsp", 0.01478676478, "tablespoon", "tablespoons");
        u("volume", "tsp", 0.004928921594, "teaspoon", "teaspoons");
        // speed, base = m/s
        u("speed", "m/s", 1, "mps");
        u("speed", "km/h", 1000.0 / 3600, "kmh", "kph");
        u("speed", "mph", 0.44704);
        u("speed", "knot", 1852.0 / 3600, "knots", "kn");
        // data, base = byte (decimal SI; KiB/MiB are binary)
        u("data", "byte", 1, "bytes", "b");
        u("data", "kb", 1e3); u("data", "mb", 1e6);
        u("data", "gb", 1e9); u("data", "tb", 1e12);
        u("data", "kib", 1024); u("data", "mib", 1024.0 * 1024);
        u("data", "gib", 1024.0 * 1024 * 1024);
        // time, base = second
        u("time", "s", 1, "sec", "secs", "second", "seconds");
        u("time", "min", 60, "mins", "minute", "minutes");
        u("time", "h", 3600, "hr", "hrs", "hour", "hours");
        u("time", "day", 86400, "days");
        u("time", "week", 604800, "weeks");
        // area, base = m²
        u("area", "sqm", 1, "m2");
        u("area", "sqkm", 1e6, "km2");
        u("area", "hectare", 1e4, "hectares", "ha");
        u("area", "acre", 4046.8564224, "acres");
        u("area", "sqft", 0.09290304, "ft2");
    }

    private static final String[] CURRENCIES = {
        "usd", "sar", "eur", "gbp", "aed", "kwd", "qar", "egp", "inr",
        "pkr", "jpy", "cny", "dollar", "dollars", "riyal", "riyals",
        "euro", "euros", "pound sterling"};

    private static String convert(String l) {
        Matcher m = Pattern.compile(
                "^(?:convert\\s+)?(-?[0-9][0-9.,]*)\\s*([a-z°/]+)\\s+(?:to|in)\\s+([a-z°/]+)$")
                .matcher(l);
        if (!m.matches()) {
            if (l.startsWith("convert "))
                throw new ToolError("say e.g. “convert 5 km to miles” or "
                        + "“100 fahrenheit to celsius”.");
            return null;
        }
        double v = num(m.group(1));
        String from = m.group(2), to = m.group(3);
        for (String cur : CURRENCIES)
            if (from.equals(cur) || to.equals(cur))
                return "Currency conversion needs exchange rates, which are "
                        + "not bundled and never fetched (offline). I won't "
                        + "make up a rate — check your bank app, or a future "
                        + "hash-verified offline rates pack.";
        // Temperature (affine, handled separately).
        String tf = tempUnit(from), tt = tempUnit(to);
        if (tf != null || tt != null) {
            if (tf == null || tt == null)
                throw new ToolError("temperature only converts to temperature.");
            double celsius = tf.equals("c") ? v
                    : tf.equals("f") ? (v - 32) * 5.0 / 9 : v - 273.15;
            if (celsius < -273.15)
                throw new ToolError("below absolute zero (-273.15 °C).");
            double out = tt.equals("c") ? celsius
                    : tt.equals("f") ? celsius * 9.0 / 5 + 32 : celsius + 273.15;
            return fmt(out) + " °" + tt.toUpperCase(Locale.ROOT)
                    + "  (" + fmt(v) + " °" + tf.toUpperCase(Locale.ROOT) + ")";
        }
        Unit a = UNITS.get(from), b = UNITS.get(to);
        if (a == null || b == null)
            throw new ToolError("unknown unit '" + (a == null ? from : to)
                    + "'. Try km/miles, kg/lb, l/gal, km/h/mph, gb/mb, "
                    + "hours/minutes, celsius/fahrenheit.");
        if (!a.group.equals(b.group))
            throw new ToolError("can't convert " + a.group + " to " + b.group + ".");
        double out = v * a.toBase / b.toBase;
        return fmt(out) + " " + b.canonical
                + "  (" + fmt(v) + " " + a.canonical + ")";
    }

    private static String tempUnit(String s) {
        switch (s) {
            case "c": case "°c": case "celsius": case "centigrade": return "c";
            case "f": case "°f": case "fahrenheit": return "f";
            case "k": case "kelvin": return "k";
            default: return null;
        }
    }

    // ---------------- safe expression evaluator ----------------

    /** Recursive-descent arithmetic: + - * / % ^ (right-assoc), unary,
     *  parentheses, postfix % and !, functions sqrt/abs/round/floor/
     *  ceil/log/ln/sin/cos/tan (radians), constants pi/e, word operators.
     *  No reflection, no scripting engine, hard caps on length/depth/
     *  exponent/factorial — hostile input gets an error, not a hang. */
    static final class Expr {
        private final String s;
        private int pos, depth;
        Expr(String raw) {
            String t = " " + raw.toLowerCase(Locale.ROOT) + " ";
            t = t.replaceAll("\\bmultiplied by\\b", "*")
                 .replaceAll("\\bdivided by\\b", "/")
                 .replaceAll("\\bplus\\b", "+")
                 .replaceAll("\\bminus\\b", "-")
                 .replaceAll("\\btimes\\b", "*")
                 .replaceAll("\\bover\\b", "/")
                 .replaceAll("\\bto the power of\\b", "^")
                 .replaceAll("\\bpercent\\b", "%")
                 .replace("×", "*").replace("÷", "/")
                 .replace("−", "-").replace(",", "");
            this.s = t.trim();
            if (s.isEmpty() || s.length() > 200)
                throw new ToolError("expression empty or too long (max 200 chars).");
        }

        double eval() {
            double v = parseAdd();
            skipWs();
            if (pos != s.length())
                throw new ToolError("couldn't parse near '" + s.substring(pos) + "'.");
            if (!Double.isFinite(v)) throw new ToolError("result is not finite.");
            return v;
        }

        private void skipWs() { while (pos < s.length() && s.charAt(pos) == ' ') pos++; }
        private boolean eat(char ch) {
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ch) { pos++; return true; }
            return false;
        }

        private double parseAdd() {
            double v = parseMul();
            while (true) {
                if (eat('+')) v += parseMul();
                else if (eat('-')) v -= parseMul();
                else return v;
            }
        }

        private double parseMul() {
            double v = parsePow();
            while (true) {
                if (eat('*')) v *= parsePow();
                else if (eat('/')) {
                    double d = parsePow();
                    if (d == 0) throw new ToolError("division by zero.");
                    v /= d;
                } else if (eat('%')) {
                    // Ambiguity: "50 % 3" modulo vs "50%" postfix. Postfix
                    // is handled in parseAtom; here a following operand
                    // means modulo.
                    int save = pos;
                    skipWs();
                    if (pos < s.length()
                            && (Character.isDigit(s.charAt(pos))
                                || s.charAt(pos) == '(')) {
                        double d = parsePow();
                        if (d == 0) throw new ToolError("modulo by zero.");
                        v %= d;
                    } else { pos = save; return v; }
                } else return v;
            }
        }

        private double parsePow() {
            double base = parseUnary();
            if (eat('^')) {
                double exp = parsePow(); // right-associative
                if (Math.abs(exp) > 1000)
                    throw new ToolError("exponent too large (max 1000).");
                double v = Math.pow(base, exp);
                if (!Double.isFinite(v) || Double.isNaN(v))
                    throw new ToolError("power result is not a real finite number.");
                return v;
            }
            return base;
        }

        private double parseUnary() {
            if (eat('-')) return -parseUnary();
            if (eat('+')) return parseUnary();
            return parseAtom();
        }

        private double parseAtom() {
            if (++depth > 32) throw new ToolError("expression nested too deeply.");
            try {
                skipWs();
                if (pos >= s.length()) throw new ToolError("unexpected end of expression.");
                char ch = s.charAt(pos);
                double v;
                if (ch == '(') {
                    pos++;
                    v = parseAdd();
                    if (!eat(')')) throw new ToolError("missing closing parenthesis.");
                } else if (Character.isDigit(ch) || ch == '.') {
                    int start = pos;
                    boolean dot = false;
                    while (pos < s.length()) {
                        char c = s.charAt(pos);
                        if (Character.isDigit(c)) pos++;
                        else if (c == '.' && !dot) { dot = true; pos++; }
                        else break;
                    }
                    try { v = Double.parseDouble(s.substring(start, pos)); }
                    catch (NumberFormatException e) {
                        throw new ToolError("bad number '" + s.substring(start, pos) + "'.");
                    }
                } else if (Character.isLetter(ch)) {
                    int start = pos;
                    while (pos < s.length() && Character.isLetter(s.charAt(pos))) pos++;
                    String name = s.substring(start, pos);
                    switch (name) {
                        case "pi": v = Math.PI; break;
                        case "e": v = Math.E; break;
                        case "sqrt": case "abs": case "round": case "floor":
                        case "ceil": case "log": case "ln":
                        case "sin": case "cos": case "tan": {
                            if (!eat('('))
                                throw new ToolError(name + " needs (…), e.g. " + name + "(9).");
                            double arg = parseAdd();
                            if (!eat(')')) throw new ToolError("missing ) after " + name + ".");
                            v = applyFn(name, arg);
                            break;
                        }
                        default:
                            throw new ToolError("unknown name '" + name + "'.");
                    }
                } else {
                    throw new ToolError("unexpected character '" + ch + "'.");
                }
                // Postfix: factorial and percent (only when % is NOT
                // followed by an operand — that case is modulo, above).
                while (true) {
                    int save = pos;
                    skipWs();
                    if (pos < s.length() && s.charAt(pos) == '!') {
                        pos++;
                        v = factorial(v);
                    } else if (pos < s.length() && s.charAt(pos) == '%') {
                        int after = pos + 1;
                        while (after < s.length() && s.charAt(after) == ' ') after++;
                        if (after < s.length()
                                && (Character.isDigit(s.charAt(after))
                                    || s.charAt(after) == '(')) {
                            pos = save; // modulo: let parseMul handle it
                            break;
                        }
                        pos++;
                        v = v / 100.0;
                    } else { pos = save; break; }
                }
                return v;
            } finally { depth--; }
        }

        private double applyFn(String name, double a) {
            switch (name) {
                case "sqrt":
                    if (a < 0) throw new ToolError("sqrt of a negative number.");
                    return Math.sqrt(a);
                case "abs": return Math.abs(a);
                case "round": return Math.round(a);
                case "floor": return Math.floor(a);
                case "ceil": return Math.ceil(a);
                case "log":
                    if (a <= 0) throw new ToolError("log of zero/negative.");
                    return Math.log10(a);
                case "ln":
                    if (a <= 0) throw new ToolError("ln of zero/negative.");
                    return Math.log(a);
                case "sin": return Math.sin(a);
                case "cos": return Math.cos(a);
                case "tan": return Math.tan(a);
                default: throw new ToolError("unknown function " + name);
            }
        }

        private double factorial(double a) {
            if (a < 0 || a != Math.floor(a) || a > 170)
                throw new ToolError("factorial needs a whole number 0–170.");
            double r = 1;
            for (int i = 2; i <= (int) a; i++) r *= i;
            return r;
        }
    }
}
