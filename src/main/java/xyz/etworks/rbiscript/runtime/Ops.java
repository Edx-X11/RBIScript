package xyz.etworks.rbiscript.runtime;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Operators. Whole numbers stay whole (and overflow is an error, not a wrap); mixing in a Float gives a Float. */
public final class Ops {

    private Ops() {
    }

    public static Object unary(Interpreter in, String op, Object v) {
        switch (op) {
            case "!" -> {
                if (v instanceof Peg p) return new Peg.Look(p, true); // peg: "not followed by"
                return !Values.truthy(v);
            }
            case "-" -> {
                if (v instanceof Long l) {
                    if (l == Long.MIN_VALUE) throw RbisException.of("MathError", "Whole number too big to negate.");
                    return -l;
                }
                if (v instanceof Double d) return -d;
                if (v instanceof BigDecimal d) return d.negate();
                if (v instanceof Quantity q) return new Quantity(-q.value(), q.unit(), q.whole());
                throw RbisException.type("Can't make " + Values.typeName(v) + " negative.");
            }
            case "+" -> {
                if (v instanceof Long || v instanceof Double || v instanceof Quantity || v instanceof BigDecimal) return v;
                throw RbisException.type("Unary + needs a number, not " + Values.typeName(v) + ".");
            }
            case "~" -> {
                if (v instanceof Long l) return ~l;
                throw RbisException.type("~ flips the bits of a whole number, not " + Values.typeName(v) + ".");
            }
            case "..." -> throw RbisException.type("... (spread) only works inside [ ] or a call's arguments.");
            default -> throw RbisException.type("Unknown operator " + op);
        }
    }

    public static Object binary(Interpreter in, String op, Object a, Object b) {
        if (a instanceof RPointer p && (op.equals("+") || op.equals("-")) && b instanceof Long n) { // p + 1: the next item
            long step = Ffi.sizeOf(p.type());
            return new RPointer(p.address() + (op.equals("+") ? n : -n) * step, p.type(), p.mutable());
        }
        if (a instanceof RPointer p && op.equals("-") && b instanceof RPointer q) return (p.address() - q.address()) / Ffi.sizeOf(p.type());
        if (a instanceof RPointer p && b instanceof RPointer q && (op.equals("==") || op.equals("!="))) {
            return op.equals("==") == (p.address() == q.address());
        }
        switch (op) {
            case "==" -> {
                return Values.equal(a, b);
            }
            case "!=" -> {
                return !Values.equal(a, b);
            }
            case "<", ">", "<=", ">=" -> {
                // plain numbers compare the way maths does: 0.0 and -0.0 are equal, and NaN is never bigger,
                // smaller or equal (sorting still puts them in one fixed order)
                if ((a instanceof Double || b instanceof Double) && (a instanceof Long || a instanceof Double)
                        && (b instanceof Long || b instanceof Double)) {
                    double x = Values.toDouble(a), y = Values.toDouble(b);
                    return switch (op) {
                        case "<" -> x < y;
                        case ">" -> x > y;
                        case "<=" -> x <= y;
                        default -> x >= y;
                    };
                }
                int c = Values.compare(a, b);
                return switch (op) {
                    case "<" -> c < 0;
                    case ">" -> c > 0;
                    case "<=" -> c <= 0;
                    default -> c >= 0;
                };
            }
            case "in" -> {
                return Methods.contains(in, b, a);
            }
            case "+" -> {
                return add(a, b);
            }
            case "-", "*", "/", "%", "**" -> {
                return arith(in, op, a, b);
            }
            case "&", "|", "^", "<<", ">>" -> {
                if (a instanceof Long x && b instanceof Long y) {
                    return switch (op) {
                        case "&" -> x & y;
                        case "|" -> x | y;
                        case "^" -> x ^ y;
                        case "<<" -> x << y;
                        default -> x >> y;
                    };
                }
                if (op.equals("|") && a instanceof Boolean x && b instanceof Boolean y) return x | y;
                if (op.equals("|") && (a instanceof Peg || b instanceof Peg || (a instanceof String && b instanceof String))) {
                    return new Peg.Choice(java.util.List.of(Peg.of(a), Peg.of(b)));
                }
                if (op.equals("&") && a instanceof Boolean x && b instanceof Boolean y) return x & y;
                throw RbisException.type("'" + op + "' works on whole numbers, not " + Values.typeName(a) + " and " + Values.typeName(b) + ".");
            }
            default -> throw RbisException.type("Unknown operator " + op);
        }
    }

