package xyz.etworks.rbiscript.lang;

import xyz.etworks.rbiscript.lang.Node.*;
import xyz.etworks.rbiscript.lang.Token.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Builds the syntax tree, following rbiscript.ebnf. Expressions are parsed by precedence climbing, lowest first:
 * assignment, ternary, {@code ??}, {@code or}, {@code and}, {@code not}, equality/{@code in}/{@code is}, comparison,
 * ranges, {@code | ^ &}, shifts, {@code + -}, {@code * / %}, {@code as}, unary, {@code **}, postfix.
 */
public final class Parser {

    private static final Set<String> BUILTIN_TYPES = Set.of(
            "int", "Int", "float", "Float", "double", "Double", "string", "String", "str", "bool", "Bool", "list",
            "List", "map", "Map", "table", "Table", "any", "Any", "void", "Void", "u8", "u16", "u32", "u64", "i8",
            "i16", "i32", "i64", "f32", "f64", "Symbol", "Path", "Fn", "Error", "null");

    private final Source src;
    private final List<Token> t;
    private int p;
    /** In if/while/for/match headers a '{' starts the block, never a struct literal or trailing block. */
    private boolean noBlock;
    /** Inside #[ ... ]: a #[ after a value starts a nested block there, not a call. */
    private int quotedDepth;
    /** While reading the delay of {@code after d => x}, {@code d =>} is not a lambda. */
    private boolean noArrowLambda;
    /** How many {@code _} placeholders have been read: a call argument with one becomes a lambda ({@code where(_.ok)}). */
    private int placeholders;

    public Parser(Source src) {
        this(src, new Lexer(src).tokens());
    }

    Parser(Source src, List<Token> tokens) {
        this.src = src;
        this.t = new ArrayList<>(tokens);
    }

    public static Block parse(Source src) {
        return new Parser(src).program();
    }

    /** Parses a single expression (used for {@code {expr}} inside strings and shell lines). */
    public static Node expression(Source src, String text, int line, int col) {
        Parser ps = new Parser(src, new Lexer(src, text, line, col).tokens());
        ps.skipNewlines();
        Node e = ps.expr();
        ps.skipNewlines();
        if (ps.peek().kind() != Kind.EOF) {
            throw ps.err(ps.peek(), "Unexpected " + ps.peek().describe() + " inside {...}.", "Only one expression fits in {...}.");
        }
        return e;
    }

    public Block program() {
        List<Node> stmts = new ArrayList<>();
        skipSeparators();
        while (peek().kind() != Kind.EOF) {
            stmts.add(statement());
            endStatement();
            skipSeparators();
        }
        return new Block(new Pos(1, 1), stmts);
    }

    // ============================================================================================== statements

    private Node statement() {
        Token tok = peek();
        List<Decorator> decorators = decorators();
        String vis = visibility();
        boolean isStatic = false;
        if (peek().isWord("static")) {
            next();
            isStatic = true;
        }
        Token k = peek();
        if (k.kind() == Kind.SHELL) {
            next();
            Node line = new ShellLine(pos(k), templateParts(k, true), k.text());
            if (peek().isWord("or") && peek(1).isOp("{")) { // $ cmd or { ... }: a failure runs the block instead
                Token o = next();
                return new OrElse(pos(o), line, block());
            }
            return line;
        }
        if (k.kind() == Kind.IDENT) {
            switch (k.text()) {
                case "let", "var", "const" -> {
                    return varDecl(decorators, vis);
                }
                case "fn" -> {
                    if (peek(1).kind() == Kind.IDENT) return fnDecl(decorators, vis, isStatic);
                }
                case "class", "struct", "behavior", "view", "script", "grain" -> {
                    if (peek(1).kind() == Kind.IDENT) return classDecl(decorators);
                }
                case "supervisor" -> {
                    if (peek(1).kind() == Kind.IDENT) return supervisorDecl();
                }
                case "with" -> {
                    if (peek(1).kind() == Kind.IDENT && !peek(1).isOp("=")) {
                        Token w = next();
                        Node value = condition();
                        skipNewlines();
                        if (!peek().isOp("{")) throw err(peek(), "Expected a block { ... } after with " + "...", "For example: with caps(read: [p\"~/notes\"]) { ... }");
                        return new With(pos(w), value, block());
                    }
                }
                case "assert" -> { // assert cond [, "message"], also written assert(cond, "message")
                    if (!peek(1).isOp("=") && !peek(1).isOp(".") && peek(1).kind() != Kind.NEWLINE && peek(1).kind() != Kind.EOF) {
                        Token kw = next();
                        Token first = peek();
                        Node cond = expr();
                        Token last = t.get(p - 1);
                        Node message = null;
                        if (peek().isOp(",")) {
                            next();
                            message = expr();
                        } else if (cond instanceof TupleLit t && t.items().size() == 2 && first.isOp("(")) {
                            message = t.items().get(1);
                            cond = t.items().get(0);
                        }
                        return new Assert(pos(kw), cond, message, sourceSpan(first, last));
                    }
                }
                case "extern" -> {
                    if ((peek(1).kind() == Kind.STRING || peek(1).kind() == Kind.RAW_STRING) && peek(2).isWord("fn")) {
                        Token kw = next();
                        String lib = next().text();
                        next(); // fn
                        String name = ident("the C function's name");
                        expectOp("(");
                        List<Param> ps = params(")", null);
                        for (Param p : ps) {
                            if (p.type() == null) {
                                throw err(kw, "extern fn " + name + ": every parameter needs a C type, like (x: f64) or (s: string).",
                                        "C types: i8-i64, u8-u64, f32, f64, bool, string (char*), pointers (*u8, *mut i32).");
                            }
                        }
                        TypeRef ret = returnType();
                        return new Extern(pos(kw), lib, name, ps, ret);
                    }
                }
                case "layout" -> {
                    if (peek(1).kind() == Kind.IDENT && (peek(2).isOp("{") || peek(2).isWord("packed"))) return layoutDecl();
                }
                case "platform" -> {
                    if (peek(1).kind() == Kind.IDENT && (peek(2).isOp("{") || peek(2).isOp("("))) {
                        Token kw = next();
                        String name = ident("the platform's name");
                        List<Arg> args = peek().isOp("(") ? callArgs() : List.of();
                        for (Arg a : args) {
                            if (a.name() == null) {
                                throw err(kw, "A platform's settings are named, like platform " + name + "(read: [p\"~/notes\"]).",
                                        "Settings: read, write, run, net, env (what the platform itself may touch).");
                            }
                        }
                        skipNewlines();
                        return new Platform(pos(kw), name, args, block());
                    }
                }
                case "app" -> {
                    if (peek(1).kind() == Kind.STRING && peek(2).isWord("uses") || peek(1).isWord("uses")) return appRest(next());
                }
                case "dialect" -> {
                    if (peek(1).kind() == Kind.IDENT && (peek(2).isOp("{") || peek(2).kind() == Kind.NEWLINE)) return dialectDecl();
                }
                case "rule" -> {
                    if (peek(1).kind() == Kind.STRING || peek(1).kind() == Kind.RAW_STRING) return ruleDecl();
                }
                case "service" -> {
                    if (peek(1).kind() == Kind.IDENT && (peek(2).isOp("(") || peek(2).isOp("{"))) return serviceDecl();
                }
                case "interface" -> {
                    if (peek(1).kind() == Kind.IDENT) return interfaceDecl();
                }
                case "impl" -> {
                    if (peek(1).kind() == Kind.IDENT) return implDecl();
                }
                case "enum" -> {
                    if (peek(1).kind() == Kind.IDENT) return enumDecl();
                }
                case "type" -> {
                    if (peek(1).kind() == Kind.IDENT && peek(2).isOp("=")) return typeAlias();
                }
                case "import" -> {
                    return importStmt();
                }
                case "fuzz" -> { // fuzz "name" (s: String, n: Int) { ... }: run with many made-up values
                    if ((peek(1).kind() == Kind.STRING || peek(1).kind() == Kind.RAW_STRING) && peek(2).isOp("(")) {
                        next();
                        String title = next().text();
                        expectOp("(");
                        List<Param> ps = params(")", null);
                        if (ps.isEmpty()) throw err(k, "A fuzz block needs at least one typed parameter to fill in.", "fuzz \"" + title + "\" (text: String) { ... }");
                        for (Param p : ps) {
                            if (p.type() == null) {
                                throw err(k, "fuzz needs a type for '" + p.name() + "', so it knows what values to make.",
                                        "fuzz \"" + title + "\" (" + p.name() + ": String) { ... }");
                            }
                        }
                        Block body = block();
                        return new FnDecl(pos(k), title, List.of(), ps, null, body,
                                List.of(new Decorator("fuzz", List.of())), null, false, false);
                    }
                }
                case "test", "bench" -> {
                    if ((peek(1).kind() == Kind.STRING || peek(1).kind() == Kind.RAW_STRING) && peek(2).isOp("{")) {
                        next();
                        String title = next().text();
                        Block body = block();
                        return new FnDecl(pos(k), title, List.of(), List.of(), null, body,
                                List.of(new Decorator(k.text(), List.of())), null, false, false);
                    }
                }
                case "if" -> {
                    return ifStmt();
                }
                case "for" -> {
                    return forStmt();
                }
                case "while" -> {
                    next();
                    Node cond = condition();
                    return new While(pos(k), cond, block());
                }
                case "loop" -> {
                    next();
                    return new Loop(pos(k), block());
                }
                case "try" -> {
                    return tryStmt();
                }
                case "return" -> {
                    next();
                    Node v = atStatementEnd() ? null : expr();
                    return postfixCond(new Return(pos(k), v));
                }
                case "break" -> {
                    next();
                    return postfixCond(new Break(pos(k)));
                }
                case "continue" -> {
                    next();
                    return postfixCond(new Continue(pos(k)));
                }
                case "throw" -> {
                    next();
                    return postfixCond(new Throw(pos(k), expr()));
                }
                case "defer" -> {
                    next();
                    Node body = peek().isOp("{") ? block() : expr();
                    return new Defer(pos(k), body);
                }
                case "unsafe" -> {
                    if (peek(1).isOp("{")) {
                        next();
                        return new Unsafe(pos(k), block());
                    }
                }
                case "using" -> {
                    return usingStmt();
                }
                case "expect" -> {
                    if (peek(1).kind() == Kind.SHELL || peek(1).kind() == Kind.STRING) return expectStmt();
                }
                default -> {
                }
            }
        }
        VarDecl typed = typedVarDecl(decorators, vis);
        if (typed != null) return typed;
        if (!decorators.isEmpty() || vis != null) {
            throw err(tok, "A decorator or pub/priv must come before a declaration.", "For example: @expose var mirror: GameObject");
        }
        Node e = expr();
        return postfixCond(new ExprStmt(e.pos(), e));
    }

    private static final Set<String> NOT_TYPES = Set.of(
            "not", "await", "spawn", "after", "return", "throw", "defer", "match", "new", "yield", "if", "for", "while",
            "in", "is", "as", "and", "or", "unless", "else", "true", "false", "null", "self", "this", "super", "loop",
            "break", "continue", "import", "fn", "let", "var", "const", "on", "init", "body", "pub", "priv", "static",
            "unsafe", "using", "try", "catch", "finally", "coroutine", "chan", "expect");

