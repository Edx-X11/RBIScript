package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code select ... from x in list where ... group by ... into g having ... order by ... limit ... offset ...}.
 * The clauses run in that order, like SQL: rows are filtered, grouped, sorted, cut, then turned into columns.
 * Each row is evaluated in its own scope with the row's name(s) bound, so columns can use anything in scope too.
 */
final class Queries {

    private Queries() {
    }

    static Object run(Interpreter in, Node.Query q, Env env) {
        List<Env> rows = rows(in, q, env);
        if (q.groupBy() != null) rows = group(in, q, env, rows);
        // order by can name a column (select repo: g.key ... order by repo): work the columns out first then
        Map<Env, Object[]> early = new java.util.IdentityHashMap<>();
        if (!q.orderBy().isEmpty() && ordersByColumn(q)) {
            List<Env> scoped = new ArrayList<>(rows.size());
            for (Env row : rows) {
                Object[] values = new Object[q.columns().size()];
                Env scope = new Env(row);
                for (int c = 0; c < values.length; c++) {
                    values[c] = in.eval(q.columns().get(c).expr(), row);
                    scope.define(q.columns().get(c).name(), values[c]);
                }
                early.put(scope, values);
                scoped.add(scope);
            }
            rows = scoped;
        }
        if (!q.orderBy().isEmpty()) rows = order(in, q, rows);
        long offset = q.offset() == null ? 0 : count(in, q.offset(), env, "offset");
        long limit = q.limit() == null ? Long.MAX_VALUE : count(in, q.limit(), env, "limit");
        int from = (int) Math.min(rows.size(), offset);
        int to = (int) Math.min(rows.size(), from + Math.min(limit, Integer.MAX_VALUE));
        rows = rows.subList(from, to);

        // one column gives plain values (select p.name); a named one or several give tables (select name: p.name)
        List<Object> out = new ArrayList<>(rows.size());
        boolean single = q.columns().size() == 1 && !q.columns().get(0).named();
        for (Env row : rows) {
            Gil.checkpoint();
            Object[] values = early.get(row);
            if (single) {
                out.add(values != null ? values[0] : in.eval(q.columns().get(0).expr(), row));
            } else {
                Map<String, Object> m = new LinkedHashMap<>();
                for (int c = 0; c < q.columns().size(); c++) {
                    Node.Column col = q.columns().get(c);
                    m.put(col.name(), values != null ? values[c] : in.eval(col.expr(), row));
                }
                out.add(RTable.of(m));
            }
        }
        return q.distinct() ? Methods.distinct(out) : out;
    }

    /** Does an order by key use a column's name (one that isn't also the row's or the group's name)? */
    private static boolean ordersByColumn(Node.Query q) {
        java.util.Set<String> reads = new java.util.HashSet<>();
        for (Node.OrderKey k : q.orderBy()) xyz.etworks.rbiscript.lang.Parser.namesRead(k.key(), reads);
        for (Node.Column c : q.columns()) {
            if (reads.contains(c.name()) && !q.vars().contains(c.name()) && !c.name().equals(q.into())) return true;
        }
        return false;
    }

    private static long count(Interpreter in, Node n, Env env, String what) {
        Object v = in.eval(n, env);
        if (!(v instanceof Long l) || l < 0) {
            throw RbisException.of("ValueError", what + " needs a whole number of rows (0 or more), not " + Values.str(v) + ".");
        }
        return l;
    }

