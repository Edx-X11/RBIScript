package xyz.etworks.rbiscript.bare;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Node.*;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compiles the systems subset of RBIScript to x86-64 assembly, for code that runs with no operating system (a kernel)
 * or as a tiny static Linux program. The subset: functions, whole numbers (64-bit), pointers and {@code layout}s,
 * {@code let}/{@code var}, arithmetic and comparisons, {@code if}, {@code while}, {@code loop}, {@code for i in a..b},
 * {@code break}/{@code continue}/{@code return}, strings (as pointers to NUL-terminated bytes), {@code ord("A")} character
 * codes, globals, {@code reserve(n)} buffers and inline {@code asm!}. No garbage-collected values (lists, tables,
 * closures): there's nothing underneath to run them.
 *
 * <p>Code generation is deliberately simple and easy to follow: every expression leaves its value in {@code rax},
 * operands wait on the stack, locals live at {@code [rbp - 8n]}, and functions use the System V convention.
 */
public final class Compiler {

    /** A type the compiler tracks: a whole number, or a pointer to a scalar or a layout. */
    record Ty(boolean ptr, String elem) {
        static final Ty INT = new Ty(false, "i64");

        static Ty ptrTo(String e) {
            return new Ty(true, e);
        }
    }

    /** A layout's fields: offset, type, count (arrays) and bit fields. */
    record Field(String name, String type, int count, long offset, long size, List<BitField> bits) {
    }

    record LayoutInfo(String name, Map<String, Field> fields, long size) {
    }

    record Global(String label, Ty ty, Long constant, boolean isAddress) {
    }

    record Fn(String name, List<Param> params, Ty ret, Node body, Pos pos) {
    }

    public static final class BuildError extends RuntimeException {
        public final Pos pos;

        BuildError(Pos pos, String msg) {
            super(msg);
            this.pos = pos;
        }
    }

    final String target; // "limine" or "linux"
    final StringBuilder asm = new StringBuilder();
    final Map<String, LayoutInfo> layouts = new LinkedHashMap<>();
    final Map<String, Global> globals = new LinkedHashMap<>();
    final Map<String, Fn> fns = new LinkedHashMap<>();
    /** Data the program carries: label → bytes (strings, globals, buffers). */
    final Map<String, byte[]> data = new LinkedHashMap<>();
    final Map<String, Integer> align = new HashMap<>();
    final Map<String, String> strings = new HashMap<>();
    String entry;
    int labelCount;

    // per function
    Deque<Map<String, Object[]>> scopes = new ArrayDeque<>(); // name → {slot offset, Ty}
    int slots;
    String retLabel;
    Deque<String[]> loops = new ArrayDeque<>(); // {continue label, break label}

    public Compiler(String target) {
        this.target = target;
        // the Limine framebuffer, as the protocol lays it out
        addLayout(new Layout(new Pos(0, 0), "Framebuffer", false, List.of(
                new LayoutField("address", "u64", 1, List.of()), new LayoutField("width", "u64", 1, List.of()),
                new LayoutField("height", "u64", 1, List.of()), new LayoutField("pitch", "u64", 1, List.of()),
                new LayoutField("bpp", "u16", 1, List.of()), new LayoutField("memory_model", "u8", 1, List.of()),
                new LayoutField("red_mask_size", "u8", 1, List.of()), new LayoutField("red_mask_shift", "u8", 1, List.of()),
                new LayoutField("green_mask_size", "u8", 1, List.of()), new LayoutField("green_mask_shift", "u8", 1, List.of()),
                new LayoutField("blue_mask_size", "u8", 1, List.of()), new LayoutField("blue_mask_shift", "u8", 1, List.of()))));
    }

    static BuildError err(Node n, String msg) {
        return new BuildError(n == null ? new Pos(0, 0) : n.pos(), msg);
    }

    String label(String hint) {
        return ".L" + hint + (labelCount++);
    }

    void emit(String line) {
        asm.append("    ").append(line).append('\n');
    }

    void place(String label) {
        asm.append(label).append(":\n");
    }

    // ============================================================================================== types

    static long scalarSize(String t) {
        return switch (t) {
            case "u8", "i8", "bool", "char" -> 1;
            case "u16", "i16" -> 2;
            case "u32", "i32" -> 4;
            default -> 8;
        };
    }

    long sizeOf(String elem) {
        LayoutInfo l = layouts.get(elem);
        if (l != null) return l.size();
        return scalarSize(elem);
    }

    static boolean signed(String t) {
        return t.startsWith("i") || t.equals("char");
    }

