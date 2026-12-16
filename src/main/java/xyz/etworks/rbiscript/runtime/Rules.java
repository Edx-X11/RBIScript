package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Inform-style rules: {@code rule "low health" when player.hp < 20 { ... }}. A rule remembers whether its
 * condition was true; when a variable or field it reads changes, it looks again and runs its block if the condition
 * has just turned true. It doesn't run again until the condition has been false in between, so a rule that changes
 * what it reads can't loop forever.
 */
public final class Rules {

    static final class Rule {
        final String name;
        final Node.Rule decl;
        final Env env;
        boolean lastTrue;
        boolean on = true;
        boolean running;
        long fired;

        Rule(Node.Rule decl, Env env) {
            this.name = decl.name();
            this.decl = decl;
            this.env = env;
        }
    }

    private final Map<String, Rule> byName = new LinkedHashMap<>();
    private final Map<String, List<Rule>> byRead = new HashMap<>();
    private volatile boolean any;

    /** Called for each {@code rule} statement. Declaring a rule again (same name) replaces the old one. */
    public synchronized void add(Interpreter in, Node.Rule decl, Env env) {
        Rule old = byName.remove(decl.name());
        if (old != null) for (List<Rule> l : byRead.values()) l.remove(old);
        Rule r = new Rule(decl, env);
        byName.put(r.name, r);
        for (String read : decl.reads()) byRead.computeIfAbsent(read, k -> new ArrayList<>()).add(r);
        any = true;
        check(in, r); // a rule whose condition is already true runs straight away
    }

    /** A variable ({@code name}) or field ({@code .name}) changed: look at the rules that read it. */
    public void changed(Interpreter in, String read) {
        if (!any) return;
        List<Rule> rules;
        synchronized (this) {
            List<Rule> l = byRead.get(read);
            if (l == null || l.isEmpty()) return;
            rules = new ArrayList<>(l);
        }
        for (Rule r : rules) check(in, r);
    }

    private void check(Interpreter in, Rule r) {
        if (!r.on || r.running) return;
        r.running = true;
        try {
            boolean now = Values.truthy(in.eval(r.decl.when(), r.env));
            boolean was = r.lastTrue;
            r.lastTrue = now;
            if (now && !was) {
                r.fired++;
                in.execStatements(r.decl.body().stmts(), new Env(r.env));
            }
        } finally {
            r.running = false;
        }
    }

    private synchronized Rule find(String name) {
        Rule r = byName.get(name);
        if (r == null) {
            throw RbisException.of("NameError", "There's no rule called \"" + name + "\".").error
                    .hint(byName.isEmpty() ? "Declare one with rule \"" + name + "\" when <condition> { ... }"
                            : "The rules are: " + String.join(", ", byName.keySet()))
                    .raise();
        }
        return r;
    }

    /** The {@code rules} module: list them, switch them off and on, count how often they ran. */
    public static RModule module(Interpreter in) {
        Rules rs = in.rules;
        RModule m = new RModule("rules", "the rule \"...\" when ... { } blocks in this program");
        m.fn("list", a -> {
            List<Object> out = new ArrayList<>();
            synchronized (rs) {
                for (Rule r : rs.byName.values()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("name", r.name);
                    row.put("on", r.on);
                    row.put("fired", r.fired);
                    row.put("reads", new ArrayList<Object>(r.decl.reads()));
                    out.add(RTable.of(row));
                }
            }
            return out;
        });
        m.fn("off", a -> {
            rs.find(a.str(0)).on = false;
            return null;
        });
        m.fn("on", a -> { // switching a rule back on looks again, so it runs if its condition is true now
            Rule r = rs.find(a.str(0));
            if (!r.on) {
                r.on = true;
                r.lastTrue = false;
                rs.check(in, r);
            }
            return null;
        });
        m.fn("fired", a -> rs.find(a.str(0)).fired);
        m.fn("check", a -> { // look at every rule again (after changing something rules can't see, like a list's items)
            List<Rule> all;
            synchronized (rs) {
                all = new ArrayList<>(rs.byName.values());
            }
            for (Rule r : all) rs.check(in, r);
            return null;
        });
        return m;
    }
}
