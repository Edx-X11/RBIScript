package xyz.etworks.rbiscript.runtime;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;

/**
 * Capabilities: what a script may touch. Outside any limits everything is allowed. {@code rbis --sandbox} (or any
 * {@code --allow-...} flag) limits the whole program; {@code with caps(read: [...]) { }} limits one block and what it
 * starts (tasks, timers, functions it makes). Limits only ever narrow: every set in force must allow an action.
 *
 * <p>Kinds: {@code read} and {@code write} (folders, and everything under them), {@code run} (program names),
 * {@code net} (host names; {@code *.etworks.xyz} for a domain and its subdomains) and {@code env} (environment
 * variable names). A kind left out allows nothing; {@code :all} allows anything of that kind.
 *
 * <p>This guards what RBIScript itself does for the script: its file, command, web and environment functions all ask
 * here first. It isn't an operating-system sandbox: a program the script is allowed to run can do whatever that
 * program can do, which is why commands must be named one by one.
 */
public final class Caps {

    /** One set of limits. A null list means anything of that kind. */
    public record Set(List<Path> read, List<Path> write, List<String> run, List<String> net, List<String> env, boolean nativeCode,
                      String origin) {
        boolean allowsPath(List<Path> roots, Path p) {
            if (roots == null) return true;
            Path abs = p.toAbsolutePath().normalize();
            Path real = realOrNull(abs);
            for (Path root : roots) {
                Path r = root.toAbsolutePath().normalize();
                Path rr = realOrNull(r);
                boolean under = abs.startsWith(r) || rr != null && abs.startsWith(rr);
                // a link inside an allowed folder must not lead outside it
                if (under && (real == null || real.startsWith(rr != null ? rr : r))) return true;
            }
            return false;
        }

        boolean allowsHost(String host) {
            if (net == null) return true;
            String h = host.toLowerCase(Locale.ROOT);
            for (String n : net) {
                String w = n.toLowerCase(Locale.ROOT);
                if (w.startsWith("*.") ? h.equals(w.substring(2)) || h.endsWith(w.substring(1)) : h.equals(w)) return true;
            }
            return false;
        }

        @Override
        public String toString() {
            StringJoiner j = new StringJoiner(", ");
            j.add("read " + show(read)).add("write " + show(write)).add("run " + show(run)).add("net " + show(net)).add("env " + show(env))
                    .add("native " + (nativeCode ? "yes" : "no"));
            return j.toString();
        }

        private static String show(List<?> l) {
            if (l == null) return "anything";
            if (l.isEmpty()) return "nothing";
            StringJoiner j = new StringJoiner(", ");
            for (Object o : l) j.add(o.toString());
            return j.toString();
        }
    }

    /** From the command line: the whole program, every thread. */
    private static volatile Set process;
    /** From with caps(...) { }: this thread and what it starts. */
    private static final InheritableThreadLocal<List<Set>> SCOPE = new InheritableThreadLocal<>() {
        @Override
        protected List<Set> childValue(List<Set> parent) {
            return parent; // lists are never changed in place, so sharing is safe
        }
    };

    private Caps() {
    }

    public static void limitProcess(Set s) {
        process = s;
    }

    /** The limits in force here (for a timer or function to carry with it), or null when there are none. */
    public static List<Set> current() {
        return SCOPE.get();
    }

    /** This thread's limits from now on (a new thread that runs code set up elsewhere). */
    public static void set(List<Set> scope) {
        SCOPE.set(scope);
    }

    public static boolean limited() {
        return process != null || SCOPE.get() != null && !SCOPE.get().isEmpty();
    }

    /** Runs {@code body} with {@code scope} as this thread's limits (a timer or callback taking its limits along). */
    public static <T> T with(List<Set> scope, java.util.function.Supplier<T> body) {
        List<Set> before = SCOPE.get();
        SCOPE.set(scope);
        try {
            return body.get();
        } finally {
            SCOPE.set(before);
        }
    }

