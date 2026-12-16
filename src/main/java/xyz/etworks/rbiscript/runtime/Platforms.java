package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Roc-style platforms. A {@code platform} is the only way an {@code app} reaches the world: the app runs with no file,
 * command, network or environment access of its own, sees none of the script around it (only built-ins), and calls
 * the platform's functions, which run with the platform's access. A platform's settings ({@code platform
 * Notes(read: [p"~/notes"])}) limit the platform itself, so what an app can do is all written down in one place.
 */
public final class Platforms {
    private Platforms() {
    }

    /** A declared platform: what it offers and the limits its code runs with. */
    public record RPlatform(String name, Map<String, Object> offers, List<Caps.Set> scope) {
        @Override
        public String toString() {
            return "<platform " + name + ": " + String.join(", ", offers.keySet()) + ">";
        }
    }

    static RPlatform declare(Interpreter in, Node.Platform p, Env env) {
        List<Caps.Set> scope = new ArrayList<>(Caps.current() == null ? List.of() : Caps.current());
        if (!p.args().isEmpty()) {
            Map<String, Object> named = new LinkedHashMap<>();
            for (Node.Arg a : p.args()) named.put(a.name(), in.eval(a.value(), env));
            scope.add(Caps.of(in, named, "platform " + p.name()));
        }
        List<Caps.Set> limits = List.copyOf(scope);
        Env penv = new Env(env);
        Caps.with(limits, () -> in.execStatements(p.body().stmts(), penv)); // made under its limits, so its functions keep them
        Map<String, Object> offers = new LinkedHashMap<>();
        for (var e : new java.util.TreeMap<>(penv.vars).entrySet()) { // in name order
            if (e.getKey().startsWith("_")) continue; // _helpers stay inside
            Object v = e.getValue().value;
            offers.put(e.getKey(), v instanceof RCallable c ? wrap(in, p.name(), c, limits) : v);
        }
        RPlatform rp = new RPlatform(p.name(), offers, limits);
        env.define(p.name(), rp, false);
        return rp;
    }

    /** A platform function, as an app sees it: it runs with the platform's limits, not the app's. */
    private static RCallable wrap(Interpreter in, String platform, RCallable fn, List<Caps.Set> limits) {
        return new NativeFn(platform + "." + fn.name(), a -> Caps.with(limits, () -> fn.call(in, a)));
    }

    static Object run(Interpreter in, Node.App app, Env env) {
        Env aenv = new Env(in.globals); // only built-ins: nothing from the script around it
        List<String> names = new ArrayList<>();
        for (Node pn : app.platforms()) {
            Object v = in.eval(pn, env);
            if (!(v instanceof RPlatform p)) {
                throw RbisException.type("app \"" + app.name() + "\" uses " + Values.typeName(v) + " (" + Values.repr(v)
                        + "), which isn't a platform.").error.hint("Declare one with platform Name { fn ... }").raise();
            }
            names.add(p.name());
            for (var e : p.offers().entrySet()) {
                if (aenv.vars.containsKey(e.getKey())) {
                    throw RbisException.of("NameError", "Two platforms of app \"" + app.name() + "\" both offer " + e.getKey() + ".");
                }
                aenv.define(e.getKey(), e.getValue(), false);
            }
            aenv.define(p.name(), p, false);
        }
        Caps.Set none = new Caps.Set(List.of(), List.of(), List.of(), List.of(), List.of(), false,
                "app \"" + app.name() + "\" (it reaches the world only through " + String.join(", ", names) + ")");
        return Caps.narrow(none, () -> in.exec(app.body(), aenv));
    }

    /** platform.name and the things it offers, read from outside. */
    static Object member(RPlatform p, String name) {
        if (name.equals("name")) return p.name();
        if (name.equals("offers")) return new ArrayList<Object>(p.offers().keySet());
        return p.offers().containsKey(name) ? p.offers().get(name) : Methods.NONE;
    }
}
