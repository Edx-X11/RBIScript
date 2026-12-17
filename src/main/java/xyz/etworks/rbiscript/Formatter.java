package xyz.etworks.rbiscript;

import xyz.etworks.rbiscript.lang.Lexer;
import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.SyntaxError;
import xyz.etworks.rbiscript.lang.Token;
import xyz.etworks.rbiscript.lang.Token.Kind;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * {@code rbis fmt}: lays a file out the one RBIScript way, without changing what it means.
 *
 * <p>It only touches the space at the start and end of lines and the blank lines between them:
 * <ul>
 *   <li>four spaces for each level of braces and brackets (a line that opens several at once counts as one level,
 *       and a closing bracket lines up with the line that opened it);</li>
 *   <li>one more level for a line that carries on an expression from the line above ({@code |>}, {@code and}, a
 *       trailing {@code +} and so on);</li>
 *   <li>no spaces at the ends of lines, no tabs in indentation, no blank line just inside braces, at most one blank
 *       line in a row inside a block and two at the top level, and one newline at the end of the file.</li>
 * </ul>
 * Text inside strings (triple-quoted ones too), shell lines and block comments stays exactly as it was. Before
 * anything is written, the result is read again and its tokens compared with the original's: if they differ the file
 * is left alone. A file that doesn't read at all is reported and left alone too.
 */
public final class Formatter {

    public static final int INDENT = 4;

    /** Lines that carry on a select ... query. */
    private static final java.util.Set<String> QUERY_CLAUSES = java.util.Set.of("from", "where", "group", "having", "order", "limit", "join", "into");

    /** The result: the new text, or why it couldn't be formatted. */
    public record Result(String text, String problem) {
        public boolean ok() {
            return problem == null;
        }
    }

    private Formatter() {}

    public static Result format(String name, String text) {
        final String nl = text.contains("\r\n") && !text.replace("\r\n", "").contains("\n") ? "\r\n" : "\n";
        final String src = text.replace("\r\n", "\n");
        List<Token> tokens;
        try {
            tokens = new Lexer(new Source(name, Path.of(name), src)).tokens();
        } catch (SyntaxError e) {
            return new Result(null, e.getMessage());
        }
        String[] lines = src.split("\n", -1);
        int n = lines.length;
        // the source ends with a newline: the split leaves an empty last piece, which isn't a line
        if (n > 0 && lines[n - 1].isEmpty()) n--;

        Token[] first = new Token[n + 2];          // the first token that starts on each line (1-based)
        Token[] before = new Token[n + 2];         // the token just before that one
        boolean[] keep = new boolean[n + 2];       // inside a string or shell text: leave the line exactly as it is
        Token prev = null;
        for (int k = 0; k < tokens.size(); k++) {
            Token t = tokens.get(k);
            if (t.kind() == Kind.EOF) break;
            int line = t.line();
            if (line >= 1 && line <= n && first[line] == null && t.kind() != Kind.NEWLINE) {
                first[line] = t;
                before[line] = prev;
            }
            if (isText(t) && k + 1 < tokens.size()) {
                int end = Math.min(tokens.get(k + 1).line(), n);
                for (int l = line + 1; l <= end; l++) keep[l] = true;   // it ran onto later lines
            }
            if (t.kind() != Kind.NEWLINE || prev == null || prev.kind() != Kind.NEWLINE) prev = t;
        }

        // Depth: a stack of open brackets, each with the indent of the line it was opened on.
        Deque<int[]> open = new ArrayDeque<>();   // {indent of the opening line, indent inside, its line, '{' or '('}
        List<String> out = new ArrayList<>();
        int tokenIndex = 0;
        boolean inBlockComment = false;
        boolean inQuery = false;   // a select ... with from/where/group by/order by lines under it
        for (int l = 1; l <= n; l++) {
            String raw = lines[l - 1];
            String body = stripLeading(raw);
            Token t = first[l];
            int lineIndent = open.isEmpty() ? 0 : open.peek()[1];
            if (t != null) {
                boolean clause = inQuery && t.kind() == Kind.IDENT && QUERY_CLAUSES.contains(t.text());
                // leading closers line up with the line that opened them
                if (isCloser(t) && !open.isEmpty()) lineIndent = open.peek()[0];
                // inside ( ) or [ ], the bracket's own indent is enough; in a block, a carried-on line gets one more
                else if (clause || (continues(before[l], t) && (open.isEmpty() || open.peek()[3] == '{'))) lineIndent += 1;
                if (!clause) inQuery = false;
            }
            if (keep[l]) {
                out.add(raw);
            } else if (t == null) {
                // blank, a // comment, or part of a /* block comment */
                if (body.isBlank()) out.add("");
                else if (inBlockComment || !(body.startsWith("//") || body.startsWith("/*"))) out.add(stripTrailing(raw));
                else out.add(" ".repeat(lineIndent * INDENT) + stripTrailing(body));
            } else {
                out.add(" ".repeat(lineIndent * INDENT) + stripTrailing(body));
            }
            // The brackets this line opens and closes (a kept line can still close a call: """.trim()). Once a
            // bracket from an earlier line closes, what opens after it belongs to that bracket's line:
            //     for x in [a,
            //         b] {         <- this brace's block is indented from "for", not from "b]"
            int base = lineIndent;
            while (tokenIndex < tokens.size() && tokens.get(tokenIndex).line() < l) tokenIndex++;
            while (tokenIndex < tokens.size() && tokens.get(tokenIndex).line() == l) {
                Token x = tokens.get(tokenIndex++);
                if (x.kind() == Kind.IDENT && x.text().equals("select")) inQuery = true;
                if (isOpener(x)) {
                    open.push(new int[] {base, base + 1, l, x.text().equals("{") ? '{' : '('});
                } else if (isCloser(x) && !open.isEmpty()) {
                    int[] o = open.pop();
                    if (o[2] < l) base = o[0];
                }
            }
            inBlockComment = blockCommentOpenAfter(raw, inBlockComment, keep[l]);
        }

        String result = tidyBlankLines(out);
        // the safety net: the same tokens, in the same order, or nothing is changed
        try {
            List<Token> again = new Lexer(new Source(name, Path.of(name), result)).tokens();
            if (!sameTokens(tokens, again)) return new Result(null, "formatting would change what the file means (a bug in rbis fmt: please report it)");
        } catch (SyntaxError e) {
            return new Result(null, "formatting would break the file (a bug in rbis fmt: please report it): " + e.getMessage());
        }
        return new Result(nl.equals("\n") ? result : result.replace("\n", nl), null);
    }

