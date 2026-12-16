package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Node.*;
import xyz.etworks.rbiscript.lang.Parser;
import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.SyntaxError;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Runs the syntax tree. One interpreter per program; spawned tasks and timers share it under the {@link Gil}. */
public final class Interpreter {

    private static final ThreadLocal<Interpreter> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<Deque<Frame>> FRAMES = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<Deque<List<UINode>>> UI = ThreadLocal.withInitial(ArrayDeque::new);

    public final Env globals;
    public PrintStream out;
    public PrintStream err;
    public boolean color;
    /** False when output is being captured (rbis test): commands' output then goes through out/err too. */
    public boolean inheritIO = true;
    public Path cwd = Path.of("").toAbsolutePath();
    public final Map<String, String> envOverrides = new ConcurrentHashMap<>();
    public final List<String> scriptArgs = new ArrayList<>();
    public final Map<String, RModule> stdModules = new LinkedHashMap<>();
    private final Map<Path, RModule> fileModules = new HashMap<>();
    /** Functions marked @test, in the order they were declared (for rbis test). */
    public final List<RFunction> tests = new ArrayList<>();
    /** bench "name" { } blocks (for rbis test --bench). */
    public final List<RFunction> benches = new ArrayList<>();
    public final List<RFunction> fuzzes = new ArrayList<>();
    /** Functions marked @tool, which ai.ask(..., tools: :all) offers to the model. */
    public final List<RFunction> toolFunctions = new ArrayList<>();
    /** Per-run state that library modules keep (ai settings, persisted values...). */
    public final Map<String, Object> extras = new java.util.concurrent.ConcurrentHashMap<>();
    /** rule "..." when ... { } blocks. */
    public final Rules rules = new Rules();

    static boolean isIdentifier(String s) {
        return s.matches("[A-Za-z_][A-Za-z0-9_]*");
    }
    private final AtomicInteger pendingTimers = new AtomicInteger();
    /** Things that keep a program running after its last line: supervisors and scripts listening for system events. */
    public final AtomicInteger keepAlive = new AtomicInteger();
    /** Set by {@code rbis --service Name}: only that service's code runs. */
    public String serviceName;
    /** The service whose code is running now (sys.service), or null. */
    public volatile String runningService;
    /** Whether a service block ran (so --service with a wrong name can say so). */
    public boolean serviceRan;
    /** The script's top-level scope (for sys.state snapshots). */
    public Env mainEnv;
    public final Events events = new Events(this);
    private ScheduledExecutorService scheduler;
    public Source mainSource;

    /** One function call (or the script itself): where it is running and what it must do on the way out. */
    static final class Frame {
        final String name;
        final Source source;
        int line;
        final List<Object[]> defers = new ArrayList<>();
        int unsafe;

        Frame(String name, Source source) {
            this.name = name;
            this.source = source;
        }
    }

    // control flow travels as exceptions without stack traces
    static final class ReturnSignal extends RuntimeException {
        final Object value;

        ReturnSignal(Object value) {
            super(null, null, false, false);
            this.value = value;
        }
    }

    static final class BreakSignal extends RuntimeException {
        static final BreakSignal INSTANCE = new BreakSignal();

        BreakSignal() {
            super(null, null, false, false);
        }
    }

    static final class ContinueSignal extends RuntimeException {
        static final ContinueSignal INSTANCE = new ContinueSignal();

        ContinueSignal() {
            super(null, null, false, false);
        }
    }

    public Interpreter(PrintStream out, PrintStream err, boolean color) {
        this.out = out;
        this.err = err;
        this.color = color;
        this.globals = new Env(null);
        CURRENT.set(this);
        Builtins.install(this);
    }

    public static Interpreter current() {
        return CURRENT.get();
    }

    // ============================================================================================== running

    /** Runs a whole program, then a fn main if it declared one, then waits for any pending after-timers. */
    public Object runProgram(Source src) {
        mainSource = src;
        Block program = Parser.parse(src);
        Env env = new Env(globals);
        mainEnv = env;
        Object last = runIn(program, env, "<main>", src);
        Binding main = env.vars.get("main");
        if (main != null && main.value instanceof RFunction f) {
            List<Object> args = new ArrayList<>();
            if (!f.params.isEmpty()) args.add(new ArrayList<Object>(scriptArgs));
            last = callFunction(f, CallArgs.ofList(this, args));
        }
        waitForTimers();
        return last;
    }

    /** Runs statements in a scope as the body of a frame (the script, a module, a REPL line). */
    public Object runIn(Block program, Env env, String name, Source src) {
        CURRENT.set(this);
        Frame frame = new Frame(name, src);
        FRAMES.get().push(frame);
        Gil.enter(); // the script takes turns with its tasks too
        try {
            return execStatements(program.stmts(), env);
        } catch (ReturnSignal r) {
            return r.value;
        } finally {
            Gil.exit();
            runDefers(frame);
            FRAMES.get().pop();
        }
    }

    public void waitForTimers() {
        Kernel.startPending(this); // kernel hooks start once the top of the script has run
        while (pendingTimers.get() > 0 || keepAlive.get() > 0) Gil.sleep(10);
    }

    public Frame frame() {
        return FRAMES.get().peek();
    }

    // ============================================================================================== statements

    /** Runs statements; types and functions are declared first so they can be used before they appear. */
    Object execStatements(List<Node> stmts, Env env) {
        for (Node n : stmts) {
            if (n instanceof FnDecl || n instanceof ClassDecl || n instanceof EnumDecl || n instanceof InterfaceDecl
                    || n instanceof TypeAlias) {
                exec(n, env);
            }
        }
        Object last = null;
        for (Node n : stmts) {
            if (n instanceof ClassDecl cd && cd.kind().equals("script")) {
                // Papyrus-style scripts start where they're written, once everything above has run
                Binding b = env.vars.get(cd.name());
                if (b != null && b.value instanceof RClass c && c.instance == null) {
                    Frame f = frame();
                    if (f != null) f.line = n.pos().line();
                    c.instance = (RObject) instantiate(c, CallArgs.of(this));
                }
                continue;
            }
            if (n instanceof FnDecl || n instanceof ClassDecl || n instanceof EnumDecl || n instanceof InterfaceDecl
                    || n instanceof TypeAlias) {
                continue;
            }
            last = exec(n, env);
        }
        return last;
    }

    public Object exec(Node n, Env env) {
        Frame f = frame();
        if (f != null) f.line = n.pos().line();
        try {
            return execInner(n, env);
        } catch (RbisException e) {
            locate(e.error, n.pos());
            throw e;
        } catch (ReturnSignal | BreakSignal | ContinueSignal s) {
            throw s;
        } catch (StackOverflowError so) {
            RError e = RError.of("Error", "Too many nested calls (stack overflow).")
                    .hint("A function probably calls itself without ever stopping.");
            locate(e, n.pos());
            throw e.raise();
        } catch (SyntaxError | Builtins.ExitSignal | Gil.StopSignal se) {
            throw se;
        } catch (RuntimeException ex) {
            RError e = RError.of("Error", "Internal error: " + ex);
            locate(e, n.pos());
            throw e.raise();
        }
    }

    private void locate(RError e, Pos pos) {
        if (e.line != 0) return;
        Frame f = frame();
        e.line = pos.line();
        e.sourceName = f != null && f.source != null ? f.source.name() : "?";
        e.where = f != null ? f.name : "?";
        if (f != null && f.source != null) e.fields.putIfAbsent("__source", f.source);
        e.fields.putIfAbsent("__col", (long) pos.col());
    }

