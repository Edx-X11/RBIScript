package xyz.etworks.rbiscript.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An error value: what kind it is, what went wrong, and extra fields (a ShellError has {@code code}, {@code out} and
 * {@code err}). Errors are thrown as {@link RbisException}; {@code catch (IOError e)} matches the kind or a parent.
 */
public final class RError {

    /** Each built-in error kind and the kind it belongs to. */
    public static final Map<String, String> PARENTS = Map.ofEntries(
            Map.entry("IOError", "Error"), Map.entry("FileNotFound", "IOError"), Map.entry("ShellError", "Error"),
            Map.entry("TypeError", "Error"), Map.entry("NameError", "Error"), Map.entry("ValueError", "Error"),
            Map.entry("IndexError", "Error"), Map.entry("KeyError", "Error"), Map.entry("HttpError", "IOError"),
            Map.entry("JsonError", "ValueError"), Map.entry("TimeoutError", "Error"),
            Map.entry("UnsupportedError", "Error"), Map.entry("AssertError", "Error"), Map.entry("ImportError", "Error"),
            Map.entry("CrateError", "IOError"), Map.entry("MathError", "Error"), Map.entry("ChannelError", "Error"),
            Map.entry("SyntaxError", "Error"), Map.entry("RangeError", "ValueError"), Map.entry("PackageError", "ShellError"),
            Map.entry("AIError", "Error"), Map.entry("StateError", "IOError"),
            Map.entry("DialectError", "Error"), Map.entry("CapabilityError", "Error"),
            Map.entry("EnvError", "Error"), Map.entry("MemoryError", "Error"), Map.entry("NativeError", "Error"),
            Map.entry("UnsafeError", "Error"), Map.entry("AsmError", "Error"));

    public final String kind;
    public final String message;
    public final Map<String, Object> fields = new LinkedHashMap<>();
    /** When a script throws a value that isn't an error (an object of its own class), it rides here. */
    public Object payload;
    public RError cause;
    public String hint;
    public final List<String> trace = new ArrayList<>();
    public String where;
    public int line;
    public String sourceName;

    public RError(String kind, String message) {
        this.kind = kind;
        this.message = message;
    }

    public static RError of(String kind, String message) {
        return new RError(kind, message);
    }

    public RError hint(String h) {
        this.hint = h;
        return this;
    }

    public RError with(String key, Object value) {
        fields.put(key, value);
        return this;
    }

    /** True when this error is {@code kind} or one of its children. */
    public boolean isA(String k) {
        if (k.equals("Error") || k.equals("Exception") || k.equals("any") || k.equals("Any")) return true;
        if (payload instanceof RObject o) return o.cls.isA(k);
        String cur = kind;
        while (cur != null) {
            if (cur.equals(k)) return true;
            cur = PARENTS.get(cur);
        }
        return false;
    }

    public RbisException raise() {
        return new RbisException(this);
    }

    @Override
    public String toString() {
        return kind + ": " + message;
    }
}
