package xyz.etworks.rbiscript.runtime;

import java.util.concurrent.ConcurrentHashMap;

/** A symbol such as {@code :pending}: an interned name, compared by identity. */
public final class Sym {
    private static final ConcurrentHashMap<String, Sym> ALL = new ConcurrentHashMap<>();
    public final String name;

    private Sym(String name) {
        this.name = name;
    }

    public static Sym of(String name) {
        return ALL.computeIfAbsent(name, Sym::new);
    }

    @Override
    public String toString() {
        return ":" + name;
    }
}
