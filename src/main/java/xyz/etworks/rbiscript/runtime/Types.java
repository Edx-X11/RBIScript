package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Node.*;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Gradual typing: types are optional, and where they are written they are checked when a value arrives (a variable is
 * set, a function is called or returns). Also declares classes, interfaces, impls and enums.
 */
public final class Types {

    private Types() {
    }

    // ============================================================================================== declarations

    static void declareClass(Interpreter in, ClassDecl d, Env env) {
        RClass cls = new RClass(d.name(), d.kind(), env, in.source(), d.decorators());
        env.vars.put(d.name(), new Binding(cls, false, null, "type"));
        for (TypeRef s : d.supers()) {
            String name = s instanceof TypeRef.Named n ? n.name() : s.toString();
            Object sup = in.lookup(name, env, d.pos());
            if (sup instanceof RClass pc) {
                if (cls.parent != null) throw RbisException.type(d.name() + " can only extend one class (it already extends " + cls.parent.name + ").");
                cls.parent = pc;
            } else if (sup instanceof RInterface iface) {
                cls.interfaces.add(iface);
            } else {
                throw RbisException.type(d.name() + " can't extend " + name + ": that's a " + Values.typeName(sup) + ", not a class or interface.");
            }
        }
        for (VarDecl f : d.fields()) cls.fields.put(f.name(), f);
        for (FnDecl m : d.methods()) {
            RFunction fn = new RFunction(m.name(), m.params(), m.ret(), m.body(), env, in.source(), m.decorators(), null,
                    null, cls, m.isStatic(), m.vis());
            if (m.isStatic()) cls.statics.put(m.name(), fn);
            else cls.methods.put(m.name(), fn);
            if (fn.hasDecorator("test")) in.tests.add(fn);
        }
        for (FnDecl e : d.events()) {
            cls.events.put(e.name(), new RFunction("on " + e.name(), e.params(), null, e.body(), env, in.source(),
                    e.decorators(), null, null, cls, false, null));
        }
        if (d.init() != null) {
            FnDecl i = d.init();
            cls.init = new RFunction(d.name() + ".init", i.params(), null, i.body(), env, in.source(), i.decorators(),
                    null, null, cls, false, null);
        }
        cls.body = d.body();
        for (ClassDecl st : d.states()) {
            RClass sc = new RClass(st.name(), "state", env, in.source(), List.of());
            for (FnDecl m : st.methods()) {
                sc.methods.put(m.name(), new RFunction(m.name(), m.params(), m.ret(), m.body(), env, in.source(), m.decorators(),
                        null, null, cls, false, m.vis()));
            }
            for (FnDecl e : st.events()) {
                sc.events.put(e.name(), new RFunction("on " + e.name(), e.params(), null, e.body(), env, in.source(),
                        e.decorators(), null, null, cls, false, null));
            }
            cls.states.put(st.name(), sc);
        }
        if (d.kind().equals("view") && d.body() == null) {
            throw RbisException.type("view " + d.name() + " needs a body { ... } that lays it out.");
        }
        checkInterfaces(cls);
    }

    static void checkInterfaces(RClass cls) {
        for (RClass c = cls; c != null; c = c.parent) {
            for (RInterface iface : c.interfaces) {
                for (String m : iface.methods.keySet()) {
                    if (cls.method(m) == null) {
                        throw RbisException.type(cls.name + " says it implements " + iface.name + " but has no " + m + "().")
                                .error.hint("Add fn " + m + "(...) to " + cls.name + ".").raise();
                    }
                }
                for (String f : iface.fields.keySet()) {
                    if (cls.field(f) == null && cls.method(f) == null) {
                        throw RbisException.type(cls.name + " says it implements " + iface.name + " but has no field '" + f + "'.");
                    }
                }
            }
        }
    }