    static Object add(Object a, Object b) {
        if (a instanceof Peg || b instanceof Peg) return new Peg.Seq(java.util.List.of(Peg.of(a), Peg.of(b)));
        if (a instanceof Long x && b instanceof Long y) {
            try {
                return Math.addExact(x, y);
            } catch (ArithmeticException e) {
                throw overflow();
            }
        }
        if (a instanceof String || b instanceof String) {
            if (a instanceof String x && b instanceof String y) return x + y;
            return Values.str(a) + Values.str(b);
        }
        if (a instanceof BigDecimal || b instanceof BigDecimal) return dec(a).add(dec(b));
        if (isNum(a) && isNum(b)) return Values.toDouble(a) + Values.toDouble(b);
        if (a instanceof List<?> x && b instanceof List<?> y) {
            List<Object> out = new ArrayList<>(x);
            out.addAll(y);
            return out;
        }
        if (a instanceof Quantity || b instanceof Quantity) return quantity("+", a, b);
        if (a instanceof RTable x && b instanceof RTable y) {
            RTable out = new RTable();
            out.arr.addAll(x.arr);
            out.map.putAll(x.map);
            out.arr.addAll(y.arr);
            out.map.putAll(y.map);
            return out;
        }
        if (a instanceof Tuple x && b instanceof Tuple y) {
            List<Object> out = new ArrayList<>(x.items());
            out.addAll(y.items());
            return new Tuple(Collections.unmodifiableList(out));
        }
        throw RbisException.type("Can't add " + Values.typeName(a) + " and " + Values.typeName(b) + ".");
    }

    static Object arith(Interpreter in, String op, Object a, Object b) {
        if (a instanceof Long x && b instanceof Long y) {
            try {
                return switch (op) {
                    case "-" -> Math.subtractExact(x, y);
                    case "*" -> Math.multiplyExact(x, y);
                    case "/" -> {
                        if (y == 0) throw divZero();
                        yield x / y;
                    }
                    case "%" -> {
                        if (y == 0) throw divZero();
                        yield Math.floorMod(x, y);
                    }
                    default -> pow(x, y);
                };
            } catch (ArithmeticException e) {
                throw overflow();
            }
        }
        if (a instanceof BigDecimal || b instanceof BigDecimal) {
            BigDecimal x = dec(a), y = dec(b);
            return switch (op) {
                case "-" -> x.subtract(y);
                case "*" -> x.multiply(y);
                case "/" -> {
                    if (y.signum() == 0) throw divZero();
                    yield x.divide(y, java.math.MathContext.DECIMAL64);
                }
                case "%" -> x.remainder(y);
                default -> x.pow(y.intValueExact());
            };
        }
        if (isNum(a) && isNum(b)) {
            double x = Values.toDouble(a), y = Values.toDouble(b);
            return switch (op) {
                case "-" -> x - y;
                case "*" -> x * y;
                case "/" -> {
                    if (y == 0) throw divZero();
                    yield x / y;
                }
                case "%" -> {
                    if (y == 0) throw divZero();
                    yield x - Math.floor(x / y) * y;
                }
                default -> Math.pow(x, y);
            };
        }
        if (op.equals("*")) {
            if (a instanceof Peg p && b instanceof Long n) return new Peg.Repeat(p, (int) (long) n, (int) (long) n);
            if (a instanceof String s && b instanceof Long n) return s.repeat((int) Math.max(0, n));
            if (a instanceof Long n && b instanceof String s) return s.repeat((int) Math.max(0, n));
            if (a instanceof List<?> l && b instanceof Long n) {
                List<Object> out = new ArrayList<>();
                for (int i = 0; i < n; i++) out.addAll(l);
                return out;
            }
        }
        if (op.equals("/") && a instanceof RPath p) return new RPath(p.path().resolve(Values.str(b)).normalize());
        if (op.equals("%") && a instanceof String fmt) return Methods.format(in, fmt, b instanceof List<?> l ? new ArrayList<>(l) : List.of(b));
        if (a instanceof Quantity || b instanceof Quantity) return quantity(op, a, b);
        throw RbisException.type("Can't use '" + op + "' on " + Values.typeName(a) + " and " + Values.typeName(b) + ".");
    }