    /**
     * C#/Java style {@code Type name}: if the next tokens are a type followed by a name, reads the type and returns it
     * (leaving the name next); otherwise reads nothing and returns null.
     */
    private TypeRef typeBeforeName() {
        Token first = peek();
        if (!(first.kind() == Kind.IDENT || first.isOp("[") || first.isOp("(") || first.isOp("*"))) return null;
        if (first.kind() == Kind.IDENT && NOT_TYPES.contains(first.text())) return null;
        if (first.kind() == Kind.IDENT && peek(1).kind() != Kind.IDENT && !peek(1).isOp("<") && !peek(1).isOp("?")
                && !peek(1).isOp("[") && !peek(1).isOp(".") && !peek(1).isOp("|")) {
            return null;
        }
        int save = p;
        try {
            TypeRef t = type();
            Token n = peek();
            if (n.kind() == Kind.IDENT && !NOT_TYPES.contains(n.text())) return t;
        } catch (SyntaxError | NumberFormatException ignored) {
            // not a type after all
        }
        p = save;
        return null;
    }

    /** {@code int count = 0}: a C#-style declaration (a var). */
    private VarDecl typedVarDecl(List<Decorator> decorators, String vis) {
        int save = p;
        Token start = peek();
        TypeRef type = typeBeforeName();
        if (type == null) return null;
        Token nameTok = peek();
        Token after = peek(1);
        boolean ends = after.isOp("=") || after.kind() == Kind.NEWLINE || after.kind() == Kind.EOF || after.isOp(";")
                || after.isOp("}") || after.isOp(",") || after.isWord("on_change") || (after.isOp("{") && (peek(2).isWord("get") || peek(2).isWord("set")));
        if (!ends) {
            p = save;
            return null;
        }
        next();
        boolean readonly = false;
        if (peek().isOp("{")) {
            next();
            boolean set = false;
            while (!peek().isOp("}")) {
                Token acc = next();
                if (acc.isWord("set")) set = true;
            }
            next();
            readonly = !set;
        }
        Node init = null;
        if (peek().isOp("=")) {
            next();
            skipNewlines();
            init = expr();
        }
        String hookParam = null;
        Block hook = null;
        if (peek().isWord("on_change")) {
            next();
            expectOp("(");
            hookParam = ident("the new value's name");
            expectOp(")");
            hook = block();
        }
        return new VarDecl(pos(start), "var", nameTok.text(), null, type, init, hookParam, hook, decorators, vis, readonly);
    }

    private Node postfixCond(Node stmt) {
        if (peek().isWord("if") || peek().isWord("unless")) {
            boolean unless = next().text().equals("unless");
            Node cond = expr();
            return new CondStmt(stmt.pos(), stmt, cond, unless);
        }
        return stmt;
    }

    private List<Decorator> decorators() {
        List<Decorator> out = new ArrayList<>();
        while (peek().isOp("@")) {
            next();
            String name = ident("a decorator name");
            List<Arg> args = List.of();
            if (peek().isOp("(") && !peek().spaceBefore()) args = callArgs();
            out.add(new Decorator(name, args));
            skipNewlines();
        }
        return out;
    }

    private String visibility() {
        if (peek().isWord("pub") || peek().isWord("priv") || peek().isWord("public") || peek().isWord("private")) {
            String v = next().text();
            return v.startsWith("pub") ? "pub" : "priv";
        }
        return null;
    }

    private VarDecl varDecl(List<Decorator> decorators, String vis) {
        Token k = next();
        String name = null;
        List<String> names = null;
        if (peek().isOp("[") || peek().isOp("(")) {
            String close = next().text().equals("[") ? "]" : ")";
            names = new ArrayList<>();
            while (!peek().isOp(close)) {
                names.add(ident("a name to unpack into"));
                if (!peek().isOp(close)) expectOp(",");
            }
            expectOp(close);
        } else {
            name = ident("a variable name");
        }
        TypeRef type = null;
        if (peek().isOp(":")) {
            next();
            type = type();
        }
        Node init = null;
        if (peek().isOp("=")) {
            next();
            skipNewlines();
            init = expr();
        } else if (names != null) {
            throw err(peek(), "Unpacking needs a value: let [a, b] = something.", null);
        }
        String hookParam = null;
        Block hook = null;
        if (peek().isWord("on_change")) {
            next();
            expectOp("(");
            hookParam = ident("the new value's name");
            expectOp(")");
            hook = block();
        }
        return new VarDecl(pos(k), k.text(), name, names, type, init, hookParam, hook, decorators, vis, false);
    }

    private FnDecl fnDecl(List<Decorator> decorators, String vis, boolean isStatic) {
        Token k = expectWord("fn");
        String name = ident("the function's name");
        List<String> generics = generics();
        expectOp("(");
        boolean[] hasSelf = {false};
        List<Param> params = params(")", hasSelf);
        TypeRef ret = returnType();
        Node body;
        if (peek().isOp("=>")) {
            next();
            skipNewlines();
            body = expr();
        } else if (peek().isOp("{")) {
            body = block();
        } else {
            body = null; // a signature (interfaces)
        }
        return new FnDecl(pos(k), name, generics, params, ret, body, decorators, vis, isStatic, hasSelf[0]);
    }

    private TypeRef returnType() {
        if (peek().isOp("->") || (peek().isOp(":"))) {
            next();
            return type();
        }
        return null;
    }

    private List<String> generics() {
        List<String> g = new ArrayList<>();
        if (peek().isOp("<")) {
            next();
            while (!peek().isOp(">")) {
                g.add(ident("a generic name"));
                if (!peek().isOp(">")) expectOp(",");
            }
            next();
        }
        return g;
    }

    /** Reads parameters up to {@code close}; a leading {@code self} / {@code mut self} is noted, not listed. */
    private List<Param> params(String close, boolean[] hasSelf) {
        List<Param> ps = new ArrayList<>();
        skipNewlines();
        while (!peek().isOp(close)) {
            boolean mutable = false;
            boolean rest = false;
            if (peek().isWord("mut")) {
                next();
                mutable = true;
            }
            if (peek().isOp("...")) {
                next();
                rest = true;
            }
            Token nameTok = peek();
            String name;
            TypeRef type = typeBeforeName();
            if (type == null && (nameTok.isWord("self") || nameTok.isWord("this"))) {
                next();
                name = "self";
            } else {
                name = ident("a parameter name");
            }
            if (type == null && peek().isOp(":")) {
                next();
                type = type();
            }
            Node def = null;
            if (peek().isOp("=")) {
                next();
                def = expr();
            }
            if (name.equals("self") && ps.isEmpty() && hasSelf != null && type == null) {
                hasSelf[0] = true;
            } else {
                ps.add(new Param(name, type, def, mutable, rest));
            }
            skipNewlines();
            if (!peek().isOp(close)) {
                expectOp(",");
                skipNewlines();
            }
        }
        expectOp(close);
        return ps;
    }

    private ClassDecl classDecl(List<Decorator> decorators) {
        Token k = next();
        String kind = k.text();
        String name = ident("the " + kind + "'s name");
        List<String> generics = generics();
        List<TypeRef> supers = new ArrayList<>();
        while (peek().isOp(":") || peek().isWord("implements") || peek().isWord("extends") || peek().isOp(",")) {
            next();
            supers.add(type());
        }
        skipNewlines();
        expectOp("{");
        List<VarDecl> fields = new ArrayList<>();
        List<FnDecl> methods = new ArrayList<>();
        List<FnDecl> events = new ArrayList<>();
        FnDecl init = null;
        Block body = null;
        List<ClassDecl> states = new ArrayList<>();
        skipMemberSeparators();
        while (!peek().isOp("}")) {
            Token start = peek();
            if (start.isWord("state") && peek(1).kind() == Kind.IDENT && peek(2).isOp("{")) {
                states.add(stateDecl());
                skipMemberSeparators();
                continue;
            }
            List<Decorator> decs = decorators();
            String vis = visibility();
            boolean isStatic = false;
            boolean readonly = false;
            while (peek().isWord("static") || peek().isWord("readonly")) {
                if (next().text().equals("static")) isStatic = true;
                else readonly = true;
            }
            Token m = peek();
            if (m.isWord("let") || m.isWord("var") || m.isWord("const")) {
                fields.add(varDecl(decs, vis));
            } else if (m.isWord("fn")) {
                methods.add(fnDecl(decs, vis, isStatic));
            } else if (m.isWord("init") && peek(1).isOp("(")) {
                next();
                expectOp("(");
                List<Param> ps = params(")", null);
                if (init != null) throw err(m, name + " already has an init.", "One init per type; use default values for optional parts.");
                init = new FnDecl(pos(m), "init", List.of(), ps, null, block(), decs, vis, false, true);
            } else if (m.isWord("on") && peek(1).kind() == Kind.IDENT) {
                next();
                String event = ident("an event name");
                List<Param> ps = List.of();
                if (event.equals("event") && peek().isOp("(") && peek(1).kind() == Kind.SYMBOL) { // on event(:name, data)
                    next();
                    event = "event:" + next().text();
                    if (peek().isOp(",")) {
                        next();
                        ps = params(")", null);
                    } else {
                        expectOp(")");
                    }
                } else if (peek().isOp("(")) {
                    next();
                    ps = params(")", null);
                }
                events.add(new FnDecl(pos(m), event, List.of(), ps, null, eventBody(), decs, null, false, true));
            } else if (m.isWord("body") && peek(1).isOp("{")) {
                next();
                body = block();
            } else if (m.kind() == Kind.IDENT && peek(1).isOp(":")) {
                fields.add(fieldDecl(decs, vis, readonly));
            } else if (typedVarDecl(decs, vis) instanceof VarDecl tf) {
                fields.add(readonly ? new VarDecl(tf.pos(), tf.kind(), tf.name(), null, tf.type(), tf.init(), tf.hookParam(),
                        tf.hook(), tf.decorators(), tf.vis(), true) : tf);
            } else {
                throw err(start, "Unexpected " + start.describe() + " inside " + kind + " " + name + ".",
                        "Members are fields (name: Type = value), let/var, fn, init(...), on event { } or body { }.");
            }
            skipMemberSeparators();
        }
        expectOp("}");
        return new ClassDecl(pos(k), kind, name, generics, supers, fields, methods, init, events, body, decorators, states);
    }

    /** {@code state Workout { on enter { } fn on_tick() { } on exit { } }} inside a class. */
    /** An event handler's body: a block, or {@code => expr}. */
    private Node eventBody() {
        if (peek().isOp("=>")) {
            next();
            skipNewlines();
            return expr();
        }
        return block();
    }

    private ClassDecl stateDecl() {
        Token k = next();
        String name = ident("the state's name");
        expectOp("{");
        List<FnDecl> methods = new ArrayList<>();
        List<FnDecl> events = new ArrayList<>();
        skipMemberSeparators();
        while (!peek().isOp("}")) {
            List<Decorator> decs = decorators();
            Token m = peek();
            if (m.isWord("fn")) {
                methods.add(fnDecl(decs, null, false));
            } else if (m.isWord("on") && peek(1).kind() == Kind.IDENT) {
                next();
                String event = ident("an event name");
                List<Param> ps = List.of();
                if (peek().isOp("(")) {
                    next();
                    ps = params(")", null);
                }
                events.add(new FnDecl(pos(m), event, List.of(), ps, null, eventBody(), decs, null, false, true));
            } else {
                throw err(m, "A state holds fn methods and on enter / on exit / on event blocks.", null);
            }
            skipMemberSeparators();
        }
        expectOp("}");
        return new ClassDecl(pos(k), "state", name, List.of(), List.of(), List.of(), methods, null, events, null, List.of(), List.of());
    }

