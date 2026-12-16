package xyz.etworks.rbiscript.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A Lua-style table: a list part (indexed from 0) and a keyed part in insertion order. {@code {"Hero", hp: 100}} has
 * one of each; {@code {"name": "x"}} and {@code {name: "x"}} are maps. Functions stored in a table whose first
 * parameter is {@code self} get the table as {@code self} when called as {@code t.f()}.
 */
public final class RTable {
    public final List<Object> arr = new ArrayList<>();
    public final Map<Object, Object> map = new LinkedHashMap<>();

    public static RTable of(Map<String, ?> m) {
        RTable t = new RTable();
        t.map.putAll(m);
        return t;
    }

    public Object get(Object key) {
        if (key instanceof Long l && l >= 0 && l < arr.size()) return arr.get(l.intValue());
        return map.get(normal(key));
    }

    public boolean has(Object key) {
        if (key instanceof Long l && l >= 0 && l < arr.size()) return true;
        return map.containsKey(normal(key));
    }

    public void set(Object key, Object value) {
        if (key instanceof Long l) {
            if (l >= 0 && l < arr.size()) {
                arr.set(l.intValue(), value);
                return;
            }
            if (l == arr.size() && !map.containsKey(l)) {
                arr.add(value);
                return;
            }
        }
        map.put(normal(key), value);
    }

    public Object remove(Object key) {
        if (key instanceof Long l && l >= 0 && l < arr.size()) return arr.remove(l.intValue());
        return map.remove(normal(key));
    }

    public RTable put(String k, Object v) {
        map.put(k, v);
        return this;
    }

    public int size() {
        return arr.size() + map.size();
    }

    /** Keys are kept as written: symbols become their names so {@code t[:hp]} and {@code t.hp} agree. */
    private static Object normal(Object key) {
        if (key instanceof Sym s) return s.name;
        return key;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof RTable t && Values.deepEquals(arr, t.arr) && mapEquals(map, t.map);
    }

    private static boolean mapEquals(Map<Object, Object> a, Map<Object, Object> b) {
        if (a.size() != b.size()) return false;
        for (var e : a.entrySet()) {
            if (!b.containsKey(e.getKey()) || !Values.equal(e.getValue(), b.get(e.getKey()))) return false;
        }
        return true;
    }

    @Override
    public int hashCode() {
        return Objects.hash(arr.size(), map.size());
    }
}
