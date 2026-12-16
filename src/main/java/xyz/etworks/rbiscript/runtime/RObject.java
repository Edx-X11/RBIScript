package xyz.etworks.rbiscript.runtime;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** An instance of a class, struct, behavior or view. */
public final class RObject {
    public final RClass cls;
    public final Map<String, Object> fields = new LinkedHashMap<>();
    /** Behaviors: whether this player owns the object, and how many times it has been synced (local simulator). */
    public boolean owned = true;
    public int syncs;
    /** Fields changed since the last sync(). */
    public final Map<String, Object> dirty = new ConcurrentHashMap<>();
    /** True while init runs, so read-only properties can be set. */
    public boolean initialising;
    /** The active state's name, or null. */
    public String state;

    /** A method, the active state's version first. */
    public RFunction method(String n) {
        if (state != null) {
            RClass s = cls.state(state);
            if (s != null && s.methods.containsKey(n)) return s.methods.get(n);
        }
        return cls.method(n);
    }

    public RFunction event(String n) {
        if (state != null) {
            RClass s = cls.state(state);
            if (s != null && s.events.containsKey(n)) return s.events.get(n);
        }
        return cls.event(n);
    }

    public RObject(RClass cls) {
        this.cls = cls;
    }

    public boolean hasField(String n) {
        return fields.containsKey(n);
    }
}
