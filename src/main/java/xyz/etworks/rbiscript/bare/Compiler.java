package xyz.etworks.rbiscript.bare;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Node.*;
import xyz.etworks.rbiscript.lang.Parser;
import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.TypeRef;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compiles the systems subset of RBIScript to x86-64 assembly, for code that runs with no operating system (a kernel)
 * or as a tiny static Linux program.
 *
 * <p>The subset: functions (with defaults and named arguments), whole numbers, pointers, {@code layout}s and
 * {@code struct}s (with {@code impl} methods), {@code enum}s without data, {@code match} on numbers, strings and enum
 * values, constant tables ({@code const MAP: list<u8> = [...]}), globals, {@code reserve(n)} buffers, strings as
 * pointers to NUL-terminated bytes, {@code print} and {@code "{x}"} strings (written straight out, no heap), imports of
 * other files, inline {@code asm!}, and {@code @interrupt} handlers. No garbage-collected values: there's nothing
 * underneath to run them.
 *
 * <p>Structs are reached by reference: a struct variable, parameter or field holds the address of the struct, so a
 * method changing {@code self.x} changes the caller's struct.
 *
 * <p>Code generation is deliberately simple and easy to follow: every expression leaves its value in {@code rax},
 * operands wait on the stack, locals live at {@code [rbp - 8n]}, and functions use the System V convention. Nothing is
 * kept below {@code rsp}, because in a kernel an interrupt can arrive at any moment and write there.
 */
public final class Compiler {

    /** A type the compiler tracks: a whole number, or a pointer to a scalar or a layout. */
    record Ty(boolean ptr, String elem) {
        static final Ty INT = new Ty(false, "i64");
        static final Ty BOOL = new Ty(false, "bool");

        static Ty ptrTo(String e) {
            return new Ty(true, e);
        }
    }

    /** A layout's fields: offset, type (a scalar or another layout), count (arrays) and bit fields. */
    record Field(String name, String type, int count, long offset, long size, List<BitField> bits) {
    }

    record LayoutInfo(String name, Map<String, Field> fields, long size) {
    }

    record Global(String label, Ty ty, Long constant, boolean isAddress) {
    }

    /** A function to compile; {@code self} is the layout a method belongs to. */
    record Fn(String name, List<Param> params, Ty ret, Node body, Pos pos, String file, String self, boolean naked) {
    }

    public static final class BuildError extends RuntimeException {
        public final Pos pos;
        public final String file;

        BuildError(Pos pos, String file, String msg) {
            super(msg);
            this.pos = pos;
            this.file = file;
        }
    }

    /** Built into the compiler: a program can't define functions with these names. */
    static final Set<String> BUILTINS = Set.of("asm!", "outb", "outw", "outl", "inb", "inw", "inl", "hlt", "cli", "sti", "pause",
            "framebuffer", "target_is_linux", "sys_write", "font_glyphs", "ord", "print", "addr", "lidt", "lgdt", "isr_stubs",
            "read_cr2", "read_cr3", "write_cr3", "invlpg", "rdmsr", "wrmsr", "cpuid", "memmap_count", "memmap_entry",
            "hhdm_offset", "reserve", "len", "int3", "module_count", "module_entry");

    static final int[] ERROR_CODE_VECTORS = {8, 10, 11, 12, 13, 14, 17, 21, 29, 30};

    final String target; // "limine" or "linux"
    final StringBuilder asm = new StringBuilder();
    final Map<String, LayoutInfo> layouts = new LinkedHashMap<>();
    final Map<String, Global> globals = new LinkedHashMap<>();
    final Map<String, Fn> fns = new LinkedHashMap<>();
    final Map<String, Long> enumValues = new HashMap<>();
    final Set<String> enums = new HashSet<>();
    final Set<String> structs = new HashSet<>();
    final Set<String> preludeGlobals = new HashSet<>();
    final Map<String, Long> tableLength = new HashMap<>();
    /** Data the program carries: label → bytes (strings, globals, buffers). */
    final Map<String, byte[]> data = new LinkedHashMap<>();
    final Map<String, Integer> align = new HashMap<>();
    final Set<String> zeroed = new HashSet<>(); // reserve(n) buffers: no bytes in the file
    final Map<String, String> strings = new HashMap<>();
    final Set<Path> included = new HashSet<>();
    String entry;
    String interruptHandler;
    int labelCount;
    String file = "<program>";

    // per function
    Deque<Map<String, Object[]>> scopes = new ArrayDeque<>(); // name → {slot offset, Ty}
    int slots;
    String retLabel;
    Fn current;
    Deque<String[]> loops = new ArrayDeque<>(); // {continue label, break label}

    public Compiler(String target) {
        this.target = target;
        // what Limine hands over, laid out as its protocol says
        builtinLayout("Framebuffer", "address u64", "width u64", "height u64", "pitch u64", "bpp u16", "memory_model u8",
                "red_mask_size u8", "red_mask_shift u8", "green_mask_size u8", "green_mask_shift u8", "blue_mask_size u8",
                "blue_mask_shift u8");
        builtinLayout("MemmapEntry", "base u64", "length u64", "kind u64");
        // a file Limine loaded for the kernel (a module): where it is, how big, and the path it came from
        builtinLayout("BootFile", "revision u64", "address u64", "size u64", "path u64", "cmdline u64");
        // what an @interrupt function receives: the registers its stub saved, then what the CPU pushed
        builtinLayout("InterruptFrame", "r15 u64", "r14 u64", "r13 u64", "r12 u64", "r11 u64", "r10 u64", "r9 u64", "r8 u64",
                "rbp u64", "rdi u64", "rsi u64", "rdx u64", "rcx u64", "rbx u64", "rax u64", "vector u64", "error_code u64",
                "rip u64", "cs u64", "rflags u64", "rsp u64", "ss u64");
    }

    private void builtinLayout(String name, String... fields) {
        List<LayoutField> fs = new ArrayList<>();
        for (String f : fields) {
            String[] p = f.split(" ");
            fs.add(new LayoutField(p[0], p[1], 1, List.of()));
        }
        addLayout(new Layout(new Pos(0, 0), name, false, fs));
    }

