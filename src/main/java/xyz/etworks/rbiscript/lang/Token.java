package xyz.etworks.rbiscript.lang;

/**
 * One token. {@code text} is the identifier, operator or literal source; for strings, shell lines and backticks it is
 * the raw text between the delimiters (escapes and {@code {expr}} pieces are handled by the parser).
 */
public record Token(Kind kind, String text, String unit, int line, int col, boolean spaceBefore) {

    public enum Kind {
        IDENT, INT, FLOAT, DECIMAL, STRING, RAW_STRING, PATH_STRING, SYMBOL, SHELL, BACKTICK, ENV_VAR, OP, NEWLINE, EOF
    }

    public boolean is(String op) {
        return (kind == Kind.OP || kind == Kind.IDENT) && text.equals(op);
    }

    public boolean isOp(String op) {
        return kind == Kind.OP && text.equals(op);
    }

    public boolean isWord(String w) {
        return kind == Kind.IDENT && text.equals(w);
    }

    public String describe() {
        return switch (kind) {
            case NEWLINE -> "end of line";
            case EOF -> "end of file";
            case STRING, RAW_STRING -> "a string";
            case INT, FLOAT -> "the number " + text;
            default -> "'" + text + "'";
        };
    }
}
