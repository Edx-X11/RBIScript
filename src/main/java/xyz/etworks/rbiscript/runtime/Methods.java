package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fields, methods, indexing and iteration for every kind of value. */
public final class Methods {

    private Methods() {
    }

    // ============================================================================================== members

    public static Object member(Interpreter in, Object obj, String name, Env env) {
        Object v = tryMember(in, obj, name, env);
        if (v != NONE) return v;
        if (obj == null) {
            throw RbisException.type("Can't read ." + name + " of null.").error
                    .hint("Use ?. to skip when it's null (x?." + name + "), or ?? to give a default.").raise();
        }
        throw Suggest.memberError(in, obj, name);
    }

    /** The member, or null when there isn't one (for optional lookups like close()). */
    public static Object tryMember(Interpreter in, Object obj, String name) {
        Object v = tryMember(in, obj, name, null);
        return v == NONE ? null : v;
    }

    static final Object NONE = new Object();

    static Object tryMember(Interpreter in, Object obj, String name, Env env) {
        switch (obj) {
            case null -> {
                return NONE;
            }
            case RObject o -> {
                return objectMember(in, o, name, env);
            }
            case RModule m -> {
                if (m.members.containsKey(name)) return m.members.get(name);
                return NONE;
            }
            case RTable t -> {
                if (t.has(name)) {
                    Object v = t.get(name);
                    if (v instanceof RFunction f && !f.params.isEmpty() && f.params.get(0).name().equals("self")) {
                        return selfBound(f, t);
                    }
                    return v;
                }
                return Builtin.of(in, obj, name);
            }
            case RBlock b -> {
                return RBlock.member(in, b, name);
            }
            case RDialect d -> {
                return d.member(in, name);
            }
            case Cap c -> {
                return c.member(in, name);
            }
            case RLayout l -> {
                return l.member(in, name);
            }
            case RLayout.View v -> {
                return v.member(name);
            }
            case Platforms.RPlatform p -> {
                return Platforms.member(p, name);
            }
            case RClass c -> {
                RFunction st = c.staticMethod(name);
                if (st != null) return st;
                if (c.kind.equals("grain")) {
                    Object g = Grains.member(in, c, name);
                    if (g != NONE) return g;
                }
                return switch (name) {
                    case "name" -> c.name;
                    case "instance" -> c.instance;
                    case "new" -> c;
                    case "kind" -> c.kind;
                    case "fields" -> new ArrayList<Object>(c.allFields().stream().map(Node.VarDecl::name).toList());
                    case "methods" -> {
                        List<Object> ms = new ArrayList<>();
                        for (RClass k = c; k != null; k = k.parent) ms.addAll(k.methods.keySet());
                        yield ms;
                    }
                    default -> NONE;
                };
            }
            case REnum en -> {
                REnum.Variant v = en.variants.get(name);
                if (v != null) return v.fieldNames.isEmpty() ? v.unit : v;
                RFunction st = en.statics.get(name);
                if (st != null) return st;
                if (name.equals("values") || name.equals("variants")) {
                    return new NativeFn(en.name + ".values", a -> {
                        List<Object> out = new ArrayList<>();
                        for (REnum.Variant x : en.variants.values()) out.add(x.fieldNames.isEmpty() ? x.unit : x);
                        return out;
                    });
                }
                if (name.equals("name")) return en.name;
                return NONE;
            }
            case REnum.Value ev -> {
                int i = ev.variant().fieldNames.indexOf(name);
                if (i >= 0) return ev.values().get(i);
                RFunction m = ev.type().methods.get(name);
                if (m != null) return m.bindTable(ev);
                return switch (name) {
                    case "variant", "name" -> ev.variant().name;
                    case "ordinal" -> (long) ev.variant().ordinal;
                    case "values" -> new ArrayList<>(ev.values());
                    case "type" -> ev.type();
                    default -> Builtin.of(in, obj, name);
                };
            }
            default -> {
                return Builtin.of(in, obj, name);
            }
        }
    }

