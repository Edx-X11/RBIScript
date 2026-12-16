package xyz.etworks.rbiscript;

import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.SyntaxError;
import xyz.etworks.rbiscript.runtime.Builtins;
import xyz.etworks.rbiscript.runtime.CallArgs;
import xyz.etworks.rbiscript.runtime.ErrorPrinter;
import xyz.etworks.rbiscript.runtime.Fuzzer;
import xyz.etworks.rbiscript.runtime.Gil;
import xyz.etworks.rbiscript.runtime.Interpreter;
import xyz.etworks.rbiscript.runtime.RFunction;
import xyz.etworks.rbiscript.runtime.RbisException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * {@code rbis test}: runs every .rbis file it finds. A file passes when it runs without an error and its output
 * matches {@code name.out} (if there is one). With {@code name.err} the file must fail, and every line of the .err
 * file must appear in the error report. Then each {@code test "name" { }} block and {@code @test fn} in it runs.
 * {@code --bench} also runs {@code bench "name" { }} blocks and reports the time per run.
 */
final class TestRunner {

    private final PrintStream out;
    private final PrintStream err;
    private final boolean color;
    private final Interpreter fmt;
    private int passed;
    private int failed;

    TestRunner(PrintStream out, PrintStream err, boolean color) {
        this.out = out;
        this.err = err;
        this.color = color;
        this.fmt = new Interpreter(out, err, color);
    }

    /** fuzz blocks: how many made-up cases each gets, and the seed (null: each block's own, the same every run). */
    private int fuzzCases = 100;
    private Long seed;

    int run(List<String> argv) {
        List<String> args = new ArrayList<>(argv);
        boolean bench = args.remove("--bench");
        for (String opt : List.of("--fuzz", "--seed")) {
            int i = args.indexOf(opt);
            if (i < 0) continue;
            if (i + 1 >= args.size() || !args.get(i + 1).matches("-?\\d+")) {
                err.println("rbis test: " + opt + " needs a number, like " + opt + (opt.equals("--fuzz") ? " 10000" : " 1234"));
                return 2;
            }
            long n = Long.parseLong(args.remove(i + 1));
            args.remove(i);
            if (opt.equals("--fuzz")) fuzzCases = (int) Math.max(1, Math.min(n, 10_000_000));
            else seed = n;
        }
        List<String> paths = new ArrayList<>(args.stream().filter(a -> !a.startsWith("--")).toList());
        if (paths.isEmpty()) paths.add(Files.isDirectory(Path.of("tests")) ? "tests" : ".");
        List<Path> files = new ArrayList<>();
        for (String p : paths) {
            Path path = Path.of(p);
            if (Files.isDirectory(path)) {
                try (Stream<Path> s = Files.walk(path)) {
                    s.filter(f -> f.toString().endsWith(".rbis") && !f.toString().contains("fixtures")).sorted().forEach(files::add);
                } catch (IOException e) {
                    err.println("rbis test: can't read " + p + ": " + e.getMessage());
                    return 2;
                }
            } else if (Files.isRegularFile(path)) {
                files.add(path);
            } else {
                err.println("rbis test: no such file or folder: " + p);
                return 2;
            }
        }
        long t0 = System.nanoTime();
        for (Path f : files) runFile(f, bench);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        String summary = passed + " passed, " + failed + " failed (" + files.size() + " file" + (files.size() == 1 ? "" : "s") + ", " + ms + " ms)";
        out.println();
        out.println(failed == 0 ? fmt.colour("#8fd6a5", "✓ " + summary) : fmt.colour("#ec7a98", "✗ " + summary));
        return failed == 0 ? 0 : 1;
    }

