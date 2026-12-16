package xyz.etworks.rbiscript.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Janet-style parsing expression grammars: patterns built from pieces, matched with ordered choice and greedy
 * repetition (no backtracking into a repetition), with named captures.
 *
 * <pre>
 * let sensor = peg {
 *     bpm: capture(digits),
 *     space, "bpm", space,
 *     status: "[" + capture(word) + "]"
 * }
 * sensor.match("78 bpm [resting]")     // {bpm: "78", status: "resting", matched: "78 bpm [resting]"}
 * </pre>
 */
public abstract class Peg {

    /** One capture: its label (null when unnamed) and its text. */
    record Cap(String label, Object value) {
    }

    /** Where the match ends, or -1. Captures are added to {@code caps} only on success. */
    abstract int match(String s, int i, List<Cap> caps);

    abstract String describe();

    @Override
    public String toString() {
        return "<peg " + describe() + ">";
    }

    // ============================================================================================== building blocks

    static Peg of(Object v) {
        if (v instanceof Peg p) return p;
        if (v instanceof String s) return new Lit(s);
        if (v instanceof List<?> l) {
            List<Peg> parts = new ArrayList<>();
            for (Object o : l) parts.add(of(o));
            return new Seq(parts);
        }
        throw RbisException.type("A peg is made of text and patterns, not " + Values.typeName(v) + ".");
    }

    static final class Lit extends Peg {
        final String text;

        Lit(String text) {
            this.text = text;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            return s.startsWith(text, i) ? i + text.length() : -1;
        }

        @Override
        String describe() {
            return Values.quote(text);
        }
    }

    /** Characters matching {@code test}, between {@code min} and {@code max} of them. */
    static final class Chars extends Peg {
        final IntPredicate test;
        final int min;
        final int max;
        final String name;

        Chars(String name, IntPredicate test, int min, int max) {
            this.name = name;
            this.test = test;
            this.min = min;
            this.max = max;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            int j = i, n = 0;
            while (j < s.length() && n < max) {
                int cp = s.codePointAt(j);
                if (!test.test(cp)) break;
                j += Character.charCount(cp);
                n++;
            }
            return n >= min ? j : -1;
        }

        @Override
        String describe() {
            return name;
        }
    }

    static final class Seq extends Peg {
        final List<Peg> parts;

        Seq(List<Peg> parts) {
            this.parts = parts;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            List<Cap> mine = new ArrayList<>();
            int j = i;
            for (Peg p : parts) {
                j = p.match(s, j, mine);
                if (j < 0) return -1;
            }
            caps.addAll(mine);
            return j;
        }

        @Override
        String describe() {
            StringBuilder sb = new StringBuilder();
            for (Peg p : parts) sb.append(sb.isEmpty() ? "" : " + ").append(p.describe());
            return sb.toString();
        }
    }

    static final class Choice extends Peg {
        final List<Peg> options;

        Choice(List<Peg> options) {
            this.options = options;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            for (Peg p : options) {
                List<Cap> mine = new ArrayList<>();
                int j = p.match(s, i, mine);
                if (j >= 0) {
                    caps.addAll(mine);
                    return j;
                }
            }
            return -1;
        }

        @Override
        String describe() {
            StringBuilder sb = new StringBuilder("(");
            for (Peg p : options) sb.append(sb.length() == 1 ? "" : " | ").append(p.describe());
            return sb.append(')').toString();
        }
    }

    static final class Repeat extends Peg {
        final Peg inner;
        final int min;
        final int max;

        Repeat(Peg inner, int min, int max) {
            this.inner = inner;
            this.min = min;
            this.max = max;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            List<Cap> mine = new ArrayList<>();
            int j = i, n = 0;
            while (n < max) {
                int k = inner.match(s, j, mine);
                if (k < 0 || k == j) break; // stop on failure, or on a match that consumed nothing
                j = k;
                n++;
            }
            if (n < min) return -1;
            caps.addAll(mine);
            return j;
        }

        @Override
        String describe() {
            return (min == 0 && max == 1 ? "opt(" : min == 0 ? "many(" : min == 1 && max == Integer.MAX_VALUE ? "some(" : "between(" + min + ", " + max + ", ")
                    + inner.describe() + ")";
        }
    }

    /** Lookahead: {@code not(p)} succeeds without consuming when p fails; {@code ahead(p)} when it succeeds. */
    static final class Look extends Peg {
        final Peg inner;
        final boolean negate;

        Look(Peg inner, boolean negate) {
            this.inner = inner;
            this.negate = negate;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            boolean ok = inner.match(s, i, new ArrayList<>()) >= 0;
            return ok != negate ? i : -1;
        }

        @Override
        String describe() {
            return (negate ? "not(" : "ahead(") + inner.describe() + ")";
        }
    }

    /** Everything up to (not including) where {@code stop} matches, or to the end. */
    static final class Until extends Peg {
        final Peg stop;

        Until(Peg stop) {
            this.stop = stop;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            int j = i;
            while (j < s.length() && stop.match(s, j, new ArrayList<>()) < 0) j++;
            return j;
        }