    /** Adds one more set of limits for {@code body}. */
    public static <T> T narrow(Set s, java.util.function.Supplier<T> body) {
        List<Set> before = SCOPE.get();
        List<Set> now = new ArrayList<>(before == null ? List.of() : before);
        now.add(s);
        return with(List.copyOf(now), body);
    }

    /** Every set of limits in force here, the command line's first. */
    public static List<Set> all() {
        List<Set> out = new ArrayList<>();
        if (process != null) out.add(process);
        List<Set> s = SCOPE.get();
        if (s != null) out.addAll(s);
        return out;
    }

    // ---------------------------------------------------------------------------------------------- checks

    public static void read(Path p) {
        for (Set s : all()) {
            if (!s.allowsPath(s.read(), p)) deny("read " + p, "read", s, s.read());
        }
    }

    public static void write(Path p) {
        for (Set s : all()) {
            if (!s.allowsPath(s.write(), p)) deny("write " + p, "write", s, s.write());
        }
    }

    public static void net(URI uri) {
        String host = uri.getHost() == null ? String.valueOf(uri) : uri.getHost();
        for (Set s : all()) {
            if (!s.allowsHost(host)) deny("connect to " + host, "net", s, s.net());
        }
    }

    public static void env(String name) {
        for (Set s : all()) {
            if (s.env() != null && !s.env().contains(name)) deny("read the environment variable " + name, "env", s, s.env());
        }
    }

    /** C functions and raw memory can do anything, so limits switch them off unless native code is allowed too. */
    public static void nativeCode(String what) {
        for (Set s : all()) {
            if (!s.nativeCode()) {
                throw RbisException.of("CapabilityError", "This script may not use native code (" + what + "): " + s.origin()
                        + " doesn't allow it, and C code could step around every other limit.").error
                        .hint(s.origin().startsWith("the command line") ? "Allow it with --allow-native if you trust this script to."
                                : "Add native: true to caps(...) if this block needs it.").raise();
            }
        }
    }

    public static boolean envAllowed(String name) {
        for (Set s : all()) if (s.env() != null && !s.env().contains(name)) return false;
        return true;
    }

    /**
     * A command line. With {@code run} limited it must be one plain command (no {@code ; | & > < $( )} or backticks
     * outside quotes, no leading {@code NAME=value}) whose program is on the list.
     */
    public static void run(String command) {
        List<Set> sets = all();
        if (sets.isEmpty()) return;
        String program = null;
        for (Set s : sets) {
            if (s.run() == null) continue;
            if (program == null) program = plainProgram(command);
            String base = program.substring(Math.max(program.lastIndexOf('/'), program.lastIndexOf('\\')) + 1);
            String name = base.replaceFirst("(?i)\\.(exe|cmd|bat)$", "");
            if (!s.run().contains(name)) deny("run " + name, "run", s, s.run());
        }
    }

