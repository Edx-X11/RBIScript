package xyz.etworks.rbiscript.runtime;

import java.util.LinkedHashMap;
import java.util.Map;

/** An instance of a class, struct, behavior or view. */
public final class RObject {
    public final RClass cls;
    public final Map<String, Object> fields = new LinkedHashMap<>();
    /**
     * Udon-inspired ownership: the task (thread) in charge of changing this object. Whoever makes it owns it;
     * take_ownership(obj) moves it to the calling task, release_ownership(obj) leaves it unowned.
     */
    public volatile Thread owner = Thread.currentThread();
    /** How many times sync() has published changes. */
    public int syncs;
    /** @synced fields changed since the last sync(), in the order they changed (values may be null). */
    public final Map<String, Object> dirty = new LinkedHashMap<>();
    /** Functions told about each sync(): observe(obj) { |changes| ... }. */
    public final java.util.List<RCallable> observers = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** True while init runs, so read-only properties can be set. */
    public boolean initialising;
    /** Papyrus-style register_timer: the pending one, if any. */
    public RTimer timer;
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
