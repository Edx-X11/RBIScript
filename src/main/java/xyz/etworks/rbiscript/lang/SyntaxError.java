package xyz.etworks.rbiscript.lang;

/** A problem found while reading source: where it is, what is wrong and, when there is one, how to fix it. */
public final class SyntaxError extends RuntimeException {
    public final Source source;
    public final int line;
    public final int col;
    public final String hint;

    public SyntaxError(Source source, int line, int col, String message, String hint) {
        super(message);
        this.source = source;
        this.line = line;
        this.col = col;
        this.hint = hint;
    }
}