    /** A table function written as fn(self, ...): self is filled in with the table. */
    private static Object selfBound(RFunction f, Object self) {
        return new NativeFn(f.name, a -> {
            List<Object> args = new ArrayList<>();
            args.add(self);
            args.addAll(a.pos);
            return a.in.callFunction(f, new CallArgs(a.in, args, a.named, a.block));
        });
    }

    private static Object objectMember(Interpreter in, RObject o, String name, Env env) {
        if (o.fields.containsKey(name)) {
            Node.VarDecl decl = o.cls.field(name);
            if (decl != null && "priv".equals(decl.vis()) && !insideClass(env, o)) {
                throw RbisException.type(o.cls.name + "." + name + " is private.").error
                        .hint("Only " + o.cls.name + "'s own methods can read it.").raise();
            }
            return o.fields.get(name);
        }
        RFunction m = o.method(name);
        if (m != null) {
            if ("priv".equals(m.vis) && !insideClass(env, o)) throw RbisException.type(o.cls.name + "." + name + "() is private.");
            return m.bind(o);
        }
        RFunction st = o.cls.staticMethod(name);
        if (st != null) return st;
        return Builtin.objectBuiltin(in, o, name);
    }

    static boolean insideClass(Env env, RObject o) {
        if (env == null) return true;
        RClass owner = env.ownerClass();
        return owner != null && o.cls.isA(owner.name);
    }

    public static void setMember(Interpreter in, Object obj, String name, Object value, Env env) {
        switch (obj) {
            case RObject o -> setField(in, o, name, value, env);
            case RTable t -> t.set(name, value);
            case UINode n -> n.props.put(name, value);
            case RLayout.View v -> {
                if (!v.set(name, value)) throw RbisException.of("NameError", "layout " + v.layout().name + " has no field " + name + ".");
            }
            case null -> throw RbisException.type("Can't set ." + name + " on null.");
            default -> throw RbisException.type("Can't set ." + name + " on " + Values.typeName(obj) + ": its fields are read-only.");
        }
    }

    /** Sets a field with its type check, read-only and private rules, on_change hook and sync marking. */
    public static void setField(Interpreter in, RObject o, String name, Object value, Env env) {
        Node.VarDecl decl = o.cls.field(name);
        if (decl == null) {
            throw RbisException.type(o.cls.name + " has no field '" + name + "'.").error
                    .hint(o.fields.isEmpty() ? "Declare it in " + o.cls.name + " { ... }."
                            : "Its fields are: " + String.join(", ", o.fields.keySet())).raise();
        }
        if ("priv".equals(decl.vis()) && !insideClass(env, o)) {
            throw RbisException.type(o.cls.name + "." + name + " is private.");
        }
        if ((decl.readonly() || decl.kind().equals("let") || decl.kind().equals("const")) && !o.initialising) {
            throw RbisException.type(o.cls.name + "." + name + " is read-only" + (decl.readonly() ? " (it has no set;)." : " (declared with " + decl.kind() + ")."));
        }
        if (decl.type() != null) {
            value = Types.coerce(in, value, decl.type(), o.cls.env);
            Types.check(in, value, decl.type(), o.cls.env, o.cls.name + "." + name);
        }
        Object old = o.fields.put(name, value);
        for (Node.Decorator d : decl.decorators()) {
            if (d.name().equals("synced") || d.name().equals("sync")) o.dirty.put(name, value);
        }
        if (decl.hook() != null && !o.initialising && !Values.equal(old, value)) {
            in.runHook(decl.hookParam(), decl.hook(), o.cls.env, value, o);
        }
    }

    // ============================================================================================== indexing