    private Object execInner(Node n, Env env) {
        switch (n) {
            case ExprStmt s -> {
                Object v = eval(s.e(), env);
                if (v instanceof UINode node && !UI.get().isEmpty()) {
                    List<UINode> top = UI.get().peek();
                    if (!top.contains(node)) top.add(node);
                }
                return v;
            }
            case CondStmt s -> {
                boolean c = Values.truthy(eval(s.cond(), env));
                if (c != s.unless()) return exec(s.stmt(), env);
                return null;
            }
            case Block b -> {
                return execStatements(b.stmts(), new Env(env));
            }
            case VarDecl d -> {
                declare(d, env);
                return null;
            }
            case FnDecl d -> {
                RFunction fn = new RFunction(d.name(), d.params(), d.ret(), d.body(), env, source(), d.decorators(),
                        null, null, null, d.isStatic(), d.vis());
                if (fn.hasDecorator("test")) {
                    tests.add(fn);
                    if (d.params().isEmpty() && d.decorators().size() == 1 && !isIdentifier(d.name())) return null;
                }
                if (fn.hasDecorator("bench")) {
                    benches.add(fn);
                    if (!isIdentifier(d.name())) return null;
                }
                if (fn.hasDecorator("tool")) toolFunctions.add(fn);
                if (fn.hasDecorator("kernel_hook") || fn.hasDecorator("kernel_count")) Kernel.register(this, d, fn, env);
                if (fn.hasDecorator("fuzz")) {
                    fuzzes.add(fn);
                    if (!isIdentifier(d.name())) return null;
                }
                env.vars.put(d.name(), new Binding(fn, true, null, "fn"));
                if (fn.hasDecorator("wrap")) Bindings.wrap(this, fn, d, env);
                return null;
            }
            case ClassDecl d -> {
                Types.declareClass(this, d, env);
                return null;
            }
            case InterfaceDecl d -> {
                Types.declareInterface(this, d, env);
                return null;
            }
            case ImplDecl d -> {
                Types.declareImpl(this, d, env);
                return null;
            }
            case EnumDecl d -> {
                Types.declareEnum(this, d, env);
                return null;
            }
            case TypeAlias d -> {
                env.vars.put(d.name(), new Binding(new RTypeAlias(d.name(), d.type(), env), false, null, "type"));
                return null;
            }
            case Import d -> {
                importModule(d, env);
                return null;
            }
            case If s -> {
                if (Values.truthy(eval(s.cond(), env))) return exec(s.then(), env);
                if (s.otherwise() != null) return exec(s.otherwise(), env);
                return null;
            }
            case While s -> {
                while (Values.truthy(eval(s.cond(), env))) {
                    Gil.checkpoint();
                    try {
                        exec(s.body(), env);
                    } catch (BreakSignal b) {
                        break;
                    } catch (ContinueSignal c) {
                        // next round
                    }
                }
                return null;
            }
            case Loop s -> {
                while (true) {
                    Gil.checkpoint();
                    try {
                        exec(s.body(), env);
                    } catch (BreakSignal b) {
                        break;
                    } catch (ContinueSignal c) {
                        // next round
                    }
                }
                return null;
            }
            case For s -> {
                execFor(s, env);
                return null;
            }
            case Try s -> {
                return execTry(s, env);
            }
            case Return r -> throw new ReturnSignal(r.value() == null ? null : eval(r.value(), env));
            case Break b -> throw BreakSignal.INSTANCE;
            case Continue c -> throw ContinueSignal.INSTANCE;
            case Throw t -> throw toException(eval(t.value(), env));
            case Defer d -> {
                frame().defers.add(new Object[]{d.body(), env});
                return null;
            }
            case Unsafe u -> {
                Frame f = frame();
                f.unsafe++;
                try {
                    return exec(u.body(), env);
                } finally {
                    f.unsafe--;
                }
            }
            case Using u -> {
                Object res = eval(u.value(), env);
                Env inner = new Env(env);
                inner.define(u.name(), res, false);
                try {
                    return execStatements(u.body().stmts(), inner);
                } finally {
                    closeResource(res);
                }
            }
            case Expect x -> {
                return Expecter.run(this, x, env);
            }
            case Rule r -> {
                rules.add(this, r, env);
                return null;
            }
            case Assert as -> {
                Object left = null, right = null;
                boolean ok;
                if (as.cond() instanceof Binary b && List.of("==", "!=", "<", ">", "<=", ">=").contains(b.op())) {
                    left = eval(b.l(), env);
                    right = eval(b.r(), env);
                    ok = Values.truthy(Ops.binary(this, b.op(), left, right));
                } else {
                    ok = Values.truthy(eval(as.cond(), env));
                }
                if (!ok) {
                    String msg = as.message() != null ? Values.str(eval(as.message(), env)) + " (assert " + as.source() + ")"
                            : "assert " + as.source();
                    if (as.cond() instanceof Binary) msg += " (left side: " + Values.repr(left) + ", right side: " + Values.repr(right) + ")";
                    throw RbisException.of("AssertError", msg);
                }
                return null;
            }
            case Extern ex -> {
                List<String> types = new ArrayList<>(), names = new ArrayList<>();
                for (Param p : ex.params()) {
                    types.add(p.type().toString());
                    names.add(p.name());
                }
                env.define(ex.name(), Ffi.extern(this, ex.lib(), ex.name(), types, names, ex.ret() == null ? null : ex.ret().toString()), false);
                return null;
            }
            case Layout ly -> {
                env.define(ly.name(), new RLayout(ly), false);
                return null;
            }
            case Platform pf -> {
                Platforms.declare(this, pf, env);
                return null;
            }
            case App ap -> {
                return Platforms.run(this, ap, env);
            }
            case With w -> {
                Object v = eval(w.value(), env);
                if (v instanceof Caps.Set s) return Caps.narrow(s, () -> exec(w.body(), new Env(env)));
                if (v instanceof xyz.etworks.rbiscript.lib.Environments.Spec s) {
                    return xyz.etworks.rbiscript.lib.Environments.run(this, s, () -> exec(w.body(), new Env(env)));
                }
                throw RbisException.type("with needs caps(...) or env(...) to work inside, not "
                        + Values.typeName(v) + ".");
            }
            case Dialect d -> {
                env.define(d.name(), new RDialect(d, env), false);
                return null;
            }
            case Service sv -> {
                // as a service (rbis --service Name file.rbis), only that service's code runs; run directly, each
                // service runs where it's written, so it can be tried in the foreground
                if (serviceName != null && !serviceName.equals(sv.name())) return null;
                String before = runningService;
                runningService = sv.name();
                serviceRan = true;
                try {
                    return execStatements(sv.body().stmts(), new Env(env));
                } finally {
                    runningService = before;
                }
            }
            case Supervisor sv -> {
                RTable handle = Supervisors.start(this, sv, env);
                env.vars.put(sv.name(), new Binding(handle, false, null, "supervisor"));
                return handle;
            }
            case ShellLine s -> {
                runShellLine(s, env);
                return null;
            }
            default -> {
                return eval(n, env);
            }
        }
    }

    /** Runs a {@code $ cmd} line with its output going straight to the terminal; true when it worked. */
    private Object runShellLine(ShellLine s, Env env) {
        String cmd = buildCommand(s.parts(), env);
        if ("1".equals(getenv("RBIS_DRY_RUN"))) { // rbis --dry-run: show what would run, change nothing
            out.println(colour("#9e8c99", "(dry run) $ " + cmd));
            return true;
        }
        int code = Shell.runLive(cmd, cwd, envOverrides);
        if (code != 0) throw Shell.failure(cmd, code, null, null);
        return true;
    }

    private void closeResource(Object res) {
        if (res == null) return;
        Object close = Methods.tryMember(this, res, "close");
        if (close == null) close = Methods.tryMember(this, res, "dispose");
        if (close instanceof RCallable c) c.call(this, CallArgs.of(this));
    }

