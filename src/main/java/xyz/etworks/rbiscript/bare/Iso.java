package xyz.etworks.rbiscript.bare;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Bootable images: a CD image (ISO) with Limine that starts on UEFI and BIOS machines, optionally ready for Secure
 * Boot. Uses Limine's released files and xorriso; Secure Boot also needs sbsign and mtools.
 */
final class Iso {
    private Iso() {
    }

    static final String GET_LIMINE = "Get them with:\n"
            + "  curl -fL https://github.com/Limine-Bootloader/Limine/releases/latest/download/limine-binary.tar.gz | tar xz\n"
            + "  make -C limine-binary\n"
            + "or point rbis at them with --limine DIR.";

    static Path limine(String dir) throws IOException {
        List<Path> tries = new ArrayList<>();
        if (dir != null) tries.add(Path.of(dir));
        String env = System.getenv("LIMINE_DIR");
        if (env != null && !env.isBlank()) tries.add(Path.of(env));
        tries.add(Path.of("limine-binary"));
        tries.add(Path.of("/usr/share/limine"));
        for (Path p : tries) if (Files.isRegularFile(p.resolve("limine-uefi-cd.bin"))) return p;
        throw new IllegalStateException("I can't find Limine's files (limine-uefi-cd.bin) in " + tries + ". " + GET_LIMINE);
    }

