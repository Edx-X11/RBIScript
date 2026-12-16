package xyz.etworks.rbiscript;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Parser;
import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.SyntaxError;
import xyz.etworks.rbiscript.runtime.Builtins;
import xyz.etworks.rbiscript.runtime.ErrorPrinter;
import xyz.etworks.rbiscript.runtime.Interpreter;
import xyz.etworks.rbiscript.runtime.RbisException;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The {@code rbis} command. */
public final class Main {

    static final String HELP = """
            RBIScript %s, the RBIndustries scripting language

            usage:
              rbis                       start the interactive prompt (REPL)
              rbis FILE.rbis [ARGS...]   run a script (ARGS are in sys.args)
              rbis -e "CODE"             run a line of code
              rbis - [ARGS...]           run a script read from stdin
              rbis lsp                   the language server editors talk to (completion, errors, hover)
              rbis service ...           install a script's service blocks as real services (rbis service help)
              rbis new NAME [-t KIND]    start a project: tool (default), service, app or setup
              rbis watch FILE [ARGS...]  run a script, and again every time you save
              rbis explain WORD          what an error, keyword or module means (rbis explain ShellError)
              rbis doctor                check that Java, PATH, packages and the rest are set up
              rbis build FILE            compile a bare-metal program (a kernel) to machine code; --help for more
              rbis check FILE...         check files for mistakes without running them
              rbis test [PATH...]        run tests: test blocks, @test functions and .out/.err files
              rbis ast FILE              show how a file is read (for debugging the language)
              rbis version               show the version
              rbis help                  show this help

            options:
              --no-color                 plain output (also NO_COLOR=1 or when output isn't a terminal)
              --dry-run                  print $ commands and package installs instead of running them (RBIS_DRY_RUN=1)
              --sandbox                  let the script touch nothing: no files, commands, network or environment
              --allow-read[=paths]       ...except reading these folders (all of them without =), and likewise
              --allow-write[=paths]        --allow-write, --allow-run[=programs], --allow-net[=hosts] and
              --allow-env[=names]          --allow-env; any --allow-... also means --sandbox for the rest
              --allow-native             ...and C functions (extern) and raw memory, which could step around the rest

            docs: https://script.etworks.xyz   ·   source: https://github.com/Edx-X11/RBIScript
            """;

    private Main() {
    }

    public static void main(String[] argv) {
        System.exit(launch(argv));
    }

    /**
     * Runs rbis with these arguments and gives back the exit code, without ending Java. For tools that carry
     * RBIScript inside them, like {@code rbi script}: they load rbis.jar and call this. System.out and System.err
     * are put back as they were afterwards.
     */
    public static int launch(String... argv) {
        PrintStream oldOut = System.out, oldErr = System.err;
        int[] code = {0};
        // scripts can recurse deeply, so they get a big stack of their own
        Thread t = new Thread(null, () -> code[0] = run(argv), "rbis-main", 1L << 29);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        System.out.flush();
        System.err.flush();
        System.setOut(oldOut);
        System.setErr(oldErr);
        return code[0];
    }