    private void declare(VarDecl d, Env env) {
        Object value = d.init() == null ? null : eval(d.init(), env);
        boolean mutable = d.kind().equals("var");
        if (d.names() != null) {
            List<Object> items = Methods.toList(this, value, "unpack");
            if (items.size() < d.names().size()) {
                throw RbisException.value("Can't unpack " + items.size() + " value" + (items.size() == 1 ? "" : "s")
                        + " into " + d.names().size() + " names.");
            }
            for (int i = 0; i < d.names().size(); i++) {
                if (!d.names().get(i).equals("_")) env.vars.put(d.names().get(i), new Binding(items.get(i), mutable, null, d.kind()));
            }
            return;
        }
        if (d.type() != null && !(value == null && d.init() == null)) {
            try {
                value = Types.coerce(this, value, d.type(), env);
                Types.check(this, value, d.type(), env, "'" + d.name() + "'");
            } catch (RbisException e) {
                if (d.init() != null) locate(e.error, d.init().pos());
                throw e;
            }
        }
        Binding b = new Binding(value, mutable, d.type(), d.kind());
        Bindings.applyDecorators(this, b, d, env);
        if (d.hook() != null) {
            b.hookParam = d.hookParam();
            b.hook = d.hook();
            b.hookEnv = env;
        }
        env.vars.put(d.name(), b);
    }

    private void execFor(For s, Env env) {
        Object iterable = eval(s.iter(), env);
        List<String> vars = s.vars();
        if (iterable instanceof RChannel ch) {
            boolean[] done = {false};
            while (true) {
                Object v = ch.recv(done);
                if (done[0]) return;
                if (!loopBody(s, env, vars, v, null)) return;
            }
        }
        if (iterable instanceof RCoroutine co) {
            while (!co.done) {
                Object v = co.resume(null);
                if (co.done) return;
                if (!loopBody(s, env, vars, v, null)) return;
            }
            return;
        }
        if (vars.size() == 2 && iterable instanceof RTable t) { // for k, v in table
            for (Map.Entry<Object, Object> e : entries(t)) {
                Gil.checkpoint();
                if (!loopBody(s, env, vars, e.getKey(), e.getValue())) return;
            }
            return;
        }
        Iterator<Object> it = Methods.iterate(this, iterable);
        long index = 0;
        while (it.hasNext()) {
            Gil.checkpoint();
            Object v = it.next();
            boolean go;
            if (vars.size() == 2 && !(v instanceof Tuple) && !(v instanceof List<?>)) {
                go = loopBody(s, env, vars, index, v); // for i, x in list
            } else {
                go = loopBody(s, env, vars, v, null);
            }
            if (!go) return;
            index++;
        }
    }

    private static List<Map.Entry<Object, Object>> entries(RTable t) {
        List<Map.Entry<Object, Object>> out = new ArrayList<>();
        for (int i = 0; i < t.arr.size(); i++) out.add(Map.entry((long) i, t.arr.get(i) == null ? NULL_MARK : t.arr.get(i)));
        for (var e : t.map.entrySet()) out.add(Map.entry(e.getKey(), e.getValue() == null ? NULL_MARK : e.getValue()));
        out.replaceAll(e -> e.getValue() == NULL_MARK ? new java.util.AbstractMap.SimpleEntry<>(e.getKey(), null) : e);
        return out;
    }

    private static final Object NULL_MARK = new Object();

    /** One round of a for loop; false means stop (break). */
    private boolean loopBody(For s, Env env, List<String> vars, Object a, Object b) {
        Env inner = new Env(env);
        if (vars.size() == 1) {
            inner.define(vars.get(0), a);
        } else if (b != null || !(a instanceof Tuple || a instanceof List<?>)) {
            inner.define(vars.get(0), a);
            inner.define(vars.get(1), b);
        } else {
            List<Object> parts = Methods.toList(this, a, "unpack");
            for (int i = 0; i < vars.size(); i++) inner.define(vars.get(i), i < parts.size() ? parts.get(i) : null);
        }
        try {
            execStatements(s.body().stmts(), inner);
        } catch (BreakSignal br) {
            return false;
        } catch (ContinueSignal c) {
            return true;
        }
        return true;
    }

    private Object execTry(Try s, Env env) {
        try {
            return exec(s.body(), env);
        } catch (RbisException e) {
            for (Catch c : s.catches()) {
                if (c.type() == null || Types.errorMatches(this, e.error, c.type(), env)) {
                    Env inner = new Env(env);
                    if (c.name() != null) inner.define(c.name(), e.error.payload != null ? e.error.payload : e.error);
                    return execStatements(c.body().stmts(), inner);
                }
            }
            throw e;
        } finally {
            if (s.fin() != null) exec(s.fin(), env);
        }
    }

    /** Turns a thrown value into an exception: an error as it is, text as an Error, an object as its class. */
    public RbisException toException(Object v) {
        if (v instanceof RError e) return new RbisException(e);
        if (v instanceof String s) return RbisException.of("Error", s);
        if (v instanceof RObject o) {
            Object msg = o.fields.get("message");
            RError e = RError.of(o.cls.name, msg == null ? Values.str(o) : Values.str(msg));
            e.payload = o;
            return new RbisException(e);
        }
        RError e = RError.of("Error", Values.str(v));
        e.payload = v;
        return new RbisException(e);
    }

    private void runDefers(Frame f) {
        RbisException first = null;
        for (int i = f.defers.size() - 1; i >= 0; i--) {
            Object[] d = f.defers.get(i);
            try {
                Node body = (Node) d[0];
                if (body instanceof Block b) execStatements(b.stmts(), new Env((Env) d[1]));
                else eval(body, (Env) d[1]);
            } catch (RbisException e) {
                if (first == null) first = e;
            }
        }
        f.defers.clear();
        if (first != null) throw first;
    }

    // ============================================================================================== expressions

