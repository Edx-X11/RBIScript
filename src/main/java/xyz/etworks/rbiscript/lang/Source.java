package xyz.etworks.rbiscript.lang;

import java.nio.file.Path;

/** A piece of RBIScript source: its display name, the file it came from (if any) and the text. */
public record Source(String name, Path path, String text) {

    public String line(int n) {
        String[] lines = text.split("\r?\n", -1);
        return n >= 1 && n <= lines.length ? lines[n - 1] : "";
    }

    @Override
    public String toString() {
        return name;
    }
}