    public static Object index(Interpreter in, Object obj, Object idx) {
        if (obj instanceof RPointer p && idx instanceof Long i) { // p[i]: the i-th item from p, inside unsafe
            in.needUnsafe("Reading through a pointer");
            return Ffi.read((RPointer) Ops.binary(in, "+", p, i), p.type());
        }
        switch (obj) {
            case RBlock b -> {
                return index(in, new ArrayList<>(b.items), idx);
            }
            case List<?> l -> {
                if (idx instanceof RRange r) return slice(in, obj, r.from(), r.inclusive() ? r.to() + 1 : r.to());
                return l.get(listIndex(l.size(), idx));
            }
            case Tuple t -> {
                return t.items().get(listIndex(t.items().size(), idx));
            }
            case String s -> {
                if (idx instanceof RRange r) return slice(in, obj, r.from(), r.inclusive() ? r.to() + 1 : r.to());
                int i = listIndex(s.codePointCount(0, s.length()), idx);
                int start = s.offsetByCodePoints(0, i);
                return new String(Character.toChars(s.codePointAt(start)));
            }
            case RTable t -> {
                return t.get(idx);
            }
            case RObject o -> {
                RFunction getter = o.cls.method("get_index");
                if (getter != null) return in.callFunction(getter.bind(o), CallArgs.of(in, idx));
                if (idx instanceof String s && o.fields.containsKey(s)) return o.fields.get(s);
                throw RbisException.type(o.cls.name + " can't be indexed with [ ].").error.hint("Give it a fn get_index(i) method.").raise();
            }
            case REnum.Value ev -> {
                if (idx instanceof Long l) return ev.values().get(listIndex(ev.values().size(), l));
                return ev.field(Values.str(idx));
            }
            case RRange r -> {
                long i = (Long) idx;
                long size = r.size();
                if (i < 0) i += size;
                if (i < 0 || i >= size) throw RbisException.of("IndexError", "Index " + idx + " is outside the range (size " + size + ").");
                return r.from() + i * r.step();
            }
            case null -> throw RbisException.type("Can't index null.").error.hint("Use x?[i] to skip when it's null.").raise();
            default -> throw RbisException.type(Values.typeName(obj) + " can't be indexed with [ ].");
        }
    }

    static int listIndex(int size, Object idx) {
        if (!(idx instanceof Long l)) throw RbisException.type("List positions are whole numbers, not " + Values.typeName(idx) + ".");
        long i = l < 0 ? l + size : l;
        if (i < 0 || i >= size) {
            throw RbisException.of("IndexError", "Position " + l + " is outside the list (it has " + size + " item" + (size == 1 ? "" : "s") + ").")
                    .error.hint(size == 0 ? "The list is empty." : "Positions go from 0 to " + (size - 1) + ", or -1 for the last.").raise();
        }
        return (int) i;
    }

    @SuppressWarnings("unchecked")
    public static void setIndex(Interpreter in, Object obj, Object idx, Object value) {
        if (obj instanceof RPointer p && idx instanceof Long i) {
            in.needUnsafe("Writing through a pointer");
            Ffi.write((RPointer) Ops.binary(in, "+", p, i), p.type(), value);
            return;
        }
        switch (obj) {
            case List<?> l -> {
                List<Object> list = (List<Object>) l;
                try {
                    list.set(listIndex(list.size(), idx), value);
                } catch (UnsupportedOperationException e) {
                    throw RbisException.type("This list can't be changed.");
                }
            }
            case RTable t -> t.set(idx, value);
            case RObject o -> {
                RFunction setter = o.cls.method("set_index");
                if (setter == null) throw RbisException.type(o.cls.name + " can't be assigned with [ ].");
                in.callFunction(setter.bind(o), CallArgs.of(in, idx, value));
            }
            default -> throw RbisException.type(Values.typeName(obj) + " can't be changed with [ ] =.");
        }
    }

    public static Object slice(Interpreter in, Object obj, Object from, Object to) {
        return slice(in, obj, from, to, null);
    }

