package xyz.etworks.rbiscript.runtime;

import java.nio.file.Path;

/** A file system path: {@code p"~/.config/rbiscript"}. {@code /} joins, like Python's pathlib. */
public record RPath(Path path) {

    public static RPath of(String text) {
        String t = text;
        if (t.equals("~") || t.startsWith("~/") || t.startsWith("~\\")) t = System.getProperty("user.home") + t.substring(1);
        return new RPath(Path.of(t).normalize());
    }

    @Override
    public String toString() {
        return path.toString();
    }
}
