package xyz.etworks.rbiscript.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The assembler for code that runs with no operating system (rbis build): everything {@link Asm} does, without its
 * safety rules, plus what a kernel needs. That's memory operands ({@code qword ptr [rbp - 8]}), 8- and 16-bit
 * registers, push and pop, call, division, port I/O ({@code in}, {@code out}), {@code cli}, {@code sti}, {@code hlt},
 * {@code setCC}, {@code movzx}/{@code movsx}, and labels as absolute addresses ({@code mov rax, label}).
 */
public final class BareAsm {
    private BareAsm() {
    }

    static final String[] R16 = {"ax", "cx", "dx", "bx", "sp", "bp", "si", "di", "r8w", "r9w", "r10w", "r11w", "r12w", "r13w", "r14w", "r15w"};
    static final String[] R8 = {"al", "cl", "dl", "bl", "spl", "bpl", "sil", "dil", "r8b", "r9b", "r10b", "r11b", "r12b", "r13b", "r14b", "r15b"};

    /** A register of any size: number and width in bytes. */
    record R(int n, int size) {
    }

    /** A memory operand: [base + disp], with an operand size (0 when not given). */
    record M(int base, long disp, int size) {
    }

    static R reg(String s) {
        String t = s.strip().toLowerCase(Locale.ROOT);
        for (int i = 0; i < 16; i++) {
            if (Asm.R64[i].equals(t)) return new R(i, 8);
            if (Asm.R32[i].equals(t)) return new R(i, 4);
            if (R16[i].equals(t)) return new R(i, 2);
            if (R8[i].equals(t)) return new R(i, 1);
        }
        return null;
    }

    static M mem(String s, int line, String text) {
        String t = s.strip().toLowerCase(Locale.ROOT);
        int size = 0;
        for (String[] k : new String[][]{{"byte", "1"}, {"word", "2"}, {"dword", "4"}, {"qword", "8"}}) {
            if (t.startsWith(k[0] + " ")) {
                size = Integer.parseInt(k[1]);
                t = t.substring(k[0].length()).strip();
                if (t.startsWith("ptr")) t = t.substring(3).strip();
            }
        }
        if (!t.startsWith("[") || !t.endsWith("]")) return null;
        String inside = t.substring(1, t.length() - 1).replace(" ", "");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([a-z0-9]+)([+-](?:0x[0-9a-f]+|\\d+))?").matcher(inside);
        if (!m.matches()) throw Asm.err(line, text, "rbis's assembler takes [register], [register + n] or [register - n] here.", null);
        Asm.Reg base = Asm.reg(m.group(1));
        if (base == null || !base.wide()) throw Asm.err(line, text, "an address needs a 64-bit register: [rax + 8].", null);
        long disp = 0;
        if (m.group(2) != null) {
            String d = m.group(2);
            Long v = Asm.imm(d.substring(1));
            disp = d.startsWith("-") ? -v : v;
        }
        return new M(base.n(), disp, size);
    }

    /** REX for a register (reg field) and a memory base (rm field); forced for spl/bpl/sil/dil as bytes. */
    private static void rex(Asm.Out o, boolean w, int reg, int base, boolean byteReg) {
        int r = 0x40 | (w ? 8 : 0) | ((reg & 8) != 0 ? 4 : 0) | ((base & 8) != 0 ? 1 : 0);
        if (r != 0x40 || byteReg && reg >= 4 && reg <= 7) o.u8(r);
    }

    /** ModRM (+SIB, + displacement) for reg and [base + disp]. */
    private static void modrmMem(Asm.Out o, int reg, M m) {
        int b = m.base() & 7;
        int mod = m.disp() == 0 && b != 5 ? 0 : Asm.fits8(m.disp()) ? 1 : 2;
        o.u8((mod << 6) | ((reg & 7) << 3) | b);
        if (b == 4) o.u8(0x24); // rsp/r12 as a base need a SIB byte
        if (mod == 1) o.u8((int) m.disp());
        else if (mod == 2) o.u32(m.disp());
    }