    public Object eval(Node n, Env env) {
        switch (n) {
            case Lit l -> {
                return l.value();
            }
            case Interp s -> {
                StringBuilder sb = new StringBuilder();
                for (Object part : s.parts()) sb.append(part instanceof Node pn ? Values.str(eval(pn, env)) : part);
                return sb.toString();
            }
            case PathLit p -> {
                String text = Values.str(eval(p.text(), env));
                RPath rp = RPath.of(text);
                return rp.path().isAbsolute() ? rp : new RPath(cwd.resolve(rp.path()).normalize());
            }
            case Ident id -> {
                try {
                    return lookup(id.name(), env, id.pos());
                } catch (RbisException e) {
                    locate(e.error, id.pos());
                    throw e;
                }
            }
            case EnvVar e -> {
                Caps.env(e.name());
                return getenv(e.name());
            }
            case SelfRef s -> {
                Binding b = env.find("self");
                if (b != null) return b.value;
                RObject o = env.selfObject();
                if (o == null) throw RbisException.of("NameError", "'self' only means something inside a method.");
                return o;
            }
            case SuperRef s -> throw RbisException.of("NameError", "Use super.method(...) or super.init(...).");
            case ListLit l -> {
                List<Object> out = new ArrayList<>(l.items().size());
                for (Node item : l.items()) {
                    if (item instanceof Unary u && u.op().equals("...")) out.addAll(Methods.toList(this, eval(u.e(), env), "spread"));
                    else out.add(eval(item, env));
                }
                return out;
            }
            case TupleLit t -> {
                List<Object> out = new ArrayList<>();
                for (Node item : t.items()) out.add(eval(item, env));
                return new Tuple(List.copyOf(nullSafe(out)));
            }
            case TableComprehension c -> {
                return tableComprehension(c, env);
            }
            case QuotedBlock qb -> {
                return quoted(qb, env);
            }
            case WordLit w -> {
                return Sym.of(w.name());
            }
            case Query q -> {
                return Queries.run(this, q, env);
            }
            case Pre pr -> {
                Binding b = env.find(pr.name());
                if (b == null) {
                    throw RbisException.of("NameError", "'" + pr.name() + "' hasn't been declared, so it has no earlier value.").error
                            .hint("pre(x) gives the value x had before it last changed.").raise();
                }
                if (b.hasPrevious) return b.previous;
                return pr.otherwise() == null ? null : eval(pr.otherwise(), env);
            }
            case Comprehension c -> {
                return comprehension(c, env);
            }
            case TableLit t -> {
                RTable table = new RTable();
                for (Entry e : t.entries()) {
                    Object v = eval(e.value(), env);
                    if (e.key() != null) table.map.put(e.key(), v);
                    else if (e.keyExpr() != null) table.set(eval(e.keyExpr(), env), v);
                    else table.arr.add(v);
                }
                return table;
            }
            case Unary u -> {
                return Ops.unary(this, u.op(), eval(u.e(), env));
            }
            case Binary b -> {
                return binary(b, env);
            }
            case OrElse o -> {
                Object v;
                try {
                    v = o.l() instanceof ShellLine sl ? runShellLine(sl, env) : eval(o.l(), env);
                } catch (RbisException e) {
                    return fallback(o.fallback(), env, e.error);
                }
                if (v instanceof RError || !Values.truthy(v)) return fallback(o.fallback(), env, v instanceof RError re ? re : null);
                return v;
            }
            case Ternary t -> {
                return Values.truthy(eval(t.cond(), env)) ? eval(t.yes(), env) : eval(t.no(), env);
            }
            case Assign a -> {
                return assign(a, env);
            }
            case Send s -> {
                Object ch = eval(s.channel(), env);
                Object v = eval(s.value(), env);
                if (!(ch instanceof RChannel c)) throw RbisException.type("'<-' sends into a channel, not a " + Values.typeName(ch) + ".");
                c.send(v);
                return v;
            }
            case Call c -> {
                try {
                    return call(c, env);
                } catch (RbisException e) {
                    locate(e.error, c.pos());
                    throw e;
                }
            }
            case Member m -> {
                if (m.obj() instanceof SuperRef) return superMember(m.name(), env);
                Object obj = eval(m.obj(), env);
                if (obj == null && m.safe()) return null;
                if (m.safe() && obj instanceof RTable) { // t?.missing is null, like t["missing"]
                    Object v = Methods.tryMember(this, obj, m.name(), env);
                    return v == Methods.NONE ? null : v;
                }
                try {
                    return Methods.member(this, obj, m.name(), env);
                } catch (RbisException e) {
                    locate(e.error, m.pos());
                    throw e;
                }
            }
            case Index ix -> {
                Object obj = eval(ix.obj(), env);
                if (obj == null && ix.safe()) return null;
                Object key = eval(ix.index(), env);
                try {
                    return Methods.index(this, obj, key);
                } catch (RbisException e) {
                    locate(e.error, ix.pos());
                    throw e;
                }
            }
            case CompareChain cc -> {
                Object left = eval(cc.operands().get(0), env);
                for (int i = 0; i < cc.ops().size(); i++) {
                    Node rn = cc.operands().get(i + 1);
                    Object right = eval(rn, env);
                    Object ok;
                    try {
                        ok = Ops.binary(this, cc.ops().get(i), left, right);
                    } catch (RbisException e) {
                        locate(e.error, rn.pos());
                        throw e;
                    }
                    if (!Values.truthy(ok)) return false;
                    left = right;
                }
                return true;
            }
            case Slice s -> {
                Object obj = eval(s.obj(), env);
                return Methods.slice(this, obj, s.from() == null ? null : eval(s.from(), env), s.to() == null ? null : eval(s.to(), env),
                        s.step() == null ? null : eval(s.step(), env));
            }
            case Propagate p -> {
                Object v = eval(p.e(), env);
                if (v instanceof RError e) throw new RbisException(e);
                return v;
            }
            case Lambda l -> {
                RFunction fn = new RFunction(l.name(), l.params(), l.ret(), l.body(), env, source(), List.of(), null, null,
                        env.ownerClass(), false, null);
                fn.unsafeBody = inUnsafe();
                return fn;
            }
            case Backtick b -> {
                String cmd = buildCommand(b.parts(), env);
                return Shell.capture(cmd, cwd, envOverrides, null);
            }
            case Match m -> {
                return match(m, env);
            }
            case After a -> {
                return after(a, env);
            }
            case Spawn s -> {
                return spawn(s, env);
            }
            case Await a -> {
                return await(eval(a.e(), env));
            }
            case CoroutineLit c -> {
                return coroutine(c, env);
            }
            case Cast c -> {
                return Types.cast(this, eval(c.e(), env), c.type(), env, frame() != null && frame().unsafe > 0);
            }
            case Is i -> {
                boolean m = Types.matches(this, eval(i.e(), env), i.type(), env);
                return m != i.negate();
            }
            case RangeE r -> {
                Object a = eval(r.from(), env);
                Object b = eval(r.to(), env);
                if (!(a instanceof Long x) || !(b instanceof Long y)) {
                    throw RbisException.type("Ranges are made of whole numbers, not " + Values.typeName(a) + " and " + Values.typeName(b) + ".");
                }
                // ranges count up, and are empty when the end comes first (so for i in 1..<len(xs) is safe on
                // an empty list); count down with (1..10).reversed() or 10.down_to(1)
                return new RRange(x, y, r.inclusive(), 1);
            }
            case StructLit s -> {
                Object type = lookup(s.name(), env, s.pos());
                Map<String, Object> named = new LinkedHashMap<>();
                for (Arg a : s.fields()) named.put(a.name(), eval(a.value(), env));
                if (!(type instanceof RClass cls)) throw RbisException.type(s.name() + " isn't a struct or class.");
                return instantiate(cls, new CallArgs(this, new ArrayList<>(), named, null));
            }
            case ChanNew c -> {
                Map<String, Object> named = new LinkedHashMap<>();
                long cap = 0;
                for (Arg a : c.args()) {
                    Object v = eval(a.value(), env);
                    if (a.name() == null || a.name().equals("buffer") || a.name().equals("capacity")) cap = (Long) v;
                    named.put(a.name(), v);
                }
                return new RChannel((int) cap, c.elem() == null ? null : c.elem().toString());
            }
            case Deref d -> {
                Object p = eval(d.e(), env);
                if (p instanceof RPointer rp && inUnsafe()) return Ffi.read(rp, rp.type());
                throw pointerError(p);
            }
            case Pipe p -> {
                return pipe(p, env);
            }
            case PegLit p -> {
                Env pegEnv = new Env(env);
                Peg.define(pegEnv);
                List<Peg> parts = new ArrayList<>();
                for (Entry e : p.parts()) {
                    Peg part = Peg.of(eval(e.value(), pegEnv));
                    parts.add(e.key() == null ? part : new Peg.Label(e.key(), part));
                }
                return parts.size() == 1 ? parts.get(0) : new Peg.Seq(parts);
            }
            case Block b -> {
                return execStatements(b.stmts(), new Env(env));
            }
            default -> {
                return exec(n, env);
            }
        }
    }

    private static List<Object> nullSafe(List<Object> l) {
        // List.copyOf refuses nulls; tuples may hold null
        return java.util.Collections.unmodifiableList(new ArrayList<>(l));
    }

    /** Inside an unsafe { } block (in this function)? */
    public boolean inUnsafe() {
        Frame f = frame();
        return f != null && f.unsafe > 0;
    }

    public void needUnsafe(String what) {
        if (!inUnsafe()) {
            throw RbisException.of("UnsafeError", what + " happens inside unsafe { }.").error
                    .hint("Raw memory and C code are kept inside unsafe blocks so the rest of the program stays safe.").raise();
        }
    }

    RbisException pointerError(Object p) {
        if (frame() == null || frame().unsafe == 0) {
            return RbisException.of("UnsafeError", "Reading or writing through a pointer needs an unsafe { } block.")
                    .error.hint("Raw memory is kept inside unsafe blocks so the rest of the program stays safe.").raise();
        }
        return RbisException.type("Only a pointer can be read or written with *, not " + Values.typeName(p) + " (" + Values.repr(p) + ").");
    }

