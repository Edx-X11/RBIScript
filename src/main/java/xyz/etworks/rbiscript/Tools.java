package xyz.etworks.rbiscript;

import xyz.etworks.rbiscript.runtime.Interpreter;
import xyz.etworks.rbiscript.runtime.RError;
import xyz.etworks.rbiscript.runtime.RModule;
import xyz.etworks.rbiscript.runtime.Shell;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/** The helper commands: rbis new, rbis watch, rbis explain and rbis doctor. */
final class Tools {
    private Tools() {
    }

    private static String c(boolean color, String hex, String s) {
        if (!color) return s;
        int r = Integer.parseInt(hex.substring(1, 3), 16), g = Integer.parseInt(hex.substring(3, 5), 16), b = Integer.parseInt(hex.substring(5, 7), 16);
        return "\u001b[38;2;" + r + ";" + g + ";" + b + "m" + s + "\u001b[39m";
    }

    // ============================================================================================== rbis new

    static final Map<String, String> TEMPLATES = new LinkedHashMap<>();

    static {
        TEMPLATES.put("tool", "a command-line tool with options, tests and a README");
        TEMPLATES.put("service", "a background service that runs on a timer");
        TEMPLATES.put("app", "a small window app (a SwiftUI-style view)");
        TEMPLATES.put("setup", "a machine setup script: packages, AUR, settings");
    }

