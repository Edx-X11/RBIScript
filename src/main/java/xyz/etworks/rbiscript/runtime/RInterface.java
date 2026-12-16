package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.TypeRef;

import java.util.LinkedHashMap;
import java.util.Map;

/** An interface: the fields and methods a value must have. Matching is by shape, TypeScript-style. */
public final class RInterface {
    public final String name;
    public final Map<String, TypeRef> fields = new LinkedHashMap<>();
    public final Map<String, Integer> methods = new LinkedHashMap<>();
    public final Env env;

    public RInterface(String name, Env env) {
        this.name = name;
        this.env = env;
    }

    @Override
    public String toString() {
        return "<interface " + name + ">";
    }
}
