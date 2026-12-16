package xyz.etworks.rbiscript.lib;

import xyz.etworks.rbiscript.runtime.*;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Nix-style environments: {@code with env(packages: ["jq", {rg: "ripgrep"}], vars: {...}, path: [...], dir: ...)
 * { ... }}. Before the block runs, every program it names is found on PATH (or in {@code path:}) or installed with
 * the system's package manager; inside it, the variables, PATH and folder are set, and with {@code pure: true} only
 * the named programs may run. Afterwards everything is put back.
 */
public final class Environments {
    private Environments() {
    }

    /** One program and the package that gives it, per package manager. */
    public record Need(String program, Object pkg) {
        String packageFor(String manager) {
            if (pkg instanceof RTable t) {
                Object v = manager == null ? null : t.get(manager);
                if (v == null) v = t.get("default");
                return v == null ? program : Values.str(v);
            }
            return pkg == null ? program : Values.str(pkg);
        }
    }

    /** What env(...) gives: kept until a with uses it. */
    public record Spec(List<Need> needs, Map<String, String> vars, List<Path> path, Path dir, Object install, boolean pure,
                       List<String> alsoRun) {
        @Override
        public String toString() {
            List<String> parts = new ArrayList<>();
            if (!needs.isEmpty()) parts.add("packages: " + needs.stream().map(Need::program).toList());
            if (!vars.isEmpty()) parts.add("vars: " + vars.keySet());
            if (!path.isEmpty()) parts.add("path: " + path);
            if (dir != null) parts.add("dir: " + dir);
            if (pure) parts.add("pure");
            return "env(" + String.join(", ", parts) + ")";
        }
    }

    /** env(packages: [...], vars: {...}, path: [...], dir: p"...", install: :ask, pure: false, run: [...]). */
    static Spec spec(Interpreter in, CallArgs a) {
        for (String k : a.named.keySet()) {
            if (!List.of("packages", "vars", "path", "dir", "install", "pure", "run").contains(k)) {
                throw RbisException.of("ValueError", "env() knows packages, vars, path, dir, install, pure and run, not " + k + ".");
            }
        }
        if (a.size() > 0) {
            throw RbisException.type("env() takes named settings, like env(packages: [\"jq\"]); to read a variable use env.get(name) or $NAME.");
        }
        List<Need> needs = new ArrayList<>();
        Object pk = a.named("packages", null);
        if (pk != null) {
            for (Object o : pk instanceof List<?> l ? l : List.of(pk)) {
                if (o instanceof RTable t) { // {rg: "ripgrep"} or {fd: {pacman: "fd", apt: "fd-find"}}
                    for (var e : t.map.entrySet()) needs.add(new Need(Values.str(e.getKey()), e.getValue()));
                } else {
                    needs.add(new Need(o instanceof Sym s ? s.name : Values.str(o), null));
                }
            }
        }
        Map<String, String> vars = new LinkedHashMap<>();
        if (a.named("vars", null) instanceof RTable t) {
            for (var e : t.map.entrySet()) vars.put(Values.str(e.getKey()), e.getValue() == null ? null : Values.str(e.getValue()));
        }
        List<Path> path = new ArrayList<>();
        Object p = a.named("path", null);
        if (p != null) for (Object o : p instanceof List<?> l ? l : List.of(p)) path.add(Fs.path(in, o).toAbsolutePath().normalize());
        Path dir = a.named("dir", null) == null ? null : Fs.path(in, a.named("dir", null)).toAbsolutePath().normalize();
        Object install = a.named("install", Sym.of("ask"));
        List<String> also = new ArrayList<>();
        Object run = a.named("run", null);
        if (run != null) for (Object o : run instanceof List<?> l ? l : List.of(run)) also.add(o instanceof Sym s ? s.name : Values.str(o));
        return new Spec(List.copyOf(needs), vars, List.copyOf(path), dir, install, a.flag("pure", false), List.copyOf(also));
    }

    /** The programs that aren't there yet. */
    static List<Need> missing(Spec s) {
        List<Need> out = new ArrayList<>();
        for (Need n : s.needs()) if (find(n.program(), s.path()) == null) out.add(n);
        return out;
    }

    static String find(String program, List<Path> extra) {
        for (Path dir : extra) {
            for (String ext : Shell.WINDOWS ? List.of(".exe", ".cmd", ".bat", "") : List.of("")) {
                Path f = dir.resolve(program + ext);
                if (java.nio.file.Files.isRegularFile(f) && java.nio.file.Files.isExecutable(f)) return f.toString();
            }
        }
        return Shell.which(program);
    }

