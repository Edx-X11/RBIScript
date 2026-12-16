package xyz.etworks.rbiscript.runtime;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A capability value: the right to do one kind of thing, handed to code as an ordinary value. Code running under
 * tight limits ({@code with caps()} or {@code rbis --sandbox}) can still use a capability it's given, and nothing
 * else: {@code plugin.index(cap.read(p"~/notes"))} lets the plugin read ~/notes and only ~/notes.
 *
 * <p>A capability can only be made by code that's allowed to do the thing itself, and it acts with the limits of the
 * code that made it, so it never grants more than its maker had. {@code narrow(sub)} gives a smaller one. In types,
 * {@code cap<Read, "/var/health">} (or {@code cap<Write>}, {@code cap<Run, "git">}, {@code cap<Net>}) asks for one.
 */
public final class Cap {
    public final String kind;        // read, write (read and write), run, net
    public final Path root;          // read, write
    public final String name;        // run: the program; net: the host
    final List<Caps.Set> maker;      // the limits of the code that made it

    private Cap(String kind, Path root, String name, List<Caps.Set> maker) {
        this.kind = kind;
        this.root = root;
        this.name = name;
        this.maker = maker;
    }

    @Override
    public String toString() {
        String k = kind.substring(0, 1).toUpperCase(Locale.ROOT) + kind.substring(1);
        return "cap<" + k + ", \"" + (root != null ? root : name) + "\">";
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Cap c && c.kind.equals(kind) && java.util.Objects.equals(c.root, root) && java.util.Objects.equals(c.name, name);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(kind, root, name);
    }

    /** Does this capability give what a {@code cap<Kind, "what">} type asks for? */
    public boolean covers(String wantKind, Object what) {
        String k = normalKind(wantKind);
        if (k == null) return false;
        if (!k.equals(kind) && !(k.equals("read") && kind.equals("write"))) return false;
        if (what == null) return true;
        if (root != null) {
            Path p = Path.of(Values.str(what).replaceFirst("^~", System.getProperty("user.home"))).toAbsolutePath().normalize();
            return p.startsWith(root);
        }
        return name.equalsIgnoreCase(Values.str(what));
    }

    static String normalKind(String k) {
        return switch (k.toLowerCase(Locale.ROOT)) {
            case "read", "readonly", "read_only" -> "read";
            case "write", "readwrite", "read_write" -> "write";
            case "run", "exec" -> "run";
            case "net", "http", "network" -> "net";
            default -> null;
        };
    }

    /** Runs {@code body} with the maker's limits (the process's still apply on top). */
    private <T> T asMaker(java.util.function.Supplier<T> body) {
        return Caps.with(maker, body);
    }

    private Path inside(Interpreter in, Object rel) {
        Path p = rel == null || Values.str(rel).isEmpty() ? root : root.resolve(Values.str(rel)).normalize();
        Path real = Caps.realOrNull(p), realRoot = Caps.realOrNull(root);
        if (!p.startsWith(root) || real != null && realRoot != null && !real.startsWith(realRoot)) {
            throw RbisException.of("CapabilityError", this + " doesn't reach " + p + ".").error
                    .hint("A capability only covers its own folder; narrow() gives a smaller one, never a bigger one.").raise();
        }
        return p;
    }

    private Object fs(Interpreter in, String fn, Object... args) {
        Object fsMod = in.globals.find("fs").value;
        Object f = ((RModule) fsMod).members.get(fn);
        return asMaker(() -> in.call(f, args));
    }