    /** {@code name: Type [= value]}, or a property {@code name: Type { get; set; }}. */
    private VarDecl fieldDecl(List<Decorator> decs, String vis, boolean readonly) {
        Token n = next();
        expectOp(":");
        TypeRef type = type();
        if (peek().isOp("{") && (peek(1).isWord("get") || peek(1).isWord("set"))) {
            next();
            boolean set = false;
            while (!peek().isOp("}")) {
                Token acc = next();
                if (acc.isWord("set")) set = true;
                else if (!acc.isWord("get") && !acc.isOp(";")) throw err(acc, "A property lists get; and set;.", null);
            }
            next();
            readonly = readonly || !set;
        }
        Node init = null;
        if (peek().isOp("=")) {
            next();
            init = expr();
        }
        return new VarDecl(pos(n), "var", n.text(), null, type, init, null, null, decs, vis, readonly);
    }

    private InterfaceDecl interfaceDecl() {
        Token k = next();
        String name = ident("the interface's name");
        skipNewlines();
        expectOp("{");
        List<VarDecl> fields = new ArrayList<>();
        List<FnDecl> methods = new ArrayList<>();
        skipMemberSeparators();
        while (!peek().isOp("}")) {
            if (peek().isWord("fn")) methods.add(fnDecl(List.of(), null, false));
            else fields.add(fieldDecl(List.of(), null, false));
            skipMemberSeparators();
        }
        expectOp("}");
        return new InterfaceDecl(pos(k), name, fields, methods);
    }

    private ImplDecl implDecl() {
        Token k = next();
        String name = ident("the type to add methods to");
        generics();
        List<TypeRef> supers = new ArrayList<>();
        while (peek().isOp(":") || peek().isWord("implements") || peek().isOp(",")) {
            next();
            supers.add(type());
        }
        skipNewlines();
        expectOp("{");
        List<FnDecl> methods = new ArrayList<>();
        skipMemberSeparators();
        while (!peek().isOp("}")) {
            List<Decorator> decs = decorators();
            String vis = visibility();
            boolean isStatic = false;
            if (peek().isWord("static")) {
                next();
                isStatic = true;
            }
            methods.add(fnDecl(decs, vis, isStatic));
            skipMemberSeparators();
        }
        expectOp("}");
        return new ImplDecl(pos(k), name, supers, methods);
    }

    private EnumDecl enumDecl() {
        Token k = next();
        String name = ident("the enum's name");
        generics();
        skipNewlines();
        expectOp("{");
        List<EnumVariant> variants = new ArrayList<>();
        List<FnDecl> methods = new ArrayList<>();
        skipMemberSeparators();
        while (!peek().isOp("}")) {
            if (peek().isWord("fn") || peek().isWord("static")) {
                boolean st = false;
                if (peek().isWord("static")) {
                    next();
                    st = true;
                }
                methods.add(fnDecl(List.of(), null, st));
            } else {
                String v = ident("a variant name");
                List<String> fieldNames = new ArrayList<>();
                List<TypeRef> types = new ArrayList<>();
                if (peek().isOp("(")) {
                    next();
                    int idx = 0;
                    while (!peek().isOp(")")) {
                        if (peek().kind() == Kind.IDENT && peek(1).isOp(":")) {
                            fieldNames.add(next().text());
                            next();
                        } else {
                            fieldNames.add("_" + idx);
                        }
                        types.add(type());
                        idx++;
                        if (!peek().isOp(")")) expectOp(",");
                    }
                    next();
                }
                variants.add(new EnumVariant(v, fieldNames, types));
            }
            skipMemberSeparators();
        }
        expectOp("}");
        return new EnumDecl(pos(k), name, variants, methods);
    }

    private TypeAlias typeAlias() {
        Token k = next();
        String name = ident("the type's name");
        expectOp("=");
        return new TypeAlias(pos(k), name, type());
    }

    private Import importStmt() {
        Token k = next();
        String path;
        boolean file = false;
        if (peek().kind() == Kind.STRING || peek().kind() == Kind.RAW_STRING) {
            path = next().text();
            file = true;
        } else {
            StringBuilder sb = new StringBuilder(ident("a module name"));
            while (peek().isOp(".")) {
                next();
                sb.append('.').append(ident("a module name"));
            }
            path = sb.toString();
        }
        String alias = null;
        if (peek().isWord("as")) {
            next();
            alias = ident("a name for the module");
        }
        return new Import(pos(k), path, alias, file);
    }

    private Node ifStmt() {
        Token k = next();
        Node cond = condition();
        Block then = block();
        Node otherwise = null;
        int save = p;
        skipNewlines();
        if (peek().isWord("else")) {
            next();
            if (peek().isWord("if")) otherwise = ifStmt();
            else otherwise = block();
        } else {
            p = save;
        }
        return new If(pos(k), cond, then, otherwise);
    }

    private Node forStmt() {
        Token k = next();
        List<String> vars = new ArrayList<>();
        if (peek().isOp("(") || peek().isOp("[")) {
            String close = next().text().equals("(") ? ")" : "]";
            while (!peek().isOp(close)) {
                vars.add(ident("a loop variable"));
                if (!peek().isOp(close)) expectOp(",");
            }
            next();
        } else {
            vars.add(ident("a loop variable"));
            while (peek().isOp(",")) {
                next();
                vars.add(ident("a loop variable"));
            }
        }
        expectWord("in");
        Node iter = condition();
        return new For(pos(k), vars, iter, block());
    }

    private Node tryStmt() {
        Token k = next();
        Block body = block();
        List<Catch> catches = new ArrayList<>();
        Block fin = null;
        while (true) {
            int save = p;
            skipNewlines();
            if (peek().isWord("catch")) {
                next();
                TypeRef type = null;
                String name = null;
                if (peek().isOp("(")) {
                    next();
                    if (peek().kind() == Kind.IDENT && peek(1).kind() == Kind.IDENT) { // (Type name)
                        type = type();
                        name = ident("the error's name");
                    } else {
                        name = ident("the error's name");
                        if (peek().isOp(":")) {
                            next();
                            type = type();
                        }
                    }
                    expectOp(")");
                } else if (peek().kind() == Kind.IDENT) {
                    name = next().text();
                }
                catches.add(new Catch(type, name, block()));
            } else if (peek().isWord("finally")) {
                next();
                fin = block();
                break;
            } else {
                p = save;
                break;
            }
        }
        if (catches.isEmpty() && fin == null) {
            throw err(peek(), "try needs a catch or a finally.", "try { ... } catch (e) { print(e.message) }");
        }
        return new Try(pos(k), body, catches, fin);
    }

    private Node serviceDecl() {
        Token k = next();
        String name = ident("the service's name");
        List<Arg> args = peek().isOp("(") ? callArgs() : List.of();
        for (Arg a : args) {
            if (a.name() == null) {
                throw err(k, "A service's settings are named, like service " + name + "(start: :login, restart: :on_failure).",
                        "Settings: description, start, restart, after, env, args.");
            }
        }
        skipNewlines();
        return new Service(pos(k), name, args, block());
    }

    private Node ruleDecl() {
        Token k = next();
        Token name = next();
        if (!peek().isWord("when")) {
            throw err(peek(), "A rule says when it runs: rule " + quoted(name.text()) + " when <condition> { ... }",
                    "For example: rule \"low health\" when player.hp < 20 { print(\"Find a potion!\") }");
        }
        next();
        Node when = condition();
        skipNewlines();
        if (!peek().isOp("{")) throw err(peek(), "Expected the rule's block { ... } after its condition.", null);
        java.util.Set<String> reads = new java.util.LinkedHashSet<>();
        namesRead(when, reads);
        if (reads.isEmpty()) {
            throw err(k, "This rule's condition doesn't read any variables, so it could never change.",
                    "Rules run when something they look at changes, like rule \"dark\" when hour >= 21 { ... }");
        }
        return new Rule(pos(k), name.text(), when, block(), reads);
    }

    private static String quoted(String s) {
        return "\"" + s + "\"";
    }

    /** The variables and fields an expression looks at (so a rule knows when to check itself again). */
    public static void namesRead(Object o, java.util.Set<String> out) {
        if (o instanceof List<?> l) {
            for (Object x : l) namesRead(x, out);
            return;
        }
        if (!(o instanceof Record r)) return;
        if (r instanceof Ident id) out.add(id.name());
        if (r instanceof Member m) out.add("." + m.name());
        if (r instanceof Lambda) return; // a function inside the condition runs later, with its own names
        for (java.lang.reflect.RecordComponent c : r.getClass().getRecordComponents()) {
            try {
                Object v = c.getAccessor().invoke(r);
                if (v instanceof Record || v instanceof List<?>) namesRead(v, out);
            } catch (ReflectiveOperationException e) {
                // not part of the tree
            }
        }
    }

    // ---------------------------------------------------------------------------------------------- dialects

    /** {@code #[ ... ]}, after its opening {@code #[} (or a nested {@code [}). */
    private QuotedBlock quotedBlock(Pos at) {
        List<Node> items = new ArrayList<>();
        List<Integer> lines = new ArrayList<>();
        List<Integer> cols = new ArrayList<>();
        quotedDepth++;
        boolean saveBlock = noBlock;
        noBlock = true;
        try {
            while (true) {
                Token x = peek();
                if (x.kind() == Kind.NEWLINE || x.isOp(";") || x.isOp(",")) {
                    next();
                    continue;
                }
                if (x.isOp("]")) {
                    next();
                    return new QuotedBlock(at, items, lines, cols);
                }
                if (x.kind() == Kind.EOF) {
                    throw err(x, "This #[ block is never closed.", "Close it with ] (it opened on line " + at.line() + ").");
                }
                int line = x.line();
                Node item;
                if (x.isOp("[") || x.isOp("#[")) {
                    next();
                    item = quotedBlock(pos(x));
                } else if (x.isOp("(")) {
                    next();
                    skipNewlines();
                    boolean save = noBlock;
                    noBlock = false;
                    item = expr();
                    noBlock = save;
                    skipNewlines();
                    expectOp(")");
                } else if (x.isOp("{")) {
                    item = lambdaBlock(x); // { ... } or { |on| ... }: code to run later
                } else if (x.isOp("-") && (peek(1).kind() == Kind.INT || peek(1).kind() == Kind.FLOAT
                        || peek(1).kind() == Kind.DECIMAL) && !peek(1).spaceBefore()) {
                    item = unary(); // -5, -2.5.sec
                } else if (x.kind() == Kind.IDENT) {
                    next();
                    item = switch (x.text()) {
                        case "true" -> new Lit(pos(x), Boolean.TRUE);
                        case "false" -> new Lit(pos(x), Boolean.FALSE);
                        case "null", "nil" -> new Lit(pos(x), null);
                        default -> new WordLit(pos(x), x.text());
                    };
                    if (peek().isOp(".") && !peek().spaceBefore()) {
                        throw err(peek(), "Inside #[ ], " + x.text() + " is just a word, so it has no fields.",
                                "To use a variable's value, put it in brackets: (" + x.text() + "." + peek(1).text() + ")");
                    }
                } else if (x.kind() == Kind.OP) {
                    if (x.isOp(")") || x.isOp("}")) throw err(x, "This " + x.text() + " doesn't close anything in the #[ ] block.", null);
                    next();
                    item = new WordLit(pos(x), x.text()); // > = + and friends are words too
                } else {
                    item = postfix(); // numbers (5.sec), strings ("{name}"), paths, :symbols, `commands`
                }
                items.add(item);
                lines.add(line);
                cols.add(x.col());
            }
        } finally {
            quotedDepth--;
            noBlock = saveBlock;
        }
    }

