package xyz.etworks.rbiscript.runtime;

/** A function written in Java. */
@FunctionalInterface
public interface Native {
    Object call(CallArgs a);
}