    private static void memOp(Asm.Out o, int prefix66, boolean w, int[] opcode, int reg, M m, boolean byteReg) {
        if (prefix66 != 0) o.u8(0x66);
        rex(o, w, reg, m.base(), byteReg);
        for (int b : opcode) o.u8(b);
        modrmMem(o, reg, m);
    }

    /** Which jumps need the long form; everything else gets the 2-byte short one. */
    static final class Jumps {
        int next;
        final Set<Integer> longOnes = new java.util.HashSet<>();
    }

    /** One line, if it's one of the bare-metal forms; false to let Asm handle it. */
    static boolean one(Asm.Out o, int line, String text, Set<String> labels, Map<String, Long> absolute, List<Object[]> absFixups, Jumps jumps) {
        String t = text.strip();
        int sp = t.indexOf(' ');
        String op = (sp < 0 ? t : t.substring(0, sp)).toLowerCase(Locale.ROOT);
        String rest = sp < 0 ? "" : t.substring(sp + 1).strip();
        String[] ops = rest.isEmpty() ? new String[0] : rest.split(",");
        for (int i = 0; i < ops.length; i++) ops[i] = ops[i].strip();
        switch (op) {
            case "jmp" -> {
                if (ops.length == 1 && Asm.reg(ops[0]) != null) return false;
                jump(o, line, text, ops, labels, -1, jumps);
            }
            case "cli" -> o.u8(0xFA);
            case "sti" -> o.u8(0xFB);
            case "hlt" -> o.u8(0xF4);
            case "cqo" -> {
                o.u8(0x48);
                o.u8(0x99);
            }
            case "leave" -> o.u8(0xC9);
            case "iretq" -> {
                o.u8(0x48);
                o.u8(0xCF);
            }
            case "int3" -> o.u8(0xCC);
            case "swapgs" -> {
                o.u8(0x0F);
                o.u8(0x01);
                o.u8(0xF8);
            }
            case "sysretq" -> { // back to 64-bit ring 3 code: rip from rcx, rflags from r11
                o.u8(0x48);
                o.u8(0x0F);
                o.u8(0x07);
            }
            case "ltr" -> { // ltr ax: load the task register with a TSS selector
                Asm.need(line, text, ops, 1);
                R r = reg(ops[0]);
                if (r == null || r.size() != 2) throw Asm.err(line, text, "ltr takes a 16-bit register holding the TSS selector: ltr ax.", null);
                if (r.n() >= 8) o.u8(0x41);
                o.u8(0x0F);
                o.u8(0x00);
                o.u8(0xD8 | (r.n() & 7));
            }
            case "syscall" -> {
                o.u8(0x0F);
                o.u8(0x05);
            }
            case "int" -> {
                Asm.need(line, text, ops, 1);
                o.u8(0xCD);
                o.u8((int) Asm.number(line, text, ops[0]));
            }
            case "push", "pop" -> {
                if (op.equals("push") && ops.length == 1 && Asm.reg(ops[0]) == null) { // push 5: sign-extended to 64 bits
                long v = Asm.number(line, text, ops[0]);
                if (Asm.fits8(v)) {
                    o.u8(0x6A);
                    o.u8((int) v);
                } else if (Asm.fits32(v)) {
                    o.u8(0x68);
                    o.u32(v);
                } else throw Asm.err(line, text, "push takes a number that fits in 32 bits.", null);
                return true;
                }
                Asm.Reg r = Asm.reg(ops.length == 1 ? ops[0] : "");
                if (r == null || !r.wide()) throw Asm.err(line, text, op + " takes a 64-bit register.", null);
                if (r.n() >= 8) o.u8(0x41);
                o.u8((op.equals("push") ? 0x50 : 0x58) + (r.n() & 7));
            }
            case "cld" -> o.u8(0xFC);
            case "std" -> o.u8(0xFD);
            case "rdmsr" -> {
                o.u8(0x0F);
                o.u8(0x32);
            }
            case "wrmsr" -> {
                o.u8(0x0F);
                o.u8(0x30);
            }
            case "call" -> {
                Asm.need(line, text, ops, 1);
                Asm.Reg r = Asm.reg(ops[0]);
                if (r != null) { // call rax
                    if (r.n() >= 8) o.u8(0x41);
                    o.u8(0xFF);
                    o.u8(0xD0 | (r.n() & 7));
                } else {
                    String label = ops[0].toLowerCase(Locale.ROOT);
                    if (!labels.contains(label)) throw Asm.err(line, text, "there's no function or label called " + label + ".", null);
                    o.u8(0xE8);
                    o.fixups.add(new Object[]{o.pos(), label, line, text});
                    o.u32(0);
                }
            }
            case "idiv", "div", "mul" -> {
                Asm.need(line, text, ops, 1);
                Asm.Reg r = Asm.dest(line, text, Asm.reg(ops[0]));
                Asm.digit(o, 0xF7, op.equals("idiv") ? 7 : op.equals("div") ? 6 : 4, r);
            }
            case "in" -> { // in al/ax/eax, dx | in al, imm8
                Asm.need(line, text, ops, 2);
                R a = reg(ops[0]);
                if (a == null || a.n() != 0) throw Asm.err(line, text, "in reads into al, ax or eax.", null);
                if (a.size() == 2) o.u8(0x66);
                if (ops[1].equalsIgnoreCase("dx")) {
                    o.u8(a.size() == 1 ? 0xEC : 0xED);
                } else {
                    o.u8(a.size() == 1 ? 0xE4 : 0xE5);
                    o.u8((int) Asm.number(line, text, ops[1]));
                }
            }
            case "out" -> { // out dx, al/ax/eax | out imm8, al
                Asm.need(line, text, ops, 2);
                R a = reg(ops[1]);
                if (a == null || a.n() != 0) throw Asm.err(line, text, "out writes from al, ax or eax.", null);
                if (a.size() == 2) o.u8(0x66);
                if (ops[0].equalsIgnoreCase("dx")) {
                    o.u8(a.size() == 1 ? 0xEE : 0xEF);
                } else {
                    o.u8(a.size() == 1 ? 0xE6 : 0xE7);
                    o.u8((int) Asm.number(line, text, ops[0]));
                }
            }
            case "movzx", "movsx" -> {
                Asm.need(line, text, ops, 2);
                R d = reg(ops[0]);
                if (d == null || d.size() < 4) throw Asm.err(line, text, op + " writes a 32- or 64-bit register.", null);
                boolean w = d.size() == 8;
                M m = mem(ops[1], line, text);
                R s = m == null ? reg(ops[1]) : null;
                int size = m != null ? m.size() : s != null ? s.size() : 0;
                if (size != 1 && size != 2) throw Asm.err(line, text, op + " reads a byte or word (byte ptr [...], al, ax).", null);
                int opc = (op.equals("movzx") ? 0xB6 : 0xBE) + (size == 2 ? 1 : 0);
                if (m != null) {
                    memOp(o, 0, w, new int[]{0x0F, opc}, d.n(), m, false);
                } else {
                    int r = 0x40 | (w ? 8 : 0) | ((d.n() & 8) != 0 ? 4 : 0) | ((s.n() & 8) != 0 ? 1 : 0);
                    if (r != 0x40 || size == 1 && s.n() >= 4 && s.n() <= 7) o.u8(r);
                    o.u8(0x0F);
                    o.u8(opc);
                    Asm.modrm(o, d.n(), s.n());
                }
            }
            case "movsxd" -> {
                Asm.need(line, text, ops, 2);
                R d = reg(ops[0]);
                R s32 = reg(ops[1]);
                if (d != null && d.size() == 8 && s32 != null && s32.size() == 4) { // movsxd rax, eax
                    Asm.rex(o, true, d.n(), s32.n(), false);
                    o.u8(0x63);
                    Asm.modrm(o, d.n(), s32.n());
                    return true;
                }
                M m = mem(ops[1], line, text);
                if (d == null || d.size() != 8 || m == null) throw Asm.err(line, text, "movsxd reads a dword from memory into a 64-bit register.", null);
                memOp(o, 0, true, new int[]{0x63}, d.n(), m, false);
            }
            case "lea" -> {
                Asm.need(line, text, ops, 2);
                R d = reg(ops[0]);
                M m = mem(ops[1], line, text);
                if (d == null || d.size() != 8 || m == null) throw Asm.err(line, text, "lea takes a 64-bit register and [register + n].", null);
                memOp(o, 0, true, new int[]{0x8D}, d.n(), m, false);
            }
            case "lidt", "lgdt", "invlpg" -> {
                Asm.need(line, text, ops, 1);
                M m = mem(ops[0], line, text);
                if (m == null) throw Asm.err(line, text, op + " takes a memory operand: " + op + " [rax].", null);
                memOp(o, 0, false, new int[]{0x0F, 0x01}, op.equals("lidt") ? 3 : op.equals("lgdt") ? 2 : 7, m, false);
            }
            case "mov" -> {
                Asm.need(line, text, ops, 2);
                M dm = mem(ops[0], line, text), sm = mem(ops[1], line, text);
                if (dm != null) { // store
                    R s = reg(ops[1]);
                    if (s != null) {
                        int size = s.size();
                        if (dm.size() != 0 && dm.size() != size) throw Asm.err(line, text, "the register and the memory size don't match.", null);
                        memOp(o, size == 2 ? 1 : 0, size == 8, new int[]{size == 1 ? 0x88 : 0x89}, s.n(), dm, size == 1);
                    } else {
                        long v = Asm.number(line, text, ops[1]);
                        int size = dm.size();
                        if (size == 0) throw Asm.err(line, text, "say how big the store is: mov qword ptr [rax], 1.", null);
                        memOp(o, size == 2 ? 1 : 0, size == 8, new int[]{size == 1 ? 0xC6 : 0xC7}, 0, dm, false);
                        if (size == 1) o.u8((int) v);
                        else if (size == 2) {
                            o.u8((int) v);
                            o.u8((int) (v >> 8));
                        } else o.u32(v);
                    }
                    return true;
                }
                if (sm != null) { // load
                    R d = reg(ops[0]);
                    if (d == null) throw Asm.err(line, text, "a load goes into a register.", null);
                    int size = d.size();
                    if (sm.size() != 0 && sm.size() != size) throw Asm.err(line, text, "the register and the memory size don't match.", null);
                    memOp(o, size == 2 ? 1 : 0, size == 8, new int[]{size == 1 ? 0x8A : 0x8B}, d.n(), sm, size == 1);
                    return true;
                }
                int cr = control(ops[1]), crTo = control(ops[0]);
                if (cr >= 0 || crTo >= 0) { // mov rax, cr2 / mov cr3, rax
                    Asm.Reg g = Asm.reg(cr >= 0 ? ops[0] : ops[1]);
                    if (g == null || !g.wide()) throw Asm.err(line, text, "control registers move to and from 64-bit registers.", null);
                    int c = cr >= 0 ? cr : crTo;
                    int rex = 0x40 | ((c & 8) != 0 ? 4 : 0) | ((g.n() & 8) != 0 ? 1 : 0);
                    if (rex != 0x40) o.u8(rex);
                    o.u8(0x0F);
                    o.u8(cr >= 0 ? 0x20 : 0x22);
                    o.u8(0xC0 | ((c & 7) << 3) | (g.n() & 7));
                    return true;
                }
                String label = ops[1].toLowerCase(Locale.ROOT);
                Asm.Reg d = Asm.reg(ops[0]);
                if (d != null && d.wide() && (labels.contains(label) || absolute.containsKey(label))) { // mov rax, label: its address
                    Asm.rex(o, true, 0, d.n(), false);
                    o.u8(0xB8 + (d.n() & 7));
                    absFixups.add(new Object[]{o.pos(), label, line, text});
                    o.u64(0);
                    return true;
                }
                R d8 = reg(ops[0]), s8 = reg(ops[1]);
                if (d8 != null && s8 != null && (d8.size() <= 2 || s8.size() <= 2)) { // mov al, cl / mov ax, cx
                    if (d8.size() != s8.size()) throw Asm.err(line, text, "both registers must be the same size.", null);
                    if (d8.size() == 2) o.u8(0x66);
                    int r = 0x40 | ((s8.n() & 8) != 0 ? 4 : 0) | ((d8.n() & 8) != 0 ? 1 : 0);
                    boolean force = d8.size() == 1 && (d8.n() >= 4 && d8.n() <= 7 || s8.n() >= 4 && s8.n() <= 7);
                    if (r != 0x40 || force) o.u8(r);
                    o.u8(d8.size() == 1 ? 0x88 : 0x89);
                    Asm.modrm(o, s8.n(), d8.n());
                    return true;
                }
                if (d8 != null && d8.size() <= 2 && s8 == null) { // mov al, 5
                    long v = Asm.number(line, text, ops[1]);
                    if (d8.size() == 2) o.u8(0x66);
                    int r = 0x40 | ((d8.n() & 8) != 0 ? 1 : 0);
                    if (r != 0x40 || d8.size() == 1 && d8.n() >= 4 && d8.n() <= 7) o.u8(r);
                    o.u8((d8.size() == 1 ? 0xB0 : 0xB8) + (d8.n() & 7));
                    o.u8((int) v);
                    if (d8.size() == 2) o.u8((int) (v >> 8));
                    return true;
                }
                return false; // a register move Asm knows
            }
            default -> {
                if (op.startsWith("j") && Asm.CC.containsKey(op.substring(1))) {
                    jump(o, line, text, ops, labels, Asm.CC.get(op.substring(1)), jumps);
                    return true;
                }
                if (op.startsWith("set") && Asm.CC.containsKey(op.substring(3))) { // sete al
                    Asm.need(line, text, ops, 1);
                    R d = reg(ops[0]);
                    if (d == null || d.size() != 1) throw Asm.err(line, text, op + " writes a byte register (al).", null);
                    int r = 0x40 | ((d.n() & 8) != 0 ? 1 : 0);
                    if (r != 0x40 || d.n() >= 4 && d.n() <= 7) o.u8(r);
                    o.u8(0x0F);
                    o.u8(0x90 + Asm.CC.get(op.substring(3)));
                    Asm.modrm(o, 0, d.n());
                    return true;
                }
                if (Asm.ALU.containsKey(op) && ops.length == 2 && (mem(ops[0], line, text) != null || mem(ops[1], line, text) != null)) {
                    throw Asm.err(line, text, "load into a register first: mov rcx, [rax]; " + op + " rdx, rcx.", null);
                }
                return false;
            }
        }
        return true;
    }