    private Node layoutDecl() {
        Token kw = next();
        String name = ident("the layout's name");
        boolean packed = false;
        if (peek().isWord("packed")) {
            next();
            packed = true;
        }
        skipNewlines();
        Token open = expectOp("{");
        List<LayoutField> fields = new ArrayList<>();
        skipMemberSeparators();
        while (!peek().isOp("}")) {
            if (peek().kind() == Kind.EOF) throw err(open, "This { is never closed.", null);
            String f = ident("a field's name");
            expectOp(":");
            StringBuilder type = new StringBuilder();
            if (peek().isOp("*")) {
                next();
                type.append('*');
                if (peek().isWord("mut")) {
                    next();
                    type.append("mut ");
                }
            }
            type.append(ident("the field's C type (u8, i32, f64, *u8...)"));
            int count = 1;
            if (peek().isOp("[") ) {
                next();
                Token n = next();
                if (n.kind() != Kind.INT) throw err(n, "An array field's length is a whole number: name: u8[16]", null);
                count = Integer.parseInt(n.text().replace("_", ""));
                expectOp("]");
            }
            List<BitField> bits = new ArrayList<>();
            if (peek().isOp("{")) {
                next();
                skipMemberSeparators();
                while (!peek().isOp("}")) {
                    String b = ident("a bit field's name");
                    expectOp(":");
                    Token w = next();
                    if (w.kind() != Kind.INT) throw err(w, "A bit field's width is a number of bits: ready: 1", null);
                    bits.add(new BitField(b, Integer.parseInt(w.text())));
                    skipMemberSeparators();
                }
                next();
            }
            fields.add(new LayoutField(f, type.toString(), count, bits));
            skipMemberSeparators();
        }
        next();
        if (fields.isEmpty()) throw err(kw, "A layout needs at least one field.", null);
        return new Layout(pos(kw), name, packed, fields);
    }

    /** At {@code {name: ...}} or {@code {"key": ...}}: a table literal, not a block (after =>). */
    private boolean tableAhead() {
        return peek().isOp("{") && (peek(1).kind() == Kind.IDENT || peek(1).kind() == Kind.STRING) && peek(2).isOp(":");
    }

    /** The code from {@code from} to {@code to}, as written (for assert messages). */
    private String sourceSpan(Token from, Token to) {
        String[] lines = src.text().split("\n", -1);
        if (from.line() < 1 || from.line() > lines.length) return "";
        String line = lines[from.line() - 1];
        int start = Math.max(0, from.col() - 1);
        int end = line.length();
        if (to.line() == from.line()) {
            int len = to.text().length() + (to.kind() == Kind.STRING || to.kind() == Kind.RAW_STRING ? 2 : 0);
            end = Math.min(line.length(), to.col() - 1 + len);
        }
        return start < end ? line.substring(start, end).strip() : line.strip();
    }

    /** After the word app: ["name"] uses P1, P2 { ... } */
    private Node appRest(Token kw) {
        String name = peek().kind() == Kind.STRING ? next().text() : "app";
        next(); // uses
        List<Node> platforms = new ArrayList<>();
        boolean save = noBlock;
        noBlock = true;
        platforms.add(postfix());
        while (peek().isOp(",")) {
            next();
            platforms.add(postfix());
        }
        noBlock = save;
        skipNewlines();
        if (!peek().isOp("{")) throw err(peek(), "Expected the app's block { ... } after its platforms.", null);
        return new App(pos(kw), name, platforms, block());
    }

    private Node dialectDecl() {
        Token k = next();
        String name = ident("the dialect's name");
        skipNewlines();
        Token open = expectOp("{");
        List<Node> members = new ArrayList<>();
        List<Phrase> phrases = new ArrayList<>();
        Node onStart = null, onEnd = null;
        skipSeparators();
        while (!peek().isOp("}")) {
            Token x = peek();
            if (x.kind() == Kind.EOF) throw err(open, "This { is never closed.", null);
            if (x.isWord("let") || x.isWord("var") || x.isWord("const")) {
                members.add(varDecl(List.of(), null));
            } else if (x.isWord("fn") && peek(1).kind() == Kind.IDENT) {
                members.add(fnDecl(List.of(), null, false));
            } else if (x.isWord("on") && (peek(1).isWord("start") || peek(1).isWord("end"))
                    && (peek(2).isOp("=>") || peek(2).isOp("{"))) {
                next();
                boolean start = next().isWord("start");
                Node body = phraseBody(x);
                if (start) onStart = body;
                else onEnd = body;
            } else {
                phrases.add(phrase());
            }
            skipSeparators();
        }
        next();
        if (phrases.isEmpty()) {
            throw err(k, "The dialect " + name + " has no phrases, so no block could fit it.",
                    "Add one, like: greet (who: Word) => print(\"hello\", who)");
        }
        return new Dialect(pos(k), name, members, phrases, onStart, onEnd);
    }

    private Phrase phrase() {
        Token first = peek();
        List<PhrasePart> parts = new ArrayList<>();
        while (!peek().isOp("=>") && !peek().isOp("{")) {
            Token x = next();
            if (x.kind() == Kind.NEWLINE || x.kind() == Kind.EOF || x.isOp("}")) {
                throw err(x, "A phrase needs => and what it does, like: allow (port: Int) => ports.push(port)", null);
            }
            if (x.isOp("(")) {
                String slot = ident("the slot's name");
                TypeRef type = null;
                if (peek().isOp(":")) {
                    next();
                    type = type();
                }
                boolean many = false;
                if (peek().isOp("...")) {
                    next();
                    many = true;
                }
                expectOp(")");
                parts.add(new PhrasePart(null, slot, type, optionalMark(), many));
            } else if (x.kind() == Kind.IDENT || x.kind() == Kind.STRING || x.kind() == Kind.RAW_STRING || x.kind() == Kind.OP) {
                if (x.isOp(")") || x.isOp("[") || x.isOp("]")) throw err(x, "Unexpected " + x.describe() + " in this phrase.", null);
                parts.add(new PhrasePart(x.text(), null, null, optionalMark(), false));
            } else {
                throw err(x, "A phrase is made of words and (slot: Type)s, not " + x.describe() + ".",
                        "Put a word in quotes to match it exactly: \"to\"");
            }
        }
        if (parts.isEmpty()) throw err(first, "This phrase has no words.", null);
        if (parts.get(0).optional()) throw err(first, "A phrase can't start with an optional part.", null);
        return new Phrase(pos(first), parts, phraseBody(first));
    }

    /** word? or (slot)? : the part can be left out. */
    private boolean optionalMark() {
        if (peek().isOp("?") && !peek().spaceBefore()) {
            next();
            return true;
        }
        return false;
    }

    private Node phraseBody(Token where) {
        if (peek().isOp("=>")) {
            next();
            skipNewlines();
            // => {count: n} is a table; => { ... } is a block
            boolean table = peek().isOp("{") && (peek(1).kind() == Kind.IDENT || peek(1).kind() == Kind.STRING)
                    && peek(2).isOp(":") || peek().isOp("{") && peek(1).isOp("}");
            return peek().isOp("{") && !table ? block() : expr();
        }
        if (peek().isOp("{")) return block();
        throw err(where, "Expected => or { after this phrase.", null);
    }

    // ---------------------------------------------------------------------------------------------- queries

    private static final java.util.Set<String> QUERY_WORDS =
            java.util.Set.of("from", "where", "group", "having", "order", "limit", "offset");

    /** After the word select: is this a query (a from comes before the statement ends)? */
    private boolean isQueryAhead() {
        // select = ..., x.select, f(select, ...) use it as a plain name; "select (a + b) from ..." is still a query
        if (peek().isOp(".") || peek().isOp("=") || peek().isOp(")") || peek().isOp(",")) return false;
        int depth = 0;
        for (int j = p; j < t.size(); j++) {
            Token x = t.get(j);
            if (x.kind() == Kind.EOF) return false;
            if (x.isOp("(") || x.isOp("[") || x.isOp("{")) depth++;
            else if (x.isOp(")") || x.isOp("]") || x.isOp("}")) {
                if (--depth < 0) return false;
            } else if (depth == 0 && x.isWord("from")) {
                return j > p;
            } else if (depth == 0 && (x.kind() == Kind.NEWLINE || x.isOp(";"))) {
                int q = j;
                while (q < t.size() && t.get(q).kind() == Kind.NEWLINE) q++;
                if (q < t.size() && t.get(q).isWord("from")) return j > p;
                if (x.isOp(";") || q >= t.size() || !t.get(q).isWord("from")) return false;
            }
        }
        return false;
    }

    /** Moves past line breaks only when the next line carries on the query. */
    private boolean queryWord(String w) {
        int q = p;
        while (q < t.size() && t.get(q).kind() == Kind.NEWLINE) q++;
        if (q < t.size() && t.get(q).isWord(w)) {
            p = q;
            return true;
        }
        return false;
    }

    private Node query(Pos at) {
        boolean distinct = false;
        if (peek().isWord("distinct") && peek(1).kind() != Kind.NEWLINE && !peek(1).isWord("from")) {
            next();
            distinct = true;
        }
        List<Column> columns = new ArrayList<>();
        boolean save = noBlock;
        noBlock = true;
        try {
            do {
                skipNewlines();
                String name = null;
                if (peek().kind() == Kind.IDENT && peek(1).isOp(":") && !QUERY_WORDS.contains(peek().text())) {
                    name = next().text();
                    next();
                }
                Node e = expr();
                columns.add(new Column(name != null ? name : columnName(e, columns.size()), e, name != null));
            } while (peek().isOp(",") && next() != null);
            if (!queryWord("from")) {
                throw err(peek(), "Expected from after the columns: select ... from x in list",
                        "For example: select p.name from p in people where p.age >= 18");
            }
            next();
            List<String> vars = new ArrayList<>();
            vars.add(ident("the name for each row (from p in people)"));
            while (peek().isOp(",")) {
                next();
                vars.add(ident("a second name"));
            }
            if (!peek().isWord("in")) {
                throw err(peek(), "Expected in: from " + vars.get(0) + " in <list>",
                        "The name before in stands for one row at a time.");
            }
            next();
            Node source = expr();
            Node where = null, groupBy = null, having = null, limit = null, offset = null;
            String into = null;
            List<OrderKey> order = new ArrayList<>();
            if (queryWord("where")) {
                next();
                where = expr();
            }
            if (queryWord("group")) {
                Token g = next();
                if (!peek().isWord("by")) throw err(peek(), "Expected by: group by <key> into <name>", null);
                next();
                groupBy = expr();
                if (!peek().isWord("into")) {
                    throw err(g, "Name the groups: group by " + "<key> into g",
                            "Then the columns, having and order by can use g.key, g.items and g.count.");
                }
                next();
                into = ident("a name for each group");
                if (queryWord("having")) {
                    next();
                    having = expr();
                }
            } else if (queryWord("having")) {
                throw err(peek(), "having filters groups, so it comes after group by ... into ...",
                        "To filter rows, use where.");
            }
            if (queryWord("order")) {
                next();
                if (!peek().isWord("by")) throw err(peek(), "Expected by: order by <key> [desc]", null);
                next();
                do {
                    skipNewlines();
                    Node key = expr();
                    boolean desc = false;
                    if (peek().isWord("desc") || peek().isWord("descending")) {
                        next();
                        desc = true;
                    } else if (peek().isWord("asc") || peek().isWord("ascending")) {
                        next();
                    }
                    order.add(new OrderKey(key, desc));
                } while (peek().isOp(",") && next() != null);
            }
            if (queryWord("limit")) {
                next();
                limit = expr();
            }
            if (queryWord("offset")) {
                next();
                offset = expr();
            }
            return new Query(at, distinct, columns, vars, source, where, groupBy, into, having, order, limit, offset);
        } finally {
            noBlock = save;
        }
    }

