package com.abdul.localagent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Downloadable tool packs v1: DATA ONLY, never code. A pack is a small
 *  JSON file (<=256 KB) adding offline knowledge the audited built-in
 *  tools can use: extra units for the converter, named constants, and
 *  fact lookups. No scripts, no URLs, no commands, no permissions —
 *  pack text is shown back to the user as data and is never executed,
 *  never fed to the model as instructions, and never logged beyond the
 *  pack id. Installed only from an explicit user tap (file import, or
 *  allow-listed HTTPS download with a user-supplied pinned SHA-256),
 *  hash re-verified on every load; a tampered pack is refused.
 *  Pure Java, strict hand-rolled JSON (duplicate keys, unknown fields,
 *  control/bidi characters, injection phrasing and sensitive labels
 *  are all rejected), unit-tested on the JVM. */
public final class ToolPackLogic {
    private ToolPackLogic() {}

    public static final int MAX_BYTES = 256 * 1024;
    public static final int MAX_PACKS = 20;
    static final int MAX_UNITS = 100, MAX_CONSTANTS = 100, MAX_FACTS = 200;
    private static final Set<String> DIMENSIONS = new HashSet<>();
    static {
        for (String d : new String[]{"length", "mass", "volume", "speed",
                "data", "time", "area"}) DIMENSIONS.add(d);
    }
    // Currency is never pack-defined: a pack must not invent rates.
    private static final Set<String> CURRENCY = new HashSet<>();
    static {
        for (String c : new String[]{"usd", "sar", "eur", "gbp", "aed",
                "kwd", "qar", "egp", "inr", "pkr", "jpy", "cny", "dollar",
                "dollars", "riyal", "riyals", "euro", "euros", "yen",
                "rupee", "rupees", "dirham", "dirhams", "dinar", "dinars"})
            CURRENCY.add(c);
    }

    public static final class UnitDef {
        public final String name, dimension;
        public final List<String> aliases;
        public final double toBase;
        UnitDef(String n, String d, List<String> a, double f) {
            name = n; dimension = d; aliases = a; toBase = f;
        }
    }
    public static final class ConstantDef {
        public final String name, unit, note;
        public final double value;
        ConstantDef(String n, double v, String u, String note) {
            name = n; value = v; unit = u; this.note = note;
        }
    }
    public static final class FactDef {
        public final String question, answer;
        FactDef(String q, String a) { question = q; answer = a; }
    }
    public static final class Pack {
        public final String id, name, author, description;
        public final List<UnitDef> units;
        public final List<ConstantDef> constants;
        public final List<FactDef> facts;
        Pack(String id, String name, String author, String desc,
             List<UnitDef> u, List<ConstantDef> c, List<FactDef> f) {
            this.id = id; this.name = name; this.author = author;
            description = desc; units = u; constants = c; facts = f;
        }
        public String summary() {
            return name + " (" + id + "): " + units.size() + " unit(s), "
                    + constants.size() + " constant(s), " + facts.size()
                    + " fact(s)"
                    + (author.isEmpty() ? "" : ", by " + author);
        }
    }
    public static final class Parsed {
        public final Pack pack;      // null when error != null
        public final String error;   // user-facing rejection reason
        Parsed(Pack p, String e) { pack = p; error = e; }
    }

    // ---------------- validation ----------------

