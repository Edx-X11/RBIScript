package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.util.List;

/** A function written in RBIScript: a fn, a method, a lambda or a block. */
public final class RFunction implements RCallable {
    public final String name;
    public final List<Node.Param> params;
    public final TypeRef ret;
    public final Node body;
    public final Env closure;
    public final Source source;
    public final List<Node.Decorator> decorators;
    /** For methods: the object this copy is bound to. */
    public final RObject self;
    /** For table functions: the table passed as self. */
    public final Object tableSelf;
    public final RClass owner;
    public final boolean isStatic;
    public final String vis;
    /** For @wrap: the function this one wraps, callable as wrapped(...) inside it. */
    public Object wrapped;

    public RFunction(String name, List<Node.Param> params, TypeRef ret, Node body, Env closure, Source source,
                     List<Node.Decorator> decorators, RObject self, Object tableSelf, RClass owner, boolean isStatic,
                     String vis) {
        this.name = name;
        this.params = params;
        this.ret = ret;
        this.body = body;
        this.closure = closure;
        this.source = source;
        this.decorators = decorators;
        this.self = self;
        this.tableSelf = tableSelf;
        this.owner = owner;
        this.isStatic = isStatic;
        this.vis = vis;
        this.caps = Caps.current(); // made inside with caps(...): it keeps those limits wherever it's called from
    }

    /** Written inside unsafe { } (a lambda there): its body is unsafe too. */
    public boolean unsafeBody;

    /** The capability limits in force where it was made (null: none). */
    public List<Caps.Set> caps;

    public RFunction bind(RObject obj) {
        RFunction f = new RFunction(name, params, ret, body, closure, source, decorators, obj, null, owner, isStatic, vis);
        f.wrapped = wrapped;
        f.caps = caps;
        return f;
    }

    public RFunction bindTable(Object table) {
        RFunction f = new RFunction(name, params, ret, body, closure, source, decorators, null, table, owner, isStatic, vis);
        f.caps = caps;
        f.wrapped = wrapped;
        return f;
    }

    public boolean hasDecorator(String n) {
        if (decorators == null) return false;
        for (Node.Decorator d : decorators) if (d.name().equals(n)) return true;
        return false;
    }

    @Override
    public Object call(Interpreter in, CallArgs args) {
        return in.callFunction(this, args);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String toString() {
        return "<fn " + name + ">";
    }
}
