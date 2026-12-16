package xyz.etworks.rbiscript;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Output to a terminal in the terminal's own encoding. A Windows console that's still on an old code page (437,
 * 850, 1252) can't show characters like › ✓ ─; writing UTF-8 there shows "Â·" and similar. So characters the
 * encoding can't hold are swapped for a plain look-alike (› becomes >, ✓ becomes +) instead of turning into
 * gibberish or "?". In UTF-8 nothing is changed.
 */
final class TerminalStream extends PrintStream {
    private static final Map<Character, String> PLAIN = Map.ofEntries(
            Map.entry('›', ">"), Map.entry('‹', "<"), Map.entry('·', "-"), Map.entry('•', "*"),
            Map.entry('✓', "+"), Map.entry('✔', "+"), Map.entry('✗', "x"), Map.entry('✘', "x"),
            Map.entry('─', "-"), Map.entry('━', "-"), Map.entry('│', "|"), Map.entry('┃', "|"),
            Map.entry('┌', "+"), Map.entry('┐', "+"), Map.entry('└', "+"), Map.entry('┘', "+"),
            Map.entry('├', "+"), Map.entry('┤', "+"), Map.entry('┬', "+"), Map.entry('┴', "+"), Map.entry('┼', "+"),
            Map.entry('╭', "+"), Map.entry('╮', "+"), Map.entry('╰', "+"), Map.entry('╯', "+"),
            Map.entry('←', "<-"), Map.entry('→', "->"), Map.entry('↑', "^"), Map.entry('↓', "v"),
            Map.entry('…', "..."), Map.entry('—', "-"), Map.entry('–', "-"), Map.entry('✿', "*"),
            Map.entry('★', "*"), Map.entry('█', "#"), Map.entry('▓', "#"), Map.entry('▒', ":"), Map.entry('░', "."),
            Map.entry('“', "\""), Map.entry('”', "\""), Map.entry('‘', "'"), Map.entry('’', "'"),
            Map.entry('⚠', "!"), Map.entry('ℹ', "i"));

    private final CharsetEncoder encoder;

    TerminalStream(OutputStream out, Charset cs) {
        super(out, true, cs);
        this.encoder = isUnicode(cs) ? null : cs.newEncoder();
    }

    static boolean isUnicode(Charset cs) {
        return cs.equals(StandardCharsets.UTF_8) || cs.name().startsWith("UTF-");
    }

    String plain(String s) {
        if (encoder == null || s == null || encoder.canEncode(s)) return s;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < s.length()) { // emoji and other characters past U+FFFF
                String pair = s.substring(i, i + 2);
                b.append(encoder.canEncode(pair) ? pair : "?");
                i++;
            } else if (encoder.canEncode(c)) {
                b.append(c);
            } else {
                b.append(PLAIN.getOrDefault(c, "?"));
            }
        }
        return b.toString();
    }

    @Override public void print(String s) { super.print(plain(s)); }
    @Override public void print(Object o) { super.print(plain(String.valueOf(o))); }
    @Override public void print(char c) { super.print(plain(String.valueOf(c))); }
    @Override public void print(char[] s) { super.print(plain(new String(s))); }
    @Override public void println(String s) { super.println(plain(s)); }
    @Override public void println(Object o) { super.println(plain(String.valueOf(o))); }
    @Override public void println(char c) { super.println(plain(String.valueOf(c))); }
    @Override public void println(char[] s) { super.println(plain(new String(s))); }
    @Override public PrintStream append(CharSequence csq) { print(String.valueOf(csq)); return this; }
    @Override public PrintStream append(CharSequence csq, int start, int end) {
        print(String.valueOf(csq == null ? "null" : csq.subSequence(start, end))); return this;
    }
    @Override public PrintStream append(char c) { print(c); return this; }
}
