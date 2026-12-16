package xyz.etworks.rbiscript.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The arguments of one call: positional values, named values ({@code aur: true}) and a trailing block. */
public final class CallArgs {
    public final List<Object> pos;
    public final Map<String, Object> named;
    public final RCallable block;
    public final Interpreter in;
    /** The function being called, for error messages. */
    public String fn = "";

    public CallArgs(Interpreter in, List<Object> pos, Map<String, Object> named, RCallable block) {
        this.in = in;
        this.pos = pos;
        this.named = named;
        this.block = block;
    }

    public static CallArgs of(Interpreter in, Object... values) {
        return new CallArgs(in, new ArrayList<>(List.of(values)), new LinkedHashMap<>(), null);
    }

    public static CallArgs ofList(Interpreter in, List<Object> values) {
        return new CallArgs(in, new ArrayList<>(values), new LinkedHashMap<>(), null);
    }

    public int size() {
        return pos.size();
    }

    public Object get(int i) {
        if (i >= pos.size()) throw RbisException.type(fn + " needs at least " + (i + 1) + " argument" + (i == 0 ? "" : "s") + ".");
        return pos.get(i);
    }

    public Object get(int i, Object def) {
        return i < pos.size() ? pos.get(i) : def;
    }

    /** A positional argument, or the named one with the same meaning. */
    public Object arg(int i, String name, Object def) {
        if (named.containsKey(name)) return named.get(name);
        return i >= 0 && i < pos.size() ? pos.get(i) : def;
    }

    public boolean has(String name) {
        return named.containsKey(name);
    }

    public Object named(String name, Object def) {
        return named.getOrDefault(name, def);
    }

    public String str(int i) {
        Object v = get(i);
        if (v instanceof String s) return s;
        if (v instanceof RPath p) return p.toString();
        throw RbisException.type(fn + ": argument " + (i + 1) + " should be a String, not " + Values.typeName(v) + ".");
    }

    public String str(int i, String name, String def) {
        Object v = arg(i, name, def);
        return v == null ? null : Values.str(v);
    }

    public long integer(int i) {
        Object v = get(i);
        if (v instanceof Long l) return l;
        if (v instanceof Double d && d == Math.rint(d)) return d.longValue();
        throw RbisException.type(fn + ": argument " + (i + 1) + " should be an Int, not " + Values.typeName(v) + ".");
    }

    public long integer(int i, String name, long def) {
        Object v = arg(i, name, null);
        if (v == null) return def;
        if (v instanceof Long l) return l;
        if (v instanceof Double d) return d.longValue();
        throw RbisException.type(fn + ": " + name + " should be an Int, not " + Values.typeName(v) + ".");
    }

    public double number(int i) {
        return Values.toDouble(get(i));
    }

    public boolean flag(String name, boolean def) {
        Object v = named.get(name);
        return v == null ? def : Values.truthy(v);
    }

    public RCallable fnArg(int i) {
        Object v = i < pos.size() ? pos.get(i) : null;
        if (v == null && block != null && i == pos.size()) return block;
        if (v instanceof RCallable c) return c;
        if (v == null && block != null) return block;
        throw RbisException.type(fn + " needs a function (like x => x * 2) or a { |x| ... } block.");
    }

    @SuppressWarnings("unchecked")
    public List<Object> list(int i) {
        Object v = get(i);
        if (v instanceof List<?> l) return (List<Object>) l;
        if (v instanceof Tuple t) return t.items();
        throw RbisException.type(fn + ": argument " + (i + 1) + " should be a list, not " + Values.typeName(v) + ".");
    }
}