    private static String plainProgram(String command) {
        if (Shell.WINDOWS) { // cmd.exe expands %VAR% and !VAR! and reads ^ even inside quotes
            for (char c : new char[]{'%', '!', '^'}) {
                if (command.indexOf(c) >= 0) {
                    throw RbisException.of("CapabilityError", "Only plain commands can run here, and on Windows this one uses '" + c
                            + "': " + command);
                }
            }
        }
        char quote = 0;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else if (c == '\\' && quote == '"') i++;
                continue;
            }
            if (c == '\'' || c == '"') quote = c;
            else if (c == '\\') i++;
            else if (";&|<>`$()\n\r".indexOf(c) >= 0) {
                throw RbisException.of("CapabilityError", "Only plain commands can run here, and this one uses '" + c
                        + "': " + command).error.hint("Run one program at a time, and do the piping and redirecting in RBIScript.").raise();
            }
        }
        String first = command.strip().split("\\s+", 2)[0].replace("\"", "").replace("'", "");
        if (first.isEmpty() || first.contains("=")) {
            throw RbisException.of("CapabilityError", "Only plain commands can run here: " + command);
        }
        return first;
    }

    private static void deny(String what, String kind, Set s, List<?> allowed) {
        String from = s.origin();
        String list = allowed.isEmpty() ? "nothing" : String.join(", ", allowed.stream().map(Object::toString).toList());
        throw RbisException.of("CapabilityError", "This script may not " + what + " (" + from + " allows " + kind + ": " + list + ").").error
                .hint(from.startsWith("the command line")
                        ? "Allow it with --allow-" + kind + (kind.equals("env") ? "" : "=...") + " if you trust this script to."
                        : from.startsWith("app ") ? "An app reaches the world only through its platforms: add a function to one."
                        : from.startsWith("platform ") ? "Add it to the platform's settings: " + from + "(" + kind + ": [...])."
                        : from.startsWith("with env") ? "Add the program to env(packages: [...]) or env(run: [...])."
                        : "Add it to caps(" + kind + ": [...]) if this block needs it.")
                .raise();
    }

    static Path realOrNull(Path p) {
        try {
            Path probe = p;
            List<Path> missing = new ArrayList<>();
            while (probe != null && !Files.exists(probe)) { // for a new file, its nearest existing folder decides
                missing.add(0, probe.getFileName());
                probe = probe.getParent();
            }
            if (probe == null) return null;
            Path real = probe.toRealPath();
            for (Path m : missing) real = real.resolve(m);
            return real;
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------------------------------------- making sets

    /** caps(read: [...], write: [...], run: [...], net: [...], env: [...]): anything not named allows nothing. */
    public static Set of(Interpreter in, java.util.Map<String, Object> named, String origin) {
        for (String k : named.keySet()) {
            if (!List.of("read", "write", "run", "net", "env", "native").contains(k)) {
                throw RbisException.of("ValueError", "caps() knows read, write, run, net, env and native, not " + k + ".");
            }
        }
        return new Set(paths(in, named.get("read")), paths(in, named.get("write")), names(named.get("run")),
                names(named.get("net")), names(named.get("env")), Values.truthy(named.get("native")), origin);
    }

    private static boolean isAll(Object v) {
        return v instanceof Sym s && s.name.equals("all") || Boolean.TRUE.equals(v);
    }

    private static List<Path> paths(Interpreter in, Object v) {
        if (isAll(v)) return null;
        List<Path> out = new ArrayList<>();
        if (v == null || Boolean.FALSE.equals(v) || v instanceof Sym s && s.name.equals("none")) return out;
        for (Object o : v instanceof List<?> l ? l : List.of(v)) out.add(Fs.path(in, o));
        return List.copyOf(out);
    }

    private static List<String> names(Object v) {
        if (isAll(v)) return null;
        List<String> out = new ArrayList<>();
        if (v == null || Boolean.FALSE.equals(v) || v instanceof Sym s && s.name.equals("none")) return out;
        for (Object o : v instanceof List<?> l ? l : List.of(v)) out.add(o instanceof Sym s ? s.name : Values.str(o));
        return List.copyOf(out);
    }

    /** --allow-read=a,b style lists from the command line ({@code null}: the flag wasn't given, so nothing). */
    public static List<Path> cliPaths(String list) {
        if (list == null) return List.of();
        if (list.isEmpty()) return null;
        List<Path> out = new ArrayList<>();
        for (String s : list.split(",")) {
            if (s.isBlank()) continue;
            String t = s.strip();
            if (t.equals("~") || t.startsWith("~/")) t = System.getProperty("user.home") + t.substring(1);
            out.add(Path.of(t));
        }
        return List.copyOf(out);
    }

    public static List<String> cliNames(String list) {
        if (list == null) return List.of();
        if (list.isEmpty()) return null;
        List<String> out = new ArrayList<>();
        for (String s : list.split(",")) if (!s.isBlank()) out.add(s.strip());
        return List.copyOf(out);
    }
}
