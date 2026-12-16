package xyz.etworks.rbiscript.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** "Did you mean ...?" for unknown names, members and modules. */
final class Suggest {

    private Suggest() {
    }

    static RbisException nameError(String name, Env env) {
        Set<String> seen = new LinkedHashSet<>();
        for (Env e = env; e != null; e = e.parent) {
            seen.addAll(e.vars.keySet());
            if (e.self != null) seen.addAll(e.self.fields.keySet());
        }
        RError err = RError.of("NameError", "'" + name + "' isn't defined.");
        String close = closest(name, seen);
        if (close != null) err.hint("Did you mean '" + close + "'?");
        else if (name.equals("new")) err.hint("Make objects by calling the type: Player(...) or Player { ... }.");
        return err.raise();
    }

    static RbisException memberError(Interpreter in, Object obj, String name) {
        List<String> options = new ArrayList<>();
        if (obj instanceof RObject o) {
            options.addAll(o.fields.keySet());
            for (RClass c = o.cls; c != null; c = c.parent) options.addAll(c.methods.keySet());
        } else if (obj instanceof RModule m) {
            options.addAll(m.members.keySet());
        } else if (obj instanceof RTable t) {
            for (Object k : t.map.keySet()) options.add(String.valueOf(k));
        }
        options.addAll(List.of("length", "len", "upper", "lower", "trim", "split", "lines", "contains", "starts_with",
                "ends_with", "replace", "map", "filter", "where", "select", "each", "push", "pop", "sort", "sorted",
                "order_by", "join", "first", "last", "keys", "values", "items", "out", "err", "code", "ok", "exists",
                "read", "write", "mkdir", "times", "sec", "ms", "min", "message", "kind", "resume", "send", "recv"));
        String what = obj instanceof RModule m ? "module " + m.name : obj instanceof RObject o ? o.cls.name : Values.typeName(obj);
        RError err = RError.of("NameError", what + " has no member '" + name + "'.");
        String close = closest(name, options);
        if (close != null) err.hint("Did you mean ." + close + "?");
        else if (obj instanceof RModule m) err.hint("It has: " + String.join(", ", m.members.keySet()));
        return err.raise();
    }

    static RbisException importError(String path, Collection<String> modules) {
        RError err = RError.of("ImportError", "There's no module called '" + path + "'.");
        String close = closest(path.split("\\.")[0], modules);
        err.hint((close != null ? "Did you mean " + close + "? " : "") + "Built-in modules: " + String.join(", ", modules)
                + ". To import a file, use quotes: import \"./utils.rbis\"");
        return err.raise();
    }

    static String closest(String name, Collection<String> options) {
        String best = null;
        int bestD = Integer.MAX_VALUE;
        for (String o : options) {
            if (o.equals(name) || o.startsWith("__")) continue;
            int d = distance(name.toLowerCase(), o.toLowerCase());
            if (d < bestD) {
                bestD = d;
                best = o;
            }
        }
        return bestD <= Math.max(1, name.length() / 3) ? best : null;
    }

    static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }
}