    /** select p.name, p.age makes rows {name:, age:}; other expressions are col1, col2, ... */
    private static String columnName(Node e, int index) {
        if (e instanceof Member m) return m.name();
        if (e instanceof Ident id) return id.name();
        return "col" + (index + 1);
    }

    private Node supervisorDecl() {
        Token k = next();
        String name = ident("the supervisor's name");
        List<Arg> args = peek().isOp("(") ? callArgs() : List.of();
        skipNewlines();
        Token open = expectOp("{");
        List<Node> children = new ArrayList<>();
        skipSeparators();
        while (!peek().isOp("}")) {
            if (peek().kind() == Kind.EOF) throw err(open, "This { is never closed.", null);
            Token c = peek();
            if (!c.isWord("spawn")) {
                throw err(c, "A supervisor's block lists the tasks it looks after, each as spawn ...",
                        "For example: spawn sensor_reader()");
            }
            next();
            children.add(peek().isOp("{") ? block() : unary());
            endStatement();
            skipSeparators();
        }
        next();
        if (children.isEmpty()) throw err(open, "A supervisor needs at least one spawn.", null);
        return new Supervisor(pos(k), name, args, children);
    }

    private Node expectStmt() {
        Token k = next();
        Token cmd = next();
        List<Object> parts = null;
        Node cmdExpr = null;
        if (cmd.kind() == Kind.SHELL) parts = templateParts(cmd, true);
        else cmdExpr = primaryFrom(cmd);
        Node timeout = null;
        if (peek().isWord("timeout")) {
            next();
            timeout = postfix();
        }
        skipNewlines();
        expectOp("{");
        List<ExpectRule> rules = new ArrayList<>();
        skipMemberSeparators();
        while (!peek().isOp("}")) {
            expectWord("on");
            Node pattern = postfix();
            expectOp("=>");
            Node send = null, action = null;
            if (peek().isWord("send")) {
                next();
                send = expr();
            } else {
                action = peek().isOp("{") ? block() : expr();
            }
            rules.add(new ExpectRule(pattern, send, action));
            skipMemberSeparators();
        }
        expectOp("}");
        return new Expect(pos(k), parts, cmdExpr, rules, timeout);
    }

    private Node primaryFrom(Token k) {
        p--;
        return primary();
    }

    private Node usingStmt() {
        Token k = next();
        boolean paren = peek().isOp("(");
        if (paren) next();
        if (peek().isWord("var") || peek().isWord("let")) next();
        String name = ident("a name");
        expectOp("=");
        Node value = expr();
        if (paren) expectOp(")");
        return new Using(pos(k), name, value, block());
    }

    public Block block() {
        skipNewlines();
        Token open = expectOp("{");
        List<Node> stmts = new ArrayList<>();
        boolean saveNo = noBlock;
        noBlock = false;
        skipSeparators();
        while (!peek().isOp("}")) {
            if (peek().kind() == Kind.EOF) throw err(open, "This { is never closed.", "Add a } to end the block.");
            stmts.add(statement());
            endStatement();
            skipSeparators();
        }
        next();
        noBlock = saveNo;
        return new Block(pos(open), stmts);
    }

    private void endStatement() {
        Token k = peek();
        if (k.kind() == Kind.NEWLINE || k.isOp(";") || k.isOp("}") || k.kind() == Kind.EOF) return;
        throw err(k, "Unexpected " + k.describe() + " after the end of a statement.",
                "Put each statement on its own line, or separate them with ';'.");
    }

    // ============================================================================================== expressions

    public Node expr() {
        return assignment();
    }

    private Node condition() {
        boolean save = noBlock;
        noBlock = true;
        try {
            return expr();
        } finally {
            noBlock = save;
        }
    }

    private Node assignment() {
        Node left = ternary();
        Token k = peek();
        if (k.kind() == Kind.OP) {
            switch (k.text()) {
                case "=", "+=", "-=", "*=", "/=", "%=", "**=" -> {
                    next();
                    skipNewlines();
                    Node value = assignment();
                    checkTarget(left, k);
                    return new Assign(left.pos(), left, k.text(), value);
                }
                case "<-" -> {
                    next();
                    return new Send(pos(k), left, assignment());
                }
                default -> {
                }
            }
        }
        return left;
    }

    private void checkTarget(Node n, Token at) {
        if (n instanceof Ident || n instanceof Member || n instanceof Index || n instanceof Deref) return;
        throw err(at, "Only a name, a field or an item can be assigned to.", null);
    }

    private Node ternary() {
        Node cond = pipe();
        if (peek().isOp("?")) {
            Token q = next();
            skipNewlines();
            Node yes = ternary();
            skipNewlines();
            expectOp(":");
            skipNewlines();
            Node no = ternary();
            return new Ternary(pos(q), cond, yes, no);
        }
        return cond;
    }

    private Node pipe() {
        Node l = coalesce();
        while (peek().isOp("|>")) {
            Token k = next();
            skipNewlines();
            Node target = postfix();
            if (peek().isOp("{") && peek(1).isOp("|") && !noBlock) target = new Call(target.pos(), target, List.of(), lambdaBlock(peek()));
            l = new Pipe(pos(k), l, target);
        }
        return l;
    }

    private Node coalesce() {
        Node l = or();
        while (peek().isOp("??")) {
            Token k = next();
            skipNewlines();
            l = new Binary(pos(k), "??", l, or());
        }
        return l;
    }

    private Node or() {
        Node l = and();
        while (peek().isWord("or") || peek().isOp("||")) {
            Token k = next();
            if (k.isWord("or") && peek().isOp("{")) {
                l = new OrElse(pos(k), l, block());
                continue;
            }
            skipNewlines();
            l = new Binary(pos(k), "or", l, and());
        }
        return l;
    }

    private Node and() {
        Node l = not();
        while (peek().isWord("and") || peek().isOp("&&")) {
            Token k = next();
            skipNewlines();
            l = new Binary(pos(k), "and", l, not());
        }
        return l;
    }

    private Node not() {
        if (peek().isWord("not")) {
            Token k = next();
            return new Unary(pos(k), "!", not());
        }
        return equality();
    }

    private Node equality() {
        Node l = comparison();
        while (true) {
            Token k = peek();
            if (k.isOp("==") || k.isOp("!=")) {
                next();
                skipNewlines();
                l = new Binary(pos(k), k.text(), l, comparison());
            } else if (k.isWord("in")) {
                next();
                l = new Binary(pos(k), "in", l, comparison());
            } else if (k.isWord("not") && peek(1).isWord("in")) {
                next();
                next();
                l = new Unary(pos(k), "!", new Binary(pos(k), "in", l, comparison()));
            } else if (k.isWord("is")) {
                next();
                boolean neg = false;
                if (peek().isWord("not") || peek().isOp("!")) {
                    next();
                    neg = true;
                }
                l = new Is(pos(k), l, type(), neg);
            } else {
                return l;
            }
        }
    }

    /** {@code a < b}, and Python-style chains: {@code 0 <= x < 10} means {@code 0 <= x and x < 10}. */
    private Node comparison() {
        Node l = range();
        List<Node> operands = null;
        List<Token> ops = null;
        while (peek().isOp("<") || peek().isOp(">") || peek().isOp("<=") || peek().isOp(">=")) {
            Token k = next();
            skipNewlines();
            Node r = range();
            if (operands == null) {
                operands = new ArrayList<>(List.of(l, r));
                ops = new ArrayList<>(List.of(k));
            } else {
                operands.add(r);
                ops.add(k);
            }
        }
        if (operands == null) return l;
        if (ops.size() == 1) return new Binary(pos(ops.get(0)), ops.get(0).text(), operands.get(0), operands.get(1));
        List<String> names = new ArrayList<>();
        for (Token t : ops) names.add(t.text());
        return new CompareChain(pos(ops.get(0)), operands, names);
    }

    private Node range() {
        Node l = bitOr();
        if (peek().isOp("..") || peek().isOp("..<")) {
            Token k = next();
            Node r = bitOr();
            return new RangeE(pos(k), l, r, k.text().equals(".."));
        }
        return l;
    }

    private Node bitOr() {
        Node l = bitXor();
        while (peek().isOp("|")) {
            Token k = next();
            l = new Binary(pos(k), "|", l, bitXor());
        }
        return l;
    }

    private Node bitXor() {
        Node l = bitAnd();
        while (peek().isOp("^")) {
            Token k = next();
            l = new Binary(pos(k), "^", l, bitAnd());
        }
        return l;
    }

    private Node bitAnd() {
        Node l = shift();
        while (peek().isOp("&")) {
            Token k = next();
            l = new Binary(pos(k), "&", l, shift());
        }
        return l;
    }

    private Node shift() {
        Node l = term();
        while (peek().isOp("<<") || peek().isOp(">>")) {
            Token k = next();
            l = new Binary(pos(k), k.text(), l, term());
        }
        return l;
    }

    private Node term() {
        Node l = factor();
        while (peek().isOp("+") || peek().isOp("-")) {
            Token k = next();
            skipNewlines();
            l = new Binary(pos(k), k.text(), l, factor());
        }
        return l;
    }

    private Node factor() {
        Node l = cast();
        while (peek().isOp("*") || peek().isOp("/") || peek().isOp("%")) {
            Token k = next();
            skipNewlines();
            l = new Binary(pos(k), k.text(), l, cast());
        }
        return l;
    }

    private Node cast() {
        Node l = unary();
        while (peek().isWord("as")) {
            Token k = next();
            l = new Cast(pos(k), l, type());
        }
        return l;
    }

    private Node unary() {
        Token k = peek();
        if (k.isOp("-") || k.isOp("!") || k.isOp("~") || k.isOp("+")) {
            next();
            return new Unary(pos(k), k.text(), unary());
        }
        if (k.isOp("*")) {
            next();
            return new Deref(pos(k), unary());
        }
        if (k.isOp("&")) { // address-of: kept for low-level code, a no-op in the interpreter
            next();
            return unary();
        }
        if (k.isWord("spawn")) {
            next();
            Node body = peek().isOp("{") ? block() : unary();
            return new Spawn(pos(k), body);
        }
        if (k.isWord("await")) {
            next();
            return new Await(pos(k), unary());
        }
        return power();
    }

    private Node power() {
        Node base = postfix();
        if (peek().isOp("**")) {
            Token k = next();
            return new Binary(pos(k), "**", base, unary());
        }
        return base;
    }

    private Node postfix() {
        Node e = primary();
        while (true) {
            Token k = peek();
            if (k.isOp("(") && !k.spaceBefore()) {
                List<Arg> args = callArgs();
                Node block = trailingBlock(true);
                e = new Call(e.pos(), e, args, block);
            } else if (k.isOp(".") || k.isOp("?.")) {
                next();
                skipNewlines();
                Token nameTok = next();
                if (nameTok.kind() != Kind.IDENT && nameTok.kind() != Kind.INT) {
                    throw err(nameTok, "Expected a name after '.', found " + nameTok.describe() + ".", null);
                }
                e = new Member(pos(nameTok), e, nameTok.text(), k.isOp("?."));
                if (peek().isOp("{") && !noBlock && peek(1).isOp("|")) {
                    e = new Call(pos(nameTok), e, List.of(), trailingBlock(false));
                }
            } else if (k.isOp("#[") && quotedDepth == 0) { // net.rules #[ ... ]: call with the block
                Token open = next();
                e = new Call(e.pos(), e, List.of(new Arg(null, quotedBlock(pos(open)), false)), null);
            } else if (k.isOp("[") && !k.spaceBefore()) {
                e = indexOrSlice(e, false);
            } else if (k.isOp("?") && peek(1).isOp("[") && !peek(1).spaceBefore()) {
                next();
                e = indexOrSlice(e, true);
            } else if (k.isOp("?") && isPropagate()) {
                next();
                e = new Propagate(pos(k), e);
            } else {
                return e;
            }
        }
    }