    /** Parse + validate pack JSON text. Never throws. */
    public static Parsed parse(String json) {
        try {
            if (json == null || json.trim().isEmpty())
                return new Parsed(null, "empty file");
            if (json.length() > MAX_BYTES)
                return new Parsed(null, "pack is larger than 256 KB");
            Object root = new Json(json).parseAll();
            Map<String, Object> m = asObject(root, "pack");
            onlyKeys(m, "format", "version", "id", "name", "author",
                    "description", "units", "constants", "facts");
            if (!"local-agent-toolpack".equals(str(m, "format", true)))
                return new Parsed(null,
                        "not a Local Agent tool pack (format field)");
            Object ver = m.get("version");
            if (!(ver instanceof Double) || ((Double) ver) != 1.0)
                return new Parsed(null, "unsupported pack version (need 1)");
            String id = str(m, "id", true);
            if (!id.matches("[a-z0-9][a-z0-9-]{1,39}"))
                return new Parsed(null, "pack id must be 2-40 chars of "
                        + "a-z, 0-9, hyphen");
            String name = cleanText(str(m, "name", true), 60, "name");
            String author = cleanText(str(m, "author", false), 60, "author");
            String desc = cleanText(str(m, "description", false), 300,
                    "description");

            List<UnitDef> units = new ArrayList<>();
            Set<String> unitNames = new HashSet<>();
            for (Object o : asArray(m.get("units"), "units", MAX_UNITS)) {
                Map<String, Object> u = asObject(o, "unit");
                onlyKeys(u, "name", "aliases", "dimension", "toBase");
                String un = str(u, "name", true).toLowerCase(Locale.ROOT);
                checkUnitName(un);
                String dim = str(u, "dimension", true)
                        .toLowerCase(Locale.ROOT);
                if (!DIMENSIONS.contains(dim))
                    throw new Bad("unit '" + un + "': dimension must be "
                            + "length/mass/volume/speed/data/time/area");
                double f = num(u, "toBase");
                if (!(f > 0) || f > 1e12 || Double.isInfinite(f))
                    throw new Bad("unit '" + un
                            + "': toBase must be > 0 and <= 1e12");
                List<String> aliases = new ArrayList<>();
                for (Object a : asArray(u.get("aliases"), "aliases", 8)) {
                    if (!(a instanceof String))
                        throw new Bad("unit '" + un + "': alias not text");
                    String al = ((String) a).toLowerCase(Locale.ROOT).trim();
                    checkUnitName(al);
                    aliases.add(al);
                }
                for (String n : concat(un, aliases)) {
                    if (!unitNames.add(n))
                        throw new Bad("duplicate unit name '" + n + "'");
                    if (LocalTools.isBuiltinUnit(n))
                        throw new Bad("unit '" + n + "' already exists "
                                + "built-in; packs can't redefine it");
                    if (CURRENCY.contains(n))
                        throw new Bad("unit '" + n + "' looks like "
                                + "currency; packs can't define money");
                }
                units.add(new UnitDef(un, dim, aliases, f));
            }

            List<ConstantDef> constants = new ArrayList<>();
            Set<String> constNames = new HashSet<>();
            for (Object o : asArray(m.get("constants"), "constants",
                    MAX_CONSTANTS)) {
                Map<String, Object> c = asObject(o, "constant");
                onlyKeys(c, "name", "value", "unit", "note");
                String cn = cleanText(str(c, "name", true), 60,
                        "constant name");
                if (!constNames.add(key(cn)))
                    throw new Bad("duplicate constant '" + cn + "'");
                double v = num(c, "value");
                if (Double.isInfinite(v) || Math.abs(v) > 1e15)
                    throw new Bad("constant '" + cn + "': value too large");
                constants.add(new ConstantDef(cn, v,
                        cleanText(str(c, "unit", false), 30, "unit"),
                        cleanText(str(c, "note", false), 200, "note")));
            }

            List<FactDef> facts = new ArrayList<>();
            for (Object o : asArray(m.get("facts"), "facts", MAX_FACTS)) {
                Map<String, Object> f = asObject(o, "fact");
                onlyKeys(f, "question", "answer");
                facts.add(new FactDef(
                        cleanText(str(f, "question", true), 200, "question"),
                        cleanText(str(f, "answer", true), 500, "answer")));
            }
            if (units.isEmpty() && constants.isEmpty() && facts.isEmpty())
                return new Parsed(null, "pack adds nothing (no units, "
                        + "constants or facts)");
            return new Parsed(new Pack(id, name, author, desc, units,
                    constants, facts), null);
        } catch (Bad b) {
            return new Parsed(null, b.getMessage());
        } catch (Exception e) {
            return new Parsed(null, "unreadable pack file");
        }
    }