    Ty typeOf(TypeRef t, Node at) {
        if (t == null) return Ty.INT;
        if (t instanceof TypeRef.Pointer p) {
            String inner = p.inner().toString();
            if (!layouts.containsKey(inner) && !isScalar(inner)) {
                throw err(at, "rbis build doesn't know the type " + inner + "; use u8-u64, i8-i64 or a layout.");
            }
            return Ty.ptrTo(inner);
        }
        String n = t.toString();
        if (isScalar(n) || n.equalsIgnoreCase("int") || n.equals("Bool") || n.equals("bool")) return Ty.INT;
        throw err(at, "rbis build works with whole numbers, pointers and layouts, not " + n + ".");
    }

    static boolean isScalar(String n) {
        return List.of("u8", "u16", "u32", "u64", "i8", "i16", "i32", "i64", "usize", "isize", "char").contains(n);
    }

    void addLayout(Layout l) {
        Map<String, Field> fields = new LinkedHashMap<>();
        long off = 0, maxAlign = 1;
        for (LayoutField f : l.fields()) {
            String type = f.type().replace("mut ", "");
            long elem = type.startsWith("*") ? 8 : scalarSize(type);
            long al = l.packed() ? 1 : elem;
            if (off % al != 0) off += al - off % al;
            fields.put(f.name(), new Field(f.name(), type.startsWith("*") ? "u64" : type, f.count(), off, elem, f.bits()));
            off += elem * f.count();
            maxAlign = Math.max(maxAlign, al);
        }
        if (off % maxAlign != 0) off += maxAlign - off % maxAlign;
        layouts.put(l.name(), new LayoutInfo(l.name(), fields, off));
    }

    // ============================================================================================== program

    /** Compiles a whole program (with the bare-metal prelude) into assembly. */
    public String compile(Block program, Block prelude) {
        for (Block b : List.of(prelude, program)) for (Node n : b.stmts()) declare(n);
        if (entry == null) {
            if (fns.containsKey("kmain")) entry = "kmain";
            else if (fns.containsKey("main")) entry = "main";
            else throw err(null, "There's nothing to start: mark the first function with @entry, or call it kmain.");
        }
        startCode();
        for (Fn f : fns.values()) function(f);
        return asm.toString();
    }

    void declare(Node n) {
        switch (n) {
            case FnDecl f -> {
                if (f.name() == null) throw err(f, "A function at the top needs a name.");
                if (fns.containsKey(f.name())) throw err(f, "There are two functions called " + f.name() + ".");
                for (Param p : f.params()) if (p.rest() || p.def() != null) throw err(f, "rbis build functions take plain parameters (no defaults or ...rest).");
                if (f.params().size() > 6) throw err(f, f.name() + " takes " + f.params().size() + " parameters; rbis build passes up to 6, in registers.");
                fns.put(f.name(), new Fn(f.name(), f.params(), typeOf(f.ret(), f), f.body(), f.pos()));
                for (Decorator d : f.decorators()) {
                    if (d.name().equals("entry")) {
                        if (entry != null) throw err(f, "Only one function can be the @entry; " + entry + " already is.");
                        entry = f.name();
                    }
                    else throw err(f, "@" + d.name() + " isn't used by rbis build (only @entry).");
                }
            }
            case Layout l -> addLayout(l);
            case VarDecl v -> global(v);
            case ExprStmt e when e.e() instanceof Lit lit && lit.value() instanceof String -> {
                // a string on its own: a doc comment, nothing to do
            }
            case Import i -> {
                // modules don't exist with no operating system; imports are allowed so the same file can also be checked
            }
            default -> throw err(n, "At the top of a bare-metal program there can only be functions, layouts and let/var/const. "
                    + "Code goes inside the @entry function.");
        }
    }

    void global(VarDecl v) {
        if (v.names() != null && v.names().size() > 1) throw err(v, "Declare one global at a time.");
        Node init = v.init();
        String label = "g_" + v.name();
        if (init instanceof Call c && c.callee() instanceof Ident id && id.name().equals("reserve")) { // let buffer = reserve(4096)
            long n = constant(c.args().get(0).value());
            if (n <= 0 || n > (1L << 30)) throw err(v, "reserve(n) takes 1 byte to 1 GB.");
            data.put(label, new byte[(int) n]);
            align.put(label, 16);
            globals.put(v.name(), new Global(label, Ty.ptrTo("u8"), null, true));
            return;
        }
        if (init instanceof Lit lit && lit.value() instanceof String s && !v.kind().equals("var")) {
            globals.put(v.name(), new Global(string(s), Ty.ptrTo("u8"), null, true));
            return;
        }
        Ty ty = v.type() == null ? Ty.INT : typeOf(v.type(), v);
        long value = init == null ? 0 : constant(init);
        if (!v.kind().equals("var")) {
            globals.put(v.name(), new Global(null, ty, value, false));
            return;
        }
        byte[] b = new byte[8];
        for (int i = 0; i < 8; i++) b[i] = (byte) (value >> (8 * i));
        data.put(label, b);
        align.put(label, 8);
        globals.put(v.name(), new Global(label, ty, null, false));
    }