    /** {@code ?} directly after an expression, with nothing that could start the ternary's middle after it. */
    private boolean isPropagate() {
        Token n = peek(1);
        return n.kind() == Kind.NEWLINE || n.kind() == Kind.EOF || n.isOp(")") || n.isOp("]") || n.isOp("}")
                || n.isOp(",") || n.isOp(";") || n.isOp(".") || n.isOp("?.") || n.isOp("??") || n.isWord("or")
                || n.isWord("if") || n.isWord("unless") || n.isOp("=>") || n.isWord("and") || n.isOp("&&")
                || n.isOp("||") || n.isOp("==") || n.isOp("!=") || n.isOp("+");
    }

    /** {@code xs[i]}, or a slice {@code xs[from:to]} / {@code xs[from:to:step]}, any part left out (Python-style). */
    private Node indexOrSlice(Node obj, boolean safe) {
        Token open = expectOp("[");
        skipNewlines();
        Node from = null;
        if (peek().isOp(":")) {
            next();
        } else if (peek().kind() == Kind.SYMBOL) { // xs[:n] lexes as a symbol
            Token sym = next();
            Node to = new Ident(pos(sym), sym.text());
            return new Slice(pos(open), obj, null, to, sliceStep());
        } else {
            from = expr();
            skipNewlines();
            if (!peek().isOp(":")) {
                expectOp("]");
                return new Index(pos(open), obj, from, safe);
            }
            next();
        }
        Node to = peek().isOp("]") || peek().isOp(":") ? null : expr();
        return new Slice(pos(open), obj, from, to, sliceStep());
    }

    private Node sliceStep() {
        Node step = null;
        if (peek().isOp(":")) {
            next();
            if (!peek().isOp("]")) step = expr();
        }
        expectOp("]");
        return step;
    }

    private List<Arg> callArgs() {
        expectOp("(");
        List<Arg> args = new ArrayList<>();
        skipNewlines();
        while (!peek().isOp(")")) {
            boolean spread = false;
            if (peek().isOp("...")) {
                next();
                spread = true;
            }
            String name = null;
            if (peek().kind() == Kind.IDENT && peek(1).isOp(":") && !spread) {
                name = next().text();
                next();
                skipNewlines();
            }
            int before = placeholders;
            Node value = expr();
            if (placeholders > before) {
                value = new Lambda(value.pos(), "<_>", List.of(new Param("_", null, null, false, false)), null, value);
                placeholders = before;
            }
            args.add(new Arg(name, value, spread));
            skipNewlines();
            if (!peek().isOp(")")) {
                expectOp(",");
                skipNewlines();
            }
        }
        expectOp(")");
        return args;
    }

    /** A Ruby-style block after a call: {@code { |a, b| ... }} or {@code { ... }} (the one argument is {@code it}). */
    private Node trailingBlock(boolean afterCall) {
        if (!peek().isOp("{") || noBlock) return null;
        if (!afterCall && !peek(1).isOp("|")) return null;
        Token open = peek();
        // a block on the same line only: `foo()\n{` is two statements
        if (peek().line() != t.get(p - 1).line()) return null;
        return lambdaBlock(open);
    }

    private Node lambdaBlock(Token open) {
        expectOp("{");
        List<Param> params = new ArrayList<>();
        boolean implicit = true;
        if (peek().isOp("|")) {
            next();
            implicit = false;
            while (!peek().isOp("|")) {
                String n = ident("a block parameter");
                TypeRef type = null;
                if (peek().isOp(":")) {
                    next();
                    type = type();
                }
                params.add(new Param(n, type, null, false, false));
                if (!peek().isOp("|")) expectOp(",");
            }
            next();
        }
        // re-use block() by stepping back onto the '{'
        List<Node> stmts = new ArrayList<>();
        boolean saveNo = noBlock;
        noBlock = false;
        skipSeparators();
        while (!peek().isOp("}")) {
            if (peek().kind() == Kind.EOF) throw err(open, "This { is never closed.", null);
            stmts.add(statement());
            endStatement();
            skipSeparators();
        }
        next();
        noBlock = saveNo;
        if (implicit) params.add(new Param("it", null, new Lit(pos(open), null), false, false));
        return new Lambda(pos(open), "<block>", params, null, new Block(pos(open), stmts));
    }

    private Node primary() {
        Token k = next();
        Pos at = pos(k);
        switch (k.kind()) {
            case INT -> {
                return new Lit(at, numberValue(k, false));
            }
            case FLOAT -> {
                return new Lit(at, numberValue(k, true));
            }
            case DECIMAL -> {
                return new Lit(at, new java.math.BigDecimal(k.text()));
            }
            case STRING -> {
                List<Object> parts = templateParts(k, false);
                if (parts.size() == 1 && parts.get(0) instanceof String s) return new Lit(at, s);
                if (parts.isEmpty()) return new Lit(at, "");
                return new Interp(at, parts);
            }
            case RAW_STRING -> {
                return new Lit(at, k.text().replace("\\'", "'").replace("\\\\", "\\"));
            }
            case PATH_STRING -> {
                List<Object> parts = templateParts(k, false);
                Node text = parts.size() == 1 && parts.get(0) instanceof String s ? new Lit(at, s)
                        : parts.isEmpty() ? new Lit(at, "") : new Interp(at, parts);
                return new PathLit(at, text);
            }
            case SYMBOL -> {
                return new Lit(at, xyz.etworks.rbiscript.runtime.Sym.of(k.text()));
            }
            case BACKTICK -> {
                return new Backtick(at, templateParts(k, true));
            }
            case ENV_VAR -> {
                return new EnvVar(at, k.text());
            }
            case SHELL -> throw err(k, "A '$ command' line can only be a statement on its own.",
                    "To use a command's output in an expression, use backticks: `uname -r`.out");
            case OP -> {
                return primaryOp(k, at);
            }
            case IDENT -> {
                return primaryWord(k, at);
            }
            default -> throw err(k, "Expected a value, found " + k.describe() + ".", null);
        }
    }

    private Node primaryOp(Token k, Pos at) {
        switch (k.text()) {
            case "#[" -> {
                return quotedBlock(at);
            }
            case "(" -> {
                p--;
                if (isArrowLambdaAhead()) return arrowLambda();
                next();
                skipNewlines();
                if (peek().isOp(")")) {
                    next();
                    return new TupleLit(at, List.of());
                }
                boolean save = noBlock;
                noBlock = false;
                Node first = expr();
                skipNewlines();
                if (peek().isOp(",")) {
                    List<Node> items = new ArrayList<>(List.of(first));
                    while (peek().isOp(",")) {
                        next();
                        skipNewlines();
                        if (peek().isOp(")")) break;
                        items.add(expr());
                        skipNewlines();
                    }
                    expectOp(")");
                    noBlock = save;
                    return new TupleLit(at, items);
                }
                expectOp(")");
                noBlock = save;
                return first;
            }
            case "[" -> {
                return listLiteral(at);
            }
            case "{" -> {
                return tableLiteral(at);
            }
            default -> throw err(k, "Expected a value, found " + k.describe() + ".", null);
        }
    }

    private Node primaryWord(Token k, Pos at) {
        String w = k.text();
        switch (w) {
            case "true" -> {
                return new Lit(at, Boolean.TRUE);
            }
            case "false" -> {
                return new Lit(at, Boolean.FALSE);
            }
            case "null", "nil", "None" -> {
                return new Lit(at, null);
            }
            case "self", "this" -> {
                return new SelfRef(at);
            }
            case "super" -> {
                return new SuperRef(at);
            }
            case "match" -> {
                return matchExpr(at);
            }
            case "select" -> {
                if (isQueryAhead()) return query(at);
            }
            case "app" -> { // let r = app "name" uses P { ... }
                if (peek().kind() == Kind.STRING && peek(1).isWord("uses") || peek().isWord("uses")) return appRest(k);
            }
            case "pre" -> {
                if (peek().isOp("(") && peek(1).kind() == Kind.IDENT && (peek(2).isOp(")") || peek(2).isOp(","))) {
                    next();
                    String name = next().text();
                    Node otherwise = null;
                    if (peek().isOp(",")) {
                        next();
                        skipNewlines();
                        otherwise = expr();
                    }
                    skipNewlines();
                    expectOp(")");
                    return new Pre(at, name, otherwise);
                }
            }
            case "after" -> {
                boolean save = noArrowLambda;
                noArrowLambda = true;
                Node delay = postfix();
                noArrowLambda = save;
                expectOp("=>");
                skipNewlines();
                Node action;
                if (peek().isWord("continue")) action = new Continue(pos(next()));
                else if (peek().isWord("break")) action = new Break(pos(next()));
                else action = peek().isOp("{") ? block() : expr();
                return new After(at, delay, action);
            }
            case "new" -> {
                if (peek().kind() == Kind.IDENT) return postfix();
            }
            case "coroutine" -> {
                if (peek().isOp("{")) return new CoroutineLit(at, block());
            }
            case "fn" -> {
                if (peek().isOp("(")) {
                    next();
                    boolean[] hasSelf = {false};
                    List<Param> ps = params(")", hasSelf);
                    if (hasSelf[0]) ps.add(0, new Param("self", null, null, false, false));
                    TypeRef ret = returnType();
                    Node body;
                    if (peek().isOp("=>")) {
                        next();
                        body = expr();
                    } else {
                        body = block();
                    }
                    return new Lambda(at, "<fn>", ps, ret, body);
                }
            }
            case "peg" -> {
                if (peek().isOp("{")) return pegLiteral(at);
            }
            case "chan" -> {
                TypeRef elem = null;
                if (peek().isOp("<")) {
                    next();
                    elem = type();
                    expectCloseAngle();
                }
                List<Arg> args = peek().isOp("(") ? callArgs() : List.of();
                return new ChanNew(at, elem, args);
            }
            case "if" -> throw err(k, "'if' can't be used as a value.", "Use cond ? a : b, or a match.");
            default -> {
            }
        }
        if (w.equals("_")) placeholders++;
        if (peek().isOp("=>") && !noArrowLambda) { // x => x * 2
            next();
            skipNewlines();
            Node body = peek().isOp("{") && !tableAhead() ? block() : expr(); // => {name: x} is a table
            return new Lambda(at, "<lambda>", List.of(new Param(w, null, null, false, false)), null, body);
        }
        if (Character.isUpperCase(w.charAt(0)) && peek().isOp("{") && !noBlock && isStructLiteralAhead()) {
            return structLiteral(at, w);
        }
        Node id = new Ident(at, w);
        if (Character.isUpperCase(w.charAt(0)) && peek().isOp("{") && !noBlock && peek().line() == k.line()) {
            return new Call(at, id, List.of(), lambdaBlock(peek())); // VStack { ... }
        }
        return id;
    }

