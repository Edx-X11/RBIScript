package xyz.etworks.rbiscript.lib;

import xyz.etworks.rbiscript.lang.SyntaxError;
import xyz.etworks.rbiscript.runtime.ErrorPrinter;
import xyz.etworks.rbiscript.runtime.Interpreter;
import xyz.etworks.rbiscript.runtime.RbisException;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code rbis service ...}: show, install, remove, list, status, logs, start, stop and restart the services that
 * {@code service} blocks describe. Anything that needs an administrator is printed as the exact command to run,
 * never run behind your back.
 */
public final class ServiceCli {

    private final PrintStream out, err;
    private final boolean colour;
    private final String platform = Services.platform();
    private final Services.Places places = Services.Places.forThisMachine();
    private boolean dryRun;

    public ServiceCli(PrintStream out, PrintStream err, boolean colour) {
        this.out = out;
        this.err = err;
        this.colour = colour;
    }

    static final String HELP = """
            rbis service show FILE [--for linux|windows|macos] [--system]   the files install would write
            rbis service install FILE [--system] [--dry-run]                install and start its services
            rbis service remove FILE|NAME [--system]                        stop and remove
            rbis service list                                               services rbis installed
            rbis service status NAME                                        running? (from the service manager)
            rbis service logs NAME [--follow]                               what it printed
            rbis service start|stop|restart NAME

            A service block in a script:
                service BatteryGuard(start: :login, restart: :on_failure, after: :network) { ... }
            start: :login (default), :boot, every(15.min), at("07:30"), or usb(vendor: "28de") on Linux.
            Linux: systemd (user units; --system for system ones), Windows: Task Scheduler, macOS: launchd.
            """;

    public int run(List<String> argv) {
        List<String> args = new ArrayList<>(argv);
        boolean system = args.remove("--system");
        dryRun = args.remove("--dry-run");
        boolean follow = args.remove("--follow") | args.remove("-f");
        String forPlatform = null;
        int fi = args.indexOf("--for");
        if (fi >= 0 && fi + 1 < args.size()) {
            forPlatform = args.get(fi + 1);
            args.remove(fi + 1);
            args.remove(fi);
        }
        if (args.isEmpty() || args.getFirst().equals("help") || args.getFirst().equals("--help")) {
            out.print(HELP);
            return args.isEmpty() ? 2 : 0;
        }
        String what = args.getFirst();
        String target = args.size() > 1 ? args.get(1) : null;
        try {
            return switch (what) {
                case "show" -> show(need(target, what), forPlatform == null ? platform : forPlatform, system);
                case "install" -> install(need(target, what), system);
                case "remove", "uninstall" -> remove(need(target, what), system);
                case "list" -> list();
                case "status" -> manage("status", need(target, what), system);
                case "logs" -> logs(need(target, what), system, follow);
                case "start", "stop", "restart" -> manage(what, need(target, what), system);
                default -> {
                    err.println("rbis service: there's no \"" + what + "\". Try: show, install, remove, list, status, logs, start, stop, restart.");
                    yield 2;
                }
            };
        } catch (SyntaxError e) {
            Interpreter in = new Interpreter(out, err, colour);
            err.println(ErrorPrinter.format(in, e));
            return 1;
        } catch (RbisException e) {
            err.println("rbis service: " + e.error.message + (e.error.hint == null ? "" : "\n" + e.error.hint));
            return 1;
        } catch (IllegalArgumentException e) {
            err.println("rbis service: " + e.getMessage());
            return 2;
        }
    }

    private static String need(String target, String what) {
        if (target == null) throw new IllegalArgumentException(what + " needs " + (what.equals("show") || what.equals("install") ? "a file" : "a service name or file") + ".");
        return target;
    }

    private List<Services.Spec> specs(String file, boolean system) {
        Path p = Path.of(file);
        if (!Files.isRegularFile(p)) throw new IllegalArgumentException("can't find " + file + ".");
        List<Services.Spec> specs = Services.read(p, system);
        if (specs.isEmpty()) {
            throw RbisException.of("ValueError", file + " has no service blocks.").error
                    .hint("Add one: service MyService(start: :login) { ... }").raise();
        }
        return specs;
    }

    // ============================================================================================== show and install