        @Override
        String describe() {
            return "until(" + stop.describe() + ")";
        }
    }

    static final class Capture extends Peg {
        final Peg inner;
        final String label;

        Capture(Peg inner, String label) {
            this.inner = inner;
            this.label = label;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            List<Cap> mine = new ArrayList<>();
            int j = inner.match(s, i, mine);
            if (j < 0) return -1;
            caps.add(new Cap(label, s.substring(i, j)));
            caps.addAll(mine);
            return j;
        }

        @Override
        String describe() {
            return "capture(" + inner.describe() + ")";
        }
    }

    /**
     * {@code name: pattern} in a peg block. If the pattern captures something, the first capture gets the name;
     * otherwise the whole matched text does.
     */
    static final class Label extends Peg {
        final String name;
        final Peg inner;

        Label(String name, Peg inner) {
            this.name = name;
            this.inner = inner;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            List<Cap> mine = new ArrayList<>();
            int j = inner.match(s, i, mine);
            if (j < 0) return -1;
            int first = -1;
            for (int k = 0; k < mine.size(); k++) {
                if (mine.get(k).label() == null) {
                    first = k;
                    break;
                }
            }
            if (first >= 0) mine.set(first, new Cap(name, mine.get(first).value()));
            else mine.add(0, new Cap(name, s.substring(i, j)));
            caps.addAll(mine);
            return j;
        }

        @Override
        String describe() {
            return name + ": " + inner.describe();
        }
    }

    /** A list of {@code item} separated by {@code sep}; each item's captures are kept. */
    static final class SepBy extends Peg {
        final Peg item;
        final Peg sep;

        SepBy(Peg item, Peg sep) {
            this.item = item;
            this.sep = sep;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            List<Cap> mine = new ArrayList<>();
            int j = item.match(s, i, mine);
            if (j < 0) return i;
            while (true) {
                List<Cap> trial = new ArrayList<>();
                int k = sep.match(s, j, trial);
                if (k < 0) break;
                int m = item.match(s, k, trial);
                if (m < 0 || m == j) break;
                mine.addAll(trial);
                j = m;
            }
            caps.addAll(mine);
            return j;
        }

        @Override
        String describe() {
            return "sep_by(" + item.describe() + ", " + sep.describe() + ")";
        }
    }

    static final class Regex extends Peg {
        final Pattern pattern;

        Regex(String re) {
            try {
                pattern = Pattern.compile(re);
            } catch (java.util.regex.PatternSyntaxException e) {
                throw RbisException.value("Bad regex in peg: " + e.getDescription());
            }
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            Matcher m = pattern.matcher(s).region(i, s.length());
            return m.lookingAt() ? m.end() : -1;
        }

        @Override
        String describe() {
            return "re(" + Values.quote(pattern.pattern()) + ")";
        }
    }

    static final class End extends Peg {
        final boolean lineEnd;

        End(boolean lineEnd) {
            this.lineEnd = lineEnd;
        }

        @Override
        int match(String s, int i, List<Cap> caps) {
            if (i >= s.length()) return i;
            if (!lineEnd) return -1;
            if (s.startsWith("\r\n", i)) return i + 2;
            return s.charAt(i) == '\n' ? i + 1 : -1;
        }

        @Override
        String describe() {
            return lineEnd ? "eol" : "end";
        }
    }

    // ============================================================================================== using a peg

    /** Captures as a table: named ones by name, unnamed ones in order (t[0], t[1]...), and {@code matched}. */
    static RTable result(String s, int from, int to, List<Cap> caps) {
        RTable t = new RTable();
        for (Cap c : caps) {
            if (c.label() == null) t.arr.add(c.value());
            else if (!t.map.containsKey(c.label())) t.map.put(c.label(), c.value());
            else {
                Object prev = t.map.get(c.label());
                List<Object> all = prev instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>(List.of(prev));
                all.add(c.value());
                t.map.put(c.label(), all);
            }
        }
        t.map.put("matched", s.substring(from, to));
        t.map.put("at", (long) from);
        return t;
    }

    /** The whole text must match (or just its start, with {@code partial}). */
    public Object matchAll(String s, boolean partial) {
        List<Cap> caps = new ArrayList<>();
        int j = match(s, 0, caps);
        if (j < 0 || (!partial && j != s.length())) return null;
        return result(s, 0, j, caps);
    }

    public Object find(String s, int from) {
        for (int i = from; i <= s.length(); i++) {
            List<Cap> caps = new ArrayList<>();
            int j = match(s, i, caps);
            if (j >= 0) return result(s, i, j, caps);
        }
        return null;
    }

    public List<Object> findAll(String s) {
        List<Object> out = new ArrayList<>();
        int i = 0;
        while (i <= s.length()) {
            List<Cap> caps = new ArrayList<>();
            int j = match(s, i, caps);
            if (j >= 0) {
                out.add(result(s, i, j, caps));
                i = j > i ? j : i + 1;
            } else {
                i++;
            }
        }
        return out;
    }

    // ============================================================================================== the peg { } names