    /** {@code xs[from:to:step]}: Python's rules, so {@code xs[::-1]} is reversed and {@code xs[::2]} every other. */
    public static Object slice(Interpreter in, Object obj, Object from, Object to, Object stepValue) {
        List<Object> items;
        if (obj instanceof List<?> l) items = new ArrayList<>(l);
        else if (obj instanceof Tuple t) items = new ArrayList<>(t.items());
        else if (obj instanceof String s) {
            items = new ArrayList<>();
            s.codePoints().forEach(cp -> items.add(Character.toString(cp)));
        } else throw RbisException.type(Values.typeName(obj) + " can't be sliced.");
        int size = items.size();
        long step = 1;
        if (stepValue != null) {
            if (!(stepValue instanceof Long st)) throw RbisException.type("A slice step is a whole number.");
            if (st == 0) throw RbisException.of("ValueError", "A slice step can't be 0.");
            step = st;
        }
        List<Object> out = new ArrayList<>();
        if (step > 0) {
            int a = bound(from, 0, size), b = bound(to, size, size);
            for (long i = a; i < b; i += step) out.add(items.get((int) i));
        } else {
            int a = from == null ? size - 1 : boundDown(from, size), b = to == null ? -1 : boundDown(to, size);
            for (long i = a; i > b; i += step) out.add(items.get((int) i));
        }
        if (obj instanceof List<?>) return out;
        if (obj instanceof Tuple) return new Tuple(Collections.unmodifiableList(out));
        StringBuilder sb = new StringBuilder();
        for (Object o : out) sb.append((String) o);
        return sb.toString();
    }

    /** A position for a backwards slice: -1 means before the start, size-1 at most. */
    private static int boundDown(Object v, int size) {
        if (!(v instanceof Long l)) throw RbisException.type("Slice positions are whole numbers.");
        long i = l < 0 ? l + size : l;
        return (int) Math.max(-1, Math.min(size - 1, i));
    }

    private static int bound(Object v, int def, int size) {
        if (v == null) return def;
        if (!(v instanceof Long l)) throw RbisException.type("Slice positions are whole numbers.");
        long i = l < 0 ? l + size : l;
        return (int) Math.max(0, Math.min(size, i));
    }

    // ============================================================================================== iteration

    @SuppressWarnings("unchecked")
    public static Iterator<Object> iterate(Interpreter in, Object v) {
        switch (v) {
            case RBlock b -> {
                return new ArrayList<>(b.items).iterator();
            }
            case List<?> l -> {
                return new ArrayList<Object>(l).iterator();
            }
            case Tuple t -> {
                return t.items().iterator();
            }
            case RRange r -> {
                return r.iterator();
            }
            case String s -> {
                List<Object> chars = new ArrayList<>();
                s.codePoints().forEach(cp -> chars.add(new String(Character.toChars(cp))));
                return chars.iterator();
            }
            case RTable t -> {
                List<Object> items = new ArrayList<>(t.arr);
                if (t.arr.isEmpty()) items.addAll(t.map.keySet());
                return items.iterator();
            }
            case RChannel ch -> {
                List<Object> got = new ArrayList<>();
                boolean[] done = {false};
                while (true) {
                    Object x = ch.recv(done);
                    if (done[0]) break;
                    got.add(x);
                }
                return got.iterator();
            }
            case RObject o -> {
                RFunction it = o.cls.method("iter");
                if (it != null) return iterate(in, in.callFunction(it.bind(o), CallArgs.of(in)));
                throw RbisException.type(o.cls.name + " can't be looped over.").error.hint("Give it a fn iter() that returns a list.").raise();
            }
            case REnum en -> {
                List<Object> out = new ArrayList<>();
                for (REnum.Variant x : en.variants.values()) out.add(x.fieldNames.isEmpty() ? x.unit : x);
                return out.iterator();
            }
            case null -> throw RbisException.type("Can't loop over null.");
            default -> throw RbisException.type("Can't loop over " + Values.typeName(v) + ".");
        }
    }

    public static List<Object> toList(Interpreter in, Object v, String why) {
        if (v instanceof List<?> l) return new ArrayList<>(l);
        List<Object> out = new ArrayList<>();
        Iterator<Object> it = iterate(in, v);
        while (it.hasNext()) out.add(it.next());
        return out;
    }

