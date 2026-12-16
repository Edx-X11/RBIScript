package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.SyntaxError;

import java.io.PrintStream;

/**
 * Friendly error reports, Elm/Gleam-style: a heading, the line with a caret under the spot, and a hint.
 *
 * <pre>
 * ── ShellError in install.rbis:12 ──────────────────────────
 * Command failed with exit code 1: sudo pacman -S foo
 *
 *   12 │     $ sudo pacman -S {pkg}
 *      │     ^
 * hint: To keep going anyway, add `or { ... }`...
 * </pre>
 */
public final class ErrorPrinter {

    private static final String RED = "#ec7a98";
    private static final String DIM = "#9e8c99";
    private static final String ROSE = "#e7a3ad";
    private static final String AMBER = "#f0a359";

    private ErrorPrinter() {
    }

    public static void print(Interpreter in, RError e, String context) {
        in.err.println(format(in, e, context));
    }

    public static String format(Interpreter in, RError e, String context) {
        StringBuilder sb = new StringBuilder();
        Source src = e.fields.get("__source") instanceof Source s ? s : null;
        String where = e.sourceName != null ? e.sourceName + (e.line > 0 ? ":" + e.line : "") : "";
        heading(in, sb, e.kind + (where.isEmpty() ? "" : " in " + where) + (context == null ? "" : " (" + context + ")"));
        sb.append(e.message).append('\n');
        long col = e.fields.get("__col") instanceof Long c ? c : 1;
        if (src != null && e.line > 0) snippet(in, sb, src, e.line, (int) col);
        if (e.hint != null) sb.append(in.colour(AMBER, "hint: ")).append(e.hint).append('\n');
        if (!e.trace.isEmpty()) {
            sb.append(in.colour(DIM, "called from: " + String.join(" ← ", e.trace))).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    public static String format(Interpreter in, SyntaxError e) {
        StringBuilder sb = new StringBuilder();
        heading(in, sb, "SyntaxError in " + e.source.name() + ":" + e.line);
        sb.append(e.getMessage()).append('\n');
        snippet(in, sb, e.source, e.line, e.col);
        if (e.hint != null) sb.append(in.colour(AMBER, "hint: ")).append(e.hint).append('\n');
        return sb.toString().stripTrailing();
    }

    private static void heading(Interpreter in, StringBuilder sb, String title) {
        String head = "── " + title + " ";
        int pad = Math.max(4, 64 - head.length());
        sb.append(in.colour(RED, head + "─".repeat(pad))).append('\n');
    }

    private static void snippet(Interpreter in, StringBuilder sb, Source src, int line, int col) {
        String text = src.line(line);
        if (text.isBlank()) return;
        String num = String.valueOf(line);
        String gutter = " ".repeat(num.length());
        sb.append('\n');
        sb.append(in.colour(DIM, "  " + num + " │ ")).append(text.replace("\t", "    ")).append('\n');
        int caretCol = Math.max(1, Math.min(col, text.length() + 1));
        String before = text.substring(0, Math.min(text.length(), caretCol - 1)).replace("\t", "    ");
        sb.append(in.colour(DIM, "  " + gutter + " │ ")).append(" ".repeat(before.length()))
                .append(in.colour(ROSE, "^".repeat(span(text, caretCol - 1)))).append("\n\n");
    }

    /** How wide to underline: the word, number or quoted string that starts at {@code at}, else one character. */
    static int span(String text, int at) {
        if (at >= text.length()) return 1;
        char c = text.charAt(at);
        int end = at;
        if (c == '"' || c == '\'' || c == '`') {
            end = text.indexOf(c, at + 1);
            return end < 0 ? 1 : end - at + 1;
        }
        if (c == '$' && at + 1 < text.length() && text.charAt(at + 1) == '"') {
            end = text.indexOf('"', at + 2);
            return end < 0 ? 1 : end - at + 1;
        }
        while (end < text.length() && (Character.isLetterOrDigit(text.charAt(end)) || text.charAt(end) == '_')) end++;
        return Math.max(1, end - at);
    }

    public static void print(PrintStream err, String text) {
        err.println(text);
    }
}
