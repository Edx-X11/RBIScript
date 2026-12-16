package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tcl/Expect-style automation of interactive commands. The steps run in order: each waits for its text (or a
 * {@code regex("...")}) to appear in the command's output, then sends an answer or runs code. The output is shown
 * live. When the steps are done the command's input is closed and the block waits for it to finish; a non-zero
 * exit is a ShellError, like {@code $}.
 *
 * <p>Commands that insist on a real terminal (some password prompts) don't read answers from a pipe; for those, use
 * the tool's own non-interactive flags.
 */
final class Expecter {

    private Expecter() {
    }

    static Object run(Interpreter in, Node.Expect x, Env env) {
        String cmd = x.command() != null ? in.buildCommand(x.command(), env) : Values.str(in.eval(x.commandExpr(), env));
        long timeoutMs = x.timeout() == null ? 30_000 : Interpreter.toMillis(in.eval(x.timeout(), env));
        List<Object[]> steps = new ArrayList<>(); // {Pattern, Node send, Node action}
        for (Node.ExpectRule r : x.rules()) {
            Object pat = in.eval(r.pattern(), env);
            Pattern p = pat instanceof RTable t && t.get("__regex") instanceof String re ? Pattern.compile(re)
                    : Pattern.compile(Pattern.quote(Values.str(pat)));
            steps.add(new Object[]{p, r.send(), r.action(), Values.str(pat)});
        }
        StringBuffer seen = new StringBuffer();
        Process proc;
        try {
            ProcessBuilder pb = new ProcessBuilder(Shell.launcherFor(cmd)).directory(in.cwd.toFile()).redirectErrorStream(true);
            pb.environment().putAll(in.envOverrides);
            proc = pb.start();
        } catch (IOException e) {
            throw RbisException.of("ShellError", "Couldn't start: " + cmd + " (" + e.getMessage() + ")");
        }
        Process p = proc;
        Thread reader = Thread.ofVirtual().start(() -> {
            try (InputStream is = p.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) {
                    String chunk = new String(buf, 0, n, StandardCharsets.UTF_8);
                    synchronized (seen) {
                        seen.append(chunk);
                        seen.notifyAll();
                    }
                    in.out.print(chunk);
                    in.out.flush();
                }
            } catch (IOException ignored) {
                // process ended
            }
            synchronized (seen) {
                seen.notifyAll();
            }
        });
        int cursor = 0;
        OutputStream stdin = proc.getOutputStream();
        try {
            for (Object[] step : steps) {
                Pattern pat = (Pattern) step[0];
                long deadline = System.currentTimeMillis() + timeoutMs;
                int found = -1;
                while (found < 0) {
                    int from = cursor;
                    found = Gil.blocking(() -> {
                        synchronized (seen) {
                            Matcher m = pat.matcher(seen);
                            if (m.find(Math.min(from, seen.length()))) return m.end();
                            try {
                                seen.wait(50);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            return -1;
                        }
                    });
                    if (found < 0 && (System.currentTimeMillis() > deadline || (!p.isAlive() && !reader.isAlive()))) {
                        proc.destroy();
                        throw RbisException.of("TimeoutError", "expect: never saw \"" + step[3] + "\" from " + cmd)
                                .error.hint(p.isAlive() ? "Raise the wait with: expect $ cmd timeout 60.sec { ... }" : "The command ended first.").raise();
                    }
                }
                cursor = found;
                if (step[1] != null) {
                    String text = Values.str(in.eval((Node) step[1], env));
                    stdin.write(text.getBytes(StandardCharsets.UTF_8));
                    stdin.flush();
                } else if (step[2] != null) {
                    Node action = (Node) step[2];
                    if (action instanceof Node.Block b) in.execStatements(b.stmts(), new Env(env));
                    else in.eval(action, env);
                }
            }
            stdin.close();
            int code = Gil.blocking(() -> {
                try {
                    return p.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return -1;
                }
            });
            Gil.blocking(() -> {
                try {
                    reader.join(2000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            if (code != 0) throw Shell.failure(cmd, code, seen.toString(), "");
            return new ShellResult(cmd, seen.toString(), "", code);
        } catch (IOException e) {
            proc.destroy();
            throw RbisException.of("ShellError", "expect: the command stopped reading input (" + e.getMessage() + ").");
        }
    }
}
