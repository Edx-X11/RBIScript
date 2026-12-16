package xyz.etworks.rbiscript.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

/**
 * A quoted block, {@code #[allow 22 from lan]}: items that haven't been given a meaning yet (Rebol's blocks). Words
 * are symbols, {@code (expr)}s were worked out when the block was made, {@code {...}} items are code, nested
 * {@code [...]} are blocks. Each item remembers its line, which dialects use to treat a line as one sentence and to
 * say where a problem is.
 */
public final class RBlock {
    public final List<Object> items;
    public final List<Integer> lines;
    public final List<Integer> cols;
    /** The file it was written in, for error messages. */
    public final xyz.etworks.rbiscript.lang.Source source;

    public RBlock(List<Object> items, List<Integer> lines, List<Integer> cols, xyz.etworks.rbiscript.lang.Source source) {
        this.items = items;
        this.lines = lines;
        this.cols = cols;
        this.source = source;
    }

    /** The items, line by line. */
    public List<List<Object>> rows() {
        List<List<Object>> out = new ArrayList<>();
        int last = Integer.MIN_VALUE;
        for (int i = 0; i < items.size(); i++) {
            if (lines.get(i) != last) {
                out.add(new ArrayList<>());
                last = lines.get(i);
            }
            out.get(out.size() - 1).add(items.get(i));
        }
        return out;
    }

    /** As written: words bare, strings quoted, each line of a multi-line block on its own line. */
    public static String show(Object v) {
        if (v instanceof Sym s) return s.name;
        if (v instanceof RBlock b) return b.inner("[", "]");
        if (v instanceof RFunction f && f.name.startsWith("<")) return "{...}";
        return Values.repr(v);
    }

    @Override
    public String toString() {
        return inner("#[", "]");
    }

    private String inner(String open, String close) {
        StringJoiner j = new StringJoiner(" ", open, close);
        for (Object o : items) j.add(show(o));
        return j.toString();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof RBlock b && Values.deepEquals(items, b.items);
    }

    @Override
    public int hashCode() {
        return items.size();
    }

    /** Methods on a block: its items and rows, how long it is, the words in it; list methods work on the items. */
    static Object member(Interpreter in, RBlock b, String name) {
        return switch (name) {
            case "items" -> new NativeFn("items", a -> new ArrayList<>(b.items));
            case "rows" -> new NativeFn("rows", a -> { // one list of items per line
                List<Object> out = new ArrayList<>();
                for (List<Object> r : b.rows()) out.add(r);
                return out;
            });
            case "words" -> new NativeFn("words", a -> {
                List<Object> out = new ArrayList<>();
                for (Object o : b.items) if (o instanceof Sym s && !out.contains(s)) out.add(s);
                return out;
            });
            case "line_of" -> new NativeFn("line_of", a -> (long) b.lines.get((int) a.integer(0)));
            default -> Builtin.of(in, new ArrayList<>(b.items), name);
        };
    }
}
