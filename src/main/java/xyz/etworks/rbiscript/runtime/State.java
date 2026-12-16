package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Values that outlive a run. {@code @persist var visits = 0} takes its saved value when the script starts and is
 * saved whenever it changes (and when the script ends, so changes inside lists and tables are kept too). Each
 * script has its own file in {@code ~/.rbis/state} ({@code RBIS_STATE_DIR} moves it). {@code sys.state} saves,
 * forgets, and takes snapshots of all of a script's variables.
 *
 * <p>Values are kept as JSON. Structs come back as structs when the variable has a struct type.
 */
public final class State {

    private final Interpreter in;
    /** Each file's values: the script's own file, and any @persist(file: ...) ones. */
    private final Map<Path, Store> stores = new LinkedHashMap<>();

    private static final class Store {
        RTable saved; // what the file holds
        final Map<String, Binding> vars = new LinkedHashMap<>();
    }

    State(Interpreter in) {
        this.in = in;
    }

    /** The file this script's values live in: ~/.rbis/state/name-1a2b3c4d.json (by the script's full path). */
    public Path file() {
        Object dir = in.getenv("RBIS_STATE_DIR");
        Path base = dir != null ? Path.of(Values.str(dir)) : Path.of(System.getProperty("user.home"), ".rbis", "state");
        Path script = in.mainSource == null || in.mainSource.path() == null ? null : in.mainSource.path().toAbsolutePath().normalize();
        String name = script == null ? "prompt" : script.getFileName().toString().replaceFirst("\\.rbis$", "");
        String id = script == null ? "0" : String.format("%08x", script.toString().hashCode());
        return base.resolve(name.replaceAll("[^A-Za-z0-9._-]", "_") + "-" + id + ".json");
    }

    private Store store(Path f) {
        Path key = f.toAbsolutePath().normalize();
        Store st = stores.get(key);
        if (st != null) return st;
        st = new Store();
        st.saved = new RTable();
        if (Files.isRegularFile(key)) {
            try {
                if (Json.parse(Files.readString(key, StandardCharsets.UTF_8)) instanceof RTable t) st.saved = t;
            } catch (IOException | RbisException e) {
                in.err.println(in.colour("#f0a359", "rbis: couldn't read saved state from " + key + " (" + e.getMessage()
                        + "); starting fresh."));
            }
        }
        stores.put(key, st);
        return st;
    }

    private RTable saved() {
        return store(file()).saved;
    }

    /**
     * {@code @persist var x = ...}: gives the binding its saved value (if there is one) and keeps it saved, in the
     * script's own file or in {@code file} ({@code @persist(file: "shared.json")}, which several scripts can share).
     */
    void attach(String name, Binding b, Env env, Path file) {
        if (!b.mutable) {
            throw RbisException.type("@persist is for a var (something that changes), not a " + b.kind + ".").error
                    .hint("@persist var " + name + " = ...").raise();
        }
        Store st = store(file != null ? file : file());
        st.vars.put(name, b);
        b.persist = this;
        if (st.saved.has(name)) b.value = revive(st.saved.get(name), b.type, env, name);
    }

    /** A saved JSON value back as the variable's type (structs rebuilt, decimals exact, whole numbers whole). */
    Object revive(Object v, TypeRef type, Env env, String name) {
        if (type == null || v == null) return v;
        TypeRef t = type instanceof TypeRef.Nullable n ? n.inner() : type;
        try {
            if (t instanceof TypeRef.Named n && v instanceof RTable table) {
                Binding cls = env.find(n.name());
                if (cls != null && cls.value instanceof RClass c && (c.kind.equals("struct") || c.kind.equals("class"))) {
                    Map<String, Object> named = new LinkedHashMap<>();
                    for (Node.VarDecl f : c.allFields()) if (f.name() != null && table.has(f.name())) named.put(f.name(), table.get(f.name()));
                    return c.call(in, new CallArgs(in, new ArrayList<>(), named, null));
                }
            }
            Object c = Types.coerce(in, v, type, env);
            Types.check(in, c, type, env, "the saved '" + name + "'");
            return c;
        } catch (RbisException e) {
            in.err.println(in.colour("#f0a359", "rbis: the saved " + name + " doesn't fit " + type + " any more ("
                    + e.error.message.replaceAll("\\.$", "") + "), so it starts from its first value."));
            throw new Mismatch();
        }
    }

