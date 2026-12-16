package xyz.etworks.rbiscript.runtime;

/** A built-in function. */
public record NativeFn(String name, Native fn) implements RCallable {
    @Override
    public Object call(Interpreter in, CallArgs args) {
        return fn.call(args);
    }

    @Override
    public String toString() {
        return "<built-in " + name + ">";
    }
}