    /**
     * A jump to a label: short (EB / 7x, one byte of distance) unless an earlier round found it too far, then long
     * (E9 / 0F 8x, four bytes). Same choice GNU as makes.
     */
    private static void jump(Asm.Out o, int line, String text, String[] ops, Set<String> labels, int cc, Jumps jumps) {
        Asm.need(line, text, ops, 1);
        String label = ops[0].toLowerCase(Locale.ROOT);
        if (!labels.contains(label)) throw Asm.err(line, text, "there's no label called " + label + ".", "Labels are written name: on their own.");
        int index = jumps.next++;
        if (jumps.longOnes.contains(index)) {
            if (cc < 0) o.u8(0xE9);
            else {
                o.u8(0x0F);
                o.u8(0x80 + cc);
            }
            o.fixups.add(new Object[]{o.pos(), label, line, text});
            o.u32(0);
        } else {
            o.u8(cc < 0 ? 0xEB : 0x70 + cc);
            o.fixups.add(new Object[]{o.pos(), label, line, text, index});
            o.u8(0);
        }
    }

    static int control(String s) {
        String t = s.strip().toLowerCase(Locale.ROOT);
        return t.matches("cr[0-48]") ? Integer.parseInt(t.substring(2)) : -1;
    }

    /** What assembling a program gives: its bytes and where each label landed. */
    public record Program(byte[] code, Map<String, Integer> labels) {
    }