    static void make(Path kernel, Path image, String limineDir, String key, String cert, List<String> modules) throws IOException {
        Path lim = limine(limineDir);
        need("xorriso", "it makes the ISO image (apt install xorriso, pacman -S libisoburn, brew install xorriso)");
        Path root = Files.createTempDirectory("rbis-iso");
        try {
            Path boot = Files.createDirectories(root.resolve("boot/limine"));
            Path efi = Files.createDirectories(root.resolve("EFI/BOOT"));
            byte[] k = Files.readAllBytes(kernel);
            Files.write(root.resolve("boot/kernel.elf"), k);
            // The kernel is pinned by its hash: Limine refuses to start a kernel that doesn't match.
            StringBuilder lines = new StringBuilder("timeout: 0\n\n/RBIScript\n    protocol: limine\n    path: boot():/boot/kernel.elf#" + Blake2b.hex(k) + "\n");
            // Modules: files Limine loads into memory next to the kernel. Each is pinned by its hash like the kernel.
            List<String> names = new ArrayList<>();
            for (String m : modules) {
                Path from = Path.of(m);
                if (!Files.isRegularFile(from)) throw new IllegalStateException("--module " + m + ": there's no such file.");
                String name = from.getFileName().toString();
                if (!name.matches("[A-Za-z0-9._-]+")) throw new IllegalStateException("--module " + m + ": the file's name may only have letters, digits, dots, dashes and underscores.");
                if (name.equals("kernel.elf") || name.equals("limine") || names.contains(name)) throw new IllegalStateException("--module " + m + ": the image already has a file called " + name + ".");
                names.add(name);
                byte[] bytes = Files.readAllBytes(from);
                Files.write(root.resolve("boot").resolve(name), bytes);
                lines.append("    module_path: boot():/boot/").append(name).append('#').append(Blake2b.hex(bytes)).append('\n');
            }
            String conf = lines.toString();
            byte[] confBytes = conf.getBytes(StandardCharsets.UTF_8);
            Files.write(boot.resolve("limine.conf"), confBytes);
            for (String f : List.of("limine-bios.sys", "limine-bios-cd.bin", "limine-uefi-cd.bin")) {
                if (Files.exists(lim.resolve(f))) Files.copy(lim.resolve(f), boot.resolve(f));
            }
            Files.copy(lim.resolve("BOOTX64.EFI"), efi.resolve("BOOTX64.EFI"));
            if (key != null) secureBoot(lim, root, Blake2b.hex(confBytes), key, cert);
            boolean bios = Files.exists(boot.resolve("limine-bios-cd.bin"));
            List<String> cmd = new ArrayList<>(List.of("xorriso", "-as", "mkisofs", "-R", "-r", "-J"));
            if (bios) cmd.addAll(List.of("-b", "boot/limine/limine-bios-cd.bin", "-no-emul-boot", "-boot-load-size", "4", "-boot-info-table"));
            cmd.addAll(List.of("-hfsplus", "-apm-block-size", "2048", "--efi-boot", "boot/limine/limine-uefi-cd.bin",
                    "-efi-boot-part", "--efi-boot-image", "--protective-msdos-label", root.toString(), "-o", image.toString()));
            run(cmd, "xorriso couldn't make the image");
            Path tool = lim.resolve("limine");
            if (bios && Files.isExecutable(tool)) run(List.of(tool.toString(), "bios-install", image.toString()), "limine bios-install failed");
            System.out.println("Made " + image + ": boots on UEFI" + (bios ? " and BIOS" : "") + (key != null ? ", signed for Secure Boot" : "")
                    + (names.isEmpty() ? "" : ", with " + (names.size() == 1 ? "the module " : "the modules ") + String.join(", ", names)) + ".");
        } finally {
            try (Stream<Path> s = Files.walk(root)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /**
     * Secure Boot: the firmware checks Limine's EFI loader against the keys enrolled in it; Limine then checks its
     * config against a hash baked into the loader, and the kernel against the hash in the config. So: enrol the
     * config's hash, sign the loader with your key, and put the signed loader both on the disc and in the EFI boot
     * image the firmware actually starts from a CD.
     */
    static void secureBoot(Path lim, Path root, String confHash, String key, String cert) throws IOException {
        Path tool = lim.resolve("limine");
        if (!Files.isExecutable(tool)) throw new IllegalStateException("--sign needs Limine's own tool (" + tool + "). " + GET_LIMINE);
        need("sbsign", "it signs EFI programs for Secure Boot (apt install sbsigntool, pacman -S sbsigntools)");
        need("mcopy", "it updates the EFI boot image (apt install mtools, pacman -S mtools)");
        if (!Files.isRegularFile(Path.of(key)) || !Files.isRegularFile(Path.of(cert))) {
            throw new IllegalStateException("--sign takes a private key and a certificate (PEM files). Make a pair with:\n"
                    + "  openssl req -newkey rsa:4096 -nodes -keyout db.key -new -x509 -sha256 -days 3650 -subj \"/CN=RBIScript/\" -out db.crt\n"
                    + "and enrol db.crt in your firmware's Secure Boot keys (db), for example with sbctl or KeyTool.");
        }
        Path loader = root.resolve("EFI/BOOT/BOOTX64.EFI");
        Path unsigned = root.resolve("BOOTX64.unsigned.efi");
        Files.move(loader, unsigned, StandardCopyOption.REPLACE_EXISTING);
        run(List.of(tool.toString(), "enroll-config", unsigned.toString(), confHash), "limine enroll-config failed");
        run(List.of("sbsign", "--key", key, "--cert", cert, "--output", loader.toString(), unsigned.toString()), "sbsign failed");
        Files.delete(unsigned);
        Path img = root.resolve("boot/limine/limine-uefi-cd.bin");
        img.toFile().setWritable(true);
        run(List.of("mcopy", "-o", "-i", img.toString(), loader.toString(), "::/EFI/BOOT/BOOTX64.EFI"), "mcopy couldn't update the EFI boot image");
    }

    /** Boots an image in QEMU, with the serial port on this terminal. */
    static int boot(Path image, boolean uefi) throws IOException {
        if (image == null) throw new IllegalStateException("--run for a kernel needs --iso too (QEMU boots the image).");
        need("qemu-system-x86_64", "it runs the kernel in a virtual machine (apt install qemu-system-x86, pacman -S qemu-full)");
        List<String> cmd = new ArrayList<>(List.of("qemu-system-x86_64", "-M", "q35", "-m", "256M", "-cdrom", image.toString(), "-boot", "d", "-serial", "stdio"));
        if (uefi) {
            Path fw = null;
            for (String f : List.of("/usr/share/ovmf/OVMF.fd", "/usr/share/OVMF/OVMF.fd", "/usr/share/edk2/x64/OVMF.4m.fd", "/usr/share/edk2/x64/OVMF.fd",
                    "/usr/share/edk2-ovmf/x64/OVMF.fd", "/usr/share/qemu/edk2-x86_64-code.fd")) {
                if (Files.isRegularFile(Path.of(f))) {
                    fw = Path.of(f);
                    break;
                }
            }
            if (fw == null) throw new IllegalStateException("--uefi needs OVMF, UEFI firmware for QEMU (apt install ovmf, pacman -S edk2-ovmf).");
            cmd.addAll(List.of("-bios", fw.toString()));
        }
        return Build.exec(cmd);
    }

    static void need(String program, String why) {
        for (String dir : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
            if (Files.isExecutable(Path.of(dir, program))) return;
        }
        throw new IllegalStateException("I need " + program + ": " + why + ".");
    }

    static void run(List<String> cmd, String failure) throws IOException {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.waitFor() != 0) throw new IllegalStateException(failure + ":\n" + output.strip());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure + " (interrupted)");
        }
    }
}
