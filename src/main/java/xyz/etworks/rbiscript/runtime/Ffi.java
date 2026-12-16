package xyz.etworks.rbiscript.runtime;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Native code: C functions ({@code extern "c" fn getpid(): i32}) and real memory ({@code mem.alloc}, {@code *p},
 * {@code layout}s), through Java's foreign function and memory API. It's reached by reflection, so rbis still builds
 * for Java 21 (where the API is a preview) and uses the same calls on Java 22 and newer.
 *
 * <p>rbis only reads and writes memory it knows: blocks it allocated and regions marked with {@code mem.view}. A
 * pointer anywhere else (a hardware address such as 0xb8000) is an error rather than a crash, because a program
 * running on an operating system can't reach those addresses anyway.
 */
public final class Ffi {
    private Ffi() {
    }

    // ---------------------------------------------------------------------------------------------- reflection

    private static Class<?> c(String n) {
        try {
            return Class.forName("java.lang.foreign." + n);
        } catch (ClassNotFoundException e) {
            throw unavailable(e);
        }
    }

    private static RbisException unavailable(Throwable e) {
        return RbisException.of("UnsupportedError", "Native code needs Java 21 or newer with its foreign function API ("
                + e + ").");
    }

    private static Object field(String cls, String name) {
        try {
            return c(cls).getField(name).get(null);
        } catch (ReflectiveOperationException e) {
            throw unavailable(e);
        }
    }

    private static Object call(Object target, String name, Object... args) {
        // look methods up on the public java.lang.foreign types, never the JDK's hidden classes behind them
        List<Class<?>> types = new ArrayList<>();
        if (target instanceof Class<?> k) types.add(k);
        else for (Class<?> k = target.getClass(); k != null; k = k.getSuperclass()) publicTypes(k, types);
        for (Class<?> k : types) {
            Method m = find(k, name, args);
            if (m != null) return invoke(m, target instanceof Class<?> ? null : target, args);
        }
        throw new IllegalStateException("no method " + name + " on " + target.getClass());
    }

    private static void publicTypes(Class<?> k, List<Class<?>> out) {
        if (k.getPackageName().equals("java.lang.foreign") && java.lang.reflect.Modifier.isPublic(k.getModifiers()) && !k.isHidden()
                && !k.isSynthetic() && !out.contains(k)) out.add(k);
        for (Class<?> i : k.getInterfaces()) publicTypes(i, out);
    }

    private static Method find(Class<?> k, String name, Object[] args) {
        for (Method m : k.getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            Class<?>[] ps = m.getParameterTypes();
            boolean ok = true;
            for (int i = 0; i < ps.length && ok; i++) ok = fits(ps[i], args[i]);
            if (ok) return m;
        }
        return null;
    }

    private static boolean fits(Class<?> p, Object a) {
        if (a == null) return !p.isPrimitive();
        if (p.isPrimitive()) {
            return p == long.class && a instanceof Long || p == int.class && a instanceof Integer || p == double.class && a instanceof Double
                    || p == float.class && a instanceof Float || p == byte.class && a instanceof Byte || p == short.class && a instanceof Short
                    || p == boolean.class && a instanceof Boolean;
        }
        return p.isInstance(a);
    }

    private static Object invoke(Method m, Object target, Object[] args) {
        try {
            return m.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable t = e.getCause();
            if (t instanceof RuntimeException r) throw r;
            throw new IllegalStateException(t);
        } catch (IllegalAccessException e) {
            throw unavailable(e);
        }
    }

    private static volatile Object linker;

    private static Object linker() {
        if (linker == null) linker = call(c("Linker"), "nativeLinker");
        return linker;
    }

    // ---------------------------------------------------------------------------------------------- types

    /** A C type rbis can pass: its size, layout field, and how values cross over. */
    record CType(String name, int size, String layout, boolean signed, boolean floating, boolean pointer, boolean string) {
    }