    private void runFile(Path file, boolean bench) {
        String base = file.getFileName().toString().replaceFirst("\\.rbis$", "");
        Path outFile = file.resolveSibling(base + ".out");
        Path errFile = file.resolveSibling(base + ".err");
        Path argsFile = file.resolveSibling(base + ".args");
        ByteArrayOutputStream so = new ByteArrayOutputStream();
        ByteArrayOutputStream se = new ByteArrayOutputStream();
        Interpreter in = new Interpreter(new PrintStream(so, true, StandardCharsets.UTF_8), new PrintStream(se, true, StandardCharsets.UTF_8), false);
        in.cwd = file.toAbsolutePath().getParent();
        in.inheritIO = false;
        String failure = null;
        boolean threw = false;
        try {
            if (Files.exists(argsFile)) in.scriptArgs.addAll(List.of(Files.readString(argsFile).strip().split("\\s+")));
            String text = Files.readString(file, StandardCharsets.UTF_8);
            in.runProgram(new Source(file.getFileName().toString(), file.toAbsolutePath(), text));
        } catch (SyntaxError e) {
            threw = true;
            in.err.println(ErrorPrinter.format(in, e));
        } catch (RbisException e) {
            threw = true;
            ErrorPrinter.print(in, e.error, null);
        } catch (Builtins.ExitSignal e) {
            if (e.code != 0) {
                threw = true;
                in.err.println("exit(" + e.code + ")");
            }
        } catch (IOException e) {
            threw = true;
            failure = "can't read: " + e.getMessage();
        }
        String stdout = norm(so.toString(StandardCharsets.UTF_8));
        String stderr = norm(se.toString(StandardCharsets.UTF_8));
        try {
            if (failure == null && Files.exists(errFile)) {
                if (!threw) failure = "expected an error, but it ran to the end";
                else {
                    for (String want : Files.readAllLines(errFile)) {
                        if (!want.isBlank() && !stderr.contains(want.strip())) {
                            failure = "the error report doesn't contain: " + want.strip() + "\n" + indent(stderr);
                            break;
                        }
                    }
                }
            } else if (failure == null && threw) {
                failure = "it failed:\n" + indent(stderr);
            }
            if (failure == null && Files.exists(outFile)) {
                String want = norm(Files.readString(outFile, StandardCharsets.UTF_8));
                if (!want.equals(stdout)) failure = "the output is different:\n" + diff(want, stdout);
            }
        } catch (IOException e) {
            failure = "can't read the expected output: " + e.getMessage();
        }
        // The file itself is a check when it has expected output, an expected error or no test blocks; otherwise
        // only its tests count (so one passing test reads "1 passed", not 2).
        boolean fileIsCheck = failure != null || Files.exists(outFile) || Files.exists(errFile) || (in.tests.isEmpty() && in.fuzzes.isEmpty());
        if (fileIsCheck) report(file.toString(), failure);
        else out.println(fmt.colour("#9e8c99", "  ") + file);
        if (threw) {
            in.shutdown();
            return;
        }
        for (RFunction t : in.tests) {
            String f = null;
            Gil.enter();
            try {
                in.callFunction(t, CallArgs.of(in));
            } catch (RbisException e) {
                f = e.error.kind + ": " + e.error.message;
            } finally {
                Gil.exit();
            }
            report("  " + file.getFileName() + " › " + t.name, f);
        }
        for (RFunction f : in.fuzzes) {
            long s = seed != null ? seed : (file.getFileName() + "/" + f.name).hashCode() & 0xffffffffL;
            Gil.enter();
            Fuzzer.Result r;
            try {
                r = new Fuzzer(in, f, s).run(fuzzCases);
            } catch (RbisException e) { // a type fuzz can't make values for
                report("  " + file.getFileName() + " › fuzz " + f.name, e.error.kind + ": " + e.error.message
                        + (e.error.hint == null ? "" : "\n" + e.error.hint));
                continue;
            } finally {
                Gil.exit();
            }
            String label = "  " + file.getFileName() + " › fuzz " + f.name;
            if (r.failure() == null) {
                passed++;
                out.println(fmt.colour("#8fd6a5", "✓ ") + label + fmt.colour("#9e8c99", "  (" + r.cases() + " cases)"));
            } else {
                StringBuilder why = new StringBuilder("failed on case " + r.cases() + " with:\n");
                for (int i = 0; i < f.params.size(); i++) {
                    why.append("  ").append(f.params.get(i).name()).append(" = ").append(Fuzzer.show(r.failing().get(i))).append('\n');
                }
                if (r.shrinks() > 0) {
                    why.append("(made smaller from: ");
                    List<String> orig = new ArrayList<>();
                    for (int i = 0; i < f.params.size(); i++) orig.add(f.params.get(i).name() + " = " + Fuzzer.show(r.original().get(i)));
                    String o = String.join(", ", orig);
                    why.append(o.length() > 160 ? o.substring(0, 160) + "…" : o).append(")\n");
                }
                why.append(r.failure().kind).append(": ").append(r.failure().message).append('\n');
                why.append("Run it again with: rbis test ").append(file).append(" --seed ").append(s);
                report(label, why.toString());
            }
        }
        if (bench) {
            for (RFunction b : in.benches) {
                Gil.enter();
                try {
                    long runs = 0;
                    long start = System.nanoTime();
                    while (System.nanoTime() - start < 1_000_000_000L && runs < 1_000_000) {
                        in.callFunction(b, CallArgs.of(in));
                        runs++;
                    }
                    double per = (System.nanoTime() - start) / (double) runs;
                    out.println(fmt.colour("#8cb0e8", "  ⏱ ") + file.getFileName() + " › " + b.name + ": " + human(per) + " per run (" + runs + " runs)");
                } catch (RbisException e) {
                    report("  bench " + b.name, e.error.kind + ": " + e.error.message);
                } finally {
                    Gil.exit();
                }
            }
        }
        in.shutdown();
    }

    private void report(String name, String failure) {
        if (failure == null) {
            passed++;
            out.println(fmt.colour("#8fd6a5", "✓ ") + name);
        } else {
            failed++;
            out.println(fmt.colour("#ec7a98", "✗ ") + name);
            out.println(indent(failure));
        }
    }

    private static String human(double ns) {
        if (ns < 1_000) return Math.round(ns) + " ns";
        if (ns < 1_000_000) return Math.round(ns / 100) / 10.0 + " µs";
        return Math.round(ns / 100_000) / 10.0 + " ms";
    }

    private static String norm(String s) {
        String[] lines = s.replace("\r\n", "\n").split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l.stripTrailing()).append('\n');
        return sb.toString().strip();
    }

    private static String indent(String s) {
        return "    " + s.replace("\n", "\n    ");
    }

    private static String diff(String want, String got) {
        String[] w = want.split("\n", -1), g = got.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.max(w.length, g.length); i++) {
            String a = i < w.length ? w[i] : "<nothing>";
            String b = i < g.length ? g[i] : "<nothing>";
            if (!a.equals(b)) {
                sb.append("line ").append(i + 1).append(":\n  expected: ").append(a).append("\n  got:      ").append(b);
                break;
            }
        }
        return sb.toString();
    }
}