    public static boolean contains(Interpreter in, Object container, Object item) {
        switch (container) {
            case String s -> {
                return s.contains(Values.str(item));
            }
            case List<?> l -> {
                for (Object o : l) if (Values.equal(o, item)) return true;
                return false;
            }
            case Tuple t -> {
                for (Object o : t.items()) if (Values.equal(o, item)) return true;
                return false;
            }
            case RTable t -> {
                if (t.has(item)) return true;
                for (Object o : t.arr) if (Values.equal(o, item)) return true;
                return false;
            }
            case RRange r -> {
                return item instanceof Long l && r.contains(l);
            }
            case RObject o -> {
                RFunction c = o.cls.method("contains");
                if (c != null) return Values.truthy(in.callFunction(c.bind(o), CallArgs.of(in, item)));
                return item instanceof String s && o.fields.containsKey(s);
            }
            case null -> {
                return false;
            }
            default -> throw RbisException.type("Can't use 'in' with " + Values.typeName(container) + ".");
        }
    }

    // ============================================================================================== formatting

    /** printf-style: "%d items, %.2f MB" % [3, 1.5]. Also used by String.format. */
    public static String format(Interpreter in, String fmt, List<Object> args) {
        Object[] conv = new Object[args.size()];
        for (int i = 0; i < args.size(); i++) {
            Object a = args.get(i);
            if (a instanceof Quantity q) a = q.value();
            if (a instanceof BigDecimal d) a = d;
            else if (!(a instanceof Number) && !(a instanceof Boolean)) a = Values.str(a);
            conv[i] = a;
        }
        try {
            return String.format(Locale.ROOT, fmt, conv);
        } catch (java.util.IllegalFormatException e) {
            throw RbisException.value("Bad format \"" + fmt + "\": " + e.getMessage());
        }
    }

    static String readText(Path p) {
        try {
            return Disk.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw io(p, e);
        }
    }

    static RbisException io(Path p, IOException e) {
        if (e instanceof java.nio.file.NoSuchFileException) {
            return RbisException.of("FileNotFound", "No such file: " + p).error.with("path", new RPath(p)).raise();
        }
        if (e instanceof java.nio.file.AccessDeniedException) {
            return RbisException.of("IOError", "Permission denied: " + p).error.hint("Does it need sudo?").raise();
        }
        return RbisException.of("IOError", e.getClass().getSimpleName() + ": " + e.getMessage());
    }

    // ============================================================================================== helpers for builtins

    static Comparator<Object> natural() {
        return Values::compare;
    }

    static Comparator<Object> by(Interpreter in, RCallable key) {
        return (x, y) -> Values.compare(in.call(key, x), in.call(key, y));
    }

    static List<Object> distinct(List<Object> l) {
        List<Object> out = new ArrayList<>();
        for (Object o : l) {
            boolean seen = false;
            for (Object p : out) if (Values.equal(o, p)) {
                seen = true;
                break;
            }
            if (!seen) out.add(o);
        }
        return out;
    }

    static RTable groupBy(Interpreter in, List<Object> l, RCallable key) {
        Map<Object, List<Object>> groups = new LinkedHashMap<>();
        for (Object o : l) {
            Object k = in.call(key, o);
            if (k instanceof Sym s) k = s.name;
            groups.computeIfAbsent(k, x -> new ArrayList<>()).add(o);
        }
        RTable t = new RTable();
        for (var e : groups.entrySet()) t.map.put(e.getKey(), e.getValue());
        return t;
    }

    static List<Object> regexAll(String s, String re) {
        Matcher m = Pattern.compile(re).matcher(s);
        List<Object> out = new ArrayList<>();
        while (m.find()) {
            if (m.groupCount() == 0) out.add(m.group());
            else {
                List<Object> groups = new ArrayList<>();
                for (int i = 1; i <= m.groupCount(); i++) groups.add(m.group(i));
                out.add(groups.size() == 1 ? groups.get(0) : groups);
            }
        }
        return out;
    }

    static List<Object> words(String s) {
        List<Object> out = new ArrayList<>();
        for (String w : s.strip().split("\\s+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    static List<Object> unique(List<Object> l) {
        return new ArrayList<>(new LinkedHashSet<>(l));
    }

    static boolean typed(Object v, TypeRef t) {
        return true;
    }
}