    /** A value worked out now: numbers, 'A', and + - * / % << >> & | of those, and constants. */
    long constant(Node n) {
        switch (n) {
            case Lit l when l.value() instanceof Long v -> {
                return v;
            }
            case Lit l when l.value() instanceof Boolean b -> {
                return b ? 1 : 0;
            }
            case Lit l when l.value() instanceof String s && s.codePointCount(0, s.length()) == 1 -> {
                return s.codePointAt(0);
            }
            case Ident id when globals.containsKey(id.name()) && globals.get(id.name()).constant() != null -> {
                return globals.get(id.name()).constant();
            }
            case Unary u when u.op().equals("-") -> {
                return -constant(u.e());
            }
            case Cast c -> {
                return constant(c.e());
            }
            case Binary b -> {
                long x = constant(b.l()), y = constant(b.r());
                return switch (b.op()) {
                    case "+" -> x + y;
                    case "-" -> x - y;
                    case "*" -> x * y;
                    case "/" -> x / y;
                    case "%" -> x % y;
                    case "<<" -> x << y;
                    case ">>" -> x >> y;
                    case "&" -> x & y;
                    case "|" -> x | y;
                    case "^" -> x ^ y;
                    default -> throw err(n, "'" + b.op() + "' can't be worked out ahead of time.");
                };
            }
            default -> throw err(n, "A global's value must be known ahead of time (a number, a string or reserve(n)).");
        }
    }

    String string(String s) {
        return strings.computeIfAbsent(s, k -> {
            String label = "s_" + strings.size();
            byte[] b = k.getBytes(StandardCharsets.UTF_8);
            byte[] z = new byte[b.length + 1];
            System.arraycopy(b, 0, z, 0, b.length);
            data.put(label, z);
            return label;
        });
    }

    void startCode() {
        place("_start");
        if (target.equals("linux")) {
            emit("call f_" + entry);
            emit("mov rdi, rax");
            emit("mov rax, 60"); // exit(code)
            emit("syscall");
        } else {
            emit("call f_serial_init");
            emit("call f_" + entry);
            place(".Lhalt");
            emit("cli");
            emit("hlt");
            emit("jmp .Lhalt");
        }
    }

    // ============================================================================================== functions

    void function(Fn f) {
        scopes.clear();
        scopes.push(new HashMap<>());
        slots = 0;
        loops.clear();
        retLabel = ".Lret_" + f.name();
        StringBuilder outer = new StringBuilder(asm);
        asm.setLength(0);
        String[] regs = {"rdi", "rsi", "rdx", "rcx", "r8", "r9"};
        for (int i = 0; i < f.params().size(); i++) {
            Param p = f.params().get(i);
            int slot = newSlot(p.name(), typeOf(p.type(), f.body()));
            emit("mov qword ptr [rbp - " + slot + "], " + regs[i]);
        }
        if (f.body() instanceof Block b) statements(b);
        else {
            expr(f.body());
        }
        String body = asm.toString();
        asm.setLength(0);
        asm.append(outer);
        place("f_" + f.name());
        emit("push rbp");
        emit("mov rbp, rsp");
        long frame = (slots * 8L + 15) / 16 * 16;
        if (frame > 0) emit("sub rsp, " + frame);
        if (!(f.body() instanceof Block)) asm.append(body);
        else {
            asm.append(body);
            emit("xor eax, eax"); // falling off the end returns 0
        }
        place(retLabel);
        emit("leave");
        emit("ret");
    }

    int newSlot(String name, Ty ty) {
        slots++;
        int off = slots * 8;
        scopes.peek().put(name, new Object[]{off, ty});
        return off;
    }

    Object[] local(String name) {
        for (Map<String, Object[]> s : scopes) if (s.containsKey(name)) return s.get(name);
        return null;
    }

    // ============================================================================================== statements

    void statements(Block b) {
        scopes.push(new HashMap<>());
        for (Node n : b.stmts()) statement(n);
        scopes.pop();
    }

