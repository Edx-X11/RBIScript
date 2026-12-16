package xyz.etworks.rbiscript.runtime;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A small x86-64 assembler for {@code asm!}: Intel syntax, registers and numbers only.
 *
 * <p>It's deliberately the part of x86-64 that can't hurt the program around it. There are no memory operands, so
 * code can't read or write memory it doesn't own. It can't touch {@code rsp} or {@code rbp}, and pushes and pops are
 * done for it, so the stack is always put back. Callee-saved registers it uses ({@code rbx}, {@code r12}-{@code r15},
 * and {@code rbx} for {@code cpuid}) are saved and restored automatically. Division isn't offered, because dividing by
 * zero would stop the whole program.
 *
 * <p>Instructions that only the kernel may run ({@code hlt}, {@code cli}, {@code in}, {@code out}...) are refused with
 * an explanation, because the CPU stops a program that tries them.
 *
 * <p>Arguments arrive in {@code rdi}, {@code rsi}, {@code rdx}, {@code rcx}, {@code r8} and {@code r9} (the System V
 * convention used on Linux), and the answer is whatever is in {@code rax} at the end.
 */
public final class Asm {
    private Asm() {
    }

    static final String[] R64 = {"rax", "rcx", "rdx", "rbx", "rsp", "rbp", "rsi", "rdi", "r8", "r9", "r10", "r11", "r12", "r13", "r14", "r15"};
    static final String[] R32 = {"eax", "ecx", "edx", "ebx", "esp", "ebp", "esi", "edi", "r8d", "r9d", "r10d", "r11d", "r12d", "r13d", "r14d", "r15d"};
    static final String[] ARGS = {"rdi", "rsi", "rdx", "rcx", "r8", "r9"};
    private static final Set<Integer> CALLEE_SAVED = Set.of(3, 12, 13, 14, 15); // rbx, r12-r15 (rbp is refused)

    static final Map<String, Integer> ALU = Map.of("add", 0, "or", 1, "adc", 2, "sbb", 3, "and", 4, "sub", 5, "xor", 6, "cmp", 7);
    private static final Map<String, Integer> SHIFT = Map.of("rol", 0, "ror", 1, "shl", 4, "sal", 4, "shr", 5, "sar", 7);
    static final Map<String, Integer> CC = new HashMap<>();

    static {
        String[][] names = {{"o"}, {"no"}, {"b", "c", "nae"}, {"ae", "nb", "nc"}, {"e", "z"}, {"ne", "nz"}, {"be", "na"}, {"a", "nbe"},
                {"s"}, {"ns"}, {"p", "pe"}, {"np", "po"}, {"l", "nge"}, {"ge", "nl"}, {"le", "ng"}, {"g", "nle"}};
        for (int i = 0; i < names.length; i++) for (String n : names[i]) CC.put(n, i);
    }

    /** Assembling for bare metal (rbis build): the safety rules for asm! in a running program don't apply. */
    static final ThreadLocal<Boolean> BARE = ThreadLocal.withInitial(() -> false);

    private static final Set<String> PRIVILEGED = Set.of("hlt", "cli", "sti", "in", "out", "ins", "outs", "lgdt", "lidt", "lldt",
            "ltr", "invlpg", "wrmsr", "rdmsr", "clts", "invd", "wbinvd", "lmsw", "swapgs", "sysret", "iret", "iretq", "mov cr",
            "int", "syscall", "sysenter", "ud2");

    /** A register operand: its number and whether it's the 64-bit name. */
    record Reg(int n, boolean wide) {
    }

    /** What assembling gives: the bytes, and which callee-saved registers the code writes (for the wrapper). */
    public record Result(byte[] code, Set<Integer> saved, int lines) {
    }

    static RbisException err(int line, String text, String msg, String hint) {
        RError e = RError.of("AsmError", "asm! line " + line + " (" + text.strip() + "): " + msg);
        if (hint != null) e.hint(hint);
        return e.raise();
    }