    static int run(String[] argv) {
        List<String> args = new ArrayList<>(List.of(argv));
        boolean color = colourByDefault();
        List<String> rest = new ArrayList<>();
        boolean dryRun = false;
        String service = null, log = null;
        boolean sandbox = false;
        java.util.Map<String, String> allow = new java.util.HashMap<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (rest.isEmpty() && (a.equals("--no-color") || a.equals("--no-colour"))) color = false;
            else if (rest.isEmpty() && a.equals("--color")) color = true;
            else if (rest.isEmpty() && a.equals("--dry-run")) dryRun = true;
            else if (rest.isEmpty() && a.equals("--service") && i + 1 < args.size()) service = args.get(++i);
            else if (rest.isEmpty() && a.equals("--log") && i + 1 < args.size()) log = args.get(++i);
            else if (rest.isEmpty() && a.equals("--sandbox")) sandbox = true;
            else if (rest.isEmpty() && a.equals("--allow-native")) {
                sandbox = true;
                allow.put("native", "");
            } else if (rest.isEmpty() && a.matches("--allow-(read|write|run|net|env)(=.*)?")) {
                sandbox = true;
                String kind = a.substring(8, a.contains("=") ? a.indexOf('=') : a.length());
                allow.put(kind, a.contains("=") ? a.substring(a.indexOf('=') + 1) : "");
                if (a.endsWith("=")) allow.put(kind, null); // --allow-read= : nothing after all
            } else rest.add(a);
        }
        if (sandbox) { // rbis --sandbox / --allow-...: limits for the whole program, every thread
            xyz.etworks.rbiscript.runtime.Caps.limitProcess(new xyz.etworks.rbiscript.runtime.Caps.Set(
                    xyz.etworks.rbiscript.runtime.Caps.cliPaths(allow.get("read")),
                    xyz.etworks.rbiscript.runtime.Caps.cliPaths(allow.get("write")),
                    xyz.etworks.rbiscript.runtime.Caps.cliNames(allow.get("run")),
                    xyz.etworks.rbiscript.runtime.Caps.cliNames(allow.get("net")),
                    xyz.etworks.rbiscript.runtime.Caps.cliNames(allow.get("env")),
                    allow.containsKey("native"),
                    "the command line"));
        }
        PrintStream out = new TerminalStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), outputCharset("stdout.encoding"));
        PrintStream err = new TerminalStream(new java.io.FileOutputStream(java.io.FileDescriptor.err), outputCharset("stderr.encoding"));
        if (log != null) { // a service on Windows or macOS: everything it prints goes to its log file
            try {
                Path lp = Path.of(log);
                if (lp.getParent() != null) Files.createDirectories(lp.getParent());
                out = new PrintStream(new java.io.FileOutputStream(lp.toFile(), true), true, StandardCharsets.UTF_8);
                err = out;
                color = false;
                out.println("── " + java.time.LocalDateTime.now().withNano(0) + "  started " + String.join(" ", rest));
            } catch (IOException e) {
                err.println("rbis: can't open the log " + log + ": " + e.getMessage());
            }
        }
        System.setOut(out);   // anything else that prints (Java's own messages) uses the same encoding
        System.setErr(err);
        // No arguments: the prompt. (Not System.console(): it's null in Git Bash, mintty and some IDE terminals.)
        if (rest.isEmpty()) return new Repl(out, err, color).run();
        String cmd = rest.get(0);
        switch (cmd) {
            case "help", "--help", "-h" -> {
                out.print(HELP.formatted(Version.VERSION));
                return 0;
            }
            case "version", "--version", "-v" -> {
                out.println("rbis " + Version.VERSION + " (Java " + System.getProperty("java.version") + ", " + System.getProperty("os.name") + ")");
                return 0;
            }
            case "repl" -> {
                return new Repl(out, err, color).run();
            }
            case "-" -> { // rbis - : read the script from stdin (cat setup.rbis | rbis -)
                Interpreter in = new Interpreter(out, err, color);
                in.scriptArgs.addAll(rest.subList(1, rest.size()));
                return runStdin(in);
            }
            case "lsp" -> { // the language server, for editors (stdout carries the protocol, so nothing else may print)
                return new xyz.etworks.rbiscript.lsp.LanguageServer(System.in, new java.io.FileOutputStream(java.io.FileDescriptor.out)).run();
            }
            case "service", "services" -> {
                return new xyz.etworks.rbiscript.lib.ServiceCli(out, err, color).run(rest.subList(1, rest.size()));
            }
            case "check" -> {
                return check(rest.subList(1, rest.size()), out, err, color);
            }
            case "test" -> {
                return new TestRunner(out, err, color).run(rest.subList(1, rest.size()));
            }
            case "ast" -> {
                return ast(rest.subList(1, rest.size()), out, err, color);
            }
            case "new" -> {
                return Tools.newProject(rest.subList(1, rest.size()), out, err, color);
            }
            case "watch" -> {
                return Tools.watch(rest.subList(1, rest.size()), out, err, color);
            }
            case "explain" -> {
                return Tools.explain(rest.subList(1, rest.size()), out, err, color);
            }
            case "doctor" -> {
                return Tools.doctor(out, err, color);
            }
            case "build" -> { // bare metal: a kernel for Limine, or a tiny static Linux program
                return xyz.etworks.rbiscript.bare.Build.main(args.subList(1, args.size()));
            }
            case "-e", "eval" -> {
                if (rest.size() < 2) {
                    err.println("rbis -e needs some code, like: rbis -e 'print(1 + 1)'");
                    return 2;
                }
                Interpreter in = new Interpreter(out, err, color);
                if (dryRun) in.envOverrides.put("RBIS_DRY_RUN", "1");
                in.scriptArgs.addAll(rest.subList(2, rest.size()));
                return execute(in, new Source("<-e>", null, rest.get(1)));
            }
            case "run" -> {
                rest.remove(0);
                if (rest.isEmpty()) {
                    err.println("rbis run needs a file, like: rbis run install.rbis");
                    return 2;
                }
            }
            default -> {
            }
        }
        Path file = Path.of(rest.get(0));
        if (!Files.isRegularFile(file)) {
            err.println("rbis: can't find " + file + (cmd.startsWith("-") ? " (unknown option; see rbis help)" : ""));
            return 2;
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            err.println("rbis: can't read " + file + ": " + e.getMessage());
            return 2;
        }
        Interpreter in = new Interpreter(out, err, color);
        if (dryRun) in.envOverrides.put("RBIS_DRY_RUN", "1");
        in.scriptArgs.addAll(rest.subList(1, rest.size()));
        in.serviceName = service;
        int code = execute(in, new Source(file.getFileName().toString(), file.toAbsolutePath(), text));
        if (service != null && !in.serviceRan && code == 0) {
            err.println("rbis: " + file + " has no service called " + service + ".");
            return 1;
        }
        return code;
    }

    /** Runs a program and turns what happens into an exit code (0 ok, 1 error, or exit(n)). */
    static int execute(Interpreter in, Source src) {
        try {
            in.runProgram(src);
            return 0;
        } catch (SyntaxError e) {
            in.err.println(ErrorPrinter.format(in, e));
            return 1;
        } catch (RbisException e) {
            ErrorPrinter.print(in, e.error, null);
            return 1;
        } catch (Builtins.ExitSignal e) {
            return e.code;
        } finally {
            in.out.flush();
            in.shutdown();
        }
    }

    private static int runStdin(Interpreter in) {
        try {
            String text = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
            return execute(in, new Source("<stdin>", null, text));
        } catch (IOException e) {
            in.err.println("rbis: can't read the script from stdin: " + e.getMessage());
            return 2;
        }
    }

    /**
     * Colour when writing to a terminal that shows it: a real console, or (when Java can't tell, as in Git Bash and
     * mintty) a terminal that says what it is. On Windows only terminals known to understand colour codes get them.
     * NO_COLOR turns it off; RBIS_COLOR=1 turns it on.
     */
    static boolean colourByDefault() {
        if (System.getenv("NO_COLOR") != null) return false;
        if ("1".equals(System.getenv("RBIS_COLOR")) || "always".equals(System.getenv("RBIS_COLOR"))) return true;
        String term = System.getenv("TERM");
        if ("dumb".equals(term)) return false;
        boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("win");
        if (windows) {
            return System.getenv("WT_SESSION") != null || System.getenv("TERM_PROGRAM") != null || term != null
                    || "ON".equalsIgnoreCase(System.getenv("ConEmuANSI")) || System.getenv("ANSICON") != null;
        }
        return System.console() != null || (term != null && System.getenv("TERM_PROGRAM") != null);
    }

    /**
     * The encoding to talk to the terminal in. A real Windows console uses its code page (Java reports it as
     * stdout.encoding / stdin.encoding; the rbis.cmd launcher switches it to UTF-8). Everywhere else, including
     * Git Bash, pipes and files, it's UTF-8.
     */
    public static java.nio.charset.Charset outputCharset(String property) {
        boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("win");
        if (windows && System.console() != null) {
            String name = System.getProperty(property);
            if (name == null || name.isBlank()) name = System.getProperty("sun." + property); // older name
            try {
                if (name != null && !name.isBlank()) return java.nio.charset.Charset.forName(name);
            } catch (RuntimeException ignored) {
                // unknown name: fall back to UTF-8
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static int check(List<String> files, PrintStream out, PrintStream err, boolean color) {
        if (files.isEmpty()) {
            err.println("rbis check needs at least one file.");
            return 2;
        }
        Interpreter in = new Interpreter(out, err, color);
        int bad = 0;
        for (String f : files) {
            Path p = Path.of(f);
            try {
                Parser.parse(new Source(p.getFileName().toString(), p.toAbsolutePath(), Files.readString(p, StandardCharsets.UTF_8)));
                out.println(in.colour("#8fd6a5", "✓ ") + f);
            } catch (SyntaxError e) {
                bad++;
                err.println(ErrorPrinter.format(in, e));
            } catch (IOException e) {
                bad++;
                err.println("rbis: can't read " + f + ": " + e.getMessage());
            }
        }
        return bad == 0 ? 0 : 1;
    }

    private static int ast(List<String> files, PrintStream out, PrintStream err, boolean color) {
        Interpreter in = new Interpreter(out, err, color);
        for (String f : files) {
            try {
                Path p = Path.of(f);
                Node.Block b = Parser.parse(new Source(p.getFileName().toString(), p, Files.readString(p, StandardCharsets.UTF_8)));
                for (Node n : b.stmts()) out.println(n);
            } catch (SyntaxError e) {
                err.println(ErrorPrinter.format(in, e));
                return 1;
            } catch (IOException e) {
                err.println("rbis: can't read " + f + ": " + e.getMessage());
                return 2;
            }
        }
        return 0;
    }
}