    /** One scope per row that passes the where. */
    private static List<Env> rows(Interpreter in, Node.Query q, Env env) {
        Object source = in.eval(q.source(), env);
        List<String> vars = q.vars();
        Iterator<Object> it;
        if (source instanceof RTable t && vars.size() == 2 && t.arr.isEmpty()) {
            List<Object> pairs = new ArrayList<>();
            for (var e : t.map.entrySet()) pairs.add(new Tuple(Arrays.asList(e.getKey(), e.getValue())));
            it = pairs.iterator();
        } else {
            it = Methods.iterate(in, source);
        }
        List<Env> out = new ArrayList<>();
        long i = 0;
        while (it.hasNext()) {
            Gil.checkpoint();
            Object v = it.next();
            Env row = new Env(env);
            if (vars.size() == 1) {
                row.define(vars.get(0), v);
            } else if (v instanceof Tuple || v instanceof List<?>) {
                List<Object> parts = Methods.toList(in, v, "unpack");
                for (int k = 0; k < vars.size(); k++) row.define(vars.get(k), k < parts.size() ? parts.get(k) : null);
            } else {
                row.define(vars.get(0), i);
                row.define(vars.get(1), v);
            }
            i++;
            if (q.where() != null && !Values.truthy(in.eval(q.where(), row))) continue;
            out.add(row);
        }
        return out;
    }

    /** group by key into g: one scope per group, in the order each key first appears, with g = {key, items, count}. */
    private static List<Env> group(Interpreter in, Node.Query q, Env env, List<Env> rows) {
        List<Object> keys = new ArrayList<>();
        List<List<Object>> items = new ArrayList<>();
        Map<Object, Integer> fast = new HashMap<>(); // strings, whole numbers, symbols and booleans
        for (Env row : rows) {
            Object key = in.eval(q.groupBy(), row);
            Object hashable = key instanceof String || key instanceof Long || key instanceof Boolean ? key
                    : key instanceof Sym s ? "\u0000sym:" + s.name : null;
            Integer at = hashable != null ? fast.get(hashable) : null;
            if (at == null && hashable == null) {
                for (int k = 0; k < keys.size(); k++) {
                    if (Values.equal(keys.get(k), key)) {
                        at = k;
                        break;
                    }
                }
            }
            if (at == null) {
                at = keys.size();
                keys.add(key);
                items.add(new ArrayList<>());
                if (hashable != null) fast.put(hashable, at);
            }
            items.get(at).add(rowValue(q, row));
        }
        List<Env> out = new ArrayList<>();
        for (int k = 0; k < keys.size(); k++) {
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("key", keys.get(k));
            g.put("items", items.get(k));
            g.put("count", (long) items.get(k).size());
            Env scope = new Env(env);
            scope.define(q.into(), RTable.of(g));
            if (q.having() != null && !Values.truthy(in.eval(q.having(), scope))) continue;
            out.add(scope);
        }
        return out;
    }

    /** What a group's items hold: the row itself, or a tuple when the query names two things (from k, v in ...). */
    private static Object rowValue(Node.Query q, Env row) {
        if (q.vars().size() == 1) return row.find(q.vars().get(0)).value;
        List<Object> parts = new ArrayList<>();
        for (String v : q.vars()) parts.add(row.find(v).value);
        return new Tuple(parts);
    }

    /** order by a, b desc: a stable sort, so rows with equal keys keep their order. Missing values sort last. */
    private static List<Env> order(Interpreter in, Node.Query q, List<Env> rows) {
        int n = q.orderBy().size();
        List<Object[]> keyed = new ArrayList<>(rows.size());
        for (Env row : rows) {
            Object[] k = new Object[n + 1];
            for (int j = 0; j < n; j++) k[j] = in.eval(q.orderBy().get(j).key(), row);
            k[n] = row;
            keyed.add(k);
        }
        keyed.sort((a, b) -> {
            for (int j = 0; j < n; j++) {
                Object x = a[j], y = b[j];
                int c;
                if (x == null || y == null) c = x == null ? (y == null ? 0 : 1) : -1; // nil last either way
                else c = q.orderBy().get(j).descending() ? Values.compare(y, x) : Values.compare(x, y);
                if (c != 0) return c;
            }
            return 0;
        });
        List<Env> out = new ArrayList<>(keyed.size());
        for (Object[] k : keyed) out.add((Env) k[n]);
        return out;
    }
}