    /** The names available inside {@code peg { }}. */
    static void define(Env env) {
        env.define("digit", new Chars("digit", Character::isDigit, 1, 1));
        env.define("digits", new Chars("digits", Character::isDigit, 1, Integer.MAX_VALUE));
        env.define("letter", new Chars("letter", Character::isLetter, 1, 1));
        env.define("letters", new Chars("letters", Character::isLetter, 1, Integer.MAX_VALUE));
        env.define("alnum", new Chars("alnum", Character::isLetterOrDigit, 1, Integer.MAX_VALUE));
        env.define("word", new Chars("word", cp -> Character.isLetterOrDigit(cp) || cp == '_', 1, Integer.MAX_VALUE));
        env.define("upper", new Chars("upper", Character::isUpperCase, 1, 1));
        env.define("lower", new Chars("lower", Character::isLowerCase, 1, 1));
        env.define("hex", new Chars("hex", cp -> Character.digit(cp, 16) >= 0, 1, Integer.MAX_VALUE));
        env.define("space", new Chars("space", cp -> cp == ' ' || cp == '\t', 1, Integer.MAX_VALUE));
        env.define("ws", new Chars("ws", Character::isWhitespace, 0, Integer.MAX_VALUE));
        env.define("spaces", new Chars("spaces", Character::isWhitespace, 1, Integer.MAX_VALUE));
        env.define("any", new Chars("any", cp -> true, 1, 1));
        env.define("rest", new Chars("rest", cp -> true, 0, Integer.MAX_VALUE));
        env.define("line", new Chars("line", cp -> cp != '\n' && cp != '\r', 0, Integer.MAX_VALUE));
        env.define("newline", new Choice(List.of(new Lit("\r\n"), new Lit("\n"))));
        env.define("eol", new End(true));
        env.define("end", new End(false));
        env.define("int", new Regex("[-+]?\\d+"));
        env.define("number", new Regex("[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?"));
        env.define("quoted", new Regex("\"(?:\\\\.|[^\"\\\\])*\""));
        env.define("ipv4", new Regex("(?:\\d{1,3}\\.){3}\\d{1,3}"));
        fn(env, "capture", a -> new Capture(of(a.get(0)), a.has("as") ? Values.str(a.named("as", null)) : null));
        fn(env, "many", a -> new Repeat(of(a.get(0)), 0, Integer.MAX_VALUE));
        fn(env, "some", a -> new Repeat(of(a.get(0)), 1, Integer.MAX_VALUE));
        fn(env, "opt", a -> new Repeat(of(a.get(0)), 0, 1));
        fn(env, "between", a -> new Repeat(of(a.get(2)), (int) a.integer(0), (int) a.integer(1)));
        fn(env, "ahead", a -> new Look(of(a.get(0)), false));
        fn(env, "until", a -> new Until(of(a.get(0))));
        fn(env, "sep_by", a -> new SepBy(of(a.get(0)), of(a.get(1))));
        fn(env, "one_of", a -> {
            List<Peg> opts = new ArrayList<>();
            for (Object o : a.pos) opts.add(of(o));
            return new Choice(opts);
        });
        fn(env, "set", a -> {
            String chars = a.str(0);
            return new Chars("set(" + Values.quote(chars) + ")", cp -> chars.indexOf(cp) >= 0, 1, 1);
        });
        fn(env, "range", a -> {
            int lo = a.str(0).codePointAt(0), hi = a.str(1).codePointAt(0);
            return new Chars("range", cp -> cp >= lo && cp <= hi, 1, 1);
        });
        fn(env, "re", a -> new Regex(a.str(0)));
        fn(env, "lit", a -> new Lit(a.str(0)));
    }

    private static void fn(Env env, String name, Native f) {
        env.define(name, new NativeFn("peg." + name, f), false);
    }

    static Object member(Interpreter in, Peg p, String name) {
        return switch (name) {
            case "match" -> new NativeFn("match", a -> p.matchAll(a.str(0), a.flag("partial", false)));
            case "test", "matches" -> new NativeFn(name, a -> p.matchAll(a.str(0), a.flag("partial", false)) != null);
            case "find" -> new NativeFn("find", a -> p.find(a.str(0), (int) a.integer(1, "from", 0)));
            case "find_all", "scan" -> new NativeFn(name, a -> p.findAll(a.str(0)));
            case "replace" -> new NativeFn("replace", a -> {
                String s = a.str(0);
                Object with = a.get(1);
                StringBuilder sb = new StringBuilder();
                int i = 0;
                while (i <= s.length()) {
                    List<Cap> caps = new ArrayList<>();
                    int j = i < s.length() || i == 0 ? p.match(s, i, caps) : -1;
                    if (j > i) {
                        sb.append(with instanceof RCallable f ? Values.str(in.call(f, result(s, i, j, caps))) : Values.str(with));
                        i = j;
                    } else {
                        if (i < s.length()) sb.append(s.charAt(i));
                        i++;
                    }
                }
                return sb.toString();
            });
            case "describe", "source" -> p.describe();
            default -> Methods.NONE;
        };
    }
}
