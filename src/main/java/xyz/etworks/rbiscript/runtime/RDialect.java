package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A dialect (from Rebol): a little language for quoted blocks. Calling it with a block reads the block one line at a
 * time, finds the first phrase that fits, binds its slots and runs its code. The dialect's {@code var}s start fresh
 * for each block, and {@code run(block)} inside a phrase reads a nested block with the same state.
 *
 * <pre>
 * dialect Firewall {
 *     var rules = []
 *     allow (port: Int) from? (zone: Word)? => rules.push({port, zone: zone ?? :any})
 *     deny all => rules.push(:deny_all)
 *     on end => rules
 * }
 * Firewall #[
 *     allow 22 from lan
 *     deny all
 * ]
 * </pre>
 */
public final class RDialect implements RCallable {
    final Node.Dialect decl;
    final Env env;
    /** Words that start a phrase: a slot never takes one, so several phrases can share a line. */
    private final java.util.Set<String> starters = new java.util.HashSet<>();
    /** The name errors use: its own, or how rbis offers it (net.rules). */
    public String shown;

    public RDialect(Node.Dialect decl, Env env) {
        this.decl = decl;
        this.env = env;
        this.shown = decl.name();
        for (Node.Phrase ph : decl.phrases()) {
            if (ph.parts().get(0).word() != null) starters.add(ph.parts().get(0).word());
        }
    }

    @Override
    public String name() {
        return decl.name();
    }

    @Override
    public String toString() {
        return "<dialect " + decl.name() + ">";
    }

    @Override
    public Object call(Interpreter in, CallArgs args) {
        Object b = args.get(0);
        if (!(b instanceof RBlock block)) {
            throw RbisException.type(shown + " reads a block, like " + shown + " #[ ... ], not "
                    + Values.typeName(b) + ".").error.hint("Quote the words with #[ ]: " + example()).raise();
        }
        Env state = new Env(env);
        if (!decl.members().isEmpty()) in.execStatements(decl.members(), state);
        state.define("run", new NativeFn("run", a -> { // a nested block, read with the same state
            if (!(a.get(0) instanceof RBlock inner)) throw RbisException.type("run() reads a block, not " + Values.typeName(a.get(0)) + ".");
            return read(in, inner, state);
        }), false);
        if (decl.onStart() != null) body(in, decl.onStart(), new Env(state));
        List<Object> results = read(in, block, state);
        if (decl.onEnd() == null) return results;
        Env end = new Env(state);
        end.define("results", results); // what the phrases gave
        return body(in, decl.onEnd(), end);
    }

    /** The values the phrases gave (leaving out nils). */
    private List<Object> read(Interpreter in, RBlock block, Env state) {
        List<Object> results = new ArrayList<>();
        int i = 0, n = block.items.size();
        while (i < n) {
            Gil.checkpoint();
            Failure fail = new Failure();
            Map<String, Object> bound = new LinkedHashMap<>();
            Node.Phrase hit = null;
            int end = -1;
            for (Node.Phrase ph : decl.phrases()) {
                bound.clear();
                end = match(in, ph, 0, block, i, block.lines.get(i), bound, fail);
                if (end >= 0) {
                    hit = ph;
                    break;
                }
            }
            if (hit == null) throw noFit(block, i, fail);
            Env scope = new Env(state);
            for (Node.PhrasePart part : hit.parts()) {
                if (part.slot() != null) scope.define(part.slot(), bound.get(part.slot()));
            }
            Object r = body(in, hit.body(), scope);
            if (r != null) results.add(r);
            i = end;
        }
        return results;
    }

    private static Object body(Interpreter in, Node body, Env scope) {
        try {
            if (body instanceof Node.Block b) return in.execStatements(b.stmts(), scope);
            return in.eval(body, scope);
        } catch (Interpreter.ReturnSignal r) {
            return r.value;
        }
    }

    /** Where matching got furthest, to say what was wanted. */
    private static final class Failure {
        int at = -1;
        Node.Phrase phrase;
        String wanted;

        void note(Node.Phrase ph, int item, String what) {
            if (item > at) {
                at = item;
                phrase = ph;
                wanted = what;
            }
        }
    }

