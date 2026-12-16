package xyz.etworks.rbiscript.lib;

import xyz.etworks.rbiscript.runtime.*;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** sh (run commands), pkg (install software) and hw (what hardware is in this machine). */
final class SysLib {

    private SysLib() {
    }

    // ============================================================================================== sh

    static RModule shell(Interpreter in) {
        RModule m = new RModule("sh", "run commands");
        m.fn("run", a -> {
            String cmd = command(a.get(0));
            Path dir = a.has("cwd") ? Fs.path(in, a.named("cwd", null)) : in.cwd;
            boolean capture = a.flag("capture", false);
            boolean check = a.flag("check", true);
            if (capture || a.has("input")) {
                ShellResult r = Shell.capture(cmd, dir, envFor(in, a), a.has("input") ? Values.str(a.named("input", "")) : null);
                if (check && !r.ok()) throw Shell.failure(cmd, r.code(), r.out(), r.err());
                return r;
            }
            int code = Shell.runLive(cmd, dir, envFor(in, a));
            if (check && code != 0) throw Shell.failure(cmd, code, null, null);
            return code == 0;
        }).fn("capture", a -> Shell.capture(command(a.get(0)), a.has("cwd") ? Fs.path(in, a.named("cwd", null)) : in.cwd,
                envFor(in, a), a.has("input") ? Values.str(a.named("input", "")) : null))
                .fn("which", a -> {
                    String p = Shell.which(a.str(0));
                    return p == null ? null : RPath.of(p);
                })
                .fn("has", a -> Shell.which(a.str(0)) != null)
                .fn("cd", a -> {
                    Path p = Fs.path(in, a.get(0));
                    if (!Files.isDirectory(p)) throw RbisException.of("FileNotFound", "No such folder: " + p);
                    in.cwd = p;
                    return new RPath(p);
                })
                .fn("cwd", a -> new RPath(in.cwd))
                .fn("is_root", a -> Shell.isRoot())
                .fn("quote", a -> Shell.quote(a.get(0)))
                .fn("sudo", a -> {
                    String cmd = command(a.get(0));
                    String full = Shell.isRoot() || Shell.WINDOWS ? cmd : "sudo " + cmd;
                    int code = Shell.runLive(full, in.cwd, in.envOverrides);
                    if (a.flag("check", true) && code != 0) throw Shell.failure(full, code, null, null);
                    return code == 0;
                });
        return m;
    }

    /** A command given as one string, or as a list of words (each quoted). */
    static String command(Object v) {
        if (v instanceof List<?> l) {
            List<String> words = new ArrayList<>();
            for (Object o : l) words.add(Shell.quote(o));
            return String.join(" ", words);
        }
        return Values.str(v);
    }

    private static Map<String, String> envFor(Interpreter in, CallArgs a) {
        if (!(a.named("env", null) instanceof RTable t)) return in.envOverrides;
        Map<String, String> env = new java.util.HashMap<>(in.envOverrides);
        for (var e : t.map.entrySet()) env.put(Values.str(e.getKey()), Values.str(e.getValue()));
        return env;
    }

    // ============================================================================================== pkg

    /** Which package manager this machine has, in order of preference. */
    static String manager() {
        for (String m : List.of("pacman", "apt-get", "dnf", "zypper", "apk", "brew", "winget")) {
            if (Shell.which(m) != null) return m.equals("apt-get") ? "apt" : m;
        }
        return null;
    }

    static String aurHelper() {
        for (String h : List.of("paru", "yay")) if (Shell.which(h) != null) return h;
        return null;
    }

