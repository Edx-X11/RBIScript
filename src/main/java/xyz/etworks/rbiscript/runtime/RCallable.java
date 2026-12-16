package xyz.etworks.rbiscript.runtime;

/** Anything that can be called: script functions, lambdas, built-ins, classes and struct types. */
public interface RCallable {
    Object call(Interpreter in, CallArgs args);

    String name();
}