    /**
     * Assembles a whole program placed at {@code base}. {@code data} holds the absolute addresses of labels outside
     * the code (strings, globals); {@code mov rax, label} puts any label's address in a register.
     */
    public static Program assemble(String source, long base, Map<String, Long> data) {
        Asm.BARE.set(true);
        try {
            List<String[]> lines = new ArrayList<>();
            String[] raw = source.split("\n", -1);
            for (int ln = 0; ln < raw.length; ln++) {
                String line = raw[ln];
                int c = line.indexOf("//");
                if (c >= 0) line = line.substring(0, c);
                if (line.strip().startsWith(".")) {
                    String d = line.strip();
                    if (d.startsWith(".balign ")) { // .balign 16, 0xcc: pad to a boundary with that byte
                        lines.add(new String[]{String.valueOf(ln + 1), d});
                        continue;
                    }
                    // .byte 0x0f, 0x05 writes bytes as they are; like an instruction, more may follow it after a ;
                    if (!d.startsWith(".byte ") && !d.matches("^\\.[A-Za-z_.$][A-Za-z0-9_.$]*:.*")) continue; // directives (.text, .set ...) are for other assemblers
                }
                for (String part : line.split(";")) {
                    String t = part.strip();
                    while (t.matches("^[A-Za-z_.$][A-Za-z0-9_.$]*:.*")) {
                        int k = t.indexOf(':');
                        lines.add(new String[]{String.valueOf(ln + 1), t.substring(0, k + 1)});
                        t = t.substring(k + 1).strip();
                    }
                    if (!t.isEmpty()) lines.add(new String[]{String.valueOf(ln + 1), t});
                }
            }
            Set<String> names = new LinkedHashSet<>();
            for (String[] l : lines) if (l[1].endsWith(":")) {
                String name = l[1].substring(0, l[1].length() - 1).toLowerCase(Locale.ROOT);
                if (!names.add(name)) throw Asm.err(Integer.parseInt(l[0]), l[1], "the label " + name + " is used twice.", null);
            }
            Map<String, Long> absolute = new HashMap<>();
            for (var e : data.entrySet()) absolute.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue());
            Jumps jumps = new Jumps();
            while (true) { // start with every jump short; lengthen the ones that don't reach, until nothing changes
                jumps.next = 0;
                Asm.Out o = new Asm.Out();
                List<Object[]> absFixups = new ArrayList<>();
                Set<Integer> written = new LinkedHashSet<>();
                for (String[] l : lines) {
                    int line = Integer.parseInt(l[0]);
                    String text = l[1];
                    if (text.endsWith(":")) {
                        o.labels.put(text.substring(0, text.length() - 1).toLowerCase(Locale.ROOT), o.pos());
                        continue;
                    }
                    if (text.startsWith(".balign ")) {
                        String[] a = text.substring(8).split(",");
                        int to = (int) (long) Asm.imm(a[0].strip());
                        int fill = a.length > 1 ? (int) (long) Asm.imm(a[1].strip()) : 0x90;
                        while (o.pos() % to != 0) o.u8(fill);
                        continue;
                    }
                    if (text.startsWith(".byte ")) { // an instruction this assembler doesn't know, given as its bytes
                        for (String part : text.substring(6).split(",")) {
                            long v = Asm.number(line, text, part.strip());
                            if (v < -128 || v > 255) throw Asm.err(line, text, ".byte takes numbers from 0 to 255.", null);
                            o.u8((int) v);
                        }
                        continue;
                    }
                    if (!one(o, line, text, names, absolute, absFixups, jumps)) Asm.one(o, line, text, written, names);
                }
                byte[] code = o.b.toByteArray();
                boolean grew = false;
                for (Object[] f : o.fixups) {
                    Integer target = o.labels.get((String) f[1]);
                    if (target == null) throw Asm.err((Integer) f[2], (String) f[3], "there's no label called " + f[1] + ".", null);
                    int at = (Integer) f[0];
                    if (f.length > 4) { // a short jump
                        int rel = target - (at + 1);
                        if (!Asm.fits8(rel)) {
                            jumps.longOnes.add((Integer) f[4]);
                            grew = true;
                        }
                        code[at] = (byte) rel;
                    } else {
                        int rel = target - (at + 4);
                        for (int i = 0; i < 4; i++) code[at + i] = (byte) (rel >> (8 * i));
                    }
                }
                if (grew) continue;
                for (Object[] f : absFixups) {
                    String label = (String) f[1];
                    Integer local = o.labels.get(label);
                    long addr = local != null ? base + local : absolute.get(label);
                    int at = (Integer) f[0];
                    for (int i = 0; i < 8; i++) code[at + i] = (byte) (addr >> (8 * i));
                }
                return new Program(code, new HashMap<>(o.labels));
            }
        } finally {
            Asm.BARE.set(false);
        }
    }
}