    static RModule pkg(Interpreter in) {
        RModule m = new RModule("pkg", "install and remove software (pacman + yay/paru, apt, dnf, zypper, apk, brew, winget, flatpak)");
        m.fn("manager", a -> manager())
                .fn("aur_helper", a -> aurHelper())
                .fn("install", a -> install(in, a))
                .fn("remove", a -> {
                    List<Object> names = names(a.get(0));
                    String mgr = need(manager());
                    String cmd = switch (mgr) {
                        case "pacman" -> "sudo pacman -R --noconfirm " + Shell.quote(names);
                        case "apt" -> "sudo apt-get remove -y " + Shell.quote(names);
                        case "dnf" -> "sudo dnf remove -y " + Shell.quote(names);
                        case "zypper" -> "sudo zypper --non-interactive remove " + Shell.quote(names);
                        case "apk" -> "sudo apk del " + Shell.quote(names);
                        case "brew" -> "brew uninstall " + Shell.quote(names);
                        default -> "winget uninstall --id " + Shell.quote(names.get(0)) + " --silent";
                    };
                    return runPkg(in, cmd, names);
                })
                .fn("installed", a -> {
                    String name = a.str(0);
                    String mgr = manager();
                    if (mgr == null) return Shell.which(name) != null;
                    String cmd = switch (mgr) {
                        case "pacman" -> "pacman -Q " + Shell.quote(name);
                        case "apt" -> "dpkg -s " + Shell.quote(name);
                        case "dnf", "zypper" -> "rpm -q " + Shell.quote(name);
                        case "apk" -> "apk info -e " + Shell.quote(name);
                        case "brew" -> "brew list " + Shell.quote(name);
                        default -> "winget list --id " + Shell.quote(name) + " -e";
                    };
                    return Shell.capture(cmd, in.cwd, in.envOverrides, "").ok();
                })
                .fn("update", a -> {
                    String mgr = need(manager());
                    String cmd = switch (mgr) {
                        case "pacman" -> aurHelper() != null && a.flag("aur", false) ? aurHelper() + " -Syu --noconfirm" : "sudo pacman -Syu --noconfirm";
                        case "apt" -> "sudo apt-get update && sudo apt-get upgrade -y";
                        case "dnf" -> "sudo dnf upgrade -y";
                        case "zypper" -> "sudo zypper --non-interactive update";
                        case "apk" -> "sudo apk upgrade";
                        case "brew" -> "brew upgrade";
                        default -> "winget upgrade --all --silent";
                    };
                    return runPkg(in, cmd, List.of());
                })
                .fn("flatpak", a -> {
                    if (Shell.which("flatpak") == null) {
                        throw RbisException.of("PackageError", "flatpak isn't installed.").error.hint("Install it first: pkg.install(\"flatpak\")").raise();
                    }
                    List<Object> ids = names(a.get(0));
                    return runPkg(in, "flatpak install -y --noninteractive " + Shell.quote(a.str(1, "remote", "flathub")) + " " + Shell.quote(ids), ids);
                });
        return m;
    }

    private static Object install(Interpreter in, CallArgs a) {
        List<Object> names = names(a.get(0));
        if (names.isEmpty()) return true;
        boolean aur = a.flag("aur", false);
        boolean confirm = a.flag("confirm", false);
        String mgr = need(manager());
        String cmd;
        if (mgr.equals("pacman")) {
            String helper = aur ? aurHelper() : null;
            if (aur && helper == null) {
                throw RbisException.of("PackageError", "AUR packages need yay or paru, and neither is installed.").error
                        .hint("Install one first, or install from the official repos with aur: false.").raise();
            }
            String flags = (a.flag("needed", true) ? " --needed" : "") + (confirm ? "" : " --noconfirm");
            cmd = (helper != null ? helper : "sudo pacman") + " -S" + flags + " " + Shell.quote(names);
        } else {
            if (aur) throw RbisException.of("PackageError", "The AUR is for Arch-based systems; this one uses " + mgr + ".");
            cmd = switch (mgr) {
                case "apt" -> "sudo apt-get install " + (confirm ? "" : "-y ") + Shell.quote(names);
                case "dnf" -> "sudo dnf install " + (confirm ? "" : "-y ") + Shell.quote(names);
                case "zypper" -> "sudo zypper " + (confirm ? "" : "--non-interactive ") + "install " + Shell.quote(names);
                case "apk" -> "sudo apk add " + Shell.quote(names);
                case "brew" -> "brew install " + Shell.quote(names);
                default -> {
                    StringBuilder sb = new StringBuilder();
                    for (Object n : names) {
                        if (!sb.isEmpty()) sb.append(" && ");
                        sb.append("winget install --id ").append(Shell.quote(n)).append(" -e --accept-package-agreements --accept-source-agreements");
                    }
                    yield sb.toString();
                }
            };
        }
        if (Shell.isRoot()) cmd = cmd.replace("sudo ", "");
        return runPkg(in, cmd, names);
    }

