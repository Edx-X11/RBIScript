package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lib.Modules;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** The functions every script can use without importing anything, and the standard modules. */
public final class Builtins {

    private static BufferedReader stdin;

    private Builtins() {
    }

    public static void install(Interpreter in) {
        Env g = in.globals;
        def(g, "print", a -> {
            String sep = Values.str(a.named("sep", " "));
            String end = Values.str(a.named("end", "\n"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.size(); i++) {
                if (i > 0) sb.append(sep);
                sb.append(Values.str(a.get(i)));
            }
            sb.append(end);
            in.out.print(sb);
            in.out.flush();
            return null;
        });
        alias(g, "println", "print");
        def(g, "eprint", a -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.size(); i++) {
                if (i > 0) sb.append(' ');
                sb.append(Values.str(a.get(i)));
            }
            in.err.println(sb);
            return null;
        });
        def(g, "input", a -> readLine(in, a.size() > 0 ? Values.str(a.get(0)) : ""));
        def(g, "len", a -> {
            Object v = a.get(0);
            return switch (v) {
                case String s -> (long) s.codePointCount(0, s.length());
                case List<?> l -> (long) l.size();
                case RTable t -> (long) t.size();
                case Tuple t -> (long) t.items().size();
                case RRange r -> r.size();
                case RChannel c -> (long) c.size();
                case null -> throw RbisException.type("len(null): there's nothing there to count.");
                default -> {
                    Object m = Methods.tryMember(in, v, "len");
                    if (m instanceof RCallable c) yield c.call(in, CallArgs.of(in));
                    throw RbisException.type(Values.typeName(v) + " has no length.");
                }
            };
        });
        def(g, "range", a -> {
            long from = a.size() >= 2 ? a.integer(0) : 0;
            long to = a.size() >= 2 ? a.integer(1) : a.integer(0);
            long step = a.size() >= 3 ? a.integer(2) : (to >= from ? 1 : -1);
            if (step == 0) throw RbisException.value("range() step can't be 0.");
            return new RRange(from, to, false, step);
        });
        def(g, "str", a -> Values.str(a.get(0, "")));
        def(g, "repr", a -> Values.repr(a.get(0, null)));
        def(g, "int", a -> Types.toLong(a.get(0)));
        def(g, "float", a -> Types.cast(in, a.get(0), new xyz.etworks.rbiscript.lang.TypeRef.Named("Float", List.of(), null), null, false));
        def(g, "bool", a -> Values.truthy(a.get(0, null)));
        def(g, "dec", a -> Ops.dec(a.get(0) instanceof String s ? Double.parseDouble(s) : a.get(0)));
        def(g, "sym", a -> Sym.of(Values.str(a.get(0))));
        def(g, "path", a -> new RPath(Fs.path(in, a.get(0))));
        def(g, "list", a -> a.size() == 0 ? new ArrayList<>() : Methods.toList(in, a.get(0), "list"));
        def(g, "tuple", a -> new Tuple(Collections.unmodifiableList(new ArrayList<>(a.pos))));
        def(g, "table", a -> {
            RTable t = new RTable();
            for (var e : a.named.entrySet()) t.map.put(e.getKey(), e.getValue());
            return t;
        });
        alias(g, "dict", "table");
        alias(g, "map", "table");
        def(g, "type_of", a -> Values.typeName(a.get(0, null)));
        alias(g, "typeof", "type_of");
        def(g, "sleep", a -> {
            Gil.sleep(Interpreter.toMillis(a.get(0)));
            return null;
        });
        def(g, "exit", a -> {
            throw new ExitSignal((int) a.integer(0, "code", 0));
        });
        def(g, "assert", a -> {
            if (!Values.truthy(a.get(0))) {
                throw RbisException.of("AssertError", a.size() > 1 ? Values.str(a.get(1)) : "Assertion failed.");
            }
            return null;
        });
        def(g, "assert_eq", a -> {
            if (!Values.equal(a.get(0), a.get(1))) {
                throw RbisException.of("AssertError", (a.size() > 2 ? Values.str(a.get(2)) + ": " : "")
                        + "expected " + Values.repr(a.get(1)) + ", got " + Values.repr(a.get(0)) + ".");
            }
            return null;
        });
        def(g, "assert_throws", a -> {
            try {
                in.call(a.fnArg(0));
            } catch (RbisException e) {
                return e.error;
            }
            throw RbisException.of("AssertError", "Expected an error, but none was thrown.");
        });
        def(g, "panic", a -> {
            throw RbisException.of("Error", a.size() > 0 ? Values.str(a.get(0)) : "panic");
        });
        def(g, "hash", a -> sha256(Values.str(a.get(0)).getBytes(StandardCharsets.UTF_8)));
        alias(g, "sha256", "hash");
        def(g, "uuid", a -> UUID.randomUUID().toString());
        def(g, "min", a -> extreme(in, a, true));
        def(g, "max", a -> extreme(in, a, false));
        def(g, "sum", a -> {
            Object acc = 0L;
            for (Object o : Methods.toList(in, a.get(0), "sum")) acc = Ops.add(acc, o);
            return acc;
        });
        def(g, "abs", a -> a.get(0) instanceof Long l ? (Object) Math.abs(l) : (Object) Math.abs(Values.toDouble(a.get(0))));
        def(g, "round", a -> Methods.member(in, a.get(0), "round", null) instanceof RCallable c
                ? c.call(in, new CallArgs(in, new ArrayList<>(a.pos.subList(1, a.size())), a.named, null)) : a.get(0));
        def(g, "sorted", a -> {
            List<Object> l = Methods.toList(in, a.get(0), "sorted");
            if (a.block != null || a.size() > 1) l.sort(Methods.by(in, a.fnArg(1)));
            else l.sort(Methods.natural());
            if (a.flag("reverse", false) || a.flag("desc", false)) Collections.reverse(l);
            return l;
        });
        def(g, "reversed", a -> {
            Object v = a.get(0);
            if (v instanceof String s) return new StringBuilder(s).reverse().toString();
            List<Object> l = Methods.toList(in, v, "reversed");
            Collections.reverse(l);
            return l;
        });
        def(g, "zip", a -> {
            List<List<Object>> lists = new ArrayList<>();
            for (Object o : a.pos) lists.add(Methods.toList(in, o, "zip"));
            List<Object> out = new ArrayList<>();
            int n = lists.stream().mapToInt(List::size).min().orElse(0);
            for (int i = 0; i < n; i++) {
                List<Object> row = new ArrayList<>();
                for (List<Object> l : lists) row.add(l.get(i));
                out.add(new Tuple(Collections.unmodifiableList(row)));
            }
            return out;
        });
        def(g, "enumerate", a -> {
            List<Object> out = new ArrayList<>();
            long i = a.integer(1, "start", 0);
            for (Object o : Methods.toList(in, a.get(0), "enumerate")) {
                out.add(new Tuple(Collections.unmodifiableList(new ArrayList<>(java.util.Arrays.asList(i++, o)))));
            }
            return out;
        });
        def(g, "format", a -> Methods.format(in, a.str(0), new ArrayList<>(a.pos.subList(1, a.size()))));
        def(g, "yield", a -> {
            RCoroutine co = RCoroutine.current();
            if (co == null) throw RbisException.of("ValueError", "yield only works inside a coroutine { ... }.");
            return co.yieldValue(a.get(0, null));
        });
        def(g, "await_all", a -> in.await(a.list(0)));
        def(g, "asm!", a -> {
            throw RbisException.of("UnsupportedError", "asm!(" + (a.size() > 0 ? Values.repr(a.get(0)) : "") + ") needs a native target; "
                    + "the rbis interpreter runs on the JVM.").error.hint("rbis check still validates this code.").raise();
        });
        def(g, "callable", a -> a.get(0) instanceof RCallable);
        def(g, "regex", a -> {
            String re = a.str(0);
            try {
                java.util.regex.Pattern.compile(re);
            } catch (java.util.regex.PatternSyntaxException e) {
                throw RbisException.value("Bad regex: " + e.getDescription());
            }
            RTable t = new RTable();
            t.put("__regex", re);
            t.put("matches", new NativeFn("matches", x -> java.util.regex.Pattern.compile(re).matcher(x.str(0)).find()));
            t.put("find_all", new NativeFn("find_all", x -> Methods.regexAll(x.str(0), re)));
            return t;
        });