    static CType type(String t) {
        String n = t.replace(" ", "").toLowerCase(Locale.ROOT);
        if (n.startsWith("*") || n.equals("ptr") || n.equals("pointer")) return new CType(n, 8, "ADDRESS", false, false, true, false);
        return switch (n) {
            case "i8", "byte", "char" -> new CType(n, 1, "JAVA_BYTE", true, false, false, false);
            case "u8" -> new CType(n, 1, "JAVA_BYTE", false, false, false, false);
            case "i16", "short" -> new CType(n, 2, "JAVA_SHORT", true, false, false, false);
            case "u16" -> new CType(n, 2, "JAVA_SHORT", false, false, false, false);
            case "i32", "int32" -> new CType(n, 4, "JAVA_INT", true, false, false, false);
            case "u32" -> new CType(n, 4, "JAVA_INT", false, false, false, false);
            case "i64", "int", "long", "isize", "size" -> new CType(n, 8, "JAVA_LONG", true, false, false, false);
            case "u64", "usize" -> new CType(n, 8, "JAVA_LONG", false, false, false, false);
            case "f32", "float32" -> new CType(n, 4, "JAVA_FLOAT", true, true, false, false);
            case "f64", "float", "double" -> new CType(n, 8, "JAVA_DOUBLE", true, true, false, false);
            case "bool" -> new CType(n, 1, "JAVA_BOOLEAN", false, false, false, false);
            case "string", "str", "cstring" -> new CType(n, 8, "ADDRESS", false, false, true, true);
            case "void" -> null;
            default -> throw RbisException.type("'" + t + "' isn't a C type rbis knows. Use i8-i64, u8-u64, f32, f64, bool, "
                    + "string (char*) or a pointer (*u8, *mut i32).");
        };
    }

    private static Object layout(CType t, boolean unaligned) {
        String f = t.layout();
        if (unaligned && !f.equals("JAVA_BYTE") && !f.equals("JAVA_BOOLEAN")) f = f.equals("ADDRESS") ? "ADDRESS_UNALIGNED" : f + "_UNALIGNED";
        return field("ValueLayout", f);
    }

    // ---------------------------------------------------------------------------------------------- memory

    /** A block rbis may read and write: its segment, and its arena when rbis allocated it (to free it). */
    record Region(long base, long size, Object segment, Object arena, String why) {
        boolean holds(long addr, long n) {
            return addr >= base && addr + n <= base + size;
        }
    }

    private static final TreeMap<Long, Region> REGIONS = new TreeMap<>();

    private static synchronized Region region(long addr, long n) {
        Map.Entry<Long, Region> e = REGIONS.floorEntry(addr);
        return e != null && e.getValue().holds(addr, n) ? e.getValue() : null;
    }

    private static Region need(RPointer p, long n) {
        Region r = region(p.address(), n);
        if (r == null) {
            Map.Entry<Long, Region> near;
            synchronized (Ffi.class) {
                near = REGIONS.floorEntry(p.address());
            }
            String why = near != null && p.address() < near.getValue().base() + near.getValue().size() + 64
                    ? " It's past the end of a " + near.getValue().size() + "-byte block at 0x" + Long.toHexString(near.getKey()) + "."
                    : "";
            throw RbisException.of("MemoryError", "rbis doesn't know the memory at 0x" + Long.toHexString(p.address())
                    + " (" + n + " byte" + (n == 1 ? "" : "s") + ")." + why).error
                    .hint("rbis reads and writes memory it allocated (mem.alloc, Layout.new) or that you mark with mem.view(ptr, bytes). "
                            + "Hardware addresses such as 0xb8000 aren't reachable from a program running on an operating system.")
                    .raise();
        }
        return r;
    }

    static boolean known(RPointer p, long n) {
        return region(p.address(), n) != null;
    }

    static RPointer alloc(long bytes, String type) {
        if (bytes <= 0) throw RbisException.value("mem.alloc needs at least 1 byte.");
        Object arena = call(c("Arena"), "ofShared");
        Object seg = call(arena, "allocate", bytes, 16L);
        long addr = (Long) call(seg, "address");
        synchronized (Ffi.class) {
            REGIONS.put(addr, new Region(addr, bytes, seg, arena, "mem.alloc"));
        }
        return new RPointer(addr, type, true);
    }