    /**
     * What formatting changes, as a unified diff. The formatter only moves whitespace and blank lines, so the two
     * versions line up line by line once blank lines are allowed for, which keeps this simple.
     */
    public static String diff(String name, String before, String after) {
        String[] a = before.replace("\r\n", "\n").split("\n", -1), b = after.replace("\r\n", "\n").split("\n", -1);
        List<String> ops = new ArrayList<>();   // ' ', '-', '+' then the line
        List<int[]> at = new ArrayList<>();     // line numbers in a and b for each op
        int i = 0, j = 0;
        while (i < a.length || j < b.length) {
            if (i < a.length && j < b.length && a[i].equals(b[j])) {
                ops.add(" " + a[i]);
                at.add(new int[] {++i, ++j});
            } else if (i < a.length && j < b.length && a[i].strip().equals(b[j].strip())) {
                ops.add("-" + a[i]);
                at.add(new int[] {++i, j});
                ops.add("+" + b[j]);
                at.add(new int[] {i, ++j});
            } else if (i < a.length && (a[i].isBlank() || j >= b.length)) {
                ops.add("-" + a[i]);
                at.add(new int[] {++i, j});
            } else {
                ops.add("+" + b[j]);
                at.add(new int[] {i, ++j});
            }
        }
        StringBuilder out = new StringBuilder("--- " + name + "\n+++ " + name + " (rbis fmt)\n");
        int k = 0;
        while (k < ops.size()) {
            if (ops.get(k).charAt(0) == ' ') {
                k++;
                continue;
            }
            int start = Math.max(0, k - 2), end = k;
            // a hunk runs on while changes are within four lines of each other
            int quiet = 0;
            while (end < ops.size() && quiet <= 4) {
                quiet = ops.get(end).charAt(0) == ' ' ? quiet + 1 : 0;
                end++;
            }
            end = Math.min(ops.size(), end - Math.max(0, quiet - 2));
            int aStart = at.get(start)[0], bStart = at.get(start)[1];
            int aLen = 0, bLen = 0;
            for (int q = start; q < end; q++) {
                char c = ops.get(q).charAt(0);
                if (c != '+') aLen++;
                if (c != '-') bLen++;
            }
            if (ops.get(start).charAt(0) != '+') aStart = at.get(start)[0];
            out.append("@@ -").append(aStart).append(',').append(aLen).append(" +").append(bStart).append(',').append(bLen).append(" @@\n");
            for (int q = start; q < end; q++) out.append(ops.get(q)).append('\n');
            k = end;
        }
        return out.toString();
    }

