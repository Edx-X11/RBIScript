package xyz.etworks.rbiscript.lib;

import xyz.etworks.rbiscript.runtime.*;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** {@code fs.open(path, "r" | "w" | "a")}: a file handle for line-by-line work, closed by {@code using} or close(). */
final class FileHandle {

    private FileHandle() {
    }

    static RTable open(Interpreter in, Path p, String mode) {
        RTable t = new RTable();
        try {
            switch (mode) {
                case "r" -> {
                    BufferedReader r = Files.newBufferedReader(p, StandardCharsets.UTF_8);
                    t.put("read_line", new NativeFn("read_line", a -> {
                        try {
                            return r.readLine();
                        } catch (IOException e) {
                            throw RbisException.of("IOError", e.getMessage());
                        }
                    }));
                    t.put("read", new NativeFn("read", a -> {
                        try {
                            StringBuilder sb = new StringBuilder();
                            char[] buf = new char[8192];
                            int n;
                            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
                            return sb.toString();
                        } catch (IOException e) {
                            throw RbisException.of("IOError", e.getMessage());
                        }
                    }));
                    t.put("close", new NativeFn("close", a -> {
                        try {
                            r.close();
                        } catch (IOException ignored) {
                            // already closed
                        }
                        return null;
                    }));
                }
                case "w", "a" -> {
                    if (p.getParent() != null) Files.createDirectories(p.getParent());
                    BufferedWriter w = mode.equals("w")
                            ? Files.newBufferedWriter(p, StandardCharsets.UTF_8)
                            : Files.newBufferedWriter(p, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    t.put("write", new NativeFn("write", a -> {
                        try {
                            for (Object o : a.pos) w.write(Values.str(o));
                            return null;
                        } catch (IOException e) {
                            throw RbisException.of("IOError", e.getMessage());
                        }
                    }));
                    t.put("write_line", new NativeFn("write_line", a -> {
                        try {
                            w.write(a.size() > 0 ? Values.str(a.get(0)) : "");
                            w.newLine();
                            return null;
                        } catch (IOException e) {
                            throw RbisException.of("IOError", e.getMessage());
                        }
                    }));
                    t.put("close", new NativeFn("close", a -> {
                        try {
                            w.close();
                        } catch (IOException ignored) {
                            // already closed
                        }
                        return null;
                    }));
                }
                default -> throw RbisException.value("File mode is \"r\", \"w\" or \"a\", not \"" + mode + "\".");
            }
        } catch (IOException e) {
            throw RbisException.of("IOError", "Can't open " + p + ": " + e.getMessage());
        }
        t.put("path", new RPath(p));
        return t;
    }
}