    private static Object runPkg(Interpreter in, String cmd, List<Object> names) {
        if ("1".equals(in.getenv("RBIS_DRY_RUN"))) {
            in.out.println(in.colour("#9e8c99", "(dry run) " + cmd));
            return true;
        }
        int code = Shell.runLive(cmd, in.cwd, in.envOverrides);
        if (code != 0) {
            RbisException e = Shell.failure(cmd, code, null, null);
            RError pe = RError.of("PackageError", "Couldn't install or change " + (names.isEmpty() ? "packages" : names.size() == 1
                    ? Values.str(names.get(0)) : names.size() + " packages") + " (exit code " + code + ").");
            pe.fields.putAll(e.error.fields);
            pe.hint("Check the package name, or keep going with `or { ... }`.");
            throw pe.raise();
        }
        return true;
    }

    private static List<Object> names(Object v) {
        if (v instanceof List<?> l) return new ArrayList<>(l);
        return new ArrayList<>(List.of(Values.str(v)));
    }

    private static String need(String mgr) {
        if (mgr == null) {
            throw RbisException.of("PackageError", "No package manager found (looked for pacman, apt, dnf, zypper, apk, brew and winget).");
        }
        return mgr;
    }

    // ============================================================================================== hw

    static RModule hw(Interpreter in) {
        RModule m = new RModule("hw", "what hardware this machine has");
        m.fn("gpus", a -> gpus(in))
                .fn("gpu", a -> {
                    List<Object> g = gpus(in);
                    if (g.isEmpty()) return null;
                    for (Object o : g) if (o instanceof RTable t && !"intel".equals(t.get("vendor"))) return o; // prefer the discrete card
                    return g.get(0);
                })
                .fn("cpu", a -> cpu(in))
                .fn("ram", a -> {
                    RTable t = new RTable();
                    long total = totalMemory();
                    t.put("total", new Quantity(total / 1048576.0 / 1024.0, "gb", false));
                    t.put("total_bytes", total);
                    t.put("total_gb", Math.round(total / 1073741824.0 * 10) / 10.0);
                    return t;
                })
                .fn("audio", a -> audio(in))
                .fn("cpu_temp", a -> cpuTemp())
                .fn("is_laptop", a -> {
                    if (Shell.WINDOWS) return false;
                    try (var s = Files.list(Path.of("/sys/class/power_supply"))) {
                        return s.anyMatch(p -> p.getFileName().toString().startsWith("BAT"));
                    } catch (IOException e) {
                        return false;
                    }
                })
                .fn("vr", a -> vr(in))
                .fn("is_vm", a -> {
                    if (Shell.WINDOWS) return false;
                    try {
                        String v = Files.readString(Path.of("/sys/class/dmi/id/sys_vendor")).toLowerCase(Locale.ROOT);
                        return v.contains("qemu") || v.contains("vmware") || v.contains("virtualbox") || v.contains("innotek") || v.contains("microsoft");
                    } catch (IOException e) {
                        return false;
                    }
                });
        return m;
    }