    private int show(String file, String plat, boolean system) {
        for (Services.Spec s : specs(file, system)) {
            for (Services.Out o : Services.render(s, plat, Services.defaultCommand(plat.equals("windows")), places)) {
                out.println("── " + o.path() + (o.admin() ? "  (needs an administrator)" : ""));
                out.print(o.text());
                out.println();
            }
        }
        return 0;
    }

    private int install(String file, boolean system) throws RbisException {
        List<Services.Spec> specs = specs(file, system);
        boolean root = isAdmin();
        for (Services.Spec s : specs) {
            if (s.system() && !root && !platform.equals("windows")) {
                err.println("rbis service: " + s.name() + " is a system service" + (s.start().kind().equals("boot") ? " (start: :boot)" : "")
                        + ", which needs root.\nRun: sudo rbis service install " + (system ? "--system " : "") + file);
                return 1;
            }
        }
        for (Services.Spec s : specs) {
            List<Services.Out> files = Services.render(s, platform, Services.defaultCommand(platform.equals("windows")), places);
            List<String> later = new ArrayList<>();
            for (Services.Out o : files) {
                if (o.admin() && !root) {
                    Path tmp = write(Path.of(System.getProperty("java.io.tmpdir")).resolve(o.path().getFileName()), o.text(), false);
                    later.add("sudo install -m 644 " + tmp + " " + o.path());
                } else {
                    write(o.path(), o.text(), platform.equals("windows"));
                }
            }
            int failed = 0; // a service manager step that failed
            switch (platform) {
                case "linux" -> {
                    String ctl = s.system() ? "systemctl" : "systemctl --user";
                    String unit = s.unitName();
                    boolean timed = s.start().kind().equals("every") || s.start().kind().equals("at");
                    boolean usb = s.start().kind().equals("usb");
                    failed += step(ctl + " daemon-reload");
                    if (timed) failed += step(ctl + " enable --now " + unit + ".timer");
                    else if (!usb) failed += step(ctl + " enable --now " + unit + ".service");
                    if (usb) {
                        if (root) failed += step("udevadm control --reload");
                        else later.add("sudo udevadm control --reload");
                    }
                }
                case "windows" -> {
                    Path xml = files.getFirst().path();
                    mkdirs(places.logs());
                    failed += step("schtasks /Create /TN \"RBIScript\\" + s.name() + "\" /XML \"" + xml + "\" /F");
                    if (failed == 0 && (s.start().kind().equals("login") || s.start().kind().equals("boot"))) {
                        failed += step("schtasks /Run /TN \"RBIScript\\" + s.name() + "\"");
                    }
                }
                case "macos" -> {
                    Path plist = files.getFirst().path();
                    mkdirs(places.home().resolve("Library/Logs/RBIScript"));
                    String domain = s.system() ? "system" : "gui/" + uid();
                    shQuiet("launchctl bootout " + domain + " \"" + plist + "\"");
                    failed += step("launchctl bootstrap " + domain + " \"" + plist + "\"");
                }
                default -> {
                }
            }
            if (failed > 0) {
                err.println("rbis service: " + s.name() + "'s files are written, but the service manager didn't take it (see above).");
                return 1;
            }
            out.println(dryRun ? "  " + s.name() + " would be installed as " + where(s) + " (dry run: nothing changed)."
                    : ok("✓ ") + s.name() + " is installed as " + where(s) + ".");
            if (!later.isEmpty()) {
                out.println("  To finish, run these as an administrator:");
                for (String l : later) out.println("    " + l);
            }
            if (platform.equals("linux") && !s.system() && !s.start().kind().equals("usb")) {
                out.println("  It runs while you're logged in. To keep it running when you're not: loginctl enable-linger " + System.getProperty("user.name"));
            }
            out.println("  See it with: rbis service status " + s.name() + "   ·   logs: rbis service logs " + s.name());
        }
        return 0;
    }

    private String where(Services.Spec s) {
        String start = switch (s.start().kind()) {
            case "every" -> "every " + Services.systemdTime(s.start().everyMs());
            case "at" -> "daily at " + s.start().at();
            case "usb" -> "when USB " + s.start().vendor() + (s.start().product() == null ? "" : ":" + s.start().product()) + " is plugged in";
            case "boot" -> "at boot";
            default -> "at log-on";
        };
        return switch (platform) {
            case "windows" -> "the scheduled task RBIScript\\" + s.name() + " (" + start + ")";
            case "macos" -> "a launchd " + (s.system() ? "daemon" : "agent") + " (" + start + ")";
            default -> s.unitName() + (s.system() ? " (system, " : " (") + start + ")";
        };
    }