    /** Thrown when a saved value no longer fits its variable: the declared starting value is used instead. */
    static final class Mismatch extends RuntimeException {
        Mismatch() {
            super(null, null, false, false);
        }
    }

    /** Called whenever a @persist variable is assigned. */
    void changed() {
        save();
    }

    /** Writes every @persist value now (also done when the script ends). */
    public void save() {
        for (var e : stores.entrySet()) {
            Store st = e.getValue();
            if (st.vars.isEmpty()) continue;
            RTable out = new RTable();
            out.map.putAll(st.saved.map);
            for (var v : st.vars.entrySet()) out.set(v.getKey(), plain(v.getValue().value));
            write(e.getKey(), out);
            st.saved = out;
        }
    }

    /** Values as JSON can hold them: objects as their fields, decimals and units as numbers. */
    static Object plain(Object v) {
        return switch (v) {
            case null -> null;
            case RObject o -> {
                RTable t = new RTable();
                for (var e : o.fields.entrySet()) t.set(e.getKey(), plain(e.getValue()));
                yield t;
            }
            case RTable t -> {
                RTable c = new RTable();
                for (Object x : t.arr) c.arr.add(plain(x));
                for (var e : t.map.entrySet()) c.map.put(e.getKey(), plain(e.getValue()));
                yield c;
            }
            case List<?> l -> {
                List<Object> c = new ArrayList<>();
                for (Object x : l) c.add(plain(x));
                yield c;
            }
            case Tuple tu -> plain(tu.items());
            case Quantity q -> q.number();
            case Sym s -> s.name;
            case RPath p -> p.toString();
            default -> v;
        };
    }

    void write(Path f, RTable values) {
        try {
            Files.createDirectories(f.getParent());
            Path tmp = Files.createTempFile(f.getParent(), f.getFileName().toString(), ".part");
            Files.writeString(tmp, Json.stringify(values, true) + "\n", StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw RbisException.of("StateError", "Couldn't save the script's state to " + f + ": " + e.getMessage());
        }
    }

    /** Forgets saved values: one name, or all of them. The variables keep their current values until next run. */
    public long forget(String name) {
        Store st = store(file());
        RTable s = st.saved;
        long n;
        if (name == null) {
            n = s.size();
            s = new RTable();
        } else {
            n = s.remove(name) == null ? 0 : 1;
        }
        st.saved = s;
        if (s.size() == 0) {
            try {
                Files.deleteIfExists(file());
            } catch (IOException e) {
                throw RbisException.of("StateError", "Couldn't delete " + file() + ": " + e.getMessage());
            }
        } else {
            write(file(), s);
        }
        return n;
    }

    // ============================================================================================== snapshots

    /** Every var in the script (not functions, types or modules), as JSON can hold them, into {@code f}. */
    public RTable snapshot(Path f) {
        RTable out = new RTable();
        Env main = in.mainEnv;
        if (main == null) throw RbisException.of("StateError", "There's no running script to take a snapshot of.");
        for (var e : main.vars.entrySet()) {
            Binding b = e.getValue();
            if (!b.mutable || b.kind.equals("fn") || b.value instanceof RCallable || b.value instanceof RModule) continue;
            out.set(e.getKey(), plain(b.value));
        }
        write(f, out);
        return out;
    }

    /** Puts the values from a snapshot back into the script's vars (ones that no longer exist are skipped). */
    public List<Object> restore(Path f) {
        RTable values;
        try {
            if (!(Json.parse(Files.readString(f, StandardCharsets.UTF_8)) instanceof RTable t)) {
                throw RbisException.of("StateError", f + " isn't a snapshot.");
            }
            values = t;
        } catch (IOException e) {
            throw RbisException.of("StateError", "Couldn't read the snapshot " + f + ": " + e.getMessage());
        }
        List<Object> restored = new ArrayList<>();
        Env main = in.mainEnv;
        for (var e : values.map.entrySet()) {
            String name = Values.str(e.getKey());
            Binding b = main.vars.get(name);
            if (b == null || !b.mutable) continue;
            try {
                in.setVariable(name, revive(e.getValue(), b.type, main, name), main);
                restored.add(name);
            } catch (Mismatch m) {
                // its saved value no longer fits: left as it is
            }
        }
        return restored;
    }
}
