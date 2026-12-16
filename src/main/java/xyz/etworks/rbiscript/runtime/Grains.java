package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Orleans-style grains: {@code grain Counter { ... }}, then {@code Counter.get("maddie")}. There is one grain per
 * id, made the first time it's asked for, and it handles one call at a time: a second caller waits until the
 * first call has finished, even when that call waits on something (a command, a download, sleep), so its fields
 * never change halfway through a call. {@code @persist grain} keeps each grain's fields between runs, saved after
 * every call.
 */
final class Grains {

    private Grains() {
    }

    /** Everything about one active grain. */
    static final class Active {
        final RObject obj;
        final ReentrantLock lock = new ReentrantLock(true);
        Path file; // where its fields are saved (@persist), or null

        Active(RObject obj) {
            this.obj = obj;
        }
    }

    /** The grains of each type, by id. */
    static Map<String, Active> registry(Interpreter in, RClass cls) {
        @SuppressWarnings("unchecked")
        Map<RClass, Map<String, Active>> all = (Map<RClass, Map<String, Active>>) in.extras
                .computeIfAbsent("grains", k -> new java.util.concurrent.ConcurrentHashMap<RClass, Map<String, Active>>());
        return all.computeIfAbsent(cls, k -> new java.util.concurrent.ConcurrentHashMap<>());
    }

    /** Members of a grain type: get(id), ids(), forget(id). */
    static Object member(Interpreter in, RClass cls, String name) {
        return switch (name) {
            case "get" -> new NativeFn(cls.name + ".get", a -> get(in, cls, a.size() == 0 ? "default" : Values.str(a.get(0))).obj);
            case "ids" -> new NativeFn(cls.name + ".ids", a -> ids(in, cls));
            case "forget" -> new NativeFn(cls.name + ".forget", a -> forget(in, cls, Values.str(a.get(0))));
            default -> Methods.NONE;
        };
    }

    static Active get(Interpreter in, RClass cls, String id) {
        Map<String, Active> reg = registry(in, cls);
        Active act = reg.get(id);
        if (act != null) return act;
        synchronized (reg) {
            act = reg.get(id);
            if (act != null) return act;
            RObject o = (RObject) in.instantiate(cls, CallArgs.of(in), true);
            o.fields.put("id", id);
            act = new Active(o);
            act.file = folder(in, cls) == null ? null : folder(in, cls).resolve(safe(id) + ".json");
            if (act.file != null && Files.isRegularFile(act.file)) load(in, cls, act);
            reg.put(id, act);
            return act;
        }
    }

    /** @persist grain: its folder (from @persist(dir: ...), or the script's state folder). */
    static Path folder(Interpreter in, RClass cls) {
        for (Node.Decorator d : cls.decorators) {
            if (!d.name().equals("persist") && !d.name().equals("saved")) continue;
            for (Node.Arg a : d.args()) {
                if (a.name() == null || a.name().equals("dir")) {
                    return Fs.path(in, in.eval(a.value(), cls.env)).resolve(cls.name);
                }
            }
            Path state = in.state().file();
            return state.resolveSibling(state.getFileName().toString().replaceFirst("\\.json$", "") + "-grains").resolve(cls.name);
        }
        return null;
    }

    private static String safe(String id) {
        String s = id.replaceAll("[^A-Za-z0-9._-]", "_");
        return s.isEmpty() || s.startsWith(".") ? "_" + s : s;
    }

    private static void load(Interpreter in, RClass cls, Active act) {
        try {
            if (!(Json.parse(Files.readString(act.file, StandardCharsets.UTF_8)) instanceof RTable t)) return;
            for (Node.VarDecl f : cls.allFields()) {
                if (f.name() == null || !t.has(f.name())) continue;
                try {
                    act.obj.fields.put(f.name(), in.state().revive(t.get(f.name()), f.type(), cls.env, cls.name + "." + f.name()));
                } catch (State.Mismatch m) {
                    // that field's saved value no longer fits: it keeps its starting value
                }
            }
        } catch (IOException | RbisException e) {
            in.err.println(in.colour("#f0a359", "rbis: couldn't read " + act.file + " (" + e.getMessage() + "); starting fresh."));
        }
    }

    static void save(Interpreter in, Active act) {
        if (act.file == null) return;
        RTable t = new RTable();
        for (var e : act.obj.fields.entrySet()) {
            if (e.getKey().equals("id")) continue;
            t.set(e.getKey(), State.plain(e.getValue()));
        }
        in.state().write(act.file, t);
    }

    private static List<Object> ids(Interpreter in, RClass cls) {
        TreeSet<String> ids = new TreeSet<>(registry(in, cls).keySet());
        Path dir = folder(in, cls);
        if (dir != null && Files.isDirectory(dir)) {
            try (var s = Files.list(dir)) {
                for (Path p : s.toList()) {
                    String n = p.getFileName().toString();
                    if (!n.endsWith(".json")) continue;
                    String id = n.substring(0, n.length() - 5);
                    if (registry(in, cls).values().stream().noneMatch(a -> a.file != null && a.file.getFileName().toString().equals(n))) ids.add(id);
                }
            } catch (IOException ignored) {
                // only the active ones then
            }
        }
        return new ArrayList<>(ids);
    }

    private static boolean forget(Interpreter in, RClass cls, String id) {
        Active act = registry(in, cls).remove(id);
        Path file = act != null ? act.file : folder(in, cls) == null ? null : folder(in, cls).resolve(safe(id) + ".json");
        try {
            return (file != null && Files.deleteIfExists(file)) || act != null;
        } catch (IOException e) {
            throw RbisException.of("StateError", "Couldn't forget " + cls.name + " " + id + ": " + e.getMessage());
        }
    }

    /** Runs a method of a grain as its one call at a time, then saves its fields (for @persist grains). */
    static Object call(Interpreter in, RFunction f, CallArgs a, java.util.function.Supplier<Object> body) {
        RObject self = f.self;
        Active act = activeFor(in, self);
        if (act == null) return body.get(); // a grain object made some other way: no turn-taking
        ReentrantLock lock = act.lock;
        if (lock.isHeldByCurrentThread()) return body.get(); // a grain calling its own methods
        boolean got = Gil.blocking(() -> {
            try {
                return lock.tryLock(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        });
        if (!got) {
            throw RbisException.of("TimeoutError", self.cls.name + " " + self.fields.get("id") + " was busy for a minute, so "
                    + f.name + "() gave up.").error.hint("Two grains calling each other at the same time wait for each other forever; "
                    + "have one of them use spawn for the call.").raise();
        }
        try {
            return body.get();
        } finally {
            try {
                save(in, act);
            } finally {
                lock.unlock();
            }
        }
    }

    private static Active activeFor(Interpreter in, RObject self) {
        Object id = self.fields.get("id");
        if (id == null) return null;
        Active act = registry(in, self.cls).get(Values.str(id));
        return act != null && act.obj == self ? act : null;
    }

    /** Saves every active @persist grain (when the script ends). */
    static void saveAll(Interpreter in) {
        Object all = in.extras.get("grains");
        if (!(all instanceof Map<?, ?> m)) return;
        for (Object reg : m.values()) {
            if (!(reg instanceof Map<?, ?> r)) continue;
            for (Object act : r.values()) if (act instanceof Active a) save(in, a);
        }
    }
}
