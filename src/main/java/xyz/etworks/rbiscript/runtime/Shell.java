package xyz.etworks.rbiscript.runtime;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs commands for {@code $ cmd}, {@code `cmd`} and the sh module. Commands go through bash (with pipefail) when it
 * is there, otherwise sh, and on Windows without bash, cmd.exe. Values put in with {@code {expr}} are quoted for that
 * shell, and a list becomes several arguments, so spaces and quotes in values can't split or break a command.
 */
public final class Shell {

    public static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win");
    private static String[] launcher;

    private Shell() {
    }

    /** The program that runs command text, worked out once. */
    static synchronized String[] launcher() {
        if (launcher != null) return launcher;
        String bash = which("bash");
        if (bash != null && !(WINDOWS && bash.toLowerCase(Locale.ROOT).contains("system32"))) {
            launcher = new String[]{bash, "-o", "pipefail", "-c"};
        } else if (!WINDOWS && which("sh") != null) {
            launcher = new String[]{"sh", "-c"};
        } else {
            launcher = new String[]{"cmd.exe", "/d", "/s", "/c"};
        }
        return launcher;
    }

    static boolean usesCmd() {
        return launcher()[0].equals("cmd.exe");
    }

    /** One value, quoted for the shell. Lists become several quoted words. */
    public static String quote(Object v) {
        if (v instanceof List<?> l) {
            List<String> words = new ArrayList<>();
            for (Object o : l) words.add(quote(o));
            return String.join(" ", words);
        }
        if (v instanceof Tuple t) return quote(t.items());
        String s = v == null ? "" : Values.str(v);
        if (usesCmd()) {
            if (s.matches("[A-Za-z0-9_./:=@%+,\\\\-]+")) return s;
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        if (s.matches("[A-Za-z0-9_./:=@%+,-]+")) return s;
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** Joins literal text and quoted values into one command line. */
    public static String build(List<Object> partsEvaluated) {
        StringBuilder sb = new StringBuilder();
        char open = 0; // the shell quote we are inside, if any
        for (Object o : partsEvaluated) {
            if (o instanceof Literal lit) {
                sb.append(lit.text);
                for (int i = 0; i < lit.text.length(); i++) {
                    char c = lit.text.charAt(i);
                    if (open == 0 && (c == '\'' || c == '"')) open = c;
                    else if (open == '"' && c == '\\') i++;
                    else if (c == open) open = 0;
                }
            } else if (open == '"') {
                sb.append(inDoubleQuotes(o));
            } else if (open == '\'') {
                sb.append(usesCmd() ? flat(o) : flat(o).replace("'", "'\\''"));
            } else {
                sb.append(quote(o));
            }
        }
        return sb.toString().strip();
    }

    /** A value inside "...": no extra quotes, but nothing in it can end the string or run code. */
    private static String inDoubleQuotes(Object v) {
        String s = flat(v);
        if (usesCmd()) return s.replace("\"", "\"\"");
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("`", "\\`");
    }

    private static String flat(Object v) {
        if (v instanceof List<?> l) {
            List<String> words = new ArrayList<>();
            for (Object o : l) words.add(Values.str(o));
            return String.join(" ", words);
        }
        return v == null ? "" : Values.str(v);
    }

    /** Marks literal command text, as opposed to a value to quote. */
    public record Literal(String text) {
    }

    /** Runs with output shown live; returns the exit code. */
    public static int runLive(String command, Path cwd, Map<String, String> env) {
        Interpreter in = Interpreter.current();
        if (in != null && !in.inheritIO) return runLive(command, cwd, env, in.out, in.err);
        return runLive(command, cwd, env, null, null);
    }

    /** With {@code out}/{@code err} null the command shares this terminal; otherwise its output is copied to them as it comes. */
    public static int runLive(String command, Path cwd, Map<String, String> env, java.io.PrintStream out, java.io.PrintStream err) {
        return Gil.blocking(() -> {
            try {
                ProcessBuilder pb = new ProcessBuilder(argv(command)).directory(cwd.toFile());
                if (out == null) pb.inheritIO();
                else pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                pb.environment().putAll(env);
                Process proc = pb.start();
                if (out != null) {
                    Thread e = Thread.ofVirtual().start(() -> pump(proc.getErrorStream(), err));
                    pump(proc.getInputStream(), out);
                    e.join();
                }
                return proc.waitFor();
            } catch (IOException e) {
                throw RbisException.of("ShellError", "Couldn't start the command: " + e.getMessage()).error
                        .with("code", 127L).with("command", command).raise();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RbisException.of("TimeoutError", "Interrupted while running: " + command);
            }
        });
    }

    /** Runs and captures stdout and stderr. {@code input} (if not null) is written to the command's stdin. */
    public static ShellResult capture(String command, Path cwd, Map<String, String> env, String input) {
        return Gil.blocking(() -> {
            try {
                ProcessBuilder pb = new ProcessBuilder(argv(command)).directory(cwd.toFile());
                pb.environment().putAll(env);
                if (input == null) pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
                Process proc = pb.start();
                if (input != null) {
                    try (var os = proc.getOutputStream()) {
                        os.write(input.getBytes(StandardCharsets.UTF_8));
                    }
                }
                ByteArrayOutputStream err = new ByteArrayOutputStream();
                Thread errReader = Thread.ofVirtual().start(() -> copy(proc.getErrorStream(), err));
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                copy(proc.getInputStream(), out);
                int code = proc.waitFor();
                errReader.join();
                return new ShellResult(command, trimEnd(out.toString(StandardCharsets.UTF_8)),
                        trimEnd(err.toString(StandardCharsets.UTF_8)), code);
            } catch (IOException e) {
                return new ShellResult(command, "", "Couldn't start the command: " + e.getMessage(), 127);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RbisException.of("TimeoutError", "Interrupted while running: " + command);
            }
        });
    }

    private static void pump(InputStream in, java.io.PrintStream out) {
        try (in) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
            // the process went away
        }
    }

    private static void copy(InputStream in, ByteArrayOutputStream out) {
        try (in) {
            in.transferTo(out);
        } catch (IOException ignored) {
            // the process went away; what was read is kept
        }
    }

    private static String trimEnd(String s) {
        int end = s.length();
        while (end > 0 && (s.charAt(end - 1) == '\n' || s.charAt(end - 1) == '\r')) end--;
        return s.substring(0, end);
    }

    static List<String> launcherFor(String command) {
        return argv(command);
    }

    private static List<String> argv(String command) {
        Caps.run(command); // every command rbis runs for a script starts here
        List<String> a = new ArrayList<>(List.of(launcher()));
        a.add(command);
        return a;
    }

    /** The full path of a program on PATH, or null. */
    public static String which(String name) {
        String path = System.getenv("PATH");
        if (path == null) return null;
        List<String> exts = WINDOWS ? List.of(".exe", ".cmd", ".bat", "") : List.of("");
        for (String dir : path.split(File.pathSeparator)) {
            if (dir.isBlank()) continue;
            for (String ext : exts) {
                try {
                    Path p = Path.of(dir, name + ext);
                    if (java.nio.file.Files.isRegularFile(p) && java.nio.file.Files.isExecutable(p)) return p.toString();
                } catch (RuntimeException ignored) {
                    // a PATH entry that isn't a valid path
                }
            }
        }
        return null;
    }

    public static boolean isRoot() {
        if (WINDOWS) return false;
        String user = System.getProperty("user.name", "");
        if (user.equals("root")) return true;
        String uid = System.getenv("EUID");
        return "0".equals(uid);
    }

    /** A ShellError for a failed command, with the code and any captured output. */
    public static RbisException failure(String command, int code, String out, String err) {
        String msg = "Command failed with exit code " + code + ": " + shorten(command);
        RError e = RError.of("ShellError", msg).with("code", (long) code).with("command", command)
                .with("out", out == null ? "" : out).with("err", err == null ? "" : err);
        if (code == 127) e.hint("The command wasn't found. Is it installed and on PATH?");
        else if (code == 126) e.hint("The command isn't executable (chmod +x?).");
        else e.hint("To keep going anyway, add `or { ... }`, or wrap it in try/catch (ShellError e).");
        return e.raise();
    }

    private static String shorten(String s) {
        return s.length() > 160 ? s.substring(0, 157) + "..." : s;
    }
}