    static Reg reg(String s) {
        String t = s.strip().toLowerCase(Locale.ROOT);
        for (int i = 0; i < 16; i++) {
            if (R64[i].equals(t)) return new Reg(i, true);
            if (R32[i].equals(t)) return new Reg(i, false);
        }
        return null;
    }

    static Long imm(String s) {
        String t = s.strip().toLowerCase(Locale.ROOT).replace("_", "");
        boolean neg = t.startsWith("-");
        if (neg) t = t.substring(1);
        try {
            long v;
            if (t.startsWith("0x")) v = Long.parseUnsignedLong(t.substring(2), 16);
            else if (t.startsWith("0b")) v = Long.parseUnsignedLong(t.substring(2), 2);
            else if (t.endsWith("h") && t.matches("[0-9a-f]+h")) v = Long.parseUnsignedLong(t.substring(0, t.length() - 1), 16);
            else v = Long.parseLong(t);
            return neg ? -v : v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------------------------------------- encoding

    static final class Out {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        final Map<String, Integer> labels = new HashMap<>();
        final List<Object[]> fixups = new ArrayList<>(); // {position of rel32, label, line, text}

        void u8(int x) {
            b.write(x & 0xFF);
        }

        void u32(long x) {
            for (int i = 0; i < 4; i++) u8((int) (x >> (8 * i)));
        }

        void u64(long x) {
            for (int i = 0; i < 8; i++) u8((int) (x >> (8 * i)));
        }

        int pos() {
            return b.size();
        }
    }

    /** REX for (reg field, rm field): W for 64-bit, R and B for the high registers. */
    static void rex(Out o, boolean w, int reg, int rm, boolean force) {
        int r = 0x40 | (w ? 8 : 0) | ((reg & 8) != 0 ? 4 : 0) | ((rm & 8) != 0 ? 1 : 0);
        if (r != 0x40 || force) o.u8(r);
    }

    static void modrm(Out o, int reg, int rm) {
        o.u8(0xC0 | ((reg & 7) << 3) | (rm & 7));
    }

    /** op rm, reg (the MR forms: mov, add, sub, xor, cmp, test, xchg...). */
    static void mr(Out o, int opcode, Reg rm, Reg reg) {
        rex(o, rm.wide(), reg.n(), rm.n(), false);
        o.u8(opcode);
        modrm(o, reg.n(), rm.n());
    }

    /** prefix? 0F op reg, rm (the RM forms: imul, popcnt, lzcnt, tzcnt, cmov). */
    static void rm0f(Out o, int prefix, int op, Reg reg, Reg rm) {
        if (prefix != 0) o.u8(prefix);
        rex(o, reg.wide(), reg.n(), rm.n(), false);
        o.u8(0x0F);
        o.u8(op);
        modrm(o, reg.n(), rm.n());
    }

    /** op /digit on a register (inc, dec, not, neg, shifts, ALU with an immediate). */
    static void digit(Out o, int opcode, int digit, Reg r) {
        rex(o, r.wide(), 0, r.n(), false);
        o.u8(opcode);
        modrm(o, digit, r.n());
    }

    static boolean fits8(long v) {
        return v >= -128 && v <= 127;
    }

    static boolean fits32(long v) {
        return v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE;
    }

    /** Assembles Intel-syntax lines (separated by newlines or ;, comments after // or #). */
    public static Result assemble(String source) {
        Out o = new Out();
        Set<Integer> written = new LinkedHashSet<>();
        List<String[]> lines = new ArrayList<>(); // {line number, text}
        String[] raw = source.split("\n", -1);
        for (int ln = 0; ln < raw.length; ln++) {
            String line = raw[ln];
            int c = line.indexOf("//");
            if (c >= 0) line = line.substring(0, c);
            c = line.indexOf('#');
            if (c >= 0) line = line.substring(0, c);
            for (String part : line.split(";")) {
                String t = part.strip();
                while (t.matches("^[A-Za-z_.][A-Za-z0-9_.]*:.*")) { // labels, maybe with an instruction after
                    int k = t.indexOf(':');
                    lines.add(new String[]{String.valueOf(ln + 1), t.substring(0, k + 1)});
                    t = t.substring(k + 1).strip();
                }
                if (!t.isEmpty()) lines.add(new String[]{String.valueOf(ln + 1), t});
            }
        }
        // first pass only finds label names, so jumps to labels further down are allowed
        Set<String> names = new LinkedHashSet<>();
        for (String[] l : lines) if (l[1].endsWith(":")) {
            String name = l[1].substring(0, l[1].length() - 1).toLowerCase(Locale.ROOT);
            if (!names.add(name)) throw err(Integer.parseInt(l[0]), l[1], "the label " + name + " is used twice.", null);
        }
        int count = 0;
        for (String[] l : lines) {
            int line = Integer.parseInt(l[0]);
            String text = l[1];
            if (text.endsWith(":")) {
                o.labels.put(text.substring(0, text.length() - 1).toLowerCase(Locale.ROOT), o.pos());
                continue;
            }
            count++;
            one(o, line, text, written, names);
        }
        if (count == 0) throw err(1, source, "there are no instructions.", "For example: asm!(\"mov rax, rdi; add rax, rsi\", 2, 3)");
        o.u8(0xC3); // falls off the end: return
        byte[] code = o.b.toByteArray();
        for (Object[] f : o.fixups) {
            Integer target = o.labels.get((String) f[1]);
            if (target == null) throw err((Integer) f[2], (String) f[3], "there's no label called " + f[1] + ".", null);
            int at = (Integer) f[0];
            int rel = target - (at + 4);
            for (int i = 0; i < 4; i++) code[at + i] = (byte) (rel >> (8 * i));
        }
        Set<Integer> saved = new LinkedHashSet<>();
        for (int r : written) if (CALLEE_SAVED.contains(r)) saved.add(r);
        return new Result(code, saved, count);
    }

    static void one(Out o, int line, String text, Set<Integer> written, Set<String> labels) {
        String t = text.strip();
        int sp = t.indexOf(' ');
        String op = (sp < 0 ? t : t.substring(0, sp)).toLowerCase(Locale.ROOT);
        String rest = sp < 0 ? "" : t.substring(sp + 1).strip();
        boolean bare = BARE.get();
        if (rest.contains("[") && !bare) {
            throw err(line, text, "memory operands ([...]) aren't available.", "asm! works on registers and numbers, so it can't touch "
                    + "memory it doesn't own. Pass values in as arguments (rdi, rsi, rdx, rcx, r8, r9) and return them in rax.");
        }
        String[] ops = rest.isEmpty() ? new String[0] : rest.split(",");
        for (int i = 0; i < ops.length; i++) ops[i] = ops[i].strip();
        if (!bare && (op.equals("int") || op.equals("syscall") || op.equals("sysenter"))) {
            throw err(line, text, "system calls from asm! aren't allowed: they'd go around every check rbis makes.",
                    "Call the C library instead: extern \"c\" fn getpid(): i32, then unsafe { getpid() }.");
        }
        boolean control = op.equals("mov") && rest.toLowerCase(Locale.ROOT).matches(".*\\b(cr|dr)\\d.*");
        if (!bare && (PRIVILEGED.contains(op) || control)) {
            throw err(line, text, (control ? "moving to or from a control register" : op) + " is privileged: only the operating system's kernel may do it.",
                    "A program running on an operating system is stopped by the CPU if it tries. It's the kind of instruction "
                            + "a kernel or bootloader written in RBIScript would need a native target for.");
        }
        if (!bare && (op.equals("push") || op.equals("pop"))) {
            throw err(line, text, "push and pop aren't available: asm! looks after the stack itself.",
                    "Registers it changes that must be kept (rbx, r12-r15) are saved and put back for you.");
        }
        if (!bare && (op.equals("div") || op.equals("idiv"))) {
            throw err(line, text, op + " isn't available: dividing by zero would stop the whole program.",
                    "Divide in RBIScript, or use shifts (shr) for powers of two.");
        }
        Reg[] regs = new Reg[ops.length];
        for (int i = 0; i < ops.length; i++) {
            regs[i] = reg(ops[i]);
            if (!bare && regs[i] != null && (regs[i].n() == 4 || regs[i].n() == 5)) {
                throw err(line, text, ops[i] + " belongs to the stack, which asm! looks after.", "Use rax, rcx, rdx, rbx, rsi, rdi or r8-r15.");
            }
        }
        // the first register operand is the one written (except cmp, test and the jumps)
        if (regs.length > 0 && regs[0] != null && !op.equals("cmp") && !op.equals("test")) written.add(regs[0].n());
        if (op.equals("xchg") && regs.length > 1 && regs[1] != null) written.add(regs[1].n());
        switch (op) {
            case "nop" -> o.u8(0x90);
            case "ret" -> o.u8(0xC3); // jumps straight out (the wrapper restores saved registers on its own path)
            case "cpuid" -> {
                written.add(3); // cpuid writes rbx
                o.u8(0x0F);
                o.u8(0xA2);
            }
            case "rdtsc" -> {
                o.u8(0x0F);
                o.u8(0x31);
            }
            case "pause" -> {
                o.u8(0xF3);
                o.u8(0x90);
            }
            case "mov" -> {
                need(line, text, ops, 2);
                Reg d = dest(line, text, regs[0]);
                if (regs[1] != null) {
                    same(line, text, d, regs[1]);
                    mr(o, 0x89, d, regs[1]);
                } else {
                    long v = number(line, text, ops[1]);
                    if (d.wide() && !fits32(v)) { // mov r64, imm64
                        rex(o, true, 0, d.n(), false);
                        o.u8(0xB8 + (d.n() & 7));
                        o.u64(v);
                    } else if (d.wide()) { // sign-extended imm32
                        digit(o, 0xC7, 0, d);
                        o.u32(v);
                    } else {
                        rex(o, false, 0, d.n(), false);
                        o.u8(0xB8 + (d.n() & 7));
                        o.u32(v);
                    }
                }
            }
            case "add", "or", "adc", "sbb", "and", "sub", "xor", "cmp" -> {
                need(line, text, ops, 2);
                Reg d = dest(line, text, regs[0]);
                int code = ALU.get(op);
                if (regs[1] != null) {
                    same(line, text, d, regs[1]);
                    mr(o, (code << 3) | 1, d, regs[1]);
                } else {
                    long v = number(line, text, ops[1]);
                    if (fits8(v)) {
                        digit(o, 0x83, code, d);
                        o.u8((int) v);
                    } else {
                        if (!fits32(v)) throw err(line, text, ops[1] + " doesn't fit in 32 bits here.", "Put it in a register with mov first.");
                        if (d.n() == 0) { // the short form for rax/eax
                            rex(o, d.wide(), 0, 0, false);
                            o.u8((code << 3) | 5);
                        } else {
                            digit(o, 0x81, code, d);
                        }
                        o.u32(v);
                    }
                }
            }
            case "test" -> {
                need(line, text, ops, 2);
                Reg d = dest(line, text, regs[0]);
                if (regs[1] != null) {
                    same(line, text, d, regs[1]);
                    mr(o, 0x85, d, regs[1]);
                } else {
                    digit(o, 0xF7, 0, d);
                    o.u32(number(line, text, ops[1]));
                }
            }
            case "xchg" -> {
                need(line, text, ops, 2);
                Reg d = dest(line, text, regs[0]), s = dest(line, text, regs[1]);
                same(line, text, d, s);
                if (d.n() == 0 || s.n() == 0) { // xchg with rax: 90+r
                    Reg other = d.n() == 0 ? s : d;
                    rex(o, d.wide(), 0, other.n(), false);
                    o.u8(0x90 + (other.n() & 7));
                } else {
                    mr(o, 0x87, d, s);
                }
            }
            case "imul" -> {
                if (ops.length == 2) {
                    Reg d = dest(line, text, regs[0]), s = dest(line, text, regs[1]);
                    same(line, text, d, s);
                    rm0f(o, 0, 0xAF, d, s);
                } else {
                    need(line, text, ops, 3);
                    Reg d = dest(line, text, regs[0]), s = dest(line, text, regs[1]);
                    same(line, text, d, s);
                    long v = number(line, text, ops[2]);
                    rex(o, d.wide(), d.n(), s.n(), false);
                    if (fits8(v)) {
                        o.u8(0x6B);
                        modrm(o, d.n(), s.n());
                        o.u8((int) v);
                    } else {
                        o.u8(0x69);
                        modrm(o, d.n(), s.n());
                        o.u32(v);
                    }
                }
            }
            case "popcnt", "lzcnt", "tzcnt" -> {
                need(line, text, ops, 2);
                Reg d = dest(line, text, regs[0]), s = dest(line, text, regs[1]);
                same(line, text, d, s);
                rm0f(o, 0xF3, op.equals("popcnt") ? 0xB8 : op.equals("lzcnt") ? 0xBD : 0xBC, d, s);
            }
            case "inc", "dec", "not", "neg" -> {
                need(line, text, ops, 1);
                Reg d = dest(line, text, regs[0]);
                switch (op) {
                    case "inc" -> digit(o, 0xFF, 0, d);
                    case "dec" -> digit(o, 0xFF, 1, d);
                    case "not" -> digit(o, 0xF7, 2, d);
                    default -> digit(o, 0xF7, 3, d);
                }
            }
            case "bswap" -> {
                need(line, text, ops, 1);
                Reg d = dest(line, text, regs[0]);
                rex(o, d.wide(), 0, d.n(), false);
                o.u8(0x0F);
                o.u8(0xC8 + (d.n() & 7));
            }
            case "rol", "ror", "shl", "sal", "shr", "sar" -> {
                need(line, text, ops, 2);
                Reg d = dest(line, text, regs[0]);
                if (ops[1].equalsIgnoreCase("cl")) {
                    digit(o, 0xD3, SHIFT.get(op), d);
                } else {
                    long v = number(line, text, ops[1]);
                    if (v < 0 || v > 63) throw err(line, text, "a shift count is 0 to 63.", null);
                    if (v == 1) {
                        digit(o, 0xD1, SHIFT.get(op), d);
                    } else {
                        digit(o, 0xC1, SHIFT.get(op), d);
                        o.u8((int) v);
                    }
                }
            }
            case "jmp" -> jump(o, line, text, ops, labels, -1);
            default -> {
                if (op.startsWith("j") && CC.containsKey(op.substring(1))) {
                    jump(o, line, text, ops, labels, CC.get(op.substring(1)));
                } else if (op.startsWith("cmov") && CC.containsKey(op.substring(4))) {
                    need(line, text, ops, 2);
                    Reg d = dest(line, text, regs[0]), s = dest(line, text, regs[1]);
                    same(line, text, d, s);
                    rm0f(o, 0, 0x40 + CC.get(op.substring(4)), d, s);
                } else {
                    throw err(line, text, "rbis's assembler doesn't know " + op + ".",
                            "It knows mov, add, sub, and, or, xor, adc, sbb, cmp, test, xchg, imul, inc, dec, neg, not, shl, shr, sar, "
                                    + "rol, ror, bswap, popcnt, lzcnt, tzcnt, cmovCC, jmp, jCC, cpuid, rdtsc, pause, nop and ret.");
                }
            }
        }
    }

    private static void jump(Out o, int line, String text, String[] ops, Set<String> labels, int cc) {
        need(line, text, ops, 1);
        String label = ops[0].toLowerCase(Locale.ROOT);
        if (!labels.contains(label)) throw err(line, text, "there's no label called " + label + ".", "Labels are written name: on their own.");
        if (cc < 0) {
            o.u8(0xE9);
        } else {
            o.u8(0x0F);
            o.u8(0x80 + cc);
        }
        o.fixups.add(new Object[]{o.pos(), label, line, text});
        o.u32(0);
    }

    static void need(int line, String text, String[] ops, int n) {
        if (ops.length != n) throw err(line, text, "this takes " + n + " operand" + (n == 1 ? "" : "s") + ", not " + ops.length + ".", null);
    }

    static Reg dest(int line, String text, Reg r) {
        if (r == null) throw err(line, text, "expected a register here (rax-r15 or eax-r15d).", null);
        return r;
    }

    static void same(int line, String text, Reg a, Reg b) {
        if (a.wide() != b.wide()) throw err(line, text, "both registers must be the same size (rax and rbx, or eax and ebx).", null);
    }

    static long number(int line, String text, String s) {
        Long v = imm(s);
        if (v == null) throw err(line, text, "'" + s + "' isn't a register or a number.", null);
        return v;
    }

    /** Wraps code so that the callee-saved registers it writes are kept: push, the code (its ret becomes a jump), pop, ret. */
    public static byte[] wrapped(Result r) {
        if (r.saved().isEmpty()) return r.code();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        List<Integer> saved = new ArrayList<>(r.saved());
        for (int n : saved) {
            if (n >= 8) b.write(0x41);
            b.write(0x50 + (n & 7));
        }
        // call the code as a function, so every ret inside it comes back here
        b.write(0xE8);
        int popsSize = 0;
        for (int n : saved) popsSize += n >= 8 ? 2 : 1;
        int rel = popsSize + 1;
        for (int i = 0; i < 4; i++) b.write((rel >> (8 * i)) & 0xFF);
        for (int i = saved.size() - 1; i >= 0; i--) {
            int n = saved.get(i);
            if (n >= 8) b.write(0x41);
            b.write(0x58 + (n & 7));
        }
        b.write(0xC3);
        b.writeBytes(r.code());
        return b.toByteArray();
    }
    // ---------------------------------------------------------------------------------------------- RBIScript side

    private static long arg(Object v, int i) {
        if (v instanceof Long l) return l;
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v instanceof RPointer p) return p.address();
        throw RbisException.type("asm! argument " + (i + 1) + " (" + ARGS[i] + ") must be a whole number, not " + Values.typeName(v) + ".");
    }

    /** asm!("code", args...): runs it, inside unsafe, with native code allowed. */
    static Object run(Interpreter in, CallArgs a) {
        String src = a.str(0);
        Result r = assemble(src);
        in.needUnsafe("asm!");
        Caps.nativeCode("asm!");
        if (a.size() - 1 > ARGS.length) throw RbisException.type("asm! takes up to 6 arguments (rdi, rsi, rdx, rcx, r8, r9), not " + (a.size() - 1) + ".");
        long[] args = new long[a.size() - 1];
        for (int i = 1; i < a.size(); i++) args[i - 1] = arg(a.get(i), i - 1);
        return Ffi.runMachineCode(Ffi.machineCode(wrapped(r)), args);
    }

    /** The asm module: compile once and call many times, or look at the machine code. */
    public static RModule module(Interpreter in) {
        RModule m = new RModule("asm", "x86-64 assembly: asm!(code, args...) inside unsafe, asm.fn, asm.bytes");
        m.fn("bytes", a -> { // the machine code, as numbers (works anywhere)
            List<Object> out = new ArrayList<>();
            for (byte b : wrapped(assemble(a.str(0)))) out.add((long) (b & 0xFF));
            return out;
        });
        m.fn("hex", a -> java.util.HexFormat.ofDelimiter(" ").formatHex(wrapped(assemble(a.str(0)))));
        m.fn("fn", a -> { // let popcount = asm.fn("popcnt rax, rdi"): assembled now, run inside unsafe later
            String src = a.str(0);
            Result r = assemble(src);
            String name = a.named("name", "asm") instanceof Object o ? Values.str(o) : "asm";
            return new NativeFn(name, b -> {
                in.needUnsafe(name + "() (assembly)");
                Caps.nativeCode(name + "()");
                long[] args = new long[b.size()];
                if (b.size() > ARGS.length) throw RbisException.type(name + "() takes up to 6 arguments.");
                for (int i = 0; i < b.size(); i++) args[i] = arg(b.get(i), i);
                return Ffi.runMachineCode(Ffi.machineCode(wrapped(r)), args);
            });
        });
        m.fn("supported", a -> Ffi.machineCodeProblem() == null);
        m.val("args", new ArrayList<Object>(List.of((Object[]) ARGS)));
        return m;
    }
}
