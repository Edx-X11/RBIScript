package xyz.etworks.rbiscript.lang;

import xyz.etworks.rbiscript.lang.Token.Kind;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/**
 * Turns source text into tokens.
 *
 * <p>The tricky parts, as planned in the grammar notes:
 * <ul>
 *   <li>{@code $"..."} is an interpolated string, {@code $NAME} an environment variable, and {@code $ cmd} at the start
 *   of a statement is a shell line that runs to the end of the line.</li>
 *   <li>{@code 72<bpm>} (no spaces) is a number with a unit, not a comparison.</li>
 *   <li>{@code :name} is a symbol only when the colon follows a space or an opening bracket/operator, so
 *   {@code x: Int} and {@code hp: 100} stay ordinary colons.</li>
 *   <li>Newlines end statements, except inside {@code ( )} and {@code [ ]}, after an operator or comma, and before a
 *   line that starts with {@code .} (method chains).</li>
 * </ul>
 */
public final class Lexer {

    private static final String[] OPS = {
            "#[", "..<", "...", "**=", "|>", "..", "=>", "->", "==", "!=", "<=", ">=", "&&", "||", "??", "?.", "+=", "-=", "*=",
            "/=", "%=", "<-", "<<", ">>", "**", "+", "-", "*", "/", "%", "=", "<", ">", "!", "&", "|", "^", "~", "?", ":",
            ".", ",", ";", "(", ")", "[", "]", "{", "}", "@"
    };

    /** After these, a newline does not end the statement. */
    private static final Set<String> CONTINUES = Set.of(
            "+", "-", "*", "/", "%", "=", "==", "!=", "<", ">", "<=", ">=", "&&", "||", "??", "+=", "-=", "*=", "/=",
            "%=", "=>", "->", ",", ".", "?.", "(", "[", "{", "..", "..<", "<-", "<<", ">>", "**", "&", "|", "^", ":", "|>",
            "and", "or", "not", "in", "is", "as");

    private final Source src;
    private final String s;
    private int i;
    private int line;
    private int col;
    private final List<Token> out = new ArrayList<>();
    private final Deque<Character> brackets = new ArrayDeque<>();

    public Lexer(Source src) {
        this(src, src.text(), 1, 1);
    }

    /** For a piece of a larger file (an expression inside a string): positions continue from {@code line:col}. */
    public Lexer(Source src, String text, int line, int col) {
        this.src = src;
        this.s = text;
        this.line = line;
        this.col = col;
    }