    void statement(Node n) {
        switch (n) {
            case VarDecl v -> {
                if (v.names() != null && v.names().size() > 1) throw err(v, "Declare one variable at a time.");
                Ty ty;
                if (v.init() != null) {
                    Ty t = expr(v.init());
                    ty = v.type() != null ? typeOf(v.type(), v) : t;
                } else {
                    emit("xor eax, eax");
                    ty = typeOf(v.type(), v);
                }
                int slot = newSlot(v.name(), ty);
                emit("mov qword ptr [rbp - " + slot + "], rax");
            }
            case ExprStmt e -> expr(e.e());
            case Block b -> statements(b);
            case If i -> {
                String no = label("else"), end = label("endif");
                cond(i.cond(), no);
                statements(i.then());
                if (i.otherwise() != null) {
                    emit("jmp " + end);
                    place(no);
                    if (i.otherwise() instanceof Block b) statements(b);
                    else statement(i.otherwise());
                    place(end);
                } else {
                    place(no);
                }
            }
            case While w -> {
                String top = label("while"), end = label("wend");
                place(top);
                cond(w.cond(), end);
                loops.push(new String[]{top, end});
                statements(w.body());
                loops.pop();
                emit("jmp " + top);
                place(end);
            }
            case Loop l -> {
                String top = label("loop"), end = label("lend");
                place(top);
                loops.push(new String[]{top, end});
                statements(l.body());
                loops.pop();
                emit("jmp " + top);
                place(end);
            }
            case For f -> forLoop(f);
            case Return r -> {
                if (r.value() != null) expr(r.value());
                else emit("xor eax, eax");
                emit("jmp " + retLabel);
            }
            case Break b -> {
                if (loops.isEmpty()) throw err(b, "break is only inside a loop.");
                emit("jmp " + loops.peek()[1]);
            }
            case Continue c -> {
                if (loops.isEmpty()) throw err(c, "continue is only inside a loop.");
                emit("jmp " + loops.peek()[0]);
            }
            case Unsafe u -> statements(u.body()); // everything here is unsafe already
            case CondStmt c -> { // x() if cond / x() unless cond
                String skip = label("cs");
                if (c.unless()) {
                    expr(c.cond());
                    emit("test rax, rax");
                    emit("jnz " + skip);
                } else {
                    cond(c.cond(), skip);
                }
                statement(c.stmt());
                place(skip);
            }
            default -> throw err(n, "rbis build can't compile " + what(n) + " statements; "
                    + "the bare-metal subset has let/var, if, while, loop, for, return, break, continue and expressions.");
        }
    }

    void forLoop(For f) {
        if (f.vars().size() != 1 || !(f.iter() instanceof RangeE r)) {
            throw err(f, "In rbis build, for loops count over a range: for i in 0..<10 { }.");
        }
        scopes.push(new HashMap<>());
        expr(r.from());
        int var = newSlot(f.vars().get(0), Ty.INT);
        emit("mov qword ptr [rbp - " + var + "], rax");
        expr(r.to());
        int end = newSlot("$end" + labelCount, Ty.INT);
        emit("mov qword ptr [rbp - " + end + "], rax");
        String top = label("for"), next = label("fnext"), done = label("fend");
        place(top);
        emit("mov rax, qword ptr [rbp - " + var + "]");
        emit("mov rcx, qword ptr [rbp - " + end + "]");
        emit("cmp rax, rcx");
        emit((r.inclusive() ? "jg " : "jge ") + done);
        loops.push(new String[]{next, done});
        statements(f.body());
        loops.pop();
        place(next);
        emit("mov rax, qword ptr [rbp - " + var + "]");
        emit("inc rax");
        emit("mov qword ptr [rbp - " + var + "], rax");
        emit("jmp " + top);
        place(done);
        scopes.pop();
    }

    /** Jumps to {@code no} when the condition is false. */
    void cond(Node c, String no) {
        expr(c);
        emit("test rax, rax");
        emit("jz " + no);
    }

    // ============================================================================================== expressions