    private Object fallback(Node fb, Env env, RError err) {
        Env inner = new Env(env);
        inner.define("error", err);
        if (fb instanceof Block b) return execStatements(b.stmts(), inner);
        return eval(fb, inner);
    }

    public Object lookup(String name, Env env, Pos pos) {
        Binding b = env.find(name);
        if (b != null) return b.sysfs != null ? Bindings.readSysfs(this, b) : b.value;
        RObject holder = env.fieldHolder(name);
        if (holder != null) return holder.fields.get(name);
        RObject self = env.selfObject();
        if (self != null) {
            RFunction m = self.method(name);
            if (m != null) return m.bind(self);
        }
        RClass owner = env.ownerClass();
        if (owner != null) {
            RFunction st = owner.staticMethod(name);
            if (st != null) return st;
        }
        throw Suggest.nameError(name, env);
    }

    public Object getenv(String name) {
        if (envOverrides.containsKey(name)) return envOverrides.get(name);
        return System.getenv(name);
    }

    private Object binary(Binary b, Env env) {
        switch (b.op()) {
            case "and" -> {
                Object l = eval(b.l(), env);
                return Values.truthy(l) ? eval(b.r(), env) : l;
            }
            case "or" -> {
                Object l = eval(b.l(), env);
                return Values.truthy(l) ? l : eval(b.r(), env);
            }
            case "??" -> {
                Object l = eval(b.l(), env);
                return l != null ? l : eval(b.r(), env);
            }
            default -> {
                Object l = eval(b.l(), env), r = eval(b.r(), env);
                try {
                    return Ops.binary(this, b.op(), l, r);
                } catch (RbisException e) {
                    locate(e.error, b.pos());
                    throw e;
                }
            }
        }
    }

    private Object assign(Assign a, Env env) {
        Object value;
        if (a.op().equals("=")) {
            value = eval(a.value(), env);
        } else {
            Object cur = eval(a.target(), env);
            String op = a.op().substring(0, a.op().length() - 1);
            value = Ops.binary(this, op, cur, eval(a.value(), env));
        }
        switch (a.target()) {
            case Ident id -> setVariable(id.name(), value, env);
            case Member m -> {
                Object obj = m.obj() instanceof SelfRef ? eval(m.obj(), env) : eval(m.obj(), env);
                Methods.setMember(this, obj, m.name(), value, env);
                rules.changed(this, "." + m.name());
            }
            case Index ix -> {
                Object key = eval(ix.index(), env);
                Methods.setIndex(this, eval(ix.obj(), env), key, value);
                if (key instanceof String || key instanceof Sym) rules.changed(this, "." + Values.str(key));
            }
            case Deref d -> {
                Object p = eval(d.e(), env);
                if (!(p instanceof RPointer rp) || !inUnsafe()) throw pointerError(p);
                Ffi.write(rp, rp.type(), value);
            }
            default -> throw RbisException.type("Can't assign to that.");
        }
        return value;
    }

