package xyz.etworks.rbiscript;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Parser;
import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.SyntaxError;
import xyz.etworks.rbiscript.runtime.Builtins;
import xyz.etworks.rbiscript.runtime.Env;
import xyz.etworks.rbiscript.runtime.ErrorPrinter;
import xyz.etworks.rbiscript.runtime.Interpreter;
import xyz.etworks.rbiscript.runtime.RbisException;
import xyz.etworks.rbiscript.runtime.Values;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeSet;

/** The interactive prompt: type code, see results. Unfinished blocks continue on the next line. */
final class Repl {

    private final Interpreter in;
    private Env env;

    Repl(PrintStream out, PrintStream err, boolean color) {
        this.in = new Interpreter(out, err, color);
        this.env = new Env(in.globals);
    }

    int run() {
        PrintStream out = in.out;
        out.println(in.colour("#e7a3ad", "RBIScript " + Version.VERSION) + in.colour("#9e8c99", "  ·  :help for help, :quit to leave"));
        java.nio.charset.Charset cs = Main.outputCharset("stdin.encoding");
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, cs));
        StringBuilder chunk = new StringBuilder();
        int n = 0;
        while (true) {
            out.print(chunk.isEmpty() ? in.colour("#e7a3ad", "rbis› ") : in.colour("#9e8c99", "  ... "));
            out.flush();             // the prompt must show before readLine blocks (Windows terminals buffer it)
            System.out.flush();
            String line;
            try {
                line = reader.readLine();
            } catch (IOException e) {
                return 1;
            }
            if (line == null) {
                out.println();
                return 0;
            }
            if (chunk.isEmpty() && line.strip().startsWith(":")) {
                if (!command(line.strip())) return 0;
                continue;
            }
            chunk.append(line).append('\n');
            if (unfinished(chunk.toString())) continue;
            String code = chunk.toString();
            chunk.setLength(0);
            if (code.isBlank()) continue;
            eval(code, "<repl:" + (++n) + ">");
        }
    }

    private void eval(String code, String name) {
        try {
            Source src = new Source(name, null, code);
            Node.Block program = Parser.parse(src);
            Object v = in.runIn(program, env, "<repl>", src);
            in.waitForTimers();
            if (!program.stmts().isEmpty()) {
                Node last = program.stmts().get(program.stmts().size() - 1);
                boolean show = last instanceof Node.ExprStmt es && !(es.e() instanceof Node.Assign) && !(es.e() instanceof Node.Send);
                if (show && v != null) in.out.println(in.colour("#f3c1c9", Values.repr(v)));
            }
        } catch (SyntaxError e) {
            in.err.println(ErrorPrinter.format(in, e));
        } catch (RbisException e) {
            ErrorPrinter.print(in, e.error, null);
        } catch (Builtins.ExitSignal e) {
            System.exit(e.code);
        }
    }

    /** True while brackets are open or the last line ends with something that needs more. */
    static boolean unfinished(String code) {
        int depth = 0;
        boolean inStr = false;
        char q = 0;
        boolean triple = false;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (inStr) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (triple && code.startsWith("\"\"\"", i)) {
                    inStr = false;
                    i += 2;
                } else if (!triple && c == q) {
                    inStr = false;
                }
                continue;
            }
            if (code.startsWith("//", i)) {
                while (i < code.length() && code.charAt(i) != '\n') i++;
                continue;
            }
            if (code.startsWith("\"\"\"", i)) {
                inStr = true;
                triple = true;
                i += 2;
                continue;
            }
            if (c == '"' || c == '\'' || c == '`') {
                inStr = true;
                triple = false;
                q = c;
                continue;
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            if (c == ')' || c == ']' || c == '}') depth--;
        }
        if (inStr && triple) return true;
        if (depth > 0) return true;
        String t = code.stripTrailing();
        return t.endsWith("\\") || t.endsWith("=>") || t.endsWith(",") || t.endsWith("=") && !t.endsWith("==");
    }

    private boolean command(String cmd) {
        String[] parts = cmd.split("\\s+", 2);
        switch (parts[0]) {
            case ":quit", ":q", ":exit" -> {
                return false;
            }
            case ":help", ":h" -> in.out.println("""
                    Type RBIScript and press Enter. Blocks that aren't finished continue on the next line.
                      :vars          names you have defined
                      :load FILE     run a file here, keeping its names
                      :doc NAME      what a keyword, error, module or function is
                      :time CODE     run CODE and say how long it took
                      :reset         forget everything you defined
                      :clear         clear the screen
                      :quit          leave (or Ctrl+D)
                    Try:  print(rose.pink("hello"))   ·   [x * x for x in 1..5]   ·   `uname -r`.out""");
            case ":vars" -> in.out.println(String.join("  ", new TreeSet<>(env.vars.keySet())));
            case ":doc" -> {
                String w = parts.length > 1 ? parts[1].strip() : "";
                var b = env.find(w);
                if (b != null && b.value instanceof xyz.etworks.rbiscript.runtime.RFunction f) {
                    StringBuilder sig = new StringBuilder("fn " + f.name + "(");
                    for (int i = 0; i < f.params.size(); i++) {
                        var p = f.params.get(i);
                        sig.append(i > 0 ? ", " : "").append(p.name()).append(p.type() == null ? "" : ": " + p.type());
                    }
                    in.out.println(in.colour("#f3c1c9", sig.append(")").append(f.ret == null ? "" : ": " + f.ret).toString()));
                } else {
                    Tools.explain(java.util.List.of(w.isEmpty() ? "?" : w), in.out, in.out, in.color);
                }
            }
            case ":time" -> {
                String code = parts.length > 1 ? parts[1] : "";
                long t0 = System.nanoTime();
                eval(code, "<repl:time>");
                double ms = (System.nanoTime() - t0) / 1e6;
                in.out.println(in.colour("#9e8c99", String.format("took %.2f ms", ms)));
            }
            case ":reset" -> {
                env = new Env(in.globals);
                in.out.println("Forgotten.");
            }
            case ":clear" -> in.out.print("\u001b[2J\u001b[H");
            case ":load" -> {
                if (parts.length < 2) {
                    in.out.println(":load needs a file.");
                    break;
                }
                try {
                    Path p = Path.of(parts[1].strip());
                    String text = Files.readString(p, StandardCharsets.UTF_8);
                    Source src = new Source(p.getFileName().toString(), p.toAbsolutePath(), text);
                    in.runIn(Parser.parse(src), env, "<load>", src);
                } catch (IOException e) {
                    in.err.println("Can't read " + parts[1] + ": " + e.getMessage());
                } catch (SyntaxError e) {
                    in.err.println(ErrorPrinter.format(in, e));
                } catch (RbisException e) {
                    ErrorPrinter.print(in, e.error, null);
                }
            }
            default -> in.out.println("Unknown command " + parts[0] + ". Try :help");
        }
        return true;
    }
}
