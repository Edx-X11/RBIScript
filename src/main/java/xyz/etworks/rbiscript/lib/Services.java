package xyz.etworks.rbiscript.lib;

import xyz.etworks.rbiscript.lang.Node;
import xyz.etworks.rbiscript.lang.Parser;
import xyz.etworks.rbiscript.lang.Source;
import xyz.etworks.rbiscript.runtime.*;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code service} blocks as real services. One {@code .rbis} file installs itself:
 * <ul>
 *   <li>Linux: a systemd unit (user, or system with {@code --system}), a {@code .timer} for {@code every()} and
 *       {@code at()}, and a udev rule that starts it when a USB device is plugged in for {@code usb()};</li>
 *   <li>Windows: a scheduled task (at log-on, on a timer or daily, restarted when it fails);</li>
 *   <li>macOS: a LaunchAgent (or LaunchDaemon with {@code --system}).</li>
 * </ul>
 * The service runs {@code rbis --service Name file.rbis}, so only that block's code runs. Files that rbis writes
 * start with a "Made by rbis" line, which is how {@code rbis service list} and {@code remove} find them again.
 */
public final class Services {

    public static final String MARK = "Made by rbis service install";

    private Services() {
    }

    // ============================================================================================== settings

    /** One service's settings, worked out from its block without running the script. */
    public record Spec(String name, String description, Start start, String restart, boolean network,
                       Map<String, String> env, List<String> args, boolean system, Path script) {

        /** rbis-battery-guard: the name the service manager knows it by. */
        public String unitName() {
            return "rbis-" + name.replaceAll("([a-z0-9])([A-Z])", "$1-$2").replaceAll("[^A-Za-z0-9]+", "-").toLowerCase(Locale.ROOT);
        }
    }

    /** When it starts: at log-on, at boot, every so often, at a time each day, or when a USB device appears. */
    public record Start(String kind, long everyMs, String at, String vendor, String product) {
        static final Start LOGIN = new Start("login", 0, null, null, null);
    }