    /** Puts the value in rax and gives its type. */
    Ty expr(Node n) {
        switch (n) {
            case Lit l -> {
                Object v = l.value();
                if (v instanceof Long x) {
                    emit("mov rax, " + x);
                    return Ty.INT;
                }
                if (v instanceof Boolean b) {
                    emit(b ? "mov eax, 1" : "xor eax, eax");
                    return Ty.INT;
                }
                if (v == null) {
                    emit("xor eax, eax");
                    return Ty.INT;
                }
                if (v instanceof String s) {
                    emit("mov rax, " + string(s));
                    return Ty.ptrTo("u8");
                }
                throw err(n, "rbis build works with whole numbers; " + v + " isn't one.");
            }
            case Interp i when i.parts().size() == 1 && i.parts().get(0) instanceof String s -> {
                emit("mov rax, " + string(s));
                return Ty.ptrTo("u8");
            }
            case Interp i -> throw err(n, "Strings with {...} in them need a runtime to build; use puts(...) and put_int(...) one piece at a time.");
            case Ident id -> {
                Object[] loc = local(id.name());
                if (loc != null) {
                    emit("mov rax, qword ptr [rbp - " + loc[0] + "]");
                    return (Ty) loc[1];
                }
                Global g = globals.get(id.name());
                if (g != null) {
                    if (g.constant() != null) {
                        emit("mov rax, " + g.constant());
                    } else if (g.isAddress()) {
                        emit("mov rax, " + g.label()); // a string or a buffer: its address
                    } else {
                        emit("mov rax, " + g.label());
                        emit("mov rax, qword ptr [rax]");
                    }
                    return g.ty();
                }
                if (fns.containsKey(id.name())) {
                    emit("mov rax, f_" + id.name());
                    return Ty.INT;
                }
                throw err(n, "'" + id.name() + "' isn't declared here.");
            }
            case Unary u -> {
                Ty t = expr(u.e());
                switch (u.op()) {
                    case "-" -> emit("neg rax");
                    case "!", "not" -> {
                        emit("test rax, rax");
                        emit("sete al");
                        emit("movzx eax, al");
                    }
                    case "~" -> emit("not rax");
                    case "+" -> {
                    }
                    default -> throw err(n, "rbis build doesn't know the operator " + u.op() + ".");
                }
                return u.op().equals("-") || u.op().equals("~") ? Ty.INT : t.ptr() ? Ty.INT : t;
            }
            case Binary b -> {
                return binary(b);
            }
            case CompareChain c -> {
                String no = label("cc"), end = label("ccend");
                for (int i = 0; i < c.ops().size(); i++) {
                    expr(new Binary(c.pos(), c.ops().get(i), c.operands().get(i), c.operands().get(i + 1)));
                    emit("test rax, rax");
                    emit("jz " + no);
                }
                emit("mov eax, 1");
                emit("jmp " + end);
                place(no);
                emit("xor eax, eax");
                place(end);
                return Ty.INT;
            }
            case Ternary t -> {
                String no = label("tno"), end = label("tend");
                cond(t.cond(), no);
                Ty a = expr(t.yes());
                emit("jmp " + end);
                place(no);
                expr(t.no());
                place(end);
                return a;
            }
            case Assign a -> {
                return assign(a);
            }
            case Cast c -> {
                Ty from = expr(c.e());
                if (c.type() instanceof TypeRef.Pointer) return typeOf(c.type(), c);
                String to = c.type().toString();
                switch (to) {
                    case "u8" -> emit("movzx eax, al");
                    case "u16" -> emit("movzx eax, ax");
                    case "u32" -> emit("mov eax, eax");
                    case "i8" -> emit("movsx rax, al");
                    case "i16" -> emit("movsx rax, ax");
                    case "i32" -> {
                        emit("mov dword ptr [rsp - 8], eax");
                        emit("movsxd rax, dword ptr [rsp - 8]");
                    }
                    default -> {
                        if (!isScalar(to) && !to.equalsIgnoreCase("int")) throw err(c, "rbis build can cast to whole-number types and pointers, not " + to + ".");
                    }
                }
                return Ty.INT;
            }
            case Deref d -> {
                Ty t = expr(d.e());
                if (!t.ptr()) throw err(d, "* reads through a pointer, and this isn't one (cast it: x as *mut u8).");
                if (layouts.containsKey(t.elem())) throw err(d, "*p of a whole layout isn't a value; read one field: p.name.");
                load(t.elem());
                return Ty.INT;
            }
            case Index ix -> {
                Ty t = address(ix);
                if (layouts.containsKey(t.elem())) return Ty.ptrTo(t.elem()); // p[i] of layouts: the i-th one
                load(t.elem());
                return Ty.INT;
            }
            case Member m -> {
                return member(m);
            }
            case Call c -> {
                return call(c);
            }
            default -> throw err(n, "rbis build can't compile " + what(n) + ": with no operating system there's no memory manager "
                    + "behind them. The bare-metal subset has numbers, pointers, layouts, strings, calls and arithmetic.");
        }
    }

    /** Loads the value at [rax] of a scalar type into rax. */
    void load(String elem) {
        long size = scalarSize(elem);
        boolean s = signed(elem);
        switch ((int) size) {
            case 1 -> emit(s ? "movsx rax, byte ptr [rax]" : "movzx eax, byte ptr [rax]");
            case 2 -> emit(s ? "movsx rax, word ptr [rax]" : "movzx eax, word ptr [rax]");
            case 4 -> emit(s ? "movsxd rax, dword ptr [rax]" : "mov eax, dword ptr [rax]");
            default -> emit("mov rax, qword ptr [rax]");
        }
    }

    /** Stores rcx at [rax] with a scalar type's size. */
    void store(String elem) {
        switch ((int) scalarSize(elem)) {
            case 1 -> emit("mov byte ptr [rax], cl");
            case 2 -> emit("mov word ptr [rax], cx");
            case 4 -> emit("mov dword ptr [rax], ecx");
            default -> emit("mov qword ptr [rax], rcx");
        }
    }

    /** p[i]: the address in rax, the element type back. */
    Ty address(Index ix) {
        Ty t = expr(ix.obj());
        if (!t.ptr()) throw err(ix, "[...] indexes through a pointer, and this isn't one (cast it: x as *mut u32).");
        emit("push rax");
        expr(ix.index());
        long size = sizeOf(t.elem());
        if (size != 1) emit("imul rax, rax, " + size);
        emit("mov rcx, rax");
        emit("pop rax");
        emit("add rax, rcx");
        return t;
    }

