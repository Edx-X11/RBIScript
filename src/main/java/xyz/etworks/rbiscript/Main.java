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
              rbis check FILE...         check files for mistakes without running them
              rbis test [PATH...]        run tests: test blocks, @test functions and .out/.err files
              rbis ast FILE              show how a file is read (for debugging the language)
              rbis version               show the version
              rbis help                  show this help

            options:
              --no-color                 plain output (also NO_COLOR=1 or when output isn't a terminal)
              --dry-run                  print package commands instead of running them (RBIS_DRY_RUN=1)

            docs: https://script.etworks.xyz   ·   source: https://github.com/Edx-X11/RBIScript
            """;

    private Main() {
    }

    public static void main(String[] argv) {
        int[] code = {0};
        Thread t = new Thread(null, () -> code[0] = run(argv), "rbis-main", 1L << 29);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        System.out.flush();
        System.exit(code[0]);
    }

    static int run(String[] argv) {
        List<String> args = new ArrayList<>(List.of(argv));
        boolean color = System.console() != null && System.getenv("NO_COLOR") == null && !"dumb".equals(System.getenv("TERM"));
        List<String> rest = new ArrayList<>();
        boolean dryRun = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (rest.isEmpty() && (a.equals("--no-color") || a.equals("--no-colour"))) color = false;
            else if (rest.isEmpty() && a.equals("--color")) color = true;
            else if (rest.isEmpty() && a.equals("--dry-run")) dryRun = true;
            else rest.add(a);
        }
        PrintStream out = new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.err), true, StandardCharsets.UTF_8);
        if (rest.isEmpty()) {
            if (System.console() == null) return runStdin(out, err, color);
            return new Repl(out, err, color).run();
        }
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
            case "check" -> {
                return check(rest.subList(1, rest.size()), out, err, color);
            }
            case "test" -> {
                return new TestRunner(out, err, color).run(rest.subList(1, rest.size()));
            }
            case "ast" -> {
                return ast(rest.subList(1, rest.size()), out, err, color);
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
        return execute(in, new Source(file.getFileName().toString(), file.toAbsolutePath(), text));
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

    private static int runStdin(PrintStream out, PrintStream err, boolean color) {
        try {
            String text = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
            return execute(new Interpreter(out, err, color), new Source("<stdin>", null, text));
        } catch (IOException e) {
            err.println("rbis: can't read the script from stdin: " + e.getMessage());
            return 2;
        }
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