    private Node pegLiteral(Pos at) {
        Token open = expectOp("{");
        List<Entry> parts = new ArrayList<>();
        boolean save = noBlock;
        noBlock = false;
        skipMemberSeparators();
        while (!peek().isOp("}")) {
            if (peek().kind() == Kind.EOF) throw err(open, "This peg { is never closed.", null);
            String label = null;
            if (peek().kind() == Kind.IDENT && peek(1).isOp(":")) {
                label = next().text();
                next();
            }
            parts.add(new Entry(label, null, expr()));
            skipMemberSeparators();
        }
        next();
        noBlock = save;
        return new PegLit(at, parts);
    }

    private boolean isStructLiteralAhead() {
        int j = p + 1;
        while (t.get(j).kind() == Kind.NEWLINE) j++;
        Token a = t.get(j);
        if (a.isOp("}")) return true;
        return a.kind() == Kind.IDENT && t.get(j + 1).isOp(":");
    }

    private Node structLiteral(Pos at, String name) {
        expectOp("{");
        List<Arg> fields = new ArrayList<>();
        skipNewlines();
        while (!peek().isOp("}")) {
            String f = ident("a field name");
            expectOp(":");
            skipNewlines();
            fields.add(new Arg(f, expr(), false));
            skipNewlines();
            if (!peek().isOp("}")) {
                expectOp(",");
                skipNewlines();
            }
        }
        next();
        return new StructLit(at, name, fields);
    }

    private boolean isArrowLambdaAhead() {
        if (noArrowLambda) return false;
        int depth = 0;
        for (int j = p; j < t.size(); j++) {
            Token x = t.get(j);
            if (x.isOp("(")) depth++;
            else if (x.isOp(")")) {
                depth--;
                if (depth == 0) return j + 1 < t.size() && t.get(j + 1).isOp("=>");
            } else if (x.kind() == Kind.EOF) return false;
        }
        return false;
    }

    private Node arrowLambda() {
        Token open = expectOp("(");
        List<Param> ps = params(")", null);
        expectOp("=>");
        skipNewlines();
        Node body = peek().isOp("{") && !tableAhead() ? block() : expr(); // => {name: x} is a table
        return new Lambda(pos(open), "<lambda>", ps, null, body);
    }

    private Node listLiteral(Pos at) {
        List<Node> items = new ArrayList<>();
        boolean save = noBlock;
        noBlock = false;
        skipNewlines();
        if (peek().isOp("]")) {
            next();
            noBlock = save;
            return new ListLit(at, items);
        }
        Node first = listItem();
        skipNewlines();
        if (peek().isWord("for")) { // [x * 2 for x in xs if x > 1]
            next();
            List<String> vars = new ArrayList<>();
            vars.add(ident("a loop variable"));
            while (peek().isOp(",")) {
                next();
                vars.add(ident("a loop variable"));
            }
            expectWord("in");
            Node iter = or();
            Node cond = null;
            skipNewlines();
            if (peek().isWord("if")) {
                next();
                cond = expr();
            }
            skipNewlines();
            expectOp("]");
            noBlock = save;
            return new Comprehension(at, first, vars, iter, cond);
        }
        items.add(first);
        while (peek().isOp(",")) {
            next();
            skipNewlines();
            if (peek().isOp("]")) break;
            items.add(listItem());
            skipNewlines();
        }
        expectOp("]");
        noBlock = save;
        return new ListLit(at, items);
    }

    private Node listItem() {
        if (peek().isOp("...")) {
            Token k = next();
            return new Unary(pos(k), "...", expr());
        }
        return expr();
    }

    /** A "..." string (maybe with {expr} pieces) as a value. */
    private Node primaryString() {
        Token k = next();
        List<Object> parts = templateParts(k, false);
        if (parts.size() == 1 && parts.get(0) instanceof String str) return new Lit(pos(k), str);
        if (parts.isEmpty()) return new Lit(pos(k), "");
        return new Interp(pos(k), parts);
    }

    private Node tableLiteral(Pos at) {
        List<Entry> entries = new ArrayList<>();
        boolean save = noBlock;
        noBlock = false;
        skipNewlines();
        while (!peek().isOp("}")) {
            Token k = peek();
            if ((k.kind() == Kind.IDENT || k.kind() == Kind.RAW_STRING
                    || (k.kind() == Kind.STRING && !k.text().contains("{")) || k.kind() == Kind.INT)
                    && peek(1).isOp(":")) {
                next();
                next();
                skipNewlines();
                String key = k.kind() == Kind.STRING ? unescape(k.text()) : k.text();
                if (k.kind() == Kind.INT) entries.add(new Entry(null, new Lit(pos(k), Long.parseLong(k.text())), expr()));
                else entries.add(new Entry(key, null, expr()));
            } else if (k.kind() == Kind.STRING && peek(1).isOp(":")) { // "key {n}": value
                Node keyExpr = primaryString();
                expectOp(":");
                skipNewlines();
                entries.add(new Entry(null, keyExpr, expr()));
            } else if (k.isOp("[")) { // [expr]: value
                next();
                Node keyExpr = expr();
                expectOp("]");
                expectOp(":");
                skipNewlines();
                entries.add(new Entry(null, keyExpr, expr()));
            } else {
                entries.add(new Entry(null, null, expr()));
            }
            if (entries.size() == 1 && peek().isWord("for")) { // {k: v for k, v in pairs}
                Entry e = entries.get(0);
                Node key = e.keyExpr() != null ? e.keyExpr()
                        : e.key() == null ? null
                        : k.kind() == Kind.IDENT ? new Ident(pos(k), e.key()) : new Lit(pos(k), e.key());
                if (key == null) throw err(k, "A table comprehension needs key: value before 'for'.", "{name: score for name, score in pairs}");
                next();
                List<String> vars = new ArrayList<>();
                vars.add(ident("a loop variable"));
                while (peek().isOp(",")) {
                    next();
                    vars.add(ident("a loop variable"));
                }
                expectWord("in");
                Node iter = or();
                Node cond = null;
                skipNewlines();
                if (peek().isWord("if")) {
                    next();
                    cond = expr();
                }
                skipNewlines();
                expectOp("}");
                noBlock = save;
                return new TableComprehension(at, key, e.value(), vars, iter, cond);
            }
            skipNewlines();
            if (!peek().isOp("}")) {
                expectOp(",");
                skipNewlines();
            }
        }
        next();
        noBlock = save;
        return new TableLit(at, entries);
    }

    private Node matchExpr(Pos at) {
        Node subject = condition();
        skipNewlines();
        expectOp("{");
        List<MatchArm> arms = new ArrayList<>();
        skipMemberSeparators();
        while (!peek().isOp("}")) {
            Pattern pat = pattern();
            Node guard = null;
            if (peek().isWord("if")) {
                next();
                guard = condition();
            }
            expectOp("=>");
            skipNewlines();
            Node body = peek().isOp("{") && !tableAhead() ? block() : expr(); // => {name: x} is a table
            arms.add(new MatchArm(pat, guard, body));
            skipMemberSeparators();
        }
        next();
        return new Match(at, subject, arms);
    }

    // ============================================================================================== patterns

    private Pattern pattern() {
        Pattern first = singlePattern();
        if (!peek().isOp("|")) return first;
        List<Pattern> opts = new ArrayList<>(List.of(first));
        while (peek().isOp("|")) {
            next();
            opts.add(singlePattern());
        }
        return new POr(opts);
    }

    private Pattern singlePattern() {
        Token k = next();
        switch (k.kind()) {
            case INT, FLOAT -> {
                Object v = numberValue(k, k.kind() == Kind.FLOAT);
                return rangePattern(v);
            }
            case STRING, RAW_STRING -> {
                return rangePattern(unescape(k.text()));
            }
            case SYMBOL -> {
                return new PLit(xyz.etworks.rbiscript.runtime.Sym.of(k.text()));
            }
            case OP -> {
                if (k.isOp("-") && (peek().kind() == Kind.INT || peek().kind() == Kind.FLOAT)) {
                    Token n = next();
                    Object v = numberValue(n, n.kind() == Kind.FLOAT);
                    return rangePattern(v instanceof Long l ? -l : -(Double) v);
                }
                if (k.isOp("[")) {
                    List<Pattern> items = new ArrayList<>();
                    String rest = null;
                    while (!peek().isOp("]")) {
                        if (peek().isOp("..") || peek().isOp("...")) {
                            next();
                            rest = peek().kind() == Kind.IDENT ? next().text() : "_";
                        } else {
                            items.add(pattern());
                        }
                        if (!peek().isOp("]")) expectOp(",");
                    }
                    next();
                    return new PList(items, rest);
                }
                if (k.isOp("(")) {
                    Pattern inner = pattern();
                    expectOp(")");
                    return inner;
                }
            }
            case IDENT -> {
                String w = k.text();
                if (w.equals("_")) return new PWild();
                if (w.equals("true")) return new PLit(Boolean.TRUE);
                if (w.equals("false")) return new PLit(Boolean.FALSE);
                if (w.equals("null") || w.equals("nil")) return new PLit(null);
                StringBuilder name = new StringBuilder(w);
                while (peek().isOp(".") && peek(1).kind() == Kind.IDENT) { // NetworkState.Connected
                    next();
                    name.append('.').append(next().text());
                }
                if (peek().isOp("(")) {
                    next();
                    List<Pattern> parts = new ArrayList<>();
                    while (!peek().isOp(")")) {
                        parts.add(pattern());
                        if (!peek().isOp(")")) expectOp(",");
                    }
                    next();
                    return new PVariant(name.toString(), parts);
                }
                if (peek().kind() == Kind.IDENT && !peek().isWord("if")) { // Int n: a type test that binds
                    return new PType(new TypeRef.Named(name.toString(), List.of(), null), next().text());
                }
                return new PName(name.toString());
            }
            default -> {
            }
        }
        throw err(k, "Expected a pattern, found " + k.describe() + ".", "Patterns are values, _, names, ranges or Variant(x).");
    }

    private Pattern rangePattern(Object from) {
        if (peek().isOp("..") || peek().isOp("..<")) {
            boolean incl = next().text().equals("..");
            Token n = next();
            Object to;
            if (n.kind() == Kind.INT || n.kind() == Kind.FLOAT) to = numberValue(n, n.kind() == Kind.FLOAT);
            else if (n.kind() == Kind.STRING) to = unescape(n.text());
            else throw err(n, "A range pattern needs a number or string at its end.", null);
            return new PRange(from, to, incl);
        }
        return new PLit(from);
    }

    // ============================================================================================== types

    public TypeRef type() {
        TypeRef first = typePrimary();
        TypeRef t = first;
        if (peek().isOp("|")) {
            List<TypeRef> opts = new ArrayList<>(List.of(first));
            while (peek().isOp("|")) {
                next();
                opts.add(typePrimary());
            }
            t = new TypeRef.Union(opts);
        }
        if (peek().isWord("in") && (isNumberToken(peek(1)) || (peek(1).isOp("-") && isNumberToken(peek(2))))) {
            next();
            Object from = signedNumber();
            boolean incl;
            if (peek().isOp("..")) incl = true;
            else if (peek().isOp("..<")) incl = false;
            else throw err(peek(), "A range type looks like Int in 25..240.", null);
            next();
            Object to = signedNumber();
            t = new TypeRef.Ranged(t, from, to, incl);
        }
        return t;
    }

    private static boolean isNumberToken(Token k) {
        return k.kind() == Kind.INT || k.kind() == Kind.FLOAT || k.kind() == Kind.DECIMAL;
    }