    static void free(RPointer p) {
        Region r;
        synchronized (Ffi.class) {
            r = REGIONS.get(p.address());
            if (r == null || r.arena() == null) {
                throw RbisException.of("MemoryError", "mem.free takes a pointer from mem.alloc (the start of its block), not 0x"
                        + Long.toHexString(p.address()) + ".");
            }
            REGIONS.remove(p.address());
        }
        call(r.arena(), "close");
    }

    /** mem.view(ptr, bytes): lets rbis read and write memory C code handed over. Inside unsafe only. */
    static void view(RPointer p, long bytes) {
        Object seg = call(call(c("MemorySegment"), "ofAddress", p.address()), "reinterpret", bytes);
        synchronized (Ffi.class) {
            REGIONS.put(p.address(), new Region(p.address(), bytes, seg, null, "mem.view"));
        }
    }

    static Object read(RPointer p, String typeName) {
        CType t = type(typeName);
        if (t == null) throw RbisException.type("A *void pointer can't be read; cast it first: p as *u8.");
        Region r = need(p, t.size());
        Object raw = call(r.segment(), "get", layout(t, true), p.address() - r.base());
        return fromC(raw, t, typeName);
    }

    static void write(RPointer p, String typeName, Object v) {
        CType t = type(typeName);
        if (t == null) throw RbisException.type("A *void pointer can't be written; cast it first: p as *mut u8.");
        if (!p.mutable()) throw RbisException.type("This pointer is read-only (*" + typeName + "); write through a *mut " + typeName + ".");
        Region r = need(p, t.size());
        call(r.segment(), "set", layout(t, true), p.address() - r.base(), toC(v, t, null));
    }

    static byte[] bytes(RPointer p, long n) {
        Region r = need(p, n);
        byte[] out = new byte[(int) n];
        Object b = field("ValueLayout", "JAVA_BYTE");
        for (int i = 0; i < n; i++) out[i] = (Byte) call(r.segment(), "get", b, p.address() - r.base() + i);
        return out;
    }

    /** A NUL-terminated string, read only as far as the known region (or 1 MB through a C pointer in unsafe). */
    static String string(RPointer p) {
        Region r = region(p.address(), 1);
        long limit = r != null ? r.base() + r.size() - p.address() : 1 << 20;
        Object seg = r != null ? r.segment() : call(call(c("MemorySegment"), "ofAddress", p.address()), "reinterpret", limit);
        long off = r != null ? p.address() - r.base() : 0;
        Object b = field("ValueLayout", "JAVA_BYTE");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (long i = 0; i < limit; i++) {
            byte x = (Byte) call(seg, "get", b, off + i);
            if (x == 0) return out.toString(StandardCharsets.UTF_8);
            out.write(x);
        }
        throw RbisException.of("MemoryError", "No end (NUL byte) to the string at 0x" + Long.toHexString(p.address()) + " within " + limit + " bytes.");
    }

    static RPointer cstring(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        RPointer p = alloc(b.length + 1L, "u8");
        Region r = need(p, b.length + 1L);
        Object bl = field("ValueLayout", "JAVA_BYTE");
        for (int i = 0; i < b.length; i++) call(r.segment(), "set", bl, (long) i, b[i]);
        call(r.segment(), "set", bl, (long) b.length, (byte) 0);
        return p;
    }