    static void declareInterface(Interpreter in, InterfaceDecl d, Env env) {
        RInterface iface = new RInterface(d.name(), env);
        for (VarDecl f : d.fields()) iface.fields.put(f.name(), f.type());
        for (FnDecl m : d.methods()) iface.methods.put(m.name(), m.params().size());
        env.vars.put(d.name(), new Binding(iface, false, null, "type"));
    }

    static void declareImpl(Interpreter in, ImplDecl d, Env env) {
        Object target = in.lookup(d.name(), env, d.pos());
        for (FnDecl m : d.methods()) {
            boolean instance = m.hasSelf() && !m.isStatic();
            if (target instanceof RClass cls) {
                RFunction fn = new RFunction(m.name(), m.params(), m.ret(), m.body(), env, in.source(), m.decorators(),
                        null, null, cls, !instance, m.vis());
                if (instance) cls.methods.put(m.name(), fn);
                else cls.statics.put(m.name(), fn);
            } else if (target instanceof REnum en) {
                RFunction fn = new RFunction(m.name(), m.params(), m.ret(), m.body(), env, in.source(), m.decorators(),
                        null, null, null, !instance, m.vis());
                if (instance) en.methods.put(m.name(), fn);
                else en.statics.put(m.name(), fn);
            } else {
                throw RbisException.type("impl " + d.name() + ": " + d.name() + " is a " + Values.typeName(target) + ", not a struct, class or enum.");
            }
        }
        if (target instanceof RClass cls) {
            for (TypeRef s : d.supers()) {
                if (in.lookup(s.toString(), env, d.pos()) instanceof RInterface iface) cls.interfaces.add(iface);
            }
            checkInterfaces(cls);
        }
    }

    static void declareEnum(Interpreter in, EnumDecl d, Env env) {
        REnum en = new REnum(d.name());
        int ord = 0;
        for (EnumVariant v : d.variants()) {
            REnum.Variant var = en.new Variant(v.name(), v.fieldNames(), v.types(), ord++);
            if (v.fieldNames().isEmpty()) var.unit = new REnum.Value(var, List.of());
            en.variants.put(v.name(), var);
        }
        for (FnDecl m : d.methods()) {
            RFunction fn = new RFunction(m.name(), m.params(), m.ret(), m.body(), env, in.source(), m.decorators(),
                    null, null, null, m.isStatic() || !m.hasSelf(), m.vis());
            if (m.hasSelf() && !m.isStatic()) en.methods.put(m.name(), fn);
            else en.statics.put(m.name(), fn);
        }
        env.vars.put(d.name(), new Binding(en, false, null, "type"));
        // variants can also be used by their bare names, unless that name is taken
        for (REnum.Variant v : en.variants.values()) {
            if (!env.vars.containsKey(v.name)) {
                env.vars.put(v.name, new Binding(v.fieldNames.isEmpty() ? v.unit : v, false, null, "variant"));
            }
        }
    }

    // ============================================================================================== checking

    public static boolean isVoid(TypeRef t) {
        return t instanceof TypeRef.Named n && n.args().isEmpty()
                && (n.name().equals("void") || n.name().equals("Void") || n.name().equals("Unit"));
    }

    public static boolean isNullable(TypeRef t) {
        if (t instanceof TypeRef.Nullable) return true;
        if (t instanceof TypeRef.Union u) for (TypeRef o : u.options()) if (isNullable(o)) return true;
        if (t instanceof TypeRef.Named n) return switch (n.name()) {
            case "any", "Any", "null" -> true;
            default -> false;
        };
        return t instanceof TypeRef.Literal l && l.value() == null;
    }

    public static TypeRef okPart(TypeRef t) {
        return t instanceof TypeRef.Result r ? r.ok() : t;
    }

    /** The starting value of a field declared without one: numbers start at 0, Bool at false, the rest at null. */
    public static Object zero(TypeRef t) {
        if (t instanceof TypeRef.Named n && n.unit() == null && n.args().isEmpty()) {
            return switch (base(n.name())) {
                case "int" -> 0L;
                case "float" -> 0.0;
                case "bool" -> Boolean.FALSE;
                default -> null;
            };
        }
        if (t instanceof TypeRef.Named n && n.unit() != null) {
            return new Quantity(0, n.unit(), base(n.name()).equals("int"));
        }
        return null;
    }

