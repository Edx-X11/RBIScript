package xyz.etworks.rbiscript.runtime;

/** An RBIScript error travelling up the Java stack. */
public final class RbisException extends RuntimeException {
    public final RError error;

    public RbisException(RError error) {
        super(error.message, null, false, false);
        this.error = error;
    }

    public static RbisException of(String kind, String message) {
        return new RbisException(RError.of(kind, message));
    }

    public static RbisException type(String message) {
        return of("TypeError", message);
    }

    public static RbisException value(String message) {
        return of("ValueError", message);
    }
}
