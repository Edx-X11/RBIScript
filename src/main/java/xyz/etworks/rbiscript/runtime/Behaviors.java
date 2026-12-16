package xyz.etworks.rbiscript.runtime;

import java.util.List;
import java.util.Map;

/**
 * Ideas taken from VRChat's Udon and made general: events sent by name, @synced fields published in batches with
 * sync(), and ownership, which says which task is in charge of changing an object.
 */
final class Behaviors {

    private Behaviors() {
    }

    /**
     * Sends {@code event} to an object: its {@code on event(...)} handler, or else a method of that name marked
     * {@code @networked} or {@code @event} (Udon's SendCustomEvent). An event nobody handles does nothing.
     */
    static Object emit(Interpreter in, RObject o, Object event, List<Object> args, Map<String, Object> named, RCallable block) {
        String name = event instanceof Sym s ? s.name : Values.str(event);
        RFunction h = o.event(name);
        if (h == null) {
            RFunction m = o.method(name);
            if (m != null && (m.hasDecorator("networked") || m.hasDecorator("event"))) h = m;
        }
        if (h == null) h = o.event("event:" + name);
        if (h == null) return null;
        return in.callFunction(h.bind(o), new CallArgs(in, args, named, block));
    }

    /** Publishes the @synced fields that changed since the last sync to the object's observers; gives the changes back. */
    static Object sync(Interpreter in, Object target) {
        if (!(target instanceof RObject o)) throw RbisException.type("sync() needs an object with @synced fields.");
        RTable changes = new RTable();
        for (var e : o.dirty.entrySet()) changes.map.put(e.getKey(), e.getValue());
        o.dirty.clear();
        o.syncs++;
        if (!changes.map.isEmpty()) {
            for (RCallable obs : o.observers) obs.call(in, CallArgs.of(in, changes, o));
        }
        return changes;
    }

    /** Calls {@code fn(changes, obj)} after every sync() of {@code target} that changed something; returns a stop function. */
    static Object observe(Object target, RCallable fn) {
        if (!(target instanceof RObject o)) throw RbisException.type("observe() watches an object with @synced fields.");
        o.observers.add(fn);
        return new NativeFn("stop", a -> o.observers.remove(fn));
    }
}