    private Object signedNumber() {
        boolean neg = false;
        if (peek().isOp("-")) {
            next();
            neg = true;
        }
        Token n = next();
        if (!isNumberToken(n)) throw err(n, "Expected a number in the range.", null);
        Object v = n.kind() == Kind.DECIMAL ? new java.math.BigDecimal(n.text()) : numberValue(n, n.kind() == Kind.FLOAT);
        if (!neg) return v;
        if (v instanceof Long l) return -l;
        if (v instanceof Double d) return -d;
        if (v instanceof java.math.BigDecimal d) return d.negate();
        return v;
    }

    /** 42, 0xb8000, 0b1010, 0o755, 1_000 as a whole number (for literal types). */
    private long intLiteral(Token k) {
        String t = k.text().replace("_", "").toLowerCase(java.util.Locale.ROOT);
        try {
            if (t.startsWith("0x")) return Long.parseUnsignedLong(t.substring(2), 16);
            if (t.startsWith("0b")) return Long.parseUnsignedLong(t.substring(2), 2);
            if (t.startsWith("0o")) return Long.parseUnsignedLong(t.substring(2), 8);
            return Long.parseLong(t);
        } catch (NumberFormatException e) {
            throw err(k, "'" + k.text() + "' is too big for a whole number.", null);
        }
    }

    private TypeRef typePrimary() {
        Token k = next();
        TypeRef base;
        switch (k.kind()) {
            case STRING, RAW_STRING -> base = new TypeRef.Literal(unescape(k.text()), "\"" + k.text() + "\"");
            case INT -> base = new TypeRef.Literal(intLiteral(k), k.text());
            case SYMBOL -> base = new TypeRef.Literal(xyz.etworks.rbiscript.runtime.Sym.of(k.text()), ":" + k.text());
            case OP -> {
                if (k.isOp("*")) {
                    boolean mut = false;
                    if (peek().isWord("mut")) {
                        next();
                        mut = true;
                    } else if (peek().isWord("const")) {
                        next();
                    }
                    base = new TypeRef.Pointer(mut, typePrimary());
                } else if (k.isOp("(")) {
                    List<TypeRef> items = new ArrayList<>();
                    while (!peek().isOp(")")) {
                        items.add(type());
                        if (!peek().isOp(")")) expectOp(",");
                    }
                    next();
                    if (peek().isOp("->")) {
                        next();
                        base = new TypeRef.Fn(items, type());
                    } else {
                        base = new TypeRef.TupleT(items);
                    }
                } else if (k.isOp("[")) { // [Int] as a list type
                    TypeRef inner = type();
                    expectOp("]");
                    base = new TypeRef.Named("list", List.of(inner), null);
                } else {
                    throw err(k, "Expected a type, found " + k.describe() + ".", "Types look like Int, String?, list<String> or A | B.");
                }
            }
            case IDENT -> {
                StringBuilder name = new StringBuilder(k.text());
                while (peek().isOp(".") && peek(1).kind() == Kind.IDENT) {
                    next();
                    name.append('.').append(next().text());
                }
                List<TypeRef> args = new ArrayList<>();
                String unit = null;
                if (peek().isOp("<") && !peek().spaceBefore()) {
                    next();
                    while (!peek().isOp(">") && !peek().isOp(">>")) {
                        Token a = peek();
                        if (a.kind() == Kind.IDENT && !BUILTIN_TYPES.contains(a.text())
                                && Character.isLowerCase(a.text().charAt(0)) && (peek(1).isOp(">") || peek(1).isOp(">>"))
                                && args.isEmpty()) {
                            unit = next().text();
                        } else {
                            args.add(type());
                        }
                        if (!peek().isOp(">") && !peek().isOp(">>")) expectOp(",");
                    }
                    expectCloseAngle();
                }
                base = new TypeRef.Named(name.toString(), args, unit);
            }
            default -> throw err(k, "Expected a type, found " + k.describe() + ".", null);
        }
        if (peek().isOp("?") && !peek().spaceBefore()) {
            next();
            base = new TypeRef.Nullable(base);
        }
        if (peek().isOp("!") && !peek().spaceBefore()) {
            next();
            base = new TypeRef.Result(base, typePrimary());
        }
        return base;
    }

    /** Accepts '>' or splits '>>' in two (for {@code list<list<Int>>}). */
    private void expectCloseAngle() {
        Token k = peek();
        if (k.isOp(">")) {
            next();
            return;
        }
        if (k.isOp(">>")) {
            t.set(p, new Token(Kind.OP, ">", null, k.line(), k.col() + 1, false));
            return;
        }
        throw err(k, "Expected '>' to close the type, found " + k.describe() + ".", null);
    }

    // ============================================================================================== strings

    /**
     * Splits a string, path, backtick or shell token into literal text and {@code {expr}} pieces. In shell text
     * ({@code raw}) escapes are left for the shell, and {@code ${VAR}} and {@code {}} stay as they are.
     */
    List<Object> templateParts(Token k, boolean raw) {
        String s = k.text();
        List<Object> parts = new ArrayList<>();
        StringBuilder lit = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(i + 1);
                if (raw) {
                    if (n == '{' || n == '}') {
                        lit.append(n);
                    } else {
                        lit.append(c).append(n);
                    }
                    i += 2;
                    continue;
                }
                i = escape(s, i, lit, k);
                continue;
            }
            if (c == '{') {
                if (i + 1 < s.length() && s.charAt(i + 1) == '}') { // {} stays literal
                    lit.append("{}");
                    i += 2;
                    continue;
                }
                if (raw && i > 0 && s.charAt(i - 1) == '$') { // ${VAR} belongs to the shell
                    int end = s.indexOf('}', i);
                    if (end < 0) end = s.length() - 1;
                    lit.append(s, i, end + 1);
                    i = end + 1;
                    continue;
                }
                int end = matchingBrace(s, i);
                String inner = end < 0 ? "" : s.substring(i + 1, end);
                String trimmed = inner.strip();
                // a lone brace, or JSON-looking text like {"a": 1}, stays as it is
                if (end < 0 || inner.isBlank() || ((trimmed.startsWith("\"") || trimmed.startsWith("'")) && trimmed.contains(":"))) {
                    lit.append(c);
                    i++;
                    continue;
                }
                if (!lit.isEmpty()) {
                    parts.add(lit.toString());
                    lit.setLength(0);
                }
                parts.add(expression(src, inner, k.line(), k.col() + i + 2));
                i = end + 1;
                continue;
            }
            lit.append(c);
            i++;
        }
        if (!lit.isEmpty()) parts.add(lit.toString());
        return parts;
    }

    private static int matchingBrace(String s, int open) {
        int depth = 0;
        for (int j = open; j < s.length(); j++) {
            char c = s.charAt(j);
            if (c == '"' || c == '\'') { // skip strings inside the expression
                char q = c;
                j++;
                while (j < s.length() && s.charAt(j) != q) {
                    if (s.charAt(j) == '\\') j++;
                    j++;
                }
                continue;
            }
            if (c == '{') depth++;
            if (c == '}') {
                depth--;
                if (depth == 0) return j;
            }
        }
        return -1;
    }

    private int escape(String s, int i, StringBuilder out, Token k) {
        char n = s.charAt(i + 1);
        switch (n) {
            case 'n' -> out.append('\n');
            case 't' -> out.append('\t');
            case 'r' -> out.append('\r');
            case '0' -> out.append('\0');
            case 'e' -> out.append('\u001b');
            case 'u' -> {
                if (i + 2 < s.length() && s.charAt(i + 2) == '{') {
                    int end = s.indexOf('}', i + 3);
                    if (end < 0) throw err(k, "\\u{...} is missing its '}'.", null);
                    out.appendCodePoint(Integer.parseInt(s.substring(i + 3, end), 16));
                    return end + 1;
                }
                if (i + 6 <= s.length()) {
                    out.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                    return i + 6;
                }
                throw err(k, "Bad \\u escape.", "Use \\u{1F411} or \\u00e9.");
            }
            case 'a' -> out.append('\u0007');
            case 'b' -> out.append('\b');
            case 'f' -> out.append('\f');
            case 'v' -> out.append('\u000b');
            default -> {
                if (Character.isLetterOrDigit(n)) { // "\d" by mistake would quietly become "d"
                    throw err(k, "'\\" + n + "' isn't an escape RBIScript knows.",
                            "For a backslash write \\\\" + n + ", or use a '...' string, where backslashes stay as they are "
                                    + "(handy for regexes: '\\d+'). Escapes: \\n \\t \\r \\e \\0 \\u{1F411} \\\\ \\\" \\{ \\}");
                }
                out.append(n); // \\ \" \' \{ \} \$ and other punctuation
            }
        }
        return i + 2;
    }

    String unescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            if (s.charAt(i) == '\\' && i + 1 < s.length()) i = escape(s, i, sb, peek());
            else sb.append(s.charAt(i++));
        }
        return sb.toString();
    }

    private Object numberValue(Token k, boolean isFloat) {
        String s = k.text();
        Object v;
        try {
            if (isFloat) {
                v = Double.parseDouble(s);
            } else if (s.startsWith("0x") || s.startsWith("0X")) {
                v = Long.parseUnsignedLong(s.substring(2), 16);
            } else if (s.startsWith("0b") || s.startsWith("0B")) {
                v = Long.parseUnsignedLong(s.substring(2), 2);
            } else if (s.startsWith("0o")) {
                v = Long.parseUnsignedLong(s.substring(2), 8);
            } else {
                v = Long.parseLong(s);
            }
        } catch (NumberFormatException e) {
            throw err(k, "'" + s + "' is not a number RBIScript can hold.", "Whole numbers go up to 9223372036854775807.");
        }
        if (k.unit() != null) return xyz.etworks.rbiscript.runtime.Quantity.of(v, k.unit());
        return v;
    }

    // ============================================================================================== helpers

    private Token peek() {
        return t.get(p);
    }

    private Token peek(int n) {
        return t.get(Math.min(p + n, t.size() - 1));
    }

    private Token next() {
        Token k = t.get(p);
        if (k.kind() != Kind.EOF) p++;
        return k;
    }

    private boolean atStatementEnd() {
        Token k = peek();
        return k.kind() == Kind.NEWLINE || k.kind() == Kind.EOF || k.isOp("}") || k.isOp(";") || k.isWord("if")
                || k.isWord("unless");
    }

    private void skipNewlines() {
        while (peek().kind() == Kind.NEWLINE) p++;
    }

    private void skipSeparators() {
        while (peek().kind() == Kind.NEWLINE || peek().isOp(";")) p++;
    }

    private void skipMemberSeparators() {
        while (peek().kind() == Kind.NEWLINE || peek().isOp(";") || peek().isOp(",")) p++;
    }

    private String ident(String what) {
        Token k = next();
        if (k.kind() != Kind.IDENT) throw err(k, "Expected " + what + ", found " + k.describe() + ".", null);
        return k.text();
    }

    private Token expectOp(String op) {
        Token k = next();
        if (!k.isOp(op)) {
            String hint = op.equals("}") ? "Check for a missing } or an extra {." : null;
            throw err(k, "Expected '" + op + "', found " + k.describe() + ".", hint);
        }
        return k;
    }

    private Token expectWord(String w) {
        Token k = next();
        if (!k.isWord(w)) throw err(k, "Expected '" + w + "', found " + k.describe() + ".", null);
        return k;
    }

    private static Pos pos(Token k) {
        return new Pos(k.line(), k.col());
    }

    private SyntaxError err(Token k, String msg, String hint) {
        return new SyntaxError(src, k.line(), k.col(), msg, hint);
    }
}