    /** p.field: the field's address in rax, and the field. */
    Field fieldAddress(Member m) {
        Ty t = expr(m.obj());
        if (!t.ptr() || !layouts.containsKey(t.elem())) {
            throw err(m, "." + m.name() + " reads a field through a pointer to a layout (let h = p as *Header; h." + m.name() + ").");
        }
        LayoutInfo l = layouts.get(t.elem());
        Field f = l.fields().get(m.name());
        if (f != null) {
            if (f.offset() != 0) emit("add rax, " + f.offset());
            return f;
        }
        for (Field c : l.fields().values()) {
            for (int i = 0, shift = 0; i < c.bits().size(); shift += c.bits().get(i).width(), i++) {
                if (c.bits().get(i).name().equals(m.name())) {
                    if (c.offset() != 0) emit("add rax, " + c.offset());
                    return new Field(m.name(), c.type(), -1, shift, c.bits().get(i).width(), List.of());
                }
            }
        }
        throw err(m, "layout " + l.name() + " has no field " + m.name() + ".");
    }

    Ty member(Member m) {
        if (m.obj() instanceof Ident id && layouts.containsKey(id.name()) && local(id.name()) == null) { // Header.size
            if (m.name().equals("size")) {
                emit("mov rax, " + layouts.get(id.name()).size());
                return Ty.INT;
            }
            throw err(m, "A layout has .size; its fields are read through a pointer.");
        }
        Field f = fieldAddress(m);
        if (f.count() == -1) { // a bit field: offset is the shift, size the width
            load(f.type());
            if (f.offset() != 0) emit("shr rax, " + f.offset());
            emit("and rax, " + ((1L << f.size()) - 1));
            return Ty.INT;
        }
        if (f.count() > 1) return Ty.ptrTo(f.type()); // an array field: a pointer to its first item
        load(f.type());
        return Ty.INT;
    }

    Ty binary(Binary b) {
        String op = b.op();
        if (op.equals("and") || op.equals("&&") || op.equals("or") || op.equals("||")) {
            boolean and = op.equals("and") || op.equals("&&");
            // like the rest of RBIScript: the value that decided it (1 and 5 is 5, 0 or 3 is 3)
            String end = label("scend");
            expr(b.l());
            emit("test rax, rax");
            emit((and ? "jz " : "jnz ") + end);
            expr(b.r());
            place(end);
            return Ty.INT;
        }
        Ty lt = expr(b.l());
        emit("push rax");
        Ty rt = expr(b.r());
        if (lt.ptr() && (op.equals("+") || op.equals("-")) && !rt.ptr()) { // pointer + n counts items
            long size = sizeOf(lt.elem());
            if (size != 1) emit("imul rax, rax, " + size);
        }
        emit("mov rcx, rax");
        emit("pop rax");
        switch (op) {
            case "+" -> emit("add rax, rcx");
            case "-" -> {
                emit("sub rax, rcx");
                if (lt.ptr() && rt.ptr()) { // p - q: items apart
                    long size = sizeOf(lt.elem());
                    if (size > 1) {
                        emit("mov rcx, " + size);
                        emit("cqo");
                        emit("idiv rcx");
                    }
                    return Ty.INT;
                }
            }
            case "*" -> emit("imul rax, rcx");
            case "**" -> { // whole-number power by repeated multiplying (a negative power gives 0, as 1/x rounds down)
                String top = label("pow"), done = label("powend");
                emit("mov rdx, rax");
                emit("mov eax, 1");
                place(top);
                emit("test rcx, rcx");
                emit("jle " + done);
                emit("imul rax, rdx");
                emit("dec rcx");
                emit("jmp " + top);
                place(done);
            }
            case "/" -> {
                emit("cqo");
                emit("idiv rcx");
            }
            case "%" -> { // the remainder takes the divisor's sign, as in the rest of RBIScript: -7 % 2 is 1
                String done = label("mod");
                emit("cqo");
                emit("idiv rcx");
                emit("mov rax, rdx");
                emit("test rax, rax");
                emit("jz " + done);
                emit("xor rdx, rcx");
                emit("jns " + done);
                emit("add rax, rcx");
                place(done);
            }
            case "&" -> emit("and rax, rcx");
            case "|" -> emit("or rax, rcx");
            case "^" -> emit("xor rax, rcx");
            case "<<" -> emit("shl rax, cl");
            case ">>" -> emit("sar rax, cl");
            case ">>>" -> emit("shr rax, cl");
            case "==", "!=", "<", "<=", ">", ">=" -> {
                emit("cmp rax, rcx");
                emit("set" + switch (op) {
                    case "==" -> "e";
                    case "!=" -> "ne";
                    case "<" -> "l";
                    case "<=" -> "le";
                    case ">" -> "g";
                    default -> "ge";
                } + " al");
                emit("movzx eax, al");
                return Ty.INT;
            }
            default -> throw err(b, "rbis build doesn't know the operator " + op + ".");
        }
        return lt.ptr() && (op.equals("+") || op.equals("-")) ? lt : Ty.INT;
    }