    /** A dialect that ships with rbis, written in RBIScript (src/main/resources/rbis/file). Loaded the first time. */
    public RDialect builtinDialect(String file, String name, String shown) {
        String key = "dialect:" + name;
        if (extras.get(key) instanceof RDialect d) return d;
        String text;
        try (var s = Interpreter.class.getResourceAsStream("/rbis/" + file)) {
            if (s == null) throw RbisException.of("ImportError", "The built-in dialect " + file + " is missing from rbis.jar.");
            text = new String(s.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw RbisException.of("ImportError", "Can't read the built-in dialect " + file + ": " + e.getMessage());
        }
        Source src = new Source(file, null, text);
        Env modEnv = new Env(globals);
        runIn(Parser.parse(src), modEnv, "<built-in " + file + ">", src);
        RDialect d = (RDialect) modEnv.find(name).value;
        d.shown = shown;
        extras.put(key, d);
        return d;
    }

    private RBlock quoted(QuotedBlock qb, Env env) {
        List<Object> items = new ArrayList<>(qb.items().size());
        for (Node item : qb.items()) {
            items.add(switch (item) {
                case WordLit w -> Sym.of(w.name());
                case QuotedBlock inner -> quoted(inner, env);
                default -> eval(item, env);
            });
        }
        return new RBlock(items, qb.lines(), qb.cols(), source());
    }

    public void setVariable(String name, Object value, Env env) {
        Binding b = env.find(name);
        if (b != null) {
            if (!b.mutable) {
                String what = b.kind.equals("fn") ? "a function" : b.kind.equals("const") ? "a const" : "a let";
                String typed = b.type == null ? "" : ": " + b.type;
                throw RbisException.of("TypeError", "Can't change '" + name + "': it's " + what + ".").error
                        .hint(b.kind.equals("let") || b.kind.equals("const")
                                ? "Declare it with var " + name + typed + (b.type == null ? "" : " (or " + b.type + " " + name + ")") + " if it needs to change."
                                : null)
                        .raise();
            }
            if (b.type != null) {
                value = Types.coerce(this, value, b.type, env);
                Types.check(this, value, b.type, env, "'" + name + "'");
            }
            if (b.sysfs != null) Bindings.writeSysfs(b, value);
            b.previous = b.value;
            b.hasPrevious = true;
            b.value = value;
            if (b.persist != null) b.persist.changed();
            if (b.hook != null) runHook(b.hookParam, b.hook, b.hookEnv, value, null);
            rules.changed(this, name);
            return;
        }
        RObject holder = env.fieldHolder(name);
        if (holder != null) {
            Methods.setField(this, holder, name, value, env);
            return;
        }
        throw RbisException.of("NameError", "'" + name + "' hasn't been declared.").error
                .hint("Declare it first: var " + name + " = ...").raise();
    }

    void runHook(String param, Block hook, Env env, Object value, RObject self) {
        Env inner = self != null ? new Env(env, self, self.cls) : new Env(env);
        if (self != null) inner.define("self", self, false);
        inner.define(param, value);
        execStatements(hook.stmts(), inner);
    }

    private Object superMember(String name, Env env) {
        RObject self = env.selfObject();
        RClass owner = env.ownerClass();
        if (self == null || owner == null || owner.parent == null) {
            throw RbisException.of("NameError", "super only works in a method of a class that extends another.");
        }
        if (name.equals("init")) {
            RFunction init = null;
            for (RClass c = owner.parent; c != null && init == null; c = c.parent) init = c.init;
            if (init == null) return new NativeFn("super.init", a -> null);
            return init.bind(self);
        }
        RFunction m = owner.parent.method(name);
        if (m == null) throw RbisException.of("NameError", owner.parent.name + " has no method " + name + "().");
        return m.bind(self);
    }

    private Object comprehension(Comprehension c, Env env) {
        List<Object> out = new ArrayList<>();
        comprehend(c.vars(), c.iter(), c.cond(), env, inner -> out.add(eval(c.expr(), inner)));
        return out;
    }

    private Object tableComprehension(TableComprehension c, Env env) {
        RTable out = new RTable();
        comprehend(c.vars(), c.iter(), c.cond(), env, inner -> out.set(eval(c.key(), inner), eval(c.value(), inner)));
        return out;
    }

    /** Runs {@code each} once per item that passes the condition, with the loop variables bound. */
    private void comprehend(List<String> vars, Node iterNode, Node cond, Env env, java.util.function.Consumer<Env> each) {
        Object source = eval(iterNode, env);
        Iterator<Object> it = source instanceof RTable t && vars.size() == 2 && t.arr.isEmpty()
                ? tablePairs(t) : Methods.iterate(this, source);
        long i = 0;
        while (it.hasNext()) {
            Object v = it.next();
            Env inner = new Env(env);
            if (vars.size() == 1) {
                inner.define(vars.get(0), v);
            } else if (v instanceof Tuple || v instanceof List<?>) {
                List<Object> parts = Methods.toList(this, v, "unpack");
                for (int k = 0; k < vars.size(); k++) inner.define(vars.get(k), k < parts.size() ? parts.get(k) : null);
            } else {
                inner.define(vars.get(0), i);
                inner.define(vars.get(1), v);
            }
            i++;
            if (cond != null && !Values.truthy(eval(cond, inner))) continue;
            each.accept(inner);
        }
    }

    private static Iterator<Object> tablePairs(RTable t) {
        List<Object> pairs = new ArrayList<>();
        for (var e : t.map.entrySet()) pairs.add(new Tuple(java.util.Arrays.asList(e.getKey(), e.getValue())));
        return pairs.iterator();
    }

    // ============================================================================================== pipes

    private Object pipe(Pipe p, Env env) {
        Object value = eval(p.value(), env);
        Node t = p.target();
        if (t instanceof Call c) {
            List<Object> pos = new ArrayList<>();
            Map<String, Object> named = new LinkedHashMap<>();
            for (Arg a : c.args()) {
                Object v = eval(a.value(), env);
                if (a.spread()) pos.addAll(Methods.toList(this, v, "spread"));
                else if (a.name() != null) named.put(a.name(), v);
                else pos.add(v);
            }
            RCallable block = c.block() == null ? null : (RCallable) eval(c.block(), env);
            if (c.callee() instanceof Ident id && env.fieldHolder(id.name()) == null && pipesAsMethod(value, id.name(), env)) {
                // call it as a method of the value: xs |> filter(_ > 1) is xs.filter(_ > 1)
                Object m = Methods.member(this, value, id.name(), env);
                return callValue(m, new CallArgs(this, pos, named, block), c.callee());
            }
            pos.add(0, value);
            return callValue(eval(c.callee(), env), new CallArgs(this, pos, named, block), c.callee());
        }
        if (t instanceof Ident id && env.fieldHolder(id.name()) == null && pipesAsMethod(value, id.name(), env)) {
            Object m = Methods.member(this, value, id.name(), env);
            return m instanceof RCallable ? callValue(m, CallArgs.of(this), t) : m;
        }
        return callValue(eval(t, env), CallArgs.of(this, value), t);
    }

    /**
     * Whether {@code value |> name(...)} means {@code value.name(...)}. It does when nothing called {@code name} is
     * in scope, and also when {@code name} is only a built-in (map, filter, len...) and the value has a method of
     * that name. A function the script defines always wins: {@code xs |> my_fn} calls my_fn(xs).
     */
    private boolean pipesAsMethod(Object value, String name, Env env) {
        Binding b = env.find(name);
        if (b == null) return true;
        if (b.value instanceof RFunction || b.value instanceof RClass || b.value instanceof REnum.Variant) return false;
        if (!(b.value instanceof NativeFn)) return false;
        return Methods.tryMember(this, value, name, env) != Methods.NONE;
    }

    // ============================================================================================== calls

    /** How deep calls can nest before it's treated as runaway recursion (Java's own stack is the other limit). */
    static final int MAX_DEPTH = 10_000;

    private Object call(Call c, Env env) {
        Object callee;
        if (c.callee() instanceof Member m && m.obj() instanceof SuperRef) {
            callee = superMember(m.name(), env);
        } else if (c.callee() instanceof Member m) {
            Object obj = eval(m.obj(), env);
            if (obj == null && m.safe()) return null;
            callee = Methods.member(this, obj, m.name(), env);
        } else {
            callee = eval(c.callee(), env);
        }
        List<Object> pos = new ArrayList<>();
        Map<String, Object> named = new LinkedHashMap<>();
        for (Arg a : c.args()) {
            Object v = eval(a.value(), env);
            if (a.spread()) pos.addAll(Methods.toList(this, v, "spread"));
            else if (a.name() != null) named.put(a.name(), v);
            else pos.add(v);
        }
        RCallable block = c.block() == null ? null : (RCallable) eval(c.block(), env);
        return callValue(callee, new CallArgs(this, pos, named, block), c.callee());
    }

    public Object callValue(Object callee, CallArgs args, Node calleeNode) {
        if (callee instanceof RCallable fn) {
            args.fn = fn.name();
            return fn.call(this, args);
        }
        if (callee instanceof RModule m && m.members.get("__call") instanceof RCallable fn) return fn.call(this, args);
        String what = calleeNode instanceof Ident id ? "'" + id.name() + "'"
                : calleeNode instanceof Member mm ? "'." + mm.name() + "'" : "This";
        throw RbisException.type(what + " is " + Values.typeName(callee) + " (" + Values.repr(callee) + "), not a function.");
    }

    public Object call(Object fn, Object... args) {
        return callValue(fn, CallArgs.of(this, args), null);
    }

    /** Calls a script function: binds arguments to parameters, checks types, runs defers. */
    public Object callFunction(RFunction f, CallArgs a) {
        Gil.checkpoint();
        if (f.caps != null && f.caps != Caps.current()) { // keep the limits it was made with, on top of these
            List<Caps.Set> both = new ArrayList<>(f.caps);
            List<Caps.Set> here = Caps.current();
            if (here != null) for (Caps.Set s : here) if (!both.contains(s)) both.add(s);
            List<Caps.Set> merged = List.copyOf(both);
            RFunction plain = f;
            return Caps.with(merged, () -> callFunctionLimited(plain, a));
        }
        return callFunctionLimited(f, a);
    }

    private Object callFunctionLimited(RFunction f, CallArgs a) {
        if (f.self != null && f.self.cls.kind.equals("grain")) return Grains.call(this, f, a, () -> callPlain(f, a));
        return callPlain(f, a);
    }

    private Object callPlain(RFunction f, CallArgs a) {
        Env env = new Env(f.closure, f.self, f.owner != null ? f.owner : null);
        if (f.self != null) env.define("self", f.self, false);
        else if (f.tableSelf != null) env.define("self", f.tableSelf, false);
        if (f.wrapped != null) env.define("wrapped", f.wrapped instanceof RFunction w && f.self != null ? w.bind(f.self) : f.wrapped, false);
        boolean lenient = f.name.startsWith("<");
        bindParams(f, a, env, lenient);
        Frame frame = new Frame(f.name, f.source);
        if (f.unsafeBody) frame.unsafe = 1; // a lambda written inside unsafe { } is unsafe too, like Rust's closures
        Deque<Frame> frames = FRAMES.get();
        if (frames.size() > MAX_DEPTH) {
            throw RbisException.of("Error", "Too many nested calls (over " + MAX_DEPTH + ").").error
                    .hint("A function probably calls itself without ever stopping.").raise();
        }
        frames.push(frame);
        Object result;
        boolean explicit = false;
        try {
            if (f.body instanceof Block b) {
                result = execStatements(b.stmts(), env);
                if (b.stmts().isEmpty() || !(b.stmts().get(b.stmts().size() - 1) instanceof ExprStmt)) result = null;
            } else {
                result = eval(f.body, env);
            }
        } catch (ReturnSignal r) {
            result = r.value;
            explicit = true;
        } catch (RbisException e) {
            e.error.trace.add(f.name + " (" + (f.source == null ? "?" : f.source.name()) + ":" + frame.line + ")");
            throw e;
        } finally {
            frames.pop();
            frames.push(frame);
            try {
                runDefers(frame);
            } finally {
                frames.pop();
            }
        }
        if (f.ret != null) {
            if (Types.isVoid(f.ret)) {
                if (explicit && result != null) {
                    throw RbisException.type(f.name + "() says it returns nothing, but returned " + Values.repr(result) + ".");
                }
                return null;
            }
            result = Types.coerce(this, result, Types.okPart(f.ret), f.closure);
            Types.check(this, result, Types.okPart(f.ret), f.closure, f.name + "()'s result");
        }
        return result;
    }

    private void bindParams(RFunction f, CallArgs a, Env env, boolean lenient) {
        List<Param> ps = f.params;
        int given = a.pos.size();
        int pi = 0;
        Map<String, Object> named = new LinkedHashMap<>(a.named);
        if (!lenient && !named.isEmpty()) { // a misspelt name says so, not "needs a value for" the real one
            List<String> names = new ArrayList<>();
            for (Param p : ps) names.add(p.name());
            for (String k : named.keySet()) {
                if (!names.contains(k)) {
                    String near = Suggest.closest(k, names);
                    throw RbisException.type(f.name + "() has no parameter called '" + k + "'.").error
                            .hint((near != null ? "Did you mean " + near + ":? " : "") + "Call it as " + signature(f) + ".").raise();
                }
            }
        }
        for (int i = 0; i < ps.size(); i++) {
            Param p = ps.get(i);
            Object v;
            if (p.rest()) {
                List<Object> rest = new ArrayList<>();
                while (pi < given) rest.add(a.pos.get(pi++));
                v = rest;
            } else if (pi < given) {
                v = a.pos.get(pi++);
                if (named.containsKey(p.name())) {
                    throw RbisException.type(f.name + "() got " + p.name() + " twice (by position and by name).");
                }
            } else if (named.containsKey(p.name())) {
                v = named.remove(p.name());
            } else if (i == ps.size() - 1 && a.block != null && !p.name().equals("it")) {
                v = a.block; // a trailing { } block fills the last parameter
            } else if (p.def() != null) {
                v = eval(p.def(), env);
            } else if (lenient || (p.type() != null && Types.isNullable(p.type()))) {
                v = null;
            } else {
                throw RbisException.type(f.name + "() needs a value for '" + p.name() + "'.").error
                        .hint("Call it as " + signature(f) + ".").raise();
            }
            if (p.type() != null) {
                v = Types.coerce(this, v, p.type(), f.closure);
                Types.check(this, v, p.type(), f.closure, f.name + "()'s '" + p.name() + "'");
            }
            env.vars.put(p.name(), new Binding(v, true, p.type(), "param"));
        }
        if (!lenient) {
            if (pi < given) {
                throw RbisException.type(f.name + "() takes " + ps.size() + " argument" + (ps.size() == 1 ? "" : "s")
                        + " but got " + given + ".").error.hint("Call it as " + signature(f) + ".").raise();
            }
            for (String extra : named.keySet()) {
                if (!a.named.isEmpty()) {
                    throw RbisException.type(f.name + "() has no parameter called '" + extra + "'.").error
                            .hint("Call it as " + signature(f) + ".").raise();
                }
            }
        }
    }

    static String signature(RFunction f) {
        StringBuilder sb = new StringBuilder(f.name).append('(');
        for (int i = 0; i < f.params.size(); i++) {
            Param p = f.params.get(i);
            if (i > 0) sb.append(", ");
            if (p.rest()) sb.append("...");
            sb.append(p.name());
            if (p.type() != null) sb.append(": ").append(p.type());
            if (p.def() != null) sb.append(" = …");
        }
        return sb.append(')').toString();
    }

    /** Makes an object: fields get their starting values, named arguments fill fields, then init runs. */
    public Object instantiate(RClass cls, CallArgs a) {
        if (cls.kind.equals("grain")) {
            throw RbisException.of("TypeError", cls.name + " is a grain, so there's one per id: use " + cls.name + ".get(id).").error
                    .hint(cls.name + ".get(\"maddie\") gives the same " + cls.name + " every time for that id.").raise();
        }
        return instantiate(cls, a, true);
    }

    Object instantiate(RClass cls, CallArgs a, boolean grainOk) {
        if (cls.kind.equals("interface")) throw RbisException.type("Can't make an object of interface " + cls.name + ".");
        RObject obj = new RObject(cls);
        Env fieldEnv = new Env(cls.env, obj, cls);
        fieldEnv.define("self", obj, false);
        for (VarDecl fd : cls.allFields()) {
            Object v = fd.init() != null ? eval(fd.init(), fieldEnv) : cls.kind.equals("struct") ? null : Types.zero(fd.type());
            if (fd.type() != null && v != null) {
                v = Types.coerce(this, v, fd.type(), cls.env);
                Types.check(this, v, fd.type(), cls.env, cls.name + "." + fd.name());
            }
            obj.fields.put(fd.name(), v);
        }
        RFunction init = null;
        for (RClass c = cls; c != null && init == null; c = c.parent) init = c.init;
        obj.initialising = true;
        try {
            if (init != null) {
                callFunction(init.bind(obj), a);
            } else {
                List<VarDecl> fs = cls.allFields();
                if (a.pos.size() > fs.size()) {
                    throw RbisException.type(cls.name + " has " + fs.size() + " field" + (fs.size() == 1 ? "" : "s")
                            + " but got " + a.pos.size() + " values.");
                }
                for (int i = 0; i < a.pos.size(); i++) Methods.setField(this, obj, fs.get(i).name(), a.pos.get(i), fieldEnv);
                for (var e : a.named.entrySet()) {
                    if (cls.field(e.getKey()) == null) {
                        throw RbisException.type(cls.name + " has no field '" + e.getKey() + "'.").error
                                .hint("Its fields are: " + String.join(", ", obj.fields.keySet())).raise();
                    }
                    Methods.setField(this, obj, e.getKey(), e.getValue(), fieldEnv);
                }
                if (cls.kind.equals("struct")) {
                    for (VarDecl fd : fs) {
                        if (fd.init() == null && obj.fields.get(fd.name()) == null && fd.type() != null && !Types.isNullable(fd.type())) {
                            throw RbisException.type(cls.name + " needs a value for '" + fd.name() + "'.").error
                                    .hint(cls.name + " { " + fd.name() + ": ... }").raise();
                        }
                    }
                }
            }
        } finally {
            obj.initialising = false;
        }
        for (String ev : List.of("start", "init")) {
            RFunction start = cls.event(ev);
            if (start != null) callFunction(start.bind(obj), CallArgs.of(this));
        }
        return obj;
    }

    public Object makeVariant(REnum.Variant v, CallArgs a) {
        if (v.fieldNames.isEmpty()) {
            if (a.size() > 0) throw RbisException.type(v.name() + " carries no data.");
            return v.unit;
        }
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < v.fieldNames.size(); i++) {
            String fname = v.fieldNames.get(i);
            Object val = i < a.pos.size() ? a.pos.get(i) : a.named.get(fname);
            if (val == null && !a.named.containsKey(fname) && i >= a.pos.size()) {
                throw RbisException.type(v.name() + " needs " + v.fieldNames.size() + " value" + (v.fieldNames.size() == 1 ? "" : "s") + ".");
            }
            TypeRef t = v.types.get(i);
            if (t != null) Types.check(this, val, t, globals, v.name() + "'s " + fname);
            values.add(val);
        }
        return new REnum.Value(v, java.util.Collections.unmodifiableList(values));
    }

