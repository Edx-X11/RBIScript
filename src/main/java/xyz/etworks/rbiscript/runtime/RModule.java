package xyz.etworks.rbiscript.runtime;

import java.util.LinkedHashMap;
import java.util.Map;

/** A module: the standard library's sys, fs, rose... or another .rbis file brought in with import. */
public final class RModule {
    public final String name;
    public final Map<String, Object> members = new LinkedHashMap<>();
    public final String about;

    public RModule(String name, String about) {
        this.name = name;
        this.about = about;
    }

    public RModule fn(String n, Native f) {
        members.put(n, new NativeFn(name + "." + n, f));
        return this;
    }

    public RModule val(String n, Object v) {
        members.put(n, v);
        return this;
    }

    @Override
    public String toString() {
        return "<module " + name + ">";
    }
}
