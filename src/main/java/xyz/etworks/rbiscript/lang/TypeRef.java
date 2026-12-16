package xyz.etworks.rbiscript.lang;

import java.util.List;
import java.util.stream.Collectors;

/** A written type, such as {@code Int}, {@code list<String>}, {@code Int<bpm>}, {@code String?}, {@code A | B} or {@code Config!Error}. */
public sealed interface TypeRef {

    /** {@code Name<args>}; an argument that is a bare lowercase word may be a unit ({@code Int<bpm>}). */
    record Named(String name, List<TypeRef> args, String unit) implements TypeRef {
        @Override
        public String toString() {
            if (unit != null) return name + "<" + unit + ">";
            return args.isEmpty() ? name : name + "<" + args.stream().map(Object::toString).collect(Collectors.joining(", ")) + ">";
        }
    }

    record Nullable(TypeRef inner) implements TypeRef {
        @Override
        public String toString() {
            return inner + "?";
        }
    }

    record Union(List<TypeRef> options) implements TypeRef {
        @Override
        public String toString() {
            return options.stream().map(Object::toString).collect(Collectors.joining(" | "));
        }
    }

    /** A literal type: {@code "dark"}, {@code 404} or {@code :pending}. */
    record Literal(Object value, String source) implements TypeRef {
        @Override
        public String toString() {
            return source;
        }
    }

    /** {@code Ok!Err}: the value type and the error a function may raise. */
    record Result(TypeRef ok, TypeRef err) implements TypeRef {
        @Override
        public String toString() {
            return ok + "!" + err;
        }
    }

    record Fn(List<TypeRef> params, TypeRef ret) implements TypeRef {
        @Override
        public String toString() {
            return "(" + params.stream().map(Object::toString).collect(Collectors.joining(", ")) + ") -> " + ret;
        }
    }

    /** Ada-style constrained type: {@code Int in 25..240}. */
    record Ranged(TypeRef base, Object from, Object to, boolean inclusive) implements TypeRef {
        @Override
        public String toString() {
            return base + " in " + from + (inclusive ? ".." : "..<") + to;
        }
    }

    record Pointer(boolean mutable, TypeRef inner) implements TypeRef {
        @Override
        public String toString() {
            return "*" + (mutable ? "mut " : "") + inner;
        }
    }

    record TupleT(List<TypeRef> items) implements TypeRef {
        @Override
        public String toString() {
            return "(" + items.stream().map(Object::toString).collect(Collectors.joining(", ")) + ")";
        }
    }
}
