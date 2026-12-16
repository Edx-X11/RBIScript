package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.TypeRef;

/** A name in a scope: its value, whether it can change, its declared type and its on_change hook. */
public final class Binding {
    public volatile Object value;
    public final boolean mutable;
    public final TypeRef type;
    public final String kind;
    public String hookParam;
    public Node.Block hook;
    public Env hookEnv;
    /** @sysfs("/sys/..."): the file this variable reads and writes. */
    public java.nio.file.Path sysfs;
    /** @persist: saved whenever it changes. */
    public State persist;
    /** What it held before its latest change, for pre(x); hasPrevious is false until it has changed once. */
    public volatile Object previous;
    public volatile boolean hasPrevious;

    public Binding(Object value, boolean mutable, TypeRef type, String kind) {
        this.value = value;
        this.mutable = mutable;
        this.type = type;
        this.kind = kind;
    }
}