    // ============================================================================================== remove, list, status, logs

    /** The services a FILE describes, or the one NAME means. */
    private List<String> names(String fileOrName, boolean system) {
        Path p = Path.of(fileOrName);
        if (fileOrName.endsWith(".rbis") || Files.isRegularFile(p)) {
            List<String> n = new ArrayList<>();
            for (Services.Spec s : specs(fileOrName, system)) n.add(s.name());
            return n;
        }
        return List.of(fileOrName);
    }

    private static String unitName(String name) {
        if (name.startsWith("rbis-")) return name;
        return new Services.Spec(name, "", Services.Start.LOGIN, "", false, java.util.Map.of(), List.of(), false, Path.of(".")).unitName();
    }

    private int remove(String fileOrName, boolean system) {
        int removed = 0;
        for (String name : names(fileOrName, system)) {
            String unit = unitName(name);
            switch (platform) {
                case "linux" -> {
                    boolean sys = system || Files.exists(Path.of("/etc/systemd/system/" + unit + ".service"));
                    String ctl = sys ? "systemctl" : "systemctl --user";
                    shQuiet(ctl + " disable --now " + unit + ".timer");
                    shQuiet(ctl + " disable --now " + unit + ".service");
                    Path dir = sys ? Path.of("/etc/systemd/system") : places.home().resolve(".config/systemd/user");
                    removed += delete(dir.resolve(unit + ".service")) + delete(dir.resolve(unit + ".timer"));
                    shQuiet(ctl + " daemon-reload");
                    Path rule = Path.of("/etc/udev/rules.d/90-" + unit + ".rules");
                    if (Files.exists(rule)) {
                        if (isAdmin()) removed += delete(rule);
                        else out.println("  The udev rule needs an administrator to remove: sudo rm " + rule);
                    }
                }
                case "windows" -> {
                    shQuiet("schtasks /End /TN \"RBIScript\\" + name + "\"");
                    if (shQuiet("schtasks /Delete /TN \"RBIScript\\" + name + "\" /F") == 0) removed++;
                    delete(places.localAppData().resolve("RBIScript/services/" + unit + ".xml"));
                }
                case "macos" -> {
                    String label = "xyz.etworks.rbis." + unit.substring("rbis-".length());
                    Path agent = places.home().resolve("Library/LaunchAgents/" + label + ".plist");
                    Path daemon = Path.of("/Library/LaunchDaemons/" + label + ".plist");
                    Path plist = Files.exists(daemon) ? daemon : agent;
                    shQuiet("launchctl bootout " + (plist == daemon ? "system" : "gui/" + uid()) + " \"" + plist + "\"");
                    removed += delete(plist);
                }
                default -> {
                }
            }
            out.println((removed > 0 ? ok("✓ ") + "Removed " : "Nothing installed for ") + name + (dryRun ? " (dry run: nothing changed)" : "."));
        }
        return 0;
    }

    private int list() {
        List<String[]> rows = new ArrayList<>();
        switch (platform) {
            case "linux" -> {
                for (Path dir : List.of(places.home().resolve(".config/systemd/user"), Path.of("/etc/systemd/system"))) {
                    for (Path f : ours(dir, ".service")) {
                        String unit = f.getFileName().toString().replace(".service", "");
                        String ctl = dir.startsWith("/etc") ? "systemctl" : "systemctl --user";
                        String state = capture(ctl + " is-active " + unit + (Files.exists(dir.resolve(unit + ".timer")) ? ".timer" : ".service"));
                        rows.add(new String[]{unit, state.isBlank() ? "unknown" : state.strip(), from(f)});
                    }
                }
            }
            case "windows" -> {
                for (Path f : ours(places.localAppData().resolve("RBIScript/services"), ".xml")) {
                    String name = taskName(f);
                    String q = capture("schtasks /Query /TN \"RBIScript\\" + name + "\" /FO LIST");
                    String state = q.lines().filter(l -> l.startsWith("Status:")).map(l -> l.substring(7).strip()).findFirst().orElse("not registered");
                    rows.add(new String[]{name, state, from(f)});
                }
            }
            case "macos" -> {
                for (Path f : ours(places.home().resolve("Library/LaunchAgents"), ".plist")) {
                    String label = f.getFileName().toString().replace(".plist", "");
                    String state = shQuiet("launchctl print gui/" + uid() + "/" + label) == 0 ? "loaded" : "not loaded";
                    rows.add(new String[]{label, state, from(f)});
                }
            }
            default -> {
            }
        }
        if (rows.isEmpty()) {
            out.println("No services installed by rbis.");
            return 0;
        }
        int w = rows.stream().mapToInt(r -> r[0].length()).max().orElse(10);
        for (String[] r : rows) out.println(String.format("%-" + w + "s  %-14s %s", r[0], r[1], r[2]));
        return 0;
    }