    static List<Object> regions() {
        List<Object> out = new ArrayList<>();
        synchronized (Ffi.class) {
            for (Region r : REGIONS.values()) {
                RTable t = new RTable();
                t.put("at", new RPointer(r.base(), "u8", true));
                t.put("bytes", r.size());
                t.put("from", r.why());
                out.add(t);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------------------------------------- conversions

    private static Object toC(Object v, CType t, Object arena) {
        if (t.pointer()) {
            if (t.string() && v instanceof String s) {
                return call(arena, hasMethod(arena, "allocateUtf8String") ? "allocateUtf8String" : "allocateFrom", s); // Java 21 : 22+
            }
            if (v == null) return field("MemorySegment", "NULL");
            if (v instanceof RPointer p) return call(c("MemorySegment"), "ofAddress", p.address());
            if (v instanceof Long l) return call(c("MemorySegment"), "ofAddress", l);
            throw RbisException.type("A " + t.name() + " argument takes a pointer" + (t.string() ? " or a string" : "") + ", not " + Values.typeName(v) + ".");
        }
        if (t.layout().equals("JAVA_BOOLEAN")) return Values.truthy(v);
        if (t.floating()) {
            double d = Values.toDouble(v);
            return t.size() == 4 ? (Object) (float) d : (Object) d;
        }
        long l = v instanceof Boolean b ? (b ? 1 : 0) : Types.toLong(v);
        return switch (t.size()) {
            case 1 -> (byte) l;
            case 2 -> (short) l;
            case 4 -> (int) l;
            default -> l;
        };
    }

    private static boolean hasMethod(Object o, String name) {
        for (Method m : o.getClass().getMethods()) if (m.getName().equals(name)) return true;
        return false;
    }

    private static Object fromC(Object raw, CType t, String declared) {
        if (t == null) return null;
        if (t.pointer()) {
            long addr = (Long) call(raw, "address");
            if (t.string()) return addr == 0 ? null : string(new RPointer(addr, "u8", false));
            if (addr == 0) return null;
            String inner = declared.replaceFirst("^\\*\\s*(mut\\s+)?", "").strip();
            return new RPointer(addr, inner.isEmpty() || inner.equals("ptr") || inner.equals("pointer") ? "u8" : inner, declared.contains("mut"));
        }
        if (raw instanceof Boolean b) return b;
        if (raw instanceof Float f) return (double) f;
        if (raw instanceof Double d) return d;
        long l = ((Number) raw).longValue();
        if (!t.signed()) {
            l = switch (t.size()) {
                case 1 -> l & 0xFFL;
                case 2 -> l & 0xFFFFL;
                case 4 -> l & 0xFFFFFFFFL;
                default -> l;
            };
        }
        return l;
    }

    // ---------------------------------------------------------------------------------------------- C functions

    private static final Map<String, Object> LOOKUPS = new ConcurrentHashMap<>();

    private static Object lookup(String lib) {
        return LOOKUPS.computeIfAbsent(lib, l -> {
            if (l.equals("c") || l.equals("libc") || l.isEmpty()) return call(linker(), "defaultLookup");
            Object global = call(c("Arena"), "global");
            List<String> tries = new ArrayList<>(List.of(l));
            if (!l.contains(".") && !l.contains("/") && !l.contains("\\")) {
                tries.addAll(List.of("lib" + l + ".so", "lib" + l + ".so.6", "lib" + l + ".so.1", "lib" + l + ".dylib", l + ".dll"));
            }
            for (String name : tries) {
                try {
                    return call(c("SymbolLookup"), "libraryLookup", name, global);
                } catch (RuntimeException ignored) {
                    // try the next spelling
                }
            }
            throw RbisException.of("NativeError", "Can't load the library \"" + l + "\" (tried " + String.join(", ", tries) + ").").error
                    .hint("Give its file name (\"libm.so.6\") or a full path, or \"c\" for the C library.").raise();
        });
    }

    /** extern "lib" fn name(params): ret, ready to call. */
    public static RCallable extern(Interpreter in, String lib, String name, List<String> paramTypes, List<String> paramNames, String ret) {
        Object lk = lookup(lib);
        Optional<?> sym = (Optional<?>) call(lk, "find", name);
        if (sym.isEmpty()) {
            throw RbisException.of("NativeError", "\"" + name + "\" isn't in " + (lib.equals("c") ? "the C library" : "\"" + lib + "\"") + ".");
        }
        List<CType> ps = new ArrayList<>();
        for (String p : paramTypes) {
            CType t = type(p);
            if (t == null) throw RbisException.type(name + "(): a parameter can't be void.");
            ps.add(t);
        }
        CType rt = ret == null ? null : type(ret);
        Class<?> ml = c("MemoryLayout");
        Object args = Array.newInstance(ml, ps.size());
        for (int i = 0; i < ps.size(); i++) Array.set(args, i, layout(ps.get(i), false));
        Object fd = rt == null ? call(c("FunctionDescriptor"), "ofVoid", args) : call(c("FunctionDescriptor"), "of", layout(rt, false), args);
        Object opts = Array.newInstance(c("Linker$Option"), 0);
        MethodHandle mh = (MethodHandle) call(linker(), "downcallHandle", sym.get(), fd, opts);
        return new NativeFn(name, a -> {
            if (!in.inUnsafe()) {
                throw RbisException.of("UnsafeError", name + "() is C code, so it's called inside unsafe { }.").error
                        .hint("unsafe { let pid = " + name + "(" + String.join(", ", paramNames) + ") }").raise();
            }
            Caps.nativeCode(name + "()");
            if (a.size() != ps.size()) {
                throw RbisException.type(name + "() takes " + ps.size() + " argument" + (ps.size() == 1 ? "" : "s") + " ("
                        + String.join(", ", paramNames) + "), not " + a.size() + ".");
            }
            Object arena = call(c("Arena"), "ofConfined");
            try {
                Object[] cargs = new Object[ps.size()];
                for (int i = 0; i < ps.size(); i++) cargs[i] = toC(a.get(i), ps.get(i), arena);
                Object raw = Gil.blocking(() -> {
                    try {
                        return mh.invokeWithArguments(cargs);
                    } catch (RuntimeException e) {
                        throw e;
                    } catch (Throwable t) {
                        throw new IllegalStateException(t);
                    }
                });
                return fromC(raw, rt, ret);
            } finally {
                call(arena, "close");
            }
        });
    }

    // ---------------------------------------------------------------------------------------------- machine code

    private static final Map<String, MethodHandle> MACHINE = new ConcurrentHashMap<>();

    /** Can asm! run code here? Linux on x86-64, where rbis can map executable memory and knows the calling convention. */
    public static String machineCodeProblem() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (!arch.equals("amd64") && !arch.equals("x86_64")) return "asm! runs x86-64 code, and this computer is " + arch + ".";
        if (!os.contains("linux")) return "asm! runs code on Linux for now (this is " + System.getProperty("os.name") + ").";
        return null;
    }

    private static MethodHandle downcall(Object symbol, Object ret, Object... args) {
        Class<?> ml = c("MemoryLayout");
        Object arr = Array.newInstance(ml, args.length);
        for (int i = 0; i < args.length; i++) Array.set(arr, i, args[i]);
        Object fd = ret == null ? call(c("FunctionDescriptor"), "ofVoid", arr) : call(c("FunctionDescriptor"), "of", ret, arr);
        return (MethodHandle) call(linker(), "downcallHandle", symbol, fd, Array.newInstance(c("Linker$Option"), 0));
    }

    private static Object libc(String name) {
        Optional<?> sym = (Optional<?>) call(lookup("c"), "find", name);
        if (sym.isEmpty()) throw RbisException.of("NativeError", "The C library has no " + name + "().");
        return sym.get();
    }

    /**
     * Machine code as a function of six whole numbers returning one: mapped writable, filled, then switched to
     * executable (never both at once), and called like any C function. The same code is only mapped once.
     */
    static MethodHandle machineCode(byte[] code) {
        String key = java.util.HexFormat.of().formatHex(code);
        MethodHandle cached = MACHINE.get(key);
        if (cached != null) return cached;
        String problem = machineCodeProblem();
        if (problem != null) throw RbisException.of("UnsupportedError", problem + " asm.bytes(...) still shows the machine code.");
        Object L = field("ValueLayout", "JAVA_LONG"), I = field("ValueLayout", "JAVA_INT"), A = field("ValueLayout", "ADDRESS");
        long size = (code.length + 4095) / 4096 * 4096;
        try {
            MethodHandle mmap = downcall(libc("mmap"), A, A, L, I, I, I, L);
            MethodHandle mprotect = downcall(libc("mprotect"), I, A, L, I);
            Object nul = field("MemorySegment", "NULL");
            Object mem = mmap.invokeWithArguments(nul, size, 3 /* read, write */, 0x22 /* private, anonymous */, -1, 0L);
            long addr = (Long) call(mem, "address");
            if (addr == -1L || addr == 0L) throw RbisException.of("NativeError", "The system wouldn't give rbis memory for the code.");
            Object seg = call(mem, "reinterpret", size);
            Object b = field("ValueLayout", "JAVA_BYTE");
            for (int i = 0; i < code.length; i++) call(seg, "set", b, (long) i, code[i]);
            int rc = (Integer) mprotect.invokeWithArguments(mem, size, 5 /* read, execute */);
            if (rc != 0) {
                throw RbisException.of("NativeError", "The system wouldn't let rbis run the code (mprotect failed).").error
                        .hint("Some hardened systems forbid making memory executable; asm.bytes(...) still shows the machine code.").raise();
            }
            MethodHandle fn = downcall(call(c("MemorySegment"), "ofAddress", addr), L, L, L, L, L, L, L);
            MACHINE.put(key, fn);
            return fn;
        } catch (RbisException e) {
            throw e;
        } catch (Throwable t) {
            throw RbisException.of("NativeError", "Couldn't set the code up to run: " + t);
        }
    }

    static long runMachineCode(MethodHandle fn, long[] args) {
        Object[] six = new Object[6];
        for (int i = 0; i < 6; i++) six[i] = i < args.length ? args[i] : 0L;
        try {
            return (Long) fn.invokeWithArguments(six);
        } catch (Throwable t) {
            throw RbisException.of("NativeError", "The code failed: " + t);
        }
    }

    static long sizeOf(String type) {
        CType t = type(type);
        return t == null ? 1 : t.size();
    }

    /** mem: allocate, free, view and read native memory. */
    public static RModule module(Interpreter in) {
        RModule m = new RModule("mem", "native memory: alloc, free, view, string, bytes, cstring, size_of");
        m.fn("alloc", a -> { // mem.alloc(16) or mem.alloc(4, of: "i32")
            String of = a.named("of", null) == null ? "u8" : Values.str(a.named("of", null));
            Caps.nativeCode("mem.alloc");
            return alloc(a.integer(0) * (a.has("of") ? sizeOf(of) : 1), of);
        });
        m.fn("free", a -> {
            free(ptr(a.get(0)));
            return null;
        });
        m.fn("view", a -> {
            in.needUnsafe("mem.view");
            Caps.nativeCode("mem.view");
            view(ptr(a.get(0)), a.integer(1));
            return a.get(0);
        });
        m.fn("string", a -> {
            in.needUnsafe("mem.string");
            return string(ptr(a.get(0)));
        });
        m.fn("bytes", a -> {
            in.needUnsafe("mem.bytes");
            byte[] b = bytes(ptr(a.get(0)), a.integer(1));
            List<Object> out = new ArrayList<>();
            for (byte x : b) out.add((long) (x & 0xFF));
            return out;
        });
        m.fn("cstring", a -> {
            Caps.nativeCode("mem.cstring");
            return cstring(a.str(0));
        });
        m.fn("size_of", a -> sizeOf(a.get(0) instanceof Sym s ? s.name : Values.str(a.get(0))));
        m.fn("regions", a -> regions());
        return m;
    }

    private static RPointer ptr(Object v) {
        if (v instanceof RPointer p) return p;
        if (v instanceof RObject o && o.fields.get("ptr") instanceof RPointer p) return p;
        throw RbisException.type("Expected a pointer, got " + Values.typeName(v) + ".");
    }
}