    private static boolean isText(Token t) {
        return switch (t.kind()) {
            case STRING, RAW_STRING, PATH_STRING, SHELL, BACKTICK -> true;
            default -> false;
        };
    }

    private static boolean isOpener(Token t) {
        return t.kind() == Kind.OP && (t.text().equals("{") || t.text().equals("[") || t.text().equals("(") || t.text().equals("#["));
    }

    private static boolean isCloser(Token t) {
        return t.kind() == Kind.OP && (t.text().equals("}") || t.text().equals("]") || t.text().equals(")"));
    }

    /** A line that carries on the expression from the line before (no statement ended between them). */
    private static boolean continues(Token prev, Token first) {
        if (prev == null || prev.kind() == Kind.NEWLINE) return false;
        if (isOpener(prev)) return false;
        // after a closing bracket, only a line that starts with an operator (.next(), |> f, + x) carries on
        if (isCloser(prev)) return first.kind() == Kind.OP && !isOpener(first) && !isCloser(first);
        if (prev.kind() == Kind.OP && (prev.text().equals(",") || prev.text().equals(";") || prev.text().equals("=>")
                || prev.text().equals("->") || prev.text().equals(":"))) return false;
        return true;
    }

    /** Whether a block comment is still open at the end of this line (ignoring comment markers inside strings). */
    private static boolean blockCommentOpenAfter(String line, boolean open, boolean kept) {
        if (kept) return open;
        boolean inString = false;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            char d = i + 1 < line.length() ? line.charAt(i + 1) : 0;
            if (open) {
                if (c == '*' && d == '/') {
                    open = false;
                    i++;
                }
            } else if (inString) {
                if (c == '\\') i++;
                else if (c == quote) inString = false;
            } else if (c == '"' || c == '\'') {
                inString = true;
                quote = c;
            } else if (c == '/' && d == '/') {
                return false;
            } else if (c == '/' && d == '*') {
                open = true;
                i++;
            }
        }
        return open;
    }

    private static String tidyBlankLines(List<String> lines) {
        List<String> out = new ArrayList<>();
        int depthHint = 0;   // indent of the last non-blank line: 0 means the top level
        int blanks = 0;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isEmpty()) {
                blanks++;
                continue;
            }
            if (!out.isEmpty() && blanks > 0) {
                String last = out.get(out.size() - 1);
                boolean afterOpen = last.endsWith("{");
                boolean beforeClose = line.stripLeading().startsWith("}");
                int indent = line.length() - line.stripLeading().length();
                int allowed = afterOpen || beforeClose ? 0 : (indent == 0 && depthHint == 0 ? 2 : 1);
                for (int b = 0; b < Math.min(blanks, allowed); b++) out.add("");
            }
            blanks = 0;
            out.add(line);
            depthHint = line.length() - line.stripLeading().length();
        }
        return out.isEmpty() ? "" : String.join("\n", out) + "\n";
    }

    private static boolean sameTokens(List<Token> a, List<Token> b) {
        List<Token> x = significant(a), y = significant(b);
        if (x.size() != y.size()) return false;
        for (int i = 0; i < x.size(); i++) {
            if (x.get(i).kind() != y.get(i).kind() || !x.get(i).text().equals(y.get(i).text())
                    || !Objects.equals(x.get(i).unit(), y.get(i).unit())) return false;
        }
        return true;
    }

    private static List<Token> significant(List<Token> ts) {
        List<Token> out = new ArrayList<>();
        for (Token t : ts) {
            if (t.kind() == Kind.NEWLINE && !out.isEmpty() && out.get(out.size() - 1).kind() == Kind.NEWLINE) continue;
            out.add(t);
        }
        return out;
    }

    private static String stripLeading(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
        return s.substring(i);
    }

    private static String stripTrailing(String s) {
        int i = s.length();
        while (i > 0 && (s.charAt(i - 1) == ' ' || s.charAt(i - 1) == '\t' || s.charAt(i - 1) == '\r')) i--;
        return s.substring(0, i);
    }
}
