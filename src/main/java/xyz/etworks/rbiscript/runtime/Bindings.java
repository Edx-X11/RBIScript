package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Decorators that change how a name behaves: @sysfs (a variable that is a kernel file) and @wrap (wrap a function). */
final class Bindings {

    private Bindings() {
    }

    static void applyDecorators(Interpreter in, Binding b, Node.VarDecl d, Env env) {
        for (Node.Decorator dec : d.decorators()) {
            if (dec.name().equals("persist") || dec.name().equals("saved")) {
                Path file = null;
                for (Node.Arg a : dec.args()) {
                    if ("file".equals(a.name()) || a.name() == null) file = Fs.path(in, in.eval(a.value(), env));
                }
                try {
                    in.state().attach(d.name(), b, env, file);
                } catch (State.Mismatch m) {
                    // the saved value no longer fits: keep the starting value
                }
                continue;
            }
            if (dec.name().equals("sysfs") || dec.name().equals("file")) {
                if (dec.args().isEmpty()) throw RbisException.type("@" + dec.name() + " needs a path: @sysfs(\"/sys/class/...\")");
                Object path = in.eval(dec.args().get(0).value(), env);
                b.sysfs = Fs.path(in, path);
                if (d.init() != null) writeSysfs(b, b.value);
            }
        }
    }

    /** Reads the file now, so the variable always shows the live value. */
    static Object readSysfs(Interpreter in, Binding b) {
        String text;
        try {
            text = Files.readString(b.sysfs, StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw Methods.io(b.sysfs, e);
        }
        if (b.type == null) return text;
        TypeRef t = b.type instanceof TypeRef.Nullable n ? n.inner() : b.type;
        if (t instanceof TypeRef.Named n) {
            switch (Types.base(n.name())) {
                case "int" -> {
                    return Types.toLong(text.split("\\s+")[0]);
                }
                case "float" -> {
                    return Double.parseDouble(text.split("\\s+")[0]);
                }
                case "bool" -> {
                    return text.equals("1") || text.equalsIgnoreCase("y") || text.equalsIgnoreCase("true") || text.equalsIgnoreCase("on");
                }
                default -> {
                }
            }
        }
        return text;
    }

    static void writeSysfs(Binding b, Object value) {
        String text = value instanceof Boolean bool ? (bool ? "1" : "0") : Values.str(value);
        try {
            Files.writeString(b.sysfs, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw Methods.io(b.sysfs, e);
        }
    }

    /**
     * {@code @wrap(Target.method) fn audit(...) { ... wrapped(...) }}: replaces the target with this function, which can
     * call the original as {@code wrapped}. Works on functions, class and struct methods, modules and tables.
     */
    static void wrap(Interpreter in, RFunction fn, Node.FnDecl d, Env env) {
        Node.Decorator dec = null;
        for (Node.Decorator x : d.decorators()) if (x.name().equals("wrap")) dec = x;
        if (dec == null || dec.args().isEmpty()) throw RbisException.type("@wrap needs the function to wrap: @wrap(Engine.set_volume)");
        Node target = dec.args().get(0).value();
        if (target instanceof Node.Ident id) {
            Binding b = env.find(id.name());
            if (b == null) throw RbisException.of("NameError", "@wrap: '" + id.name() + "' isn't defined.");
            fn.wrapped = b.value;
            b.value = fn;
            return;
        }
        if (target instanceof Node.Member m) {
            Object owner = in.eval(m.obj(), env);
            String name = m.name();
            switch (owner) {
                case RClass c -> {
                    RFunction orig = c.method(name);
                    if (orig != null) {
                        RFunction w = new RFunction(fn.name, fn.params, fn.ret, fn.body, fn.closure, fn.source, fn.decorators,
                                null, null, c, false, fn.vis);
                        w.wrapped = orig;
                        c.methods.put(name, w);
                        return;
                    }
                    RFunction st = c.staticMethod(name);
                    if (st == null) throw RbisException.of("NameError", "@wrap: " + c.name + " has no method " + name + "().");
                    fn.wrapped = st;
                    c.statics.put(name, fn);
                }
                case RModule mod -> {
                    if (!mod.members.containsKey(name)) throw RbisException.of("NameError", "@wrap: module " + mod.name + " has no " + name + ".");
                    fn.wrapped = mod.members.get(name);
                    mod.members.put(name, fn);
                }
                case RTable t -> {
                    fn.wrapped = t.get(name);
                    t.set(name, fn);
                }
                default -> throw RbisException.type("@wrap can wrap functions, methods, modules and tables, not " + Values.typeName(owner) + ".");
            }
            return;
        }
        throw RbisException.type("@wrap needs a name like set_volume or AudioEngine.set_volume.");
    }

}