    public List<Token> tokens() {
        if (s.startsWith("#!")) {
            while (i < s.length() && s.charAt(i) != '\n') advance();
        }
        boolean space = false;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '﻿') {
                advance();
                space = true;
                continue;
            }
            if (c == '\\' && peek(1) == '\n') { // explicit line continuation
                advance();
                advance();
                space = true;
                continue;
            }
            if (c == '\n') {
                newline();
                advance();
                space = true;
                continue;
            }
            if (c == '/' && peek(1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') advance();
                continue;
            }
            if (c == '/' && peek(1) == '*') {
                blockComment();
                space = true;
                continue;
            }
            int startLine = line, startCol = col;
            if (c == '$') {
                dollar(startLine, startCol, space);
            } else if (Character.isDigit(c)) {
                number(startLine, startCol, space);
            } else if (c == '"' || c == '\'') {
                string(startLine, startCol, space, c == '\'' ? Kind.RAW_STRING : Kind.STRING, 0);
            } else if (c == 'p' && peek(1) == '"') {
                advance();
                string(startLine, startCol, space, Kind.PATH_STRING, 0);
            } else if (c == '`') {
                backtick(startLine, startCol, space);
            } else if (isIdentStart(c)) {
                ident(startLine, startCol, space);
            } else if (c == ':' && isIdentStart(peek(1)) && symbolAllowed(space)) {
                advance();
                int st = i;
                while (i < s.length() && isIdentPart(s.charAt(i))) advance();
                add(Kind.SYMBOL, s.substring(st, i), null, startLine, startCol, space);
            } else {
                op(startLine, startCol, space);
            }
            space = false;
        }
        newline();
        out.add(new Token(Kind.EOF, "", null, line, col, true));
        return out;
    }

    // ------------------------------------------------------------------------------------------------ pieces

    private void dollar(int l, int c, boolean space) {
        char next = peek(1);
        if (next == '"') {
            advance();
            string(l, c, space, Kind.STRING, 0);
            return;
        }
        if (atStatementStart() && (next == ' ' || next == '\t')) {
            advance();
            shellLine(l, c, space);
            return;
        }
        if (isIdentStart(next)) {
            advance();
            int st = i;
            while (i < s.length() && isIdentPart(s.charAt(i))) advance();
            add(Kind.ENV_VAR, s.substring(st, i), null, l, c, space);
            return;
        }
        throw error(l, c, "A '$' on its own here means nothing.",
                "Use $\"text {x}\" for a string, $NAME for an environment variable, or start a line with '$ ' to run a command.");
    }

    /** {@code $ cmd args {expr}}: everything up to the end of the line, or a '}' that closes the enclosing block. */
    private void shellLine(int l, int c, boolean space) {
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) advance();
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (ch == '\n') break;
            if (ch == '\\' && peek(1) == '\n') { // continued command
                sb.append(' ');
                advance();
                advance();
                continue;
            }
            if (depth == 0 && (ch == ' ' || ch == '\t') && orBlockAhead()) break; // $ cmd or { ... }
            if (ch == '{') depth++;
            if (ch == '}') {
                if (depth == 0) break;
                depth--;
            }
            if (ch == '\'' || ch == '"') { // keep quoted shell text whole
                char q = ch;
                sb.append(ch);
                advance();
                while (i < s.length() && s.charAt(i) != q && s.charAt(i) != '\n') {
                    if (s.charAt(i) == '\\' && q == '"' && i + 1 < s.length()) {
                        sb.append(s.charAt(i));
                        advance();
                    }
                    sb.append(s.charAt(i));
                    advance();
                }
                if (i < s.length() && s.charAt(i) == q) {
                    sb.append(q);
                    advance();
                }
                continue;
            }
            sb.append(ch);
            advance();
        }
        String text = sb.toString().strip();
        boolean expectBlock = !out.isEmpty() && out.get(out.size() - 1).isWord("expect") && text.endsWith("{");
        if (expectBlock) text = text.substring(0, text.length() - 1).strip();
        if (text.isEmpty()) throw error(l, c, "'$' needs a command after it.", "For example: $ sudo pacman -Syu");
        add(Kind.SHELL, text, null, l, c, space);
        if (expectBlock) {
            brackets.push('{');
            add(Kind.OP, "{", null, line, col, true);
        }
    }

    /** At blanks followed by {@code or {}: the end of a {@code $ cmd or { ... }} command. */
    private boolean orBlockAhead() {
        int j = i;
        while (j < s.length() && (s.charAt(j) == ' ' || s.charAt(j) == '\t')) j++;
        if (!s.startsWith("or", j)) return false;
        j += 2;
        int blanks = j;
        while (j < s.length() && (s.charAt(j) == ' ' || s.charAt(j) == '\t')) j++;
        return j > blanks && j < s.length() && s.charAt(j) == '{';
    }

    private void backtick(int l, int c, boolean space) {
        advance();
        int st = i;
        while (i < s.length() && s.charAt(i) != '`') advance();
        if (i >= s.length()) throw error(l, c, "This command has no closing backtick.", "Close it with ` like `uname -r`.");
        String text = s.substring(st, i);
        advance();
        add(Kind.BACKTICK, text, null, l, c, space);
    }

    private void number(int l, int c, boolean space) {
        int st = i;
        boolean isFloat = false;
        if (s.charAt(i) == '0' && (peek(1) == 'x' || peek(1) == 'X' || peek(1) == 'b' || peek(1) == 'B' || peek(1) == 'o')) {
            advance();
            advance();
            while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) advance();
        } else {
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '_')) advance();
            if (i < s.length() && s.charAt(i) == '.' && Character.isDigit(peek(1))) {
                isFloat = true;
                advance();
                while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '_')) advance();
            }
            if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')
                    && (Character.isDigit(peek(1)) || ((peek(1) == '-' || peek(1) == '+') && Character.isDigit(peek(2))))) {
                isFloat = true;
                advance();
                if (s.charAt(i) == '-' || s.charAt(i) == '+') advance();
                while (i < s.length() && Character.isDigit(s.charAt(i))) advance();
            }
        }
        String text = s.substring(st, i).replace("_", "");
        if (i < s.length() && s.charAt(i) == 'd' && !text.startsWith("0x") && !text.startsWith("0X")
                && (i + 1 >= s.length() || !isIdentPart(s.charAt(i + 1)))) { // 12.50d: an exact decimal
            advance();
            add(Kind.DECIMAL, text, null, l, c, space);
            return;
        }
        String unit = null;
        // 72<bpm>: a unit tag, only with no spaces inside
        if (i < s.length() && s.charAt(i) == '<' && isIdentStart(peek(1))) {
            int j = i + 1;
            while (j < s.length() && isIdentPart(s.charAt(j))) j++;
            if (j < s.length() && s.charAt(j) == '>') {
                unit = s.substring(i + 1, j);
                while (i <= j) advance();
            }
        }
        add(isFloat ? Kind.FLOAT : Kind.INT, text, unit, l, c, space);
    }

    /** Strings keep their raw text; the parser handles escapes and {expr} pieces. */
    private void string(int l, int c, boolean space, Kind kind, int unused) {
        char q = s.charAt(i);
        boolean triple = q == '"' && peek(1) == '"' && peek(2) == '"';
        advance();
        if (triple) {
            advance();
            advance();
        }
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (i >= s.length()) {
                throw error(l, c, "This string never ends.", "Close it with " + (triple ? "\"\"\"" : String.valueOf(q)) + ".");
            }
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length()) {
                sb.append(ch).append(s.charAt(i + 1));
                advance();
                advance();
                continue;
            }
            if (ch == '{' && kind != Kind.RAW_STRING) { // {expr} may hold its own "strings"
                int end = interpEnd(i);
                if (end > i) {
                    while (i <= end) {
                        sb.append(s.charAt(i));
                        advance();
                    }
                    continue;
                }
            }
            if (triple) {
                if (ch == '"' && peek(1) == '"' && peek(2) == '"') {
                    advance();
                    advance();
                    advance();
                    break;
                }
            } else if (ch == q) {
                advance();
                break;
            } else if (ch == '\n') {
                throw error(l, c, "This string runs past the end of the line.",
                        "Close it with " + q + ", or use \"\"\"triple quotes\"\"\" for text over several lines.");
            }
            sb.append(ch);
            advance();
        }
        String text = sb.toString();
        if (triple) text = dedent(text);
        add(kind, text, null, l, c, space);
    }

    /** Where the {expr} starting at {@code open} ends (its '}'), or -1 if it doesn't close on this line. */
    private int interpEnd(int open) {
        int depth = 0;
        for (int j = open; j < s.length(); j++) {
            char c = s.charAt(j);
            if (c == '\n') return -1;
            if (c == '"' || c == '\'') {
                char q = c;
                j++;
                while (j < s.length() && s.charAt(j) != q) {
                    if (s.charAt(j) == '\n') return -1;
                    if (s.charAt(j) == '\\') j++;
                    j++;
                }
                continue;
            }
            if (c == '{') depth++;
            if (c == '}' && --depth == 0) return j;
        }
        return -1;
    }

    /** Triple-quoted text loses the first newline and the indent common to every line. */
    static String dedent(String t) {
        if (t.startsWith("\n")) t = t.substring(1);
        else if (t.startsWith("\r\n")) t = t.substring(2);
        String[] lines = t.split("\n", -1);
        int min = Integer.MAX_VALUE;
        for (String ln : lines) {
            if (ln.isBlank()) continue;
            int k = 0;
            while (k < ln.length() && (ln.charAt(k) == ' ' || ln.charAt(k) == '\t')) k++;
            min = Math.min(min, k);
        }
        if (min == Integer.MAX_VALUE) min = 0;
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < lines.length; k++) {
            String ln = lines[k];
            sb.append(ln.length() >= min ? ln.substring(min) : ln.strip());
            if (k < lines.length - 1) sb.append('\n');
        }
        String r = sb.toString();
        int lastNl = r.lastIndexOf('\n');
        if (lastNl >= 0 && r.substring(lastNl + 1).isBlank()) r = r.substring(0, lastNl);
        return r;
    }

    private void ident(int l, int c, boolean space) {
        int st = i;
        while (i < s.length() && isIdentPart(s.charAt(i))) advance();
        String word = s.substring(st, i);
        if (i < s.length() && s.charAt(i) == '!' && peek(1) == '(') { // macro-style call: asm!("hlt")
            advance();
            word += "!";
        }
        add(Kind.IDENT, word, null, l, c, space);
    }

    private void op(int l, int c, boolean space) {
        for (String o : OPS) {
            if (s.startsWith(o, i)) {
                for (int k = 0; k < o.length(); k++) advance();
                switch (o) {
                    case "(" -> brackets.push('(');
                    case "#[" -> brackets.push('#'); // a quoted block keeps its lines
                    case "[" -> brackets.push(!brackets.isEmpty() && brackets.peek() == '#' ? '#' : '[');
                    case "{" -> brackets.push('{');
                    case ")", "]", "}" -> {
                        if (!brackets.isEmpty()) brackets.pop();
                    }
                    default -> {
                    }
                }
                add(Kind.OP, o, null, l, c, space);
                return;
            }
        }
        throw error(l, c, "Unexpected character '" + s.charAt(i) + "'.", null);
    }

    private void blockComment() {
        int l = line, c = col;
        int depth = 0;
        do {
            if (i >= s.length()) throw error(l, c, "This /* comment */ never ends.", "Close it with */.");
            if (s.startsWith("/*", i)) {
                depth++;
                advance();
                advance();
            } else if (s.startsWith("*/", i)) {
                depth--;
                advance();
                advance();
            } else {
                advance();
            }
        } while (depth > 0);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void newline() {
        if (!brackets.isEmpty() && brackets.peek() != '{' && brackets.peek() != '#') return;
        if (out.isEmpty()) return;
        Token last = out.get(out.size() - 1);
        if (last.kind() == Kind.NEWLINE) return;
        if ((last.kind() == Kind.OP || last.kind() == Kind.IDENT) && CONTINUES.contains(last.text())) return;
        // a following line that starts with '.' or '?.' continues a method chain
        int j = i + 1;
        while (j < s.length()) {
            char ch = s.charAt(j);
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                j++;
                continue;
            }
            if (s.startsWith("//", j)) {
                while (j < s.length() && s.charAt(j) != '\n') j++;
                continue;
            }
            break;
        }
        if (j < s.length() && ((s.charAt(j) == '.' && (j + 1 >= s.length() || s.charAt(j + 1) != '.'))
                || s.startsWith("?.", j) || s.startsWith("|>", j))) {
            return;
        }
        out.add(new Token(Kind.NEWLINE, "\n", null, line, col, true));
    }

    private boolean atStatementStart() {
        if (out.isEmpty()) return true;
        Token last = out.get(out.size() - 1);
        return last.kind() == Kind.NEWLINE || last.isOp("{") || last.isOp("}") || last.isOp(";")
                || last.isOp("=>") || last.isWord("else") || last.isWord("expect");
    }

    private boolean symbolAllowed(boolean space) {
        if (out.isEmpty() || space) return true;
        Token last = out.get(out.size() - 1);
        return last.kind() == Kind.OP && !last.text().equals(")") && !last.text().equals("]") && !last.text().equals("}");
    }

    private void add(Kind k, String text, String unit, int l, int c, boolean space) {
        out.add(new Token(k, text, unit, l, c, space));
    }

    private char peek(int n) {
        return i + n < s.length() ? s.charAt(i + n) : '\0';
    }

    private void advance() {
        if (s.charAt(i) == '\n') {
            line++;
            col = 1;
        } else {
            col++;
        }
        i++;
    }

    static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private SyntaxError error(int l, int c, String msg, String hint) {
        return new SyntaxError(src, l, c, msg, hint);
    }
}
