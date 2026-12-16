package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node.Param;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * {@code fuzz "name" (text: String, n: Int) { ... }}: runs the block with many made-up values for its parameters,
 * leaning on the ones that break code (empty text, emoji, quotes, 0, -1, the biggest whole number). When a case
 * fails, it's made as small as it can be while still failing, so the report shows the simplest input that breaks
 * it. The same seed makes the same values, so a failure can be run again.
 */
public final class Fuzzer {

    /** What a fuzz run found. {@code failure} is null when every case passed. */
    public record Result(int cases, List<Object> failing, List<Object> original, RError failure, int shrinks) {
    }

    private static final String[] TRICKY_TEXT = {"", " ", "a", "\n", "\t", "  padded  ", "😀", "🐑🐑", "é", "ß", "日本",
            "{", "}", "{x}", "\"", "'", "\\", "$(echo hi)", "`id`", "a b", "null", "0", "-1", "3.14", "NaN", "true",
            "\u0000", "\r\n", "ZWJ‍", "x".repeat(200)};
    private static final long[] TRICKY_INTS = {0, 1, -1, 2, -2, 7, 10, 42, 100, 255, 256, 1000, -1000, 65535,
            Integer.MAX_VALUE, Integer.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE};
    private static final double[] TRICKY_FLOATS = {0.0, -0.0, 1.0, -1.0, 0.5, 0.1, 1e-9, 1e9, 1e300, -1e300,
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 _-.,:;!?/\\\"'{}[]()<>@#$%^&*+=|~`\n\téü😀🐑";

    private final Interpreter in;
    private final RFunction fn;
    private final Random random;

    public Fuzzer(Interpreter in, RFunction fn, long seed) {
        this.in = in;
        this.fn = fn;
        this.random = new Random(seed);
    }

    public Result run(int cases) {
        for (int i = 0; i < cases; i++) {
            int size = 1 + i * 40 / Math.max(1, cases); // values grow as the run goes on
            List<Object> args = new ArrayList<>();
            for (Param p : fn.params) args.add(make(p.type(), size));
            RError e = attempt(args);
            if (e != null) {
                List<Object> original = new ArrayList<>(args);
                int[] steps = {0};
                RError last = shrink(args, e, steps);
                return new Result(i + 1, args, original, last, steps[0]);
            }
        }
        return new Result(cases, null, null, null, 0);
    }

    /** Null when the block passes for these values; its error when it doesn't. */
    private RError attempt(List<Object> args) {
        try {
            in.callFunction(fn, CallArgs.ofList(in, new ArrayList<>(args)));
            return null;
        } catch (RbisException e) {
            return e.error;
        } catch (StackOverflowError so) {
            return RError.of("Error", "Too many nested calls (stack overflow).");
        }
    }

    // ============================================================================================== making values

    Object make(TypeRef t, int size) {
        return switch (t) {
            case TypeRef.Nullable n -> random.nextInt(8) == 0 ? null : make(n.inner(), size);
            case TypeRef.Union u -> make(u.options().get(random.nextInt(u.options().size())), size);
            case TypeRef.Literal l -> l.value();
            case TypeRef.Ranged r -> ranged(r);
            case TypeRef.TupleT tt -> {
                List<Object> items = new ArrayList<>();
                for (TypeRef x : tt.items()) items.add(make(x, size));
                yield new Tuple(items);
            }
            case TypeRef.Named n -> named(n, size);
            default -> throw RbisException.of("UnsupportedError", "fuzz can't make values of type " + t + ".").error
                    .hint("Use Int, Float, Dec, String, Bool, List<T>, Map, T?, unions, literal and range types.").raise();
        };
    }

    private Object named(TypeRef.Named n, int size) {
        String name = n.name().toLowerCase(Locale.ROOT);
        Object v = switch (name) {
            case "int", "long", "i64", "i32", "number" -> {
                if (random.nextInt(4) == 0) yield TRICKY_INTS[random.nextInt(TRICKY_INTS.length)];
                yield (long) (random.nextGaussian() * size * 10);
            }
            case "float", "double", "f64", "f32" -> {
                if (random.nextInt(5) == 0) yield TRICKY_FLOATS[random.nextInt(TRICKY_FLOATS.length)];
                yield random.nextGaussian() * size * 10;
            }
            case "dec", "decimal" -> BigDecimal.valueOf((long) (random.nextGaussian() * size * 1000), 2);
            case "bool", "boolean" -> random.nextBoolean();
            case "string", "str", "text" -> text(size);
            case "list", "array" -> {
                TypeRef of = n.args().isEmpty() ? new TypeRef.Named("Int", List.of(), null) : n.args().getFirst();
                int len = random.nextInt(Math.min(size, 12) + 1);
                List<Object> l = new ArrayList<>();
                for (int i = 0; i < len; i++) l.add(make(of, Math.max(1, size / 2)));
                yield l;
            }
            case "map", "table", "dict" -> {
                TypeRef of = n.args().size() >= 2 ? n.args().get(1) : new TypeRef.Named("Int", List.of(), null);
                RTable t = new RTable();
                int len = random.nextInt(Math.min(size, 8) + 1);
                for (int i = 0; i < len; i++) t.set(text(Math.max(1, size / 4)), make(of, Math.max(1, size / 2)));
                yield t;
            }
            case "any" -> make(new TypeRef.Named(List.of("Int", "Float", "String", "Bool").get(random.nextInt(4)), List.of(), null), size);
            default -> throw RbisException.of("UnsupportedError", "fuzz can't make values of type " + n + ".").error
                    .hint("Use Int, Float, Dec, String, Bool, List<T>, Map, T?, unions, literal and range types.").raise();
        };
        if (n.unit() != null && v instanceof Number) return Quantity.of(v, n.unit());
        return v;
    }

    private String text(int size) {
        if (random.nextInt(4) == 0) return TRICKY_TEXT[random.nextInt(TRICKY_TEXT.length)];
        int len = random.nextInt(size + 1);
        StringBuilder b = new StringBuilder();
        int[] cps = ALPHABET.codePoints().toArray();
        for (int i = 0; i < len; i++) b.appendCodePoint(cps[random.nextInt(cps.length)]);
        return b.toString();
    }

    private Object ranged(TypeRef.Ranged r) {
        if (r.from() instanceof Long a && r.to() instanceof Long b) {
            long hi = r.inclusive() ? b : b - 1;
            int pick = random.nextInt(6);
            if (pick == 0) return a;
            if (pick == 1) return hi;
            return a + (long) (random.nextDouble() * (hi - a + 1));
        }
        double a = ((Number) r.from()).doubleValue(), b = ((Number) r.to()).doubleValue();
        return a + random.nextDouble() * (b - a);
    }

    // ============================================================================================== shrinking

    /** Makes the failing values as small as possible while the block still fails; returns the last error. */
    private RError shrink(List<Object> args, RError error, int[] steps) {
        RError last = error;
        boolean better = true;
        int budget = 2000;
        while (better && budget > 0) {
            better = false;
            for (int i = 0; i < args.size() && budget > 0; i++) {
                for (Object c : smaller(args.get(i))) {
                    if (--budget <= 0) break;
                    if (!fits(c, fn.params.get(i).type())) continue;
                    List<Object> trial = new ArrayList<>(args);
                    trial.set(i, c);
                    RError e = attempt(trial);
                    if (e != null) {
                        args.set(i, c);
                        last = e;
                        steps[0]++;
                        better = true;
                        break;
                    }
                }
            }
        }
        return last;
    }

    private boolean fits(Object v, TypeRef t) {
        try {
            Types.check(in, v, t, fn.closure, "fuzz value");
            return true;
        } catch (RbisException e) {
            return false;
        }
    }

    /** Simpler values to try in place of {@code v}, simplest first. */
    static List<Object> smaller(Object v) {
        List<Object> out = new ArrayList<>();
        switch (v) {
            case null -> {
            }
            case Long l -> {
                if (l != 0) out.add(0L);
                if (Math.abs(l) > 1) out.add(l / 2);
                if (l < 0) out.add(-l);
                if (l > 0) out.add(l - 1);
                if (l < 0) out.add(l + 1);
            }
            case Double d -> {
                if (d != 0.0) out.add(0.0);
                if (!d.isNaN() && !d.isInfinite() && d != Math.rint(d)) out.add((double) Math.round(d));
                if (!d.isNaN() && !d.isInfinite() && Math.abs(d) > 1) out.add(d / 2);
            }
            case BigDecimal d -> {
                if (d.signum() != 0) out.add(BigDecimal.ZERO);
                if (d.scale() > 0) out.add(d.setScale(0, java.math.RoundingMode.DOWN));
            }
            case Boolean b -> {
                if (b) out.add(false);
            }
            case String s -> {
                int n = s.codePointCount(0, s.length());
                if (n == 0) break;
                out.add("");
                if (n > 1) {
                    out.add(sub(s, 0, n / 2));
                    out.add(sub(s, n / 2, n));
                }
                for (int i = 0; i < Math.min(n, 40); i++) out.add(sub(s, 0, i) + sub(s, i + 1, n)); // drop one character
                String plain = s.codePoints().mapToObj(c -> c < 128 && Character.isLetterOrDigit(c) ? Character.toString(c) : "a")
                        .reduce("", String::concat);
                if (!plain.equals(s)) out.add(plain);
            }
            case List<?> l -> {
                if (l.isEmpty()) break;
                out.add(new ArrayList<>());
                if (l.size() > 1) {
                    out.add(new ArrayList<Object>(l.subList(0, l.size() / 2)));
                    out.add(new ArrayList<Object>(l.subList(l.size() / 2, l.size())));
                }
                for (int i = 0; i < l.size(); i++) {
                    List<Object> c = new ArrayList<>(l);
                    c.remove(i);
                    out.add(c);
                }
                for (int i = 0; i < l.size(); i++) {
                    for (Object s : smaller(l.get(i))) {
                        List<Object> c = new ArrayList<>(l);
                        c.set(i, s);
                        out.add(c);
                    }
                }
            }
            case RTable t -> {
                if (t.size() == 0) break;
                out.add(new RTable());
                for (Object k : new ArrayList<>(t.map.keySet())) {
                    RTable c = new RTable();
                    c.map.putAll(t.map);
                    c.map.remove(k);
                    out.add(c);
                }
            }
            case Quantity q -> {
                for (Object s : smaller(q.number())) out.add(Quantity.of(s, q.unit()));
            }
            default -> {
            }
        }
        return out;
    }

    private static String sub(String s, int fromCp, int toCp) {
        return s.substring(s.offsetByCodePoints(0, fromCp), s.offsetByCodePoints(0, toCp));
    }

    /** How a value reads in a report: like RBIScript source, with invisible characters shown. */
    public static String show(Object v) {
        if (v instanceof String s) {
            StringBuilder b = new StringBuilder("\"");
            s.codePoints().forEach(c -> {
                switch (c) {
                    case '\n' -> b.append("\\n");
                    case '\t' -> b.append("\\t");
                    case '\r' -> b.append("\\r");
                    case '"' -> b.append("\\\"");
                    case '\\' -> b.append("\\\\");
                    case '{' -> b.append("\\{");
                    case '}' -> b.append("\\}");
                    default -> {
                        if (c < 32 || c == 0x200d) b.append(String.format("\\u{%X}", c));
                        else b.appendCodePoint(c);
                    }
                }
            });
            return b.append('"').toString();
        }
        if (v instanceof List<?> l) {
            List<String> parts = new ArrayList<>();
            for (Object o : l) parts.add(show(o));
            return "[" + String.join(", ", parts) + "]";
        }
        return Values.repr(v);
    }
}