    /** Runs {@code body} inside the environment. */
    public static Object run(Interpreter in, Spec s, java.util.function.Supplier<Object> body) {
        List<Need> miss = missing(s);
        if (!miss.isEmpty()) provide(in, s, miss);
        // set things up, remembering what to put back
        Map<String, String> before = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>(s.vars().keySet());
        if (!s.path().isEmpty()) keys.add("PATH");
        for (String k : keys) before.put(k, in.envOverrides.get(k));
        Path cwdBefore = in.cwd;
        try {
            for (var e : s.vars().entrySet()) {
                if (e.getValue() == null) in.envOverrides.remove(e.getKey());
                else in.envOverrides.put(e.getKey(), e.getValue());
            }
            if (!s.path().isEmpty()) {
                Object cur = in.envOverrides.containsKey("PATH") ? in.envOverrides.get("PATH") : System.getenv("PATH");
                List<String> parts = new ArrayList<>();
                for (Path p : s.path()) parts.add(p.toString());
                if (cur != null) parts.add(Values.str(cur));
                in.envOverrides.put("PATH", String.join(File.pathSeparator, parts));
            }
            if (s.dir() != null) {
                if (!Disk.isDirectory(s.dir())) throw RbisException.of("FileNotFound", "env(dir: " + s.dir() + "): that folder doesn't exist.");
                in.cwd = s.dir();
            }
            if (!s.pure()) return body.get();
            // pure: only the named programs (and run: extras) may run inside, the way a Nix shell sees only its inputs
            List<String> allowed = new ArrayList<>();
            for (Need n : s.needs()) allowed.add(n.program());
            allowed.addAll(s.alsoRun());
            Caps.Set limit = new Caps.Set(null, null, List.copyOf(allowed), null, null, true, "with env(pure: true)");
            return Caps.narrow(limit, body);
        } finally {
            for (var e : before.entrySet()) {
                if (e.getValue() == null) in.envOverrides.remove(e.getKey());
                else in.envOverrides.put(e.getKey(), e.getValue());
            }
            in.cwd = cwdBefore;
        }
    }

    /** Installs what's missing (asking first unless install: true), or says exactly what to install. */
    private static void provide(Interpreter in, Spec s, List<Need> miss) {
        String mgr = SysLib.manager();
        List<Object> pkgs = new ArrayList<>();
        for (Need n : miss) if (!pkgs.contains(n.packageFor(mgr))) pkgs.add(n.packageFor(mgr));
        String programs = String.join(", ", miss.stream().map(Need::program).toList());
        boolean ok;
        Object how = s.install();
        if (Boolean.FALSE.equals(how) || how instanceof Sym sym && sym.name.equals("never")) {
            ok = false;
        } else if (mgr == null) {
            throw RbisException.of("EnvError", "This block needs " + programs + ", and there's no package manager here to install "
                    + (miss.size() == 1 ? "it" : "them") + " with.").error.hint("Install " + String.join(", ", pkgs.stream().map(Values::str).toList())
                    + " by hand, or point env(path: [...]) at where " + (miss.size() == 1 ? "it is" : "they are") + ".").raise();
        } else if (Boolean.TRUE.equals(how) || "1".equals(in.getenv("RBIS_YES"))) {
            ok = true;
        } else {
            Object term = in.globals.find("term").value;
            Object confirm = term instanceof RModule m ? m.members.get("confirm") : null;
            String question = "This block needs " + programs + ". Install " + String.join(", ", pkgs.stream().map(Values::str).toList())
                    + " with " + mgr + "?";
            ok = confirm != null && Values.truthy(in.callValue(confirm, new CallArgs(in, List.of(question),
                    Map.of("default", false), null), null)); // no answer (or no terminal) means no

        }
        if (!ok) {
            throw RbisException.of("EnvError", "This block needs " + programs + ", which " + (miss.size() == 1 ? "isn't" : "aren't")
                    + " installed.").error.hint("Install with " + mgr + ": " + String.join(" ", pkgs.stream().map(Values::str).toList())
                    + " (or use env(install: true) to let the script do it).").raise();
        }
        Object pkg = in.globals.find("pkg").value;
        Object install = pkg instanceof RModule m ? m.members.get("install") : null;
        in.call(install, pkgs);
        if ("1".equals(in.getenv("RBIS_DRY_RUN"))) return; // --dry-run: the install was only shown
        List<Need> still = missing(s);
        if (!still.isEmpty()) {
            throw RbisException.of("EnvError", "Installing didn't provide " + String.join(", ", still.stream().map(Need::program).toList())
                    + ".").error.hint("The package may be named differently here: env(packages: [{program: \"package\"}]).").raise();
        }
    }

    /** sys.env-style helpers on the env module: env.missing(...) and env.which(...). */
    static void addTo(Interpreter in, RModule m) {
        m.fn("__call", a -> spec(in, a));
        m.fn("missing", a -> { // env.missing(packages: [...]): the programs that would need installing
            List<Object> out = new ArrayList<>();
            for (Need n : missing(spec(in, a))) out.add(n.program());
            return out;
        });
        m.fn("which", a -> {
            String f = find(a.str(0), List.of());
            return f == null ? null : new RPath(Path.of(f));
        });
    }
}