    // ============================================================================================== match

    private Object match(Match m, Env env) {
        Object subject = eval(m.subject(), env);
        for (MatchArm arm : m.arms()) {
            Env inner = new Env(env);
            if (!Patterns.match(this, arm.pattern(), subject, inner)) continue;
            if (arm.guard() != null && !Values.truthy(eval(arm.guard(), inner))) continue;
            if (arm.body() instanceof Block b) return execStatements(b.stmts(), inner);
            return eval(arm.body(), inner);
        }
        return null;
    }

    // ============================================================================================== concurrency

    private synchronized ScheduledExecutorService scheduler() {
        if (scheduler == null) {
            scheduler = Executors.newScheduledThreadPool(1, r -> {
                Thread t = new Thread(r, "rbis-timers");
                t.setDaemon(true);
                return t;
            });
        }
        return scheduler;
    }

    public static long toMillis(Object delay) {
        if (delay instanceof Quantity q) return q.millis();
        if (delay instanceof Long l) return l * 1000;
        if (delay instanceof Double d) return Math.round(d * 1000);
        throw RbisException.type("A delay is a time like 5.sec, 200.ms or 10.frames (or a number of seconds), not "
                + Values.typeName(delay) + ".");
    }

    private Object after(After a, Env env) {
        long ms = toMillis(eval(a.delay(), env));
        if (a.action() instanceof Continue) {
            Gil.sleep(ms);
            throw ContinueSignal.INSTANCE;
        }
        if (a.action() instanceof Break) {
            Gil.sleep(ms);
            throw BreakSignal.INSTANCE;
        }
        return schedule(ms, "after " + ms + " ms", () -> {
            if (a.action() instanceof Block b) execStatements(b.stmts(), new Env(env));
            else eval(a.action(), env);
        });
    }