    /** rbis new NAME [--template tool|service|app|setup]: a folder with a working script, tests and a README. */
    static int newProject(List<String> args, PrintStream out, PrintStream err, boolean color) {
        String template = "tool";
        String name = null;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if ((a.equals("--template") || a.equals("-t")) && i + 1 < args.size()) template = args.get(++i);
            else if (a.startsWith("--template=")) template = a.substring(11);
            else if (name == null) name = a;
        }
        if (name == null) {
            err.println("usage: rbis new NAME [--template tool|service|app|setup]");
            for (var e : TEMPLATES.entrySet()) err.println("  " + e.getKey() + "  " + e.getValue());
            return 2;
        }
        if (!TEMPLATES.containsKey(template)) {
            err.println("rbis new: there's no " + template + " template; there's " + String.join(", ", TEMPLATES.keySet()) + ".");
            return 2;
        }
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
            err.println("rbis new: a project name is letters, digits, '.', '_' and '-' (like my-tool).");
            return 2;
        }
        Path dir = Path.of(name);
        if (Files.exists(dir)) {
            err.println("rbis new: " + dir.toAbsolutePath() + " already exists; pick another name.");
            return 1;
        }
        String id = name.replaceAll("[^A-Za-z0-9]+", "_").toLowerCase(Locale.ROOT);
        String type = id.substring(0, 1).toUpperCase(Locale.ROOT) + id.substring(1).replaceAll("_(.)", "$1");
        Map<String, String> files = new LinkedHashMap<>();
        switch (template) {
            case "service" -> {
                files.put("main.rbis", """
                        #!/usr/bin/env rbis
                        // %s: a background service. Try it here with `rbis main.rbis`; install it with
                        // `rbis service install main.rbis` (`rbis service show main.rbis` shows what that writes).
                        import rbi.rose

                        fn check(): String {
                            let line = (`df -P /`.out or { "" }).lines().last() ?? ""
                            let parts = line.split()
                            let used = parts.len() > 4 ? parts[4].trim_end("%%").to_int() ?? 0 : 0
                            return used >= 90 ? "disk nearly full: {used}%%" : "disk fine: {used}%%"
                        }

                        service %s(start: every(30.min), restart: :on_failure) {
                            print(time.now(), check())
                        }
                        """.formatted(name, type));
                files.put("main_test.rbis", """
                        import "main.rbis" as svc

                        test "check says something" {
                            assert svc.check().starts_with("disk")
                        }
                        """);
            }
            case "app" -> {
                files.put("main.rbis", """
                        #!/usr/bin/env rbis
                        // %s: a small window app. `rbis main.rbis` opens it; `rbis main.rbis --picture` draws main.png.
                        view %s {
                            state count = 0
                            state night = true
                            body {
                                VStack {
                                    Text("%s").bold()
                                    Text("Clicked {count} times")
                                    HStack {
                                        Button("Add one") { count += 1 }
                                        Button("Reset") { count = 0 }
                                    }
                                    Toggle("Night mode", night) { |on| night = on }
                                }
                            }
                        }

                        fn main(args: List<String>) {
                            let app = %s()
                            if args.contains("--picture") {
                                print(app.snapshot("main.png"))
                                return
                            }
                            try {
                                app.show(title: "%s", width: 360, height: 240)
                            } catch (UnsupportedError e) {          // no screen (SSH, a container): draw it instead
                                print("no screen here, so it's drawn to", app.snapshot("main.png").path)
                            }
                        }
                        """.formatted(name, type, name, type, name));
                files.put("main_test.rbis", """
                        import "main.rbis" as ui

                        test "the app starts at zero, and the button counts" {
                            let app = ui.%s()
                            assert app.count == 0
                            app.press("Add one")
                            assert app.count == 1
                        }
                        """.formatted(type));
            }
            case "setup" -> {
                files.put("main.rbis", """
                        #!/usr/bin/env rbis
                        // %s: set a machine up. Try it safely first: `rbis --dry-run main.rbis`
                        import rbi.rose

                        let packages = ["git", "curl", "htop"]
                        let aur = []                      // e.g. ["alcom-bin"]; needs paru or yay

                        print(rose.pink("installing {packages.len()} packages with {pkg.manager()}"))
                        pkg.install(packages)
                        if aur.len() > 0 { pkg.install(aur, aur: true) }

                        let gpu = hw.gpu()
                        print("graphics: {gpu?.name ?? "none found"}")
                        print(rose.green("done ✿"))
                        """.formatted(name));
            }
            default -> {
                files.put("main.rbis", """
                        #!/usr/bin/env rbis
                        // %s: describe what it does here.
                        //   rbis main.rbis NAME        say hello to NAME
                        //   rbis main.rbis --shout     louder
                        import rbi.rose

                        fn greeting(name: String, shout: Bool = false): String {
                            let text = "Hello, {name}!"
                            return shout ? text.upper() : text
                        }

                        fn main(args: List<String>) {
                            let name = args.find(a => !a.starts_with("--")) ?? sys.user
                            print(rose.pink(greeting(name, shout: args.contains("--shout"))))
                        }
                        """.formatted(name));
                files.put("main_test.rbis", """
                        import "main.rbis" as tool

                        test "greets by name" {
                            assert tool.greeting("Rbi") == "Hello, Rbi!"
                        }

                        test "shouts when asked" {
                            assert tool.greeting("Rbi", shout: true) == "HELLO, RBI!"
                        }

                        fuzz "always says hello" (name: String) {
                            assert tool.greeting(name).starts_with("Hello, ")
                        }
                        """);
            }
        }
        files.put("README.md", """
                # %s

                %s, written in [RBIScript](https://script.etworks.xyz/).

                ```sh
                rbis main.rbis          # run it
                rbis test               # run its tests
                rbis watch main.rbis    # run it again every time you save
                ```
                """.formatted(name, TEMPLATES.get(template).substring(0, 1).toUpperCase(Locale.ROOT) + TEMPLATES.get(template).substring(1)));
        files.put(".gitignore", "*.png\n*.tmp-rbis\n.rbis/\n");
        try {
            Files.createDirectories(dir);
            for (var e : files.entrySet()) Files.writeString(dir.resolve(e.getKey()), e.getValue(), StandardCharsets.UTF_8);
            dir.resolve("main.rbis").toFile().setExecutable(true);
        } catch (IOException e) {
            err.println("rbis new: couldn't write " + dir + ": " + e.getMessage());
            return 1;
        }
        out.println(c(color, "#e7a3ad", "✿ made " + name + "/") + " from the " + template + " template");
        for (String f : files.keySet()) out.println("  " + f);
        out.println();
        out.println("next:  cd " + name + "  ·  rbis main.rbis  ·  rbis test");
        return 0;
    }

    // ============================================================================================== rbis watch

    /** rbis watch FILE [ARGS]: runs the file, then again every time a .rbis file next to it is saved. */
    static int watch(List<String> args, PrintStream out, PrintStream err, boolean color) {
        if (args.isEmpty()) {
            err.println("usage: rbis watch FILE.rbis [ARGS...]");
            return 2;
        }
        Path file = Path.of(args.get(0)).toAbsolutePath();
        if (!Files.isRegularFile(file)) {
            err.println("rbis watch: no such file: " + file);
            return 2;
        }
        Path dir = file.getParent();
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String jar;
        try {
            jar = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (Exception e) {
            err.println("rbis watch: can't find rbis.jar");
            return 1;
        }
        out.println(c(color, "#9e8c99", "watching " + dir + " (Ctrl+C to stop)"));
        try (var ws = dir.getFileSystem().newWatchService()) {
            dir.register(ws, java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE);
            Process running = null;
            boolean rerun = true;
            while (true) {
                if (rerun) {
                    if (running != null && running.isAlive()) {
                        running.destroy();
                        running.waitFor();
                    }
                    out.println(c(color, "#e7a3ad", "── " + java.time.LocalTime.now().withNano(0) + "  rbis " + String.join(" ", args)));
                    List<String> cmd = new ArrayList<>(List.of(javaBin, "-Xss64m", "--enable-native-access=ALL-UNNAMED", "-jar", jar));
                    if (!color) cmd.add("--no-color");
                    else cmd.add("--color");
                    cmd.add(file.toString());
                    cmd.addAll(args.subList(1, args.size()));
                    running = new ProcessBuilder(cmd).inheritIO().start();
                    rerun = false;
                }
                var key = ws.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (key == null) continue;
                for (var ev : key.pollEvents()) {
                    if (ev.context() instanceof Path p && p.toString().endsWith(".rbis")) rerun = true;
                }
                key.reset();
                if (rerun) Thread.sleep(120); // editors save in steps; wait for the last one
            }
        } catch (IOException | InterruptedException e) {
            err.println("rbis watch: " + e.getMessage());
            return 1;
        }
    }

    // ============================================================================================== rbis explain

    static final Map<String, String[]> ERRORS = new LinkedHashMap<>();

    static {
        ERRORS.put("SyntaxError", new String[]{"The code can't be read: a missing } or ), a stray character, a keyword in the wrong place.",
                "Look at the caret, and just above it: a block opened earlier and never closed is often to blame. `rbis check` finds these without running anything."});
        ERRORS.put("NameError", new String[]{"A name that doesn't exist here: a variable, function, field or module member.",
                "Usually a typo (the hint suggests the closest name), or something declared further down or inside another block."});
        ERRORS.put("TypeError", new String[]{"A value of the wrong kind: adding text to a number, calling something that isn't a function, changing a let.",
                "Check what the value really is with print(typeof(x)); convert with .to_int(), .to_string() or `as`."});
        ERRORS.put("ValueError", new String[]{"The right kind of value, but not one that works: \"12a\".to_int(), a port of 70000, an empty list where one is needed.",
                "The message says which value; check where it came from."});
        ERRORS.put("IOError", new String[]{"A file or folder problem: permissions, a full disk, a path that's a folder.", "FileNotFound is the most common kind."});
        ERRORS.put("FileNotFound", new String[]{"The file or folder isn't there.", "Paths are relative to where you ran rbis; sys.script().parent is the script's own folder."});
        ERRORS.put("ShellError", new String[]{"A $ command failed (exited with a code other than 0), so the script stopped there.",
                "Add or { ... } to carry on (`$ cmd or { print(\"skipped\") }`), or use backticks and look at .ok and .code."});
        ERRORS.put("HttpError", new String[]{"The network failed, or a reply wasn't 2xx when check: true was given.", "Look at .status; net.online() says whether there's a connection."});
        ERRORS.put("CapabilityError", new String[]{"The script tried something its limits don't allow (--sandbox, --allow-..., with caps, an app, env pure).",
                "The message names what was refused and what is allowed; the hint says which flag or caps(...) key would allow it."});
        ERRORS.put("EnvError", new String[]{"A with env(...) block needs a program that isn't installed.", "Install it, or use env(install: true)."});
        ERRORS.put("UnsafeError", new String[]{"Raw memory, a C function or asm! was used outside unsafe { }.", "Wrap that part in unsafe { }."});
        ERRORS.put("MemoryError", new String[]{"A pointer at memory rbis doesn't know: past the end of a block, after mem.free, or a hardware address.",
                "rbis only reads and writes memory it allocated or that you marked with mem.view(ptr, bytes)."});
        ERRORS.put("NativeError", new String[]{"A C library or function couldn't be found or called.", "Check the library name (\"c\", \"m\", a file name or a path) and the function's spelling."});
        ERRORS.put("AsmError", new String[]{"asm! code that rbis's assembler can't or won't assemble.",
                "The message says which line and why; asm.bytes(code) shows the machine code for code that assembles."});
        ERRORS.put("DialectError", new String[]{"A line in a #[ ] block doesn't fit any phrase of its dialect.", "The message names the closest phrase and what it wanted; Name.phrases() lists them all."});
        ERRORS.put("AssertError", new String[]{"An assert failed.", "The message shows the code, and both sides of a comparison."});
        ERRORS.put("AIError", new String[]{"The ai module couldn't get an answer: no key, a refused key, a rate limit, no model.", "The message says what to fix; ai.status() shows the settings."});
        ERRORS.put("StateError", new String[]{"A @persist value or grain couldn't be saved or loaded.", "Check that ~/.rbis/state (or RBIS_STATE_DIR) can be written."});
    }

    /** rbis explain WORD: an error type, a keyword, a module or a built-in function. */
    static int explain(List<String> args, PrintStream out, PrintStream err, boolean color) {
        if (args.isEmpty()) {
            err.println("usage: rbis explain WORD   (an error like ShellError, a keyword like match, a module like fs)");
            return 2;
        }
        String w = args.get(0);
        boolean found = false;
        for (var e : ERRORS.entrySet()) {
            if (e.getKey().equalsIgnoreCase(w)) {
                out.println(c(color, "#e7a3ad", e.getKey()) + c(color, "#9e8c99", "  (an error" + parentOf(e.getKey()) + ")"));
                out.println("  " + e.getValue()[0]);
                out.println("  " + c(color, "#8fd6a5", "what to do: ") + e.getValue()[1]);
                found = true;
            }
        }
        String kw = xyz.etworks.rbiscript.lsp.LanguageServer.keywordDoc(w);
        if (kw != null) {
            if (found) out.println();
            out.println(c(color, "#e7a3ad", w) + c(color, "#9e8c99", "  (a keyword)"));
            out.println("  " + kw.replace("`", ""));
            found = true;
        }
        Interpreter in = new Interpreter(new PrintStream(java.io.OutputStream.nullOutputStream()), err, false);
        var b = ERRORS.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(w)) ? null : in.globals.find(w); // errors are explained above
        if (b != null) {
            if (found) out.println();
            if (b.value instanceof RModule m) {
                out.println(c(color, "#e7a3ad", w) + c(color, "#9e8c99", "  (a module: " + m.about + ")"));
                out.println("  " + String.join("  ", new TreeSet<>(m.members.keySet())).replace("__call", "(callable)"));
            } else {
                out.println(c(color, "#e7a3ad", w) + c(color, "#9e8c99", "  (a built-in " + xyz.etworks.rbiscript.runtime.Values.typeName(b.value).toLowerCase(Locale.ROOT) + ")"));
            }
            found = true;
        }
        if (!found) {
            err.println("rbis explain: nothing called " + w + ". Try an error (ShellError), a keyword (match) or a module (fs).");
            return 1;
        }
        out.println();
        out.println(c(color, "#9e8c99", "more: https://script.etworks.xyz/  (search for " + w + ")"));
        return 0;
    }

    private static String parentOf(String kind) {
        String p = RError.PARENTS.get(kind);
        return p == null || p.equals("Error") ? "" : ", a kind of " + p;
    }

    // ============================================================================================== rbis doctor

    /** rbis doctor: is everything set up? Java, PATH, the launcher, package manager, editor, native code, eBPF. */
    static int doctor(PrintStream out, PrintStream err, boolean color) {
        int problems = 0;
        List<String[]> rows = new ArrayList<>(); // {mark, what, detail}
        int javaVersion = Runtime.version().feature();
        rows.add(row(javaVersion >= 21, "Java " + javaVersion, javaVersion >= 21 ? System.getProperty("java.home") : "rbis needs Java 21 or newer"));
        if (javaVersion < 21) problems++;
        String onPath = Shell.which("rbis");
        rows.add(row(onPath != null, "rbis on PATH", onPath != null ? onPath : "not found: add ~/.rbis/bin (or where rbis is) to PATH"));
        if (onPath == null) problems++;
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String mgr = null;
        for (String m : List.of("pacman", "apt-get", "dnf", "zypper", "apk", "brew", "winget")) {
            if (Shell.which(m) != null) {
                mgr = m.equals("apt-get") ? "apt" : m;
                break;
            }
        }
        rows.add(row(mgr != null, "package manager", mgr != null ? mgr + (Shell.which("paru") != null ? " + paru" : Shell.which("yay") != null ? " + yay" : "")
                : "none found: pkg.install won't work"));
        rows.add(info("editor", Shell.which("code") != null ? "VS Code found: install the RBIScript extension (.vsix from the releases page)"
                : "any LSP editor can run `rbis lsp` (see Getting Started)"));
        String asm = xyz.etworks.rbiscript.runtime.Ffi.machineCodeProblem();
        rows.add(asm == null ? row(true, "asm!", "x86-64 code can run here") : info("asm!", asm + " (asm.bytes still works)"));
        boolean linux = os.contains("linux");
        String bpf = Shell.which("bpftrace");
        rows.add(!linux ? info("kernel hooks", "eBPF is Linux only") : bpf != null ? row(true, "kernel hooks", "bpftrace at " + bpf + " (hooks need root)")
                : info("kernel hooks", "install bpftrace to use @kernel_hook"));
        Path state = Path.of(System.getenv().getOrDefault("RBIS_STATE_DIR", System.getProperty("user.home") + "/.rbis/state"));
        boolean writable = Files.isDirectory(state) ? Files.isWritable(state) : Files.isWritable(state.getParent() == null ? state : existing(state));
        rows.add(row(writable, "@persist store", state + (writable ? "" : " can't be written")));
        if (!writable) problems++;
        String term = System.getenv("TERM");
        rows.add(info("colour", System.getenv("NO_COLOR") != null ? "off (NO_COLOR is set)" : color ? "on" : "off (not a terminal, or --no-color)"));
        out.println(c(color, "#e7a3ad", "rbis doctor") + c(color, "#9e8c99", "  RBIScript " + Version.VERSION + " on " + System.getProperty("os.name")
                + " " + System.getProperty("os.arch") + (term != null ? ", TERM=" + term : "")));
        for (String[] r : rows) {
            String mark = r[0].equals("ok") ? c(color, "#8fd6a5", "✓") : r[0].equals("bad") ? c(color, "#ec7a98", "✗") : c(color, "#8cb0e8", "·");
            out.println("  " + mark + " " + String.format("%-16s", r[1]) + c(color, "#9e8c99", r[2]));
        }
        out.println(problems == 0 ? c(color, "#8fd6a5", "all good ✿") : c(color, "#f0a359", problems + " thing(s) to fix above"));
        return problems == 0 ? 0 : 1;
    }

    private static Path existing(Path p) {
        Path q = p;
        while (q != null && !Files.exists(q)) q = q.getParent();
        return q == null ? Path.of(".") : q;
    }

    private static String[] row(boolean ok, String what, String detail) {
        return new String[]{ok ? "ok" : "bad", what, detail};
    }

    private static String[] info(String what, String detail) {
        return new String[]{"info", what, detail};
    }
}