    private int manage(String action, String fileOrName, boolean system) {
        int code = 0;
        for (String name : names(fileOrName, system)) {
            String unit = unitName(name);
            code = switch (platform) {
                case "linux" -> {
                    boolean sys = system || Files.exists(Path.of("/etc/systemd/system/" + unit + ".service"));
                    String ctl = sys ? "systemctl" : "systemctl --user";
                    yield sh(ctl + (action.equals("status") ? " status --no-pager " : " " + action + " ") + unit + ".service");
                }
                case "windows" -> switch (action) {
                    case "status" -> sh("schtasks /Query /TN \"RBIScript\\" + name + "\" /V /FO LIST");
                    case "start" -> sh("schtasks /Run /TN \"RBIScript\\" + name + "\"");
                    case "stop" -> sh("schtasks /End /TN \"RBIScript\\" + name + "\"");
                    default -> {
                        shQuiet("schtasks /End /TN \"RBIScript\\" + name + "\"");
                        yield sh("schtasks /Run /TN \"RBIScript\\" + name + "\"");
                    }
                };
                case "macos" -> {
                    String target = "gui/" + uid() + "/xyz.etworks.rbis." + unit.substring("rbis-".length());
                    yield switch (action) {
                        case "status" -> sh("launchctl print " + target);
                        case "start", "restart" -> sh("launchctl kickstart -k " + target);
                        default -> sh("launchctl kill TERM " + target);
                    };
                }
                default -> 1;
            };
        }
        return code;
    }

    private int logs(String fileOrName, boolean system, boolean follow) {
        for (String name : names(fileOrName, system)) {
            String unit = unitName(name);
            if (platform.equals("linux")) {
                boolean sys = system || Files.exists(Path.of("/etc/systemd/system/" + unit + ".service"));
                return sh("journalctl " + (sys ? "" : "--user ") + "-u " + unit + " --no-pager -n 200" + (follow ? " -f" : ""));
            }
            Path log = platform.equals("windows") ? places.logs().resolve(unit + ".log")
                    : places.home().resolve("Library/Logs/RBIScript/" + unit + ".log");
            if (!Files.exists(log)) {
                out.println("No log yet for " + name + " (" + log + ").");
                continue;
            }
            try {
                List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
                for (String l : lines.subList(Math.max(0, lines.size() - 200), lines.size())) out.println(l);
                long size = Files.size(log);
                while (follow) {
                    Thread.sleep(500);
                    long now = Files.size(log);
                    if (now > size) {
                        try (var ch = Files.newByteChannel(log)) {
                            ch.position(size);
                            var buf = java.nio.ByteBuffer.allocate((int) (now - size));
                            ch.read(buf);
                            out.print(new String(buf.array(), StandardCharsets.UTF_8));
                        }
                        size = now;
                    }
                }
            } catch (IOException e) {
                err.println("rbis service: can't read " + log + ": " + e.getMessage());
                return 1;
            } catch (InterruptedException e) {
                return 0;
            }
        }
        return 0;
    }

    // ============================================================================================== helpers

    private List<Path> ours(Path dir, String ext) {
        List<Path> found = new ArrayList<>();
        if (!Files.isDirectory(dir)) return found;
        try (var s = Files.list(dir)) {
            for (Path f : s.sorted().toList()) {
                if (!f.getFileName().toString().endsWith(ext)) continue;
                String head = readHead(f);
                if (head.contains(Services.MARK)) found.add(f);
            }
        } catch (IOException ignored) {
            // nothing to list
        }
        return found;
    }