    /**
     * Runs {@code body} once after {@code ms}, on its own virtual thread under the lock. The program waits for it
     * before ending, unless it's cancelled. Errors are reported, not thrown (there's nobody to throw them to).
     */
    public RTimer schedule(long ms, String label, Runnable body) {
        RTimer timer = new RTimer(ms);
        pendingTimers.incrementAndGet();
        timer.onCancel = pendingTimers::decrementAndGet;
        Source src = source();
        List<Caps.Set> limits = Caps.current(); // a timer keeps the limits of the code that set it
        timer.future = scheduler().schedule(() -> {
            if (!timer.claim()) return; // cancelled just now
            Thread.ofVirtual().start(() -> {
                Caps.set(limits); // this thread was started by the timer thread, so it gets them here
                Gil.acquire();
                CURRENT.set(this);
                FRAMES.get().push(new Frame(label, src));
                try {
                    body.run();
                } catch (RbisException e) {
                    ErrorPrinter.print(this, e.error, "in " + label);
                } catch (ReturnSignal | BreakSignal | ContinueSignal ignored) {
                    // nothing to return to
                } finally {
                    FRAMES.get().clear();
                    pendingTimers.decrementAndGet();
                    Gil.release();
                }
            });
        }, ms, TimeUnit.MILLISECONDS);
        return timer;
    }

    /** Runs {@code body} now on a new virtual thread under the lock (for event deliveries from other threads). */
    public void runLater(String label, Runnable body) {
        schedule(0, label, body);
    }

    private Object spawn(Spawn s, Env env) {
        RTask task = new RTask(s.body() instanceof Block ? "block" : "expression");
        Source src = source();
        Thread.ofVirtual().name("rbis-task").start(() -> {
            Gil.acquire();
            CURRENT.set(this);
            FRAMES.get().push(new Frame("spawn", src));
            try {
                Object v = s.body() instanceof Block b ? execStatements(b.stmts(), new Env(env)) : eval(s.body(), env);
                task.future.complete(v);
            } catch (ReturnSignal r) {
                task.future.complete(r.value);
            } catch (RbisException e) {
                task.future.completeExceptionally(e);
                if (!task.awaited) ErrorPrinter.print(this, e.error, "in a spawned task");
            } catch (BreakSignal | ContinueSignal ignored) {
                task.future.complete(null);
            } finally {
                FRAMES.get().clear();
                Gil.release();
            }
        });
        return task;
    }

    public Object await(Object v) {
        if (v instanceof RTask t) {
            t.awaited = true;
            return t.await();
        }
        if (v instanceof List<?> l) {
            for (Object o : l) if (o instanceof RTask t) t.awaited = true;
            List<Object> out = new ArrayList<>();
            for (Object o : l) out.add(await(o));
            return out;
        }
        if (v instanceof Tuple t) {
            List<Object> out = new ArrayList<>();
            for (Object o : t.items()) out.add(await(o));
            return new Tuple(nullSafe(out));
        }
        if (v instanceof RCoroutine c) return c.resume(null);
        return v;
    }

    private Object coroutine(CoroutineLit c, Env env) {
        Source src = source();
        return new RCoroutine(() -> {
            CURRENT.set(this);
            FRAMES.get().push(new Frame("coroutine", src));
            try {
                return execStatements(c.body().stmts(), new Env(env));
            } catch (ReturnSignal r) {
                return r.value;
            } finally {
                FRAMES.get().clear();
            }
        });
    }

    // ============================================================================================== UI (views)

    /** Runs {@code builder} collecting the view nodes its statements produce. */
    public List<UINode> collect(Runnable builder) {
        List<UINode> nodes = new ArrayList<>();
        UI.get().push(nodes);
        try {
            builder.run();
        } finally {
            UI.get().pop();
        }
        return nodes;
    }

    public List<UINode> renderView(RObject view) {
        if (view.cls.body == null) throw RbisException.type(view.cls.name + " has no body { }.");
        return collect(() -> {
            Env env = new Env(view.cls.env, view, view.cls);
            env.define("self", view, false);
            execStatements(view.cls.body.stmts(), env);
        });
    }

    // ============================================================================================== shell & modules

    String buildCommand(List<Object> parts, Env env) {
        List<Object> evaluated = new ArrayList<>();
        for (Object p : parts) evaluated.add(p instanceof Node n ? eval(n, env) : new Shell.Literal((String) p));
        return Shell.build(evaluated);
    }

    private void importModule(Import d, Env env) {
        if (d.file()) {
            Path base = source() != null && source().path() != null ? source().path().getParent() : cwd;
            if (base == null) base = cwd;
            String rel = d.path().endsWith(".rbis") ? d.path() : d.path() + ".rbis";
            Path p = base.resolve(rel).normalize();
            RModule m = loadFileModule(p);
            String name = d.alias() != null ? d.alias() : p.getFileName().toString().replaceFirst("\\.rbis$", "");
            env.vars.put(name, new Binding(m, false, null, "import"));
            return;
        }
        String[] parts = d.path().split("\\.");
        Object m = stdModules.get(parts[0]);
        if (m == null) throw Suggest.importError(d.path(), stdModules.keySet());
        for (int i = 1; i < parts.length; i++) {
            Object nextM = m instanceof RModule rm ? rm.members.get(parts[i]) : null;
            if (nextM == null) throw Suggest.importError(d.path(), stdModules.keySet());
            m = nextM;
        }
        String name = d.alias() != null ? d.alias() : parts[parts.length - 1];
        env.vars.put(name, new Binding(m, false, null, "import"));
    }

    private RModule loadFileModule(Path p) {
        RModule cached = fileModules.get(p);
        if (cached != null) return cached;
        String text;
        try {
            text = Disk.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw RbisException.of("ImportError", "Can't read " + p + ": " + e.getMessage());
        }
        Source src = new Source(p.getFileName().toString(), p, text);
        Env modEnv = new Env(globals);
        RModule m = new RModule(p.getFileName().toString(), "file " + p);
        fileModules.put(p, m);
        runIn(Parser.parse(src), modEnv, "<module " + src.name() + ">", src);
        for (var e : modEnv.vars.entrySet()) m.members.put(e.getKey(), e.getValue().value);
        return m;
    }

    public Source source() {
        Frame f = frame();
        return f == null ? mainSource : f.source;
    }

    public String colour(String hex, String text) {
        if (!color) return text;
        int r = Integer.parseInt(hex.substring(1, 3), 16), g = Integer.parseInt(hex.substring(3, 5), 16), b = Integer.parseInt(hex.substring(5, 7), 16);
        return "\u001b[38;2;" + r + ";" + g + ";" + b + "m" + text + "\u001b[0m";
    }

    public void shutdown() {
        if (scheduler != null) scheduler.shutdownNow();
        if (extras.containsKey("grains")) {
            try {
                Grains.saveAll(this);
            } catch (RbisException e) {
                err.println(colour("#ec7a98", e.error.message));
            }
        }
        if (state != null) {
            try {
                state.save(); // @persist values changed inside lists and tables are kept too
            } catch (RbisException e) {
                err.println(colour("#ec7a98", e.error.message));
            }
        }
    }

    private State state;

    /** This script's saved values (@persist and sys.state). */
    public synchronized State state() {
        if (state == null) state = new State(this);
        return state;
    }
}
