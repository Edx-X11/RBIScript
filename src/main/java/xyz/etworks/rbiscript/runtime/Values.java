package xyz.etworks.rbiscript.runtime;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** How values print, compare and count as true or false. */
public final class Values {

    private Values() {
    }

    /** Python-style truth: null, false, 0, "", empty lists/tables, failed commands and errors are false. */
    public static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Long l) return l != 0;
        if (v instanceof Double d) return d != 0 && !d.isNaN();
        if (v instanceof BigDecimal d) return d.signum() != 0;
        if (v instanceof String s) return !s.isEmpty();
        if (v instanceof List<?> l) return !l.isEmpty();
        if (v instanceof RTable t) return t.size() > 0;
        if (v instanceof ShellResult r) return r.ok();
        if (v instanceof RError) return false;
        if (v instanceof Quantity q) return q.value() != 0;
        if (v instanceof RRange r) return r.size() > 0;
        return true;
    }

    public static String typeName(Object v) {
        if (v == null) return "null";
        if (v instanceof Boolean) return "Bool";
        if (v instanceof Long) return "Int";
        if (v instanceof Double) return "Float";
        if (v instanceof BigDecimal) return "Dec";
        if (v instanceof String) return "String";
        if (v instanceof Sym) return "Symbol";
        if (v instanceof List<?>) return "List";
        if (v instanceof Tuple) return "Tuple";
        if (v instanceof RTable) return "Table";
        if (v instanceof RBlock) return "Block";
        if (v instanceof Caps.Set) return "Caps";
        if (v instanceof Cap) return "Cap";
        if (v instanceof RLayout) return "Layout";
        if (v instanceof RLayout.View lv) return lv.layout().name;
        if (v instanceof Platforms.RPlatform) return "Platform";
        if (v instanceof xyz.etworks.rbiscript.lib.Environments.Spec) return "Environment";
        if (v instanceof RDialect) return "Dialect";
        if (v instanceof RRange) return "Range";
        if (v instanceof RPath) return "Path";
        if (v instanceof Quantity q) return (q.whole() ? "Int" : "Float") + "<" + q.unit() + ">";
        if (v instanceof ShellResult) return "CommandResult";
        if (v instanceof RError e) return e.kind;
        if (v instanceof RObject o) return o.cls.name;
        if (v instanceof REnum.Value e) return e.type().name;
        if (v instanceof RClass c) return "Type";
        if (v instanceof REnum) return "Type";
        if (v instanceof RInterface || v instanceof RTypeAlias) return "Type";
        if (v instanceof RCallable) return "Fn";
        if (v instanceof RModule) return "Module";
        if (v instanceof RTask) return "Task";
        if (v instanceof RChannel) return "Channel";
        if (v instanceof RCoroutine) return "Coroutine";
        if (v instanceof RTimer) return "Timer";
        if (v instanceof RPointer) return "Pointer";
        if (v instanceof UINode) return "View";
        if (v instanceof Peg) return "Peg";
        return v.getClass().getSimpleName();
    }

    /** As print shows it: strings without quotes. */
    public static String str(Object v) {
        if (v instanceof String s) return s;
        if (v instanceof RPath p) return p.toString();
        if (v instanceof java.math.BigDecimal d) return d.toPlainString();
        return repr(v);
    }

    /** As the REPL and lists show it: strings in quotes. */
    public static String repr(Object v) {
        if (v == null) return "null";
        if (v instanceof String s) return quote(s);
        if (v instanceof Boolean || v instanceof Long) return v.toString();
        if (v instanceof Double d) return num(d);
        if (v instanceof BigDecimal d) return d.toPlainString() + "d";
        if (v instanceof List<?> l) {
            StringJoiner j = new StringJoiner(", ", "[", "]");
            for (Object o : l) j.add(o == l ? "[...]" : repr(o));
            return j.toString();
        }
        if (v instanceof RBlock b) return b.toString();
        if (v instanceof Caps.Set c) return "caps(" + c + ")";
        if (v instanceof Cap c) return c.toString();
        if (v instanceof xyz.etworks.rbiscript.lib.Environments.Spec e) return e.toString();
        if (v instanceof Tuple t) {
            StringJoiner j = new StringJoiner(", ", "(", t.items().size() == 1 ? ",)" : ")");
            for (Object o : t.items()) j.add(repr(o));
            return j.toString();
        }
        if (v instanceof RTable t) {
            StringJoiner j = new StringJoiner(", ", "{", "}");
            for (Object o : t.arr) j.add(o == t ? "{...}" : repr(o));
            for (Map.Entry<Object, Object> e : t.map.entrySet()) {
                String k = e.getKey() instanceof String s && s.matches("[A-Za-z_][A-Za-z0-9_]*") ? s : repr(e.getKey());
                j.add(k + ": " + (e.getValue() == t ? "{...}" : repr(e.getValue())));
            }
            return j.toString();
        }
        if (v instanceof RObject o) {
            RFunction ts = o.cls.method("to_string");
            if (ts != null && Interpreter.current() != null) {
                return str(Interpreter.current().callFunction(ts.bind(o), CallArgs.of(Interpreter.current())));
            }
            StringJoiner j = new StringJoiner(", ", o.cls.name + " { ", " }");
            j.setEmptyValue(o.cls.name + " {}");
            for (Map.Entry<String, Object> e : o.fields.entrySet()) {
                var decl = o.cls.field(e.getKey());
                if (decl != null && "priv".equals(decl.vis())) continue;
                j.add(e.getKey() + ": " + (e.getValue() == o ? "..." : repr(e.getValue())));
            }
            return j.toString();
        }
        if (v instanceof REnum.Value e) {
            if (e.values().isEmpty()) return e.type().name + "." + e.variant().name;
            StringJoiner j = new StringJoiner(", ", e.variant().name + "(", ")");
            for (int i = 0; i < e.values().size(); i++) {
                String fname = e.variant().fieldNames.get(i);
                j.add((fname.startsWith("_") ? "" : fname + ": ") + repr(e.values().get(i)));
            }
            return j.toString();
        }
        if (v instanceof ShellResult r) {
            return "CommandResult { code: " + r.code() + ", out: " + quote(clip(r.out())) + ", err: " + quote(clip(r.err())) + " }";
        }
        if (v instanceof RError e) return e.kind + "(" + quote(e.message) + ")";
        if (v instanceof RPath p) return "p" + quote(p.toString());
        return v.toString();
    }

    private static String clip(String s) {
        return s.length() > 80 ? s.substring(0, 77) + "..." : s;
    }

    public static String num(double d) {
        if (Double.isNaN(d)) return "NaN";
        if (Double.isInfinite(d)) return d > 0 ? "Infinity" : "-Infinity";
        if (d == Math.rint(d) && Math.abs(d) < 1e16) return String.format(java.util.Locale.ROOT, "%.1f", d);
        String s = Double.toString(d);
        if (s.contains("E")) s = new BigDecimal(d).round(new java.math.MathContext(15)).stripTrailingZeros().toString();
        return s;
    }

    public static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\t' -> sb.append("\\t");
                case '\r' -> sb.append("\\r");
                case '{' -> sb.append("\\{");
                case '}' -> sb.append("\\}");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u{%x}", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    public static boolean equal(Object a, Object b) {
        if (a instanceof Double x && x.isNaN()) return false; // NaN equals nothing, itself included
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof BigDecimal || b instanceof BigDecimal) {
            if ((a instanceof Long || a instanceof Double || a instanceof BigDecimal) && (b instanceof Long || b instanceof Double || b instanceof BigDecimal)) {
                return Ops.dec(a).compareTo(Ops.dec(b)) == 0;
            }
            return false;
        }
        if (a instanceof Long x && b instanceof Double y) return x.doubleValue() == y;
        if (a instanceof Double x && b instanceof Long y) return x == y.doubleValue();
        if (a instanceof Double x && b instanceof Double y) return x.doubleValue() == y.doubleValue(); // 0.0 == -0.0; NaN != NaN
        if (a instanceof List<?> x && b instanceof List<?> y) return deepEquals(x, y);
        if (a instanceof Tuple x && b instanceof Tuple y) return deepEquals(x.items(), y.items());
        if (a instanceof Quantity x && b instanceof Quantity y) {
            if (x.isTime() && y.isTime()) return x.seconds() == y.seconds();
            return x.unit().equals(y.unit()) && x.value() == y.value();
        }
        if (a instanceof RObject x && b instanceof RObject y) {
            if (x.cls != y.cls || !x.cls.kind.equals("struct")) return false;
            for (String k : x.fields.keySet()) if (!equal(x.fields.get(k), y.fields.get(k))) return false;
            return true;
        }
        return a.equals(b);
    }

    public static boolean deepEquals(List<?> a, List<?> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!equal(a.get(i), b.get(i))) return false;
        return true;
    }

    public static double toDouble(Object v) {
        if (v instanceof Long l) return l;
        if (v instanceof Double d) return d;
        if (v instanceof Quantity q) return q.value();
        if (v instanceof BigDecimal d) return d.doubleValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        throw RbisException.type("Expected a number, got " + typeName(v) + " (" + str(v) + ").");
    }

    /** Ordering for sort, min, max and < >. */
    public static int compare(Object a, Object b) {
        if (a instanceof Long x && b instanceof Long y) return Long.compare(x, y);
        if ((a instanceof BigDecimal || b instanceof BigDecimal) && Ops.isNum(a) && Ops.isNum(b)) return Ops.dec(a).compareTo(Ops.dec(b));
        if ((a instanceof Long || a instanceof Double) && (b instanceof Long || b instanceof Double)) {
            return Double.compare(toDouble(a), toDouble(b));
        }
        if (a instanceof String x && b instanceof String y) return x.compareTo(y);
        if (a instanceof Quantity x && b instanceof Quantity y) {
            if (x.isTime() && y.isTime()) return Double.compare(x.seconds(), y.seconds());
            if (!x.unit().equals(y.unit())) {
                throw RbisException.type("Can't compare " + x.unit() + " with " + y.unit() + ".");
            }
            return Double.compare(x.value(), y.value());
        }
        if (a instanceof Quantity x && (b instanceof Long || b instanceof Double)) return Double.compare(x.value(), toDouble(b));
        if (b instanceof Quantity y && (a instanceof Long || a instanceof Double)) return Double.compare(toDouble(a), y.value());
        if (a instanceof Boolean x && b instanceof Boolean y) return Boolean.compare(x, y);
        if (a instanceof Sym x && b instanceof Sym y) return x.name.compareTo(y.name);
        if (a instanceof List<?> x && b instanceof List<?> y) {
            for (int i = 0; i < Math.min(x.size(), y.size()); i++) {
                int c = compare(x.get(i), y.get(i));
                if (c != 0) return c;
            }
            return Integer.compare(x.size(), y.size());
        }
        if (a instanceof Tuple x && b instanceof Tuple y) return compare(x.items(), y.items());
        if (a instanceof REnum.Value x && b instanceof REnum.Value y && x.type() == y.type()) {
            return Integer.compare(x.variant().ordinal, y.variant().ordinal);
        }
        if (a == null || b == null) {
            throw RbisException.type("Can't compare " + typeName(a) + " with " + typeName(b) + ".")
                    .error.hint("One side is null; use ?? to give it a default.").raise();
        }
        throw RbisException.type("Can't compare " + typeName(a) + " with " + typeName(b) + ".");
    }

    public static List<Object> listOf(Object... items) {
        return new ArrayList<>(List.of(items));
    }
}
