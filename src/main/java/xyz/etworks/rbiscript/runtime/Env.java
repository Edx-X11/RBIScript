package xyz.etworks.rbiscript.runtime;

import java.util.HashMap;
import java.util.Map;

/**
 * A scope. Inside a method the scope also sees the object's fields, C#/Java style: {@code hp -= 1} means
 * {@code self.hp -= 1} when there is no local called {@code hp}.
 */
public final class Env {
    public final Env parent;
    public final Map<String, Binding> vars = new HashMap<>(8);
    /** The object whose fields and methods are visible here (methods, behavior events, view bodies). */
    public final RObject self;
    /** The class a method belongs to, for super and priv. */
    public final RClass owner;

    public Env(Env parent) {
        this(parent, parent == null ? null : null, null);
    }

    public Env(Env parent, RObject self, RClass owner) {
        this.parent = parent;
        this.self = self;
        this.owner = owner;
    }

    public Binding find(String name) {
        for (Env e = this; e != null; e = e.parent) {
            Binding b = e.vars.get(name);
            if (b != null) return b;
            if (e.self != null && e.self.hasField(name)) return null; // a field: the caller reads it from self
        }
        return null;
    }

    /** The nearest object whose fields this scope can see. */
    public RObject selfObject() {
        for (Env e = this; e != null; e = e.parent) if (e.self != null) return e.self;
        return null;
    }

    public RClass ownerClass() {
        for (Env e = this; e != null; e = e.parent) if (e.owner != null) return e.owner;
        return null;
    }

    /** The object that holds {@code name} as a field, if the name is a field before it is a variable. */
    public RObject fieldHolder(String name) {
        for (Env e = this; e != null; e = e.parent) {
            if (e.vars.containsKey(name)) return null;
            if (e.self != null && e.self.hasField(name)) return e.self;
        }
        return null;
    }

    public void define(String name, Object value) {
        vars.put(name, new Binding(value, true, null, "var"));
    }

    public void define(String name, Object value, boolean mutable) {
        vars.put(name, new Binding(value, mutable, null, mutable ? "var" : "let"));
    }

    public Env root() {
        Env e = this;
        while (e.parent != null) e = e.parent;
        return e;
    }
}