    /** Built-in type names, folded: Int, int, i32, u8... all become "int". */
    static String base(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "int", "i8", "i16", "i32", "i64", "u8", "u16", "u32", "u64", "long", "usize", "isize" -> "int";
            case "float", "double", "f32", "f64", "number" -> name.equalsIgnoreCase("number") ? "number" : "float";
            case "dec", "decimal", "money" -> "dec";
            case "string", "str", "text" -> "string";
            case "bool", "boolean" -> "bool";
            case "list", "array", "vec" -> "list";
            case "map", "table", "dict", "object" -> "map";
            case "any", "dynamic" -> "any";
            case "void", "unit", "null", "nil" -> "void";
            case "symbol", "sym", "word" -> "symbol";
            case "block" -> "block";
            case "cap", "capability" -> "cap";
            case "path" -> "path";
            case "fn", "func", "function", "callable", "code" -> "fn";
            case "tuple" -> "tuple";
            case "range" -> "range";
            case "task" -> "task";
            case "chan", "channel" -> "chan";
            case "coroutine" -> "coroutine";
            case "result" -> "result";
            default -> name;
        };
    }

    /** Small, safe conversions before checking: an Int where a Float is wanted, a number where a unit is wanted. */
    public static Object coerce(Interpreter in, Object v, TypeRef t, Env env) {
        if (v == null) return null;
        if (t instanceof TypeRef.Nullable n) return coerce(in, v, n.inner(), env);
        if (t instanceof TypeRef.Named n) {
            String b = base(n.name());
            if (n.unit() != null) {
                if (v instanceof Long || v instanceof Double) return new Quantity(Values.toDouble(v), n.unit(), b.equals("int") && v instanceof Long);
                if (v instanceof Quantity q && q.isTime() && Quantity.TIME.containsKey(n.unit())) return q.to(n.unit());
                return v;
            }
            if (b.equals("float") && v instanceof Long l) return l.doubleValue();
            if (b.equals("dec") && (v instanceof Long || v instanceof Double)) return Ops.dec(v);
            if (b.equals("path") && v instanceof String s) return RPath.of(s);
            if (env != null && !Character.isLowerCase(n.name().charAt(0))) {
                Binding bind = env.find(n.name());
                if (bind != null && bind.value instanceof RTypeAlias a) return coerce(in, v, a.type(), a.env());
            }
        }
        return v;
    }

    static boolean inRange(Object v, TypeRef.Ranged r) {
        Object n = v instanceof Quantity q ? q.number() : v;
        if (!(n instanceof Long || n instanceof Double || n instanceof java.math.BigDecimal)) return false;
        int lo = Values.compare(n, r.from());
        int hi = Values.compare(n, r.to());
        return lo >= 0 && (r.inclusive() ? hi <= 0 : hi < 0);
    }

    /** The range constraint behind a type (directly or through a type alias), if there is one. */
    static TypeRef.Ranged ranged(TypeRef t, Env env) {
        if (t instanceof TypeRef.Ranged r) return r;
        if (t instanceof TypeRef.Nullable n) return ranged(n.inner(), env);
        if (t instanceof TypeRef.Named n && env != null) {
            Object a = resolve(n.name(), env);
            if (a instanceof RTypeAlias alias) return ranged(alias.type(), alias.env());
        }
        return null;
    }

    public static void check(Interpreter in, Object v, TypeRef t, Env env, String what) {
        TypeRef.Ranged r = ranged(t, env);
        if (r != null && v != null && matches(in, v, r.base(), env) && !inRange(v, r)) {
            throw RbisException.of("RangeError", what + " must be in " + r.from() + (r.inclusive() ? ".." : "..<") + r.to()
                    + (t instanceof TypeRef.Named n ? " (" + n.name() + ")" : "") + ", but got " + Values.str(v) + ".");
        }
        if (!matches(in, v, t, env)) {
            RError e = RError.of("TypeError", what + " should be " + t + ", but got " + Values.typeName(v)
                    + " (" + clip(Values.repr(v)) + ").");
            if (v == null) e.hint("Use " + t + "? if it may be empty (null).");
            else if (v instanceof Quantity q && t instanceof TypeRef.Named n && n.unit() != null) {
                e.hint("Expected <" + n.unit() + ">, found <" + q.unit() + ">.");
            }
            throw e.raise();
        }
    }

    private static String clip(String s) {
        return s.length() > 60 ? s.substring(0, 57) + "..." : s;
    }

    public static boolean matches(Interpreter in, Object v, TypeRef t, Env env) {
        switch (t) {
            case TypeRef.Nullable n -> {
                return v == null || matches(in, v, n.inner(), env);
            }
            case TypeRef.Union u -> {
                for (TypeRef o : u.options()) if (matches(in, v, o, env)) return true;
                return false;
            }
            case TypeRef.Literal l -> {
                return Values.equal(v, l.value());
            }
            case TypeRef.Result r -> {
                return v instanceof RError || matches(in, v, r.ok(), env);
            }
            case TypeRef.Fn f -> {
                return v instanceof RCallable;
            }
            case TypeRef.Pointer p -> {
                return v instanceof RPointer;
            }
            case TypeRef.Ranged r -> {
                return matches(in, v, r.base(), env) && inRange(v, r);
            }
            case TypeRef.TupleT tt -> {
                if (!(v instanceof Tuple tup) || tup.items().size() != tt.items().size()) return false;
                for (int i = 0; i < tt.items().size(); i++) if (!matches(in, tup.items().get(i), tt.items().get(i), env)) return false;
                return true;
            }
            case TypeRef.Named n -> {
                return matchesNamed(in, v, n, env);
            }
        }
    }

    private static boolean matchesNamed(Interpreter in, Object v, TypeRef.Named n, Env env) {
        String b = base(n.name());
        if (n.unit() != null) {
            if (!(v instanceof Quantity q)) return false;
            if (q.unit().equals(n.unit())) return !b.equals("int") || q.value() == Math.rint(q.value());
            return q.isTime() && Quantity.TIME.containsKey(n.unit());
        }
        switch (b) {
            case "any" -> {
                return true;
            }
            case "void" -> {
                return v == null;
            }
            case "int" -> {
                if (!(v instanceof Long l)) return false;
                return fits(l, n.name().toLowerCase(Locale.ROOT));
            }
            case "float" -> {
                return v instanceof Double || v instanceof Long;
            }
            case "number" -> {
                return v instanceof Double || v instanceof Long || v instanceof Quantity || v instanceof java.math.BigDecimal;
            }
            case "dec" -> {
                return v instanceof java.math.BigDecimal;
            }
            case "string" -> {
                return v instanceof String;
            }
            case "bool" -> {
                return v instanceof Boolean;
            }
            case "symbol" -> {
                return v instanceof Sym;
            }
            case "block" -> {
                return v instanceof RBlock;
            }
            case "cap" -> { // cap<Read, "/var/health">, cap<Write>, cap<Run, "git">, cap<Net, "api.github.com">
                if (!(v instanceof Cap c)) return false;
                if (n.args().isEmpty()) return true;
                String kind = n.args().get(0) instanceof TypeRef.Named k ? k.name() : String.valueOf(n.args().get(0));
                Object what = n.args().size() > 1 && n.args().get(1) instanceof TypeRef.Literal l ? l.value() : null;
                return c.covers(kind, what);
            }
            case "path" -> {
                return v instanceof RPath;
            }
            case "fn" -> {
                return v instanceof RCallable;
            }
            case "tuple" -> {
                return v instanceof Tuple;
            }
            case "range" -> {
                return v instanceof RRange;
            }
            case "task" -> {
                return v instanceof RTask;
            }
            case "chan" -> {
                return v instanceof RChannel;
            }
            case "coroutine" -> {
                return v instanceof RCoroutine;
            }
            case "list" -> {
                if (!(v instanceof List<?> l)) return false;
                if (n.args().isEmpty()) return true;
                for (Object o : l) if (!matches(in, o, n.args().get(0), env)) return false;
                return true;
            }
            case "map" -> {
                if (!(v instanceof RTable t)) return false;
                if (n.args().size() == 2) {
                    for (var e : t.map.entrySet()) {
                        if (!matches(in, e.getKey(), n.args().get(0), env) || !matches(in, e.getValue(), n.args().get(1), env)) return false;
                    }
                }
                return true;
            }
            default -> {
            }
        }
        if (n.name().equals("Error") || RError.PARENTS.containsKey(n.name())) return v instanceof RError e && e.isA(n.name());
        if (n.name().equals("Type")) return v instanceof RClass || v instanceof REnum || v instanceof RInterface;
        Object type = resolve(n.name(), env);
        if (type == null) return true; // unknown (e.g. GameObject from Unity, or a generic T): gradual typing lets it pass
        return isInstance(in, v, type);
    }

    private static boolean fits(long l, String name) {
        return switch (name) {
            case "u8" -> l >= 0 && l <= 0xFF;
            case "u16" -> l >= 0 && l <= 0xFFFF;
            case "u32" -> l >= 0 && l <= 0xFFFFFFFFL;
            case "u64", "usize" -> l >= 0;
            case "i8" -> l >= Byte.MIN_VALUE && l <= Byte.MAX_VALUE;
            case "i16" -> l >= Short.MIN_VALUE && l <= Short.MAX_VALUE;
            case "i32" -> l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE;
            default -> true;
        };
    }

    static Object resolve(String name, Env env) {
        if (env == null) return null;
        Object cur;
        String[] parts = name.split("\\.");
        Binding b = env.find(parts[0]);
        if (b == null) return null;
        cur = b.value;
        for (int i = 1; i < parts.length; i++) {
            if (cur instanceof RModule m) cur = m.members.get(parts[i]);
            else if (cur instanceof REnum en) cur = en.variants.get(parts[i]);
            else return null;
        }
        return cur;
    }

    static boolean isInstance(Interpreter in, Object v, Object type) {
        return switch (type) {
            case RClass c -> v instanceof RObject o && o.cls.isA(c.name);
            case REnum en -> v instanceof REnum.Value ev && ev.type() == en;
            case REnum.Variant var -> v instanceof REnum.Value ev && ev.variant() == var;
            case RInterface iface -> hasShape(in, v, iface);
            case RTypeAlias a -> matches(in, v, a.type(), a.env());
            default -> true;
        };
    }

    /** Structural match: the value has every field and method the interface lists. */
    static boolean hasShape(Interpreter in, Object v, RInterface iface) {
        for (Map.Entry<String, TypeRef> f : iface.fields.entrySet()) {
            Object field;
            if (v instanceof RObject o) {
                if (!o.fields.containsKey(f.getKey())) return false;
                field = o.fields.get(f.getKey());
            } else if (v instanceof RTable t) {
                if (!t.has(f.getKey())) return false;
                field = t.get(f.getKey());
            } else {
                return false;
            }
            if (f.getValue() != null && !matches(in, field, f.getValue(), iface.env)) return false;
        }
        for (String m : iface.methods.keySet()) {
            if (v instanceof RObject o) {
                if (o.cls.method(m) == null) return false;
            } else if (v instanceof RTable t) {
                if (!(t.get(m) instanceof RCallable)) return false;
            } else {
                return false;
            }
        }
        return true;
    }

    static boolean errorMatches(Interpreter in, RError e, TypeRef t, Env env) {
        if (t instanceof TypeRef.Union u) {
            for (TypeRef o : u.options()) if (errorMatches(in, e, o, env)) return true;
            return false;
        }
        if (t instanceof TypeRef.Named n) {
            if (e.isA(n.name())) return true;
            if (e.payload != null) {
                Object type = resolve(n.name(), env);
                return type != null && isInstance(in, e.payload, type);
            }
            return false;
        }
        return false;
    }

    // ============================================================================================== casts

    public static Object cast(Interpreter in, Object v, TypeRef t, Env env, boolean unsafe) {
        if (t instanceof TypeRef.Pointer p) {
            if (v instanceof RPointer q) return new RPointer(q.address(), p.inner().toString(), p.mutable()); // p as *mut u32
            if (!(v instanceof Long addr)) throw RbisException.type("Only a whole-number address can become a pointer.");
            return new RPointer(addr, p.inner().toString(), p.mutable());
        }
        if (t instanceof TypeRef.Nullable n) return v == null ? null : cast(in, v, n.inner(), env, unsafe);
        if (!(t instanceof TypeRef.Named n)) {
            if (matches(in, v, t, env)) return v;
            throw RbisException.type("Can't treat " + Values.typeName(v) + " as " + t + ".");
        }
        String name = n.name().toLowerCase(Locale.ROOT);
        if (n.unit() != null) return coerce(in, v instanceof Quantity q ? q.number() : v, n, env);
        switch (base(n.name())) {
            case "int" -> {
                long l = toLong(v);
                return switch (name) {
                    case "u8" -> l & 0xFF;
                    case "u16" -> l & 0xFFFF;
                    case "u32" -> l & 0xFFFFFFFFL;
                    case "i8" -> (long) (byte) l;
                    case "i16" -> (long) (short) l;
                    case "i32" -> (long) (int) l;
                    default -> l;
                };
            }
            case "float" -> {
                if (v instanceof String s) {
                    try {
                        return Double.parseDouble(s.strip());
                    } catch (NumberFormatException e) {
                        throw RbisException.value("\"" + s + "\" isn't a number.");
                    }
                }
                return Values.toDouble(v instanceof Quantity q ? q.value() : v);
            }
            case "string" -> {
                return Values.str(v);
            }
            case "dec" -> {
                return v instanceof String str ? new java.math.BigDecimal(str.strip()) : Ops.dec(v);
            }
            case "bool" -> {
                return Values.truthy(v);
            }
            case "symbol" -> {
                return Sym.of(Values.str(v));
            }
            case "path" -> {
                return v instanceof RPath ? v : RPath.of(Values.str(v));
            }
            case "list" -> {
                return Methods.toList(in, v, "as list");
            }
            case "any" -> {
                return v;
            }
            default -> {
            }
        }
        if (matches(in, v, t, env)) return v;
        throw RbisException.type("Can't treat " + Values.typeName(v) + " as " + t + ".");
    }

    static long toLong(Object v) {
        if (v instanceof Long l) return l;
        if (v instanceof Double d) return d.longValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v instanceof Quantity q) return (long) q.value();
        if (v instanceof String s) {
            String x = s.strip().replace("_", "");
            try {
                if (x.startsWith("0x") || x.startsWith("0X")) return Long.parseLong(x.substring(2), 16);
                if (x.startsWith("0b")) return Long.parseLong(x.substring(2), 2);
                return Long.parseLong(x);
            } catch (NumberFormatException e) {
                throw RbisException.value("\"" + s + "\" isn't a whole number.");
            }
        }
        if (v instanceof Sym || v instanceof REnum.Value) {
            if (v instanceof REnum.Value ev) return ev.variant().ordinal;
        }
        throw RbisException.type("Can't turn " + Values.typeName(v) + " into an Int.");
    }

    static String describe(Node.Param p) {
        return p.name() + (p.type() == null ? "" : ": " + p.type());
    }
}