    Ty assign(Assign a) {
        Node value = a.op().equals("=") ? a.value() : new Binary(a.pos(), a.op().substring(0, a.op().length() - 1), a.target(), a.value());
        switch (a.target()) {
            case Ident id -> {
                Ty t = expr(value);
                Object[] loc = local(id.name());
                if (loc != null) {
                    emit("mov qword ptr [rbp - " + loc[0] + "], rax");
                    return t;
                }
                Global g = globals.get(id.name());
                if (g == null) throw err(a, "'" + id.name() + "' isn't declared here.");
                if (g.label() == null || g.isAddress()) throw err(a, "'" + id.name() + "' can't change (declare it with var).");
                emit("mov rcx, " + g.label());
                emit("mov qword ptr [rcx], rax");
                return t;
            }
            case Deref d -> {
                Ty pt = expr(d.e());
                if (!pt.ptr()) throw err(d, "*p = ... writes through a pointer, and this isn't one.");
                emit("push rax");
                expr(value);
                emit("mov rcx, rax");
                emit("pop rax");
                store(pt.elem());
                emit("mov rax, rcx");
                return Ty.INT;
            }
            case Index ix -> {
                Ty pt = address(ix);
                emit("push rax");
                expr(value);
                emit("mov rcx, rax");
                emit("pop rax");
                store(pt.elem());
                emit("mov rax, rcx");
                return Ty.INT;
            }
            case Member m -> {
                Field f = fieldAddress(m);
                emit("push rax");
                expr(value);
                emit("mov rcx, rax");
                emit("pop rax");
                if (f.count() == -1) { // bit field: read, change those bits, write back
                    long mask = ((1L << f.size()) - 1) << f.offset();
                    emit("push rcx");
                    emit("push rax");
                    load(f.type());
                    emit("mov rdx, " + ~mask);
                    emit("and rax, rdx");
                    emit("pop rdx");     // the address
                    emit("pop rcx");     // the new value
                    emit("push rcx");
                    if (f.offset() != 0) emit("shl rcx, " + f.offset());
                    emit("mov rsi, " + mask);
                    emit("and rcx, rsi");
                    emit("or rcx, rax");
                    emit("mov rax, rdx");
                    store(f.type());
                    emit("pop rax");
                    return Ty.INT;
                }
                if (f.count() > 1) throw err(m, "An array field is written one item at a time: p." + m.name() + "[0] = ...");
                store(f.type());
                emit("mov rax, rcx");
                return Ty.INT;
            }
            default -> throw err(a, "rbis build can assign to a variable, *p, p[i] or p.field.");
        }
    }

    // ============================================================================================== calls