    static List<Object> gpus(Interpreter in) {
        List<Object> out = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (Shell.WINDOWS) {
            ShellResult r = Shell.capture("powershell -NoProfile -Command \"Get-CimInstance Win32_VideoController | ForEach-Object { $_.Name }\"", in.cwd, Map.of(), "");
            if (r.ok()) for (String l : r.out().split("\r?\n")) if (!l.isBlank()) names.add(l.strip());
        } else if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac")) {
            ShellResult r = Shell.capture("system_profiler SPDisplaysDataType | grep 'Chipset Model'", in.cwd, Map.of(), "");
            if (r.ok()) for (String l : r.out().split("\n")) if (l.contains(":")) names.add(l.substring(l.indexOf(':') + 1).strip());
        } else if (Shell.which("lspci") != null) {
            ShellResult r = Shell.capture("lspci", in.cwd, Map.of(), "");
            if (r.ok()) {
                for (String l : r.out().split("\n")) {
                    if (l.contains("VGA compatible controller") || l.contains("3D controller") || l.contains("Display controller")) {
                        String name = l.replaceFirst("^\\S+\\s+[^:]+:\\s*", "").strip();
                        names.add(name);
                    }
                }
            }
        }
        for (String n : names) {
            RTable t = new RTable();
            String low = n.toLowerCase(Locale.ROOT);
            String vendor = low.contains("nvidia") ? "nvidia" : (low.contains("amd") || low.contains("ati ") || low.contains("radeon")) ? "amd"
                    : low.contains("intel") ? "intel" : low.contains("apple") ? "apple" : "other";
            t.put("vendor", vendor);
            t.put("model", n);
            String bracket = n.contains("[") && n.contains("]") ? n.substring(n.lastIndexOf('[') + 1, n.lastIndexOf(']')) : n;
            t.put("name", bracket);
            out.add(t);
        }
        return out;
    }

    static RTable cpu(Interpreter in) {
        RTable t = new RTable();
        String model = null;
        if (!Shell.WINDOWS) {
            try {
                for (String l : Files.readAllLines(Path.of("/proc/cpuinfo"))) {
                    if (l.startsWith("model name")) {
                        model = l.substring(l.indexOf(':') + 1).strip();
                        break;
                    }
                }
            } catch (IOException ignored) {
                // not Linux
            }
        }
        if (model == null) model = System.getenv("PROCESSOR_IDENTIFIER");
        if (model == null) model = System.getProperty("os.arch");
        t.put("model", model);
        t.put("threads", (long) Runtime.getRuntime().availableProcessors());
        String low = model.toLowerCase(Locale.ROOT);
        t.put("vendor", low.contains("intel") ? "intel" : low.contains("amd") ? "amd" : low.contains("apple") ? "apple" : "other");
        return t;
    }

    static RTable audio(Interpreter in) {
        RTable t = new RTable();
        String server = "none";
        if (Shell.WINDOWS) server = "windows";
        else if (Shell.which("pw-cli") != null || Files.exists(Path.of("/usr/bin/pipewire"))) server = "pipewire";
        else if (Shell.which("pactl") != null) server = "pulseaudio";
        else if (Files.exists(Path.of("/proc/asound"))) server = "alsa";
        t.put("server", server);
        List<Object> cards = new ArrayList<>();
        try {
            for (String l : Files.readAllLines(Path.of("/proc/asound/cards"))) {
                if (l.contains("]:")) cards.add(l.substring(l.indexOf("]:") + 2).strip());
            }
        } catch (IOException ignored) {
            // no ALSA cards file
        }
        t.put("cards", cards);
        return t;
    }

    /** Connected VR headsets, found by USB vendor id (HTC, Valve, Oculus/Meta, Pimax, Bigscreen). */
    static List<Object> vr(Interpreter in) {
        List<Object> out = new ArrayList<>();
        if (Shell.WINDOWS || Shell.which("lsusb") == null) return out;
        ShellResult r = Shell.capture("lsusb", in.cwd, Map.of(), "");
        if (!r.ok()) return out;
        Map<String, String> vendors = Map.of("0bb4", "HTC", "28de", "Valve", "2833", "Meta (Oculus)", "0483", "Pimax", "35bd", "Bigscreen");
        for (String l : r.out().split("\n")) {
            int idx = l.indexOf("ID ");
            if (idx < 0 || l.length() < idx + 12) continue;
            String vid = l.substring(idx + 3, idx + 7).toLowerCase(Locale.ROOT);
            if (vendors.containsKey(vid)) {
                RTable t = new RTable();
                t.put("vendor", vendors.get(vid));
                t.put("device", l.substring(idx + 12).strip());
                t.put("usb_id", l.substring(idx + 3, idx + 12));
                out.add(t);
            }
        }
        return out;
    }

    static Object cpuTemp() {
        Path zones = Path.of("/sys/class/thermal");
        if (!Files.isDirectory(zones)) return null;
        try (var s = Files.list(zones)) {
            for (Path z : s.sorted().toList()) {
                try {
                    String type = Files.readString(z.resolve("type")).strip().toLowerCase(Locale.ROOT);
                    if (type.contains("x86_pkg") || type.contains("cpu") || type.contains("k10temp") || type.contains("acpitz")) {
                        long milli = Long.parseLong(Files.readString(z.resolve("temp")).strip());
                        return new Quantity(milli / 1000.0, "celsius", false);
                    }
                } catch (IOException | NumberFormatException ignored) {
                    // try the next zone
                }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    static long totalMemory() {
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            return os.getTotalMemorySize();
        }
        return Runtime.getRuntime().maxMemory();
    }

    static long uptimeSeconds() {
        try {
            String s = Files.readString(Path.of("/proc/uptime")).split("\\s+")[0];
            return (long) Double.parseDouble(s);
        } catch (IOException | RuntimeException e) {
            return ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        }
    }

    // ============================================================================================== processes

    /** Every process this user can see, as objects with pid, name, cpu time, memory and kill(). */
    static List<Object> processes(Interpreter in) {
        List<Object> out = new ArrayList<>();
        ProcessHandle.allProcesses().forEach(ph -> {
            ProcessHandle.Info info = ph.info();
            RTable t = new RTable();
            t.put("pid", ph.pid());
            String cmd = info.command().orElse("");
            t.put("name", cmd.isEmpty() ? "?" : Path.of(cmd).getFileName().toString());
            t.put("command", info.commandLine().orElse(cmd));
            t.put("user", info.user().orElse(""));
            long cpuMs = info.totalCpuDuration().map(d -> d.toMillis()).orElse(0L);
            t.put("cpu_time", new Quantity(cpuMs, "ms", true));
            long aliveMs = info.startInstant().map(st -> System.currentTimeMillis() - st.toEpochMilli()).orElse(0L);
            // average share of one CPU since the process started (not an instant reading)
            t.put("cpu_percent", aliveMs > 0 ? Math.round(cpuMs * 1000.0 / aliveMs) / 10.0 : 0.0);
            long rss = rssKb(ph.pid());
            t.put("memory_mb", rss < 0 ? null : Math.round(rss / 102.4) / 10.0);
            t.put("kill", new NativeFn("kill", a -> a.flag("force", false) ? ph.destroyForcibly() : ph.destroy()));
            t.put("alive", new NativeFn("alive", a -> ph.isAlive()));
            out.add(t);
        });
        return out;
    }

    private static long rssKb(long pid) {
        try {
            for (String l : Files.readAllLines(Path.of("/proc/" + pid + "/status"))) {
                if (l.startsWith("VmRSS:")) return Long.parseLong(l.replaceAll("[^0-9]", ""));
            }
        } catch (IOException | RuntimeException ignored) {
            // gone, or not Linux
        }
        return -1;
    }
}
