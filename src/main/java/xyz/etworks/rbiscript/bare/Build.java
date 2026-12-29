package xyz.etworks.rbiscript.bare;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Parser;
import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.lang.SyntaxError;
import xyz.etworks.rbiscript.runtime.BareAsm;
import xyz.etworks.rbiscript.runtime.RbisException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code rbis build}: turns a bare-metal RBIScript program into machine code with nothing underneath.
 *
 * <ul>
 *   <li>{@code --target limine} (the default): a 64-bit kernel ELF that the Limine bootloader starts, on UEFI or
 *       BIOS. It's placed at 0xffffffff80000000 and asks Limine for a framebuffer.</li>
 *   <li>{@code --target linux}: the same code as a tiny static Linux program, so a kernel's logic can be tried
 *       without rebooting anything. Text goes to standard output.</li>
 * </ul>
 * {@code --iso} also makes a bootable CD image with Limine (UEFI and BIOS), and {@code --sign key cert} gets it
 * ready for Secure Boot: the kernel and config are pinned by BLAKE2b hashes and Limine's EFI loader is signed.
 */
public final class Build {
    private Build() {
    }

    static final long LIMINE_BASE = 0xffffffff80000000L;
    static final long LINUX_BASE = 0x400000L;
    static final int PAGE = 0x1000;

    /** A finished program: the ELF and the assembly it came from. */
    public record Result(byte[] elf, String asm, long entry, int codeSize, long dataSize, Map<String, Long> data) {
    }

    public static Result build(Source src, String target) {
        Node.Block[] parsed = parse(src);
        Compiler c = new Compiler(target);
        String asm = c.compile(parsed[0], parsed[1], src.name(), src.path() == null ? null : src.path().toAbsolutePath().getParent());
        return link(c, asm, target);
    }

    private static Node.Block[] parse(Source src) {
        String prelude;
        try (InputStream in = Build.class.getResourceAsStream("/bare/prelude.rbis")) {
            prelude = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException | NullPointerException e) {
            throw new IllegalStateException("the bare-metal prelude is missing from rbis.jar");
        }
        return new Node.Block[]{Parser.parse(src), Parser.parse(new Source("<prelude>", null, prelude))};
    }

    // ============================================================================================== linking

    /** One piece of data: its label, bytes (null for zero-filled), size and alignment. */
    private record Item(String label, byte[] bytes, long size, int align) {
    }

    static Result link(Compiler c, String asm, String target) {
        boolean limine = target.equals("limine");
        long base = limine ? LIMINE_BASE : LINUX_BASE;
        List<Item> items = new ArrayList<>();
        if (limine) {
            items.add(new Item("limine_requests_start", u64s(0xf6b8f4b39de7d1aeL, 0xfab91a6940fcb9cfL, 0x785c6ed015d3e316L, 0x181e920a7852b9d9L), 32, 8));
            items.add(new Item("limine_base_revision", u64s(0xf9562b2d5c95a6c8L, 0x6a7b384944536bdcL, 3), 24, 8));
            items.add(new Item("limine_fb_request", u64s(0xc7b1dd30df4c8b88L, 0x0a82e883a194f07bL, 0x9d5827dcd881dd75L, 0xa3148604f6fab11bL, 0, 0), 48, 8));
            items.add(new Item("limine_memmap_request", u64s(0xc7b1dd30df4c8b88L, 0x0a82e883a194f07bL, 0x67cf3d9d378a806fL, 0xe304acdfc50c3c62L, 0, 0), 48, 8));
            items.add(new Item("limine_hhdm_request", u64s(0xc7b1dd30df4c8b88L, 0x0a82e883a194f07bL, 0x48dcf1cb8ad2b852L, 0x63984e959a98244bL, 0, 0), 48, 8));
            items.add(new Item("limine_module_request", u64s(0xc7b1dd30df4c8b88L, 0x0a82e883a194f07bL, 0x3e7e279702be32afL, 0xca1c4f3bd1280ceeL, 0, 0), 48, 8));
            items.add(new Item("limine_requests_end", u64s(0xadc0e0531bb10d03L, 0x9572709f31764c62L), 16, 8));
        }
        List<Item> zeros = new ArrayList<>();
        for (var e : c.data.entrySet()) {
            int al = c.align.getOrDefault(e.getKey(), e.getKey().startsWith("s_") ? 1 : 8);
            if (c.zeroed.contains(e.getKey())) zeros.add(new Item(e.getKey(), null, e.getValue().length, al));
            else items.add(new Item(e.getKey(), e.getValue(), e.getValue().length, al));
        }
        items.addAll(zeros);

        // The code's size doesn't depend on where the data lands (addresses are always 8 bytes), so: assemble once
        // to measure, place the data after the code, then assemble for real.
        Map<String, Long> placeholder = new LinkedHashMap<>();
        for (Item i : items) placeholder.put(i.label(), 0L);
        long textAddr = base + PAGE;
        int codeSize;
        try {
            codeSize = BareAsm.assemble(asm, textAddr, placeholder).code().length;
        } catch (RbisException e) {
            throw new IllegalStateException("rbis build made assembly it can't assemble (a bug in rbis; please report it): " + e.getMessage(), e);
        }
        long dataOff = align(PAGE + codeSize, PAGE);
        long dataAddr = base + dataOff;
        Map<String, Long> addr = new LinkedHashMap<>();
        long at = 0, fileSize = 0;
        for (Item i : items) {
            at = align(at, i.align());
            addr.put(i.label(), dataAddr + at);
            at += i.size();
            if (i.bytes() != null) fileSize = at;
        }
        long memSize = at;
        BareAsm.Program p = BareAsm.assemble(asm, textAddr, addr);
        byte[] data = new byte[(int) fileSize];
        for (Item i : items) {
            if (i.bytes() != null) System.arraycopy(i.bytes(), 0, data, (int) (addr.get(i.label()) - dataAddr), i.bytes().length);
        }
        for (var t : c.stringTables.entrySet()) { // tables of strings hold the strings' addresses
            int base0 = (int) (addr.get(t.getKey()) - dataAddr);
            for (String[] p2 : t.getValue()) {
                long a = addr.get(p2[1]);
                for (int k = 0; k < 8; k++) data[base0 + Integer.parseInt(p2[0]) + k] = (byte) (a >>> (8 * k));
            }
        }
        long entry = textAddr + p.labels().get("_start");
        byte[] elf = elf(p.code(), textAddr, PAGE, data, memSize, dataAddr, dataOff, entry);
        return new Result(elf, asm, entry, p.code().length, memSize, addr);
    }

