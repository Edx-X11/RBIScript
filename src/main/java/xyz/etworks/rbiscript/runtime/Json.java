package xyz.etworks.rbiscript.runtime;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** JSON in and out. Objects become tables, arrays become lists, whole numbers become Ints. */
public final class Json {

    private Json() {
    }

    public static Object parse(String text) {
        Reader r = new Reader(text);
        r.ws();
        Object v = r.value(0);
        r.ws();
        if (r.i < text.length()) throw r.error("Unexpected text after the JSON value");
        return v;
    }

    private static final class Reader {
        final String s;
        int i;

        Reader(String s) {
            this.s = s;
        }

        RbisException error(String what) {
            int line = 1, col = 1;
            for (int k = 0; k < Math.min(i, s.length()); k++) {
                if (s.charAt(k) == '\n') {
                    line++;
                    col = 1;
                } else col++;
            }
            return RbisException.of("JsonError", what + " (line " + line + ", column " + col + ").");
        }

        void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        Object value(int depth) {
            if (depth > 512) throw error("JSON nested too deeply");
            if (i >= s.length()) throw error("JSON ended early");
            char c = s.charAt(i);
            switch (c) {
                case '{' -> {
                    i++;
                    RTable t = new RTable();
                    ws();
                    if (peek() == '}') {
                        i++;
                        return t;
                    }
                    while (true) {
                        ws();
                        if (peek() != '"') throw error("Expected a \"key\"");
                        String k = string();
                        ws();
                        expect(':');
                        ws();
                        t.map.put(k, value(depth + 1));
                        ws();
                        if (peek() == ',') {
                            i++;
                            continue;
                        }
                        expect('}');
                        return t;
                    }
                }
                case '[' -> {
                    i++;
                    List<Object> l = new ArrayList<>();
                    ws();
                    if (peek() == ']') {
                        i++;
                        return l;
                    }
                    while (true) {
                        ws();
                        l.add(value(depth + 1));
                        ws();
                        if (peek() == ',') {
                            i++;
                            continue;
                        }
                        expect(']');
                        return l;
                    }
                }
                case '"' -> {
                    return string();
                }
                default -> {
                    if (s.startsWith("true", i)) {
                        i += 4;
                        return true;
                    }
                    if (s.startsWith("false", i)) {
                        i += 5;
                        return false;
                    }
                    if (s.startsWith("null", i)) {
                        i += 4;
                        return null;
                    }
                    return number();
                }
            }
        }

        char peek() {
            return i < s.length() ? s.charAt(i) : '\0';
        }

        void expect(char c) {
            if (peek() != c) throw error("Expected '" + c + "'");
            i++;
        }

        String string() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw error("Unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) throw error("Bad escape");
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            if (i + 4 > s.length()) throw error("Bad \\u escape");
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
        }

        Object number() {
            int start = i;
            if (peek() == '-') i++;
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || "+-.eE".indexOf(s.charAt(i)) >= 0)) i++;
            String n = s.substring(start, i);
            if (n.isEmpty() || n.equals("-")) throw error("Unexpected character");
            try {
                if (n.matches("-?\\d+")) {
                    try {
                        return Long.parseLong(n);
                    } catch (NumberFormatException big) {
                        return Double.parseDouble(n);
                    }
                }
                return Double.parseDouble(n);
            } catch (NumberFormatException e) {
                throw error("Bad number '" + n + "'");
            }
        }
    }

    public static String stringify(Object v, boolean pretty) {
        StringBuilder sb = new StringBuilder();
        write(sb, v, pretty, 0);
        return sb.toString();
    }

    private static void write(StringBuilder sb, Object v, boolean pretty, int indent) {
        if (indent > 200) throw RbisException.value("Too deeply nested (or it contains itself) to write as JSON.");
        switch (v) {
            case null -> sb.append("null");
            case String s -> str(sb, s);
            case Boolean b -> sb.append(b);
            case Long l -> sb.append(l);
            case Double d -> {
                if (d.isNaN() || d.isInfinite()) sb.append("null");
                else if (d == Math.rint(d) && Math.abs(d) < 1e15) sb.append(d.longValue()).append(".0");
                else sb.append(d);
            }
            case BigDecimal d -> sb.append(d.toPlainString());
            case Quantity q -> write(sb, q.number(), pretty, indent);
            case Sym s -> str(sb, s.name);
            case RPath p -> str(sb, p.toString());
            case List<?> l -> array(sb, l, pretty, indent);
            case Tuple t -> array(sb, t.items(), pretty, indent);
            case RTable t -> {
                if (t.map.isEmpty() && !t.arr.isEmpty()) {
                    array(sb, t.arr, pretty, indent);
                    return;
                }
                List<Map.Entry<Object, Object>> entries = new ArrayList<>();
                for (int k = 0; k < t.arr.size(); k++) entries.add(Map.entry(String.valueOf(k), t.arr.get(k) == null ? NULL : t.arr.get(k)));
                for (var e : t.map.entrySet()) entries.add(Map.entry(e.getKey(), e.getValue() == null ? NULL : e.getValue()));
                object(sb, entries, pretty, indent);
            }
            case RObject o -> {
                List<Map.Entry<Object, Object>> entries = new ArrayList<>();
                for (var e : o.fields.entrySet()) {
                    var d = o.cls.field(e.getKey());
                    if (d != null && "priv".equals(d.vis())) continue;
                    entries.add(Map.entry(e.getKey(), e.getValue() == null ? NULL : e.getValue()));
                }
                object(sb, entries, pretty, indent);
            }
            case REnum.Value e -> {
                if (e.values().isEmpty()) {
                    str(sb, e.variant().name);
                } else {
                    List<Map.Entry<Object, Object>> entries = new ArrayList<>();
                    entries.add(Map.entry("variant", e.variant().name));
                    for (int k = 0; k < e.values().size(); k++) {
                        entries.add(Map.entry(e.variant().fieldNames.get(k), e.values().get(k) == null ? NULL : e.values().get(k)));
                    }
                    object(sb, entries, pretty, indent);
                }
            }
            case RError e -> str(sb, e.kind + ": " + e.message);
            default -> str(sb, Values.str(v));
        }
    }

    private static final Object NULL = new Object();

    private static void array(StringBuilder sb, List<?> l, boolean pretty, int indent) {
        if (l.isEmpty()) {
            sb.append("[]");
            return;
        }
        sb.append('[');
        for (int k = 0; k < l.size(); k++) {
            if (k > 0) sb.append(',');
            if (pretty) sb.append('\n').append("  ".repeat(indent + 1));
            write(sb, l.get(k), pretty, indent + 1);
        }
        if (pretty) sb.append('\n').append("  ".repeat(indent));
        sb.append(']');
    }

    private static void object(StringBuilder sb, List<Map.Entry<Object, Object>> entries, boolean pretty, int indent) {
        if (entries.isEmpty()) {
            sb.append("{}");
            return;
        }
        sb.append('{');
        boolean first = true;
        for (var e : entries) {
            if (!first) sb.append(',');
            first = false;
            if (pretty) sb.append('\n').append("  ".repeat(indent + 1));
            str(sb, Values.str(e.getKey()));
            sb.append(pretty ? ": " : ":");
            write(sb, e.getValue() == NULL ? null : e.getValue(), pretty, indent + 1);
        }
        if (pretty) sb.append('\n').append("  ".repeat(indent));
        sb.append('}');
    }

    private static void str(StringBuilder sb, String s) {
        sb.append('"');
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }
}