    BuildError err(Node n, String msg) {
        return new BuildError(n == null ? new Pos(0, 0) : n.pos(), current != null ? current.file() : file, msg);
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

    static boolean isScalar(String n) {
        return List.of("u8", "u16", "u32", "u64", "i8", "i16", "i32", "i64", "usize", "isize", "char").contains(n);
    }

    static boolean isWhole(String n) {
        return isScalar(n) || n.equalsIgnoreCase("int") || n.equalsIgnoreCase("bool") || n.equals("Int") || n.equals("Bool");
    }

    /** What a field or pointer target is stored as: a scalar name, or a layout's name. */
    String storage(String type, Node at) {
        String t = type.replace("mut ", "").replace("const ", "").strip();
        if (t.startsWith("*") || t.equalsIgnoreCase("string") || t.equals("str")) return "u64";
        if (t.equalsIgnoreCase("bool")) return "u8";
        if (t.equalsIgnoreCase("int")) return "i64";
        if (enums.contains(t)) return "u64";
        if (isScalar(t) || layouts.containsKey(t)) return t;
        if (t.startsWith("list") || t.startsWith("[")) {
            throw err(at, "A list field needs a heap. Use an array field (name: u8[16]) or a pointer to a reserve(n) table.");
        }
        throw err(at, "rbis build doesn't know the type " + t + ". Declare its struct or layout before it's used.");
    }

    Ty typeOf(TypeRef t, Node at) {
        if (t == null) return Ty.INT;
        if (t instanceof TypeRef.Nullable n) return typeOf(n.inner(), at);
        if (t instanceof TypeRef.Pointer p) return Ty.ptrTo(storage(p.inner().toString(), at));
        String n = t.toString();
        if (layouts.containsKey(n)) return Ty.ptrTo(n); // structs are passed by reference
        if (n.equalsIgnoreCase("string") || n.equals("str")) return Ty.ptrTo("u8");
        if (n.equalsIgnoreCase("bool")) return Ty.BOOL;
        if (isWhole(n) || enums.contains(n) || n.equals("void") || n.equals("Void")) return Ty.INT;
        if (n.startsWith("list")) throw err(at, "Lists need a heap, which a kernel doesn't have yet. Use a constant table or reserve(n).");
        throw err(at, "rbis build works with whole numbers, pointers, structs and layouts, not " + n + ".");
    }

    void addLayout(Layout l) {
        Map<String, Field> fields = new LinkedHashMap<>();
        long off = 0, maxAlign = 1;
        for (LayoutField f : l.fields()) {
            String type = storage(f.type(), l);
            boolean nested = layouts.containsKey(type);
            long elem = nested ? layouts.get(type).size() : scalarSize(type);
            long al = l.packed() ? 1 : nested ? 8 : elem;
            if (off % al != 0) off += al - off % al;
            long width = 0;
            for (BitField b : f.bits()) width += b.width();
            if (width > elem * 8) throw err(l, "The bit fields of " + f.name() + " need " + width + " bits, but " + type + " has " + elem * 8 + ".");
            fields.put(f.name(), new Field(f.name(), type, f.count(), off, elem, f.bits()));
            off += elem * f.count();
            maxAlign = Math.max(maxAlign, al);
        }
        if (off % maxAlign != 0) off += maxAlign - off % maxAlign;
        layouts.put(l.name(), new LayoutInfo(l.name(), fields, off));
    }

    // ============================================================================================== program

    /** A declaration and the file it came from. */
    record Decl(Node node, String file, Path dir) {
    }

    /** Compiles a whole program (with the bare-metal prelude) into assembly. */
    public String compile(Block program, Block prelude) {
        return compile(program, prelude, "<program>", null);
    }

    public String compile(Block program, Block prelude, String name, Path dir) {
        List<Decl> all = new ArrayList<>();
        collect(prelude, "<prelude>", null, all);
        collect(program, name, dir, all);
        // types first (enums, then structs and layouts, in whatever order they reference each other), then the rest
        for (Decl d : all) {
            file = d.file();
            if (d.node() instanceof EnumDecl e) enumDecl(e);
        }
        List<Decl> types = new ArrayList<>();
        for (Decl d : all) if (d.node() instanceof Layout || d.node() instanceof ClassDecl) types.add(d);
        while (!types.isEmpty()) {
            List<Decl> later = new ArrayList<>();
            BuildError last = null;
            for (Decl d : types) {
                file = d.file();
                try {
                    typeDecl(d.node());
                } catch (BuildError e) {
                    if (!e.getMessage().startsWith("rbis build doesn't know the type")) throw e;
                    later.add(d);
                    last = e;
                }
            }
            if (later.size() == types.size()) throw last;
            types = later;
        }
        for (Decl d : all) {
            file = d.file();
            if (!(d.node() instanceof EnumDecl || d.node() instanceof Layout || d.node() instanceof ClassDecl && ((ClassDecl) d.node()).methods().isEmpty())) {
                declare(d.node(), d.file());
            }
        }
        inferReturns();
        file = name;
        if (entry == null) {
            if (fns.containsKey("kmain")) entry = "kmain";
            else if (fns.containsKey("main")) entry = "main";
            else throw new BuildError(new Pos(0, 0), name, "There's nothing to start: mark the first function with @entry, or call it kmain.");
        }
        startCode();
        for (String f : reachable()) function(fns.get(f));
        if (interruptHandler != null) interruptStubs();
        return asm.toString();
    }

    /** Flattens a file and the files it imports into one list of declarations. */
    void collect(Block b, String name, Path dir, List<Decl> out) {
        for (Node n : b.stmts()) {
            if (n instanceof Import i && i.file()) {
                Path p = (dir == null ? Path.of(i.path()) : dir.resolve(i.path())).toAbsolutePath().normalize();
                if (!Files.isRegularFile(p) && !p.toString().endsWith(".rbis")) p = Path.of(p + ".rbis");
                if (!included.add(p)) continue; // each file once
                String text;
                try {
                    text = Files.readString(p, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    file = name;
                    throw err(i, "can't read " + i.path() + " (looked for " + p + ").");
                }
                Block sub = Parser.parse(new Source(p.getFileName().toString(), p, text));
                collect(sub, dir == null ? p.toString() : dir.relativize(p).toString(), p.getParent(), out);
            } else {
                out.add(new Decl(n, name, dir));
            }
        }
    }

    /** A function with no return type gets one from what it returns: a string, a bool, a struct or a number. */
    void inferReturns() {
        Set<String> declared = new HashSet<>();
        for (Fn f : fns.values()) if (f.ret() != null) declared.add(f.name());
        for (int round = 0; round < 3; round++) { // functions returning other functions' results settle in a few rounds
            for (var e : fns.entrySet()) {
                Fn f = e.getValue();
                if (declared.contains(f.name())) continue; // a type you wrote stays
                List<Node> values = new ArrayList<>();
                if (!(f.body() instanceof Block)) values.add(f.body());
                returns(f.body(), values);
                Ty found = null;
                for (Node v : values) {
                    found = guess(v, f);
                    if (found != null) break;
                }
                if (round == 0 || found != null && !found.equals(Ty.INT)) {
                    e.setValue(new Fn(f.name(), f.params(), found == null ? Ty.INT : found, f.body(), f.pos(), f.file(), f.self(), f.naked()));
                }
            }
        }
    }

    void returns(Object n, List<Node> out) {
        if (n instanceof Return r && r.value() != null) out.add(r.value());
        if (n instanceof CondStmt c && c.stmt() instanceof Return r && r.value() != null) out.add(r.value());
        if (n instanceof Record r) {
            for (var c : r.getClass().getRecordComponents()) {
                try {
                    Object v = c.getAccessor().invoke(r);
                    if (!(r instanceof CondStmt)) returns(v, out);
                    else if (!(v instanceof Return)) returns(v, out);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
        } else if (n instanceof List<?> list) {
            for (Object o : list) returns(o, out);
        }
    }

    /** The type an expression will have, when that's clear without compiling it; null when it isn't. */
    Ty guess(Node v, Fn in) {
        switch (v) {
            case Lit l when l.value() instanceof String -> {
                return Ty.ptrTo("u8");
            }
            case Interp i -> {
                return Ty.ptrTo("u8");
            }
            case Lit l when l.value() instanceof Boolean -> {
                return Ty.BOOL;
            }
            case Binary b when List.of("==", "!=", "<", "<=", ">", ">=").contains(b.op()) -> {
                return Ty.BOOL;
            }
            case Unary u when u.op().equals("!") || u.op().equals("not") -> {
                return Ty.BOOL;
            }
            case Binary b when b.op().equals("+") || b.op().equals("-") -> { // pointer + n is still a pointer
                Ty l = guess(b.l(), in);
                return l != null && l.ptr() && !(b.op().equals("-") && guess(b.r(), in) != null && guess(b.r(), in).ptr()) ? l : null;
            }
            case Match m -> {
                for (MatchArm a : m.arms()) {
                    Ty t = guess(a.body(), in);
                    if (t != null) return t;
                }
                return null;
            }
            case Ternary t -> {
                Ty a = guess(t.yes(), in);
                return a != null ? a : guess(t.no(), in);
            }
            case Index ix when ix.obj() instanceof Ident id && globals.containsKey(id.name()) && stringTables.containsKey(globals.get(id.name()).label()) -> {
                return Ty.ptrTo("u8");
            }
            case Ident id when globals.containsKey(id.name()) && globals.get(id.name()).isAddress() -> {
                return globals.get(id.name()).ty();
            }
            case Ident id -> {
                for (Param p : in.params()) if (p.name().equals(id.name()) && p.type() != null) return typeOf(p.type(), v);
                return null;
            }
            case SelfRef s when in.self() != null -> {
                return Ty.ptrTo(in.self());
            }
            case StructLit s -> {
                throw err(v, "A function can't hand back a struct made inside it (its room goes when it returns). "
                        + "Take a pointer to fill in instead: fn make(out: *mut " + s.name() + ").");
            }
            case Call c when c.callee() instanceof Ident id && fns.containsKey(id.name()) -> {
                return fns.get(id.name()).ret();
            }
            case Cast c when c.type() instanceof TypeRef.Pointer -> {
                return typeOf(c.type(), v);
            }
            default -> {
                return null;
            }
        }
    }

    void enumDecl(EnumDecl e) {
        enums.add(e.name());
        long v = 0;
        for (EnumVariant variant : e.variants()) {
            if (!variant.types().isEmpty()) throw err(e, "In rbis build an enum's variants are plain names (" + variant.name() + " carries data).");
            enumValues.put(e.name() + "." + variant.name(), v++);
        }
        if (!e.methods().isEmpty()) throw err(e, "Put an enum's functions outside it in rbis build.");
    }

    void typeDecl(Node n) {
        switch (n) {
            case Layout l -> addLayout(l);
            case ClassDecl c -> {
                if (!c.kind().equals("struct")) {
                    throw err(c, "rbis build has structs and layouts, not " + c.kind() + "es: a " + c.kind() + " needs a heap.");
                }
                if (layouts.containsKey(c.name()) && !layouts.get(c.name()).fields().isEmpty() && c.fields().isEmpty()) return;
                List<LayoutField> fs = new ArrayList<>();
                for (VarDecl v : c.fields()) {
                    if (v.type() == null) throw err(v, "A struct field needs a type in rbis build: " + v.name() + ": u64.");
                    fs.add(new LayoutField(v.name(), v.type().toString(), 1, List.of()));
                }
                addLayout(new Layout(c.pos(), c.name(), false, fs));
                structs.add(c.name());
            }
            default -> {
            }
        }
    }

    void declare(Node n, String from) {
        switch (n) {
            case FnDecl f -> function(f, null, from);
            case ClassDecl c -> {
                for (FnDecl m : c.methods()) function(m, c.name(), from);
            }
            case ImplDecl i -> {
                if (!layouts.containsKey(i.name())) throw err(i, "There's no struct or layout called " + i.name() + " to add methods to.");
                for (FnDecl m : i.methods()) function(m, i.name(), from);
            }
            case VarDecl v -> global(v);
            case ExprStmt e when e.e() instanceof Lit lit && lit.value() instanceof String -> {
                // a string on its own: a doc comment, nothing to do
            }
            case Import i -> {
                // modules don't exist with no operating system; imports are allowed so the same file can also be checked
            }
            case TypeAlias t -> {
            }
            default -> throw err(n, "At the top of a bare-metal program there can only be functions, structs, layouts, enums, "
                    + "impl blocks, imports and let/var/const. Code goes inside the @entry function.");
        }
    }

    void function(FnDecl f, String self, String from) {
        if (f.name() == null) throw err(f, "A function at the top needs a name.");
        String name = self == null ? f.name() : self + "." + f.name();
        if (self == null && BUILTINS.contains(name)) throw err(f, name + " is built in to rbis build, so a program can't define its own.");
        if (fns.containsKey(name)) throw err(f, "There are two functions called " + name + ".");
        for (Param p : f.params()) if (p.rest()) throw err(f, "rbis build functions don't take ...rest parameters.");
        int count = f.params().size() + (self != null ? 1 : 0);
        if (count > 6) throw err(f, name + " takes " + count + " parameters; rbis build passes up to 6, in registers.");
        boolean naked = false;
        for (Decorator d : f.decorators()) {
            switch (d.name()) {
                case "entry" -> {
                    if (entry != null) throw err(f, "Only one function can be the @entry; " + entry + " already is.");
                    entry = name;
                }
                case "interrupt" -> {
                    if (interruptHandler != null) throw err(f, "Only one function can be the @interrupt handler; " + interruptHandler + " already is. It gets every vector: look at frame.vector.");
                    if (f.params().size() != 1) throw err(f, "An @interrupt function takes one parameter: (frame: *InterruptFrame).");
                    interruptHandler = name;
                }
                case "naked" -> naked = true;
                default -> throw err(f, "@" + d.name() + " isn't used by rbis build (it knows @entry, @interrupt and @naked).");
            }
        }
        fns.put(name, new Fn(name, f.params(), f.ret() == null ? null : typeOf(f.ret(), f), f.body(), f.pos(), from, self, naked));
    }

    void global(VarDecl v) {
        if (v.names() != null && v.names().size() > 1) throw err(v, "Declare one global at a time.");
        Node init = v.init();
        String label = "g_" + v.name();
        if (globals.containsKey(v.name())) {
            throw err(v, preludeGlobals.contains(v.name()) ? v.name() + " is already defined by the bare-metal prelude; pick another name."
                    : "There are two globals called " + v.name() + ".");
        }
        if (file.equals("<prelude>")) preludeGlobals.add(v.name());
        // let buffer = reserve(4096)   or   let tasks = reserve(Task.size * 64) as *mut Task
        TypeRef castTo = null;
        if (init instanceof Cast c && c.e() instanceof Call cc && cc.callee() instanceof Ident ci && ci.name().equals("reserve")) {
            castTo = c.type();
            init = cc;
        }
        if (init instanceof Call c && c.callee() instanceof Ident id && id.name().equals("reserve")) {
            if (c.args().size() != 1) throw err(v, "reserve takes one argument: the number of bytes.");
            long n = constant(c.args().get(0).value());
            if (n <= 0 || n > (1L << 30)) throw err(v, "reserve(n) takes 1 byte to 1 GB.");
            data.put(label, new byte[(int) n]);
            zeroed.add(label);
            align.put(label, 16);
            globals.put(v.name(), new Global(label, castTo != null ? typeOf(castTo, v) : Ty.ptrTo("u8"), null, true));
            return;
        }
        if (init instanceof Lit lit && lit.value() instanceof String s && !v.kind().equals("var")) {
            globals.put(v.name(), new Global(string(s), Ty.ptrTo("u8"), null, true));
            return;
        }
        if (init instanceof ListLit list) { // a table of numbers (or strings): const MAP: list<u8> = [...]
            String elem = "i64";
            if (v.type() instanceof TypeRef.Named t && t.name().equals("list") && t.args().size() == 1) elem = storage(t.args().get(0).toString(), v);
            boolean text = !list.items().isEmpty() && list.items().get(0) instanceof Lit l0 && l0.value() instanceof String s0 && s0.codePointCount(0, s0.length()) != 1;
            if (text) elem = "u64";
            long size = scalarSize(elem);
            byte[] b = new byte[(int) (size * list.items().size())];
            List<String[]> pointers = new ArrayList<>();
            for (int i = 0; i < list.items().size(); i++) {
                Node item = list.items().get(i);
                if (text) {
                    if (!(item instanceof Lit l && l.value() instanceof String s)) throw err(item, "A table of strings holds only strings.");
                    pointers.add(new String[]{String.valueOf(i * 8), string(s)});
                    continue;
                }
                long x = constant(item);
                for (int k = 0; k < size; k++) b[(int) (i * size + k)] = (byte) (x >> (8 * k));
            }
            data.put(label, b);
            align.put(label, 8);
            if (!pointers.isEmpty()) stringTables.put(label, pointers);
            tableLength.put(v.name(), (long) list.items().size());
            globals.put(v.name(), new Global(label, Ty.ptrTo(elem), null, true));
            return;
        }
        if (init instanceof StructLit s || init == null && v.type() != null && layouts.containsKey(v.type().toString())) {
            String type = init instanceof StructLit s2 ? s2.name() : v.type().toString();
            LayoutInfo l = layouts.get(type);
            if (l == null) throw err(v, "There's no struct called " + type + ".");
            byte[] b = new byte[(int) l.size()];
            if (init instanceof StructLit s3) fill(b, 0, l, s3);
            data.put(label, b);
            align.put(label, 8);
            globals.put(v.name(), new Global(label, Ty.ptrTo(type), null, true));
            return;
        }
        Ty ty = v.type() == null ? Ty.INT : typeOf(v.type(), v);
        if (ty.ptr() && layouts.containsKey(ty.elem()) && !(v.type() instanceof TypeRef.Pointer)) ty = Ty.INT;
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

    /** Tables of strings: where their pointers go, filled in when the data is placed. */
    final Map<String, List<String[]>> stringTables = new HashMap<>();

    /** Writes a struct literal's constant fields into {@code b} at {@code at}. */
    void fill(byte[] b, int at, LayoutInfo l, StructLit s) {
        for (Arg a : s.fields()) {
            Field f = l.fields().get(a.name());
            if (f == null) throw err(s, "struct " + l.name() + " has no field " + a.name() + ".");
            if (layouts.containsKey(f.type())) {
                if (!(a.value() instanceof StructLit inner)) throw err(s, "Field " + a.name() + " is a " + f.type() + ": give it as " + f.type() + " { ... }.");
                fill(b, at + (int) f.offset(), layouts.get(f.type()), inner);
                continue;
            }
            long x = constant(a.value());
            for (int k = 0; k < f.size(); k++) b[at + (int) f.offset() + k] = (byte) (x >> (8 * k));
        }
    }

    /** A value worked out now: numbers, ord("A"), enum values, constants, and arithmetic on them. */
    long constant(Node n) {
        switch (n) {
            case Lit l when l.value() instanceof Long v -> {
                return v;
            }
            case Lit l when l.value() instanceof Boolean b -> {
                return b ? 1 : 0;
            }
            case Lit l when l.value() == null -> {
                return 0;
            }
            case Lit l when l.value() instanceof String s && s.codePointCount(0, s.length()) == 1 -> {
                return s.codePointAt(0);
            }
            case Call c when c.callee() instanceof Ident id && id.name().equals("ord") && c.args().size() == 1 -> {
                return constant(c.args().get(0).value());
            }
            case Ident id when globals.containsKey(id.name()) && globals.get(id.name()).constant() != null -> {
                return globals.get(id.name()).constant();
            }
            case Member m when m.obj() instanceof Ident id && enumValues.containsKey(id.name() + "." + m.name()) -> {
                return enumValues.get(id.name() + "." + m.name());
            }
            case Member m when m.obj() instanceof Ident id && layouts.containsKey(id.name()) && m.name().equals("size") -> {
                return layouts.get(id.name()).size();
            }
            case Unary u when u.op().equals("-") -> {
                return -constant(u.e());
            }
            case Unary u when u.op().equals("~") -> {
                return ~constant(u.e());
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
                    case "%" -> Math.floorMod(x, y);
                    case "<<" -> x << y;
                    case ">>" -> x >> y;
                    case "&" -> x & y;
                    case "|" -> x | y;
                    case "^" -> x ^ y;
                    default -> throw err(n, "'" + b.op() + "' can't be worked out ahead of time.");
                };
            }
            default -> throw err(n, "A global's value must be known ahead of time (a number, a string, a table, a struct or reserve(n)).");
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

    // ============================================================================================== what's used

    static final Pattern ASM_CALL = Pattern.compile("\\bf_([A-Za-z0-9_.]+)");

    /** The functions reachable from the entry point (and the interrupt handler): only those are compiled. */
    List<String> reachable() {
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> todo = new ArrayDeque<>();
        todo.add(entry);
        if (!target.equals("linux")) todo.add("serial_init");
        if (interruptHandler != null) todo.add(interruptHandler);
        todo.addAll(List.of("putc", "puts", "put_int", "put_bool", "str_eq", "str_len", "fmt_str", "fmt_int", "fmt_bool")); // the compiler calls these itself (print, match)
        while (!todo.isEmpty()) {
            String f = todo.poll();
            if (!fns.containsKey(f) || !seen.add(f)) continue;
            walk(fns.get(f).body(), name -> {
                if (fns.containsKey(name)) todo.add(name);
                for (String k : fns.keySet()) if (k.endsWith("." + name)) todo.add(k); // a method of some struct
            });
            for (Param p : fns.get(f).params()) if (p.def() != null) walk(p.def(), todo::add);
        }
        return new ArrayList<>(seen);
    }

    /** Every name a piece of code might call. */
    void walk(Object n, java.util.function.Consumer<String> uses) {
        if (n == null) return;
        if (n instanceof Ident id) uses.accept(id.name());
        if (n instanceof Member m) uses.accept(m.name());
        if (n instanceof Lit l && l.value() instanceof String s) {
            Matcher m = ASM_CALL.matcher(s);
            while (m.find()) uses.accept(m.group(1));
        }
        if (n instanceof Record r) {
            for (var c : r.getClass().getRecordComponents()) {
                try {
                    walk(c.getAccessor().invoke(r), uses);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
        } else if (n instanceof List<?> list) {
            for (Object o : list) walk(o, uses);
        }
    }

    // ============================================================================================== functions

    static final String[] ARG_REGS = {"rdi", "rsi", "rdx", "rcx", "r8", "r9"};

    void function(Fn f) {
        current = f;
        scopes.clear();
        scopes.push(new HashMap<>());
        slots = 0;
        loops.clear();
        retLabel = ".Lret_" + f.name();
        if (f.naked()) { // just the asm!: no frame, no return added
            place("f_" + f.name());
            if (!(f.body() instanceof Block b) || !b.stmts().stream().allMatch(s -> s instanceof ExprStmt e && e.e() instanceof Call c
                    && c.callee() instanceof Ident id && id.name().equals("asm!") || s instanceof Unsafe)) {
                throw err(f.body(), "A @naked function holds only asm!(...): it has no stack frame for anything else.");
            }
            statements(b);
            current = null;
            return;
        }
        StringBuilder outer = new StringBuilder(asm);
        asm.setLength(0);
        int reg = 0;
        if (f.self() != null) {
            int slot = newSlot("self", Ty.ptrTo(f.self()));
            emit("mov qword ptr [rbp - " + slot + "], " + ARG_REGS[reg++]);
        }
        for (Param p : f.params()) {
            int slot = newSlot(p.name(), typeOf(p.type(), f.body()));
            emit("mov qword ptr [rbp - " + slot + "], " + ARG_REGS[reg++]);
        }
        if (f.body() instanceof Block b) statements(b);
        else expr(f.body());
        String body = asm.toString();
        asm.setLength(0);
        asm.append(outer);
        place("f_" + f.name());
        emit("push rbp");
        emit("mov rbp, rsp");
        long frame = (slots * 8L + 15) / 16 * 16;
        if (frame > 0) emit("sub rsp, " + frame);
        asm.append(body);
        if (f.body() instanceof Block) emit("xor eax, eax"); // falling off the end returns 0
        place(retLabel);
        emit("leave");
        emit("ret");
        current = null;
    }

    int newSlot(String name, Ty ty) {
        slots++;
        int off = slots * 8;
        scopes.peek().put(name, new Object[]{off, ty});
        return off;
    }

    /** Room for a struct on the stack: its lowest address is [rbp - result]. */
    int newBlock(long bytes) {
        slots += (int) ((bytes + 7) / 8);
        return slots * 8;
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
                } else if (v.type() != null && layouts.containsKey(v.type().toString())) { // var f: Framebuffer: room for one
                    int at = newBlock(layouts.get(v.type().toString()).size());
                    zero(at, layouts.get(v.type().toString()).size());
                    emit("lea rax, [rbp - " + at + "]");
                    ty = Ty.ptrTo(v.type().toString());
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
                if (current.naked()) throw err(r, "A @naked function returns with asm!(\"ret\") or iretq.");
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
                    + "the bare-metal subset has let/var, if, while, loop, for, match, return, break, continue and expressions.");
        }
    }

    void zero(int at, long bytes) {
        for (long k = 0; k < bytes; k += 8) emit("mov qword ptr [rbp - " + (at - k) + "], 0");
    }

    void forLoop(For f) {
        if (f.vars().size() != 1 || !(f.iter() instanceof RangeE r)) {
            if (f.vars().size() == 1 && f.iter() instanceof Ident id && tableLength.containsKey(id.name())) { // for x in TABLE
                forTable(f, id);
                return;
            }
            throw err(f, "In rbis build, for loops count over a range (for i in 0..<10) or a constant table (for x in MAP).");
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

    /** for x in TABLE: x takes each item in turn. */
    void forTable(For f, Ident table) {
        scopes.push(new HashMap<>());
        String indexName = "$i" + labelCount;
        int index = newSlot(indexName, Ty.INT);
        emit("mov qword ptr [rbp - " + index + "], 0");
        int item = newSlot(f.vars().get(0), Ty.INT);
        String top = label("tfor"), next = label("tnext"), done = label("tend");
        place(top);
        emit("mov rax, qword ptr [rbp - " + index + "]");
        emit("cmp rax, " + tableLength.get(table.name()));
        emit("jge " + done);
        Ty t = expr(new Index(f.pos(), table, new Ident(f.pos(), indexName), false));
        scopes.peek().get(f.vars().get(0))[1] = t; // a table of strings gives strings
        emit("mov qword ptr [rbp - " + item + "], rax");
        loops.push(new String[]{next, done});
        statements(f.body());
        loops.pop();
        place(next);
        emit("mov rax, qword ptr [rbp - " + index + "]");
        emit("inc rax");
        emit("mov qword ptr [rbp - " + index + "], rax");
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
                    return Ty.BOOL;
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
            case Interp i -> { // "n = {n}" as a value: built in a 256-byte buffer of its own, reused each time this line runs
                String buf = "fmt_" + labelCount++;
                data.put(buf, new byte[256]);
                zeroed.add(buf);
                align.put(buf, 16);
                emit("mov rax, " + buf);
                emit("mov byte ptr [rax], 0");
                for (Object part : i.parts()) {
                    if (part instanceof String text) {
                        if (text.isEmpty()) continue;
                        emit("mov rdi, " + buf);
                        emit("mov rsi, " + string(text));
                        emit("call f_fmt_str");
                    } else if (part instanceof Node p) {
                        Ty t = expr(p);
                        emit("mov rsi, rax");
                        emit("mov rdi, " + buf);
                        emit(t.ptr() && t.elem().equals("u8") ? "call f_fmt_str" : t.equals(Ty.BOOL) ? "call f_fmt_bool" : "call f_fmt_int");
                    }
                }
                emit("mov rax, " + buf);
                return Ty.ptrTo("u8");
            }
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
                        emit("mov rax, " + g.label()); // a string, a buffer, a table or a struct: its address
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
            case SelfRef s -> {
                Object[] loc = local("self");
                if (loc == null) throw err(n, "self is only inside a struct's methods.");
                emit("mov rax, qword ptr [rbp - " + loc[0] + "]");
                return (Ty) loc[1];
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
                if (u.op().equals("!") || u.op().equals("not")) return Ty.BOOL;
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
                return Ty.BOOL;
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
                expr(c.e());
                if (c.type() instanceof TypeRef.Pointer) return typeOf(c.type(), c);
                String to = c.type().toString();
                switch (to) {
                    case "u8", "bool" -> emit("movzx eax, al");
                    case "u16" -> emit("movzx eax, ax");
                    case "u32" -> emit("mov eax, eax");
                    case "i8" -> emit("movsx rax, al");
                    case "i16" -> emit("movsx rax, ax");
                    case "i32" -> emit("movsxd rax, eax");
                    default -> {
                        if (!isWhole(to)) throw err(c, "rbis build can cast to whole-number types and pointers, not " + to + ".");
                    }
                }
                return Ty.INT;
            }
            case Deref d -> {
                Ty t = expr(d.e());
                if (!t.ptr()) throw err(d, "* reads through a pointer, and this isn't one (cast it: x as *mut u8).");
                if (layouts.containsKey(t.elem())) return t; // (*p).field: the same as p.field
                load(t.elem());
                return Ty.INT;
            }
            case Index ix -> {
                if (ix.obj() instanceof Ident id && globals.containsKey(id.name()) && stringTables.containsKey(globals.get(id.name()).label())) {
                    address(ix);
                    emit("mov rax, qword ptr [rax]");
                    return Ty.ptrTo("u8");
                }
                Ty t = address(ix);
                if (layouts.containsKey(t.elem())) return Ty.ptrTo(t.elem()); // p[i] of structs: the i-th one
                load(t.elem());
                return Ty.INT;
            }
            case Member m -> {
                return member(m);
            }
            case Call c -> {
                return call(c);
            }
            case Match m -> {
                return match(m);
            }
            case StructLit s -> {
                return structHere(s);
            }
            case Unsafe u -> { // let x = unsafe { ... }: the last expression is the value
                List<Node> body = u.body().stmts();
                scopes.push(new HashMap<>());
                for (int i = 0; i < body.size() - 1; i++) statement(body.get(i));
                Ty t = Ty.INT;
                if (!body.isEmpty() && body.get(body.size() - 1) instanceof ExprStmt e) t = expr(e.e());
                else if (!body.isEmpty()) {
                    statement(body.get(body.size() - 1));
                    emit("xor eax, eax");
                }
                scopes.pop();
                return t;
            }
            default -> throw err(n, "rbis build can't compile " + what(n) + ": with no operating system there's no memory manager "
                    + "behind them. The bare-metal subset has numbers, pointers, structs, strings, calls and arithmetic.");
        }
    }

    /** A struct literal inside a function: room on the stack, filled in, and its address in rax. */
    Ty structHere(StructLit s) {
        LayoutInfo l = layouts.get(s.name());
        if (l == null) throw err(s, "There's no struct called " + s.name() + ".");
        int at = newBlock(l.size());
        zero(at, l.size());
        for (Arg a : s.fields()) {
            Field f = l.fields().get(a.name());
            if (f == null) throw err(s, "struct " + l.name() + " has no field " + a.name() + ".");
            if (layouts.containsKey(f.type())) throw err(a.value(), "Set a nested struct's fields one at a time: x." + a.name() + ".field = ...");
            expr(a.value());
            emit("mov rcx, rax");
            emit("lea rax, [rbp - " + (at - f.offset()) + "]");
            store(f.type());
        }
        emit("lea rax, [rbp - " + at + "]");
        return Ty.ptrTo(s.name());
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
            throw err(m, "." + m.name() + " reads a field of a struct (or through a pointer to a layout: let h = p as *Header; h." + m.name() + ").");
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
        throw err(m, (structs.contains(l.name()) ? "struct " : "layout ") + l.name() + " has no field " + m.name() + ".");
    }

    Ty member(Member m) {
        if (m.obj() instanceof Ident id && local(id.name()) == null && !globals.containsKey(id.name())) {
            if (enumValues.containsKey(id.name() + "." + m.name())) { // Kind.Ready
                emit("mov rax, " + enumValues.get(id.name() + "." + m.name()));
                return Ty.INT;
            }
            if (enums.contains(id.name())) throw err(m, "enum " + id.name() + " has no variant " + m.name() + ".");
            if (layouts.containsKey(id.name())) { // Header.size
                if (m.name().equals("size")) {
                    emit("mov rax, " + layouts.get(id.name()).size());
                    return Ty.INT;
                }
                throw err(m, "A struct or layout has .size; its fields are read through a value or pointer.");
            }
        }
        if (m.obj() instanceof Ident id && tableLength.containsKey(id.name()) && local(id.name()) == null && m.name().equals("len")) {
            emit("mov rax, " + tableLength.get(id.name()));
            return Ty.INT;
        }
        Field f = fieldAddress(m);
        if (f.count() == -1) { // a bit field: offset is the shift, size the width
            load(f.type());
            if (f.offset() != 0) emit("shr rax, " + f.offset());
            emit("and rax, " + ((1L << f.size()) - 1));
            return Ty.INT;
        }
        if (layouts.containsKey(f.type())) return Ty.ptrTo(f.type()); // a struct inside a struct: its address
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
            Ty l = expr(b.l());
            emit("test rax, rax");
            emit((and ? "jz " : "jnz ") + end);
            Ty r = expr(b.r());
            place(end);
            return l.equals(Ty.BOOL) && r.equals(Ty.BOOL) ? Ty.BOOL : r;
        }
        if (op.equals("??")) { // p ?? fallback: p unless it's 0
            String end = label("orelse");
            Ty t = expr(b.l());
            emit("test rax, rax");
            emit("jnz " + end);
            expr(b.r());
            place(end);
            return t;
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
        boolean strings = lt.ptr() && rt.ptr() && lt.elem().equals("u8") && rt.elem().equals("u8")
                && (b.l() instanceof Lit || b.r() instanceof Lit || b.l() instanceof Interp || b.r() instanceof Interp);
        if (strings && (op.equals("==") || op.equals("!="))) { // "help" == cmd compares the text
            emit("mov rdi, rax");
            emit("mov rsi, rcx");
            emit("call f_str_eq");
            if (op.equals("!=")) emit("xor eax, 1");
            return Ty.BOOL;
        }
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
                boolean unsigned = lt.ptr() || rt.ptr(); // addresses compare without a sign: the kernel lives "below zero"
                emit("set" + switch (op) {
                    case "==" -> "e";
                    case "!=" -> "ne";
                    case "<" -> unsigned ? "b" : "l";
                    case "<=" -> unsigned ? "be" : "le";
                    case ">" -> unsigned ? "a" : "g";
                    default -> unsigned ? "ae" : "ge";
                } + " al");
                emit("movzx eax, al");
                return Ty.BOOL;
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
                if (layouts.containsKey(pt.elem())) throw err(d, "*p = ... of a whole struct isn't supported; set its fields.");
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
                if (layouts.containsKey(pt.elem())) throw err(ix, "p[i] = ... of a whole struct isn't supported; set its fields: p[i].x = ...");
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
                if (layouts.containsKey(f.type())) throw err(m, m.name() + " is a struct: set its fields one at a time.");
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

    // ============================================================================================== match

    Ty match(Match m) {
        Ty st = expr(m.subject());
        scopes.push(new HashMap<>());
        int slot = newSlot("$match" + labelCount, st);
        emit("mov qword ptr [rbp - " + slot + "], rax");
        String end = label("mend");
        for (MatchArm arm : m.arms()) {
            scopes.push(new HashMap<>());
            String next = label("mnext");
            pattern(arm.pattern(), slot, st, next, m);
            if (arm.guard() != null) cond(arm.guard(), next);
            if (arm.body() instanceof Block b) {
                statements(b);
                emit("xor eax, eax");
            } else if (arm.body() instanceof Return || arm.body() instanceof Break || arm.body() instanceof Continue) {
                statement(arm.body());
            } else {
                expr(arm.body());
            }
            emit("jmp " + end);
            place(next);
            scopes.pop();
        }
        emit("xor eax, eax"); // no arm matched
        place(end);
        scopes.pop();
        Ty t = guess(m, current);
        return t == null ? Ty.INT : t;
    }

    /** Jumps to {@code fail} unless the value in [rbp - slot] fits the pattern. */
    void pattern(Node.Pattern p, int slot, Ty st, String fail, Node at) {
        switch (p) {
            case PWild w -> {
            }
            case PLit l when l.value() instanceof String s && (st.ptr() || s.codePointCount(0, s.length()) != 1) -> {
                emit("mov rdi, qword ptr [rbp - " + slot + "]");
                emit("mov rsi, " + string(s));
                emit("call f_str_eq");
                emit("test rax, rax");
                emit("jz " + fail);
            }
            case PLit l -> compareTo(literal(l.value(), at), slot, fail);
            case PRange r -> {
                emit("mov rax, qword ptr [rbp - " + slot + "]");
                emit("mov rcx, " + literal(r.from(), at));
                emit("cmp rax, rcx");
                emit("jl " + fail);
                emit("mov rcx, " + literal(r.to(), at));
                emit("cmp rax, rcx");
                emit((r.inclusive() ? "jg " : "jge ") + fail);
            }
            case POr o -> {
                String ok = label("mor");
                for (Node.Pattern option : o.options()) {
                    String nope = label("mnope");
                    pattern(option, slot, st, nope, at);
                    emit("jmp " + ok);
                    place(nope);
                }
                emit("jmp " + fail);
                place(ok);
            }
            case PName n -> {
                Long value = enumValues.get(n.name());
                if (value == null && globals.containsKey(n.name())) value = globals.get(n.name()).constant();
                if (value != null) {
                    compareTo(value, slot, fail);
                } else if (n.name().contains(".")) {
                    throw err(at, "There's no enum value " + n.name() + ".");
                } else { // a name catches anything, and holds the value
                    int s = newSlot(n.name(), st);
                    emit("mov rax, qword ptr [rbp - " + slot + "]");
                    emit("mov qword ptr [rbp - " + s + "], rax");
                }
            }
            default -> throw err(at, "rbis build's match takes numbers, ranges, strings, enum values, constants, _ and a | b.");
        }
    }

    long literal(Object v, Node at) {
        if (v instanceof Long x) return x;
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v == null) return 0;
        if (v instanceof String s && s.codePointCount(0, s.length()) == 1) return s.codePointAt(0);
        throw err(at, "rbis build can't match against " + v + ".");
    }

    void compareTo(long value, int slot, String fail) {
        emit("mov rax, qword ptr [rbp - " + slot + "]");
        emit("mov rcx, " + value);
        emit("cmp rax, rcx");
        emit("jne " + fail);
    }

    // ============================================================================================== calls

    Ty call(Call c) {
        if (c.callee() instanceof Member m) return methodCall(c, m);
        String name = c.callee() instanceof Ident id ? id.name() : null;
        if (name == null) throw err(c, "rbis build calls functions by name.");
        if (BUILTINS.contains(name) || name.equals("puts") && c.args().size() == 1 && c.args().get(0).value() instanceof Interp) {
            Ty t = builtin(c, name);
            if (t != null) return t;
        }
        Fn f = fns.get(name);
        if (f == null && (local(name) != null || globals.containsKey(name) && globals.get(name).constant() == null)) {
            return indirectCall(c, name);
        }
        if (f == null) throw err(c, "There's no function called " + name + " in this program (built-in modules like fs need an "
                + "operating system; the bare-metal prelude has print, putc, puts, put_int, put_hex, memset and memcpy).");
        return callFn(c, f, null);
    }

    /** hook(c) where hook is a variable holding a function's address. */
    Ty indirectCall(Call c, String name) {
        List<Node> args = new ArrayList<>();
        for (Arg a : c.args()) {
            if (a.name() != null || a.spread()) throw err(c, "A call through a variable passes its arguments in order.");
            args.add(a.value());
        }
        if (args.size() > 6) throw err(c, "rbis build passes up to 6 arguments, in registers.");
        for (Node a : args) {
            expr(a);
            emit("push rax");
        }
        expr(new Ident(c.pos(), name));
        emit("mov r11, rax");
        for (int i = args.size() - 1; i >= 0; i--) emit("pop " + ARG_REGS[i]);
        emit("call r11");
        return Ty.INT;
    }

    /** fb.fill_rect(...) on a struct, or TABLE.len(). */
    Ty methodCall(Call c, Member m) {
        if (m.obj() instanceof Ident id && tableLength.containsKey(id.name()) && m.name().equals("len") && local(id.name()) == null) {
            emit("mov rax, " + tableLength.get(id.name()));
            return Ty.INT;
        }
        Ty t = expr(m.obj());
        if (!t.ptr() || !layouts.containsKey(t.elem())) throw err(c, "." + m.name() + "(...) calls a method of a struct, and this isn't one.");
        Fn f = fns.get(t.elem() + "." + m.name());
        if (f == null) throw err(c, "struct " + t.elem() + " has no method " + m.name() + " (add it in impl " + t.elem() + " { }).");
        emit("push rax");
        return callFn(c, f, t);
    }

    /** Calls {@code f}: arguments in order, then by name, then defaults; a method's struct was pushed already. */
    Ty callFn(Call c, Fn f, Ty self) {
        Node[] given = new Node[f.params().size()];
        int positional = 0;
        for (Arg a : c.args()) {
            if (a.spread()) throw err(c, "rbis build passes arguments in order or by name (no ...).");
            if (a.name() == null) {
                if (positional >= given.length) throw err(c, f.name() + " takes " + given.length + " arguments, not " + c.args().size() + ".");
                given[positional++] = a.value();
            } else {
                int k = -1;
                for (int i = 0; i < f.params().size(); i++) if (f.params().get(i).name().equals(a.name())) k = i;
                if (k < 0) throw err(c, f.name() + " has no parameter called " + a.name() + ".");
                given[k] = a.value();
            }
        }
        for (int i = 0; i < given.length; i++) {
            if (given[i] == null) {
                if (f.params().get(i).def() == null) {
                    throw err(c, f.name() + " takes " + given.length + " arguments, not " + c.args().size() + ".");
                }
                given[i] = f.params().get(i).def();
            }
        }
        for (Node a : given) {
            expr(a);
            emit("push rax");
        }
        int total = given.length + (self != null ? 1 : 0);
        for (int i = total - 1; i >= 0; i--) emit("pop " + ARG_REGS[i]);
        emit("call f_" + f.name());
        return f.ret();
    }

    /** Writes a value out: text as text, numbers in decimal. */
    void write(Node n) {
        if (n instanceof Lit l && l.value() instanceof String s) {
            if (!s.isEmpty()) {
                emit("mov rdi, " + string(s));
                emit("call f_puts");
            }
            return;
        }
        if (n instanceof Interp i) {
            for (Object part : i.parts()) {
                if (part instanceof String s) write(new Lit(i.pos(), s));
                else if (part instanceof Node p) write(p);
            }
            return;
        }
        Ty t = expr(n);
        emit("mov rdi, rax");
        emit(t.ptr() && t.elem().equals("u8") ? "call f_puts" : t.equals(Ty.BOOL) ? "call f_put_bool" : "call f_put_int");
    }

    /** A built-in; null when it isn't one after all. */
    Ty builtin(Call c, String name) {
        List<Node> args = new ArrayList<>();
        for (Arg a : c.args()) {
            if (a.name() != null || a.spread()) throw err(c, name + " takes its arguments in order.");
            args.add(a.value());
        }
        switch (name) {
            case "print" -> { // print(a, b): like everywhere in RBIScript, spaces between and a new line after
                for (int i = 0; i < args.size(); i++) {
                    if (i > 0) write(new Lit(c.pos(), " "));
                    write(args.get(i));
                }
                emit("mov edi, 10");
                emit("call f_putc");
                return Ty.INT;
            }
            case "puts" -> {
                write(args.get(0));
                return Ty.INT;
            }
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
            case "hlt", "cli", "sti", "pause", "int3" -> {
                need(c, args, 0);
                emit(name);
                return Ty.INT;
            }
            case "lidt", "lgdt", "invlpg" -> { // lidt(pointer to {limit: u16, base: u64})
                need(c, args, 1);
                expr(args.get(0));
                emit(name + " [rax]");
                return Ty.INT;
            }
            case "read_cr2", "read_cr3" -> {
                need(c, args, 0);
                emit("mov rax, " + name.substring(5));
                return Ty.INT;
            }
            case "write_cr3" -> {
                need(c, args, 1);
                expr(args.get(0));
                emit("mov cr3, rax");
                return Ty.INT;
            }
            case "rdmsr" -> {
                need(c, args, 1);
                expr(args.get(0));
                emit("mov rcx, rax");
                emit("rdmsr");
                emit("shl rdx, 32");
                emit("mov eax, eax");
                emit("or rax, rdx");
                return Ty.INT;
            }
            case "wrmsr" -> {
                need(c, args, 2);
                expr(args.get(1));
                emit("push rax");
                expr(args.get(0));
                emit("mov rcx, rax");
                emit("pop rax");
                emit("mov rdx, rax");
                emit("shr rdx, 32");
                emit("wrmsr");
                return Ty.INT;
            }
            case "cpuid" -> { // cpuid(leaf, out): eax, ebx, ecx, edx into out[0..3] (u32 each)
                need(c, args, 2);
                expr(args.get(1));
                emit("push rax");
                expr(args.get(0));
                emit("xor ecx, ecx");
                emit("cpuid");
                emit("pop r8");
                emit("mov dword ptr [r8], eax");
                emit("mov dword ptr [r8 + 4], ebx");
                emit("mov dword ptr [r8 + 8], ecx");
                emit("mov dword ptr [r8 + 12], edx");
                emit("xor eax, eax");
                return Ty.INT;
            }
            case "addr" -> { // addr(x): where a variable lives
                need(c, args, 1);
                if (!(args.get(0) instanceof Ident id)) throw err(c, "addr takes a variable's name: addr(count).");
                Object[] loc = local(id.name());
                if (loc != null) {
                    emit("lea rax, [rbp - " + loc[0] + "]");
                    return Ty.ptrTo("u64");
                }
                Global g = globals.get(id.name());
                if (g == null || g.label() == null) throw err(c, "'" + id.name() + "' has no address (a const is just a number).");
                emit("mov rax, " + g.label());
                return g.isAddress() ? g.ty() : Ty.ptrTo("u64");
            }
            case "isr_stubs" -> { // where the 256 interrupt entry stubs start (16 bytes each)
                need(c, args, 0);
                if (interruptHandler == null) throw err(c, "isr_stubs() needs an @interrupt function to send interrupts to.");
                emit("mov rax, isr_stub_0");
                return Ty.INT;
            }
            case "framebuffer" -> { // the first Limine framebuffer, or 0
                need(c, args, 0);
                return limineResponse("limine_fb_request", 16, Ty.ptrTo("Framebuffer"), true);
            }
            case "memmap_count" -> {
                need(c, args, 0);
                if (!target.equals("limine")) {
                    emit("xor eax, eax");
                    return Ty.INT;
                }
                String none = label("nomm");
                emit("mov rax, limine_memmap_request");
                emit("mov rax, qword ptr [rax + 40]");
                emit("test rax, rax");
                emit("jz " + none);
                emit("mov rax, qword ptr [rax + 8]");
                place(none);
                return Ty.INT;
            }
            case "memmap_entry" -> { // the i-th entry of Limine's memory map: base, length, kind
                need(c, args, 1);
                if (!target.equals("limine")) {
                    emit("xor eax, eax");
                    return Ty.ptrTo("MemmapEntry");
                }
                expr(args.get(0));
                emit("mov rcx, rax");
                emit("mov rax, limine_memmap_request");
                emit("mov rax, qword ptr [rax + 40]"); // the response
                emit("mov rax, qword ptr [rax + 16]"); // its entries: an array of pointers
                emit("shl rcx, 3");
                emit("add rax, rcx");
                emit("mov rax, qword ptr [rax]");      // entries[i]
                return Ty.ptrTo("MemmapEntry");
            }
            case "module_count" -> { // how many files Limine loaded for the kernel (rbis build --module)
                need(c, args, 0);
                if (!target.equals("limine")) {
                    emit("xor eax, eax");
                    return Ty.INT;
                }
                String none = label("nomod");
                emit("mov rax, limine_module_request");
                emit("mov rax, qword ptr [rax + 40]");
                emit("test rax, rax");
                emit("jz " + none);
                emit("mov rax, qword ptr [rax + 8]");
                place(none);
                return Ty.INT;
            }
            case "module_entry" -> { // the i-th of them: address, size, path
                need(c, args, 1);
                if (!target.equals("limine")) {
                    emit("xor eax, eax");
                    return Ty.ptrTo("BootFile");
                }
                expr(args.get(0));
                emit("mov rcx, rax");
                emit("mov rax, limine_module_request");
                emit("mov rax, qword ptr [rax + 40]"); // the response
                emit("mov rax, qword ptr [rax + 16]"); // its modules: an array of pointers
                emit("shl rcx, 3");
                emit("add rax, rcx");
                emit("mov rax, qword ptr [rax]");      // modules[i]
                return Ty.ptrTo("BootFile");
            }
            case "hhdm_offset" -> { // where Limine maps all physical memory (add it to a physical address)
                need(c, args, 0);
                if (!target.equals("limine")) {
                    emit("xor eax, eax");
                    return Ty.INT;
                }
                String none = label("nohhdm");
                emit("mov rax, limine_hhdm_request");
                emit("mov rax, qword ptr [rax + 40]");
                emit("test rax, rax");
                emit("jz " + none);
                emit("mov rax, qword ptr [rax + 8]");
                place(none);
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
            case "font_glyphs" -> { // the built-in 5x7 font, 8 bytes a character, from 32 to 126
                need(c, args, 0);
                if (!data.containsKey("font5x7")) {
                    data.put("font5x7", Font.glyphs());
                    align.put("font5x7", 16);
                }
                emit("mov rax, font5x7");
                return Ty.ptrTo("u8");
            }
            case "ord" -> { // ord("A"): the character's code
                need(c, args, 1);
                if (!(args.get(0) instanceof Lit l) || !(l.value() instanceof String s) || s.codePointCount(0, s.length()) != 1) {
                    throw err(c, "ord takes one character: ord(\"A\").");
                }
                emit("mov rax, " + s.codePointAt(0));
                return Ty.INT;
            }
            case "len" -> {
                need(c, args, 1);
                if (args.get(0) instanceof Ident id && tableLength.containsKey(id.name())) {
                    emit("mov rax, " + tableLength.get(id.name()));
                    return Ty.INT;
                }
                Ty t = expr(args.get(0));
                if (!t.ptr() || !t.elem().equals("u8")) throw err(c, "len takes a constant table or a string.");
                emit("mov rdi, rax");
                emit("call f_str_len");
                return Ty.INT;
            }
            case "reserve" -> throw err(c, "reserve(n) makes a buffer at the top of the program: let buffer = reserve(4096).");
            default -> {
                return null;
            }
        }
    }

    /** A Limine response: request + 40 holds the response's address (0 if Limine didn't answer). */
    Ty limineResponse(String request, int arrayAt, Ty type, boolean first) {
        if (!target.equals("limine")) {
            emit("xor eax, eax");
            return type;
        }
        String none = label("noresp");
        emit("mov rax, " + request);
        emit("mov rax, qword ptr [rax + 40]");
        emit("test rax, rax");
        emit("jz " + none);
        emit("mov rcx, qword ptr [rax + 8]");
        emit("test rcx, rcx");
        emit("jz " + none + "z");
        emit("mov rax, qword ptr [rax + " + arrayAt + "]");
        emit("mov rax, qword ptr [rax]");
        emit("jmp " + none);
        place(none + "z");
        emit("xor eax, eax");
        place(none);
        return type;
    }

    /** Assembles an asm! string on its own, so a mistake in it is reported at the asm! that has it. */
    void checkAsm(Call c, String text) {
        StringBuilder known = new StringBuilder(text).append('\n');
        for (String f : fns.keySet()) known.append("f_").append(f).append(":\n");
        known.append(retLabel).append(":\nisr_stub_0:\n");
        Map<String, Long> addresses = new HashMap<>();
        for (String d : data.keySet()) addresses.put(d, 0L);
        for (Global g : globals.values()) if (g.label() != null) addresses.put(g.label(), 0L);
        for (String r : List.of("limine_fb_request", "limine_memmap_request", "limine_hhdm_request", "limine_module_request")) addresses.put(r, 0L);
        try {
            xyz.etworks.rbiscript.runtime.BareAsm.assemble(known.toString(), 0, addresses);
        } catch (RuntimeException e) {
            String m = e.getMessage() == null ? e.toString() : e.getMessage();
            throw err(c, "asm! " + m.replaceFirst("^asm! ", ""));
        }
    }

    /**
     * The 256 interrupt entry stubs (16 bytes apart, so stub v is at isr_stubs() + 16 * v) and the code they share.
     * Each stub pushes a 0 where the CPU pushes no error code, then its vector, and jumps to isr_common, which saves
     * every register, calls the @interrupt function with the frame, puts the registers back and returns with iretq.
     */
    void interruptStubs() {
        Set<Integer> withCode = new HashSet<>();
        for (int v : ERROR_CODE_VECTORS) withCode.add(v);
        for (int v = 0; v < 256; v++) {
            emit(".balign 16, 0xcc");
            place("isr_stub_" + v);
            if (!withCode.contains(v)) emit("push 0");
            emit("push " + v);
            emit("jmp isr_common");
        }
        emit(".balign 16, 0xcc");
        place("isr_common");
        String[] regs = {"rax", "rbx", "rcx", "rdx", "rsi", "rdi", "rbp", "r8", "r9", "r10", "r11", "r12", "r13", "r14", "r15"};
        for (String r : regs) emit("push " + r);
        emit("mov rdi, rsp");
        emit("cld");
        emit("call f_" + interruptHandler);
        for (int i = regs.length - 1; i >= 0; i--) emit("pop " + regs[i]);
        emit("add rsp, 16"); // the vector and the error code
        emit("iretq");
    }

    static String what(Node n) {
        return switch (n.getClass().getSimpleName()) {
            case "ListLit", "Comprehension" -> "lists";
            case "TableLit", "TableComprehension" -> "tables";
            case "TupleLit" -> "tuples";
            case "Lambda" -> "lambdas (functions made inside functions)";
            case "Try", "Throw" -> "try/throw";
            case "Spawn", "Await", "After", "CoroutineLit", "ChanNew", "Send" -> "tasks and channels";
            case "Backtick", "ShellLine", "Pipe", "Expect" -> "shell commands";
            case "Slice" -> "slices";
            case "OrElse", "Propagate" -> "? and or-fallbacks";
            case "Is" -> "is";
            case "PathLit" -> "paths";
            case "Query" -> "queries";
            case "Defer" -> "defer";
            case "Using" -> "using";
            default -> n.getClass().getSimpleName();
        };
    }

    void need(Call c, List<Node> args, int n) {
        if (args.size() != n) throw err(c, ((Ident) c.callee()).name() + " takes " + n + " argument" + (n == 1 ? "" : "s") + ".");
    }
}