    /** Reads every service in a file (nothing in it runs; only the settings are worked out). */
    public static List<Spec> read(Path file, boolean system) {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw RbisException.of("IOError", "Can't read " + file + ": " + e.getMessage());
        }
        Node.Block program = Parser.parse(new Source(file.getFileName().toString(), file.toAbsolutePath(), text));
        Interpreter in = new Interpreter(new PrintStream(java.io.OutputStream.nullOutputStream()),
                new PrintStream(java.io.OutputStream.nullOutputStream()), false);
        Env env = new Env(in.globals);
        env.define("every", new NativeFn("every", a -> start("every", Interpreter.toMillis(a.get(0)), null, null, null)), false);
        env.define("at", new NativeFn("at", a -> {
            String t = a.str(0);
            if (!t.matches("([01]?\\d|2[0-3]):[0-5]\\d")) {
                throw RbisException.of("ValueError", "at(\"" + t + "\"): give a time of day like \"07:30\" or \"21:05\".");
            }
            return start("at", 0, t.length() == 4 ? "0" + t : t, null, null);
        }), false);
        env.define("usb", new NativeFn("usb", a -> {
            String vendor = hex4(a.arg(0, "vendor", null), "vendor");
            Object p = a.arg(1, "product", null);
            return start("usb", 0, null, vendor, p == null ? null : hex4(p, "product"));
        }), false);
        List<Spec> out = new ArrayList<>();
        for (Node n : program.stmts()) {
            if (!(n instanceof Node.Service s)) continue;
            out.add(spec(in, env, s, file.toAbsolutePath().normalize(), system));
        }
        return out;
    }

    private static RTable start(String kind, long ms, String at, String vendor, String product) {
        RTable t = new RTable();
        t.put("__start", kind);
        t.put("ms", ms);
        if (at != null) t.put("at", at);
        if (vendor != null) t.put("vendor", vendor);
        if (product != null) t.put("product", product);
        return t;
    }

    private static String hex4(Object v, String what) {
        String s = v instanceof Long l ? String.format("%04x", l) : String.valueOf(v).toLowerCase(Locale.ROOT).replaceFirst("^0x", "");
        if (!s.matches("[0-9a-f]{4}")) {
            throw RbisException.of("ValueError", "usb(" + what + ": ...) is four hex digits, like \"28de\" (see hw.usb()).");
        }
        return s;
    }

    private static Spec spec(Interpreter in, Env env, Node.Service s, Path script, boolean system) {
        String description = "RBIScript service " + s.name();
        Start start = Start.LOGIN;
        String restart = "on_failure";
        boolean network = false;
        Map<String, String> vars = new LinkedHashMap<>();
        List<String> args = new ArrayList<>();
        for (Node.Arg a : s.args()) {
            Object v;
            try {
                v = in.eval(a.value(), env);
            } catch (RbisException e) {
                throw RbisException.of("ValueError", s.name() + "'s " + a.name() + ": " + e.error.message
                        + " (service settings are read without running the script, so write them out in full)");
            }
            switch (a.name()) {
                case "description" -> description = Values.str(v);
                case "start" -> start = toStart(s.name(), v);
                case "restart" -> {
                    restart = v instanceof Sym sym ? sym.name : Values.str(v);
                    if (!List.of("on_failure", "always", "never").contains(restart)) {
                        throw RbisException.of("ValueError", s.name() + "'s restart is :on_failure (the default), :always or :never.");
                    }
                }
                case "after" -> {
                    String what = v instanceof Sym sym ? sym.name : Values.str(v);
                    if (!what.equals("network")) throw RbisException.of("ValueError", s.name() + "'s after can be :network.");
                    network = true;
                }
                case "env" -> {
                    if (!(v instanceof RTable t)) throw RbisException.type(s.name() + "'s env is a table, like {LANG: \"en_GB.UTF-8\"}.");
                    for (var e : t.map.entrySet()) vars.put(Values.str(e.getKey()), Values.str(e.getValue()));
                }
                case "args" -> {
                    if (!(v instanceof List<?> l)) throw RbisException.type(s.name() + "'s args is a list of words for sys.args.");
                    for (Object o : l) args.add(Values.str(o));
                }
                default -> {
                    String near = Suggest.closest(a.name(), List.of("description", "start", "restart", "after", "env", "args"));
                    throw RbisException.of("ValueError", "A service has no setting called " + a.name() + ".").error
                            .hint((near != null ? "Did you mean " + near + ":? " : "") + "Settings: description, start, restart, after, env, args.").raise();
                }
            }
        }
        boolean sys = system || start.kind().equals("boot");
        return new Spec(s.name(), description, start, restart, network, vars, args, sys, script);
    }

    private static Start toStart(String name, Object v) {
        if (v instanceof Sym sym) {
            return switch (sym.name) {
                case "login" -> Start.LOGIN;
                case "boot" -> new Start("boot", 0, null, null, null);
                default -> throw RbisException.of("ValueError", name + "'s start is :login, :boot, every(15.min), at(\"07:30\") or usb(vendor: \"28de\").");
            };
        }
        if (v instanceof RTable t && t.get("__start") instanceof String kind) {
            return new Start(kind, (Long) t.get("ms"), (String) t.get("at"), (String) t.get("vendor"), (String) t.get("product"));
        }
        throw RbisException.of("ValueError", name + "'s start is :login, :boot, every(15.min), at(\"07:30\") or usb(vendor: \"28de\").");
    }

    // ============================================================================================== what to run

    /** How the service starts rbis: this Java, this rbis.jar (so it never depends on PATH). */
    public static List<String> defaultCommand(boolean windows) {
        String java = ProcessHandle.current().info().command().orElse("java");
        if (windows) { // javaw has no console window
            Path w = Path.of(java).resolveSibling("javaw.exe");
            if (Files.exists(w)) java = w.toString();
        }
        String jar = null;
        try {
            Path p = Path.of(Services.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(p)) jar = p.toString();
        } catch (Exception ignored) {
            // running from classes, not a jar
        }
        if (jar == null) return List.of("rbis");
        return List.of(java, "-Xss64m", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-jar", jar);
    }

    // ============================================================================================== files per system

    /** A file the install writes: where, what's in it, and whether it needs an administrator. */
    public record Out(Path path, String text, boolean admin) {
    }

    /** Where a platform keeps things, so tests can use made-up homes. */
    public record Places(Path home, Path localAppData, String user) {
        public static Places forThisMachine() {
            String local = System.getenv("LOCALAPPDATA");
            Path home = Path.of(System.getProperty("user.home"));
            String name = System.getProperty("user.name", "user");
            String domain = System.getenv("USERDOMAIN");
            return new Places(home, local != null ? Path.of(local) : home.resolve("AppData").resolve("Local"),
                    domain != null && !domain.isBlank() ? domain + "\\" + name : name);
        }

        Path logs() {
            return localAppData.resolve("RBIScript").resolve("logs");
        }
    }

    public static List<Out> render(Spec s, String platform, List<String> command, Places places) {
        return switch (platform) {
            case "linux" -> linux(s, command, places);
            case "windows" -> windows(s, command, places);
            case "macos" -> macos(s, command, places);
            default -> throw RbisException.of("ValueError", "Services are for linux, windows and macos, not " + platform + ".");
        };
    }

    public static String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.startsWith("win") ? "windows" : os.contains("mac") ? "macos" : "linux";
    }

    private static List<String> commandFor(Spec s, List<String> command, Path log) {
        List<String> c = new ArrayList<>(command);
        c.add("--service");
        c.add(s.name());
        if (log != null) {
            c.add("--log");
            c.add(log.toString());
        }
        c.add(s.script().toString());
        c.addAll(s.args());
        return c;
    }

    // --- Linux: systemd, plus a timer or a udev rule

    private static List<Out> linux(Spec s, List<String> command, Places places) {
        List<Out> out = new ArrayList<>();
        Path dir = s.system() ? Path.of("/etc/systemd/system") : places.home().resolve(".config/systemd/user");
        String unit = s.unitName();
        boolean timed = s.start().kind().equals("every") || s.start().kind().equals("at");
        boolean usb = s.start().kind().equals("usb");
        StringBuilder u = new StringBuilder();
        u.append("# ").append(MARK).append(" from ").append(s.script()).append('\n');
        u.append("# Remove it with: rbis service remove ").append(s.script()).append("\n\n");
        u.append("[Unit]\nDescription=").append(s.description()).append('\n');
        if (s.network()) u.append("Wants=network-online.target\nAfter=network-online.target\n");
        u.append("\n[Service]\nType=").append(timed ? "oneshot" : "simple").append('\n');
        u.append("ExecStart=").append(systemdCommand(commandFor(s, command, null))).append('\n');
        u.append("WorkingDirectory=").append(systemdQuote(s.script().getParent().toString())).append('\n');
        u.append("Environment=NO_COLOR=1\n");
        for (var e : s.env().entrySet()) u.append("Environment=").append(systemdQuote(e.getKey() + "=" + e.getValue())).append('\n');
        if (!timed) {
            u.append("Restart=").append(switch (s.restart()) {
                case "always" -> "always";
                case "never" -> "no";
                default -> "on-failure";
            }).append("\nRestartSec=5\n");
        }
        if (!timed && !usb) u.append("\n[Install]\nWantedBy=").append(s.system() ? "multi-user.target" : "default.target").append('\n');
        out.add(new Out(dir.resolve(unit + ".service"), u.toString(), s.system()));
        if (timed) {
            StringBuilder t = new StringBuilder();
            t.append("# ").append(MARK).append(" from ").append(s.script()).append("\n\n");
            t.append("[Unit]\nDescription=").append(s.description()).append(" (timer)\n\n[Timer]\n");
            if (s.start().kind().equals("every")) {
                t.append("OnBootSec=1min\nOnUnitActiveSec=").append(systemdTime(s.start().everyMs())).append('\n');
            } else {
                t.append("OnCalendar=*-*-* ").append(s.start().at()).append(":00\n");
            }
            t.append("Persistent=true\n\n[Install]\nWantedBy=timers.target\n");
            out.add(new Out(dir.resolve(unit + ".timer"), t.toString(), s.system()));
        }
        if (usb) {
            String rule = "# " + MARK + " from " + s.script() + "\n"
                    + "# Starts " + unit + ".service when the USB device " + s.start().vendor()
                    + (s.start().product() == null ? "" : ":" + s.start().product()) + " is plugged in.\n"
                    + "ACTION==\"add\", SUBSYSTEM==\"usb\", ENV{DEVTYPE}==\"usb_device\", ATTR{idVendor}==\"" + s.start().vendor() + "\""
                    + (s.start().product() == null ? "" : ", ATTR{idProduct}==\"" + s.start().product() + "\"")
                    + ", TAG+=\"systemd\", ENV{" + (s.system() ? "SYSTEMD_WANTS" : "SYSTEMD_USER_WANTS") + "}+=\"" + unit + ".service\"\n";
            out.add(new Out(Path.of("/etc/udev/rules.d/90-" + unit + ".rules"), rule, true));
        }
        return out;
    }

    static String systemdTime(long ms) {
        if (ms % 3_600_000 == 0) return (ms / 3_600_000) + "h";
        if (ms % 60_000 == 0) return (ms / 60_000) + "min";
        return Math.max(1, ms / 1000) + "s";
    }

    private static String systemdCommand(List<String> words) {
        List<String> q = new ArrayList<>();
        for (String w : words) q.add(systemdQuote(w));
        return String.join(" ", q);
    }

    private static String systemdQuote(String w) {
        if (w.matches("[A-Za-z0-9_./=:@+,-]+")) return w.replace("%", "%%");
        return "\"" + w.replace("\\", "\\\\").replace("\"", "\\\"").replace("%", "%%") + "\"";
    }

    // --- Windows: a scheduled task, described in Task Scheduler's XML

    private static List<Out> windows(Spec s, List<String> command, Places places) {
        if (s.start().kind().equals("usb")) {
            throw RbisException.of("UnsupportedError", "On Windows a service can't start when a USB device is plugged in.").error
                    .hint("Start it at log-on and handle events.on(:usb_added) or :headset_connected inside it.").raise();
        }
        Path log = places.logs().resolve(s.unitName() + ".log");
        List<String> c = commandFor(s, command, log);
        StringBuilder x = new StringBuilder();
        x.append("<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n");
        x.append("<!-- ").append(MARK).append(" from ").append(xml(s.script().toString())).append(" -->\n");
        x.append("<Task version=\"1.4\" xmlns=\"http://schemas.microsoft.com/windows/2004/02/mit/task\">\n");
        x.append("  <RegistrationInfo>\n    <Description>").append(xml(s.description())).append("</Description>\n")
                .append("    <URI>\\RBIScript\\").append(xml(s.name())).append("</URI>\n  </RegistrationInfo>\n");
        x.append("  <Triggers>\n");
        switch (s.start().kind()) {
            case "boot" -> x.append("    <BootTrigger><Enabled>true</Enabled></BootTrigger>\n");
            case "every" -> x.append("    <TimeTrigger>\n      <StartBoundary>2026-01-01T00:00:00</StartBoundary>\n")
                    .append("      <Repetition><Interval>").append(isoDuration(s.start().everyMs())).append("</Interval></Repetition>\n")
                    .append("      <Enabled>true</Enabled>\n    </TimeTrigger>\n");
            case "at" -> x.append("    <CalendarTrigger>\n      <StartBoundary>2026-01-01T").append(s.start().at()).append(":00</StartBoundary>\n")
                    .append("      <ScheduleByDay><DaysInterval>1</DaysInterval></ScheduleByDay>\n      <Enabled>true</Enabled>\n    </CalendarTrigger>\n");
            // your log-on only: a trigger for everyone's would need an administrator
            default -> x.append("    <LogonTrigger>\n      <Enabled>true</Enabled>\n      <UserId>").append(xml(places.user()))
                    .append("</UserId>\n    </LogonTrigger>\n");
        }
        x.append("  </Triggers>\n");
        x.append("  <Principals>\n    <Principal id=\"Author\">\n")
                .append(s.system() ? "      <UserId>S-1-5-18</UserId>\n      <RunLevel>HighestAvailable</RunLevel>\n"
                        : "      <UserId>" + xml(places.user()) + "</UserId>\n      <LogonType>InteractiveToken</LogonType>\n      <RunLevel>LeastPrivilege</RunLevel>\n")
                .append("    </Principal>\n  </Principals>\n");
        x.append("  <Settings>\n");
        x.append("    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>\n");
        x.append("    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>\n");
        x.append("    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>\n");
        x.append("    <StartWhenAvailable>true</StartWhenAvailable>\n");
        if (s.network()) x.append("    <RunOnlyIfNetworkAvailable>true</RunOnlyIfNetworkAvailable>\n");
        x.append("    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>\n");
        if (!s.restart().equals("never")) {
            x.append("    <RestartOnFailure>\n      <Interval>PT1M</Interval>\n      <Count>999</Count>\n    </RestartOnFailure>\n");
        }
        x.append("    <Hidden>true</Hidden>\n  </Settings>\n");
        x.append("  <Actions Context=\"Author\">\n    <Exec>\n      <Command>").append(xml(c.getFirst())).append("</Command>\n");
        x.append("      <Arguments>").append(xml(windowsArgs(c.subList(1, c.size())))).append("</Arguments>\n");
        x.append("      <WorkingDirectory>").append(xml(s.script().getParent().toString())).append("</WorkingDirectory>\n");
        x.append("    </Exec>\n  </Actions>\n</Task>\n");
        Path dir = places.localAppData().resolve("RBIScript").resolve("services");
        return List.of(new Out(dir.resolve(s.unitName() + ".xml"), x.toString(), s.system()));
    }

    static String isoDuration(long ms) {
        long minutes = Math.max(1, ms / 60_000); // Task Scheduler repeats at most once a minute
        return minutes % 60 == 0 ? "PT" + (minutes / 60) + "H" : "PT" + minutes + "M";
    }

    /** Joins arguments the way Windows programs split them again. */
    static String windowsArgs(List<String> words) {
        List<String> q = new ArrayList<>();
        for (String w : words) {
            if (!w.isEmpty() && !w.matches(".*[\\s\"].*")) {
                q.add(w);
                continue;
            }
            StringBuilder b = new StringBuilder("\"");
            int slashes = 0;
            for (char ch : w.toCharArray()) {
                if (ch == '\\') {
                    slashes++;
                    continue;
                }
                if (ch == '"') b.append("\\".repeat(slashes * 2 + 1)).append('"');
                else b.append("\\".repeat(slashes)).append(ch);
                slashes = 0;
            }
            b.append("\\".repeat(slashes * 2)).append('"');
            q.add(b.toString());
        }
        return String.join(" ", q);
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    // --- macOS: a LaunchAgent (or LaunchDaemon)

    private static List<Out> macos(Spec s, List<String> command, Places places) {
        if (s.start().kind().equals("usb")) {
            throw RbisException.of("UnsupportedError", "On macOS a service can't start when a USB device is plugged in.").error
                    .hint("Start it at log-on and handle events.on(:usb_added) or :headset_connected inside it.").raise();
        }
        String label = "xyz.etworks.rbis." + s.unitName().substring("rbis-".length());
        Path log = (s.system() ? Path.of("/Library/Logs/RBIScript") : places.home().resolve("Library/Logs/RBIScript"))
                .resolve(s.unitName() + ".log");
        List<String> c = commandFor(s, command, null);
        StringBuilder p = new StringBuilder();
        p.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        p.append("<!-- ").append(MARK).append(" from ").append(xml(s.script().toString())).append(" -->\n");
        p.append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n");
        p.append("<plist version=\"1.0\">\n<dict>\n");
        p.append("  <key>Label</key><string>").append(label).append("</string>\n");
        p.append("  <key>ProgramArguments</key>\n  <array>\n");
        for (String w : c) p.append("    <string>").append(xml(w)).append("</string>\n");
        p.append("  </array>\n");
        p.append("  <key>WorkingDirectory</key><string>").append(xml(s.script().getParent().toString())).append("</string>\n");
        p.append("  <key>EnvironmentVariables</key>\n  <dict>\n    <key>NO_COLOR</key><string>1</string>\n");
        for (var e : s.env().entrySet()) p.append("    <key>").append(xml(e.getKey())).append("</key><string>").append(xml(e.getValue())).append("</string>\n");
        p.append("  </dict>\n");
        switch (s.start().kind()) {
            case "every" -> p.append("  <key>StartInterval</key><integer>").append(Math.max(1, s.start().everyMs() / 1000)).append("</integer>\n");
            case "at" -> p.append("  <key>StartCalendarInterval</key>\n  <dict>\n    <key>Hour</key><integer>")
                    .append(Integer.parseInt(s.start().at().substring(0, 2))).append("</integer>\n    <key>Minute</key><integer>")
                    .append(Integer.parseInt(s.start().at().substring(3))).append("</integer>\n  </dict>\n");
            default -> {
                p.append("  <key>RunAtLoad</key><true/>\n");
                switch (s.restart()) {
                    case "always" -> p.append("  <key>KeepAlive</key><true/>\n");
                    case "on_failure" -> p.append("  <key>KeepAlive</key>\n  <dict>\n    <key>SuccessfulExit</key><false/>\n  </dict>\n");
                    default -> {
                    }
                }
            }
        }
        p.append("  <key>StandardOutPath</key><string>").append(xml(log.toString())).append("</string>\n");
        p.append("  <key>StandardErrorPath</key><string>").append(xml(log.toString())).append("</string>\n");
        p.append("</dict>\n</plist>\n");
        Path dir = s.system() ? Path.of("/Library/LaunchDaemons") : places.home().resolve("Library/LaunchAgents");
        return List.of(new Out(dir.resolve(label + ".plist"), p.toString(), s.system()));
    }
}