    /** Units: same-unit add/subtract, scale by a plain number, time units convert. */
    static Object quantity(String op, Object a, Object b) {
        if (a instanceof Quantity x && b instanceof Quantity y) {
            if (op.equals("+") || op.equals("-")) {
                Quantity yy = y;
                if (!x.unit().equals(y.unit())) {
                    if (x.isTime() && y.isTime()) yy = y.to(x.unit());
                    else throw RbisException.type("Can't " + (op.equals("+") ? "add" : "subtract") + " <" + y.unit() + "> "
                            + (op.equals("+") ? "to" : "from") + " <" + x.unit() + ">.");
                }
                double v = op.equals("+") ? x.value() + yy.value() : x.value() - yy.value();
                return new Quantity(v, x.unit(), x.whole() && yy.whole() && v == Math.rint(v));
            }
            if (op.equals("/")) {
                if (x.unit().equals(y.unit()) || (x.isTime() && y.isTime())) {
                    double ratio = x.isTime() ? x.seconds() / y.seconds() : x.value() / y.value();
                    return ratio;
                }
            }
            throw RbisException.type("Can't use '" + op + "' on <" + x.unit() + "> and <" + y.unit() + ">.");
        }
        if (a instanceof Quantity x && isNum(b)) {
            double y = Values.toDouble(b);
            boolean whole = x.whole() && b instanceof Long;
            return switch (op) {
                case "*" -> new Quantity(x.value() * y, x.unit(), whole);
                case "/" -> {
                    if (y == 0) throw divZero();
                    yield new Quantity(x.value() / y, x.unit(), whole && x.value() % y == 0);
                }
                case "+" -> new Quantity(x.value() + y, x.unit(), whole);
                case "-" -> new Quantity(x.value() - y, x.unit(), whole);
                case "%" -> new Quantity(x.value() % y, x.unit(), whole);
                default -> throw RbisException.type("Can't use '" + op + "' on a <" + x.unit() + ">.");
            };
        }
        if (isNum(a) && b instanceof Quantity y && op.equals("*")) return new Quantity(Values.toDouble(a) * y.value(), y.unit(), y.whole() && a instanceof Long);
        throw RbisException.type("Can't use '" + op + "' on " + Values.typeName(a) + " and " + Values.typeName(b) + ".");
    }

    private static long pow(long x, long y) {
        if (y < 0) throw RbisException.of("MathError", "A whole number to a negative power isn't whole: use a Float (2.0 ** -1).");
        long r = 1;
        for (long i = 0; i < y; i++) r = Math.multiplyExact(r, x);
        return r;
    }

    static boolean isNum(Object v) {
        return v instanceof Long || v instanceof Double || v instanceof BigDecimal;
    }

    static BigDecimal dec(Object v) {
        if (v instanceof BigDecimal d) return d;
        if (v instanceof Long l) return BigDecimal.valueOf(l);
        if (v instanceof Double d) return new BigDecimal(Double.toString(d));
        throw RbisException.type("Can't use " + Values.typeName(v) + " as a decimal.");
    }

    private static RbisException divZero() {
        return RbisException.of("MathError", "Division by zero.");
    }

    private static RbisException overflow() {
        return RbisException.of("MathError", "Whole number overflow (past ±9223372036854775807).").error
                .hint("Use a Float (e.g. 1.0 * x) for very large values.").raise();
    }
}