    Ty call(Call c) {
        String name = c.callee() instanceof Ident id ? id.name() : null;
        if (name == null) throw err(c, "rbis build calls functions by name.");
        List<Node> args = new ArrayList<>();
        for (Arg a : c.args()) {
            if (a.name() != null || a.spread()) throw err(c, "rbis build passes arguments in order (no names or ...).");
            args.add(a.value());
        }
        switch (name) {
            case "asm!" -> {
                if (args.size() != 1 || !(args.get(0) instanceof Lit l) || !(l.value() instanceof String s)) {
                    throw err(c, "In rbis build, asm! takes one string of assembly: asm!(\"cli; hlt\").");
                }
                checkAsm(c, s);
                for (String line : s.split("[\n;]")) if (!line.isBlank()) emit(line.strip());
                return Ty.INT;
            }
            case "outb", "outw", "outl" -> {
                need(c, args, 2);
                expr(args.get(1));
                emit("push rax");
                expr(args.get(0));
                emit("mov rdx, rax");
                emit("pop rax");
                emit(switch (name) {
                    case "outb" -> "out dx, al";
                    case "outw" -> "out dx, ax";
                    default -> "out dx, eax";
                });
                return Ty.INT;
            }
            case "inb", "inw", "inl" -> {
                need(c, args, 1);
                expr(args.get(0));
                emit("mov rdx, rax");
                emit("xor eax, eax");
                emit(switch (name) {
                    case "inb" -> "in al, dx";
                    case "inw" -> "in ax, dx";
                    default -> "in eax, dx";
                });
                return Ty.INT;
            }
            case "hlt", "cli", "sti", "pause" -> {
                need(c, args, 0);
                emit(name);
                return Ty.INT;
            }
            case "framebuffer" -> { // the first Limine framebuffer, or 0
                need(c, args, 0);
                if (!target.equals("limine")) {
                    emit("xor eax, eax");
                    return Ty.ptrTo("Framebuffer");
                }
                String none = label("nofb");
                emit("mov rax, limine_fb_request");
                emit("mov rax, qword ptr [rax + 40]"); // response
                emit("test rax, rax");
                emit("jz " + none);
                emit("mov rcx, qword ptr [rax + 8]");  // framebuffer_count
                emit("test rcx, rcx");
                emit("jz " + none);
                emit("mov rax, qword ptr [rax + 16]"); // framebuffers
                emit("mov rax, qword ptr [rax]");      // the first
                emit("jmp " + none + "x");
                place(none);
                emit("xor eax, eax");
                place(none + "x");
                return Ty.ptrTo("Framebuffer");
            }
            case "ord" -> { // ord("A"): the character's code
                need(c, args, 1);
                if (!(args.get(0) instanceof Lit l) || !(l.value() instanceof String s) || s.codePointCount(0, s.length()) != 1) {
                    throw err(c, "ord takes one character: ord(\"A\").");
                }
                emit("mov rax, " + s.codePointAt(0));
                return Ty.INT;
            }
            case "target_is_linux" -> {
                emit(target.equals("linux") ? "mov eax, 1" : "xor eax, eax");
                return Ty.INT;
            }
            case "sys_write" -> { // linux: write(1, ptr, len)
                need(c, args, 2);
                if (!target.equals("linux")) {
                    emit("xor eax, eax"); // nothing to write to with no operating system
                    return Ty.INT;
                }
                expr(args.get(1));
                emit("push rax");
                expr(args.get(0));
                emit("mov rsi, rax");
                emit("pop rdx");
                emit("mov edi, 1");
                emit("mov eax, 1");
                emit("syscall");
                return Ty.INT;
            }
            case "font_glyphs" -> { // the built-in 8x16 font, one byte per row, 16 bytes a character, from 32 to 126
                need(c, args, 0);
                if (!data.containsKey("font8x16")) {
                    data.put("font8x16", Font.glyphs());
                    align.put("font8x16", 16);
                }
                emit("mov rax, font8x16");
                return Ty.ptrTo("u8");
            }
            default -> {
            }
        }
        Fn f = fns.get(name);
        if (f == null) throw err(c, "There's no function called " + name + " in this program (built-in modules like fs and print "
                + "need an operating system; the bare-metal prelude has putc, puts, put_int, put_hex, memset and memcpy).");
        if (args.size() != f.params().size()) throw err(c, name + " takes " + f.params().size() + " arguments, not " + args.size() + ".");
        for (Node a : args) {
            expr(a);
            emit("push rax");
        }
        String[] regs = {"rdi", "rsi", "rdx", "rcx", "r8", "r9"};
        for (int i = args.size() - 1; i >= 0; i--) emit("pop " + regs[i]);
        emit("call f_" + name);
        return f.ret();
    }

    /** Assembles an asm! string on its own, so a mistake in it is reported at the asm! that has it. */
    void checkAsm(Call c, String text) {
        StringBuilder known = new StringBuilder(text).append('\n');
        for (String f : fns.keySet()) known.append("f_").append(f).append(":\n");
        known.append(retLabel).append(":\n");
        Map<String, Long> addresses = new HashMap<>();
        for (String d : data.keySet()) addresses.put(d, 0L);
        for (Global g : globals.values()) if (g.label() != null) addresses.put(g.label(), 0L);
        try {
            xyz.etworks.rbiscript.runtime.BareAsm.assemble(known.toString(), 0, addresses);
        } catch (RuntimeException e) {
            String m = e.getMessage() == null ? e.toString() : e.getMessage();
            throw err(c, "asm! " + m.replaceFirst("^asm! ", ""));
        }
    }

    static String what(Node n) {
        return switch (n.getClass().getSimpleName()) {
            case "ListLit", "Comprehension" -> "lists";
            case "TableLit", "TableComprehension" -> "tables";
            case "TupleLit" -> "tuples";
            case "Lambda" -> "lambdas (functions made inside functions)";
            case "Match" -> "match";
            case "Try", "Throw" -> "try/throw";
            case "Spawn", "Await", "After", "CoroutineLit", "ChanNew", "Send" -> "tasks and channels";
            case "Backtick", "ShellLine", "Pipe", "Expect" -> "shell commands";
            case "StructLit" -> "structs";
            case "Slice" -> "slices";
            case "OrElse", "Propagate" -> "?? and ?";
            case "Is" -> "is";
            case "PathLit" -> "paths";
            case "Query" -> "queries";
            default -> n.getClass().getSimpleName();
        };
    }

    void need(Call c, List<Node> args, int n) {
        if (args.size() != n) throw err(c, ((Ident) c.callee()).name() + " takes " + n + " argument" + (n == 1 ? "" : "s") + ".");
    }
}