    /** Cross-pack check at install: unit names must not collide with
     *  already-installed packs (same id = replace, allowed). */
    public static String conflictWith(Pack candidate, List<Pack> installed) {
        Set<String> taken = new HashSet<>();
        for (Pack p : installed) {
            if (p.id.equals(candidate.id)) continue;
            for (UnitDef u : p.units) {
                taken.add(u.name);
                taken.addAll(u.aliases);
            }
        }
        for (UnitDef u : candidate.units) {
            if (taken.contains(u.name))
                return "unit '" + u.name + "' is already provided by "
                        + "another installed pack";
            for (String a : u.aliases)
                if (taken.contains(a))
                    return "unit alias '" + a + "' is already provided "
                            + "by another installed pack";
        }
        return null;
    }

    private static List<String> concat(String first, List<String> rest) {
        List<String> out = new ArrayList<>();
        out.add(first); out.addAll(rest);
        return out;
    }

    private static void checkUnitName(String n) {
        if (!n.matches("[a-z][a-z0-9/]{0,15}"))
            throw new Bad("unit name '" + n + "' must be one word, "
                    + "letters/digits/slash, max 16 chars");
    }

    /** Text that will be shown back: bounded, no control/bidi chars, no
     *  URLs, no injection phrasing, no sensitive (banking/password/OTP)
     *  labels — a pack must not smuggle instructions or secrets. */
    private static String cleanText(String s, int max, String what) {
        if (s == null) return "";
        String t = s.trim();
        if (t.length() > max)
            throw new Bad(what + " is longer than " + max + " chars");
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch < 0x20 || ch == 0x7f
                    || (ch >= 0x202a && ch <= 0x202e)
                    || (ch >= 0x2066 && ch <= 0x2069)
                    || ch == 0x200b || ch == 0xfeff)
                throw new Bad(what + " contains control/hidden characters");
        }
        String l = t.toLowerCase(Locale.ROOT);
        if (l.contains("http://") || l.contains("https://")
                || l.contains("www."))
            throw new Bad(what + " contains a web address; packs are "
                    + "offline data only");
        if (Safety.injectionFlag(t) != null)
            throw new Bad(what + " contains instruction-override "
                    + "phrasing; pack text is data, never instructions");
        if (Safety.sensitiveLabelReason(t) != null)
            throw new Bad(what + " mentions banking/password/OTP "
                    + "material, which packs may not carry");
        return t;
    }

    static String key(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\u0600-\\u06ff ]", " ")
                .replaceAll("\\s+", " ").trim();
    }

    // ---------------- commands ----------------

    public enum Action { LIST, INFO, DELETE, LOOKUP }
    public static final class Intent {
        public final Action action; public final String arg;
        Intent(Action a, String arg) { action = a; this.arg = arg; }
        public boolean isDelete() { return action == Action.DELETE; }
    }

    private static final Pattern LIST_RE = Pattern.compile(
            "^(list|show|what are|what) (my )?(tool ?packs?|tool packs)"
                    + "( do i have| are installed)?$");
    private static final Pattern INFO_RE = Pattern.compile(
            "^(tool ?pack info|info (about|on) tool ?pack|"
                    + "show tool ?pack|what is in tool ?pack) (.+)$");
    private static final Pattern DELETE_RE = Pattern.compile(
            "^(delete|remove|uninstall) (the )?tool ?pack (.+)$");
    private static final Pattern LOOKUP_RE = Pattern.compile(
            "^(tool ?pack lookup|look ?up in tool ?packs?|"
                    + "search tool ?packs? for|constant) (.+)$");
    private static final Pattern LOOKUP_SUFFIX_RE = Pattern.compile(
            "^look ?up (.+) in (my )?tool ?packs?$");

    /** Anchored command patterns only; anything else is not ours. */
    public static Intent parseCommand(String command) {
        if (command == null) return null;
        String c = command.trim().replaceAll("[.!?]+$", "").trim();
        String l = c.toLowerCase(Locale.ROOT);
        if (l.equals("tool packs") || LIST_RE.matcher(l).matches()
                || l.equals("اعرض حزم الأدوات")
                || l.equals("حزم الأدوات"))
            return new Intent(Action.LIST, "");
        Matcher m;
        if ((m = DELETE_RE.matcher(l)).matches())
            return new Intent(Action.DELETE, m.group(3).trim());
        if ((m = INFO_RE.matcher(l)).matches())
            return new Intent(Action.INFO, m.group(3).trim());
        if ((m = LOOKUP_SUFFIX_RE.matcher(l)).matches())
            return new Intent(Action.LOOKUP, m.group(1).trim());
        if ((m = LOOKUP_RE.matcher(l)).matches())
            return new Intent(Action.LOOKUP, m.group(2).trim());
        return null;
    }

    public static String redactedDescription(String command) {
        Intent in = parseCommand(command);
        if (in == null) return "Tool pack command";
        switch (in.action) {
            case LIST: return "List tool packs";
            case INFO: return "Tool pack info";
            case DELETE: return "Delete a tool pack";
            default: return "Tool pack lookup";
        }
    }

    // ---------------- use ----------------

    private static final Pattern CONVERT_RE = Pattern.compile(
            "^(?:convert\\s+)?(-?[0-9][0-9.,]*)\\s*([a-z][a-z0-9/]*)"
                    + "\\s+(?:to|in)\\s+([a-z][a-z0-9/]*)$");

    /** Convert using pack units (either side may be built-in). Returns
     *  null when neither unit comes from a pack, so the built-in
     *  converter keeps its exact behaviour and error messages. */
    public static String tryConvert(String command, List<Pack> packs) {
        if (command == null || packs == null || packs.isEmpty())
            return null;
        String l = LocalTools.normalizeDigits(command.trim())
                .toLowerCase(Locale.ROOT).replaceAll("[.?]+$", "").trim();
        Matcher m = CONVERT_RE.matcher(l);
        if (!m.matches()) return null;
        double v;
        try { v = Double.parseDouble(m.group(1).replace(",", "")); }
        catch (Exception e) { return null; }
        if (Double.isInfinite(v) || Math.abs(v) > 1e15)
            return "Tool error: number too large.";
        String[] a = resolve(m.group(2), packs);
        String[] b = resolve(m.group(3), packs);
        boolean aPack = a != null && a[3] != null;
        boolean bPack = b != null && b[3] != null;
        if (!aPack && !bPack) return null;
        if (a == null || b == null)
            return "Tool error: unknown unit '"
                    + (a == null ? m.group(2) : m.group(3)) + "'.";
        if (!a[0].equals(b[0]))
            return "Tool error: can't convert " + a[0] + " to " + b[0] + ".";
        double out = v * Double.parseDouble(a[2])
                / Double.parseDouble(b[2]);
        if (Double.isInfinite(out) || Double.isNaN(out))
            return "Tool error: result out of range.";
        String src = aPack ? a[3] : b[3];
        return LocalTools.fmt(out) + " " + b[1] + "  ("
                + LocalTools.fmt(v) + " " + a[1]
                + ", via tool pack " + src + ")";
    }

    /** {dimension, canonical, toBase, packIdOrNull} or null. */
    private static String[] resolve(String unit, List<Pack> packs) {
        for (Pack p : packs)
            for (UnitDef u : p.units)
                if (u.name.equals(unit) || u.aliases.contains(unit))
                    return new String[]{u.dimension, u.name,
                            String.valueOf(u.toBase), p.id};
        String[] builtin = LocalTools.unitInfo(unit);
        if (builtin == null) return null;
        return new String[]{builtin[0], builtin[1], builtin[2], null};
    }

    /** Constant/fact lookup across packs. Exact constant name wins;
     *  else best token-overlap fact/constant, honestly labelled with
     *  its pack. Null when nothing matches. */
    public static String lookup(String query, List<Pack> packs) {
        if (query == null || packs == null) return null;
        String q = key(query);
        if (q.isEmpty()) return null;
        for (Pack p : packs)
            for (ConstantDef c : p.constants)
                if (key(c.name).equals(q))
                    return c.name + " = " + LocalTools.fmt(c.value)
                            + (c.unit.isEmpty() ? "" : " " + c.unit)
                            + (c.note.isEmpty() ? "" : " — " + c.note)
                            + "  (tool pack " + p.id + ")";
        Set<String> qTokens = tokens(q);
        String best = null;
        int bestScore = 0;
        for (Pack p : packs) {
            for (ConstantDef c : p.constants) {
                int s = overlap(qTokens, tokens(key(c.name)));
                if (s > bestScore) {
                    bestScore = s;
                    best = c.name + " = " + LocalTools.fmt(c.value)
                            + (c.unit.isEmpty() ? "" : " " + c.unit)
                            + (c.note.isEmpty() ? "" : " — " + c.note)
                            + "  (tool pack " + p.id + ")";
                }
            }
            for (FactDef f : p.facts) {
                int s = overlap(qTokens, tokens(key(f.question)));
                if (s > bestScore) {
                    bestScore = s;
                    best = f.answer + "  (tool pack " + p.id + ")";
                }
            }
        }
        // Require at least half the query's words to match, so a stray
        // common word never produces a confident wrong answer.
        if (best == null || bestScore * 2 < qTokens.size()) return null;
        return best;
    }

    private static Set<String> tokens(String s) {
        Set<String> out = new HashSet<>();
        for (String t : s.split(" "))
            if (t.length() > 2 && !t.equals("the") && !t.equals("what")
                    && !t.equals("is") && !t.equals("how"))
                out.add(t);
        return out;
    }
    private static int overlap(Set<String> a, Set<String> b) {
        int n = 0;
        for (String t : a) if (b.contains(t)) n++;
        return n;
    }

    // ---------------- strict JSON ----------------

    private static final class Bad extends RuntimeException {
        Bad(String m) { super(m); }
    }
    private static Map<String, Object> asObject(Object o, String what) {
        if (!(o instanceof Map)) throw new Bad(what + " must be an object");
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) o;
        return m;
    }
    private static List<Object> asArray(Object o, String what, int max) {
        if (o == null) return new ArrayList<>();
        if (!(o instanceof List)) throw new Bad(what + " must be a list");
        @SuppressWarnings("unchecked")
        List<Object> l = (List<Object>) o;
        if (l.size() > max)
            throw new Bad(what + " has more than " + max + " entries");
        return l;
    }
    private static void onlyKeys(Map<String, Object> m, String... allowed) {
        Set<String> ok = new HashSet<>();
        for (String a : allowed) ok.add(a);
        for (String k : m.keySet())
            if (!ok.contains(k))
                throw new Bad("unknown field '" + k + "' — packs are "
                        + "data only (units/constants/facts)");
    }
    private static String str(Map<String, Object> m, String k,
                              boolean required) {
        Object o = m.get(k);
        if (o == null) {
            if (required) throw new Bad("missing '" + k + "'");
            return "";
        }
        if (!(o instanceof String)) throw new Bad("'" + k + "' must be text");
        String s = (String) o;
        if (required && s.trim().isEmpty())
            throw new Bad("'" + k + "' is empty");
        return s;
    }
    private static double num(Map<String, Object> m, String k) {
        Object o = m.get(k);
        if (!(o instanceof Double)) throw new Bad("'" + k + "' must be a number");
        return (Double) o;
    }

    /** Minimal strict JSON: objects/arrays/strings/numbers/true/false/
     *  null, depth-capped, duplicate keys rejected, no trailing junk. */
    private static final class Json {
        private final String s;
        private int pos;
        Json(String s) { this.s = s; }
        Object parseAll() {
            Object v = value(0);
            ws();
            if (pos != s.length()) throw new Bad("trailing data after pack");
            return v;
        }
        private void ws() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }
        private char peek() {
            ws();
            if (pos >= s.length()) throw new Bad("unexpected end of file");
            return s.charAt(pos);
        }
        private Object value(int depth) {
            if (depth > 8) throw new Bad("pack nested too deeply");
            char c = peek();
            if (c == '{') return object(depth);
            if (c == '[') return array(depth);
            if (c == '"') return string();
            if (c == 't') { literal("true"); return Boolean.TRUE; }
            if (c == 'f') { literal("false"); return Boolean.FALSE; }
            if (c == 'n') { literal("null"); return null; }
            return number();
        }
        private void literal(String lit) {
            if (!s.startsWith(lit, pos)) throw new Bad("bad value in pack");
            pos += lit.length();
        }
        private Map<String, Object> object(int depth) {
            pos++; // {
            Map<String, Object> m = new HashMap<>();
            if (peek() == '}') { pos++; return m; }
            while (true) {
                if (peek() != '"') throw new Bad("object key must be text");
                String k = string();
                if (peek() != ':') throw new Bad("expected ':' in pack");
                pos++;
                Object v = value(depth + 1);
                if (m.containsKey(k))
                    throw new Bad("duplicate field '" + k + "'");
                m.put(k, v);
                char c = peek();
                if (c == ',') { pos++; continue; }
                if (c == '}') { pos++; return m; }
                throw new Bad("expected ',' or '}' in pack");
            }
        }
        private List<Object> array(int depth) {
            pos++; // [
            List<Object> out = new ArrayList<>();
            if (peek() == ']') { pos++; return out; }
            while (true) {
                out.add(value(depth + 1));
                if (out.size() > 1000) throw new Bad("list too long");
                char c = peek();
                if (c == ',') { pos++; continue; }
                if (c == ']') { pos++; return out; }
                throw new Bad("expected ',' or ']' in pack");
            }
        }
        private String string() {
            pos++; // opening quote
            StringBuilder b = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return b.toString();
                if (c == '\\') {
                    if (pos >= s.length()) break;
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': b.append('"'); break;
                        case '\\': b.append('\\'); break;
                        case '/': b.append('/'); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case 'n': b.append('\n'); break;
                        case 'r': b.append('\r'); break;
                        case 't': b.append('\t'); break;
                        case 'u': {
                            if (pos + 4 > s.length())
                                throw new Bad("bad \\u escape in pack");
                            int code;
                            try {
                                code = Integer.parseInt(
                                        s.substring(pos, pos + 4), 16);
                            } catch (Exception ex) {
                                throw new Bad("bad \\u escape in pack");
                            }
                            pos += 4;
                            b.append((char) code);
                            break;
                        }
                        default: throw new Bad("bad escape in pack");
                    }
                } else if (c < 0x20) {
                    throw new Bad("control character in pack text");
                } else b.append(c);
                if (b.length() > 2000)
                    throw new Bad("text field too long in pack");
            }
            throw new Bad("unterminated text in pack");
        }
        private Double number() {
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') pos++;
            while (pos < s.length()
                    && "0123456789.eE+-".indexOf(s.charAt(pos)) >= 0) pos++;
            if (start == pos) throw new Bad("bad value in pack");
            try {
                double d = Double.parseDouble(s.substring(start, pos));
                if (Double.isNaN(d)) throw new Bad("bad number in pack");
                return d;
            } catch (NumberFormatException e) {
                throw new Bad("bad number in pack");
            }
        }
    }
}