    static long align(long x, long a) {
        return (x + a - 1) / a * a;
    }

    static byte[] u64s(long... v) {
        byte[] b = new byte[v.length * 8];
        for (int i = 0; i < v.length; i++) for (int k = 0; k < 8; k++) b[i * 8 + k] = (byte) (v[i] >>> (8 * k));
        return b;
    }

    /** An ELF64 executable with two loadable segments: code (read + run) and data (read + write). */
    static byte[] elf(byte[] code, long textAddr, long textOff, byte[] data, long dataMem, long dataAddr, long dataOff, long entry) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        W w = new W(o);
        o.writeBytes(new byte[]{0x7f, 'E', 'L', 'F', 2, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0});
        w.u16(2);          // an executable
        w.u16(0x3E);       // x86-64
        w.u32(1);
        w.u64(entry);
        w.u64(64);         // program headers right after this header
        w.u64(0);          // no section headers
        w.u32(0);
        w.u16(64);
        w.u16(56);
        w.u16(2);
        w.u16(64);
        w.u16(0);
        w.u16(0);
        segment(w, 5, textOff, textAddr, code.length, code.length);
        segment(w, 6, dataOff, dataAddr, data.length, dataMem);
        pad(o, textOff);
        o.writeBytes(code);
        pad(o, dataOff);
        o.writeBytes(data);
        return o.toByteArray();
    }

    private static void segment(W w, int flags, long off, long addr, long fileSize, long memSize) {
        w.u32(1);          // PT_LOAD
        w.u32(flags);
        w.u64(off);
        w.u64(addr);
        w.u64(addr);
        w.u64(fileSize);
        w.u64(memSize);
        w.u64(PAGE);
    }

    private static void pad(ByteArrayOutputStream o, long to) {
        while (o.size() < to) o.write(0);
    }

    private record W(ByteArrayOutputStream o) {
        void u16(int x) {
            o.write(x);
            o.write(x >> 8);
        }

        void u32(long x) {
            for (int i = 0; i < 4; i++) o.write((int) (x >> (8 * i)));
        }

        void u64(long x) {
            for (int i = 0; i < 8; i++) o.write((int) (x >> (8 * i)));
        }
    }

    // ============================================================================================== the command

    static final String USAGE = """
            rbis build FILE [options]       compile a bare-metal program (a kernel) to machine code
              --target limine               a kernel the Limine bootloader starts, on UEFI or BIOS (the default)
              --target linux                a tiny static Linux program, to try kernel code without rebooting
              -o OUT                        where to write it (default: FILE without .rbis, or .elf for limine)
              --asm                         also write the assembly next to it (OUT.s)
              --run                         run it: linux programs directly, kernels in QEMU (needs --iso)
              --iso                         also make a bootable image (OUT.iso) with Limine, for UEFI and BIOS
              --module FILE                 with --iso: put FILE on the image and have Limine load it into memory
                                            for the kernel (module_count(), module_entry(i)); may be repeated
              --limine DIR                  where Limine's files are (default: $LIMINE_DIR or ./limine-binary)
              --sign KEY CERT               get the image ready for Secure Boot: pin the kernel and config by
                                            BLAKE2b hash, enrol the config in Limine and sign its EFI loader
              --uefi                        with --run: boot under UEFI firmware (OVMF) instead of BIOS
            """;

    public static int main(List<String> args) {
        String file = null, out = null, target = "limine", limineDir = null, key = null, cert = null;
        boolean writeAsm = false, iso = false, run = false, uefi = false;
        List<String> modules = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            switch (a) {
                case "--target" -> target = need(args, ++i, a);
                case "-o", "--out" -> out = need(args, ++i, a);
                case "--asm" -> writeAsm = true;
                case "--iso" -> iso = true;
                case "--run" -> run = true;
                case "--uefi" -> uefi = true;
                case "--limine" -> limineDir = need(args, ++i, a);
                case "--module" -> modules.add(need(args, ++i, a));
                case "--sign" -> {
                    key = need(args, ++i, a);
                    cert = need(args, ++i, a);
                    iso = true;
                }
                case "-h", "--help" -> {
                    System.out.print(USAGE);
                    return 0;
                }
                default -> {
                    if (a.startsWith("-") || file != null) {
                        System.err.println("rbis build: I don't know '" + a + "'.\n" + USAGE);
                        return 2;
                    }
                    file = a;
                }
            }
        }
        if (file == null || out == null && file.equals("-")) {
            System.err.print(USAGE);
            return 2;
        }
        if (!target.equals("limine") && !target.equals("linux")) {
            System.err.println("rbis build: the targets are limine and linux, not " + target + ".");
            return 2;
        }
        if (iso && !target.equals("limine")) {
            System.err.println("rbis build: --iso is for the limine target.");
            return 2;
        }
        if (!modules.isEmpty() && !iso) {
            System.err.println("rbis build: --module puts a file on the bootable image, so it needs --iso (or --sign).");
            return 2;
        }
        Path in = Path.of(file);
        if (out == null) {
            String name = in.getFileName().toString().replaceFirst("\\.rbis$", "");
            out = (in.getParent() == null ? "" : in.getParent() + "/") + name + (target.equals("limine") ? ".elf" : "");
        }
        Result r;
        try {
            String text = Files.readString(in, StandardCharsets.UTF_8);
            r = build(new Source(in.getFileName().toString(), in.toAbsolutePath(), text), target);
        } catch (IOException e) {
            System.err.println("rbis build: can't read " + file + ": " + e.getMessage());
            return 1;
        } catch (SyntaxError e) {
            System.err.println((e.source == null ? file : e.source.name()) + ":" + e.line + ":" + e.col + ": " + e.getMessage()
                    + (e.hint == null ? "" : "\n  " + e.hint));
            return 1;
        } catch (Compiler.BuildError e) {
            String where = e.file == null || e.file.equals(in.getFileName().toString()) ? file : e.file;
            System.err.println(where + (e.pos.line() > 0 ? ":" + e.pos.line() + ":" + e.pos.col() : "") + ": " + e.getMessage());
            return 1;
        } catch (RbisException | IllegalStateException e) {
            System.err.println(file + ": " + e.getMessage());
            return 1;
        }
        try {
            Path o = Path.of(out);
            Files.write(o, r.elf());
            if (target.equals("linux")) o.toFile().setExecutable(true);
            if (writeAsm) {
                StringBuilder s = new StringBuilder("// Made by rbis build from " + file + ". Data lives at these addresses:\n.intel_syntax noprefix\n");
                r.data().forEach((k, v) -> s.append(String.format(".set %s, 0x%x%n", k, v)));
                Files.writeString(Path.of(out + ".s"), s + ".globl _start\n.text\n" + r.asm());
            }
            System.out.printf("Built %s: %s, %,d bytes of code, %,d bytes of data, starts at 0x%x.%n", out,
                    target.equals("limine") ? "a Limine kernel" : "a Linux program", r.codeSize(), r.dataSize(), r.entry());
            Path image = null;
            if (iso) {
                image = Path.of(out.replaceFirst("\\.elf$", "") + ".iso");
                Iso.make(o, image, limineDir, key, cert, modules);
            }
            if (run) return target.equals("linux") ? exec(List.of(o.toAbsolutePath().toString())) : Iso.boot(image, uefi);
            return 0;
        } catch (IOException | IllegalStateException e) {
            System.err.println("rbis build: " + e.getMessage());
            return 1;
        }
    }

    private static String need(List<String> args, int i, String flag) {
        if (i >= args.size()) throw new IllegalArgumentException(flag + " needs a value");
        return args.get(i);
    }

    static int exec(List<String> cmd) throws IOException {
        try {
            return new ProcessBuilder(cmd).inheritIO().start().waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 130;
        }
    }
}
