package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * eBPF kernel hooks: functions that run when something happens inside the Linux kernel.
 *
 * <pre>
 * &#64;kernel_hook("tracepoint:syscalls:sys_enter_openat", fields: {file: "str(args.filename)"}, comm: "steam")
 * fn opened(e) { print("{e.comm} ({e.pid}) opened {e.file}") }
 *
 * &#64;kernel_count("tracepoint:raw_syscalls:sys_enter", by: "comm", every: 5.sec)
 * fn busiest(counts) { print(counts) }
 * </pre>
 *
 * <p>rbis turns the hooks into one bpftrace program. bpftrace compiles it to eBPF, the kernel checks it (eBPF programs
 * can't crash the kernel or loop forever) and runs it at each probe. The filter and the counting happen inside the
 * kernel, so only matching events and the totals come back to the script, where the function runs as an event.
 * Loading eBPF needs root, so rbis runs bpftrace with sudo when the script isn't root.
 */
public final class Kernel {
    private Kernel() {
    }

    /** One hook: a probe, what to read at it, an optional filter, and the function to call. */
    record Hook(int id, boolean count, String probe, Map<String, String> fields, String filter, String by, long everySec,
                RCallable fn) {
    }

    static final class State {
        final List<Hook> hooks = new ArrayList<>();
        boolean started;
        Process process;
    }

    static State state(Interpreter in) {
        return (State) in.extras.computeIfAbsent("kernel", k -> new State());
    }

    private static final java.util.regex.Pattern PROBE =
            java.util.regex.Pattern.compile("[a-z_]+:[A-Za-z0-9_:*./+-]*");

    /** @kernel_hook / @kernel_count on a fn: noted now, started once the top of the script has run. */
    static void register(Interpreter in, Node.FnDecl d, RFunction fn, Env env) {
        for (Node.Decorator dec : d.decorators()) {
            if (!dec.name().equals("kernel_hook") && !dec.name().equals("kernel_count")) continue;
            boolean count = dec.name().equals("kernel_count");
            List<Object> pos = new ArrayList<>();
            Map<String, Object> named = new LinkedHashMap<>();
            for (Node.Arg a : dec.args()) {
                if (a.name() == null) pos.add(in.eval(a.value(), env));
                else named.put(a.name(), in.eval(a.value(), env));
            }
            if (pos.isEmpty() || !(pos.get(0) instanceof String probe)) {
                throw RbisException.of("ValueError", "@" + dec.name() + " needs a probe first, like @" + dec.name()
                        + "(\"tracepoint:syscalls:sys_enter_openat\").").error
                        .hint("Probes: tracepoint:..., kprobe:function, kretprobe:function, uprobe:/path:function, "
                                + "profile:hz:99, interval:s:1. `sudo bpftrace -l` lists them.").raise();
            }
            if (!PROBE.matcher(probe).matches()) throw RbisException.value("'" + probe + "' doesn't look like a probe (kind:where, like kprobe:do_sys_open).");
            for (String k : named.keySet()) {
                List<String> ok = count ? List.of("by", "every", "filter", "comm", "pid") : List.of("fields", "filter", "comm", "pid");
                if (!ok.contains(k)) throw RbisException.value("@" + dec.name() + " knows " + String.join(", ", ok) + ", not " + k + ".");
            }
            Map<String, String> fields = new LinkedHashMap<>();
            if (named.get("fields") instanceof RTable t) {
                for (var e : t.map.entrySet()) {
                    String name = Values.str(e.getKey());
                    if (!name.matches("[a-z_][a-z0-9_]*")) throw RbisException.value("A field name is lowercase letters, digits and _, not " + name + ".");
                    fields.put(name, Values.str(e.getValue()));
                }
            }
            List<String> conds = new ArrayList<>();
            if (named.get("filter") != null) conds.add("(" + Values.str(named.get("filter")) + ")");
            if (named.get("comm") != null) conds.add("comm == \"" + bpfString(Values.str(named.get("comm"))) + "\"");
            if (named.get("pid") instanceof Long p) conds.add("pid == " + p);
            String by = named.get("by") == null ? "comm" : Values.str(named.get("by"));
            long every = named.get("every") == null ? 5 : Math.max(1, Math.round(Interpreter.toMillis(named.get("every")) / 1000.0));
            State st = state(in);
            if (st.started) throw RbisException.of("ValueError", "Kernel hooks start once the top of the script has run; declare them before that.");
            st.hooks.add(new Hook(st.hooks.size(), count, probe, fields, String.join(" && ", conds), by, every, fn));
        }
    }

    private static String bpfString(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static boolean stringy(String expr) {
        String e = expr.strip();
        return e.startsWith("str(") || e.startsWith("ksym(") || e.startsWith("usym(") || e.startsWith("kstack") || e.startsWith("ustack")
                || e.equals("comm") || e.equals("func") || e.equals("probe") || e.startsWith("ntop(") || e.startsWith("path(")
                || e.startsWith("buf(") || e.startsWith("strftime(");
    }

    /** The bpftrace program for every hook. */
    static String script(State st) {
        StringBuilder sb = new StringBuilder("// made by RBIScript for its kernel hooks\n");
        for (Hook h : st.hooks) {
            String pred = h.filter().isEmpty() ? "" : " /" + h.filter() + "/";
            if (h.count()) {
                sb.append(h.probe()).append(pred).append(" { @c").append(h.id()).append("[").append(h.by()).append("] = count(); }\n");
                sb.append("interval:s:").append(h.everySec()).append(" { print(@c").append(h.id()).append("); clear(@c").append(h.id()).append("); }\n");
            } else {
                StringBuilder fmt = new StringBuilder("RBIS\\t").append(h.id()).append("\\t%s\\t%d\\t%d");
                StringBuilder args = new StringBuilder("comm, pid, uid");
                for (var e : h.fields().entrySet()) {
                    fmt.append("\\t").append(stringy(e.getValue()) ? "%s" : "%ld");
                    args.append(", ").append(e.getValue());
                }
                sb.append(h.probe()).append(pred).append(" { printf(\"").append(fmt).append("\\n\", ").append(args).append("); }\n");
            }
        }
        return sb.toString();
    }

    /** Starts bpftrace for the hooks declared so far (once), and delivers what it reports as events. */
    public static void startPending(Interpreter in) {
        State st = (State) in.extras.get("kernel");
        if (st == null || st.started || st.hooks.isEmpty()) return;
        st.started = true;
        String program = script(st);
        if ("1".equals(in.getenv("RBIS_DRY_RUN"))) {
            in.out.println("(dry run) bpftrace program for the kernel hooks:\n" + program);
            return;
        }
        Caps.nativeCode("kernel hooks");
        String problem = problem();
        if (problem != null) {
            throw RbisException.of("UnsupportedError", problem).error
                    .hint("The program it would load is in kernel.script(). With bpftrace installed: with env(packages: [\"bpftrace\"]) { ... }").raise();
        }
        boolean root = "root".equals(System.getProperty("user.name"));
        List<String> argv = new ArrayList<>(root ? List.of() : List.of("sudo"));
        argv.addAll(List.of("bpftrace", "-f", "json", "-e", program));
        Caps.run(root ? "bpftrace" : "sudo bpftrace");
        try {
            ProcessBuilder pb = new ProcessBuilder(argv).redirectInput(ProcessBuilder.Redirect.INHERIT)
                    .redirectError(ProcessBuilder.Redirect.INHERIT);
            pb.environment().putAll(in.envOverrides);
            st.process = pb.start();
        } catch (java.io.IOException e) {
            throw RbisException.of("IOError", "Couldn't start bpftrace: " + e.getMessage());
        }
        in.keepAlive.incrementAndGet();
        Process proc = st.process;
        Thread.ofVirtual().name("rbis-kernel-hooks").start(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) deliver(in, st, line);
            } catch (java.io.IOException ignored) {
                // bpftrace ended
            } finally {
                int code;
                try {
                    code = proc.waitFor();
                } catch (InterruptedException e) {
                    code = -1;
                }
                if (code != 0 && code != 143 && code != 130 && !st.hooks.isEmpty()) {
                    int c = code;
                    in.runLater("kernel hooks", () -> in.err.println("kernel hooks stopped: bpftrace exited with " + c
                            + " (the message above says why; loading eBPF needs root)"));
                }
                in.keepAlive.decrementAndGet();
            }
        });
    }

    private static void deliver(Interpreter in, State st, String line) {
        Object msg;
        try {
            msg = Json.parse(line);
        } catch (RuntimeException e) {
            return; // not one of bpftrace's JSON lines
        }
        if (!(msg instanceof RTable t)) return;
        String type = Values.str(t.get("type"));
        Object data = t.get("data");
        if (type.equals("printf") && data instanceof String s) {
            for (String one : s.split("\n")) {
                if (!one.startsWith("RBIS\t")) continue;
                String[] parts = one.split("\t", -1);
                Hook h = hook(st, parts[1]);
                if (h == null || h.count()) continue;
                RTable e = new RTable();
                e.put("comm", parts.length > 2 ? parts[2] : "");
                e.put("pid", parts.length > 3 ? number(parts[3]) : 0L);
                e.put("uid", parts.length > 4 ? number(parts[4]) : 0L);
                int i = 5;
                for (var f : h.fields().entrySet()) {
                    String v = i < parts.length ? parts[i] : "";
                    e.put(f.getKey(), stringy(f.getValue()) ? v : number(v));
                    i++;
                }
                in.runLater("kernel hook " + h.fn().name(), () -> in.call(h.fn(), e));
            }
        } else if (type.equals("map") && data instanceof RTable maps) {
            for (var e : maps.map.entrySet()) {
                String name = Values.str(e.getKey());
                if (!name.startsWith("@c")) continue;
                Hook h = hook(st, name.substring(2));
                if (h == null || !h.count()) continue;
                Object counts = e.getValue() instanceof RTable c ? c : new RTable();
                in.runLater("kernel count " + h.fn().name(), () -> in.call(h.fn(), counts));
            }
        }
    }

    private static Hook hook(State st, String id) {
        try {
            int n = Integer.parseInt(id.strip());
            return n >= 0 && n < st.hooks.size() ? st.hooks.get(n) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Object number(String s) {
        try {
            return Long.parseLong(s.strip());
        } catch (NumberFormatException e) {
            return s;
        }
    }

    /** Why hooks can't run here, or null. */
    static String problem() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux")) {
            return "Kernel hooks use eBPF, which is part of Linux (this is " + System.getProperty("os.name") + ").";
        }
        if (Shell.which("bpftrace") == null) return "Kernel hooks need bpftrace (Arch: sudo pacman -S bpftrace; Debian/Ubuntu: sudo apt install bpftrace).";
        return null;
    }

    /** The kernel module: see the program, list hooks, stop them. */
    public static RModule module(Interpreter in) {
        RModule m = new RModule("kernel", "eBPF kernel hooks (@kernel_hook, @kernel_count) through bpftrace");
        m.fn("script", a -> script(state(in)));
        m.fn("hooks", a -> {
            List<Object> out = new ArrayList<>();
            for (Hook h : state(in).hooks) {
                RTable t = new RTable();
                t.put("fn", h.fn().name());
                t.put("probe", h.probe());
                t.put("kind", Sym.of(h.count() ? "count" : "hook"));
                if (!h.filter().isEmpty()) t.put("filter", h.filter());
                out.add(t);
            }
            return out;
        });
        m.fn("supported", a -> problem() == null);
        m.fn("problem", a -> problem());
        m.fn("start", a -> {
            startPending(in);
            return null;
        });
        m.fn("stop", a -> { // stops the hooks (or, before they've started, cancels them)
            State st = state(in);
            st.started = true;
            if (st.process != null) st.process.destroy();
            return null;
        });
        return m;
    }
}
