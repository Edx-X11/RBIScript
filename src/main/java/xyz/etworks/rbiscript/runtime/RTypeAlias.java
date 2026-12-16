package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.TypeRef;

/** {@code type ID = Int | String}. */
public record RTypeAlias(String name, TypeRef type, Env env) {
    @Override
    public String toString() {
        return "<type " + name + " = " + type + ">";
    }
}
