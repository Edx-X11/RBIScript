package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.TypeRef;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An enum type. Variants without data are single values; variants with data are made by calling them. */
public final class REnum {
    public final String name;
    public final Map<String, Variant> variants = new LinkedHashMap<>();
    public final Map<String, RFunction> methods = new LinkedHashMap<>();
    public final Map<String, RFunction> statics = new LinkedHashMap<>();

    public REnum(String name) {
        this.name = name;
    }

    /** One variant. {@code unit} is its single value when it carries no data. */
    public final class Variant implements RCallable {
        public final String name;
        public final List<String> fieldNames;
        public final List<TypeRef> types;
        public final int ordinal;
        public Value unit;

        public Variant(String name, List<String> fieldNames, List<TypeRef> types, int ordinal) {
            this.name = name;
            this.fieldNames = fieldNames;
            this.types = types;
            this.ordinal = ordinal;
        }

        public REnum owner() {
            return REnum.this;
        }

        @Override
        public Object call(Interpreter in, CallArgs args) {
            return in.makeVariant(this, args);
        }

        @Override
        public String name() {
            return REnum.this.name + "." + name;
        }

        @Override
        public String toString() {
            return "<variant " + name() + ">";
        }
    }

    /** A value of this enum. */
    public record Value(Variant variant, List<Object> values) {
        public REnum type() {
            return variant.owner();
        }

        public Object field(String n) {
            int i = variant.fieldNames.indexOf(n);
            return i < 0 ? null : values.get(i);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Value v && v.variant == variant && Values.deepEquals(values, v.values);
        }

        @Override
        public int hashCode() {
            return variant.name.hashCode();
        }

        @Override
        public String toString() {
            return Values.repr(this);
        }
    }

    @Override
    public String toString() {
        return "<enum " + name + ">";
    }
}