    private static String readHead(Path f) {
        try {
            byte[] b = Files.readAllBytes(f);
            boolean utf16 = b.length > 1 && (b[0] == (byte) 0xFF && b[1] == (byte) 0xFE);
            String s = utf16 ? new String(b, StandardCharsets.UTF_16LE) : new String(b, StandardCharsets.UTF_8);
            return s.length() > 600 ? s.substring(0, 600) : s;
        } catch (IOException e) {
            return "";
        }
    }

    private static String from(Path f) {
        String head = readHead(f);
        int i = head.indexOf(Services.MARK + " from ");
        if (i < 0) return "";
        String rest = head.substring(i + Services.MARK.length() + 6);
        int end = rest.indexOf('\n');
        return (end < 0 ? rest : rest.substring(0, end)).replace(" -->", "").strip();
    }

    private static String taskName(Path xml) {
        String head = readHead(xml);
        int i = head.indexOf("<URI>\\RBIScript\\");
        if (i < 0) return xml.getFileName().toString().replace(".xml", "");
        int end = head.indexOf("</URI>", i);
        return head.substring(i + "<URI>\\RBIScript\\".length(), end);
    }

    private Path write(Path p, String text, boolean utf16) {
        if (dryRun) {
            out.println("  would write " + p);
            return p;
        }
        try {
            mkdirs(p.getParent());
            if (utf16) { // Task Scheduler reads its XML as UTF-16
                byte[] body = text.getBytes(StandardCharsets.UTF_16LE);
                byte[] all = new byte[body.length + 2];
                all[0] = (byte) 0xFF;
                all[1] = (byte) 0xFE;
                System.arraycopy(body, 0, all, 2, body.length);
                Files.write(p, all);
            } else {
                Files.writeString(p, text, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw RbisException.of("IOError", "Can't write " + p + ": " + e.getMessage());
        }
        return p;
    }

    private void mkdirs(Path dir) {
        if (dryRun || dir == null) return;
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw RbisException.of("IOError", "Can't make " + dir + ": " + e.getMessage());
        }
    }

    private int delete(Path p) {
        if (!Files.exists(p)) return 0;
        if (dryRun) {
            out.println("  would delete " + p);
            return 1;
        }
        try {
            Files.delete(p);
            return 1;
        } catch (IOException e) {
            err.println("rbis service: can't delete " + p + ": " + e.getMessage());
            return 0;
        }
    }

    /** Runs a command with its output shown; in a dry run, only shows it. */
    private int sh(String cmd) {
        if (dryRun) {
            out.println("  would run: " + cmd);
            return 0;
        }
        return xyz.etworks.rbiscript.runtime.Shell.runLive(cmd, Path.of("."), java.util.Map.of());
    }

    /** A step that must work: 0 when it did, 1 (and its error shown) when it didn't. */
    private int step(String cmd) {
        int code = sh(cmd);
        if (code != 0) err.println("rbis service: this failed (exit code " + code + "): " + cmd);
        return code == 0 ? 0 : 1;
    }

    private int shQuiet(String cmd) {
        if (dryRun) {
            out.println("  would run: " + cmd);
            return 0;
        }
        return xyz.etworks.rbiscript.runtime.Shell.capture(cmd, Path.of("."), java.util.Map.of(), "").code();
    }

    private String capture(String cmd) {
        return xyz.etworks.rbiscript.runtime.Shell.capture(cmd, Path.of("."), java.util.Map.of(), "").out();
    }

    private boolean isAdmin() {
        if (platform.equals("windows")) return shQuietReal("net session") == 0;
        return "0".equals(capture("id -u").strip());
    }

    private int shQuietReal(String cmd) {
        return xyz.etworks.rbiscript.runtime.Shell.capture(cmd, Path.of("."), java.util.Map.of(), "").code();
    }

    private String uid() {
        String id = capture("id -u").strip();
        return id.isEmpty() ? "501" : id;
    }

    private String ok(String s) {
        return colour ? "\u001b[38;2;143;214;165m" + s + "\u001b[0m" : s;
    }
}