    /** What a capability can do: it depends on its kind. */
    Object member(Interpreter in, String m) {
        boolean files = kind.equals("read") || kind.equals("write");
        return switch (m) {
            case "kind" -> Sym.of(kind);
            case "path" -> root == null ? null : new RPath(root);
            case "name" -> name;
            case "read" -> files ? new NativeFn("read", a -> fs(in, "read", new RPath(inside(in, a.get(0, null))))) : Methods.NONE;
            case "lines" -> files ? new NativeFn("lines", a -> fs(in, "read_lines", new RPath(inside(in, a.get(0, null))))) : Methods.NONE;
            case "exists" -> files ? new NativeFn("exists", a -> fs(in, "exists", new RPath(inside(in, a.get(0, null))))) : Methods.NONE;
            case "list" -> files ? new NativeFn("list", a -> fs(in, "list", new RPath(inside(in, a.get(0, null))))) : Methods.NONE;
            case "write" -> kind.equals("write") ? new NativeFn("write", a -> fs(in, "write", new RPath(inside(in, a.get(0))), a.get(1))) : kind.equals("read") ? readOnly(m) : Methods.NONE;
            case "append" -> kind.equals("write") ? new NativeFn("append", a -> fs(in, "append", new RPath(inside(in, a.get(0))), a.get(1))) : kind.equals("read") ? readOnly(m) : Methods.NONE;
            case "delete" -> kind.equals("write") ? new NativeFn("delete", a -> fs(in, "delete", new RPath(inside(in, a.get(0))))) : kind.equals("read") ? readOnly(m) : Methods.NONE;
            case "narrow" -> new NativeFn("narrow", a -> { // a smaller capability inside this one
                if (files) return new Cap(kind, inside(in, a.get(0)), null, maker);
                throw RbisException.type("Only file capabilities can be narrowed.");
            });
            case "read_only" -> files ? new NativeFn("read_only", a -> new Cap("read", root, null, maker)) : Methods.NONE;
            case "run" -> kind.equals("run") ? new NativeFn("run", a -> { // c.run("status", "--short"): the program with these arguments
                StringBuilder cmd = new StringBuilder(Shell.quote(name));
                for (Object o : a.pos) cmd.append(' ').append(Shell.quote(Values.str(o)));
                return asMaker(() -> Shell.capture(cmd.toString(), in.cwd, in.envOverrides, null));
            }) : Methods.NONE;
            case "get", "post" -> kind.equals("net") ? new NativeFn(m, a -> {
                String url = Values.str(a.get(0));
                URI u = URI.create(url.contains("://") ? url : "https://" + name + (url.startsWith("/") ? "" : "/") + url);
                if (u.getHost() == null || !u.getHost().equalsIgnoreCase(name)) {
                    throw RbisException.of("CapabilityError", this + " doesn't reach " + u.getHost() + ".");
                }
                Object http = in.globals.find("http").value;
                Object f = ((RModule) http).members.get(m);
                List<Object> pos = new ArrayList<>(a.pos);
                pos.set(0, u.toString());
                return asMaker(() -> in.callValue(f, new CallArgs(in, pos, a.named, null), null));
            }) : Methods.NONE;
            default -> Methods.NONE;
        };
    }

    private NativeFn readOnly(String m) {
        return new NativeFn(m, a -> {
            throw RbisException.of("CapabilityError", this + " can only read, so it can't " + m + ".").error
                    .hint("Make it with cap.write(...) if the code should change files.").raise();
        });
    }

    /** The cap module: cap.read(path), cap.write(path), cap.run(program), cap.net(host). */
    public static RModule module(Interpreter in) {
        RModule m = new RModule("cap", "capability values: hand code the right to do one thing");
        m.fn("read", a -> {
            Path p = Fs.path(in, a.get(0)).toAbsolutePath().normalize();
            Caps.read(p); // you can't hand out what you don't have
            return new Cap("read", p, null, Caps.current());
        });
        m.fn("write", a -> {
            Path p = Fs.path(in, a.get(0)).toAbsolutePath().normalize();
            Caps.read(p);
            Caps.write(p);
            return new Cap("write", p, null, Caps.current());
        });
        m.fn("run", a -> {
            String prog = a.str(0);
            if (!prog.matches("[A-Za-z0-9_.+-]+")) throw RbisException.value("cap.run() takes a program's name, like \"git\", not a command line.");
            Caps.run(prog);
            return new Cap("run", null, prog, Caps.current());
        });
        m.fn("net", a -> {
            String host = a.str(0).replaceFirst("^https?://", "").replaceFirst("/.*$", "");
            Caps.net(URI.create("https://" + host));
            return new Cap("net", null, host, Caps.current());
        });
        return m;
    }
}