        // error values: IOError("message") etc.
        for (String kind : RError.PARENTS.keySet()) errorCtor(g, kind);
        errorCtor(g, "Error");

        // VRChat behavior helpers: a local, single-player simulator
        def(g, "sync", a -> {
            if (a.get(0) instanceof RObject o) {
                o.syncs++;
                o.dirty.clear();
            }
            return null;
        });
        alias(g, "request_serialization", "sync");
        def(g, "take_ownership", a -> {
            if (a.get(0) instanceof RObject o) o.owned = true;
            return null;
        });
        def(g, "release_ownership", a -> {
            if (a.get(0) instanceof RObject o) o.owned = false;
            return null;
        });
        def(g, "is_owner", a -> a.get(0) instanceof RObject o ? o.owned : Boolean.TRUE);
        def(g, "emit", a -> {
            Object target = a.get(0);
            if (!(target instanceof RObject o)) throw RbisException.type("emit(obj, :event, ...) needs an object first.");
            Object ev = a.get(1);
            RFunction h = o.event(ev instanceof Sym s ? s.name : Values.str(ev));
            if (h == null) return null;
            return in.callFunction(h.bind(o), new CallArgs(in, new ArrayList<>(a.pos.subList(2, a.size())), a.named, a.block));
        });

        Ui.install(in, g);
        Modules.install(in);
    }

    private static void errorCtor(Env g, String kind) {
        def(g, kind, a -> {
            RError e = RError.of(kind, a.size() > 0 ? Values.str(a.get(0)) : kind);
            for (var n : a.named.entrySet()) e.fields.put(n.getKey(), n.getValue());
            if (a.named.get("hint") instanceof String h) e.hint = h;
            return e;
        });
    }

    private static Object extreme(Interpreter in, CallArgs a, boolean min) {
        List<Object> items = a.size() == 1 ? Methods.toList(in, a.get(0), min ? "min" : "max") : new ArrayList<>(a.pos);
        if (items.isEmpty()) return null;
        java.util.Comparator<Object> c = a.block != null || a.has("key") ? Methods.by(in, (RCallable) a.named("key", a.block)) : Methods.natural();
        return min ? Collections.min(items, c) : Collections.max(items, c);
    }

    static void def(Env g, String name, Native f) {
        g.vars.put(name, new Binding(new NativeFn(name, f), false, null, "fn"));
    }

    static void alias(Env g, String name, String target) {
        g.vars.put(name, g.vars.get(target));
    }

    public static synchronized String readLine(Interpreter in, String prompt) {
        in.out.print(prompt);
        in.out.flush();
        return Gil.blocking(() -> {
            try {
                if (stdin == null) stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                return stdin.readLine();
            } catch (IOException e) {
                return null;
            }
        });
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code exit(code)}: stops the program. */
    public static final class ExitSignal extends RuntimeException {
        public final int code;

        public ExitSignal(int code) {
            super(null, null, false, false);
            this.code = code;
        }
    }
}