    /**
     * Matches parts[pi..] from item {@code ii}, staying on {@code line}. Gives the index after the match, or -1.
     * Optional parts and slots that take several values try the longest way first, then back off.
     */
    private int match(Interpreter in, Node.Phrase ph, int pi, RBlock b, int ii, int line, Map<String, Object> bound, Failure fail) {
        List<Node.PhrasePart> parts = ph.parts();
        if (pi == parts.size()) return ii;
        Node.PhrasePart part = parts.get(pi);
        int n = b.items.size();
        boolean here = ii < n && b.lines.get(ii) == line;
        int r = -1;
        if (part.word() != null) {
            if (here && b.items.get(ii) instanceof Sym s && s.name.equals(part.word())) {
                r = match(in, ph, pi + 1, b, ii + 1, line, bound, fail);
            } else {
                fail.note(ph, ii, "the word " + part.word());
            }
        } else if (part.many()) {
            int k = ii;
            while (k < n && b.lines.get(k) == line && fits(in, b.items.get(k), part.type())) k++;
            if (k == ii) fail.note(ph, ii, wanted(part));
            for (int stop = k; stop > ii && r < 0; stop--) {
                bound.put(part.slot(), new ArrayList<>(b.items.subList(ii, stop)));
                r = match(in, ph, pi + 1, b, stop, line, bound, fail);
            }
            if (r < 0) bound.remove(part.slot());
        } else if (here && fits(in, b.items.get(ii), part.type())) {
            bound.put(part.slot(), b.items.get(ii));
            r = match(in, ph, pi + 1, b, ii + 1, line, bound, fail);
            if (r < 0) bound.remove(part.slot());
        } else {
            fail.note(ph, ii, wanted(part));
        }
        if (r < 0 && part.optional()) {
            if (part.slot() != null) bound.put(part.slot(), part.many() ? new ArrayList<>() : null);
            r = match(in, ph, pi + 1, b, ii, line, bound, fail);
            if (r < 0 && part.slot() != null) bound.remove(part.slot());
        }
        return r;
    }

    private boolean fits(Interpreter in, Object v, TypeRef t) {
        if (v instanceof Sym s && starters.contains(s.name)) return false;
        if (t == null) return true;
        return Types.matches(in, v, t, env);
    }

    private static String wanted(Node.PhrasePart p) {
        String type = p.type() == null ? "a value" : article(p.type().toString());
        return (p.many() ? "one or more of " : "") + type + " for " + p.slot();
    }

    private static String article(String type) {
        return ("AEIOU".indexOf(Character.toUpperCase(type.charAt(0))) >= 0 ? "an " : "a ") + type;
    }

    static String describe(Object v) {
        if (v instanceof Sym s) return "the word " + s.name;
        if (v == null) return "the end of the line";
        return RBlock.show(v) + " (" + Values.typeName(v) + ")";
    }

    private RbisException noFit(RBlock b, int i, Failure fail) {
        int line = b.lines.get(i);
        StringBuilder text = new StringBuilder();
        for (int k = i; k < b.items.size() && b.lines.get(k) == line; k++) {
            if (!text.isEmpty()) text.append(' ');
            text.append(RBlock.show(b.items.get(k)));
        }
        String msg = shown + " can't read \"" + text + "\".";
        int at = Math.max(i, fail.at);
        if (fail.at <= i) { // nothing got past the first item
            msg += " No phrase starts with " + describe(b.items.get(i)) + ".";
        } else if (fail.phrase != null) {
            Object found = at < b.items.size() && b.lines.get(at) == line ? b.items.get(at) : null;
            msg += " Closest phrase: " + phraseText(fail.phrase) + ", which wanted " + fail.wanted + " but found "
                    + describe(found) + ".";
        }
        RError e = RError.of("DialectError", msg);
        e.hint("Its phrases are: " + String.join(" | ", decl.phrases().stream().map(RDialect::phraseText).toList()));
        if (b.source != null) {
            int idx = Math.min(at, b.items.size() - 1);
            if (b.lines.get(idx) != line) idx = i;
            e.line = b.lines.get(idx);
            e.sourceName = b.source.name();
            e.where = shown;
            e.fields.put("__source", b.source);
            e.fields.put("__col", (long) (int) b.cols.get(idx));
        }
        return e.raise();
    }

    static String phraseText(Node.Phrase ph) {
        StringBuilder sb = new StringBuilder();
        for (Node.PhrasePart p : ph.parts()) {
            if (!sb.isEmpty()) sb.append(' ');
            if (p.word() != null) sb.append(p.word());
            else sb.append('(').append(p.slot()).append(p.type() == null ? "" : ": " + p.type()).append(p.many() ? "..." : "").append(')');
            if (p.optional()) sb.append('?');
        }
        return sb.toString();
    }

    private String example() {
        return shown + " #[ " + phraseText(decl.phrases().get(0)) + " ]";
    }

    /** Members: {@code phrases()} lists them, {@code read(block)} is the same as calling it. */
    public Object member(Interpreter in, String name) {
        return switch (name) {
            case "phrases" -> new NativeFn("phrases", a -> {
                List<Object> out = new ArrayList<>();
                for (Node.Phrase ph : decl.phrases()) out.add(phraseText(ph));
                return out;
            });
            case "read", "run" -> new NativeFn(name, a -> call(in, a));
            case "name" -> decl.name();
            default -> Methods.NONE;
        };
    }
}
