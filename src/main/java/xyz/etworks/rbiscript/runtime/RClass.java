package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Source;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A class, struct, behavior or view. Calling it (or {@code new}) makes an object. */
public final class RClass implements RCallable {
    public final String name;
    public final String kind;
    public RClass parent;
    public final List<RInterface> interfaces = new ArrayList<>();
    public final Map<String, Node.VarDecl> fields = new LinkedHashMap<>();
    public final Map<String, RFunction> methods = new LinkedHashMap<>();
    public final Map<String, RFunction> statics = new LinkedHashMap<>();
    public final Map<String, RFunction> events = new LinkedHashMap<>();
    public RFunction init;
    /** For scripts: the one running instance. */
    public RObject instance;
    /** WitcherScript-style states: while one is active its methods and events win. */
    public final Map<String, RClass> states = new LinkedHashMap<>();
    public Node.Block body;
    public final Env env;
    public final Source source;
    public final List<Node.Decorator> decorators;

    public RClass(String name, String kind, Env env, Source source, List<Node.Decorator> decorators) {
        this.name = name;
        this.kind = kind;
        this.env = env;
        this.source = source;
        this.decorators = decorators;
    }

    public RFunction method(String n) {
        for (RClass c = this; c != null; c = c.parent) {
            RFunction f = c.methods.get(n);
            if (f != null) return f;
        }
        return null;
    }

    public RClass state(String n) {
        for (RClass c = this; c != null; c = c.parent) {
            RClass s = c.states.get(n);
            if (s != null) return s;
        }
        return null;
    }

    public RFunction staticMethod(String n) {
        for (RClass c = this; c != null; c = c.parent) {
            RFunction f = c.statics.get(n);
            if (f != null) return f;
        }
        return null;
    }

    public RFunction event(String n) {
        for (RClass c = this; c != null; c = c.parent) {
            RFunction f = c.events.get(n);
            if (f != null) return f;
        }
        return null;
    }

    public Node.VarDecl field(String n) {
        for (RClass c = this; c != null; c = c.parent) {
            Node.VarDecl f = c.fields.get(n);
            if (f != null) return f;
        }
        return null;
    }

    /** Every field, parents' first. */
    public List<Node.VarDecl> allFields() {
        List<Node.VarDecl> out = new ArrayList<>();
        if (parent != null) out.addAll(parent.allFields());
        out.addAll(fields.values());
        return out;
    }

    public boolean isA(String n) {
        for (RClass c = this; c != null; c = c.parent) {
            if (c.name.equals(n)) return true;
            for (RInterface i : c.interfaces) if (i.name.equals(n)) return true;
        }
        return false;
    }

    @Override
    public Object call(Interpreter in, CallArgs args) {
        return in.instantiate(this, args);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String toString() {
        return "<" + kind + " " + name + ">";
    }
}
